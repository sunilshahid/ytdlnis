package com.deniscerri.ytdl.vault.playback

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly RAM-only seekbar frame loader for Private Vault videos.
 *
 * - Reads encrypted `.video.enc` containers via [VaultMediaDataSource] (zero temp files, zero disk cache).
 * - Holds at most ~4 MiB of 256x144 RGB_565 bitmaps in volatile RAM.
 * - Immediately detects codecs unsupported by platform [MediaMetadataRetriever] (e.g., AV1 on Android 9)
 *   so [com.deniscerri.ytdl.vault.ui.VaultVideoPlayerActivity] falls back seamlessly to RAM-only
 *   live keyframe scrubbing on its `libdav1d`-enabled ExoPlayer.
 * - [clearSourceAndZeroizeCache] / [releaseAndZeroize] wipe all bitmaps and cryptographic keys immediately.
 */
class VaultScrubFrameLoader(
    private val itemsDir: File,
    private val vaultKeyProvider: () -> ByteArray?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val retrieverLock = Mutex()
    private val retrieverCloseLock = Any()
    private val requestChannel = Channel<PendingRequest>(Channel.CONFLATED)
    private val unsupportedUuids = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var retrieverDataSource: VaultMediaDataSource? = null
    @Volatile
    private var retrieverUuid: String? = null

    @Volatile
    private var prewarmDataSource: VaultMediaDataSource? = null

    @Volatile
    private var released = false

    @Volatile
    private var activeUuid: String? = null

    @Volatile
    private var prewarmIntervalMs: Long = 0L

    @Volatile
    private var isUserScrubbing: Boolean = false

    private var prewarmJob: Job? = null
    private var prewarmedKey: String? = null

    private val cacheLock = Any()
    private val cache = object : LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private data class PendingRequest(
        val uuid: String,
        val positionMs: Long,
        val onResult: (bitmap: Bitmap?, unsupported: Boolean) -> Unit,
    )

    init {
        scope.launch(Dispatchers.IO) {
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

                var markedUnsupported = false
                val bitmap = retrieverLock.withLock {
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
                            } else {
                                unsupportedUuids.add(request.uuid)
                                markedUnsupported = true
                                releaseRetrieverLocked()
                                null
                            }
                        }
                    }
                }

                if (bitmap != null && !released && request.uuid == activeUuid && VaultSessionManager.isUnlocked.value) {
                    val bucket = request.positionMs.coerceAtLeast(0L) / BUCKET_MS
                    synchronized(cacheLock) {
                        if (!released && request.uuid == activeUuid) {
                            cache.put(bucketKey(request.uuid, bucket), bitmap)
                        } else {
                            runCatching { bitmap.recycle() }
                        }
                    }
                } else if (bitmap != null) {
                    runCatching { bitmap.recycle() }
                }

                withContext(Dispatchers.Main.immediate) {
                    if (!released && request.uuid == activeUuid) {
                        val delivered = bitmap?.takeIf { !it.isRecycled }
                        request.onResult(delivered, markedUnsupported)
                    }
                }
            }
        }
    }

    fun setUserScrubbing(scrubbing: Boolean) {
        isUserScrubbing = scrubbing
    }

    fun isUnsupported(uuid: String?): Boolean = !uuid.isNullOrBlank() && uuid in unsupportedUuids

    /**
     * Lazily pre-warms up to [PREWARM_SLOTS] tiny RGB_565 frames in volatile RAM (~3 MB max).
     * Probes 1 frame first; if the codec is unsupported (e.g. AV1 on Android 9), immediately stops
     * and zeroizes its [VaultMediaDataSource].
     */
    fun prewarm(uuid: String?, durationMs: Long, onUnsupported: () -> Unit = {}) {
        if (released || uuid.isNullOrBlank() || durationMs <= 0L || !VaultSessionManager.isUnlocked.value) return
        activeUuid = uuid
        if (uuid in unsupportedUuids) {
            onUnsupported()
            return
        }
        val key = "$uuid|$durationMs"
        if (prewarmedKey == key) return
        prewarmedKey = key

        val intervalMs = (durationMs / PREWARM_SLOTS).coerceAtLeast(BUCKET_MS)
        prewarmIntervalMs = intervalMs

        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            val pair = createRetriever(uuid)
            if (pair == null) {
                unsupportedUuids.add(uuid)
                withContext(Dispatchers.Main.immediate) {
                    if (!released && activeUuid == uuid) onUnsupported()
                }
                return@launch
            }
            val (localRetriever, localDataSource) = pair
            prewarmDataSource = localDataSource
            try {
                val probePos = minOf(1_000L, durationMs / 2L)
                val probe = extractWithRetriever(localRetriever, probePos)
                    ?: extractWithRetriever(localRetriever, 0L)
                if (probe == null) {
                    unsupportedUuids.add(uuid)
                    withContext(Dispatchers.Main.immediate) {
                        if (!released && activeUuid == uuid) onUnsupported()
                    }
                    return@launch
                }
                storeInCacheIfActive(uuid, slotKey(uuid, 0), bucketKey(uuid, probePos / BUCKET_MS), probe)

                for (slot in 1 until PREWARM_SLOTS) {
                    if (released || activeUuid != uuid || !VaultSessionManager.isUnlocked.value) break
                    while (isUserScrubbing && !released && activeUuid == uuid) {
                        delay(80L)
                    }
                    val posMs = (slot * intervalMs).coerceAtMost(durationMs)
                    val sKey = slotKey(uuid, slot)
                    val alreadyCached = synchronized(cacheLock) { cache.get(sKey) != null }
                    if (alreadyCached) continue
                    val bmp = extractWithRetriever(localRetriever, posMs) ?: continue
                    storeInCacheIfActive(uuid, sKey, bucketKey(uuid, posMs / BUCKET_MS), bmp)
                }
            } finally {
                if (prewarmDataSource === localDataSource) prewarmDataSource = null
                runCatching { localRetriever.release() }
                runCatching { localDataSource.close() }
            }
        }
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

        val interval = prewarmIntervalMs.takeIf { it > 0L }
            ?: if (durationMs > 0L) (durationMs / PREWARM_SLOTS).coerceAtLeast(BUCKET_MS) else 0L
        if (interval > 0L) {
            val slot = (safePos / interval).toInt().coerceIn(0, PREWARM_SLOTS - 1)
            val prewarmed = synchronized(cacheLock) {
                (cache.get(slotKey(uuid, slot)) ?: cache.get(slotKey(uuid, (slot + 1).coerceAtMost(PREWARM_SLOTS - 1))))
                    ?.takeIf { !it.isRecycled }
            }
            if (prewarmed != null) {
                onResult(prewarmed, false)
            }
        }

        requestChannel.trySend(PendingRequest(uuid, safePos, onResult))
    }

    /**
     * Clears the active item's RAM thumbnail cache and closes/zeroizes its encrypted readers
     * while keeping this loader reusable for the next Vault playlist video.
     * Callers MUST clear any `ImageView` displaying these bitmaps BEFORE calling this.
     */
    fun clearSourceAndZeroizeCache() {
        activeUuid = null
        prewarmedKey = null
        prewarmIntervalMs = 0L
        isUserScrubbing = false
        prewarmJob?.cancel()
        prewarmJob = null
        runCatching { prewarmDataSource?.close() }
        prewarmDataSource = null
        recycleAndEvictCache()
        scope.launch(Dispatchers.IO) {
            retrieverLock.withLock {
                releaseRetrieverLocked()
            }
        }
    }

    /**
     * Permanent panic/exit teardown: wipes all RAM bitmaps, closes & zeroizes all
     * [VaultMediaDataSource] key/chunk buffers synchronously, and cancels all work.
     * Callers MUST clear any `ImageView` displaying these bitmaps BEFORE calling this.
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
        scope.cancel()
        runCatching { prewarmDataSource?.close() }
        prewarmDataSource = null
        releaseRetrieverLocked()
        recycleAndEvictCache()
        unsupportedUuids.clear()
    }

    private fun storeInCacheIfActive(uuid: String, sKey: String, bKey: String, bitmap: Bitmap) {
        synchronized(cacheLock) {
            if (!released && activeUuid == uuid && VaultSessionManager.isUnlocked.value) {
                cache.put(sKey, bitmap)
                cache.put(bKey, bitmap)
            } else {
                runCatching { bitmap.recycle() }
            }
        }
    }

    private fun recycleAndEvictCache() {
        synchronized(cacheLock) {
            val uniqueBitmaps = LinkedHashSet(cache.snapshot().values)
            cache.evictAll()
            uniqueBitmaps.forEach { bmp ->
                runCatching {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    private fun extractLocked(uuid: String, positionMs: Long): Bitmap? {
        val source = retrieverForLocked(uuid) ?: return null
        return extractWithRetriever(source, positionMs)
    }

    private fun extractWithRetriever(source: MediaMetadataRetriever, positionMs: Long): Bitmap? {
        if (released || !VaultSessionManager.isUnlocked.value) return null
        val timeUs = positionMs.coerceAtLeast(0L) * 1000L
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
        retriever?.let { existing ->
            if (retrieverUuid == uuid) return existing
            releaseRetrieverLocked()
        }
        val pair = createRetriever(uuid) ?: return null
        retriever = pair.first
        retrieverDataSource = pair.second
        retrieverUuid = uuid
        return pair.first
    }

    private fun createRetriever(uuid: String): Pair<MediaMetadataRetriever, VaultMediaDataSource>? {
        val dataSource = VaultMediaDataSource.openOrNull(itemsDir, uuid, vaultKeyProvider) ?: return null
        val created = MediaMetadataRetriever()
        val ok = runCatching {
            created.setDataSource(dataSource)
        }.isSuccess
        if (!ok) {
            runCatching { created.release() }
            runCatching { dataSource.close() }
            return null
        }
        return created to dataSource
    }

    private fun releaseRetrieverLocked() {
        synchronized(retrieverCloseLock) {
            runCatching { retrieverDataSource?.close() }
            runCatching { retriever?.release() }
            retriever = null
            retrieverDataSource = null
            retrieverUuid = null
        }
    }

    private fun bucketKey(uuid: String, bucket: Long): String = "$uuid|b|$bucket"
    private fun slotKey(uuid: String, slot: Int): String = "$uuid|s|$slot"

    private companion object {
        const val BUCKET_MS = 1_000L
        const val PREWARM_SLOTS = 40
        const val FRAME_WIDTH = 256
        const val FRAME_HEIGHT = 144
        // Cap RAM thumbnail cache at 4 MiB (~55 RGB_565 256x144 frames).
        const val CACHE_SIZE_KB = 4 * 1024
    }
}
