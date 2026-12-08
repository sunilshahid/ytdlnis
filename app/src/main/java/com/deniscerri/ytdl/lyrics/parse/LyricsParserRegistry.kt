package com.deniscerri.ytdl.lyrics.parse

import android.util.Log
import android.util.Xml
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsFormat
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.LyricsSource
import com.deniscerri.ytdl.lyrics.LyricsWord
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * Parses every lyrics format YTDLnis accepts. The parser is intentionally independent of the
 * player: it only needs the raw text, which keeps the pipeline stable if the engine changes.
 */
object LyricsParserRegistry {

    private const val TAG = "LyricsParser"

    private val lrcStamp = Regex("""\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)]""")
    private val lrcWordStamp = Regex("""<(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)>""")
    private val vttWordStamp = Regex("""<((?:\d{1,2}:)?\d{1,2}:\d{2}\.\d{1,3})>""")
    private val leadingLrcStamps = Regex("""^(?:\s*\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)])+""")
    // Apple-Music / BetterLyrics TTML opens with an <?xml ...?> prolog (and sometimes a
    // DOCTYPE or comment) before the root element, so a plain startsWith("<tt") check misses it.
    private val ttmlRoot = Regex("""<tt(?::tt)?[\s>]""")
    private val yrcLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val yrcWord = Regex("""\((\d+),(\d+),\d+\)([^(]*)""")
    private val qrcLine = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val qrcWord = Regex("""\((\d+),(\d+)\)([^(]*)""")
    private val assKaraoke = Regex("""\\k[fo]?(\d+)""")
    private val assOverride = Regex("""\{[^}]*\}""")

    fun detect(raw: String): LyricsFormat {
        // Strip a UTF-8 BOM before sniffing: trimStart() doesn't remove \uFEFF, so a BOM-prefixed
        // "WEBVTT"/"<tt" file would misdetect as PLAIN and the TTML pull-parser would choke.
        val cleaned = raw.removePrefix("\uFEFF")
        val trimmed = cleaned.trimStart()
        return when {
            cleaned.contains("[Script Info]") || Regex("""(?m)^Dialogue:""").containsMatchIn(cleaned) -> LyricsFormat.ASS
            trimmed.startsWith("WEBVTT", ignoreCase = true) -> LyricsFormat.VTT
            Regex("""(?m)^\d{2}:\d{2}:\d{2},\d{1,3}\s*-->\s*""").containsMatchIn(cleaned) -> LyricsFormat.SRT
            trimmed.startsWith("<tt") || ttmlRoot.containsMatchIn(cleaned) -> LyricsFormat.TTML
            isYrc(cleaned) -> LyricsFormat.YRC
            isQrc(cleaned) -> LyricsFormat.QRC
            lrcWordStamp.containsMatchIn(cleaned) -> LyricsFormat.LRC_A2
            lrcStamp.containsMatchIn(cleaned) -> LyricsFormat.LRC
            else -> LyricsFormat.PLAIN
        }
    }

    fun parse(
        raw: String,
        formatHint: LyricsFormat? = null,
        mediaId: String = "",
        title: String = "",
        artist: String? = null,
        album: String? = null,
        source: LyricsSource = LyricsSource.CACHE,
        providerId: String? = null,
        providerName: String? = null,
        offsetMs: Long = 0L
    ): LyricsDocument {
        val format = when {
            formatHint == null -> detect(raw)
            formatHint == LyricsFormat.PLAIN && detect(raw) != LyricsFormat.PLAIN -> detect(raw)
            else -> formatHint
        }
        // The pull-based TTML parser throws on a leading BOM; every parser gets BOM-free text.
        val cleanedRaw = raw.removePrefix("\uFEFF")
        val lines = try {
            val parsed = when (format) {
                LyricsFormat.LRC, LyricsFormat.LRC_A2 -> parseLrc(cleanedRaw)
                LyricsFormat.YRC -> parseYrc(cleanedRaw)
                LyricsFormat.QRC -> parseQrc(cleanedRaw)
                LyricsFormat.ASS -> parseAss(cleanedRaw)
                LyricsFormat.TTML -> parseTtml(cleanedRaw)
                LyricsFormat.VTT -> parseVtt(cleanedRaw)
                LyricsFormat.SRT -> parseSrt(cleanedRaw)
                LyricsFormat.SPL -> parseLrc(cleanedRaw)
                LyricsFormat.SYLT -> parseLrc(cleanedRaw)
                LyricsFormat.PLAIN -> parsePlain(cleanedRaw)
            }
            parsed.ifEmpty { parsePlain(cleanedRaw) }
        } catch (e: Exception) {
            Log.w(TAG, "Could not parse ${format.name} lyrics; falling back to plain", e)
            parsePlain(cleanedRaw)
        }
        return LyricsDocument(
            mediaId = mediaId,
            title = title,
            artist = artist,
            album = album,
            lines = finish(lines),
            source = source,
            format = format,
            raw = raw,
            providerId = providerId,
            providerName = providerName,
            offsetMs = offsetMs
        )
    }

    private fun parsePlain(raw: String): List<LyricsLine> {
        return raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isPlainNoiseLine(it) }
            .map { LyricsLine(it) }
    }

    /**
     * YouTube-sourced plain lyrics open with boilerplate ("2 Contributors", "Translations",
     * "Romanization", "<title> Lyrics", "Provided to YouTube by ..."). Keep section markers
     * like [Verse 1] — those are part of the song.
     */
    private fun isPlainNoiseLine(line: String): Boolean {
        val lowered = line.lowercase()
        if (line.startsWith("[") || line.startsWith("（[")) return false
        return lowered.matches(Regex("""\d+ contributors?.*""")) ||
            lowered == "translations" ||
            lowered == "romanization" ||
            lowered == "lyrics" ||
            lowered == "read more" ||
            lowered.startsWith("read more ") ||
            lowered == "you might also like" ||
            lowered == "embed" ||
            lowered == "up next" ||
            lowered == "scroll to top" ||
            lowered.startsWith("provided to youtube") ||
            lowered.startsWith("powered by") ||
            lowered.startsWith("release date") ||
            lowered.startsWith("songwriters:") ||
            lowered.startsWith("songwriter:") ||
            lowered.startsWith("composers:") ||
            lowered.startsWith("composer:") ||
            lowered.startsWith("producers:") ||
            lowered.startsWith("producer:") ||
            lowered == "musixmatch" ||
            lowered.startsWith("auto-generated by youtube") ||
            lowered.startsWith("℗") ||
            lowered.startsWith("(p)") ||
            // "<title> Lyrics" header: a short line that is nothing but "<something> lyrics".
            Regex("""^.{0,90}\blyrics$""").matches(lowered) && !lowered.contains("[")
    }

    private fun parseLrc(raw: String): List<LyricsLine> {
        var globalOffset = 0L
        Regex("""(?m)^\[offset:([+-]?\d+)]""").find(raw)?.let {
            globalOffset = it.groupValues[1].toLongOrNull() ?: 0L
        }
        // Bilingual LRC files put the translation on a second line with the SAME timestamp.
        // If no timestamp is repeated anywhere, an 80 ms window is not evidence of a
        // translation — it just swallows a fast second line, so disable pairing entirely.
        val stampValues = lrcStamp.findAll(raw).map { it.value }.toList()
        val hasDuplicateStamps = stampValues.size != stampValues.toSet().size
        val result = mutableListOf<LyricsLine>()

        raw.lines().forEach { rawLine ->
            val leadingMatch = leadingLrcStamps.find(rawLine)
            val allBracketStamps = lrcStamp.findAll(rawLine).toList()
            val leadStamps = if (leadingMatch != null) {
                lrcStamp.findAll(leadingMatch.value).toList()
            } else {
                emptyList()
            }
            // Distinguish inline bracket word-synced LRC ("[00:01.00]Hello [00:01.40]world")
            // from multi-timestamp repeated lines ("[00:01.00][01:01.00]Chorus line"):
            // inline word stamps have non-blank text BETWEEN stamps!
            val inlineBracketStamps = if (leadingMatch != null) {
                allBracketStamps.filter { it.range.first >= leadingMatch.range.last + 1 }
            } else {
                emptyList()
            }

            val stamps = when {
                leadStamps.isNotEmpty() -> leadStamps
                allBracketStamps.isNotEmpty() -> allBracketStamps
                else -> lrcWordStamp.findAll(rawLine).toList()
            }
            if (stamps.isEmpty()) return@forEach

            var content = if (leadStamps.isNotEmpty()) {
                rawLine.substring(leadingMatch!!.range.last + 1)
            } else {
                rawLine.substring(stamps.last().range.last + 1)
            }
            if (content.isBlank()) {
                // Trailing-stamp format ("text [00:01.00]"): recover the text that appears
                // before the first stamp instead of dropping it.
                val firstStampStart = stamps.first().range.first
                if (firstStampStart > 0) {
                    content = rawLine.substring(0, firstStampStart)
                }
            }
            if (content.isBlank()) return@forEach

            val angleWordMatches = lrcWordStamp.findAll(content).toList()
            val bracketWordMatches = if (angleWordMatches.isEmpty() && inlineBracketStamps.isNotEmpty()) {
                lrcStamp.findAll(content).toList()
            } else {
                emptyList()
            }
            val wordMatches = angleWordMatches.ifEmpty { bracketWordMatches }
            val activeWordRegex = if (angleWordMatches.isNotEmpty()) lrcWordStamp else lrcStamp
            val firstLineStampMs = parseLrcTime(stamps.first().groupValues[1], stamps.first().groupValues[2]) + globalOffset
            var explicitLineEndMs: Long? = null

            val words = if (wordMatches.isEmpty()) {
                emptyList()
            } else {
                val built = ArrayList<LyricsWord>(wordMatches.size + 1)
                val firstTagStart = parseLrcTime(wordMatches[0].groupValues[1], wordMatches[0].groupValues[2]) + globalOffset
                val leadRaw = content.substring(0, wordMatches[0].range.first)
                if (leadRaw.isNotBlank()) {
                    built.add(
                        LyricsWord(
                            text = leadRaw.trim(),
                            startMs = firstLineStampMs,
                            endMs = firstTagStart.coerceAtLeast(firstLineStampMs + 1L),
                            hasTrailingSpace = leadRaw.last().isWhitespace()
                        )
                    )
                }
                wordMatches.forEachIndexed { index, match ->
                    val start = parseLrcTime(match.groupValues[1], match.groupValues[2]) + globalOffset
                    val nextMatch = wordMatches.getOrNull(index + 1)
                    val end = nextMatch?.let {
                        parseLrcTime(it.groupValues[1], it.groupValues[2]) + globalOffset
                    }
                    val rawSeg = content.substring(
                        match.range.last + 1,
                        nextMatch?.range?.first ?: content.length
                    )
                    if (rawSeg.isNotEmpty() && rawSeg.first().isWhitespace() && built.isNotEmpty()) {
                        val prev = built.last()
                        if (!prev.hasTrailingSpace) built[built.lastIndex] = prev.copy(hasTrailingSpace = true)
                    }
                    val trimmed = rawSeg.trim()
                    if (trimmed.isEmpty()) {
                        if (nextMatch == null) {
                            explicitLineEndMs = start
                        }
                    } else {
                        built.add(
                            LyricsWord(
                                text = trimmed,
                                startMs = start,
                                endMs = end,
                                hasTrailingSpace = rawSeg.last().isWhitespace()
                            )
                        )
                    }
                }
                if (built.isEmpty()) built
                else built.mapIndexed { idx, w ->
                    if (idx == built.lastIndex) w.copy(hasTrailingSpace = false) else w
                }
            }

            val plainText = if (words.isNotEmpty()) {
                buildString {
                    words.forEachIndexed { idx, w ->
                        append(w.text)
                        if (idx < words.lastIndex && w.hasTrailingSpace) append(' ')
                    }
                }.trim()
            } else {
                content.replace(activeWordRegex, "").trim()
            }.ifEmpty { return@forEach }

            stamps.forEach { stamp ->
                val start = parseLrcTime(stamp.groupValues[1], stamp.groupValues[2]) + globalOffset
                val shift = start - firstLineStampMs
                val shiftedWords = if (shift == 0L || words.isEmpty()) {
                    words
                } else {
                    words.map { w ->
                        w.copy(
                            startMs = w.startMs?.plus(shift),
                            endMs = w.endMs?.plus(shift)
                        )
                    }
                }
                val shiftedEnd = explicitLineEndMs?.plus(shift)?.takeIf { it > start }
                val duplicate = if (hasDuplicateStamps) {
                    result.lastOrNull()?.takeIf { line ->
                        val lineStart = line.startMs
                        lineStart != null && kotlin.math.abs(lineStart - start) < 80
                    }
                } else {
                    null
                }
                if (duplicate != null && duplicate.translation == null && duplicate.text != plainText) {
                    result[result.lastIndex] = duplicate.copy(translation = plainText)
                } else {
                    result.add(
                        LyricsLine(
                            text = plainText,
                            startMs = start,
                            endMs = shiftedEnd,
                            words = shiftedWords
                        )
                    )
                }
            }
        }
        return result
    }

    private fun parseYrc(raw: String): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        raw.lines().forEach { line ->
            val match = yrcLine.find(line.trim()) ?: return@forEach
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDuration = match.groupValues[2].toLongOrNull() ?: 0L
            val content = match.groupValues[3]
            val words = yrcWord.findAll(content).map { word ->
                val start = word.groupValues[1].toLongOrNull() ?: lineStart
                val dur = word.groupValues[2].toLongOrNull() ?: 0L
                val absolute = if (start < lineStart) lineStart + start else start
                LyricsWord(
                    text = word.groupValues[3].trim(),
                    startMs = absolute,
                    endMs = absolute + dur
                )
            }.filter { it.text.isNotEmpty() }.toList()
            val text = if (words.isEmpty()) content.trim() else words.joinToString("") { it.text }
            if (text.isNotEmpty()) {
                result.add(
                    LyricsLine(
                        text = text,
                        startMs = lineStart,
                        endMs = lineStart + lineDuration,
                        words = words
                    )
                )
            }
        }
        return result
    }

    private fun parseQrc(raw: String): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        raw.lines().forEach { line ->
            val match = qrcLine.find(line.trim()) ?: return@forEach
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@forEach
            val lineDuration = match.groupValues[2].toLongOrNull() ?: 0L
            val content = match.groupValues[3]
            val wordMatches = qrcWord.findAll(content).toList()
            val words = wordMatches.mapIndexed { index, word ->
                val start = word.groupValues[1].toLongOrNull() ?: lineStart
                val dur = word.groupValues[2].toLongOrNull() ?: 0L
                val text = content.substring(
                    word.range.last + 1,
                    wordMatches.getOrNull(index + 1)?.range?.first ?: content.length
                ).trim()
                LyricsWord(text, start, start + dur)
            }.filter { it.text.isNotEmpty() }
            val text = if (words.isEmpty()) content.trim() else words.joinToString("") { it.text }
            if (text.isNotEmpty()) {
                result.add(LyricsLine(text, lineStart, lineStart + lineDuration, words))
            }
        }
        return result
    }

    private fun parseAss(raw: String): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        raw.lines().forEach { line ->
            if (!line.startsWith("Dialogue:", ignoreCase = true)) return@forEach
            val body = line.substringAfter(':').trimStart()
            val fields = body.split(',', limit = 10)
            if (fields.size < 10) return@forEach
            val start = parseClock(fields[1].trim()) ?: return@forEach
            val end = parseClock(fields[2].trim()) ?: start
            val marked = fields[9]
                .replace("\\N", " ")
                .replace("\\n", " ")
                .replace("\\h", " ")

            val words = mutableListOf<LyricsWord>()
            var sawKaraokeTag = false
            var cursor = 0
            var wordStart = start
            var pendingDuration: Long? = null
            assOverride.findAll(marked).forEach { match ->
                val segment = marked.substring(cursor, match.range.first)
                    .replace(assOverride, "")
                    .trim()
                if (segment.isNotEmpty()) {
                    val duration = pendingDuration
                    if (duration != null) {
                        words.add(LyricsWord(segment, wordStart, wordStart + duration))
                        wordStart += duration
                        pendingDuration = null
                    } else if (words.isEmpty()) {
                        // Text before the first karaoke tag: keep it as an untimed lead-in.
                        words.add(LyricsWord(segment, null, null))
                    } else {
                        val last = words.removeAt(words.lastIndex)
                        words.add(last.copy(text = last.text + " " + segment))
                    }
                }
                assKaraoke.find(match.value)?.groupValues?.get(1)?.toLongOrNull()?.let {
                    sawKaraokeTag = true
                    pendingDuration = it * 10L
                }
                cursor = match.range.last + 1
            }
            val tail = marked.substring(cursor).replace(assOverride, "").trim()
            if (tail.isNotEmpty()) {
                val dur = pendingDuration
                if (dur != null) {
                    words.add(LyricsWord(tail, wordStart, wordStart + dur))
                } else if (words.isNotEmpty()) {
                    val last = words.removeAt(words.lastIndex)
                    words.add(last.copy(text = last.text + " " + tail))
                }
            }
            val text = marked.replace(assOverride, "").trim()
            if (text.isNotEmpty()) {
                // Only keep words when real \k karaoke tags were present (prevents plain ASS false positives)
                result.add(LyricsLine(text, start, end, if (sawKaraokeTag) words else emptyList()))
            }
        }
        return result
    }

    private fun parseVtt(raw: String): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        val lines = raw.replace("\r\n", "\n").split('\n')
        var i = 0
        val timing = Regex("""(\d{1,2}:)?\d{1,2}:\d{2}\.\d{1,3}\s*-->\s*(\d{1,2}:)?\d{1,2}:\d{2}\.\d{1,3}""")
        while (i < lines.size) {
            val line = lines[i].trim()
            val timingMatch = timing.find(line)
            if (timingMatch == null) {
                i++
                continue
            }
            val start = parseClock(line.substringBefore("-->").trim()) ?: 0L
            val end = parseClock(
                line.substringAfter("-->").trim().substringBefore(' ').trim()
            ) ?: start
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) {
                textLines.add(lines[i])
                i++
            }
            val text = textLines.joinToString(" ")
            if (text.isNotBlank()) {
                // Parse WebVTT inline word cues (<00:01.200> / <00:00:01.200>) before stripping HTML tags
                val cueMatches = vttWordStamp.findAll(text).toList()
                val parsedWords = if (cueMatches.isEmpty()) {
                    emptyList()
                } else {
                    val built = ArrayList<LyricsWord>(cueMatches.size + 1)
                    val firstCueMs = parseClock(cueMatches[0].groupValues[1]) ?: start
                    val leadRaw = stripHtmlPreservingEdgeSpaces(text.substring(0, cueMatches[0].range.first))
                    if (leadRaw.isNotBlank()) {
                        built.add(
                            LyricsWord(
                                text = leadRaw.trim(),
                                startMs = start,
                                endMs = firstCueMs.coerceAtLeast(start + 1L),
                                hasTrailingSpace = leadRaw.last().isWhitespace()
                            )
                        )
                    }
                    cueMatches.forEachIndexed { idx, match ->
                        val wStart = parseClock(match.groupValues[1]) ?: start
                        val nextMatch = cueMatches.getOrNull(idx + 1)
                        val wEnd = nextMatch?.let { parseClock(it.groupValues[1]) } ?: end.takeIf { it > wStart }
                        val rawSeg = stripHtmlPreservingEdgeSpaces(
                            text.substring(match.range.last + 1, nextMatch?.range?.first ?: text.length)
                        )
                        if (rawSeg.isNotEmpty() && rawSeg.first().isWhitespace() && built.isNotEmpty()) {
                            val prev = built.last()
                            if (!prev.hasTrailingSpace) built[built.lastIndex] = prev.copy(hasTrailingSpace = true)
                        }
                        val trimmed = rawSeg.trim()
                        if (trimmed.isNotEmpty()) {
                            built.add(
                                LyricsWord(
                                    text = trimmed,
                                    startMs = wStart,
                                    endMs = wEnd,
                                    hasTrailingSpace = rawSeg.last().isWhitespace()
                                )
                            )
                        }
                    }
                    built.mapIndexed { idx, w ->
                        if (idx == built.lastIndex) w.copy(hasTrailingSpace = false) else w
                    }
                }
                val cleanText = stripHtml(text)
                if (cleanText.isNotBlank()) {
                    result.add(LyricsLine(text = cleanText, startMs = start, endMs = end, words = parsedWords))
                }
            }
        }
        return result
    }

    private fun parseSrt(raw: String): List<LyricsLine> {
        val result = mutableListOf<LyricsLine>()
        val normalized = raw.replace("\r\n", "\n")
        val blockRegex = Regex("""(?m)^\s*\d+\s*\n(\d{2}:\d{2}:\d{2},\d{1,3})\s*-->\s*(\d{2}:\d{2}:\d{2},\d{1,3}).*$""")
        val matches = blockRegex.findAll(normalized).toList()
        matches.forEachIndexed { index, match ->
            val start = parseClock(match.groupValues[1]) ?: return@forEachIndexed
            val end = parseClock(match.groupValues[2]) ?: start
            val textStart = match.range.last + 1
            val textEnd = matches.getOrNull(index + 1)?.range?.first ?: normalized.length
            val text = normalized.substring(textStart, textEnd)
                .replace(Regex("""(?m)^\s*\d+\s*$"""), "")
                .trim()
                .replace("\n", " ")
            if (text.isNotEmpty()) {
                result.add(LyricsLine(stripHtml(text), start, end))
            }
        }
        return result
    }

    private fun parseTtml(raw: String): List<LyricsLine> {
        val trimmed = raw.trim().removePrefix("\uFEFF").trim()
        val xmlToParse = if (trimmed.startsWith("<?xml")) {
            trimmed
        } else if (trimmed.contains("<?xml")) {
            trimmed.substring(trimmed.indexOf("<?xml"))
        } else {
            trimmed
        }

        return try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xmlToParse))

            val result = mutableListOf<LyricsLine>()
            var lineStart: Long? = null
            var lineEnd: Long? = null
            var agent: String? = null
            var isBgLine = false
            var lineText = StringBuilder()
            val words = mutableListOf<LyricsWord>()
            var wordStart: Long? = null
            var wordEnd: Long? = null
            var wordText = StringBuilder()
            var inSpan = false

            fun flushWord(nextStart: Long?) {
                val raw = wordText.toString()
                if (raw.isNotBlank()) {
                    val end = wordEnd ?: nextStart
                    val trailingSpace = raw.last().isWhitespace()
                    words.add(
                        LyricsWord(
                            text = raw.trim(),
                            startMs = wordStart,
                            endMs = end,
                            hasTrailingSpace = trailingSpace
                        )
                    )
                }
                wordText = StringBuilder()
                wordStart = nextStart
                wordEnd = null
            }

            fun flushLine() {
                flushWord(null)
                var text = lineText.toString().replace(Regex("""\s+"""), " ").trim()
                // Safety fallback: if malformed TTML containing raw <mm:ss.xx> tags was embedded
                // (e.g. from an ELRC file converted to TTML without stripping word stamps),
                // extract words and strip tags from line text.
                if (words.isEmpty() && lrcWordStamp.containsMatchIn(text)) {
                    val wordMatches = lrcWordStamp.findAll(text).toList()
                    val fallbackWords = wordMatches.mapIndexedNotNull { index, match ->
                        val start = parseLrcTime(match.groupValues[1], match.groupValues[2])
                        val nextMatch = wordMatches.getOrNull(index + 1)
                        val end = nextMatch?.let { parseLrcTime(it.groupValues[1], it.groupValues[2]) }
                            ?: lineEnd ?: (start + 500L)
                        val rawW = text.substring(
                            match.range.last + 1,
                            nextMatch?.range?.first ?: text.length
                        )
                        val wText = rawW.trim()
                        if (wText.isEmpty()) null else LyricsWord(wText, start, end, rawW.last().isWhitespace())
                    }
                    if (fallbackWords.isNotEmpty()) {
                        words.addAll(fallbackWords)
                        if (lineStart == null) {
                            lineStart = fallbackWords.first().startMs
                        }
                    }
                    text = text.replace(lrcWordStamp, "").trim()
                }
                val finalWords = if (words.isEmpty()) {
                    emptyList()
                } else {
                    words.mapIndexed { idx, w ->
                        if (idx == words.lastIndex) w.copy(hasTrailingSpace = false) else w
                    }
                }
                if (text.isNotEmpty()) {
                    result.add(
                        LyricsLine(
                            text = text,
                            startMs = lineStart,
                            endMs = lineEnd,
                            words = finalWords,
                            agentId = agent,
                            isBackground = isBgLine
                        )
                    )
                }
                lineStart = null
                lineEnd = null
                agent = null
                isBgLine = false
                inSpan = false
                lineText = StringBuilder()
                words.clear()
                wordStart = null
                wordEnd = null
                wordText = StringBuilder()
            }

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.substringAfter(':')
                        when (name) {
                            "p" -> {
                                if (lineStart != null) flushLine()
                                lineStart = attr(parser, "begin")?.let(::parseClock)
                                lineEnd = attr(parser, "end")?.let(::parseClock)
                                agent = attr(parser, "agent")
                                val role = attr(parser, "role")
                                if (role == "x-bg" || role?.contains("bg") == true) {
                                    isBgLine = true
                                }
                            }
                            "span" -> {
                                inSpan = true
                                val begin = attr(parser, "begin")?.let(::parseClock)
                                val end = attr(parser, "end")?.let(::parseClock)
                                val role = attr(parser, "role")
                                if (role == "x-bg" || role?.contains("bg") == true) {
                                    isBgLine = true
                                }
                                if (begin != null) {
                                    flushWord(begin)
                                    wordEnd = end
                                } else if (end != null) {
                                    wordEnd = end
                                }
                            }
                            "br" -> {
                                if (words.isNotEmpty()) {
                                    val last = words.last()
                                    if (!last.hasTrailingSpace) words[words.lastIndex] = last.copy(hasTrailingSpace = true)
                                }
                                if (lineText.isNotEmpty()) lineText.append(' ')
                                if (wordText.isNotEmpty()) wordText.append(' ')
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = parser.text
                        if (lineStart != null && text.isNotEmpty()) {
                            if (inSpan) {
                                lineText.append(text)
                                wordText.append(text)
                            } else if (text.isBlank()) {
                                if (words.isNotEmpty()) {
                                    val last = words.last()
                                    if (!last.hasTrailingSpace) {
                                        words[words.lastIndex] = last.copy(hasTrailingSpace = true)
                                    }
                                }
                                if (lineText.isNotEmpty() && !lineText.last().isWhitespace()) {
                                    lineText.append(' ')
                                }
                            } else {
                                lineText.append(text)
                                wordText.append(text)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name.substringAfter(':')
                        if (name == "span") {
                            flushWord(null)
                            inSpan = false
                        } else if (name == "p") {
                            flushLine()
                        }
                    }
                }
                event = parser.next()
            }
            if (lineStart != null) flushLine()
            result.ifEmpty { parseTtmlRegexFallback(xmlToParse) }
        } catch (e: Exception) {
            Log.w(TAG, "XmlPullParser failed on TTML, falling back to regex: ${e.message}")
            parseTtmlRegexFallback(xmlToParse)
        }
    }

    private fun parseTtmlRegexFallback(raw: String): List<LyricsLine> {
        val pRegex = Regex("""<p\b([^>]*)>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
        val spanRegex = Regex("""<span\b([^>]*)>(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
        val beginRegex = Regex("""begin=["']([^"']+)["']""")
        val endRegex = Regex("""end=["']([^"']+)["']""")
        val result = mutableListOf<LyricsLine>()
        pRegex.findAll(raw).forEach { match ->
            val attrs = match.groupValues[1]
            val inner = match.groupValues[2]
            val begin = beginRegex.find(attrs)?.groupValues?.get(1)?.let(::parseClock)
            val end = endRegex.find(attrs)?.groupValues?.get(1)?.let(::parseClock)

            // Preserve <span begin="..." end="..."> word timings even in regex fallback
            val spanMatches = spanRegex.findAll(inner).toList()
            val spanWords = mutableListOf<LyricsWord>()
            spanMatches.forEachIndexed { idx, sm ->
                val sAttrs = sm.groupValues[1]
                val sBegin = beginRegex.find(sAttrs)?.groupValues?.get(1)?.let(::parseClock)
                val sEnd = endRegex.find(sAttrs)?.groupValues?.get(1)?.let(::parseClock)
                val sText = stripHtml(sm.groupValues[2]).trim()
                if (sBegin != null && sText.isNotEmpty()) {
                    val nextStartOff = spanMatches.getOrNull(idx + 1)?.range?.first ?: inner.length
                    val between = inner.substring(sm.range.last + 1, nextStartOff)
                    val trailingSpace = between.any { it.isWhitespace() } || sm.groupValues[2].lastOrNull()?.isWhitespace() == true
                    spanWords.add(
                        LyricsWord(
                            text = sText,
                            startMs = sBegin,
                            endMs = sEnd,
                            hasTrailingSpace = trailingSpace
                        )
                    )
                }
            }
            val finalWords = spanWords.mapIndexed { idx, w ->
                if (idx == spanWords.lastIndex) w.copy(hasTrailingSpace = false) else w
            }
            var clean = stripHtml(inner).replace(Regex("""\s+"""), " ").trim()
            if (lrcWordStamp.containsMatchIn(clean)) {
                clean = clean.replace(lrcWordStamp, "").trim()
            }
            if (clean.isNotEmpty()) {
                result.add(
                    LyricsLine(
                        text = clean,
                        startMs = begin ?: finalWords.firstOrNull()?.startMs,
                        endMs = end,
                        words = finalWords
                    )
                )
            }
        }
        return result
    }

    private fun stripHtmlPreservingEdgeSpaces(text: String): String = text
        .replace(Regex("""<[^>]+>"""), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    private fun attr(parser: XmlPullParser, wanted: String): String? {
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i).substringAfter(':') == wanted) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    private fun stripHtml(text: String): String = text
        .replace(Regex("""<[^>]+>"""), "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()

    private fun isYrc(raw: String): Boolean {
        return raw.lineSequence().any { line ->
            val match = yrcLine.find(line.trim()) ?: return@any false
            yrcWord.containsMatchIn(match.groupValues[3]) &&
                Regex("""\(\d+,\d+,\d+\)""").containsMatchIn(match.groupValues[3])
        }
    }

    private fun isQrc(raw: String): Boolean {
        return raw.lineSequence().any { line ->
            val match = qrcLine.find(line.trim()) ?: return@any false
            match.groupValues[3].contains(Regex("""\(\d+,\d+\)"""))
        }
    }

    private fun parseLrcTime(minutes: String, seconds: String): Long {
        val mins = minutes.toLongOrNull() ?: 0L
        val secs = seconds.replace(':', '.').toDoubleOrNull() ?: 0.0
        return mins * 60_000L + (secs * 1000).toLong()
    }

    fun parseClock(value: String): Long? {
        val clean = value.trim()
        if (clean.isEmpty()) return null
        if (clean.endsWith("ms", ignoreCase = true)) {
            return clean.dropLast(2).toDoubleOrNull()?.toLong()
        }
        if (clean.endsWith("s", ignoreCase = true)) {
            return (clean.dropLast(1).toDoubleOrNull() ?: return null).let { (it * 1000).toLong() }
        }
        if (clean.endsWith("m", ignoreCase = true)) {
            return (clean.dropLast(1).toDoubleOrNull() ?: return null).let { (it * 60_000).toLong() }
        }
        if (clean.endsWith("h", ignoreCase = true)) {
            return (clean.dropLast(1).toDoubleOrNull() ?: return null).let { (it * 3_600_000).toLong() }
        }

        val parts = clean.replace(',', '.').split(':')
        return when (parts.size) {
            1 -> (parts[0].toDoubleOrNull() ?: return null).let { (it * 1000).toLong() }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                m * 60_000L + (s * 1000).toLong()
            }
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                h * 3_600_000L + m * 60_000L + (s * 1000).toLong()
            }
            4 -> {
                // TTML frames: hh:mm:ss:ff (assume 25 fps when no frame rate is supplied)
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toLongOrNull() ?: return null
                val frames = parts[3].toLongOrNull() ?: 0L
                h * 3_600_000L + m * 60_000L + s * 1000L + frames * 40L
            }
            else -> null
        }
    }

    /**
     * Sorts lines chronologically and fills missing word start/end bounds without over-stretching
     * LRC middle lines across long instrumental gaps.
     */
    private fun finish(lines: List<LyricsLine>): List<LyricsLine> {
        val sorted = lines.sortedWith(
            compareBy<LyricsLine> { it.startMs == null }.thenBy { it.startMs ?: Long.MAX_VALUE }
        )
        return sorted.mapIndexed { index, line ->
            val nextStart = sorted.getOrNull(index + 1)?.startMs
            val explicitEnd = line.endMs?.takeIf { s -> line.startMs == null || s > line.startMs }
            if (line.words.isEmpty()) {
                return@mapIndexed if (explicitEnd == line.endMs) line else line.copy(endMs = explicitEnd)
            }

            val lineStart = line.startMs ?: line.words.firstNotNullOfOrNull { it.startMs } ?: 0L
            val wordCapEnd = explicitEnd ?: run {
                val lastTimedStart = line.words.lastOrNull { it.startMs != null }?.startMs ?: lineStart
                val naturalTail = (line.words.last().text.length.coerceIn(2, 12) * 85L).coerceIn(320L, 900L)
                if (nextStart != null && nextStart > lastTimedStart) {
                    minOf(nextStart, lastTimedStart + naturalTail)
                } else {
                    lastTimedStart + naturalTail
                }
            }

            var cursorStart = lineStart
            val words = line.words.mapIndexed { wordIndex, word ->
                val start = word.startMs ?: cursorStart
                val rawEnd = word.endMs
                    ?: line.words.getOrNull(wordIndex + 1)?.startMs
                    ?: wordCapEnd
                val end = rawEnd.coerceAtLeast(start + 1L)
                cursorStart = end
                word.copy(
                    startMs = start,
                    endMs = end,
                    hasTrailingSpace = if (wordIndex == line.words.lastIndex) false else word.hasTrailingSpace
                )
            }
            line.copy(endMs = explicitEnd, words = words)
        }
    }
}
