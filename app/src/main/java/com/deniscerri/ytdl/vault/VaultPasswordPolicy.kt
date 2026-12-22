package com.deniscerri.ytdl.vault

object VaultPasswordPolicy {
    const val MIN_LENGTH = 20

    fun special(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(), Character.MATH_SYMBOL.toInt(),
        Character.CURRENCY_SYMBOL.toInt(), Character.MODIFIER_SYMBOL.toInt(),
        Character.OTHER_SYMBOL.toInt() -> true
        else -> false
    }

    // Count Unicode code points, without normalizing or copying a credential to a String.
    fun accepts(chars: CharArray): Boolean {
        var count = 0
        var mask = 0
        var index = 0
        while (index < chars.size) {
            val cp = Character.codePointAt(chars, index)
            index += Character.charCount(cp)
            count++
            mask = mask or when {
                Character.isUpperCase(cp) -> 1
                Character.isLowerCase(cp) -> 2
                Character.isDigit(cp) -> 4
                special(cp) -> 8
                else -> 0
            }
        }
        return count >= MIN_LENGTH && mask == 15
    }
}
