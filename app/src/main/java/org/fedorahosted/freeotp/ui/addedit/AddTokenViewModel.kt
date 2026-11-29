package org.fedorahosted.freeotp.ui.addedit

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import org.fedorahosted.freeotp.data.util.Base32String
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenDatabase
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.data.TokenCryptoManager
import org.fedorahosted.freeotp.data.util.CategoryUtil
import org.fedorahosted.freeotp.data.util.TokenImageBackupUtil
import org.fedorahosted.freeotp.util.ImageUtil
import java.security.SecureRandom
import java.util.Locale
import javax.inject.Inject

data class AddTokenUiState(
    val issuer: String = "",
    val label: String = "",
    val secret: String = "",
    val tokenType: OtpTokenType = OtpTokenType.TOTP,
    val digits: Int = 6,
    val algorithm: String = "SHA1",
    val interval: String = "30",
    val counter: String = "0",
    val selectedImagePath: String? = null,
    val knownCategories: List<String> = emptyList(),
    val selectedCategories: List<String> = emptyList(),
    val isSubmitting: Boolean = false,
) {
    val isValid: Boolean
        get() {
            val intervalValid = tokenType != OtpTokenType.TOTP ||
                (interval.toIntOrNull()?.let { it > 0 } == true)
            val counterValid = tokenType != OtpTokenType.HOTP || counter.toLongOrNull() != null
            return label.isNotEmpty() &&
                secret.trimEnd('=').length >= 8 &&
                intervalValid &&
                counterValid &&
                !isSubmitting
        }
}

sealed interface AddTokenSubmitResult {
    data class Success(val insertedTokenId: Long, val addedToken: OtpToken) : AddTokenSubmitResult
    data object VaultLocked : AddTokenSubmitResult
    data class Error(val messageRes: Int) : AddTokenSubmitResult
}

sealed interface AddTokenEvent {
    data class SubmitCompleted(val result: AddTokenSubmitResult) : AddTokenEvent
    data object ImagePickFailed : AddTokenEvent
}

@HiltViewModel
class AddTokenViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val otpTokenDatabase: OtpTokenDatabase,
    private val tokenCryptoManager: TokenCryptoManager,
    private val imageUtil: ImageUtil,
    @param:ApplicationContext private val appContext: Context,
) : ViewModel() {

    // Security invariant: `secret` is intentionally excluded from SavedStateHandle / Bundle IPC
    private val _uiState = MutableStateFlow(
        AddTokenUiState(
            issuer = savedStateHandle[KEY_DRAFT_ISSUER] ?: "",
            label = savedStateHandle[KEY_DRAFT_LABEL] ?: "",
            tokenType = savedStateHandle.get<String>(KEY_DRAFT_TOKEN_TYPE)
                ?.let { raw -> runCatching { OtpTokenType.valueOf(raw) }.getOrNull() }
                ?: OtpTokenType.TOTP,
            digits = savedStateHandle[KEY_DRAFT_DIGITS] ?: 6,
            algorithm = savedStateHandle[KEY_DRAFT_ALGORITHM] ?: "SHA1",
            interval = savedStateHandle[KEY_DRAFT_INTERVAL] ?: "30",
            counter = savedStateHandle[KEY_DRAFT_COUNTER] ?: "0",
            selectedImagePath = TokenImageBackupUtil.resolveSafeTokenImagePath(
                savedStateHandle[KEY_DRAFT_IMAGE_PATH],
                appContext.filesDir,
            ),
            selectedCategories = CategoryUtil.normalizeCategories(
                savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_CATEGORIES)
            ),
        )
    )
    val uiState: StateFlow<AddTokenUiState> = _uiState.asStateFlow()

    private val _events = Channel<AddTokenEvent>(Channel.BUFFERED)
    val events: Flow<AddTokenEvent> = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            val dbCategories = otpTokenDatabase.otpTokenDao().getAllCategories().first()
            _uiState.update { state ->
                val merged = CategoryUtil.normalizeCategories(
                    dbCategories + state.knownCategories + state.selectedCategories
                ).sortedWith(String.CASE_INSENSITIVE_ORDER)
                state.copy(knownCategories = merged)
            }
        }
    }

    private fun persistNonSecretDraft(state: AddTokenUiState) {
        savedStateHandle[KEY_DRAFT_ISSUER] = state.issuer
        savedStateHandle[KEY_DRAFT_LABEL] = state.label
        savedStateHandle[KEY_DRAFT_TOKEN_TYPE] = state.tokenType.name
        savedStateHandle[KEY_DRAFT_DIGITS] = state.digits
        savedStateHandle[KEY_DRAFT_ALGORITHM] = state.algorithm
        savedStateHandle[KEY_DRAFT_INTERVAL] = state.interval
        savedStateHandle[KEY_DRAFT_COUNTER] = state.counter
        savedStateHandle[KEY_DRAFT_IMAGE_PATH] = state.selectedImagePath
        savedStateHandle[KEY_DRAFT_CATEGORIES] = ArrayList(state.selectedCategories)
    }

    private fun clearNonSecretDraft() {
        savedStateHandle.remove<String>(KEY_DRAFT_ISSUER)
        savedStateHandle.remove<String>(KEY_DRAFT_LABEL)
        savedStateHandle.remove<String>(KEY_DRAFT_TOKEN_TYPE)
        savedStateHandle.remove<Int>(KEY_DRAFT_DIGITS)
        savedStateHandle.remove<String>(KEY_DRAFT_ALGORITHM)
        savedStateHandle.remove<String>(KEY_DRAFT_INTERVAL)
        savedStateHandle.remove<String>(KEY_DRAFT_COUNTER)
        savedStateHandle.remove<String>(KEY_DRAFT_IMAGE_PATH)
        savedStateHandle.remove<ArrayList<String>>(KEY_DRAFT_CATEGORIES)
    }

    fun updateIssuer(value: String) {
        _uiState.update {
            val next = it.copy(issuer = value)
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateLabel(value: String) {
        _uiState.update {
            val next = it.copy(label = value)
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateSecret(rawValue: String) {
        val cleaned = normalizeTypedBase32Secret(rawValue)
        _uiState.update { it.copy(secret = cleaned) }
    }

    fun generateRandomSecret() {
        val generated = generateStrongBase32Secret(_uiState.value.algorithm)
        _uiState.update { it.copy(secret = generated) }
    }

    fun updateTokenType(type: OtpTokenType) {
        _uiState.update {
            val next = it.copy(tokenType = type)
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateDigits(digits: Int) {
        _uiState.update {
            val next = it.copy(digits = digits)
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateAlgorithm(algorithm: String) {
        _uiState.update {
            val next = it.copy(algorithm = algorithm)
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateInterval(value: String) {
        _uiState.update {
            val next = it.copy(interval = value.filter { ch -> ch.isDigit() })
            persistNonSecretDraft(next)
            next
        }
    }

    fun updateCounter(value: String) {
        _uiState.update {
            val next = it.copy(counter = value.filter { ch -> ch.isDigit() })
            persistNonSecretDraft(next)
            next
        }
    }

    fun selectBuiltInIcon(iconName: String) {
        val safePath = TokenImageBackupUtil.resolveSafeTokenImagePath(
            TokenImageBackupUtil.toBuiltInImagePath(iconName),
            appContext.filesDir,
        )
        _uiState.update {
            val next = it.copy(selectedImagePath = safePath)
            persistNonSecretDraft(next)
            next
        }
    }

    fun savePickedDeviceImage(sourceUri: Uri, onError: (() -> Unit)? = null) {
        viewModelScope.launch {
            try {
                val savedUri = imageUtil.saveImageUriToFile(sourceUri)
                val safePath = TokenImageBackupUtil.resolveSafeTokenImagePath(
                    savedUri.toString(),
                    appContext.filesDir,
                )
                _uiState.update {
                    val next = it.copy(selectedImagePath = safePath)
                    persistNonSecretDraft(next)
                    next
                }
            } catch (_: Exception) {
                if (onError != null) {
                    onError()
                } else {
                    _events.trySend(AddTokenEvent.ImagePickFailed)
                }
            }
        }
    }

    fun toggleCategory(category: String) {
        _uiState.update { state ->
            val exists = state.selectedCategories.any { it.equals(category, ignoreCase = true) }
            val nextSelected = if (exists) {
                state.selectedCategories.filterNot { it.equals(category, ignoreCase = true) }
            } else {
                state.selectedCategories + category
            }
            val next = state.copy(selectedCategories = nextSelected)
            persistNonSecretDraft(next)
            next
        }
    }

    fun createAndSelectCategory(rawCategory: String) {
        val entered = rawCategory.trim()
        if (entered.isEmpty()) return
        _uiState.update { state ->
            val canonical = state.knownCategories.firstOrNull { it.equals(entered, ignoreCase = true) }
                ?: entered
            val nextKnown = if (state.knownCategories.any { it.equals(canonical, ignoreCase = true) }) {
                state.knownCategories
            } else {
                (state.knownCategories + canonical).sortedWith(String.CASE_INSENSITIVE_ORDER)
            }
            val nextSelected = if (state.selectedCategories.any { it.equals(canonical, ignoreCase = true) }) {
                state.selectedCategories
            } else {
                state.selectedCategories + canonical
            }
            val next = state.copy(
                knownCategories = nextKnown,
                selectedCategories = nextSelected,
            )
            persistNonSecretDraft(next)
            next
        }
    }

    fun submitNewToken(onResult: ((AddTokenSubmitResult) -> Unit)? = null) {
        val current = _uiState.value
        if (!current.isValid) return
        val interval = current.interval.toIntOrNull() ?: return
        if (interval <= 0) return
        val initialCounter = if (current.tokenType == OtpTokenType.HOTP) {
            current.counter.toLongOrNull() ?: return
        } else {
            0L
        }

        val dispatchResult = { result: AddTokenSubmitResult ->
            if (onResult != null) {
                onResult(result)
            } else {
                _events.trySend(AddTokenEvent.SubmitCompleted(result))
            }
        }

        _uiState.update { it.copy(isSubmitting = true) }
        viewModelScope.launch {
            try {
                val (insertedId, token) = withContext(Dispatchers.IO + NonCancellable) {
                    val created = OtpTokenFactory.create(
                        type = current.tokenType,
                        issuer = current.issuer,
                        label = current.label,
                        secret = current.secret,
                        algorithm = current.algorithm.ifBlank { "SHA1" },
                        digits = current.digits,
                        period = interval,
                        initialCounter = initialCounter,
                        imagePath = current.selectedImagePath,
                        categories = current.selectedCategories,
                    )
                    val id = otpTokenDatabase.otpTokenDao().insertAtTop(
                        tokenCryptoManager.encryptTokenForStorage(created)
                    )
                    id to created
                }
                clearNonSecretDraft()
                _uiState.update { it.copy(secret = "") }
                dispatchResult(AddTokenSubmitResult.Success(insertedId, token))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                _uiState.update { it.copy(isSubmitting = false) }
                if (!tokenCryptoManager.isUnlocked()) {
                    dispatchResult(AddTokenSubmitResult.VaultLocked)
                } else {
                    dispatchResult(AddTokenSubmitResult.Error(R.string.invalid_token))
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isSubmitting = false) }
                dispatchResult(AddTokenSubmitResult.Error(R.string.invalid_token_uri_received))
            }
        }
    }

    override fun onCleared() {
        _uiState.update { it.copy(secret = "") }
        super.onCleared()
    }

    companion object {
        private const val KEY_DRAFT_ISSUER = "add_draft_issuer"
        private const val KEY_DRAFT_LABEL = "add_draft_label"
        private const val KEY_DRAFT_TOKEN_TYPE = "add_draft_token_type"
        private const val KEY_DRAFT_DIGITS = "add_draft_digits"
        private const val KEY_DRAFT_ALGORITHM = "add_draft_algorithm"
        private const val KEY_DRAFT_INTERVAL = "add_draft_interval"
        private const val KEY_DRAFT_COUNTER = "add_draft_counter"
        private const val KEY_DRAFT_IMAGE_PATH = "add_draft_image_path"
        private const val KEY_DRAFT_CATEGORIES = "add_draft_categories"

        private val SECURE_RANDOM = SecureRandom()
        internal const val DEFAULT_SECRET_BYTES = 20 // 160 bits (32 Base32 chars) for SHA1 / MD5
        internal const val SHA256_SECRET_BYTES = 32 // 256 bits (52 Base32 chars) for SHA256
        internal const val SHA512_SECRET_BYTES = 64 // 512 bits (103 Base32 chars) for SHA512

        internal fun secretByteLengthForAlgorithm(algorithm: String): Int {
            return when (algorithm.trim().uppercase(Locale.US)) {
                "SHA256" -> SHA256_SECRET_BYTES
                "SHA512" -> SHA512_SECRET_BYTES
                else -> DEFAULT_SECRET_BYTES
            }
        }

        internal fun generateStrongBase32Secret(
            algorithm: String = "SHA1",
            secureRandom: SecureRandom = SECURE_RANDOM,
        ): String {
            val bytes = ByteArray(secretByteLengthForAlgorithm(algorithm))
            return try {
                secureRandom.nextBytes(bytes)
                Base32String.encode(bytes)
            } finally {
                bytes.fill(0)
            }
        }

        internal fun normalizeTypedBase32Secret(raw: String): String {
            if (raw.isEmpty()) return ""
            val filtered = buildString(raw.length) {
                for (ch in raw) {
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '2'..'7' || ch == '=') {
                        append(ch)
                    }
                }
            }
            if (filtered.isEmpty()) return ""
            // Strip non-trailing '=' padding characters (matching legacy AddTokenFragment behavior)
            val result = StringBuilder(filtered.length)
            var haveNonPaddingData = false
            for (i in filtered.length - 1 downTo 0) {
                val ch = filtered[i]
                if (ch != '=') {
                    haveNonPaddingData = true
                    result.append(ch)
                } else if (!haveNonPaddingData) {
                    result.append(ch)
                }
            }
            return result.reverse().toString()
        }
    }
}
