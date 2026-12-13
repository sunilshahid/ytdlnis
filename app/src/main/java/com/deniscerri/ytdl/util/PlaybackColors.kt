package com.deniscerri.ytdl.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shared artwork-derived colors for the audio player and lyrics surfaces.
 *
 * The "Default (from artwork)" lyrics color and the artwork glow both come from the same
 * dominant-color extraction: downscale the artwork, cluster its pixels, and pick the most
 * common cluster with a preference for vivid, mid-brightness colors.
 */
object PlaybackColors {

    private val colorCache = androidx.collection.LruCache<String, Int>(256)
    private val artPaletteCache = androidx.collection.LruCache<String, LyricsArtPalette>(128)

    fun cachedColor(key: String): Int? = colorCache.get(key)

    fun putCachedColor(key: String, color: Int) {
        colorCache.put(key, color)
    }

    data class LyricsPalette(val base: Int, val active: Int)

    data class LyricsArtPalette(
        val primary: Int,
        val secondary: Int,
        val tertiary: Int,
        val base: Int,
        val active: Int,
        val hasThirdStop: Boolean = true,
        val inactiveTint: Int = base,
    ) {
        fun gradientStops(): List<Int> {
            val raw = if (hasThirdStop) listOf(primary, secondary, tertiary) else listOf(primary, secondary)
            val distinct = raw.distinct()
            return if (distinct.size >= 2) distinct else listOf(primary, secondary)
        }
    }

    /** Reads the `lyrics_text_color` preference. Returns null for "default (from artwork)". */
    fun configuredColor(context: Context): Int? {
        val value = androidx.preference.PreferenceManager
            .getDefaultSharedPreferences(context)
            .getString("lyrics_text_color", "default") ?: "default"
        if (value.isBlank() || value == "default") return null
        return runCatching { Color.parseColor(value) }.getOrNull()
    }

    /**
     * Resolves the lyrics palette for an item: the user's fixed color when set, otherwise the
     * artwork's dominant color normalized in HSL space for vivid readability on dark backgrounds.
     */
    suspend fun lyricsPalette(context: Context, item: PlaybackItem?): LyricsPalette {
        val configured = configuredColor(context)
        if (configured != null) {
            val active = normalizeForGlow(configured, minSat = 0.50f, minLight = 0.56f, maxLight = 0.82f)
            return LyricsPalette(base = soften(active), active = active)
        }
        val accent = item?.let { dominantArtworkColor(context, it) }
            ?: Color.WHITE
        val active = normalizeForGlow(accent, minSat = 0.58f, minLight = 0.56f, maxLight = 0.78f)
        return LyricsPalette(base = soften(active), active = active)
    }

    /** Dominant artwork color for the glow behind the artwork card (vivid HSL, never white-washed). */
    suspend fun artworkGlowColor(context: Context, item: PlaybackItem?): Int? {
        item ?: return null
        return dominantArtworkColor(context, item)
            ?.let { normalizeForGlow(it, minSat = 0.56f, minLight = 0.48f, maxLight = 0.68f) }
    }

    /** Multi-stop palette from cover art for Theme Engine gradients, Audio glow & visualizers. */
    suspend fun lyricsArtPalette(context: Context, item: PlaybackItem?): LyricsArtPalette? {
        item ?: return null
        artPaletteCache.get(item.mediaId)?.let { return it }
        val bitmap = PlaybackArtworkLoader.bitmapFor(context, item) ?: return null
        val palette = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            extractArtPalette(bitmap)
        } ?: return null
        artPaletteCache.put(item.mediaId, palette)
        return palette
    }

    private fun prepareSoftwareSample(bitmap: Bitmap, size: Int): Bitmap? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val isHardware = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        val softwareSource = if (isHardware) {
            runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return null
        } else {
            bitmap
        }
        val scaled = runCatching {
            if (softwareSource.width <= size && softwareSource.height <= size) {
                softwareSource
            } else {
                Bitmap.createScaledBitmap(softwareSource, size, size, true)
            }
        }.getOrNull()
        if (softwareSource !== bitmap && scaled !== softwareSource) {
            softwareSource.recycle()
        }
        return scaled
    }

    fun extractArtPalette(bitmap: Bitmap): LyricsArtPalette? {
        val scaled = prepareSoftwareSample(bitmap, 48) ?: return null

        val counts = HashMap<Int, Int>(256)
        val sums = HashMap<Int, LongArray>(256)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        val readOk = runCatching { scaled.getPixels(pixels, 0, w, 0, 0, w, h) }.isSuccess
        if (scaled !== bitmap) scaled.recycle()
        if (!readOk) return null
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 32) continue
            val bucket = quantize(pixel)
            counts[bucket] = (counts[bucket] ?: 0) + 1
            val sum = sums.getOrPut(bucket) { LongArray(4) }
            sum[0] += Color.red(pixel)
            sum[1] += Color.green(pixel)
            sum[2] += Color.blue(pixel)
            sum[3] += 1
        }
        if (counts.isEmpty()) return null

        val totalPixels = counts.values.sum().coerceAtLeast(1)
        val scored = counts.entries.map { (bucket, count) ->
            val sum = sums.getValue(bucket)
            val r = (sum[0] / sum[3]).toInt()
            val g = (sum[1] / sum[3]).toInt()
            val b = (sum[2] / sum[3]).toInt()
            val hsl = FloatArray(3)
            ColorUtils.RGBToHSL(r, g, b, hsl)
            val satWeight = hsl[1] * 1.45f + 0.06f
            val lightWeight = max(0.14f, 1f - abs(hsl[2] - 0.50f) * 1.65f)
            val score = count * satWeight * lightWeight
            Triple(Color.rgb(r, g, b), hsl[0], Pair(score, count))
        }.sortedByDescending { it.third.first }

        val firstRaw = scored.first().first
        val firstHue = scored.first().second
        val minCountThreshold = (totalPixels * 0.015f).toInt().coerceAtLeast(4)

        val secondCandidate = scored.firstOrNull { (color, hue, meta) ->
            val d = abs(hue - firstHue)
            val hueDist = min(d, 360f - d)
            meta.second >= minCountThreshold && hueDist >= 24f && rgbManhattan(color, firstRaw) >= 60
        }?.first

        val primary = normalizeForGlow(firstRaw, minSat = 0.58f, minLight = 0.56f, maxLight = 0.76f)
        val secondary = if (secondCandidate != null) {
            normalizeForGlow(secondCandidate, minSat = 0.56f, minLight = 0.56f, maxLight = 0.78f)
        } else {
            // Monochromatic artwork: preserve exact hue and lift lightness instead of inventing fake hues
            stepLightness(primary, deltaL = 0.16f)
        }

        val secHsl = FloatArray(3)
        ColorUtils.colorToHSL(secondary, secHsl)
        val thirdCandidate = scored.firstOrNull { (color, hue, meta) ->
            val d1 = abs(hue - firstHue)
            val d2 = abs(hue - secHsl[0])
            meta.second >= minCountThreshold &&
                min(d1, 360f - d1) >= 38f &&
                min(d2, 360f - d2) >= 24f &&
                rgbManhattan(color, firstRaw) >= 60 &&
                rgbManhattan(color, secondCandidate ?: firstRaw) >= 60
        }?.first

        val hasThird = thirdCandidate != null
        val tertiary = if (thirdCandidate != null) {
            normalizeForGlow(thirdCandidate, minSat = 0.54f, minLight = 0.55f, maxLight = 0.78f)
        } else {
            secondary
        }
        val inactiveTint = mutedTintFrom(firstRaw)
        return LyricsArtPalette(
            primary = primary,
            secondary = secondary,
            tertiary = tertiary,
            base = inactiveTint,
            active = primary,
            hasThirdStop = hasThird,
            inactiveTint = inactiveTint,
        )
    }

    private fun rgbManhattan(a: Int, b: Int): Int {
        return abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))
    }

    /**
     * Adjusts an artwork swatch in HSL space so vivid reds, blues, and purples stay richly
     * saturated and luminous on dark/OLED backdrops instead of washing out toward white.
     */
    fun normalizeForGlow(
        color: Int,
        minSat: Float = 0.58f,
        minLight: Float = 0.56f,
        maxLight: Float = 0.78f,
    ): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        if (hsl[1] >= 0.08f) {
            hsl[1] = hsl[1].coerceAtLeast(minSat).coerceAtMost(0.95f)
        }
        hsl[2] = hsl[2].coerceIn(minLight, maxLight)
        return ColorUtils.HSLToColor(hsl)
    }

    private fun stepLightness(color: Int, deltaL: Float): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        val target = hsl[2] + deltaL
        hsl[2] = if (target <= 0.88f) target.coerceIn(0.45f, 0.88f) else (hsl[2] - deltaL).coerceIn(0.42f, 0.82f)
        return ColorUtils.HSLToColor(hsl)
    }

    private fun mutedTintFrom(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = min(hsl[1] * 0.45f, 0.36f)
        hsl[2] = hsl[2].coerceIn(0.66f, 0.84f)
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * Matches the boldness of the system notification tint: raises saturation so pale artwork
     * still yields a clearly visible accent, and keeps value in a mid-to-bright band.
     */
    fun vibrant(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 1.35f + 0.06f).coerceIn(0f, 1f)
        hsv[2] = hsv[2].coerceIn(0.5f, 1f)
        return Color.HSVToColor(hsv)
    }

    private suspend fun dominantArtworkColor(context: Context, item: PlaybackItem): Int? {
        val cacheKey = item.mediaId
        colorCache.get(cacheKey)?.let { return it }
        val bitmap = PlaybackArtworkLoader.bitmapFor(context, item) ?: return null
        val extracted = extractDominant(bitmap) ?: return null
        colorCache.put(cacheKey, extracted)
        return extracted
    }

    /**
     * Quantizes the bitmap to a 4-bit-per-channel grid and scores clusters by how often they
     * appear weighted by vividness (saturation) and mid-brightness. No androidx.palette needed.
     */
    fun extractDominant(bitmap: Bitmap): Int? {
        val scaled = prepareSoftwareSample(bitmap, 48) ?: return null

        val counts = HashMap<Int, Int>(256)
        val sums = HashMap<Int, LongArray>(256)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        val readOk = runCatching { scaled.getPixels(pixels, 0, w, 0, 0, w, h) }.isSuccess
        if (scaled !== bitmap) scaled.recycle()
        if (!readOk) return null
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 32) continue
            val bucket = quantize(pixel)
            counts[bucket] = (counts[bucket] ?: 0) + 1
            val sum = sums.getOrPut(bucket) { LongArray(4) }
            sum[0] += Color.red(pixel)
            sum[1] += Color.green(pixel)
            sum[2] += Color.blue(pixel)
            sum[3] += 1
        }

        var bestBucket = -1
        var bestScore = 0f
        for ((bucket, count) in counts) {
            val sum = sums.getValue(bucket)
            val r = (sum[0] / sum[3]).toInt()
            val g = (sum[1] / sum[3]).toInt()
            val b = (sum[2] / sum[3]).toInt()
            val hsv = FloatArray(3)
            Color.RGBToHSV(r, g, b, hsv)
            val vividness = hsv[1]
            val midBrightness = 1f - abs(hsv[2] - 0.5f) * 1.6f
            val score = count * vividness * max(0.12f, midBrightness)
            if (score > bestScore) {
                bestScore = score
                bestBucket = bucket
            }
        }
        if (bestBucket < 0) return null
        val sum = sums.getValue(bestBucket)
        val total = sum[3].toInt().coerceAtLeast(1)
        return Color.rgb(
            (sum[0] / total).toInt(),
            (sum[1] / total).toInt(),
            (sum[2] / total).toInt()
        )
    }

    private fun quantize(pixel: Int): Int {
        val r = (Color.red(pixel) shr 4) and 0xF
        val g = (Color.green(pixel) shr 4) and 0xF
        val b = (Color.blue(pixel) shr 4) and 0xF
        return (r shl 8) or (g shl 4) or b
    }

    /** Blends the color toward white until its relative luminance reaches [minLuminance]. */
    fun clampForContrast(color: Int, minLuminance: Float): Int {
        var current = color
        var blend = 0f
        while (luminance(current) < minLuminance && blend < 1f) {
            blend += 0.08f
            current = blendTowardWhite(color, blend)
        }
        return current
    }

    /** Mutes the color toward the surface color so inactive text stays secondary. */
    fun soften(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1] * 0.45f
        hsv[2] = max(hsv[2], 0.72f) * 0.92f
        return Color.HSVToColor(hsv)
    }

    private fun blendTowardWhite(color: Int, fraction: Float): Int {
        fun channel(c: Int) = c + ((255 - c) * fraction).toInt()
        return Color.rgb(
            channel(Color.red(color)).coerceIn(0, 255),
            channel(Color.green(color)).coerceIn(0, 255),
            channel(Color.blue(color)).coerceIn(0, 255)
        )
    }

    /** sRGB relative luminance, cheap variant. */
    fun luminance(color: Int): Float {
        fun channel(c: Int): Float {
            val v = c / 255f
            return if (v <= 0.03928f) v / 12.92f else Math.pow((v + 0.055) / 1.055, 2.4)
                .toFloat()
        }
        val r = channel(Color.red(color))
        val g = channel(Color.green(color))
        val b = channel(Color.blue(color))
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}
