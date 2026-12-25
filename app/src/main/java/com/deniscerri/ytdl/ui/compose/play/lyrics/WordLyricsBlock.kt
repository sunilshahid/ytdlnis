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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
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
import com.deniscerri.ytdl.lyrics.theme.LyricsGradientEngine
import com.deniscerri.ytdl.lyrics.theme.LyricsGradientMode
import com.deniscerri.ytdl.lyrics.theme.LyricsLineAnimation
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import com.deniscerri.ytdl.lyrics.theme.rememberFoilTiltNormalized
import java.text.BreakIterator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

val NEUTRAL_UNLIT_GREY = Color(0xFF8E8E93)

/**
 * Provides a jitter-free 60 FPS playback position clock anchored to timestamped player samples.
 *
 * Fixes both paused-seeking (updates immediately whenever [positionMs] changes while paused) and
 * stale-sample drag (only reconciles drift when a brand-new sample arrives, extrapolating forward
 * cleanly from each sample's observation timestamp while immediately snapping on explicit seeks,
 * including small backward seeks).
 */
@Composable
fun rememberSmoothPlaybackPositionMs(
    mediaId: String?,
    positionMs: Long,
    isPlaying: Boolean,
    playbackSpeed: Float,
): State<Long> {
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val smoothPosMs = remember(mediaId) { mutableLongStateOf(positionMs) }
    val samplePosMs = remember(mediaId) { mutableLongStateOf(positionMs) }
    val sampleElapsedMs = remember(mediaId) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val sampleVersion = remember(mediaId) { mutableIntStateOf(0) }

    // Stamp every incoming player position update with its exact observation time.
    // While paused, snap immediately so scrubbing while paused updates lyrics instantaneously.
    LaunchedEffect(mediaId, positionMs) {
        samplePosMs.longValue = positionMs
        sampleElapsedMs.longValue = SystemClock.elapsedRealtime()
        sampleVersion.intValue = sampleVersion.intValue + 1
        if (!latestIsPlaying) {
            smoothPosMs.longValue = positionMs
        }
    }

    LaunchedEffect(mediaId, isPlaying, playbackSpeed) {
        val speed = playbackSpeed.coerceAtLeast(0.1f)
        var anchorPosMs = samplePosMs.longValue
        var anchorElapsedMs = sampleElapsedMs.longValue
        var lastConsumedVersion = sampleVersion.intValue
        var lastSamplePos = anchorPosMs
        if (!isPlaying) {
            smoothPosMs.longValue = anchorPosMs
            return@LaunchedEffect
        }
        smoothPosMs.longValue = anchorPosMs + ((SystemClock.elapsedRealtime() - anchorElapsedMs) * speed).toLong()

        while (true) {
            withFrameNanos {
                val nowElapsedMs = SystemClock.elapsedRealtime()
                val curVer = sampleVersion.intValue
                var justSnapped = false
                if (curVer != lastConsumedVersion) {
                    lastConsumedVersion = curVer
                    val sPos = samplePosMs.longValue
                    val sElapsed = sampleElapsedMs.longValue
                    val predictedAtSample = anchorPosMs + ((sElapsed - anchorElapsedMs) * speed).toLong()
                    val freshDrift = sPos - predictedAtSample
                    val isBackwardSeek = sPos < lastSamplePos - 15L
                    lastSamplePos = sPos
                    if (isBackwardSeek || abs(freshDrift) > 220L) {
                        // Explicit seek (forward or backward, even small backward seeks) or track jump
                        anchorPosMs = sPos
                        anchorElapsedMs = sElapsed
                        justSnapped = true
                    } else if (abs(freshDrift) > 12L) {
                        // Reconcile once per fresh sample (never repeatedly against stale 500ms polls)
                        anchorPosMs += (freshDrift * 0.38f).toLong()
                    }
                }
                val rawEst = anchorPosMs + ((nowElapsedMs - anchorElapsedMs) * speed).toLong()
                // Guard against runaway extrapolation during prolonged buffering stalls
                val maxAhead = samplePosMs.longValue + (1_200f * speed).toLong()
                val clampedEst = rawEst.coerceIn(0L, maxOf(rawEst.coerceAtMost(maxAhead), samplePosMs.longValue))
                smoothPosMs.longValue = if (justSnapped) {
                    clampedEst
                } else {
                    max(smoothPosMs.longValue, clampedEst)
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
        val base = when {
            activeColors.isEmpty() -> listOf(Color(0xFFFF7A6B), Color(0xFFFFB86C))
            activeColors.size == 1 -> listOf(activeColors[0], activeColors[0])
            else -> activeColors
        }
        LyricsGradientEngine.buildEnrichedOklchStops(base, oledLift = true, subdivisionsPerSegment = 3)
    }
    val foilTiltState = rememberFoilTiltNormalized(
        enabled = config.gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && config.foilTiltReactive,
        active = isPlaying || syntheticLineProgress != null,
    )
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
                    val gradientMode = config.gradientMode
                    val gradSpeed = config.gradientSpeed
                    val gradSpread = config.gradientSpread
                    val specularIntensity = config.specularIntensity.coerceIn(0f, 0.65f)
                    val sungWordFade = config.sungWordFade.coerceIn(0f, 1f)
                    val useFoilTilt = gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && config.foilTiltReactive

                    // Effect-specific feather widths:
                    // - CLEAN_WORD_FILL (newlyrcis.md): Wipe = 0px razor-sharp, Glow = 0.70*em, ColorFade = 0.90*em
                    // - KARAOKE_GLOW_SWEEP: crisp 6dp Wipe (no longer forced to 22dp smear), 18dp Glow, 0.85*em ColorFade
                    val featherPx = if (!glowSweep) {
                        when (effect) {
                            LyricsWordEffect.WIPE,
                            LyricsWordEffect.INSTANT_SWAP -> 0f
                            LyricsWordEffect.GLOW -> fontSizePx * 0.70f
                            LyricsWordEffect.COLOR_FADE -> fontSizePx * 0.90f
                            else -> 2.dp.toPx()
                        }
                    } else {
                        when (effect) {
                            LyricsWordEffect.WIPE -> 6.dp.toPx()
                            LyricsWordEffect.INSTANT_SWAP -> 0f
                            LyricsWordEffect.COLOR_FADE -> fontSizePx * 0.85f
                            else -> 18.dp.toPx()
                        }
                    }
                    val glowRadiusPx = 11.dp.toPx()
                    val revealWindowMs = config.perWordRevealMs.coerceIn(50, 800).toFloat()
                    val wordCount = wordsSlice.size.coerceAtLeast(1)
                    val cachedLineBrush = angledLinearBrush(safeColors, canvasWidth, size.height, angleDeg)
                    val rowMeta = buildRowMeta(wordBoxes, safeColors, angleDeg)
                    val totalStreamWidthPx = rowMeta.lastOrNull()?.streamEndPx?.coerceAtLeast(1f) ?: canvasWidth
                    val dynamicShaders = if (
                        gradientMode == LyricsGradientMode.AURORA_DRIFT ||
                        gradientMode == LyricsGradientMode.BEAT_AMBIENT ||
                        gradientMode == LyricsGradientMode.IRIDESCENT_FOIL
                    ) {
                        LyricsGradientEngine.DynamicGradientShaders(
                            enrichedStops = safeColors,
                            totalStreamWidthPx = totalStreamWidthPx,
                            spread = gradSpread,
                        )
                    } else {
                        null
                    }
                    val wordProgressBuffer = FloatArray(wordCount)
                    val boxProgressBuffer = FloatArray(wordBoxes.size)

                    onDrawBehind {
                        val pos = positionMs()
                        val timeSec = pos / 1000f
                        val tiltNorm = if (useFoilTilt) foilTiltState.value else null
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
                                fontSizePx = fontSizePx,
                                featherPx = featherPx,
                                glowRadiusPx = glowRadiusPx,
                                glowSweep = glowSweep,
                                amplifiedGlow = effect == LyricsWordEffect.GLOW,
                                gradientMode = gradientMode,
                                dynamicShaders = dynamicShaders,
                                gradSpeed = gradSpeed,
                                specularIntensity = specularIntensity,
                                sungWordFade = sungWordFade,
                                timeSec = timeSec,
                                tiltNorm = tiltNorm,
                                unlitGrey = unlitGrey,
                            )
                            return@onDrawBehind
                        }

                        // CLEAN_WORD_FILL kinetic engine (newlyrcis.md): per-grapheme rolling 2-char bell +
                        // internal white-hot specular core flash (HarfBuzz-safe WordBox on complex scripts).
                        if (!glowSweep &&
                            (effect == LyricsWordEffect.BOUNCE ||
                                effect == LyricsWordEffect.PULSE ||
                                effect == LyricsWordEffect.WAVE)
                        ) {
                            drawCleanKineticEffects(
                                layout = layout,
                                rowMeta = rowMeta,
                                wordBoxes = wordBoxes,
                                boxProgress = boxProgressBuffer,
                                colors = safeColors,
                                fontSizePx = fontSizePx,
                                effect = effect,
                                gradientMode = gradientMode,
                                dynamicShaders = dynamicShaders,
                                gradSpeed = gradSpeed,
                                specularIntensity = specularIntensity,
                                sungWordFade = sungWordFade,
                                timeSec = timeSec,
                                tiltNorm = tiltNorm,
                                isPlaying = isPlaying,
                                hasComplexScript = hasComplexScript,
                                unlitGrey = unlitGrey,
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
                            fontSizePx = fontSizePx,
                            featherPx = featherPx,
                            glowRadiusPx = glowRadiusPx,
                            glowSweep = glowSweep,
                            effect = effect,
                            gradientMode = gradientMode,
                            dynamicShaders = dynamicShaders,
                            gradSpeed = gradSpeed,
                            specularIntensity = specularIntensity,
                            sungWordFade = sungWordFade,
                            timeSec = timeSec,
                            tiltNorm = tiltNorm,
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
    val base = if (c.alpha < 0.45f) NEUTRAL_UNLIT_GREY else c
    return base.copy(alpha = config.inactiveContrast.unlitAlpha.coerceIn(0.38f, 0.85f))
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
    val rowTop: Float,
    val rowMidY: Float,
    val rowHeight: Float,
    val clipTop: Float,
    val clipBottom: Float,
    val rtl: Boolean,
    val streamStartFrac: Float,
    val streamEndFrac: Float,
    val streamStartPx: Float,
    val streamEndPx: Float,
    val rowBrush: Brush,
    val rowAccentColor: Color,
) {
    /** Maps an X coordinate on this visual row into the continuous full-line stream fraction `[0, 1]`. */
    fun streamFractionForX(x: Float): Float {
        val w = (rowRight - rowLeft).coerceAtLeast(1f)
        val local = if (rtl) {
            ((rowRight - x) / w).coerceIn(0f, 1f)
        } else {
            ((x - rowLeft) / w).coerceIn(0f, 1f)
        }
        return (streamStartFrac + (streamEndFrac - streamStartFrac) * local).coerceIn(0f, 1f)
    }
}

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

/**
 * Builds visual row metadata with cumulative stream-spanning gradient slicing (`W_r / W_total`)
 * so multi-row wrapped lines form one unbroken OKLCH colour ribbon from Row 0 through the last row.
 */
private fun buildRowMeta(
    wordBoxes: List<WordBox>,
    colors: List<Color>,
    angleDeg: Float,
): List<VisualRowMeta> {
    if (wordBoxes.isEmpty()) return emptyList()
    data class RawRow(
        val startIdx: Int,
        val endIdx: Int,
        val rLeft: Float,
        val rRight: Float,
        val rTop: Float,
        val rBottom: Float,
    )
    val rawRows = ArrayList<RawRow>(4)
    var idx = 0
    var totalWidth = 0f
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
        val rTop = wordBoxes[idx].top
        val rBottom = wordBoxes[endIdx].bottom
        totalWidth += (rRight - rLeft).coerceAtLeast(1f)
        rawRows.add(RawRow(idx, endIdx, rLeft, rRight, rTop, rBottom))
        idx = endIdx + 1
    }

    val safeTotal = totalWidth.coerceAtLeast(1f)
    val rows = ArrayList<VisualRowMeta>(rawRows.size)
    var cumPx = 0f
    for (raw in rawRows) {
        val rowW = (raw.rRight - raw.rLeft).coerceAtLeast(1f)
        val g0 = (cumPx / safeTotal).coerceIn(0f, 1f)
        val g1 = ((cumPx + rowW) / safeTotal).coerceIn(g0, 1f)
        val rtl = wordBoxes[raw.startIdx].isRtl
        val brush = LyricsGradientEngine.buildStreamRowBrush(
            enrichedStops = colors,
            g0 = g0,
            g1 = g1,
            rowLeft = raw.rLeft,
            rowRight = raw.rRight,
            rowTop = raw.rTop,
            rowBottom = raw.rBottom,
            angleDeg = angleDeg,
            rtl = rtl,
        )
        rows.add(
            VisualRowMeta(
                startIdx = raw.startIdx,
                endIdx = raw.endIdx,
                rowLeft = raw.rLeft,
                rowRight = raw.rRight,
                rowTop = raw.rTop,
                rowMidY = (raw.rTop + raw.rBottom) * 0.5f,
                rowHeight = (raw.rBottom - raw.rTop).coerceAtLeast(16f),
                clipTop = wordBoxes[raw.startIdx].clipTop,
                clipBottom = wordBoxes[raw.endIdx].clipBottom,
                rtl = rtl,
                streamStartFrac = g0,
                streamEndFrac = g1,
                streamStartPx = cumPx,
                streamEndPx = cumPx + rowW,
                rowBrush = brush,
                rowAccentColor = LyricsGradientEngine.sampleStops(colors, (g0 + g1) * 0.5f),
            )
        )
        cumPx += rowW
    }
    return rows
}

private fun resolveActiveRowBrush(
    row: VisualRowMeta,
    gradientMode: LyricsGradientMode,
    dynamicShaders: LyricsGradientEngine.DynamicGradientShaders?,
    gradSpeed: Float,
    timeSec: Float,
): Brush {
    if (dynamicShaders == null) return row.rowBrush
    return when (gradientMode) {
        LyricsGradientMode.AURORA_DRIFT -> dynamicShaders.prepareAuroraForRow(
            rowLeft = row.rowLeft,
            rowRight = row.rowRight,
            rowStreamOffsetPx = row.streamStartPx,
            timeSec = timeSec,
            speed = gradSpeed,
            rtl = row.rtl,
        )
        LyricsGradientMode.BEAT_AMBIENT -> {
            val beatEnergy = (0.5f + 0.5f * sin(timeSec * 4.2f * gradSpeed)).pow(2)
            dynamicShaders.prepareBeatAmbientForRow(
                rowLeft = row.rowLeft,
                rowRight = row.rowRight,
                rowTop = row.rowTop,
                rowBottom = row.rowTop + row.rowHeight,
                rowStreamOffsetPx = row.streamStartPx,
                timeSec = timeSec,
                speed = gradSpeed,
                beatEnergy = beatEnergy,
                rtl = row.rtl,
            )
        }
        else -> row.rowBrush
    }
}

private fun DrawScope.drawContinuousSweep(
    layout: TextLayoutResult,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    boxProgress: FloatArray,
    colors: List<Color>,
    fontSizePx: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    amplifiedGlow: Boolean,
    gradientMode: LyricsGradientMode,
    dynamicShaders: LyricsGradientEngine.DynamicGradientShaders?,
    gradSpeed: Float,
    specularIntensity: Float,
    sungWordFade: Float,
    timeSec: Float,
    tiltNorm: Float?,
    unlitGrey: Color,
) {
    // Draw unlit upcoming baseline across the whole line first
    drawText(layout, color = unlitGrey, topLeft = Offset.Zero)

    // Smoothly release previous-word fade as the final word finishes so the completed line lights up evenly
    val lastBoxP = boxProgress.lastOrNull() ?: 0f
    val lineFinishLift = ((lastBoxP - 0.82f) / 0.18f).coerceIn(0f, 1f)
    val activeFade = sungWordFade * (1f - lineFinishLift)
    val dimRowAlpha = (1f - 0.65f * activeFade).coerceIn(0.25f, 1f)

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

        val activeBrush = resolveActiveRowBrush(row, gradientMode, dynamicShaders, gradSpeed, timeSec)
        val edgeStreamFrac = row.streamFractionForX(rowSweepX)
        val edgeColor = LyricsGradientEngine.sampleStops(colors, edgeStreamFrac)

        // Glyph-conforming Skia Shadow bloom strictly for CLEAN_WORD_FILL + GLOW (never Wipe/Pulse/Bounce!)
        val persistentGlyphShadow = if (!glowSweep && amplifiedGlow) {
            Shadow(
                color = row.rowAccentColor.copy(alpha = 0.42f),
                offset = Offset.Zero,
                blurRadius = 14f,
            )
        } else null

        if (rowComplete) {
            val rowAlpha = if (rIdx < rowMeta.lastIndex && activeFade > 0.01f) dimRowAlpha else 1f
            clipRect(row.rowLeft - 10f, row.clipTop, row.rowRight + 10f, row.clipBottom) {
                drawText(
                    textLayoutResult = layout,
                    brush = activeBrush,
                    alpha = rowAlpha,
                    shadow = persistentGlyphShadow,
                    topLeft = Offset.Zero,
                )
                if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                    val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                        rowLeft = row.rowLeft,
                        rowRight = row.rowRight,
                        rowTop = row.rowTop,
                        rowBottom = row.rowTop + row.rowHeight,
                        timeSec = timeSec,
                        speed = gradSpeed,
                        tiltNorm = tiltNorm,
                    )
                    drawText(textLayoutResult = layout, brush = foilBrush, alpha = rowAlpha, topLeft = Offset.Zero)
                }
            }
            continue
        }

        // Ambient oval aura ONLY for KARAOKE_GLOW_SWEEP (never in CLEAN_WORD_FILL!)
        if (glowSweep) {
            val auraAlpha = if (amplifiedGlow) 0.34f else 0.20f
            val auraRadius = (row.rowHeight * if (amplifiedGlow) 0.88f else 0.68f).coerceAtLeast(glowRadiusPx * 1.8f)
            val center = Offset(rowSweepX.coerceIn(row.rowLeft, row.rowRight), row.rowMidY)
            val auraBrush = Brush.radialGradient(
                colors = listOf(
                    edgeColor.copy(alpha = auraAlpha),
                    edgeColor.copy(alpha = auraAlpha * 0.32f),
                    edgeColor.copy(alpha = 0f),
                ),
                center = center,
                radius = auraRadius,
            )
            clipRect(left = -48f, top = row.clipTop - 2f, right = size.width + 48f, bottom = row.clipBottom) {
                scale(scaleX = 1.48f, scaleY = 0.68f, pivot = center) {
                    drawCircle(brush = auraBrush, radius = auraRadius, center = center)
                }
            }
        }

        val frontierGlyphShadow = if (!glowSweep && amplifiedGlow) {
            Shadow(
                color = edgeColor.copy(alpha = 0.85f),
                offset = Offset.Zero,
                blurRadius = 22f,
            )
        } else null

        if (!rtlRow) {
            // 1. Fully lit segment (for WIPE with featherPx == 0, clips razor-sharp right at rowSweepX!)
            val solidEnd = if (featherPx <= 0.5f) {
                rowSweepX.coerceAtLeast(row.rowLeft)
            } else {
                (rowSweepX - featherPx * 0.85f).coerceAtLeast(row.rowLeft)
            }
            if (solidEnd > row.rowLeft) {
                val activeWindowLeft = (rowSweepX - fontSizePx * 2.4f).coerceIn(row.rowLeft, solidEnd)
                if (activeFade > 0.01f && activeWindowLeft > row.rowLeft + 1f) {
                    // Already-sung previous text dimmed crisply behind active word window
                    clipRect(row.rowLeft - 10f, row.clipTop, activeWindowLeft, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            alpha = dimRowAlpha,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                    }
                    // Active word window stays at full 100% crisp brightness
                    clipRect(activeWindowLeft, row.clipTop, solidEnd, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                        if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                            val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                                rowLeft = row.rowLeft,
                                rowRight = row.rowRight,
                                rowTop = row.rowTop,
                                rowBottom = row.rowTop + row.rowHeight,
                                timeSec = timeSec,
                                speed = gradSpeed,
                                tiltNorm = tiltNorm,
                            )
                            drawText(textLayoutResult = layout, brush = foilBrush, topLeft = Offset.Zero)
                        }
                    }
                } else {
                    clipRect(row.rowLeft - 10f, row.clipTop, solidEnd, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                        if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                            val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                                rowLeft = row.rowLeft,
                                rowRight = row.rowRight,
                                rowTop = row.rowTop,
                                rowBottom = row.rowTop + row.rowHeight,
                                timeSec = timeSec,
                                speed = gradSpeed,
                                tiltNorm = tiltNorm,
                            )
                            drawText(textLayoutResult = layout, brush = foilBrush, topLeft = Offset.Zero)
                        }
                    }
                }
            }

            // 2. Chroma-pure feather strip (skipped when featherPx == 0 for razor-crisp Wipe)
            val featherEnd = (rowSweepX + featherPx * 0.25f).coerceAtMost(row.rowRight + 4f)
            if (featherPx > 0.5f && featherEnd > solidEnd + 0.5f) {
                val featherBrush = Brush.horizontalGradient(
                    colors = listOf(edgeColor, edgeColor.copy(alpha = 0f)),
                    startX = solidEnd,
                    endX = featherEnd,
                )
                clipRect(solidEnd, row.clipTop, featherEnd, row.clipBottom) {
                    drawText(
                        textLayoutResult = layout,
                        brush = featherBrush,
                        shadow = frontierGlyphShadow,
                        topLeft = Offset.Zero,
                    )
                }
            }

            // 3. Frontier contour glow flare right around playhead (CLEAN_WORD_FILL + GLOW only)
            if (frontierGlyphShadow != null) {
                val flareLeft = maxOf(row.rowLeft - 4f, rowSweepX - fontSizePx)
                val flareRight = minOf(solidEnd, rowSweepX + fontSizePx * 0.35f)
                if (flareRight > flareLeft + 0.5f) {
                    clipRect(flareLeft, row.clipTop, flareRight, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = frontierGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                    }
                }
            }

            // 4. Specular Prism optical core strictly INSIDE the lit letter strokes around playhead
            if (gradientMode == LyricsGradientMode.SPECULAR_PRISM && specularIntensity > 0.02f) {
                val prismLeft = maxOf(row.rowLeft, rowSweepX - fontSizePx * 1.25f)
                val prismRight = minOf(rowSweepX, row.rowRight)
                if (prismRight > prismLeft + 2f) {
                    val coolTrail = LyricsGradientEngine.shiftOklch(edgeColor, deltaHueDeg = -10f, deltaL = 0.06f)
                    val warmRim = LyricsGradientEngine.shiftOklch(edgeColor, deltaHueDeg = 12f, deltaL = 0.14f)
                    val coreWhite = Color.White.copy(alpha = (specularIntensity * 1.15f).coerceIn(0f, 0.78f))
                    val prismBrush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        0.32f to coolTrail.copy(alpha = specularIntensity * 0.55f),
                        0.72f to coreWhite,
                        0.92f to warmRim.copy(alpha = specularIntensity * 0.75f),
                        1.00f to Color.Transparent,
                        startX = prismLeft,
                        endX = prismRight,
                    )
                    clipRect(prismLeft, row.clipTop, prismRight, row.clipBottom) {
                        drawText(textLayoutResult = layout, brush = prismBrush, topLeft = Offset.Zero)
                    }
                }
            }
        } else {
            val solidStart = if (featherPx <= 0.5f) {
                rowSweepX.coerceAtMost(row.rowRight)
            } else {
                (rowSweepX + featherPx * 0.85f).coerceAtMost(row.rowRight)
            }
            if (row.rowRight > solidStart) {
                val activeWindowRight = (rowSweepX + fontSizePx * 2.4f).coerceIn(solidStart, row.rowRight)
                if (activeFade > 0.01f && row.rowRight > activeWindowRight + 1f) {
                    clipRect(activeWindowRight, row.clipTop, row.rowRight + 10f, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            alpha = dimRowAlpha,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                    }
                    clipRect(solidStart, row.clipTop, activeWindowRight, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                        if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                            val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                                rowLeft = row.rowLeft,
                                rowRight = row.rowRight,
                                rowTop = row.rowTop,
                                rowBottom = row.rowTop + row.rowHeight,
                                timeSec = timeSec,
                                speed = gradSpeed,
                                tiltNorm = tiltNorm,
                            )
                            drawText(textLayoutResult = layout, brush = foilBrush, topLeft = Offset.Zero)
                        }
                    }
                } else {
                    clipRect(solidStart, row.clipTop, row.rowRight + 10f, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = persistentGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                        if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                            val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                                rowLeft = row.rowLeft,
                                rowRight = row.rowRight,
                                rowTop = row.rowTop,
                                rowBottom = row.rowTop + row.rowHeight,
                                timeSec = timeSec,
                                speed = gradSpeed,
                                tiltNorm = tiltNorm,
                            )
                            drawText(textLayoutResult = layout, brush = foilBrush, topLeft = Offset.Zero)
                        }
                    }
                }
            }
            val featherStart = (rowSweepX - featherPx * 0.25f).coerceAtLeast(row.rowLeft - 4f)
            if (featherPx > 0.5f && solidStart > featherStart + 0.5f) {
                val featherBrush = Brush.horizontalGradient(
                    colors = listOf(edgeColor.copy(alpha = 0f), edgeColor),
                    startX = featherStart,
                    endX = solidStart,
                )
                clipRect(featherStart, row.clipTop, solidStart, row.clipBottom) {
                    drawText(
                        textLayoutResult = layout,
                        brush = featherBrush,
                        shadow = frontierGlyphShadow,
                        topLeft = Offset.Zero,
                    )
                }
            }
            if (frontierGlyphShadow != null) {
                val flareLeft = maxOf(solidStart, rowSweepX - fontSizePx * 0.35f)
                val flareRight = minOf(row.rowRight + 4f, rowSweepX + fontSizePx)
                if (flareRight > flareLeft + 0.5f) {
                    clipRect(flareLeft, row.clipTop, flareRight, row.clipBottom) {
                        drawText(
                            textLayoutResult = layout,
                            brush = activeBrush,
                            shadow = frontierGlyphShadow,
                            topLeft = Offset.Zero,
                        )
                    }
                }
            }
            if (gradientMode == LyricsGradientMode.SPECULAR_PRISM && specularIntensity > 0.02f) {
                val prismLeft = maxOf(rowSweepX, row.rowLeft)
                val prismRight = minOf(row.rowRight, rowSweepX + fontSizePx * 1.25f)
                if (prismRight > prismLeft + 2f) {
                    val coreWhite = Color.White.copy(alpha = (specularIntensity * 1.15f).coerceIn(0f, 0.78f))
                    val prismBrush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        0.28f to coreWhite,
                        1.00f to Color.Transparent,
                        startX = prismLeft,
                        endX = prismRight,
                    )
                    clipRect(prismLeft, row.clipTop, prismRight, row.clipBottom) {
                        drawText(textLayoutResult = layout, brush = prismBrush, topLeft = Offset.Zero)
                    }
                }
            }
        }
    }
}

/**
 * Clean Word Fill kinetic engine (`newlyrcis.md` Section 2.4):
 * - Zero external radial haze: light stays 100% inside the letter strokes.
 * - Latin / CJK: per-grapheme 2-char rolling bell with `+35%` (configurable) internal white-hot
 *   specular core flash, driven by real word-timed [boxProgress] so LRC/TTML sync is preserved.
 * - Complex scripts (Devanagari / Arabic / Bengali / Tamil / Thai): HarfBuzz-safe whole-word
 *   [WordBox] rendering with continuous stream OKLCH colour, internal specular flash, gentler
 *   amplitude, and exact `0f` motion on unsung words.
 */
private fun DrawScope.drawCleanKineticEffects(
    layout: TextLayoutResult,
    rowMeta: List<VisualRowMeta>,
    wordBoxes: List<WordBox>,
    boxProgress: FloatArray,
    colors: List<Color>,
    fontSizePx: Float,
    effect: LyricsWordEffect,
    gradientMode: LyricsGradientMode,
    dynamicShaders: LyricsGradientEngine.DynamicGradientShaders?,
    gradSpeed: Float,
    specularIntensity: Float,
    sungWordFade: Float,
    timeSec: Float,
    tiltNorm: Float?,
    isPlaying: Boolean,
    hasComplexScript: Boolean,
    unlitGrey: Color,
) {
    val effectiveSpecular = if (gradientMode == LyricsGradientMode.SPECULAR_PRISM) {
        (specularIntensity * 1.35f).coerceIn(0f, 0.72f)
    } else {
        specularIntensity
    }
    // Smoothly release previous-word dimming as the final word finishes so the completed line lights up evenly
    val lastBoxP = boxProgress.lastOrNull() ?: 0f
    val lineFinishLift = ((lastBoxP - 0.82f) / 0.18f).coerceIn(0f, 1f)
    val activeFade = sungWordFade * (1f - lineFinishLift)
    val wavePhase = ((timeSec % 2.0f) / 2.0f) * (2f * PI.toFloat())
    val baseAmpPx = fontSizePx * if (hasComplexScript) 0.12f else 0.18f

    fun rowForBox(box: WordBox): VisualRowMeta? =
        rowMeta.firstOrNull { box.visualLine == wordBoxes[it.startIdx].visualLine }

    // Complex scripts keep HarfBuzz whole-word shaping intact (never fracturing ligatures/matras)
    if (hasComplexScript) {
        val totalWords = wordBoxes.size.coerceAtLeast(1)
        val wordTailOvershoot = 1.15f
        var wordLead = 0f
        for (bIdx in wordBoxes.indices) {
            val p = boxProgress.getOrElse(bIdx) { 0f }
            val isLastBox = bIdx == wordBoxes.lastIndex
            val span = if (isLastBox) 1f + wordTailOvershoot else 1f
            if (p >= 1f) {
                wordLead = bIdx + span
            } else if (p > 0f) {
                wordLead = bIdx + p * span
                break
            } else {
                break
            }
        }
        val startRamp = (wordLead / 0.35f).coerceIn(0f, 1f)
        wordBoxes.forEachIndexed { bIdx, box ->
            val p = boxProgress.getOrElse(bIdx) { 0f }
            val row = rowForBox(box)
            val streamFrac = row?.streamFractionForX(box.centerX)
                ?: (bIdx.toFloat() / max(1, totalWords - 1))
            val gradColor = LyricsGradientEngine.sampleStops(colors, streamFrac)
            val delta = wordLead - bIdx
            val bellArg = ((delta + 0.35f) / 1.4f).coerceIn(0f, 1f)
            val bell = if (p > 0f && delta > -0.35f && delta < 1.15f) {
                sin(bellArg * PI.toFloat()).coerceIn(0f, 1f) * startRamp
            } else 0f

            var dy = 0f
            var wScale = 1f
            when (effect) {
                LyricsWordEffect.BOUNCE -> dy = -baseAmpPx * bell
                LyricsWordEffect.PULSE -> wScale = 1f + 0.14f * bell
                LyricsWordEffect.WAVE -> if (isPlaying && delta > 0f) {
                    val lit = delta.coerceIn(0f, 1f)
                    val settle = (1f - (delta / totalWords.toFloat()).coerceIn(0f, 1f))
                    dy = -baseAmpPx * sin(0.65f * bIdx + wavePhase) * lit * settle
                }
                else -> Unit
            }

            val litFrac = p.coerceIn(0f, 1f)
            val litColor = lerp(unlitGrey, gradColor, litFrac)
            val finalColor = if (bell > 0.01f && effectiveSpecular > 0.01f) {
                lerp(litColor, Color.White.copy(alpha = litColor.alpha), (effectiveSpecular * bell).coerceIn(0f, 0.72f))
            } else {
                litColor
            }
            val trailFactor = ((delta - 0.85f) / 0.9f).coerceIn(0f, 1f)
            val crispAlpha = (1f - 0.65f * activeFade * trailFactor).coerceIn(0.25f, 1f)
            val pivot = Offset(box.centerX, (box.top + box.bottom) * 0.5f)
            translate(0f, dy) {
                scale(wScale, wScale, pivot) {
                    clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                        if (p >= 0.99f && bell <= 0.01f && row != null) {
                            val activeBrush = resolveActiveRowBrush(row, gradientMode, dynamicShaders, gradSpeed, timeSec)
                            drawText(layout, brush = activeBrush, alpha = crispAlpha, topLeft = Offset.Zero)
                        } else {
                            drawText(layout, color = finalColor, alpha = crispAlpha, topLeft = Offset.Zero)
                        }
                    }
                }
            }
        }
        return
    }

    // Latin / CJK / Cyrillic: true per-grapheme rolling 2-char bell + internal white-hot specular core.
    // Zero outer blur: razor-crisp edges with user-controlled previous-word fade while line is in progress.
    var totalG = 0
    for (box in wordBoxes) totalG += box.chars.size.coerceAtLeast(1)
    val safeTotalG = totalG.coerceAtLeast(1)
    val tailOvershootG = 1.5f

    var leadG = 0f
    var runningG = 0
    for (bIdx in wordBoxes.indices) {
        val n = wordBoxes[bIdx].chars.size.coerceAtLeast(1)
        val p = boxProgress.getOrElse(bIdx) { 0f }
        val isLastBox = bIdx == wordBoxes.lastIndex
        val spanG = if (isLastBox) n.toFloat() + tailOvershootG else n.toFloat()
        if (p >= 1f) {
            leadG = runningG + spanG
        } else if (p > 0f) {
            leadG = runningG + p * spanG
            break
        } else {
            break
        }
        runningG += n
    }
    val startRamp = (leadG / 0.5f).coerceIn(0f, 1f)

    var globalG = 0
    wordBoxes.forEachIndexed { bIdx, box ->
        val p = boxProgress.getOrElse(bIdx) { 0f }
        val row = rowForBox(box)
        val chars = box.chars
        val wordCharCount = chars.size.coerceAtLeast(1)

        // Fast path: completely unlit word (never wobbles, 1 draw call)
        if (p <= 0f && leadG <= globalG - 0.5f) {
            clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
            }
            globalG += wordCharCount
            return@forEachIndexed
        }

        // Fast path: completely sung word past the bell (and not waving) -> crisp continuous stream brush
        if (effect != LyricsWordEffect.WAVE && p >= 1f && (leadG - (globalG + wordCharCount - 1)) >= 1.5f && row != null) {
            val activeBrush = resolveActiveRowBrush(row, gradientMode, dynamicShaders, gradSpeed, timeSec)
            val wordTrailDelta = leadG - (globalG + wordCharCount - 1).toFloat()
            val trailFactor = ((wordTrailDelta - 1.0f) / 2.2f).coerceIn(0f, 1f)
            val crispAlpha = (1f - 0.65f * activeFade * trailFactor).coerceIn(0.25f, 1f)
            clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                drawText(layout, brush = activeBrush, alpha = crispAlpha, topLeft = Offset.Zero)
                if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null) {
                    val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                        rowLeft = row.rowLeft,
                        rowRight = row.rowRight,
                        rowTop = row.rowTop,
                        rowBottom = row.rowTop + row.rowHeight,
                        timeSec = timeSec,
                        speed = gradSpeed,
                        tiltNorm = tiltNorm,
                    )
                    drawText(layout, brush = foilBrush, alpha = crispAlpha, topLeft = Offset.Zero)
                }
            }
            globalG += wordCharCount
            return@forEachIndexed
        }

        val wordYMid = (box.top + box.bottom) * 0.5f
        if (chars.isEmpty()) {
            val streamFrac = row?.streamFractionForX(box.centerX) ?: 0.5f
            val baseC = LyricsGradientEngine.sampleStops(colors, streamFrac)
            val lit = p.coerceIn(0f, 1f)
            val c = lerp(unlitGrey, baseC, lit)
            val trailFactor = ((leadG - globalG - 1.0f) / 2.2f).coerceIn(0f, 1f)
            val crispAlpha = (1f - 0.65f * activeFade * trailFactor).coerceIn(0.25f, 1f)
            clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                drawText(layout, color = c, alpha = crispAlpha, topLeft = Offset.Zero)
            }
            globalG += 1
            return@forEachIndexed
        }

        val driftOffset = if (gradientMode == LyricsGradientMode.AURORA_DRIFT) {
            (timeSec * 0.16f * gradSpeed) % 1f
        } else 0f

        for (cIdx in chars.indices) {
            val ch = chars[cIdx]
            val g = globalG + cIdx
            val delta = leadG - g.toFloat()
            val litFrac = delta.coerceIn(0f, 1f)
            val bellInput = ((delta + 0.5f) / 2.0f).coerceIn(0f, 1f)
            val bell = if (delta > -0.5f && delta < 1.5f) {
                sin(bellInput * PI.toFloat()).coerceIn(0f, 1f) * startRamp
            } else 0f

            var charDy = 0f
            var charScale = 1f
            when (effect) {
                LyricsWordEffect.BOUNCE -> charDy = -baseAmpPx * bell
                LyricsWordEffect.PULSE -> charScale = 1f + 0.20f * bell
                LyricsWordEffect.WAVE -> if (isPlaying && delta > 0f) {
                    val settle = 1f - (delta / safeTotalG.toFloat()).coerceIn(0f, 1f)
                    charDy = -baseAmpPx * sin(0.35f * g + wavePhase) * litFrac * settle
                }
                else -> Unit
            }

            val baseStreamFrac = row?.streamFractionForX(ch.centerX)
                ?: (g.toFloat() / max(1, safeTotalG - 1))
            val sampledFrac = if (driftOffset != 0f) {
                val shifted = (baseStreamFrac + driftOffset) % 2f
                if (shifted <= 1f) shifted else 2f - shifted
            } else baseStreamFrac
            val cGrad = LyricsGradientEngine.sampleStops(colors, sampledFrac)
            val cLit = lerp(unlitGrey, cGrad, litFrac)
            val cFinal = if (bell > 0.01f && effectiveSpecular > 0.01f) {
                lerp(cLit, Color.White.copy(alpha = cLit.alpha), (effectiveSpecular * bell).coerceIn(0f, 0.72f))
            } else {
                cLit
            }
            val trailFactor = ((delta - 1.0f) / 2.2f).coerceIn(0f, 1f)
            val crispAlpha = (1f - 0.65f * activeFade * trailFactor).coerceIn(0.25f, 1f)
            val pivot = Offset(ch.centerX, wordYMid)
            translate(0f, charDy) {
                scale(charScale, charScale, pivot) {
                    clipRect(ch.clipLeft, box.clipTop, ch.clipRight, box.clipBottom) {
                        drawText(layout, color = cFinal, alpha = crispAlpha, topLeft = Offset.Zero)
                    }
                }
            }
        }
        globalG += wordCharCount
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
    fontSizePx: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    effect: LyricsWordEffect,
    gradientMode: LyricsGradientMode,
    dynamicShaders: LyricsGradientEngine.DynamicGradientShaders?,
    gradSpeed: Float,
    specularIntensity: Float,
    sungWordFade: Float,
    timeSec: Float,
    tiltNorm: Float?,
    unlitGrey: Color,
    isPlaying: Boolean,
    positionMs: Long,
    hasComplexScript: Boolean,
) {
    val timeSecDouble = positionMs / 1000.0
    val lastBoxP = boxProgress.lastOrNull() ?: 0f
    val lineFinishLift = ((lastBoxP - 0.82f) / 0.18f).coerceIn(0f, 1f)
    val activeFade = sungWordFade * (1f - lineFinishLift)
    val activeBoxIdx = boxProgress.indexOfFirst { it > 0f && it < 1f }
    val activeBoxP = if (activeBoxIdx >= 0) boxProgress[activeBoxIdx].coerceIn(0f, 1f) else 0f

    fun rowForBox(box: WordBox): VisualRowMeta? =
        rowMeta.firstOrNull { box.visualLine == wordBoxes[it.startIdx].visualLine }

    wordBoxes.forEachIndexed { bIdx, box ->
        val p = boxProgress.getOrElse(bIdx) { 0f }
        val isSinging = p > 0f && p < 1f
        val isSung = p >= 1f
        val row = rowForBox(box)
        val rowLeft = row?.rowLeft ?: 0f
        val rowWidth = ((row?.rowRight ?: canvasWidth) - rowLeft).coerceAtLeast(1f)
        val activeRowBrush = if (row != null) {
            resolveActiveRowBrush(row, gradientMode, dynamicShaders, gradSpeed, timeSec)
        } else {
            lineBrush
        }
        val boxStreamFrac = row?.streamFractionForX(box.centerX)
            ?: ((box.centerX - rowLeft) / rowWidth).coerceIn(0f, 1f)
        val sungCrispAlpha = if (isSung && activeFade > 0.01f && activeBoxIdx > bIdx) {
            val distRamp = if (bIdx == activeBoxIdx - 1) activeBoxP else 1f
            (1f - 0.65f * activeFade * distRamp).coerceIn(0.25f, 1f)
        } else 1f

        if (effect == LyricsWordEffect.LETTER_BY_LETTER && box.chars.isNotEmpty()) {
            // Fast path: stationary unlit or completely sung words draw in a single clipped pass
            if (!isSinging) {
                clipRect(box.clipLeft, box.clipTop, box.clipRight, box.clipBottom) {
                    if (isSung) {
                        drawText(layout, brush = activeRowBrush, alpha = sungCrispAlpha, topLeft = Offset.Zero)
                        if (gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null && row != null) {
                            val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                                rowLeft = row.rowLeft,
                                rowRight = row.rowRight,
                                rowTop = row.rowTop,
                                rowBottom = row.rowTop + row.rowHeight,
                                timeSec = timeSec,
                                speed = gradSpeed,
                                tiltNorm = tiltNorm,
                            )
                            drawText(layout, brush = foilBrush, alpha = sungCrispAlpha, topLeft = Offset.Zero)
                        }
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
                    sin(charP.pow(0.62f) * PI.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val charDy = -0.15f * fontSizePx * lift
                val charScale = 1f + 0.10f * lift
                val chStreamFrac = row?.streamFractionForX(ch.centerX) ?: boxStreamFrac
                val charColor = LyricsGradientEngine.sampleStops(colors, chStreamFrac)
                val litCharColor = when {
                    charP <= 0f -> unlitGrey
                    charP >= 0.98f -> charColor
                    else -> lerp(unlitGrey, charColor, charP)
                }
                val drawColor = if (lift > 0.02f && specularIntensity > 0.01f) {
                    lerp(litCharColor, Color.White.copy(alpha = litCharColor.alpha), specularIntensity * 0.75f * lift)
                } else {
                    litCharColor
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

        val wordColor = LyricsGradientEngine.sampleStops(colors, boxStreamFrac)
        val sinWave = if (isSinging) sin(p * PI.toFloat()).coerceIn(0f, 1f) else 0f
        var dy = 0f
        var wordScale = 1f
        // Upgraded fluid organic motion curves for KARAOKE_GLOW_SWEEP (and shared fade/swap)
        when (effect) {
            LyricsWordEffect.BOUNCE -> if (isSinging) {
                val springArc = sin(p.pow(0.54f) * PI.toFloat()).coerceIn(0f, 1f)
                val settleRipple = if (p > 0.65f) sin(((p - 0.65f) / 0.35f) * PI.toFloat()) * 0.12f else 0f
                dy = -(0.20f * fontSizePx * springArc) + (0.04f * fontSizePx * settleRipple)
                wordScale = 1f + 0.095f * springArc
            }
            LyricsWordEffect.PULSE -> if (isSinging) {
                val swell = sin(p.pow(0.64f) * PI.toFloat()).coerceIn(0f, 1f)
                wordScale = 1f + 0.145f * swell
                dy = -0.04f * fontSizePx * swell
            }
            LyricsWordEffect.WAVE -> if (isPlaying) {
                // Smooth rolling ocean wave on active/sung words, exact 0f on unsung words
                val weight = if (isSinging) 1f else if (isSung) 0.48f else 0f
                if (weight > 0f) {
                    val ampPx = fontSizePx * if (hasComplexScript) 0.11f else 0.17f
                    val waveSin = sin(timeSecDouble * 3.8 - box.wordIndex * 0.62).toFloat()
                    dy = -ampPx * waveSin * weight
                    wordScale = 1f + (if (hasComplexScript) 0.024f else 0.042f) * ((waveSin + 1f) * 0.5f) * weight
                }
            }
            else -> Unit
        }

        val glowAlpha = if (glowSweep && isSinging) 0.28f * sinWave else 0f
        val glowRadius = if (glowSweep && isSinging) ((box.bottom - box.top) * 0.74f).coerceAtLeast(glowRadiusPx * 1.8f) else 0f
        val pivot = Offset(box.centerX, (box.top + box.bottom) * 0.5f)

        // Single-pass unified transform with continuous stream-sliced composite sweep brush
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
                activeBrush = wordCompositeSweepBrush(
                    box = box,
                    row = row,
                    unlitGrey = unlitGrey,
                    colors = colors,
                    rowLeft = rowLeft,
                    rowWidth = rowWidth,
                    progress = p,
                    featherPx = featherPx,
                    specularHighlight = if (glowSweep) specularIntensity * 0.55f * sinWave else 0f,
                ),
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
                                drawText(layout, brush = activeRowBrush, alpha = sungCrispAlpha, topLeft = Offset.Zero)
                            } else {
                                val fadeCol = lerp(unlitGrey, wordColor, p)
                                drawText(
                                    textLayoutResult = layout,
                                    color = fadeCol,
                                    topLeft = Offset.Zero
                                )
                            }
                        }
                        effect == LyricsWordEffect.INSTANT_SWAP -> {
                            if (p >= 0.04f) {
                                drawText(layout, brush = activeRowBrush, alpha = if (isSung) sungCrispAlpha else 1f, topLeft = Offset.Zero)
                            } else {
                                drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
                            }
                        }
                        else -> {
                            drawText(layout, brush = activeRowBrush, alpha = if (isSung) sungCrispAlpha else 1f, topLeft = Offset.Zero)
                        }
                    }
                    if (isSung && gradientMode == LyricsGradientMode.IRIDESCENT_FOIL && dynamicShaders != null && row != null) {
                        val foilBrush = dynamicShaders.prepareFoilGlintForRow(
                            rowLeft = row.rowLeft,
                            rowRight = row.rowRight,
                            rowTop = row.rowTop,
                            rowBottom = row.rowTop + row.rowHeight,
                            timeSec = timeSec,
                            speed = gradSpeed,
                            tiltNorm = tiltNorm,
                        )
                        drawText(layout, brush = foilBrush, alpha = sungCrispAlpha, topLeft = Offset.Zero)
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
    row: VisualRowMeta?,
    unlitGrey: Color,
    colors: List<Color>,
    rowLeft: Float,
    rowWidth: Float,
    progress: Float,
    featherPx: Float,
    specularHighlight: Float = 0f,
): Brush {
    val w = box.width.coerceAtLeast(1f)
    val rw = rowWidth.coerceAtLeast(1f)
    val p = progress.coerceIn(0f, 1f)
    val edge = (p * w).coerceIn(0f, w)
    fun sampleAt(x: Float): Color {
        val frac = row?.streamFractionForX(x) ?: ((x - rowLeft) / rw).coerceIn(0f, 1f)
        return LyricsGradientEngine.sampleStops(colors, frac)
    }
    val startColor = sampleAt(box.left)
    val endColor = sampleAt(box.right)
    val midBase = sampleAt(box.left + edge)
    val midColor = if (specularHighlight > 0.01f) {
        lerp(midBase, Color.White.copy(alpha = midBase.alpha), specularHighlight.coerceIn(0f, 0.6f))
    } else midBase
    val raw = if (box.isRtl) {
        val leftEdge = (w - edge).coerceIn(0f, w)
        val rtlBase = sampleAt(box.left + leftEdge)
        val rtlEdgeColor = if (specularHighlight > 0.01f) {
            lerp(rtlBase, Color.White.copy(alpha = rtlBase.alpha), specularHighlight.coerceIn(0f, 0.6f))
        } else rtlBase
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
