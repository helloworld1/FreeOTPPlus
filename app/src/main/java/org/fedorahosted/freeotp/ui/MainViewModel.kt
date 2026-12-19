package org.fedorahosted.freeotp.ui

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.SnackbarDuration
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.AuthMode
import org.fedorahosted.freeotp.data.EncryptionType
import org.fedorahosted.freeotp.data.InvalidEncryptionKeyException
import org.fedorahosted.freeotp.data.MigrationUtil
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenDatabase
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.data.TokenCryptoManager
import org.fedorahosted.freeotp.data.TokenImportMode
import org.fedorahosted.freeotp.data.TokenSortOrder
import org.fedorahosted.freeotp.data.legacy.ImportExportUtil
import org.fedorahosted.freeotp.data.legacy.TokenCode
import org.fedorahosted.freeotp.data.util.CryptoEngine
import org.fedorahosted.freeotp.data.util.TokenCodeUtil
import org.fedorahosted.freeotp.ui.components.PassphraseDraftSlot
import org.fedorahosted.freeotp.util.AppSessionManager
import org.fedorahosted.freeotp.util.CATEGORY_UNCATEGORIZED_VALUE
import org.fedorahosted.freeotp.util.CopyToClipboardMode
import org.fedorahosted.freeotp.util.Settings
import org.fedorahosted.freeotp.util.ThemeMode
import org.fedorahosted.freeotp.util.TokenCardStyle
import org.fedorahosted.freeotp.util.TokenCodeGrouping
import org.fedorahosted.freeotp.util.TokenRevealMode
import org.fedorahosted.freeotp.util.TokenTimerStyle
import java.io.File
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val savedStateHandle: SavedStateHandle,
    private val tokenMigrationUtil: MigrationUtil,
    private val otpTokenDatabase: OtpTokenDatabase,
    private val importFromUtil: ImportExportUtil,
    private val tokenCryptoManager: TokenCryptoManager,
    private val tokenCodeUtil: TokenCodeUtil,
    private val appSessionManager: AppSessionManager,
    private val settings: Settings,
) : ViewModel() {

    private data class LiveTotpFingerprint(
        val secret: String,
        val encryptionType: EncryptionType,
        val period: Int,
        val digits: Int,
        val algorithm: String,
        val issuer: String?,
    )

    private data class CachedLiveTotp(
        val fingerprint: LiveTotpFingerprint,
        val code: TokenCode,
    )

    data class ActiveTokenCodeEntry(
        val code: TokenCode,
        val generation: Int,
        val revealedAtElapsedRealtimeMs: Long = SystemClock.elapsedRealtime(),
    )

    data class ScrollToTokenRequest(
        val tokenId: Long,
        val requestId: Long,
    )

    data class SnackbarEvent(
        @param:StringRes val messageRes: Int,
        val duration: SnackbarDuration = SnackbarDuration.Short,
    )

    data class RevealedSecretEvent(
        val tokenId: Long,
        val plaintextSecret: String,
    )

    internal data class PendingDocumentResult(
        val action: MainActivity.DocumentAction,
        val uri: Uri,
    )

    enum class BackupImportFormat(
        @param:StringRes val titleRes: Int,
        @param:StringRes val encryptedMessageRes: Int,
        @param:StringRes val unencryptedMessageRes: Int,
        @param:StringRes val passwordHintRes: Int,
        @param:StringRes val incorrectPasswordRes: Int,
        @param:StringRes val failedSnackbarRes: Int,
        val logLabel: String,
    ) {
        FREEOTP_PLUS_JSON(
            titleRes = R.string.import_json_file,
            encryptedMessageRes = R.string.import_json_encrypted_message,
            unencryptedMessageRes = R.string.import_json_unencrypted_message,
            passwordHintRes = R.string.encryption_key_hint,
            incorrectPasswordRes = R.string.incorrect_encryption_key,
            failedSnackbarRes = R.string.import_json_failed_text,
            logLabel = "FreeOTP+ JSON",
        ),
        FREEOTP_BACKUP(
            titleRes = R.string.import_freeotp_backup_title,
            encryptedMessageRes = R.string.import_freeotp_backup_message,
            unencryptedMessageRes = R.string.import_freeotp_unencrypted_backup_message,
            passwordHintRes = R.string.freeotp_backup_password_hint,
            incorrectPasswordRes = R.string.incorrect_freeotp_backup_password,
            failedSnackbarRes = R.string.import_freeotp_backup_failed_text,
            logLabel = "FreeOTP backup",
        ),
        AEGIS_JSON(
            titleRes = R.string.import_aegis_json_title,
            encryptedMessageRes = R.string.import_aegis_encrypted_message,
            unencryptedMessageRes = R.string.import_aegis_unencrypted_message,
            passwordHintRes = R.string.freeotp_backup_password_hint,
            incorrectPasswordRes = R.string.incorrect_freeotp_backup_password,
            failedSnackbarRes = R.string.import_aegis_failed_text,
            logLabel = "Aegis JSON",
        ),
    }

    sealed interface SensitiveActionTarget {
        data class ShareQr(val tokenId: Long) : SensitiveActionTarget
        data class ShareToOtherApps(val tokenId: Long) : SensitiveActionTarget
        data class RevealSecret(val tokenId: Long) : SensitiveActionTarget
        data object ExportJson : SensitiveActionTarget
        data object ExportKeyUri : SensitiveActionTarget
        data object ExportImages : SensitiveActionTarget
        data class CustomCallback(val onVerified: () -> Unit) : SensitiveActionTarget
    }

    sealed interface TransientDialogState {
        data class SortConfirm(val order: TokenSortOrder) : TransientDialogState
        data class ExportEncryptionChoice(
            val isJson: Boolean,
            val useCurrentKey: Boolean,
        ) : TransientDialogState
        data class SetExportEncryptionKey(
            val pendingTargetUri: Uri? = null,
        ) : TransientDialogState
        data class DeepLinkAddToken(
            val uri: Uri,
            val token: OtpToken,
        ) : TransientDialogState
        data object ScreenLockRequired : TransientDialogState
        data object SetEncryptionKey : TransientDialogState
        data class DisableEncryptionWarning(val targetMode: AuthMode) : TransientDialogState
        data class VerifyKeyToDisableEncryption(val targetMode: AuthMode) : TransientDialogState
        data class ImportEncryptedKeyUri(val uri: Uri) : TransientDialogState
        data class ManualSensitiveActionVerify(val target: SensitiveActionTarget) : TransientDialogState
        data class BackupImport(
            val format: BackupImportFormat,
            val uri: Uri,
            val requiresPassword: Boolean,
        ) : TransientDialogState
    }

    sealed interface AuthGateDialogState {
        data object None : AuthGateDialogState
        data class AppLaunchRetry(val errorMessage: String?) : AuthGateDialogState
        data object AppLaunchNoScreenLock : AuthGateDialogState
        data class ManualKeyUnlock(
            val isLaunchGate: Boolean,
            val biometricInvalidated: Boolean,
            val canOfferBiometric: Boolean,
            val initialBiometricChecked: Boolean,
            @param:StringRes val biometricCheckboxLabelRes: Int?,
            @param:StringRes val messageRes: Int,
        ) : AuthGateDialogState
    }

    data class DialogErrorSpec(
        @param:StringRes val messageRes: Int,
        val intArg: Int? = null,
    )

    data class DialogSubmissionUiState(
        val isSubmitting: Boolean = false,
        val keyError: DialogErrorSpec? = null,
        val confirmError: DialogErrorSpec? = null,
        val selectedImportMode: TokenImportMode = TokenImportMode.APPEND,
        val biometricChecked: Boolean = true,
    )

    internal sealed interface ActivityEffect {
        data class LaunchExportCreateFile(val isJson: Boolean) : ActivityEffect
        data object LaunchExportImagesPicker : ActivityEffect
        data class LaunchShareTokenChooser(val uri: Uri) : ActivityEffect
        data object PromptBiometricVaultWrap : ActivityEffect
        data object PromptBiometricReenableAfterUnlock : ActivityEffect
        data object RequireReauthentication : ActivityEffect
    }

    private val scrollRequestCounter = AtomicLong(1L)
    @Volatile
    private var lastExplicitlyRequestedTokenId: Long = 0L

    private val tokenActionLock = Any()
    private val inFlightTokenActionIds = HashSet<Long>()

    private val pendingExportLock = Any()
    private var pendingExportSetupMaterial: TokenCryptoManager.SetupMaterial? = null

    private val pendingVaultSetupLock = Any()
    private var pendingVaultSetupMaterial: TokenCryptoManager.SetupMaterial? = null
    @Volatile
    internal var pendingBiometricReenableAfterUnlock: Boolean = false
        private set

    // Security invariant: pendingDeepLinkUri contains plaintext `secret=` and must stay strictly
    // in ViewModel memory (never persisted to SavedStateHandle / Bundle IPC).
    @Volatile
    private var pendingDeepLinkUri: Uri? = null

    @Volatile
    private var pendingDocumentResult: PendingDocumentResult? = null

    @Volatile
    internal var pendingAppLaunchRetryDialog: Boolean = false
    @Volatile
    internal var pendingAppLaunchRetryMessage: String? = null

    internal var pendingExportEncrypted: Boolean
        get() = savedStateHandle[STATE_PENDING_EXPORT_ENCRYPTED] ?: false
        set(value) {
            savedStateHandle[STATE_PENDING_EXPORT_ENCRYPTED] = value
        }

    internal val primaryPassphraseDraft = PassphraseDraftSlot()
    internal val confirmPassphraseDraft = PassphraseDraftSlot()

    private val _shareQrTokenId = MutableStateFlow<Long?>(null)
    val shareQrTokenIdFlow: StateFlow<Long?> = _shareQrTokenId.asStateFlow()

    private val _deleteTokenId = MutableStateFlow<Long?>(null)
    val deleteTokenIdFlow: StateFlow<Long?> = _deleteTokenId.asStateFlow()

    private val _activeTransientDialog = MutableStateFlow<TransientDialogState?>(null)
    val activeTransientDialogFlow: StateFlow<TransientDialogState?> = _activeTransientDialog.asStateFlow()

    private val _activeAuthGateDialog = MutableStateFlow<AuthGateDialogState>(AuthGateDialogState.None)
    val activeAuthGateDialogFlow: StateFlow<AuthGateDialogState> = _activeAuthGateDialog.asStateFlow()

    private val _dialogUiState = MutableStateFlow(DialogSubmissionUiState())
    val dialogUiStateFlow: StateFlow<DialogSubmissionUiState> = _dialogUiState.asStateFlow()

    private val _snackbarEvents = Channel<SnackbarEvent>(Channel.BUFFERED)
    val snackbarEvents: Flow<SnackbarEvent> = _snackbarEvents.receiveAsFlow()

    private val _activityEffects = Channel<ActivityEffect>(Channel.BUFFERED)
    internal val activityEffects: Flow<ActivityEffect> = _activityEffects.receiveAsFlow()

    private val _revealedSecretEvents = Channel<RevealedSecretEvent>(Channel.BUFFERED)
    val revealedSecretEvents: Flow<RevealedSecretEvent> = _revealedSecretEvents.receiveAsFlow()

    private val _scrollToTokenRequest = MutableStateFlow<ScrollToTokenRequest?>(null)
    val scrollToTokenRequestFlow: StateFlow<ScrollToTokenRequest?> = _scrollToTokenRequest.asStateFlow()

    private val tokenSearchQuery = MutableStateFlow("")
    val searchQueryFlow: StateFlow<String> = tokenSearchQuery.asStateFlow()

    private val categoryFilter = MutableStateFlow<String?>(settings.selectedCategory)
    val categoryFilterFlow: StateFlow<String?> = categoryFilter.asStateFlow()

    private val imageRefreshVersion = MutableStateFlow(0L)
    val imageRefreshVersionFlow: StateFlow<Long> = imageRefreshVersion.asStateFlow()

    private val _activeTokenCodes = MutableStateFlow<Map<Long, ActiveTokenCodeEntry>>(emptyMap())
    val activeTokenCodesFlow: StateFlow<Map<Long, ActiveTokenCodeEntry>> = _activeTokenCodes.asStateFlow()
    private val liveTotpCache = ConcurrentHashMap<Long, CachedLiveTotp>()

    private val _isDecodingPickedQrImage = MutableStateFlow(false)
    val isDecodingPickedQrImageFlow: StateFlow<Boolean> = _isDecodingPickedQrImage.asStateFlow()

    val authStateFlow: StateFlow<AuthState> = appSessionManager.authState
    val themeModeFlow: StateFlow<ThemeMode> = settings.themeModeFlow
    val tokenTimerStyleFlow: StateFlow<TokenTimerStyle> = settings.tokenTimerStyleFlow
    val tokenCardStyleFlow: StateFlow<TokenCardStyle> = settings.tokenCardStyleFlow
    val tokenRevealModeFlow: StateFlow<TokenRevealMode> = settings.tokenRevealModeFlow
    val tokenCodeGroupingFlow: StateFlow<TokenCodeGrouping> = settings.tokenCodeGroupingFlow
    val authModeFlow: StateFlow<AuthMode> = settings.authModeFlow
    val copyToClipboardModeFlow: StateFlow<CopyToClipboardMode> = settings.copyToClipboardModeFlow
    val copyToClipboardFlow: StateFlow<Boolean> = settings.copyToClipboardFlow

    init {
        viewModelScope.launch {
            otpTokenDatabase.otpTokenDao().getAllCategories().collect { availableCategories ->
                val current = categoryFilter.value
                if (current != null && current != CATEGORY_UNCATEGORIZED) {
                    if (!tokenMigrationUtil.isMigrated()) {
                        return@collect
                    }
                    val canonicalMatch = availableCategories.firstOrNull {
                        it.equals(current, ignoreCase = true)
                    }
                    if (canonicalMatch == null) {
                        categoryFilter.value = null
                        settings.selectedCategory = null
                    } else if (canonicalMatch != current) {
                        categoryFilter.value = canonicalMatch
                        settings.selectedCategory = canonicalMatch
                    }
                }
            }
        }
        viewModelScope.launch {
            appSessionManager.authState.collect { state ->
                if (state == AuthState.UNAUTHENTICATED) {
                    _activeTokenCodes.value = emptyMap()
                    liveTotpCache.clear()
                    _isDecodingPickedQrImage.value = false
                    clearInFlightTokenActions()
                    _shareQrTokenId.value = null
                    _deleteTokenId.value = null
                    clearTransientDialogOnLock()
                    clearPendingExportSetupMaterial()
                    clearPendingVaultSetupMaterial()
                    pendingBiometricReenableAfterUnlock = false
                }
            }
        }
        viewModelScope.launch {
            settings.tokenRevealModeFlow.drop(1).collect {
                clearActiveTokenCodes()
            }
        }
        viewModelScope.launch {
            var knownIds: Set<Long>? = null
            otpTokenDatabase.otpTokenDao().getAll().collect { tokens ->
                if (!tokenMigrationUtil.isMigrated() && tokens.isEmpty()) {
                    return@collect
                }
                val currentIds = tokens.mapTo(LinkedHashSet(tokens.size)) { it.id }
                val previousIds = knownIds
                knownIds = currentIds
                if (previousIds == null || tokens.isEmpty()) {
                    return@collect
                }
                val addedTokens = tokens.filter { it.id !in previousIds }
                if (addedTokens.isEmpty()) {
                    return@collect
                }
                val addedIdSet = addedTokens.mapTo(HashSet(addedTokens.size)) { it.id }
                val isAppendedAtBottom = previousIds.isNotEmpty() &&
                    tokens.first().id !in addedIdSet &&
                    tokens.last().id in addedIdSet
                val targetToken = if (isAppendedAtBottom) {
                    addedTokens.last()
                } else {
                    addedTokens.first()
                }
                if (lastExplicitlyRequestedTokenId == targetToken.id) {
                    lastExplicitlyRequestedTokenId = 0L
                } else {
                    emitScrollRequest(targetToken.id)
                }
            }
        }
    }

    fun emitSnackbar(
        @StringRes messageRes: Int,
        duration: SnackbarDuration = SnackbarDuration.Short,
    ) {
        _snackbarEvents.trySend(SnackbarEvent(messageRes = messageRes, duration = duration))
    }

    fun openShareQrDialog(tokenId: Long) {
        _shareQrTokenId.value = tokenId
    }

    fun dismissShareQrDialog() {
        _shareQrTokenId.value = null
    }

    fun openDeleteTokenDialog(tokenId: Long) {
        _deleteTokenId.value = tokenId
    }

    fun dismissDeleteTokenDialog() {
        _deleteTokenId.value = null
    }

    fun confirmDeleteToken(tokenId: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO + NonCancellable) {
                removeActiveTokenCode(tokenId)
                otpTokenDatabase.otpTokenDao().deleteById(tokenId)
            }
            if (_deleteTokenId.value == tokenId) {
                _deleteTokenId.value = null
            }
        }
    }

    fun showTransientDialog(dialog: TransientDialogState) {
        val previous = _activeTransientDialog.value
        if (previous != dialog) {
            scrubPassphraseDrafts()
            _dialogUiState.value = DialogSubmissionUiState(
                selectedImportMode = TokenImportMode.APPEND,
                biometricChecked = settings.enableBiometricUnlock,
            )
        }
        _activeTransientDialog.value = dialog
    }

    fun dismissTransientDialog() {
        if (_dialogUiState.value.isSubmitting) {
            return
        }
        val current = _activeTransientDialog.value
        if (current is TransientDialogState.SetExportEncryptionKey) {
            clearPendingExportSetupMaterial()
            pendingExportEncrypted = false
            current.pendingTargetUri?.let(::cleanupEmptyExportTargetUriAsync)
        }
        scrubPassphraseDrafts()
        _dialogUiState.value = DialogSubmissionUiState()
        _activeTransientDialog.value = null
    }

    private fun clearTransientDialogOnLock() {
        val current = _activeTransientDialog.value
        if (current is TransientDialogState.SetExportEncryptionKey) {
            pendingExportEncrypted = false
            current.pendingTargetUri?.let(::cleanupEmptyExportTargetUriAsync)
        }
        if (_activeAuthGateDialog.value == AuthGateDialogState.None) {
            scrubPassphraseDrafts()
            _dialogUiState.value = DialogSubmissionUiState()
        }
        _activeTransientDialog.value = null
    }

    fun showAuthGateDialog(dialog: AuthGateDialogState) {
        val previous = _activeAuthGateDialog.value
        if (previous != dialog) {
            scrubPassphraseDrafts()
            val initialBio = (dialog as? AuthGateDialogState.ManualKeyUnlock)?.initialBiometricChecked
                ?: settings.enableBiometricUnlock
            _dialogUiState.value = DialogSubmissionUiState(
                biometricChecked = initialBio,
            )
        }
        _activeAuthGateDialog.value = dialog
    }

    fun dismissAuthGateDialog() {
        if (_activeTransientDialog.value == null) {
            scrubPassphraseDrafts()
            _dialogUiState.value = DialogSubmissionUiState()
        }
        _activeAuthGateDialog.value = AuthGateDialogState.None
    }

    fun clearDialogKeyError() {
        _dialogUiState.update { if (it.keyError != null) it.copy(keyError = null) else it }
    }

    fun clearDialogConfirmError() {
        _dialogUiState.update { if (it.confirmError != null) it.copy(confirmError = null) else it }
    }

    fun updateDialogSelectedImportMode(mode: TokenImportMode) {
        _dialogUiState.update { it.copy(selectedImportMode = mode) }
    }

    fun updateDialogBiometricChecked(checked: Boolean) {
        _dialogUiState.update { it.copy(biometricChecked = checked) }
    }

    internal fun scrubPassphraseDrafts() {
        primaryPassphraseDraft.scrub()
        confirmPassphraseDraft.scrub()
    }

    internal fun stagePendingDeepLinkUri(uri: Uri?) {
        pendingDeepLinkUri = uri
    }

    internal fun consumePendingDeepLinkUri(): Uri? {
        val uri = pendingDeepLinkUri
        pendingDeepLinkUri = null
        return uri
    }

    @VisibleForTesting
    internal fun peekPendingDeepLinkUri(): Uri? = pendingDeepLinkUri

    internal fun stagePendingDocumentResult(action: MainActivity.DocumentAction, uri: Uri) {
        pendingDocumentResult = PendingDocumentResult(action, uri)
    }

    internal fun consumePendingDocumentResult(): PendingDocumentResult? {
        val result = pendingDocumentResult
        pendingDocumentResult = null
        return result
    }

    internal fun hasPendingVaultBiometricSetup(): Boolean {
        synchronized(pendingVaultSetupLock) {
            return pendingVaultSetupMaterial != null
        }
    }

    internal fun clearPendingBiometricReenableFlag() {
        pendingBiometricReenableAfterUnlock = false
    }

    fun submitManualKeyUnlock(
        dialog: AuthGateDialogState.ManualKeyUnlock,
        passphraseChars: CharArray,
        useBiometric: Boolean,
        onAcceptedAndDone: () -> Unit,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.isEmpty()) {
            _dialogUiState.update {
                it.copy(keyError = DialogErrorSpec(R.string.incorrect_encryption_key))
            }
            return false
        }

        val snapshot = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null) }

        viewModelScope.launch {
            val unlocked = try {
                withContext(Dispatchers.Default) {
                    tokenCryptoManager.unlockWithPassphrase(snapshot)
                }
            } finally {
                snapshot.fill('\u0000')
            }

            if (!unlocked) {
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(R.string.incorrect_encryption_key),
                    )
                }
            } else {
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeAuthGateDialog.value = AuthGateDialogState.None
                if (dialog.canOfferBiometric) {
                    settings.enableBiometricUnlock = useBiometric
                }
                // Arm session tracking immediately so backgrounding during optional biometric
                // re-enable still schedules the 2-minute lock timer.
                appSessionManager.prepareAuthenticatedSession()
                if (dialog.canOfferBiometric && useBiometric) {
                    pendingBiometricReenableAfterUnlock = true
                    _activityEffects.trySend(ActivityEffect.PromptBiometricReenableAfterUnlock)
                } else {
                    completeSessionAuthentication()
                }
            }
        }
        return true
    }

    fun completeSessionAuthentication() {
        pendingBiometricReenableAfterUnlock = false
        pendingAppLaunchRetryDialog = false
        pendingAppLaunchRetryMessage = null
        settings.refreshFlows()
        setAuthState(AuthState.AUTHENTICATED)
    }

    fun submitSetExportEncryptionKey(
        pendingTargetUri: Uri?,
        passphraseChars: CharArray,
        confirmChars: CharArray,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.size < CryptoEngine.MIN_KEY_LENGTH) {
            _dialogUiState.update {
                it.copy(
                    keyError = DialogErrorSpec(
                        messageRes = R.string.encryption_key_too_short,
                        intArg = CryptoEngine.MIN_KEY_LENGTH,
                    )
                )
            }
            return false
        }
        if (!passphraseChars.contentEquals(confirmChars)) {
            _dialogUiState.update {
                it.copy(confirmError = DialogErrorSpec(R.string.encryption_keys_do_not_match))
            }
            return false
        }

        val copiedPassphrase = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        scrubPassphraseDrafts()
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null, confirmError = null) }

        viewModelScope.launch {
            val setupMaterial = try {
                tokenCryptoManager.deriveSetupMaterial(copiedPassphrase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed deriving export encryption key", e)
                pendingExportEncrypted = false
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                pendingTargetUri?.let(::cleanupEmptyExportTargetUriAsync)
                emitSnackbar(R.string.export_failed_text)
                return@launch
            } finally {
                copiedPassphrase.fill('\u0000')
            }

            if (pendingTargetUri != null) {
                try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        importFromUtil.exportJsonFile(
                            uri = pendingTargetUri,
                            encrypt = true,
                            backupSetupMaterial = setupMaterial,
                        )
                    }
                    pendingExportEncrypted = false
                    _dialogUiState.value = DialogSubmissionUiState()
                    _activeTransientDialog.value = null
                    emitSnackbar(R.string.export_succeeded_text)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Export JSON failed", e)
                    pendingExportEncrypted = false
                    _dialogUiState.value = DialogSubmissionUiState()
                    _activeTransientDialog.value = null
                    cleanupEmptyExportTargetUriAsync(pendingTargetUri)
                    emitSnackbar(R.string.export_failed_text)
                } finally {
                    setupMaterial.clear()
                }
            } else {
                stagePendingExportSetupMaterial(setupMaterial)
                pendingExportEncrypted = true
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                _activityEffects.trySend(ActivityEffect.LaunchExportCreateFile(isJson = true))
            }
        }
        return true
    }

    fun submitSetVaultEncryptionKey(
        passphraseChars: CharArray,
        confirmChars: CharArray,
        canStrongBiometric: Boolean,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.size < CryptoEngine.MIN_KEY_LENGTH) {
            _dialogUiState.update {
                it.copy(
                    keyError = DialogErrorSpec(
                        messageRes = R.string.encryption_key_too_short,
                        intArg = CryptoEngine.MIN_KEY_LENGTH,
                    )
                )
            }
            return false
        }
        if (!passphraseChars.contentEquals(confirmChars)) {
            _dialogUiState.update {
                it.copy(confirmError = DialogErrorSpec(R.string.encryption_keys_do_not_match))
            }
            return false
        }

        val copiedPassphrase = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        scrubPassphraseDrafts()
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null, confirmError = null) }

        viewModelScope.launch {
            val setupMaterial = try {
                tokenCryptoManager.deriveSetupMaterial(copiedPassphrase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed deriving token encryption key", e)
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                emitSnackbar(R.string.authentication_failed)
                return@launch
            } finally {
                copiedPassphrase.fill('\u0000')
            }

            if (!canStrongBiometric) {
                enableManualOnlyEncryptionInternal(setupMaterial)
            } else {
                stagePendingVaultSetupMaterial(setupMaterial)
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                _activityEffects.trySend(ActivityEffect.PromptBiometricVaultWrap)
            }
        }
        return true
    }

    internal fun completeBiometricWrappedVaultEncryption(authenticatedCipher: Cipher) {
        val setupMaterial = consumePendingVaultSetupMaterial() ?: return
        viewModelScope.launch {
            var delegatedToManualFallback = false
            try {
                val wrappedBlob = tokenCryptoManager.wrapKeyWithBiometricCipher(
                    authenticatedCipher,
                    setupMaterial.keyBytes,
                )
                appSessionManager.prepareAuthenticatedSession()
                tokenCryptoManager.enableTokenEncryption(setupMaterial, wrappedBlob)
                settings.enableBiometricUnlock = true
                settings.refreshFlows()
                completeSessionAuthentication()
                emitSnackbar(R.string.token_encryption_enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Biometric key wrapping failed, falling back to manual key", e)
                tokenCryptoManager.cancelPendingBiometricKeySetup()
                delegatedToManualFallback = true
                enableManualOnlyEncryptionInternal(setupMaterial)
            } finally {
                if (!delegatedToManualFallback) {
                    setupMaterial.clear()
                }
                appSessionManager.refreshSessionState()
            }
        }
    }

    internal fun fallbackBiometricVaultEncryptionToManual() {
        val setupMaterial = consumePendingVaultSetupMaterial() ?: return
        tokenCryptoManager.cancelPendingBiometricKeySetup()
        viewModelScope.launch {
            enableManualOnlyEncryptionInternal(setupMaterial)
        }
    }

    internal fun cancelPendingBiometricVaultEncryption() {
        tokenCryptoManager.cancelPendingBiometricKeySetup()
        clearPendingVaultSetupMaterial()
    }

    private suspend fun enableManualOnlyEncryptionInternal(
        setupMaterial: TokenCryptoManager.SetupMaterial,
    ) {
        try {
            appSessionManager.prepareAuthenticatedSession()
            tokenCryptoManager.enableTokenEncryption(setupMaterial, null)
            _dialogUiState.value = DialogSubmissionUiState()
            _activeTransientDialog.value = null
            settings.refreshFlows()
            completeSessionAuthentication()
            emitSnackbar(R.string.token_encryption_enabled_manual_only, SnackbarDuration.Long)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed enabling token encryption", e)
            _dialogUiState.value = DialogSubmissionUiState()
            _activeTransientDialog.value = null
            emitSnackbar(R.string.authentication_failed)
        } finally {
            setupMaterial.clear()
            appSessionManager.refreshSessionState()
        }
    }

    fun performDisableEncryption(targetMode: AuthMode) {
        viewModelScope.launch {
            try {
                appSessionManager.prepareAuthenticatedSession()
                tokenCryptoManager.disableTokenEncryption(targetMode)
                settings.refreshFlows()
                setAuthState(AuthState.AUTHENTICATED)
                emitSnackbar(R.string.token_encryption_disabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed disabling token encryption", e)
                emitSnackbar(R.string.authentication_failed)
            }
        }
    }

    fun submitVerifyKeyToDisableEncryption(
        targetMode: AuthMode,
        passphraseChars: CharArray,
        onAcceptedAndDone: () -> Unit,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.isEmpty()) {
            _dialogUiState.update {
                it.copy(keyError = DialogErrorSpec(R.string.incorrect_encryption_key))
            }
            return false
        }

        val snapshot = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null) }

        viewModelScope.launch {
            val unlocked = try {
                withContext(Dispatchers.Default) {
                    tokenCryptoManager.unlockWithPassphrase(snapshot)
                }
            } finally {
                snapshot.fill('\u0000')
            }

            if (!unlocked) {
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(R.string.incorrect_encryption_key),
                    )
                }
                return@launch
            }

            try {
                appSessionManager.prepareAuthenticatedSession()
                tokenCryptoManager.disableTokenEncryption(targetMode)
                settings.refreshFlows()
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                setAuthState(AuthState.AUTHENTICATED)
                emitSnackbar(R.string.token_encryption_disabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed disabling token encryption", e)
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(R.string.authentication_failed),
                    )
                }
            }
        }
        return true
    }

    fun submitManualSensitiveActionVerify(
        target: SensitiveActionTarget,
        passphraseChars: CharArray,
        onAcceptedAndDone: () -> Unit,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.isEmpty()) {
            _dialogUiState.update {
                it.copy(keyError = DialogErrorSpec(R.string.incorrect_encryption_key))
            }
            return false
        }

        val snapshot = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null) }

        viewModelScope.launch {
            val unlocked = try {
                withContext(Dispatchers.Default) {
                    tokenCryptoManager.unlockWithPassphrase(snapshot)
                }
            } finally {
                snapshot.fill('\u0000')
            }

            if (!unlocked) {
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(R.string.incorrect_encryption_key),
                    )
                }
            } else {
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                executeVerifiedSensitiveAction(target)
            }
        }
        return true
    }

    fun executeVerifiedSensitiveAction(target: SensitiveActionTarget) {
        when (target) {
            is SensitiveActionTarget.ShareQr -> {
                openShareQrDialog(target.tokenId)
            }
            is SensitiveActionTarget.ShareToOtherApps -> {
                viewModelScope.launch {
                    val stored = otpTokenDatabase.otpTokenDao().get(target.tokenId).first() ?: return@launch
                    if (!tokenCryptoManager.isUnlocked()) {
                        appSessionManager.refreshSessionState()
                        return@launch
                    }
                    try {
                        val plainToken = tokenCryptoManager.decryptToken(stored)
                        _activityEffects.trySend(
                            ActivityEffect.LaunchShareTokenChooser(OtpTokenFactory.toUri(plainToken))
                        )
                    } catch (e: GeneralSecurityException) {
                        Log.e(TAG, "Failed decrypting token for sharing", e)
                        emitSnackbar(R.string.invalid_token)
                    } catch (e: IllegalStateException) {
                        Log.w(TAG, "Token vault locked before sharing token", e)
                        if (!tokenCryptoManager.isUnlocked()) {
                            appSessionManager.refreshSessionState()
                        } else {
                            emitSnackbar(R.string.invalid_token)
                        }
                    } catch (e: IllegalArgumentException) {
                        Log.e(TAG, "Invalid token URI for sharing", e)
                        emitSnackbar(R.string.invalid_token)
                    }
                }
            }
            is SensitiveActionTarget.RevealSecret -> {
                viewModelScope.launch {
                    val stored = otpTokenDatabase.otpTokenDao().get(target.tokenId).first() ?: return@launch
                    if (!tokenCryptoManager.isUnlocked()) {
                        appSessionManager.refreshSessionState()
                        return@launch
                    }
                    try {
                        val plaintextSecret = tokenCryptoManager.decryptSecret(stored)
                        _revealedSecretEvents.trySend(RevealedSecretEvent(target.tokenId, plaintextSecret))
                    } catch (e: GeneralSecurityException) {
                        Log.e(TAG, "Failed decrypting token secret", e)
                        emitSnackbar(R.string.invalid_token)
                    } catch (e: IllegalStateException) {
                        Log.w(TAG, "Token vault locked before secret could be revealed", e)
                        if (!tokenCryptoManager.isUnlocked()) {
                            appSessionManager.refreshSessionState()
                        } else {
                            emitSnackbar(R.string.invalid_token)
                        }
                    } catch (e: IllegalArgumentException) {
                        Log.e(TAG, "Invalid token secret state", e)
                        emitSnackbar(R.string.invalid_token)
                    }
                }
            }
            SensitiveActionTarget.ExportJson -> {
                showTransientDialog(
                    TransientDialogState.ExportEncryptionChoice(
                        isJson = true,
                        useCurrentKey = settings.authMode == AuthMode.TOKEN_ENCRYPTED,
                    )
                )
            }
            SensitiveActionTarget.ExportKeyUri -> {
                if (settings.authMode == AuthMode.TOKEN_ENCRYPTED) {
                    showTransientDialog(
                        TransientDialogState.ExportEncryptionChoice(
                            isJson = false,
                            useCurrentKey = true,
                        )
                    )
                } else {
                    clearPendingExportSetupMaterial()
                    pendingExportEncrypted = false
                    _activityEffects.trySend(ActivityEffect.LaunchExportCreateFile(isJson = false))
                }
            }
            SensitiveActionTarget.ExportImages -> {
                _activityEffects.trySend(ActivityEffect.LaunchExportImagesPicker)
            }
            is SensitiveActionTarget.CustomCallback -> {
                target.onVerified()
            }
        }
    }

    fun confirmDeepLinkAddToken(uri: Uri, token: OtpToken) {
        if (!isAuthenticated() || !tokenCryptoManager.isUnlocked()) {
            stagePendingDeepLinkUri(uri)
            _activeTransientDialog.value = null
            _activityEffects.trySend(ActivityEffect.RequireReauthentication)
            return
        }
        _activeTransientDialog.value = null
        viewModelScope.launch {
            try {
                val insertedId = withContext(Dispatchers.IO + NonCancellable) {
                    otpTokenDatabase.otpTokenDao().insertAtTop(
                        tokenCryptoManager.encryptTokenForStorage(token)
                    )
                }
                onTokenAdded(insertedId, token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Vault locked while adding deep-link token", e)
                if (!isAuthenticated() || !tokenCryptoManager.isUnlocked()) {
                    stagePendingDeepLinkUri(uri)
                    _activityEffects.trySend(ActivityEffect.RequireReauthentication)
                } else {
                    emitSnackbar(R.string.invalid_token)
                }
            } catch (e: GeneralSecurityException) {
                Log.e(TAG, "Failed encrypting deep-link token", e)
                emitSnackbar(R.string.invalid_token)
            } catch (e: Exception) {
                Log.e(TAG, "Failed adding deep-link token", e)
                emitSnackbar(R.string.invalid_token)
            }
        }
    }

    internal fun executeAuthenticatedDocumentAction(action: MainActivity.DocumentAction, uri: Uri) {
        when (action) {
            MainActivity.DocumentAction.EXPORT_JSON -> {
                val shouldEncrypt = pendingExportEncrypted
                if (shouldEncrypt && settings.authMode != AuthMode.TOKEN_ENCRYPTED) {
                    val stagedMaterial = consumePendingExportSetupMaterial()
                    if (stagedMaterial == null) {
                        showTransientDialog(
                            TransientDialogState.SetExportEncryptionKey(pendingTargetUri = uri)
                        )
                        return
                    }
                    pendingExportEncrypted = false
                    viewModelScope.launch {
                        try {
                            withContext(Dispatchers.IO + NonCancellable) {
                                importFromUtil.exportJsonFile(
                                    uri = uri,
                                    encrypt = true,
                                    backupSetupMaterial = stagedMaterial,
                                )
                            }
                            emitSnackbar(R.string.export_succeeded_text)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Export JSON failed", e)
                            cleanupEmptyExportTargetUriAsync(uri)
                            emitSnackbar(R.string.export_failed_text)
                        } finally {
                            stagedMaterial.clear()
                        }
                    }
                } else {
                    clearPendingExportSetupMaterial()
                    val encryptWithVaultKey = settings.authMode == AuthMode.TOKEN_ENCRYPTED && shouldEncrypt
                    pendingExportEncrypted = false
                    viewModelScope.launch {
                        try {
                            withContext(Dispatchers.IO + NonCancellable) {
                                importFromUtil.exportJsonFile(uri, encrypt = encryptWithVaultKey)
                            }
                            emitSnackbar(R.string.export_succeeded_text)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Export JSON failed", e)
                            cleanupEmptyExportTargetUriAsync(uri)
                            emitSnackbar(R.string.export_failed_text)
                        }
                    }
                }
            }

            MainActivity.DocumentAction.EXPORT_KEY_URI -> {
                val encryptExport = settings.authMode == AuthMode.TOKEN_ENCRYPTED && pendingExportEncrypted
                pendingExportEncrypted = false
                viewModelScope.launch {
                    try {
                        withContext(Dispatchers.IO + NonCancellable) {
                            importFromUtil.exportKeyUriFile(uri, encrypt = encryptExport)
                        }
                        emitSnackbar(R.string.export_succeeded_text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Export Key URI failed", e)
                        cleanupEmptyExportTargetUriAsync(uri)
                        emitSnackbar(R.string.export_failed_text)
                    }
                }
            }

            MainActivity.DocumentAction.EXPORT_IMAGES -> {
                viewModelScope.launch {
                    try {
                        withContext(Dispatchers.IO + NonCancellable) {
                            importFromUtil.exportTokenImagesZip(uri)
                        }
                        emitSnackbar(R.string.export_succeeded_text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Export token images failed", e)
                        cleanupEmptyExportTargetUriAsync(uri)
                        emitSnackbar(R.string.export_failed_text)
                    }
                }
            }

            MainActivity.DocumentAction.IMPORT_IMAGES -> {
                viewModelScope.launch {
                    try {
                        withContext(Dispatchers.IO + NonCancellable) {
                            importFromUtil.importTokenImagesZip(uri)
                        }
                        notifyTokenImagesChanged()
                        emitSnackbar(R.string.import_succeeded_text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Import token images failed", e)
                        emitSnackbar(R.string.import_token_images_failed_text)
                    }
                }
            }

            MainActivity.DocumentAction.IMPORT_KEY_URI -> {
                viewModelScope.launch {
                    try {
                        if (importFromUtil.isKeyUriFileEncrypted(uri)) {
                            showTransientDialog(TransientDialogState.ImportEncryptedKeyUri(uri))
                        } else {
                            withContext(Dispatchers.IO + NonCancellable) {
                                importFromUtil.importKeyUriFile(uri)
                            }
                            notifyTokenImagesChanged()
                            emitSnackbar(R.string.import_succeeded_text)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Import Key uri failed", e)
                        emitSnackbar(R.string.import_key_uri_failed_text)
                    }
                }
            }

            MainActivity.DocumentAction.IMPORT_JSON -> {
                inspectBackupAndOpenDialog(BackupImportFormat.FREEOTP_PLUS_JSON, uri)
            }

            MainActivity.DocumentAction.IMPORT_FREEOTP_BACKUP -> {
                inspectBackupAndOpenDialog(BackupImportFormat.FREEOTP_BACKUP, uri)
            }

            MainActivity.DocumentAction.IMPORT_AEGIS_JSON -> {
                inspectBackupAndOpenDialog(BackupImportFormat.AEGIS_JSON, uri)
            }
        }
    }

    private fun inspectBackupAndOpenDialog(format: BackupImportFormat, uri: Uri) {
        viewModelScope.launch {
            try {
                val requiresPassword = when (format) {
                    BackupImportFormat.FREEOTP_PLUS_JSON -> importFromUtil.inspectJsonFile(uri).requiresPassword
                    BackupImportFormat.FREEOTP_BACKUP -> importFromUtil.inspectFreeOtpBackup(uri).requiresPassword
                    BackupImportFormat.AEGIS_JSON -> importFromUtil.inspectAegisBackup(uri).requiresPassword
                }
                showTransientDialog(
                    TransientDialogState.BackupImport(
                        format = format,
                        uri = uri,
                        requiresPassword = requiresPassword,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Inspect ${format.logLabel} failed", e)
                emitSnackbar(format.failedSnackbarRes)
            }
        }
    }

    fun submitBackupImport(
        dialog: TransientDialogState.BackupImport,
        passphraseChars: CharArray?,
        selectedMode: TokenImportMode,
        onAcceptedAndDone: () -> Unit,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (dialog.requiresPassword && (passphraseChars == null || passphraseChars.isEmpty())) {
            _dialogUiState.update {
                it.copy(keyError = DialogErrorSpec(dialog.format.incorrectPasswordRes))
            }
            return false
        }

        val copiedPassphrase = passphraseChars?.copyOf()
        passphraseChars?.fill('\u0000')
        _dialogUiState.update {
            it.copy(
                isSubmitting = true,
                keyError = null,
                selectedImportMode = selectedMode,
            )
        }

        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO + NonCancellable) {
                    when (dialog.format) {
                        BackupImportFormat.FREEOTP_PLUS_JSON -> importFromUtil.importJsonFile(
                            uri = dialog.uri,
                            backupPassphrase = copiedPassphrase,
                            mode = selectedMode,
                        )
                        BackupImportFormat.FREEOTP_BACKUP -> importFromUtil.importFreeOtpBackup(
                            fileUri = dialog.uri,
                            backupPassphrase = copiedPassphrase,
                            mode = selectedMode,
                        )
                        BackupImportFormat.AEGIS_JSON -> importFromUtil.importAegisBackup(
                            fileUri = dialog.uri,
                            backupPassphrase = copiedPassphrase,
                            mode = selectedMode,
                        )
                    }
                }
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                notifyTokenImagesChanged()
                emitSnackbar(R.string.import_succeeded_text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: InvalidEncryptionKeyException) {
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(dialog.format.incorrectPasswordRes),
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Import ${dialog.format.logLabel} failed", e)
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                emitSnackbar(dialog.format.failedSnackbarRes)
            } finally {
                copiedPassphrase?.fill('\u0000')
            }
        }
        return true
    }

    fun submitEncryptedKeyUriImport(
        uri: Uri,
        passphraseChars: CharArray,
        onAcceptedAndDone: () -> Unit,
    ): Boolean {
        if (_dialogUiState.value.isSubmitting) return false
        if (passphraseChars.isEmpty()) {
            _dialogUiState.update {
                it.copy(keyError = DialogErrorSpec(R.string.incorrect_encryption_key))
            }
            return false
        }

        val copiedPassphrase = passphraseChars.copyOf()
        passphraseChars.fill('\u0000')
        _dialogUiState.update { it.copy(isSubmitting = true, keyError = null) }

        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO + NonCancellable) {
                    importFromUtil.importKeyUriFile(uri, copiedPassphrase)
                }
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                notifyTokenImagesChanged()
                emitSnackbar(R.string.import_succeeded_text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: InvalidEncryptionKeyException) {
                _dialogUiState.update {
                    it.copy(
                        isSubmitting = false,
                        keyError = DialogErrorSpec(R.string.incorrect_encryption_key),
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Encrypted Key URI import failed", e)
                onAcceptedAndDone()
                scrubPassphraseDrafts()
                _dialogUiState.value = DialogSubmissionUiState()
                _activeTransientDialog.value = null
                emitSnackbar(R.string.import_key_uri_failed_text)
            } finally {
                copiedPassphrase.fill('\u0000')
            }
        }
        return true
    }

    private fun cleanupEmptyExportTargetUriAsync(targetUri: Uri) {
        viewModelScope.launch(Dispatchers.IO + NonCancellable) {
            runCatching {
                when (targetUri.scheme?.lowercase()) {
                    "file" -> {
                        val file = targetUri.path?.let(::File)
                        if (file != null && file.isFile && file.length() == 0L) {
                            file.delete()
                        }
                    }
                    "content" -> {
                        val length = appContext.contentResolver
                            .openAssetFileDescriptor(targetUri, "r")
                            ?.use { it.length }
                        if (length == 0L) {
                            DocumentsContract.deleteDocument(appContext.contentResolver, targetUri)
                        }
                    }
                }
            }
        }
    }

    fun migrateOldData() {
        viewModelScope.launch {
            if (!tokenMigrationUtil.isMigrated()) {
                tokenMigrationUtil.migrate()
            } else {
                tokenMigrationUtil.purgeLegacyTokensIfMigrated()
            }
        }
    }

    fun setTokenSearchQuery(query: String) {
        tokenSearchQuery.value = query
    }

    fun getCurrentSearchQuery(): String = tokenSearchQuery.value

    fun setCategoryFilter(category: String?) {
        categoryFilter.value = category
        settings.selectedCategory = category
    }

    fun getCategoryFilter(): Flow<String?> = categoryFilter

    fun getCurrentCategoryFilter(): String? = categoryFilter.value

    fun getImageRefreshVersion(): Flow<Long> = imageRefreshVersion

    fun notifyTokenImagesChanged() {
        imageRefreshVersion.value++
    }

    fun onTokenAdded(tokenId: Long, addedToken: OtpToken? = null) {
        if (tokenId <= 0L) return
        lastExplicitlyRequestedTokenId = tokenId
        if (addedToken != null) {
            ensureTokenVisibleInFilters(addedToken)
            emitScrollRequest(tokenId)
        } else {
            viewModelScope.launch {
                val stored = otpTokenDatabase.otpTokenDao().get(tokenId).first()
                if (stored != null) {
                    ensureTokenVisibleInFilters(stored)
                }
                emitScrollRequest(tokenId)
            }
        }
    }

    fun consumeScrollToTokenRequest(requestId: Long) {
        _scrollToTokenRequest.update { current ->
            if (current?.requestId == requestId) null else current
        }
    }

    private fun emitScrollRequest(tokenId: Long) {
        _scrollToTokenRequest.value = ScrollToTokenRequest(
            tokenId = tokenId,
            requestId = scrollRequestCounter.getAndIncrement(),
        )
    }

    private fun ensureTokenVisibleInFilters(token: OtpToken) {
        val currentQuery = tokenSearchQuery.value
        if (currentQuery.isNotEmpty()) {
            val matchesQuery = token.label.contains(currentQuery, ignoreCase = true) ||
                (token.issuer?.contains(currentQuery, ignoreCase = true) == true)
            if (!matchesQuery) {
                tokenSearchQuery.value = ""
            }
        }
        val currentCategory = categoryFilter.value
        if (currentCategory != null) {
            val matchesCategory = if (currentCategory == CATEGORY_UNCATEGORIZED) {
                token.categories.isEmpty()
            } else {
                token.categories.any { it.equals(currentCategory, ignoreCase = true) }
            }
            if (!matchesCategory) {
                setCategoryFilter(null)
            }
        }
    }

    fun sortTokens(order: TokenSortOrder) {
        viewModelScope.launch {
            otpTokenDatabase.otpTokenDao().sortAll(order)
        }
    }

    fun moveTokenPairs(pairs: List<Pair<Long, Long>>) {
        if (pairs.isEmpty()) return
        viewModelScope.launch {
            otpTokenDatabase.otpTokenDao().movePairs(pairs)
        }
    }

    fun putActiveTokenCode(tokenId: Long, code: TokenCode) {
        val nowElapsed = SystemClock.elapsedRealtime()
        _activeTokenCodes.update { existing ->
            val nextGen = (existing[tokenId]?.generation ?: 0) + 1
            existing + (tokenId to ActiveTokenCodeEntry(
                code = code,
                generation = nextGen,
                revealedAtElapsedRealtimeMs = nowElapsed,
            ))
        }
    }

    fun getActiveTokenCode(tokenId: Long): TokenCode? {
        val entry = _activeTokenCodes.value[tokenId] ?: return null
        if (entry.code.currentCode == null) {
            removeActiveTokenCode(tokenId)
            return null
        }
        return entry.code
    }

    fun resolveLiveTotpCode(token: OtpToken): TokenCode? {
        if (token.tokenType != OtpTokenType.TOTP) return null
        if (appSessionManager.authState.value != AuthState.AUTHENTICATED) return null
        if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) return null

        val fingerprint = LiveTotpFingerprint(
            secret = token.secret,
            encryptionType = token.encryptionType,
            period = token.period,
            digits = token.digits,
            algorithm = token.algorithm,
            issuer = token.issuer,
        )
        val cached = liveTotpCache[token.id]
        if (cached != null && cached.fingerprint == fingerprint && !cached.code.currentCode.isNullOrEmpty()) {
            return cached.code
        }

        val generated = runCatching { tokenCodeUtil.generateCurrentTotpCode(token) }.getOrNull()
        if (generated == null || generated.currentCode.isNullOrEmpty()) {
            liveTotpCache.remove(token.id)
            return null
        }
        liveTotpCache[token.id] = CachedLiveTotp(fingerprint, generated)
        return generated
    }

    fun removeActiveTokenCode(tokenId: Long) {
        liveTotpCache.remove(tokenId)
        _activeTokenCodes.update { existing ->
            if (tokenId in existing) existing - tokenId else existing
        }
    }

    fun clearActiveTokenCodes() {
        liveTotpCache.clear()
        _activeTokenCodes.value = emptyMap()
    }

    fun tryAcquireTokenAction(tokenId: Long): Boolean {
        synchronized(tokenActionLock) {
            return inFlightTokenActionIds.add(tokenId)
        }
    }

    fun releaseTokenAction(tokenId: Long) {
        synchronized(tokenActionLock) {
            inFlightTokenActionIds.remove(tokenId)
        }
    }

    private fun clearInFlightTokenActions() {
        synchronized(tokenActionLock) {
            inFlightTokenActionIds.clear()
        }
    }

    fun isHotpInCooldown(tokenId: Long, cooldownMs: Long): Boolean {
        val entry = _activeTokenCodes.value[tokenId] ?: return false
        if (entry.code.currentCode == null) {
            removeActiveTokenCode(tokenId)
            return false
        }
        return (SystemClock.elapsedRealtime() - entry.revealedAtElapsedRealtimeMs) <= cooldownMs
    }

    fun setAuthState(auth: AuthState) {
        appSessionManager.setAuthState(auth)
        if (auth == AuthState.AUTHENTICATED && !tokenMigrationUtil.isMigrated()) {
            migrateOldData()
        }
    }

    fun isAuthenticated(): Boolean = appSessionManager.isAuthenticated()

    fun getAuthState(): Flow<AuthState> = appSessionManager.authState

    fun getAllCategories(): Flow<List<String>> = otpTokenDatabase.otpTokenDao().getAllCategories()

    data class TokenListState(
        val tokens: List<OtpToken>,
        val hasInstalledTokens: Boolean,
        val hasActiveFilterOrSearch: Boolean,
        val isAuthenticated: Boolean,
    )

    fun getTokenListState(): Flow<TokenListState> {
        return combine(
            appSessionManager.authState,
            tokenSearchQuery,
            categoryFilter,
            otpTokenDatabase.otpTokenDao().getAll(),
        ) { auth, searchQuery, category, tokens ->
            if (auth != AuthState.AUTHENTICATED) {
                return@combine TokenListState(
                    tokens = emptyList(),
                    hasInstalledTokens = false,
                    hasActiveFilterOrSearch = false,
                    isAuthenticated = false,
                )
            }

            var filteredTokens = tokens
            if (searchQuery.isNotEmpty()) {
                filteredTokens = filteredTokens.filter { token ->
                    token.label.contains(searchQuery, true) ||
                        token.issuer?.contains(searchQuery, true) ?: false
                }
            }

            if (category != null) {
                filteredTokens = filteredTokens.filter { token ->
                    if (category == CATEGORY_UNCATEGORIZED) {
                        token.categories.isEmpty()
                    } else {
                        token.categories.any { it.equals(category, ignoreCase = true) }
                    }
                }
            }

            TokenListState(
                tokens = filteredTokens,
                hasInstalledTokens = tokens.isNotEmpty(),
                hasActiveFilterOrSearch = searchQuery.isNotEmpty() || category != null,
                isAuthenticated = true,
            )
        }
    }

    fun getTokenList(): Flow<List<OtpToken>> {
        return getTokenListState().map { it.tokens }
    }

    internal fun setDecodingPickedQrImage(decoding: Boolean) {
        _isDecodingPickedQrImage.value = decoding
    }

    fun lockSession(clearQueuedExternalInputs: Boolean = false) {
        liveTotpCache.clear()
        _activeTokenCodes.value = emptyMap()
        _isDecodingPickedQrImage.value = false
        clearInFlightTokenActions()
        _shareQrTokenId.value = null
        _deleteTokenId.value = null
        clearTransientDialogOnLock()
        dismissAuthGateDialog()
        clearPendingExportSetupMaterial()
        clearPendingVaultSetupMaterial()
        pendingBiometricReenableAfterUnlock = false
        pendingExportEncrypted = false
        if (clearQueuedExternalInputs) {
            pendingDeepLinkUri = null
            pendingDocumentResult = null
        }
        appSessionManager.lockSession()
    }

    internal fun stagePendingExportSetupMaterial(material: TokenCryptoManager.SetupMaterial) {
        synchronized(pendingExportLock) {
            pendingExportSetupMaterial?.clear()
            pendingExportSetupMaterial = material
        }
    }

    internal fun consumePendingExportSetupMaterial(): TokenCryptoManager.SetupMaterial? {
        synchronized(pendingExportLock) {
            val material = pendingExportSetupMaterial
            pendingExportSetupMaterial = null
            return material
        }
    }

    internal fun clearPendingExportSetupMaterial() {
        synchronized(pendingExportLock) {
            pendingExportSetupMaterial?.clear()
            pendingExportSetupMaterial = null
        }
    }

    private fun stagePendingVaultSetupMaterial(material: TokenCryptoManager.SetupMaterial) {
        synchronized(pendingVaultSetupLock) {
            pendingVaultSetupMaterial?.clear()
            pendingVaultSetupMaterial = material
        }
    }

    private fun consumePendingVaultSetupMaterial(): TokenCryptoManager.SetupMaterial? {
        synchronized(pendingVaultSetupLock) {
            val material = pendingVaultSetupMaterial
            pendingVaultSetupMaterial = null
            return material
        }
    }

    private fun clearPendingVaultSetupMaterial() {
        synchronized(pendingVaultSetupLock) {
            pendingVaultSetupMaterial?.clear()
            pendingVaultSetupMaterial = null
        }
    }

    @VisibleForTesting
    internal fun hasPendingExportSetupMaterial(): Boolean {
        synchronized(pendingExportLock) {
            return pendingExportSetupMaterial != null
        }
    }

    override fun onCleared() {
        liveTotpCache.clear()
        clearInFlightTokenActions()
        scrubPassphraseDrafts()
        clearPendingExportSetupMaterial()
        clearPendingVaultSetupMaterial()
        pendingDeepLinkUri = null
        pendingDocumentResult = null
        super.onCleared()
    }

    fun onSessionStart() {
        settings.refreshFlows()
        val previousSelected = settings.selectedCategory
        if (categoryFilter.value != previousSelected) {
            categoryFilter.value = previousSelected
        }
        appSessionManager.refreshSessionState()
    }

    enum class AuthState {
        AUTHENTICATED,
        UNAUTHENTICATED,
    }

    companion object {
        private const val TAG = "MainViewModel"
        private const val STATE_PENDING_EXPORT_ENCRYPTED = "pending_export_encrypted"
        const val CATEGORY_UNCATEGORIZED = CATEGORY_UNCATEGORIZED_VALUE
    }
}
