package com.deniscerri.ytdl.ui.play.lyrics.aod

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsRepository
import com.deniscerri.ytdl.lyrics.theme.AodElementId
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsVisualizerCanvas
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure `#000000` OLED Always-On Display (AOD) / Lock Screen Lyrics Activity.
 * - Shows over keyguard (`setShowWhenLocked(true)`, `setTurnScreenOn(true)` API 27+ + legacy compat)
 * - Periodic subtle 60s pixel shift for OLED burn-in protection
 * - Honors all Theme Engine styling & AOD Layout Editor coordinates
 * - Double-tap anywhere to dismiss cleanly
 */
class AodLyricsActivity : ComponentActivity() {

    private lateinit var lyricsRepository: LyricsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        super.onCreate(savedInstanceState)
        PlaybackController.init(this)
        LyricsThemeStore.init(this)
        lyricsRepository = LyricsRepository(applicationContext)

        setContent {
            YtdlnisTheme {
                AodScreenRoot(
                    lyricsRepository = lyricsRepository,
                    onDismiss = { finish() }
                )
            }
        }
        hideSystemBars()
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
}

@Composable
private fun AodScreenRoot(
    lyricsRepository: LyricsRepository,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val pb by PlaybackController.state.collectAsStateWithLifecycle()
    val audioSessionId by PlaybackController.audioSessionId.collectAsStateWithLifecycle()
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

    @Suppress("UNUSED_EXPRESSION")
    fontRev

    var doc by remember { mutableStateOf<LyricsDocument?>(null) }
    var artColors by remember { mutableStateOf<List<Int>?>(null) }
    var artBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val currentItem = pb.currentItem
    LaunchedEffect(currentItem?.mediaId) {
        if (currentItem == null) {
            doc = null
            artColors = null
            artBitmap = null
            return@LaunchedEffect
        }
        doc = lyricsRepository.load(
            item = currentItem,
            durationMs = pb.durationMs,
            forceRefresh = false,
            allowNetwork = false
        )
        val palette = PlaybackColors.lyricsArtPalette(context, currentItem)
        artColors = palette?.gradientStops()
        artBitmap = PlaybackArtworkLoader.bitmapFor(context, currentItem)
    }

    // Smooth 60 FPS anchored playback clock
    var smoothPosMs by remember { mutableLongStateOf(pb.positionMs) }
    LaunchedEffect(pb.positionMs, pb.playing, pb.playbackSpeed) {
        var anchorMs = pb.positionMs
        var anchorElapsed = SystemClock.elapsedRealtime()
        smoothPosMs = anchorMs
        if (!pb.playing) return@LaunchedEffect
        while (true) {
            withFrameNanos {
                val est = anchorMs + ((SystemClock.elapsedRealtime() - anchorElapsed) * pb.playbackSpeed).toLong()
                if (abs(pb.positionMs - est) > 80L) {
                    anchorMs = pb.positionMs
                    anchorElapsed = SystemClock.elapsedRealtime()
                    smoothPosMs = pb.positionMs
                } else {
                    smoothPosMs = est
                }
            }
        }
    }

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

    // Live wall clock text updated every 15s
    var clockText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("h:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(15_000L)
        }
    }

    val activeColors = config.resolvedGradientColors(artColors).map { Color(it) }
    val accent = activeColors.firstOrNull() ?: Color(0xFFFF7A6B)
    val activeBrush = Brush.horizontalGradient(
        if (activeColors.size >= 2) activeColors else listOf(accent, accent)
    )
    val activeFontFamily = LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)
    val inactiveFontFamily = LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.inactiveFontWeight)

    val lineIndex = doc?.activeLineIndex(smoothPosMs) ?: -1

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

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = with(density) { shiftX.dp.toPx() }
                    translationY = with(density) { shiftY.dp.toPx() }
                }
        ) {
            config.aodLayout.filter { it.visible }.forEach { elem ->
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
                        AodElementId.CLOCK -> if (config.aodClockAboveLyrics) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = clockText,
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 48.sp,
                                    fontWeight = FontWeight.Light
                                )
                            }
                        }

                        AodElementId.ALBUM_ART -> {
                            val spinTransition = rememberInfiniteTransition(label = "vinylSpin")
                            val angle by spinTransition.animateFloat(
                                initialValue = 0f,
                                targetValue = if (pb.playing) 360f else 0f,
                                animationSpec = infiniteRepeatable(
                                    tween(durationMillis = 16000, easing = LinearEasing),
                                    RepeatMode.Restart
                                ),
                                label = "vinylAngle"
                            )
                            val artSize = min(boxW.value, boxH.value).dp.coerceIn(48.dp, 132.dp)
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xFF12141C),
                                    border = BorderStroke(2.dp, accent.copy(alpha = 0.65f)),
                                    modifier = Modifier
                                        .size(artSize)
                                        .graphicsLayer { rotationZ = if (pb.playing) angle else 0f }
                                ) {
                                    val bmp = artBitmap
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = currentItem?.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize().clip(CircleShape)
                                        )
                                    } else {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(painterResource(R.drawable.ic_lyrics), null, tint = accent)
                                        }
                                    }
                                }
                            }
                        }

                        AodElementId.LYRICS -> {
                            val align = when (config.alignment) {
                                LyricsAlignment.LEFT -> TextAlign.Start
                                LyricsAlignment.CENTER -> TextAlign.Center
                                LyricsAlignment.RIGHT -> TextAlign.End
                            }
                            val hAlign = when (config.alignment) {
                                LyricsAlignment.LEFT -> Alignment.Start
                                LyricsAlignment.CENTER -> Alignment.CenterHorizontally
                                LyricsAlignment.RIGHT -> Alignment.End
                            }
                            val currentDoc = doc
                            val prevLine = currentDoc?.lines?.getOrNull(lineIndex - 1)?.text.orEmpty()
                            val currLine = currentDoc?.lines?.getOrNull(lineIndex)?.text
                                ?: currentItem?.title?.ifBlank { "No lyrics" }
                                ?: "Paused"
                            val nextLine = currentDoc?.lines?.getOrNull(lineIndex + 1)?.text.orEmpty()
                            val lineProgress = currentDoc?.lineProgress(smoothPosMs) ?: 1f

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = hAlign
                            ) {
                                if (prevLine.isNotBlank()) {
                                    Text(
                                        text = prevLine,
                                        color = Color(config.inactiveColorArgb).copy(alpha = 0.55f),
                                        fontFamily = inactiveFontFamily,
                                        fontWeight = FontWeight(config.inactiveFontWeight),
                                        fontSize = (config.inactiveSizeSp * 0.92f).sp,
                                        letterSpacing = config.letterSpacingSp.sp,
                                        textAlign = align,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(Modifier.height(14.dp))
                                }

                                Text(
                                    text = currLine,
                                    style = TextStyle(
                                        fontFamily = activeFontFamily,
                                        fontWeight = FontWeight(config.activeFontWeight),
                                        fontSize = config.activeSizeSp.coerceIn(20f, 38f).sp,
                                        lineHeight = (config.activeSizeSp * config.lineHeightFactor).sp,
                                        letterSpacing = config.letterSpacingSp.sp,
                                        brush = activeBrush
                                    ),
                                    textAlign = align,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                        .drawWithContent {
                                            drawContent()
                                            if (currentDoc?.isSynced == true && pb.playing) {
                                                val feather = 44.dp.toPx()
                                                val sx = size.width * lineProgress
                                                drawRect(
                                                    brush = Brush.horizontalGradient(
                                                        colorStops = arrayOf(
                                                            0f to Color.Black,
                                                            ((sx - feather * 0.35f) / size.width.coerceAtLeast(1f)).coerceIn(0.01f, 0.97f) to Color.Black,
                                                            ((sx + feather * 0.65f) / size.width.coerceAtLeast(1f)).coerceIn(0.02f, 0.99f) to Color.Black.copy(alpha = 0.42f),
                                                            1f to Color.Black.copy(alpha = 0.42f)
                                                        )
                                                    ),
                                                    blendMode = BlendMode.DstIn
                                                )
                                            }
                                        }
                                )

                                if (nextLine.isNotBlank()) {
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        text = nextLine,
                                        color = Color(config.inactiveColorArgb).copy(alpha = 0.55f),
                                        fontFamily = inactiveFontFamily,
                                        fontWeight = FontWeight(config.inactiveFontWeight),
                                        fontSize = (config.inactiveSizeSp * 0.92f).sp,
                                        letterSpacing = config.letterSpacingSp.sp,
                                        textAlign = align,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        AodElementId.VISUALIZER -> {
                            LyricsVisualizerCanvas(
                                style = config.visualizerStyle,
                                colors = config.resolvedGradientColors(artColors),
                                isPlaying = pb.playing,
                                enabled = config.visualizerEnabled,
                                accurateMode = config.visualizerAccurate,
                                batterySaverAware = config.batterySaverAware,
                                activeLineIndex = lineIndex,
                                playbackSpeed = pb.playbackSpeed,
                                audioSessionId = audioSessionId,
                                alphaScale = 0.72f,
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

            // Bottom subtle song footer + dismiss hint (matches Dev_images 091954 / 092003)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val trackFooter = listOfNotNull(
                    currentItem?.title?.takeIf { it.isNotBlank() },
                    currentItem?.artist?.takeIf { it.isNotBlank() }
                ).joinToString(" — ")
                if (trackFooter.isNotBlank()) {
                    Text(
                        text = "♪ $trackFooter",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.62f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Double-tap to dismiss",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.36f)
                )
            }
        }
    }
}
