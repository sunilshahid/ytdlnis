package com.deniscerri.ytdl.ui.compose.theme

import androidx.annotation.DrawableRes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class DockStyle(val id: String, val label: String, val tagline: String) {
    LIQUID_GLASS("liquid_glass", "Liquid Glass", "Frosted capsule with specular rim"),
    CLEAN_FROSTED_ICON_PILL("clean_frosted_pill", "Frosted Pill", "Evenly spaced crisp icons in a frosted pill"),
    M3E_PILL("m3e_pill", "M3E Expressive", "Solid floating pill with spring indicator"),
    MINIMAL_DOT("minimal_dot", "Minimal Dot", "Ultra-slim dock with subtle active dot"),
    CLASSIC_EDGE_TO_EDGE("classic_bar", "Classic Bar", "Full-width docked bottom bar");

    companion object {
        fun fromId(raw: String?): DockStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: LIQUID_GLASS
    }
}

enum class DockLabelMode(val id: String, val label: String) {
    ACTIVE_ONLY("active_only", "Active Tab"),
    ALWAYS("always", "Always"),
    HIDDEN("hidden", "Icons Only");

    companion object {
        fun fromId(raw: String?): DockLabelMode =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: ACTIVE_ONLY
    }
}

enum class DockIndicatorStyle(val id: String, val label: String) {
    GLIDING_PILL("gliding_pill", "Gliding Pill"),
    M3E_MORPH_BADGE("m3e_badge", "M3E Badge"),
    UNDERLINE_GLOW("underline_glow", "Glow Dot"),
    ICON_FILL_ONLY("icon_fill", "Icon Accent");

    companion object {
        fun fromId(raw: String?): DockIndicatorStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: GLIDING_PILL
    }
}

enum class DockSize(val id: String, val label: String, val verticalPadDp: Int, val iconSizeDp: Int) {
    COMPACT("compact", "Compact", 6, 19),
    COMFORTABLE("comfortable", "Balanced", 9, 21),
    SPACIOUS("spacious", "Spacious", 12, 23);

    val verticalPad: Dp get() = verticalPadDp.dp
    val iconSize: Dp get() = iconSizeDp.dp

    companion object {
        fun fromId(raw: String?): DockSize =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: COMFORTABLE
    }
}

enum class ButtonSurfaceStyle(val id: String, val label: String) {
    LIQUID_GLASS("liquid_glass", "Liquid Glass"),
    SOFT_TONAL("soft_tonal", "Soft Tonal"),
    CRISP_OUTLINE("crisp_outline", "Outline"),
    MINIMAL_BARE("minimal_bare", "Minimal"),
    ELEVATED_CARD("elevated_card", "Elevated");

    companion object {
        fun fromId(raw: String?): ButtonSurfaceStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: LIQUID_GLASS
    }
}

enum class ButtonShapeStyle(val id: String, val label: String) {
    CIRCLE("circle", "Circle"),
    SQUIRCLE("squircle", "Squircle"),
    ROUNDED_SQUARE("rounded_square", "Rounded"),
    M3E_COOKIE("m3e_cookie", "M3E Cookie");

    companion object {
        fun fromId(raw: String?): ButtonShapeStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: CIRCLE
    }
}

enum class BackArrowStyle(val id: String, val label: String, @param:DrawableRes val iconRes: Int) {
    CLASSIC_ARROW("classic", "Classic", R.drawable.ic_back),
    MINIMAL_CHEVRON("chevron", "Chevron", R.drawable.ic_back_chevron),
    ROUNDED_EXPRESSIVE("rounded", "Bold M3E", R.drawable.ic_back_rounded),
    LONG_TAIL("long_tail", "Long Tail", R.drawable.ic_back_long);

    companion object {
        fun fromId(raw: String?): BackArrowStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: CLASSIC_ARROW
    }
}

enum class IconThemeStyle(val id: String, val label: String) {
    TONAL_PILL("tonal_pill", "Tonal Badges"),
    CLEAN_MONOCHROME("monochrome", "Monochrome"),
    ACCENT_TINTED("accent_tinted", "Accent Tinted"),
    COLORFUL_BADGES("colorful", "Pastel Badges");

    companion object {
        fun fromId(raw: String?): IconThemeStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: TONAL_PILL
    }
}

enum class TopHeaderStyle(val id: String, val label: String) {
    GRADIENT_FADE("gradient_fade", "Gradient Fade"),
    SOLID_CLEAN("solid_clean", "Solid Clean"),
    FLOATING_PILL("floating_pill", "Floating Pill");

    companion object {
        fun fromId(raw: String?): TopHeaderStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: GRADIENT_FADE
    }
}

enum class CornerRoundness(
    val id: String,
    val label: String,
    val outerDp: Int,
    val innerDp: Int,
    val standaloneDp: Int,
) {
    SHARP("sharp", "Sharp", 12, 3, 12),
    BALANCED("balanced", "Balanced", 28, 4, 20),
    EXPRESSIVE("expressive", "Expressive", 32, 8, 26);

    companion object {
        fun fromId(raw: String?): CornerRoundness =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: BALANCED
    }
}

enum class CardSurfaceStyle(val id: String, val label: String) {
    SEGMENTED_M3E("segmented", "Segmented M3E"),
    FLOATING_CARDS("floating", "Floating Cards"),
    OUTLINED_MINIMAL("outlined", "OLED Outlined");

    companion object {
        fun fromId(raw: String?): CardSurfaceStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: SEGMENTED_M3E
    }
}

enum class AudioBackdropStyle(val id: String, val label: String) {
    VIBRANT_GLOW("vibrant_glow", "Artwork Glow"),
    MESH_GRADIENT("mesh_gradient", "Mesh Wash"),
    PURE_OLED("pure_oled", "Pure OLED");

    companion object {
        fun fromId(raw: String?): AudioBackdropStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: VIBRANT_GLOW
    }
}

enum class AudioArtworkShape(val id: String, val label: String) {
    ROUNDED_SQUARE("rounded_square", "Rounded"),
    VINYL_DISC("vinyl_disc", "Vinyl Disc"),
    M3E_SCALLOP("m3e_scallop", "M3E Scallop");

    companion object {
        fun fromId(raw: String?): AudioArtworkShape =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: ROUNDED_SQUARE
    }
}

enum class MiniPlayerStyle(val id: String, val label: String) {
    FLOATING_PILL("floating_pill", "Floating Card"),
    COMPACT_CAPSULE("compact_capsule", "Glass Capsule"),
    DOCKED_BAR("docked_bar", "Classic Bar");

    companion object {
        fun fromId(raw: String?): MiniPlayerStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: FLOATING_PILL
    }
}

/**
 * Unified live UI customization configuration propagated reactively via [ThemeController.config].
 * Never contains private user data or Vault preferences (Vault settings stay encrypted in cfg_0/1.bin).
 */
data class UiStyleConfig(
    val dockStyle: DockStyle = DockStyle.LIQUID_GLASS,
    val dockLabelMode: DockLabelMode = DockLabelMode.ACTIVE_ONLY,
    val dockIndicatorStyle: DockIndicatorStyle = DockIndicatorStyle.GLIDING_PILL,
    val dockSize: DockSize = DockSize.COMFORTABLE,
    val dockAutoHideOnScroll: Boolean = true,
    val buttonSurface: ButtonSurfaceStyle = ButtonSurfaceStyle.LIQUID_GLASS,
    val buttonShape: ButtonShapeStyle = ButtonShapeStyle.CIRCLE,
    val backArrowStyle: BackArrowStyle = BackArrowStyle.CLASSIC_ARROW,
    val iconTheme: IconThemeStyle = IconThemeStyle.TONAL_PILL,
    val topHeaderStyle: TopHeaderStyle = TopHeaderStyle.GRADIENT_FADE,
    val cornerRoundness: CornerRoundness = CornerRoundness.BALANCED,
    val cardSurfaceStyle: CardSurfaceStyle = CardSurfaceStyle.SEGMENTED_M3E,
    val glassIntensity: Float = 1.0f,
    val audioBackdropStyle: AudioBackdropStyle = AudioBackdropStyle.VIBRANT_GLOW,
    val audioArtworkShape: AudioArtworkShape = AudioArtworkShape.ROUNDED_SQUARE,
    val miniPlayerStyle: MiniPlayerStyle = MiniPlayerStyle.FLOATING_PILL,
) {
    val clampedGlassIntensity: Float get() = glassIntensity.coerceIn(0f, 1f)

    fun toJsonObject(): JsonObject = JsonObject().apply {
        addProperty("dockStyle", dockStyle.id)
        addProperty("dockLabelMode", dockLabelMode.id)
        addProperty("dockIndicatorStyle", dockIndicatorStyle.id)
        addProperty("dockSize", dockSize.id)
        addProperty("dockAutoHideOnScroll", dockAutoHideOnScroll)
        addProperty("buttonSurface", buttonSurface.id)
        addProperty("buttonShape", buttonShape.id)
        addProperty("backArrowStyle", backArrowStyle.id)
        addProperty("iconTheme", iconTheme.id)
        addProperty("topHeaderStyle", topHeaderStyle.id)
        addProperty("cornerRoundness", cornerRoundness.id)
        addProperty("cardSurfaceStyle", cardSurfaceStyle.id)
        addProperty("glassIntensity", clampedGlassIntensity.toDouble())
        addProperty("audioBackdropStyle", audioBackdropStyle.id)
        addProperty("audioArtworkShape", audioArtworkShape.id)
        addProperty("miniPlayerStyle", miniPlayerStyle.id)
    }

    fun toJsonString(): String = toJsonObject().toString()

    companion object {
        val DEFAULT = UiStyleConfig()

        fun fromJsonObject(obj: JsonObject?): UiStyleConfig {
            if (obj == null) return DEFAULT
            fun str(key: String): String? = obj.get(key)?.takeIf { !it.isJsonNull }?.asString
            fun bool(key: String, def: Boolean): Boolean =
                runCatching { obj.get(key)?.takeIf { !it.isJsonNull }?.asBoolean }.getOrNull() ?: def
            fun flt(key: String, def: Float): Float =
                runCatching { obj.get(key)?.takeIf { !it.isJsonNull }?.asFloat }.getOrNull() ?: def

            return UiStyleConfig(
                dockStyle = DockStyle.fromId(str("dockStyle")),
                dockLabelMode = DockLabelMode.fromId(str("dockLabelMode")),
                dockIndicatorStyle = DockIndicatorStyle.fromId(str("dockIndicatorStyle")),
                dockSize = DockSize.fromId(str("dockSize")),
                dockAutoHideOnScroll = bool("dockAutoHideOnScroll", true),
                buttonSurface = ButtonSurfaceStyle.fromId(str("buttonSurface")),
                buttonShape = ButtonShapeStyle.fromId(str("buttonShape")),
                backArrowStyle = BackArrowStyle.fromId(str("backArrowStyle")),
                iconTheme = IconThemeStyle.fromId(str("iconTheme")),
                topHeaderStyle = TopHeaderStyle.fromId(str("topHeaderStyle")),
                cornerRoundness = CornerRoundness.fromId(str("cornerRoundness")),
                cardSurfaceStyle = CardSurfaceStyle.fromId(str("cardSurfaceStyle")),
                glassIntensity = flt("glassIntensity", 1.0f).coerceIn(0f, 1f),
                audioBackdropStyle = AudioBackdropStyle.fromId(str("audioBackdropStyle")),
                audioArtworkShape = AudioArtworkShape.fromId(str("audioArtworkShape")),
                miniPlayerStyle = MiniPlayerStyle.fromId(str("miniPlayerStyle")),
            )
        }

        fun fromJsonString(raw: String?): UiStyleConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching {
                val parsed = JsonParser.parseString(raw)
                if (parsed.isJsonObject) fromJsonObject(parsed.asJsonObject) else DEFAULT
            }.getOrDefault(DEFAULT)
        }
    }
}

/** Curated one-tap full-app aesthetic presets ("Looks"). */
enum class AppLookPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val preferredThemeMode: ThemeMode?,
    val uiStyle: UiStyleConfig,
) {
    SIGNATURE(
        id = "signature",
        title = "YTDLnis Signature",
        subtitle = "Liquid Glass dock & circles",
        preferredThemeMode = null,
        uiStyle = UiStyleConfig.DEFAULT,
    ),
    CLEAN_ICON_MINIMAL(
        id = "clean_icon_minimal",
        title = "Clean Frosted Pill",
        subtitle = "Icons-only frosted pill & outlines",
        preferredThemeMode = null,
        uiStyle = UiStyleConfig(
            dockStyle = DockStyle.CLEAN_FROSTED_ICON_PILL,
            dockLabelMode = DockLabelMode.HIDDEN,
            dockIndicatorStyle = DockIndicatorStyle.ICON_FILL_ONLY,
            dockSize = DockSize.COMFORTABLE,
            dockAutoHideOnScroll = true,
            buttonSurface = ButtonSurfaceStyle.CRISP_OUTLINE,
            buttonShape = ButtonShapeStyle.CIRCLE,
            backArrowStyle = BackArrowStyle.MINIMAL_CHEVRON,
            iconTheme = IconThemeStyle.CLEAN_MONOCHROME,
            topHeaderStyle = TopHeaderStyle.GRADIENT_FADE,
            cornerRoundness = CornerRoundness.BALANCED,
            cardSurfaceStyle = CardSurfaceStyle.SEGMENTED_M3E,
            glassIntensity = 0.72f,
            audioBackdropStyle = AudioBackdropStyle.VIBRANT_GLOW,
            audioArtworkShape = AudioArtworkShape.ROUNDED_SQUARE,
            miniPlayerStyle = MiniPlayerStyle.COMPACT_CAPSULE,
        ),
    ),
    OLED_STEALTH(
        id = "oled_stealth",
        title = "Pure OLED Stealth",
        subtitle = "Pitch black, dot dock & outlines",
        preferredThemeMode = ThemeMode.OLED,
        uiStyle = UiStyleConfig(
            dockStyle = DockStyle.MINIMAL_DOT,
            dockLabelMode = DockLabelMode.HIDDEN,
            dockIndicatorStyle = DockIndicatorStyle.UNDERLINE_GLOW,
            dockSize = DockSize.COMPACT,
            dockAutoHideOnScroll = true,
            buttonSurface = ButtonSurfaceStyle.MINIMAL_BARE,
            buttonShape = ButtonShapeStyle.CIRCLE,
            backArrowStyle = BackArrowStyle.LONG_TAIL,
            iconTheme = IconThemeStyle.ACCENT_TINTED,
            topHeaderStyle = TopHeaderStyle.SOLID_CLEAN,
            cornerRoundness = CornerRoundness.SHARP,
            cardSurfaceStyle = CardSurfaceStyle.OUTLINED_MINIMAL,
            glassIntensity = 0.28f,
            audioBackdropStyle = AudioBackdropStyle.PURE_OLED,
            audioArtworkShape = AudioArtworkShape.VINYL_DISC,
            miniPlayerStyle = MiniPlayerStyle.COMPACT_CAPSULE,
        ),
    ),
    M3E_EXPRESSIVE(
        id = "m3e_expressive",
        title = "M3 Expressive",
        subtitle = "Organic shapes, pastel & bounce",
        preferredThemeMode = null,
        uiStyle = UiStyleConfig(
            dockStyle = DockStyle.M3E_PILL,
            dockLabelMode = DockLabelMode.ACTIVE_ONLY,
            dockIndicatorStyle = DockIndicatorStyle.M3E_MORPH_BADGE,
            dockSize = DockSize.SPACIOUS,
            dockAutoHideOnScroll = true,
            buttonSurface = ButtonSurfaceStyle.SOFT_TONAL,
            buttonShape = ButtonShapeStyle.M3E_COOKIE,
            backArrowStyle = BackArrowStyle.ROUNDED_EXPRESSIVE,
            iconTheme = IconThemeStyle.COLORFUL_BADGES,
            topHeaderStyle = TopHeaderStyle.FLOATING_PILL,
            cornerRoundness = CornerRoundness.EXPRESSIVE,
            cardSurfaceStyle = CardSurfaceStyle.SEGMENTED_M3E,
            glassIntensity = 0.90f,
            audioBackdropStyle = AudioBackdropStyle.MESH_GRADIENT,
            audioArtworkShape = AudioArtworkShape.M3E_SCALLOP,
            miniPlayerStyle = MiniPlayerStyle.FLOATING_PILL,
        ),
    ),
    CLASSIC_CLEAN(
        id = "classic_clean",
        title = "Classic Clean",
        subtitle = "Full bar, labels & floating cards",
        preferredThemeMode = null,
        uiStyle = UiStyleConfig(
            dockStyle = DockStyle.CLASSIC_EDGE_TO_EDGE,
            dockLabelMode = DockLabelMode.ALWAYS,
            dockIndicatorStyle = DockIndicatorStyle.GLIDING_PILL,
            dockSize = DockSize.COMFORTABLE,
            dockAutoHideOnScroll = false,
            buttonSurface = ButtonSurfaceStyle.SOFT_TONAL,
            buttonShape = ButtonShapeStyle.ROUNDED_SQUARE,
            backArrowStyle = BackArrowStyle.CLASSIC_ARROW,
            iconTheme = IconThemeStyle.TONAL_PILL,
            topHeaderStyle = TopHeaderStyle.SOLID_CLEAN,
            cornerRoundness = CornerRoundness.SHARP,
            cardSurfaceStyle = CardSurfaceStyle.FLOATING_CARDS,
            glassIntensity = 0.50f,
            audioBackdropStyle = AudioBackdropStyle.VIBRANT_GLOW,
            audioArtworkShape = AudioArtworkShape.ROUNDED_SQUARE,
            miniPlayerStyle = MiniPlayerStyle.DOCKED_BAR,
        ),
    );
}
