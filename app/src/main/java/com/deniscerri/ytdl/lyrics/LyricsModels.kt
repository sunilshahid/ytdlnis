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

    val hasWordTimings: Boolean
        get() = words.isNotEmpty() && words.all { it.startMs != null }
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
    val hasWordTimings: Boolean get() = lines.any { it.hasWordTimings }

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
        val naturalMs = (totalSyllables * 380.0 + punctPauseMs).toLong()
            .coerceIn(maxOf(950L, tokens.size * 240L), maxOf(3_600L, (totalSyllables * 620.0).toLong() + punctPauseMs))

        return if (nextStart != null) {
            val gap = nextStart - start
            val breathRoomMs = if (gap >= naturalMs + 180L) 140L else 0L
            start + minOf(gap - breathRoomMs, naturalMs).coerceAtLeast(minOf(gap, 220L))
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
        var latinVowelGroups = 0
        var prevVowel = false
        for (ch in token) {
            if (isCjkOrKanaOrHangul(ch) || ch.code in 0x0900..0x0D7F) {
                cjkCount++
                prevVowel = false
            } else {
                val isVowel = ch in "aeiouyàáâãäåæèéêëìíîïòóôõöøùúûüýÿ"
                if (isVowel && !prevVowel) latinVowelGroups++
                prevVowel = isVowel
            }
        }
        if (cjkCount > 0) return cjkCount + latinVowelGroups
        if (latinVowelGroups > 0) return latinVowelGroups
        return (token.count { it.isLetterOrDigit() } / 3).coerceAtLeast(1)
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
