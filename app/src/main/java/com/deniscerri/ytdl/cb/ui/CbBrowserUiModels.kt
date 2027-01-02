package com.deniscerri.ytdl.cb.ui

import android.graphics.Bitmap

data class CbDetectedMedia(
    val url: String,
    val kind: String,
    val isManifest: Boolean,
    val contentType: String = "",
    val contentLength: Long = 0L,
    val documentUrl: String = "",
    val topLevelUrl: String = "",
    val cookieStoreId: String = "",
    val requestHeaders: Map<String, String> = emptyMap(),
    val etag: String = "",
    val lastModified: String = "",
    val supportsRanges: Boolean = false,
    val suggestedFilename: String = "",
    val manifestBody: String = "",
    val qualityHint: Int = 0,
    val source: String = "network",
    val detectedAtMs: Long = System.currentTimeMillis(),
)

data class CbDomVideoElement(
    val src: String = "",
    val isAudio: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val durationSec: Double = 0.0,
    val currentTimeSec: Double = 0.0,
    val posterUrl: String = "",
)

data class CbDomAssistResult(
    val pageUrl: String = "",
    val pageTitle: String = "",
    val ogTitle: String = "",
    val mediaTitle: String = "",
    val posterUrl: String = "",
    val videoElements: List<CbDomVideoElement> = emptyList(),
    val remoteConfigUrls: List<String> = emptyList(),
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
    val protocolLabel: String = "",
)

data class CbFetchedMediaInfo(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val formats: List<CbFetchedFormat>,
    val thumbnail: Bitmap? = null,
)

data class CbInstalledExtension(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val allowedInPrivateBrowsing: Boolean,
    val optionsPageUrl: String = "",
)

data class CbCuratedExtension(
    val id: String,
    val name: String,
    val summary: String,
    val xpiUrl: String,
)

object CbExtensionCatalog {
    val curated: List<CbCuratedExtension> = listOf(
        CbCuratedExtension(
            id = "uBlock0@raymondhill.net",
            name = "uBlock Origin",
            summary = "Fast, lightweight ad, tracker & malware blocker",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi",
        ),
        CbCuratedExtension(
            id = "jid1-MnnxcxisBPnSXQ@jetpack",
            name = "Privacy Badger",
            summary = "Automatically learns to block invisible trackers (EFF)",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/privacy-badger17/latest.xpi",
        ),
        CbCuratedExtension(
            id = "addon@darkreader.org",
            name = "Dark Reader",
            summary = "Dark theme on every website with custom contrast",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/latest.xpi",
        ),
        CbCuratedExtension(
            id = "sponsorBlocker@ajay.app",
            name = "SponsorBlock",
            summary = "Automatically skip YouTube sponsors, intros & reminders",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/sponsorblock/latest.xpi",
        ),
        CbCuratedExtension(
            id = "jid1-BoFifL9Vbdl2zQ@jetpack",
            name = "Decentraleyes",
            summary = "Emulates common CDN libraries locally to stop CDN tracking",
            xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/decentraleyes/latest.xpi",
        ),
    )
}

data class CbYoutubeTabState(
    val videoId: String,
    val catalogJson: String = "",
    val sabrStreamingUrl: String = "",
    val ustreamerConfigB64: String = "",
    val clientInfoB64: String = "",
    val poTokenB64: String = "",
    val sabrContexts: List<com.deniscerri.ytdl.idm.VortexSabrContextItem> = emptyList(),
) {
    val hasSabrContext: Boolean
        get() = sabrStreamingUrl.isNotBlank() && ustreamerConfigB64.isNotBlank()
}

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
    val youtubeState: CbYoutubeTabState? = null,
    val thumbnail: Bitmap? = null,
    val loadError: CbLoadError? = null,
) {
    val isBlank: Boolean
        get() = url.isBlank() || url == "about:blank"
}
