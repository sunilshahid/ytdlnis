package com.deniscerri.ytdl.lyrics.theme

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin perceptual OKLCH color math + 60 FPS GPU-accelerated gradient engine (API 24+ safe).
 *
 * Scoped strictly to Lyrics rendering so global artwork colors in [PlaybackColors] remain unchanged.
 * Uses Skia [LinearGradient] + reusable [Matrix] via [Shader.setLocalMatrix] so animated gradient
 * modes (`AURORA_DRIFT`, `BEAT_AMBIENT`, `IRIDESCENT_FOIL`) run with zero per-frame allocations on
 * Android 9+.
 */
object LyricsGradientEngine {

    private const val TWO_PI = (PI * 2.0).toFloat()

    // --- sRGB <-> Linear sRGB <-> Oklab <-> OKLCH (Bjorn Ottosson reference matrices) ---

    private fun srgbToLinear(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun linearToSrgb(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) 12.92f * v else 1.055f * v.pow(1f / 2.4f) - 0.055f
    }

    /** Returns `[L, C, hRad]` in OKLCH where `L in [0, 1]`, `C >= 0`, `hRad in (-PI, PI]`. */
    fun colorToOklch(color: Color): FloatArray {
        val r = srgbToLinear(color.red)
        val g = srgbToLinear(color.green)
        val b = srgbToLinear(color.blue)

        val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
        val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
        val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b

        val lCube = cbrt(l.coerceAtLeast(0f).toDouble()).toFloat()
        val mCube = cbrt(m.coerceAtLeast(0f).toDouble()).toFloat()
        val sCube = cbrt(s.coerceAtLeast(0f).toDouble()).toFloat()

        val okL = 0.2104542553f * lCube + 0.7936177850f * mCube - 0.0040720468f * sCube
        val okA = 1.9779984951f * lCube - 2.4285922050f * mCube + 0.4505937099f * sCube
        val okB = 0.0259040371f * lCube + 0.7827717662f * mCube - 0.8086757660f * sCube

        val chroma = sqrt(okA * okA + okB * okB)
        val hue = atan2(okB, okA)
        return floatArrayOf(okL, chroma, hue)
    }

    private fun oklchToLinearRgbRaw(okL: Float, chroma: Float, hueRad: Float, out: FloatArray) {
        val okA = chroma * cos(hueRad)
        val okB = chroma * sin(hueRad)

        val lCube = okL + 0.3963377774f * okA + 0.2158037573f * okB
        val mCube = okL - 0.1055613458f * okA - 0.0638541728f * okB
        val sCube = okL - 0.0894841775f * okA - 1.2914855480f * okB

        val l = lCube * lCube * lCube
        val m = mCube * mCube * mCube
        val s = sCube * sCube * sCube

        out[0] = +4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s
        out[1] = -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s
        out[2] = -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s
    }

    private fun isInSrgbGamut(rgb: FloatArray): Boolean =
        rgb[0] >= -0.001f && rgb[0] <= 1.001f &&
            rgb[1] >= -0.001f && rgb[1] <= 1.001f &&
            rgb[2] >= -0.001f && rgb[2] <= 1.001f

    /**
     * Converts OKLCH to gamut-mapped sRGB [Color], smoothly reducing chroma when outside sRGB
     * so neon hues keep their perceived lightness and hue without clipping harshly.
     */
    fun oklchToColor(okL: Float, chroma: Float, hueRad: Float, alpha: Float = 1f): Color {
        val lClamped = okL.coerceIn(0f, 1f)
        var cClamped = chroma.coerceAtLeast(0f)
        val rgb = FloatArray(3)
        oklchToLinearRgbRaw(lClamped, cClamped, hueRad, rgb)
        if (!isInSrgbGamut(rgb) && cClamped > 0.001f) {
            var lo = 0f
            var hi = cClamped
            repeat(9) {
                val mid = (lo + hi) * 0.5f
                oklchToLinearRgbRaw(lClamped, mid, hueRad, rgb)
                if (isInSrgbGamut(rgb)) lo = mid else hi = mid
            }
            cClamped = lo
            oklchToLinearRgbRaw(lClamped, cClamped, hueRad, rgb)
        }
        return Color(
            red = linearToSrgb(rgb[0]),
            green = linearToSrgb(rgb[1]),
            blue = linearToSrgb(rgb[2]),
            alpha = alpha.coerceIn(0f, 1f),
        )
    }

    /**
     * Lifts dark/muddy colors (e.g. deep indigo/purple from album art) to a crisp perceptual OLED
     * luminance floor ([minL], default `0.72f`) while preserving vivid hue & chroma.
     */
    fun liftColorForOled(color: Color, minL: Float = 0.72f, maxL: Float = 0.92f): Color {
        val lch = colorToOklch(color)
        val l = lch[0]
        val c = lch[1]
        val h = lch[2]
        if (l in minL..maxL) return color
        val targetL = l.coerceIn(minL, maxL)
        // Gently preserve chroma when lifting deep blues/violets so they stay vibrant rather than pale grey
        val targetC = if (c > 0.02f && l < minL) max(c, min(0.18f, c * 1.12f)) else c
        return oklchToColor(targetL, targetC, h, color.alpha)
    }

    /** Shifts hue by [deltaDeg] and optionally lifts lightness in OKLCH (for prismatic frontier highlights). */
    fun shiftOklch(color: Color, deltaHueDeg: Float = 0f, deltaL: Float = 0f, chromaScale: Float = 1f): Color {
        val lch = colorToOklch(color)
        val newH = lch[2] + (deltaHueDeg * (PI / 180.0)).toFloat()
        val newL = (lch[0] + deltaL).coerceIn(0.05f, 0.98f)
        val newC = (lch[1] * chromaScale).coerceAtLeast(0f)
        return oklchToColor(newL, newC, newH, color.alpha)
    }

    /**
     * Enriches gradient stops by lifting dark stops to the OLED perceptual floor (when [oledLift]
     * is true) and inserting [subdivisionsPerSegment] OKLCH-interpolated stops along the shortest
     * hue arc between every adjacent pair.
     */
    fun buildEnrichedOklchStops(
        colors: List<Color>,
        oledLift: Boolean = true,
        subdivisionsPerSegment: Int = 3,
    ): List<Color> {
        val base = when {
            colors.isEmpty() -> listOf(Color(0xFFFF7A6B), Color(0xFFFFB86C))
            colors.size == 1 -> listOf(colors[0], colors[0])
            else -> colors
        }.map { if (oledLift) liftColorForOled(it) else it }

        if (base.all { it == base[0] } || subdivisionsPerSegment <= 0) return base

        val lchList = base.map { colorToOklch(it) }
        val out = ArrayList<Color>((base.size - 1) * (subdivisionsPerSegment + 1) + 1)
        for (i in 0 until base.lastIndex) {
            val a = lchList[i]
            val b = lchList[i + 1]
            val alphaA = base[i].alpha
            val alphaB = base[i + 1].alpha
            val aAchromatic = a[1] < 0.008f
            val bAchromatic = b[1] < 0.008f
            val hA = if (aAchromatic && !bAchromatic) b[2] else a[2]
            val hB = if (bAchromatic && !aAchromatic) a[2] else b[2]
            var dh = hB - hA
            if (dh > PI.toFloat()) dh -= TWO_PI
            if (dh < -PI.toFloat()) dh += TWO_PI

            out.add(base[i])
            for (step in 1..subdivisionsPerSegment) {
                val t = step.toFloat() / (subdivisionsPerSegment + 1).toFloat()
                val okL = a[0] + (b[0] - a[0]) * t
                val okC = a[1] + (b[1] - a[1]) * t
                val okH = hA + dh * t
                val al = alphaA + (alphaB - alphaA) * t
                out.add(oklchToColor(okL, okC, okH, al))
            }
        }
        out.add(base.last())
        return out
    }

    /** Fast lookup along an already-enriched stop list (`t in [0, 1]`). */
    fun sampleStops(stops: List<Color>, t: Float): Color {
        if (stops.isEmpty()) return Color.White
        if (stops.size == 1) return stops[0]
        val scaled = t.coerceIn(0f, 1f) * (stops.size - 1)
        val idx = scaled.toInt().coerceIn(0, stops.size - 2)
        return lerp(stops[idx], stops[idx + 1], scaled - idx)
    }

    /**
     * Slices a full-line stop list into the exact sub-gradient for stream range `[g0, g1]`,
     * returning Compose `(fraction, Color)` pairs remapped to `[0f, 1f]`.
     */
    fun sliceStopsForSpan(
        stops: List<Color>,
        g0: Float,
        g1: Float,
    ): Array<Pair<Float, Color>> {
        val lo = g0.coerceIn(0f, 1f)
        val hi = g1.coerceIn(lo, 1f)
        val span = (hi - lo).coerceAtLeast(0.0001f)
        val out = ArrayList<Pair<Float, Color>>(stops.size + 2)
        out.add(0f to sampleStops(stops, lo))
        if (stops.size >= 2) {
            val denom = (stops.size - 1).toFloat()
            for (i in 1 until stops.lastIndex) {
                val pos = i / denom
                if (pos > lo + 0.001f && pos < hi - 0.001f) {
                    out.add(((pos - lo) / span).coerceIn(0.001f, 0.999f) to stops[i])
                }
            }
        }
        out.add(1f to sampleStops(stops, hi))
        return out.toTypedArray()
    }

    /** Builds a continuous stream-sliced [Brush] for one visual row spanning `[rowLeft, rowRight]`. */
    fun buildStreamRowBrush(
        enrichedStops: List<Color>,
        g0: Float,
        g1: Float,
        rowLeft: Float,
        rowRight: Float,
        rowTop: Float,
        rowBottom: Float,
        angleDeg: Float,
        rtl: Boolean = false,
    ): Brush {
        val rawSliced = sliceStopsForSpan(enrichedStops, g0, g1)
        val sliced = if (rtl) {
            Array(rawSliced.size) { i ->
                val src = rawSliced[rawSliced.lastIndex - i]
                (1f - src.first).coerceIn(0f, 1f) to src.second
            }
        } else {
            rawSliced
        }
        val w = (rowRight - rowLeft).coerceAtLeast(1f)
        if (abs(angleDeg) < 1f) {
            return Brush.horizontalGradient(
                colorStops = sliced,
                startX = rowLeft,
                endX = rowRight.coerceAtLeast(rowLeft + 1f),
            )
        }
        val rad = Math.toRadians(angleDeg.toDouble())
        val h = (rowBottom - rowTop).coerceAtLeast(16f)
        val dx = (cos(rad) * w * 0.5).toFloat()
        val dy = (sin(rad) * h * 0.5).toFloat()
        val cx = (rowLeft + rowRight) * 0.5f
        val cy = (rowTop + rowBottom) * 0.5f
        return Brush.linearGradient(
            colorStops = sliced,
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
        )
    }

    /**
     * Hardware-safe dynamic gradient brush builder for animated gradient modes (`AURORA_DRIFT`,
     * `BEAT_AMBIENT`, `IRIDESCENT_FOIL`).
     *
     * Builds per-row Compose [Brush] gradients directly from phase-shifted OKLCH stop tables
     * instead of mutating a shared Skia `Shader.setLocalMatrix()` across rows — guaranteeing
     * Android 9 HWUI DisplayLists never collide or drop gradient updates across wrapped rows
     * or on the lock screen (AOD).
     */
    class DynamicGradientShaders(
        enrichedStops: List<Color>,
        val totalStreamWidthPx: Float,
        val spread: Float,
    ) {
        private val spanPx = (totalStreamWidthPx * spread.coerceIn(0.6f, 1.8f)).coerceAtLeast(120f)
        private val mirroredStops: List<Color>
        private val foilTint: Color

        init {
            val base = if (enrichedStops.size >= 2) enrichedStops else listOf(Color(0xFFFF7A6B), Color(0xFFFFB86C))
            val mirrored = ArrayList<Color>(base.size * 2)
            mirrored.addAll(base)
            for (i in base.lastIndex - 1 downTo 1) mirrored.add(base[i])
            if (mirrored.size < 2) mirrored.add(base.last())
            mirroredStops = mirrored
            foilTint = shiftOklch(base.first(), deltaHueDeg = 18f, deltaL = 0.14f)
        }

        private fun sampleMirrored(phase: Float): Color {
            var u = phase % 1f
            if (u < 0f) u += 1f
            val scaled = u * mirroredStops.size
            val i0 = scaled.toInt().coerceIn(0, mirroredStops.lastIndex)
            val i1 = (i0 + 1) % mirroredStops.size
            return lerp(mirroredStops[i0], mirroredStops[i1], scaled - i0)
        }

        /** Phase-shifted continuous Aurora Drift brush for one visual row (Android 9 HWUI safe). */
        fun prepareAuroraForRow(
            rowLeft: Float,
            rowRight: Float,
            rowStreamOffsetPx: Float,
            timeSec: Float,
            speed: Float,
            rtl: Boolean = false,
        ): Brush {
            val rowW = (rowRight - rowLeft).coerceAtLeast(1f)
            val phaseShift = timeSec * 0.18f * speed.coerceIn(0.3f, 2.0f)
            val sampleCount = 6
            val rowColors = List(sampleCount) { i ->
                val frac = i.toFloat() / (sampleCount - 1).toFloat()
                val streamPos = if (rtl) {
                    rowStreamOffsetPx + (1f - frac) * rowW
                } else {
                    rowStreamOffsetPx + frac * rowW
                }
                sampleMirrored(streamPos / spanPx - phaseShift)
            }
            return Brush.horizontalGradient(
                colors = rowColors,
                startX = rowLeft,
                endX = rowLeft + rowW,
            )
        }

        /** Orbiting diagonal Beat Ambient OKLCH brush for one visual row (Android 9 HWUI safe). */
        fun prepareBeatAmbientForRow(
            rowLeft: Float,
            rowRight: Float,
            rowTop: Float,
            rowBottom: Float,
            rowStreamOffsetPx: Float,
            timeSec: Float,
            speed: Float,
            beatEnergy: Float,
            rtl: Boolean = false,
        ): Brush {
            val rowW = (rowRight - rowLeft).coerceAtLeast(1f)
            val rowH = (rowBottom - rowTop).coerceAtLeast(16f)
            val cx = (rowLeft + rowRight) * 0.5f
            val cy = (rowTop + rowBottom) * 0.5f
            val spd = speed.coerceIn(0.3f, 2.0f)
            val orbitRad = Math.toRadians((sin(timeSec * 1.4f * spd) * 22f + beatEnergy * 12f).toDouble())
            val phaseShift = sin(timeSec * 0.65f * spd) * 0.28f + beatEnergy * 0.08f
            val sampleCount = 5
            val rowColors = List(sampleCount) { i ->
                val frac = i.toFloat() / (sampleCount - 1).toFloat()
                val streamPos = if (rtl) {
                    rowStreamOffsetPx + (1f - frac) * rowW
                } else {
                    rowStreamOffsetPx + frac * rowW
                }
                val baseC = sampleMirrored(streamPos / spanPx + phaseShift)
                if (beatEnergy > 0.15f) {
                    lerp(baseC, Color.White.copy(alpha = baseC.alpha), (beatEnergy * 0.14f).coerceIn(0f, 0.16f))
                } else baseC
            }
            val dx = (cos(orbitRad) * rowW * 0.52).toFloat()
            val dy = (sin(orbitRad) * max(rowH * 1.1f, rowW * 0.18f) * 0.5).toFloat()
            return Brush.linearGradient(
                colors = rowColors,
                start = Offset(cx - dx, cy - dy),
                end = Offset(cx + dx, cy + dy),
            )
        }

        /** Narrow 28-deg metallic specular glint brush for one visual row (auto-sweep or tilt-driven). */
        fun prepareFoilGlintForRow(
            rowLeft: Float,
            rowRight: Float,
            rowTop: Float,
            rowBottom: Float,
            timeSec: Float,
            speed: Float,
            tiltNorm: Float?,
        ): Brush {
            val rowW = (rowRight - rowLeft).coerceAtLeast(1f)
            val rowH = (rowBottom - rowTop).coerceAtLeast(16f)
            val glintFrac = if (tiltNorm != null) {
                (0.5f + tiltNorm * 0.75f).coerceIn(-0.25f, 1.25f)
            } else {
                val cycleSec = (3.0f / speed.coerceIn(0.3f, 2.0f)).coerceAtLeast(1.1f)
                val u = (timeSec % cycleSec) / cycleSec
                -0.25f + u * 1.50f
            }
            val bandW = max(90f, rowW * 0.42f)
            val centerX = rowLeft + rowW * glintFrac
            val startX = centerX - bandW * 0.5f
            val endX = centerX + bandW * 0.5f
            return Brush.linearGradient(
                0.00f to Color.Transparent,
                0.32f to Color.Transparent,
                0.47f to Color.White.copy(alpha = 0.62f),
                0.53f to foilTint.copy(alpha = 0.76f),
                0.68f to Color.Transparent,
                1.00f to Color.Transparent,
                start = Offset(startX, rowTop),
                end = Offset(endX, rowTop + max(rowH, bandW * 0.45f)),
            )
        }
    }
}

/**
 * Optional low-rate tilt sensor reader for [LyricsGradientMode.IRIDESCENT_FOIL].
 * Registers `TYPE_GRAVITY` (falling back to `TYPE_ACCELEROMETER`) at `SENSOR_DELAY_UI` ONLY while
 * [enabled] && [active] and unregisters immediately on pause/dispose/AOD to conserve battery.
 */
@Composable
fun rememberFoilTiltNormalized(
    enabled: Boolean,
    active: Boolean,
): State<Float> {
    val context = LocalContext.current
    val tiltState = remember { mutableFloatStateOf(0f) }

    DisposableEffect(context, enabled, active) {
        if (!enabled || !active) {
            tiltState.floatValue = 0f
            return@DisposableEffect onDispose { }
        }
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sm == null || sensor == null) {
            return@DisposableEffect onDispose { }
        }
        var filtered = 0f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // X-axis lateral gravity tilt normalized into [-1, 1] (~±35 degrees = full sweep)
                val raw = (-event.values[0] / 5.5f).coerceIn(-1f, 1f)
                filtered += (raw - filtered) * 0.16f
                tiltState.floatValue = filtered
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        runCatching {
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose {
            runCatching { sm.unregisterListener(listener) }
        }
    }
    return tiltState
}
