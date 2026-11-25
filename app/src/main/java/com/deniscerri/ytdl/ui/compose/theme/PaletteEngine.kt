package com.deniscerri.ytdl.ui.compose.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeContent
import com.google.android.material.color.utilities.SchemeExpressive
import com.google.android.material.color.utilities.SchemeFidelity
import com.google.android.material.color.utilities.SchemeTonalSpot
import com.google.android.material.color.utilities.SchemeVibrant

/** How the seed is expanded into a tonal palette. Mirrors material-color-utilities. */
enum class PaletteVariant { TONAL_SPOT, VIBRANT, EXPRESSIVE, CONTENT, FIDELITY, NEUTRAL }

/** User-facing theme mode. DUSK and OLED are both dark, but with different surface tones. */
enum class ThemeMode { SYSTEM, LIGHT, DUSK, DARK, OLED }

private val roles = MaterialDynamicColors()

private fun DynamicColor.of(scheme: DynamicScheme): Color = Color(getArgb(scheme))

internal fun schemeFor(seed: Int, dark: Boolean, variant: PaletteVariant, contrast: Double): DynamicScheme {
    val hct = Hct.fromInt(seed)
    return when (variant) {
        PaletteVariant.TONAL_SPOT -> SchemeTonalSpot(hct, dark, contrast)
        PaletteVariant.VIBRANT -> SchemeVibrant(hct, dark, contrast)
        PaletteVariant.EXPRESSIVE -> SchemeExpressive(hct, dark, contrast)
        PaletteVariant.CONTENT -> SchemeContent(hct, dark, contrast)
        PaletteVariant.FIDELITY -> SchemeFidelity(hct, dark, contrast)
        PaletteVariant.NEUTRAL -> SchemeTonalSpot(Hct.from(hct.hue, 0.0, hct.tone), dark, contrast)
    }
}

private fun tone(hue: Double, chroma: Double, tone: Double): Color =
    Color(Hct.from(hue, chroma, tone).toInt())

/**
 * Dusk surface ladder. Stock dark uses 6 / 10 / 12 / 17 / 22; Dusk uses 14 / 18 / 20 / 24 / 26 so
 * cards read as "lifted" instead of merging into the background.
 */
fun ColorScheme.withSurfaceLadder(
    hue: Double,
    chroma: Double,
    surface: Double,
    dim: Double,
    bright: Double,
    lowest: Double,
    low: Double,
    container: Double,
    high: Double,
    highest: Double,
): ColorScheme = copy(
    surface = tone(hue, chroma, surface),
    background = tone(hue, chroma, surface),
    surfaceDim = tone(hue, chroma, dim),
    surfaceBright = tone(hue, chroma, bright),
    surfaceContainerLowest = tone(hue, chroma, lowest),
    surfaceContainerLow = tone(hue, chroma, low),
    surfaceContainer = tone(hue, chroma, container),
    surfaceContainerHigh = tone(hue, chroma, high),
    surfaceContainerHighest = tone(hue, chroma, highest),
)

fun ColorScheme.toDusk(neutralHue: Double, neutralChroma: Double): ColorScheme =
    withSurfaceLadder(neutralHue, neutralChroma.coerceAtLeast(14.0), 14.0, 10.0, 30.0, 11.0, 14.0, 19.0, 23.0, 27.0)

fun ColorScheme.toOled(): ColorScheme = copy(
    surface = Color.Black,
    background = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0F0F14),
    surfaceContainer = Color(0xFF16161D),
    surfaceContainerHigh = Color(0xFF1E1E26),
    surfaceContainerHighest = Color(0xFF262630),
    outlineVariant = Color(0xFF33333E),
)

private data class SchemeCacheKey(
    val seed: Int,
    val dark: Boolean,
    val variant: PaletteVariant,
    val contrast: Double,
    val secondarySeed: Int?,
    val tertiarySeed: Int?,
)

private val schemeCache = HashMap<SchemeCacheKey, ColorScheme>(32)

/**
 * Full Material 3 colour scheme from one primary seed and optional secondary/tertiary overrides.
 *
 * Every role is taken from material-color-utilities, including the surface containers and the
 * `*Fixed` roles that `darkColorScheme()` / `lightColorScheme()` would otherwise leave at the
 * baseline purple.
 */
fun buildColorScheme(
    seed: Int,
    dark: Boolean,
    variant: PaletteVariant = PaletteVariant.TONAL_SPOT,
    contrast: Double = 0.0,
    secondarySeed: Int? = null,
    tertiarySeed: Int? = null,
): ColorScheme {
    val key = SchemeCacheKey(seed, dark, variant, contrast, secondarySeed, tertiarySeed)
    synchronized(schemeCache) {
        schemeCache[key]?.let { return it }
    }

    val hct = Hct.fromInt(seed)
    val s = schemeFor(seed, dark, variant, contrast)
    val secScheme = secondarySeed?.let { schemeFor(it, dark, variant, contrast) }
    val terScheme = tertiarySeed?.let { schemeFor(it, dark, variant, contrast) }
    val base = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = roles.primary().of(s),
        onPrimary = roles.onPrimary().of(s),
        primaryContainer = roles.primaryContainer().of(s),
        onPrimaryContainer = roles.onPrimaryContainer().of(s),
        inversePrimary = roles.inversePrimary().of(s),
        primaryFixed = roles.primaryFixed().of(s),
        primaryFixedDim = roles.primaryFixedDim().of(s),
        onPrimaryFixed = roles.onPrimaryFixed().of(s),
        onPrimaryFixedVariant = roles.onPrimaryFixedVariant().of(s),
        secondary = if (secScheme != null) roles.primary().of(secScheme) else roles.secondary().of(s),
        onSecondary = if (secScheme != null) roles.onPrimary().of(secScheme) else roles.onSecondary().of(s),
        secondaryContainer = if (secScheme != null) roles.primaryContainer().of(secScheme) else roles.secondaryContainer().of(s),
        onSecondaryContainer = if (secScheme != null) roles.onPrimaryContainer().of(secScheme) else roles.onSecondaryContainer().of(s),
        secondaryFixed = if (secScheme != null) roles.primaryFixed().of(secScheme) else roles.secondaryFixed().of(s),
        secondaryFixedDim = if (secScheme != null) roles.primaryFixedDim().of(secScheme) else roles.secondaryFixedDim().of(s),
        onSecondaryFixed = if (secScheme != null) roles.onPrimaryFixed().of(secScheme) else roles.onSecondaryFixed().of(s),
        onSecondaryFixedVariant = if (secScheme != null) roles.onPrimaryFixedVariant().of(secScheme) else roles.onSecondaryFixedVariant().of(s),
        tertiary = if (terScheme != null) roles.primary().of(terScheme) else roles.tertiary().of(s),
        onTertiary = if (terScheme != null) roles.onPrimary().of(terScheme) else roles.onTertiary().of(s),
        tertiaryContainer = if (terScheme != null) roles.primaryContainer().of(terScheme) else roles.tertiaryContainer().of(s),
        onTertiaryContainer = if (terScheme != null) roles.onPrimaryContainer().of(terScheme) else roles.onTertiaryContainer().of(s),
        tertiaryFixed = if (terScheme != null) roles.primaryFixed().of(terScheme) else roles.tertiaryFixed().of(s),
        tertiaryFixedDim = if (terScheme != null) roles.primaryFixedDim().of(terScheme) else roles.tertiaryFixedDim().of(s),
        onTertiaryFixed = if (terScheme != null) roles.onPrimaryFixed().of(terScheme) else roles.onTertiaryFixed().of(s),
        onTertiaryFixedVariant = if (terScheme != null) roles.onPrimaryFixedVariant().of(terScheme) else roles.onTertiaryFixedVariant().of(s),
        error = roles.error().of(s),
        onError = roles.onError().of(s),
        errorContainer = roles.errorContainer().of(s),
        onErrorContainer = roles.onErrorContainer().of(s),
        background = roles.background().of(s),
        onBackground = roles.onBackground().of(s),
        surface = roles.surface().of(s),
        onSurface = roles.onSurface().of(s),
        surfaceVariant = roles.surfaceVariant().of(s),
        onSurfaceVariant = roles.onSurfaceVariant().of(s),
        surfaceTint = roles.surfaceTint().of(s),
        inverseSurface = roles.inverseSurface().of(s),
        inverseOnSurface = roles.inverseOnSurface().of(s),
        outline = roles.outline().of(s),
        outlineVariant = roles.outlineVariant().of(s),
        surfaceBright = roles.surfaceBright().of(s),
        surfaceDim = roles.surfaceDim().of(s),
        surfaceContainerLowest = roles.surfaceContainerLowest().of(s),
        surfaceContainerLow = roles.surfaceContainerLow().of(s),
        surfaceContainer = roles.surfaceContainer().of(s),
        surfaceContainerHigh = roles.surfaceContainerHigh().of(s),
        surfaceContainerHighest = roles.surfaceContainerHighest().of(s),
        scrim = Color.Black,
    )
    val result = if (variant == PaletteVariant.NEUTRAL) {
        base
    } else {
        val neutralHue = s.neutralPalette.hue
        val chroma = if (dark) 11.0.coerceAtMost(hct.chroma * 0.40) else 6.0.coerceAtMost(hct.chroma * 0.22)
        if (dark) {
            base.withSurfaceLadder(
                hue = neutralHue,
                chroma = chroma,
                surface = 7.0,
                dim = 6.0,
                bright = 19.0,
                lowest = 4.0,
                low = 9.0,
                container = 14.0,
                high = 18.0,
                highest = 22.0,
            )
        } else {
            base.withSurfaceLadder(
                hue = neutralHue,
                chroma = chroma,
                surface = 98.0,
                dim = 88.0,
                bright = 99.0,
                lowest = 100.0,
                low = 96.0,
                container = 94.0,
                high = 92.0,
                highest = 90.0,
            )
        }
    }

    synchronized(schemeCache) {
        if (schemeCache.size > 48) schemeCache.clear()
        schemeCache[key] = result
    }
    return result
}
