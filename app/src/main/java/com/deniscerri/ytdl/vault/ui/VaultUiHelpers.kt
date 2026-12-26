package com.deniscerri.ytdl.vault.ui

import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Checkable
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import com.google.android.material.textfield.TextInputLayout

internal object VaultUiHelpers {
    /**
     * Hardens sensitive XML/dialog EditTexts against state-saving, IME personalized learning,
     * and landscape fullscreen extract UI (VA-M21).
     */
    fun hardenSensitiveEditText(editText: EditText) {
        editText.isSaveEnabled = false
        editText.isSaveFromParentEnabled = false
        editText.imeOptions = editText.imeOptions or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }

    fun colorOnReveal(layout: TextInputLayout, field: EditText) {
        hardenSensitiveEditText(field)
        val lightText = android.graphics.Color.red(field.currentTextColor) > 128
        fun syncIconState(revealed: Boolean) {
            val endIcon = layout.findViewById<View>(com.google.android.material.R.id.text_input_end_icon)
            (endIcon as? Checkable)?.isChecked = revealed
            layout.refreshEndIconDrawableState()
        }
        fun update() {
            val text = field.text
            text.getSpans(0, text.length, ForegroundColorSpan::class.java).forEach { text.removeSpan(it) }
            if (field.transformationMethod != null) return
            var i = 0
            while (i < text.length) {
                val cp = Character.codePointAt(text, i)
                val next = i + Character.charCount(cp)
                val color = when {
                    Character.isDigit(cp) -> if (lightText) 0xffff9595 else 0xffb42318
                    VaultPasswordPolicy.special(cp) -> if (lightText) 0xff75e59a else 0xff08733c
                    else -> null
                }
                if (color != null) text.setSpan(ForegroundColorSpan(color.toInt()), i, next,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                i = next
            }
        }
        field.doAfterTextChanged { update() }
        layout.setEndIconOnClickListener {
            val cursor = field.selectionEnd
            val nowRevealed = field.transformationMethod != null
            field.transformationMethod = if (nowRevealed) null else PasswordTransformationMethod.getInstance()
            syncIconState(nowRevealed)
            if (cursor >= 0) field.setSelection(cursor.coerceAtMost(field.length()))
            update()
        }
    }

    /** Copies characters from an [EditText] into a fresh [CharArray] without clearing the field. */
    fun readChars(editText: EditText): CharArray {
        val editable = editText.text ?: return CharArray(0)
        val len = editable.length
        val chars = CharArray(len)
        TextUtils.getChars(editable, 0, len, chars, 0)
        return chars
    }

    /**
     * Copies characters from an [EditText] directly into a fresh [CharArray] and clears the
     * widget's editable buffer so sensitive passphrases never linger in an immutable `String`.
     */
    fun readCharsAndClear(editText: EditText): CharArray {
        val editable = editText.text ?: return CharArray(0)
        val len = editable.length
        val chars = CharArray(len)
        TextUtils.getChars(editable, 0, len, chars, 0)
        editable.clear()
        return chars
    }
}
