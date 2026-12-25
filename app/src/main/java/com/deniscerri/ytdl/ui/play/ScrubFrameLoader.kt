package com.deniscerri.ytdl.ui.play

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Instant frame provider for Mini Scrubber mode.
 *
 * - Hardware-scaled decoding at 256x144 in RGB_565 (no full-res bitmap allocations).
 * - Single [Channel.CONFLATED] worker on [Dispatchers.IO] so fast dragging skips stale timestamps.
 * - Background pre-warming across [PREWARM_SLOTS] (~80) intervals on `Player.STATE_READY` so drags
 *   hit memory directly (~5 MB RAM total).
 */
class ScrubFrameLoader(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val retrieverLock = Mutex()
    private val requestChannel = Channel<PendingRequest>(Channel.CONFLATED)
    private val retrieverUnsupportedUris = ConcurrentHashMap.newKeySet<String>()
    private val firstFrameCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val stripRevisions = ConcurrentHashMap<String, AtomicInteger>()
    private val thumbnailStore = ScrubThumbnailStore(appContext) { readyUri ->
        // Bump per-URI publication revision so coarse seed RAM buckets are bypassed atomically
        // without recycling any bitmap currently displayed in the preview ImageView.
        bumpRevision(readyUri)
        val cb = firstFrameCallbacks.remove(readyUri)
        if (cb != null && !released && activeUri == readyUri) {
            scope.launch(Dispatchers.Main.immediate) {
                if (!released && activeUri == readyUri) cb()
            }
        }
    }

    private var retriever: MediaMetadataRetriever? = null
    private var retrieverSource: String? = null
    private var released = false

    private var prewarmJob: Job? = null
    private var prewarmedKey: String? = null

    @Volatile
    private var activeUri: String? = null

    @Volatile
    private var prewarmIntervalMs: Long = 0L

    @Volatile
    private var isUserScrubbing: Boolean = false

    private val cache = object : LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private data class PendingRequest(
        val localUri: String,
        val positionMs: Long,
        val onFrame: (Bitmap?) -> Unit
    )

    init {
        scope.launch(Dispatchers.IO) {
            for (request in requestChannel) {
                if (released) break
                val revBefore = currentRevision(request.localUri)
                val bitmap = extractWithFallback(request.localUri, request.positionMs)
                if (bitmap != null && revBefore == currentRevision(request.localUri)) {
                    val bucket = request.positionMs.coerceAtLeast(0L) / BUCKET_MS
                    cache.put(bucketKey(request.localUri, revBefore, bucket), bitmap)
                }
                withContext(Dispatchers.Main.immediate) {
                    if (!released && request.localUri == activeUri) {
                        request.onFrame(bitmap)
                    }
                }
            }
        }
    }

    fun setUserScrubbing(scrubbing: Boolean) {
        isUserScrubbing = scrubbing
    }

    fun hasCachedFrames(localUri: String?): Boolean {
        if (released || localUri.isNullOrBlank()) return false
        if (thumbnailStore.hasFrames(localUri)) return true
        val prefix = "$localUri|s|"
        return cache.snapshot().keys.any { it.startsWith(prefix) }
    }

    /**
     * Pre-warms ~80 evenly spaced RGB_565 thumbnails (256x144) in the background when playback is ready
     * and Mini Scrubber is active. Uses progressive spread order so the entire timeline gets previews
     * quickly, and falls back to [ScrubThumbnailStore] for codecs unsupported by platform retriever.
     */
    fun prewarm(
        localUri: String?,
        durationMs: Long = 0L,
        onFirstFrameReady: () -> Unit = {},
    ) {
        if (released || localUri.isNullOrBlank() || durationMs <= 0L) return
        activeUri = localUri
        firstFrameCallbacks[localUri] = onFirstFrameReady
        val key = "$localUri|$durationMs"
        if (prewarmedKey == key) {
            if (hasCachedFrames(localUri)) {
                firstFrameCallbacks.remove(localUri)
                onFirstFrameReady()
            }
            return
        }
        prewarmedKey = key

        val intervalMs = (durationMs / PREWARM_SLOTS).coerceAtLeast(BUCKET_MS)
        prewarmIntervalMs = intervalMs

        prewarmJob?.cancel()
        if (localUri in retrieverUnsupportedUris) {
            thumbnailStore.prepare(localUri)
            return
        }
        prewarmJob = scope.launch(Dispatchers.IO) {
            try {
                // Serialize all MediaMetadataRetriever access through retrieverLock so prewarm and
                // live scrubbing never open two hardware OMX decoders concurrently on Android 9.
                val probePos = minOf(1_000L, durationMs / 2L)
                val probe = retrieverLock.withLock {
                    if (released || activeUri != localUri) null
                    else extract(localUri, probePos) ?: extract(localUri, 0L)
                }
                if (probe == null) {
                    if (!released && activeUri == localUri) {
                        retrieverUnsupportedUris.add(localUri)
                        retrieverLock.withLock {
                            if (retrieverSource == localUri) releaseRetriever()
                        }
                        thumbnailStore.prepare(localUri)
                    }
                    return@launch
                }
                val rev = currentRevision(localUri)
                cache.put(slotKey(localUri, 0), probe)
                cache.put(bucketKey(localUri, rev, probePos / BUCKET_MS), probe)
                val cb = firstFrameCallbacks.remove(localUri)
                if (cb != null) {
                    withContext(Dispatchers.Main.immediate) {
                        if (!released && activeUri == localUri) cb()
                    }
                }

                // Fill remaining slots in progressive spread order (50%, 25%, 75%, ...) so
                // scrubbing anywhere on a long video gets nearby thumbnails immediately.
                val slotOrder = progressiveSlotOrder(PREWARM_SLOTS)
                for (slot in slotOrder) {
                    if (slot == 0) continue
                    if (released || activeUri != localUri) break
                    while (isUserScrubbing && !released && activeUri == localUri) {
                        delay(80L)
                    }
                    if (released || activeUri != localUri) break
                    val posMs = (slot * intervalMs).coerceAtMost(durationMs)
                    val sKey = slotKey(localUri, slot)
                    if (cache.get(sKey) != null) continue
                    val bitmap = retrieverLock.withLock {
                        if (released || activeUri != localUri) null
                        else extract(localUri, posMs)
                    } ?: continue
                    cache.put(sKey, bitmap)
                    // Also seed the 1-second bucket so exact hits on this interval are instant.
                    cache.put(bucketKey(localUri, currentRevision(localUri), posMs / BUCKET_MS), bitmap)
                }
            } finally {
                // Release the hardware MediaMetadataRetriever once prewarm finishes or switches
                // videos so hardware OMX decoder slots stay free for main playback.
                withContext(NonCancellable) {
                    retrieverLock.withLock {
                        if (!isUserScrubbing && retrieverSource == localUri) {
                            releaseRetriever()
                        }
                    }
                }
            }
        }
    }

    private fun progressiveSlotOrder(count: Int): IntArray {
        if (count <= 0) return IntArray(0)
        val out = IntArray(count)
        val visited = BooleanArray(count)
        var written = 0
        fun add(idx: Int) {
            if (idx in 0 until count && !visited[idx]) {
                visited[idx] = true
                out[written++] = idx
            }
        }
        add(0)
        if (count > 1) add(count - 1)
        var step = count / 2
        while (step >= 1 && written < count) {
            var idx = step
            while (idx < count && written < count) {
                add(idx)
                idx += step
            }
            step /= 2
        }
        for (i in 0 until count) {
            if (written >= count) break
            add(i)
        }
        return out
    }

    /**
     * Requests the frame at [positionMs]. Checks the 1-second LruCache and nearest pre-warmed slot
     * synchronously for instant hits, and queues exact extraction via [Channel.CONFLATED].
     */
    fun request(
        localUri: String?,
        positionMs: Long,
        durationMs: Long,
        onFrame: (Bitmap?) -> Unit
    ) {
        if (released || localUri.isNullOrBlank()) return
        activeUri = localUri

        val safePos = positionMs.coerceAtLeast(0L)
        val bucket = safePos / BUCKET_MS
        val rev = currentRevision(localUri)
        cache.get(bucketKey(localUri, rev, bucket))?.let { hit ->
            onFrame(hit)
            return
        }

        // Instant hit from the nearest pre-warmed interval while exact extraction runs.
        val interval = prewarmIntervalMs.takeIf { it > 0L }
            ?: if (durationMs > 0L) (durationMs / PREWARM_SLOTS).coerceAtLeast(BUCKET_MS) else 0L
        if (interval > 0L) {
            val slot = (safePos / interval).toInt().coerceIn(0, PREWARM_SLOTS - 1)
            val prewarmed = cache.get(slotKey(localUri, slot))
                ?: cache.get(slotKey(localUri, (slot + 1).coerceAtMost(PREWARM_SLOTS - 1)))
            if (prewarmed != null) {
                onFrame(prewarmed)
            }
        }

        requestChannel.trySend(PendingRequest(localUri, safePos, onFrame))
    }

    fun release() {
        if (released) return
        released = true
        prewarmJob?.cancel()
        requestChannel.close()
        scope.cancel()
        releaseRetriever()
        thumbnailStore.release()
        retrieverUnsupportedUris.clear()
        firstFrameCallbacks.clear()
        stripRevisions.clear()
        cache.evictAll()
    }

    private suspend fun extractWithFallback(localUri: String, positionMs: Long): Bitmap? {
        if (localUri !in retrieverUnsupportedUris) {
            val fromRetriever = retrieverLock.withLock {
                extract(localUri, positionMs)
            }
            if (fromRetriever != null) return fromRetriever

            // Confirm whether the codec itself is unsupported (e.g. AV1 on Android 9).
            val probeAtStart = retrieverLock.withLock {
                if (positionMs > 0L) extract(localUri, 0L) else null
            }
            if (probeAtStart != null) return probeAtStart

            retrieverUnsupportedUris.add(localUri)
            retrieverLock.withLock {
                if (retrieverSource == localUri) releaseRetriever()
            }
        }
        thumbnailStore.prepare(localUri)
        val thumb = thumbnailStore.thumbnailFor(localUri, positionMs) ?: return null
        return decodeStripBitmap(thumb.file)
    }

    private fun decodeStripBitmap(file: File): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    private fun extract(localUri: String, positionMs: Long): Bitmap? {
        val source = retrieverFor(localUri) ?: return null
        return extractWithRetriever(source, positionMs)
    }

    private fun extractWithRetriever(source: MediaMetadataRetriever, positionMs: Long): Bitmap? {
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
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    source.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        FRAME_WIDTH,
                        FRAME_HEIGHT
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

    private fun retrieverFor(localUri: String): MediaMetadataRetriever? {
        retriever?.let { existing ->
            if (retrieverSource == localUri) return existing
            releaseRetriever()
        }
        val created = createRetriever(localUri) ?: return null
        retriever = created
        retrieverSource = localUri
        return created
    }

    private fun createRetriever(localUri: String): MediaMetadataRetriever? {
        val created = MediaMetadataRetriever()
        val configured = runCatching {
            val uri = Uri.parse(localUri)
            when {
                uri.scheme.isNullOrBlank() && uri.path?.startsWith("/") == true ->
                    created.setDataSource(uri.path)
                uri.scheme.equals("file", ignoreCase = true) -> created.setDataSource(uri.path)
                else -> created.setDataSource(appContext, uri)
            }
        }.isSuccess
        if (!configured) {
            Log.w(TAG, "MediaMetadataRetriever cannot open $localUri")
            runCatching { created.release() }
            return null
        }
        return created
    }

    private fun releaseRetriever() {
        runCatching { retriever?.release() }
        retriever = null
        retrieverSource = null
    }

    private fun currentRevision(localUri: String): Int =
        stripRevisions[localUri]?.get() ?: 0

    private fun bumpRevision(localUri: String): Int =
        stripRevisions.computeIfAbsent(localUri) { AtomicInteger(0) }.incrementAndGet()

    private fun bucketKey(localUri: String, revision: Int, bucket: Long): String =
        "$localUri|r$revision|b|$bucket"
    private fun slotKey(localUri: String, slot: Int): String = "$localUri|s|$slot"

    private companion object {
        const val TAG = "ScrubFrameLoader"
        const val BUCKET_MS = 1_000L
        const val PREWARM_SLOTS = 80
        const val FRAME_WIDTH = 256
        const val FRAME_HEIGHT = 144
        // 80 RGB_565 256x144 frames use ~5.8 MB; 8 MB holds the pre-warmed grid + active drag frames.
        const val CACHE_SIZE_KB = 8 * 1024
    }
}
