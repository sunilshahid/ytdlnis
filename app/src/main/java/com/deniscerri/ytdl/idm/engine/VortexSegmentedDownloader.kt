package com.deniscerri.ytdl.idm.engine

import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.network.VortexHeaderSanitizer
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

/**
 * Native multi-connection HTTP Range downloader with IDM-style dynamic work-stealing:
 * - Zero-RTT probe: opens `GET` with `Range: bytes=0-` so Worker #0 starts streaming immediately
 *   with zero wasted `HEAD` round-trip.
 * - Dynamic work-stealing: when any worker finishes early, it bisects the slowest active worker's
 *   remaining byte range (`>= 2 * MIN_STEAL_REMAINING`) via lock-coordinated `AtomicLong` bounds.
 * - Safe resume: persists atomic `.vortex.meta` checkpoints and validates `If-Range` (`ETag` /
 *   `Last-Modified`); transparently restarts from byte 0 if the remote file changed (`200 OK`).
 * - Adaptive rate-limit protection: halves worker concurrency with backoff on HTTP `429` / `503`.
 * - Vault zero-disk streaming mode: concurrent ordered chunk fetcher into a strictly bounded RAM
 *   sliding window that exempts `nextEmitIndex` (deadlock-free) and zeros every buffer after write.
 */
object VortexSegmentedDownloader {

    const val MIN_SPLIT_FILE_BYTES: Long = 1L * 1024L * 1024L // 1 MiB
    const val MIN_STEAL_REMAINING: Long = 512L * 1024L        // 512 KiB
    const val VAULT_CHUNK_SIZE: Int = 512 * 1024              // 512 KiB
    private const val READ_BUFFER_BYTES: Int = 64 * 1024      // 64 KiB
    private const val MAX_RETRIES_PER_SLICE: Int = 4

    data class RequestConfig(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val cookieHeader: String = "",
        val netscapeCookies: String = "",
        val maxConnections: Int = 8,
        val phaseLabel: String = "Download",
        val isCancelled: () -> Boolean = { false },
        val isVpnBlocked: () -> Boolean = { false },
        val onProgress: (VortexProgressSnapshot) -> Unit = {},
    )

    data class DownloadResult(
        val file: File,
        val totalBytes: Long,
        val etag: String?,
        val lastModified: String?,
    )

    private class SegmentSlice(
        val id: Int,
        val start: Long,
        initialCursor: Long,
        initialEndInclusive: Long,
    ) {
        val cursor = AtomicLong(initialCursor)
        val endInclusive = AtomicLong(initialEndInclusive)
        @Volatile var active: Boolean = false
        @Volatile var completed: Boolean = initialCursor > initialEndInclusive

        fun remaining(): Long = (endInclusive.get() - cursor.get() + 1L).coerceAtLeast(0L)

        fun fillFraction(): Float {
            val span = (endInclusive.get() - start + 1L).coerceAtLeast(1L)
            val done = (cursor.get() - start).coerceIn(0L, span)
            return done.toFloat() / span.toFloat()
        }
    }

    private class SpeedTracker {
        private var lastSampleMs = System.nanoTime() / 1_000_000L
        private var lastBytes = 0L
        private var emaSpeed = 0.0

        @Synchronized
        fun sample(downloadedBytes: Long, totalBytes: Long): Pair<Long, Long> {
            val nowMs = System.nanoTime() / 1_000_000L
            val dtMs = (nowMs - lastSampleMs).coerceAtLeast(1L)
            val delta = (downloadedBytes - lastBytes).coerceAtLeast(0L)
            if (dtMs >= 200L) {
                val inst = (delta.toDouble() * 1000.0) / dtMs.toDouble()
                emaSpeed = if (emaSpeed <= 0.0) inst else (0.3 * inst + 0.7 * emaSpeed)
                lastSampleMs = nowMs
                lastBytes = downloadedBytes
            }
            val speed = emaSpeed.toLong().coerceAtLeast(0L)
            val eta = if (totalBytes > 0L && speed > 0L && downloadedBytes < totalBytes) {
                ((totalBytes - downloadedBytes) / speed).coerceAtLeast(0L)
            } else {
                -1L
            }
            return speed to eta
        }
    }

    /**
     * Downloads [config.url] into [partFile] inside [tempDir] with atomic `.vortex.meta`
     * checkpointing and dynamic multi-connection work-stealing.
     */
    suspend fun downloadToFile(
        baseClient: OkHttpClient,
        config: RequestConfig,
        tempDir: File,
        partFile: File,
        checkpointBase: VortexCheckpointStore.Checkpoint? = null,
        saveCheckpoints: Boolean = true,
    ): DownloadResult {
        if (!tempDir.exists()) tempDir.mkdirs()
        var allowResume = saveCheckpoints
        var attemptRestart = 0
        while (true) {
            val existingCheckpoint = if (allowResume && partFile.isFile) {
                VortexCheckpointStore.load(tempDir)?.takeIf {
                    it.totalBytes > 0L && it.ranges.isNotEmpty()
                }
            } else {
                null
            }

            try {
                return executeFileDownloadAttempt(
                    baseClient = baseClient,
                    config = config,
                    tempDir = tempDir,
                    partFile = partFile,
                    resumeCheckpoint = existingCheckpoint,
                    checkpointBase = checkpointBase,
                    saveCheckpoints = saveCheckpoints,
                )
            } catch (_: IfRangeMismatchRestartException) {
                if (attemptRestart++ >= 1) {
                    throw IOException("Remote file changed repeatedly during download")
                }
                allowResume = false
                VortexCheckpointStore.delete(tempDir)
                runCatching { partFile.delete() }
            }
        }
    }

    private class IfRangeMismatchRestartException : IOException("Remote entity changed; restarting from byte 0")

    private suspend fun executeFileDownloadAttempt(
        baseClient: OkHttpClient,
        config: RequestConfig,
        tempDir: File,
        partFile: File,
        resumeCheckpoint: VortexCheckpointStore.Checkpoint?,
        checkpointBase: VortexCheckpointStore.Checkpoint?,
        saveCheckpoints: Boolean,
    ): DownloadResult {
        checkGuard(config)
        val safeUrl = VortexHeaderSanitizer.parseAllowedHttpUrl(config.url)
            ?: throw IOException("Unsupported download URL")
        val sanitizedHeaders = VortexHeaderSanitizer.sanitizeHeaders(config.headers)
        val effectiveWorkers = config.maxConnections.coerceIn(1, 16)

        val schedulerLock = ReentrantLock()
        val allSlices = mutableListOf<SegmentSlice>()
        val pendingSlices = ArrayDeque<SegmentSlice>()
        val nextSliceId = AtomicInteger(0)
        val downloadedBytes = AtomicLong(0L)
        val activeWorkerCount = AtomicInteger(0)
        val dynamicWorkerCap = AtomicInteger(effectiveWorkers)
        val fatalError = AtomicReference<Throwable?>(null)
        val speedTracker = SpeedTracker()
        val lastProgressMs = AtomicLong(0L)
        val lastCheckpointMs = AtomicLong(0L)

        var totalBytes: Long
        var etag: String?
        var lastModified: String?
        var initialOpenResponse: Response? = null
        var singleStreamOnly = false

        if (resumeCheckpoint != null) {
            totalBytes = resumeCheckpoint.totalBytes
            etag = resumeCheckpoint.etag
            lastModified = resumeCheckpoint.lastModified
            var alreadyDone = 0L
            for (r in resumeCheckpoint.ranges) {
                val slice = SegmentSlice(
                    id = nextSliceId.getAndIncrement(),
                    start = r.start,
                    initialCursor = r.currentOffset.coerceIn(r.start, r.endInclusive + 1L),
                    initialEndInclusive = r.endInclusive,
                )
                alreadyDone += (slice.cursor.get() - slice.start).coerceAtLeast(0L)
                allSlices.add(slice)
                if (!slice.completed) {
                    pendingSlices.addLast(slice)
                }
            }
            downloadedBytes.set(alreadyDone)
            if (pendingSlices.isEmpty() && partFile.isFile && partFile.length() == totalBytes) {
                return DownloadResult(partFile, totalBytes, etag, lastModified)
            }
        } else {
            // Zero-RTT probe: GET with Range: bytes=0-
            val probeClient = VortexHttpClientFactory.createWorkerClient(baseClient, preferHttp1 = true)
            val probeResp = executeWithHttp1Fallback(
                baseClient = baseClient,
                preferredClient = probeClient,
                url = safeUrl.toString(),
                headers = sanitizedHeaders,
                cookieHeader = config.cookieHeader,
                netscapeCookies = config.netscapeCookies,
                rangeHeader = "bytes=0-",
                ifRange = null,
                config = config,
            )

            when (probeResp.code) {
                206 -> {
                    val cr = parseContentRangeTotal(probeResp.header("Content-Range"))
                    totalBytes = cr ?: probeResp.body.contentLength()
                    etag = probeResp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    lastModified = probeResp.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
                    initialOpenResponse = probeResp
                    if (totalBytes >= MIN_SPLIT_FILE_BYTES && effectiveWorkers > 1) {
                        val parts = effectiveWorkers.coerceAtMost(((totalBytes + MIN_STEAL_REMAINING - 1L) / MIN_STEAL_REMAINING).toInt().coerceAtLeast(1))
                        val chunkLen = totalBytes / parts
                        for (i in 0 until parts) {
                            val start = i * chunkLen
                            val end = if (i == parts - 1) totalBytes - 1L else ((i + 1) * chunkLen - 1L)
                            val slice = SegmentSlice(nextSliceId.getAndIncrement(), start, start, end)
                            allSlices.add(slice)
                            pendingSlices.addLast(slice)
                        }
                    } else {
                        singleStreamOnly = true
                    }
                }
                200 -> {
                    totalBytes = probeResp.body.contentLength()
                    etag = probeResp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    lastModified = probeResp.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
                    initialOpenResponse = probeResp
                    singleStreamOnly = true
                }
                416 -> {
                    probeResp.close()
                    val fallbackResp = executeWithHttp1Fallback(
                        baseClient = baseClient,
                        preferredClient = probeClient,
                        url = safeUrl.toString(),
                        headers = sanitizedHeaders,
                        cookieHeader = config.cookieHeader,
                        netscapeCookies = config.netscapeCookies,
                        rangeHeader = null,
                        ifRange = null,
                        config = config,
                    )
                    handleHttpStatusOrThrow(fallbackResp)
                    totalBytes = fallbackResp.body.contentLength()
                    etag = fallbackResp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                    lastModified = fallbackResp.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
                    initialOpenResponse = fallbackResp
                    singleStreamOnly = true
                }
                else -> {
                    handleHttpStatusOrThrow(probeResp)
                    throw IOException("Unexpected HTTP ${probeResp.code}")
                }
            }
        }

        fun persistCheckpointNow() {
            if (!saveCheckpoints || totalBytes <= 0L || allSlices.isEmpty()) return
            val snapshotRanges = schedulerLock.withLock {
                allSlices.map {
                    VortexCheckpointStore.ByteRangeCheckpoint(
                        start = it.start,
                        currentOffset = it.cursor.get(),
                        endInclusive = it.endInclusive.get(),
                    )
                }
            }
            val cp = (checkpointBase ?: VortexCheckpointStore.Checkpoint(
                kind = IdmMediaKind.VIDEO.name,
                streamUrl = config.url,
                connections = effectiveWorkers,
            )).copy(
                streamUrl = config.url,
                totalBytes = totalBytes,
                etag = etag,
                lastModified = lastModified,
                ranges = snapshotRanges,
            )
            runCatching { VortexCheckpointStore.save(tempDir, cp) }
        }

        fun emitProgress(force: Boolean = false) {
            val nowMs = System.nanoTime() / 1_000_000L
            if (!force && nowMs - lastProgressMs.get() < 200L) return
            lastProgressMs.set(nowMs)
            val dl = downloadedBytes.get()
            val (speed, eta) = speedTracker.sample(dl, totalBytes)
            val fills = schedulerLock.withLock {
                if (allSlices.isEmpty()) {
                    if (totalBytes > 0L) listOf((dl.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)) else emptyList()
                } else {
                    allSlices.map { it.fillFraction() }
                }
            }
            config.onProgress(
                VortexProgressSnapshot(
                    downloadedBytes = dl,
                    totalBytes = totalBytes,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    activeWorkers = activeWorkerCount.get(),
                    segmentFills = fills,
                    phase = config.phaseLabel,
                )
            )
            if (saveCheckpoints && nowMs - lastCheckpointMs.get() >= 1_500L) {
                lastCheckpointMs.set(nowMs)
                persistCheckpointNow()
            }
        }

        if (singleStreamOnly) {
            val resp = initialOpenResponse ?: throw IOException("Missing response body")
            try {
                activeWorkerCount.set(1)
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(0L)
                    val channel = raf.channel
                    var offset = 0L
                    val buf = ByteArray(READ_BUFFER_BYTES)
                    resp.body.byteStream().use { input ->
                        while (true) {
                            checkGuard(config)
                            val n = input.read(buf)
                            if (n < 0) break
                            writeAllAt(channel, buf, n, offset)
                            offset += n
                            downloadedBytes.set(offset)
                            emitProgress(false)
                        }
                    }
                    if (totalBytes <= 0L) totalBytes = offset
                }
                emitProgress(true)
                return DownloadResult(partFile, totalBytes, etag, lastModified)
            } finally {
                activeWorkerCount.set(0)
                resp.close()
            }
        }

        val raf = RandomAccessFile(partFile, "rw")
        try {
            if (resumeCheckpoint == null || partFile.length() != totalBytes) {
                raf.setLength(totalBytes)
            }
            val channel = raf.channel
            val ifRangeToken = etag ?: lastModified

            fun claimOrStealSlice(): SegmentSlice? = schedulerLock.withLock {
                if (pendingSlices.isNotEmpty()) {
                    val s = pendingSlices.removeFirst()
                    s.active = true
                    return@withLock s
                }
                // Work-stealing: bisect the active slice with the largest remaining byte span
                var victim: SegmentSlice? = null
                var maxRem = 0L
                for (s in allSlices) {
                    if (!s.completed && s.active) {
                        val rem = s.remaining()
                        if (rem > maxRem) {
                            maxRem = rem
                            victim = s
                        }
                    }
                }
                if (victim != null && maxRem >= 2L * MIN_STEAL_REMAINING) {
                    val cur = victim.cursor.get()
                    val oldEnd = victim.endInclusive.get()
                    val remNow = oldEnd - cur + 1L
                    if (remNow >= 2L * MIN_STEAL_REMAINING) {
                        val newVictimEnd = cur + (remNow / 2L) - 1L
                        val stealStart = newVictimEnd + 1L
                        if (victim.endInclusive.compareAndSet(oldEnd, newVictimEnd)) {
                            val stolen = SegmentSlice(
                                id = nextSliceId.getAndIncrement(),
                                start = stealStart,
                                initialCursor = stealStart,
                                initialEndInclusive = oldEnd,
                            ).apply { active = true }
                            allSlices.add(stolen)
                            return@withLock stolen
                        }
                    }
                }
                null
            }

            val workerCount = effectiveWorkers.coerceAtMost(allSlices.size.coerceAtLeast(1))
            val probeResponseRef = AtomicReference(initialOpenResponse)

            coroutineScope {
                val jobs = (0 until workerCount).map { workerIdx ->
                    async(Dispatchers.IO) {
                        val workerClient = VortexHttpClientFactory.createWorkerClient(baseClient, preferHttp1 = true)
                        var currentSlice: SegmentSlice? = null
                        val buf = ByteArray(READ_BUFFER_BYTES)
                        try {
                            while (fatalError.get() == null && !config.isCancelled() && !config.isVpnBlocked()) {
                                if (workerIdx >= dynamicWorkerCap.get() && workerIdx > 0) {
                                    break
                                }
                                currentSlice = if (workerIdx == 0 && probeResponseRef.get() != null) {
                                    schedulerLock.withLock {
                                        if (pendingSlices.isNotEmpty()) {
                                            pendingSlices.removeFirst().also { it.active = true }
                                        } else null
                                    }
                                } else {
                                    claimOrStealSlice()
                                }
                                val slice = currentSlice ?: break
                                activeWorkerCount.incrementAndGet()
                                try {
                                    var retries = 0
                                    while (slice.cursor.get() <= slice.endInclusive.get()) {
                                        if (fatalError.get() != null) break
                                        checkGuard(config)

                                        val reusedProbe = if (workerIdx == 0 && slice.cursor.get() == 0L) {
                                            probeResponseRef.getAndSet(null)
                                        } else null

                                        val response = reusedProbe ?: executeWithHttp1Fallback(
                                            baseClient = baseClient,
                                            preferredClient = workerClient,
                                            url = safeUrl.toString(),
                                            headers = sanitizedHeaders,
                                            cookieHeader = config.cookieHeader,
                                            netscapeCookies = config.netscapeCookies,
                                            rangeHeader = "bytes=${slice.cursor.get()}-${slice.endInclusive.get()}",
                                            ifRange = ifRangeToken,
                                            config = config,
                                        )

                                        try {
                                            val code = response.code
                                            if (code == 429 || code == 503) {
                                                response.close()
                                                val prevCap = dynamicWorkerCap.get()
                                                val nextCap = (prevCap / 2).coerceAtLeast(1)
                                                dynamicWorkerCap.compareAndSet(prevCap, nextCap)
                                                if (workerIdx >= nextCap && workerIdx > 0) {
                                                    schedulerLock.withLock {
                                                        slice.active = false
                                                        if (!slice.completed) pendingSlices.addLast(slice)
                                                    }
                                                    return@async
                                                }
                                                if (retries++ >= MAX_RETRIES_PER_SLICE) {
                                                    throw IOException("Server rate limited (HTTP $code)")
                                                }
                                                delay(800L * (1L shl retries.coerceAtMost(3)))
                                                continue
                                            }
                                            if (code == 401 || code == 403 || code == 410) {
                                                response.close()
                                                throw VortexLinkExpiredException(code)
                                            }
                                            if (code == 200 && (slice.cursor.get() > 0L || resumeCheckpoint != null)) {
                                                // If-Range entity changed on server!
                                                response.close()
                                                throw IfRangeMismatchRestartException()
                                            }
                                            if (code != 206 && code != 200) {
                                                response.close()
                                                if (retries++ < MAX_RETRIES_PER_SLICE && code >= 500) {
                                                    delay(500L * retries)
                                                    continue
                                                }
                                                throw IOException("Segment HTTP error $code")
                                            }

                                            val input = response.body.byteStream()
                                            while (true) {
                                                if (fatalError.get() != null) break
                                                checkGuard(config)
                                                val cur = slice.cursor.get()
                                                val end = slice.endInclusive.get()
                                                if (cur > end) break
                                                val rem = end - cur + 1L
                                                val maxRead = min(buf.size.toLong(), rem).toInt()
                                                val n = input.read(buf, 0, maxRead)
                                                if (n < 0) break
                                                if (n == 0) continue

                                                // Re-check endInclusive in case another worker stole tail bytes during read
                                                val endNow = slice.endInclusive.get()
                                                val allowed = (endNow - cur + 1L).coerceAtLeast(0L)
                                                val toWrite = min(n.toLong(), allowed).toInt()
                                                if (toWrite > 0) {
                                                    writeAllAt(channel, buf, toWrite, cur)
                                                    slice.cursor.addAndGet(toWrite.toLong())
                                                    downloadedBytes.addAndGet(toWrite.toLong())
                                                    emitProgress(false)
                                                }
                                                if (cur + toWrite - 1L >= endNow) break
                                            }
                                            if (slice.cursor.get() > slice.endInclusive.get()) {
                                                break
                                            }
                                            // Premature EOF before slice end — retry remaining sub-range
                                            if (retries++ >= MAX_RETRIES_PER_SLICE) {
                                                throw IOException("Connection dropped prematurely on segment ${slice.id}")
                                            }
                                            delay(400L * retries)
                                        } catch (t: Throwable) {
                                            if (t is VortexLinkExpiredException ||
                                                t is VortexCancelledException ||
                                                t is VortexHeaderSanitizer.VpnBlockedException ||
                                                t is IfRangeMismatchRestartException
                                            ) {
                                                throw t
                                            }
                                            if (retries++ >= MAX_RETRIES_PER_SLICE) {
                                                throw t
                                            }
                                            delay(500L * retries)
                                        } finally {
                                            response.close()
                                        }
                                    }

                                    schedulerLock.withLock {
                                        slice.active = false
                                        if (slice.cursor.get() > slice.endInclusive.get()) {
                                            slice.completed = true
                                        }
                                    }
                                } finally {
                                    activeWorkerCount.decrementAndGet()
                                }
                            }
                        } catch (t: Throwable) {
                            fatalError.compareAndSet(null, t)
                            currentSlice?.let { s ->
                                schedulerLock.withLock { s.active = false }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
            probeResponseRef.getAndSet(null)?.close()

            val err = fatalError.get()
            if (err != null) {
                if (err !is IfRangeMismatchRestartException) {
                    persistCheckpointNow()
                }
                throw err
            }
            checkGuard(config)

            val incomplete = schedulerLock.withLock { allSlices.any { !it.completed } }
            if (incomplete) {
                persistCheckpointNow()
                throw IOException("Download ended with incomplete segments")
            }

            emitProgress(true)
            return DownloadResult(partFile, totalBytes, etag, lastModified)
        } finally {
            runCatching { raf.close() }
        }
    }

    /**
     * Zero-disk Private Vault multi-connection streaming producer:
     * Fetches sequential chunks concurrently into a strictly bounded RAM sliding window
     * (`maxRamBytes`), always exempting `nextEmitIndex` so it can never deadlock, writes them
     * strictly in order into [output], and zeros every chunk buffer (`fill(0)`) immediately.
     */
    suspend fun streamToVault(
        baseClient: OkHttpClient,
        config: RequestConfig,
        maxRamBytes: Int,
        output: OutputStream,
    ): Long {
        checkGuard(config)
        val safeUrl = VortexHeaderSanitizer.parseAllowedHttpUrl(config.url)
            ?: throw IOException("Unsupported Vault stream URL")
        val sanitizedHeaders = VortexHeaderSanitizer.sanitizeHeaders(config.headers)
        val effectiveWorkers = config.maxConnections.coerceIn(1, 8)
        val ramCap = maxRamBytes.coerceAtLeast(VAULT_CHUNK_SIZE * 2)
        val speedTracker = SpeedTracker()
        val lastProgressMs = AtomicLong(0L)

        val probeClient = VortexHttpClientFactory.createWorkerClient(baseClient, preferHttp1 = true)
        val probeResp = executeWithHttp1Fallback(
            baseClient = baseClient,
            preferredClient = probeClient,
            url = safeUrl.toString(),
            headers = sanitizedHeaders,
            cookieHeader = config.cookieHeader,
            netscapeCookies = config.netscapeCookies,
            rangeHeader = "bytes=0-",
            ifRange = null,
            config = config,
        )

        var totalBytes = -1L
        var supportsRanges = false
        var etag: String? = null
        var lastModified: String? = null
        var activeProbe: Response = probeResp

        when (probeResp.code) {
            206 -> {
                totalBytes = parseContentRangeTotal(probeResp.header("Content-Range"))
                    ?: probeResp.body.contentLength()
                etag = probeResp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                lastModified = probeResp.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
                supportsRanges = totalBytes > VAULT_CHUNK_SIZE.toLong() && effectiveWorkers > 1
            }
            200 -> {
                totalBytes = probeResp.body.contentLength()
                supportsRanges = false
            }
            416 -> {
                probeResp.close()
                activeProbe = executeWithHttp1Fallback(
                    baseClient = baseClient,
                    preferredClient = probeClient,
                    url = safeUrl.toString(),
                    headers = sanitizedHeaders,
                    cookieHeader = config.cookieHeader,
                    netscapeCookies = config.netscapeCookies,
                    rangeHeader = null,
                    ifRange = null,
                    config = config,
                )
                handleHttpStatusOrThrow(activeProbe)
                totalBytes = activeProbe.body.contentLength()
                supportsRanges = false
            }
            else -> {
                handleHttpStatusOrThrow(probeResp)
                throw IOException("Unexpected HTTP ${probeResp.code}")
            }
        }

        // Single-stream fallback (or small file <= 512 KiB) — zero disk, zero buffers leaked
        if (!supportsRanges) {
            val buf = ByteArray(READ_BUFFER_BYTES)
            var written = 0L
            try {
                activeProbe.use { resp ->
                    resp.body.byteStream().use { input ->
                        while (true) {
                            checkGuard(config)
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            output.write(buf, 0, n)
                            written += n
                            val nowMs = System.nanoTime() / 1_000_000L
                            if (nowMs - lastProgressMs.get() >= 250L) {
                                lastProgressMs.set(nowMs)
                                val (speed, eta) = speedTracker.sample(written, totalBytes)
                                config.onProgress(
                                    VortexProgressSnapshot(
                                        downloadedBytes = written,
                                        totalBytes = totalBytes,
                                        speedBytesPerSec = speed,
                                        etaSeconds = eta,
                                        activeWorkers = 1,
                                    )
                                )
                            }
                        }
                    }
                }
                output.flush()
                return written
            } finally {
                buf.fill(0)
            }
        }

        // Multi-connection bounded RAM sliding window
        val totalChunks = ((totalBytes + VAULT_CHUNK_SIZE - 1L) / VAULT_CHUNK_SIZE).toInt()
        val ifRangeToken = etag ?: lastModified
        val windowLock = ReentrantLock()
        val spaceAvailable = windowLock.newCondition()
        val chunkReady = windowLock.newCondition()
        val readyChunks = TreeMap<Int, ByteArray>()
        var bufferedBytes = 0L
        var nextEmitIdx = 0
        val nextFetchIdx = AtomicInteger(1) // Chunk 0 read straight from Zero-RTT probe!
        val fatalError = AtomicReference<Throwable?>(null)
        val aborted = AtomicBoolean(false)

        fun signalAbort(t: Throwable) {
            fatalError.compareAndSet(null, t)
            aborted.set(true)
            windowLock.withLock {
                spaceAvailable.signalAll()
                chunkReady.signalAll()
            }
        }

        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Pump chunk 0 immediately from the open probe response (Zero-RTT)
            val chunk0Len = min(VAULT_CHUNK_SIZE.toLong(), totalBytes).toInt()
            val chunk0 = ByteArray(chunk0Len)
            try {
                activeProbe.use { resp ->
                    readExact(resp.body.byteStream(), chunk0, chunk0Len, config)
                }
                output.write(chunk0, 0, chunk0Len)
                nextEmitIdx = 1
            } finally {
                chunk0.fill(0)
            }

            var writtenTotal = chunk0Len.toLong()
            val workers = (0 until effectiveWorkers.coerceAtMost((totalChunks - 1).coerceAtLeast(1))).map {
                workerScope.async {
                    val workerClient = VortexHttpClientFactory.createWorkerClient(baseClient, preferHttp1 = true)
                    while (!aborted.get()) {
                        val idx = nextFetchIdx.getAndIncrement()
                        if (idx >= totalChunks) break
                        try {
                            checkGuard(config)
                            // Enforce RAM window cap while ALWAYS exempting `nextEmitIdx` so it can never deadlock
                            windowLock.withLock {
                                while (!aborted.get() && bufferedBytes >= ramCap && idx != nextEmitIdx) {
                                    spaceAvailable.await()
                                }
                            }
                            if (aborted.get()) break

                            val start = idx.toLong() * VAULT_CHUNK_SIZE.toLong()
                            val end = min(start + VAULT_CHUNK_SIZE.toLong() - 1L, totalBytes - 1L)
                            val expectedLen = (end - start + 1L).toInt()
                            val chunkBytes = fetchVaultChunkWithRetries(
                                baseClient = baseClient,
                                workerClient = workerClient,
                                url = safeUrl.toString(),
                                headers = sanitizedHeaders,
                                cookieHeader = config.cookieHeader,
                                netscapeCookies = config.netscapeCookies,
                                start = start,
                                end = end,
                                expectedLen = expectedLen,
                                ifRange = ifRangeToken,
                                config = config,
                            )

                            windowLock.withLock {
                                if (aborted.get()) {
                                    chunkBytes.fill(0)
                                } else {
                                    readyChunks[idx] = chunkBytes
                                    bufferedBytes += chunkBytes.size.toLong()
                                    chunkReady.signalAll()
                                }
                            }
                        } catch (t: Throwable) {
                            signalAbort(t)
                            break
                        }
                    }
                }
            }

            // Emitter loop: writes strictly in-order and zeros every chunk immediately
            while (nextEmitIdx < totalChunks) {
                checkGuard(config)
                val nextBytes: ByteArray = windowLock.withLock {
                    while (!aborted.get() && !readyChunks.containsKey(nextEmitIdx)) {
                        chunkReady.await()
                    }
                    if (aborted.get()) {
                        throw fatalError.get() ?: VortexCancelledException()
                    }
                    val data = readyChunks.remove(nextEmitIdx)!!
                    bufferedBytes = (bufferedBytes - data.size.toLong()).coerceAtLeast(0L)
                    nextEmitIdx++
                    spaceAvailable.signalAll()
                    data
                }
                try {
                    output.write(nextBytes)
                    writtenTotal += nextBytes.size.toLong()
                } finally {
                    nextBytes.fill(0)
                }
                val nowMs = System.nanoTime() / 1_000_000L
                if (nowMs - lastProgressMs.get() >= 250L) {
                    lastProgressMs.set(nowMs)
                    val (speed, eta) = speedTracker.sample(writtenTotal, totalBytes)
                    config.onProgress(
                        VortexProgressSnapshot(
                            downloadedBytes = writtenTotal,
                            totalBytes = totalBytes,
                            speedBytesPerSec = speed,
                            etaSeconds = eta,
                            activeWorkers = effectiveWorkers,
                            phase = config.phaseLabel,
                        )
                    )
                }
            }

            workers.awaitAll()
            fatalError.get()?.let { throw it }
            output.flush()
            return writtenTotal
        } finally {
            aborted.set(true)
            windowLock.withLock {
                readyChunks.values.forEach { it.fill(0) }
                readyChunks.clear()
                bufferedBytes = 0L
                spaceAvailable.signalAll()
                chunkReady.signalAll()
            }
            workerScope.cancel()
        }
    }

    private suspend fun fetchVaultChunkWithRetries(
        baseClient: OkHttpClient,
        workerClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        start: Long,
        end: Long,
        expectedLen: Int,
        ifRange: String?,
        config: RequestConfig,
    ): ByteArray {
        var retries = 0
        while (true) {
            checkGuard(config)
            val resp = executeWithHttp1Fallback(
                baseClient = baseClient,
                preferredClient = workerClient,
                url = url,
                headers = headers,
                cookieHeader = cookieHeader,
                netscapeCookies = netscapeCookies,
                rangeHeader = "bytes=$start-$end",
                ifRange = ifRange,
                config = config,
            )
            try {
                if (resp.code == 401 || resp.code == 403 || resp.code == 410) {
                    throw VortexLinkExpiredException(resp.code)
                }
                if (resp.code == 429 || resp.code == 503 || resp.code >= 500) {
                    if (retries++ >= MAX_RETRIES_PER_SLICE) {
                        throw IOException("Vault chunk failed (HTTP ${resp.code})")
                    }
                    delay(600L * retries)
                    continue
                }
                if (resp.code != 206) {
                    throw IOException("Unexpected HTTP ${resp.code} on ranged Vault chunk")
                }
                val out = ByteArray(expectedLen)
                try {
                    readExact(resp.body.byteStream(), out, expectedLen, config)
                    return out
                } catch (t: Throwable) {
                    out.fill(0)
                    throw t
                }
            } catch (t: Throwable) {
                if (t is VortexLinkExpiredException ||
                    t is VortexCancelledException ||
                    t is VortexHeaderSanitizer.VpnBlockedException ||
                    retries++ >= MAX_RETRIES_PER_SLICE
                ) {
                    throw t
                }
                delay(500L * retries)
            } finally {
                resp.close()
            }
        }
    }

    private fun readExact(
        input: InputStream,
        dest: ByteArray,
        expectedLen: Int,
        config: RequestConfig,
    ) {
        var offset = 0
        while (offset < expectedLen) {
            checkGuard(config)
            val n = input.read(dest, offset, expectedLen - offset)
            if (n < 0) throw IOException("Truncated chunk read ($offset / $expectedLen bytes)")
            offset += n
        }
    }

    private fun executeWithHttp1Fallback(
        baseClient: OkHttpClient,
        preferredClient: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        rangeHeader: String?,
        ifRange: String?,
        config: RequestConfig,
    ): Response {
        val req = buildRangeRequest(url, headers, cookieHeader, netscapeCookies, rangeHeader, ifRange)
        return try {
            VortexHeaderSanitizer.executeWithSafeRedirects(
                client = preferredClient,
                initialRequest = req,
                isVpnBlocked = { config.isCancelled() || config.isVpnBlocked() },
                netscapeCookies = netscapeCookies,
            )
        } catch (firstErr: IOException) {
            if (firstErr is VortexHeaderSanitizer.VpnBlockedException ||
                firstErr is VortexHeaderSanitizer.DisallowedRedirectException ||
                config.isCancelled()
            ) {
                throw firstErr
            }
            // Fallback once to H2/H1 negotiated client in case origin requires HTTP/2 ALPN
            val h2Client = VortexHttpClientFactory.createWorkerClient(baseClient, preferHttp1 = false)
            VortexHeaderSanitizer.executeWithSafeRedirects(
                client = h2Client,
                initialRequest = req,
                isVpnBlocked = { config.isCancelled() || config.isVpnBlocked() },
                netscapeCookies = netscapeCookies,
            )
        }
    }

    private fun buildRangeRequest(
        url: String,
        headers: Map<String, String>,
        cookieHeader: String,
        netscapeCookies: String,
        rangeHeader: String?,
        ifRange: String?,
    ): Request {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) {
            b.header(k, v)
        }
        val effectiveCookie = VortexHeaderSanitizer.resolveCookieHeaderForUrl(
            targetUrl = url,
            originalUrl = url,
            explicitCookieHeader = cookieHeader,
            netscapeCookies = netscapeCookies,
        )
        if (effectiveCookie.isNotEmpty()) {
            b.header("Cookie", effectiveCookie)
        }
        if (!rangeHeader.isNullOrBlank()) {
            b.header("Range", rangeHeader)
            if (!ifRange.isNullOrBlank()) {
                b.header("If-Range", ifRange)
            }
        }
        return b.build()
    }

    private fun handleHttpStatusOrThrow(resp: Response) {
        val code = resp.code
        if (code in 200..299) return
        resp.close()
        if (code == 401 || code == 403 || code == 410) {
            throw VortexLinkExpiredException(code)
        }
        throw IOException("HTTP error $code")
    }

    private fun writeAllAt(channel: FileChannel, bytes: ByteArray, length: Int, offset: Long) {
        val bb = ByteBuffer.wrap(bytes, 0, length)
        var pos = offset
        while (bb.hasRemaining()) {
            val written = channel.write(bb, pos)
            if (written <= 0) throw IOException("Disk write stalled at offset $pos")
            pos += written
        }
    }

    private fun checkGuard(config: RequestConfig) {
        if (config.isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
        if (config.isCancelled()) throw VortexCancelledException()
    }

    internal fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0) return null
        val totalStr = header.substring(slash + 1).trim()
        if (totalStr == "*") return null
        return totalStr.toLongOrNull()?.takeIf { it > 0L }
    }
}
