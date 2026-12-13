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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
                if (abs(drift) > 450L) {
                    // Real user seek or track transition — snap immediately
                    anchorMs = reported
                    anchorElapsedMs = nowElapsedMs
                    smoothPosMs.longValue = reported
                } else {
                    // Gently pull clock skew toward ExoPlayer without backward jumps or visible flicker
                    if (abs(drift) > 18L) {
                        anchorMs += (drift * 0.06f).toLong()
                    }
                    val nextPos = anchorMs + ((nowElapsedMs - anchorElapsedMs) * speed).toLong()
                    smoothPosMs.longValue = max(smoothPosMs.longValue, nextPos)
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
    val fragStartFrac: Float = 0f,
    val fragEndFrac: Float = 1f,
    var clipLeft: Float = left,
    var clipRight: Float = right,
    var clipTop: Float = top,
    var clipBottom: Float = bottom,
    val chars: List<CharBox> = emptyList(),
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f

    /** Maps whole-word progress (0..1) into this wrapped fragment's sequential sub-range. */
    fun fragmentProgress(wordProgress: Float): Float {
        if (fragStartFrac <= 0f && fragEndFrac >= 1f) return wordProgress
        val span = (fragEndFrac - fragStartFrac).coerceAtLeast(0.01f)
        return ((wordProgress - fragStartFrac) / span).coerceIn(0f, 1f)
    }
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

    val isTrueWordTimed = remember(line) { line?.hasWordTimings == true }
    val hasComplexScript = remember(displayText) { containsComplexShapingScript(displayText) }
    val effectiveLineHeightFactor = if (hasComplexScript) maxOf(config.lineHeightFactor, 1.40f) else config.lineHeightFactor
    val useTrueWordCascade = applyLineEntrance && config.lineAnimation == LyricsLineAnimation.CASCADE

    val entranceModifier = if (applyLineEntrance && config.lineAnimation != LyricsLineAnimation.NONE && !useTrueWordCascade) {
        Modifier.applyLineEntrance(config.lineAnimation, config.alignment, safeColors.first()) { enterAnim.value }
    } else if (useTrueWordCascade && forceLineOnly) {
        Modifier.applyLineEntrance(config.lineAnimation, config.alignment, safeColors.first()) { enterAnim.value }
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
                    lineHeight = (fontSizeSp * effectiveLineHeightFactor).sp,
                    letterSpacing = config.letterSpacingSp.sp,
                    brush = brush,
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
            effectiveLineHeightFactor,
            config.letterSpacingSp,
            textAlign
        ) {
            TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight(config.activeFontWeight.coerceIn(100, 900)),
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * effectiveLineHeightFactor).sp,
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
                constraints = Constraints.fixedWidth(widthPx)
            )
        }
        // Keep HarfBuzz ligatures & matras intact for complex Indic/Arabic/Thai scripts
        val needsCharLayouts = config.wordEffect == LyricsWordEffect.LETTER_BY_LETTER && !hasComplexScript
        val fontSizePx = with(localDensity) { fontSizeSp.sp.toPx() }
        val wordBoxes = remember(layout, displayText, wordsSlice, baseStyle, needsCharLayouts, hasComplexScript, fontSizePx) {
            buildWordBoxes(
                layout = layout,
                text = displayText,
                words = wordsSlice,
                hasComplexScript = hasComplexScript,
                fontSizePx = fontSizePx,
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
                    val wordProgressBuffer = FloatArray(wordCount)
                    val boxProgressBuffer = FloatArray(wordBoxes.size)

                    onDrawBehind {
                        val pos = positionMs()
                        val synth = syntheticLineProgress?.invoke()
                        val cascadeT = if (useTrueWordCascade) enterAnim.value else 1f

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
                                        effect == LyricsWordEffect.LETTER_BY_LETTER)
                                ) {
                                    // Per-word reveal shapes attack speed for fade/letter effects; GLOW follows full vocal span smoothly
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

                        for (i in wordProgressBuffer.indices) wordProgressBuffer[i] = progressOf(i)

                        // Map per-word progress into per-box sequential progress AND strictly gate
                        // visual rows so Row r can NEVER illuminate while Row r - 1 is still sweeping.
                        // On multi-row estimated-sync lines, add a subtle ~75ms row-break breath pause.
                        val rowBreakBreathMs = if (!isTrueWordTimed && rowMeta.size >= 2 && synth == null) 75L else 0L
                        var prevRowComplete = true
                        for (rIdx in rowMeta.indices) {
                            val row = rowMeta[rIdx]
                            if (!prevRowComplete) {
                                for (bIdx in row.startIdx..row.endIdx) boxProgressBuffer[bIdx] = 0f
                                continue
                            }
                            val rowShiftMs = rIdx * rowBreakBreathMs
                            var allComplete = true
                            for (bIdx in row.startIdx..row.endIdx) {
                                val box = wordBoxes[bIdx]
                                val rawWordP = if (rowShiftMs > 0L && doc != null) {
                                    val timing = wordsSlice.getOrNull(box.wordIndex)
                                    val wStart = timing?.startMs
                                    if (wStart != null) {
                                        val nextWord = wordsSlice.getOrNull(box.wordIndex + 1)
                                        val resolvedEnd = timing.endMs ?: nextWord?.startMs ?: lineEndFallback
                                        doc.effectiveWordProgress(
                                            wStart + rowShiftMs,
                                            resolvedEnd?.plus(rowShiftMs),
                                            pos
                                        ) ?: 0f
                                    } else {
                                        wordProgressBuffer.getOrElse(box.wordIndex) { 0f }
                                    }
                                } else {
                                    wordProgressBuffer.getOrElse(box.wordIndex) { 0f }
                                }
                                val bp = box.fragmentProgress(rawWordP)
                                boxProgressBuffer[bIdx] = bp
                                if (bp < 0.995f) allComplete = false
                            }
                            prevRowComplete = allComplete
                        }

                        // True Word Cascade waterfall entrance: draw each word rising with staggered delay
                        if (useTrueWordCascade && cascadeT < 0.995f) {
                            drawStaggeredWordCascade(
                                layout = layout,
                                rowMeta = rowMeta,
                                wordBoxes = wordBoxes,
                                boxProgress = boxProgressBuffer,
                                unlitGrey = unlitGrey,
                                cascadeT = cascadeT,
                                totalWords = wordCount,
                            )
                            return@onDrawBehind
                        }

                        if (effect == LyricsWordEffect.WIPE || effect == LyricsWordEffect.GLOW) {
                            drawContinuousSweep(
                                layout = layout,
                                rowMeta = rowMeta,
                                wordBoxes = wordBoxes,
                                boxProgress = boxProgressBuffer,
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
                            boxProgress = boxProgressBuffer,
                            colors = safeColors,
                            canvasWidth = canvasWidth,
                            featherPx = featherPx,
                            glowRadiusPx = glowRadiusPx,
                            glowSweep = glowSweep,
                            effect = effect,
                            unlitGrey = unlitGrey,
                            isPlaying = isPlaying,
                            positionMs = pos,
                            hasComplexScript = hasComplexScript,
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
    accentColor: Color,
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
            translationY = (1f - t) * 20.dp.toPx()
            val s = 0.94f + 0.06f * t
            scaleX = s
            scaleY = s
            transformOrigin = origin
            alpha = (0.25f + 0.75f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.FOCUS_PULL -> graphicsLayer {
            val t = progress().coerceIn(0f, 1f)
            val s = 0.94f + 0.06f * t
            scaleX = s
            scaleY = s
            translationY = (1f - t) * 6.dp.toPx()
            transformOrigin = origin
            alpha = (0.22f + 0.78f * t * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.SPLIT_FLAP_3D -> graphicsLayer {
            val t = progress()
            val inv = (1f - t).coerceAtLeast(0f)
            rotationX = inv * 46f
            cameraDistance = 14f * density
            translationY = inv * 10.dp.toPx()
            transformOrigin = TransformOrigin(0.5f, 1f)
            alpha = (0.25f + 0.75f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.ELASTIC_TRACKING -> graphicsLayer {
            val t = progress()
            val inv = 1f - t
            translationY = inv * 14.dp.toPx()
            scaleX = (1f + inv * 0.085f).coerceIn(0.92f, 1.12f)
            scaleY = (1f - inv * 0.03f).coerceIn(0.95f, 1.05f)
            transformOrigin = origin
            alpha = (0.35f + 0.65f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.GLOW_BLOOM -> this
            .drawWithCache {
                onDrawWithContent {
                    val t = progress().coerceIn(0f, 1f)
                    val halo = sin(t * PI.toFloat()).coerceIn(0f, 1f)
                    if (halo > 0.02f) {
                        val center = Offset(size.width * 0.5f, size.height * 0.5f)
                        val r = max(size.width * 0.42f, size.height * 1.1f).coerceAtLeast(16f)
                        val bloom = Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.30f * halo),
                                accentColor.copy(alpha = 0.08f * halo),
                                accentColor.copy(alpha = 0f),
                            ),
                            center = center,
                            radius = r,
                        )
                        scale(scaleX = 1.4f, scaleY = 0.65f, pivot = center) {
                            drawCircle(brush = bloom, radius = r, center = center)
                        }
                    }
                    drawContent()
                }
            }
            .graphicsLayer {
                val t = progress().coerceIn(0f, 1f)
                val s = 0.96f + 0.04f * t
                scaleX = s
                scaleY = s
                transformOrigin = origin
                alpha = (0.30f + 0.70f * t).coerceIn(0f, 1f)
            }
        LyricsLineAnimation.SLIDE_SWIPE -> graphicsLayer {
            val t = progress()
            val dir = if (alignment == LyricsAlignment.RIGHT) 1f else -1f
            translationX = dir * (1f - t) * 26.dp.toPx()
            alpha = (0.28f + 0.72f * t).coerceIn(0f, 1f)
        }
        LyricsLineAnimation.WIPE -> drawWithCache {
            onDrawWithContent {
                val t = progress().coerceIn(0f, 1f)
                if (t >= 0.995f) {
                    drawContent()
                } else {
                    clipRect(left = -12f, top = -48f, right = size.width * t + 12f, bottom = size.height + 48f) {
                        this@onDrawWithContent.drawContent()
                    }
                }
            }
        }
        LyricsLineAnimation.EXPAND_FROM_CENTER -> drawWithCache {
            onDrawWithContent {
                val t = progress().coerceIn(0f, 1f)
                if (t >= 0.995f) {
                    drawContent()
                } else {
                    val half = size.width * 0.5f * t + 8f
                    clipRect(left = size.width * 0.5f - half, top = -48f, right = size.width * 0.5f + half, bottom = size.height + 48f) {
                        this@onDrawWithContent.drawContent()
                    }
                }
            }
        }
    }
}

/** True per-word waterfall rise for LyricsLineAnimation.CASCADE. */
private fun DrawScope.drawStaggeredWordCascade(
    layout: TextLayoutResult,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    boxProgress: FloatArray,
    unlitGrey: Color,
    cascadeT: Float,
    totalWords: Int,
) {
    val maxDelay = 0.44f
    val step = if (totalWords > 1) minOf(0.055f, maxDelay / (totalWords - 1).toFloat()) else 0f
    val travelPx = 18.dp.toPx()
    for (rIdx in rowMeta.indices) {
        val row = rowMeta[rIdx]
        for (bIdx in row.startIdx..row.endIdx) {
            val box = wordBoxes[bIdx]
            val startAt = (box.wordIndex * step).coerceAtMost(maxDelay)
            val span = (1f - startAt).coerceAtLeast(0.25f)
            val wt = ((cascadeT - startAt) / span).coerceIn(0f, 1f)
            if (wt <= 0.01f) continue
            val eased = 1f - (1f - wt) * (1f - wt)
            val dy = (1f - eased) * travelPx
            val p = boxProgress.getOrElse(bIdx) { 0f }
            translate(0f, dy) {
                clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                    if (p >= 0.5f) {
                        drawText(layout, brush = row.rowBrush, alpha = eased, topLeft = Offset.Zero)
                    } else {
                        drawText(layout, color = unlitGrey.copy(alpha = unlitGrey.alpha * eased), topLeft = Offset.Zero)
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
    val rowMidY: Float,
    val rowHeight: Float,
    val clipTop: Float,
    val clipBottom: Float,
    val rtl: Boolean,
    val rowBrush: Brush,
)

private fun containsComplexShapingScript(text: String): Boolean {
    for (i in text.indices) {
        val code = text[i].code
        if (
            code in 0x0600..0x06FF || // Arabic
            code in 0x0750..0x077F || // Arabic Supplement
            code in 0x0900..0x0DFF || // Devanagari, Bengali, Gurmukhi, Gujarati, Tamil, Telugu, etc.
            code in 0x0E00..0x0E7F || // Thai
            code in 0x0300..0x036F    // Combining diacritics
        ) {
            return true
        }
    }
    return false
}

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
                rowMidY = (wordBoxes[idx].top + wordBoxes[endIdx].bottom) * 0.5f,
                rowHeight = (wordBoxes[endIdx].bottom - wordBoxes[idx].top).coerceAtLeast(16f),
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
    boxProgress: FloatArray,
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
            val p = boxProgress.getOrElse(bIdx) { 0f }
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
            clipRect(row.rowLeft - 10f, row.clipTop, row.rowRight + 10f, row.clipBottom) {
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

        // 0. Pure GPU soft oval ambient aura strictly clipped inside this visual row so Row 0's glow
        //    NEVER spills vertically over Row 1 underneath.
        if (glowSweep || amplifiedGlow) {
            val auraAlpha = if (amplifiedGlow) 0.34f else 0.22f
            val auraRadius = (row.rowHeight * if (amplifiedGlow) 0.90f else 0.72f).coerceAtLeast(glowRadiusPx * 1.9f)
            val center = Offset(rowSweepX.coerceIn(row.rowLeft, row.rowRight), row.rowMidY)
            val auraBrush = Brush.radialGradient(
                colors = listOf(
                    edgeColor.copy(alpha = auraAlpha),
                    edgeColor.copy(alpha = auraAlpha * 0.34f),
                    edgeColor.copy(alpha = 0f),
                ),
                center = center,
                radius = auraRadius,
            )
            clipRect(left = -48f, top = row.clipTop - 2f, right = size.width + 48f, bottom = row.clipBottom) {
                scale(scaleX = 1.50f, scaleY = 0.68f, pivot = center) {
                    drawCircle(brush = auraBrush, radius = auraRadius, center = center)
                }
            }
        }

        if (!rtlRow) {
            // 1. Fully lit segment up to the start of the soft feather (uses cached rowBrush — zero alloc)
            val solidEnd = (rowSweepX - featherPx * 0.85f).coerceAtLeast(row.rowLeft)
            if (solidEnd > row.rowLeft) {
                clipRect(row.rowLeft - 10f, row.clipTop, solidEnd, row.clipBottom) {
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
        } else {
            val solidStart = (rowSweepX + featherPx * 0.85f).coerceAtMost(row.rowRight)
            if (row.rowRight > solidStart) {
                clipRect(solidStart, row.clipTop, row.rowRight + 10f, row.clipBottom) {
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
        }
    }
}

private fun DrawScope.drawPerWordEffects(
    layout: TextLayoutResult,
    lineBrush: Brush,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    boxProgress: FloatArray,
    colors: List<Color>,
    canvasWidth: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    effect: LyricsWordEffect,
    unlitGrey: Color,
    isPlaying: Boolean,
    positionMs: Long,
    hasComplexScript: Boolean,
) {
    val timeSec = positionMs / 1000.0

    fun rowForBox(box: WordBox): VisualRowMeta? =
        rowMeta.firstOrNull { box.visualLine == wordBoxes[it.startIdx].visualLine }

    wordBoxes.forEachIndexed { bIdx, box ->
        val p = boxProgress.getOrElse(bIdx) { 0f }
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
                return@forEachIndexed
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
                val pivot = Offset(ch.centerX, wordYMid)
                val singleCharLayout = ch.charLayout
                if (glowSweep && lift > 0.14f) {
                    val auraR = ((box.bottom - box.top) * 0.72f).coerceAtLeast(glowRadiusPx * 1.5f)
                    val auraBrush = Brush.radialGradient(
                        colors = listOf(
                            charColor.copy(alpha = 0.24f * lift),
                            charColor.copy(alpha = 0f),
                        ),
                        center = pivot,
                        radius = auraR,
                    )
                    drawCircle(brush = auraBrush, radius = auraR, center = pivot)
                }

                if (singleCharLayout != null) {
                    if (lift > 0.01f) {
                        translate(0f, charDy) {
                            scale(charScale, charScale, pivot) {
                                drawText(
                                    textLayoutResult = singleCharLayout,
                                    color = drawColor,
                                    topLeft = Offset(ch.left, box.top)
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
                                    topLeft = Offset.Zero
                                )
                            }
                        }
                    }
                }
            }
            return@forEachIndexed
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
                // Keep upcoming unlit words calm (0f) so Row 2 / Devanagari headline bars don't wobble early,
                // and use gentler amplitude on Devanagari/Indic scripts so matras never clip or collide.
                val weight = if (isSinging) 1f else if (isSung) 0.42f else 0f
                if (weight > 0f) {
                    val ampDp = if (hasComplexScript) 3.0f else 4.6f
                    val waveSin = sin(timeSec * 4.4 - box.wordIndex * 0.68).toFloat()
                    dy = -ampDp * density * waveSin * weight
                    wordScale = 1f + (if (hasComplexScript) 0.024f else 0.035f) * ((waveSin + 1f) * 0.5f) * weight
                }
            }
            else -> Unit
        }

        val glowAlpha = if (glowSweep && isSinging) 0.28f * sinWave else 0f
        val glowRadius = if (glowSweep && isSinging) ((box.bottom - box.top) * 0.74f).coerceAtLeast(glowRadiusPx * 1.8f) else 0f
        val pivot = Offset(box.centerX, (box.top + box.bottom) * 0.5f)

        // Single-pass unified transform with composite sweep brush — zero saveLayer FBO stalls, zero CPU shadow blur
        if (isSinging &&
            effect != LyricsWordEffect.COLOR_FADE &&
            effect != LyricsWordEffect.INSTANT_SWAP
        ) {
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
            )
            return@forEachIndexed
        }

        if (glowRadius > 0.5f && glowAlpha > 0.01f) {
            val auraCenter = Offset(pivot.x, pivot.y + dy)
            val auraBrush = Brush.radialGradient(
                colors = listOf(wordColor.copy(alpha = glowAlpha), wordColor.copy(alpha = 0f)),
                center = auraCenter,
                radius = glowRadius,
            )
            clipRect(left = -48f, top = box.clipTop - 2f, right = size.width + 48f, bottom = box.clipBottom) {
                scale(scaleX = 1.38f, scaleY = 0.72f, pivot = auraCenter) {
                    drawCircle(brush = auraBrush, radius = glowRadius, center = auraCenter)
                }
            }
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
                                drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero)
                            } else {
                                drawText(
                                    textLayoutResult = layout,
                                    color = lerp(unlitGrey, wordColor, p),
                                    topLeft = Offset.Zero
                                )
                            }
                        }
                        effect == LyricsWordEffect.INSTANT_SWAP -> {
                            if (p >= 0.04f) {
                                drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero)
                            } else {
                                drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                            }
                        }
                        else -> {
                            drawText(layout, brush = activeRowBrush, topLeft = Offset.Zero)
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
) {
    val cLeft = minOf(clipLeft, clipRight)
    val cRight = maxOf(clipLeft, clipRight)
    val cTop = minOf(clipTop, clipBottom)
    val cBottom = maxOf(clipTop, clipBottom)
    if (cRight - cLeft <= 0.5f || cBottom - cTop <= 0.5f) return

    if (glowRadius > 0.5f && glowColor.alpha > 0.01f) {
        val auraCenter = Offset(pivot.x, pivot.y + dy)
        val auraBrush = Brush.radialGradient(
            colors = listOf(glowColor, glowColor.copy(alpha = 0f)),
            center = auraCenter,
            radius = glowRadius,
        )
        clipRect(left = -48f, top = cTop - 2f, right = size.width + 48f, bottom = cBottom) {
            scale(scaleX = 1.40f, scaleY = 0.72f, pivot = auraCenter) {
                drawCircle(brush = auraBrush, radius = glowRadius, center = auraCenter)
            }
        }
    }

    translate(0f, dy) {
        scale(scale, scale, pivot) {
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
    hasComplexScript: Boolean = false,
    fontSizePx: Float = 0f,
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
        val totalTokenChars = (end - start).coerceAtLeast(1).toFloat()
        var accChars = 0f
        for (visualLine in startLine..endLine) {
            val lineStartOff = maxOf(start, layout.getLineStart(visualLine))
            val lineEndOff = minOf(end, layout.getLineEnd(visualLine, visibleEnd = true))
            if (lineEndOff <= lineStartOff) continue
            val fragLen = (lineEndOff - lineStartOff).toFloat()
            val fragStart = if (startLine == endLine) 0f else (accChars / totalTokenChars).coerceIn(0f, 1f)
            accChars += fragLen
            val fragEnd = if (startLine == endLine || visualLine == endLine) {
                1f
            } else {
                (accChars / totalTokenChars).coerceIn(minOf(fragStart + 0.02f, 1f), 1f)
            }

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
                    fragStartFrac = fragStart,
                    fragEndFrac = fragEnd,
                    chars = chars
                )
            )
        }
    }

    // Assign mutually disjoint clip rects per visual row with ascender / Hindi upper-matra headroom
    // so Row 1's upper matras (ी, ै, ं) never protrude into Row 0's active clip boundary.
    val layoutW = layout.size.width.toFloat()
    val layoutH = layout.size.height.toFloat()
    val maxVisualLine = (layout.lineCount - 1).coerceAtLeast(0)
    val upperHeadroomBias = if (hasComplexScript) 0.20f else 0.10f
    val outerPadX = if (hasComplexScript) 24f else 18f

    fun splitBetween(upperLine: Int, lowerLine: Int): Float {
        val uBottom = layout.getLineBottom(upperLine)
        val lTop = layout.getLineTop(lowerLine)
        val rowH = (uBottom - layout.getLineTop(upperLine)).coerceAtLeast(12f)
        val leading = if (fontSizePx > 0f) (rowH - fontSizePx).coerceAtLeast(0f) else rowH * 0.22f
        val mid = (uBottom + lTop) * 0.5f
        return mid - leading * upperHeadroomBias
    }

    out.groupBy { it.visualLine }.forEach { (visualLine, rowBoxes) ->
        val clipTop = if (visualLine > 0) splitBetween(visualLine - 1, visualLine) else -48f
        val clipBottom = if (visualLine < maxVisualLine) splitBetween(visualLine, visualLine + 1) else layoutH + 32f
        val sortedRow = rowBoxes.sortedBy { it.left }
        for (i in sortedRow.indices) {
            val box = sortedRow[i]
            val cLeft = if (i == 0) {
                minOf(box.left - outerPadX, 0f)
            } else {
                (sortedRow[i - 1].right + box.left) * 0.5f
            }
            val cRight = if (i == sortedRow.lastIndex) {
                maxOf(box.right + outerPadX, layoutW)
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
