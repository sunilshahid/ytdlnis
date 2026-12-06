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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
    val peakLevels = remember { FloatArray(24) { 0.12f } }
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
                // Smooth gravity-decay peak holds for LED Peaks visualizer
                val fall = dt * 0.52f
                for (p in peakLevels.indices) {
                    val lvl = sampledLevels[p * sampledLevels.size / peakLevels.size]
                    peakLevels[p] = if (lvl >= peakLevels[p]) lvl else max(lvl, peakLevels[p] - fall)
                }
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
            strokePath = reusableStrokePath,
            timeSec = animTimeSec,
            peaks = peakLevels,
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
    val staticPeaks = remember {
        FloatArray(20) { idx -> (staticLevels[idx] + 0.14f).coerceAtMost(0.98f) }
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
            strokePath = strokePath,
            timeSec = 1.6f,
            peaks = staticPeaks,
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
    timeSec: Float = 0f,
    peaks: FloatArray? = null,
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
        VisualizerStyle.AURORA -> {
            // Three layered translucent northern-lights silk ribbons drifting with harmonic bass/mids
            val bands = 3
            val samples = 18
            val stepX = w / (samples - 1)
            for (b in 0 until bands) {
                fillPath.reset()
                strokePath.reset()
                val bandColor = sampleColor(colors, b.toFloat() / max(1, bands - 1))
                val phaseOffset = timeSec * (0.9f + b * 0.35f) + b * 1.7f
                val baseHeightFrac = 0.24f + b * 0.14f
                fillPath.moveTo(0f, h)
                var prevX = 0f
                var prevY = h
                for (i in 0 until samples) {
                    val frac = i.toFloat() / (samples - 1)
                    val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)]
                    val swell = 0.5f + 0.5f * sin(frac * 5.2f + phaseOffset)
                    val arch = sin(frac * PI.toFloat())
                    val px = i * stepX
                    val amp = (baseHeightFrac + 0.52f * lvl * (0.55f + 0.45f * swell)) * (0.45f + 0.55f * arch)
                    val py = (h - h * amp.coerceIn(0.08f, 0.94f))
                    if (i == 0) {
                        fillPath.lineTo(px, py)
                        strokePath.moveTo(px, py)
                    } else {
                        val cx = (prevX + px) * 0.5f
                        fillPath.cubicTo(cx, prevY, cx, py, px, py)
                        strokePath.cubicTo(cx, prevY, cx, py, px, py)
                    }
                    prevX = px
                    prevY = py
                }
                fillPath.lineTo(w, h)
                fillPath.close()
                drawPath(
                    path = fillPath,
                    color = bandColor.copy(alpha = (0.24f - b * 0.04f) * alphaScale)
                )
                drawPath(
                    path = strokePath,
                    color = bandColor.copy(alpha = (0.68f - b * 0.12f) * alphaScale),
                    style = Stroke(width = max(1.8f, 2.8f - b * 0.4f), cap = StrokeCap.Round)
                )
            }
        }
        VisualizerStyle.PULSE_RINGS -> {
            // Concentric expanding sonic sonar ripples radiating smoothly from center
            var avgEnergy = 0f
            for (v in levels) avgEnergy += v
            avgEnergy = (avgEnergy / levels.size.coerceAtLeast(1)).coerceIn(0.08f, 1f)
            val center = Offset(w * 0.5f, h * 0.52f)
            val maxR = min(w * 0.46f, h * 0.48f)
            val ringCount = 5
            for (r in 0 until ringCount) {
                val cycle = ((timeSec * 0.55f + r.toFloat() / ringCount) % 1.0f)
                val radius = max(3f, maxR * (0.14f + 0.86f * cycle) * (0.82f + 0.28f * avgEnergy))
                val fade = (1f - cycle) * sin(cycle * PI.toFloat()).coerceIn(0.15f, 1f)
                val ringColor = sampleColor(colors, cycle)
                drawCircle(
                    color = ringColor.copy(alpha = (0.78f * fade * alphaScale).coerceIn(0f, 1f)),
                    radius = radius,
                    center = center,
                    style = Stroke(width = max(1.8f, (4.2f - cycle * 2.4f) * (0.8f + avgEnergy * 0.5f)))
                )
            }
            // Luminous inner bass core
            val coreR = max(4f, maxR * (0.16f + 0.14f * avgEnergy))
            drawCircle(
                color = colors.first().copy(alpha = (0.45f * avgEnergy * alphaScale).coerceIn(0f, 1f)),
                radius = coreR,
                center = center
            )
        }
        VisualizerStyle.STARLIGHT -> {
            // Constellation of floating orbs drifting along twin harmonic orbits that swell on vocals
            val count = 22
            val stepX = w / (count + 1)
            for (i in 0 until count) {
                val frac = i.toFloat() / max(1, count - 1)
                val lvl = levels[i * levels.size / count].coerceIn(0.06f, 1f)
                val lane = if (i % 2 == 0) 1f else -1f
                val drift = sin(timeSec * (1.2f + (i % 4) * 0.25f) + i * 0.85f)
                val x = (i + 1) * stepX + cos(timeSec * 0.7f + i) * stepX * 0.22f
                val y = h * 0.50f + lane * h * (0.14f + 0.28f * lvl) * (0.55f + 0.45f * drift)
                val baseR = max(1.8f, min(w, h) * (0.022f + 0.036f * lvl))
                val starColor = sampleColor(colors, frac)
                // Soft outer halo
                drawCircle(
                    color = starColor.copy(alpha = (0.24f * lvl * alphaScale).coerceIn(0f, 1f)),
                    radius = baseR * 2.3f,
                    center = Offset(x, y.coerceIn(baseR, h - baseR))
                )
                // Bright orb core
                drawCircle(
                    color = starColor.copy(alpha = ((0.55f + 0.45f * lvl) * alphaScale).coerceIn(0f, 1f)),
                    radius = baseR,
                    center = Offset(x, y.coerceIn(baseR, h - baseR))
                )
            }
        }
        VisualizerStyle.LED_PEAKS -> {
            // Retro hi-fi segmented equalizer blocks with smooth gravity-falling peak caps
            val cols = min(24, levels.size)
            val rows = 9
            val cellW = w / cols
            val blockW = max(2.2f, cellW * 0.64f)
            val insetX = (cellW - blockW) * 0.5f
            val rowH = h / rows
            val blockH = max(2f, rowH * 0.62f)
            val corner = CornerRadius(2f, 2f)
            for (c in 0 until cols) {
                val lvl = levels[c * levels.size / cols].coerceIn(0.05f, 1f)
                val litRows = (lvl * rows).toInt().coerceIn(1, rows)
                val colColor = sampleColor(colors, c.toFloat() / max(1, cols - 1))
                val x = c * cellW + insetX
                for (r in 0 until litRows) {
                    val y = h - (r + 1) * rowH + (rowH - blockH) * 0.5f
                    val boost = 0.42f + 0.58f * (r.toFloat() / max(1, rows - 1))
                    drawRoundRect(
                        color = colColor.copy(alpha = (boost * alphaScale).coerceIn(0f, 1f)),
                        topLeft = Offset(x, y),
                        size = Size(blockW, blockH),
                        cornerRadius = corner
                    )
                }
                // Floating peak cap
                val peakVal = peaks?.getOrNull(c * peaks.size / cols) ?: (lvl + 0.12f).coerceAtMost(1f)
                val peakRow = (peakVal * rows).toInt().coerceIn(litRows, rows) - 1
                if (peakRow >= 0) {
                    val py = h - (peakRow + 1) * rowH + (rowH - blockH) * 0.5f
                    drawRoundRect(
                        color = Color.White.copy(alpha = (0.78f * alphaScale).coerceIn(0f, 1f)),
                        topLeft = Offset(x, py),
                        size = Size(blockW, max(2f, blockH * 0.55f)),
                        cornerRadius = corner
                    )
                }
            }
        }
        VisualizerStyle.SILK_WAVE -> {
            // Dual mirrored phase-shifted harmonic sine filaments weaving across the stage
            val strands = 2
            val samples = 24
            val stepX = w / (samples - 1)
            val midY = h * 0.50f
            for (s in 0 until strands) {
                strokePath.reset()
                val sign = if (s == 0) 1f else -1f
                val strandColor = if (s == 0) colors.first() else colors.last()
                val speed = if (s == 0) 2.2f else -1.8f
                var prevX = 0f
                var prevY = midY
                for (i in 0 until samples) {
                    val frac = i.toFloat() / (samples - 1)
                    val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)]
                    val envelope = sin(frac * PI.toFloat())
                    val osc = sin(frac * 9.5f + timeSec * speed + s * 1.6f)
                    val px = i * stepX
                    val py = midY + sign * osc * envelope * h * (0.14f + 0.34f * lvl)
                    if (i == 0) {
                        strokePath.moveTo(px, py)
                    } else {
                        val cx = (prevX + px) * 0.5f
                        strokePath.cubicTo(cx, prevY, cx, py, px, py)
                    }
                    prevX = px
                    prevY = py
                }
                // Soft wider outer ribbon
                drawPath(
                    path = strokePath,
                    color = strandColor.copy(alpha = (0.28f * alphaScale).coerceIn(0f, 1f)),
                    style = Stroke(width = 7.5f, cap = StrokeCap.Round)
                )
                // Crisp luminous inner filament
                drawPath(
                    path = strokePath,
                    color = strandColor.copy(alpha = (0.90f * alphaScale).coerceIn(0f, 1f)),
                    style = Stroke(width = 2.4f, cap = StrokeCap.Round)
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
