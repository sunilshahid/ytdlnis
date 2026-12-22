package com.deniscerri.ytdl.vault.ui

import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.method.PasswordTransformationMethod
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputLayout
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import android.widget.EditText

internal object VaultUiHelpers {
    fun colorOnReveal(layout: TextInputLayout, field: EditText) {
        val lightText = android.graphics.Color.red(field.currentTextColor) > 128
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
            field.transformationMethod = if (field.transformationMethod == null)
                PasswordTransformationMethod.getInstance() else null
            if (cursor >= 0) field.setSelection(cursor.coerceAtMost(field.length()))
            update()
        }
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
