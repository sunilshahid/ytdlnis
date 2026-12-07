package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import com.deniscerri.ytdl.ui.play.lyrics.LyricsDisplayMode
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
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
    edgeFadeHeight: Dp = 28.dp,
    edgeFadeColor: Color = MaterialTheme.colorScheme.surface,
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
    val inactiveBaseColor = remember(config.inactiveColorArgb, config.useAlbumArtColors, artColors) {
        if (config.useAlbumArtColors && !artColors.isNullOrEmpty() &&
            config.inactiveColorArgb == 0xFF8E8E93.toInt()
        ) {
            val hsl = FloatArray(3)
            androidx.core.graphics.ColorUtils.colorToHSL(artColors.first(), hsl)
            hsl[1] = minOf(hsl[1] * 0.35f, 0.28f)
            hsl[2] = hsl[2].coerceIn(0.68f, 0.82f)
            Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
        } else {
            val raw = Color(config.inactiveColorArgb)
            if (raw.alpha < 0.3f) NEUTRAL_UNLIT_GREY else raw
        }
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

    val lineGap = (12.dp * (config.lineHeightFactor / 1.30f)).coerceIn(4.dp, 26.dp)
    val effectiveActiveSp = (config.activeSizeSp * fontScale).coerceIn(16f, 52f)
    val effectiveInactiveSp = (config.inactiveSizeSp * fontScale).coerceIn(11f, 36f)

    // Mode: Focus (`SIMPLE`) renders a centered stage around the active line cleanly
    if (mode == LyricsDisplayMode.SIMPLE) {
        val clampedIdx = if (document.isSynced && activeLineIndex >= 0) {
            activeLineIndex.coerceIn(0, document.lines.lastIndex)
        } else {
            0
        }
        val activeLine = document.lines.getOrNull(clampedIdx)
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (onEmptyDoubleTap != null) {
                        Modifier.pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { onEmptyDoubleTap() })
                        }
                    } else Modifier
                )
                .padding(horizontal = horizontalPadding),
            contentAlignment = Alignment.Center
        ) {
            val simpleWidthPx = constraints.maxWidth.coerceAtLeast(1)
            if (activeLine != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = hAlign,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        unlitGrey = inactiveBaseColor.copy(alpha = 0.72f),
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
                    } else if (!activeLine.translation.isNullOrBlank()) {
                        Text(
                            text = activeLine.translation,
                            color = inactiveBaseColor.copy(alpha = 0.78f),
                            fontFamily = inactiveFontFamily,
                            fontSize = (effectiveInactiveSp * 0.78f).coerceAtLeast(11f).sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (isInstrumentalNow) {
                        InstrumentalBreakDots(accentColor = accentColor, isPlaying = isPlaying, hAlign = hAlign)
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

    // Detect real finger drags only (programmatic scroll animations never emit DragInteraction)
    LaunchedEffect(listState, interactive) {
        if (!interactive) return@LaunchedEffect
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                isUserBrowsing = true
                lastUserDragInteractionMs = System.currentTimeMillis()
            } else if (interaction is DragInteraction.Stop || interaction is DragInteraction.Cancel) {
                lastUserDragInteractionMs = System.currentTimeMillis()
            }
        }
    }

    // Track scroll direction only during active user drags for optional header collapse
    if (onScrollDirectionChange != null && interactive) {
        var prevOffsetScore by remember { mutableIntStateOf(0) }
        LaunchedEffect(listState) {
            snapshotFlow {
                Triple(
                    listState.isScrollInProgress && isUserBrowsing,
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset
                )
            }.collect { (userScrolling, firstIdx, offsetPx) ->
                val score = firstIdx * 1000 + offsetPx
                if (userScrolling) {
                    val delta = score - prevOffsetScore
                    if (delta > 36) {
                        onScrollDirectionChange(false)
                        prevOffsetScore = score
                    } else if (delta < -36) {
                        onScrollDirectionChange(true)
                        prevOffsetScore = score
                    }
                } else {
                    prevOffsetScore = score
                }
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
            LyricsDisplayMode.KARAOKE -> {
                if (config.wordHighlightStyle == LyricsWordHighlightStyle.CLEAN_WORD_FILL) {
                    LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP
                } else {
                    null
                }
            }
            else -> null
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        val padHalf = (viewportHeight * 0.44f).coerceAtLeast(14.dp)
        val contentWidthPx = (constraints.maxWidth - with(density) { (horizontalPadding * 2).roundToPx() }).coerceAtLeast(1)

        // Smooth pixel-accurate centering on the active line whenever activeLineIndex advances
        LaunchedEffect(activeLineIndex, isUserBrowsing, document.mediaId, lastSnapRequestToken, scrollAnchor) {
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

        val topFadeBrush = remember(edgeFadeColor) {
            Brush.verticalGradient(listOf(edgeFadeColor, edgeFadeColor.copy(alpha = 0f)))
        }
        val bottomFadeBrush = remember(edgeFadeColor) {
            Brush.verticalGradient(listOf(edgeFadeColor.copy(alpha = 0f), edgeFadeColor))
        }

        LazyColumn(
            state = listState,
            userScrollEnabled = interactive,
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = padHalf,
                bottom = padHalf
            ),
            verticalArrangement = Arrangement.spacedBy(lineGap),
            horizontalAlignment = hAlign,
            modifier = Modifier
                .fillMaxSize()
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
                val lineAlpha = when {
                    !document.isSynced -> 0.92f
                    isActive -> 1.0f
                    activeLineIndex < 0 -> 0.65f
                    abs(idx - activeLineIndex) == 1 -> 0.68f
                    abs(idx - activeLineIndex) == 2 -> 0.52f
                    else -> 0.32f
                }

                Column(
                    horizontalAlignment = hAlign,
                    modifier = Modifier
                        .fillMaxWidth()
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
                        .padding(vertical = 2.dp)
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
                            unlitGrey = inactiveBaseColor.copy(alpha = 0.72f),
                            fontFamily = activeFontFamily,
                            fontSizeSp = effectiveActiveSp,
                            highlightStyleOverride = highlightOverride,
                            forceLineOnly = forceLineOnly,
                            applyLineEntrance = true,
                            entranceKey = idx,
                            maxLines = 6,
                            availableWidthPx = contentWidthPx,
                            sharedTextMeasurer = sharedTextMeasurer,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Text(
                            text = line.text,
                            color = inactiveBaseColor.copy(alpha = (inactiveBaseColor.alpha * lineAlpha).coerceIn(0.18f, 1f)),
                            fontFamily = inactiveFontFamily,
                            fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                            fontSize = effectiveInactiveSp.sp,
                            lineHeight = (effectiveInactiveSp * config.lineHeightFactor).sp,
                            letterSpacing = config.letterSpacingSp.sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (showRomanization && !line.romanization.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = line.romanization,
                            color = if (isActive) accentColor.copy(alpha = 0.85f) else inactiveBaseColor.copy(alpha = lineAlpha * 0.72f),
                            fontFamily = inactiveFontFamily,
                            fontSize = (effectiveInactiveSp * 0.74f).coerceAtLeast(10f).sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (!line.translation.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = line.translation,
                            color = inactiveBaseColor.copy(alpha = if (isActive) 0.78f else lineAlpha * 0.65f),
                            fontFamily = inactiveFontFamily,
                            fontSize = (effectiveInactiveSp * 0.74f).coerceAtLeast(10f).sp,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (isActive && isInstrumentalNow) {
                        Spacer(Modifier.height(6.dp))
                        InstrumentalBreakDots(accentColor = accentColor, isPlaying = isPlaying, hAlign = hAlign)
                    }
                }
            }
        }

        if (edgeFadeHeight > 0.dp && edgeFadeColor.alpha > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(edgeFadeHeight)
                    .background(topFadeBrush)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(edgeFadeHeight)
                    .background(bottomFadeBrush)
            )
        }

        // LyricGlow-style floating "Back to current line" pill while user is scrolling manually
        AnimatedVisibility(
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
                phase = (phase + dt * 2.6f) % 100f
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
        Canvas(modifier = Modifier.size(width = 48.dp, height = 14.dp)) {
            val spacing = 14.dp.toPx()
            val startX = (size.width - spacing * 2f) * 0.5f
            val baseY = size.height * 0.65f
            val r = 3.2.dp.toPx()
            for (i in 0..2) {
                val p = ((phase + i * 0.35f) % 1.0f)
                val bounce = sin(p * PI.toFloat()).coerceIn(0f, 1f)
                drawCircle(
                    color = accentColor.copy(alpha = 0.38f + 0.62f * bounce),
                    radius = r * (1f + 0.25f * bounce),
                    center = Offset(startX + i * spacing, baseY - bounce * 4.dp.toPx())
                )
            }
        }
    }
}
