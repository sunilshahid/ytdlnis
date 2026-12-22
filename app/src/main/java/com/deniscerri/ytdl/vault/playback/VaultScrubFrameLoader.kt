package com.deniscerri.ytdl.vault.playback

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly RAM-only seekbar frame loader for Private Vault videos.
 *
 * - Reads encrypted `.video.enc` containers via [VaultMediaDataSource] (zero temp files, zero disk cache).
 * - Holds at most ~4 MiB of 256x144 RGB_565 bitmaps in volatile RAM (single canonical entry per bitmap).
 * - Registered with [VaultSessionManager] so emergency lock synchronously closes/wipes all
 *   [VaultMediaDataSource] handles without concurrently calling `MediaMetadataRetriever.release()`
 *   against an in-flight JNI extraction call.
 * - Immediately detects codecs unsupported by platform [MediaMetadataRetriever] (e.g., AV1 on Android 9)
 *   so [com.deniscerri.ytdl.vault.ui.VaultVideoPlayerActivity] falls back seamlessly to RAM-only
 *   live keyframe scrubbing on its `libdav1d`-enabled ExoPlayer.
 */
class VaultScrubFrameLoader(
    private val itemsDir: File,
    private val vaultKeyProvider: () -> ByteArray?,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val retrieverLock = Mutex()
    private val retrieverStateLock = Any()
    private val sourcesLock = Any()
    private val openSources = LinkedHashSet<VaultMediaDataSource>()
    private val requestChannel = Channel<PendingRequest>(Channel.CONFLATED)
    private val unsupportedUuids = ConcurrentHashMap.newKeySet<String>()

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
                                        } else if (!released && VaultSessionManager.isUnlocked.value && request.uuid == activeUuid) {
                                            unsupportedUuids.add(request.uuid)
                                            markedUnsupported = true
                                            releaseRetrieverSafely()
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
                if (!released && VaultSessionManager.isUnlocked.value && activeUuid == uuid) {
                    unsupportedUuids.add(uuid)
                    withContext(Dispatchers.Main.immediate) {
                        if (!released && activeUuid == uuid) onUnsupported()
                    }
                }
                return@launch
            }
            val (localRetriever, localDataSource) = pair
            try {
                if (released || !VaultSessionManager.isUnlocked.value || activeUuid != uuid) {
                    return@launch
                }
                val probePos = minOf(1_000L, durationMs / 2L)
                val probe = extractWithRetriever(localRetriever, probePos)
                    ?: extractWithRetriever(localRetriever, 0L)
                if (probe == null) {
                    if (!released && VaultSessionManager.isUnlocked.value && activeUuid == uuid) {
                        unsupportedUuids.add(uuid)
                        withContext(Dispatchers.Main.immediate) {
                            if (!released && activeUuid == uuid) onUnsupported()
                        }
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
                    val alreadyCached = synchronized(cacheLock) {
                        val bKey = slotToBucket[sKey]
                        bKey != null && cache.get(bKey) != null
                    }
                    if (alreadyCached) continue
                    val bmp = extractWithRetriever(localRetriever, posMs) ?: continue
                    storeInCacheIfActive(uuid, sKey, bucketKey(uuid, posMs / BUCKET_MS), bmp)
                }
            } finally {
                untrackAndCloseSource(localDataSource)
                runCatching { localRetriever.release() }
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
            val nextSlot = (slot + 1).coerceAtMost(PREWARM_SLOTS - 1)
            val prewarmed = synchronized(cacheLock) {
                val b1 = slotToBucket[slotKey(uuid, slot)]
                val b2 = slotToBucket[slotKey(uuid, nextSlot)]
                ((if (b1 != null) cache.get(b1) else null) ?: (if (b2 != null) cache.get(b2) else null))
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
        val clearedUuid = activeUuid
        activeUuid = null
        prewarmedKey = null
        prewarmIntervalMs = 0L
        isUserScrubbing = false
        prewarmJob?.cancel()
        prewarmJob = null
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
     * [VaultMediaDataSource] key/chunk buffers, and cancels all work without risking a concurrent
     * JNI `MediaMetadataRetriever.release()` race.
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
        // Synchronously close all VaultMediaDataSource handles first so any in-flight JNI
        // readAt() returns immediately and zeroizes all derived AES keys & chunk buffers.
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
        VaultSessionManager.unregisterActiveResource(this)
    }

    private fun storeInCacheIfActive(uuid: String, sKey: String, bKey: String, bitmap: Bitmap) {
        synchronized(cacheLock) {
            if (!released && activeUuid == uuid && VaultSessionManager.isUnlocked.value) {
                cache.put(bKey, bitmap)
                slotToBucket[sKey] = bKey
                trackedBitmaps.add(bitmap)
            } else {
                recycleBitmapSafe(bitmap)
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
