package com.deniscerri.ytdl.idm.youtube

import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmCapturedRequest
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmMediaGroup
import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.IdmVideoVariant
import com.deniscerri.ytdl.idm.manifest.IdmHlsParser
import com.deniscerri.ytdl.idm.manifest.IdmStreamCatalog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale

/**
 * Parses compact YouTube player catalog payloads (from `yt_catalog_assist.js` or
 * `/youtubei/v1/player`) into a ranked [IdmMediaGroup]:
 * - Uses Direct-URL Fast Path (`IdmMediaKind.VIDEO`) when adaptive/progressive formats expose
 *   direct `http(s)` URLs without requiring SABR.
 * - Otherwise emits `IdmMediaKind.YOUTUBE_SABR` with full `itag`, `lastModifiedUs`, `xtags`,
 *   HDR badges, and parsed audio track labels (`Original`, `DRC`, `Voice Boost`, dubbed language).
 * - Blocks Widevine/DRM formats (`drmFamilies`) and live streams (`isLiveContent`, Option 1).
 */
object YoutubePlayerResponseParser {

    fun parseToMediaGroup(
        catalogJson: String,
        pageUrl: String,
        hasSabrContext: Boolean,
        sabrStreamingUrl: String = "",
    ): IdmMediaGroup? {
        if (catalogJson.isBlank()) return null
        val root = runCatching { JsonParser.parseString(catalogJson).asJsonObject }.getOrNull() ?: return null
        val vd = root.getAsJsonObject("videoDetails") ?: return null
        val videoId = vd.getStr("videoId")
        if (videoId.isBlank()) return null

        val title = vd.getStr("title").ifBlank { "YouTube Video" }
        val durationSec = vd.getStr("lengthSeconds").toDoubleOrNull() ?: 0.0
        val isLive = vd.getBool("isLiveContent")

        val sd = root.getAsJsonObject("streamingData") ?: JsonObject()
        val serverAbrUrl = sabrStreamingUrl.ifBlank { sd.getStr("serverAbrStreamingUrl") }

        val rawFormats = mutableListOf<Pair<JsonObject, Boolean>>()
        sd.getAsJsonArray("adaptiveFormats")?.forEach { el ->
            if (el.isJsonObject) rawFormats.add(el.asJsonObject to false)
        }
        sd.getAsJsonArray("formats")?.forEach { el ->
            if (el.isJsonObject) rawFormats.add(el.asJsonObject to true)
        }
        if (rawFormats.isEmpty()) {
            val hlsUrl = sd.getStr("hlsManifestUrl").takeIf { it.startsWith("http") }
            val dashUrl = sd.getStr("dashManifestUrl").takeIf { it.startsWith("http") }
            val manifestUrl = hlsUrl ?: dashUrl ?: return null
            val kind = if (hlsUrl != null) IdmMediaKind.HLS else IdmMediaKind.DASH
            val canonicalWatch = "https://www.youtube.com/watch?v=$videoId"
            return IdmMediaGroup(
                groupKey = "yt_$videoId",
                title = title,
                kind = kind,
                sourceRequest = IdmCapturedRequest(
                    url = manifestUrl,
                    topLevelUrl = pageUrl.ifBlank { canonicalWatch },
                ),
                variants = listOf(
                    IdmVideoVariant(
                        id = "yt_manifest_$videoId",
                        label = if (kind == IdmMediaKind.HLS) "HLS Stream" else "DASH Stream",
                        durationSec = durationSec,
                        isLive = isLive,
                        mediaPlaylistUrl = manifestUrl,
                        protocolBadge = kind.name,
                    )
                ),
                isResolved = false,
                isLive = isLive,
                durationSec = durationSec,
                youtubeVideoId = videoId,
            )
        }

        val videoVariants = mutableListOf<IdmVideoVariant>()
        val audioTracks = mutableListOf<IdmAudioTrack>()
        var allDirectUrls = true

        for ((obj, isMuxed) in rawFormats) {
            val itag = obj.getInt("itag")
            if (itag <= 0) continue
            val mimeRaw = obj.getStr("mimeType")
            val mimeLower = mimeRaw.lowercase(Locale.ROOT)
            val codecs = Regex("""codecs="([^"]+)"""").find(mimeRaw)?.groupValues?.get(1).orEmpty()
            val directUrl = obj.getStr("url").takeIf { it.startsWith("http://") || it.startsWith("https://") }
            if (directUrl == null) allDirectUrls = false

            val drmFamilies = obj.getAsJsonArray("drmFamilies")
            val drmStatus = if (drmFamilies != null && drmFamilies.size() > 0) {
                IdmDrmStatus.DRM_WIDEVINE
            } else {
                IdmDrmStatus.NONE
            }

            val lastModifiedUs = obj.getStr("lastModified").toLongOrNull() ?: 0L
            val xtags = obj.getStr("xtags")
            val contentLength = obj.getStr("contentLength").toLongOrNull() ?: -1L
            val bitrate = obj.getLong("bitrate")
            val mediaUrl = directUrl ?: serverAbrUrl.ifBlank { "https://www.youtube.com/watch?v=$videoId" }
            val protocolBadge = if (directUrl != null) {
                if (mimeLower.contains("webm")) "WEBM" else "MP4"
            } else {
                "SABR"
            }

            if (mimeLower.startsWith("video/")) {
                val width = obj.getInt("width")
                val height = obj.getInt("height")
                val fps = obj.getInt("fps")
                val colorInfo = obj.getAsJsonObject("colorInfo")
                val isHdr = colorInfo != null && (
                    colorInfo.getStr("primaries").contains("BT2020", ignoreCase = true) ||
                        colorInfo.getStr("transferCharacteristics").contains("SMPTEST2084", ignoreCase = true) ||
                        colorInfo.getStr("transferCharacteristics").contains("ARIB_STD_B67", ignoreCase = true)
                    )
                val codecFam = IdmHlsParser.inferVideoCodecFamily(codecs)
                val estBytes = if (contentLength <= 0L && bitrate > 0L && durationSec > 0.0) {
                    ((bitrate / 8.0) * durationSec).toLong()
                } else -1L
                val containerHint = if (mimeLower.contains("webm") || codecFam == "VP9") "mkv" else "mp4"
                videoVariants.add(
                    IdmVideoVariant(
                        id = "yt_v_${itag}_${xtags.hashCode()}",
                        label = IdmHlsParser.buildVideoLabel(height, width, fps, bitrate),
                        width = width,
                        height = height,
                        fps = fps,
                        bandwidthBps = bitrate,
                        codecFamily = codecFam,
                        containerHint = containerHint,
                        exactSizeBytes = contentLength,
                        estimatedSizeBytes = estBytes,
                        durationSec = durationSec,
                        isLive = isLive,
                        hasMuxedAudio = isMuxed,
                        mediaPlaylistUrl = mediaUrl,
                        drmStatus = drmStatus,
                        protocolBadge = protocolBadge,
                        itag = itag,
                        lastModifiedUs = lastModifiedUs,
                        xtags = xtags,
                        mimeType = mimeRaw,
                        isHdr = isHdr,
                    )
                )
            } else if (mimeLower.startsWith("audio/")) {
                val codecFam = IdmHlsParser.inferAudioCodecFamily(codecs).ifBlank {
                    if (mimeLower.contains("webm")) "OPUS" else "AAC"
                }
                val parsedX = SabrProtoWire.parseXTags(xtags)
                val trackObj = obj.getAsJsonObject("audioTrack")
                val displayName = trackObj?.getStr("displayName").orEmpty()
                val trackId = trackObj?.getStr("id").orEmpty()
                val isDefault = trackObj?.getBool("audioIsDefault") == true ||
                    (!parsedX.isDrc && !parsedX.isVoiceBoost && !parsedX.isDubbed)
                val kbps = (bitrate / 1000L).toInt()
                val suffixTags = buildList {
                    if (parsedX.isDrc) add("DRC")
                    if (parsedX.isVoiceBoost) add("Voice Boost")
                    if (codecFam.isNotBlank()) add(codecFam)
                    if (kbps > 0) add("${kbps}k")
                }.joinToString(" · ")
                val baseName = displayName.ifBlank {
                    if (parsedX.language.isNotBlank()) {
                        Locale.forLanguageTag(parsedX.language).displayLanguage.ifBlank { parsedX.language }
                    } else "Original"
                }
                val fullLabel = if (suffixTags.isNotBlank()) "$baseName · $suffixTags" else baseName
                audioTracks.add(
                    IdmAudioTrack(
                        id = "yt_a_${itag}_${xtags.hashCode()}",
                        label = fullLabel,
                        language = parsedX.language,
                        codecFamily = codecFam,
                        bitrateKbps = kbps,
                        isDefault = isDefault,
                        mediaUrl = mediaUrl,
                        exactSizeBytes = contentLength,
                        drmStatus = drmStatus,
                        itag = itag,
                        lastModifiedUs = lastModifiedUs,
                        xtags = xtags,
                        mimeType = mimeRaw,
                        audioTrackId = trackId,
                        isDrc = parsedX.isDrc,
                        isVoiceBoost = parsedX.isVoiceBoost,
                    )
                )
            }
        }

        val rankedVideos = IdmStreamCatalog.rankAndDedupVariants(videoVariants)
        val rankedAudio = audioTracks.sortedWith(
            compareByDescending<IdmAudioTrack> { it.isDefault && !it.isDrc && !it.isVoiceBoost }
                .thenByDescending { it.bitrateKbps }
        )
        if (rankedVideos.isEmpty() && rankedAudio.isEmpty()) return null

        val useDirectKind = allDirectUrls && rankedVideos.all { it.protocolBadge != "SABR" }
        val kind = if (useDirectKind) IdmMediaKind.VIDEO else IdmMediaKind.YOUTUBE_SABR
        val canonicalWatch = "https://www.youtube.com/watch?v=$videoId"

        val allDrm = rankedVideos.isNotEmpty() && rankedVideos.all { it.drmStatus.isBlocked }
        return IdmMediaGroup(
            groupKey = "yt_$videoId",
            title = title,
            kind = kind,
            sourceRequest = IdmCapturedRequest(
                url = serverAbrUrl.ifBlank { canonicalWatch },
                topLevelUrl = pageUrl.ifBlank { canonicalWatch },
            ),
            variants = rankedVideos,
            audioTracks = rankedAudio,
            isResolved = true,
            drmStatus = if (allDrm) IdmDrmStatus.DRM_WIDEVINE else IdmDrmStatus.NONE,
            isLive = isLive,
            durationSec = durationSec,
            youtubeVideoId = videoId,
            hasYoutubeSabrContext = hasSabrContext,
        )
    }

    private fun JsonObject.getStr(key: String): String =
        get(key)?.takeIf { !it.isJsonNull }?.asString.orEmpty()

    private fun JsonObject.getInt(key: String): Int =
        get(key)?.takeIf { !it.isJsonNull }?.asInt ?: 0

    private fun JsonObject.getLong(key: String): Long =
        get(key)?.takeIf { !it.isJsonNull }?.asLong ?: 0L

    private fun JsonObject.getBool(key: String): Boolean =
        get(key)?.takeIf { !it.isJsonNull }?.asBoolean ?: false
}
