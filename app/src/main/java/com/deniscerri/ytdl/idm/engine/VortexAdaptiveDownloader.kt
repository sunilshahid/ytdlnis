package com.deniscerri.ytdl.idm.engine

import com.deniscerri.ytdl.idm.IdmByteRange
import com.deniscerri.ytdl.idm.IdmDrmStatus
import com.deniscerri.ytdl.idm.IdmHlsKeyInfo
import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.VortexJobSpec
import com.deniscerri.ytdl.idm.manifest.IdmDashParser
import com.deniscerri.ytdl.idm.manifest.IdmHlsParser
import com.deniscerri.ytdl.idm.network.VortexHeaderSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Concurrent HLS & DASH adaptive stream downloader for Vortex Engine:
 * - Supports HLS (MPEG-TS, fMP4 `#EXT-X-MAP`, `#EXT-X-BYTERANGE`, `#EXT-X-KEY` AES-128, separate
 *   audio playlist) and DASH (SegmentTemplate/Timeline/List + single-file SegmentBase fast path).
 * - Normal mode: concurrent segment pool with atomic `.vortex.meta` segment-bitmap checkpointing
 *   for exact pause/resume & LinkExpired recovery, followed by [VortexRemuxer.remuxDiskFiles].
 * - Private Vault mode: 100% zero-disk bounded RAM sliding window (asymmetric 80/20 video/audio
 *   split for dual tracks), zeroing every segment and AES key in RAM immediately after use,
 *   streaming straight through [VortexRemuxer] into `VaultImporter.ingestStream`.
 */
object VortexAdaptiveDownloader {

    private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
    private const val MAX_SEGMENT_RETRIES = 4
    private const val READ_BUF_SIZE = 32 * 1024

    data class SegmentTask(
        val index: Int,
        val url: String,
        val byteRange: IdmByteRange? = null,
        val keyInfo: IdmHlsKeyInfo? = null,
        val sequence: Long = 0L,
    )

    data class ResolvedTrack(
        val initUrl: String? = null,
        val initRange: IdmByteRange? = null,
        val initDataBase64: String? = null,
        val segments: List<SegmentTask> = emptyList(),
        val isSingleFileUrl: String? = null,
        val isMpegTsHls: Boolean = false,
        val isFmp4: Boolean = false,
        val codecHint: String = "",
        val durationSec: Double = 0.0,
        val drmStatus: IdmDrmStatus = IdmDrmStatus.NONE,
        val isLive: Boolean = false,
    )

    data class ResolvedAdaptivePlan(
        val videoTrack: ResolvedTrack?,
        val audioTrack: ResolvedTrack?,
        val durationSec: Double,
    )

    data class DiskDownloadResult(
        val outputFile: File,
        val outputExt: String,
        val totalBytes: Long,
        val durationSec: Double,
    )

    /**
     * Resolves HLS or DASH manifest(s) into concrete video & optional audio [ResolvedTrack] plans.
     */
    fun resolvePlan(
        client: OkHttpClient,
        spec: VortexJobSpec,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
    ): ResolvedAdaptivePlan {
        val headers = VortexHeaderSanitizer.sanitizeHeaders(spec.headers)
        if (spec.kind == IdmMediaKind.DASH) {
            val mpdText = spec.inlineManifestBody?.takeIf { it.isNotBlank() }
                ?: fetchText(client, spec.url, headers, spec.cookieHeader, spec.netscapeCookies, isCancelled, isVpnBlocked)
            val parsed = IdmDashParser.parse(mpdText, spec.url)
            if (parsed.isLive) {
                throw IOException("Live streams are not supported yet — try yt-dlp")
            }
            if (parsed.manifestDrmStatus.isBlocked) {
                throw IOException("DRM-protected stream cannot be downloaded")
            }
            val chosenVideo = if (spec.audioOnly) null else {
                parsed.variants.firstOrNull { it.dashTrackPlan?.representationId == spec.dashVideoRepId && it.isDownloadable }
                    ?: parsed.variants.firstOrNull { it.isDownloadable }
            }
            val chosenAudio = parsed.audioTracks.firstOrNull { it.dashTrackPlan?.representationId == spec.dashAudioRepId && it.isDownloadable }
                ?: parsed.audioTracks.firstOrNull { it.isDefault && it.isDownloadable }
                ?: parsed.audioTracks.firstOrNull { it.isDownloadable }

            val videoTrack = chosenVideo?.dashTrackPlan?.let { p ->
                ResolvedTrack(
                    initUrl = p.initUrl,
                    initRange = p.initRange,
                    initDataBase64 = p.initDataBase64,
                    segments = p.segments.mapIndexed { idx, s -> SegmentTask(idx, s.url, s.byteRange, null, idx.toLong()) },
                    isSingleFileUrl = if (p.isSingleFileBaseUrl) p.singleFileUrl else null,
                    isMpegTsHls = false,
                    isFmp4 = !p.isSingleFileBaseUrl,
                    codecHint = chosenVideo.codecFamily,
                    durationSec = p.totalDurationSec,
                    drmStatus = p.drmStatus,
                    isLive = p.isLive,
                )
            }
            val audioTrack = chosenAudio?.dashTrackPlan?.let { p ->
                ResolvedTrack(
                    initUrl = p.initUrl,
                    initRange = p.initRange,
                    initDataBase64 = p.initDataBase64,
                    segments = p.segments.mapIndexed { idx, s -> SegmentTask(idx, s.url, s.byteRange, null, idx.toLong()) },
                    isSingleFileUrl = if (p.isSingleFileBaseUrl) p.singleFileUrl else null,
                    isMpegTsHls = false,
                    isFmp4 = !p.isSingleFileBaseUrl,
                    codecHint = chosenAudio.codecFamily,
                    durationSec = p.totalDurationSec,
                    drmStatus = p.drmStatus,
                    isLive = p.isLive,
                )
            }
            if (videoTrack == null && audioTrack == null) {
                throw IOException("No downloadable DASH streams found")
            }
            return ResolvedAdaptivePlan(videoTrack, audioTrack, parsed.durationSec)
        }

        // HLS resolution
        val primaryText = spec.inlineManifestBody?.takeIf { it.isNotBlank() && !it.contains("#EXT-X-STREAM-INF:") }
            ?: fetchText(client, spec.url, headers, spec.cookieHeader, spec.netscapeCookies, isCancelled, isVpnBlocked)

        val resolvedPrimary = when (val parsed = IdmHlsParser.parse(primaryText, spec.url)) {
            is IdmHlsParser.ParsedHls.Media -> parsed.playlist
            is IdmHlsParser.ParsedHls.Master -> {
                val targetVariant = parsed.playlist.variants
                    .filter { it.isDownloadable }
                    .let { list ->
                        if (spec.targetHeight > 0) {
                            list.firstOrNull { it.height == spec.targetHeight } ?: list.maxByOrNull { it.height }
                        } else {
                            list.maxByOrNull { it.height }
                        }
                    } ?: throw IOException("No downloadable HLS variant found")
                val childText = fetchText(
                    client,
                    targetVariant.mediaPlaylistUrl,
                    headers,
                    spec.cookieHeader,
                    spec.netscapeCookies,
                    isCancelled,
                    isVpnBlocked,
                )
                IdmHlsParser.parseMediaPlaylist(childText, targetVariant.mediaPlaylistUrl)
            }
        }
        if (resolvedPrimary.isLive) {
            throw IOException("Live streams are not supported yet — try yt-dlp")
        }
        if (resolvedPrimary.drmStatus.isBlocked) {
            throw IOException("DRM-protected HLS stream cannot be downloaded")
        }

        val effectiveAudioOnly = spec.audioOnly || resolvedPrimary.isAudioOnly
        val primaryCodecHint = if (effectiveAudioOnly) {
            resolvedPrimary.inferredAudioCodec.ifBlank { spec.audioCodecHint }
        } else {
            spec.videoCodecHint
        }
        val primaryTrack = hlsPlaylistToTrack(
            pl = resolvedPrimary,
            codecHint = primaryCodecHint,
        )

        val audioTrack = if (!effectiveAudioOnly && !spec.audioUrl.isNullOrBlank()) {
            val audioText = spec.inlineAudioManifestBody?.takeIf { it.isNotBlank() }
                ?: fetchText(client, spec.audioUrl, headers, spec.cookieHeader, spec.netscapeCookies, isCancelled, isVpnBlocked)
            val audioPl = IdmHlsParser.parseMediaPlaylist(audioText, spec.audioUrl)
            if (audioPl.isLive) throw IOException("Live streams are not supported yet — try yt-dlp")
            if (audioPl.drmStatus.isBlocked) throw IOException("DRM-protected audio track cannot be downloaded")
            hlsPlaylistToTrack(audioPl, audioPl.inferredAudioCodec.ifBlank { spec.audioCodecHint })
        } else {
            null
        }

        return if (effectiveAudioOnly) {
            ResolvedAdaptivePlan(videoTrack = null, audioTrack = primaryTrack, durationSec = primaryTrack.durationSec)
        } else {
            ResolvedAdaptivePlan(videoTrack = primaryTrack, audioTrack = audioTrack, durationSec = primaryTrack.durationSec)
        }
    }

    private fun hlsPlaylistToTrack(
        pl: com.deniscerri.ytdl.idm.IdmHlsMediaPlaylist,
        codecHint: String,
    ): ResolvedTrack {
        val firstInit = pl.segments.firstOrNull { !it.initMapUrl.isNullOrBlank() }
        val isFmp4 = pl.hasInitMap
        val isMpegTs = if (pl.isAudioOnly) {
            !isFmp4 && pl.segments.firstOrNull()?.url?.substringBefore('?')?.endsWith(".ts", ignoreCase = true) == true
        } else {
            !isFmp4
        }
        return ResolvedTrack(
            initUrl = firstInit?.initMapUrl,
            initRange = firstInit?.initMapRange,
            segments = pl.segments.mapIndexed { idx, s ->
                SegmentTask(
                    index = idx,
                    url = s.url,
                    byteRange = s.byteRange,
                    keyInfo = s.keyInfo,
                    sequence = s.sequence,
                )
            },
            isSingleFileUrl = null,
            isMpegTsHls = isMpegTs,
            isFmp4 = isFmp4,
            codecHint = codecHint,
            durationSec = pl.totalDurationSec,
            drmStatus = pl.drmStatus,
            isLive = pl.isLive,
        )
    }

    /**
     * Downloads an HLS/DASH job to disk inside [tempDir] with per-segment resumable checkpoints
     * and remuxes via [VortexRemuxer.remuxDiskFiles] into `File(tempDir, "out/$finalFilename")`.
     */
    suspend fun downloadToDisk(
        client: OkHttpClient,
        processId: String,
        spec: VortexJobSpec,
        tempDir: File,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
    ): DiskDownloadResult {
        if (!tempDir.exists()) tempDir.mkdirs()
        onProgress(
            VortexProgressSnapshot(
                totalBytes = spec.totalBytes,
                activeWorkers = spec.connections,
                statusText = "[Manifest] Resolving ${spec.kind.name} playlist…",
            )
        )
        val plan = resolvePlan(client, spec, isCancelled, isVpnBlocked)
        val headers = VortexHeaderSanitizer.sanitizeHeaders(spec.headers)
        val workers = spec.connections.coerceIn(1, 16)
        val keyCache = ConcurrentHashMap<String, ByteArray>()

        val existingCp = VortexCheckpointStore.load(tempDir)
        val completedVideo = Collections.synchronizedSet(HashSet<Int>().apply {
            existingCp?.completedVideoSegments?.let { addAll(it) }
        })
        val completedAudio = Collections.synchronizedSet(HashSet<Int>().apply {
            existingCp?.completedAudioSegments?.let { addAll(it) }
        })

        val videoSegTotal = plan.videoTrack?.segments?.size ?: 0
        val audioSegTotal = plan.audioTrack?.segments?.size ?: 0
        val totalSegCount = videoSegTotal + audioSegTotal
        val downloadedBytes = AtomicLong(0L)
        val completedSegs = AtomicInteger(0)
        val activePhaseRef = AtomicReference(if (plan.videoTrack != null) "Video" else "Audio")
        val startMs = System.nanoTime() / 1_000_000L
        val lastProgressMs = AtomicLong(0L)

        fun reportProgress(statusText: String = "", force: Boolean = false) {
            val now = System.nanoTime() / 1_000_000L
            if (!force && now - lastProgressMs.get() < 250L) return
            lastProgressMs.set(now)
            val dl = downloadedBytes.get()
            val done = completedSegs.get()
            val elapsedSec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
            val speed = (dl.toDouble() / elapsedSec).toLong().coerceAtLeast(0L)
            val dynEstTotal = if (totalSegCount > 0 && done > 0) {
                (dl.toDouble() * totalSegCount.toDouble() / done.toDouble()).toLong()
            } else {
                -1L
            }
            val estTotal = when {
                spec.totalBytes > 0L && done < 6 -> maxOf(spec.totalBytes, dl)
                dynEstTotal > 0L -> maxOf(dynEstTotal, dl)
                spec.totalBytes > 0L -> maxOf(spec.totalBytes, dl)
                else -> -1L
            }
            val eta = if (estTotal > dl && speed > 0L) (estTotal - dl) / speed else -1L
            val fills = if (totalSegCount > 0) {
                val buckets = workers.coerceIn(1, 8)
                val perBucket = (totalSegCount + buckets - 1) / buckets
                (0 until buckets).map { b ->
                    val startIdx = b * perBucket
                    val endIdx = ((b + 1) * perBucket).coerceAtMost(totalSegCount)
                    val span = (endIdx - startIdx).coerceAtLeast(1)
                    var bucketDone = 0
                    for (idx in startIdx until endIdx) {
                        val isDone = if (idx < videoSegTotal) idx in completedVideo else (idx - videoSegTotal) in completedAudio
                        if (isDone) bucketDone++
                    }
                    bucketDone.toFloat() / span.toFloat()
                }
            } else emptyList()

            val phaseTag = activePhaseRef.get()
            val trackSegInfo = when (phaseTag) {
                "Video" -> if (videoSegTotal > 0) "Video · ${completedVideo.size}/$videoSegTotal" else "Video"
                "Audio" -> if (audioSegTotal > 0) "Audio · ${completedAudio.size}/$audioSegTotal" else "Audio"
                else -> phaseTag
            }

            onProgress(
                VortexProgressSnapshot(
                    downloadedBytes = dl,
                    totalBytes = estTotal,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    activeWorkers = workers,
                    segmentFills = fills,
                    statusText = statusText,
                    phase = trackSegInfo,
                )
            )
        }

        fun persistSegmentCheckpoint() {
            val cp = VortexCheckpointStore.Checkpoint(
                kind = spec.kind.name,
                streamUrl = spec.url,
                audioUrl = spec.audioUrl,
                pageUrl = spec.pageUrl,
                title = spec.title,
                filename = spec.filename,
                container = spec.container,
                audioOnly = spec.audioOnly,
                connections = workers,
                videoCodecHint = spec.videoCodecHint,
                audioCodecHint = spec.audioCodecHint,
                dashVideoRepId = spec.dashVideoRepId,
                dashAudioRepId = spec.dashAudioRepId,
                completedVideoSegments = synchronized(completedVideo) { completedVideo.toList().sorted() },
                completedAudioSegments = synchronized(completedAudio) { completedAudio.toList().sorted() },
                totalVideoSegments = plan.videoTrack?.segments?.size ?: 0,
                totalAudioSegments = plan.audioTrack?.segments?.size ?: 0,
            )
            runCatching { VortexCheckpointStore.save(tempDir, cp) }
        }

        try {
            val videoInput = plan.videoTrack?.let { vt ->
                activePhaseRef.set("Video")
                reportProgress(
                    statusText = if (videoSegTotal > 0) "[Video] Downloading $videoSegTotal segments (${workers}×)…" else "[Video] Downloading video stream…",
                    force = true,
                )
                materializeTrackToDisk(
                    client = client,
                    track = vt,
                    prefix = "v",
                    tempDir = tempDir,
                    headers = headers,
                    cookieHeader = spec.cookieHeader,
                    netscapeCookies = spec.netscapeCookies,
                    workers = workers,
                    completedSet = completedVideo,
                    keyCache = keyCache,
                    downloadedBytes = downloadedBytes,
                    completedSegs = completedSegs,
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                    onSegmentDone = {
                        reportProgress(force = false)
                        if (completedSegs.get() % 8 == 0) persistSegmentCheckpoint()
                    },
                )
            }

            val audioInput = plan.audioTrack?.let { at ->
                activePhaseRef.set("Audio")
                reportProgress(
                    statusText = if (audioSegTotal > 0) "[Audio] Downloading $audioSegTotal segments…" else "[Audio] Downloading audio stream…",
                    force = true,
                )
                materializeTrackToDisk(
                    client = client,
                    track = at,
                    prefix = "a",
                    tempDir = tempDir,
                    headers = headers,
                    cookieHeader = spec.cookieHeader,
                    netscapeCookies = spec.netscapeCookies,
                    workers = workers.coerceAtMost(4),
                    completedSet = completedAudio,
                    keyCache = keyCache,
                    downloadedBytes = downloadedBytes,
                    completedSegs = completedSegs,
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                    onSegmentDone = {
                        reportProgress(force = false)
                        if (completedSegs.get() % 8 == 0) persistSegmentCheckpoint()
                    },
                )
            }

            val initialAudioOnly = spec.audioOnly || videoInput == null
            val resolvedAudioCodec = plan.audioTrack?.codecHint?.ifBlank { spec.audioCodecHint } ?: spec.audioCodecHint
            val outputExt = VortexRemuxer.resolveOutputContainer(
                requestedContainer = spec.container,
                videoCodecHint = plan.videoTrack?.codecHint?.ifBlank { spec.videoCodecHint } ?: spec.videoCodecHint,
                audioCodecHint = resolvedAudioCodec,
                audioOnly = initialAudioOnly,
            )
            val mergeLabel = if (videoInput != null && audioInput != null) {
                "[Merger] Merging video + audio into ${outputExt.uppercase(Locale.US)}…"
            } else {
                "[Merger] Remuxing into ${outputExt.uppercase(Locale.US)}…"
            }
            reportProgress(statusText = mergeLabel, force = true)
            val baseStem = spec.filename.substringBeforeLast('.').ifBlank { "media" }
            val outDir = File(tempDir, "out").apply { mkdirs() }
            var finalOutputExt = outputExt
            var outputFile = File(outDir, "$baseStem.$finalOutputExt")

            val primaryInput = videoInput ?: audioInput ?: throw IOException("No downloaded track available")
            val secondaryInput = if (videoInput != null) audioInput else null
            val isMpegTsHls = (plan.videoTrack?.isMpegTsHls == true) ||
                (videoInput == null && plan.audioTrack?.isMpegTsHls == true)

            try {
                VortexRemuxer.remuxDiskFiles(
                    processId = processId,
                    workDir = tempDir,
                    videoInput = primaryInput.file,
                    audioInput = secondaryInput?.file,
                    outputFile = outputFile,
                    outputExt = finalOutputExt,
                    isMpegTsHls = isMpegTsHls,
                    audioCodecHint = resolvedAudioCodec,
                    audioOnly = initialAudioOnly,
                    useConcatForVideo = primaryInput.isConcatList,
                    useConcatForAudio = secondaryInput?.isConcatList == true,
                    cancelled = isCancelled,
                )
            } catch (ioe: IOException) {
                val msg = ioe.message.orEmpty()
                val looksLikeAudioOnlyStream = !initialAudioOnly &&
                    secondaryInput == null &&
                    (msg.contains("exit 234") || msg.contains("matches no streams", ignoreCase = true) || msg.contains("0:V:0"))
                if (!looksLikeAudioOnlyStream) throw ioe

                val fallbackAudioExt = VortexRemuxer.resolveOutputContainer(
                    requestedContainer = null,
                    videoCodecHint = "",
                    audioCodecHint = resolvedAudioCodec,
                    audioOnly = true,
                )
                finalOutputExt = fallbackAudioExt
                outputFile = File(outDir, "$baseStem.$finalOutputExt")
                reportProgress(
                    statusText = "[Merger] Audio-only stream detected — remuxing into ${finalOutputExt.uppercase(Locale.US)}…",
                    force = true,
                )
                VortexRemuxer.remuxDiskFiles(
                    processId = processId,
                    workDir = tempDir,
                    videoInput = primaryInput.file,
                    audioInput = null,
                    outputFile = outputFile,
                    outputExt = finalOutputExt,
                    isMpegTsHls = isMpegTsHls,
                    audioCodecHint = resolvedAudioCodec,
                    audioOnly = true,
                    useConcatForVideo = primaryInput.isConcatList,
                    useConcatForAudio = false,
                    cancelled = isCancelled,
                )
            }

            VortexCheckpointStore.delete(tempDir)
            return DiskDownloadResult(
                outputFile = outputFile,
                outputExt = finalOutputExt,
                totalBytes = outputFile.length(),
                durationSec = plan.durationSec,
            )
        } catch (t: Throwable) {
            persistSegmentCheckpoint()
            throw t
        } finally {
            keyCache.values.forEach { it.fill(0) }
            keyCache.clear()
        }
    }

    private data class MaterializedTrack(
        val file: File,
        val isConcatList: Boolean,
    )

    private suspend fun materializeTrackToDisk(
        client: OkHttpClient,
        track: ResolvedTrack,
        prefix: String,
        tempDir: File,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        workers: Int,
        completedSet: MutableSet<Int>,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        downloadedBytes: AtomicLong,
        completedSegs: AtomicInteger,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onSegmentDone: () -> Unit,
    ): MaterializedTrack {
        // Fast path: DASH SegmentBase single file -> full multi-connection HTTP Range engine!
        val singleUrl = track.isSingleFileUrl
        if (!singleUrl.isNullOrBlank()) {
            val partFile = File(tempDir, "${prefix}_single.part")
            val res = VortexSegmentedDownloader.downloadToFile(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(
                    url = singleUrl,
                    headers = headers,
                    cookieHeader = cookieHeader,
                    netscapeCookies = netscapeCookies,
                    maxConnections = workers,
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                    onProgress = { snap ->
                        downloadedBytes.set(snap.downloadedBytes)
                        onSegmentDone()
                    },
                ),
                tempDir = tempDir,
                partFile = partFile,
                saveCheckpoints = false,
            )
            return MaterializedTrack(res.file, isConcatList = false)
        }

        val segDir = File(tempDir, "segs_$prefix").apply { mkdirs() }

        // Optional init segment (inline base64 e.g. Vimeo Skyfire, or remote fMP4 / DASH URL)
        val initFile = when {
            !track.initDataBase64.isNullOrBlank() -> {
                val f = File(segDir, "init.seg")
                if (!f.isFile || f.length() == 0L) {
                    val decoded = track.initDataBase64.decodeBase64()?.toByteArray()
                        ?: throw IOException("Invalid inline init segment encoding")
                    f.writeBytes(decoded)
                    downloadedBytes.addAndGet(decoded.size.toLong())
                } else {
                    downloadedBytes.addAndGet(f.length())
                }
                f
            }
            !track.initUrl.isNullOrBlank() -> {
                val f = File(segDir, "init.seg")
                if (!f.isFile || f.length() == 0L) {
                    val bytes = fetchBytesWithRetries(
                        client, track.initUrl, track.initRange, headers, cookieHeader, netscapeCookies, isCancelled, isVpnBlocked,
                    )
                    f.writeBytes(bytes)
                    downloadedBytes.addAndGet(bytes.size.toLong())
                } else {
                    downloadedBytes.addAndGet(f.length())
                }
                f
            }
            else -> null
        }

        val nextIdx = AtomicInteger(0)
        val fatalErr = AtomicReference<Throwable?>(null)
        val segList = track.segments

        coroutineScope {
            val jobs = (0 until workers.coerceAtMost(segList.size.coerceAtLeast(1))).map {
                async(Dispatchers.IO) {
                    while (fatalErr.get() == null) {
                        val idx = nextIdx.getAndIncrement()
                        if (idx >= segList.size) break
                        try {
                            checkGuards(isCancelled, isVpnBlocked)
                            val seg = segList[idx]
                            val segFile = File(segDir, String.format(Locale.US, "%s_%06d.seg", prefix, idx))
                            if (idx in completedSet && segFile.isFile && segFile.length() > 0L) {
                                downloadedBytes.addAndGet(segFile.length())
                                completedSegs.incrementAndGet()
                                onSegmentDone()
                                continue
                            }
                            val raw = fetchBytesWithRetries(
                                client, seg.url, seg.byteRange, headers, cookieHeader, netscapeCookies, isCancelled, isVpnBlocked,
                            )
                            val finalBytes = decryptIfNeeded(
                                client, raw, seg.keyInfo, seg.sequence, headers, cookieHeader, netscapeCookies, keyCache, isCancelled, isVpnBlocked,
                            )
                            if (finalBytes !== raw) raw.fill(0)
                            val tmp = File(segDir, "${segFile.name}.tmp")
                            tmp.writeBytes(finalBytes)
                            if (!tmp.renameTo(segFile)) {
                                segFile.writeBytes(finalBytes)
                                tmp.delete()
                            }
                            downloadedBytes.addAndGet(finalBytes.size.toLong())
                            completedSet.add(idx)
                            completedSegs.incrementAndGet()
                            onSegmentDone()
                        } catch (t: Throwable) {
                            fatalErr.compareAndSet(null, t)
                            break
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
        fatalErr.get()?.let { throw it }

        if (track.isFmp4 || initFile != null) {
            // Stitch init + fMP4 segments sequentially into one ISO-BMFF input file
            val stitched = File(tempDir, "${prefix}_stitched.m4s")
            val buf = ByteArray(64 * 1024)
            FileOutputStream(stitched).use { out ->
                initFile?.inputStream()?.use { it.copyTo(out, buf.size) }
                for (idx in segList.indices) {
                    checkGuards(isCancelled, isVpnBlocked)
                    val segFile = File(segDir, String.format(Locale.US, "%s_%06d.seg", prefix, idx))
                    segFile.inputStream().use { inp ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                out.flush()
            }
            return MaterializedTrack(stitched, isConcatList = false)
        }

        // MPEG-TS HLS: FFmpeg concat demuxer list (zero extra disk copy!)
        val concatFile = File(tempDir, "${prefix}_concat.txt")
        val sb = StringBuilder(segList.size * 48)
        for (idx in segList.indices) {
            val segFile = File(segDir, String.format(Locale.US, "%s_%06d.seg", prefix, idx))
            val escaped = segFile.absolutePath.replace("'", "'\\''")
            sb.append("file '").append(escaped).append("'\n")
        }
        concatFile.writeText(sb.toString(), StandardCharsets.UTF_8)
        return MaterializedTrack(concatFile, isConcatList = true)
    }

    /**
     * Zero-disk Private Vault adaptive streamer:
     * Fetches HLS/DASH video (+ optional audio) segments concurrently inside a strictly bounded
     * RAM sliding window (asymmetric 80/20 split when dual-track), pipes through [VortexRemuxer],
     * zeros every buffer & AES key immediately, and streams muxed output into [consumeOutput].
     */
    fun streamToVault(
        client: OkHttpClient,
        processId: String,
        workDir: File,
        spec: VortexJobSpec,
        maxRamBytes: Int,
        maxWorkers: Int,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
        consumeOutput: (InputStream) -> Unit,
    ): Pair<String, Double> {
        onProgress(
            VortexProgressSnapshot(
                totalBytes = spec.totalBytes,
                activeWorkers = maxWorkers,
                statusText = "[Manifest] Resolving ${spec.kind.name} playlist…",
            )
        )
        val plan = resolvePlan(client, spec, isCancelled, isVpnBlocked)
        val videoTrack = plan.videoTrack ?: throw IOException("Private Vault requires a video stream")
        val audioTrack = plan.audioTrack
        val headers = VortexHeaderSanitizer.sanitizeHeaders(spec.headers)
        val outputExt = VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = videoTrack.codecHint.ifBlank { spec.videoCodecHint },
            audioCodecHint = audioTrack?.codecHint?.ifBlank { spec.audioCodecHint } ?: spec.audioCodecHint,
            audioOnly = false,
        )
        val effectiveWorkers = maxWorkers.coerceIn(1, 8)
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val downloadedBytes = AtomicLong(0L)
        val totalVaultSegs = videoTrack.segments.size + (audioTrack?.segments?.size ?: 0)
        val emittedVaultSegs = AtomicInteger(0)
        val lastProgressMs = AtomicLong(0L)
        val startMs = System.nanoTime() / 1_000_000L

        fun emitVaultProgress() {
            val now = System.nanoTime() / 1_000_000L
            if (now - lastProgressMs.get() < 300L) return
            lastProgressMs.set(now)
            val dl = downloadedBytes.get()
            val done = emittedVaultSegs.get()
            val sec = ((now - startMs).coerceAtLeast(1L)) / 1000.0
            val speed = (dl.toDouble() / sec).toLong().coerceAtLeast(0L)
            val estTotal = when {
                totalVaultSegs > 0 && done > 0 -> maxOf((dl.toDouble() * totalVaultSegs.toDouble() / done.toDouble()).toLong(), dl)
                spec.totalBytes > 0L -> maxOf(spec.totalBytes, dl)
                else -> -1L
            }
            val eta = if (estTotal > dl && speed > 0L) (estTotal - dl) / speed else -1L
            val fills = if (totalVaultSegs > 0) listOf((done.toFloat() / totalVaultSegs.toFloat()).coerceIn(0f, 1f)) else emptyList()
            val phaseLabel = if (totalVaultSegs > 0) {
                if (audioTrack != null) "Video+Audio · $done/$totalVaultSegs" else "Video · $done/$totalVaultSegs"
            } else {
                if (audioTrack != null) "Video+Audio" else "Video"
            }
            onProgress(
                VortexProgressSnapshot(
                    downloadedBytes = dl,
                    totalBytes = estTotal,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    activeWorkers = effectiveWorkers,
                    segmentFills = fills,
                    phase = phaseLabel,
                )
            )
        }

        try {
            if (audioTrack == null) {
                VortexRemuxer.streamSingleToVault(
                    processId = processId,
                    workDir = workDir,
                    outputExt = outputExt,
                    isMpegTsHls = videoTrack.isMpegTsHls,
                    audioCodecHint = spec.audioCodecHint,
                    inputFormatHint = if (videoTrack.isMpegTsHls) "mpegts" else null,
                    cancelled = { isCancelled() || isVpnBlocked() },
                    feedInput = { pipeOut ->
                        runBlocking(Dispatchers.IO) {
                            streamTrackToSink(
                                client = client,
                                track = videoTrack,
                                headers = headers,
                                cookieHeader = spec.cookieHeader,
                                netscapeCookies = spec.netscapeCookies,
                                workers = effectiveWorkers,
                                ramCapBytes = maxRamBytes.coerceAtLeast(4 * 1024 * 1024),
                                keyCache = keyCache,
                                isCancelled = isCancelled,
                                isVpnBlocked = isVpnBlocked,
                                writeChunk = { bytes ->
                                    pipeOut.write(bytes)
                                    downloadedBytes.addAndGet(bytes.size.toLong())
                                    emittedVaultSegs.incrementAndGet()
                                    emitVaultProgress()
                                },
                            )
                        }
                    },
                    consumeOutput = consumeOutput,
                )
            } else {
                // Dual-track Vault streaming with asymmetric 80% video / 20% audio RAM window
                val totalCap = maxRamBytes.coerceAtLeast(6 * 1024 * 1024)
                val videoCap = ((totalCap.toDouble() * 0.80).toInt()).coerceAtLeast(4 * 1024 * 1024)
                val audioCap = (totalCap - videoCap).coerceAtLeast(2 * 1024 * 1024)
                val videoWorkers = (effectiveWorkers - 1).coerceAtLeast(1)
                val audioWorkers = (effectiveWorkers - videoWorkers).coerceIn(1, 2)

                VortexRemuxer.streamDualToVault(
                    processId = processId,
                    workDir = workDir,
                    outputExt = outputExt,
                    isMpegTsHls = videoTrack.isMpegTsHls,
                    audioCodecHint = audioTrack.codecHint.ifBlank { spec.audioCodecHint },
                    cancelled = { isCancelled() || isVpnBlocked() },
                    feedTracks = { feeder ->
                        runBlocking(Dispatchers.IO) {
                            coroutineScope {
                                val vJob = async {
                                    streamTrackToSink(
                                        client = client,
                                        track = videoTrack,
                                        headers = headers,
                                        cookieHeader = spec.cookieHeader,
                                        netscapeCookies = spec.netscapeCookies,
                                        workers = videoWorkers,
                                        ramCapBytes = videoCap,
                                        keyCache = keyCache,
                                        isCancelled = isCancelled,
                                        isVpnBlocked = isVpnBlocked,
                                        writeChunk = { bytes ->
                                            feeder.writeVideo(bytes)
                                            downloadedBytes.addAndGet(bytes.size.toLong())
                                            emittedVaultSegs.incrementAndGet()
                                            emitVaultProgress()
                                        },
                                    )
                                    feeder.finishVideo()
                                }
                                val aJob = async {
                                    streamTrackToSink(
                                        client = client,
                                        track = audioTrack,
                                        headers = headers,
                                        cookieHeader = spec.cookieHeader,
                                        netscapeCookies = spec.netscapeCookies,
                                        workers = audioWorkers,
                                        ramCapBytes = audioCap,
                                        keyCache = keyCache,
                                        isCancelled = isCancelled,
                                        isVpnBlocked = isVpnBlocked,
                                        writeChunk = { bytes ->
                                            feeder.writeAudio(bytes)
                                            downloadedBytes.addAndGet(bytes.size.toLong())
                                            emittedVaultSegs.incrementAndGet()
                                            emitVaultProgress()
                                        },
                                    )
                                    feeder.finishAudio()
                                }
                                vJob.await()
                                aJob.await()
                            }
                        }
                    },
                    consumeOutput = consumeOutput,
                )
            }
            return outputExt to plan.durationSec
        } finally {
            keyCache.values.forEach { it.fill(0) }
            keyCache.clear()
        }
    }

    /**
     * Bounded RAM sliding-window ordered segment streamer for a single track (exempts `nextEmitIdx`
     * so even a giant segment never deadlocks; zeros every segment buffer immediately after [writeChunk]).
     */
    internal suspend fun streamTrackToSink(
        client: OkHttpClient,
        track: ResolvedTrack,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        workers: Int,
        ramCapBytes: Int,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        writeChunk: (ByteArray) -> Unit,
    ) {
        val singleUrl = track.isSingleFileUrl
        if (!singleUrl.isNullOrBlank()) {
            val sinkOut = object : OutputStream() {
                override fun write(b: Int) {
                    val one = byteArrayOf(b.toByte())
                    try {
                        writeChunk(one)
                    } finally {
                        one.fill(0)
                    }
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    val copy = b.copyOfRange(off, off + len)
                    try {
                        writeChunk(copy)
                    } finally {
                        copy.fill(0)
                    }
                }
            }
            VortexSegmentedDownloader.streamToVault(
                baseClient = client,
                config = VortexSegmentedDownloader.RequestConfig(
                    url = singleUrl,
                    headers = headers,
                    cookieHeader = cookieHeader,
                    netscapeCookies = netscapeCookies,
                    maxConnections = workers,
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                ),
                maxRamBytes = ramCapBytes,
                output = sinkOut,
            )
            return
        }

        // Write optional fMP4 init segment first (inline base64 or remote URL), zeroing immediately
        when {
            !track.initDataBase64.isNullOrBlank() -> {
                checkGuards(isCancelled, isVpnBlocked)
                val initBytes = track.initDataBase64.decodeBase64()?.toByteArray()
                    ?: throw IOException("Invalid inline init segment encoding")
                try {
                    writeChunk(initBytes)
                } finally {
                    initBytes.fill(0)
                }
            }
            !track.initUrl.isNullOrBlank() -> {
                checkGuards(isCancelled, isVpnBlocked)
                val initBytes = fetchBytesWithRetries(
                    client, track.initUrl, track.initRange, headers, cookieHeader, netscapeCookies, isCancelled, isVpnBlocked,
                )
                try {
                    writeChunk(initBytes)
                } finally {
                    initBytes.fill(0)
                }
            }
        }

        val segList = track.segments
        if (segList.isEmpty()) return

        val lock = ReentrantLock()
        val spaceAvailable = lock.newCondition()
        val segReady = lock.newCondition()
        val ready = TreeMap<Int, ByteArray>()
        var bufferedBytes = 0L
        var nextEmit = 0
        val nextFetch = AtomicInteger(0)
        val fatalErr = AtomicReference<Throwable?>(null)
        val aborted = AtomicBoolean(false)

        fun abortAll(t: Throwable) {
            fatalErr.compareAndSet(null, t)
            aborted.set(true)
            lock.withLock {
                spaceAvailable.signalAll()
                segReady.signalAll()
            }
        }

        val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val workerJobs = (0 until workers.coerceAtMost(segList.size).coerceAtLeast(1)).map {
                poolScope.async {
                    while (!aborted.get()) {
                        val idx = nextFetch.getAndIncrement()
                        if (idx >= segList.size) break
                        try {
                            checkGuards(isCancelled, isVpnBlocked)
                            lock.withLock {
                                while (!aborted.get() && bufferedBytes >= ramCapBytes && idx != nextEmit) {
                                    spaceAvailable.await()
                                }
                            }
                            if (aborted.get()) break

                            val seg = segList[idx]
                            val raw = fetchBytesWithRetries(
                                client, seg.url, seg.byteRange, headers, cookieHeader, netscapeCookies, isCancelled, isVpnBlocked,
                            )
                            val decrypted = try {
                                decryptIfNeeded(
                                    client, raw, seg.keyInfo, seg.sequence, headers, cookieHeader, netscapeCookies, keyCache, isCancelled, isVpnBlocked,
                                )
                            } catch (t: Throwable) {
                                raw.fill(0)
                                throw t
                            }
                            if (decrypted !== raw) raw.fill(0)

                            lock.withLock {
                                if (aborted.get()) {
                                    decrypted.fill(0)
                                } else {
                                    ready[idx] = decrypted
                                    bufferedBytes += decrypted.size.toLong()
                                    segReady.signalAll()
                                }
                            }
                        } catch (t: Throwable) {
                            abortAll(t)
                            break
                        }
                    }
                }
            }

            while (nextEmit < segList.size) {
                checkGuards(isCancelled, isVpnBlocked)
                val data = lock.withLock {
                    while (!aborted.get() && !ready.containsKey(nextEmit)) {
                        segReady.await()
                    }
                    if (aborted.get()) {
                        throw fatalErr.get() ?: VortexCancelledException()
                    }
                    val bytes = ready.remove(nextEmit)!!
                    bufferedBytes = (bufferedBytes - bytes.size.toLong()).coerceAtLeast(0L)
                    nextEmit++
                    spaceAvailable.signalAll()
                    bytes
                }
                try {
                    writeChunk(data)
                } finally {
                    data.fill(0)
                }
            }

            workerJobs.awaitAll()
            fatalErr.get()?.let { throw it }
        } finally {
            aborted.set(true)
            lock.withLock {
                ready.values.forEach { it.fill(0) }
                ready.clear()
                bufferedBytes = 0L
                spaceAvailable.signalAll()
                segReady.signalAll()
            }
            poolScope.cancel()
        }
    }

    private suspend fun decryptIfNeeded(
        client: OkHttpClient,
        raw: ByteArray,
        keyInfo: IdmHlsKeyInfo?,
        sequence: Long,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
    ): ByteArray {
        if (keyInfo == null || keyInfo.method.equals("NONE", ignoreCase = true)) return raw
        if (!keyInfo.method.equals("AES-128", ignoreCase = true)) {
            throw IOException("Unsupported HLS encryption method: ${keyInfo.method}")
        }
        val keyUrl = keyInfo.uri?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing HLS AES-128 key URI")
        val keyBytes = keyCache[keyUrl] ?: run {
            val fetched = fetchBytesWithRetries(
                client, keyUrl, null, headers, cookieHeader, netscapeCookies, isCancelled, isVpnBlocked,
            )
            val prev = keyCache.putIfAbsent(keyUrl, fetched)
            if (prev != null) {
                fetched.fill(0)
                prev
            } else {
                fetched
            }
        }
        return VortexAesDecryptor.decrypt(raw, keyBytes, keyInfo.ivHex, sequence)
    }

    private fun fetchText(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
    ): String {
        checkGuards(isCancelled, isVpnBlocked)
        val req = buildRequest(url, null, headers, cookieHeader, netscapeCookies)
        val resp = VortexHeaderSanitizer.executeWithSafeRedirects(
            client = client,
            initialRequest = req,
            isVpnBlocked = { isCancelled() || isVpnBlocked() },
            netscapeCookies = netscapeCookies,
        )
        resp.use { r ->
            if (r.code == 401 || r.code == 403 || r.code == 410) throw VortexLinkExpiredException(r.code)
            if (!r.isSuccessful) throw IOException("Manifest HTTP ${r.code}")
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            try {
                r.body.byteStream().use { inp ->
                    while (true) {
                        checkGuards(isCancelled, isVpnBlocked)
                        val n = inp.read(buf)
                        if (n < 0) break
                        if (total + n > MAX_MANIFEST_BYTES) throw IOException("Manifest exceeds size limit")
                        baos.write(buf, 0, n)
                        total += n
                    }
                }
                return String(baos.toByteArray(), StandardCharsets.UTF_8)
            } finally {
                buf.fill(0)
            }
        }
    }

    private suspend fun fetchBytesWithRetries(
        client: OkHttpClient,
        url: String,
        byteRange: IdmByteRange?,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
    ): ByteArray {
        var attempt = 0
        while (true) {
            checkGuards(isCancelled, isVpnBlocked)
            val req = buildRequest(url, byteRange, headers, cookieHeader, netscapeCookies)
            try {
                val resp = VortexHeaderSanitizer.executeWithSafeRedirects(
                    client = client,
                    initialRequest = req,
                    isVpnBlocked = { isCancelled() || isVpnBlocked() },
                    netscapeCookies = netscapeCookies,
                )
                resp.use { r ->
                    if (r.code == 401 || r.code == 403 || r.code == 410) {
                        throw VortexLinkExpiredException(r.code)
                    }
                    if (r.code == 429 || r.code == 503 || r.code >= 500) {
                        if (attempt++ >= MAX_SEGMENT_RETRIES) throw IOException("Segment HTTP ${r.code}")
                        delay(500L * (1L shl attempt.coerceAtMost(3)))
                        return@use
                    }
                    if (!r.isSuccessful) {
                        throw IOException("Segment HTTP ${r.code}")
                    }
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(READ_BUF_SIZE)
                    try {
                        r.body.byteStream().use { inp ->
                            while (true) {
                                checkGuards(isCancelled, isVpnBlocked)
                                val n = inp.read(buf)
                                if (n < 0) break
                                baos.write(buf, 0, n)
                            }
                        }
                        return baos.toByteArray()
                    } finally {
                        buf.fill(0)
                    }
                }
            } catch (t: Throwable) {
                if (t is VortexLinkExpiredException ||
                    t is VortexCancelledException ||
                    t is VortexHeaderSanitizer.VpnBlockedException ||
                    attempt++ >= MAX_SEGMENT_RETRIES
                ) {
                    throw t
                }
                delay(500L * attempt)
            }
        }
    }

    private fun buildRequest(
        url: String,
        byteRange: IdmByteRange?,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
    ): Request {
        val safe = VortexHeaderSanitizer.parseAllowedHttpUrl(url)
            ?: throw IOException("Unsupported segment URL")
        val b = Request.Builder().url(safe)
        for ((k, v) in headers) {
            b.header(k, v)
        }
        val cookie = VortexHeaderSanitizer.resolveCookieHeaderForUrl(
            targetUrl = safe.toString(),
            originalUrl = safe.toString(),
            explicitCookieHeader = cookieHeader,
            netscapeCookies = netscapeCookies,
        )
        if (cookie.isNotEmpty()) {
            b.header("Cookie", cookie)
        }
        if (byteRange != null) {
            b.header("Range", "bytes=${byteRange.start}-${byteRange.endInclusive}")
        }
        return b.build()
    }

    private fun checkGuards(isCancelled: () -> Boolean, isVpnBlocked: () -> Boolean) {
        if (isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
        if (isCancelled()) throw VortexCancelledException()
    }
}
