package com.deniscerri.ytdl.cb.ui

import android.graphics.Bitmap

data class CbDetectedMedia(
    val url: String,
    val kind: String,
    val isManifest: Boolean,
    val contentType: String = "",
    val contentLength: Long = 0L,
    val documentUrl: String = "",
    val detectedAtMs: Long = System.currentTimeMillis(),
)

data class CbLoadError(
    val url: String,
    val code: Int,
    val category: Int,
    val title: String,
    val description: String,
)

data class CbFetchedFormat(
    val formatId: String,
    val label: String,
    val height: Int,
    val fps: Int,
    val codecLabel: String,
    val ext: String,
    val filesizeBytes: Long,
    val isAudioOnly: Boolean,
    val hasAudio: Boolean,
    val tbrKbps: Double,
)

data class CbFetchedMediaInfo(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val formats: List<CbFetchedFormat>,
    val thumbnail: Bitmap? = null,
)

data class CbTabUiModel(
    val id: String,
    val url: String = "",
    val title: String = "New Tab",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSecure: Boolean = false,
    val desktopMode: Boolean = false,
    val detectedMedia: List<CbDetectedMedia> = emptyList(),
    val thumbnail: Bitmap? = null,
    val loadError: CbLoadError? = null,
) {
    val isBlank: Boolean
        get() = url.isBlank() || url == "about:blank"
}
