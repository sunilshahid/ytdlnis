package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * LyricGlow-inspired loading / no-lyrics stage shared cleanly across In-App, AOD, and Floating Overlay.
 * Displays the track title (in active theme colors) & artist, plus optional seeded ambient visuals
 * when [showAmbientAnimation] (`visualizerShowNoLyricsAnim`) is enabled.
 */
@Composable
fun NoLyricsStage(
    title: String,
    artist: String,
    isLoading: Boolean,
    isNothingPlaying: Boolean,
    showAmbientAnimation: Boolean,
    isPlaying: Boolean,
    config: LyricsThemeConfig,
    artColors: List<Int>?,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showActionButtons: Boolean = false,
    onSearchClick: (() -> Unit)? = null,
    onImportClick: (() -> Unit)? = null,
) {
    val activeColors = remember(config, artColors) {
        config.resolvedGradientColors(artColors).map { Color(it) }
    }
    val accent = remember(activeColors) { activeColors.firstOrNull() ?: Color(0xFFFF7A6B) }
    val secondaryText = remember(config.inactiveColorArgb) {
        val raw = Color(config.inactiveColorArgb)
        if (raw.alpha < 0.35f) NEUTRAL_UNLIT_GREY else raw
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 14.dp else 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (title.isNotBlank()) {
            Text(
                text = title,
                style = TextStyle(
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 18.sp else 23.sp,
                    brush = angledLinearBrush(activeColors, 600f, 80f, config.resolvedAngleDeg())
                ),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (artist.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = artist,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = fontFamily,
                fontSize = if (compact) 13.sp else 15.sp,
                color = secondaryText.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(if (compact) 10.dp else 18.dp))

        when {
            isLoading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(if (compact) 16.dp else 20.dp),
                        strokeWidth = 2.dp,
                        color = accent
                    )
                    Text(
                        text = "Finding lyrics…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
            }

            isNothingPlaying -> {
                Text(
                    text = stringResource(R.string.lyrics_sheet_nothing_playing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center
                )
            }

            showAmbientAnimation -> {
                val seed = (title + artist).hashCode()
                SeededAmbientNoLyricsAnimation(
                    seed = seed,
                    accent = accent,
                    secondary = activeColors.lastOrNull() ?: accent,
                    isPlaying = isPlaying,
                    compact = compact
                )
                Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
                Text(
                    text = "No lyrics available",
                    style = MaterialTheme.typography.labelMedium,
                    color = secondaryText.copy(alpha = 0.62f)
                )
            }

            else -> {
                Text(
                    text = "No lyrics available",
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryText.copy(alpha = 0.72f),
                    textAlign = TextAlign.Center
                )
            }
        }

        if (showActionButtons && !isLoading && onSearchClick != null && onImportClick != null) {
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onSearchClick) {
                    Text(stringResource(R.string.lyrics_search_online))
                }
                OutlinedButton(onClick = onImportClick) {
                    Text(stringResource(R.string.lyrics_import_file))
                }
            }
        }
    }
}

/**
 * 5 deterministic seeded ambient visuals matching the clean empty-lyrics aesthetic
 * (floating notes, rotating disc, sonar rings, ocean wave, or breathing bars).
 */
@Composable
private fun SeededAmbientNoLyricsAnimation(
    seed: Int,
    accent: Color,
    secondary: Color,
    isPlaying: Boolean,
    compact: Boolean,
) {
    val variant = ((seed % 5) + 5) % 5
    var tSec by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPlaying, variant) {
        if (!isPlaying) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                tSec += dt
            }
        }
    }

    val boxHeight = if (compact) 36.dp else 56.dp

    when (variant) {
        0 -> {
            //Variant 0: Triple bouncing music note icons
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(boxHeight)
            ) {
                for (i in 0..2) {
                    val phase = sin(tSec * 2.8f + i * 1.1f)
                    Icon(
                        painter = painterResource(R.drawable.ic_lyrics),
                        contentDescription = null,
                        tint = accent.copy(alpha = (0.45f + 0.45f * ((phase + 1f) * 0.5f)).coerceIn(0.25f, 1f)),
                        modifier = Modifier
                            .size(if (compact) 20.dp else 28.dp)
                            .graphicsLayer {
                                translationY = -phase * 5.dp.toPx()
                                val s = 0.92f + 0.14f * ((phase + 1f) * 0.5f)
                                scaleX = s
                                scaleY = s
                            }
                    )
                }
            }
        }

        1 -> {
            // Variant 1: Minimalist slowly rotating vinyl rings
            val sizeDp = if (compact) 34.dp else 50.dp
            Canvas(
                modifier = Modifier
                    .size(sizeDp)
                    .graphicsLayer { rotationZ = (tSec * 28f) % 360f }
            ) {
                val rOuter = min(size.width, size.height) * 0.46f
                drawCircle(accent.copy(alpha = 0.28f), radius = rOuter, style = Stroke(2.dp.toPx()))
                drawCircle(secondary.copy(alpha = 0.50f), radius = rOuter * 0.65f, style = Stroke(1.5.dp.toPx()))
                drawCircle(accent.copy(alpha = 0.85f), radius = rOuter * 0.22f)
                val arcAngle = 0.7f
                drawLine(
                    color = accent.copy(alpha = 0.9f),
                    start = Offset(center.x + cos(arcAngle) * rOuter * 0.42f, center.y + sin(arcAngle) * rOuter * 0.42f),
                    end = Offset(center.x + cos(arcAngle) * rOuter * 0.88f, center.y + sin(arcAngle) * rOuter * 0.88f),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        2 -> {
            // Variant 2: Concentric sonar pulse rings
            val sizeDp = if (compact) 38.dp else 54.dp
            Canvas(modifier = Modifier.size(sizeDp)) {
                val maxR = min(size.width, size.height) * 0.48f
                for (i in 0..2) {
                    val p = ((tSec * 0.45f + i * 0.33f) % 1f)
                    val radius = maxR * (0.22f + 0.78f * p)
                    drawCircle(
                        color = accent.copy(alpha = (1f - p) * 0.65f),
                        radius = radius,
                        style = Stroke(2.dp.toPx())
                    )
                }
                drawCircle(color = accent, radius = maxR * 0.16f)
            }
        }

        3 -> {
            // Variant 3: Gentle dual-harmonic ocean sine wave
            val wavePath = remember { Path() }
            Canvas(modifier = Modifier.size(width = if (compact) 74.dp else 108.dp, height = boxHeight)) {
                val w = size.width
                val h = size.height
                val midY = h * 0.5f
                wavePath.reset()
                val steps = 28
                for (i in 0..steps) {
                    val f = i.toFloat() / steps
                    val x = w * f
                    val env = sin(f * PI.toFloat())
                    val y = midY + sin(f * 8f - tSec * 3.8f) * (h * 0.34f) * env
                    if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                }
                drawPath(
                    wavePath,
                    color = accent.copy(alpha = 0.85f),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        else -> {
            // Variant 4: 5 balanced breathing pills
            Canvas(modifier = Modifier.size(width = if (compact) 58.dp else 78.dp, height = boxHeight)) {
                val count = 5
                val cellW = size.width / count
                val barW = cellW * 0.48f
                val inset = (cellW - barW) * 0.5f
                for (i in 0 until count) {
                    val wave = 0.3f + 0.7f * abs(sin(tSec * 2.9f + i * 0.65f))
                    val barH = size.height * (0.24f + 0.68f * wave)
                    val top = (size.height - barH) * 0.5f
                    drawRoundRect(
                        color = if (i % 2 == 0) accent.copy(alpha = 0.85f) else secondary.copy(alpha = 0.75f),
                        topLeft = Offset(i * cellW + inset, top),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
                    )
                }
            }
        }
    }
}
