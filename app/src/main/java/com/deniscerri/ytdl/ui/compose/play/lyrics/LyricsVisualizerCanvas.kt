package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import com.deniscerri.ytdl.lyrics.theme.VisualizerStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 60 FPS Compose audio visualizer rendered behind lyrics (full screen, Live Preview, Overlay, AOD).
 * Renders all 6 styles matching the Dev_images reference: Bars, Mirror, Wave, Dots, Radial, Spectrum.
 */
@Composable
fun LyricsVisualizerCanvas(
    style: VisualizerStyle,
    colors: List<Int>,
    isPlaying: Boolean,
    enabled: Boolean,
    accurateMode: Boolean,
    batterySaverAware: Boolean,
    activeLineIndex: Int,
    playbackSpeed: Float = 1f,
    audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET,
    alphaScale: Float = 0.65f,
    modifier: Modifier = Modifier
) {
    if (!enabled) return
    val context = LocalContext.current
    val sampler = remember(context) { com.deniscerri.ytdl.ui.play.lyrics.AudioVisualizerSampler(context) }

    if (sampler.isBatterySaverActive(batterySaverAware)) return

    var frameTick by remember { mutableIntStateOf(0) }
    var linePulse by remember { mutableStateOf(0f) }

    LaunchedEffect(activeLineIndex) {
        if (activeLineIndex >= 0) linePulse = 1f
    }

    LaunchedEffect(enabled, accurateMode, audioSessionId, isPlaying) {
        sampler.updateAccurateBinding(enabled, accurateMode, audioSessionId, isPlaying)
    }

    DisposableEffect(sampler) {
        onDispose { sampler.releaseVisualizer() }
    }

    var animTimeSec by remember { mutableStateOf(0f) }
    val sampledLevels = remember { FloatArray(32) { 0.12f } }
    val reusableFillPath = remember { Path() }
    val reusableStrokePath = remember { Path() }

    LaunchedEffect(enabled, isPlaying, accurateMode, style, playbackSpeed) {
        var lastNs = 0L
        var pausedSettleSec = 0f
        while (true) {
            withFrameNanos { ns ->
                val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNs = ns
                animTimeSec += dt
                linePulse = max(0f, linePulse - dt * 2.2f)
                val latest = sampler.sampleLevels(
                    timeSec = animTimeSec,
                    isPlaying = isPlaying,
                    accurate = accurateMode,
                    activeLinePulse = linePulse,
                    playbackSpeed = playbackSpeed
                )
                val n = min(sampledLevels.size, latest.size)
                for (i in 0 until n) sampledLevels[i] = latest[i]
                frameTick++
                if (!isPlaying) {
                    pausedSettleSec += dt
                } else {
                    pausedSettleSec = 0f
                }
            }
            // Stop spinning the 60 FPS frame callback once bars settle while paused
            if (!isPlaying && pausedSettleSec >= 0.45f) break
        }
    }

    val safeColors = remember(colors) {
        val list = colors.map { Color(it) }
        when {
            list.isEmpty() -> listOf(Color(0xFFFF7A6B), Color(0xFFFFB86C))
            list.size == 1 -> listOf(list[0], list[0].copy(alpha = 0.65f))
            else -> list
        }
    }
    val cachedPalette = remember(safeColors, alphaScale) {
        VisualizerPaletteCache(safeColors, alphaScale)
    }

    // No CompositingStrategy.Offscreen FBO — draw bars/wave directly with pre-allocated alpha colors
    Canvas(modifier = modifier) {
        // Touch frameTick so Compose invalidates strictly once per display frame
        if (frameTick < 0) return@Canvas
        drawVisualizerFrame(
            style = style,
            levels = sampledLevels,
            colors = safeColors,
            alphaScale = alphaScale,
            palette = cachedPalette,
            fillPath = reusableFillPath,
            strokePath = reusableStrokePath
        )
    }
}

/**
 * Static / thumbnail preview of a visualizer style (used inside Settings Style selector strip).
 */
@Composable
fun VisualizerStylePreviewCanvas(
    style: VisualizerStyle,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val staticLevels = remember {
        FloatArray(20) { idx ->
            val x = idx / 19f
            val arch = sin(x * PI.toFloat())
            (0.18f + 0.72f * arch * (0.65f + 0.35f * sin(idx * 1.9f))).coerceIn(0.1f, 0.95f)
        }
    }
    val fillPath = remember { Path() }
    val strokePath = remember { Path() }
    val previewColors = remember(accentColor) { listOf(accentColor, accentColor.copy(alpha = 0.5f)) }
    val palette = remember(previewColors) { VisualizerPaletteCache(previewColors, 0.9f) }
    Canvas(modifier = modifier) {
        drawVisualizerFrame(
            style = style,
            levels = staticLevels,
            colors = previewColors,
            alphaScale = 0.9f,
            palette = palette,
            fillPath = fillPath,
            strokePath = strokePath
        )
    }
}

private class VisualizerPaletteCache(colors: List<Color>, alphaScale: Float) {
    val baseBrush: Brush = Brush.horizontalGradient(colors.map { it.copy(alpha = it.alpha * alphaScale) })
    val waveFillBrush: Brush = Brush.verticalGradient(
        listOf(
            colors.first().copy(alpha = 0.42f * alphaScale),
            colors.last().copy(alpha = 0.08f * alphaScale)
        )
    )
    val barColors32: Array<Color> = Array(32) { i ->
        sampleColor(colors, i.toFloat() / 31f).copy(alpha = 0.78f * alphaScale)
    }
    val barTipColors32: Array<Color> = Array(32) { i ->
        sampleColor(colors, i.toFloat() / 31f).copy(alpha = 0.34f * alphaScale)
    }
    val spectrumColors30: Array<Color> = Array(30) { i ->
        sampleColor(colors, i.toFloat() / 29f).copy(alpha = 0.85f * alphaScale)
    }
    val dotColors28: Array<Color> = Array(28) { i ->
        sampleColor(colors, i.toFloat() / 27f)
    }
    val radialColors36: Array<Color> = Array(36) { i ->
        sampleColor(colors, i.toFloat() / 36f)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVisualizerFrame(
    style: VisualizerStyle,
    levels: FloatArray,
    colors: List<Color>,
    alphaScale: Float,
    palette: VisualizerPaletteCache? = null,
    fillPath: Path = Path(),
    strokePath: Path = Path(),
) {
    val w = size.width
    val h = size.height
    if (w <= 2f || h <= 2f || levels.isEmpty()) return

    val baseBrush = palette?.baseBrush ?: Brush.horizontalGradient(colors.map { it.copy(alpha = it.alpha * alphaScale) })

    when (style) {
        VisualizerStyle.BARS -> {
            val count = min(32, levels.size)
            val cellW = w / count
            val barW = max(2f, cellW * 0.56f)
            val leftInset = (cellW - barW) * 0.5f
            val radius = CornerRadius(barW / 2f, barW / 2f)
            for (i in 0 until count) {
                val lvl = levels[i * levels.size / count].coerceIn(0.06f, 1f)
                val barH = max(barW * 1.4f, h * lvl * 0.94f)
                val x = i * cellW + leftInset
                val bodyColor = palette?.barColors32?.get(i)
                    ?: sampleColor(colors, i.toFloat() / max(1, count - 1)).copy(alpha = 0.78f * alphaScale)
                val tipColor = palette?.barTipColors32?.get(i)
                    ?: bodyColor.copy(alpha = 0.34f * alphaScale)
                drawRoundRect(
                    color = tipColor,
                    topLeft = Offset(x, h - barH),
                    size = Size(barW, barH),
                    cornerRadius = radius
                )
                val coreH = barH * 0.68f
                drawRoundRect(
                    color = bodyColor,
                    topLeft = Offset(x, h - coreH),
                    size = Size(barW, coreH),
                    cornerRadius = radius
                )
            }
        }
        VisualizerStyle.MIRROR -> {
            val count = min(32, levels.size)
            val cellW = w / count
            val barW = max(2f, cellW * 0.56f)
            val leftInset = (cellW - barW) * 0.5f
            val midY = h * 0.5f
            val radius = CornerRadius(barW / 2f, barW / 2f)
            for (i in 0 until count) {
                val lvl = levels[i * levels.size / count].coerceIn(0.08f, 1f)
                val halfH = max(barW * 0.6f, midY * lvl * 0.88f)
                val x = i * cellW + leftInset
                val bodyColor = palette?.barColors32?.get(i)
                    ?: sampleColor(colors, i.toFloat() / max(1, count - 1)).copy(alpha = 0.78f * alphaScale)
                val tipColor = palette?.barTipColors32?.get(i)
                    ?: bodyColor.copy(alpha = 0.34f * alphaScale)
                drawRoundRect(
                    color = tipColor,
                    topLeft = Offset(x, midY - halfH),
                    size = Size(barW, halfH * 2f),
                    cornerRadius = radius
                )
                val coreHalf = halfH * 0.60f
                drawRoundRect(
                    color = bodyColor,
                    topLeft = Offset(x, midY - coreHalf),
                    size = Size(barW, coreHalf * 2f),
                    cornerRadius = radius
                )
            }
        }
        VisualizerStyle.WAVE -> {
            fillPath.reset()
            strokePath.reset()
            val step = w / max(1, levels.size - 1)
            fillPath.moveTo(0f, h)
            for (idx in levels.indices) {
                val lvl = levels[idx]
                val px = idx * step
                val py = h - (h * 0.10f + h * 0.78f * lvl)
                if (idx == 0) {
                    fillPath.lineTo(px, py)
                    strokePath.moveTo(px, py)
                } else {
                    val prevLvl = levels[idx - 1]
                    val prevX = (idx - 1) * step
                    val prevY = h - (h * 0.10f + h * 0.78f * prevLvl)
                    val cx = (prevX + px) * 0.5f
                    fillPath.cubicTo(cx, prevY, cx, py, px, py)
                    strokePath.cubicTo(cx, prevY, cx, py, px, py)
                }
            }
            fillPath.lineTo(w, h)
            fillPath.close()
            drawPath(
                fillPath,
                brush = palette?.waveFillBrush ?: Brush.verticalGradient(
                    listOf(
                        colors.first().copy(alpha = 0.42f * alphaScale),
                        colors.last().copy(alpha = 0.08f * alphaScale)
                    )
                )
            )
            drawPath(strokePath, brush = baseBrush, style = Stroke(width = 2.6f, cap = StrokeCap.Round))
        }
        VisualizerStyle.DOTS -> {
            val cols = min(28, levels.size)
            val rows = 8
            val cellW = w / cols
            val cellH = h / rows
            val dotR = max(1.8f, min(cellW, cellH) * 0.28f)
            for (c in 0 until cols) {
                val lvl = levels[c * levels.size / cols].coerceIn(0.05f, 1f)
                val litRows = (lvl * rows).toInt().coerceIn(1, rows)
                val color = palette?.dotColors28?.get(c) ?: sampleColor(colors, c.toFloat() / max(1, cols - 1))
                for (r in 0 until litRows) {
                    val cy = h - (r + 0.5f) * cellH
                    val cx = (c + 0.5f) * cellW
                    val intensity = (0.30f + 0.70f * (1f - r.toFloat() / max(1, rows))) * alphaScale
                    drawCircle(color = color.copy(alpha = intensity.coerceIn(0f, 1f)), radius = dotR, center = Offset(cx, cy))
                }
            }
        }
        VisualizerStyle.RADIAL -> {
            val center = Offset(w * 0.5f, h * 0.5f)
            val innerR = min(w, h) * 0.20f
            val maxExt = min(w, h) * 0.28f
            val rayCount = 36
            for (i in 0 until rayCount) {
                val lvl = levels[i % levels.size].coerceIn(0.08f, 1f)
                val angle = (i.toFloat() / rayCount) * (2f * PI.toFloat())
                val len = innerR + maxExt * lvl
                val sx = center.x + cos(angle) * innerR
                val sy = center.y + sin(angle) * innerR
                val ex = center.x + cos(angle) * len
                val ey = center.y + sin(angle) * len
                val color = palette?.radialColors36?.get(i) ?: sampleColor(colors, i.toFloat() / rayCount)
                drawLine(
                    color = color.copy(alpha = (0.4f + 0.6f * lvl) * alphaScale),
                    start = Offset(sx, sy),
                    end = Offset(ex, ey),
                    strokeWidth = max(2f, min(w, h) * 0.015f),
                    cap = StrokeCap.Round
                )
            }
        }
        VisualizerStyle.SPECTRUM -> {
            val count = min(30, levels.size)
            val gap = w / count
            val lineW = max(1.6f, gap * 0.22f)
            val nodeR = max(2.6f, lineW * 1.45f)
            for (i in 0 until count) {
                val lvl = levels[i * levels.size / count].coerceIn(0.06f, 1f)
                val x = (i + 0.5f) * gap
                val topY = h - max(nodeR * 2f, h * lvl * 0.88f)
                val color = palette?.spectrumColors30?.get(i)
                    ?: sampleColor(colors, i.toFloat() / max(1, count - 1)).copy(alpha = 0.85f * alphaScale)
                drawLine(
                    color = color.copy(alpha = color.alpha * 0.72f),
                    start = Offset(x, h),
                    end = Offset(x, topY),
                    strokeWidth = lineW,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = color,
                    radius = nodeR,
                    center = Offset(x, topY)
                )
            }
        }
    }
}

private fun sampleColor(colors: List<Color>, fraction: Float): Color {
    if (colors.isEmpty()) return Color.White
    if (colors.size == 1) return colors[0]
    val f = fraction.coerceIn(0f, 1f) * (colors.size - 1)
    val idx = f.toInt().coerceIn(0, colors.size - 2)
    val t = f - idx
    val a = colors[idx]
    val b = colors[idx + 1]
    return Color(
        red = a.red + (b.red - a.red) * t,
        green = a.green + (b.green - a.green) * t,
        blue = a.blue + (b.blue - a.blue) * t,
        alpha = a.alpha + (b.alpha - a.alpha) * t
    )
}
