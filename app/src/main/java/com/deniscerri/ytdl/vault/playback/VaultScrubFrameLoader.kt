package com.deniscerri.ytdl.vault.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.vault.VaultSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Strictly RAM-only seekbar frame loader for Private Vault videos.
 *
 * - Reads encrypted `.video.enc` containers via [VaultMediaDataSource] (zero temp files, zero disk cache).
 * - Holds at most ~4 MiB of 256x144 RGB_565 bitmaps in volatile RAM (single canonical entry per bitmap).
 * - Registered with [VaultSessionManager] so emergency lock synchronously closes/wipes all
 *   [VaultMediaDataSource] handles and terminates any piped FFmpeg fallback process without
 *   concurrently calling `MediaMetadataRetriever.release()` against an in-flight JNI extraction call.
 * - Automatically falls back to a strictly RAM-only piped FFmpeg storyboard (`pipe:0` -> `pipe:1`
 *   with `-protocol_whitelist pipe`, zero disk writes) when platform [MediaMetadataRetriever]
 *   cannot decode or seek a container/codec (e.g., AV1 on Android 9 or Cues-less piped Matroska
 *   from Direct-to-Vault downloads).
 */
class VaultScrubFrameLoader(
    private val itemsDir: File,
    private val vaultKeyProvider: () -> ByteArray?,
    private val onBeforeRecycle: () -> Unit = {},
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val retrieverLock = Mutex()
    private val retrieverStateLock = Any()
    private val sourcesLock = Any()
    private val openSources = LinkedHashSet<VaultMediaDataSource>()
    private val processesLock = Any()
    private val openProcesses = LinkedHashSet<Closeable>()
    private val requestChannel = Channel<PendingRequest>(Channel.CONFLATED)
    private val unsupportedUuids = ConcurrentHashMap.newKeySet<String>()
    private val ffmpegBackedUuids = ConcurrentHashMap.newKeySet<String>()
    private val ffmpegAttemptedUuids = ConcurrentHashMap.newKeySet<String>()
    private val prewarmCompletedUuids = ConcurrentHashMap.newKeySet<String>()
    private val decodedFrameCounts = ConcurrentHashMap<String, AtomicInteger>()

    private data class SparseDecodeResult(
        val decodedCount: Int,
        val minTimestampMs: Long,
        val maxTimestampMs: Long,
        val budgetExhausted: Boolean,
    )

    @Volatile
    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var retrieverDataSource: VaultMediaDataSource? = null
    @Volatile
    private var retrieverUuid: String? = null

    @Volatile
    private var released = false

    @Volatile
    private var activeUuid: String? = null

    @Volatile
    private var prewarmIntervalMs: Long = 0L

    @Volatile
    private var prewarmSlotCount: Int = PREWARM_SLOTS

    @Volatile
    private var isUserScrubbing: Boolean = false

    private var prewarmJob: Job? = null
    private var prewarmedKey: String? = null

    private val cacheLock = Any()
    private val slotToBucket = HashMap<String, String>()
    // Evicted frames may still be displayed or queued for delivery. Track them weakly
    // for teardown without keeping every decoded frame alive beyond the LRU budget.
    private val trackedBitmaps = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Bitmap, Boolean>())
    private val cache = object : LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount + 1023) / 1024
    }

    private data class PendingRequest(
        val uuid: String,
        val positionMs: Long,
        val onResult: (bitmap: Bitmap?, unsupported: Boolean) -> Unit,
    )

    init {
        if (!VaultSessionManager.registerActiveResource(this)) {
            released = true
        } else {
            scope.launch(Dispatchers.IO) {
                try {
                    for (request in requestChannel) {
                        if (released || !VaultSessionManager.isUnlocked.value) break
                        if (request.uuid != activeUuid) continue

                        if (request.uuid in unsupportedUuids) {
                            withContext(Dispatchers.Main.immediate) {
                                if (!released && request.uuid == activeUuid) {
                                    request.onResult(null, true)
                                }
                            }
                            continue
                        }

                        // Piped-FFmpeg storyboard items populate cache slots asynchronously;
                        // never overwrite them with failing MediaMetadataRetriever probes.
                        if (request.uuid in ffmpegBackedUuids) {
                            val nearest = findNearestCachedSlot(request.uuid, request.positionMs, 0L)
                            withContext(Dispatchers.Main.immediate) {
                                if (!released && request.uuid == activeUuid) {
                                    request.onResult(nearest, false)
                                }
                            }
                            continue
                        }

                        var markedUnsupported = false
                        val bitmap = retrieverLock.withLock {
                            try {
                                if (released || !VaultSessionManager.isUnlocked.value || request.uuid != activeUuid) {
                                    null
                                } else {
                                    val extracted = extractLocked(request.uuid, request.positionMs)
                                    if (extracted != null) {
                                        extracted
                                    } else {
                                        val probeStart = if (request.positionMs > 0L) {
                                            extractLocked(request.uuid, 0L)
                                        } else {
                                            null
                                        }
                                        if (probeStart != null) {
                                            probeStart
                                        } else if (
                                            !released &&
                                            VaultSessionManager.isUnlocked.value &&
                                            request.uuid == activeUuid
                                        ) {
                                            releaseRetrieverSafely()
                                            // Only mark unsupported if FFmpeg fallback was already attempted
                                            // (or FFmpeg is unavailable). Otherwise prewarm() handles fallback.
                                            if (request.uuid in ffmpegAttemptedUuids || !RuntimeManager.ffmpegLocation.isAvailable) {
                                                unsupportedUuids.add(request.uuid)
                                                markedUnsupported = true
                                            }
                                            null
                                        } else {
                                            null
                                        }
                                    }
                                }
                            } finally {
                                if (released || !VaultSessionManager.isUnlocked.value) {
                                    releaseRetrieverSafely()
                                }
                            }
                        }

                        if (bitmap != null && !released && request.uuid == activeUuid && VaultSessionManager.isUnlocked.value) {
                            val bucket = request.positionMs.coerceAtLeast(0L) / BUCKET_MS
                            synchronized(cacheLock) {
                                if (!released && request.uuid == activeUuid && VaultSessionManager.isUnlocked.value) {
                                    cache.put(bucketKey(request.uuid, bucket), bitmap)
                                    trackedBitmaps.add(bitmap)
                                } else {
                                    recycleBitmapSafe(bitmap)
                                }
                            }
                        } else if (bitmap != null) {
                            recycleBitmapSafe(bitmap)
                        }

                        withContext(Dispatchers.Main.immediate) {
                            if (!released && request.uuid == activeUuid) {
                                val delivered = bitmap?.takeIf { !it.isRecycled }
                                request.onResult(delivered, markedUnsupported)
                            }
                        }
                    }
                } finally {
                    retrieverLock.withLock {
                        releaseRetrieverSafely()
                    }
                }
            }
        }
    }

    override fun close() {
        releaseAndZeroize()
    }

    fun setUserScrubbing(scrubbing: Boolean) {
        isUserScrubbing = scrubbing
    }

    fun isUnsupported(uuid: String?): Boolean = !uuid.isNullOrBlank() && uuid in unsupportedUuids

    fun hasCachedFrames(uuid: String?): Boolean {
        if (released || uuid.isNullOrBlank() || !VaultSessionManager.isUnlocked.value) return false
        val prefix = "$uuid|s|"
        return synchronized(cacheLock) {
            slotToBucket.entries.any { (k, bKey) ->
                k.startsWith(prefix) && cache.get(bKey)?.isRecycled == false
            }
        }
    }

    /**
     * Lazily pre-warms up to [PREWARM_SLOTS] tiny RGB_565 frames in volatile RAM (~3 MB max).
     * Tries platform [MediaMetadataRetriever] first; if the codec/container cannot be decoded or
     * seeked (e.g., AV1 on Android 9 or Cues-less piped Matroska), falls back to a strictly
     * RAM-only piped FFmpeg storyboard (`pipe:0` -> `pipe:1`, zero disk writes).
     */
    fun prewarm(
        uuid: String?,
        durationMs: Long,
        onFirstFrameReady: () -> Unit = {},
        onUnsupported: () -> Unit = {},
    ) {
        if (released || uuid.isNullOrBlank() || durationMs <= 0L || !VaultSessionManager.isUnlocked.value) return
        activeUuid = uuid
        if (uuid in unsupportedUuids) {
            onUnsupported()
            return
        }
        val key = "$uuid|$durationMs"
        if (prewarmedKey == key) {
            if (hasCachedFrames(uuid)) {
                onFirstFrameReady()
            }
            return
        }
        prewarmedKey = key

        val targetSlots = ((durationMs / BUCKET_MS).toInt() + 1).coerceIn(1, PREWARM_SLOTS)
        val intervalMs = (durationMs / targetSlots).coerceAtLeast(BUCKET_MS)
        prewarmSlotCount = targetSlots
        prewarmIntervalMs = intervalMs

        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            if (released || !VaultSessionManager.isUnlocked.value || activeUuid != uuid) {
                return@launch
            }

            // Fast native MediaMetadataRetriever path (seekable H.264/VP9 MP4, etc.)
            var platformSucceeded = false
            if (uuid !in ffmpegBackedUuids) {
                val pair = createRetriever(uuid)
                if (pair != null) {
                    val (localRetriever, localDataSource) = pair
                    try {
                        if (released || !VaultSessionManager.isUnlocked.value || activeUuid != uuid) {
                            return@launch
                        }
                        val probePos = minOf(1_000L, durationMs / 2L)
                        val probe = extractWithRetriever(localRetriever, probePos)
                            ?: extractWithRetriever(localRetriever, 0L)

                        var canSeek = probe != null
                        var midSlot = -1
                        var midPos = 0L
                        var midBmp: Bitmap? = null
                        var lateSlot = -1
                        var latePos = 0L
                        var lateBmp: Bitmap? = null

                        if (probe != null && durationMs >= 10_000L && targetSlots >= 3) {
                            midSlot = (targetSlots * 45) / 100
                            midPos = (midSlot * intervalMs).coerceAtMost(durationMs)
                            midBmp = extractWithRetriever(localRetriever, midPos)
                            if (midBmp == null) {
                                canSeek = false
                            } else if (isEbmlMatroska(localDataSource)) {
                                lateSlot = (targetSlots * 85) / 100
                                latePos = (lateSlot * intervalMs).coerceAtMost(durationMs)
                                lateBmp = extractWithRetriever(localRetriever, latePos)
                                if (lateBmp == null ||
                                    (areBitmapsSampleIdentical(probe, midBmp) &&
                                        areBitmapsSampleIdentical(probe, lateBmp))
                                ) {
                                    canSeek = false
                                }
                            }
                        }

                        if (probe != null && canSeek) {
                            platformSucceeded = true
                            storeInCacheIfActive(uuid, slotKey(uuid, 0), bucketKey(uuid, probePos / BUCKET_MS), probe)
                            midBmp?.let {
                                storeInCacheIfActive(uuid, slotKey(uuid, midSlot), bucketKey(uuid, midPos / BUCKET_MS), it)
                            }
                            lateBmp?.let {
                                storeInCacheIfActive(uuid, slotKey(uuid, lateSlot), bucketKey(uuid, latePos / BUCKET_MS), it)
                            }
                            withContext(Dispatchers.Main.immediate) {
                                if (!released && activeUuid == uuid) onFirstFrameReady()
                            }

                            // Prewarm remaining slots in progressive spread order (50%, 25%, 75%, ...)
                            // so scrubbing anywhere on a long video hits nearby frames quickly.
                            val slotOrder = VaultSparseKeyframePipe.progressiveOrder(targetSlots)
                            for (slot in slotOrder) {
                                if (slot == 0) continue
                                if (released || activeUuid != uuid || !VaultSessionManager.isUnlocked.value) break
                                while (isUserScrubbing && !released && activeUuid == uuid) {
                                    delay(80L)
                                }
                                val posMs = if (targetSlots > 1) {
                                    ((slot.toLong() * durationMs) / (targetSlots - 1)).coerceAtMost(durationMs)
                                } else {
                                    0L
                                }
                                val sKey = slotKey(uuid, slot)
                                val alreadyCached = synchronized(cacheLock) {
                                    val bKey = slotToBucket[sKey]
                                    bKey != null && cache.get(bKey) != null
                                }
                                if (alreadyCached) continue
                                val bmp = extractWithRetriever(localRetriever, posMs) ?: continue
                                storeInCacheIfActive(uuid, sKey, bucketKey(uuid, posMs / BUCKET_MS), bmp)
                            }
                        } else {
                            probe?.let { recycleBitmapSafe(it) }
                            midBmp?.let { recycleBitmapSafe(it) }
                            lateBmp?.let { recycleBitmapSafe(it) }
                        }
                    } finally {
                        untrackAndCloseSource(localDataSource)
                        runCatching { localRetriever.release() }
                    }
                }
            }

            if (platformSucceeded) return@launch
            if (released || !VaultSessionManager.isUnlocked.value || activeUuid != uuid) return@launch

            // Strictly RAM-only piped FFmpeg storyboard fallback:
            // 1) For Matroska/WebM (including 377+ MB AV1/VP9 videos), stream ONLY ~32–40 single
            //    video keyframe blocks in progressive spread order with neighbor-cluster search.
            // 2) If coverage is insufficient (e.g. non-Matroska MP4, or <=1 frame on a >=10s video),
            //    preserve any partial frames and fall through to -discard nokey / sequential pipe.
            ffmpegBackedUuids.add(uuid)
            ffmpegAttemptedUuids.add(uuid)
            val sparse = prewarmWithSparseMkvFfmpeg(
                uuid = uuid,
                durationMs = durationMs,
                targetSlots = targetSlots,
                onFirstFrameReady = onFirstFrameReady,
            )
            var totalDecoded = sparse.decodedCount
            val hasSufficientSparseCoverage = when {
                durationMs < 10_000L -> sparse.decodedCount >= 1
                sparse.decodedCount <= 1 -> false
                durationMs >= 30_000L -> (sparse.maxTimestampMs - sparse.minTimestampMs) >= durationMs / 3L
                else -> true
            }

            if (!hasSufficientSparseCoverage && !released && VaultSessionManager.isUnlocked.value && activeUuid == uuid) {
                totalDecoded += prewarmWithPipedFfmpeg(
                    uuid = uuid,
                    durationMs = durationMs,
                    targetSlots = targetSlots,
                    intervalMs = intervalMs,
                    useDiscardNoKey = true,
                    onFirstFrameReady = onFirstFrameReady,
                )
            }
            val needsUnfilteredFallback = if (durationMs < 10_000L) totalDecoded == 0 else totalDecoded <= 1
            if (needsUnfilteredFallback && !released && VaultSessionManager.isUnlocked.value && activeUuid == uuid) {
                totalDecoded += prewarmWithPipedFfmpeg(
                    uuid = uuid,
                    durationMs = durationMs,
                    targetSlots = targetSlots,
                    intervalMs = intervalMs,
                    useDiscardNoKey = false,
                    onFirstFrameReady = onFirstFrameReady,
                )
            }

            prewarmCompletedUuids.add(uuid)
            val finalUniqueSlots = countCachedSlots(uuid)
            val finalCoverageInsufficient = finalUniqueSlots == 0 || (durationMs >= 10_000L && finalUniqueSlots <= 1)
            if (finalCoverageInsufficient && !released && VaultSessionManager.isUnlocked.value && activeUuid == uuid) {
                // Do not freeze a single frame across a multi-second seekbar; hand off cleanly
                // to smooth live ExoPlayer keyframe scrubbing instead.
                ffmpegBackedUuids.remove(uuid)
                unsupportedUuids.add(uuid)
                withContext(Dispatchers.Main.immediate) {
                    if (!released && activeUuid == uuid) onUnsupported()
                }
            }
        }
    }

    private fun countCachedSlots(uuid: String): Int {
        val prefix = "$uuid|s|"
        return synchronized(cacheLock) {
            slotToBucket.entries.count { (k, bKey) ->
                k.startsWith(prefix) && cache.get(bKey)?.isRecycled == false
            }
        }
    }

    private fun prewarmWithSparseMkvFfmpeg(
        uuid: String,
        durationMs: Long,
        targetSlots: Int,
        onFirstFrameReady: () -> Unit,
    ): SparseDecodeResult {
        val empty = SparseDecodeResult(0, 0L, 0L, false)
        val generation = VaultSessionManager.generation()
        if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) return empty
        val ffmpeg = RuntimeManager.ffmpegLocation
        if (!ffmpeg.isAvailable) return empty

        val dataSource = VaultMediaDataSource.openOrNull(itemsDir, uuid, vaultKeyProvider) ?: return empty
        val sourceRegistered = synchronized(sourcesLock) {
            if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                false
            } else {
                openSources.add(dataSource)
                true
            }
        }
        if (!sourceRegistered) {
            runCatching { dataSource.close() }
            return empty
        }

        val totalLength = runCatching { dataSource.size }.getOrDefault(-1L)
        if (totalLength <= 0L || !isEbmlMatroska(dataSource)) {
            untrackAndCloseSource(dataSource)
            return empty
        }

        val sparseIndex = VaultSparseKeyframePipe.scanIndex(
            length = totalLength,
            shouldContinue = { !released && activeUuid == uuid && VaultSessionManager.isGenerationActive(generation) },
        ) { offset, buffer, size ->
            dataSource.readAt(offset, buffer, 0, size)
        }
        if (sparseIndex == null) {
            untrackAndCloseSource(dataSource)
            return empty
        }

        val cmd = listOf(
            ffmpeg.executable.absolutePath,
            "-nostdin",
            "-hide_banner",
            "-loglevel", "quiet",
            "-protocol_whitelist", "pipe",
            "-threads", "2",
            "-i", "pipe:0",
            "-map", "0:v:0",
            "-an", "-sn", "-dn",
            "-fps_mode", "passthrough",
            "-vf", "scale=$FRAME_WIDTH:$FRAME_HEIGHT:force_original_aspect_ratio=decrease",
            "-frames:v", targetSlots.toString(),
            "-q:v", "6",
            "-c:v", "mjpeg",
            "-f", "image2pipe",
            "pipe:1",
        )

        val process = runCatching {
            ProcessBuilder(cmd).apply {
                environment().putAll(RuntimeManager.getEnvironment())
                environment().remove("FFREPORT")
            }.start()
        }.getOrNull()
        if (process == null) {
            untrackAndCloseSource(dataSource)
            return empty
        }

        val stopFeeding = AtomicBoolean(false)
        val stopProcess = Closeable {
            stopFeeding.set(true)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly() else process.destroy()
            }
        }

        val processRegistered = synchronized(processesLock) {
            if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                false
            } else {
                openProcesses.add(stopProcess)
                true
            }
        }
        if (!processRegistered || !VaultSessionManager.registerActiveResource(stopProcess, generation)) {
            synchronized(processesLock) { openProcesses.remove(stopProcess) }
            runCatching { stopProcess.close() }
            untrackAndCloseSource(dataSource)
            return empty
        }

        val emittedTimestamps = java.util.Collections.synchronizedList(ArrayList<Long>(targetSlots))
        val streamStatsRef = java.util.concurrent.atomic.AtomicReference<VaultSparseKeyframePipe.StreamStats?>()
        var timeoutThread: Thread? = null
        var decodedCount = 0
        var minDecodedTs = Long.MAX_VALUE
        var maxDecodedTs = 0L

        try {
            timeoutThread = thread(isDaemon = true, name = "VaultScrubSparseTimeout") {
                try {
                    Thread.sleep(FFMPEG_SPARSE_TIMEOUT_MS)
                    stopProcess.close()
                } catch (_: InterruptedException) {
                    // Completed before timeout.
                }
            }

            thread(isDaemon = true, name = "VaultScrubSparseErr") {
                val errBuf = ByteArray(1024)
                try {
                    process.errorStream.use { err ->
                        while (err.read(errBuf) > 0) {
                            // Drain stderr.
                        }
                    }
                } catch (_: Throwable) {
                    // Pipe closed.
                } finally {
                    errBuf.fill(0)
                }
            }

            val feeder = thread(isDaemon = true, name = "VaultScrubSparseIn") {
                try {
                    process.outputStream.use { sink ->
                        streamStatsRef.set(
                            VaultSparseKeyframePipe.streamSparseKeyframes(
                                index = sparseIndex,
                                length = totalLength,
                                maxFrames = targetSlots,
                                sink = sink,
                                shouldContinue = {
                                    !stopFeeding.get() &&
                                        !released &&
                                        activeUuid == uuid &&
                                        VaultSessionManager.isGenerationActive(generation)
                                },
                                read = { offset, buffer, size ->
                                    dataSource.readAt(offset, buffer, 0, size)
                                },
                                onClusterEmitted = { _, realTimestampMs ->
                                    emittedTimestamps.add(realTimestampMs)
                                },
                            )
                        )
                    }
                } catch (_: Throwable) {
                    // Broken pipe is expected on early cancellation/exit.
                }
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            var notifiedFirst = false
            process.inputStream.use { input ->
                extractMjpegFramesFromStream(
                    input = input,
                    maxFrameBytes = MAX_MJPEG_FRAME_BYTES,
                    maxFrames = targetSlots,
                ) { frameIndex, bytes, length ->
                    if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                        return@extractMjpegFramesFromStream false
                    }
                    val bmp = runCatching {
                        BitmapFactory.decodeByteArray(bytes, 0, length, decodeOpts)
                    }.getOrNull()
                    if (bmp != null) {
                        val realPosMs = synchronized(emittedTimestamps) {
                            emittedTimestamps.getOrNull(frameIndex)
                        } ?: ((frameIndex.toLong() * durationMs) / targetSlots.coerceAtLeast(1))
                        val safePosMs = realPosMs.coerceIn(0L, durationMs)
                        val slot = if (durationMs > 0L && targetSlots > 1) {
                            ((safePosMs * (targetSlots - 1)) / durationMs).toInt().coerceIn(0, targetSlots - 1)
                        } else {
                            0
                        }
                        val stored = storeInCacheIfActive(
                            uuid = uuid,
                            sKey = slotKey(uuid, slot),
                            bKey = bucketKey(uuid, safePosMs / BUCKET_MS),
                            bitmap = bmp,
                        )
                        if (stored) {
                            decodedCount++
                            if (safePosMs < minDecodedTs) minDecodedTs = safePosMs
                            if (safePosMs > maxDecodedTs) maxDecodedTs = safePosMs
                            decodedFrameCounts.computeIfAbsent(uuid) { AtomicInteger(0) }.incrementAndGet()
                            if (!notifiedFirst) {
                                notifiedFirst = true
                                Handler(Looper.getMainLooper()).post {
                                    if (!released && activeUuid == uuid && VaultSessionManager.isGenerationActive(generation)) {
                                        onFirstFrameReady()
                                    }
                                }
                            }
                        }
                    }
                    true
                }
            }
            runCatching { process.waitFor() }
            runCatching { feeder.join(500L) }
        } catch (_: Throwable) {
            // Cancelled or killed on lock/switch.
        } finally {
            stopFeeding.set(true)
            timeoutThread?.interrupt()
            runCatching { stopProcess.close() }
            synchronized(processesLock) { openProcesses.remove(stopProcess) }
            VaultSessionManager.unregisterActiveResource(stopProcess)
            runCatching { process.errorStream.close() }
            runCatching { process.inputStream.close() }
            runCatching { process.outputStream.close() }
            untrackAndCloseSource(dataSource)
        }
        return SparseDecodeResult(
            decodedCount = decodedCount,
            minTimestampMs = if (decodedCount > 0) minDecodedTs else 0L,
            maxTimestampMs = if (decodedCount > 0) maxDecodedTs else 0L,
            budgetExhausted = streamStatsRef.get()?.budgetExhausted == true,
        )
    }

    private fun prewarmWithPipedFfmpeg(
        uuid: String,
        durationMs: Long,
        targetSlots: Int,
        intervalMs: Long,
        useDiscardNoKey: Boolean,
        onFirstFrameReady: () -> Unit,
    ): Int {
        val generation = VaultSessionManager.generation()
        if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) return 0
        val ffmpeg = RuntimeManager.ffmpegLocation
        if (!ffmpeg.isAvailable) return 0

        val dataSource = VaultMediaDataSource.openOrNull(itemsDir, uuid, vaultKeyProvider) ?: return 0
        val sourceRegistered = synchronized(sourcesLock) {
            if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                false
            } else {
                openSources.add(dataSource)
                true
            }
        }
        if (!sourceRegistered) {
            runCatching { dataSource.close() }
            return 0
        }

        val cmd = ArrayList<String>(24).apply {
            add(ffmpeg.executable.absolutePath)
            add("-nostdin")
            add("-hide_banner")
            add("-loglevel"); add("quiet")
            add("-protocol_whitelist"); add("pipe")
            if (useDiscardNoKey) {
                add("-discard"); add("nokey")
            }
            add("-threads"); add("2")
            add("-i"); add("pipe:0")
            add("-map"); add("0:v:0")
            add("-an"); add("-sn"); add("-dn")
            add("-vf"); add("fps=1000/$intervalMs,scale=$FRAME_WIDTH:$FRAME_HEIGHT:force_original_aspect_ratio=decrease")
            add("-frames:v"); add(targetSlots.toString())
            add("-q:v"); add("6")
            add("-c:v"); add("mjpeg")
            add("-f"); add("image2pipe")
            add("pipe:1")
        }

        val process = runCatching {
            ProcessBuilder(cmd).apply {
                environment().putAll(RuntimeManager.getEnvironment())
                environment().remove("FFREPORT")
            }.start()
        }.getOrNull()
        if (process == null) {
            untrackAndCloseSource(dataSource)
            return 0
        }

        val stopFeeding = AtomicBoolean(false)
        val stopProcess = Closeable {
            stopFeeding.set(true)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) process.destroyForcibly() else process.destroy()
            }
        }

        val processRegistered = synchronized(processesLock) {
            if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                false
            } else {
                openProcesses.add(stopProcess)
                true
            }
        }
        if (!processRegistered || !VaultSessionManager.registerActiveResource(stopProcess, generation)) {
            synchronized(processesLock) { openProcesses.remove(stopProcess) }
            runCatching { stopProcess.close() }
            untrackAndCloseSource(dataSource)
            return 0
        }

        val timeoutMs = if (useDiscardNoKey) FFMPEG_STORYBOARD_TIMEOUT_MS else FFMPEG_FALLBACK_TIMEOUT_MS
        val maxInputBytes = if (useDiscardNoKey) Long.MAX_VALUE else FFMPEG_FALLBACK_MAX_INPUT_BYTES
        var timeoutThread: Thread? = null
        var decodedCount = 0

        try {
            timeoutThread = thread(isDaemon = true, name = "VaultScrubFfmpegTimeout") {
                try {
                    Thread.sleep(timeoutMs)
                    stopProcess.close()
                } catch (_: InterruptedException) {
                    // Storyboard finished before timeout.
                }
            }

            thread(isDaemon = true, name = "VaultScrubFfmpegErr") {
                val errBuf = ByteArray(1024)
                try {
                    process.errorStream.use { err ->
                        while (err.read(errBuf) > 0) {
                            // Drain stderr so FFmpeg never blocks on a full pipe.
                        }
                    }
                } catch (_: Throwable) {
                    // Pipe closed.
                } finally {
                    errBuf.fill(0)
                }
            }

            thread(isDaemon = true, name = "VaultScrubFfmpegIn") {
                val buffer = ByteArray(64 * 1024)
                try {
                    process.outputStream.use { sink ->
                        var position = 0L
                        while (
                            position < maxInputBytes &&
                            !stopFeeding.get() &&
                            !released &&
                            activeUuid == uuid &&
                            VaultSessionManager.isGenerationActive(generation)
                        ) {
                            val count = dataSource.readAt(position, buffer, 0, buffer.size)
                            if (count <= 0) break
                            sink.write(buffer, 0, count)
                            position += count
                        }
                    }
                } catch (_: Throwable) {
                    // Broken pipe is expected once FFmpeg emits targetSlots frames or stops.
                } finally {
                    buffer.fill(0)
                }
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            var notifiedFirst = false
            process.inputStream.use { input ->
                extractMjpegFramesFromStream(
                    input = input,
                    maxFrameBytes = MAX_MJPEG_FRAME_BYTES,
                    maxFrames = targetSlots,
                ) { frameIndex, bytes, length ->
                    if (released || activeUuid != uuid || !VaultSessionManager.isGenerationActive(generation)) {
                        return@extractMjpegFramesFromStream false
                    }
                    val bmp = runCatching {
                        BitmapFactory.decodeByteArray(bytes, 0, length, decodeOpts)
                    }.getOrNull()
                    if (bmp != null) {
                        val slot = frameIndex.coerceIn(0, (targetSlots - 1).coerceAtLeast(0))
                        val posMs = (slot * intervalMs).coerceAtMost(durationMs)
                        val stored = storeInCacheIfActive(
                            uuid = uuid,
                            sKey = slotKey(uuid, slot),
                            bKey = bucketKey(uuid, posMs / BUCKET_MS),
                            bitmap = bmp,
                        )
                        if (stored) {
                            decodedCount++
                            decodedFrameCounts.computeIfAbsent(uuid) { AtomicInteger(0) }.incrementAndGet()
                            if (!notifiedFirst) {
                                notifiedFirst = true
                                Handler(Looper.getMainLooper()).post {
                                    if (!released && activeUuid == uuid && VaultSessionManager.isGenerationActive(generation)) {
                                        onFirstFrameReady()
                                    }
                                }
                            }
                        }
                    }
                    true
                }
            }
            runCatching { process.waitFor() }
        } catch (_: Throwable) {
            // Cancelled or process killed on lock/switch.
        } finally {
            stopFeeding.set(true)
            timeoutThread?.interrupt()
            runCatching { stopProcess.close() }
            synchronized(processesLock) { openProcesses.remove(stopProcess) }
            VaultSessionManager.unregisterActiveResource(stopProcess)
            runCatching { process.errorStream.close() }
            runCatching { process.inputStream.close() }
            runCatching { process.outputStream.close() }
            untrackAndCloseSource(dataSource)
        }
        return decodedCount
    }

    fun request(
        uuid: String?,
        positionMs: Long,
        durationMs: Long,
        onResult: (bitmap: Bitmap?, unsupported: Boolean) -> Unit,
    ) {
        if (released || uuid.isNullOrBlank() || !VaultSessionManager.isUnlocked.value) return
        activeUuid = uuid
        if (uuid in unsupportedUuids) {
            onResult(null, true)
            return
        }

        val safePos = positionMs.coerceAtLeast(0L)
        val bucket = safePos / BUCKET_MS
        val exactHit = synchronized(cacheLock) {
            cache.get(bucketKey(uuid, bucket))?.takeIf { !it.isRecycled }
        }
        if (exactHit != null) {
            onResult(exactHit, false)
            return
        }

        if (uuid in ffmpegBackedUuids) {
            // Piped-FFmpeg storyboard items serve directly from RAM slots without touching
            // platform MediaMetadataRetriever (which cannot decode/seek these streams).
            // Bound lookup radius so an uncovered timeline region never freezes on a distant frame.
            val cachedCount = countCachedSlots(uuid)
            val maxRadius = when {
                cachedCount <= 1 && durationMs >= 10_000L -> 1
                uuid in prewarmCompletedUuids -> maxOf(4, prewarmSlotCount / 4)
                else -> maxOf(6, prewarmSlotCount / 2)
            }
            val nearest = findNearestCachedSlot(uuid, safePos, durationMs, maxDelta = maxRadius)
            onResult(nearest, false)
            return
        }

        // On native MediaMetadataRetriever items, only serve immediate prewarm hits within
        // +-1 slot so fast dragging never snaps backward to a distant frame while exact decode runs.
        val adjacent = findNearestCachedSlot(uuid, safePos, durationMs, maxDelta = 1)
        if (adjacent != null) {
            onResult(adjacent, false)
        }

        requestChannel.trySend(PendingRequest(uuid, safePos, onResult))
    }

    private fun findNearestCachedSlot(
        uuid: String,
        safePos: Long,
        durationMs: Long,
        maxDelta: Int = prewarmSlotCount,
    ): Bitmap? {
        val slots = prewarmSlotCount.coerceIn(1, PREWARM_SLOTS)
        val interval = prewarmIntervalMs.takeIf { it > 0L }
            ?: if (durationMs > 0L) (durationMs / slots).coerceAtLeast(BUCKET_MS) else 0L
        if (interval <= 0L) return null
        val targetSlot = if (durationMs > 0L && slots > 1) {
            ((safePos * (slots - 1)) / durationMs).toInt().coerceIn(0, slots - 1)
        } else {
            (safePos / interval).toInt().coerceIn(0, slots - 1)
        }
        val limit = maxDelta.coerceIn(0, slots - 1)
        return synchronized(cacheLock) {
            for (delta in 0..limit) {
                val left = targetSlot - delta
                if (left >= 0) {
                    val bKey = slotToBucket[slotKey(uuid, left)]
                    val bmp = if (bKey != null) cache.get(bKey)?.takeIf { !it.isRecycled } else null
                    if (bmp != null) return@synchronized bmp
                }
                if (delta > 0) {
                    val right = targetSlot + delta
                    if (right < slots) {
                        val bKey = slotToBucket[slotKey(uuid, right)]
                        val bmp = if (bKey != null) cache.get(bKey)?.takeIf { !it.isRecycled } else null
                        if (bmp != null) return@synchronized bmp
                    }
                }
            }
            null
        }
    }

    /**
     * Clears the active item's RAM thumbnail cache and closes/zeroizes its encrypted readers
     * while keeping this loader reusable for the next Vault playlist video.
     * Callers MUST clear any `ImageView` displaying these bitmaps BEFORE calling this.
     */
    fun clearSourceAndZeroizeCache() {
        val clearedUuid = activeUuid
        activeUuid = null
        prewarmedKey = null
        prewarmIntervalMs = 0L
        prewarmSlotCount = PREWARM_SLOTS
        isUserScrubbing = false
        prewarmJob?.cancel()
        prewarmJob = null
        if (clearedUuid != null) {
            prewarmCompletedUuids.remove(clearedUuid)
            decodedFrameCounts.remove(clearedUuid)
        }
        closeAllOpenProcesses()
        closeAllOpenSources()
        recycleAndEvictCache()
        scope.launch(Dispatchers.IO) {
            retrieverLock.withLock {
                if (activeUuid == null || retrieverUuid == clearedUuid) {
                    releaseRetrieverSafely()
                }
            }
        }
    }

    /**
     * Permanent panic/exit teardown: wipes all RAM bitmaps, synchronously closes & zeroizes all
     * [VaultMediaDataSource] key/chunk buffers, kills any piped FFmpeg fallback process, and
     * cancels all work without risking a concurrent JNI `MediaMetadataRetriever.release()` race.
     */
    fun releaseAndZeroize() {
        if (released) return
        released = true
        activeUuid = null
        prewarmedKey = null
        isUserScrubbing = false
        prewarmJob?.cancel()
        prewarmJob = null
        requestChannel.close()
        // Synchronously kill FFmpeg fallbacks and close all VaultMediaDataSource handles first so
        // any in-flight reads return immediately and zeroize all derived AES keys & chunk buffers.
        closeAllOpenProcesses()
        closeAllOpenSources()
        scope.cancel()
        // Only release the native MediaMetadataRetriever synchronously if no IO extraction
        // currently holds retrieverLock; otherwise the IO worker's finally block releases it.
        if (retrieverLock.tryLock()) {
            try {
                releaseRetrieverSafely()
            } finally {
                retrieverLock.unlock()
            }
        }
        recycleAndEvictCache()
        unsupportedUuids.clear()
        ffmpegBackedUuids.clear()
        ffmpegAttemptedUuids.clear()
        prewarmCompletedUuids.clear()
        decodedFrameCounts.clear()
        VaultSessionManager.unregisterActiveResource(this)
    }

    private fun storeInCacheIfActive(uuid: String, sKey: String, bKey: String, bitmap: Bitmap): Boolean {
        return synchronized(cacheLock) {
            if (!released && activeUuid == uuid && VaultSessionManager.isUnlocked.value) {
                cache.put(bKey, bitmap)
                slotToBucket[sKey] = bKey
                trackedBitmaps.add(bitmap)
                true
            } else {
                recycleBitmapSafe(bitmap)
                false
            }
        }
    }

    private fun recycleAndEvictCache() {
        val toRecycle = synchronized(cacheLock) {
            val all = LinkedHashSet<Bitmap>(trackedBitmaps)
            all.addAll(cache.snapshot().values)
            trackedBitmaps.clear()
            slotToBucket.clear()
            cache.evictAll()
            all.toList()
        }
        if (toRecycle.isEmpty()) return
        val recycleAction = Runnable {
            // Detach displayed bitmaps from ImageView on the UI thread BEFORE recycling them
            // so emergency lock from a background sensor thread can never trigger a Canvas crash.
            runCatching { onBeforeRecycle() }
            toRecycle.forEach { bmp ->
                runCatching {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            recycleAction.run()
        } else {
            Handler(Looper.getMainLooper()).post(recycleAction)
        }
    }

    private fun recycleBitmapSafe(bmp: Bitmap) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { if (!bmp.isRecycled) bmp.recycle() }
        } else {
            Handler(Looper.getMainLooper()).post {
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
        }
    }

    private fun extractLocked(uuid: String, positionMs: Long): Bitmap? {
        val source = retrieverForLocked(uuid) ?: return null
        return extractWithRetriever(source, positionMs)
    }

    private fun extractWithRetriever(source: MediaMetadataRetriever, positionMs: Long): Bitmap? {
        if (released || !VaultSessionManager.isUnlocked.value) return null
        val timeUs = positionMs.coerceIn(0L, Long.MAX_VALUE / 1000L) * 1000L
        val raw = runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    val params = MediaMetadataRetriever.BitmapParams().apply {
                        preferredConfig = Bitmap.Config.RGB_565
                    }
                    source.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        FRAME_WIDTH,
                        FRAME_HEIGHT,
                        params
                    )
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 -> {
                    source.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        FRAME_WIDTH,
                        FRAME_HEIGHT
                    )
                }
                else -> {
                    source.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                        val scaled = Bitmap.createScaledBitmap(full, FRAME_WIDTH, FRAME_HEIGHT, true)
                        if (scaled !== full) full.recycle()
                        scaled
                    }
                }
            }
        }.getOrNull() ?: return null

        if (raw.config == Bitmap.Config.RGB_565) return raw
        val rgb565 = runCatching { raw.copy(Bitmap.Config.RGB_565, false) }.getOrNull()
        if (rgb565 != null) {
            raw.recycle()
            return rgb565
        }
        return raw
    }

    private fun retrieverForLocked(uuid: String): MediaMetadataRetriever? {
        if (released || !VaultSessionManager.isUnlocked.value) return null
        synchronized(retrieverStateLock) {
            retriever?.let { existing ->
                if (retrieverUuid == uuid) return existing
            }
        }
        releaseRetrieverSafely()
        val pair = createRetriever(uuid) ?: return null
        synchronized(retrieverStateLock) {
            if (released || !VaultSessionManager.isUnlocked.value || activeUuid != uuid) {
                untrackAndCloseSource(pair.second)
                runCatching { pair.first.release() }
                return null
            }
            retriever = pair.first
            retrieverDataSource = pair.second
            retrieverUuid = uuid
        }
        return pair.first
    }

    private fun createRetriever(uuid: String): Pair<MediaMetadataRetriever, VaultMediaDataSource>? {
        if (released || !VaultSessionManager.isUnlocked.value) return null
        val dataSource = VaultMediaDataSource.openOrNull(itemsDir, uuid, vaultKeyProvider) ?: return null
        val registered = synchronized(sourcesLock) {
            if (released || !VaultSessionManager.isUnlocked.value) {
                false
            } else {
                openSources.add(dataSource)
                true
            }
        }
        if (!registered) {
            runCatching { dataSource.close() }
            return null
        }
        val created = MediaMetadataRetriever()
        val ok = runCatching {
            created.setDataSource(dataSource)
        }.isSuccess
        if (!ok || released || !VaultSessionManager.isUnlocked.value) {
            untrackAndCloseSource(dataSource)
            runCatching { created.release() }
            return null
        }
        return created to dataSource
    }

    private fun releaseRetrieverSafely() {
        val r: MediaMetadataRetriever?
        val ds: VaultMediaDataSource?
        synchronized(retrieverStateLock) {
            r = retriever
            ds = retrieverDataSource
            retriever = null
            retrieverDataSource = null
            retrieverUuid = null
        }
        ds?.let { untrackAndCloseSource(it) }
        runCatching { r?.release() }
    }

    private fun untrackAndCloseSource(ds: VaultMediaDataSource) {
        synchronized(sourcesLock) {
            openSources.remove(ds)
        }
        runCatching { ds.close() }
    }

    private fun closeAllOpenSources() {
        val toClose = synchronized(sourcesLock) {
            val copy = openSources.toList()
            openSources.clear()
            copy
        }
        toClose.forEach { ds -> runCatching { ds.close() } }
    }

    private fun closeAllOpenProcesses() {
        val toClose = synchronized(processesLock) {
            val copy = openProcesses.toList()
            openProcesses.clear()
            copy
        }
        toClose.forEach { p -> runCatching { p.close() } }
    }

    private fun isEbmlMatroska(ds: VaultMediaDataSource): Boolean {
        val magic = ByteArray(4)
        return try {
            val n = ds.readAt(0L, magic, 0, 4)
            n == 4 &&
                magic[0] == 0x1A.toByte() &&
                magic[1] == 0x45.toByte() &&
                magic[2] == 0xDF.toByte() &&
                magic[3] == 0xA3.toByte()
        } catch (_: Throwable) {
            false
        } finally {
            magic.fill(0)
        }
    }

    private fun areBitmapsSampleIdentical(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height || a.width <= 0 || a.height <= 0) return false
        val cols = 8
        val rows = 6
        for (r in 0 until rows) {
            val y = ((r + 0.5f) * a.height / rows).toInt().coerceIn(0, a.height - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * a.width / cols).toInt().coerceIn(0, a.width - 1)
                if (a.getPixel(x, y) != b.getPixel(x, y)) return false
            }
        }
        return true
    }

    private fun bucketKey(uuid: String, bucket: Long): String = "$uuid|b|$bucket"
    private fun slotKey(uuid: String, slot: Int): String = "$uuid|s|$slot"

    internal companion object {
        const val BUCKET_MS = 1_000L
        const val PREWARM_SLOTS = 40
        const val FRAME_WIDTH = 256
        const val FRAME_HEIGHT = 144
        // Cap RAM thumbnail cache at 4 MiB (~55 RGB_565 256x144 frames).
        const val CACHE_SIZE_KB = 4 * 1024
        const val MAX_MJPEG_FRAME_BYTES = 512 * 1024
        private const val FFMPEG_SPARSE_TIMEOUT_MS = 25_000L
        private const val FFMPEG_STORYBOARD_TIMEOUT_MS = 45_000L
        private const val FFMPEG_FALLBACK_TIMEOUT_MS = 15_000L
        private const val FFMPEG_FALLBACK_MAX_INPUT_BYTES = 32L * 1024 * 1024

        /**
         * Incrementally extracts JPEG frames from an FFmpeg `image2pipe` MJPEG stream using a
         * bounded, reusable RAM buffer (zeroed after every frame and in `finally`).
         * Properly skips length-prefixed header segments (`APPn`, `COM`, `DQT`, `DHT`) so `FF D9`
         * bytes inside metadata cannot split a frame prematurely.
         */
        internal fun extractMjpegFramesFromStream(
            input: InputStream,
            maxFrameBytes: Int = MAX_MJPEG_FRAME_BYTES,
            maxFrames: Int = Int.MAX_VALUE,
            onFrame: (frameIndex: Int, bytes: ByteArray, length: Int) -> Boolean,
        ): Int {
            if (maxFrameBytes < 4 || maxFrames <= 0) return 0
            val readBuf = ByteArray(16 * 1024)
            var readPos = 0
            var readLen = 0
            val frameBuf = ByteArray(maxFrameBytes)
            var frameLen = 0
            var frameCount = 0

            fun nextByte(): Int {
                if (readPos >= readLen) {
                    readLen = input.read(readBuf)
                    readPos = 0
                    if (readLen <= 0) return -1
                }
                return readBuf[readPos++].toInt() and 0xFF
            }

            fun resetFrame() {
                if (frameLen > 0) {
                    frameBuf.fill(0, 0, frameLen)
                    frameLen = 0
                }
            }

            fun appendByte(b: Int): Boolean {
                if (frameLen >= maxFrameBytes) {
                    resetFrame()
                    return false
                }
                frameBuf[frameLen++] = b.toByte()
                return true
            }

            fun emitCurrentFrame(): Boolean {
                val len = frameLen
                val idx = frameCount
                val keepGoing = try {
                    onFrame(idx, frameBuf, len)
                } finally {
                    resetFrame()
                }
                frameCount++
                return keepGoing && frameCount < maxFrames
            }

            try {
                // State: 0 = SEEK_SOI, 1 = IN_HEADERS, 2 = IN_SCAN
                var state = 0
                var prevWasFF = false
                while (true) {
                    val b = nextByte()
                    if (b < 0) break

                    when (state) {
                        0 -> {
                            if (prevWasFF && b == 0xD8) {
                                resetFrame()
                                appendByte(0xFF)
                                appendByte(0xD8)
                                state = 1
                                prevWasFF = false
                            } else {
                                prevWasFF = (b == 0xFF)
                            }
                        }

                        1 -> {
                            if (!appendByte(b)) {
                                state = 0
                                prevWasFF = false
                                continue
                            }
                            if (!prevWasFF) {
                                prevWasFF = (b == 0xFF)
                                continue
                            }
                            if (b == 0xFF) {
                                // Consecutive fill byte 0xFF
                                continue
                            }
                            prevWasFF = false
                            when {
                                b == 0xD9 -> {
                                    if (!emitCurrentFrame()) break
                                    state = 0
                                }
                                b == 0xD8 -> {
                                    // Unexpected SOI: restart frame cleanly
                                    resetFrame()
                                    appendByte(0xFF)
                                    appendByte(0xD8)
                                }
                                b == 0x00 || b == 0x01 || b in 0xD0..0xD7 -> {
                                    // Stuffed zero or standalone marker without length
                                }
                                else -> {
                                    // Length-prefixed JPEG segment (includes the 2 length bytes)
                                    val hi = nextByte()
                                    val lo = nextByte()
                                    if (hi < 0 || lo < 0) break
                                    if (!appendByte(hi) || !appendByte(lo)) {
                                        state = 0
                                        continue
                                    }
                                    val segLen = (hi shl 8) or lo
                                    if (segLen < 2) {
                                        resetFrame()
                                        state = 0
                                        continue
                                    }
                                    var remaining = segLen - 2
                                    var ok = true
                                    while (remaining > 0) {
                                        val segByte = nextByte()
                                        if (segByte < 0) {
                                            ok = false
                                            break
                                        }
                                        if (!appendByte(segByte)) {
                                            ok = false
                                            break
                                        }
                                        remaining--
                                    }
                                    if (!ok) {
                                        resetFrame()
                                        if (remaining > 0 && readLen <= 0) break
                                        state = 0
                                        continue
                                    }
                                    if (b == 0xDA) {
                                        state = 2
                                    }
                                }
                            }
                        }

                        2 -> {
                            if (!appendByte(b)) {
                                state = 0
                                prevWasFF = false
                                continue
                            }
                            if (!prevWasFF) {
                                prevWasFF = (b == 0xFF)
                                continue
                            }
                            if (b == 0xFF) {
                                continue
                            }
                            prevWasFF = false
                            when {
                                b == 0x00 || b in 0xD0..0xD7 -> {
                                    // Byte-stuffed 0xFF or RSTn restart marker inside entropy scan
                                }
                                b == 0xD9 -> {
                                    if (!emitCurrentFrame()) break
                                    state = 0
                                }
                                b == 0xD8 -> {
                                    resetFrame()
                                    appendByte(0xFF)
                                    appendByte(0xD8)
                                    state = 1
                                }
                                else -> {
                                    // Marker following scan (e.g., DNL or multi-scan progressive)
                                    val hi = nextByte()
                                    val lo = nextByte()
                                    if (hi < 0 || lo < 0) break
                                    if (!appendByte(hi) || !appendByte(lo)) {
                                        state = 0
                                        continue
                                    }
                                    val segLen = (hi shl 8) or lo
                                    if (segLen < 2) {
                                        resetFrame()
                                        state = 0
                                        continue
                                    }
                                    var remaining = segLen - 2
                                    var ok = true
                                    while (remaining > 0) {
                                        val segByte = nextByte()
                                        if (segByte < 0) {
                                            ok = false
                                            break
                                        }
                                        if (!appendByte(segByte)) {
                                            ok = false
                                            break
                                        }
                                        remaining--
                                    }
                                    if (!ok) {
                                        resetFrame()
                                        if (remaining > 0 && readLen <= 0) break
                                        state = 0
                                        continue
                                    }
                                    state = if (b == 0xDA) 2 else 1
                                }
                            }
                        }
                    }
                }
            } finally {
                readBuf.fill(0)
                frameBuf.fill(0)
            }
            return frameCount
        }
    }
}
