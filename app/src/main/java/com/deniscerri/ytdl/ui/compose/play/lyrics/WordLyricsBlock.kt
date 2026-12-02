package com.deniscerri.ytdl.ui.compose.play.lyrics

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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

/** Visual span for one word or wrapped word-fragment inside a laid-out line. */
private class WordBox(
    val wordIndex: Int,
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val isRtl: Boolean,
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
) {
    val localDensity = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 8)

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

    // Smooth hardware entrance animation when line focus switches (shared by In-App, AOD, Overlay, Preview)
    val enterAnim = remember { Animatable(if (applyLineEntrance && config.lineAnimation != LyricsLineAnimation.NONE) 0f else 1f) }
    LaunchedEffect(entranceKey, applyLineEntrance, config.lineAnimation, config.lineTransitionMs) {
        if (!applyLineEntrance || config.lineAnimation == LyricsLineAnimation.NONE || config.lineTransitionMs <= 0) {
            enterAnim.snapTo(1f)
        } else {
            enterAnim.snapTo(0f)
            enterAnim.animateTo(
                1f,
                animationSpec = tween(
                    durationMillis = config.lineTransitionMs.coerceIn(60, 1500),
                    easing = FastOutSlowInEasing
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
        BoxWithConstraints(modifier = modifier.fillMaxWidth().then(entranceModifier)) {
            val widthPx = constraints.maxWidth.coerceAtLeast(1)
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
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth().then(entranceModifier)) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1)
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
        val wordBoxes = remember(layout, displayText, wordsSlice) {
            buildWordBoxes(layout, displayText, wordsSlice)
        }
        val lineHeightDp = with(localDensity) { layout.size.height.toDp() }
        val lineEndFallback = remember(line, doc, lineIndex) {
            if (doc != null && lineIndex >= 0) doc.estimateLineSingingEndMs(lineIndex) else null
        }

        Spacer(
            modifier = Modifier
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
                                if (resolvedEnd != null && resolvedEnd > start && (effect == LyricsWordEffect.COLOR_FADE || effect == LyricsWordEffect.GLOW)) {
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

                        val progress = FloatArray(wordCount)
                        for (i in progress.indices) progress[i] = progressOf(i)

                        if (effect == LyricsWordEffect.WIPE || effect == LyricsWordEffect.GLOW) {
                            drawContinuousSweep(
                                layout = layout,
                                wordBoxes = wordBoxes,
                                progress = progress,
                                colors = safeColors,
                                canvasWidth = canvasWidth,
                                angleDeg = angleDeg,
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
                            wordBoxes = wordBoxes,
                            progress = progress,
                            colors = safeColors,
                            canvasWidth = canvasWidth,
                            angleDeg = angleDeg,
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
            val t = progress()
            alpha = 0.35f + 0.65f * t
        }
        LyricsLineAnimation.SLIDE_UP -> graphicsLayer {
            val t = progress()
            translationY = (1f - t) * 16.dp.toPx()
            alpha = 0.4f + 0.6f * t
        }
        LyricsLineAnimation.DROP -> graphicsLayer {
            val t = progress()
            translationY = -(1f - t) * 16.dp.toPx()
            alpha = 0.4f + 0.6f * t
        }
        LyricsLineAnimation.SCALE -> graphicsLayer {
            val t = progress()
            val s = 0.91f + 0.09f * t
            scaleX = s
            scaleY = s
            transformOrigin = origin
            alpha = 0.5f + 0.5f * t
        }
        LyricsLineAnimation.ZOOM_IN -> graphicsLayer {
            val t = progress()
            val s = 0.80f + 0.20f * t
            scaleX = s
            scaleY = s
            transformOrigin = origin
            alpha = 0.35f + 0.65f * t
        }
        LyricsLineAnimation.CASCADE -> graphicsLayer {
            val t = progress()
            translationY = (1f - t) * 12.dp.toPx()
            alpha = 0.35f + 0.65f * t
        }
        LyricsLineAnimation.WIPE -> clipToBounds().drawWithCache {
            onDrawWithContent {
                val t = progress()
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
                val t = progress()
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

private fun DrawScope.drawContinuousSweep(
    layout: TextLayoutResult,
    wordBoxes: List<WordBox>,
    progress: FloatArray,
    colors: List<Color>,
    canvasWidth: Float,
    angleDeg: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    amplifiedGlow: Boolean,
    unlitGrey: Color,
) {
    // Draw unlit upcoming baseline across the whole line first
    drawText(layout, color = unlitGrey, topLeft = Offset.Zero)

    // Group visual boxes by wrapped visual line (`top`) so multi-line lyrics sweep smoothly line by line
    var hotBox: WordBox? = null
    var hotProgress = 0f

    var idx = 0
    while (idx < wordBoxes.size) {
        val lineTop = wordBoxes[idx].top
        var lineEndIdx = idx
        while (lineEndIdx + 1 < wordBoxes.size && abs(wordBoxes[lineEndIdx + 1].top - lineTop) < 2f) {
            lineEndIdx++
        }

        // Sweep across this single visual row cleanly
        val firstBox = wordBoxes[idx]
        val rtlRow = firstBox.isRtl
        var rowLitAny = false
        var rowComplete = true
        var rowSweepX = if (rtlRow) firstBox.right else firstBox.left

        for (bIdx in idx..lineEndIdx) {
            val box = wordBoxes[bIdx]
            val p = progress.getOrElse(box.wordIndex) { 0f }
            if (p >= 1f) {
                rowLitAny = true
                rowSweepX = if (rtlRow) minOf(rowSweepX, box.left) else maxOf(rowSweepX, box.right)
            } else if (p > 0f) {
                rowLitAny = true
                rowComplete = false
                rowSweepX = if (rtlRow) box.right - box.width * p else box.left + box.width * p
                hotBox = box
                hotProgress = p
                break
            } else {
                rowComplete = false
                break
            }
        }

        if (rowLitAny) {
            val rowTop = (firstBox.top - 4f).coerceAtLeast(0f)
            val rowBottom = (wordBoxes[lineEndIdx].bottom + 4f).coerceAtMost(size.height)
            if (rowComplete) {
                clipRect(0f, rowTop, canvasWidth, rowBottom) {
                    drawText(
                        textLayoutResult = layout,
                        brush = angledLinearBrush(colors, canvasWidth, size.height, angleDeg),
                        topLeft = Offset.Zero
                    )
                }
            } else {
                clipRect(0f, rowTop, canvasWidth, rowBottom) {
                    drawText(
                        textLayoutResult = layout,
                        brush = sweepBrushRow(wordBoxes, idx, lineEndIdx, colors, canvasWidth, rowSweepX, featherPx, rtlRow),
                        topLeft = Offset.Zero
                    )
                }
            }
        }
        idx = lineEndIdx + 1
    }

    if (glowSweep && hotBox != null) {
        val box = hotBox
        drawTravellingGlow(
            layout = layout,
            box = box,
            wordProgress = hotProgress,
            color = sampleComposeGradient(colors, (box.centerX / canvasWidth).coerceIn(0f, 1f)),
            baseRadiusPx = glowRadiusPx,
            amplified = amplifiedGlow
        )
    }
}

private fun DrawScope.drawPerWordEffects(
    layout: TextLayoutResult,
    wordBoxes: List<WordBox>,
    progress: FloatArray,
    colors: List<Color>,
    canvasWidth: Float,
    angleDeg: Float,
    featherPx: Float,
    glowRadiusPx: Float,
    glowSweep: Boolean,
    effect: LyricsWordEffect,
    unlitGrey: Color,
    isPlaying: Boolean,
    positionMs: Long,
) {
    val movesWords = effect == LyricsWordEffect.BOUNCE ||
        effect == LyricsWordEffect.PULSE ||
        effect == LyricsWordEffect.WAVE

    if (!movesWords) {
        drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
    }

    val timeSec = positionMs / 1000.0
    val pad = 8.dp.toPx()

    wordBoxes.forEach { box ->
        val p = progress.getOrElse(box.wordIndex) { 0f }
        val isSinging = p > 0f && p < 1f
        val isSung = p >= 1f
        val wordColor = sampleComposeGradient(colors, (box.centerX / canvasWidth).coerceIn(0f, 1f))

        if (movesWords) {
            clipRect(box.left - pad, box.top - pad * 3f, box.right + pad, box.bottom + pad * 3f) {
                drawText(layout, color = unlitGrey, topLeft = Offset.Zero)
            }
        }
        if (!isSinging && !isSung) return@forEach

        val sinWave = if (isSinging) sin(p * PI.toFloat()) else 0f
        var dy = 0f
        var wordScale = 1f
        when (effect) {
            LyricsWordEffect.BOUNCE -> if (isSinging) {
                dy = -5.5f * density * sinWave.pow(0.75f)
                wordScale = 1f + 0.07f * sinWave
            }
            LyricsWordEffect.PULSE -> if (isSinging) {
                wordScale = 1f + 0.11f * sinWave
            }
            LyricsWordEffect.WAVE -> if (isPlaying) {
                val weight = if (isSinging) 1f else 0.52f
                val waveSin = sin(timeSec * 4.6 - box.wordIndex * 0.72).toFloat()
                dy = -5.0f * density * waveSin * weight
                wordScale = 1f + 0.03f * ((waveSin + 1f) * 0.5f) * weight
            }
            else -> Unit
        }

        val shadow = if (glowSweep && isSinging) {
            Shadow(
                color = wordColor.copy(alpha = 0.55f * sinWave),
                blurRadius = glowRadiusPx * sinWave
            )
        } else null

        val pivot = Offset(box.centerX, (box.top + box.bottom) * 0.5f)
        clipRect(box.left - pad, box.top - pad * 3f, box.right + pad, box.bottom + pad * 3f) {
            translate(0f, dy) {
                scale(wordScale, wordScale, pivot) {
                    when {
                        effect == LyricsWordEffect.COLOR_FADE -> {
                            val color = if (p >= 0.98f) wordColor else lerp(unlitGrey, wordColor, p)
                            drawText(layout, color = color, topLeft = Offset.Zero, shadow = shadow)
                        }
                        effect == LyricsWordEffect.INSTANT_SWAP -> {
                            if (p >= 0.04f) {
                                val fullBrush = angledLinearBrush(colors, canvasWidth, size.height, angleDeg)
                                drawText(layout, brush = fullBrush, topLeft = Offset.Zero, shadow = shadow)
                            }
                        }
                        isSung -> {
                            drawText(layout, color = wordColor, topLeft = Offset.Zero, shadow = shadow)
                        }
                        else -> {
                            drawText(
                                textLayoutResult = layout,
                                brush = wordSweepBrush(box, wordColor, p, featherPx),
                                topLeft = Offset.Zero,
                                shadow = shadow
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawTravellingGlow(
    layout: TextLayoutResult,
    box: WordBox,
    wordProgress: Float,
    color: Color,
    baseRadiusPx: Float,
    amplified: Boolean,
) {
    val sinWave = sin(wordProgress * PI.toFloat()).coerceIn(0f, 1f)
    if (sinWave <= 0.01f) return
    val radius = baseRadiusPx * sinWave * (if (amplified) 1.7f else 1f)
    if (radius <= 0.5f) return
    val pad = radius * 1.8f + box.width * 0.06f
    clipRect(box.left - pad, -pad, box.right + pad, size.height + pad) {
        drawText(
            textLayoutResult = layout,
            color = color.copy(alpha = 0.55f * sinWave),
            topLeft = Offset.Zero,
            shadow = Shadow(color = color, blurRadius = radius)
        )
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

private fun sweepBrushRow(
    wordBoxes: List<WordBox>,
    startIdx: Int,
    endIdx: Int,
    colors: List<Color>,
    width: Float,
    sweepX: Float,
    featherPx: Float,
    rtl: Boolean,
): Brush {
    val w = width.coerceAtLeast(1f)
    if (rtl) {
        val sweepFrac = (sweepX / w).coerceIn(0f, 1f)
        val raw = ArrayList<Pair<Float, Color>>(6)
        raw.add(0f to Color.Transparent)
        raw.add(((sweepX - featherPx) / w).coerceIn(0f, 1f) to Color.Transparent)
        raw.add(sweepFrac to sampleComposeGradient(colors, sweepFrac))
        for (i in startIdx..endIdx) {
            val box = wordBoxes[i]
            if (box.centerX > sweepX) {
                val frac = (box.centerX / w).coerceIn(0f, 1f)
                raw.add(frac to sampleComposeGradient(colors, frac))
            }
        }
        raw.add(1f to colors.last())
        raw.sortBy { it.first }
        return Brush.horizontalGradient(*normalizeStops(raw), startX = 0f, endX = w)
    }
    val sweepFraction = (sweepX / w).coerceIn(0f, 1f)
    val raw = ArrayList<Pair<Float, Color>>(endIdx - startIdx + 4)
    for (i in startIdx..endIdx) {
        val box = wordBoxes[i]
        if (box.centerX < sweepX) {
            val fraction = (box.centerX / w).coerceIn(0f, 1f)
            raw.add(fraction to sampleComposeGradient(colors, fraction))
        }
    }
    raw.add(sweepFraction to sampleComposeGradient(colors, sweepFraction))
    raw.add(((sweepX + featherPx) / w).coerceIn(0f, 1f) to Color.Transparent)
    raw.add(1f to Color.Transparent)
    return Brush.horizontalGradient(*normalizeStops(raw), startX = 0f, endX = w)
}

private fun wordSweepBrush(box: WordBox, color: Color, progress: Float, featherPx: Float): Brush {
    val w = box.width.coerceAtLeast(1f)
    val edge = (progress.coerceIn(0f, 1f) * w).coerceIn(0f, w)
    val raw = if (box.isRtl) {
        val leftEdge = (w - edge).coerceIn(0f, w)
        arrayListOf(
            0f to Color.Transparent,
            ((leftEdge - featherPx) / w).coerceIn(0f, 0.98f) to Color.Transparent,
            (leftEdge / w).coerceIn(0.02f, 1f) to color,
            1f to color
        )
    } else {
        arrayListOf(
            0f to color,
            (edge / w).coerceIn(0f, 0.98f) to color,
            ((edge + featherPx) / w).coerceIn(0.02f, 1f) to Color.Transparent,
            1f to Color.Transparent
        )
    }
    return Brush.horizontalGradient(*normalizeStops(raw), startX = box.left, endX = box.right)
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

/** Maps each [LyricsWord] directly to its exact visual line segment(s) inside [layout]. */
private fun buildWordBoxes(
    layout: TextLayoutResult,
    text: String,
    words: List<LyricsWord>,
): List<WordBox> {
    if (words.isEmpty() || text.isEmpty()) return emptyList()
    val length = text.length
    val lastIndex = (length - 1).coerceAtLeast(0)
    val out = ArrayList<WordBox>(words.size + 4)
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
            out.add(
                WordBox(
                    wordIndex = wordIndex,
                    left = minOf(a, b),
                    right = maxOf(a, b),
                    top = layout.getLineTop(visualLine),
                    bottom = layout.getLineBottom(visualLine),
                    isRtl = isRtl
                )
            )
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
