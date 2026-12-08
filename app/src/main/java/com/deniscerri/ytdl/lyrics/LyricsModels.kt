package com.deniscerri.ytdl.lyrics

enum class LyricsFormat {
    PLAIN,
    LRC,
    LRC_A2,
    SPL,
    TTML,
    YRC,
    QRC,
    ASS,
    SYLT,
    VTT,
    SRT;

    val isSynchronized: Boolean get() = this != PLAIN
}

enum class LyricsSource {
    EMBEDDED,
    SIDECAR,
    CACHE,
    LRCLIB,
    ONLINE,
    USER
}

data class LyricsWord(
    val text: String,
    val startMs: Long?,
    val endMs: Long? = null,
    val hasTrailingSpace: Boolean = true
) {
    val isSynchronized: Boolean get() = startMs != null
}

data class LyricsLine(
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val words: List<LyricsWord> = emptyList(),
    val translation: String? = null,
    val romanization: String? = null,
    val agentId: String? = null,
    val isBackground: Boolean = false
) {
    val isSynchronized: Boolean get() = startMs != null

    /**
     * True only when the line genuinely carries per-word timings: at least 2 timed words with
     * at least 2 distinct start timestamps (prevents single-span TTML / plain ASS false positives
     * while tolerating an untimed lead-in/punctuation token).
     */
    val hasWordTimings: Boolean
        get() {
            if (words.size < 2) return false
            var timedCount = 0
            var firstStart = Long.MIN_VALUE
            var hasDistinctStart = false
            for (w in words) {
                val s = w.startMs ?: continue
                timedCount++
                if (firstStart == Long.MIN_VALUE) {
                    firstStart = s
                } else if (s != firstStart) {
                    hasDistinctStart = true
                }
            }
            return timedCount >= 2 && hasDistinctStart
        }
}

data class LyricsDocument(
    val mediaId: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val lines: List<LyricsLine>,
    val source: LyricsSource,
    val format: LyricsFormat,
    val raw: String,
    val providerId: String? = null,
    val providerName: String? = null,
    val offsetMs: Long = 0L
) {
    val isSynced: Boolean get() = lines.any { it.isSynchronized }

    /**
     * Requires a meaningful portion of synced lines (at least 35% or >= 3 multi-word timed lines)
     * so a single stray tag in a 50-line file never falsely marks the whole song as "Word synced".
     */
    val hasWordTimings: Boolean
        get() {
            val syncedLines = lines.filter { it.isSynchronized && it.text.isNotBlank() }
            if (syncedLines.isEmpty()) return false
            val wordTimedCount = syncedLines.count { it.hasWordTimings }
            if (wordTimedCount == 0) return false
            val minNeeded = minOf(3, syncedLines.size)
            return wordTimedCount >= minNeeded && (wordTimedCount * 100 >= syncedLines.size * 35)
        }

    /** Index of the last line whose start is <= the position, or -1 before the first line. */
    fun activeLineIndex(positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        val shifted = positionMs - offsetMs
        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val start = lines[mid].startMs
            if (start == null) {
                low = mid + 1
            } else if (start <= shifted) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    fun activeLine(positionMs: Long): LyricsLine? = lines.getOrNull(activeLineIndex(positionMs))

    /** Progress through the active line in the 0..1 range. */
    fun lineProgress(positionMs: Long): Float {
        val index = activeLineIndex(positionMs)
        val line = lines.getOrNull(index) ?: return 0f
        val start = line.startMs ?: return 0f
        val end = estimateLineSingingEndMs(index)
        val shifted = positionMs - offsetMs
        if (end <= start) return 1f
        return ((shifted - start).toFloat() / (end - start)).coerceIn(0f, 1f)
    }

    /** Progress of a word in the 0..1 range, falling back cleanly to [nextWord] or [lineEndMs]. */
    fun wordProgress(word: LyricsWord, nextWord: LyricsWord?, positionMs: Long, lineEndMs: Long? = null): Float? {
        val start = word.startMs ?: return null
        val end = word.endMs ?: nextWord?.startMs ?: lineEndMs ?: (start + 450L)
        return effectiveWordProgress(start, end, positionMs)
    }

    /**
     * Estimates the natural vocal end timestamp of [lineIndex] without stretching short
     * lines across multi-second instrumental interludes.
     */
    fun estimateLineSingingEndMs(lineIndex: Int): Long {
        val line = lines.getOrNull(lineIndex) ?: return 0L
        val start = line.startMs ?: return 0L
        val nextStart = lines.getOrNull(lineIndex + 1)?.startMs?.takeIf { it > start }

        val explicitEnd = line.endMs?.takeIf { it > start }
        if (explicitEnd != null) {
            return if (nextStart != null) minOf(explicitEnd, nextStart) else explicitEnd
        }

        if (line.hasWordTimings) {
            val lastWord = line.words.lastOrNull()
            val timedEnd = lastWord?.endMs ?: lastWord?.startMs?.plus(480L)
            if (timedEnd != null && timedEnd > start) {
                return if (nextStart != null) minOf(timedEnd, nextStart) else timedEnd
            }
        }

        val tokens = tokenizeForEstimation(line.text)
        val totalSyllables = tokens.sumOf { countEstimatedSyllables(it).toDouble() }.coerceAtLeast(1.0)
        val punctPauseMs = tokens.sumOf { trailingPunctuationPauseMs(it) }
        val naturalMs = (totalSyllables * 410.0 + punctPauseMs).toLong()
            .coerceIn(maxOf(1_050L, tokens.size * 260L), maxOf(4_200L, (totalSyllables * 680.0).toLong() + punctPauseMs))

        return if (nextStart != null) {
            val gap = nextStart - start
            val breathRoomMs = if (gap >= naturalMs + 220L) 150L else 0L
            // When the musical gap to the next line is moderate (up to 1.45x naturalMs), let the
            // active line pace across ~92% of the phrase rather than rushing Row 0 too early.
            val targetMs = if (gap <= (naturalMs * 1.45).toLong()) {
                (gap - breathRoomMs).coerceAtLeast(minOf(gap, 240L))
            } else {
                minOf(gap - breathRoomMs, naturalMs).coerceAtLeast(minOf(gap, 240L))
            }
            start + targetMs
        } else {
            start + naturalMs
        }
    }

    /**
     * Derives deterministic, musical per-word intervals when a line lacks explicit word timestamps.
     * Combines phonetic syllable density, elongated vowels, function-word briskness, trailing
     * punctuation breath pauses, and phrase-ending sustain. Never flips [hasWordTimings].
     */
    fun approximateWordsForLine(lineIndex: Int): List<LyricsWord> {
        val line = lines.getOrNull(lineIndex) ?: return emptyList()
        if (line.hasWordTimings) return line.words
        val lineStart = line.startMs ?: return emptyList()
        val hasSpaces = line.text.any { it.isWhitespace() }
        val tokens = tokenizeForEstimation(line.text)
        if (tokens.isEmpty()) return emptyList()

        val lineEnd = estimateLineSingingEndMs(lineIndex)
        val totalDuration = (lineEnd - lineStart).coerceAtLeast(tokens.size * 40L)

        val weights = tokens.mapIndexed { idx, token ->
            musicalWordWeight(token = token, isLastWord = idx == tokens.lastIndex)
        }
        val totalWeight = weights.sum().coerceAtLeast(0.01f)

        var accumulatedWeight = 0f
        val result = ArrayList<LyricsWord>(tokens.size)
        tokens.forEachIndexed { idx, token ->
            val wStart = lineStart + ((totalDuration * accumulatedWeight) / totalWeight).toLong()
            accumulatedWeight += weights[idx]
            val wEnd = if (idx == tokens.lastIndex) {
                lineEnd.coerceAtLeast(wStart + 1L)
            } else {
                (lineStart + ((totalDuration * accumulatedWeight) / totalWeight).toLong()).coerceAtLeast(wStart + 1L)
            }
            val trailingSpace = hasSpaces || (idx < tokens.lastIndex && isAsciiOrLatin(token.lastOrNull()))
            result.add(
                LyricsWord(
                    text = token,
                    startMs = wStart,
                    endMs = wEnd,
                    hasTrailingSpace = trailingSpace
                )
            )
        }
        return result
    }

    /**
     * Returns whether [positionMs] falls into a genuine instrumental break after the active line's
     * singing has ended. Requires a real multi-second musical interlude so short breath pauses
     * between verses never trigger the dots indicator.
     */
    fun isInstrumentalBreak(positionMs: Long): Boolean {
        val index = activeLineIndex(positionMs)
        val line = lines.getOrNull(index) ?: return false
        val start = line.startMs ?: return false
        val nextStart = lines.getOrNull(index + 1)?.startMs?.takeIf { it > start } ?: return false
        val singingEnd = estimateLineSingingEndMs(index)
        val hasExplicitEnd = line.endMs != null || line.hasWordTimings
        val minSilenceGapMs = if (hasExplicitEnd) 5_000L else 6_000L
        val silenceGapMs = nextStart - singingEnd
        if (silenceGapMs < minSilenceGapMs) return false
        if (!hasExplicitEnd && (nextStart - start) < 8_500L) return false

        val shifted = positionMs - offsetMs
        val entryMs = singingEnd + 500L
        val exitMs = nextStart - 350L
        return entryMs < exitMs && shifted in entryMs until exitMs
    }

    fun effectiveWordProgress(startMs: Long?, endMs: Long?, positionMs: Long): Float? {
        val s = startMs ?: return null
        val shifted = positionMs - offsetMs
        if (shifted < s) return 0f
        val e = endMs ?: return if (shifted >= s) 1f else 0f
        if (e <= s) return if (shifted >= s) 1f else 0f
        if (shifted >= e) return 1f
        val span = (e - s).coerceAtLeast(1L)
        return ((shifted - s).toFloat() / span).coerceIn(0f, 1f)
    }

    fun withOffset(offsetMs: Long): LyricsDocument = copy(offsetMs = offsetMs)

    private fun tokenizeForEstimation(text: String): List<String> {
        val spaceTokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (spaceTokens.size != 1) return spaceTokens
        val single = spaceTokens[0]
        // Split unspaced CJK / Japanese / Korean lines into crisp 2-char beat clusters
        if (single.length >= 4 && single.any { isCjkOrKanaOrHangul(it) }) {
            val out = ArrayList<String>((single.length + 1) / 2)
            var i = 0
            while (i < single.length) {
                val end = minOf(single.length, i + 2)
                out.add(single.substring(i, end))
                i = end
            }
            return out
        }
        return spaceTokens
    }

    private fun musicalWordWeight(token: String, isLastWord: Boolean): Float {
        val clean = token.trim().lowercase()
        val syllables = countEstimatedSyllables(clean).toFloat()
        val letterCount = clean.count { it.isLetterOrDigit() }.coerceAtLeast(1)
        val repeatedVowels = countRepeatedVowels(clean)

        var weight = syllables * 1.15f + letterCount * 0.22f + repeatedVowels * 0.55f
        if (clean.trimEnd(',', '.', '!', '?', ';', ':', '"', '\'', ')', ']') in BRISK_FUNCTION_WORDS) {
            weight *= 0.72f
        }
        weight += when {
            clean.endsWith("...") || clean.endsWith("…") || clean.endsWith("?") || clean.endsWith("!") || clean.endsWith(".") -> 1.85f
            clean.endsWith(",") || clean.endsWith(";") || clean.endsWith(":") || clean.endsWith("—") || clean.endsWith("-") -> 1.15f
            else -> 0f
        }
        if (isLastWord) {
            weight *= 1.25f
        }
        return weight.coerceAtLeast(0.55f)
    }

    private fun countEstimatedSyllables(token: String): Int {
        var cjkCount = 0
        var indicAksharas = 0
        var latinVowelGroups = 0
        var prevVowel = false
        var prevWasVirama = false
        for (ch in token) {
            val code = ch.code
            if (isCjkOrKanaOrHangul(ch)) {
                cjkCount++
                prevVowel = false
                prevWasVirama = false
            } else if (code in 0x0900..0x0D7F) {
                prevVowel = false
                if (isIndicVirama(code)) {
                    // Conjunct joiner (halant): merges next consonant into the current syllable (क + ् + ष = 1)
                    prevWasVirama = true
                } else if (isIndicCombiningMark(code)) {
                    // Matras / anusvara / chandrabindu / nukta modify the current syllable without adding one
                    prevWasVirama = false
                } else if (Character.isLetter(ch)) {
                    if (!prevWasVirama) indicAksharas++
                    prevWasVirama = false
                } else {
                    prevWasVirama = false
                }
            } else {
                prevWasVirama = false
                val isVowel = ch in "aeiouyàáâãäåæèéêëìíîïòóôõöøùúûüýÿ"
                if (isVowel && !prevVowel) latinVowelGroups++
                prevVowel = isVowel
            }
        }
        val nonLatin = cjkCount + indicAksharas
        if (nonLatin > 0) return nonLatin + latinVowelGroups
        if (latinVowelGroups > 0) return latinVowelGroups
        return (token.count { it.isLetterOrDigit() } / 3).coerceAtLeast(1)
    }

    private fun isIndicVirama(code: Int): Boolean =
        code == 0x094D || code == 0x09CD || code == 0x0A4D || code == 0x0ACD ||
            code == 0x0B4D || code == 0x0BCD || code == 0x0C4D || code == 0x0CCD || code == 0x0D4D

    private fun isIndicCombiningMark(code: Int): Boolean {
        val offset = code and 0x7F
        // Across Devanagari, Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu, Kannada, Malayalam blocks,
        // offsets 0x00..0x03 (chandrabindu/anusvara/visarga), 0x3A..0x4F (matras/nukta/virama),
        // 0x51..0x57 (stress/length marks), 0x62..0x63 (vocalic vowel signs) are combining marks.
        return offset in 0x00..0x03 ||
            offset in 0x3A..0x4F ||
            offset in 0x51..0x57 ||
            offset in 0x62..0x63
    }

    private fun countRepeatedVowels(token: String): Int {
        var extra = 0
        var prev: Char? = null
        for (ch in token) {
            val isVowel = ch in "aeiouy"
            if (isVowel && ch == prev) extra++
            prev = if (isVowel) ch else null
        }
        return extra
    }

    private fun trailingPunctuationPauseMs(token: String): Long = when {
        token.endsWith("...") || token.endsWith("…") || token.endsWith("!") || token.endsWith("?") || token.endsWith(".") -> 280L
        token.endsWith(",") || token.endsWith(";") || token.endsWith(":") || token.endsWith("—") -> 180L
        else -> 0L
    }

    private fun isCjkOrKanaOrHangul(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x30FF ||
            code in 0x3400..0x4DBF ||
            code in 0x4E00..0x9FFF ||
            code in 0xAC00..0xD7AF
    }

    private fun isAsciiOrLatin(ch: Char?): Boolean =
        ch != null && ch.code < 0x0250 && (ch.isLetterOrDigit() || ch in ",.!?;:'\"-")

    companion object {
        private val BRISK_FUNCTION_WORDS = setOf(
            "a", "an", "the", "in", "on", "at", "to", "of", "and", "or", "for", "is", "it", "i", "im", "i'm"
        )
    }
}
