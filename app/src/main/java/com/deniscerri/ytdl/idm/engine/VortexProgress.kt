package com.deniscerri.ytdl.idm.engine

import java.io.IOException

/**
 * Live telemetry snapshot emitted by Vortex engines for UI progress cards, notifications,
 * and Phase 6's [com.deniscerri.ytdl.idm.ui.VortexSegmentProgressBar].
 */
data class VortexProgressSnapshot(
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val activeWorkers: Int = 0,
    val segmentFills: List<Float> = emptyList(),
    val statusText: String = "",
    val displayLine: String = "",
    val phase: String = "",
) {
    val progressPercent: Int
        get() = when {
            totalBytes > 0L ->
                ((downloadedBytes.coerceAtMost(totalBytes) * 100L) / totalBytes).toInt().coerceIn(0, 100)
            segmentFills.isNotEmpty() ->
                (segmentFills.map { it.coerceIn(0f, 1f) }.average() * 100.0).toInt().coerceIn(0, 100)
            else -> 0
        }
}

class VortexLinkExpiredException(
    val httpCode: Int,
    message: String = "Download link expired (HTTP $httpCode)",
) : IOException(message)

class VortexCancelledException(
    message: String = "Download cancelled",
) : IOException(message)

class SabrFallbackToYtDlp(
    val reason: String,
) : IOException("SABR fallback to yt-dlp: $reason")
