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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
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
            linePulse = linePulse,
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
    linePulse: Float = 0f,
) {
    val w = size.width
    val h = size.height
    if (w <= 10f || h <= 10f || levels.isEmpty()) return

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
            // 3-layer parallax starfield: background dust + mid glowing stars + 6 hero flare stars,
            // organic golden-ratio distribution, constellation threads, and occasional shooting star.
            var avgEnergy = 0f
            for (v in levels) avgEnergy += v
            avgEnergy = (avgEnergy / levels.size.coerceAtLeast(1)).coerceIn(0.08f, 1f)

            // Layer 1: Tiny twinkling background dust (22 stars)
            for (i in 0 until 22) {
                val gx = ((i * 0.6180339f + 0.13f) % 1f)
                val gyBase = ((i * 0.381966f + 0.27f) % 1f)
                val yNorm = ((gyBase - timeSec * (0.012f + (i % 3) * 0.004f)) % 1f + 1f) % 1f
                val twinkle = 0.45f + 0.55f * sin(timeSec * (1.8f + (i % 5) * 0.45f) + i * 1.7f)
                val x = w * (0.03f + 0.94f * gx)
                val y = h * (0.06f + 0.88f * yNorm)
                val dustR = max(1.0f, min(w, h) * 0.011f)
                val dustColor = sampleColor(colors, gx)
                drawCircle(
                    color = dustColor.copy(alpha = (0.35f * twinkle * alphaScale).coerceIn(0f, 1f)),
                    radius = dustR,
                    center = Offset(x, y)
                )
            }

            // Layer 2 & 3: Mid-field glowing stars (12) + Hero 4-point flare stars (6)
            val nodeCount = 18
            val xs = FloatArray(nodeCount)
            val ys = FloatArray(nodeCount)
            val lvls = FloatArray(nodeCount)
            val starCols = Array(nodeCount) { Color.White }

            for (i in 0 until nodeCount) {
                val fracX = ((i * 0.6180339f + 0.07f) % 1f)
                val baseY = ((i * 0.7548777f + 0.19f) % 1f)
                val speed = if (i < 6) 0.022f else 0.016f
                val driftY = ((baseY - timeSec * speed) % 1f + 1f) % 1f
                val swayX = sin(timeSec * (0.7f + (i % 4) * 0.2f) + i * 1.3f) * (w * 0.018f)
                val lvl = levels[i * levels.size / nodeCount].coerceIn(0.08f, 1f)
                val x = (w * (0.05f + 0.90f * fracX) + swayX).coerceIn(4f, max(4f, w - 4f))
                val y = (h * (0.10f + 0.80f * driftY) - lvl * h * 0.06f).coerceIn(4f, max(4f, h - 4f))
                xs[i] = x
                ys[i] = y
                lvls[i] = lvl
                starCols[i] = sampleColor(colors, fracX)
            }

            // Subtle constellation hairline threads connecting nearby bright stars
            val maxLinkDist = min(w * 0.24f, max(h * 1.15f, 90f))
            val threadAlphaScale = (0.08f + 0.14f * avgEnergy) * alphaScale
            for (i in 0 until nodeCount) {
                for (j in i + 1 until nodeCount) {
                    val dist = hypot(xs[i] - xs[j], ys[i] - ys[j])
                    if (dist < maxLinkDist) {
                        val proximity = 1f - (dist / maxLinkDist)
                        val a = (threadAlphaScale * proximity * ((lvls[i] + lvls[j]) * 0.5f + 0.35f)).coerceIn(0f, 0.28f)
                        if (a > 0.015f) {
                            drawLine(
                                color = starCols[i].copy(alpha = a),
                                start = Offset(xs[i], ys[i]),
                                end = Offset(xs[j], ys[j]),
                                strokeWidth = 1.0f,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }

            // Draw mid-field & hero stars
            for (i in 0 until nodeCount) {
                val isHero = i < 6
                val lvl = lvls[i]
                val pos = Offset(xs[i], ys[i])
                val col = starCols[i]
                val coreR = max(
                    if (isHero) 2.2f else 1.5f,
                    min(w, h) * (if (isHero) 0.024f + 0.026f * lvl else 0.015f + 0.018f * lvl)
                )
                val haloR = coreR * (if (isHero) 3.2f else 2.2f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            col.copy(alpha = (0.34f * lvl * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = 0f),
                        ),
                        center = pos,
                        radius = haloR,
                    ),
                    radius = haloR,
                    center = pos
                )
                // Hero 4-point cross sparkle flares blooming on vocal peaks
                if (isHero) {
                    val flareLen = coreR * (2.6f + 3.4f * lvl)
                    val flareAlpha = ((0.38f + 0.58f * lvl) * alphaScale).coerceIn(0f, 1f)
                    drawLine(
                        color = Color.White.copy(alpha = flareAlpha * 0.85f),
                        start = Offset(pos.x - flareLen, pos.y),
                        end = Offset(pos.x + flareLen, pos.y),
                        strokeWidth = max(1.0f, coreR * 0.35f),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = Color.White.copy(alpha = flareAlpha * 0.85f),
                        start = Offset(pos.x, pos.y - flareLen),
                        end = Offset(pos.x, pos.y + flareLen),
                        strokeWidth = max(1.0f, coreR * 0.35f),
                        cap = StrokeCap.Round
                    )
                }
                drawCircle(
                    color = col.copy(alpha = ((0.62f + 0.38f * lvl) * alphaScale).coerceIn(0f, 1f)),
                    radius = coreR,
                    center = pos
                )
                if (isHero) {
                    drawCircle(
                        color = Color.White.copy(alpha = (0.88f * alphaScale).coerceIn(0f, 1f)),
                        radius = coreR * 0.45f,
                        center = pos
                    )
                }
            }

            // Soft diagonal shooting star triggered on strong beats / periodic cycle
            val cometCycle = (timeSec * 0.22f) % 1f
            val cometActive = cometCycle < 0.24f || linePulse > 0.35f
            if (cometActive) {
                val t = if (linePulse > 0.35f) (1f - linePulse).coerceIn(0f, 1f) else (cometCycle / 0.24f)
                val fade = sin(t * PI.toFloat()).coerceIn(0f, 1f)
                val startX = w * (0.14f + 0.58f * t)
                val startY = h * (0.12f + 0.46f * t)
                val tailLen = min(w * 0.16f, max(h * 0.65f, 36f))
                val tailEnd = Offset(startX - tailLen, startY - tailLen * 0.42f)
                val head = Offset(startX, startY)
                drawLine(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0f),
                            colors.first().copy(alpha = (0.55f * fade * alphaScale).coerceIn(0f, 1f)),
                            Color.White.copy(alpha = (0.92f * fade * alphaScale).coerceIn(0f, 1f)),
                        ),
                        start = tailEnd,
                        end = head
                    ),
                    start = tailEnd,
                    end = head,
                    strokeWidth = 2.0f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = Color.White.copy(alpha = (0.95f * fade * alphaScale).coerceIn(0f, 1f)),
                    radius = 2.4f,
                    center = head
                )
            }
        }
        VisualizerStyle.LIQUID_BEADS -> {
            // "Tide Pearls": Twin translucent water ribbons + luminous crest foam hairline +
            // glowing surface pearls riding exact wave surface coordinates + underwater shimmer
            // reflections + splash micro-beads lifting off energetic crests.
            val samples = 18
            val stepX = w / (samples - 1)
            val backColor = colors.last()
            val frontColor = colors.first()

            // 1. Deeper, slower translucent back-tide ribbon
            fillPath.reset()
            strokePath.reset()
            fillPath.moveTo(0f, h)
            var bPrevX = 0f
            var bPrevY = h
            for (i in 0 until samples) {
                val frac = i.toFloat() / (samples - 1)
                val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)]
                val wave = sin(frac * 5.2f + timeSec * 1.05f + 1.4f) * 0.5f + 0.5f
                val arch = 0.55f + 0.45f * sin(frac * PI.toFloat())
                val amp = (0.26f + 0.40f * lvl * (0.5f + 0.5f * wave)) * arch
                val px = i * stepX
                val py = h - h * amp.coerceIn(0.12f, 0.86f)
                if (i == 0) {
                    fillPath.lineTo(px, py)
                    strokePath.moveTo(px, py)
                } else {
                    val cx = (bPrevX + px) * 0.5f
                    fillPath.cubicTo(cx, bPrevY, cx, py, px, py)
                    strokePath.cubicTo(cx, bPrevY, cx, py, px, py)
                }
                bPrevX = px
                bPrevY = py
            }
            fillPath.lineTo(w, h)
            fillPath.close()
            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        backColor.copy(alpha = (0.28f * alphaScale).coerceIn(0f, 1f)),
                        backColor.copy(alpha = (0.04f * alphaScale).coerceIn(0f, 1f)),
                    ),
                    startY = h * 0.15f,
                    endY = h,
                )
            )
            drawPath(
                path = strokePath,
                color = backColor.copy(alpha = (0.42f * alphaScale).coerceIn(0f, 1f)),
                style = Stroke(width = 1.6f, cap = StrokeCap.Round)
            )

            // 2. Brighter, faster front-tide ribbon + exact crest points for surface pearls
            val frontXs = FloatArray(samples)
            val frontYs = FloatArray(samples)
            val frontLvls = FloatArray(samples)
            fillPath.reset()
            strokePath.reset()
            fillPath.moveTo(0f, h)
            var fPrevX = 0f
            var fPrevY = h
            for (i in 0 until samples) {
                val frac = i.toFloat() / (samples - 1)
                val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)]
                val swell = sin(frac * 6.4f - timeSec * 1.85f) * 0.5f + 0.5f
                val ripple = sin(frac * 12.5f + timeSec * 2.6f) * 0.16f
                val arch = 0.52f + 0.48f * sin(frac * PI.toFloat())
                val amp = (0.20f + 0.46f * lvl * (0.52f + 0.48f * swell) + ripple * lvl) * arch
                val px = i * stepX
                val py = h - h * amp.coerceIn(0.10f, 0.84f)
                frontXs[i] = px
                frontYs[i] = py
                frontLvls[i] = lvl
                if (i == 0) {
                    fillPath.lineTo(px, py)
                    strokePath.moveTo(px, py)
                } else {
                    val cx = (fPrevX + px) * 0.5f
                    fillPath.cubicTo(cx, fPrevY, cx, py, px, py)
                    strokePath.cubicTo(cx, fPrevY, cx, py, px, py)
                }
                fPrevX = px
                fPrevY = py
            }
            fillPath.lineTo(w, h)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        frontColor.copy(alpha = (0.42f * alphaScale).coerceIn(0f, 1f)),
                        backColor.copy(alpha = (0.16f * alphaScale).coerceIn(0f, 1f)),
                        frontColor.copy(alpha = (0.03f * alphaScale).coerceIn(0f, 1f)),
                    ),
                    startY = h * 0.18f,
                    endY = h,
                )
            )
            // Luminous foam highlight hairline along the front wave crest
            drawPath(
                path = strokePath,
                brush = Brush.horizontalGradient(
                    colors = colors.map { it.copy(alpha = (0.85f * alphaScale).coerceIn(0f, 1f)) }
                ),
                style = Stroke(width = 2.4f, cap = StrokeCap.Round)
            )
            drawPath(
                path = strokePath,
                color = Color.White.copy(alpha = (0.34f * alphaScale).coerceIn(0f, 1f)),
                style = Stroke(width = 1.0f, cap = StrokeCap.Round)
            )

            // 3. Glowing surface pearls riding exact wave crest coordinates + underwater reflections + spray
            for (i in 1 until samples - 1) {
                val px = frontXs[i]
                val py = frontYs[i]
                val lvl = frontLvls[i]
                val frac = i.toFloat() / (samples - 1)
                val pearlColor = sampleColor(colors, frac)
                val coreR = max(2.2f, min(w, h) * (0.028f + 0.032f * lvl))
                val haloR = coreR * (2.6f + 1.2f * lvl)

                // Subtle underwater vertical shimmer reflection right beneath the pearl
                val waterDepth = (h - py).coerceAtLeast(0f)
                if (waterDepth > coreR * 2f) {
                    val reflY1 = (py + coreR * 2.2f).coerceAtMost(h - 2f)
                    val reflY2 = (py + min(waterDepth * 0.55f, coreR * 5.2f)).coerceAtMost(h - 2f)
                    drawOval(
                        color = pearlColor.copy(alpha = (0.26f * lvl * alphaScale).coerceIn(0f, 1f)),
                        topLeft = Offset(px - coreR * 1.15f, reflY1 - coreR * 0.45f),
                        size = Size(coreR * 2.3f, coreR * 0.9f)
                    )
                    drawOval(
                        color = pearlColor.copy(alpha = (0.14f * lvl * alphaScale).coerceIn(0f, 1f)),
                        topLeft = Offset(px - coreR * 0.8f, reflY2 - coreR * 0.35f),
                        size = Size(coreR * 1.6f, coreR * 0.7f)
                    )
                }

                // Soft glowing pearl halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            pearlColor.copy(alpha = ((0.44f + 0.32f * lvl) * alphaScale).coerceIn(0f, 1f)),
                            pearlColor.copy(alpha = (0.12f * lvl * alphaScale).coerceIn(0f, 1f)),
                            pearlColor.copy(alpha = 0f),
                        ),
                        center = Offset(px, py),
                        radius = haloR,
                    ),
                    radius = haloR,
                    center = Offset(px, py)
                )
                // Luminous pearl body + crisp specular highlight
                drawCircle(
                    color = pearlColor.copy(alpha = ((0.76f + 0.24f * lvl) * alphaScale).coerceIn(0f, 1f)),
                    radius = coreR,
                    center = Offset(px, py)
                )
                drawCircle(
                    color = Color.White.copy(alpha = ((0.72f + 0.28f * lvl) * alphaScale).coerceIn(0f, 1f)),
                    radius = coreR * 0.42f,
                    center = Offset(px - coreR * 0.22f, py - coreR * 0.22f)
                )

                // Bioluminescent splash micro-beads detaching gently upward on energetic crests
                if (lvl > 0.42f && i % 2 == 1) {
                    val sprayCount = if (lvl > 0.68f) 2 else 1
                    for (s in 0 until sprayCount) {
                        val cycle = ((timeSec * (0.95f + s * 0.35f) + i * 0.37f + s * 0.5f) % 1f)
                        val rise = cycle * h * (0.20f + 0.16f * lvl)
                        val driftX = sin(cycle * 5.2f + i + s * 2.1f) * coreR * 2.1f
                        val sprayFade = sin(cycle * PI.toFloat()).coerceIn(0f, 1f) * ((lvl - 0.35f) / 0.65f).coerceIn(0f, 1f)
                        val dropY = (py - coreR * 1.4f - rise).coerceAtLeast(3f)
                        val dropR = max(1.1f, coreR * (0.38f - 0.14f * cycle))
                        drawCircle(
                            color = Color.White.copy(alpha = (0.78f * sprayFade * alphaScale).coerceIn(0f, 1f)),
                            radius = dropR,
                            center = Offset(px + driftX, dropY)
                        )
                        drawCircle(
                            color = pearlColor.copy(alpha = (0.36f * sprayFade * alphaScale).coerceIn(0f, 1f)),
                            radius = dropR * 2.2f,
                            center = Offset(px + driftX, dropY)
                        )
                    }
                }
            }
        }
        VisualizerStyle.NEBULA_MIST -> {
            // 5 soft overlapping radial nebula clouds slowly orbiting & breathing with bass/mids
            val cloudCount = 5
            val bass = levels.take(6).average().toFloat().coerceIn(0.08f, 1f)
            for (i in 0 until cloudCount) {
                val frac = i.toFloat() / max(1, cloudCount - 1)
                val band = levels[(i * levels.size / cloudCount).coerceIn(0, levels.lastIndex)].coerceIn(0.08f, 1f)
                val cx = w * (0.14f + 0.72f * (0.5f + 0.5f * sin(timeSec * (0.28f + i * 0.09f) + i * 1.4f)))
                val cy = h * (0.35f + 0.36f * cos(timeSec * (0.36f + i * 0.07f) + i * 2.1f))
                val r = max(w * 0.18f, h * (0.55f + 0.38f * (band * 0.6f + bass * 0.4f)))
                val col = sampleColor(colors, frac)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            col.copy(alpha = ((0.36f + 0.24f * band) * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = (0.14f * band * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = 0f),
                        ),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy)
                )
            }
        }
        VisualizerStyle.VINYL_ARCS -> {
            // Concentric minimalist hi-fi arcs rotating around center, expanding in arc-length with bands
            val cx = w * 0.5f
            val cy = h * 0.5f
            val maxR = min(w, h) * 0.46f
            val ringCount = 6
            for (r in 0 until ringCount) {
                val frac = r.toFloat() / max(1, ringCount - 1)
                val lvl = levels[(r * levels.size / ringCount).coerceIn(0, levels.lastIndex)].coerceIn(0.08f, 1f)
                val radius = max(6f, maxR * (0.24f + 0.76f * frac))
                val dir = if (r % 2 == 0) 1f else -1f
                val startAngle = (timeSec * (26f + r * 9f) * dir + r * 48f) % 360f
                val sweep = (62f + 170f * lvl).coerceIn(40f, 260f)
                val col = sampleColor(colors, frac)
                val topLeft = Offset(cx - radius, cy - radius)
                val arcSize = Size(radius * 2f, radius * 2f)
                drawArc(
                    color = col.copy(alpha = ((0.38f + 0.58f * lvl) * alphaScale).coerceIn(0f, 1f)),
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = max(2.0f, (3.6f - frac * 1.4f)), cap = StrokeCap.Round)
                )
            }
            drawCircle(
                color = colors.first().copy(alpha = (0.45f * alphaScale).coerceIn(0f, 1f)),
                radius = max(3f, maxR * 0.12f),
                center = Offset(cx, cy),
                style = Stroke(width = 1.6f)
            )
        }
        VisualizerStyle.FIREFLIES -> {
            // Warm glowing embers floating lazily upward from the bottom edge, brightening on vocals
            val count = 24
            for (i in 0 until count) {
                val fracX = ((i * 0.6180339f + 0.11f) % 1f)
                val lvl = levels[i * levels.size / count].coerceIn(0.08f, 1f)
                val speed = 0.12f + (i % 5) * 0.035f + lvl * 0.08f
                val cycle = ((timeSec * speed + i * 0.29f) % 1f)
                val sway = sin(timeSec * (1.3f + (i % 4) * 0.35f) + i * 1.9f) * (w * 0.032f)
                val x = (w * (0.04f + 0.92f * fracX) + sway).coerceIn(4f, max(4f, w - 4f))
                val y = h * (0.96f - 0.88f * cycle)
                val fade = sin(cycle * PI.toFloat()).coerceIn(0f, 1f)
                val pulse = 0.55f + 0.45f * sin(timeSec * 3.8f + i * 1.4f)
                val col = sampleColor(colors, fracX)
                val r = max(1.8f, min(w, h) * (0.018f + 0.026f * lvl))
                val glowR = r * 3.2f
                val a = (fade * pulse * (0.45f + 0.55f * lvl) * alphaScale).coerceIn(0f, 1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(col.copy(alpha = a * 0.55f), col.copy(alpha = 0f)),
                        center = Offset(x, y),
                        radius = glowR
                    ),
                    radius = glowR,
                    center = Offset(x, y)
                )
                drawCircle(
                    color = Color.White.copy(alpha = (a * 0.9f).coerceIn(0f, 1f)),
                    radius = r * 0.65f,
                    center = Offset(x, y)
                )
            }
        }
        VisualizerStyle.DNA_HELIX -> {
            // Twin intertwined luminous sine strands with soft glowing rungs twisting to the beat
            val samples = 24
            val stepX = w / (samples - 1)
            val midY = h * 0.50f
            val colA = colors.first()
            val colB = colors.last()

            // First draw base-pair rungs connecting the two strands
            for (i in 1 until samples - 1 step 2) {
                val frac = i.toFloat() / (samples - 1)
                val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)].coerceIn(0.08f, 1f)
                val env = 0.35f + 0.65f * sin(frac * PI.toFloat())
                val phase = frac * 10.5f - timeSec * 2.4f
                val offset = sin(phase) * env * h * (0.18f + 0.24f * lvl)
                val depth = abs(cos(phase))
                val x = i * stepX
                val y1 = midY + offset
                val y2 = midY - offset
                val gStartY = min(y1, y2)
                val gEndY = max(gStartY + 1f, max(y1, y2))
                drawLine(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            colA.copy(alpha = ((0.22f + 0.45f * depth * lvl) * alphaScale).coerceIn(0f, 1f)),
                            colB.copy(alpha = ((0.22f + 0.45f * depth * lvl) * alphaScale).coerceIn(0f, 1f)),
                        ),
                        startY = gStartY,
                        endY = gEndY
                    ),
                    start = Offset(x, y1),
                    end = Offset(x, y2),
                    strokeWidth = max(1.4f, 2.4f * depth),
                    cap = StrokeCap.Round
                )
            }

            // Draw both intertwining helix ribbons + glowing nodes
            for (strand in 0..1) {
                strokePath.reset()
                val sign = if (strand == 0) 1f else -1f
                val sColor = if (strand == 0) colA else colB
                var prevX = 0f
                var prevY = midY
                for (i in 0 until samples) {
                    val frac = i.toFloat() / (samples - 1)
                    val lvl = levels[(frac * (levels.size - 1)).toInt().coerceIn(0, levels.lastIndex)].coerceIn(0.08f, 1f)
                    val env = 0.35f + 0.65f * sin(frac * PI.toFloat())
                    val phase = frac * 10.5f - timeSec * 2.4f
                    val px = i * stepX
                    val py = midY + sign * sin(phase) * env * h * (0.18f + 0.24f * lvl)
                    if (i == 0) {
                        strokePath.moveTo(px, py)
                    } else {
                        val cx = (prevX + px) * 0.5f
                        strokePath.cubicTo(cx, prevY, cx, py, px, py)
                    }
                    prevX = px
                    prevY = py
                    if (i % 2 == 1) {
                        val nodeR = max(2.0f, min(w, h) * (0.020f + 0.022f * lvl))
                        drawCircle(
                            color = sColor.copy(alpha = ((0.65f + 0.35f * lvl) * alphaScale).coerceIn(0f, 1f)),
                            radius = nodeR,
                            center = Offset(px, py)
                        )
                    }
                }
                drawPath(
                    path = strokePath,
                    color = sColor.copy(alpha = (0.26f * alphaScale).coerceIn(0f, 1f)),
                    style = Stroke(width = 6.0f, cap = StrokeCap.Round)
                )
                drawPath(
                    path = strokePath,
                    color = sColor.copy(alpha = (0.88f * alphaScale).coerceIn(0f, 1f)),
                    style = Stroke(width = 2.2f, cap = StrokeCap.Round)
                )
            }
        }
        VisualizerStyle.CONCERT_BEAMS -> {
            // Soft volumetric spotlight rays fanning upward from the bottom edge and swaying subtly
            val beamCount = 5
            for (b in 0 until beamCount) {
                val frac = (b + 0.5f) / beamCount
                val lvl = levels[(b * levels.size / beamCount).coerceIn(0, levels.lastIndex)].coerceIn(0.08f, 1f)
                val baseX = w * frac
                val swayDeg = sin(timeSec * (0.75f + b * 0.16f) + b * 1.25f) * 20f + (frac - 0.5f) * 24f
                val swayRad = Math.toRadians(swayDeg.toDouble())
                val beamH = h * (0.72f + 0.28f * lvl)
                val topCenterX = baseX + (sin(swayRad) * beamH).toFloat()
                val topY = (h - beamH).coerceAtLeast(0f)
                val baseHalfW = max(6f, w * 0.018f)
                val topHalfW = max(18f, w * (0.065f + 0.055f * lvl))
                val col = sampleColor(colors, frac)

                fillPath.reset()
                fillPath.moveTo(baseX - baseHalfW, h)
                fillPath.lineTo(topCenterX - topHalfW, topY)
                fillPath.lineTo(topCenterX + topHalfW, topY)
                fillPath.lineTo(baseX + baseHalfW, h)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            col.copy(alpha = 0f),
                            col.copy(alpha = ((0.16f + 0.22f * lvl) * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = ((0.36f + 0.28f * lvl) * alphaScale).coerceIn(0f, 1f)),
                        ),
                        startY = topY,
                        endY = h,
                    )
                )
                // Bright stage emitter flare at the base
                val flareR = baseHalfW * (2.2f + lvl)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = (0.55f * lvl * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = (0.30f * lvl * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = 0f),
                        ),
                        center = Offset(baseX, h),
                        radius = flareR,
                    ),
                    radius = flareR,
                    center = Offset(baseX, h)
                )
            }
        }
        VisualizerStyle.HORIZON_DUNES -> {
            // Layered translucent backlit mountain/dune silhouettes rippling with low, mid, high bands
            val layers = 3
            val samples = 16
            val stepX = w / (samples - 1)
            for (layer in 0 until layers) {
                fillPath.reset()
                strokePath.reset()
                val layerFrac = layer.toFloat() / max(1, layers - 1)
                val col = sampleColor(colors, layerFrac)
                val bandStart = (layer * levels.size) / layers
                val bandEnd = ((layer + 1) * levels.size) / layers
                val baseH = 0.44f - layer * 0.11f
                val drift = timeSec * (0.45f + layer * 0.30f) * (if (layer % 2 == 0) 1f else -1f)

                fillPath.moveTo(0f, h)
                var prevX = 0f
                var prevY = h
                for (i in 0 until samples) {
                    val frac = i.toFloat() / (samples - 1)
                    val bandIdx = (bandStart + (frac * (bandEnd - bandStart - 1)).toInt())
                        .coerceIn(0, levels.lastIndex)
                    val lvl = levels[bandIdx].coerceIn(0.08f, 1f)
                    val ridge = 0.5f + 0.5f * sin(frac * (4.2f + layer * 1.9f) + drift + layer * 2.1f)
                    val secondary = 0.5f + 0.5f * cos(frac * (7.8f + layer * 1.4f) - drift * 0.7f)
                    val amp = baseH + (0.28f + 0.12f * layer) * lvl * (0.65f * ridge + 0.35f * secondary)
                    val px = i * stepX
                    val py = h - h * amp.coerceIn(0.08f, 0.92f)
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
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            col.copy(alpha = ((0.30f + layer * 0.08f) * alphaScale).coerceIn(0f, 1f)),
                            col.copy(alpha = ((0.06f + layer * 0.02f) * alphaScale).coerceIn(0f, 1f)),
                        ),
                        startY = h * 0.12f,
                        endY = h,
                    )
                )
                drawPath(
                    path = strokePath,
                    color = col.copy(alpha = ((0.52f + layer * 0.16f) * alphaScale).coerceIn(0f, 1f)),
                    style = Stroke(width = 1.6f + layer * 0.4f, cap = StrokeCap.Round)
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
