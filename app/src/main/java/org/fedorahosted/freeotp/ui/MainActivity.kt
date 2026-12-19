package org.fedorahosted.freeotp.ui

import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.Window
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.biometric.BiometricPrompt
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.AuthMode
import org.fedorahosted.freeotp.data.EncryptionType
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenDatabase
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.data.TokenCryptoManager
import org.fedorahosted.freeotp.data.TokenSortOrder
import org.fedorahosted.freeotp.data.legacy.ImportExportUtil
import org.fedorahosted.freeotp.data.util.TokenCodeUtil
import org.fedorahosted.freeotp.ui.MainViewModel.ActivityEffect
import org.fedorahosted.freeotp.ui.MainViewModel.AuthGateDialogState
import org.fedorahosted.freeotp.ui.MainViewModel.DialogErrorSpec
import org.fedorahosted.freeotp.ui.MainViewModel.SensitiveActionTarget
import org.fedorahosted.freeotp.ui.MainViewModel.TransientDialogState
import org.fedorahosted.freeotp.ui.components.DialogWindowRegistry
import org.fedorahosted.freeotp.ui.dialogs.AppLaunchRetryDialog
import org.fedorahosted.freeotp.ui.dialogs.BackupImportDialog
import org.fedorahosted.freeotp.ui.dialogs.DeepLinkAddTokenDialog
import org.fedorahosted.freeotp.ui.dialogs.DisableEncryptionWarningDialog
import org.fedorahosted.freeotp.ui.dialogs.ExportEncryptionChoiceDialog
import org.fedorahosted.freeotp.ui.dialogs.ManualKeyPromptDialog
import org.fedorahosted.freeotp.ui.dialogs.ScreenLockDisabledDialog
import org.fedorahosted.freeotp.ui.dialogs.ScreenLockRequiredDialog
import org.fedorahosted.freeotp.ui.dialogs.SetEncryptionKeyDialog
import org.fedorahosted.freeotp.ui.dialogs.SortConfirmationDialog
import org.fedorahosted.freeotp.ui.navigation.FreeOtpDestination
import org.fedorahosted.freeotp.ui.tokenlist.TokenCardConfig
import org.fedorahosted.freeotp.util.AppSessionManager
import org.fedorahosted.freeotp.util.AuthenticationUtil
import org.fedorahosted.freeotp.util.ClipboardUtil
import org.fedorahosted.freeotp.util.CopyToClipboardMode
import org.fedorahosted.freeotp.util.ImageUtil
import org.fedorahosted.freeotp.util.Settings
import org.fedorahosted.freeotp.util.ThemeMode
import org.fedorahosted.freeotp.util.TokenQRCodeDecoder
import org.fedorahosted.freeotp.util.TokenRevealMode
import java.security.GeneralSecurityException
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    internal enum class DocumentAction {
        IMPORT_JSON,
        IMPORT_KEY_URI,
        IMPORT_FREEOTP_BACKUP,
        IMPORT_AEGIS_JSON,
        IMPORT_IMAGES,
        EXPORT_JSON,
        EXPORT_KEY_URI,
        EXPORT_IMAGES,
    }

    @Inject lateinit var importFromUtil: ImportExportUtil
    @Inject lateinit var settings: Settings
    @Inject lateinit var otpTokenDatabase: OtpTokenDatabase
    @Inject lateinit var tokenCryptoManager: TokenCryptoManager
    @Inject lateinit var tokenCodeUtil: TokenCodeUtil
    @Inject lateinit var tokenQRCodeDecoder: TokenQRCodeDecoder
    @Inject lateinit var imageUtil: ImageUtil
    @Inject lateinit var executorService: ExecutorService
    @Inject lateinit var appSessionManager: AppSessionManager
    @Inject lateinit var clipboardUtil: ClipboardUtil

    @VisibleForTesting
    internal val viewModel: MainViewModel by viewModels()

    internal val dialogWindowRegistry = DialogWindowRegistry()
    private val snackbarHostState = SnackbarHostState()
    private var navControllerRef: NavHostController? = null

    private var isAuthPromptInProgress = false

    @VisibleForTesting
    internal var createJsonDocumentLauncherOverride: ((suggestedFileName: String) -> Unit)? = null

    @VisibleForTesting
    internal var pickQrImageLauncherOverride: (() -> Unit)? = null

    private var qrImageDecodeJob: Job? = null

    private val dateFormatter: DateFormat = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)

    private val authModePrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TokenCryptoManager.AUTH_MODE_KEY) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    settings.refreshFlows()
                    appSessionManager.refreshSessionState()
                }
            }
        }
    }

    private val openJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onDocumentPicked(DocumentAction.IMPORT_JSON, uri)
    }

    private val openKeyUriLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onDocumentPicked(DocumentAction.IMPORT_KEY_URI, uri)
    }

    private val openFreeOtpBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onDocumentPicked(DocumentAction.IMPORT_FREEOTP_BACKUP, uri)
    }

    private val openAegisJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onDocumentPicked(DocumentAction.IMPORT_AEGIS_JSON, uri)
    }

    private val createJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        onDocumentPicked(DocumentAction.EXPORT_JSON, uri)
    }

    private val createKeyUriLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        onDocumentPicked(DocumentAction.EXPORT_KEY_URI, uri)
    }

    private val openImagesZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onDocumentPicked(DocumentAction.IMPORT_IMAGES, uri)
    }

    private val openQrImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        onQrImagePicked(uri)
    }

    private val createImagesZipLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        onDocumentPicked(DocumentAction.EXPORT_IMAGES, uri)
    }

    fun navigateToRoute(route: String) {
        snackbarHostState.currentSnackbarData?.dismiss()
        navControllerRef?.navigate(route) {
            launchSingleTop = true
        }
    }

    fun navigateToEditToken(tokenId: Long) {
        navigateToRoute(FreeOtpDestination.editToken(tokenId))
    }

    fun openShareQrDialog(tokenId: Long) {
        viewModel.openShareQrDialog(tokenId)
    }

    fun openDeleteTokenDialog(tokenId: Long) {
        viewModel.openDeleteTokenDialog(tokenId)
    }

    fun navigateBack(): Boolean {
        return navControllerRef?.popBackStack() ?: false
    }

    fun currentRoute(): String? {
        return navControllerRef?.currentDestination?.route
    }

    fun getOpenDialogWindows(): List<Window> {
        return dialogWindowRegistry.snapshot()
    }

    internal fun isSessionAuthenticated(): Boolean {
        return viewModel.isAuthenticated() && tokenCryptoManager.isUnlocked()
    }

    fun dismissSnackbar() {
        snackbarHostState.currentSnackbarData?.dismiss()
    }

    fun showSnackbar(
        @StringRes messageRes: Int,
        duration: SnackbarDuration = SnackbarDuration.Short,
    ) {
        snackbarHostState.currentSnackbarData?.dismiss()
        viewModel.emitSnackbar(messageRes = messageRes, duration = duration)
    }

    private fun copySensitiveTextWithFeedback(
        label: CharSequence?,
        text: CharSequence,
        @StringRes feedbackMessageRes: Int,
    ) {
        clipboardUtil.copySensitiveText(label, text)
        if (ClipboardUtil.shouldShowAppCopyFeedback()) {
            showSnackbar(feedbackMessageRes)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings.refreshFlows()

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            ViewCompat.setImportantForAutofill(
                window.decorView,
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
            )
        }

        viewModel.migrateOldData()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.getAuthState().collect { authState ->
                        if (authState == MainViewModel.AuthState.UNAUTHENTICATED) {
                            dismissSnackbar()
                            navControllerRef?.let { controller ->
                                if (controller.currentDestination?.route != FreeOtpDestination.TOKEN_LIST) {
                                    controller.popBackStack(FreeOtpDestination.TOKEN_LIST, inclusive = false)
                                }
                            }
                            if (!isFinishing && !isDestroyed) {
                                verifyAuthentication()
                            }
                        } else {
                            viewModel.pendingAppLaunchRetryDialog = false
                            viewModel.pendingAppLaunchRetryMessage = null
                            viewModel.dismissAuthGateDialog()
                            processPendingDeepLinkIfAny()
                            processPendingDocumentResultIfAny()
                        }
                    }
                }

                launch {
                    viewModel.activityEffects.collect { effect ->
                        handleActivityEffect(effect)
                    }
                }
            }
        }

        setContent {
            val navController = rememberNavController()
            navControllerRef = navController
            val shareQrTokenId by viewModel.shareQrTokenIdFlow.collectAsStateWithLifecycle()
            val deleteTokenId by viewModel.deleteTokenIdFlow.collectAsStateWithLifecycle()

            LaunchedEffect(snackbarHostState) {
                viewModel.snackbarEvents.collectLatest { req ->
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = getString(req.messageRes),
                        duration = req.duration,
                    )
                }
            }

            FreeOtpApp(
                viewModel = viewModel,
                navController = navController,
                snackbarHostState = snackbarHostState,
                dialogWindowRegistry = dialogWindowRegistry,
                otpTokenDatabase = otpTokenDatabase,
                tokenCryptoManager = tokenCryptoManager,
                tokenQRCodeDecoder = tokenQRCodeDecoder,
                executorService = executorService,
                shareQrTokenId = shareQrTokenId,
                deleteTokenId = deleteTokenId,
                onDismissShareQrDialog = viewModel::dismissShareQrDialog,
                onDismissDeleteTokenDialog = viewModel::dismissDeleteTokenDialog,
                onConfirmDeleteToken = viewModel::confirmDeleteToken,
                onOpenShareQrDialog = { token ->
                    authenticateForSensitiveTarget(SensitiveActionTarget.ShareQr(token.id))
                },
                onOpenDeleteTokenDialog = { token ->
                    viewModel.openDeleteTokenDialog(token.id)
                },
                onTokenCardClick = ::handleTokenCardClick,
                onAdvanceHotp = ::handleAdvanceHotpCounter,
                onShareToOtherApps = ::handleShareTokenToOtherApps,
                onRequestRevealSecret = ::handleRevealTokenSecret,
                onCopySensitiveSecret = { plainSecret ->
                    copySensitiveTextWithFeedback(
                        label = getString(R.string.secret),
                        text = plainSecret,
                        feedbackMessageRes = R.string.secret_copied,
                    )
                },
                onCopyShareQrUri = { uriString ->
                    copySensitiveTextWithFeedback(
                        label = getString(R.string.share_qr_code),
                        text = uriString,
                        feedbackMessageRes = R.string.token_uri_copied,
                    )
                },
                onShowSnackbar = ::showSnackbar,
                onVaultLocked = {
                    isSessionAuthenticated()
                },
                isSessionAuthenticated = ::isSessionAuthenticated,
                onQrCodeScanned = ::onQrCodeScanned,
                onPickQrImage = ::startPickQrImage,
                onCancelQrImageDecode = ::cancelPickQrImageDecode,
                onPasteKeyUri = ::pasteKeyUriFromClipboard,
                onImportJson = ::startImportJson,
                onImportKeyUri = ::startImportKeyUri,
                onImportTokenImages = ::startImportTokenImages,
                onImportFreeOtpBackup = ::startImportFreeOtpBackup,
                onImportAegisJson = ::startImportAegisJson,
                onExportJson = { handleExportAction(isJson = true) },
                onExportKeyUri = { handleExportAction(isJson = false) },
                onExportTokenImages = ::startExportTokenImages,
                onRequestSort = ::showSortConfirmationDialog,
                onSelectThemeMode = ::applyThemeMode,
                onSelectTokenTimerStyle = { style ->
                    settings.tokenTimerStyle = style
                },
                onSelectTokenCardStyle = { style ->
                    settings.tokenCardStyle = style
                },
                onSelectTokenRevealMode = { mode ->
                    if (settings.tokenRevealMode != mode) {
                        settings.tokenRevealMode = mode
                        viewModel.clearActiveTokenCodes()
                    }
                },
                onSelectTokenCodeGrouping = { grouping ->
                    settings.tokenCodeGrouping = grouping
                },
                onSelectAuthMode = ::selectAuthenticationMode,
                onSelectCopyToClipboardMode = { mode ->
                    settings.copyToClipboardMode = mode
                },
                onQuitAndLock = ::quitAndLock,
                dialogHostContent = {
                    RenderActivityDialogs()
                },
            )
        }

        if (savedInstanceState == null) {
            onNewIntent(intent)
        }
    }

    private fun handleActivityEffect(effect: ActivityEffect) {
        when (effect) {
            is ActivityEffect.LaunchExportCreateFile -> {
                if (!launchExportCreateFile(effect.isJson)) {
                    viewModel.clearPendingExportSetupMaterial()
                    viewModel.pendingExportEncrypted = false
                }
            }
            ActivityEffect.LaunchExportImagesPicker -> {
                val timestamp = dateFormatter.format(Date())
                launchSystemPicker {
                    createImagesZipLauncher.launch("freeotp_images_$timestamp.zip")
                }
            }
            is ActivityEffect.LaunchShareTokenChooser -> {
                launchShareTokenChooser(effect.uri)
            }
            ActivityEffect.PromptBiometricVaultWrap -> {
                promptBiometricVaultEncryptionWrap()
            }
            ActivityEffect.PromptBiometricReenableAfterUnlock -> {
                promptReenableBiometricAfterManualUnlock()
            }
            ActivityEffect.RequireReauthentication -> {
                verifyAuthentication()
            }
        }
    }

    @Composable
    private fun DialogErrorSpec.resolveText(): String {
        return if (intArg != null) {
            stringResource(messageRes, intArg)
        } else {
            stringResource(messageRes)
        }
    }

    @Composable
    private fun RenderActivityDialogs() {
        val authDialog by viewModel.activeAuthGateDialogFlow.collectAsStateWithLifecycle()
        val transientDialog by viewModel.activeTransientDialogFlow.collectAsStateWithLifecycle()
        val dialogUiState by viewModel.dialogUiStateFlow.collectAsStateWithLifecycle()

        when (val activeAuth = authDialog) {
            AuthGateDialogState.None -> Unit
            is AuthGateDialogState.AppLaunchRetry -> {
                AppLaunchRetryDialog(
                    errorMessage = activeAuth.errorMessage,
                    onRetryUnlock = {
                        viewModel.dismissAuthGateDialog()
                        verifyAuthentication()
                    },
                    onCancelAndExit = {
                        viewModel.dismissAuthGateDialog()
                        finish()
                    },
                )
            }
            AuthGateDialogState.AppLaunchNoScreenLock -> {
                ScreenLockDisabledDialog(
                    onSetUpScreenLock = {
                        viewModel.dismissAuthGateDialog()
                        openSecuritySettings()
                    },
                    onTurnOffAppLaunchAuth = {
                        viewModel.dismissAuthGateDialog()
                        disableAppLaunchWhenScreenLockMissing()
                    },
                    onCancelAndExit = {
                        viewModel.dismissAuthGateDialog()
                        finish()
                    },
                )
            }
            is AuthGateDialogState.ManualKeyUnlock -> {
                androidx.compose.runtime.key(activeAuth) {
                    ManualKeyPromptDialog(
                        titleRes = R.string.unlock_tokens_title,
                        messageRes = activeAuth.messageRes,
                        positiveButtonRes = R.string.unlock_text,
                        cancelable = !activeAuth.isLaunchGate,
                        biometricCheckboxLabelRes = activeAuth.biometricCheckboxLabelRes,
                        initialBiometricChecked = activeAuth.initialBiometricChecked,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        externalErrorMessage = dialogUiState.keyError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        biometricCheckedState = dialogUiState.biometricChecked,
                        onBiometricCheckedChange = viewModel::updateDialogBiometricChecked,
                        onClearError = viewModel::clearDialogKeyError,
                        onSubmitInViewModel = { chars, useBiometric, onAcceptedAndDone ->
                            viewModel.submitManualKeyUnlock(
                                dialog = activeAuth,
                                passphraseChars = chars,
                                useBiometric = useBiometric,
                                onAcceptedAndDone = onAcceptedAndDone,
                            )
                        },
                        onCancel = {
                            viewModel.dismissAuthGateDialog()
                            if (activeAuth.isLaunchGate) {
                                finish()
                            }
                        },
                    )
                }
            }
        }

        when (val transient = transientDialog) {
            null -> Unit
            is TransientDialogState.SortConfirm -> {
                SortConfirmationDialog(
                    onConfirm = {
                        viewModel.dismissTransientDialog()
                        viewModel.sortTokens(transient.order)
                    },
                    onDismiss = {
                        viewModel.dismissTransientDialog()
                        dismissSnackbar()
                    },
                )
            }
            is TransientDialogState.ExportEncryptionChoice -> {
                ExportEncryptionChoiceDialog(
                    useCurrentKeyMessage = transient.useCurrentKey,
                    onExportEncrypted = {
                        viewModel.clearPendingExportSetupMaterial()
                        if (transient.isJson && settings.authMode != AuthMode.TOKEN_ENCRYPTED) {
                            viewModel.showTransientDialog(
                                TransientDialogState.SetExportEncryptionKey(pendingTargetUri = null)
                            )
                        } else {
                            viewModel.dismissTransientDialog()
                            viewModel.pendingExportEncrypted = true
                            if (!launchExportCreateFile(transient.isJson)) {
                                viewModel.pendingExportEncrypted = false
                            }
                        }
                    },
                    onExportDecrypted = {
                        viewModel.clearPendingExportSetupMaterial()
                        viewModel.dismissTransientDialog()
                        viewModel.pendingExportEncrypted = false
                        launchExportCreateFile(transient.isJson)
                    },
                    onDismiss = {
                        viewModel.clearPendingExportSetupMaterial()
                        viewModel.dismissTransientDialog()
                    },
                )
            }
            is TransientDialogState.SetExportEncryptionKey -> {
                androidx.compose.runtime.key(transient) {
                    SetEncryptionKeyDialog(
                        titleRes = R.string.set_encryption_key_title,
                        messageRes = R.string.export_set_encryption_key_message,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        confirmDraftSlot = viewModel.confirmPassphraseDraft,
                        externalKeyError = dialogUiState.keyError?.resolveText(),
                        externalConfirmError = dialogUiState.confirmError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        onClearKeyError = viewModel::clearDialogKeyError,
                        onClearConfirmError = viewModel::clearDialogConfirmError,
                        onDismiss = viewModel::dismissTransientDialog,
                        onSubmitKeyInViewModel = { passphraseChars, confirmChars ->
                            viewModel.submitSetExportEncryptionKey(
                                pendingTargetUri = transient.pendingTargetUri,
                                passphraseChars = passphraseChars,
                                confirmChars = confirmChars,
                            )
                        },
                    )
                }
            }
            is TransientDialogState.DeepLinkAddToken -> {
                val imageRefreshVersion by viewModel.imageRefreshVersionFlow.collectAsStateWithLifecycle()
                DeepLinkAddTokenDialog(
                    token = transient.token,
                    imageRefreshVersion = imageRefreshVersion,
                    onConfirmAdd = {
                        viewModel.confirmDeepLinkAddToken(transient.uri, transient.token)
                    },
                    onDismiss = viewModel::dismissTransientDialog,
                )
            }
            TransientDialogState.ScreenLockRequired -> {
                ScreenLockRequiredDialog(
                    onOpenSettings = {
                        viewModel.dismissTransientDialog()
                        openSecuritySettings()
                    },
                    onDismiss = viewModel::dismissTransientDialog,
                )
            }
            TransientDialogState.SetEncryptionKey -> {
                SetEncryptionKeyDialog(
                    keyDraftSlot = viewModel.primaryPassphraseDraft,
                    confirmDraftSlot = viewModel.confirmPassphraseDraft,
                    externalKeyError = dialogUiState.keyError?.resolveText(),
                    externalConfirmError = dialogUiState.confirmError?.resolveText(),
                    externalIsSubmitting = dialogUiState.isSubmitting,
                    onClearKeyError = viewModel::clearDialogKeyError,
                    onClearConfirmError = viewModel::clearDialogConfirmError,
                    onDismiss = viewModel::dismissTransientDialog,
                    onSubmitKeyInViewModel = { passphraseChars, confirmChars ->
                        viewModel.submitSetVaultEncryptionKey(
                            passphraseChars = passphraseChars,
                            confirmChars = confirmChars,
                            canStrongBiometric = AuthenticationUtil.canAuthenticateStrongBiometric(this@MainActivity),
                        )
                    },
                )
            }
            is TransientDialogState.DisableEncryptionWarning -> {
                DisableEncryptionWarningDialog(
                    onConfirm = {
                        viewModel.dismissTransientDialog()
                        authenticateAndDisableEncryption(transient.targetMode)
                    },
                    onDismiss = viewModel::dismissTransientDialog,
                )
            }
            is TransientDialogState.VerifyKeyToDisableEncryption -> {
                androidx.compose.runtime.key(transient) {
                    ManualKeyPromptDialog(
                        titleRes = R.string.verify_encryption_key_title,
                        messageRes = R.string.verify_encryption_key_message,
                        positiveButtonRes = R.string.ok_text,
                        cancelable = true,
                        biometricCheckboxLabelRes = null,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        externalErrorMessage = dialogUiState.keyError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        onClearError = viewModel::clearDialogKeyError,
                        onCancel = viewModel::dismissTransientDialog,
                        onSubmitInViewModel = { chars, _, onAcceptedAndDone ->
                            viewModel.submitVerifyKeyToDisableEncryption(
                                targetMode = transient.targetMode,
                                passphraseChars = chars,
                                onAcceptedAndDone = onAcceptedAndDone,
                            )
                        },
                    )
                }
            }
            is TransientDialogState.ImportEncryptedKeyUri -> {
                androidx.compose.runtime.key(transient) {
                    ManualKeyPromptDialog(
                        titleRes = R.string.import_encrypted_backup_title,
                        messageRes = R.string.import_encrypted_backup_message,
                        positiveButtonRes = R.string.import_text,
                        cancelable = true,
                        biometricCheckboxLabelRes = null,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        externalErrorMessage = dialogUiState.keyError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        onClearError = viewModel::clearDialogKeyError,
                        onCancel = viewModel::dismissTransientDialog,
                        onSubmitInViewModel = { chars, _, onAcceptedAndDone ->
                            viewModel.submitEncryptedKeyUriImport(
                                uri = transient.uri,
                                passphraseChars = chars,
                                onAcceptedAndDone = onAcceptedAndDone,
                            )
                        },
                    )
                }
            }
            is TransientDialogState.ManualSensitiveActionVerify -> {
                androidx.compose.runtime.key(transient) {
                    ManualKeyPromptDialog(
                        titleRes = R.string.verify_encryption_key_title,
                        messageRes = R.string.verify_encryption_key_message,
                        positiveButtonRes = R.string.ok_text,
                        cancelable = true,
                        biometricCheckboxLabelRes = null,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        externalErrorMessage = dialogUiState.keyError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        onClearError = viewModel::clearDialogKeyError,
                        onCancel = viewModel::dismissTransientDialog,
                        onSubmitInViewModel = { chars, _, onAcceptedAndDone ->
                            viewModel.submitManualSensitiveActionVerify(
                                target = transient.target,
                                passphraseChars = chars,
                                onAcceptedAndDone = onAcceptedAndDone,
                            )
                        },
                    )
                }
            }
            is TransientDialogState.BackupImport -> {
                androidx.compose.runtime.key(transient) {
                    BackupImportDialog(
                        requiresPassword = transient.requiresPassword,
                        titleRes = transient.format.titleRes,
                        encryptedMessageRes = transient.format.encryptedMessageRes,
                        unencryptedMessageRes = transient.format.unencryptedMessageRes,
                        passwordHintRes = transient.format.passwordHintRes,
                        incorrectPasswordRes = transient.format.incorrectPasswordRes,
                        keyDraftSlot = viewModel.primaryPassphraseDraft,
                        selectedModeState = dialogUiState.selectedImportMode,
                        onSelectMode = viewModel::updateDialogSelectedImportMode,
                        externalErrorMessage = dialogUiState.keyError?.resolveText(),
                        externalIsSubmitting = dialogUiState.isSubmitting,
                        onClearError = viewModel::clearDialogKeyError,
                        onDismiss = viewModel::dismissTransientDialog,
                        onSubmitInViewModel = { passphrase, selectedMode, onAcceptedAndDone ->
                            viewModel.submitBackupImport(
                                dialog = transient,
                                passphraseChars = passphrase,
                                selectedMode = selectedMode,
                                onAcceptedAndDone = onAcceptedAndDone,
                            )
                        },
                    )
                }
            }
        }
    }

    @VisibleForTesting
    internal fun handleTokenCardClick(clickedToken: OtpToken) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!viewModel.tryAcquireTokenAction(clickedToken.id)) return
        val job = lifecycleScope.launch {
            try {
                val token = otpTokenDatabase.otpTokenDao().get(clickedToken.id).first() ?: return@launch
                if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) {
                    viewModel.onSessionStart()
                    return@launch
                }

                val copyMode = settings.copyToClipboardMode
                val alwaysReveal = settings.tokenRevealMode == TokenRevealMode.ALWAYS_REVEAL
                if (alwaysReveal && token.tokenType == OtpTokenType.TOTP) {
                    val liveCode = viewModel.resolveLiveTotpCode(token)
                        ?.currentCode
                        ?.takeIf { it.isNotEmpty() }
                    if (liveCode == null) {
                        if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) {
                            viewModel.onSessionStart()
                        } else {
                            showSnackbar(R.string.invalid_token)
                        }
                        return@launch
                    }
                    if (copyMode != CopyToClipboardMode.OFF) {
                        copySensitiveTextWithFeedback(
                            label = null,
                            text = liveCode,
                            feedbackMessageRes = R.string.code_copied,
                        )
                    }
                    return@launch
                }

                val alreadyRevealedCode = viewModel.getActiveTokenCode(token.id)
                    ?.currentCode
                    ?.takeIf { it.isNotEmpty() }
                if (alreadyRevealedCode != null &&
                    (copyMode == CopyToClipboardMode.TAP_REVEALED || token.tokenType == OtpTokenType.HOTP)
                ) {
                    if (copyMode != CopyToClipboardMode.OFF) {
                        copySensitiveTextWithFeedback(
                            label = null,
                            text = alreadyRevealedCode,
                            feedbackMessageRes = R.string.code_copied,
                        )
                    }
                    return@launch
                }

                generateAndRevealTokenCode(token, copyMode)
            } finally {
                viewModel.releaseTokenAction(clickedToken.id)
            }
        }
        job.invokeOnCompletion {
            viewModel.releaseTokenAction(clickedToken.id)
        }
    }

    @VisibleForTesting
    internal fun handleAdvanceHotpCounter(clickedToken: OtpToken) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (viewModel.isHotpInCooldown(clickedToken.id, TokenCardConfig.effectiveHotpCooldownMs())) {
            return
        }
        if (!viewModel.tryAcquireTokenAction(clickedToken.id)) return
        val job = lifecycleScope.launch {
            try {
                val token = otpTokenDatabase.otpTokenDao().get(clickedToken.id).first() ?: return@launch
                if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) {
                    viewModel.onSessionStart()
                    return@launch
                }
                if (viewModel.isHotpInCooldown(token.id, TokenCardConfig.effectiveHotpCooldownMs())) {
                    return@launch
                }
                generateAndRevealTokenCode(token, settings.copyToClipboardMode)
            } finally {
                viewModel.releaseTokenAction(clickedToken.id)
            }
        }
        job.invokeOnCompletion {
            viewModel.releaseTokenAction(clickedToken.id)
        }
    }

    private suspend fun generateAndRevealTokenCode(
        token: OtpToken,
        copyMode: CopyToClipboardMode,
    ) {
        val persistentHotp = token.tokenType == OtpTokenType.HOTP &&
            settings.tokenRevealMode == TokenRevealMode.ALWAYS_REVEAL
        val codes = try {
            tokenCodeUtil.generateTokenCode(token, persistentHotp = persistentHotp)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) {
                viewModel.onSessionStart()
            } else {
                showSnackbar(R.string.invalid_token)
            }
            return
        }

        val code = codes.currentCode
        if (code.isNullOrEmpty()) {
            if (token.encryptionType == EncryptionType.ENCRYPTED && !tokenCryptoManager.isUnlocked()) {
                viewModel.onSessionStart()
            } else {
                showSnackbar(R.string.invalid_token)
            }
            return
        }

        if (token.tokenType == OtpTokenType.HOTP) {
            otpTokenDatabase.otpTokenDao().incrementCounter(token.id)
        }

        if (copyMode == CopyToClipboardMode.ON_REVEAL) {
            copySensitiveTextWithFeedback(
                label = null,
                text = code,
                feedbackMessageRes = R.string.code_copied,
            )
        }

        viewModel.putActiveTokenCode(token.id, codes)
    }

    private fun authenticateForSensitiveTarget(target: SensitiveActionTarget) {
        if (settings.authMode != AuthMode.NONE && !isSessionAuthenticated()) {
            return
        }
        if (AuthenticationUtil.authCallbackOverride != null ||
            settings.authMode != AuthMode.TOKEN_ENCRYPTED ||
            AuthenticationUtil.hasScreenLock(this)
        ) {
            AuthenticationUtil.authenticateIfScreenLockEnabled(this) {
                viewModel.executeVerifiedSensitiveAction(target)
            }
            return
        }
        viewModel.showTransientDialog(TransientDialogState.ManualSensitiveActionVerify(target))
    }

    private fun handleShareTokenToOtherApps(token: OtpToken) {
        authenticateForSensitiveTarget(SensitiveActionTarget.ShareToOtherApps(token.id))
    }

    private fun launchShareTokenChooser(tokenUri: Uri) {
        try {
            val shareIntent = Intent(Intent.ACTION_VIEW, tokenUri).apply {
                putExtra(SHARE_FROM_PACKAGE_NAME_INTENT_EXTRA, packageName)
            }
            startActivity(Intent.createChooser(shareIntent, null))
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "No activity available to share token", e)
            showSnackbar(R.string.launch_file_browser_failure)
        }
    }

    private fun handleRevealTokenSecret(token: OtpToken, onRevealed: (String) -> Unit) {
        if (settings.authMode != AuthMode.NONE && !isSessionAuthenticated()) {
            return
        }
        if (AuthenticationUtil.authCallbackOverride != null ||
            settings.authMode != AuthMode.TOKEN_ENCRYPTED ||
            AuthenticationUtil.hasScreenLock(this)
        ) {
            AuthenticationUtil.authenticateIfScreenLockEnabled(this) {
                if (!tokenCryptoManager.isUnlocked()) {
                    isSessionAuthenticated()
                    return@authenticateIfScreenLockEnabled
                }
                try {
                    val plaintextSecret = tokenCryptoManager.decryptSecret(token)
                    onRevealed(plaintextSecret)
                } catch (e: GeneralSecurityException) {
                    Log.e(TAG, "Failed decrypting token secret", e)
                    showSnackbar(R.string.invalid_token)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "Token vault locked before secret could be revealed", e)
                    if (!tokenCryptoManager.isUnlocked()) {
                        isSessionAuthenticated()
                    } else {
                        showSnackbar(R.string.invalid_token)
                    }
                } catch (e: IllegalArgumentException) {
                    Log.e(TAG, "Invalid token secret state", e)
                    showSnackbar(R.string.invalid_token)
                }
            }
            return
        }

        // Rotation-safe manual key verification path: delivers decrypted secret via MainViewModel
        viewModel.showTransientDialog(
            TransientDialogState.ManualSensitiveActionVerify(SensitiveActionTarget.RevealSecret(token.id))
        )
    }

    internal fun requestManualKeyVerification(onVerified: () -> Unit) {
        viewModel.showTransientDialog(
            TransientDialogState.ManualSensitiveActionVerify(SensitiveActionTarget.CustomCallback(onVerified))
        )
    }

    private fun applyThemeMode(mode: ThemeMode) {
        settings.themeMode = mode
        AppCompatDelegate.setDefaultNightMode(mode.nightMode)
    }

    override fun onDestroy() {
        super.onDestroy()
        isAuthPromptInProgress = false
    }

    override fun onStart() {
        super.onStart()
        settings.refreshFlows()
        settings.sharedPreferences.registerOnSharedPreferenceChangeListener(authModePrefListener)
        viewModel.onSessionStart()
    }

    override fun onStop() {
        settings.selectedCategory = viewModel.getCurrentCategoryFilter()
        settings.sharedPreferences.unregisterOnSharedPreferenceChangeListener(authModePrefListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && !isDestroyed) {
            when {
                viewModel.hasPendingVaultBiometricSetup() && !isAuthPromptInProgress -> {
                    promptBiometricVaultEncryptionWrap()
                }
                viewModel.pendingBiometricReenableAfterUnlock && !isAuthPromptInProgress -> {
                    promptReenableBiometricAfterManualUnlock()
                }
                !isSessionAuthenticated() -> {
                    verifyAuthentication()
                }
            }
        }
    }

    fun quitAndLock() {
        dismissSnackbar()
        finish()
        viewModel.lockSession(clearQueuedExternalInputs = true)
    }

    internal fun clearActiveTokenCodes() {
        viewModel.clearActiveTokenCodes()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val sharedFromPackage = runCatching {
            intent.extras?.getString(SHARE_FROM_PACKAGE_NAME_INTENT_EXTRA)
        }.getOrNull()
        if (packageName == sharedFromPackage) {
            Log.i(TAG, "Intent shared from the same package name. Ignoring the intent and do not add the token")
            return
        }

        val alreadyHandled = runCatching {
            intent.getBooleanExtra(EXTRA_DEEP_LINK_HANDLED, false)
        }.getOrDefault(false)
        if (alreadyHandled) {
            return
        }

        val uri = intent.data ?: return
        runCatching { intent.putExtra(EXTRA_DEEP_LINK_HANDLED, true) }

        val uriText = uri.toString()
        if (uriText.length > MAX_DEEP_LINK_URI_LENGTH) {
            showSnackbar(R.string.invalid_token_uri_received)
            return
        }

        if (!viewModel.isAuthenticated() || !tokenCryptoManager.isUnlocked()) {
            viewModel.stagePendingDeepLinkUri(uri)
            return
        }

        showAddTokenDeepLinkConfirmation(uri)
    }

    private fun processPendingDeepLinkIfAny() {
        if (!viewModel.isAuthenticated() || !tokenCryptoManager.isUnlocked()) {
            return
        }
        val uri = viewModel.consumePendingDeepLinkUri() ?: return
        showAddTokenDeepLinkConfirmation(uri)
    }

    internal fun onQrCodeScanned(uri: Uri) {
        if (uri.toString().length > MAX_DEEP_LINK_URI_LENGTH) {
            showSnackbar(R.string.invalid_token_uri_received)
            return
        }
        if (!isSessionAuthenticated()) {
            viewModel.stagePendingDeepLinkUri(uri)
            verifyAuthentication()
            return
        }
        showAddTokenDeepLinkConfirmation(uri)
    }

    internal fun pasteKeyUriFromClipboard() {
        if (!isSessionAuthenticated()) {
            verifyAuthentication()
            return
        }
        val rawText = clipboardUtil.readPlainText()?.trim()
        if (rawText.isNullOrEmpty() ||
            rawText.length > MAX_DEEP_LINK_URI_LENGTH ||
            rawText.contains('\n') ||
            rawText.contains('\r')
        ) {
            showSnackbar(R.string.invalid_clipboard_key_uri)
            return
        }
        showAddTokenDeepLinkConfirmation(
            uri = Uri.parse(rawText),
            invalidUriMessageRes = R.string.invalid_clipboard_key_uri,
        )
    }

    private fun showAddTokenDeepLinkConfirmation(
        uri: Uri,
        @StringRes invalidUriMessageRes: Int = R.string.invalid_token_uri_received,
    ) {
        val token = try {
            OtpTokenFactory.createFromUri(uri)
        } catch (_: Exception) {
            showSnackbar(invalidUriMessageRes)
            return
        }

        viewModel.showTransientDialog(
            TransientDialogState.DeepLinkAddToken(
                uri = uri,
                token = token,
            )
        )
    }

    private inline fun launchSystemPicker(block: () -> Unit): Boolean {
        return try {
            block()
            true
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "Cannot find activity", e)
            showSnackbar(R.string.launch_file_browser_failure)
            false
        }
    }

    internal fun startImportJson() {
        if (!isSessionAuthenticated()) return
        launchSystemPicker { openJsonLauncher.launch(arrayOf("*/*")) }
    }

    internal fun startImportKeyUri() {
        if (!isSessionAuthenticated()) return
        launchSystemPicker { openKeyUriLauncher.launch(arrayOf("*/*")) }
    }

    internal fun startImportFreeOtpBackup() {
        if (!isSessionAuthenticated()) return
        launchSystemPicker { openFreeOtpBackupLauncher.launch(arrayOf("*/*")) }
    }

    internal fun startImportAegisJson() {
        if (!isSessionAuthenticated()) return
        launchSystemPicker { openAegisJsonLauncher.launch(arrayOf("application/json", "*/*")) }
    }

    internal fun startImportTokenImages() {
        if (!isSessionAuthenticated()) return
        launchSystemPicker {
            openImagesZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
        }
    }

    internal fun startPickQrImage() {
        if (!isSessionAuthenticated()) return
        if (qrImageDecodeJob?.isActive == true) return
        dismissSnackbar()
        pickQrImageLauncherOverride?.let { override ->
            override()
            return
        }
        launchSystemPicker { openQrImageLauncher.launch(arrayOf("image/*")) }
    }

    internal fun cancelPickQrImageDecode() {
        qrImageDecodeJob?.cancel()
        qrImageDecodeJob = null
        viewModel.setDecodingPickedQrImage(false)
    }

    @VisibleForTesting
    internal fun onQrImagePicked(uri: Uri?) {
        if (uri == null) {
            appSessionManager.refreshSessionState()
            return
        }
        appSessionManager.refreshSessionState()
        if (qrImageDecodeJob?.isActive == true) return
        viewModel.setDecodingPickedQrImage(true)
        var launchedJob: Job? = null
        launchedJob = lifecycleScope.launch {
            try {
                val qrText = withContext(Dispatchers.IO) {
                    var bitmap: android.graphics.Bitmap? = null
                    try {
                        bitmap = imageUtil.decodeBitmapForQrScan(uri)
                        tokenQRCodeDecoder.parseQRCode(bitmap)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed decoding picked QR image", e)
                        null
                    } finally {
                        bitmap?.recycle()
                    }
                }

                if (qrText.isNullOrBlank()) {
                    if (isSessionAuthenticated()) {
                        showSnackbar(R.string.no_qr_code_found)
                    }
                    return@launch
                }

                val trimmed = qrText.trim()
                if (trimmed.length > MAX_DEEP_LINK_URI_LENGTH) {
                    if (isSessionAuthenticated()) {
                        showSnackbar(R.string.invalid_token_uri_received)
                    }
                    return@launch
                }

                val otpUri = try {
                    Uri.parse(trimmed).also { OtpTokenFactory.createFromUri(it) }
                } catch (_: Exception) {
                    if (isSessionAuthenticated()) {
                        showSnackbar(R.string.invalid_token_uri_received)
                    }
                    return@launch
                }

                dismissSnackbar()
                if (currentRoute() == FreeOtpDestination.SCAN_TOKEN) {
                    navigateBack()
                }
                onQrCodeScanned(otpUri)
            } finally {
                viewModel.setDecodingPickedQrImage(false)
                if (qrImageDecodeJob === launchedJob) {
                    qrImageDecodeJob = null
                }
            }
        }
        qrImageDecodeJob = launchedJob
    }

    internal fun startExportTokenImages() {
        if (!isSessionAuthenticated()) return
        authenticateForSensitiveTarget(SensitiveActionTarget.ExportImages)
    }

    internal fun showSortConfirmationDialog(order: TokenSortOrder) {
        if (!isSessionAuthenticated()) return
        viewModel.showTransientDialog(TransientDialogState.SortConfirm(order))
    }

    internal fun handleExportAction(isJson: Boolean) {
        if (!isSessionAuthenticated()) return
        authenticateForSensitiveTarget(
            if (isJson) SensitiveActionTarget.ExportJson else SensitiveActionTarget.ExportKeyUri
        )
    }

    private fun launchExportCreateFile(isJson: Boolean): Boolean {
        val baseFileName = exportBaseFileName(encrypted = viewModel.pendingExportEncrypted)
        val timestamp = dateFormatter.format(Date())
        val fileName = if (isJson) "${baseFileName}_$timestamp.json" else "${baseFileName}_$timestamp.txt"
        if (isJson) {
            createJsonDocumentLauncherOverride?.let { override ->
                override(fileName)
                return true
            }
        }
        return launchSystemPicker {
            if (isJson) {
                createJsonLauncher.launch(fileName)
            } else {
                createKeyUriLauncher.launch(fileName)
            }
        }
    }

    internal fun onDocumentPicked(action: DocumentAction, uri: Uri?) {
        if (uri == null) {
            if (action == DocumentAction.EXPORT_JSON || action == DocumentAction.EXPORT_KEY_URI) {
                viewModel.clearPendingExportSetupMaterial()
                viewModel.pendingExportEncrypted = false
            }
            appSessionManager.refreshSessionState()
            return
        }
        if (!appSessionManager.refreshSessionState()) {
            viewModel.stagePendingDocumentResult(action, uri)
            return
        }
        viewModel.executeAuthenticatedDocumentAction(action, uri)
    }

    private fun processPendingDocumentResultIfAny() {
        if (!viewModel.isAuthenticated() || !tokenCryptoManager.isUnlocked()) {
            return
        }
        val pending = viewModel.consumePendingDocumentResult() ?: return
        viewModel.executeAuthenticatedDocumentAction(pending.action, pending.uri)
    }

    internal fun selectAuthenticationMode(selectedMode: AuthMode) {
        if (!isSessionAuthenticated()) return
        val currentMode = settings.authMode
        if (selectedMode != currentMode) {
            handleAuthModeSelection(currentMode, selectedMode)
        }
    }

    private fun handleAuthModeSelection(currentMode: AuthMode, targetMode: AuthMode) {
        if (isAuthPromptInProgress) return
        val hasAppLaunchCredential = AuthenticationUtil.appLaunchAuthCallbackOverride != null ||
            AuthenticationUtil.hasScreenLock(this)
        when {
            targetMode == AuthMode.TOKEN_ENCRYPTED -> {
                if (currentMode == AuthMode.APP_LAUNCH && hasAppLaunchCredential) {
                    isAuthPromptInProgress = true
                    AuthenticationUtil.authenticateAppLaunch(
                        activity = this,
                        onSuccess = {
                            isAuthPromptInProgress = false
                            viewModel.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
                            viewModel.showTransientDialog(TransientDialogState.SetEncryptionKey)
                        },
                        onNoDeviceCredential = {
                            isAuthPromptInProgress = false
                            viewModel.showTransientDialog(TransientDialogState.SetEncryptionKey)
                        },
                        onCancelOrError = { code, msg ->
                            isAuthPromptInProgress = false
                            showNonFatalAuthErrorIfNeeded(code, msg)
                        },
                    )
                } else {
                    viewModel.showTransientDialog(TransientDialogState.SetEncryptionKey)
                }
            }

            currentMode == AuthMode.TOKEN_ENCRYPTED -> {
                if (targetMode == AuthMode.APP_LAUNCH && !hasAppLaunchCredential) {
                    viewModel.showTransientDialog(TransientDialogState.ScreenLockRequired)
                } else {
                    viewModel.showTransientDialog(TransientDialogState.DisableEncryptionWarning(targetMode))
                }
            }

            targetMode == AuthMode.APP_LAUNCH -> {
                if (!hasAppLaunchCredential) {
                    viewModel.showTransientDialog(TransientDialogState.ScreenLockRequired)
                    return
                }
                isAuthPromptInProgress = true
                AuthenticationUtil.authenticateAppLaunch(
                    activity = this,
                    onSuccess = {
                        isAuthPromptInProgress = false
                        appSessionManager.prepareAuthenticatedSession()
                        settings.authMode = AuthMode.APP_LAUNCH
                        viewModel.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
                    },
                    onNoDeviceCredential = {
                        isAuthPromptInProgress = false
                        viewModel.showTransientDialog(TransientDialogState.ScreenLockRequired)
                    },
                    onCancelOrError = { code, msg ->
                        isAuthPromptInProgress = false
                        showNonFatalAuthErrorIfNeeded(code, msg)
                    },
                )
            }

            else -> {
                if (!hasAppLaunchCredential) {
                    disableAppLaunchWhenScreenLockMissing()
                    return
                }
                isAuthPromptInProgress = true
                AuthenticationUtil.authenticateAppLaunch(
                    activity = this,
                    onSuccess = {
                        isAuthPromptInProgress = false
                        settings.authMode = AuthMode.NONE
                        viewModel.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
                    },
                    onNoDeviceCredential = {
                        isAuthPromptInProgress = false
                        disableAppLaunchWhenScreenLockMissing()
                    },
                    onCancelOrError = { code, msg ->
                        isAuthPromptInProgress = false
                        showNonFatalAuthErrorIfNeeded(code, msg)
                    },
                )
            }
        }
    }

    private fun showNonFatalAuthErrorIfNeeded(errorCode: Int, errString: CharSequence?) {
        if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
            errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
            errorCode != BiometricPrompt.ERROR_CANCELED &&
            !errString.isNullOrBlank()
        ) {
            Toast.makeText(
                applicationContext,
                "${getString(R.string.authentication_error)} $errString",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun openSecuritySettings() {
        val candidateIntents = listOf(
            Intent(DevicePolicyManager.ACTION_SET_NEW_PASSWORD),
            Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (candidate in candidateIntents) {
            try {
                startActivity(candidate)
                return
            } catch (_: ActivityNotFoundException) {
                // Try next fallback Settings action
            }
        }
        Toast.makeText(applicationContext, R.string.unable_to_authenticate, Toast.LENGTH_SHORT).show()
    }

    private fun disableAppLaunchWhenScreenLockMissing() {
        settings.authMode = AuthMode.NONE
        onAuthCompleted()
        showSnackbar(R.string.app_launch_auth_disabled)
    }

    private fun promptBiometricVaultEncryptionWrap() {
        if (!viewModel.hasPendingVaultBiometricSetup()) return
        if (!AuthenticationUtil.canAuthenticateStrongBiometric(this)) {
            viewModel.fallbackBiometricVaultEncryptionToManual()
            return
        }

        val encryptCipher = try {
            tokenCryptoManager.createBiometricEncryptCipher()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to initialize biometric encryption cipher, falling back to manual key", e)
            viewModel.fallbackBiometricVaultEncryptionToManual()
            return
        }

        isAuthPromptInProgress = true
        AuthenticationUtil.authenticateBiometricCrypto(
            activity = this,
            title = getString(R.string.encrypt_key_with_biometric_title),
            subtitle = getString(R.string.encrypt_key_with_biometric_subtitle),
            negativeButtonText = getString(R.string.use_manual_key_only),
            cipher = encryptCipher,
            onSuccess = { authenticatedCipher ->
                isAuthPromptInProgress = false
                viewModel.completeBiometricWrappedVaultEncryption(authenticatedCipher)
            },
            onFallbackToManual = { _ ->
                isAuthPromptInProgress = false
                viewModel.fallbackBiometricVaultEncryptionToManual()
            },
            onCancel = {
                isAuthPromptInProgress = false
                if (!isChangingConfigurations) {
                    viewModel.cancelPendingBiometricVaultEncryption()
                }
            },
        )
    }

    private fun authenticateAndDisableEncryption(targetMode: AuthMode) {
        if (isAuthPromptInProgress) return
        val canBio = AuthenticationUtil.canAuthenticateStrongBiometric(this)
        val prep = if (canBio) tokenCryptoManager.prepareBiometricDecryptCipher() else null
        val decryptCipher = prep?.cipher

        if (canBio && prep?.status == TokenCryptoManager.BiometricKeyStatus.READY && decryptCipher != null) {
            isAuthPromptInProgress = true
            AuthenticationUtil.authenticateBiometricCrypto(
                activity = this,
                title = getString(R.string.authentication_dialog_title),
                subtitle = getString(R.string.unlock_tokens_biometric_subtitle),
                negativeButtonText = getString(R.string.enter_key_manually),
                cipher = decryptCipher,
                onSuccess = { authenticatedCipher ->
                    isAuthPromptInProgress = false
                    if (tokenCryptoManager.unlockWithBiometricCipher(authenticatedCipher)) {
                        viewModel.performDisableEncryption(targetMode)
                    } else {
                        viewModel.showTransientDialog(TransientDialogState.VerifyKeyToDisableEncryption(targetMode))
                    }
                },
                onFallbackToManual = { _ ->
                    isAuthPromptInProgress = false
                    viewModel.showTransientDialog(TransientDialogState.VerifyKeyToDisableEncryption(targetMode))
                },
                onCancel = {
                    isAuthPromptInProgress = false
                },
            )
        } else {
            viewModel.showTransientDialog(TransientDialogState.VerifyKeyToDisableEncryption(targetMode))
        }
    }

    private fun verifyAuthentication() {
        if (isFinishing || isDestroyed) {
            return
        }
        val activeAuthGate = viewModel.activeAuthGateDialogFlow.value
        val currentMode = tokenCryptoManager.getAuthMode()
        if (currentMode == AuthMode.APP_LAUNCH) {
            val hasAppLaunchCredential = AuthenticationUtil.appLaunchAuthCallbackOverride != null ||
                AuthenticationUtil.hasScreenLock(this)
            if (!hasAppLaunchCredential) {
                viewModel.pendingAppLaunchRetryDialog = false
                viewModel.pendingAppLaunchRetryMessage = null
                if (activeAuthGate is AuthGateDialogState.AppLaunchRetry) {
                    viewModel.dismissAuthGateDialog()
                }
            } else {
                if (activeAuthGate is AuthGateDialogState.AppLaunchNoScreenLock) {
                    viewModel.dismissAuthGateDialog()
                }
                if (viewModel.pendingAppLaunchRetryDialog &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) {
                    val msg = viewModel.pendingAppLaunchRetryMessage
                    viewModel.pendingAppLaunchRetryDialog = false
                    viewModel.pendingAppLaunchRetryMessage = null
                    viewModel.showAuthGateDialog(AuthGateDialogState.AppLaunchRetry(msg))
                    return
                }
            }
        } else {
            viewModel.pendingAppLaunchRetryDialog = false
            viewModel.pendingAppLaunchRetryMessage = null
        }

        if (isAuthPromptInProgress || viewModel.activeAuthGateDialogFlow.value != AuthGateDialogState.None) {
            return
        }

        when (currentMode) {
            AuthMode.NONE -> {
                onAuthCompleted()
            }

            AuthMode.APP_LAUNCH -> {
                isAuthPromptInProgress = true
                AuthenticationUtil.authenticateAppLaunch(
                    activity = this,
                    onSuccess = {
                        isAuthPromptInProgress = false
                        onAuthCompleted()
                    },
                    onNoDeviceCredential = {
                        isAuthPromptInProgress = false
                        viewModel.showAuthGateDialog(AuthGateDialogState.AppLaunchNoScreenLock)
                    },
                    onCancelOrError = { errorCode, errString ->
                        isAuthPromptInProgress = false
                        if (isSessionAuthenticated() || isChangingConfigurations) {
                            return@authenticateAppLaunch
                        }
                        val message = errString?.takeIf {
                            errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                                errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                                errorCode != BiometricPrompt.ERROR_CANCELED &&
                                it.isNotBlank()
                        }?.toString()
                        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            viewModel.pendingAppLaunchRetryDialog = true
                            viewModel.pendingAppLaunchRetryMessage = message
                            return@authenticateAppLaunch
                        }
                        viewModel.showAuthGateDialog(AuthGateDialogState.AppLaunchRetry(message))
                    },
                )
            }

            AuthMode.TOKEN_ENCRYPTED -> {
                verifyTokenEncryptedLaunch()
            }
        }
    }

    private fun verifyTokenEncryptedLaunch() {
        val canBio = AuthenticationUtil.canAuthenticateStrongBiometric(this)
        val prep = tokenCryptoManager.prepareBiometricDecryptCipher()
        val decryptCipher = prep.cipher

        if (canBio && prep.status == TokenCryptoManager.BiometricKeyStatus.READY && decryptCipher != null) {
            isAuthPromptInProgress = true
            AuthenticationUtil.authenticateBiometricCrypto(
                activity = this,
                title = getString(R.string.unlock_tokens_title),
                subtitle = getString(R.string.unlock_tokens_biometric_subtitle),
                negativeButtonText = getString(R.string.enter_key_manually),
                cipher = decryptCipher,
                onSuccess = { authenticatedCipher ->
                    isAuthPromptInProgress = false
                    if (tokenCryptoManager.unlockWithBiometricCipher(authenticatedCipher)) {
                        onAuthCompleted()
                    } else {
                        showManualKeyUnlockDialog(isLaunchGate = true, biometricInvalidated = true)
                    }
                },
                onFallbackToManual = { _ ->
                    isAuthPromptInProgress = false
                    showManualKeyUnlockDialog(isLaunchGate = true, biometricInvalidated = false)
                },
                onCancel = {
                    isAuthPromptInProgress = false
                    if (!isChangingConfigurations) {
                        finish()
                    }
                },
            )
        } else {
            val wasInvalidated = prep.status == TokenCryptoManager.BiometricKeyStatus.INVALIDATED ||
                tokenCryptoManager.wasBiometricInvalidated()
            showManualKeyUnlockDialog(isLaunchGate = true, biometricInvalidated = wasInvalidated)
        }
    }

    private fun showManualKeyUnlockDialog(
        isLaunchGate: Boolean,
        biometricInvalidated: Boolean,
    ) {
        val canOfferBiometric = (!tokenCryptoManager.isBiometricKeyConfigured() || biometricInvalidated) &&
            AuthenticationUtil.canAuthenticateStrongBiometric(this)
        val biometricLabelRes = if (canOfferBiometric) {
            if (biometricInvalidated) R.string.reenable_biometric_unlock else R.string.enable_biometric_unlock
        } else {
            null
        }
        val messageRes = if (biometricInvalidated) {
            R.string.biometric_invalidated_enter_key_message
        } else {
            R.string.enter_encryption_key_to_unlock_message
        }

        viewModel.showAuthGateDialog(
            AuthGateDialogState.ManualKeyUnlock(
                isLaunchGate = isLaunchGate,
                biometricInvalidated = biometricInvalidated,
                canOfferBiometric = canOfferBiometric,
                initialBiometricChecked = settings.enableBiometricUnlock,
                biometricCheckboxLabelRes = biometricLabelRes,
                messageRes = messageRes,
            )
        )
    }

    private fun promptReenableBiometricAfterManualUnlock() {
        val encryptCipher = try {
            tokenCryptoManager.createBiometricEncryptCipher()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to create biometric cipher during re-enable", e)
            tokenCryptoManager.cancelPendingBiometricKeySetup()
            viewModel.clearPendingBiometricReenableFlag()
            onAuthCompleted()
            return
        }

        isAuthPromptInProgress = true
        AuthenticationUtil.authenticateBiometricCrypto(
            activity = this,
            title = getString(R.string.encrypt_key_with_biometric_title),
            subtitle = getString(R.string.encrypt_key_with_biometric_subtitle),
            negativeButtonText = getString(R.string.cancel_text),
            cipher = encryptCipher,
            onSuccess = { authenticatedCipher ->
                isAuthPromptInProgress = false
                try {
                    tokenCryptoManager.saveBiometricEncryptedCurrentKey(authenticatedCipher)
                    showSnackbar(R.string.biometric_unlock_enabled)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed saving re-enabled biometric key", e)
                    tokenCryptoManager.cancelPendingBiometricKeySetup()
                }
                onAuthCompleted()
            },
            onFallbackToManual = { _ ->
                isAuthPromptInProgress = false
                tokenCryptoManager.cancelPendingBiometricKeySetup()
                onAuthCompleted()
            },
            onCancel = {
                isAuthPromptInProgress = false
                if (!isChangingConfigurations) {
                    tokenCryptoManager.cancelPendingBiometricKeySetup()
                    onAuthCompleted()
                }
            },
        )
    }

    private fun onAuthCompleted() {
        viewModel.completeSessionAuthentication()
        processPendingDeepLinkIfAny()
        processPendingDocumentResultIfAny()
    }

    companion object {
        private val TAG = MainActivity::class.java.simpleName
        private const val MAX_DEEP_LINK_URI_LENGTH = 4096
        const val SCREENSHOT_MODE_EXTRA = "screenshot_mode"
        const val SHARE_FROM_PACKAGE_NAME_INTENT_EXTRA = "shareFromPackageName"
        private const val EXTRA_DEEP_LINK_HANDLED = "org.fedorahosted.freeotp.EXTRA_DEEP_LINK_HANDLED"

        internal fun exportBaseFileName(encrypted: Boolean): String {
            return if (encrypted) "freeotp-backup-encrypted" else "freeotp-backup"
        }
    }
}
