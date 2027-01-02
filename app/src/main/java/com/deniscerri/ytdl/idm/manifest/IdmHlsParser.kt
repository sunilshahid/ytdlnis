package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmByteRange
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmHlsKeyInfo
import com.deniscerri.ytdl.idm.IdmHlsMediaPlaylist
import com.deniscerri.ytdl.idm.IdmHlsSegment
import com.deniscerri.ytdl.idm.IdmSubtitleTrack
import com.deniscerri.ytdl.idm.IdmVideoVariant
import java.net.URI
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin RFC 8216 / 8216bis HLS multivariant and media playlist parser with zero Android
 * runtime dependencies (100% JVM unit testable).
 */
object IdmHlsParser {

    data class MultivariantPlaylist(
        val baseUrl: String,
        val variants: List<IdmVideoVariant>,
        val audioTracks: List<IdmAudioTrack>,
        val subtitleTracks: List<IdmSubtitleTrack>,
        val sessionDrmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    )

    sealed class ParsedHls {
        data class Master(val playlist: MultivariantPlaylist) : ParsedHls()
        data class Media(val playlist: IdmHlsMediaPlaylist) : ParsedHls()
    }

    fun parse(content: String, baseUrl: String): ParsedHls {
        val cleaned = content.removePrefix("\uFEFF")
        val lines = cleaned.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF:") }
        return if (isMaster) {
            ParsedHls.Master(parseMultivariant(lines, baseUrl))
        } else {
            ParsedHls.Media(parseMediaPlaylist(lines, baseUrl))
        }
    }

    fun parseMultivariant(content: String, baseUrl: String): MultivariantPlaylist {
        val lines = content.removePrefix("\uFEFF").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return parseMultivariant(lines, baseUrl)
    }

    fun parseMediaPlaylist(content: String, baseUrl: String): IdmHlsMediaPlaylist {
        val lines = content.removePrefix("\uFEFF").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        return parseMediaPlaylist(lines, baseUrl)
    }

    private fun parseMultivariant(lines: List<String>, baseUrl: String): MultivariantPlaylist {
        val variants = mutableListOf<IdmVideoVariant>()
        val audioTracks = mutableListOf<IdmAudioTrack>()
        val subtitleTracks = mutableListOf<IdmSubtitleTrack>()
        var sessionDrm = IdmDrmStatus.NONE

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-SESSION-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-SESSION-KEY:"))
                    sessionDrm = IdmDrmClassifier.combine(
                        sessionDrm,
                        IdmDrmClassifier.classifyHlsKey(attrs["METHOD"], attrs["KEYFORMAT"], attrs["URI"]),
                    )
                }

                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-MEDIA:"))
                    val type = attrs["TYPE"]?.uppercase(Locale.ROOT).orEmpty()
                    val groupId = attrs["GROUP-ID"].orEmpty()
                    val name = attrs["NAME"].orEmpty()
                    val lang = attrs["LANGUAGE"].orEmpty()
                    val rawUri = attrs["URI"].orEmpty()
                    val resolvedUri = if (rawUri.isNotBlank()) resolveRelativeUrl(baseUrl, rawUri) else ""
                    val isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true) ||
                        attrs["AUTOSELECT"].equals("YES", ignoreCase = true)

                    if (type == "AUDIO" && resolvedUri.isNotBlank()) {
                        val label = buildAudioLabel(name, lang, "", 0)
                        audioTracks.add(
                            IdmAudioTrack(
                                id = "hls_a_${audioTracks.size}_${groupId}_$lang",
                                groupId = groupId,
                                label = label,
                                language = lang,
                                codecFamily = "AAC",
                                isDefault = isDefault,
                                mediaUrl = resolvedUri,
                                drmStatus = sessionDrm,
                            )
                        )
                    } else if (type == "SUBTITLES" && resolvedUri.isNotBlank()) {
                        subtitleTracks.add(
                            IdmSubtitleTrack(
                                id = "hls_s_${subtitleTracks.size}_$lang",
                                label = name.ifBlank { lang.ifBlank { "Subtitles" } },
                                language = lang,
                                format = "vtt",
                                url = resolvedUri,
                            )
                        )
                    }
                }

                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-STREAM-INF:"))
                    var uriLine: String? = null
                    var j = i + 1
                    while (j < lines.size) {
                        val next = lines[j]
                        if (!next.startsWith("#")) {
                            uriLine = next
                            i = j
                            break
                        }
                        j++
                    }
                    if (!uriLine.isNullOrBlank()) {
                        val resolvedUrl = resolveRelativeUrl(baseUrl, uriLine)
                        val res = attrs["RESOLUTION"].orEmpty()
                        val dims = res.split('x', 'X')
                        val width = dims.getOrNull(0)?.toIntOrNull() ?: 0
                        val height = dims.getOrNull(1)?.toIntOrNull() ?: 0
                        val fps = attrs["FRAME-RATE"]?.toDoubleOrNull()?.roundToInt() ?: 0
                        val bandwidth = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                            ?: attrs["BANDWIDTH"]?.toLongOrNull()
                            ?: 0L
                        val codecs = attrs["CODECS"].orEmpty()
                        val audioGroup = attrs["AUDIO"]?.takeIf { it.isNotBlank() }
                        val videoCodec = inferVideoCodecFamily(codecs)
                        val audioCodec = inferAudioCodecFamily(codecs)
                        val isAudioOnlyVariant = width == 0 && height == 0 &&
                            codecs.isNotBlank() && videoCodec.isEmpty() && audioCodec.isNotEmpty()
                        if (isAudioOnlyVariant) {
                            val kbps = (bandwidth / 1000L).toInt()
                            audioTracks.add(
                                IdmAudioTrack(
                                    id = "hls_a_var_${audioTracks.size}_${bandwidth}",
                                    groupId = audioGroup.orEmpty(),
                                    label = buildAudioLabel("", "", audioCodec, kbps),
                                    codecFamily = audioCodec,
                                    bitrateKbps = kbps,
                                    isDefault = audioTracks.isEmpty(),
                                    mediaUrl = resolvedUrl,
                                    drmStatus = sessionDrm,
                                )
                            )
                        } else {
                            val hasAudioCodec = codecs.isBlank() || audioCodec.isNotEmpty()
                            val label = buildVideoLabel(height, width, fps, bandwidth)
                            variants.add(
                                IdmVideoVariant(
                                    id = "hls_v_${variants.size}_${height}_${bandwidth}",
                                    label = label,
                                    width = width,
                                    height = height,
                                    fps = fps,
                                    bandwidthBps = bandwidth,
                                    codecFamily = videoCodec,
                                    containerHint = if (videoCodec == "VP9") "mkv" else "mp4",
                                    hasMuxedAudio = audioGroup == null && hasAudioCodec,
                                    audioGroupId = audioGroup,
                                    mediaPlaylistUrl = resolvedUrl,
                                    drmStatus = sessionDrm,
                                    protocolBadge = "HLS",
                                )
                            )
                        }
                    }
                }
            }
            i++
        }

        // Propagate inferred audio codec from variants into AUDIO tracks when possible
        return MultivariantPlaylist(
            baseUrl = baseUrl,
            variants = variants,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            sessionDrmStatus = sessionDrm,
        )
    }

    private fun parseMediaPlaylist(lines: List<String>, baseUrl: String): IdmHlsMediaPlaylist {
        val segments = mutableListOf<IdmHlsSegment>()
        var mediaSeq = 0L
        var targetDuration = 0.0
        var totalDuration = 0.0
        var hasEndlist = false
        var playlistType = ""
        var currentKey: IdmHlsKeyInfo? = null
        var currentMapUrl: String? = null
        var currentMapRange: IdmByteRange? = null
        var pendingByteRange: IdmByteRange? = null
        var lastByteRangeEnd = -1L
        var pendingDuration = 0.0
        var hasPendingSegmentMeta = false
        var discontinuitySeq = 0
        var combinedDrm = IdmDrmStatus.NONE
        var hasInitMap = false

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeq = line.substringAfter("#EXT-X-MEDIA-SEQUENCE:").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDuration = line.substringAfter("#EXT-X-TARGETDURATION:").trim().toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-PLAYLIST-TYPE:") -> {
                    playlistType = line.substringAfter("#EXT-X-PLAYLIST-TYPE:").trim().uppercase(Locale.ROOT)
                }
                line == "#EXT-X-ENDLIST" -> {
                    hasEndlist = true
                }
                line == "#EXT-X-DISCONTINUITY" -> {
                    discontinuitySeq++
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-KEY:"))
                    val method = attrs["METHOD"]?.uppercase(Locale.ROOT).orEmpty()
                    val rawUri = attrs["URI"]
                    val resolvedUri = rawUri?.takeIf { it.isNotBlank() }?.let { resolveRelativeUrl(baseUrl, it) }
                    val ivHex = attrs["IV"]?.trim()
                    val keyFormat = attrs["KEYFORMAT"]?.trim()
                    combinedDrm = IdmDrmClassifier.combine(
                        combinedDrm,
                        IdmDrmClassifier.classifyHlsKey(method, keyFormat, rawUri),
                    )
                    currentKey = if (method == "NONE" || method.isEmpty()) {
                        null
                    } else {
                        IdmHlsKeyInfo(
                            method = method,
                            uri = resolvedUri,
                            ivHex = ivHex,
                            keyFormat = keyFormat,
                        )
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-MAP:"))
                    val rawUri = attrs["URI"]?.trim().orEmpty()
                    if (rawUri.isNotEmpty()) {
                        currentMapUrl = resolveRelativeUrl(baseUrl, rawUri)
                        currentMapRange = attrs["BYTERANGE"]?.let { parseHlsByteRange(it, -1L) }
                        hasInitMap = true
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val parsed = parseHlsByteRange(
                        line.substringAfter("#EXT-X-BYTERANGE:").trim(),
                        lastByteRangeEnd,
                    )
                    if (parsed != null) {
                        pendingByteRange = parsed
                        lastByteRangeEnd = parsed.endInclusive
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val durRaw = line.substringAfter("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = durRaw.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    hasPendingSegmentMeta = true
                }
                !line.startsWith("#") -> {
                    val segUrl = resolveRelativeUrl(baseUrl, line)
                    val seq = mediaSeq + segments.size.toLong()
                    segments.add(
                        IdmHlsSegment(
                            url = segUrl,
                            durationSec = if (hasPendingSegmentMeta) pendingDuration else targetDuration,
                            sequence = seq,
                            byteRange = pendingByteRange,
                            initMapUrl = currentMapUrl,
                            initMapRange = currentMapRange,
                            keyInfo = currentKey,
                            discontinuitySeq = discontinuitySeq,
                        )
                    )
                    totalDuration += if (hasPendingSegmentMeta) pendingDuration else targetDuration
                    pendingDuration = 0.0
                    pendingByteRange = null
                    hasPendingSegmentMeta = false
                }
            }
        }

        val isLive = !hasEndlist && playlistType != "VOD"
        val segAudioCodecs = segments.map { inferAudioCodecFromUrl(it.url) }
        val isAudioOnly = segments.isNotEmpty() && segAudioCodecs.all { it.isNotEmpty() }
        val inferredAudioCodec = if (isAudioOnly) {
            segAudioCodecs.firstOrNull { it.isNotEmpty() }.orEmpty()
        } else {
            ""
        }
        return IdmHlsMediaPlaylist(
            baseUrl = baseUrl,
            segments = segments,
            mediaSequence = mediaSeq,
            targetDurationSec = targetDuration,
            totalDurationSec = totalDuration,
            isLive = isLive,
            drmStatus = combinedDrm,
            hasInitMap = hasInitMap,
            isAudioOnly = isAudioOnly,
            inferredAudioCodec = inferredAudioCodec,
        )
    }

    internal fun inferAudioCodecFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".mp3") -> "MP3"
            path.endsWith(".opus") -> "OPUS"
            path.endsWith(".ogg") || path.endsWith(".oga") -> "VORBIS"
            path.endsWith(".aac") || path.endsWith(".m4a") -> "AAC"
            path.endsWith(".flac") -> "FLAC"
            else -> ""
        }
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val n = raw.length
        var i = 0
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i] == ' ' || raw[i] == '\t')) i++
            if (i >= n) break
            val keyStart = i
            while (i < n && raw[i] != '=' && raw[i] != ',') i++
            if (i >= n || raw[i] != '=') break
            val key = raw.substring(keyStart, i).trim().uppercase(Locale.ROOT)
            i++ // skip '='
            if (i >= n) break
            val value: String
            if (raw[i] == '"') {
                i++ // skip opening quote
                val sb = StringBuilder()
                while (i < n) {
                    val ch = raw[i]
                    if (ch == '\\' && i + 1 < n) {
                        sb.append(raw[i + 1])
                        i += 2
                    } else if (ch == '"') {
                        i++
                        break
                    } else {
                        sb.append(ch)
                        i++
                    }
                }
                value = sb.toString()
            } else {
                val valStart = i
                while (i < n && raw[i] != ',') i++
                value = raw.substring(valStart, i).trim()
            }
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    internal fun parseHlsByteRange(raw: String, previousEndInclusive: Long): IdmByteRange? {
        val clean = raw.trim().trim('"')
        val parts = clean.split('@')
        val length = parts.getOrNull(0)?.toLongOrNull() ?: return null
        if (length <= 0L) return null
        val start = parts.getOrNull(1)?.toLongOrNull()
            ?: if (previousEndInclusive >= 0L) previousEndInclusive + 1L else 0L
        return IdmByteRange(start = start, endInclusive = start + length - 1L)
    }

    internal fun resolveRelativeUrl(baseUrl: String, ref: String): String {
        val cleanRef = ref.trim()
        if (cleanRef.startsWith("http://", ignoreCase = true) ||
            cleanRef.startsWith("https://", ignoreCase = true)
        ) {
            return cleanRef
        }
        return runCatching {
            URI.create(baseUrl).resolve(cleanRef).toString()
        }.getOrDefault(cleanRef)
    }

    internal fun inferVideoCodecFamily(codecs: String): String {
        val c = codecs.lowercase(Locale.ROOT)
        return when {
            c.contains("av01") || c.contains("av1") -> "AV1"
            c.contains("hvc1") || c.contains("hev1") || c.contains("hevc") -> "HEVC"
            c.contains("vp09") || c.contains("vp9") -> "VP9"
            c.contains("vp08") || c.contains("vp8") -> "VP8"
            c.contains("avc1") || c.contains("avc3") || c.contains("h264") -> "H.264"
            else -> ""
        }
    }

    internal fun inferAudioCodecFamily(codecs: String): String {
        val c = codecs.lowercase(Locale.ROOT)
        return when {
            c.contains("opus") -> "OPUS"
            c.contains("ec-3") || c.contains("eac3") -> "EAC3"
            c.contains("ac-3") || c.contains("ac3") -> "AC3"
            c.contains("flac") -> "FLAC"
            c.contains("vorbis") -> "VORBIS"
            c.contains("mp4a") || c.contains("aac") -> "AAC"
            c.contains("mp3") || c.contains("mp4a.40.34") -> "MP3"
            else -> ""
        }
    }

    internal fun buildVideoLabel(height: Int, width: Int, fps: Int, bandwidthBps: Long): String {
        val h = if (height > 0) height else inferHeightFromWidth(width)
        val base = when {
            h >= 4320 -> "8K"
            h >= 2880 -> "5K"
            h >= 2160 -> "4K"
            h >= 1440 -> "1440p"
            h > 0 -> "${h}p"
            bandwidthBps > 0L -> "${(bandwidthBps / 1000L)} kbps"
            else -> "Source"
        }
        return if (fps >= 48 && h > 0) "${base}${fps}" else base
    }

    private fun inferHeightFromWidth(width: Int): Int = when {
        width >= 7600 -> 4320
        width >= 5100 -> 2880
        width >= 3800 -> 2160
        width >= 2500 -> 1440
        width >= 1900 -> 1080
        width >= 1260 -> 720
        width >= 840 -> 480
        width >= 600 -> 360
        else -> 0
    }

    internal fun buildAudioLabel(name: String, lang: String, codec: String, bitrateKbps: Int): String {
        val primary = name.ifBlank {
            if (lang.isNotBlank()) Locale.forLanguageTag(lang).displayLanguage.ifBlank { lang }
            else "Default Audio"
        }
        val extras = listOfNotNull(
            codec.takeIf { it.isNotBlank() },
            if (bitrateKbps > 0) "${bitrateKbps}k" else null,
        ).joinToString(" ")
        return if (extras.isNotBlank()) "$primary · $extras" else primary
    }
}
