package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.cb.CbCookieSource

enum class IdmMediaKind {
    HLS,
    DASH,
    VIDEO,
    AUDIO,
    YOUTUBE_SABR,
}

enum class IdmDrmStatus {
    NONE,
    HLS_AES_128,
    DRM_WIDEVINE,
    DRM_PLAYREADY,
    DRM_FAIRPLAY,
    DRM_UNKNOWN;

    val isBlocked: Boolean
        get() = this == DRM_WIDEVINE ||
            this == DRM_PLAYREADY ||
            this == DRM_FAIRPLAY ||
            this == DRM_UNKNOWN
}

data class IdmCapturedRequest(
    val url: String,
    val topLevelUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val cookieStoreId: String = "",
    val etag: String? = null,
    val lastModified: String? = null,
    val supportsRanges: Boolean = false,
    val totalBytes: Long = -1L,
    val contentType: String = "",
    val suggestedFilename: String? = null,
)

data class IdmByteRange(
    val start: Long,
    val endInclusive: Long,
) {
    val length: Long get() = (endInclusive - start + 1L).coerceAtLeast(0L)
}

data class IdmHlsKeyInfo(
    val method: String = "NONE",
    val uri: String? = null,
    val ivHex: String? = null,
    val keyFormat: String? = null,
)

data class IdmHlsSegment(
    val url: String,
    val durationSec: Double,
    val sequence: Long,
    val byteRange: IdmByteRange? = null,
    val initMapUrl: String? = null,
    val initMapRange: IdmByteRange? = null,
    val keyInfo: IdmHlsKeyInfo? = null,
    val discontinuitySeq: Int = 0,
)

data class IdmHlsMediaPlaylist(
    val baseUrl: String,
    val segments: List<IdmHlsSegment>,
    val mediaSequence: Long = 0L,
    val targetDurationSec: Double = 0.0,
    val totalDurationSec: Double = 0.0,
    val isLive: Boolean = false,
    val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    val hasInitMap: Boolean = false,
    val isAudioOnly: Boolean = false,
    val inferredAudioCodec: String = "",
)

data class IdmDashSegment(
    val url: String,
    val byteRange: IdmByteRange? = null,
    val durationSec: Double = 0.0,
)

data class IdmDashTrackPlan(
    val representationId: String,
    val mimeType: String,
    val codecs: String = "",
    val initUrl: String? = null,
    val initRange: IdmByteRange? = null,
    val initDataBase64: String? = null,
    val segments: List<IdmDashSegment> = emptyList(),
    val isSingleFileBaseUrl: Boolean = false,
    val singleFileUrl: String? = null,
    val totalDurationSec: Double = 0.0,
    val isLive: Boolean = false,
    val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
)

data class IdmVideoVariant(
    val id: String,
    val label: String,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bandwidthBps: Long = 0L,
    val codecFamily: String = "",
    val containerHint: String = "mp4",
    val exactSizeBytes: Long = -1L,
    val estimatedSizeBytes: Long = -1L,
    val durationSec: Double = 0.0,
    val isLive: Boolean = false,
    val hasMuxedAudio: Boolean = true,
    val audioGroupId: String? = null,
    val mediaPlaylistUrl: String,
    val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    val protocolBadge: String = "",
    val dashTrackPlan: IdmDashTrackPlan? = null,
    val itag: Int = 0,
    val lastModifiedUs: Long = 0L,
    val xtags: String = "",
    val mimeType: String = "",
    val isHdr: Boolean = false,
) {
    val isDownloadable: Boolean
        get() = !drmStatus.isBlocked && !isLive
}

data class IdmAudioTrack(
    val id: String,
    val groupId: String = "",
    val label: String,
    val language: String = "",
    val codecFamily: String = "",
    val bitrateKbps: Int = 0,
    val isDefault: Boolean = false,
    val mediaUrl: String,
    val exactSizeBytes: Long = -1L,
    val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    val dashTrackPlan: IdmDashTrackPlan? = null,
    val itag: Int = 0,
    val lastModifiedUs: Long = 0L,
    val xtags: String = "",
    val mimeType: String = "",
    val audioTrackId: String = "",
    val isDrc: Boolean = false,
    val isVoiceBoost: Boolean = false,
) {
    val isDownloadable: Boolean
        get() = !drmStatus.isBlocked
}

data class IdmSubtitleTrack(
    val id: String,
    val label: String,
    val language: String = "",
    val format: String = "vtt",
    val url: String,
)

data class IdmMediaGroup(
    val groupKey: String,
    val title: String,
    val kind: IdmMediaKind,
    val sourceRequest: IdmCapturedRequest,
    val variants: List<IdmVideoVariant>,
    val audioTracks: List<IdmAudioTrack> = emptyList(),
    val subtitleTracks: List<IdmSubtitleTrack> = emptyList(),
    val isResolved: Boolean = false,
    val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
    val isLive: Boolean = false,
    val durationSec: Double = 0.0,
    val inlineManifestBody: String = "",
    val youtubeVideoId: String = "",
    val hasYoutubeSabrContext: Boolean = false,
    val detectedAtMs: Long = System.currentTimeMillis(),
) {
    val hasDownloadableVariant: Boolean
        get() = variants.any { it.isDownloadable } || (variants.isEmpty() && audioTracks.any { it.isDownloadable })

    val isDrmOnly: Boolean
        get() = !hasDownloadableVariant &&
            (drmStatus.isBlocked ||
                (variants.isNotEmpty() && variants.all { it.drmStatus.isBlocked }) ||
                (variants.isEmpty() && audioTracks.isNotEmpty() && audioTracks.all { it.drmStatus.isBlocked }))
}

data class CbTabIdmState(
    val groups: List<IdmMediaGroup> = emptyList(),
    val downloadableCount: Int = 0,
    val hasDrmOnly: Boolean = false,
    val topQualityBadge: String? = null,
    val unresolvedManifestUrls: List<String> = emptyList(),
)

data class VortexSabrFormatSpec(
    val itag: Int,
    val lastModifiedUs: Long = 0L,
    val xtags: String = "",
    val mimeType: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrateBps: Long = 0L,
    val isHdr: Boolean = false,
    val isDrc: Boolean = false,
    val isVoiceBoost: Boolean = false,
    val audioTrackId: String = "",
    val channels: Int = 2,
)

data class VortexSabrContextItem(
    val type: Int,
    val valueB64: String,
)

data class VortexSabrJobContext(
    val videoId: String,
    val streamingUrl: String,
    val ustreamerConfigB64: String,
    val clientInfoB64: String,
    val poTokenB64: String = "",
    val sabrContexts: List<VortexSabrContextItem> = emptyList(),
    val selectedVideoFormat: VortexSabrFormatSpec? = null,
    val selectedAudioFormat: VortexSabrFormatSpec? = null,
    val durationMs: Long = 0L,
    val canonicalWatchUrl: String = "",
)

data class VortexJobSpec(
    val jobId: String = "",
    val url: String,
    val pageUrl: String = "",
    val audioUrl: String? = null,
    val subtitleUrl: String? = null,
    val kind: IdmMediaKind,
    val title: String,
    val filename: String,
    val headers: Map<String, String> = emptyMap(),
    val cookieHeader: String = "",
    val netscapeCookies: String = "",
    val cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
    val destinationVault: Boolean = true,
    val connections: Int = 8,
    val container: String = "Default",
    val audioOnly: Boolean = false,
    val videoCodecHint: String = "",
    val audioCodecHint: String = "",
    val targetHeight: Int = 0,
    val durationMs: Long = 0L,
    val totalBytes: Long = -1L,
    val etag: String? = null,
    val lastModified: String? = null,
    val inlineManifestBody: String? = null,
    val inlineAudioManifestBody: String? = null,
    val dashVideoRepId: String? = null,
    val dashAudioRepId: String? = null,
    val isDecoy: Boolean = false,
    val sabrContext: VortexSabrJobContext? = null,
)
