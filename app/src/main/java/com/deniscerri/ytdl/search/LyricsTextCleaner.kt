package com.deniscerri.ytdl.search

import java.util.Locale

/**
 * Strips LRC / word-synced LRC / TTML / SRT / VTT / ASS markup from raw lyrics so SQLite FTS4
 * indexes clean searchable lines, and extracts a concise highlighted lyric snippet when a
 * track matches by lyrics.
 */
object LyricsTextCleaner {

    private val LRC_META_TAG = Regex("""^\[(ar|ti|al|au|by|offset|re|ve|length):.*\]$""", RegexOption.IGNORE_CASE)
    private val LRC_TIMESTAMP = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]""")
    private val WORD_TIMESTAMP = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")
    private val XML_TAG = Regex("""<[^>]+>""")
    private val SRT_TIMECODE = Regex("""^\d{1,2}:\d{2}:\d{2}[.,]\d{1,3}\s*-->.*$""")
    private val ASS_OVERRIDE = Regex("""\{[^}]*\}""")
    private val MULTI_SPACE = Regex("""[ \t]+""")

    /**
     * Converts raw lyrics (LRC, TTML, SRT, VTT, ASS, or plain text) into clean line-delimited
     * text capped at [maxChars] to keep FTS rows compact and fast.
     */
    fun toPlainSearchableLines(raw: String, maxChars: Int = 12_000): String {
        if (raw.isBlank()) return ""
        val isXml = raw.contains("<tt", ignoreCase = true) || raw.contains("<p ", ignoreCase = true)
        val prepared = if (isXml) {
            raw
                .replace(Regex("""</p>|<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
                .replace(XML_TAG, " ")
                .replace("&amp;", "&")
                .replace("&apos;", "'")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
        } else {
            raw
        }

        val out = StringBuilder(minOf(prepared.length, maxChars))
        for (rawLine in prepared.lineSequence()) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.equals("WEBVTT", ignoreCase = true)) continue
            if (line.all { it.isDigit() }) continue
            if (SRT_TIMECODE.matches(line)) continue
            if (LRC_META_TAG.matches(line)) continue
            if (line.startsWith("Dialogue:", ignoreCase = true)) {
                val parts = line.split(',', limit = 10)
                line = parts.getOrNull(9)?.trim().orEmpty()
            }
            line = line
                .replace(LRC_TIMESTAMP, "")
                .replace(WORD_TIMESTAMP, "")
                .replace(ASS_OVERRIDE, "")
                .replace(MULTI_SPACE, " ")
                .trim()
            if (line.length < 2) continue
            if (out.isNotEmpty()) out.append('\n')
            if (out.length + line.length > maxChars) {
                out.append(line.take((maxChars - out.length).coerceAtLeast(0)))
                break
            }
            out.append(line)
        }
        return out.toString()
    }

    /**
     * Finds the single best matching lyric line for UI preview (e.g. `♪ "…sohne rang de…"`).
     * Prefers the version (romanized vs plain) that contains the most query terms.
     */
    fun extractMatchedSnippet(
        lyricsPlain: String,
        lyricsRomanized: String,
        queryTerms: Collection<String>,
        rawPhrase: String = "",
    ): String? {
        if (lyricsPlain.isBlank() && lyricsRomanized.isBlank()) return null
        val terms = queryTerms
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.length >= 2 }
            .distinct()
        if (terms.isEmpty()) return null
        val phraseLower = rawPhrase.trim().lowercase(Locale.ROOT).takeIf { it.length >= 3 }

        var bestLine: String? = null
        var bestScore = 0

        fun scan(source: String, romanizedBonus: Int) {
            if (source.isBlank()) return
            for (line in source.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.length < 3) continue
                val lower = trimmed.lowercase(Locale.ROOT)
                var score = 0
                if (phraseLower != null && lower.contains(phraseLower)) {
                    score += 100
                }
                for (t in terms) {
                    if (lower.contains(t)) {
                        score += if (t.length >= 4) 14 else 8
                    }
                }
                if (score > 0) {
                    score += romanizedBonus
                    if (score > bestScore) {
                        bestScore = score
                        bestLine = trimmed
                    }
                }
            }
        }

        // Prefer Romanized line slightly when query is Latin script (more readable for Romanized Hindi/Urdu)
        val queryIsLatin = terms.all { tok -> tok.all { it.code < 128 } }
        scan(lyricsRomanized, if (queryIsLatin) 3 else 0)
        scan(lyricsPlain, if (queryIsLatin) 0 else 3)

        val winner = bestLine ?: return null
        val clipped = if (winner.length > 64) winner.take(62).trimEnd() + "…" else winner
        return "♪ \"$clipped\""
    }
}
