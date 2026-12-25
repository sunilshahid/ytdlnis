package com.deniscerri.ytdl.lyrics.theme

import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

enum class LyricsAlignment(val label: String) {
    LEFT("Left"),
    CENTER("Center"),
    RIGHT("Right")
}

enum class LyricsLineAnimation(val label: String, val description: String) {
    NONE("None", "Lines appear immediately without extra entrance motion."),
    FADE("Fade", "Lines gracefully cross-fade into each other — quiet and seamless."),
    SLIDE_UP("Slide up", "New lines glide smoothly upward into focus."),
    WIPE("Wipe", "Each active line reveals smoothly from start to finish."),
    SCALE("Scale", "Active line gently scales up as focus lands on it."),
    CASCADE("Word cascade", "Words rise in a staggered waterfall cascade one after another."),
    ZOOM_IN("Zoom in", "Crisp zoom-in emphasis on the entering lyric line."),
    DROP("Drop", "Active line drops softly down into reading position."),
    EXPAND_FROM_CENTER("Expand from center", "Line blooms outward from its center anchor."),
    FOCUS_PULL("Focus pull", "Cinema depth-of-field pull sharpening cleanly into crisp focus."),
    SPLIT_FLAP_3D("3D Split-flap", "Smooth 3D perspective tilt-in from below like a luxury hi-fi display."),
    ELASTIC_TRACKING("Elastic tracking", "Line springs upward while letter-spacing gently settles inward."),
    GLOW_BLOOM("Glow bloom", "Incoming line blooms softly out of an accent halo into sharp text."),
    SLIDE_SWIPE("Slide swipe", "Subtle horizontal glide entering from your text alignment edge.")
}

enum class LyricsWordEffect(val label: String, val description: String) {
    NONE("No animation", "No word-by-word reveal — the whole line lights up in the active colour at once."),
    BOUNCE("Bounce", "Words hop upward with a playful spring arc as the singer reaches them."),
    LETTER_BY_LETTER("Letter by letter", "Individual letters illuminate and lift sequentially across each sung word."),
    COLOR_FADE("Color fade", "Words smoothly cross-fade from crisp neutral grey into the active colour."),
    INSTANT_SWAP("Instant swap", "Crisp beat-matched switch on each word attack."),
    GLOW("Glow", "Words illuminate with a soft ambient bloom halo as they are sung."),
    WIPE("Wipe", "Continuous smooth feathered gradient sweep across each syllable and word."),
    PULSE("Pulse", "Words gently swell and settle in rhythm with the vocal sweep."),
    WAVE("Wave", "Fluid continuous multi-word sine wave undulating smoothly along active words.")
}

enum class LyricsWordHighlightStyle(val label: String, val description: String) {
    KARAOKE_GLOW_SWEEP(
        "Karaoke glow sweep",
        "Continuous glowing sweep with upgraded smooth motion and multi-row OKLCH colour ribbon."
    ),
    CLEAN_WORD_FILL(
        "Clean word-by-word fill",
        "Light stays 100% inside glyphs with razor-crisp Wipe, contour-hugging Glow, and per-letter specular kinetic flash."
    )
}

enum class LyricsLineSpacingPreset(val label: String, val gapDp: Int) {
    COMPACT("Compact", 12),
    BALANCED("Balanced", 24),
    AIRY("Airy", 34),
    POSTER("Poster", 48),
}

enum class LyricsInactiveContrast(
    val label: String,
    val description: String,
    val neighborAlpha: Float,
    val farAlpha: Float,
    val unlitAlpha: Float,
) {
    OLED_DIM(
        "OLED Dim",
        "Deep charcoal inactive lines so glowing active text commands full focus.",
        neighborAlpha = 0.42f,
        farAlpha = 0.22f,
        unlitAlpha = 0.58f,
    ),
    BALANCED(
        "Balanced",
        "Clean hierarchy between illuminated lyrics and visible previous/next lines.",
        neighborAlpha = 0.56f,
        farAlpha = 0.30f,
        unlitAlpha = 0.68f,
    ),
    CLASSIC(
        "Classic",
        "Higher brightness on surrounding previous and upcoming lyric lines.",
        neighborAlpha = 0.72f,
        farAlpha = 0.42f,
        unlitAlpha = 0.78f,
    ),
}

enum class LyricsGradientMode(val label: String, val subtitle: String) {
    STREAM_OKLCH(
        "Stream Ribbon (OKLCH)",
        "Unbroken perceptually vivid colour ribbon flowing continuously across wrapped rows."
    ),
    AURORA_DRIFT(
        "Aurora Drift",
        "Slow living gradient glide that flows continuously inside illuminated letters."
    ),
    SPECULAR_PRISM(
        "Specular Prism",
        "Luminous white-hot core highlight at the vocal frontier with subtle prismatic edge shift."
    ),
    BEAT_AMBIENT(
        "Beat Ambient",
        "Orbiting diagonal OKLCH gradient that gently shifts angle and warmth with the rhythm."
    ),
    IRIDESCENT_FOIL(
        "Iridescent Foil",
        "Luxury metallic specular sheen gliding across sung letter strokes."
    ),
}

enum class VisualizerStyle(val label: String) {
    LIQUID_BEADS("Tide Pearls"),
    BARS("Bars"),
    MIRROR("Mirror"),
    WAVE("Wave"),
    DOTS("Dots"),
    RADIAL("Radial"),
    SPECTRUM("Spectrum"),
    AURORA("Aurora"),
    PULSE_RINGS("Pulse Rings"),
    STARLIGHT("Starlight"),
    LED_PEAKS("LED Peaks"),
    SILK_WAVE("Silk Wave"),
    NEBULA_MIST("Nebula Mist"),
    VINYL_ARCS("Vinyl Arcs"),
    FIREFLIES("Fireflies"),
    DNA_HELIX("DNA Helix"),
    CONCERT_BEAMS("Concert Beams"),
    HORIZON_DUNES("Horizon Dunes")
}

enum class FloatingTapAction(val label: String, val description: String) {
    OPEN_LYRICS("Open the lyrics", "Tapping the bubble opens the floating lyrics window."),
    OPEN_PLAYER("Open full player", "Tapping jumps directly into YTDLnis Audio Player."),
    TOGGLE_PLAY_PAUSE("Play / Pause", "Tapping toggles playback of the current track."),
    PASS_THROUGH("Pass-through touches", "Tapping passes touches straight through the card to apps underneath."),
    HIDE("Hide floating overlay", "Tapping hides the floating lyrics until re-enabled.")
}

enum class AodElementId(val label: String) {
    CLOCK_DIGITAL("Digital clock"),
    CLOCK_ANALOG("Analog clock"),
    ALBUM_ART("Album art"),
    WEATHER("Weather"),
    PHOTO("Photo"),
    LYRICS("Lyrics"),
    PROGRESS_BAR("Progress bar"),
    CONTROLS("Media controls"),
    SONG_INFO("Song info"),
    VISUALIZER("Visualizer")
}

enum class AodAlbumArtStyle(val label: String) {
    SQUARE("Square box"),
    SPINNING_DISC("Spinning disc"),
    STATIC_DISC("Static disc")
}

enum class AodPhotoMode(val label: String) {
    SINGLE("Single photo"),
    ALBUM("Album cycle")
}

data class AodElementPlacement(
    val id: AodElementId,
    val xFrac: Float,
    val yFrac: Float,
    val wFrac: Float,
    val hFrac: Float,
    val visible: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id.name)
        put("x", xFrac.toDouble())
        put("y", yFrac.toDouble())
        put("w", wFrac.toDouble())
        put("h", hFrac.toDouble())
        put("v", visible)
    }

    companion object {
        fun fromJson(obj: JSONObject): AodElementPlacement? {
            val rawId = obj.optString("id", "")
            val id = when (rawId) {
                "CLOCK" -> AodElementId.CLOCK_DIGITAL
                else -> runCatching { AodElementId.valueOf(rawId) }.getOrNull()
            } ?: return null
            return AodElementPlacement(
                id = id,
                xFrac = obj.optDouble("x", 0.08).toFloat().coerceIn(0.0f, 0.92f),
                yFrac = obj.optDouble("y", 0.1).toFloat().coerceIn(0.0f, 0.92f),
                wFrac = obj.optDouble("w", 0.84).toFloat().coerceIn(0.14f, 1.0f),
                hFrac = obj.optDouble("h", 0.16).toFloat().coerceIn(0.05f, 0.90f),
                visible = obj.optBoolean("v", true)
            )
        }
    }
}

data class GradientPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val pairHint: String,
    val colors: List<Int>,
    val angleDeg: Float = 0f
)

data class LyricsFontOption(
    val id: String,
    val displayName: String,
    val googleQuery: String? = null,
    val category: String = "Modern Sans",
    val sampleText: String = "Feel the rhythm tonight",
)

data class LyricsThemeConfig(
    // Overlay / AOD master switches
    val overlayMasterEnabled: Boolean = false,
    val batterySaverAware: Boolean = true,
    val showLyricNotification: Boolean = false,
    // Floating overlay settings
    val floatingEnabled: Boolean = false,
    val floatingBubbleMode: Boolean = false,
    val floatingOpenFullScreen: Boolean = false,
    val floatingHideResizeHandles: Boolean = false,
    val floatingTapAction: FloatingTapAction = FloatingTapAction.OPEN_LYRICS,
    val floatingCardWidthDp: Int = 320,
    val floatingCardHeightDp: Int = 250,
    val floatingBgOpacity: Float = 0.90f,
    val floatingTextOpacity: Float = 1.0f,
    // AOD settings
    val aodEnabled: Boolean = true,
    val aodClockAboveLyrics: Boolean = true,
    val aodAutoBrightness: Boolean = true,
    val aodBrightness: Float = 0.30f,
    val aodBlurredArtBg: Boolean = false,
    val aodBlurStrength: Float = 0.65f,
    val aodShowRomanization: Boolean = true,
    val autoDismissNoLyrics: Boolean = false,
    val aodAlbumArtStyle: AodAlbumArtStyle = AodAlbumArtStyle.SPINNING_DISC,
    val aodWeatherCity: String = "",
    val aodWeatherLat: Double = Double.NaN,
    val aodWeatherLon: Double = Double.NaN,
    val aodWeatherUseFahrenheit: Boolean = false,
    val aodPhotoUris: List<String> = emptyList(),
    val aodPhotoMode: AodPhotoMode = AodPhotoMode.SINGLE,
    val aodPhotoCycleSec: Int = 30,
    val aodLayout: List<AodElementPlacement> = DEFAULT_AOD_LAYOUT,
    // Colors & Gradients
    val useAlbumArtColors: Boolean = true,
    val inactiveColorArgb: Int = 0xFF8E8E93.toInt(),
    val inactiveContrast: LyricsInactiveContrast = LyricsInactiveContrast.BALANCED,
    val activeColorArgb: Int = 0xFFFF7A6B.toInt(),
    val useActiveGradient: Boolean = true,
    val gradientPresetId: String = "mango",
    val gradientMode: LyricsGradientMode = LyricsGradientMode.STREAM_OKLCH,
    val gradientSpeed: Float = 1.0f,
    val gradientSpread: Float = 1.0f,
    val specularIntensity: Float = 0.35f,
    val foilTiltReactive: Boolean = false,
    val customGradientStops: List<Int> = listOf(0xFFFFD166.toInt(), 0xFFFF6B9D.toInt(), 0xFF8C6EFF.toInt()),
    val customGradientAngleDeg: Float = 0f,
    // Placement & Typography
    val alignment: LyricsAlignment = LyricsAlignment.CENTER,
    val fontId: String = "system_sans",
    val activeFontWeight: Int = 800,
    val inactiveFontWeight: Int = 500,
    val activeSizeSp: Float = 26f,
    val inactiveSizeSp: Float = 18f,
    val lineHeightFactor: Float = 1.30f,
    val interLineSpacingDp: Int = 24,
    val bilingualSubLineGapDp: Int = 4,
    val extraMultiLineBreathing: Boolean = true,
    val letterSpacingSp: Float = 0.0f,
    // Animations
    val lineAnimation: LyricsLineAnimation = LyricsLineAnimation.FADE,
    val lineTransitionMs: Int = 350,
    val wordHighlightStyle: LyricsWordHighlightStyle = LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP,
    val wordEffect: LyricsWordEffect = LyricsWordEffect.WIPE,
    val perWordRevealMs: Int = 220,
    val sungTextGlowStrength: Float = 0.35f,
    // Visualizer
    val visualizerEnabled: Boolean = false,
    val visualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
    val visualizerHeightDp: Int = 74,
    val visualizerBrightness: Float = 0.55f,
    val visualizerAccurate: Boolean = false,
    val visualizerShowNoLyricsAnim: Boolean = false,
    // Local files & language
    val lyricsLanguage: String = "default",
    val localLyricsFolderUri: String? = null,
    val localLyricsFolderName: String? = null,
) {
    fun resolvedGradientColors(artPaletteColors: List<Int>? = null): List<Int> {
        if (useAlbumArtColors && !artPaletteColors.isNullOrEmpty()) {
            return if (artPaletteColors.size >= 2) artPaletteColors else listOf(artPaletteColors[0], artPaletteColors[0])
        }
        if (!useActiveGradient) {
            return listOf(activeColorArgb, activeColorArgb)
        }
        if (gradientPresetId == LyricsThemeCatalog.CUSTOM_GRADIENT_ID) {
            return customGradientStops.takeIf { it.size >= 2 } ?: listOf(activeColorArgb, activeColorArgb)
        }
        return LyricsThemeCatalog.PRESET_GRADIENTS.firstOrNull { it.id == gradientPresetId }?.colors
            ?: LyricsThemeCatalog.PRESET_GRADIENTS.first().colors
    }

    fun resolvedAngleDeg(): Float {
        if (gradientPresetId == LyricsThemeCatalog.CUSTOM_GRADIENT_ID) return customGradientAngleDeg
        return LyricsThemeCatalog.PRESET_GRADIENTS.firstOrNull { it.id == gradientPresetId }?.angleDeg ?: 0f
    }

    fun dynamicAccentColor(artPrimaryArgb: Int? = null): Color {
        if (useAlbumArtColors && artPrimaryArgb != null) return Color(artPrimaryArgb)
        val firstStop = if (useActiveGradient) resolvedGradientColors().firstOrNull() else activeColorArgb
        return Color(firstStop ?: 0xFFFF6E6E.toInt())
    }
}

object LyricsThemeCatalog {
    const val CUSTOM_GRADIENT_ID = "custom"

    val COLOR_SWATCHES: List<Int> = listOf(
        0xFF00E5FF.toInt(), // Cyan
        0xFFFFFFFF.toInt(), // White
        0xFFFF6B9D.toInt(), // Pink
        0xFFB388FF.toInt(), // Violet
        0xFFFFB74D.toInt(), // Amber
        0xFFFFE066.toInt(), // Yellow
        0xFF80FF9E.toInt(), // Mint
        0xFFFF5252.toInt(), // Coral
        0xFF5CA9FF.toInt(), // Sky Blue
    )

    val PRESET_GRADIENTS: List<GradientPreset> = listOf(
        GradientPreset(
            id = "sunset",
            name = "Sunset",
            subtitle = "Warm horizon coral into soft ember",
            pairHint = "Pairs nicely with Fade or Slide up.",
            colors = listOf(0xFFFFB75E.toInt(), 0xFFFF6B6B.toInt())
        ),
        GradientPreset(
            id = "lavender_sky",
            name = "Lavender Sky",
            subtitle = "Pastel violet fading into ice blue",
            pairHint = "Balanced for chill vocals and evening listening.",
            colors = listOf(0xFFF093FB.toInt(), 0xFF7FA8FF.toInt(), 0xFF4FACFE.toInt())
        ),
        GradientPreset(
            id = "mango",
            name = "Mango",
            subtitle = "Golden amber sweeping into bright pink",
            pairHint = "Great contrast with Pulse words or Mirror visualizer.",
            colors = listOf(0xFFFFD166.toInt(), 0xFFFF8E72.toInt(), 0xFFFF5C93.toInt())
        ),
        GradientPreset(
            id = "rose_petal",
            name = "Rose Petal",
            subtitle = "Blush rose glow with airy warmth",
            pairHint = "Soft and legible against dark or OLED backdrops.",
            colors = listOf(0xFFFFE3E3.toInt(), 0xFFFFC1CC.toInt())
        ),
        GradientPreset(
            id = "aurora",
            name = "Aurora",
            subtitle = "Polar teal blending into soft amethyst",
            pairHint = "Pairs smoothly with Wipe or Wave word effects.",
            colors = listOf(0xFF43E8D8.toInt(), 0xFF7B9BFF.toInt(), 0xFFB888FF.toInt())
        ),
        GradientPreset(
            id = "ocean_deep",
            name = "Ocean Deep",
            subtitle = "Electric reef blue to deep indigo",
            pairHint = "Pairs nicely with Color fade words or Dots visualizer.",
            colors = listOf(0xFF48CAE4.toInt(), 0xFF5390D9.toInt(), 0xFF6930C3.toInt())
        ),
        GradientPreset(
            id = "cotton_candy",
            name = "Cotton Candy",
            subtitle = "Rose pink into lilac and frost blue",
            pairHint = "Playful tone for pop tracks and Bounce words.",
            colors = listOf(0xFFFF9A9E.toInt(), 0xFFE6A4FF.toInt(), 0xFFA1C4FD.toInt())
        ),
        GradientPreset(
            id = "neon_cyber",
            name = "Neon Cyber",
            subtitle = "Electric violet melting into hot magenta",
            pairHint = "Sharp cyber glow paired with Spectrum visualizer.",
            colors = listOf(0xFF6A82FB.toInt(), 0xFFC850C0.toInt(), 0xFFFF3CAC.toInt())
        ),
        GradientPreset(
            id = "citrus_mint",
            name = "Citrus Mint",
            subtitle = "Fresh lime shifting to sunny peach",
            pairHint = "Bright high-energy look for upbeat tracks.",
            colors = listOf(0xFFA8FF78.toInt(), 0xFFFFDF6B.toInt(), 0xFFFF9A8B.toInt())
        ),
        GradientPreset(
            id = "twilight",
            name = "Twilight",
            subtitle = "Dusk periwinkle to soft orchid rose",
            pairHint = "Smooth gradient sweep with Wave visualizer.",
            colors = listOf(0xFF667EEA.toInt(), 0xFFA470C2.toInt(), 0xFFF48FB1.toInt())
        ),
        GradientPreset(
            id = "magma",
            name = "Magma",
            subtitle = "Molten heat from the core",
            pairHint = "Pairs well with Bounce, Wave or Pulse word animations.",
            colors = listOf(0xFFFFD93D.toInt(), 0xFFFF8E3C.toInt(), 0xFFFF4B4B.toInt())
        ),
        GradientPreset(
            id = "northern_lights",
            name = "Northern Lights",
            subtitle = "Crisp glacier mint to pale spring glow",
            pairHint = "Subtle pastel legibility at any active size.",
            colors = listOf(0xFFB5FFFC.toInt(), 0xFFC2FFD8.toInt(), 0xFFFDFFCA.toInt())
        ),
        GradientPreset(
            id = "breeze",
            name = "Breeze",
            subtitle = "Cool cyan drifting into flamingo pink",
            pairHint = "Clean contrast on both light and dark surfaces.",
            colors = listOf(0xFF2AF598.toInt(), 0xFF47CACC.toInt(), 0xFFFF75B5.toInt())
        ),
        GradientPreset(
            id = "ember",
            name = "Ember",
            subtitle = "Soft violet rose fading into warm gold",
            pairHint = "Rich candlelight gradient for acoustic sessions.",
            colors = listOf(0xFF9C7CF4.toInt(), 0xFFDF85A8.toInt(), 0xFFFFD86F.toInt())
        ),
        GradientPreset(
            id = "synthwave",
            name = "Synthwave",
            subtitle = "Hot pink through electric violet into neon cyan",
            pairHint = "Signature OLED pop with Specular Prism or Wipe.",
            colors = listOf(0xFFFF4FB8.toInt(), 0xFF9B5CFF.toInt(), 0xFF00F0FF.toInt())
        ),
        GradientPreset(
            id = "cherry_blossom",
            name = "Cherry Blossom",
            subtitle = "Soft sakura cream into vibrant petal rose",
            pairHint = "Delicate luminous contrast on dark backdrops.",
            colors = listOf(0xFFFFD6EC.toInt(), 0xFFFF8AB8.toInt(), 0xFFFF5C8D.toInt())
        ),
        GradientPreset(
            id = "galaxy",
            name = "Galaxy",
            subtitle = "Periwinkle starlight melting into orchid blush",
            pairHint = "Pairs nicely with Aurora Drift or Glow.",
            colors = listOf(0xFF7F8CFF.toInt(), 0xFFC77DFF.toInt(), 0xFFFF9EBB.toInt())
        ),
        GradientPreset(
            id = "tropical",
            name = "Tropical",
            subtitle = "Lagoon aqua shifting through sunbeam into coral",
            pairHint = "High-energy ribbon for Bounce and Wave.",
            colors = listOf(0xFF00F5D4.toInt(), 0xFFFFE66D.toInt(), 0xFFFF6B6B.toInt())
        ),
        GradientPreset(
            id = "mint_dream",
            name = "Mint Dream",
            subtitle = "Glacier seafoam glowing into pale aqua mist",
            pairHint = "Effortlessly crisp at any font weight.",
            colors = listOf(0xFF6FFFE9.toInt(), 0xFF7DE2D1.toInt(), 0xFFB8F2E6.toInt())
        ),
        GradientPreset(
            id = "cyan_pink",
            name = "Cyan ↔ Pink",
            subtitle = "Electric cyan sweeping through OKLCH violet to magenta",
            pairHint = "Showcases zero-muddy-midpoint OKLCH interpolation.",
            colors = listOf(0xFF00F0FF.toInt(), 0xFFFF4FB8.toInt())
        ),
        GradientPreset(
            id = "royal",
            name = "Royal",
            subtitle = "Luminous sapphire violet kissed with champagne gold",
            pairHint = "Built for Iridescent Foil and Editorial Serif fonts.",
            colors = listOf(0xFF8FA8FF.toInt(), 0xFFB388FF.toInt(), 0xFFFFD166.toInt())
        ),
    )

    val FONTS: List<LyricsFontOption> = listOf(
        // System (instant offline)
        LyricsFontOption("system_sans", "System Sans", null, "System"),
        LyricsFontOption("system_serif", "System Serif", null, "System"),
        LyricsFontOption("system_mono", "System Mono", null, "System"),

        // Modern Sans
        LyricsFontOption("inter", "Inter", "name=Inter&weight=600", "Modern Sans"),
        LyricsFontOption("roboto", "Roboto", "name=Roboto&weight=500", "Modern Sans"),
        LyricsFontOption("poppins", "Poppins", "name=Poppins&weight=500", "Modern Sans"),
        LyricsFontOption("montserrat", "Montserrat", "name=Montserrat&weight=600", "Modern Sans"),
        LyricsFontOption("lato", "Lato", "name=Lato&weight=700", "Modern Sans"),
        LyricsFontOption("outfit", "Outfit", "name=Outfit&weight=600", "Modern Sans"),
        LyricsFontOption("plus_jakarta_sans", "Plus Jakarta Sans", "name=Plus Jakarta Sans&weight=600", "Modern Sans"),
        LyricsFontOption("space_grotesk", "Space Grotesk", "name=Space Grotesk&weight=600", "Modern Sans"),
        LyricsFontOption("syne", "Syne", "name=Syne&weight=700", "Modern Sans"),
        LyricsFontOption("manrope", "Manrope", "name=Manrope&weight=600", "Modern Sans"),
        LyricsFontOption("dm_sans", "DM Sans", "name=DM Sans&weight=600", "Modern Sans"),

        // Editorial Serif
        LyricsFontOption("playfair_display", "Playfair Display", "name=Playfair Display&weight=600", "Editorial Serif"),
        LyricsFontOption("cinzel", "Cinzel", "name=Cinzel&weight=600", "Editorial Serif"),
        LyricsFontOption("cormorant_garamond", "Cormorant Garamond", "name=Cormorant Garamond&weight=600", "Editorial Serif"),
        LyricsFontOption("lora", "Lora", "name=Lora&weight=600", "Editorial Serif"),
        LyricsFontOption("merriweather", "Merriweather", "name=Merriweather&weight=700", "Editorial Serif"),
        LyricsFontOption("abril_fatface", "Abril Fatface", "name=Abril Fatface", "Editorial Serif"),

        // Expressive & Display
        LyricsFontOption("bebas_neue", "Bebas Neue", "name=Bebas Neue", "Display"),
        LyricsFontOption("pacifico", "Pacifico", "name=Pacifico", "Display"),
        LyricsFontOption("caveat", "Caveat", "name=Caveat&weight=600", "Display"),
        LyricsFontOption("dancing_script", "Dancing Script", "name=Dancing Script&weight=600", "Display"),
        LyricsFontOption("bangers", "Bangers", "name=Bangers", "Display"),
        LyricsFontOption("orbitron", "Orbitron", "name=Orbitron&weight=600", "Display"),
        LyricsFontOption("righteous", "Righteous", "name=Righteous", "Display"),
        LyricsFontOption("permanent_marker", "Permanent Marker", "name=Permanent Marker", "Display"),
        LyricsFontOption("indie_flower", "Indie Flower", "name=Indie Flower", "Display"),
        LyricsFontOption("lobster", "Lobster", "name=Lobster", "Display"),
        LyricsFontOption("jetbrains_mono", "JetBrains Mono", "name=JetBrains Mono&weight=600", "Display"),

        // Hindi / Devanagari
        LyricsFontOption("noto_sans_devanagari", "Noto Sans Devanagari", "name=Noto Sans Devanagari&weight=600", "Hindi", "दिल की धड़कन सुन ले"),
        LyricsFontOption("noto_serif_devanagari", "Noto Serif Devanagari", "name=Noto Serif Devanagari&weight=600", "Hindi", "दिल की धड़कन सुन ले"),
        LyricsFontOption("kalam", "Kalam", "name=Kalam&weight=700", "Hindi", "दिल की धड़कन सुन ले"),
        LyricsFontOption("tiro_devanagari_hindi", "Tiro Devanagari Hindi", "name=Tiro Devanagari Hindi", "Hindi", "दिल की धड़कन सुन ले"),
        LyricsFontOption("rozha_one", "Rozha One", "name=Rozha One", "Hindi", "दिल की धड़कन सुन ले"),
    )

    val LANGUAGE_OPTIONS: List<Pair<String, String>> = listOf(
        "default" to "Default (original script)",
        "en" to "English / Romanised",
        "hi" to "Hindi",
        "pa" to "Punjabi",
        "ja" to "Japanese",
        "ko" to "Korean",
        "es" to "Spanish / Latin",
        "ar" to "Arabic"
    )

    val DEFAULT_AOD_LAYOUT: List<AodElementPlacement> = listOf(
        AodElementPlacement(AodElementId.CLOCK_DIGITAL, xFrac = 0.25f, yFrac = 0.04f, wFrac = 0.50f, hFrac = 0.11f, visible = false),
        AodElementPlacement(AodElementId.CLOCK_ANALOG, xFrac = 0.34f, yFrac = 0.04f, wFrac = 0.32f, hFrac = 0.15f, visible = false),
        AodElementPlacement(AodElementId.WEATHER, xFrac = 0.26f, yFrac = 0.14f, wFrac = 0.48f, hFrac = 0.07f, visible = false),
        AodElementPlacement(AodElementId.ALBUM_ART, xFrac = 0.34f, yFrac = 0.16f, wFrac = 0.32f, hFrac = 0.14f, visible = false),
        AodElementPlacement(AodElementId.PHOTO, xFrac = 0.32f, yFrac = 0.15f, wFrac = 0.36f, hFrac = 0.16f, visible = false),
        AodElementPlacement(AodElementId.LYRICS, xFrac = 0.04f, yFrac = 0.20f, wFrac = 0.92f, hFrac = 0.46f, visible = true),
        AodElementPlacement(AodElementId.PROGRESS_BAR, xFrac = 0.08f, yFrac = 0.67f, wFrac = 0.84f, hFrac = 0.06f, visible = false),
        AodElementPlacement(AodElementId.CONTROLS, xFrac = 0.10f, yFrac = 0.72f, wFrac = 0.80f, hFrac = 0.09f, visible = true),
        AodElementPlacement(AodElementId.SONG_INFO, xFrac = 0.06f, yFrac = 0.80f, wFrac = 0.88f, hFrac = 0.06f, visible = false),
        AodElementPlacement(AodElementId.VISUALIZER, xFrac = 0.0f, yFrac = 0.82f, wFrac = 1.0f, hFrac = 0.17f, visible = true),
    )

    fun serializeLayout(layout: List<AodElementPlacement>): String {
        val array = JSONArray()
        layout.forEach { array.put(it.toJson()) }
        return array.toString()
    }

    fun deserializeLayout(raw: String?): List<AodElementPlacement> {
        if (raw.isNullOrBlank()) return DEFAULT_AOD_LAYOUT
        val parsed = runCatching {
            val array = JSONArray(raw)
            val list = mutableListOf<AodElementPlacement>()
            for (i in 0 until array.length()) {
                AodElementPlacement.fromJson(array.getJSONObject(i))?.let { list.add(it) }
            }
            list
        }.getOrNull().orEmpty()
        if (parsed.isEmpty()) return DEFAULT_AOD_LAYOUT
        val map = parsed.associateBy { it.id }
        return DEFAULT_AOD_LAYOUT.map { def -> map[def.id] ?: def }
    }

    fun hexColor(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    fun parseHexOrNull(text: String): Int? = runCatching {
        val clean = if (text.startsWith("#")) text else "#$text"
        AndroidColor.parseColor(clean)
    }.getOrNull()
}

val DEFAULT_AOD_LAYOUT = LyricsThemeCatalog.DEFAULT_AOD_LAYOUT
