package com.deniscerri.ytdl.ui.compose.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.squareup.picasso.MemoryPolicy
import com.squareup.picasso.NetworkPolicy
import com.squareup.picasso.OkHttp3Downloader
import com.squareup.picasso.Picasso
import com.squareup.picasso.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Strictly RAM-only bounded LRU cache (6 MiB max, zero disk writes) for `downloadPreview = true`
 * cards (Home search results & Download Card).
 *
 * Eliminates repeated network refetches while scrolling Home without writing any preview URL or
 * image to persistent storage, and clears immediately on Vault lock/wipe, Incognito exit, or
 * background memory trim.
 */
object DownloadPreviewMemoryCache {
    private const val MAX_CACHE_KB = 6 * 1024
    private const val MAX_ENTRY_BYTES = 2 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    init {
        VaultSessionManager.registerOnLockListener { clear() }
    }

    fun get(url: String?, fullQuality: Boolean): Bitmap? {
        if (url.isNullOrBlank()) return null
        val key = if (fullQuality) "$url|full" else url
        return cache.get(key)?.takeIf { !it.isRecycled }
    }

    fun put(url: String?, bitmap: Bitmap?, fullQuality: Boolean) {
        if (url.isNullOrBlank() || bitmap == null || bitmap.isRecycled) return
        if (bitmap.byteCount > MAX_ENTRY_BYTES) return
        val key = if (fullQuality) "$url|full" else url
        cache.put(key, bitmap)
    }

    fun evict(url: String?) {
        if (url.isNullOrBlank()) return
        cache.remove(url)
        cache.remove("$url|full")
    }

    fun clear() {
        cache.evictAll()
    }
}

// The user can choose Vault after seeing the preview. Isolate even in-flight
// requests from Picasso's shared dispatcher and its disk-backed HTTP client.
private object DownloadPreviewLoader {
    @Volatile private var instance: Picasso? = null

    fun get(context: Context): Picasso = instance ?: synchronized(this) {
        instance ?: Picasso.Builder(context.applicationContext)
            .downloader(OkHttp3Downloader(OkHttpClient.Builder().cache(null).build()))
            .build().also { instance = it }
    }
}

/**
 * Image and artwork loader for Compose.
 *
 * - Normal remote URLs (`!downloadPreview`) check synchronous RAM + fast 256px WebP `art_thumbs`
 *   cache (and show any cached local [fallbackUri] immediately while remote loads), persist
 *   resolved list thumbnails to `art_thumbs`, and decode list thumbnails as `RGB_565`.
 * - Download previews (`downloadPreview = true`) never write to disk; they use the bounded
 *   RAM-only [DownloadPreviewMemoryCache] (wiped on Vault lock/wipe, Incognito exit, and UI hide).
 * - Local files and `content://` URIs decode & cache `256x256` WebP thumbnails via
 *   [PlaybackArtworkLoader].
 */
@Composable
fun PicassoImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    @DrawableRes placeholderRes: Int? = null,
    placeholderIconSize: Dp = 22.dp,
    fullQuality: Boolean = false,
    fallbackUri: String? = null,
    deferLoad: Boolean = false,
    colorFilter: ColorFilter? = null,
    downloadPreview: Boolean = false,
) {
    val context = LocalContext.current
    val activeUrl = url?.takeIf { it.isNotBlank() }
    val isRemote = remember(activeUrl) {
        activeUrl?.startsWith("http://", ignoreCase = true) == true ||
            activeUrl?.startsWith("https://", ignoreCase = true) == true
    }

    val initialRemoteRamHit = remember(activeUrl, fullQuality, downloadPreview) {
        if (activeUrl == null) null
        else if (downloadPreview) DownloadPreviewMemoryCache.get(activeUrl, fullQuality)
        else PlaybackArtworkLoader.peekBitmap(activeUrl, fullQuality)
    }
    val initialCached = remember(activeUrl, fallbackUri, fullQuality, downloadPreview, initialRemoteRamHit) {
        if (initialRemoteRamHit != null) return@remember initialRemoteRamHit
        if (downloadPreview) return@remember null
        PlaybackArtworkLoader.peekBitmap(fallbackUri, fullQuality)
            ?: if (fullQuality) {
                PlaybackArtworkLoader.peekBitmap(activeUrl, false)
                    ?: PlaybackArtworkLoader.peekBitmap(fallbackUri, false)
            } else {
                null
            }
    }

    var bitmap by remember(activeUrl, fallbackUri, fullQuality, downloadPreview) {
        mutableStateOf<Bitmap?>(initialCached)
    }
    var remoteFailed by remember(activeUrl, fallbackUri, fullQuality, downloadPreview) {
        mutableStateOf(false)
    }
    var diskRemoteHit by remember(activeUrl, fallbackUri, fullQuality, downloadPreview) {
        mutableStateOf(initialRemoteRamHit != null)
    }
    var diskChecked by remember(activeUrl, fallbackUri, fullQuality, downloadPreview) {
        mutableStateOf(
            initialRemoteRamHit != null ||
                fullQuality ||
                downloadPreview ||
                !isRemote
        )
    }

    if (isRemote && activeUrl != null) {
        // Fast ~2ms disk WebP check before waking Picasso/OkHttp on cold launch:
        // 1) If activeUrl is already cached in art_thumbs, display immediately and skip network/Picasso.
        // 2) Otherwise, if fallbackUri has a cached local thumbnail, display it right away while remote loads.
        if (!downloadPreview && !fullQuality && !diskChecked && !deferLoad) {
            LaunchedEffect(activeUrl, fallbackUri, deferLoad) {
                val cachedRemote = PlaybackArtworkLoader.peekOrLoadDiskThumb(context, activeUrl)
                if (cachedRemote != null && !cachedRemote.isRecycled) {
                    bitmap = cachedRemote
                    diskRemoteHit = true
                    diskChecked = true
                    return@LaunchedEffect
                }
                if (!fallbackUri.isNullOrBlank()) {
                    val cachedLocal = PlaybackArtworkLoader.peekOrLoadDiskThumb(context, fallbackUri)
                    if (cachedLocal != null && !cachedLocal.isRecycled && bitmap == null) {
                        bitmap = cachedLocal
                    }
                }
                diskChecked = true
            }
        }

        if (diskChecked && !diskRemoteHit && !remoteFailed) {
            DisposableEffect(activeUrl, fullQuality, deferLoad, downloadPreview) {
                val cached = if (downloadPreview) {
                    DownloadPreviewMemoryCache.get(activeUrl, fullQuality)
                } else {
                    PlaybackArtworkLoader.peekBitmap(activeUrl, fullQuality)
                }
                if (cached != null) {
                    bitmap = cached
                    return@DisposableEffect onDispose {}
                }
                if (deferLoad) {
                    return@DisposableEffect onDispose {}
                }
                val loader = if (downloadPreview) DownloadPreviewLoader.get(context) else Picasso.get()
                val target = object : Target {
                    override fun onBitmapLoaded(loadedBitmap: Bitmap?, from: Picasso.LoadedFrom?) {
                        if (loadedBitmap != null && !loadedBitmap.isRecycled) {
                            if (downloadPreview) {
                                DownloadPreviewMemoryCache.put(activeUrl, loadedBitmap, fullQuality)
                            } else if (!fullQuality) {
                                PlaybackArtworkLoader.persistDiskThumbAsync(context, activeUrl, loadedBitmap)
                            } else {
                                PlaybackArtworkLoader.putBitmap(activeUrl, loadedBitmap, true)
                            }
                            bitmap = loadedBitmap
                        }
                    }

                    override fun onBitmapFailed(e: Exception?, errorDrawable: Drawable?) {
                        // Preserve any local fallback bitmap already on screen instead of flashing blank.
                        remoteFailed = true
                    }

                    override fun onPrepareLoad(placeHolderDrawable: Drawable?) {}
                }

                try {
                    val request = loader.load(activeUrl)
                    if (downloadPreview) {
                        request.memoryPolicy(MemoryPolicy.NO_CACHE, MemoryPolicy.NO_STORE)
                            .networkPolicy(NetworkPolicy.NO_CACHE, NetworkPolicy.NO_STORE)
                    }
                    if (!fullQuality) {
                        request.config(Bitmap.Config.RGB_565)
                            .resize(256, 256)
                            .onlyScaleDown()
                            .centerCrop()
                    }
                    request.into(target)
                } catch (_: Exception) {
                    remoteFailed = true
                }

                onDispose {
                    try {
                        loader.cancelRequest(target)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        // Full local extraction fallback if remote failed (e.g. offline) and we still lack a bitmap.
        if (remoteFailed && bitmap == null && !fallbackUri.isNullOrBlank() && !downloadPreview) {
            LaunchedEffect(fallbackUri, fullQuality, deferLoad, remoteFailed) {
                if (deferLoad) return@LaunchedEffect
                val loaded = PlaybackArtworkLoader.peekBitmap(fallbackUri, fullQuality)
                    ?: withContext(Dispatchers.IO) {
                        PlaybackArtworkLoader.loadUriBitmap(context, fallbackUri, fullQuality = fullQuality)
                    }
                if (loaded != null && !loaded.isRecycled) {
                    bitmap = loaded
                }
            }
        }
    } else {
        val localSource = activeUrl ?: fallbackUri
        LaunchedEffect(localSource, fallbackUri, fullQuality, deferLoad) {
            if (deferLoad) return@LaunchedEffect
            val primary = localSource?.takeIf { it.isNotBlank() }
            if (primary == null) {
                bitmap = null
                return@LaunchedEffect
            }
            var loaded = PlaybackArtworkLoader.peekBitmap(primary, fullQuality)
                ?: withContext(Dispatchers.IO) {
                    PlaybackArtworkLoader.loadUriBitmap(context, primary, fullQuality = fullQuality)
                }
            if (loaded == null && !fallbackUri.isNullOrBlank() && fallbackUri != primary) {
                loaded = PlaybackArtworkLoader.peekBitmap(fallbackUri, fullQuality)
                    ?: withContext(Dispatchers.IO) {
                        PlaybackArtworkLoader.loadUriBitmap(context, fallbackUri, fullQuality = fullQuality)
                    }
            }
            bitmap = loaded
        }
    }

    val currentBitmap = bitmap
    if (currentBitmap != null && !currentBitmap.isRecycled) {
        Image(
            bitmap = currentBitmap.asImageBitmap(),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
            colorFilter = colorFilter,
        )
    } else if (placeholderRes != null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(placeholderRes),
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.size(placeholderIconSize),
            )
        }
    } else {
        Box(modifier = modifier)
    }
}
