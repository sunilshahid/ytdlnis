package com.deniscerri.ytdl.vault.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.mutableStateOf
import androidx.core.widget.doAfterTextChanged
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import java.util.Locale

/** Shared by the Compose screens and the existing credential dialogs. Never save the words. */
internal class RecoveryWordGrid(context: Context, private val allowLegacy: Boolean) : LinearLayout(context) {
    private val fields = mutableListOf<EditText>()
    private val numberLabels = mutableListOf<TextView>()
    private val hintLabel = TextView(context).apply { setText(R.string.vault_words_paste) }
    private val message = TextView(context)
    private var normal = message.currentTextColor
    private var invalid = if (android.graphics.Color.red(normal) > 128) 0xffff9292.toInt() else 0xffb3261e.toInt()
    private val valid = mutableStateOf(false)
    val isValid get() = valid.value
    private var updating = false
    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        if (Build.VERSION.SDK_INT >= 26) importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        addView(hintLabel)
        // Match onboarding order: 1–2 in the first row through 11–12 in the last.
        repeat(6) {
            val row = LinearLayout(context)
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            repeat(2) {
                val index = fields.size
                val box = object : EditText(context) {
                    override fun onTextContextMenuItem(id: Int): Boolean {
                        if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) selectAll()
                        return super.onTextContextMenuItem(id)
                    }
                }.apply {
                    isSaveEnabled = false
                    isSaveFromParentEnabled = false
                    background = null
                    contentDescription = context.getString(R.string.vault_word_number, index + 1)
                    textSize = 14f
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setPadding(dp(4), 0, dp(4), 0)
                    setSingleLine()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                        (if (index == 11) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT)
                    setOnEditorActionListener { _, action, _ ->
                        if (action == EditorInfo.IME_ACTION_NEXT && index < 11) fields[index + 1].requestFocus()
                        else false
                    }
                    setOnFocusChangeListener { _, _ -> if (!updating && fields.size == 12) validate() }
                    doAfterTextChanged { if (!updating && it != null) changed(index, it) }
                }
                fields.add(box)
                val numberLabel = TextView(context).apply {
                    text = "${index + 1}."
                    typeface = android.graphics.Typeface.MONOSPACE
                    textSize = 12f
                    alpha = 0.8f
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                numberLabels.add(numberLabel)
                val cell = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    setPadding(dp(8), 0, dp(4), 0)
                    addView(numberLabel)
                    addView(box, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    setOnClickListener {
                        box.requestFocus()
                        box.performClick()
                    }
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                row.addView(cell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
        }
        addView(message)
        validate()
    }

    /** Updates theme-matched colors from Compose MaterialTheme (VA-H27). */
    fun applyColors(normalColor: Int, invalidColor: Int) {
        if (normal == normalColor && invalid == invalidColor) return
        normal = normalColor
        invalid = invalidColor
        hintLabel.setTextColor(normalColor)
        numberLabels.forEach { it.setTextColor(normalColor) }
        validate()
    }

    fun enableInput(value: Boolean) { fields.forEach { it.isEnabled = value } }

    private fun changed(index: Int, input: CharSequence) {
        val raw = CharArray(input.length) { input[it] }
        val words = try { VaultKeyfile.tokenizeChars(raw) } finally { raw.fill('\u0000') }
        val start = if (words.size == fields.size) 0 else index
        updating = true
        try {
            if (start + words.size > fields.size) {
                fields[index].text.clear()
                validate()
                message.setTextColor(invalid)
                message.setText(R.string.vault_words_count)
                return
            }
            if (words.size > 1 || input.any { it.isWhitespace() || it in ",-_;:" }) {
                if (words.isEmpty()) fields[index].text.clear()
                words.forEachIndexed { offset, word -> fields[start + offset].setText(word) }
                fields.getOrNull(start + words.size)?.requestFocus()
            }
        } finally {
            updating = false
        }
        validate()
    }

    fun readChars(): CharArray {
        val result = CharArray(fields.sumOf { it.length() } + fields.size - 1)
        var pos = 0
        fields.forEachIndexed { i, field ->
            if (i > 0) result[pos++] = ' '
            val text = field.text
            android.text.TextUtils.getChars(text, 0, text.length, result, pos)
            pos += text.length
        }
        return result
    }

    fun clearText() {
        updating = true
        try { fields.forEach { it.text.clear() } } finally { updating = false }
        validate()
    }

    private fun validate() {
        var bad = -1
        val complete = fields.all { it.length() > 0 }
        fields.forEachIndexed { i, field ->
            val word = field.text.toString().lowercase(Locale.ROOT)
            val wrong = word.isNotEmpty() && !VaultKeyfile.isRecoveryWord(word, allowLegacy)
            if (wrong && bad < 0) bad = i
            val showError = wrong && (complete || !field.hasFocus())
            field.setTextColor(if (showError) invalid else normal)
            (field.parent as LinearLayout).background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(if (field.hasFocus()) 2 else 1), when {
                    showError -> invalid
                    field.hasFocus() -> normal
                    else -> (normal and 0xffffff) or 0x60000000
                })
            }
        }
        valid.value = if (complete && bad == -1) {
            val chars = readChars()
            try {
                VaultKeyfile.isValidBip39PhraseChars(chars) ||
                    (allowLegacy && VaultKeyfile.recoverFromPhraseChars(chars)?.also { it.fill(0) } != null)
            } finally { chars.fill('\u0000') }
        } else false
        message.setTextColor(if (isValid) normal else invalid)
        message.text = when {
            bad >= 0 && (complete || !fields[bad].hasFocus()) -> context.getString(R.string.vault_words_unknown, bad + 1)
            !complete -> ""
            !isValid -> context.getString(R.string.vault_words_checksum)
            else -> context.getString(R.string.vault_words_valid)
        }
    }
}
