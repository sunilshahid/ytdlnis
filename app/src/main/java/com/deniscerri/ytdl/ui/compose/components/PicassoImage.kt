package com.deniscerri.ytdl.ui.compose.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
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
import com.squareup.picasso.MemoryPolicy
import com.squareup.picasso.NetworkPolicy
import com.squareup.picasso.OkHttp3Downloader
import com.squareup.picasso.Picasso
import com.squareup.picasso.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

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
 * - Remote URLs (`http`/`https`) use Picasso (resized to 256x256 when `!fullQuality`) and fall back to
 *   [fallbackUri] on failure/offline so local files can still produce a cached 256x256 artwork/video frame.
 * - Local files and `content://` URIs decode & cache `256x256` WebP thumbnails via [PlaybackArtworkLoader]
 *   with synchronous memory LRU cache initialization so fast scrolling never flashes placeholder ghosts.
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
    val initialCached = remember(url, fallbackUri, fullQuality, downloadPreview) {
        if (downloadPreview) return@remember null
        PlaybackArtworkLoader.peekBitmap(url, fullQuality)
            ?: PlaybackArtworkLoader.peekBitmap(fallbackUri, fullQuality)
            ?: if (fullQuality) {
                PlaybackArtworkLoader.peekBitmap(url, false)
                    ?: PlaybackArtworkLoader.peekBitmap(fallbackUri, false)
            } else {
                null
            }
    }
    var bitmap by remember(url, fallbackUri, fullQuality, downloadPreview) { mutableStateOf<Bitmap?>(initialCached) }
    var remoteFailed by remember(url, fallbackUri, fullQuality, downloadPreview) { mutableStateOf(false) }

    val activeUrl = url?.takeIf { it.isNotBlank() }
    val isRemote = remember(activeUrl) {
        activeUrl?.startsWith("http://", ignoreCase = true) == true ||
            activeUrl?.startsWith("https://", ignoreCase = true) == true
    }

    if (isRemote && !remoteFailed && activeUrl != null) {
        DisposableEffect(activeUrl, fullQuality, deferLoad, downloadPreview) {
            val cached = if (downloadPreview) null else PlaybackArtworkLoader.peekBitmap(activeUrl, fullQuality)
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
                    if (!downloadPreview && loadedBitmap != null && !loadedBitmap.isRecycled) {
                        PlaybackArtworkLoader.putBitmap(activeUrl, loadedBitmap, fullQuality)
                    }
                    bitmap = loadedBitmap
                }

                override fun onBitmapFailed(e: Exception?, errorDrawable: Drawable?) {
                    bitmap = null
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
                    request.resize(256, 256).onlyScaleDown().centerCrop()
                }
                request.into(target)
            } catch (_: Exception) {
                bitmap = null
                remoteFailed = true
            }

            onDispose {
                try {
                    loader.cancelRequest(target)
                } catch (_: Exception) {
                }
            }
        }
    } else {
        val localSource = if (isRemote) fallbackUri else (activeUrl ?: fallbackUri)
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
