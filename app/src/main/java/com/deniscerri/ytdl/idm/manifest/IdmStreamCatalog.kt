package com.deniscerri.ytdl.idm.manifest

import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.ui.CbDetectedMedia
import com.deniscerri.ytdl.cb.ui.CbDomAssistResult
import com.deniscerri.ytdl.idm.CbTabIdmState
import com.deniscerri.ytdl.idm.IdmAudioTrack
import com.deniscerri.ytdl.idm.IdmCapturedRequest
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmMediaGroup
import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.IdmVideoVariant
import java.util.Locale

/**
 * Collapses raw sniffed [CbDetectedMedia] records into deduplicated, ranked [IdmMediaGroup]s:
 * - Expands inline HLS/DASH manifests immediately (zero extra network round-trips).
 * - Nests child HLS playlists (e.g. `720p/index.m3u8`) under their parsed `master.m3u8` group.
 * - Automatically pairs standalone progressive video and audio streams.
 * - Computes dock badge state (`downloadableCount`, `topQualityBadge`, `hasDrmOnly`).
 */
object IdmStreamCatalog {

    fun buildState(
        pageUrl: String,
        pageTitle: String,
        detectedMedia: List<CbDetectedMedia>,
        probedManifestBodies: Map<String, String> = emptyMap(),
        domAssist: CbDomAssistResult? = null,
        extraGroups: List<IdmMediaGroup> = emptyList(),
    ): CbTabIdmState {
        val baseTitle = domAssist?.mediaTitle?.takeIf { it.isNotBlank() }
            ?: domAssist?.ogTitle?.takeIf { it.isNotBlank() }
            ?: domAssist?.pageTitle?.takeIf { it.isNotBlank() }
            ?: pageTitle.takeIf { it.isNotBlank() && it != "New Tab" }
            ?: CbDomainMatcher.extractHostFromUrl(pageUrl).ifBlank { "Web Video" }

        val hasNetworkStream = detectedMedia.any { it.source == "network" }
        val networkMediaUrls = detectedMedia.filter { it.source == "network" }.mapTo(HashSet()) { it.url }
        val mergedMedia = mergeWithDomCandidates(detectedMedia, domAssist, pageUrl, hasNetworkStream)
        val childPlaylistUrls = HashSet<String>()
        val manifestGroups = mutableListOf<IdmMediaGroup>()
        val unresolvedManifests = mutableListOf<String>()
        val progressiveVideos = mutableListOf<CbDetectedMedia>()
        val progressiveAudios = mutableListOf<CbDetectedMedia>()

        // Pass 1: Parse HLS & DASH manifests (master playlists first so children collapse cleanly)
        val manifests = mergedMedia.filter { it.isManifest || it.kind == "HLS" || it.kind == "DASH" }
        val nonManifests = mergedMedia.filterNot { it.isManifest || it.kind == "HLS" || it.kind == "DASH" }

        val masterParsed = mutableListOf<Pair<CbDetectedMedia, IdmHlsParser.MultivariantPlaylist>>()
        val mediaHlsCandidates = mutableListOf<Pair<CbDetectedMedia, IdmHlsParser.ParsedHls.Media>>()
        val dashCandidates = mutableListOf<Pair<CbDetectedMedia, IdmDashParser.ParsedDashManifest>>()
        val pendingManifests = mutableListOf<CbDetectedMedia>()

        for (item in manifests) {
            val body = item.manifestBody.ifBlank { probedManifestBodies[item.url].orEmpty() }
            if (body.isBlank()) {
                pendingManifests.add(item)
                unresolvedManifests.add(item.url)
                continue
            }
            val trimmedBody = body.removePrefix("\uFEFF").trimStart()
            if (item.kind == "DASH" || trimmedBody.contains("<MPD") || trimmedBody.startsWith("{")) {
                val parsed = runCatching { IdmDashParser.parse(body, item.url) }.getOrNull()
                if (parsed != null && (parsed.variants.isNotEmpty() || parsed.audioTracks.isNotEmpty())) {
                    dashCandidates.add(item to parsed)
                } else {
                    pendingManifests.add(item)
                }
            } else {
                val parsed = runCatching { IdmHlsParser.parse(body, item.url) }.getOrNull()
                when (parsed) {
                    is IdmHlsParser.ParsedHls.Master -> {
                        masterParsed.add(item to parsed.playlist)
                        parsed.playlist.variants.forEach { childPlaylistUrls.add(it.mediaPlaylistUrl) }
                        parsed.playlist.audioTracks.forEach { childPlaylistUrls.add(it.mediaUrl) }
                    }
                    is IdmHlsParser.ParsedHls.Media -> {
                        mediaHlsCandidates.add(item to parsed)
                    }
                    null -> pendingManifests.add(item)
                }
            }
        }

        // Enrich master HLS variants with duration/DRM from any captured child media playlists
        val mediaByUrl = mediaHlsCandidates.associate { (m, p) -> m.url to p.playlist }
        for ((item, master) in masterParsed) {
            val sampleChild = master.variants.firstNotNullOfOrNull { mediaByUrl[it.mediaPlaylistUrl] }
            val durationSec = sampleChild?.totalDurationSec ?: 0.0
            val isLive = sampleChild?.isLive ?: false
            val enrichedVariants = rankAndDedupVariants(
                master.variants.map { v ->
                    val child = mediaByUrl[v.mediaPlaylistUrl]
                    val dur = child?.totalDurationSec?.takeIf { it > 0.0 } ?: durationSec
                    val estBytes = if (v.bandwidthBps > 0L && dur > 0.0) {
                        ((v.bandwidthBps / 8.0) * dur).toLong()
                    } else -1L
                    val drm = IdmDrmClassifier.combine(v.drmStatus, child?.drmStatus ?: IdmDrmStatus.NONE)
                    val fallbackH = if (master.variants.size == 1 && v.height <= 0) {
                        item.qualityHint.takeIf { it > 0 } ?: inferHeightFromUrl(item.url)
                    } else 0
                    val resolvedH = if (v.height > 0) v.height else fallbackH
                    val resolvedLabel = if (v.height <= 0 && fallbackH > 0) "${fallbackH}p" else v.label
                    v.copy(
                        label = resolvedLabel,
                        height = resolvedH,
                        durationSec = dur,
                        estimatedSizeBytes = estBytes,
                        isLive = child?.isLive ?: isLive,
                        drmStatus = drm,
                    )
                }
            )
            val allBlocked = (enrichedVariants.isNotEmpty() && enrichedVariants.all { it.drmStatus.isBlocked }) ||
                (enrichedVariants.isEmpty() && master.audioTracks.isNotEmpty() && master.audioTracks.all { it.drmStatus.isBlocked })
            val blockedStatus = enrichedVariants.firstOrNull()?.drmStatus
                ?: master.audioTracks.firstOrNull()?.drmStatus
                ?: master.sessionDrmStatus
            manifestGroups.add(
                IdmMediaGroup(
                    groupKey = "hls_${item.url}",
                    title = cleanGroupTitle(item.suggestedFilename, baseTitle),
                    kind = IdmMediaKind.HLS,
                    sourceRequest = toCapturedRequest(item, pageUrl),
                    variants = enrichedVariants,
                    audioTracks = master.audioTracks,
                    subtitleTracks = master.subtitleTracks,
                    isResolved = true,
                    drmStatus = if (allBlocked) blockedStatus else master.sessionDrmStatus,
                    isLive = isLive,
                    durationSec = durationSec,
                    inlineManifestBody = item.manifestBody.ifBlank { probedManifestBodies[item.url].orEmpty() },
                    detectedAtMs = item.detectedAtMs,
                )
            )
        }

        // Standalone HLS media playlists (NOT already nested as children of a master playlist)
        for ((item, parsed) in mediaHlsCandidates) {
            if (item.url in childPlaylistUrls) continue
            val pl = parsed.playlist
            if (pl.isAudioOnly) {
                val codec = pl.inferredAudioCodec.ifBlank { "AAC" }
                val audioTrack = IdmAudioTrack(
                    id = "hls_a_single_${item.url.hashCode()}",
                    label = IdmHlsParser.buildAudioLabel("Audio", "", codec, 0),
                    codecFamily = codec,
                    isDefault = true,
                    mediaUrl = item.url,
                    drmStatus = pl.drmStatus,
                )
                manifestGroups.add(
                    IdmMediaGroup(
                        groupKey = "hls_${item.url}",
                        title = cleanGroupTitle(item.suggestedFilename, baseTitle),
                        kind = IdmMediaKind.HLS,
                        sourceRequest = toCapturedRequest(item, pageUrl),
                        variants = emptyList(),
                        audioTracks = listOf(audioTrack),
                        isResolved = true,
                        drmStatus = pl.drmStatus,
                        isLive = pl.isLive,
                        durationSec = pl.totalDurationSec,
                        inlineManifestBody = item.manifestBody.ifBlank { probedManifestBodies[item.url].orEmpty() },
                        detectedAtMs = item.detectedAtMs,
                    )
                )
                continue
            }
            val h = item.qualityHint.takeIf { it > 0 } ?: inferHeightFromUrl(item.url)
            val label = if (h > 0) "${h}p" else "HLS Stream"
            val variant = IdmVideoVariant(
                id = "hls_single_${item.url.hashCode()}",
                label = label,
                height = h,
                durationSec = pl.totalDurationSec,
                isLive = pl.isLive,
                hasMuxedAudio = true,
                mediaPlaylistUrl = item.url,
                drmStatus = pl.drmStatus,
                protocolBadge = "HLS",
            )
            manifestGroups.add(
                IdmMediaGroup(
                    groupKey = "hls_${item.url}",
                    title = cleanGroupTitle(item.suggestedFilename, baseTitle),
                    kind = IdmMediaKind.HLS,
                    sourceRequest = toCapturedRequest(item, pageUrl),
                    variants = listOf(variant),
                    isResolved = true,
                    drmStatus = pl.drmStatus,
                    isLive = pl.isLive,
                    durationSec = pl.totalDurationSec,
                    inlineManifestBody = item.manifestBody.ifBlank { probedManifestBodies[item.url].orEmpty() },
                    detectedAtMs = item.detectedAtMs,
                )
            )
        }

        // DASH manifests
        for ((item, dash) in dashCandidates) {
            val ranked = rankAndDedupVariants(dash.variants)
            manifestGroups.add(
                IdmMediaGroup(
                    groupKey = "dash_${item.url}",
                    title = cleanGroupTitle(item.suggestedFilename, baseTitle),
                    kind = IdmMediaKind.DASH,
                    sourceRequest = toCapturedRequest(item, pageUrl),
                    variants = ranked,
                    audioTracks = dash.audioTracks.sortedByDescending { it.bitrateKbps },
                    subtitleTracks = dash.subtitleTracks,
                    isResolved = true,
                    drmStatus = dash.manifestDrmStatus,
                    isLive = dash.isLive,
                    durationSec = dash.durationSec,
                    inlineManifestBody = item.manifestBody.ifBlank { probedManifestBodies[item.url].orEmpty() },
                    detectedAtMs = item.detectedAtMs,
                )
            )
        }

        // Unresolved manifests (will be probed on-demand via TRANSACT_PROBE_MANIFEST_ASYNC)
        for (item in pendingManifests) {
            if (item.url in childPlaylistUrls) continue
            val kind = if (item.kind == "DASH") IdmMediaKind.DASH else IdmMediaKind.HLS
            val h = item.qualityHint.takeIf { it > 0 } ?: inferHeightFromUrl(item.url)
            val fallbackLabel = if (kind == IdmMediaKind.DASH) "DASH Stream" else "HLS Stream"
            manifestGroups.add(
                IdmMediaGroup(
                    groupKey = "${kind.name.lowercase(Locale.ROOT)}_${item.url}",
                    title = cleanGroupTitle(item.suggestedFilename, baseTitle),
                    kind = kind,
                    sourceRequest = toCapturedRequest(item, pageUrl),
                    variants = listOf(
                        IdmVideoVariant(
                            id = "pending_${item.url.hashCode()}",
                            label = if (h > 0) "${h}p" else fallbackLabel,
                            height = h,
                            mediaPlaylistUrl = item.url,
                            protocolBadge = kind.name,
                        )
                    ),
                    isResolved = false,
                    detectedAtMs = item.detectedAtMs,
                )
            )
        }

        // Collapse per-quality single-variant HLS playlists (e.g. separate 1080p/720p/480p/240p
        // master.m3u8 URLs from JSON source lists) into ONE unified quality picker group.
        val consolidatedManifestGroups = consolidatePerQualityHlsGroups(
            groups = manifestGroups,
            fallbackTitle = baseTitle,
            hasNetworkStream = hasNetworkStream,
            networkMediaUrls = networkMediaUrls,
        )

        // Pass 2: Separate progressive VIDEO vs AUDIO streams and auto-pair when split
        for (item in nonManifests) {
            if (item.kind.equals("AUDIO", ignoreCase = true) || item.contentType.startsWith("audio/", ignoreCase = true)) {
                progressiveAudios.add(item)
            } else {
                progressiveVideos.add(item)
            }
        }

        val pairedAudioTracks = progressiveAudios.mapIndexed { idx, audio ->
            val ext = inferExtFromMimeOrUrl(audio.contentType, audio.url, "m4a")
            IdmAudioTrack(
                id = "prog_a_${idx}_${audio.url.hashCode()}",
                label = cleanGroupTitle(audio.suggestedFilename, "Audio (${ext.uppercase(Locale.ROOT)})"),
                codecFamily = ext.uppercase(Locale.ROOT),
                isDefault = idx == 0,
                mediaUrl = audio.url,
                exactSizeBytes = audio.contentLength.takeIf { it > 0L } ?: -1L,
            )
        }

        val progressiveGroups = mutableListOf<IdmMediaGroup>()
        if (progressiveVideos.isNotEmpty()) {
            val domDim = domAssist?.videoElements?.firstOrNull { it.height > 0 }
            val variants = progressiveVideos.mapIndexed { idx, vid ->
                val ext = inferExtFromMimeOrUrl(vid.contentType, vid.url, "mp4")
                val urlRes = vid.qualityHint.takeIf { it > 0 } ?: inferHeightFromUrl(vid.url)
                val height = if (urlRes > 0) urlRes else (domDim?.height ?: 0)
                val width = if (urlRes > 0) 0 else (domDim?.width ?: 0)
                val label = if (height > 0) "${height}p ${ext.uppercase(Locale.ROOT)}" else "Source ${ext.uppercase(Locale.ROOT)}"
                IdmVideoVariant(
                    id = "prog_v_${idx}_${vid.url.hashCode()}",
                    label = label,
                    width = width,
                    height = height,
                    containerHint = ext,
                    exactSizeBytes = vid.contentLength.takeIf { it > 0L } ?: -1L,
                    durationSec = domDim?.durationSec ?: 0.0,
                    hasMuxedAudio = pairedAudioTracks.isEmpty(),
                    mediaPlaylistUrl = vid.url,
                    protocolBadge = ext.uppercase(Locale.ROOT),
                    mimeType = vid.contentType,
                )
            }
            val primary = progressiveVideos.first()
            progressiveGroups.add(
                IdmMediaGroup(
                    groupKey = "video_${primary.url}",
                    title = cleanGroupTitle(primary.suggestedFilename, baseTitle),
                    kind = IdmMediaKind.VIDEO,
                    sourceRequest = toCapturedRequest(primary, pageUrl),
                    variants = rankAndDedupVariants(variants),
                    audioTracks = pairedAudioTracks,
                    isResolved = true,
                    durationSec = domDim?.durationSec ?: 0.0,
                    detectedAtMs = primary.detectedAtMs,
                )
            )
        } else if (pairedAudioTracks.isNotEmpty()) {
            val primary = progressiveAudios.first()
            progressiveGroups.add(
                IdmMediaGroup(
                    groupKey = "audio_${primary.url}",
                    title = cleanGroupTitle(primary.suggestedFilename, baseTitle),
                    kind = IdmMediaKind.AUDIO,
                    sourceRequest = toCapturedRequest(primary, pageUrl),
                    variants = emptyList(),
                    audioTracks = pairedAudioTracks,
                    isResolved = true,
                    detectedAtMs = primary.detectedAtMs,
                )
            )
        }

        val allGroups = (extraGroups + consolidatedManifestGroups + progressiveGroups)
            .distinctBy { it.groupKey }
            .sortedWith(
                compareByDescending<IdmMediaGroup> { groupPriorityTier(it) }
                    .thenByDescending { g -> g.variants.filter { it.isDownloadable }.maxOfOrNull { it.height } ?: 0 }
                    .thenByDescending { g ->
                        g.variants.filter { it.isDownloadable }.maxOfOrNull {
                            maxOf(it.exactSizeBytes, it.estimatedSizeBytes)
                        } ?: -1L
                    }
                    .thenByDescending { it.detectedAtMs }
            )

        val downloadableGroups = allGroups.filter { it.hasDownloadableVariant }
        val hasDrmOnly = downloadableGroups.isEmpty() && allGroups.any { it.isDrmOnly }
        val bestVariant = downloadableGroups
            .flatMap { it.variants }
            .filter { it.isDownloadable }
            .maxWithOrNull(
                compareBy<IdmVideoVariant> { it.height }
                    .thenBy { it.fps }
                    .thenBy { it.bandwidthBps }
            )
        val topBadge = when {
            bestVariant != null && bestVariant.height >= 4320 -> "8K"
            bestVariant != null && bestVariant.height >= 2880 -> "5K"
            bestVariant != null && bestVariant.height >= 2160 -> "4K"
            bestVariant != null && bestVariant.height > 0 ->
                if (bestVariant.fps >= 48) "${bestVariant.height}p${bestVariant.fps}" else "${bestVariant.height}p"
            downloadableGroups.size > 1 -> downloadableGroups.size.toString()
            downloadableGroups.size == 1 && (
                downloadableGroups.first().kind == IdmMediaKind.AUDIO ||
                    (downloadableGroups.first().variants.isEmpty() && downloadableGroups.first().audioTracks.isNotEmpty())
                ) -> "Audio"
            else -> null
        }

        val prioritizedUnresolved = unresolvedManifests
            .filterNot { it in childPlaylistUrls }
            .distinct()
            .sortedByDescending { u -> if (u in networkMediaUrls) 1 else 0 }

        return CbTabIdmState(
            groups = allGroups,
            downloadableCount = downloadableGroups.size,
            hasDrmOnly = hasDrmOnly,
            topQualityBadge = topBadge,
            unresolvedManifestUrls = prioritizedUnresolved,
        )
    }

    private fun consolidatePerQualityHlsGroups(
        groups: List<IdmMediaGroup>,
        fallbackTitle: String,
        hasNetworkStream: Boolean,
        networkMediaUrls: Set<String>,
    ): List<IdmMediaGroup> {
        val singleVariantHls = groups.filter { g ->
            g.kind == IdmMediaKind.HLS &&
                g.variants.size == 1 &&
                g.variants.first().height > 0 &&
                g.audioTracks.isEmpty()
        }
        val distinctHeights = singleVariantHls.map { it.variants.first().height }.distinct()
        val hasNetworkSingleHls = singleVariantHls.any { it.sourceRequest.url in networkMediaUrls }
        val baseList = if (singleVariantHls.size >= 2 && distinctHeights.size >= 2 && (!hasNetworkStream || hasNetworkSingleHls)) {
            val toMergeKeys = singleVariantHls.mapTo(HashSet()) { it.groupKey }
            val remaining = groups.filterNot { it.groupKey in toMergeKeys }

            val knownDuration = singleVariantHls.maxOfOrNull { it.durationSec } ?: 0.0
            val mergedVariants = rankAndDedupVariants(
                singleVariantHls.map { g ->
                    val v = g.variants.first()
                    val dur = v.durationSec.takeIf { it > 0.0 } ?: knownDuration
                    val estBytes = if (v.estimatedSizeBytes <= 0L && v.bandwidthBps > 0L && dur > 0.0) {
                        ((v.bandwidthBps / 8.0) * dur).toLong()
                    } else {
                        v.estimatedSizeBytes
                    }
                    v.copy(durationSec = dur, estimatedSizeBytes = estBytes)
                }
            )
            val anchor = singleVariantHls.firstOrNull { it.sourceRequest.url in networkMediaUrls && it.isResolved }
                ?: singleVariantHls.firstOrNull { it.sourceRequest.url in networkMediaUrls }
                ?: singleVariantHls.firstOrNull { it.isResolved }
                ?: singleVariantHls.first()
            val combined = anchor.copy(
                groupKey = "hls_merged_${anchor.sourceRequest.topLevelUrl.ifBlank { anchor.sourceRequest.url }}",
                title = anchor.title.ifBlank { fallbackTitle },
                variants = mergedVariants,
                isResolved = singleVariantHls.any { it.isResolved },
                durationSec = knownDuration,
                detectedAtMs = singleVariantHls.maxOf { it.detectedAtMs },
            )
            listOf(combined) + remaining
        } else {
            groups
        }

        // When any webRequest-observed network stream exists on the tab, never allow unmerged
        // DOM-scraped manifest URLs to spawn separate unrelated Video 2..N groups.
        if (!hasNetworkStream) return baseList
        return baseList.filter { grp ->
            grp.groupKey.startsWith("hls_merged_") || grp.sourceRequest.url in networkMediaUrls
        }
    }

    private fun groupPriorityTier(group: IdmMediaGroup): Int {
        if (!group.hasDownloadableVariant) return 0
        val bestHeight = group.variants.filter { it.isDownloadable }.maxOfOrNull { it.height } ?: 0
        val maxBytes = group.variants.filter { it.isDownloadable }.maxOfOrNull {
            maxOf(it.exactSizeBytes, it.estimatedSizeBytes)
        } ?: -1L
        return when {
            group.kind == IdmMediaKind.YOUTUBE_SABR -> 5
            (group.kind == IdmMediaKind.HLS || group.kind == IdmMediaKind.DASH) && group.isResolved -> 4
            group.kind == IdmMediaKind.HLS || group.kind == IdmMediaKind.DASH -> 3
            group.kind == IdmMediaKind.VIDEO && (maxBytes >= 5L * 1024L * 1024L || bestHeight >= 720) -> 2
            group.kind == IdmMediaKind.VIDEO && (maxBytes <= 0L || maxBytes >= 2L * 1024L * 1024L) -> 2
            else -> 1
        }
    }

    private fun mergeWithDomCandidates(
        detected: List<CbDetectedMedia>,
        dom: CbDomAssistResult?,
        pageUrl: String,
        hasNetworkStream: Boolean,
    ): List<CbDetectedMedia> {
        if (dom == null || dom.videoElements.isEmpty()) return detected
        val existingUrls = detected.mapTo(HashSet()) { it.url }
        val extra = dom.videoElements.mapNotNull { el ->
            if (el.src.isBlank() || el.src in existingUrls) return@mapNotNull null
            if (!el.src.startsWith("http://") && !el.src.startsWith("https://")) return@mapNotNull null
            val lower = el.src.lowercase(Locale.ROOT)
            val pathOnly = lower.substringBefore('?').substringBefore('#')
            val kind = when {
                lower.contains(".m3u8") -> "HLS"
                lower.contains(".mpd") || pathOnly.endsWith("/playlist.json") || pathOnly.endsWith("/master.json") -> "DASH"
                el.isAudio -> "AUDIO"
                else -> "VIDEO"
            }
            val inferredH = el.height.takeIf { it > 0 } ?: inferHeightFromUrl(el.src)
            // When the tab already has webRequest-observed network streams, only include DOM
            // sibling per-quality HLS URLs (height > 0) so they can enrich/merge with the active
            // stream — never spawn separate unrelated Video 2..N groups from page scrapes.
            if (hasNetworkStream && !(kind == "HLS" && inferredH > 0)) {
                return@mapNotNull null
            }
            CbDetectedMedia(
                url = el.src,
                kind = kind,
                isManifest = kind == "HLS" || kind == "DASH",
                documentUrl = pageUrl,
                topLevelUrl = pageUrl,
                qualityHint = inferredH,
                source = "dom",
            )
        }
        return detected + extra
    }

    internal fun rankAndDedupVariants(variants: List<IdmVideoVariant>): List<IdmVideoVariant> {
        val sorted = variants.sortedWith(
            compareByDescending<IdmVideoVariant> { it.isDownloadable }
                .thenByDescending { it.height }
                .thenByDescending { it.fps }
                .thenByDescending { codecRank(it.codecFamily) }
                .thenByDescending { it.bandwidthBps }
                .thenByDescending { it.exactSizeBytes }
        )
        val seen = HashSet<String>()
        val out = mutableListOf<IdmVideoVariant>()
        for (v in sorted) {
            val fpsTier = if (v.fps >= 48) "60" else "30"
            val key = if (v.height > 0) {
                "${v.height}_${fpsTier}_${v.codecFamily}_${v.protocolBadge}_${v.drmStatus}_${v.isHdr}"
            } else {
                v.id
            }
            if (seen.add(key)) out.add(v)
        }
        return out
    }

    private fun codecRank(codec: String): Int = when (codec.uppercase(Locale.ROOT)) {
        "H.264" -> 4
        "VP9" -> 3
        "HEVC" -> 2
        "AV1" -> 1
        else -> 0
    }

    private fun toCapturedRequest(media: CbDetectedMedia, pageUrl: String): IdmCapturedRequest =
        IdmCapturedRequest(
            url = media.url,
            topLevelUrl = media.topLevelUrl.ifBlank { media.documentUrl.ifBlank { pageUrl } },
            headers = media.requestHeaders,
            cookieStoreId = media.cookieStoreId,
            etag = media.etag.takeIf { it.isNotBlank() },
            lastModified = media.lastModified.takeIf { it.isNotBlank() },
            supportsRanges = media.supportsRanges,
            totalBytes = media.contentLength.takeIf { it > 0L } ?: -1L,
            contentType = media.contentType,
            suggestedFilename = media.suggestedFilename.takeIf { it.isNotBlank() },
        )

    private fun cleanGroupTitle(suggestedFilename: String?, fallback: String): String {
        val raw = suggestedFilename?.trim()?.takeIf { it.isNotBlank() } ?: return fallback
        val lower = raw.lowercase(Locale.ROOT)
        if (lower in setOf("master.m3u8", "index.m3u8", "playlist.m3u8", "manifest.mpd")) return fallback
        return raw.substringBeforeLast('.').ifBlank { fallback }
    }

    private fun inferExtFromMimeOrUrl(mime: String, url: String, fallback: String): String {
        val m = mime.lowercase(Locale.ROOT).substringBefore(';').trim()
        return when {
            m == "video/mp4" || m == "video/quicktime" -> "mp4"
            m == "video/webm" || m == "audio/webm" -> "webm"
            m == "video/x-matroska" -> "mkv"
            m == "audio/mp4" || m == "audio/x-m4a" || m == "audio/aac" -> "m4a"
            m == "audio/mpeg" -> "mp3"
            m == "audio/opus" || m == "audio/ogg" -> "opus"
            m == "audio/flac" -> "flac"
            else -> {
                val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
                val ext = path.substringAfterLast('.', "")
                if (ext in setOf("mp4", "m4v", "mkv", "webm", "mov", "flv", "m4a", "mp3", "opus", "ogg", "aac")) {
                    ext
                } else {
                    fallback
                }
            }
        }
    }

    private fun inferHeightFromUrl(url: String): Int {
        val m = Regex("(?:^|[_/\\-.=?])(4320|2880|2160|1440|1080|720|540|480|360|240)p?(?:$|[_/\\-.&])", RegexOption.IGNORE_CASE)
            .find(url) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }
}
