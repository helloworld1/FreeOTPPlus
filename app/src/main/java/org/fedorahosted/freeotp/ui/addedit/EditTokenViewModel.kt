package org.fedorahosted.freeotp.ui.addedit

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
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
import org.fedorahosted.freeotp.data.OtpToken
import org.fedorahosted.freeotp.data.OtpTokenDatabase
import org.fedorahosted.freeotp.data.util.CategoryUtil
import org.fedorahosted.freeotp.data.util.TokenImageBackupUtil
import org.fedorahosted.freeotp.util.ImageUtil
import java.util.Locale
import javax.inject.Inject

sealed interface EditTokenEvent {
    data object Saved : EditTokenEvent
    data object ImagePickFailed : EditTokenEvent
}

data class EditTokenUiState(
    val loadedTokenId: Long? = null,
    val storedToken: OtpToken? = null,
    val tokenMissing: Boolean = false,
    val initialIssuer: String = "",
    val initialLabel: String = "",
    val initialCategories: List<String> = emptyList(),
    val initialImagePath: String? = null,
    val issuer: String = "",
    val label: String = "",
    val displayedImagePath: String? = null,
    val knownCategories: List<String> = emptyList(),
    val selectedCategories: List<String> = emptyList(),
    val isSaving: Boolean = false,
    // Security invariant: kept strictly in ViewModel memory (never written to SavedStateHandle / Bundle)
    val revealedSecret: String? = null,
) {
    val isLoaded: Boolean
        get() = storedToken != null

    val hasChanges: Boolean
        get() {
            if (!isLoaded) return false
            return label != initialLabel ||
                issuer != initialIssuer ||
                categoriesDiffer(selectedCategories, initialCategories) ||
                displayedImagePath != initialImagePath
        }

    val canSave: Boolean
        get() = isLoaded && label.isNotEmpty() && hasChanges && !isSaving

    val canRestore: Boolean
        get() = isLoaded && hasChanges && !isSaving

    companion object {
        private fun categoriesDiffer(first: List<String>, second: List<String>): Boolean {
            val setA = CategoryUtil.normalizeCategories(first).map { it.lowercase(Locale.ROOT) }.toSet()
            val setB = CategoryUtil.normalizeCategories(second).map { it.lowercase(Locale.ROOT) }.toSet()
            return setA != setB
        }
    }
}

@HiltViewModel
class EditTokenViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val otpTokenDatabase: OtpTokenDatabase,
    private val imageUtil: ImageUtil,
    @param:ApplicationContext private val appContext: Context,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditTokenUiState())
    val uiState: StateFlow<EditTokenUiState> = _uiState.asStateFlow()

    private val _events = Channel<EditTokenEvent>(Channel.BUFFERED)
    val events: Flow<EditTokenEvent> = _events.receiveAsFlow()

    fun loadTokenIfNeeded(tokenId: Long) {
        if (tokenId == 0L) {
            _uiState.update { it.copy(tokenMissing = true) }
            return
        }
        if (_uiState.value.loadedTokenId == tokenId) {
            return
        }
        _uiState.update { it.copy(loadedTokenId = tokenId, revealedSecret = null) }
        viewModelScope.launch {
            val token = otpTokenDatabase.otpTokenDao().get(tokenId).first()
            if (token == null) {
                _uiState.update { it.copy(tokenMissing = true) }
                return@launch
            }
            val dbCategories = otpTokenDatabase.otpTokenDao().getAllCategories().first()
            val normalizedInitialCategories = CategoryUtil.normalizeCategories(token.categories)
            val safeImagePath = TokenImageBackupUtil.resolveSafeTokenImagePath(
                token.imagePath,
                appContext.filesDir,
            )

            val hasSavedDraft = savedStateHandle.get<Long>(KEY_DRAFT_TOKEN_ID) == tokenId
            val restoredIssuer = if (hasSavedDraft) {
                savedStateHandle[KEY_DRAFT_ISSUER] ?: (token.issuer ?: "")
            } else {
                token.issuer ?: ""
            }
            val restoredLabel = if (hasSavedDraft) {
                savedStateHandle[KEY_DRAFT_LABEL] ?: token.label
            } else {
                token.label
            }
            val restoredRawCategories = if (hasSavedDraft) {
                savedStateHandle.get<ArrayList<String>>(KEY_DRAFT_CATEGORIES) ?: normalizedInitialCategories
            } else {
                normalizedInitialCategories
            }
            val mergedKnown = CategoryUtil.normalizeCategories(
                dbCategories + normalizedInitialCategories + restoredRawCategories
            ).sortedWith(String.CASE_INSENSITIVE_ORDER)
            val canonicalInitial = normalizedInitialCategories.map { sel ->
                mergedKnown.firstOrNull { it.equals(sel, ignoreCase = true) } ?: sel
            }
            val canonicalSelected = CategoryUtil.normalizeCategories(restoredRawCategories).map { sel ->
                mergedKnown.firstOrNull { it.equals(sel, ignoreCase = true) } ?: sel
            }
            val restoredImagePath = if (hasSavedDraft && savedStateHandle.contains(KEY_DRAFT_HAS_IMAGE_OVERRIDE)) {
                TokenImageBackupUtil.resolveSafeTokenImagePath(
                    savedStateHandle[KEY_DRAFT_IMAGE_PATH],
                    appContext.filesDir,
                )
            } else {
                safeImagePath
            }

            _uiState.update { previous ->
                EditTokenUiState(
                    loadedTokenId = tokenId,
                    storedToken = token,
                    tokenMissing = false,
                    initialIssuer = token.issuer ?: "",
                    initialLabel = token.label,
                    initialCategories = canonicalInitial,
                    initialImagePath = safeImagePath,
                    issuer = restoredIssuer,
                    label = restoredLabel,
                    displayedImagePath = restoredImagePath,
                    knownCategories = mergedKnown,
                    selectedCategories = canonicalSelected,
                    isSaving = false,
                    revealedSecret = if (previous.loadedTokenId == tokenId) previous.revealedSecret else null,
                )
            }
        }
    }

    private fun persistDraftState(state: EditTokenUiState) {
        val tokenId = state.loadedTokenId ?: return
        savedStateHandle[KEY_DRAFT_TOKEN_ID] = tokenId
        savedStateHandle[KEY_DRAFT_ISSUER] = state.issuer
        savedStateHandle[KEY_DRAFT_LABEL] = state.label
        savedStateHandle[KEY_DRAFT_CATEGORIES] = ArrayList(state.selectedCategories)
        savedStateHandle[KEY_DRAFT_HAS_IMAGE_OVERRIDE] = true
        savedStateHandle[KEY_DRAFT_IMAGE_PATH] = state.displayedImagePath
    }

    private fun clearSavedDraftState() {
        savedStateHandle.remove<Long>(KEY_DRAFT_TOKEN_ID)
        savedStateHandle.remove<String>(KEY_DRAFT_ISSUER)
        savedStateHandle.remove<String>(KEY_DRAFT_LABEL)
        savedStateHandle.remove<ArrayList<String>>(KEY_DRAFT_CATEGORIES)
        savedStateHandle.remove<Boolean>(KEY_DRAFT_HAS_IMAGE_OVERRIDE)
        savedStateHandle.remove<String>(KEY_DRAFT_IMAGE_PATH)
    }

    fun setRevealedSecret(secret: String?) {
        _uiState.update { it.copy(revealedSecret = secret) }
    }

    fun updateIssuer(value: String) {
        _uiState.update {
            val next = it.copy(issuer = value)
            persistDraftState(next)
            next
        }
    }

    fun updateLabel(value: String) {
        _uiState.update {
            val next = it.copy(label = value)
            persistDraftState(next)
            next
        }
    }

    fun selectBuiltInIcon(iconName: String) {
        val safePath = TokenImageBackupUtil.resolveSafeTokenImagePath(
            TokenImageBackupUtil.toBuiltInImagePath(iconName),
            appContext.filesDir,
        )
        _uiState.update {
            val next = it.copy(displayedImagePath = safePath)
            persistDraftState(next)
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
                    val next = it.copy(displayedImagePath = safePath)
                    persistDraftState(next)
                    next
                }
            } catch (_: Exception) {
                if (onError != null) {
                    onError()
                } else {
                    _events.trySend(EditTokenEvent.ImagePickFailed)
                }
            }
        }
    }

    fun removeTokenImage() {
        _uiState.update {
            val next = it.copy(displayedImagePath = null)
            persistDraftState(next)
            next
        }
    }

    fun restoreDefaults() {
        clearSavedDraftState()
        _uiState.update { state ->
            state.copy(
                issuer = state.initialIssuer,
                label = state.initialLabel,
                displayedImagePath = state.initialImagePath,
                selectedCategories = state.initialCategories,
            )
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
            persistDraftState(next)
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
            persistDraftState(next)
            next
        }
    }

    fun saveTokenChanges(onSaved: (() -> Unit)? = null) {
        val current = _uiState.value
        val tokenId = current.loadedTokenId ?: return
        if (!current.canSave) return

        _uiState.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            withContext(Dispatchers.IO + NonCancellable) {
                val latest = otpTokenDatabase.otpTokenDao().get(tokenId).first()
                if (latest != null) {
                    val updated = latest.copy(
                        issuer = current.issuer.takeIf { it.isNotBlank() },
                        label = current.label,
                        categories = current.selectedCategories,
                        imagePath = current.displayedImagePath,
                    )
                    otpTokenDatabase.otpTokenDao().update(updated)
                }
            }
            clearSavedDraftState()
            if (onSaved != null) {
                onSaved()
            } else {
                _events.trySend(EditTokenEvent.Saved)
            }
        }
    }

    override fun onCleared() {
        _uiState.update { it.copy(revealedSecret = null) }
        super.onCleared()
    }

    companion object {
        private const val KEY_DRAFT_TOKEN_ID = "edit_draft_token_id"
        private const val KEY_DRAFT_ISSUER = "edit_draft_issuer"
        private const val KEY_DRAFT_LABEL = "edit_draft_label"
        private const val KEY_DRAFT_CATEGORIES = "edit_draft_categories"
        private const val KEY_DRAFT_HAS_IMAGE_OVERRIDE = "edit_draft_has_image_override"
        private const val KEY_DRAFT_IMAGE_PATH = "edit_draft_image_path"
    }
}
