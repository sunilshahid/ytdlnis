package com.deniscerri.ytdl.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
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
    ) {
        fun gradientStops(): List<Int> = listOf(primary, secondary, tertiary).distinct().let { list ->
            if (list.size >= 2) list else listOf(primary, tertiary)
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
     * artwork's dominant color clamped for readability on the dark sheet background.
     */
    suspend fun lyricsPalette(context: Context, item: PlaybackItem?): LyricsPalette {
        val configured = configuredColor(context)
        if (configured != null) {
            val active = clampForContrast(configured, minLuminance = 0.38f)
            return LyricsPalette(base = soften(active), active = active)
        }
        val accent = item?.let { dominantArtworkColor(context, it) }
            ?: Color.WHITE
        // Same vivid treatment the system media-notification tint applies to the artwork.
        val active = clampForContrast(vibrant(accent), minLuminance = 0.42f)
        return LyricsPalette(base = soften(active), active = active)
    }

    /** Dominant artwork color for the glow behind the artwork card. */
    suspend fun artworkGlowColor(context: Context, item: PlaybackItem?): Int? {
        item ?: return null
        return dominantArtworkColor(context, item)
            ?.let { clampForContrast(vibrant(it), minLuminance = 0.34f) }
    }

    /** Multi-stop palette from cover art for Theme Engine gradients & visualizers. */
    suspend fun lyricsArtPalette(context: Context, item: PlaybackItem?): LyricsArtPalette? {
        item ?: return null
        artPaletteCache.get(item.mediaId)?.let { return it }
        val bitmap = PlaybackArtworkLoader.bitmapFor(context, item) ?: return null
        val palette = extractArtPalette(bitmap) ?: return null
        artPaletteCache.put(item.mediaId, palette)
        colorCache.put(item.mediaId, palette.primary)
        return palette
    }

    fun extractArtPalette(bitmap: Bitmap): LyricsArtPalette? {
        if (bitmap.isRecycled) return null
        val size = 48
        val scaled = runCatching {
            if (bitmap.width <= size && bitmap.height <= size) bitmap
            else Bitmap.createScaledBitmap(bitmap, size, size, true)
        }.getOrNull() ?: return null

        val counts = HashMap<Int, Int>(256)
        val sums = HashMap<Int, LongArray>(256)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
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
        if (scaled !== bitmap) scaled.recycle()
        if (counts.isEmpty()) return null

        val scored = counts.entries.map { (bucket, count) ->
            val sum = sums.getValue(bucket)
            val r = (sum[0] / sum[3]).toInt()
            val g = (sum[1] / sum[3]).toInt()
            val b = (sum[2] / sum[3]).toInt()
            val hsv = FloatArray(3)
            Color.RGBToHSV(r, g, b, hsv)
            val score = count * (hsv[1] + 0.08f) * max(0.14f, 1f - abs(hsv[2] - 0.52f) * 1.5f)
            Triple(Color.rgb(r, g, b), hsv[0], score)
        }.sortedByDescending { it.third }

        val firstRaw = scored.first().first
        val firstHue = scored.first().second
        val secondRaw = scored.firstOrNull { (_, hue, _) ->
            val d = abs(hue - firstHue)
            min(d, 360f - d) >= 28f
        }?.first ?: shiftHue(firstRaw, 32f)
        val thirdRaw = scored.firstOrNull { (color, hue, _) ->
            val d1 = abs(hue - firstHue)
            val secHsv = FloatArray(3)
            Color.colorToHSV(secondRaw, secHsv)
            val d2 = abs(hue - secHsv[0])
            color != firstRaw && color != secondRaw && min(d1, 360f - d1) >= 48f && min(d2, 360f - d2) >= 24f
        }?.first ?: shiftHue(secondRaw, 38f)

        val primary = clampForContrast(vibrant(firstRaw), minLuminance = 0.44f)
        val secondary = clampForContrast(vibrant(secondRaw), minLuminance = 0.42f)
        val tertiary = clampForContrast(vibrant(thirdRaw), minLuminance = 0.40f)
        return LyricsArtPalette(
            primary = primary,
            secondary = secondary,
            tertiary = tertiary,
            base = soften(primary),
            active = primary
        )
    }

    private fun shiftHue(color: Int, deltaDeg: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + deltaDeg) % 360f
        hsv[1] = max(hsv[1], 0.55f)
        hsv[2] = max(hsv[2], 0.72f)
        return Color.HSVToColor(hsv)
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
        if (bitmap.isRecycled) return null
        val size = 48
        val scaled = runCatching {
            if (bitmap.width <= size && bitmap.height <= size) bitmap
            else Bitmap.createScaledBitmap(bitmap, size, size, true)
        }.getOrNull() ?: return null

        val counts = HashMap<Int, Int>(256)
        val sums = HashMap<Int, LongArray>(256)
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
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
        if (scaled !== bitmap) scaled.recycle()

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
