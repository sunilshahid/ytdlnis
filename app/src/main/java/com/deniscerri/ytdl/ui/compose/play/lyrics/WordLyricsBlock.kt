package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

val NEUTRAL_UNLIT_GREY = Color(0xFF8E8E93)

/**
 * Resolves (previousLine, currentLine, nextLine) for AOD and Floating Overlay cleanly,
 * skipping empty/duplicate adjacent entries so prev and next never show identical lines.
 */
fun resolveAdjacentDisplayLines(
    doc: LyricsDocument?,
    activeIndex: Int,
    fallbackTitle: String?,
): Triple<String, String, String> {
    if (doc == null || doc.lines.isEmpty()) {
        return Triple("", fallbackTitle?.takeIf { it.isNotBlank() } ?: "No lyrics", "")
    }
    if (activeIndex < 0) {
        val first = doc.lines.firstOrNull { it.text.isNotBlank() }?.text.orEmpty()
        return Triple("", fallbackTitle?.takeIf { it.isNotBlank() } ?: first, if (fallbackTitle.isNullOrBlank()) "" else first)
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
    return Triple(prev, curr.ifBlank { fallbackTitle.orEmpty() }, next)
}

/**
 * Shared 60 FPS word-by-word animated Compose lyric line used across Live Preview,
 * OLED AOD Lock Screen, and Floating Lyrics Overlay.
 *
 * Supports both Mode A ([LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP]) and Mode B
 * ([LyricsWordHighlightStyle.CLEAN_WORD_FILL]) plus all 8 [LyricsWordEffect] animations.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordSyncedActiveLine(
    line: LyricsLine?,
    lineIndex: Int,
    doc: LyricsDocument?,
    fallbackText: String,
    positionMs: Long,
    syntheticLineProgress: Float? = null,
    isPlaying: Boolean,
    config: LyricsThemeConfig,
    activeColors: List<Color>,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    modifier: Modifier = Modifier,
    unlitGrey: Color = NEUTRAL_UNLIT_GREY,
    maxWordsForPreview: Int = 24,
) {
    val density = LocalDensity.current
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
            doc != null && lineIndex >= 0 -> doc.approximateWordsForLine(lineIndex)
            else -> emptyList()
        }
    }
    val tokens = remember(resolvedWords, rawText) {
        val list = if (resolvedWords.isNotEmpty()) {
            resolvedWords.map { it.text }
        } else {
            rawText.split(Regex("\\s+")).filter { it.isNotEmpty() }
        }
        if (list.size > maxWordsForPreview) list.take(maxWordsForPreview) else list
    }

    val hAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> Alignment.Start
        LyricsAlignment.CENTER -> Alignment.CenterHorizontally
        LyricsAlignment.RIGHT -> Alignment.End
    }
    val textAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> TextAlign.Start
        LyricsAlignment.CENTER -> TextAlign.Center
        LyricsAlignment.RIGHT -> TextAlign.End
    }

    // Whole-line static path when synced timings are absent or WordEffect == NONE
    if (tokens.isEmpty() || config.wordEffect == LyricsWordEffect.NONE || (doc != null && !doc.isSynced && syntheticLineProgress == null)) {
        val fullBrush = Brush.horizontalGradient(safeColors)
        Text(
            text = rawText,
            style = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight(config.activeFontWeight),
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * config.lineHeightFactor).sp,
                letterSpacing = config.letterSpacingSp.sp,
                brush = fullBrush,
                shadow = if (config.wordHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP) {
                    Shadow(color = safeColors.first().copy(alpha = 0.45f), blurRadius = 14f)
                } else null
            ),
            textAlign = textAlign,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.fillMaxWidth()
        )
        return
    }

    val timeSec = (positionMs % 60_000L) / 1000f
    val lineProgressFallback = syntheticLineProgress ?: doc?.lineProgress(positionMs) ?: 1f

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy((fontSizeSp * 0.28f).dp, alignment = hAlign),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        val total = tokens.size.coerceAtLeast(1)
        tokens.forEachIndexed { idx, word ->
            val wordTiming = resolvedWords.getOrNull(idx)
            val progress: Float = when {
                syntheticLineProgress != null -> {
                    val s = idx.toFloat() / total
                    val e = (idx + 1f) / total
                    ((syntheticLineProgress - s) / (e - s).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                }
                doc != null && wordTiming?.startMs != null && wordTiming.endMs != null -> {
                    val startMs = wordTiming.startMs
                    val span = if (line?.hasWordTimings == true) {
                        (wordTiming.endMs - startMs).coerceAtLeast(1L)
                    } else {
                        max((wordTiming.endMs - startMs), config.perWordRevealMs.toLong())
                    }
                    doc.effectiveWordProgress(startMs, startMs + span, positionMs) ?: 0f
                }
                else -> {
                    val s = idx.toFloat() / total
                    val e = (idx + 1f) / total
                    ((lineProgressFallback - s) / (e - s).coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                }
            }

            val isSinging = progress > 0f && progress < 1f
            val isFullySung = progress >= 1f
            val sinWave = if (isSinging) sin(progress * PI).toFloat() else 0f

            // Map each word smoothly across the gradient spectrum for coherent multi-line gradient continuity
            val fracStart = idx.toFloat() / total
            val fracEnd = ((idx + 1f) / total).coerceAtMost(1f)
            val wordStartColor = sampleComposeGradient(safeColors, fracStart)
            val wordEndColor = sampleComposeGradient(safeColors, fracEnd)
            val wordBrush = Brush.horizontalGradient(listOf(wordStartColor, wordEndColor))

            var transY = 0f
            var wordScale = 1f
            when (config.wordEffect) {
                LyricsWordEffect.BOUNCE -> if (isSinging) {
                    transY = with(density) { (-5.5f * sinWave.pow(0.75f)).dp.toPx() }
                    wordScale = 1f + 0.07f * sinWave
                }
                LyricsWordEffect.PULSE -> if (isSinging) {
                    wordScale = 1f + 0.11f * sinWave
                }
                LyricsWordEffect.WAVE -> if (isPlaying) {
                    val waveWeight = if (isSinging) 1f else if (isFullySung) 0.52f else 0.16f
                    val waveSin = sin(timeSec * 4.6f - idx * 0.72f)
                    transY = with(density) { (-5.0f * waveSin * waveWeight).dp.toPx() }
                    wordScale = 1f + 0.03f * ((waveSin + 1f) * 0.5f) * waveWeight
                }
                else -> if (isSinging && config.wordHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP) {
                    transY = with(density) { (-1.2f * sinWave).dp.toPx() }
                }
            }

            val useGlow = config.wordEffect == LyricsWordEffect.GLOW ||
                config.wordHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP

            val shadowStyle = if (useGlow && (isSinging || isFullySung)) {
                val radius = when {
                    config.wordEffect == LyricsWordEffect.GLOW && isSinging -> 22f * sinWave
                    config.wordEffect == LyricsWordEffect.GLOW -> 10f
                    isSinging -> 14f * sinWave
                    else -> 6f
                }
                Shadow(color = wordStartColor.copy(alpha = 0.65f), blurRadius = radius)
            } else null

            val baseWordStyle = TextStyle(
                fontFamily = fontFamily,
                fontWeight = FontWeight(config.activeFontWeight),
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * config.lineHeightFactor).sp,
                letterSpacing = config.letterSpacingSp.sp,
            )

            Box(
                modifier = Modifier.graphicsLayer {
                    translationY = transY
                    scaleX = wordScale
                    scaleY = wordScale
                }
            ) {
                when (config.wordEffect) {
                    LyricsWordEffect.COLOR_FADE -> {
                        val lerped = lerp(unlitGrey, wordStartColor, progress)
                        val fadeStyle = if (progress >= 0.98f) {
                            baseWordStyle.copy(brush = wordBrush, shadow = shadowStyle)
                        } else {
                            baseWordStyle.copy(color = lerped, shadow = shadowStyle)
                        }
                        Text(
                            text = word,
                            style = fadeStyle,
                            maxLines = 1
                        )
                    }
                    LyricsWordEffect.INSTANT_SWAP -> {
                        val lit = progress >= 0.06f
                        val swapStyle = if (lit) {
                            baseWordStyle.copy(brush = wordBrush, shadow = shadowStyle)
                        } else {
                            baseWordStyle.copy(color = unlitGrey)
                        }
                        Text(
                            text = word,
                            style = swapStyle,
                            maxLines = 1
                        )
                    }
                    else -> {
                        // Neutral grey unlit base (always crisp & legible)
                        Text(
                            text = word,
                            style = baseWordStyle.copy(color = unlitGrey),
                            maxLines = 1
                        )
                        // Active sweep overlay (Mode A feathered glow sweep vs Mode B crisp razor fill)
                        if (isFullySung || isSinging) {
                            val featherPx = if (config.wordHighlightStyle == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP) {
                                with(density) { 22.dp.toPx() }
                            } else {
                                with(density) { 4.dp.toPx() }
                            }
                            Text(
                                text = word,
                                style = baseWordStyle.copy(
                                    brush = wordBrush,
                                    shadow = shadowStyle
                                ),
                                maxLines = 1,
                                modifier = Modifier
                                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                    .drawWithContent {
                                        if (isFullySung) {
                                            drawContent()
                                        } else {
                                            drawContent()
                                            val w = size.width.coerceAtLeast(1f)
                                            val edgeX = -featherPx + (w + featherPx) * progress
                                            val stop0 = (edgeX / w).coerceIn(0f, 0.99f)
                                            val stop1 = ((edgeX + featherPx) / w).coerceIn(stop0 + 0.005f, 1f)
                                            drawRect(
                                                brush = Brush.horizontalGradient(
                                                    0f to Color.Black,
                                                    stop0 to Color.Black,
                                                    stop1 to Color.Transparent,
                                                    1f to Color.Transparent
                                                ),
                                                blendMode = BlendMode.DstIn
                                            )
                                        }
                                    }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun sampleComposeGradient(colors: List<Color>, fraction: Float): Color {
    if (colors.isEmpty()) return Color.White
    if (colors.size == 1) return colors[0]
    val f = fraction.coerceIn(0f, 1f) * (colors.size - 1)
    val idx = f.toInt().coerceIn(0, colors.size - 2)
    val t = f - idx
    return lerp(colors[idx], colors[idx + 1], t)
}
