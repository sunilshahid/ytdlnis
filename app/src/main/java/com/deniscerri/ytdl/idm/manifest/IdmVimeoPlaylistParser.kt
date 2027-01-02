package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmDashSegment
import com.deniscerri.ytdl.idm.IdmDashTrackPlan
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmVideoVariant
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin parser for Vimeo's Skyfire `playlist.json` / `master.json` adaptive manifests.
 *
 * Converts Vimeo's JSON video/audio tracks (including inline base64 `init_segment` and relative
 * `base_url` segment timelines) into [IdmDashParser.ParsedDashManifest] so [IdmStreamCatalog] and
 * [com.deniscerri.ytdl.idm.engine.VortexAdaptiveDownloader] handle Vimeo seamlessly across both
 * Normal multi-connection downloads and zero-disk Private Vault streaming.
 */
object IdmVimeoPlaylistParser {

    fun parse(jsonContent: String, manifestUrl: String): IdmDashParser.ParsedDashManifest {
        val root = JsonParser.parseString(jsonContent.removePrefix("\uFEFF").trim()).asJsonObject
        val rootBaseUrl = resolveBase(manifestUrl, root.optStr("base_url"))

        val videoArr = root.getAsJsonArray("video")
        val audioArr = root.getAsJsonArray("audio")

        val audioTracks = mutableListOf<IdmAudioTrack>()
        var maxDurationSec = 0.0

        if (audioArr != null) {
            for (el in audioArr) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val id = obj.optStr("id").ifBlank { "vimeo_a_${audioTracks.size}" }
                val trackBase = resolveBase(rootBaseUrl, obj.optStr("base_url"))
                val bitrate = obj.optLong("bitrate").takeIf { it > 0L } ?: obj.optLong("avg_bitrate")
                val codecs = obj.optStr("codecs")
                val mime = obj.optStr("mime_type").ifBlank { "audio/mp4" }
                val initB64 = obj.optStr("init_segment").takeIf { it.isNotBlank() }
                val initUrl = obj.optStr("init_segment_url").takeIf { it.isNotBlank() }?.let {
                    IdmHlsParser.resolveRelativeUrl(trackBase, it)
                }
                val parsedSegs = parseSegments(obj, trackBase)
                if (parsedSegs.segments.isEmpty()) continue

                val dur = obj.optDouble("duration").takeIf { it > 0.0 } ?: parsedSegs.totalDurationSec
                if (dur > maxDurationSec) maxDurationSec = dur
                val codecFam = IdmHlsParser.inferAudioCodecFamily(codecs).ifBlank { "AAC" }
                val kbps = (bitrate / 1000L).toInt()
                val label = buildList {
                    add("Audio")
                    if (codecFam.isNotBlank()) add(codecFam)
                    if (kbps > 0) add("${kbps}k")
                }.joinToString(" · ")

                val plan = IdmDashTrackPlan(
                    representationId = id,
                    mimeType = mime,
                    codecs = codecs,
                    initUrl = initUrl,
                    initDataBase64 = initB64,
                    segments = parsedSegs.segments,
                    totalDurationSec = dur,
                    isLive = false,
                    drmStatus = IdmDrmStatus.NONE,
                )
                audioTracks.add(
                    IdmAudioTrack(
                        id = "vimeo_a_${id}_${audioTracks.size}",
                        label = label,
                        codecFamily = codecFam,
                        bitrateKbps = kbps,
                        isDefault = audioTracks.isEmpty(),
                        mediaUrl = manifestUrl,
                        exactSizeBytes = parsedSegs.totalBytes.takeIf { it > 0L } ?: -1L,
                        drmStatus = IdmDrmStatus.NONE,
                        dashTrackPlan = plan,
                        mimeType = mime,
                    )
                )
            }
        }

        val hasSeparateAudio = audioTracks.isNotEmpty()
        val variants = mutableListOf<IdmVideoVariant>()

        if (videoArr != null) {
            for (el in videoArr) {
                if (!el.isJsonObject) continue
                val obj = el.asJsonObject
                val id = obj.optStr("id").ifBlank { "vimeo_v_${variants.size}" }
                val trackBase = resolveBase(rootBaseUrl, obj.optStr("base_url"))
                val width = obj.optInt("width")
                val height = obj.optInt("height")
                val fps = obj.optDouble("framerate")
                    .takeIf { it > 0.0 }
                    ?: obj.optDouble("frame_rate").takeIf { it > 0.0 }
                    ?: obj.optDouble("fps")
                val fpsInt = if (fps > 0.0) fps.roundToInt() else 0
                val bitrate = obj.optLong("bitrate").takeIf { it > 0L } ?: obj.optLong("avg_bitrate")
                val codecs = obj.optStr("codecs")
                val mime = obj.optStr("mime_type").ifBlank { "video/mp4" }
                val initB64 = obj.optStr("init_segment").takeIf { it.isNotBlank() }
                val initUrl = obj.optStr("init_segment_url").takeIf { it.isNotBlank() }?.let {
                    IdmHlsParser.resolveRelativeUrl(trackBase, it)
                }
                val parsedSegs = parseSegments(obj, trackBase)
                if (parsedSegs.segments.isEmpty()) continue

                val dur = obj.optDouble("duration").takeIf { it > 0.0 } ?: parsedSegs.totalDurationSec
                if (dur > maxDurationSec) maxDurationSec = dur
                val codecFam = IdmHlsParser.inferVideoCodecFamily(codecs)
                val exactBytes = parsedSegs.totalBytes.takeIf { it > 0L } ?: -1L
                val estBytes = if (exactBytes <= 0L && bitrate > 0L && dur > 0.0) {
                    ((bitrate / 8.0) * dur).toLong()
                } else -1L
                val containerHint = if (mime.lowercase(Locale.ROOT).contains("webm") || codecFam == "VP9") {
                    "mkv"
                } else {
                    "mp4"
                }

                val plan = IdmDashTrackPlan(
                    representationId = id,
                    mimeType = mime,
                    codecs = codecs,
                    initUrl = initUrl,
                    initDataBase64 = initB64,
                    segments = parsedSegs.segments,
                    totalDurationSec = dur,
                    isLive = false,
                    drmStatus = IdmDrmStatus.NONE,
                )
                variants.add(
                    IdmVideoVariant(
                        id = "vimeo_v_${id}_${variants.size}",
                        label = IdmHlsParser.buildVideoLabel(height, width, fpsInt, bitrate),
                        width = width,
                        height = height,
                        fps = fpsInt,
                        bandwidthBps = bitrate,
                        codecFamily = codecFam,
                        containerHint = containerHint,
                        exactSizeBytes = exactBytes,
                        estimatedSizeBytes = estBytes,
                        durationSec = dur,
                        isLive = false,
                        hasMuxedAudio = !hasSeparateAudio,
                        mediaPlaylistUrl = manifestUrl,
                        drmStatus = IdmDrmStatus.NONE,
                        protocolBadge = "DASH",
                        dashTrackPlan = plan,
                        mimeType = mime,
                    )
                )
            }
        }

        return IdmDashParser.ParsedDashManifest(
            baseUrl = rootBaseUrl,
            isLive = false,
            durationSec = maxDurationSec,
            variants = variants,
            audioTracks = audioTracks.sortedByDescending { it.bitrateKbps },
            subtitleTracks = emptyList(),
            manifestDrmStatus = IdmDrmStatus.NONE,
        )
    }

    private data class ParsedSegments(
        val segments: List<IdmDashSegment>,
        val totalDurationSec: Double,
        val totalBytes: Long,
    )

    private fun parseSegments(trackObj: JsonObject, trackBase: String): ParsedSegments {
        val segArr = trackObj.getAsJsonArray("segments") ?: return ParsedSegments(emptyList(), 0.0, 0L)
        val out = ArrayList<IdmDashSegment>(segArr.size())
        var totalDur = 0.0
        var totalBytes = 0L
        for (el in segArr) {
            if (!el.isJsonObject) continue
            val s = el.asJsonObject
            val rawUrl = s.optStr("url")
            if (rawUrl.isBlank()) continue
            val resolvedUrl = IdmHlsParser.resolveRelativeUrl(trackBase, rawUrl)
            val start = s.optDouble("start")
            val end = s.optDouble("end")
            val dur = if (end > start) (end - start) else s.optDouble("duration").coerceAtLeast(0.0)
            val size = s.optLong("size").coerceAtLeast(0L)
            totalDur += dur
            totalBytes += size
            out.add(IdmDashSegment(url = resolvedUrl, durationSec = dur))
        }
        return ParsedSegments(out, totalDur, totalBytes)
    }

    private fun resolveBase(parentUrl: String, relativeBase: String): String {
        if (relativeBase.isBlank()) return parentUrl
        return IdmHlsParser.resolveRelativeUrl(parentUrl, relativeBase)
    }

    private fun JsonObject.optStr(key: String): String =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString.orEmpty()

    private fun JsonObject.optInt(key: String): Int =
        get(key)?.toNumberOrNull()?.toInt() ?: 0

    private fun JsonObject.optLong(key: String): Long =
        get(key)?.toNumberOrNull()?.toLong() ?: 0L

    private fun JsonObject.optDouble(key: String): Double =
        get(key)?.toNumberOrNull() ?: 0.0

    private fun JsonElement.toNumberOrNull(): Double? {
        if (isJsonNull || !isJsonPrimitive) return null
        return runCatching { asDouble }.getOrNull()
    }
}
