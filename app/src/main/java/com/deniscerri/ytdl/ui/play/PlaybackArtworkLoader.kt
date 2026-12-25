package com.deniscerri.ytdl.ui.play

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.util.FrameExtractor
import com.squareup.picasso.Picasso
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Loads playback artwork for Play tab rows and the audio player.
 *
 * Remote items go through Picasso as before. Local items are decoded from the media file itself
 * (system thumbnail, embedded picture or a video frame) so history and queue entries get real
 * artwork even when `artworkUri` is missing or points to an album-art URI the device cannot serve.
 */
object PlaybackArtworkLoader {

    private var appContextRef: Context? = null
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val loading = mutableSetOf<String>()
    private val decodeSemaphore = Semaphore(4)
    private val prefetchSemaphore = Semaphore(3)
    private val inFlightLoads = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    private val knownNoArtwork = ConcurrentHashMap.newKeySet<String>()
    private val diskWritesSincePrune = java.util.concurrent.atomic.AtomicInteger(0)
    private val diskTmpSeq = java.util.concurrent.atomic.AtomicInteger(0)

    private fun diskThumbDir(context: Context): java.io.File =
        java.io.File(context.cacheDir, "art_thumbs")

    private fun diskThumbFile(context: Context, keySource: String): java.io.File {
        val digest = MessageDigest.getInstance("MD5").digest(keySource.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return java.io.File(diskThumbDir(context), "$hex.webp")
    }

    private fun decodeDiskThumb(file: java.io.File): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
            if (bmp != null) {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > 3_600_000L) {
                    runCatching { file.setLastModified(now) }
                }
            }
            bmp
        }.getOrNull()
    }

    private fun writeDiskThumb(context: Context, file: java.io.File, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, "${file.name}.${diskTmpSeq.incrementAndGet()}.tmp")
            tmp.outputStream().use { out ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, out)
                } else {
                    @Suppress("DEPRECATION")
                    bitmap.compress(Bitmap.CompressFormat.WEBP, 82, out)
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.delete()
            }
            if (diskWritesSincePrune.incrementAndGet() % DISK_PRUNE_INTERVAL == 0) {
                pruneDiskThumbCacheIfNeeded(context)
            }
        }
    }

    private fun pruneDiskThumbCacheIfNeeded(context: Context) {
        runCatching {
            val dir = diskThumbDir(context)
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".webp") } ?: return
            var totalBytes = 0L
            for (f in files) totalBytes += f.length()
            if (totalBytes <= MAX_DISK_CACHE_BYTES) return
            files.sortBy { it.lastModified() }
            val targetBytes = (MAX_DISK_CACHE_BYTES * 8L) / 10L
            for (f in files) {
                if (totalBytes <= targetBytes) break
                val len = f.length()
                if (f.delete()) totalBytes -= len
            }
        }
    }

    private val cache by lazy {
        object : LruCache<String, Bitmap>(maxCacheSize) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
    }

    private val maxCacheSize: Int
        get() = (Runtime.getRuntime().maxMemory() / 1024L / 8L).toInt()

    /**
     * Fire-and-forget generation of the ffmpeg artwork for a local item. Used to warm the disk
     * cache ahead of the media notification (which can only read cached files synchronously).
     */
    fun warmup(context: Context, item: PlaybackItem) {
        appContextRef = context.applicationContext
        scope.launch {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { loadLocalBitmap(context.applicationContext, item) }
            }
        }
    }

    fun load(target: ImageView, item: PlaybackItem, crossfade: Boolean = false, fullQuality: Boolean = false) {
        val context = target.context.applicationContext
        appContextRef = context

        val key = if (fullQuality) {
            "${item.mediaId}|full|${item.artworkUri.orEmpty()}|${item.localUri.orEmpty()}"
        } else {
            "${item.mediaId}|${item.artworkUri.orEmpty()}|${item.localUri.orEmpty()}"
        }
        if (target.tag == key) return
        val prevDrawable = if (crossfade) target.drawable else null
        target.tag = key

        val fallback = when (item.type) {
            PlaybackType.VIDEO -> R.drawable.ic_video
            PlaybackType.AUDIO -> R.drawable.ic_music
        }

        fun applyBitmap(bm: Bitmap) {
            if (prevDrawable != null) {
                val nextDrawable = android.graphics.drawable.BitmapDrawable(target.resources, bm)
                val transition = android.graphics.drawable.TransitionDrawable(arrayOf(prevDrawable, nextDrawable)).apply {
                    isCrossFadeEnabled = true
                }
                target.setImageDrawable(transition)
                transition.startTransition(260)
            } else {
                target.setImageBitmap(bm)
            }
        }

        cache.get(key)?.let {
            applyBitmap(it)
            return
        }
        if (prevDrawable == null) {
            target.setImageResource(fallback)
        }

        // Anything backed by a local file goes through the local pipeline (system thumbnail,
        // embedded picture, ffmpeg frame). This includes recent/queue rows whose persisted
        // source is not LOCAL — their artworkUri may be blank (e.g. AV1 webm downloads).
        val preferLocal = item.source == PlaybackSource.LOCAL || item.isLocal
        if (!preferLocal) {
            val uri = item.artworkUri?.takeIf { it.isNotBlank() }
            if (uri == null) return
            val request = Picasso.get().load(uri)
            if (fullQuality) {
                request.fit().centerInside()
            } else {
                request.fit().centerCrop()
            }
            if (prevDrawable != null) {
                request.placeholder(prevDrawable)
            } else {
                request.placeholder(fallback)
            }
            request.error(fallback).into(target)
            return
        }

        synchronized(loading) {
            if (!loading.add(key)) return
        }
        scope.launch {
            val bitmap = kotlinx.coroutines.withContext(Dispatchers.IO) {
                loadLocalBitmap(context, item, fullQuality)
            }
            synchronized(loading) { loading.remove(key) }
            if (bitmap != null) cache.put(key, bitmap)
            if (target.tag == key) {
                if (bitmap != null) {
                    applyBitmap(bitmap)
                } else {
                    // Local extraction produced nothing — fall back to remote art when present.
                    val remote = item.artworkUri?.takeIf { it.isNotBlank() }
                    if (remote != null && !remote.startsWith("file:")) {
                        val request = Picasso.get().load(remote)
                        if (fullQuality) request.fit().centerInside() else request.fit().centerCrop()
                        if (prevDrawable != null) {
                            request.placeholder(prevDrawable)
                        } else {
                            request.placeholder(fallback)
                        }
                        request.error(fallback).into(target)
                    } else {
                        target.setImageResource(fallback)
                    }
                }
            }
        }
    }

    /**
     * Best-effort artwork bitmap for color extraction (lyrics tint, glow). Serves the LRU cache
     * first, then decodes the local pipeline, then fetches remote art. Never spawns ffmpeg
     * extraction twice for the same item — the disk cache handles dedup.
     */
    suspend fun bitmapFor(context: Context, item: PlaybackItem): Bitmap? {
        val key = "${item.mediaId}|${item.artworkUri.orEmpty()}|${item.localUri.orEmpty()}"
        cache.get(key)?.let { return it }
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            val preferLocal = item.source == PlaybackSource.LOCAL || item.isLocal
            if (preferLocal) {
                loadLocalBitmap(context.applicationContext, item)
            } else {
                runCatching {
                    Picasso.get().load(item.artworkUri).get()
                }.getOrNull()
            }
        }
    }

    private fun loadLocalBitmap(context: Context, item: PlaybackItem, fullQuality: Boolean = false): Bitmap? {
        val local = item.localUri?.takeIf { it.isNotBlank() } ?: return null
        val uri = runCatching { Uri.parse(local) }.getOrNull() ?: return null

        // For list thumbnails, check persistent disk thumbnail cache first (hashed filename avoids ENAMETOOLONG)
        val diskThumb = diskThumbFile(context, local)
        if (!fullQuality) {
            decodeDiskThumb(diskThumb)?.let {
                cache.put(local, it)
                return it
            }
        }

        val targetSize = if (fullQuality) 900 else THUMBNAIL_SIZE

        // Fast path: ffmpeg disk cache already holds artwork for this file (one stat call).
        val cachedPath = localPathOf(context, uri)
        if (!fullQuality && cachedPath.isNotBlank()) {
            val cached = when (item.type) {
                PlaybackType.VIDEO -> FrameExtractor.cachedFor(
                    context, FrameExtractor.VIDEO_VARIANT, cachedPath, THUMBNAIL_SIZE
                )
                else -> FrameExtractor.cachedFor(
                    context, FrameExtractor.AUDIO_VARIANT, cachedPath, THUMBNAIL_SIZE
                )
            }
            if (cached != null) {
                Log.d(TAG, "artwork cached: ${item.title} -> $cachedPath")
                return cached
            }
        } else if (cachedPath.isBlank()) {
            Log.d(TAG, "no local path for ${item.title} (uri=$local)")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !isFileScheme(uri)) {
            runCatching {
                context.contentResolver.loadThumbnail(
                    uri,
                    Size(targetSize, targetSize),
                    null
                )
            }.getOrNull()?.let { return it }
        }

        val retriever = MediaMetadataRetriever()
        val bitmap: Bitmap? = try {
            when {
                isFileScheme(uri) -> retriever.setDataSource(uri.path ?: return null)
                uri.scheme == null && uri.path?.startsWith("/") == true ->
                    retriever.setDataSource(uri.path)
                else -> retriever.setDataSource(context, uri)
            }
            if (item.type == PlaybackType.AUDIO) {
                runCatching { retriever.embeddedPicture }.getOrNull()
                    ?.let { bytes -> decodeSampled(bytes, targetSize) }
            } else {
                videoFrame(retriever, targetSize)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        val resultBitmap = bitmap ?: run {
            val path = cachedPath.ifBlank { localPathOf(context, uri) }
            if (path.isBlank()) null
            else when (item.type) {
                PlaybackType.VIDEO -> FrameExtractor.frameFor(context, path, targetSize)
                PlaybackType.AUDIO -> FrameExtractor.coverFor(context, path, targetSize)
            }
        }
        if (resultBitmap != null && !fullQuality) {
            writeDiskThumb(context, diskThumb, resultBitmap)
            cache.put(local, resultBitmap)
            Log.d(TAG, "artwork ready: ${item.title}")
        }
        return resultBitmap
    }

    fun peekBitmap(uriString: String?, fullQuality: Boolean = false): Bitmap? {
        if (uriString.isNullOrBlank()) return null
        val cacheKey = if (fullQuality) "$uriString|full" else uriString
        return cache.get(cacheKey)?.takeIf { !it.isRecycled }
    }

    fun putBitmap(uriString: String?, bitmap: Bitmap?, fullQuality: Boolean = false) {
        if (uriString.isNullOrBlank() || bitmap == null || bitmap.isRecycled) return
        val cacheKey = if (fullQuality) "$uriString|full" else uriString
        cache.put(cacheKey, bitmap)
    }

    /**
     * Fast RAM + disk WebP lookup for list thumbnails (`!fullQuality`). Never spawns ffmpeg,
     * `MediaMetadataRetriever`, or network calls — just a single stat + tiny WebP decode (~1–2 ms).
     */
    suspend fun peekOrLoadDiskThumb(context: Context, uriString: String?): Bitmap? {
        if (uriString.isNullOrBlank()) return null
        cache.get(uriString)?.takeIf { !it.isRecycled }?.let { return it }
        val appCtx = context.applicationContext
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            decodeDiskThumb(diskThumbFile(appCtx, uriString))?.also { bmp ->
                cache.put(uriString, bmp)
            }
        }
    }

    /**
     * Persists a non-sensitive list thumbnail (e.g. History / Play remote artwork) into the
     * bounded `art_thumbs` WebP cache on `Dispatchers.IO` so future cold launches decode in ~2 ms
     * without waking Picasso/OkHttp or hitting the network.
     */
    fun persistDiskThumbAsync(context: Context, uriString: String?, bitmap: Bitmap?) {
        if (uriString.isNullOrBlank() || bitmap == null || bitmap.isRecycled) return
        cache.put(uriString, bitmap)
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) {
            val file = diskThumbFile(appCtx, uriString)
            if (!file.exists() || file.length() <= 0L) {
                writeDiskThumb(appCtx, file, bitmap)
            }
        }
    }

    /**
     * Bounded first-screen warm-up: prefetches only the first [maxItems] visible rows' thumbnails
     * into RAM with capped concurrency (3) so cold launches avoid placeholder pop-in without
     * thrashing memory or CPU on mid-range devices.
     */
    fun prefetchFirstScreen(
        context: Context,
        entries: List<Pair<String?, String?>>,
        maxItems: Int = 10,
    ) {
        if (entries.isEmpty()) return
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val targets = entries.take(maxItems.coerceIn(1, 16))
        for ((primaryRaw, fallbackRaw) in targets) {
            val primary = primaryRaw?.takeIf { it.isNotBlank() }
            val fallback = fallbackRaw?.takeIf { it.isNotBlank() }
            if (primary == null && fallback == null) continue
            if (peekBitmap(primary, false) != null || peekBitmap(fallback, false) != null) continue

            scope.launch(Dispatchers.IO) {
                prefetchSemaphore.withPermit {
                    if (peekBitmap(primary, false) != null || peekBitmap(fallback, false) != null) {
                        return@withPermit
                    }
                    if (primary != null && decodeDiskThumb(diskThumbFile(appCtx, primary))?.also {
                            cache.put(primary, it)
                        } != null
                    ) {
                        return@withPermit
                    }
                    if (fallback != null && decodeDiskThumb(diskThumbFile(appCtx, fallback))?.also {
                            cache.put(fallback, it)
                        } != null
                    ) {
                        return@withPermit
                    }
                    val localToDecode = when {
                        primary != null &&
                            !primary.startsWith("http://", ignoreCase = true) &&
                            !primary.startsWith("https://", ignoreCase = true) -> primary
                        fallback != null &&
                            !fallback.startsWith("http://", ignoreCase = true) &&
                            !fallback.startsWith("https://", ignoreCase = true) -> fallback
                        else -> null
                    }
                    if (localToDecode != null) {
                        runCatching { loadUriBitmap(appCtx, localToDecode, fullQuality = false) }
                    }
                }
            }
        }
    }

    /** Evicts in-memory LRU bitmaps and securely deletes the cached disk thumbnail for [uriString]. */
    fun evict(context: Context, uriString: String?) {
        if (uriString.isNullOrBlank()) return
        runCatching {
            cache.remove(uriString)
            cache.remove("$uriString|full")
            knownNoArtwork.remove(uriString)
            val disk = diskThumbFile(context, uriString)
            if (disk.exists()) {
                com.deniscerri.ytdl.vault.VaultStorage.overwriteAndDelete(disk)
            }
        }
    }

    /**
     * Resolves and loads artwork for any URI (content://, file://, or absolute path),
     * with low-quality persistent disk caching (256px WebP) for fast list rendering,
     * and high-resolution real-time decoding when fullQuality = true.
     */
    suspend fun loadUriBitmap(context: Context, uriString: String, fullQuality: Boolean = false): Bitmap? {
        if (uriString.isBlank()) return null
        val cacheKey = if (fullQuality) "$uriString|full" else uriString
        cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        if (!fullQuality && cacheKey in knownNoArtwork) return null

        // Fast disk-cache check before waiting on heavy decode permits or spawning deduplicated tasks
        if (!fullQuality) {
            val fastHit = kotlinx.coroutines.withContext(Dispatchers.IO) {
                decodeDiskThumb(diskThumbFile(context, uriString))?.also {
                    cache.put(cacheKey, it)
                }
            }
            if (fastHit != null) return fastHit
        }

        // Join an already in-flight decode for the same URI instead of duplicating native work
        inFlightLoads[cacheKey]?.let { existing ->
            return runCatching { existing.await() }.getOrNull()
        }

        // Wait for a decode permit in the caller's coroutine scope so rows that scroll off-screen
        // cancel cleanly before consuming native MediaMetadataRetriever / ffmpeg slots.
        return decodeSemaphore.withPermit {
            coroutineContext.ensureActive()
            cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withPermit it }
            if (!fullQuality && cacheKey in knownNoArtwork) return@withPermit null

            inFlightLoads[cacheKey]?.let { existing ->
                return@withPermit runCatching { existing.await() }.getOrNull()
            }

            val appCtx = context.applicationContext
            val deferred = scope.async(Dispatchers.IO) {
                decodeLocalUriBitmap(appCtx, uriString, cacheKey, fullQuality)
            }
            val prev = inFlightLoads.putIfAbsent(cacheKey, deferred)
            if (prev != null) {
                deferred.cancel()
                return@withPermit runCatching { prev.await() }.getOrNull()
            }
            deferred.invokeOnCompletion { inFlightLoads.remove(cacheKey, deferred) }
            try {
                deferred.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun decodeLocalUriBitmap(
        context: Context,
        uriString: String,
        cacheKey: String,
        fullQuality: Boolean,
    ): Bitmap? {
        cache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        val diskThumb = diskThumbFile(context, uriString)

        // 1. Check low-quality disk cache if not fullQuality
        if (!fullQuality) {
            decodeDiskThumb(diskThumb)?.let {
                cache.put(cacheKey, it)
                return it
            }
        }

        // 2. Decode from media
        val targetSize = if (fullQuality) 900 else THUMBNAIL_SIZE
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
        val path = if (uri != null) localPathOf(context, uri).ifBlank { uri.path ?: uriString } else uriString

        // Fast path: ffmpeg disk cache
        if (!fullQuality && path.isNotBlank()) {
            val cached = FrameExtractor.cachedFor(context, FrameExtractor.VIDEO_VARIANT, path, THUMBNAIL_SIZE)
                ?: FrameExtractor.cachedFor(context, FrameExtractor.AUDIO_VARIANT, path, THUMBNAIL_SIZE)
            if (cached != null) {
                cache.put(cacheKey, cached)
                return cached
            }
        }

        var bitmap: Bitmap? = null

        // Fast pure-Kotlin embedded artwork extraction (header-probed Ogg/Opus & FLAC only)
        val embeddedOggOrFlac = com.deniscerri.ytdl.lyrics.LyricsTagReader
            .readEmbeddedArtwork(context, path.ifBlank { uriString })
        if (embeddedOggOrFlac != null && embeddedOggOrFlac.isNotEmpty()) {
            bitmap = if (fullQuality) {
                runCatching { BitmapFactory.decodeByteArray(embeddedOggOrFlac, 0, embeddedOggOrFlac.size) }.getOrNull()
            } else {
                decodeSampled(embeddedOggOrFlac, targetSize)
            }
        }

        // Android Q+ contentResolver thumbnail
        if (bitmap == null && uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !isFileScheme(uri) && uri.scheme == "content") {
            bitmap = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(targetSize, targetSize), null)
            }.getOrNull()
        }

        // MediaMetadataRetriever (embedded ID3/MP4 cover or video frame at 0s / 1s)
        if (bitmap == null) {
            val retriever = MediaMetadataRetriever()
            try {
                when {
                    uri != null && isFileScheme(uri) -> retriever.setDataSource(uri.path ?: path)
                    path.startsWith("/") -> retriever.setDataSource(path)
                    uri != null -> retriever.setDataSource(context, uri)
                    else -> retriever.setDataSource(path)
                }
                val embedded = runCatching { retriever.embeddedPicture }.getOrNull()
                bitmap = if (embedded != null) {
                    if (fullQuality) {
                        BitmapFactory.decodeByteArray(embedded, 0, embedded.size)
                    } else {
                        decodeSampled(embedded, targetSize)
                    }
                } else {
                    if (fullQuality) {
                        retriever.getFrameAtTime(1_000_000L) ?: retriever.getFrameAtTime(0L)
                    } else {
                        videoFrame(retriever, targetSize)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
        }

        // Fallback to FrameExtractor (video frame or audio cover for exotic codecs)
        if (bitmap == null && path.isNotBlank()) {
            bitmap = FrameExtractor.frameFor(context, path, targetSize)
                ?: FrameExtractor.coverFor(context, path, targetSize)
        }

        // If still null and it might be an image file on disk directly
        if (bitmap == null && path.isNotBlank()) {
            val file = java.io.File(path)
            if (file.exists() && file.isFile) {
                bitmap = if (fullQuality) {
                    runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    var sample = 1
                    while ((bounds.outHeight / sample) >= targetSize && (bounds.outWidth / sample) >= targetSize) {
                        sample *= 2
                    }
                    runCatching {
                        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                    }.getOrNull()
                }
            }
        }

        // Cache low-quality thumbnail on disk
        if (bitmap != null && !fullQuality) {
            writeDiskThumb(context, diskThumb, bitmap)
        }

        if (bitmap != null) {
            knownNoArtwork.remove(cacheKey)
            cache.put(cacheKey, bitmap)
        } else if (!fullQuality) {
            knownNoArtwork.add(cacheKey)
        }
        return bitmap
    }

    /**
     * Blocking lookup of the ffmpeg-cached artwork file for a local item. Stat-only: never
     * spawns ffmpeg. Used to seed the media notification before playback starts; returns a
     * `file://` URI string or null.
     */
    fun cachedArtworkUri(context: Context, item: PlaybackItem): String? {
        if (!item.isLocal && item.source != PlaybackSource.LOCAL) return null
        val local = item.localUri?.takeIf { it.isNotBlank() } ?: return null
        val uri = runCatching { Uri.parse(local) }.getOrNull() ?: return null
        val path = localPathOf(context, uri)
        if (path.isBlank()) return null
        val variant = if (item.type == PlaybackType.VIDEO) {
            FrameExtractor.VIDEO_VARIANT
        } else {
            FrameExtractor.AUDIO_VARIANT
        }
        val file = FrameExtractor.cachedFileFor(context, variant, path) ?: return null
        return Uri.fromFile(file).toString()
    }

    /** Absolute file path for a media URI, either directly or through the MediaStore DATA column. */
    private fun localPathOf(context: Context, uri: Uri): String {
        if (isFileScheme(uri)) return uri.path ?: ""
        if (uri.scheme == null && uri.path?.startsWith("/") == true) return uri.path ?: ""
        return runCatching {
            context.contentResolver
                .query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: ""
    }

    private fun videoFrame(retriever: MediaMetadataRetriever, targetSize: Int = THUMBNAIL_SIZE): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val scaled = runCatching {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetSize,
                    targetSize
                )
            }.getOrNull() ?: runCatching {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetSize,
                    targetSize
                )
            }.getOrNull()
            if (scaled != null) return scaled
        }
        return (runCatching { retriever.getFrameAtTime(1_000_000L) }.getOrNull()
            ?: runCatching { retriever.getFrameAtTime(0L) }.getOrNull())
            ?.let { scaleDown(it, targetSize) }
    }

    private fun scaleDown(source: Bitmap, targetSize: Int = THUMBNAIL_SIZE): Bitmap {
        val largest = maxOf(source.width, source.height).coerceAtLeast(1)
        if (largest <= targetSize) return source
        val ratio = targetSize.toFloat() / largest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun decodeSampled(bytes: ByteArray, targetSize: Int = THUMBNAIL_SIZE): Bitmap? = runCatching {
        if (bytes.isEmpty()) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        if (bounds.outHeight > targetSize || bounds.outWidth > targetSize) {
            val halfHeight = bounds.outHeight / 2
            val halfWidth = bounds.outWidth / 2
            while ((halfHeight / sample) >= targetSize && (halfWidth / sample) >= targetSize) {
                sample *= 2
            }
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (targetSize <= THUMBNAIL_SIZE) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@runCatching null
        if (decoded.width > targetSize * 1.5f || decoded.height > targetSize * 1.5f) {
            val maxDim = maxOf(decoded.width, decoded.height)
            val scale = targetSize.toFloat() / maxDim
            val scaled = Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled != decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }
    }.getOrNull()

    private fun isFileScheme(uri: Uri): Boolean =
        "file".equals(uri.scheme, ignoreCase = true)

    private const val TAG = "PlaybackArt"
    private const val THUMBNAIL_SIZE = 256
    private const val MAX_DISK_CACHE_BYTES = 25L * 1024 * 1024
    private const val DISK_PRUNE_INTERVAL = 40
}
