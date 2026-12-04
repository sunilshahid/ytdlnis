package com.deniscerri.ytdl.ui.compose.play.lyrics

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.LyricsWord
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsLineAnimation
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import java.text.BreakIterator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

val NEUTRAL_UNLIT_GREY = Color(0xFF8E8E93)

/**
 * Provides a monotonic, jitter-free 60 FPS playback position clock anchored to [SystemClock.elapsedRealtime].
 * Keyed strictly on track/play-state/speed (never [positionMs]) so 500 ms player polls never restart
 * the frame coroutine or cause backwards snap jitter.
 */
@Composable
fun rememberSmoothPlaybackPositionMs(
    mediaId: String?,
    positionMs: Long,
    isPlaying: Boolean,
    playbackSpeed: Float,
): State<Long> {
    val latestPosition by rememberUpdatedState(positionMs)
    val smoothPosMs = remember(mediaId) { mutableLongStateOf(positionMs) }

    LaunchedEffect(mediaId, isPlaying, playbackSpeed) {
        val speed = playbackSpeed.coerceAtLeast(0.1f)
        var anchorMs = latestPosition
        var anchorElapsedMs = SystemClock.elapsedRealtime()
        smoothPosMs.longValue = anchorMs
        if (!isPlaying) return@LaunchedEffect

        while (true) {
            withFrameNanos {
                val nowElapsedMs = SystemClock.elapsedRealtime()
                val est = anchorMs + ((nowElapsedMs - anchorElapsedMs) * speed).toLong()
                val reported = latestPosition
                val drift = reported - est
                if (abs(drift) > 120L) {
                    anchorMs = reported
                    anchorElapsedMs = nowElapsedMs
                    smoothPosMs.longValue = reported
                } else {
                    // Gently pull minor clock skew toward player position without visible steps
                    if (abs(drift) > 16L) {
                        anchorMs += (drift * 0.08f).toLong()
                    }
                    smoothPosMs.longValue = anchorMs + ((nowElapsedMs - anchorElapsedMs) * speed).toLong()
                }
            }
        }
    }
    return smoothPosMs
}

/**
 * Resolves (previousLine, currentLine, nextLine) for compact card overlays cleanly,
 * skipping empty/duplicate adjacent entries.
 */
fun resolveAdjacentDisplayLines(
    doc: LyricsDocument?,
    activeIndex: Int,
    fallbackTitle: String?,
): Triple<String, String, String> {
    if (doc == null || doc.lines.isEmpty()) {
        return Triple("", fallbackTitle.orEmpty(), "")
    }
    if (activeIndex < 0) {
        val first = doc.lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
        return Triple("", first, doc.lines.drop(1).firstOrNull { it.text.isNotBlank() && it.text != first }?.text.orEmpty())
    }
    val curr = doc.lines.getOrNull(activeIndex)?.text?.trim().orEmpty()
    var prev = ""
    for (i in (activeIndex - 1) downTo max(0, activeIndex - 3)) {
        val candidate = doc.lines[i].text.trim()
        if (candidate.isNotBlank() && candidate != curr) {
            prev = candidate
            break
        }
    }
    var next = ""
    for (i in (activeIndex + 1)..minOf(doc.lines.lastIndex, activeIndex + 3)) {
        val candidate = doc.lines[i].text.trim()
        if (candidate.isNotBlank() && candidate != curr && candidate != prev) {
            next = candidate
            break
        }
    }
    return Triple(prev, curr, next)
}

/** Visual span for one character/grapheme cluster inside a [WordBox]. */
private class CharBox(
    val charIndexInWord: Int,
    val charCountInWord: Int,
    val left: Float,
    val right: Float,
    var clipLeft: Float,
    var clipRight: Float,
    val isRtl: Boolean,
    val charLayout: TextLayoutResult? = null,
) {
    val centerX: Float get() = (left + right) * 0.5f
}

/** Visual span for one word or wrapped word-fragment inside a laid-out line. */
private class WordBox(
    val wordIndex: Int,
    val visualLine: Int,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val isRtl: Boolean,
    var clipLeft: Float = left,
    var clipRight: Float = right,
    var clipTop: Float = top,
    var clipBottom: Float = bottom,
    val chars: List<CharBox> = emptyList(),
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
}

/**
 * Shared animated Compose lyric line used across In-App Lyrics, Live Preview, OLED AOD, and
 * Floating Lyrics Overlay. Reads playback time only in the draw phase for zero-recomposition 60 FPS motion.
 */
@Composable
fun WordSyncedActiveLine(
    line: LyricsLine?,
    lineIndex: Int,
    doc: LyricsDocument?,
    fallbackText: String,
    positionMs: () -> Long,
    syntheticLineProgress: (() -> Float)? = null,
    isPlaying: Boolean,
    config: LyricsThemeConfig,
    activeColors: List<Color>,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    modifier: Modifier = Modifier,
    unlitGrey: Color = resolveReadableUnlitGrey(config),
    highlightStyleOverride: LyricsWordHighlightStyle? = null,
    forceLineOnly: Boolean = false,
    applyLineEntrance: Boolean = false,
    entranceKey: Any? = lineIndex,
    maxLines: Int = 6,
    maxWordsForPreview: Int = 64,
    availableWidthPx: Int? = null,
    sharedTextMeasurer: TextMeasurer? = null,
) {
    val localDensity = LocalDensity.current
    val textMeasurer = sharedTextMeasurer ?: rememberTextMeasurer(cacheSize = 8)

    val safeColors = remember(activeColors) {
        when {
            activeColors.isEmpty() -> listOf(Color(0xFFFF7A6B), Color(0xFFFFB86C))
            activeColors.size == 1 -> listOf(activeColors[0], activeColors[0])
            else -> activeColors
        }
    }
    val rawText = line?.text?.takeIf { it.isNotBlank() } ?: fallbackText
    val resolvedWords = remember(line, doc, lineIndex, rawText) {
        when {
            line != null && line.hasWordTimings -> line.words
            doc != null && doc.isSynced && lineIndex >= 0 -> doc.approximateWordsForLine(lineIndex)
            else -> emptyList()
        }
    }
    val wordsSlice = remember(resolvedWords, rawText, maxWordsForPreview) {
        val list = if (resolvedWords.isNotEmpty()) {
            resolvedWords
        } else {
            val parts = rawText.split(Regex("\\s+")).filter { it.isNotEmpty() }
            parts.mapIndexed { idx, part ->
                LyricsWord(part, null, null, hasTrailingSpace = idx < parts.lastIndex)
            }
        }
        if (list.size > maxWordsForPreview) list.subList(0, maxWordsForPreview) else list
    }
    val displayText = remember(wordsSlice, rawText) {
        if (wordsSlice.isEmpty()) rawText
        else buildString {
            wordsSlice.forEachIndexed { idx, word ->
                append(word.text)
                if (idx < wordsSlice.lastIndex && word.hasTrailingSpace) append(' ')
            }
        }
    }

    val textAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> TextAlign.Start
        LyricsAlignment.CENTER -> TextAlign.Center
        LyricsAlignment.RIGHT -> TextAlign.End
    }

    val effectiveHighlightStyle = highlightStyleOverride ?: config.wordHighlightStyle
    val angleDeg = config.resolvedAngleDeg()

    // Smooth physics-spring entrance animation when line focus switches (shared by In-App, AOD, Overlay, Preview)
    val enterAnim = remember { Animatable(if (applyLineEntrance && config.lineAnimation != LyricsLineAnimation.NONE) 0f else 1f) }
    LaunchedEffect(entranceKey, applyLineEntrance, config.lineAnimation, config.lineTransitionMs) {
        if (!applyLineEntrance || config.lineAnimation == LyricsLineAnimation.NONE || config.lineTransitionMs <= 0) {
            enterAnim.snapTo(1f)
        } else {
            enterAnim.snapTo(0f)
            val animStiffness = (140_000f / config.lineTransitionMs.coerceIn(80, 1200).toFloat())
                .coerceIn(Spring.StiffnessLow, Spring.StiffnessHigh)
            val damping = when (config.lineAnimation) {
                LyricsLineAnimation.WIPE,
                LyricsLineAnimation.EXPAND_FROM_CENTER -> Spring.DampingRatioNoBouncy
                else -> Spring.DampingRatioLowBouncy
            }
            enterAnim.animateTo(
                1f,
                animationSpec = spring(
                    dampingRatio = damping,
                    stiffness = animStiffness
                )
            )
        }
    }

    val entranceModifier = if (applyLineEntrance && config.lineAnimation != LyricsLineAnimation.NONE) {
        Modifier.applyLineEntrance(config.lineAnimation, config.alignment) { enterAnim.value }
    } else {
        Modifier
    }

    // Whole-line rendering path when forced line-only (Synced tab), WordEffect == NONE, or unsynced lyrics
    val useWordSync = !forceLineOnly &&
        wordsSlice.isNotEmpty() &&
        config.wordEffect != LyricsWordEffect.NONE &&
        ((doc != null && doc.isSynced) || syntheticLineProgress != null)

    if (!useWordSync) {
        val renderWholeLine: @Composable (Int) -> Unit = { widthPx ->
            val brush = remember(safeColors, widthPx, angleDeg, fontSizeSp) {
                angledLinearBrush(safeColors, widthPx.toFloat(), fontSizeSp * 2.4f, angleDeg)
            }
            Text(
                text = displayText,
                style = TextStyle(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight(config.activeFontWeight.coerceIn(100, 900)),
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * config.lineHeightFactor).sp,
                    letterSpacing = config.letterSpacingSp.sp,
                    brush = brush,
                    shadow = if (effectiveHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP) {
                        Shadow(color = safeColors.first().copy(alpha = 0.40f), blurRadius = 14f)
                    } else null
                ),
                textAlign = textAlign,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = if (availableWidthPx != null) modifier.fillMaxWidth().then(entranceModifier) else Modifier.fillMaxWidth()
            )
        }
        if (availableWidthPx != null && availableWidthPx > 0) {
            renderWholeLine(availableWidthPx)
        } else {
            BoxWithConstraints(modifier = modifier.fillMaxWidth().then(entranceModifier)) {
                renderWholeLine(constraints.maxWidth.coerceAtLeast(1))
            }
        }
        return
    }

    val renderWordSynced: @Composable (Int, Modifier) -> Unit = { widthPx, canvasModifier ->
        val baseStyle = remember(
            fontFamily,
            config.activeFontWeight,
            fontSizeSp,
            config.lineHeightFactor,
            config.letterSpacingSp,
            textAlign
        ) {
            TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight(config.activeFontWeight.coerceIn(100, 900)),
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * config.lineHeightFactor).sp,
                letterSpacing = config.letterSpacingSp.sp,
                textAlign = textAlign
            )
        }
        val layout = remember(displayText, baseStyle, widthPx, maxLines) {
            textMeasurer.measure(
                text = AnnotatedString(displayText),
                style = baseStyle,
                overflow = TextOverflow.Ellipsis,
                maxLines = maxLines,
                constraints = Constraints(maxWidth = widthPx)
            )
        }
        val needsCharLayouts = config.wordEffect == LyricsWordEffect.LETTER_BY_LETTER
        val wordBoxes = remember(layout, displayText, wordsSlice, baseStyle, needsCharLayouts) {
            buildWordBoxes(
                layout = layout,
                text = displayText,
                words = wordsSlice,
                charMeasurer = if (needsCharLayouts) textMeasurer else null,
                charStyle = if (needsCharLayouts) baseStyle.copy(textAlign = TextAlign.Start) else null,
            )
        }
        val lineHeightDp = with(localDensity) { layout.size.height.toDp() }
        val lineEndFallback = remember(line, doc, lineIndex) {
            if (doc != null && lineIndex >= 0) doc.estimateLineSingingEndMs(lineIndex) else null
        }

        Spacer(
            modifier = canvasModifier
                .fillMaxWidth()
                .height(lineHeightDp)
                .drawWithCache {
                    val canvasWidth = size.width.coerceAtLeast(1f)
                    val effect = config.wordEffect
                    val glowSweep = effectiveHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP
                    val featherPx = if (glowSweep) 22.dp.toPx() else 3.5.dp.toPx()
                    val glowRadiusPx = 11.dp.toPx()
                    val revealWindowMs = config.perWordRevealMs.coerceIn(50, 800).toFloat()
                    val wordCount = wordsSlice.size.coerceAtLeast(1)
                    val cachedLineBrush = angledLinearBrush(safeColors, canvasWidth, size.height, angleDeg)
                    val rowMeta = buildRowMeta(wordBoxes, safeColors, angleDeg, size.height)
                    val progressBuffer = FloatArray(wordCount)

                    onDrawBehind {
                        val pos = positionMs()
                        val synth = syntheticLineProgress?.invoke()

                        fun progressOf(wordIdx: Int): Float {
                            if (synth != null) {
                                val s = wordIdx.toFloat() / wordCount
                                val e = (wordIdx + 1f) / wordCount
                                return ((synth - s) / (e - s).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                            }
                            val timing = wordsSlice.getOrNull(wordIdx)
                            val start = timing?.startMs
                            if (doc != null && start != null) {
                                val nextWord = wordsSlice.getOrNull(wordIdx + 1)
                                val resolvedEnd = timing.endMs ?: nextWord?.startMs ?: lineEndFallback
                                val rawP = doc.effectiveWordProgress(start, resolvedEnd, pos) ?: 0f
                                if (resolvedEnd != null && resolvedEnd > start &&
                                    (effect == LyricsWordEffect.COLOR_FADE ||
                                        effect == LyricsWordEffect.GLOW ||
                                        effect == LyricsWordEffect.LETTER_BY_LETTER)
                                ) {
                                    // Per-word reveal shapes attack speed inside the word's true span without spilling past wordEnd
                                    val span = (resolvedEnd - start).toFloat().coerceAtLeast(1f)
                                    val attackSpan = minOf(span, revealWindowMs)
                                    val shifted = (pos - doc.offsetMs)
                                    return ((shifted - start).toFloat() / attackSpan).coerceIn(0f, 1f)
                                }
                                return rawP
                            }
                            val lineProgress = doc?.lineProgress(pos) ?: 1f
                            val s = wordIdx.toFloat() / wordCount
                            val e = (wordIdx + 1f) / wordCount
                            return ((lineProgress - s) / (e - s).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                        }

                        if (wordBoxes.isEmpty()) {
                            drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                            return@onDrawBehind
                        }

                        for (i in progressBuffer.indices) progressBuffer[i] = progressOf(i)

                        if (effect == LyricsWordEffect.WIPE || effect == LyricsWordEffect.GLOW) {
                            drawContinuousSweep(
                                layout = layout,
                                rowMeta = rowMeta,
                                wordBoxes = wordBoxes,
                                progress = progressBuffer,
                                colors = safeColors,
                                featherPx = featherPx,
                                glowRadiusPx = glowRadiusPx,
                                glowSweep = glowSweep,
                                amplifiedGlow = effect == LyricsWordEffect.GLOW,
                                unlitGrey = unlitGrey
                            )
                            return@onDrawBehind
                        }

                        drawPerWordEffects(
                            layout = layout,
                            lineBrush = cachedLineBrush,
                            rowMeta = rowMeta,
                            wordBoxes = wordBoxes,
                            progress = progressBuffer,
                            colors = safeColors,
                            canvasWidth = canvasWidth,
                            featherPx = featherPx,
                            glowRadiusPx = glowRadiusPx,
                            glowSweep = glowSweep,
                            effect = effect,
                            unlitGrey = unlitGrey,
                            isPlaying = isPlaying,
                            positionMs = pos
                        )
                    }
                }
        )
    }

    if (availableWidthPx != null && availableWidthPx > 0) {
        renderWordSynced(availableWidthPx, modifier.then(entranceModifier))
    } else {
        BoxWithConstraints(modifier = modifier.fillMaxWidth().then(entranceModifier)) {
            renderWordSynced(constraints.maxWidth.coerceAtLeast(1), Modifier)
        }
    }
}

private fun resolveReadableUnlitGrey(config: LyricsThemeConfig): Color {
    val c = Color(config.inactiveColorArgb)
    return if (c.alpha < 0.45f) NEUTRAL_UNLIT_GREY else c.copy(alpha = c.alpha.coerceAtLeast(0.62f))
}

private fun Modifier.applyLineEntrance(
    animation: LyricsLineAnimation,
    alignment: LyricsAlignment,
    progress: () -> Float,
): Modifier {
    val origin = when (alignment) {
        LyricsAlignment.LEFT -> TransformOrigin(0f, 0.5f)
        LyricsAlignment.CENTER -> TransformOrigin(0.5f, 0.5f)
        LyricsAlignment.RIGHT -> TransformOrigin(1f, 0.5f)
    }
    return when (animation) {
        LyricsLineAnimation.NONE -> this
        LyricsLineAnimation.FADE -> graphicsLayer {
            val t = progress().coerceIn(0f, 1f)
            alpha = 0.35f + 0.65f * t
        }
        LyricsLineAnimation.SLIDE_UP -> graphicsLayer {
            val t = progress()
            translationY = (1f - t) * 16.dp.toPx()
            alpha = (0.4f + 0.6f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.DROP -> graphicsLayer {
            val t = progress()
            translationY = -(1f - t) * 16.dp.toPx()
            alpha = (0.4f + 0.6f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.SCALE -> graphicsLayer {
            val t = progress()
            val s = 0.91f + 0.09f * t
            scaleX = s
            scaleY = s
            transformOrigin = origin
            alpha = (0.5f + 0.5f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.ZOOM_IN -> graphicsLayer {
            val t = progress()
            val s = 0.80f + 0.20f * t
            scaleX = s
            scaleY = s
            transformOrigin = origin
            alpha = (0.35f + 0.65f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.CASCADE -> graphicsLayer {
            val t = progress()
            translationY = (1f - t) * 12.dp.toPx()
            alpha = (0.35f + 0.65f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.WIPE -> clipToBounds().drawWithCache {
            onDrawWithContent {
                val t = progress().coerceIn(0f, 1f)
                if (t >= 0.995f) {
                    drawContent()
                } else {
                    clipRect(left = 0f, top = -16f, right = size.width * t, bottom = size.height + 16f) {
                        this@onDrawWithContent.drawContent()
                    }
                }
            }
        }
        LyricsLineAnimation.EXPAND_FROM_CENTER -> clipToBounds().drawWithCache {
            onDrawWithContent {
                val t = progress().coerceIn(0f, 1f)
                if (t >= 0.995f) {
                    drawContent()
                } else {
                    val half = size.width * 0.5f * t
                    clipRect(left = size.width * 0.5f - half, top = -16f, right = size.width * 0.5f + half, bottom = size.height + 16f) {
                        this@onDrawWithContent.drawContent()
                    }
                }
            }
        }
    }
}

private data class VisualRowMeta(
    val startIdx: Int,
    val endIdx: Int,
    val rowLeft: Float,
    val rowRight: Float,
    val clipTop: Float,
    val clipBottom: Float,
    val rtl: Boolean,
    val rowBrush: Brush,
)

private fun buildRowMeta(
    wordBoxes: List<WordBox>,
    colors: List<Color>,
    angleDeg: Float,
    totalHeight: Float,
): List<VisualRowMeta> {
    if (wordBoxes.isEmpty()) return emptyList()
    val rows = ArrayList<VisualRowMeta>(4)
    var idx = 0
    while (idx < wordBoxes.size) {
        val lineTop = wordBoxes[idx].top
        var endIdx = idx
        while (endIdx + 1 < wordBoxes.size && abs(wordBoxes[endIdx + 1].top - lineTop) < 2f) {
            endIdx++
        }
        var minLeft = Float.MAX_VALUE
        var maxRight = Float.MIN_VALUE
        for (i in idx..endIdx) {
            val b = wordBoxes[i]
            if (b.left < minLeft) minLeft = b.left
            if (b.right > maxRight) maxRight = b.right
        }
        val rLeft = if (minLeft == Float.MAX_VALUE) 0f else minLeft
        val rRight = if (maxRight <= rLeft) rLeft + 1f else maxRight
        val rowBrush = if (colors.size <= 1) {
            Brush.horizontalGradient(listOf(colors.firstOrNull() ?: Color.White, colors.firstOrNull() ?: Color.White))
        } else if (abs(angleDeg) < 1f) {
            Brush.horizontalGradient(colors = colors, startX = rLeft, endX = rRight)
        } else {
            val rad = Math.toRadians(angleDeg.toDouble())
            val w = (rRight - rLeft).coerceAtLeast(1f)
            val h = (wordBoxes[endIdx].bottom - wordBoxes[idx].top).coerceAtLeast(totalHeight.coerceAtLeast(1f))
            val dx = (cos(rad) * w * 0.5).toFloat()
            val dy = (sin(rad) * h * 0.5).toFloat()
            val cx = (rLeft + rRight) * 0.5f
            val cy = (wordBoxes[idx].top + wordBoxes[endIdx].bottom) * 0.5f
            Brush.linearGradient(colors = colors, start = Offset(cx - dx, cy - dy), end = Offset(cx + dx, cy + dy))
        }
        rows.add(
            VisualRowMeta(
                startIdx = idx,
                endIdx = endIdx,
                rowLeft = rLeft,
                rowRight = rRight,
                clipTop = wordBoxes[idx].clipTop,
                clipBottom = wordBoxes[endIdx].clipBottom,
                rtl = wordBoxes[idx].isRtl,
                rowBrush = rowBrush,
            )
        )
        idx = endIdx + 1
    }
    return rows
}

private fun DrawScope.drawContinuousSweep(
    layout: TextLayoutResult,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    progress: FloatArray,
    colors: List<Color>,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    amplifiedGlow: Boolean,
    unlitGrey: Color,
) {
    // Draw unlit upcoming baseline across the whole line first
    drawText(layout, color = unlitGrey, topLeft = Offset.Zero)

    for (rIdx in rowMeta.indices) {
        val row = rowMeta[rIdx]
        val rtlRow = row.rtl
        var rowLitAny = false
        var rowComplete = true
        var rowSweepX = if (rtlRow) row.rowRight else row.rowLeft

        for (bIdx in row.startIdx..row.endIdx) {
            val box = wordBoxes[bIdx]
            val p = progress.getOrElse(box.wordIndex) { 0f }
            if (p >= 1f) {
                rowLitAny = true
                rowSweepX = if (rtlRow) minOf(rowSweepX, box.left) else maxOf(rowSweepX, box.right)
            } else if (p > 0f) {
                rowLitAny = true
                rowComplete = false
                rowSweepX = if (rtlRow) box.right - box.width * p else box.left + box.width * p
                break
            } else {
                rowComplete = false
                break
            }
        }

        if (!rowLitAny) continue

        val rowWidth = (row.rowRight - row.rowLeft).coerceAtLeast(1f)
        if (rowComplete) {
            clipRect(row.rowLeft - 8f, row.clipTop, row.rowRight + 8f, row.clipBottom) {
                drawText(
                    textLayoutResult = layout,
                    brush = row.rowBrush,
                    topLeft = Offset.Zero
                )
            }
            continue
        }

        val edgeFrac = ((rowSweepX - row.rowLeft) / rowWidth).coerceIn(0f, 1f)
        val edgeColor = sampleComposeGradient(colors, edgeFrac)

        if (!rtlRow) {
            // 1. Fully lit segment up to the start of the soft feather (uses cached rowBrush — zero alloc)
            val solidEnd = (rowSweepX - featherPx * 0.85f).coerceAtLeast(row.rowLeft)
            if (solidEnd > row.rowLeft) {
                clipRect(row.rowLeft - 8f, row.clipTop, solidEnd, row.clipBottom) {
                    drawText(textLayoutResult = layout, brush = row.rowBrush, topLeft = Offset.Zero)
                }
            }
            // 2. Clean chroma-pure feather (edgeColor -> edgeColor.copy(alpha = 0f), NEVER transparent black)
            val featherEnd = (rowSweepX + featherPx * 0.25f).coerceAtMost(row.rowRight + 4f)
            if (featherEnd > solidEnd + 0.5f) {
                val featherBrush = Brush.horizontalGradient(
                    colors = listOf(edgeColor, edgeColor.copy(alpha = 0f)),
                    startX = solidEnd,
                    endX = featherEnd
                )
                clipRect(solidEnd, row.clipTop, featherEnd, row.clipBottom) {
                    drawText(textLayoutResult = layout, brush = featherBrush, topLeft = Offset.Zero)
                }
            }
            // 3. Focused leading-edge karaoke glow strictly around sweep front (no bleed onto unsung text)
            if (glowSweep || amplifiedGlow) {
                val radius = glowRadiusPx * (if (amplifiedGlow) 1.45f else 1.0f)
                val glowLeft = (rowSweepX - radius * 1.5f).coerceAtLeast(row.rowLeft - 6f)
                val glowRight = (rowSweepX + radius * 0.45f).coerceAtMost(row.rowRight + 6f)
                if (glowRight > glowLeft + 1f) {
                    val glowAlpha = if (amplifiedGlow) 0.90f else 0.78f
                    clipRect(glowLeft, row.clipTop, glowRight, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = row.rowBrush,
                            topLeft = Offset.Zero,
                            shadow = Shadow(color = edgeColor.copy(alpha = glowAlpha), blurRadius = radius)
                        )
                    }
                }
            }
        } else {
            val solidStart = (rowSweepX + featherPx * 0.85f).coerceAtMost(row.rowRight)
            if (row.rowRight > solidStart) {
                clipRect(solidStart, row.clipTop, row.rowRight + 8f, row.clipBottom) {
                    drawText(textLayoutResult = layout, brush = row.rowBrush, topLeft = Offset.Zero)
                }
            }
            val featherStart = (rowSweepX - featherPx * 0.25f).coerceAtLeast(row.rowLeft - 4f)
            if (solidStart > featherStart + 0.5f) {
                val featherBrush = Brush.horizontalGradient(
                    colors = listOf(edgeColor.copy(alpha = 0f), edgeColor),
                    startX = featherStart,
                    endX = solidStart
                )
                clipRect(featherStart, row.clipTop, solidStart, row.clipBottom) {
                    drawText(textLayoutResult = layout, brush = featherBrush, topLeft = Offset.Zero)
                }
            }
            if (glowSweep || amplifiedGlow) {
                val radius = glowRadiusPx * (if (amplifiedGlow) 1.45f else 1.0f)
                val glowLeft = (rowSweepX - radius * 0.45f).coerceAtLeast(row.rowLeft - 6f)
                val glowRight = (rowSweepX + radius * 1.5f).coerceAtMost(row.rowRight + 6f)
                if (glowRight > glowLeft + 1f) {
                    val glowAlpha = if (amplifiedGlow) 0.90f else 0.78f
                    clipRect(glowLeft, row.clipTop, glowRight, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = row.rowBrush,
                            topLeft = Offset.Zero,
                            shadow = Shadow(color = edgeColor.copy(alpha = glowAlpha), blurRadius = radius)
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawPerWordEffects(
    layout: TextLayoutResult,
    lineBrush: Brush,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    progress: FloatArray,
    colors: List<Color>,
    canvasWidth: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    effect: LyricsWordEffect,
    unlitGrey: Color,
    isPlaying: Boolean,
    positionMs: Long,
) {
    val timeSec = positionMs / 1000.0

    fun rowForBox(box: WordBox): VisualRowMeta? =
        rowMeta.firstOrNull { box.visualLine == wordBoxes[it.startIdx].visualLine }

    wordBoxes.forEach { box ->
        val p = progress.getOrElse(box.wordIndex) { 0f }
        val isSinging = p > 0f && p < 1f
        val isSung = p >= 1f
        val row = rowForBox(box)
        val rowLeft = row?.rowLeft ?: 0f
        val rowWidth = ((row?.rowRight ?: canvasWidth) - rowLeft).coerceAtLeast(1f)
        val activeRowBrush = row?.rowBrush ?: lineBrush

        if (effect == LyricsWordEffect.LETTER_BY_LETTER && box.chars.isNotEmpty()) {
            // Fast path: stationary unlit or completely sung words draw in a single clipped pass
            if (!isSinging) {
                clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                    if (isSung) {
                        drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero)
                    } else {
                        drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                    }
                }
                return@forEach
            }
            val wordYMid = (box.top + box.bottom) * 0.5f
            box.chars.forEach { ch ->
                val n = ch.charCountInWord.coerceAtLeast(1)
                val step = 1f / n.toFloat()
                val charWindow = (step * 1.45f).coerceIn(0.22f, 0.85f)
                val charStart = (ch.charIndexInWord.toFloat() / n.toFloat()) * (1f - charWindow * 0.25f)
                val charP = ((p - charStart) / charWindow).coerceIn(0f, 1f)
                val lift = if (charP > 0f && charP < 1f) {
                    sin(charP.pow(0.65f) * PI.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val charDy = -4.2f * density * lift
                val charScale = 1f + 0.09f * lift
                val charColor = sampleComposeGradient(colors, ((ch.centerX - rowLeft) / rowWidth).coerceIn(0f, 1f))
                val drawColor = when {
                    charP <= 0f -> unlitGrey
                    charP >= 0.98f -> charColor
                    else -> lerp(unlitGrey, charColor, charP)
                }
                val charShadow = if (glowSweep && lift > 0.12f) {
                    Shadow(
                        color = charColor.copy(alpha = 0.65f * lift),
                        blurRadius = glowRadiusPx * 0.75f * lift
                    )
                } else null
                val pivot = Offset(ch.centerX, wordYMid)
                val singleCharLayout = ch.charLayout

                if (singleCharLayout != null) {
                    if (lift > 0.01f) {
                        translate(0f, charDy) {
                            scale(charScale, charScale, pivot) {
                                drawText(
                                    textLayoutResult = singleCharLayout,
                                    color = drawColor,
                                    topLeft = Offset(ch.left, box.top),
                                    shadow = charShadow
                                )
                            }
                        }
                    } else {
                        drawText(
                            textLayoutResult = singleCharLayout,
                            color = drawColor,
                            topLeft = Offset(ch.left, box.top)
                        )
                    }
                } else {
                    translate(0f, charDy) {
                        scale(charScale, charScale, pivot) {
                            clipRect(ch.clipLeft, box.clipTop, ch.clipRight, box.clipBottom) {
                                drawText(
                                    textLayoutResult = layout,
                                    color = drawColor,
                                    topLeft = Offset.Zero,
                                    shadow = charShadow
                                )
                            }
                        }
                    }
                }
            }
            return@forEach
        }

        val wordColor = sampleComposeGradient(colors, ((box.centerX - rowLeft) / rowWidth).coerceIn(0f, 1f))
        val sinWave = if (isSinging) sin(p * PI.toFloat()).coerceIn(0f, 1f) else 0f
        var dy = 0f
        var wordScale = 1f
        when (effect) {
            LyricsWordEffect.BOUNCE -> if (isSinging) {
                val springArc = sin(p.pow(0.58f) * PI.toFloat()).coerceIn(0f, 1f)
                dy = -6.2f * density * springArc
                wordScale = 1f + 0.085f * springArc
            }
            LyricsWordEffect.PULSE -> if (isSinging) {
                val swell = sin(p.pow(0.70f) * PI.toFloat()).coerceIn(0f, 1f)
                wordScale = 1f + 0.13f * swell
            }
            LyricsWordEffect.WAVE -> if (isPlaying) {
                val weight = if (isSinging) 1f else if (isSung) 0.55f else 0.16f
                val waveSin = sin(timeSec * 4.6 - box.wordIndex * 0.72).toFloat()
                dy = -5.0f * density * waveSin * weight
                wordScale = 1f + 0.035f * ((waveSin + 1f) * 0.5f) * weight
            }
            else -> Unit
        }

        val glowAlpha = if (glowSweep && isSinging) 0.65f * sinWave else 0f
        val glowRadius = if (glowSweep && isSinging) glowRadiusPx * sinWave else 0f
        val shadow = if (glowRadius > 0.5f) {
            Shadow(color = wordColor.copy(alpha = glowAlpha), blurRadius = glowRadius)
        } else null

        val pivot = Offset(box.centerX, (box.top + box.bottom) * 0.5f)

        // Single-pass unified transform with composite sweep brush — zero saveLayer FBO stalls, zero layer split
        if (isSinging &&
            effect != LyricsWordEffect.COLOR_FADE &&
            effect != LyricsWordEffect.INSTANT_SWAP
        ) {
            val litLeft = if (box.isRtl) (box.right - box.width * p).coerceIn(box.clipLeft, box.right) else box.clipLeft
            val litRight = if (box.isRtl) box.clipRight else (box.left + box.width * p).coerceIn(box.left, box.clipRight)
            drawUnifiedGlyphCell(
                layout = layout,
                clipLeft = box.clipLeft,
                clipTop = box.clipTop,
                clipRight = box.clipRight,
                clipBottom = box.clipBottom,
                dy = dy,
                scale = wordScale,
                pivot = pivot,
                activeBrush = wordCompositeSweepBrush(box, unlitGrey, colors, rowLeft, rowWidth, p, featherPx),
                glowColor = wordColor.copy(alpha = glowAlpha),
                glowRadius = glowRadius,
                glowClipLeft = litLeft,
                glowClipRight = litRight,
            )
            return@forEach
        }

        translate(0f, dy) {
            scale(wordScale, wordScale, pivot) {
                clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                    when {
                        !isSinging && !isSung -> {
                            drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                        }
                        effect == LyricsWordEffect.COLOR_FADE -> {
                            if (p >= 0.98f) {
                                drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero, shadow = shadow)
                            } else {
                                drawText(
                                    textLayoutResult = layout,
                                    color = lerp(unlitGrey, wordColor, p),
                                    topLeft = Offset.Zero,
                                    shadow = shadow
                                )
                            }
                        }
                        effect == LyricsWordEffect.INSTANT_SWAP -> {
                            if (p >= 0.04f) {
                                drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero, shadow = shadow)
                            } else {
                                drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                            }
                        }
                        else -> {
                            drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero, shadow = shadow)
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawUnifiedGlyphCell(
    layout: TextLayoutResult,
    clipLeft: Float,
    clipTop: Float,
    clipRight: Float,
    clipBottom: Float,
    dy: Float,
    scale: Float,
    pivot: Offset,
    activeBrush: Brush,
    glowColor: Color,
    glowRadius: Float,
    glowClipLeft: Float,
    glowClipRight: Float,
) {
    val cLeft = minOf(clipLeft, clipRight)
    val cRight = maxOf(clipLeft, clipRight)
    val cTop = minOf(clipTop, clipBottom)
    val cBottom = maxOf(clipTop, clipBottom)
    if (cRight - cLeft <= 0.5f || cBottom - cTop <= 0.5f) return

    translate(0f, dy) {
        scale(scale, scale, pivot) {
            if (glowRadius > 0.5f && glowColor.alpha > 0.01f && glowClipRight > glowClipLeft + 0.5f) {
                clipRect(
                    left = maxOf(cLeft, glowClipLeft),
                    top = cTop,
                    right = minOf(cRight, glowClipRight),
                    bottom = cBottom
                ) {
                    drawText(
                        textLayoutResult = layout,
                        color = glowColor,
                        topLeft = Offset.Zero,
                        shadow = Shadow(color = glowColor.copy(alpha = 0.85f), blurRadius = glowRadius)
                    )
                }
            }

            // Direct single-pass brush text draw inside the unified transform — zero offscreen saveLayer FBO!
            clipRect(cLeft, cTop, cRight, cBottom) {
                drawText(
                    textLayoutResult = layout,
                    brush = activeBrush,
                    topLeft = Offset.Zero
                )
            }
        }
    }
}

fun angledLinearBrush(colors: List<Color>, width: Float, height: Float, angleDeg: Float): Brush {
    if (colors.isEmpty()) return Brush.horizontalGradient(listOf(Color.White, Color.White))
    if (colors.size == 1) return Brush.horizontalGradient(listOf(colors[0], colors[0]))
    val w = width.coerceAtLeast(1f)
    val h = height.coerceAtLeast(1f)
    if (abs(angleDeg) < 1f) {
        return Brush.horizontalGradient(colors = colors, startX = 0f, endX = w)
    }
    val rad = Math.toRadians(angleDeg.toDouble())
    val dx = (cos(rad) * w * 0.5).toFloat()
    val dy = (sin(rad) * h * 0.5).toFloat()
    val cx = w * 0.5f
    val cy = h * 0.5f
    return Brush.linearGradient(
        colors = colors,
        start = Offset(cx - dx, cy - dy),
        end = Offset(cx + dx, cy + dy)
    )
}

private fun wordCompositeSweepBrush(
    box: WordBox,
    unlitGrey: Color,
    colors: List<Color>,
    rowLeft: Float,
    rowWidth: Float,
    progress: Float,
    featherPx: Float,
): Brush {
    val w = box.width.coerceAtLeast(1f)
    val rw = rowWidth.coerceAtLeast(1f)
    val p = progress.coerceIn(0f, 1f)
    val edge = (p * w).coerceIn(0f, w)
    val startColor = sampleComposeGradient(colors, ((box.left - rowLeft) / rw).coerceIn(0f, 1f))
    val endColor = sampleComposeGradient(colors, ((box.right - rowLeft) / rw).coerceIn(0f, 1f))
    val midColor = sampleComposeGradient(colors, ((box.left + edge - rowLeft) / rw).coerceIn(0f, 1f))
    val raw = if (box.isRtl) {
        val leftEdge = (w - edge).coerceIn(0f, w)
        val rtlEdgeColor = sampleComposeGradient(colors, ((box.left + leftEdge - rowLeft) / rw).coerceIn(0f, 1f))
        arrayListOf(
            0f to unlitGrey,
            ((leftEdge - featherPx) / w).coerceIn(0f, 0.98f) to unlitGrey,
            (leftEdge / w).coerceIn(0.02f, 1f) to rtlEdgeColor,
            1f to endColor
        )
    } else {
        arrayListOf(
            0f to startColor,
            (edge / w).coerceIn(0f, 0.98f) to midColor,
            ((edge + featherPx) / w).coerceIn(0.02f, 1f) to unlitGrey,
            1f to unlitGrey
        )
    }
    return Brush.horizontalGradient(*normalizeStops(raw), startX = box.left, endX = box.left + w)
}

private fun normalizeStops(raw: List<Pair<Float, Color>>): Array<Pair<Float, Color>> {
    val out = ArrayList<Pair<Float, Color>>(raw.size)
    raw.forEach { entry ->
        val fraction = entry.first.coerceIn(0f, 1f)
        val previous = out.lastOrNull()?.first
        when {
            previous == null -> out.add(fraction to entry.second)
            fraction > previous -> out.add(fraction to entry.second)
            fraction == previous -> out[out.lastIndex] = fraction to entry.second
            else -> Unit
        }
    }
    if (out.isEmpty()) out.add(0f to Color.Transparent)
    if (out.size == 1) {
        val only = out[0]
        if (only.first > 0f) out.add(0, 0f to only.second) else out.add(1f to only.second)
    }
    return out.toTypedArray()
}

/**
 * Maps each [LyricsWord] to its visual line box(es) plus mutually disjoint clip cells and
 * per-grapheme [CharBox] spans inside [layout].
 */
private fun buildWordBoxes(
    layout: TextLayoutResult,
    text: String,
    words: List<LyricsWord>,
    charMeasurer: TextMeasurer? = null,
    charStyle: TextStyle? = null,
): List<WordBox> {
    if (words.isEmpty() || text.isEmpty()) return emptyList()
    val length = text.length
    val lastIndex = (length - 1).coerceAtLeast(0)
    val out = ArrayList<WordBox>(words.size + 4)
    val breakIter = BreakIterator.getCharacterInstance()
    var cursor = 0

    words.forEachIndexed { wordIndex, word ->
        val token = word.text
        if (token.isEmpty()) return@forEachIndexed
        val found = text.indexOf(token, cursor)
        val start = (if (found >= 0) found else cursor).coerceIn(0, length)
        val end = (start + token.length).coerceIn(start, length)
        cursor = end
        if (word.hasTrailingSpace && cursor < length && text[cursor] == ' ') {
            cursor++
        }
        val startLine = layout.getLineForOffset(start.coerceIn(0, lastIndex))
        val endLine = layout.getLineForOffset((end - 1).coerceIn(0, lastIndex))
        for (visualLine in startLine..endLine) {
            val lineStartOff = maxOf(start, layout.getLineStart(visualLine))
            val lineEndOff = minOf(end, layout.getLineEnd(visualLine, visibleEnd = true))
            if (lineEndOff <= lineStartOff) continue
            val a = layout.getHorizontalPosition(lineStartOff, true)
            val b = layout.getHorizontalPosition(lineEndOff, false)
            val isRtl = a > b
            val boxLeft = minOf(a, b)
            val boxRight = maxOf(a, b)

            val segStr = text.substring(lineStartOff, lineEndOff)
            breakIter.setText(segStr)
            val ranges = ArrayList<Pair<Int, Int>>(segStr.length)
            var cStart = breakIter.first()
            var cNext = breakIter.next()
            while (cNext != BreakIterator.DONE) {
                ranges.add((lineStartOff + cStart) to (lineStartOff + cNext))
                cStart = cNext
                cNext = breakIter.next()
            }
            val charCount = ranges.size.coerceAtLeast(1)
            val chars = ArrayList<CharBox>(charCount)
            ranges.forEachIndexed { cIdx, (cS, cE) ->
                val ca = layout.getHorizontalPosition(cS, true)
                val cb = layout.getHorizontalPosition(cE, false)
                val charText = if (charMeasurer != null && charStyle != null) text.substring(cS, cE) else null
                val measuredChar = if (charMeasurer != null && charStyle != null && !charText.isNullOrEmpty()) {
                    runCatching {
                        charMeasurer.measure(
                            text = AnnotatedString(charText),
                            style = charStyle,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }.getOrNull()
                } else null
                chars.add(
                    CharBox(
                        charIndexInWord = cIdx,
                        charCountInWord = charCount,
                        left = minOf(ca, cb),
                        right = maxOf(ca, cb),
                        clipLeft = minOf(ca, cb),
                        clipRight = maxOf(ca, cb),
                        isRtl = ca > cb,
                        charLayout = measuredChar,
                    )
                )
            }
            if (chars.isNotEmpty()) {
                val sortedChars = chars.sortedBy { it.left }
                for (i in sortedChars.indices) {
                    sortedChars[i].clipLeft = if (i == 0) boxLeft else (sortedChars[i - 1].right + sortedChars[i].left) * 0.5f
                    sortedChars[i].clipRight = if (i == sortedChars.lastIndex) boxRight else (sortedChars[i].right + sortedChars[i + 1].left) * 0.5f
                }
            }

            out.add(
                WordBox(
                    wordIndex = wordIndex,
                    visualLine = visualLine,
                    left = boxLeft,
                    right = boxRight,
                    top = layout.getLineTop(visualLine),
                    bottom = layout.getLineBottom(visualLine),
                    isRtl = isRtl,
                    chars = chars
                )
            )
        }
    }

    // Assign mutually disjoint clip rects per visual row so neighboring words & lines never overlap
    val layoutW = layout.size.width.toFloat()
    val layoutH = layout.size.height.toFloat()
    val maxVisualLine = (layout.lineCount - 1).coerceAtLeast(0)
    out.groupBy { it.visualLine }.forEach { (visualLine, rowBoxes) ->
        val clipTop = if (visualLine > 0) {
            (layout.getLineBottom(visualLine - 1) + layout.getLineTop(visualLine)) * 0.5f
        } else {
            -48f
        }
        val clipBottom = if (visualLine < maxVisualLine) {
            (layout.getLineBottom(visualLine) + layout.getLineTop(visualLine + 1)) * 0.5f
        } else {
            layoutH + 28f
        }
        val sortedRow = rowBoxes.sortedBy { it.left }
        for (i in sortedRow.indices) {
            val box = sortedRow[i]
            val cLeft = if (i == 0) {
                minOf(box.left - 18f, 0f)
            } else {
                (sortedRow[i - 1].right + box.left) * 0.5f
            }
            val cRight = if (i == sortedRow.lastIndex) {
                maxOf(box.right + 18f, layoutW)
            } else {
                (box.right + sortedRow[i + 1].left) * 0.5f
            }
            box.clipLeft = cLeft
            box.clipRight = cRight
            box.clipTop = clipTop
            box.clipBottom = clipBottom
            if (box.chars.isNotEmpty()) {
                val sortedChars = box.chars.sortedBy { it.left }
                sortedChars.first().clipLeft = cLeft
                sortedChars.last().clipRight = cRight
            }
        }
    }

    return out
}

fun sampleComposeGradient(colors: List<Color>, fraction: Float): Color {
    if (colors.isEmpty()) return Color.White
    if (colors.size == 1) return colors[0]
    val f = fraction.coerceIn(0f, 1f) * (colors.size - 1)
    val idx = f.toInt().coerceIn(0, colors.size - 2)
    val t = f - idx
    return lerp(colors[idx], colors[idx + 1], t)
}
