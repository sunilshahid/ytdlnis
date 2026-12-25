package com.deniscerri.ytdl.ui.compose.play.lyrics

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.play.lyrics.LyricsDisplayMode
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unified, pixel-centered scrollable Compose lyrics viewport shared between In-App Lyrics
 * and stretched AOD Lock Screen views.
 *
 * Uses exact measured item offsets (`animateScrollBy`) rather than item-index jumps so
 * variable-height wrapped lines glide smoothly with zero jitter.
 */
@Composable
fun SyncedLyricsViewport(
    document: LyricsDocument,
    positionMs: () -> Long,
    activeLineIndex: Int,
    isPlaying: Boolean,
    config: LyricsThemeConfig,
    artColors: List<Int>?,
    activeFontFamily: FontFamily,
    inactiveFontFamily: FontFamily,
    mode: LyricsDisplayMode,
    modifier: Modifier = Modifier,
    respectThemeHighlightDirectly: Boolean = false,
    scrollAnchor: Float = 0.42f,
    fontScale: Float = 1.0f,
    showRomanization: Boolean = false,
    interactive: Boolean = true,
    showBackToCurrentPill: Boolean = true,
    horizontalPadding: Dp = 18.dp,
    edgeFadeHeight: Dp = 44.dp,
    bottomClearance: Dp = 0.dp,
    useEdgeBlur: Boolean = false,
    artworkUri: String? = null,
    fallbackArtworkUri: String? = null,
    onLineClick: ((LyricsLine) -> Unit)? = null,
    onEmptyDoubleTap: (() -> Unit)? = null,
    onScrollDirectionChange: ((isScrollingUp: Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val sharedTextMeasurer = rememberTextMeasurer(cacheSize = 32)

    val activeColors = remember(config, artColors) {
        config.resolvedGradientColors(artColors).map { Color(it) }
    }
    val accentColor = remember(activeColors) { activeColors.firstOrNull() ?: Color(0xFFFF7A6B) }
    val inactiveContrast = config.inactiveContrast
    val inactiveBaseColor = remember(config.inactiveColorArgb, config.useAlbumArtColors, artColors, inactiveContrast) {
        if (config.useAlbumArtColors && !artColors.isNullOrEmpty() &&
            config.inactiveColorArgb == 0xFF8E8E93.toInt()
        ) {
            val hsl = FloatArray(3)
            androidx.core.graphics.ColorUtils.colorToHSL(artColors.first(), hsl)
            hsl[1] = minOf(hsl[1] * 0.30f, 0.22f)
            hsl[2] = when (inactiveContrast) {
                com.deniscerri.ytdl.lyrics.theme.LyricsInactiveContrast.OLED_DIM -> hsl[2].coerceIn(0.46f, 0.58f)
                com.deniscerri.ytdl.lyrics.theme.LyricsInactiveContrast.BALANCED -> hsl[2].coerceIn(0.58f, 0.70f)
                com.deniscerri.ytdl.lyrics.theme.LyricsInactiveContrast.CLASSIC -> hsl[2].coerceIn(0.68f, 0.82f)
            }
            Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
        } else {
            val raw = Color(config.inactiveColorArgb)
            if (raw.alpha < 0.3f) NEUTRAL_UNLIT_GREY else raw
        }
    }
    val unlitActiveLineGrey = remember(inactiveBaseColor, inactiveContrast) {
        inactiveBaseColor.copy(alpha = inactiveContrast.unlitAlpha)
    }
    val textAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> TextAlign.Start
        LyricsAlignment.CENTER -> TextAlign.Center
        LyricsAlignment.RIGHT -> TextAlign.End
    }
    val hAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> Alignment.Start
        LyricsAlignment.CENTER -> Alignment.CenterHorizontally
        LyricsAlignment.RIGHT -> Alignment.End
    }

    val isInstrumentalNow by remember(document) {
        derivedStateOf { document.isInstrumentalBreak(positionMs()) }
    }
    val isPreCueIntro by remember(document, activeLineIndex) {
        derivedStateOf {
            document.isSynced &&
                activeLineIndex < 0 &&
                !document.title.isNullOrBlank() &&
                (document.lines.firstOrNull()?.startMs?.let { firstStart ->
                    (firstStart + document.offsetMs) - positionMs() > 900L
                } == true)
        }
    }

    val lineGap = config.interLineSpacingDp.coerceIn(8, 64).dp
    val subLineGap = config.bilingualSubLineGapDp.coerceIn(2, 14).dp
    val effectiveActiveSp = (config.activeSizeSp * fontScale).coerceIn(16f, 52f)
    val effectiveInactiveSp = (config.inactiveSizeSp * fontScale).coerceIn(11f, 36f)
    val stageVerticalBias = ((scrollAnchor.coerceIn(0.20f, 0.72f) - 0.5f) * 2f).coerceIn(-0.62f, 0.48f)
    val stageAlignment = remember(stageVerticalBias) {
        BiasAlignment(horizontalBias = 0f, verticalBias = stageVerticalBias)
    }

    // Shared gesture modifier for single-stage modes (Focus & Cinema)
    val stageGestureModifier = Modifier
        .then(
            if (onEmptyDoubleTap != null) {
                Modifier.pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onEmptyDoubleTap() })
                }
            } else Modifier
        )
        .then(
            if (onScrollDirectionChange != null && interactive) {
                val revealThresholdPx = with(density) { 72.dp.toPx() }
                val hideThresholdPx = with(density) { 20.dp.toPx() }
                Modifier.pointerInput(onScrollDirectionChange, revealThresholdPx, hideThresholdPx) {
                    var upPull = 0f
                    var downPull = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            upPull = 0f
                            downPull = 0f
                        },
                        onDragEnd = {
                            upPull = 0f
                            downPull = 0f
                        },
                        onDragCancel = {
                            upPull = 0f
                            downPull = 0f
                        },
                        onVerticalDrag = { _, dragAmount ->
                            if (dragAmount > 0f) {
                                downPull = 0f
                                upPull += dragAmount
                                if (upPull >= revealThresholdPx) {
                                    upPull = 0f
                                    onScrollDirectionChange(true)
                                }
                            } else if (dragAmount < 0f) {
                                upPull = 0f
                                downPull += -dragAmount
                                if (downPull >= hideThresholdPx) {
                                    downPull = 0f
                                    onScrollDirectionChange(false)
                                }
                            }
                        }
                    )
                }
            } else Modifier
        )

    // Mode: Focus (`SIMPLE`) renders a clean single-line stage anchored to user's scrollAnchor
    if (mode == LyricsDisplayMode.SIMPLE) {
        val clampedIdx = if (document.isSynced && activeLineIndex >= 0 && document.lines.isNotEmpty()) {
            activeLineIndex.coerceIn(0, document.lines.lastIndex)
        } else {
            0
        }
        val activeLine = document.lines.getOrNull(clampedIdx)
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .then(stageGestureModifier)
                .padding(start = horizontalPadding, end = horizontalPadding, top = 20.dp, bottom = 20.dp + bottomClearance),
            contentAlignment = stageAlignment
        ) {
            val simpleWidthPx = constraints.maxWidth.coerceAtLeast(1)
            if (isPreCueIntro) {
                PreCueIntroTitleBlock(
                    title = document.title.orEmpty(),
                    artist = document.artist.orEmpty(),
                    activeColors = activeColors,
                    inactiveColor = inactiveBaseColor.copy(alpha = inactiveContrast.neighborAlpha),
                    activeFontFamily = activeFontFamily,
                    inactiveFontFamily = inactiveFontFamily,
                    activeSp = effectiveActiveSp,
                    inactiveSp = effectiveInactiveSp,
                    textAlign = textAlign,
                    hAlign = hAlign,
                    angleDeg = config.resolvedAngleDeg(),
                )
            } else if (activeLine != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = hAlign,
                    verticalArrangement = Arrangement.spacedBy(subLineGap + 2.dp)
                ) {
                    WordSyncedActiveLine(
                        line = activeLine,
                        lineIndex = clampedIdx,
                        doc = document,
                        fallbackText = activeLine.text,
                        positionMs = positionMs,
                        isPlaying = isPlaying,
                        config = config,
                        activeColors = activeColors,
                        unlitGrey = unlitActiveLineGrey,
                        fontFamily = activeFontFamily,
                        fontSizeSp = effectiveActiveSp,
                        applyLineEntrance = true,
                        entranceKey = clampedIdx,
                        maxLines = 8,
                        availableWidthPx = simpleWidthPx,
                        sharedTextMeasurer = sharedTextMeasurer,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (showRomanization && !activeLine.romanization.isNullOrBlank()) {
                        Text(
                            text = activeLine.romanization,
                            color = accentColor.copy(alpha = 0.85f),
                            fontFamily = inactiveFontFamily,
                            fontSize = (effectiveInactiveSp * 0.78f).coerceAtLeast(11f).sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (!activeLine.translation.isNullOrBlank() && activeLine.translation != activeLine.romanization) {
                        Text(
                            text = activeLine.translation,
                            color = inactiveBaseColor.copy(alpha = 0.78f),
                            fontFamily = inactiveFontFamily,
                            fontSize = (effectiveInactiveSp * 0.78f).coerceAtLeast(11f).sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    AnimatedVisibility(
                        visible = isInstrumentalNow,
                        enter = fadeIn(tween(450)),
                        exit = fadeOut(tween(300))
                    ) {
                        InstrumentalBreakDots(accentColor = accentColor, isPlaying = isPlaying, hAlign = hAlign)
                    }
                }
            }
        }
        return
    }

    // Mode: Cinema (`CINEMA`) renders a theatrical 3-line stage (previous / hero active / next)
    if (mode == LyricsDisplayMode.CINEMA) {
        val clampedIdx = if (document.isSynced && activeLineIndex >= 0 && document.lines.isNotEmpty()) {
            activeLineIndex.coerceIn(0, document.lines.lastIndex)
        } else {
            0
        }
        val activeLine = document.lines.getOrNull(clampedIdx)
        val prevLine = remember(document, clampedIdx) {
            var found: LyricsLine? = null
            val currText = activeLine?.text?.trim().orEmpty()
            for (i in (clampedIdx - 1) downTo (clampedIdx - 3).coerceAtLeast(0)) {
                val cand = document.lines[i]
                if (cand.text.isNotBlank() && cand.text.trim() != currText) {
                    found = cand
                    break
                }
            }
            found
        }
        val nextLine = remember(document, clampedIdx) {
            var found: LyricsLine? = null
            val currText = activeLine?.text?.trim().orEmpty()
            for (i in (clampedIdx + 1)..(clampedIdx + 3).coerceAtMost(document.lines.lastIndex)) {
                val cand = document.lines[i]
                if (cand.text.isNotBlank() && cand.text.trim() != currText) {
                    found = cand
                    break
                }
            }
            found
        }
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .then(stageGestureModifier)
                .padding(start = horizontalPadding, end = horizontalPadding, top = 24.dp, bottom = 24.dp + bottomClearance),
            contentAlignment = stageAlignment
        ) {
            val stageWidthPx = constraints.maxWidth.coerceAtLeast(1)
            if (isPreCueIntro) {
                PreCueIntroTitleBlock(
                    title = document.title.orEmpty(),
                    artist = document.artist.orEmpty(),
                    activeColors = activeColors,
                    inactiveColor = inactiveBaseColor.copy(alpha = inactiveContrast.neighborAlpha),
                    activeFontFamily = activeFontFamily,
                    inactiveFontFamily = inactiveFontFamily,
                    activeSp = (effectiveActiveSp * 1.06f).coerceIn(18f, 54f),
                    inactiveSp = effectiveInactiveSp,
                    textAlign = textAlign,
                    hAlign = hAlign,
                    angleDeg = config.resolvedAngleDeg(),
                )
            } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = hAlign,
                verticalArrangement = Arrangement.spacedBy(lineGap)
            ) {
                if (prevLine != null) {
                    Text(
                        text = prevLine.text,
                        color = inactiveBaseColor.copy(alpha = (inactiveContrast.neighborAlpha * 0.85f).coerceIn(0.18f, 0.65f)),
                        fontFamily = inactiveFontFamily,
                        fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                        fontSize = (effectiveInactiveSp * 0.90f).coerceAtLeast(12f).sp,
                        lineHeight = (effectiveInactiveSp * 0.90f * config.lineHeightFactor).sp,
                        textAlign = textAlign,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (interactive && onLineClick != null && prevLine.startMs != null) {
                                    Modifier.clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        onLineClick(prevLine)
                                    }
                                } else Modifier
                            )
                    )
                }

                if (activeLine != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = hAlign,
                        verticalArrangement = Arrangement.spacedBy(subLineGap + 2.dp)
                    ) {
                        WordSyncedActiveLine(
                            line = activeLine,
                            lineIndex = clampedIdx,
                            doc = document,
                            fallbackText = activeLine.text,
                            positionMs = positionMs,
                            isPlaying = isPlaying,
                            config = config,
                            activeColors = activeColors,
                            unlitGrey = unlitActiveLineGrey,
                            fontFamily = activeFontFamily,
                            fontSizeSp = (effectiveActiveSp * 1.06f).coerceIn(18f, 54f),
                            applyLineEntrance = true,
                            entranceKey = clampedIdx,
                            maxLines = 6,
                            availableWidthPx = stageWidthPx,
                            sharedTextMeasurer = sharedTextMeasurer,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (showRomanization && !activeLine.romanization.isNullOrBlank()) {
                            Text(
                                text = activeLine.romanization,
                                color = accentColor.copy(alpha = 0.88f),
                                fontFamily = inactiveFontFamily,
                                fontSize = (effectiveInactiveSp * 0.80f).coerceAtLeast(11f).sp,
                                textAlign = textAlign,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (!activeLine.translation.isNullOrBlank() && activeLine.translation != activeLine.romanization) {
                            Text(
                                text = activeLine.translation,
                                color = inactiveBaseColor.copy(alpha = 0.78f),
                                fontFamily = inactiveFontFamily,
                                fontSize = (effectiveInactiveSp * 0.80f).coerceAtLeast(11f).sp,
                                textAlign = textAlign,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        AnimatedVisibility(
                            visible = isInstrumentalNow,
                            enter = fadeIn(tween(450)),
                            exit = fadeOut(tween(300))
                        ) {
                            InstrumentalBreakDots(accentColor = accentColor, isPlaying = isPlaying, hAlign = hAlign)
                        }
                    }
                }

                if (nextLine != null) {
                    Text(
                        text = nextLine.text,
                        color = inactiveBaseColor.copy(alpha = inactiveContrast.neighborAlpha.coerceIn(0.22f, 0.72f)),
                        fontFamily = inactiveFontFamily,
                        fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                        fontSize = (effectiveInactiveSp * 0.92f).coerceAtLeast(12f).sp,
                        lineHeight = (effectiveInactiveSp * 0.92f * config.lineHeightFactor).sp,
                        textAlign = textAlign,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (interactive && onLineClick != null && nextLine.startMs != null) {
                                    Modifier.clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        onLineClick(nextLine)
                                    }
                                } else Modifier
                            )
                    )
                }
            }
            }
        }
        return
    }

    val listState = rememberLazyListState()
    var isUserBrowsing by remember(document.mediaId) { mutableStateOf(false) }
    var lastSnapRequestToken by remember { mutableIntStateOf(0) }
    var lastUserDragInteractionMs by remember { mutableLongStateOf(0L) }

    val scrollUpRevealThresholdPx = with(density) { 72.dp.toPx() }
    val scrollDownHideThresholdPx = with(density) { 20.dp.toPx() }
    var upwardPullAccumPx by remember { mutableFloatStateOf(0f) }
    var downwardPullAccumPx by remember { mutableFloatStateOf(0f) }

    // Detect real finger drags only (programmatic scroll animations never emit DragInteraction)
    LaunchedEffect(listState, interactive) {
        if (!interactive) return@LaunchedEffect
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                isUserBrowsing = true
                lastUserDragInteractionMs = System.currentTimeMillis()
                upwardPullAccumPx = 0f
                downwardPullAccumPx = 0f
            } else if (interaction is DragInteraction.Stop || interaction is DragInteraction.Cancel) {
                lastUserDragInteractionMs = System.currentTimeMillis()
                upwardPullAccumPx = 0f
                downwardPullAccumPx = 0f
            }
        }
    }

    // Track real user drag direction with a deliberate scroll-up threshold:
    // - Scrolling down toward the bottom (available.y < 0) hides header immediately and never reveals it.
    // - Scrolling up toward the top (available.y > 0) reveals header only after dragging past 72dp.
    val headerScrollConnection = remember(
        onScrollDirectionChange,
        interactive,
        scrollUpRevealThresholdPx,
        scrollDownHideThresholdPx
    ) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!interactive || onScrollDirectionChange == null || source != NestedScrollSource.UserInput) {
                    return Offset.Zero
                }
                val dy = available.y
                if (dy < 0f) {
                    upwardPullAccumPx = 0f
                    downwardPullAccumPx += -dy
                    if (downwardPullAccumPx >= scrollDownHideThresholdPx) {
                        downwardPullAccumPx = 0f
                        onScrollDirectionChange(false)
                    }
                } else if (dy > 0f) {
                    downwardPullAccumPx = 0f
                    upwardPullAccumPx += dy
                    if (upwardPullAccumPx >= scrollUpRevealThresholdPx) {
                        upwardPullAccumPx = 0f
                        onScrollDirectionChange(true)
                    }
                }
                return Offset.Zero
            }
        }
    }

    // Auto-snap back if user stops interacting in AOD non-browsing scenarios, or keep manual hold in-app until pill tap
    val showReturnPill by remember(document.isSynced, interactive, showBackToCurrentPill) {
        derivedStateOf {
            interactive && showBackToCurrentPill && document.isSynced && isUserBrowsing && activeLineIndex >= 0
        }
    }

    // Auto-resume focus on the active lyric 1.3s after user stops scrolling (works in both In-App & AOD)
    LaunchedEffect(isUserBrowsing, lastUserDragInteractionMs, document.mediaId) {
        if (!isUserBrowsing) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }
            .collectLatest { scrolling ->
                if (!scrolling) {
                    delay(1300L)
                    if (!listState.isScrollInProgress) {
                        isUserBrowsing = false
                        lastSnapRequestToken++
                    }
                }
            }
    }

    val forceLineOnly = !respectThemeHighlightDirectly && mode == LyricsDisplayMode.SYNCED
    val highlightOverride = if (respectThemeHighlightDirectly) {
        null
    } else {
        when (mode) {
            LyricsDisplayMode.WORD_BY_WORD -> LyricsWordHighlightStyle.CLEAN_WORD_FILL
            LyricsDisplayMode.KARAOKE,
            LyricsDisplayMode.KINETIC -> {
                if (config.wordHighlightStyle == LyricsWordHighlightStyle.CLEAN_WORD_FILL) {
                    LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP
                } else {
                    null
                }
            }
            else -> null
        }
    }

    val isBilingualMode = mode == LyricsDisplayMode.BILINGUAL
    val isVinylMode = mode == LyricsDisplayMode.VINYL_STAGE
    val isKineticMode = mode == LyricsDisplayMode.KINETIC

    // Lightweight 60 FPS rhythmic breath pulse for Kinetic display mode
    var kineticPhase by remember(mode) { mutableFloatStateOf(0f) }
    var kineticKick by remember(mode) { mutableFloatStateOf(0f) }
    LaunchedEffect(activeLineIndex, isKineticMode) {
        if (isKineticMode && activeLineIndex >= 0) {
            kineticKick = 1f
        }
    }
    LaunchedEffect(isKineticMode, isPlaying) {
        if (!isKineticMode) {
            kineticPhase = 0f
            kineticKick = 0f
            return@LaunchedEffect
        }
        if (!isPlaying) {
            kineticKick = 0f
            return@LaunchedEffect
        }
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                kineticPhase = (kineticPhase + dt * 2.35f) % (2f * PI.toFloat())
                kineticKick = (kineticKick - dt * 2.6f).coerceAtLeast(0f)
            }
        }
    }
    val kineticBreath = if (isKineticMode && isPlaying) {
        val baseWave = ((sin(kineticPhase) + 1f) * 0.5f)
        (baseWave * 0.65f + kineticKick * 0.45f).coerceIn(0f, 1.05f)
    } else 0f
    val kineticPivotX = when (config.alignment) {
        LyricsAlignment.LEFT -> 0f
        LyricsAlignment.CENTER -> 0.5f
        LyricsAlignment.RIGHT -> 1f
    }

    val effectiveLineGap = if (isBilingualMode && config.extraMultiLineBreathing) {
        lineGap + 8.dp
    } else if (isBilingualMode) {
        lineGap + 4.dp
    } else {
        lineGap
    }
    val effectiveEdgeFade = if (isVinylMode) minOf(edgeFadeHeight, 32.dp) else edgeFadeHeight

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = bottomClearance)
    ) {
        if (isVinylMode) {
            VinylTurntableHeader(
                artworkUri = artworkUri,
                fallbackArtworkUri = fallbackArtworkUri,
                accentColor = accentColor,
                isPlaying = isPlaying,
                onDoubleTap = onEmptyDoubleTap,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 2.dp)
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val viewportHeight = maxHeight
            val clampedAnchor = scrollAnchor.coerceIn(0.20f, 0.72f)
            val topPad = (viewportHeight * (clampedAnchor + 0.06f)).coerceAtLeast(14.dp)
            val bottomPad = (viewportHeight * (1f - clampedAnchor + 0.08f)).coerceAtLeast(14.dp)
            val contentWidthPx = (constraints.maxWidth - with(density) { (horizontalPadding * 2).roundToPx() }).coerceAtLeast(1)

            // Smooth pixel-accurate centering on the active line whenever line OR layout geometry changes
            LaunchedEffect(
                activeLineIndex,
                isUserBrowsing,
                document.mediaId,
                lastSnapRequestToken,
                scrollAnchor,
                mode,
                effectiveActiveSp,
                effectiveInactiveSp,
                config.interLineSpacingDp,
                config.lineHeightFactor,
                config.extraMultiLineBreathing,
                contentWidthPx,
                showRomanization,
            ) {
                if (isUserBrowsing || !document.isSynced || document.lines.isEmpty()) return@LaunchedEffect
                val targetIdx = activeLineIndex.coerceIn(0, document.lines.lastIndex)

                // Wait until layout has non-zero viewport height
                if (listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset == 0) {
                    snapshotFlow { listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset }
                        .first { it > 0 }
                }

                var targetItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                val wasOffScreen = targetItem == null
                if (targetItem == null) {
                    listState.scrollToItem(targetIdx)
                    targetItem = snapshotFlow {
                        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                    }.filterNotNull().first()
                }

                val info = listState.layoutInfo
                val viewH = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
                val desiredOffset = info.viewportStartOffset + viewH * scrollAnchor.coerceIn(0.20f, 0.72f) - targetItem.size * 0.5f
                val delta = targetItem.offset - desiredOffset

                if (abs(delta) > 1.5f) {
                    val stiffness = if (wasOffScreen) {
                        Spring.StiffnessMediumLow
                    } else {
                        // Map user's transition speed (ms) smoothly to critical spring stiffness (lower ms -> snappier)
                        (85_000f / config.lineTransitionMs.coerceIn(140, 800).toFloat()).coerceIn(120f, 520f)
                    }
                    listState.animateScrollBy(
                        value = delta,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = stiffness
                        )
                    )
                }
            }

            val edgeFadePx = with(density) { effectiveEdgeFade.toPx() }

            LazyColumn(
                state = listState,
                userScrollEnabled = interactive,
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = topPad,
                    bottom = bottomPad
                ),
                verticalArrangement = Arrangement.spacedBy(effectiveLineGap),
                horizontalAlignment = hAlign,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(headerScrollConnection)
                    .then(
                        if (edgeFadePx > 0f) {
                            // True alpha-feathered DstIn mask dissolves lyrics cleanly into ANY
                            // background (blurred album art, OLED black, or surface) with zero hard edge cuts.
                            Modifier
                                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                .drawWithContent {
                                    drawContent()
                                    if (size.height > 0f) {
                                        val frac = (edgeFadePx / size.height).coerceIn(0.06f, 0.34f)
                                        drawRect(
                                            brush = Brush.verticalGradient(
                                                0.00f to Color.Transparent,
                                                (frac * 0.32f) to Color.Black.copy(alpha = 0.14f),
                                                (frac * 0.68f) to Color.Black.copy(alpha = 0.62f),
                                                frac to Color.Black,
                                                (1f - frac) to Color.Black,
                                                (1f - frac * 0.68f) to Color.Black.copy(alpha = 0.62f),
                                                (1f - frac * 0.32f) to Color.Black.copy(alpha = 0.14f),
                                                1.00f to Color.Transparent,
                                            ),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                        } else Modifier
                    )
                    .then(
                        if (onEmptyDoubleTap != null) {
                            Modifier.pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { onEmptyDoubleTap() })
                            }
                        } else Modifier
                    )
            ) {
                itemsIndexed(
                    items = document.lines,
                    key = { idx, line -> "${document.mediaId}_${idx}_${line.startMs ?: -1L}" },
                    contentType = { _, _ -> "lyric_line" }
                ) { idx, line ->
                    val isActive = document.isSynced && idx == activeLineIndex
                    val distanceFromActive = if (document.isSynced && activeLineIndex >= 0) {
                        abs(idx - activeLineIndex)
                    } else {
                        0
                    }
                    val lineAlpha = when {
                        !document.isSynced -> 0.92f
                        isActive -> 1.0f
                        activeLineIndex < 0 -> (inactiveContrast.neighborAlpha * 1.15f).coerceIn(0.32f, 0.72f)
                        isUserBrowsing -> 0.72f
                        distanceFromActive == 1 -> inactiveContrast.neighborAlpha
                        distanceFromActive == 2 -> (inactiveContrast.neighborAlpha * 0.65f).coerceAtLeast(inactiveContrast.farAlpha)
                        distanceFromActive == 3 -> inactiveContrast.farAlpha
                        else -> (inactiveContrast.farAlpha * 0.65f).coerceAtLeast(0.08f)
                    }
                    val targetBlurDp = when {
                        !useEdgeBlur || isActive || isUserBrowsing || !document.isSynced || activeLineIndex < 0 -> 0.dp
                        distanceFromActive <= 1 -> 0.dp
                        distanceFromActive == 2 -> 1.2.dp
                        distanceFromActive == 3 -> 2.6.dp
                        else -> 4.2.dp
                    }
                    val animatedBlurDp by animateDpAsState(
                        targetValue = targetBlurDp,
                        animationSpec = tween(durationMillis = 280),
                        label = "lyricEdgeBlur",
                    )
                    val useApi31Blur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && animatedBlurDp > 0.dp
                    val legacySoftFocusShadow = if (!useApi31Blur && animatedBlurDp > 0.dp) {
                        val shadowRadiusPx = with(density) { (animatedBlurDp * 2.8f).toPx() }
                        Shadow(
                            color = inactiveBaseColor.copy(alpha = (lineAlpha * 0.75f).coerceIn(0.08f, 0.5f)),
                            offset = Offset.Zero,
                            blurRadius = shadowRadiusPx,
                        )
                    } else null

                    val bilingualSecondary = remember(isBilingualMode, line.text, line.romanization, line.translation) {
                        if (!isBilingualMode) null
                        else {
                            line.romanization?.takeIf { it.isNotBlank() }
                                ?: line.translation?.takeIf { it.isNotBlank() }
                                ?: if (Romanizer.canRomanize(line.text)) {
                                    Romanizer.romanize(line.text).takeIf { it.isNotBlank() && it != line.text }
                                } else null
                        }
                    }

                    val hasSubLine = (isBilingualMode && !bilingualSecondary.isNullOrBlank()) ||
                        (showRomanization && !line.romanization.isNullOrBlank()) ||
                        !line.translation.isNullOrBlank()
                    val extraBlockPad = if (config.extraMultiLineBreathing && (hasSubLine || line.text.length >= 34)) {
                        5.dp
                    } else {
                        2.dp
                    }

                    Column(
                        horizontalAlignment = hAlign,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (useApi31Blur) {
                                    Modifier.blur(
                                        radius = animatedBlurDp,
                                        edgeTreatment = BlurredEdgeTreatment.Unbounded,
                                    )
                                } else Modifier
                            )
                            .then(
                                if (interactive && onLineClick != null && line.startMs != null) {
                                    Modifier.clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        isUserBrowsing = false
                                        onLineClick(line)
                                        lastSnapRequestToken++
                                    }
                                } else Modifier
                            )
                            .padding(vertical = extraBlockPad)
                    ) {
                        if (isActive) {
                            WordSyncedActiveLine(
                                line = line,
                                lineIndex = idx,
                                doc = document,
                                fallbackText = line.text,
                                positionMs = positionMs,
                                isPlaying = isPlaying,
                                config = config,
                                activeColors = activeColors,
                                unlitGrey = unlitActiveLineGrey,
                                fontFamily = activeFontFamily,
                                fontSizeSp = effectiveActiveSp,
                                highlightStyleOverride = highlightOverride,
                                forceLineOnly = forceLineOnly,
                                applyLineEntrance = true,
                                entranceKey = idx,
                                maxLines = 6,
                                availableWidthPx = contentWidthPx,
                                sharedTextMeasurer = sharedTextMeasurer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (isKineticMode) {
                                            Modifier.graphicsLayer {
                                                val s = 1f + kineticBreath * 0.036f
                                                scaleX = s
                                                scaleY = s
                                                translationY = -kineticBreath * 2.2.dp.toPx()
                                                transformOrigin = TransformOrigin(kineticPivotX, 0.5f)
                                            }
                                        } else Modifier
                                    )
                            )
                        } else {
                            val effectiveInactiveAlpha = if (legacySoftFocusShadow != null) {
                                (inactiveBaseColor.alpha * lineAlpha * 0.82f).coerceIn(0.12f, 1f)
                            } else {
                                (inactiveBaseColor.alpha * lineAlpha).coerceIn(0.16f, 1f)
                            }
                            Text(
                                text = line.text,
                                color = inactiveBaseColor.copy(alpha = effectiveInactiveAlpha),
                                fontFamily = inactiveFontFamily,
                                fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                                fontSize = effectiveInactiveSp.sp,
                                lineHeight = (effectiveInactiveSp * config.lineHeightFactor).sp,
                                letterSpacing = config.letterSpacingSp.sp,
                                textAlign = textAlign,
                                style = if (legacySoftFocusShadow != null) {
                                    LocalTextStyle.current.copy(shadow = legacySoftFocusShadow)
                                } else {
                                    LocalTextStyle.current
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (isBilingualMode && !bilingualSecondary.isNullOrBlank()) {
                            Spacer(Modifier.height(subLineGap))
                            Text(
                                text = bilingualSecondary,
                                color = if (isActive) {
                                    accentColor.copy(alpha = 0.94f)
                                } else {
                                    inactiveBaseColor.copy(alpha = (lineAlpha * 0.80f).coerceIn(0.14f, 0.85f))
                                },
                                fontFamily = inactiveFontFamily,
                                fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                                fontSize = (effectiveInactiveSp * 0.88f).coerceAtLeast(12f).sp,
                                lineHeight = (effectiveInactiveSp * 0.88f * 1.28f).coerceAtLeast(15f).sp,
                                textAlign = textAlign,
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            if (showRomanization && !line.romanization.isNullOrBlank()) {
                                Spacer(Modifier.height(subLineGap))
                                Text(
                                    text = line.romanization,
                                    color = if (isActive) accentColor.copy(alpha = 0.88f) else inactiveBaseColor.copy(alpha = (lineAlpha * 0.78f).coerceAtLeast(0.14f)),
                                    fontFamily = inactiveFontFamily,
                                    fontSize = (effectiveInactiveSp * 0.76f).coerceAtLeast(10.5f).sp,
                                    textAlign = textAlign,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (!line.translation.isNullOrBlank() && line.translation != line.romanization) {
                                Spacer(Modifier.height(subLineGap))
                                Text(
                                    text = line.translation,
                                    color = inactiveBaseColor.copy(alpha = if (isActive) 0.82f else (lineAlpha * 0.68f).coerceAtLeast(0.12f)),
                                    fontFamily = inactiveFontFamily,
                                    fontSize = (effectiveInactiveSp * 0.74f).coerceAtLeast(10f).sp,
                                    textAlign = textAlign,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = isActive && isInstrumentalNow,
                            enter = fadeIn(tween(450)),
                            exit = fadeOut(tween(300))
                        ) {
                            Column(horizontalAlignment = hAlign) {
                                Spacer(Modifier.height(6.dp))
                                InstrumentalBreakDots(accentColor = accentColor, isPlaying = isPlaying, hAlign = hAlign)
                            }
                        }
                    }
                }
            }

            // LyricGlow-style floating "Back to current line" pill while user is scrolling manually
            androidx.compose.animation.AnimatedVisibility(
                visible = showReturnPill,
                enter = fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) +
                    slideInVertically(
                        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
                    ) { it / 2 },
                exit = fadeOut(spring(stiffness = Spring.StiffnessMedium)) +
                    slideOutVertically(spring(stiffness = Spring.StiffnessMedium)) { it / 2 },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                    shadowElevation = 6.dp,
                    modifier = Modifier.clickable {
                        HapticUtil.performTabSelect(context, view)
                        isUserBrowsing = false
                        lastSnapRequestToken++
                        scope.launch {
                            if (document.lines.isEmpty()) return@launch
                            val target = activeLineIndex.coerceIn(0, document.lines.lastIndex)
                            if (listState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                                listState.animateScrollToItem(target)
                            }
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_lyrics),
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Back to current line",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact spinning vinyl record header for [LyricsDisplayMode.VINYL_STAGE].
 * Uses pure GPU rotation + vector micro-grooves + circular album art center label.
 */
@Composable
private fun VinylTurntableHeader(
    artworkUri: String?,
    fallbackArtworkUri: String?,
    accentColor: Color,
    isPlaying: Boolean,
    onDoubleTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var rotationDeg by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                rotationDeg = (rotationDeg + dt * 22f) % 360f
            }
        }
    }

    Box(
        modifier = modifier
            .height(142.dp)
            .then(
                if (onDoubleTap != null) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { onDoubleTap() })
                    }
                } else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        // Ambient radial accent halo behind the record
        Canvas(modifier = Modifier.size(146.dp)) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = if (isPlaying) 0.28f else 0.14f),
                        accentColor.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = size.minDimension * 0.5f,
                ),
                radius = size.minDimension * 0.5f,
                center = center,
            )
        }

        // Rotating vinyl disc + micro-grooves + circular artwork label + center spindle
        Box(
            modifier = Modifier
                .size(120.dp)
                .graphicsLayer { rotationZ = rotationDeg },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension * 0.5f
                // Vinyl base body
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF1F1D24), Color(0xFF100F14), Color(0xFF19171F)),
                        center = center,
                        radius = r,
                    ),
                    radius = r,
                    center = center,
                )
                // Diagonal specular record sheen
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.08f),
                            Color.Transparent,
                            accentColor.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height),
                    ),
                    radius = r * 0.96f,
                    center = center,
                )
                // Subtle concentric record grooves
                val grooveRatios = floatArrayOf(0.92f, 0.85f, 0.78f, 0.71f, 0.64f)
                for (ratio in grooveRatios) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.09f),
                        radius = r * ratio,
                        center = center,
                        style = Stroke(width = 0.85.dp.toPx()),
                    )
                }
                // Crisp outer rim ring
                drawCircle(
                    color = accentColor.copy(alpha = 0.32f),
                    radius = r - 0.8.dp.toPx(),
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            // Center album art label
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                PicassoImage(
                    url = artworkUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    placeholderRes = R.drawable.ic_music_downloaded,
                    placeholderIconSize = 26.dp,
                    fallbackUri = fallbackArtworkUri,
                    fullQuality = false,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Center spindle ring & hole
            Canvas(modifier = Modifier.size(16.dp)) {
                val r = size.minDimension * 0.5f
                drawCircle(
                    color = Color(0xFF121117),
                    radius = r * 0.62f,
                    center = center,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.42f),
                    radius = r * 0.62f,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun InstrumentalBreakDots(
    accentColor: Color,
    isPlaying: Boolean,
    hAlign: Alignment.Horizontal,
) {
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                // Calm ~2.1s breathing cycle instead of frantic fast bouncing
                phase = (phase + dt * 0.48f) % 100f
            }
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = when (hAlign) {
            Alignment.Start -> Alignment.CenterStart
            Alignment.End -> Alignment.CenterEnd
            else -> Alignment.Center
        }
    ) {
        Canvas(modifier = Modifier.size(width = 52.dp, height = 16.dp)) {
            val spacing = 14.dp.toPx()
            val startX = (size.width - spacing * 2f) * 0.5f
            val baseY = size.height * 0.62f
            val r = 3.2.dp.toPx()
            for (i in 0..2) {
                val p = ((phase + i * 0.22f) % 1.0f)
                val wave = ((1f - cos(p * 2f * PI.toFloat())) * 0.5f).coerceIn(0f, 1f)
                val dotCenter = Offset(startX + i * spacing, baseY - wave * 2.2.dp.toPx())
                drawCircle(
                    color = accentColor.copy(alpha = 0.14f * wave),
                    radius = r * (1.45f + 0.35f * wave),
                    center = dotCenter,
                )
                drawCircle(
                    color = accentColor.copy(alpha = 0.28f + 0.68f * wave),
                    radius = r * (0.88f + 0.28f * wave),
                    center = dotCenter,
                )
            }
        }
    }
}

/**
 * Centered gradient Track Title + dimmed Artist stage displayed during a song's musical intro
 * before cue 0 starts (`newlyrcis.md` Section 2.5).
 */
@Composable
private fun PreCueIntroTitleBlock(
    title: String,
    artist: String,
    activeColors: List<Color>,
    inactiveColor: Color,
    activeFontFamily: FontFamily,
    inactiveFontFamily: FontFamily,
    activeSp: Float,
    inactiveSp: Float,
    textAlign: TextAlign,
    hAlign: Alignment.Horizontal,
    angleDeg: Float,
) {
    val enriched = remember(activeColors) {
        com.deniscerri.ytdl.lyrics.theme.LyricsGradientEngine.buildEnrichedOklchStops(
            activeColors,
            oledLift = true,
            subdivisionsPerSegment = 3,
        )
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1).toFloat()
        val titleBrush = remember(enriched, widthPx, angleDeg, activeSp) {
            angledLinearBrush(enriched, widthPx, activeSp * 2.4f, angleDeg)
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = hAlign,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = androidx.compose.ui.text.TextStyle(
                    fontFamily = activeFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = (activeSp * 1.05f).coerceIn(20f, 44f).sp,
                    lineHeight = (activeSp * 1.28f).coerceIn(24f, 54f).sp,
                    brush = titleBrush,
                ),
                textAlign = textAlign,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (artist.isNotBlank()) {
                Text(
                    text = artist,
                    color = inactiveColor.copy(alpha = inactiveColor.alpha.coerceAtLeast(0.45f)),
                    fontFamily = inactiveFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = (inactiveSp * 0.92f).coerceIn(13f, 24f).sp,
                    textAlign = textAlign,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
