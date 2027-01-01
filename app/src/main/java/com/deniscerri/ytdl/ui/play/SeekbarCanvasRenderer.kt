package com.deniscerri.ytdl.ui.play

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.annotation.ColorInt
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicatorDefaults
import androidx.compose.material3.MaterialShapes
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.deniscerri.ytdl.playback.seekbar.SeekbarPlayheadShape
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import com.deniscerri.ytdl.playback.seekbar.SeekbarTrackStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Shared precomputed Material 3 Expressive polygon + continuous [Morph] bank.
 *
 * Uses the exact same [LoadingIndicatorDefaults.IndeterminateIndicatorPolygons] sequence as
 * `ContainedLoadingIndicator` on Home/Search so the M3E Morph playhead smoothly interpolates
 * vertex-to-vertex between genuine Material 3 Expressive shapes with zero per-frame allocations.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal object M3EPlayheadShapeBank {
    private val morphPolygons: List<RoundedPolygon> by lazy {
        LoadingIndicatorDefaults.IndeterminateIndicatorPolygons.map { it.normalized() }
    }

    val morphPairs: List<Morph> by lazy {
        val polys = morphPolygons
        List(polys.size) { index ->
            Morph(polys[index], polys[(index + 1) % polys.size])
        }
    }

    val cloverPolygon: RoundedPolygon by lazy {
        MaterialShapes.Clover4Leaf.normalized()
    }

    val starPolygon: RoundedPolygon by lazy {
        MaterialShapes.SoftBurst.normalized()
    }
}

/**
 * Unified, zero-allocation 60 fps Android [Canvas] renderer for all 10 [SeekbarTrackStyle]s and
 * all 7 [SeekbarPlayheadShape]s.
 *
 * Reused identically by:
 * - Audio Player (`AudioPlayerScrubber` via Compose `drawIntoCanvas`),
 * - Public Video Player (`ChapterTimeBar`),
 * - Private Vault Video Player (`ChapterTimeBar`),
 * - Live Seekbar Style Studio preview screen.
 */
class SeekbarCanvasRenderer {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bufferedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val pathPrimary = Path()
    private val pathSecondary = Path()
    private val headPath = Path()
    private val headMatrix = Matrix()
    private val tempRect = RectF()

    // Cached Liquid Glow / Comet shader state so we only recreate LinearGradient when coordinates/color change
    private var cachedGlowX0 = Float.NaN
    private var cachedGlowX1 = Float.NaN
    private var cachedGlowColor = 0
    private var cachedGlowShift = Float.NaN
    private var cachedGlowShader: LinearGradient? = null

    private var cachedCometX0 = Float.NaN
    private var cachedCometX1 = Float.NaN
    private var cachedCometColor = 0
    private var cachedCometShader: LinearGradient? = null

    /**
     * Draws only the track (unplayed, buffered, and animated played portion).
     * Split from [drawPlayhead] so [ChapterTimeBar] can layer chapter notches & SponsorBlock bands
     * strictly on top of the track without ever slicing through the playhead thumb.
     */
    fun drawTrack(
        canvas: Canvas,
        left: Float,
        right: Float,
        centerY: Float,
        barHeightPx: Float,
        density: Float,
        progress: Float,
        bufferedProgress: Float,
        style: SeekbarTrackStyle,
        @ColorInt playedColor: Int,
        @ColorInt unplayedColor: Int,
        @ColorInt bufferedColor: Int,
        timeSec: Float,
        playBlend: Float,
        scrubBlend: Float,
        scrubVelocity: Float = 0f,
    ) {
        val width = (right - left).coerceAtLeast(1f)
        val clampedProgress = progress.coerceIn(0f, 1f)
        val clampedBuffered = bufferedProgress.coerceIn(clampedProgress, 1f)
        val headX = left + width * clampedProgress
        val bufferedX = left + width * clampedBuffered
        val halfH = barHeightPx * 0.5f

        when (style) {
            SeekbarTrackStyle.SQUIGGLY_WAVE -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH, bufferedColor)
                }
                if (headX > left + 0.5f) {
                    val amp = (barHeightPx * 0.88f).coerceAtLeast(2.8f * density) * playBlend
                    if (amp < 0.25f) {
                        drawBaseCapsule(canvas, left, headX, centerY, halfH * (1f + 0.14f * scrubBlend), playedColor)
                    } else {
                        val wavelength = (24f * density).coerceAtLeast(12f)
                        val phase = timeSec * 5.2f
                        val step = (2.2f * density).coerceAtLeast(2f)
                        pathPrimary.reset()
                        var x = left
                        var first = true
                        while (x < headX) {
                            val edgeTaper = smoothEdgeTaper(x - left, headX - left, 8f * density)
                            val y = centerY + sin(((x - left) / wavelength) * TWO_PI - phase) * amp * edgeTaper
                            if (first) {
                                pathPrimary.moveTo(x, y)
                                first = false
                            } else {
                                pathPrimary.lineTo(x, y)
                            }
                            x += step
                        }
                        pathPrimary.lineTo(headX, centerY)
                        playedPaint.reset()
                        playedPaint.isAntiAlias = true
                        playedPaint.style = Paint.Style.STROKE
                        playedPaint.strokeCap = Paint.Cap.ROUND
                        playedPaint.strokeJoin = Paint.Join.ROUND
                        playedPaint.strokeWidth = barHeightPx * (1f + 0.12f * scrubBlend)
                        playedPaint.color = playedColor
                        canvas.drawPath(pathPrimary, playedPaint)
                    }
                }
            }

            SeekbarTrackStyle.SLEEK_CAPSULE -> {
                val breathe = 1f + 0.08f * playBlend * (0.5f + 0.5f * sin(timeSec * 3.1f)) + 0.34f * scrubBlend
                val activeHalfH = halfH * breathe
                drawBaseCapsule(canvas, headX, right, centerY, halfH, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH, bufferedColor)
                }
                if (headX > left + 0.5f) {
                    drawBaseCapsule(canvas, left, headX, centerY, activeHalfH, playedColor)
                }
            }

            SeekbarTrackStyle.LIQUID_GLOW -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH, bufferedColor)
                }
                if (headX > left + 0.5f) {
                    val activeHalfH = halfH * (1f + 0.25f * scrubBlend)
                    // Soft radiant outer aura
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(playedColor, (0.28f + 0.12f * playBlend))
                    tempRect.set(left, centerY - activeHalfH * 2.15f, headX, centerY + activeHalfH * 2.15f)
                    canvas.drawRoundRect(tempRect, activeHalfH * 2.15f, activeHalfH * 2.15f, glowPaint)

                    // Luminous core with traveling glossy highlight band
                    val shift = ((timeSec * 0.65f) % 1.4f) - 0.2f
                    val playedSpan = (headX - left).coerceAtLeast(1f)
                    val shader = obtainGlowShader(left, headX, playedColor, shift, playBlend)
                    playedPaint.reset()
                    playedPaint.isAntiAlias = true
                    playedPaint.style = Paint.Style.FILL
                    playedPaint.shader = shader
                    tempRect.set(left, centerY - activeHalfH, headX, centerY + activeHalfH)
                    canvas.drawRoundRect(tempRect, activeHalfH, activeHalfH, playedPaint)
                    playedPaint.shader = null
                    // Keep lint/unused quiet
                    if (playedSpan < 0f) Unit
                }
            }

            SeekbarTrackStyle.WAVEFORM_BARS -> {
                val barW = (2.6f * density).coerceAtLeast(2f)
                val gap = (2.4f * density).coerceAtLeast(2f)
                val stride = barW + gap
                val count = max(12, (width / stride).toInt())
                val actualStride = width / count.toFloat()
                val maxBarHalf = (barHeightPx * 2.2f).coerceAtLeast(7.5f * density)
                val minBarHalf = (barHeightPx * 0.55f).coerceAtLeast(1.8f * density)

                trackPaint.reset()
                trackPaint.isAntiAlias = true
                trackPaint.style = Paint.Style.FILL

                for (i in 0 until count) {
                    val cx = left + (i + 0.5f) * actualStride
                    val norm = i.toFloat() / max(1, count - 1).toFloat()
                    // Deterministic pleasing musical envelope per bar
                    val env = 0.36f +
                        0.28f * abs(sin(i * 0.72f + 0.4f)) +
                        0.22f * abs(cos(i * 1.37f + 1.1f)) +
                        0.14f * abs(sin(i * 2.13f))
                    val played = cx <= headX
                    val buffered = !played && cx <= bufferedX
                    val dance = if (played) {
                        1f + playBlend * 0.42f * sin(timeSec * 6.4f + i * 0.65f)
                    } else {
                        1f
                    }
                    val proxBoost = if (scrubBlend > 0.01f) {
                        val dist = abs(cx - headX) / (18f * density)
                        1f + scrubBlend * 0.35f * (1f - dist.coerceIn(0f, 1f))
                    } else 1f
                    val h = (minBarHalf + (maxBarHalf - minBarHalf) * env * dance * proxBoost)
                        .coerceIn(minBarHalf, maxBarHalf * 1.15f)
                    val radius = barW * 0.5f

                    trackPaint.color = when {
                        played -> playedColor
                        buffered -> bufferedColor
                        else -> unplayedColor
                    }
                    tempRect.set(cx - radius, centerY - h, cx + radius, centerY + h)
                    canvas.drawRoundRect(tempRect, radius, radius, trackPaint)
                    if (norm < -1f) Unit
                }
            }

            SeekbarTrackStyle.ELASTIC_SPRING -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH * 0.85f, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH * 0.85f, bufferedColor)
                }
                if (headX > left + 1f) {
                    // Elastic springy ribbon that swells gracefully toward the playhead & flexes with velocity
                    val span = headX - left
                    val segments = max(12, (span / (6f * density)).toInt().coerceAtMost(48))
                    val pullBow = (scrubVelocity.coerceIn(-1f, 1f) * 4.5f * density) +
                        sin(timeSec * 4.4f) * (1.8f * density) * playBlend
                    val tipThickness = barHeightPx * (1.28f + 0.48f * scrubBlend)
                    val tailThickness = barHeightPx * 0.72f

                    pathPrimary.reset()
                    // Upper edge
                    for (i in 0..segments) {
                        val t = i.toFloat() / segments.toFloat()
                        val x = left + span * t
                        val bow = sin(t * PI.toFloat()) * pullBow
                        val half = (tailThickness + (tipThickness - tailThickness) * (t * t)) * 0.5f
                        val y = centerY + bow - half
                        if (i == 0) pathPrimary.moveTo(x, y) else pathPrimary.lineTo(x, y)
                    }
                    // Lower edge back to start
                    for (i in segments downTo 0) {
                        val t = i.toFloat() / segments.toFloat()
                        val x = left + span * t
                        val bow = sin(t * PI.toFloat()) * pullBow
                        val half = (tailThickness + (tipThickness - tailThickness) * (t * t)) * 0.5f
                        val y = centerY + bow + half
                        pathPrimary.lineTo(x, y)
                    }
                    pathPrimary.close()

                    playedPaint.reset()
                    playedPaint.isAntiAlias = true
                    playedPaint.style = Paint.Style.FILL
                    playedPaint.color = playedColor
                    canvas.drawPath(pathPrimary, playedPaint)
                    // Round start cap
                    canvas.drawCircle(left, centerY, tailThickness * 0.5f, playedPaint)
                    canvas.drawCircle(headX, centerY, tipThickness * 0.5f, playedPaint)
                }
            }

            SeekbarTrackStyle.HEARTBEAT_PULSE -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH, bufferedColor)
                }
                if (headX > left + 1f) {
                    val span = headX - left
                    val pulseNorm = (timeSec * 0.62f) % 1f
                    val pulseCenterX = left + span * pulseNorm
                    val pulseWidth = (26f * density).coerceAtMost(span * 0.55f).coerceAtLeast(8f * density)
                    val pulseAmp = (barHeightPx * 1.85f).coerceAtLeast(6.5f * density) * playBlend

                    pathPrimary.reset()
                    val step = (2.0f * density).coerceAtLeast(2f)
                    var x = left
                    var first = true
                    while (x < headX) {
                        val d = (x - pulseCenterX) / pulseWidth
                        val spike = if (abs(d) < 1f && pulseAmp > 0.2f) {
                            // Crisp lub-dub ECG double-beat impulse
                            val envelope = cos(d * PI.toFloat() * 0.5f)
                            val ecg = sin(d * TWO_PI * 1.35f) * envelope * envelope
                            ecg * pulseAmp
                        } else {
                            0f
                        }
                        val y = centerY - spike
                        if (first) {
                            pathPrimary.moveTo(x, y)
                            first = false
                        } else {
                            pathPrimary.lineTo(x, y)
                        }
                        x += step
                    }
                    pathPrimary.lineTo(headX, centerY)

                    // Subtle pulse aura
                    if (playBlend > 0.05f) {
                        glowPaint.reset()
                        glowPaint.isAntiAlias = true
                        glowPaint.style = Paint.Style.STROKE
                        glowPaint.strokeCap = Paint.Cap.ROUND
                        glowPaint.strokeJoin = Paint.Join.ROUND
                        glowPaint.strokeWidth = barHeightPx * 2.1f
                        glowPaint.color = withAlpha(playedColor, 0.22f * playBlend)
                        canvas.drawPath(pathPrimary, glowPaint)
                    }

                    playedPaint.reset()
                    playedPaint.isAntiAlias = true
                    playedPaint.style = Paint.Style.STROKE
                    playedPaint.strokeCap = Paint.Cap.ROUND
                    playedPaint.strokeJoin = Paint.Join.ROUND
                    playedPaint.strokeWidth = barHeightPx * (1f + 0.16f * scrubBlend)
                    playedPaint.color = playedColor
                    canvas.drawPath(pathPrimary, playedPaint)
                }
            }

            SeekbarTrackStyle.DOTTED_BEAD_TRAIL -> {
                val spacing = (9.5f * density).coerceAtLeast(7f)
                val count = max(10, (width / spacing).toInt())
                val actualStep = width / max(1, count - 1).toFloat()
                val unplayedR = (barHeightPx * 0.52f).coerceAtLeast(1.8f * density)
                val playedBaseR = (barHeightPx * 0.85f).coerceAtLeast(2.8f * density)

                trackPaint.reset()
                trackPaint.isAntiAlias = true
                trackPaint.style = Paint.Style.FILL

                for (i in 0 until count) {
                    val cx = left + i * actualStep
                    val isPlayed = cx <= headX + 0.5f
                    val isBuffered = !isPlayed && cx <= bufferedX
                    if (isPlayed) {
                        val ripple = 1f + playBlend * 0.28f * sin(timeSec * 5.4f - i * 0.55f)
                        val nearHead = 1f + (1f - (abs(cx - headX) / (18f * density)).coerceIn(0f, 1f)) * (0.28f + 0.22f * scrubBlend)
                        val r = playedBaseR * ripple * nearHead
                        trackPaint.color = playedColor
                        canvas.drawCircle(cx, centerY, r, trackPaint)
                    } else {
                        trackPaint.color = if (isBuffered) bufferedColor else unplayedColor
                        canvas.drawCircle(cx, centerY, unplayedR, trackPaint)
                    }
                }
            }

            SeekbarTrackStyle.COMET_TRAIL -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH * 0.82f, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH * 0.82f, bufferedColor)
                }
                if (headX > left + 1f) {
                    val headHalf = halfH * (1.45f + 0.45f * scrubBlend)
                    val tailHalf = halfH * 0.42f
                    // Tapered glowing comet body
                    pathPrimary.reset()
                    pathPrimary.moveTo(left, centerY - tailHalf)
                    pathPrimary.lineTo(headX, centerY - headHalf)
                    pathPrimary.lineTo(headX, centerY + headHalf)
                    pathPrimary.lineTo(left, centerY + tailHalf)
                    pathPrimary.close()

                    val shader = obtainCometShader(left, headX, playedColor)
                    playedPaint.reset()
                    playedPaint.isAntiAlias = true
                    playedPaint.style = Paint.Style.FILL
                    playedPaint.shader = shader
                    canvas.drawPath(pathPrimary, playedPaint)
                    playedPaint.shader = null
                    // Bright comet head flare
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(playedColor, 0.34f)
                    canvas.drawCircle(headX, centerY, headHalf * 2.1f, glowPaint)

                    // Tiny drifting stardust sparks behind the playhead
                    val span = headX - left
                    if (span > 12f * density && (playBlend > 0.05f || scrubBlend > 0.05f)) {
                        val sparkActivity = max(playBlend, scrubBlend)
                        secondaryPaint.reset()
                        secondaryPaint.isAntiAlias = true
                        secondaryPaint.style = Paint.Style.FILL
                        val maxDrift = min(span * 0.72f, 52f * density)
                        for (s in 0 until 5) {
                            val life = ((timeSec * 0.85f + s * 0.21f) % 1f)
                            val sx = headX - life * maxDrift
                            val spreadY = sin(s * 2.4f + life * 4.2f) * (5.2f * density) * (0.35f + life * 0.65f)
                            val sr = (1.8f * density) * (1f - life * 0.75f) * sparkActivity
                            val alpha = (1f - life) * 0.85f * sparkActivity
                            if (sr > 0.4f && alpha > 0.05f) {
                                secondaryPaint.color = withAlpha(blendToWhite(playedColor, 0.45f), alpha)
                                canvas.drawCircle(sx, centerY + spreadY, sr, secondaryPaint)
                            }
                        }
                    }
                }
            }

            SeekbarTrackStyle.TWIN_RIBBON -> {
                drawBaseCapsule(canvas, headX, right, centerY, halfH * 0.8f, unplayedColor)
                if (bufferedX > headX + 1f) {
                    drawBaseCapsule(canvas, headX, bufferedX, centerY, halfH * 0.8f, bufferedColor)
                }
                if (headX > left + 0.5f) {
                    val amp = (barHeightPx * 0.92f).coerceAtLeast(3.2f * density) * (0.28f + 0.72f * playBlend)
                    val wavelength = (26f * density).coerceAtLeast(14f)
                    val phase = timeSec * 4.8f
                    val step = (2.2f * density).coerceAtLeast(2f)

                    pathPrimary.reset()
                    pathSecondary.reset()
                    var x = left
                    var first = true
                    while (x < headX) {
                        val taper = smoothEdgeTaper(x - left, headX - left, 8f * density)
                        val angle = ((x - left) / wavelength) * TWO_PI - phase
                        val y1 = centerY + sin(angle) * amp * taper
                        val y2 = centerY - sin(angle) * amp * taper
                        if (first) {
                            pathPrimary.moveTo(x, y1)
                            pathSecondary.moveTo(x, y2)
                            first = false
                        } else {
                            pathPrimary.lineTo(x, y1)
                            pathSecondary.lineTo(x, y2)
                        }
                        x += step
                    }
                    pathPrimary.lineTo(headX, centerY)
                    pathSecondary.lineTo(headX, centerY)

                    val strokeW = (barHeightPx * 0.68f).coerceAtLeast(2f * density) * (1f + 0.15f * scrubBlend)
                    secondaryPaint.reset()
                    secondaryPaint.isAntiAlias = true
                    secondaryPaint.style = Paint.Style.STROKE
                    secondaryPaint.strokeCap = Paint.Cap.ROUND
                    secondaryPaint.strokeJoin = Paint.Join.ROUND
                    secondaryPaint.strokeWidth = strokeW
                    secondaryPaint.color = withAlpha(blendToWhite(playedColor, 0.32f), 0.55f)
                    canvas.drawPath(pathSecondary, secondaryPaint)

                    playedPaint.reset()
                    playedPaint.isAntiAlias = true
                    playedPaint.style = Paint.Style.STROKE
                    playedPaint.strokeCap = Paint.Cap.ROUND
                    playedPaint.strokeJoin = Paint.Join.ROUND
                    playedPaint.strokeWidth = strokeW * 1.12f
                    playedPaint.color = playedColor
                    canvas.drawPath(pathPrimary, playedPaint)
                }
            }

            SeekbarTrackStyle.SEGMENTED_STEPS -> {
                val blockW = (11f * density).coerceAtLeast(8f)
                val gap = (3.5f * density).coerceAtLeast(2.5f)
                val count = max(8, (width / (blockW + gap)).toInt())
                val stride = width / count.toFloat()
                val drawW = (stride - gap).coerceAtLeast(3f * density)
                val baseHalf = (barHeightPx * 0.68f).coerceAtLeast(2.2f * density)

                trackPaint.reset()
                trackPaint.isAntiAlias = true
                trackPaint.style = Paint.Style.FILL

                for (i in 0 until count) {
                    val segLeft = left + i * stride + gap * 0.5f
                    val segRight = segLeft + drawW
                    val segMid = (segLeft + segRight) * 0.5f
                    val isPlayed = segRight <= headX + 0.5f
                    val isLeading = !isPlayed && segLeft < headX
                    val isBuffered = !isPlayed && !isLeading && segMid <= bufferedX

                    val pop = when {
                        isLeading -> 1.38f + 0.25f * scrubBlend + 0.12f * playBlend * sin(timeSec * 6f)
                        isPlayed -> 1.08f + 0.08f * playBlend * sin(timeSec * 3.5f - i * 0.4f)
                        else -> 0.85f
                    }
                    val h = baseHalf * pop
                    val radius = h

                    if (isLeading) {
                        // Draw unplayed remainder + bright played fill inside the leading capsule
                        trackPaint.color = unplayedColor
                        tempRect.set(segLeft, centerY - h, segRight, centerY + h)
                        canvas.drawRoundRect(tempRect, radius, radius, trackPaint)
                        val fillRight = headX.coerceIn(segLeft + radius, segRight)
                        trackPaint.color = playedColor
                        tempRect.set(segLeft, centerY - h, fillRight, centerY + h)
                        canvas.drawRoundRect(tempRect, radius, radius, trackPaint)
                    } else {
                        trackPaint.color = when {
                            isPlayed -> playedColor
                            isBuffered -> bufferedColor
                            else -> unplayedColor
                        }
                        tempRect.set(segLeft, centerY - h, segRight, centerY + h)
                        canvas.drawRoundRect(tempRect, radius, radius, trackPaint)
                    }
                }
            }
        }
    }

    /**
     * Draws the active [SeekbarPlayheadShape] centered at `(headX, centerY)`.
     * Always drawn after any chapter notch cuts so the thumb stays crisp and intact.
     */
    fun drawPlayhead(
        canvas: Canvas,
        headX: Float,
        centerY: Float,
        baseRadiusPx: Float,
        density: Float,
        shape: SeekbarPlayheadShape,
        @ColorInt headColor: Int,
        timeSec: Float,
        playBlend: Float,
        scrubBlend: Float,
    ) {
        if (shape == SeekbarPlayheadShape.NONE) return

        val scale = 1f + 0.32f * scrubBlend
        val r = baseRadiusPx * scale

        headPaint.reset()
        headPaint.isAntiAlias = true
        headPaint.style = Paint.Style.FILL
        headPaint.color = headColor

        when (shape) {
            SeekbarPlayheadShape.NONE -> Unit

            SeekbarPlayheadShape.DOT -> {
                if (scrubBlend > 0.02f) {
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(headColor, 0.26f * scrubBlend)
                    canvas.drawCircle(headX, centerY, r * 1.55f, glowPaint)
                }
                canvas.drawCircle(headX, centerY, r, headPaint)
            }

            SeekbarPlayheadShape.PILL -> {
                val halfW = (r * 0.44f).coerceAtLeast(2.4f * density) * (1f + 0.14f * scrubBlend)
                val halfH = (r * 1.48f).coerceAtLeast(8.5f * density)
                if (scrubBlend > 0.02f) {
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(headColor, 0.24f * scrubBlend)
                    tempRect.set(headX - halfW * 1.9f, centerY - halfH * 1.18f, headX + halfW * 1.9f, centerY + halfH * 1.18f)
                    canvas.drawRoundRect(tempRect, halfW * 1.9f, halfW * 1.9f, glowPaint)
                }
                tempRect.set(headX - halfW, centerY - halfH, headX + halfW, centerY + halfH)
                canvas.drawRoundRect(tempRect, halfW, halfW, headPaint)
            }

            SeekbarPlayheadShape.M3E_MORPH -> {
                val morphs = M3EPlayheadShapeBank.morphPairs
                if (morphs.isEmpty()) {
                    canvas.drawCircle(headX, centerY, r, headPaint)
                    return
                }
                // Match Material 3 Expressive ContainedLoadingIndicator cadence:
                // smooth springy dwell-and-morph beat (~0.95s per shape) + continuous gentle rotation.
                val beatPeriod = 0.95f
                val cyclePos = (timeSec / beatPeriod)
                val rawIndex = cyclePos.toInt()
                val pairIndex = ((rawIndex % morphs.size) + morphs.size) % morphs.size
                val localT = cyclePos - rawIndex.toFloat()
                // Smooth expressive ease-in-out curve with brief crisp settle at each shape
                val easedMorph = expressiveMorphEase(localT)
                val rotationDeg = (timeSec * 46f) % 360f
                val shapeRadius = r * 1.38f

                if (scrubBlend > 0.02f || playBlend > 0.05f) {
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(headColor, 0.20f * max(scrubBlend, playBlend * 0.65f))
                    canvas.drawCircle(headX, centerY, shapeRadius * 1.32f, glowPaint)
                }

                headPath.reset()
                morphs[pairIndex].toPath(easedMorph, headPath)
                headMatrix.reset()
                headMatrix.postTranslate(-0.5f, -0.5f)
                headMatrix.postScale(shapeRadius * 2f, shapeRadius * 2f)
                headMatrix.postRotate(rotationDeg)
                headMatrix.postTranslate(headX, centerY)
                headPath.transform(headMatrix)
                canvas.drawPath(headPath, headPaint)
            }

            SeekbarPlayheadShape.CLOVER -> {
                val rotationDeg = (timeSec * 38f) % 360f
                val shapeRadius = r * 1.40f
                headPath.reset()
                M3EPlayheadShapeBank.cloverPolygon.toPath(headPath)
                headMatrix.reset()
                headMatrix.postTranslate(-0.5f, -0.5f)
                headMatrix.postScale(shapeRadius * 2f, shapeRadius * 2f)
                headMatrix.postRotate(rotationDeg)
                headMatrix.postTranslate(headX, centerY)
                headPath.transform(headMatrix)
                canvas.drawPath(headPath, headPaint)
            }

            SeekbarPlayheadShape.STAR -> {
                val rotationDeg = (timeSec * 32f) % 360f
                val pulse = 1f + 0.07f * playBlend * sin(timeSec * 4.5f)
                val shapeRadius = r * 1.45f * pulse
                if (playBlend > 0.05f || scrubBlend > 0.05f) {
                    glowPaint.reset()
                    glowPaint.isAntiAlias = true
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.color = withAlpha(headColor, 0.24f * max(playBlend * 0.8f, scrubBlend))
                    canvas.drawCircle(headX, centerY, shapeRadius * 1.22f, glowPaint)
                }
                headPath.reset()
                M3EPlayheadShapeBank.starPolygon.toPath(headPath)
                headMatrix.reset()
                headMatrix.postTranslate(-0.5f, -0.5f)
                headMatrix.postScale(shapeRadius * 2f, shapeRadius * 2f)
                headMatrix.postRotate(rotationDeg)
                headMatrix.postTranslate(headX, centerY)
                headPath.transform(headMatrix)
                canvas.drawPath(headPath, headPaint)
            }

            SeekbarPlayheadShape.HALO -> {
                // Expanding subtle radar ring + crisp glowing core
                val ringPhase = (timeSec * 0.85f) % 1f
                val ringScale = 1f + ringPhase * 1.15f * (0.45f + 0.55f * max(playBlend, scrubBlend))
                val ringAlpha = (1f - ringPhase) * (0.55f * max(playBlend, scrubBlend).coerceAtLeast(0.35f))
                headOutlinePaint.reset()
                headOutlinePaint.isAntiAlias = true
                headOutlinePaint.style = Paint.Style.STROKE
                headOutlinePaint.strokeWidth = (1.6f * density)
                headOutlinePaint.color = withAlpha(headColor, ringAlpha)
                canvas.drawCircle(headX, centerY, r * ringScale, headOutlinePaint)

                // Steady inner halo
                headOutlinePaint.strokeWidth = (1.4f * density)
                headOutlinePaint.color = withAlpha(headColor, 0.42f)
                canvas.drawCircle(headX, centerY, r * 1.28f, headOutlinePaint)

                // Solid center core
                canvas.drawCircle(headX, centerY, r * 0.82f, headPaint)
            }
        }
    }

    /** Convenience one-shot helper for Audio Player & Live Studio previews. */
    fun drawComplete(
        canvas: Canvas,
        left: Float,
        right: Float,
        centerY: Float,
        barHeightPx: Float,
        baseHeadRadiusPx: Float,
        density: Float,
        progress: Float,
        bufferedProgress: Float,
        config: SeekbarStyleConfig,
        @ColorInt playedColor: Int,
        @ColorInt unplayedColor: Int,
        @ColorInt bufferedColor: Int,
        @ColorInt headColor: Int = playedColor,
        timeSec: Float,
        playBlend: Float,
        scrubBlend: Float,
        scrubVelocity: Float = 0f,
    ) {
        drawTrack(
            canvas = canvas,
            left = left,
            right = right,
            centerY = centerY,
            barHeightPx = barHeightPx,
            density = density,
            progress = progress,
            bufferedProgress = bufferedProgress,
            style = config.trackStyle,
            playedColor = playedColor,
            unplayedColor = unplayedColor,
            bufferedColor = bufferedColor,
            timeSec = timeSec,
            playBlend = playBlend,
            scrubBlend = scrubBlend,
            scrubVelocity = scrubVelocity,
        )
        val clamped = progress.coerceIn(0f, 1f)
        val headX = left + (right - left).coerceAtLeast(1f) * clamped
        drawPlayhead(
            canvas = canvas,
            headX = headX,
            centerY = centerY,
            baseRadiusPx = baseHeadRadiusPx,
            density = density,
            shape = config.playheadShape,
            headColor = headColor,
            timeSec = timeSec,
            playBlend = playBlend,
            scrubBlend = scrubBlend,
        )
    }

    private fun drawBaseCapsule(
        canvas: Canvas,
        x0: Float,
        x1: Float,
        centerY: Float,
        halfH: Float,
        @ColorInt color: Int,
    ) {
        if (x1 <= x0) return
        trackPaint.reset()
        trackPaint.isAntiAlias = true
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = color
        tempRect.set(x0, centerY - halfH, x1, centerY + halfH)
        canvas.drawRoundRect(tempRect, halfH, halfH, trackPaint)
    }

    private fun obtainGlowShader(
        x0: Float,
        x1: Float,
        @ColorInt baseColor: Int,
        shift: Float,
        playBlend: Float,
    ): LinearGradient {
        val quantShift = (shift * 60f).toInt() / 60f
        if (cachedGlowShader != null &&
            abs(cachedGlowX0 - x0) < 0.5f &&
            abs(cachedGlowX1 - x1) < 0.5f &&
            cachedGlowColor == baseColor &&
            abs(cachedGlowShift - quantShift) < 0.001f
        ) {
            return cachedGlowShader!!
        }
        val highlight = blendToWhite(baseColor, 0.55f * (0.4f + 0.6f * playBlend))
        val p0 = (quantShift - 0.18f).coerceIn(0f, 1f)
        val p1 = quantShift.coerceIn(p0, 1f)
        val p2 = (quantShift + 0.18f).coerceIn(p1, 1f)
        val shader = LinearGradient(
            x0, 0f, max(x1, x0 + 1f), 0f,
            intArrayOf(baseColor, baseColor, highlight, baseColor, baseColor),
            floatArrayOf(0f, p0, p1, p2, 1f),
            Shader.TileMode.CLAMP,
        )
        cachedGlowX0 = x0
        cachedGlowX1 = x1
        cachedGlowColor = baseColor
        cachedGlowShift = quantShift
        cachedGlowShader = shader
        return shader
    }

    private fun obtainCometShader(
        x0: Float,
        x1: Float,
        @ColorInt baseColor: Int,
    ): LinearGradient {
        if (cachedCometShader != null &&
            abs(cachedCometX0 - x0) < 0.5f &&
            abs(cachedCometX1 - x1) < 0.5f &&
            cachedCometColor == baseColor
        ) {
            return cachedCometShader!!
        }
        val tail = withAlpha(baseColor, 0.25f)
        val headHot = blendToWhite(baseColor, 0.42f)
        val shader = LinearGradient(
            x0, 0f, max(x1, x0 + 1f), 0f,
            intArrayOf(tail, baseColor, headHot),
            floatArrayOf(0f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
        cachedCometX0 = x0
        cachedCometX1 = x1
        cachedCometColor = baseColor
        cachedCometShader = shader
        return shader
    }

    private fun smoothEdgeTaper(distFromStart: Float, totalSpan: Float, margin: Float): Float {
        if (totalSpan <= 0.1f) return 0f
        val dEnd = (totalSpan - distFromStart).coerceAtLeast(0f)
        val dMin = min(distFromStart, dEnd)
        return (dMin / margin).coerceIn(0f, 1f)
    }

    private fun expressiveMorphEase(t: Float): Float {
        // Brief crisp hold (0.0..0.18), then expressive smooth S-curve morph (0.18..0.88), settle (0.88..1.0)
        val normalized = ((t - 0.16f) / 0.72f).coerceIn(0f, 1f)
        return normalized * normalized * (3f - 2f * normalized)
    }

    private fun withAlpha(@ColorInt color: Int, alphaFraction: Float): Int {
        val a = (Color.alpha(color) * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendToWhite(@ColorInt color: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val r = (Color.red(color) + (255 - Color.red(color)) * f).toInt().coerceIn(0, 255)
        val g = (Color.green(color) + (255 - Color.green(color)) * f).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) + (255 - Color.blue(color)) * f).toInt().coerceIn(0, 255)
        return Color.argb(Color.alpha(color), r, g, b)
    }

    private companion object {
        const val TWO_PI = (PI * 2.0).toFloat()
    }
}
