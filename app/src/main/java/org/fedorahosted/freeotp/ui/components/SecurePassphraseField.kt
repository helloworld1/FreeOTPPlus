package org.fedorahosted.freeotp.ui.components

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.isEditable
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onImeAction
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setSelection
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.textSelectionRange
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.R as MaterialR
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.util.AuthenticationUtil

/**
 * In-memory-only [CharArray] holder (typically owned by a `ViewModel`) that preserves an
 * in-progress passphrase and its visibility toggle across configuration changes without ever
 * allocating immutable JVM [String]s or serializing secrets into Android `Bundle` IPC.
 */
@Stable
class PassphraseDraftSlot {
    private val lock = Any()
    private var chars: CharArray = CharArray(0)

    @Volatile
    var isPasswordVisible: Boolean = false

    fun updateFrom(source: CharArray) {
        synchronized(lock) {
            chars.fill('\u0000')
            chars = if (source.isEmpty()) CharArray(0) else source.copyOf()
        }
    }

    fun copyChars(): CharArray {
        synchronized(lock) {
            return if (chars.isEmpty()) CharArray(0) else chars.copyOf()
        }
    }

    fun isEmpty(): Boolean {
        synchronized(lock) {
            return chars.isEmpty()
        }
    }

    fun scrub() {
        synchronized(lock) {
            chars.fill('\u0000')
            chars = CharArray(0)
            isPasswordVisible = false
        }
    }
}

/**
 * Controller for [SecurePassphraseField] that extracts passphrases directly into a [CharArray]
 * from Android's mutable [android.text.Editable] buffer without creating immutable JVM [String]s,
 * and overwrites the buffer with '\u0000' on clear/dispose.
 */
@Stable
class SecurePassphraseController(
    internal val draftSlot: PassphraseDraftSlot? = null,
) {
    internal var layout: TextInputLayout? = null
    internal var editText: TextInputEditText? = null
    internal var suppressDraftSync: Boolean = false

    fun extractCharArray(): CharArray {
        val target = editText
        if (target != null) {
            return AuthenticationUtil.extractCharArray(target)
        }
        return draftSlot?.copyChars() ?: CharArray(0)
    }

    /**
     * Scrubs both any attached [PassphraseDraftSlot] and the underlying [TextInputEditText].
     * Call when a dialog submits, cancels, or locks — as opposed to [scrubViewOnly] during
     * configuration-change view disposal.
     */
    fun scrubAndCancelAutofill() {
        scrubViewOnly(preserveVisibilityInDraft = false)
        draftSlot?.scrub()
    }

    internal fun scrubViewOnly(preserveVisibilityInDraft: Boolean = true) {
        val target = editText ?: return
        val parentLayout = layout
        val scrubAndMask = {
            val previousSuppress = suppressDraftSync
            suppressDraftSync = true
            try {
                if (preserveVisibilityInDraft) {
                    draftSlot?.isPasswordVisible = target.transformationMethod !is PasswordTransformationMethod
                }
                AuthenticationUtil.clearAndCancelAutofill(target.context, target)
                if (target.transformationMethod !is PasswordTransformationMethod) {
                    target.transformationMethod = PasswordTransformationMethod.getInstance()
                    if (parentLayout?.endIconMode == TextInputLayout.END_ICON_PASSWORD_TOGGLE) {
                        parentLayout.endIconMode = TextInputLayout.END_ICON_NONE
                        parentLayout.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
                        target.transformationMethod = PasswordTransformationMethod.getInstance()
                    }
                }
            } finally {
                suppressDraftSync = previousSuppress
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            scrubAndMask()
        } else {
            Handler(Looper.getMainLooper()).post(scrubAndMask)
        }
    }

    internal fun replaceTextForTesting(text: CharSequence) {
        val target = editText
        if (target != null) {
            target.setText(text)
        } else if (draftSlot != null) {
            val temp = CharArray(text.length) { idx -> text[idx] }
            try {
                draftSlot.updateFrom(temp)
            } finally {
                temp.fill('\u0000')
            }
        }
    }
}

@Composable
fun rememberSecurePassphraseController(
    draftSlot: PassphraseDraftSlot? = null,
): SecurePassphraseController {
    return remember(draftSlot) { SecurePassphraseController(draftSlot) }
}

/**
 * Zero-[String] Material 3 password input backed by [TextInputLayout] + [TextInputEditText].
 *
 * - Real user typing mutates [android.text.Editable] in-place with `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`
 *   and `IME_FLAG_NO_PERSONALIZED_LEARNING` (never allocating heap [String] snapshots per keystroke).
 * - Exposes Compose `setText` semantics (without exposing plaintext in `editableText`) so
 *   `ComposeTestRule.onNodeWithTag(...).performTextReplacement(...)` works deterministically in UI tests.
 * - Automatically scrubs the [android.text.Editable] buffer with '\u0000' and cancels autofill on disposal.
 */
@Composable
fun SecurePassphraseField(
    controller: SecurePassphraseController,
    hint: String,
    modifier: Modifier = Modifier,
    errorMessage: String? = null,
    errorTestTag: String = UiTestTags.SECURE_KEY_ERROR,
    imeAction: Int = EditorInfo.IME_ACTION_DONE,
    enabled: Boolean = true,
    testTag: String = UiTestTags.SECURE_KEY_INPUT,
    onTextChanged: () -> Unit = {},
    onImeAction: () -> Unit = {},
) {
    val onSurfaceArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    val onSurfaceVariantArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val primaryArgb = MaterialTheme.colorScheme.primary.toArgb()
    val outlineArgb = MaterialTheme.colorScheme.outline.toArgb()
    val errorArgb = MaterialTheme.colorScheme.error.toArgb()
    val noPersonalizedLearningFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    } else {
        0
    }

    var isFocused by remember { mutableStateOf(false) }

    DisposableEffect(controller) {
        onDispose {
            controller.scrubViewOnly()
            controller.editText = null
            controller.layout = null
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
                .semantics {
                    password()
                    isEditable = enabled
                    editableText = AnnotatedString("")
                    textSelectionRange = TextRange.Zero
                    focused = isFocused
                    if (!enabled) {
                        disabled()
                    }
                    onClick {
                        controller.editText?.requestFocus()
                        isFocused = true
                        true
                    }
                    requestFocus {
                        controller.editText?.requestFocus()
                        isFocused = true
                        true
                    }
                    setText { annotated ->
                        controller.replaceTextForTesting(annotated.text)
                        true
                    }
                    insertTextAtCursor { annotated ->
                        val editable = controller.editText?.text
                        if (editable != null) {
                            editable.append(annotated.text)
                        } else {
                            controller.replaceTextForTesting(annotated.text)
                        }
                        true
                    }
                    setSelection { _, _, _ ->
                        true
                    }
                    onImeAction(ImeAction.Done) {
                        onImeAction()
                        true
                    }
                },
            factory = { ctx ->
                val themedContext = ContextThemeWrapper(ctx, R.style.AppTheme)
                val layout = TextInputLayout(
                    themedContext,
                    null,
                    MaterialR.attr.textInputOutlinedStyle,
                ).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                    typeface = android.graphics.Typeface.DEFAULT
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ViewCompat.setImportantForAutofill(
                            this,
                            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
                        )
                    }
                }

                val input = TextInputEditText(layout.context).apply {
                    id = View.generateViewId()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    // Set single-line before inputType/transformationMethod because
                    // TextView.setSingleLine(true) replaces transformationMethod with SingleLineTransformationMethod.
                    isSingleLine = true
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    typeface = android.graphics.Typeface.DEFAULT
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    transformationMethod = PasswordTransformationMethod.getInstance()
                    imeOptions = imeAction or noPersonalizedLearningFlag
                    isSaveEnabled = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ViewCompat.setImportantForAutofill(
                            this,
                            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
                        )
                    }
                    doAfterTextChanged {
                        if (!controller.suppressDraftSync) {
                            controller.draftSlot?.let { slot ->
                                val snapshot = AuthenticationUtil.extractCharArray(this)
                                try {
                                    slot.updateFrom(snapshot)
                                } finally {
                                    snapshot.fill('\u0000')
                                }
                            }
                            onTextChanged()
                        }
                    }
                    setOnFocusChangeListener { _, hasFocus ->
                        isFocused = hasFocus
                    }
                    setOnEditorActionListener { _, actionId, _ ->
                        if (actionId == imeAction || actionId == EditorInfo.IME_ACTION_DONE) {
                            onImeAction()
                            true
                        } else {
                            false
                        }
                    }
                }

                layout.addView(input)
                layout.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
                input.transformationMethod = PasswordTransformationMethod.getInstance()
                if (controller.draftSlot?.isPasswordVisible == true) {
                    input.transformationMethod = null
                    layout.findViewById<View>(MaterialR.id.text_input_end_icon)?.isActivated = true
                }
                controller.draftSlot?.let { slot ->
                    val restored = slot.copyChars()
                    if (restored.isNotEmpty()) {
                        controller.suppressDraftSync = true
                        try {
                            input.setText(restored, 0, restored.size)
                            input.setSelection(restored.size)
                        } finally {
                            restored.fill('\u0000')
                            controller.suppressDraftSync = false
                        }
                    }
                }
                controller.layout = layout
                controller.editText = input
                layout
            },
            update = { layout ->
                layout.hint = hint
                layout.isEnabled = enabled
                val strokeColor = if (errorMessage != null) errorArgb else primaryArgb
                layout.boxStrokeColor = strokeColor
                layout.setEndIconTintList(android.content.res.ColorStateList.valueOf(onSurfaceVariantArgb))
                layout.defaultHintTextColor = android.content.res.ColorStateList.valueOf(
                    if (errorMessage != null) errorArgb else outlineArgb
                )
                val input = controller.editText
                input?.isEnabled = enabled
                input?.setTextColor(onSurfaceArgb)
                input?.imeOptions = imeAction or noPersonalizedLearningFlag
            },
        )

        if (!errorMessage.isNullOrBlank()) {
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(start = 16.dp, top = 4.dp, end = 16.dp)
                    .testTag(errorTestTag),
            )
        }
    }
}
