package com.deniscerri.ytdl.ui.play.lyrics.aod

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsRepository
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.lyrics.theme.AodElementId
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsVisualizerCanvas
import com.deniscerri.ytdl.ui.compose.play.lyrics.NoLyricsStage
import com.deniscerri.ytdl.ui.compose.play.lyrics.SyncedLyricsViewport
import com.deniscerri.ytdl.ui.compose.play.lyrics.rememberSmoothPlaybackPositionMs
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.ui.play.lyrics.LyricsDisplayMode
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class AodPlaybackChrome(
    val currentItem: PlaybackItem? = null,
    val playing: Boolean = false,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
)

/**
 * Pure `#000000` OLED Always-On Display (AOD) / Lock Screen Lyrics Activity.
 * - Shows cleanly over PIN-locked keyguard without triggering a PIN prompt
 * - Supports all 10 modular AOD widgets & stretchy dynamically-filled Lyrics box
 * - Subtle 60s burn-in protection shift, configurable brightness, blurred art backdrop, double-tap dismiss
 */
class AodLyricsActivity : ComponentActivity() {

    private lateinit var lyricsRepository: LyricsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        super.onCreate(savedInstanceState)
        PlaybackController.init(this)
        LyricsThemeStore.init(this)
        lyricsRepository = LyricsRepository(applicationContext)
        val isPreview = intent?.getBooleanExtra(EXTRA_IS_PREVIEW, false) == true
        val isAutoLaunched = intent?.getBooleanExtra(EXTRA_AUTO_LAUNCHED, false) == true

        setContent {
            YtdlnisTheme {
                AodScreenRoot(
                    lyricsRepository = lyricsRepository,
                    isPreview = isPreview,
                    isAutoLaunched = isAutoLaunched,
                    onDismiss = { finish() }
                )
            }
        }
        hideSystemBars()
    }

    override fun onStart() {
        super.onStart()
        isActive = true
        LyricsThemeStore.refresh(this)
    }

    override fun onStop() {
        isActive = false
        super.onStop()
    }

    override fun onDestroy() {
        isActive = false
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    companion object {
        const val EXTRA_IS_PREVIEW = "extra_is_preview"
        const val EXTRA_AUTO_LAUNCHED = "extra_auto_launched"

        @Volatile
        var isActive: Boolean = false
            private set
    }
}

@Composable
private fun AodScreenRoot(
    lyricsRepository: LyricsRepository,
    isPreview: Boolean,
    isAutoLaunched: Boolean = false,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val chromeFlow = remember {
        PlaybackController.state
            .map {
                AodPlaybackChrome(
                    currentItem = it.currentItem,
                    playing = it.playing,
                    durationMs = it.durationMs,
                    playbackSpeed = it.playbackSpeed,
                )
            }
            .distinctUntilChanged()
    }
    val initialChrome = remember {
        PlaybackController.state.value.let {
            AodPlaybackChrome(it.currentItem, it.playing, it.durationMs, it.playbackSpeed)
        }
    }
    val pb by chromeFlow.collectAsState(initial = initialChrome)
    val posFlow = remember { PlaybackController.state.map { it.positionMs }.distinctUntilChanged() }
    val reportedPosMs by posFlow.collectAsState(initial = PlaybackController.state.value.positionMs)
    val audioSessionId by PlaybackController.audioSessionId.collectAsStateWithLifecycle()
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

    var doc by remember { mutableStateOf<LyricsDocument?>(null) }
    var renderedDoc by remember { mutableStateOf<LyricsDocument?>(null) }
    var artColors by remember { mutableStateOf<List<Int>?>(null) }
    var artBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var blurredArtBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lookupCompleted by remember(pb.currentItem?.mediaId) { mutableStateOf(false) }

    LaunchedEffect(doc, config.aodShowRomanization) {
        val raw = doc
        renderedDoc = when {
            raw == null -> null
            config.aodShowRomanization && Romanizer.canRomanizeDocument(raw) -> {
                withContext(Dispatchers.Default) { Romanizer.romanizeDocument(raw) }
            }
            else -> raw
        }
    }

    val currentItem = pb.currentItem
    LaunchedEffect(currentItem?.mediaId) {
        lookupCompleted = false
        if (currentItem == null) {
            doc = null
            artColors = null
            artBitmap = null
            blurredArtBitmap = null
            lookupCompleted = true
            return@LaunchedEffect
        }
        doc = lyricsRepository.load(
            item = currentItem,
            durationMs = pb.durationMs,
            forceRefresh = false,
            allowNetwork = false
        )
        lookupCompleted = true
        val palette = PlaybackColors.lyricsArtPalette(context, currentItem)
        artColors = palette?.gradientStops()
        artBitmap = PlaybackArtworkLoader.bitmapFor(context, currentItem)
    }

    LaunchedEffect(currentItem?.mediaId) {
        val activeId = currentItem?.mediaId ?: return@LaunchedEffect
        LyricsRepository.updates.collect { event ->
            if (event.mediaId == activeId) {
                when {
                    event.cleared -> doc = null
                    event.document != null -> {
                        doc = event.document
                        lookupCompleted = true
                    }
                    event.offsetMs != null -> {
                        doc = doc?.withOffset(event.offsetMs)
                    }
                }
            }
        }
    }

    // Fast cross-API (Android 7–16) StackBlur cached per artwork + quantized blur strength
    val blurStep = (config.aodBlurStrength.coerceIn(0f, 1f) * 20f).roundToInt()
    LaunchedEffect(artBitmap, config.aodBlurredArtBg, blurStep) {
        val src = artBitmap
        if (!config.aodBlurredArtBg || src == null || src.isRecycled) {
            blurredArtBitmap = null
            return@LaunchedEffect
        }
        val radius = (blurStep * 1.15f).roundToInt().coerceIn(0, 24)
        blurredArtBitmap = if (radius <= 0) {
            src
        } else {
            withContext(Dispatchers.Default) {
                fastStackBlurBitmap(src, radius)
            }
        }
    }

    // Apply user-configured AOD brightness & refresh cadence cleanly
    LaunchedEffect(config.aodAutoBrightness, config.aodBrightness, pb.playing, isAutoLaunched) {
        val win = (context as? Activity)?.window ?: return@LaunchedEffect
        win.attributes = win.attributes.apply {
            screenBrightness = if (config.aodAutoBrightness) {
                if (isAutoLaunched) 0.18f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                config.aodBrightness.coerceIn(0.01f, 1.0f)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                preferredRefreshRate = if (pb.playing) 60f else 30f
            }
        }
    }

    // Optional auto-dismiss when no lyrics exist (never during manual Preview AOD)
    LaunchedEffect(config.autoDismissNoLyrics, lookupCompleted, doc, currentItem?.mediaId, isPreview) {
        if (!isPreview && config.autoDismissNoLyrics && lookupCompleted && currentItem != null && doc == null) {
            delay(2400L)
            onDismiss()
        }
    }

    val smoothPosMs by rememberSmoothPlaybackPositionMs(
        mediaId = currentItem?.mediaId,
        positionMs = reportedPosMs,
        isPlaying = pb.playing,
        playbackSpeed = pb.playbackSpeed
    )

    // OLED burn-in protection: subtle deterministic shift every 60 seconds
    var burnInStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            burnInStep = (burnInStep + 1) % 8
        }
    }
    val shiftOffsets = remember {
        listOf(
            0f to 0f,
            4f to 3f,
            7f to -3f,
            -5f to 4f,
            -7f to -4f,
            3f to 6f,
            -4f to 6f,
            5f to -6f
        )
    }
    val targetShift = shiftOffsets[burnInStep]
    val shiftX by animateFloatAsState(targetShift.first, tween(1800), label = "aodShiftX")
    val shiftY by animateFloatAsState(targetShift.second, tween(1800), label = "aodShiftY")

    val activeColorInts = remember(config, artColors) {
        config.resolvedGradientColors(artColors)
    }
    val activeColors = remember(activeColorInts) {
        activeColorInts.map { Color(it) }
    }
    val accent = activeColors.firstOrNull() ?: Color(0xFFFF7A6B)
    val activeFontFamily = remember(config.fontId, config.activeFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)
    }
    val inactiveFontFamily = remember(config.fontId, config.inactiveFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.inactiveFontWeight)
    }

    val lineIndex by remember(renderedDoc) { derivedStateOf { renderedDoc?.activeLineIndex(smoothPosMs) ?: -1 } }
    var showDismissHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(2500L)
        showDismissHint = false
    }

    val visibleLayout = remember(config.aodLayout) { config.aodLayout.filter { it.visible } }
    val showBottomFooter = remember(doc, visibleLayout, currentItem) {
        doc != null && visibleLayout.none { it.id == AodElementId.SONG_INFO } && currentItem != null
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onDismiss() })
            }
    ) {
        val rootMaxW = maxWidth
        val rootMaxH = maxHeight
        val screenW = with(density) { rootMaxW.toPx() }.coerceAtLeast(1f)
        val screenH = with(density) { rootMaxH.toPx() }.coerceAtLeast(1f)

        // Optional atmospheric blurred album art backdrop (true cross-API blur on Android 7–16)
        val bgBitmap = blurredArtBitmap ?: artBitmap
        if (config.aodBlurredArtBg && bgBitmap != null && !bgBitmap.isRecycled) {
            Image(
                bitmap = bgBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            val scrimAlpha = (0.52f + 0.22f * config.aodBlurStrength.coerceIn(0f, 1f)).coerceIn(0.45f, 0.78f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = with(density) { shiftX.dp.toPx() }
                    translationY = with(density) { shiftY.dp.toPx() }
                }
        ) {
            visibleLayout.forEach { elem ->
                val xPx = (elem.xFrac * screenW).roundToInt()
                val yPx = (elem.yFrac * screenH).roundToInt()
                val boxW = rootMaxW * elem.wFrac
                val boxH = rootMaxH * elem.hFrac

                Box(
                    modifier = Modifier
                        .offset { IntOffset(xPx, yPx) }
                        .size(width = boxW, height = boxH)
                ) {
                    when (elem.id) {
                        AodElementId.CLOCK_DIGITAL -> {
                            AodDigitalClockWidget(fontFamily = activeFontFamily, liveTick = true)
                        }

                        AodElementId.CLOCK_ANALOG -> {
                            AodAnalogClockWidget(accent = accent, liveTick = true)
                        }

                        AodElementId.WEATHER -> {
                            AodWeatherWidget(
                                city = config.aodWeatherCity,
                                lat = config.aodWeatherLat,
                                lon = config.aodWeatherLon,
                                useFahrenheit = config.aodWeatherUseFahrenheit,
                                accent = accent
                            )
                        }

                        AodElementId.ALBUM_ART -> {
                            AodAlbumArtWidget(
                                artworkUrl = currentItem?.artworkUri,
                                fallbackArtworkUri = currentItem?.localUri,
                                style = config.aodAlbumArtStyle,
                                accent = accent,
                                isPlaying = pb.playing
                            )
                        }

                        AodElementId.PHOTO -> {
                            AodPhotoWidget(
                                photoUris = config.aodPhotoUris,
                                mode = config.aodPhotoMode,
                                cycleSec = config.aodPhotoCycleSec,
                                accent = accent,
                                emptyHint = "No photos"
                            )
                        }

                        AodElementId.LYRICS -> {
                            val currentDoc = renderedDoc
                            if (currentDoc != null) {
                                SyncedLyricsViewport(
                                    document = currentDoc,
                                    positionMs = { smoothPosMs },
                                    activeLineIndex = lineIndex,
                                    isPlaying = pb.playing,
                                    config = config,
                                    artColors = artColors,
                                    activeFontFamily = activeFontFamily,
                                    inactiveFontFamily = inactiveFontFamily,
                                    mode = LyricsDisplayMode.KARAOKE,
                                    respectThemeHighlightDirectly = true,
                                    scrollAnchor = 0.5f,
                                    fontScale = 1.0f,
                                    showRomanization = config.aodShowRomanization,
                                    interactive = true,
                                    showBackToCurrentPill = false,
                                    horizontalPadding = 14.dp,
                                    edgeFadeHeight = (boxH * 0.12f).coerceIn(20.dp, 40.dp),
                                    useEdgeBlur = true,
                                    onLineClick = { line ->
                                        line.startMs?.let { start ->
                                            PlaybackController.seekTo((start + currentDoc.offsetMs).coerceAtLeast(0L))
                                        }
                                    },
                                    onEmptyDoubleTap = onDismiss,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                NoLyricsStage(
                                    title = currentItem?.title.orEmpty(),
                                    artist = currentItem?.artist.orEmpty(),
                                    isLoading = !lookupCompleted && currentItem != null,
                                    isNothingPlaying = currentItem == null,
                                    showAmbientAnimation = config.visualizerShowNoLyricsAnim,
                                    isPlaying = pb.playing,
                                    config = config,
                                    artColors = artColors,
                                    fontFamily = activeFontFamily,
                                    compact = boxH < 210.dp,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        AodElementId.PROGRESS_BAR -> {
                            AodProgressBarWidget(
                                positionMs = { smoothPosMs },
                                durationMs = pb.durationMs,
                                activeColors = activeColors
                            )
                        }

                        AodElementId.SONG_INFO -> {
                            AodSongInfoWidget(
                                title = currentItem?.title.orEmpty(),
                                artist = currentItem?.artist.orEmpty(),
                                activeColors = activeColors,
                                alignment = config.alignment,
                                fontFamily = activeFontFamily,
                                angleDeg = config.resolvedAngleDeg()
                            )
                        }

                        AodElementId.VISUALIZER -> {
                            LyricsVisualizerCanvas(
                                style = config.visualizerStyle,
                                colors = activeColorInts,
                                isPlaying = pb.playing,
                                enabled = config.visualizerEnabled && (doc != null || config.visualizerShowNoLyricsAnim),
                                accurateMode = config.visualizerAccurate,
                                batterySaverAware = config.batterySaverAware,
                                activeLineIndex = lineIndex,
                                playbackSpeed = pb.playbackSpeed,
                                audioSessionId = audioSessionId,
                                alphaScale = config.visualizerBrightness,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        AodElementId.CONTROLS -> {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { PlaybackController.previous() }) {
                                    Icon(painterResource(R.drawable.ic_skip_previous), null, tint = Color.White.copy(0.75f))
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = accent.copy(alpha = 0.16f),
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    IconButton(onClick = { PlaybackController.togglePlayPause() }) {
                                        Icon(
                                            painterResource(if (pb.playing) R.drawable.ic_pause_rounded else R.drawable.ic_play_rounded),
                                            null,
                                            tint = accent,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                                IconButton(onClick = { PlaybackController.next() }) {
                                    Icon(painterResource(R.drawable.ic_skip_next), null, tint = Color.White.copy(0.75f))
                                }
                            }
                        }
                    }
                }
            }

            // Bottom subtle song footer + dismiss hint (hidden if Song Info widget is active or empty state already shows title)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (showBottomFooter) {
                    val trackFooter = listOfNotNull(
                        currentItem?.title?.takeIf { it.isNotBlank() },
                        currentItem?.artist?.takeIf { it.isNotBlank() }
                    ).joinToString(" — ")
                    if (trackFooter.isNotBlank()) {
                        Text(
                            text = "♪ $trackFooter",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                AnimatedVisibility(
                    visible = showDismissHint,
                    exit = fadeOut(tween(durationMillis = 600))
                ) {
                    Text(
                        text = "Double-tap to dismiss",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.45f)
                    )
                }
            }
        }
    }
}

/**
 * Fast, allocation-light multi-pass separable box blur on a downscaled copy of [source].
 * Works identically across Android 7–16 (including Android 9 where Compose Modifier.blur is a no-op).
 */
private fun fastStackBlurBitmap(source: Bitmap, radius: Int): Bitmap {
    val r = radius.coerceIn(1, 24)
    val maxDim = 128
    val scaleW: Int
    val scaleH: Int
    if (source.width >= source.height) {
        scaleW = maxDim
        scaleH = ((source.height.toFloat() / source.width.coerceAtLeast(1)) * maxDim).roundToInt().coerceAtLeast(16)
    } else {
        scaleH = maxDim
        scaleW = ((source.width.toFloat() / source.height.coerceAtLeast(1)) * maxDim).roundToInt().coerceAtLeast(16)
    }
    if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
    val scaled = runCatching { Bitmap.createScaledBitmap(source, scaleW, scaleH, true) }.getOrNull() ?: return source
    val out = runCatching { scaled.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
    if (scaled !== source) scaled.recycle()
    if (out == null) return source

    val w = out.width
    val h = out.height
    val pixels = IntArray(w * h)
    val temp = IntArray(w * h)
    out.getPixels(pixels, 0, w, 0, 0, w, h)

    // Two separable box-blur passes approximate a smooth Gaussian blur cleanly
    val passes = if (r >= 10) 3 else 2
    val passR = (r / passes).coerceAtLeast(1)
    val window = passR * 2 + 1
    repeat(passes) {
        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -passR..passR) {
                val px = pixels[rowOff + k.coerceIn(0, w - 1)]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                temp[rowOff + x] = (0xFF shl 24) or ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window)
                val outPx = pixels[rowOff + (x - passR).coerceIn(0, w - 1)]
                val inPx = pixels[rowOff + (x + passR + 1).coerceIn(0, w - 1)]
                rSum += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                gSum += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (k in -passR..passR) {
                val px = temp[k.coerceIn(0, h - 1) * w + x]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or ((rSum / window) shl 16) or ((gSum / window) shl 8) or (bSum / window)
                val outPx = temp[(y - passR).coerceIn(0, h - 1) * w + x]
                val inPx = temp[(y + passR + 1).coerceIn(0, h - 1) * w + x]
                rSum += ((inPx shr 16) and 0xFF) - ((outPx shr 16) and 0xFF)
                gSum += ((inPx shr 8) and 0xFF) - ((outPx shr 8) and 0xFF)
                bSum += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}
