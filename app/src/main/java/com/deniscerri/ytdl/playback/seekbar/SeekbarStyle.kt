package com.deniscerri.ytdl.playback.seekbar

import com.google.gson.JsonObject

/**
 * 10 animated seekbar track styles selectable independently for Audio, Public Video, and Vault Video.
 */
enum class SeekbarTrackStyle(
    val id: String,
    val label: String,
    val tagline: String,
) {
    SQUIGGLY_WAVE("squiggly_wave", "Squiggly Wave", "M3E flowing sine ripple"),
    SLEEK_CAPSULE("sleek_capsule", "Sleek Capsule", "Clean bar with gentle swell"),
    LIQUID_GLOW("liquid_glow", "Liquid Glow", "Luminous sheen gliding along track"),
    WAVEFORM_BARS("waveform_bars", "Waveform Bars", "Dancing mini EQ spectrum bars"),
    ELASTIC_SPRING("elastic_spring", "Elastic Spring", "Tapered organic ribbon on scrub"),
    HEARTBEAT_PULSE("heartbeat_pulse", "Heartbeat Pulse", "Rhythmic traveling energy ripple"),
    DOTTED_BEAD_TRAIL("dotted_bead_trail", "Dotted Bead Trail", "Tactile beads popping as played"),
    COMET_TRAIL("comet_trail", "Comet Trail", "Glowing meteor tail with sparks"),
    TWIN_RIBBON("twin_ribbon", "Twin Ribbon", "Intertwining braided dual strands"),
    SEGMENTED_STEPS("segmented_steps", "Segmented Steps", "Crisp rounded capsule dash blocks");

    companion object {
        fun fromId(raw: String?, fallback: SeekbarTrackStyle = SQUIGGLY_WAVE): SeekbarTrackStyle {
            if (raw.isNullOrBlank()) return fallback
            return entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: fallback
        }
    }
}

/**
 * 7 independently selectable playhead thumb shapes, including continuous M3E polygon morphing.
 */
enum class SeekbarPlayheadShape(
    val id: String,
    val label: String,
    val tagline: String,
) {
    M3E_MORPH("m3e_morph", "M3E Morph", "Smoothly morphs Material 3 Expressive shapes"),
    DOT("dot", "Dot", "Classic minimal floating circle"),
    PILL("pill", "Pill", "Expressive vertical capsule thumb"),
    CLOVER("clover", "Clover", "Soft rotating 4-leaf blossom"),
    STAR("star", "Star", "Radiant soft-burst sparkle"),
    HALO("halo", "Halo", "Pulsing radar ring around core"),
    NONE("none", "None", "Minimal seamless track only");

    companion object {
        fun fromId(raw: String?, fallback: SeekbarPlayheadShape = DOT): SeekbarPlayheadShape {
            if (raw.isNullOrBlank()) return fallback
            return entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: fallback
        }
    }
}

/** Color mode for the video player & Vault seekbar track and playhead. */
enum class SeekbarColorMode(
    val id: String,
    val label: String,
    val tagline: String,
) {
    APP_THEME("app_theme", "App Theme", "Follows your active app palette"),
    AUTO_THUMBNAIL("auto_thumbnail", "Auto Art", "Tints dynamically from each video thumbnail"),
    CUSTOM("custom", "Custom", "Use your own fixed accent color");

    companion object {
        fun fromId(raw: String?, fallback: SeekbarColorMode = APP_THEME): SeekbarColorMode {
            if (raw.isNullOrBlank()) return fallback
            return entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: fallback
        }
    }
}

/** Scope selecting which player's Seekbar Style is being edited or applied. */
enum class SeekbarScope {
    AUDIO,
    VIDEO,
    VAULT,
}

/** Combined track animation + playhead shape + color mode configuration. */
data class SeekbarStyleConfig(
    val trackStyle: SeekbarTrackStyle,
    val playheadShape: SeekbarPlayheadShape,
    val colorMode: SeekbarColorMode = SeekbarColorMode.APP_THEME,
    val customColorArgb: Int = DEFAULT_CUSTOM_COLOR_ARGB,
) {
    fun summaryLabel(): String = "${trackStyle.label} · ${playheadShape.label}"

    fun toJsonObject(): JsonObject = JsonObject().apply {
        addProperty("track", trackStyle.id)
        addProperty("playhead", playheadShape.id)
        addProperty("colorMode", colorMode.id)
        addProperty("customColor", customColorArgb)
    }

    companion object {
        const val DEFAULT_CUSTOM_COLOR_ARGB: Int = 0xFF2196F3.toInt()

        /** Curated vivid Material 3 Expressive seekbar swatches readable on dark video HUDs. */
        val COLOR_SWATCHES: List<Pair<String, Int>> = listOf(
            "Sky Blue" to 0xFF38BDF8.toInt(),
            "Classic Blue" to 0xFF2196F3.toInt(),
            "Electric Cyan" to 0xFF00E5FF.toInt(),
            "Neon Mint" to 0xFF2DD4BF.toInt(),
            "Emerald" to 0xFF34D399.toInt(),
            "Amber Gold" to 0xFFFBBF24.toInt(),
            "Coral Red" to 0xFFFF5A5F.toInt(),
            "Rose Pink" to 0xFFF472B6.toInt(),
            "Violet Glow" to 0xFFA78BFA.toInt(),
            "Pure White" to 0xFFFFFFFF.toInt(),
        )

        val DEFAULT_AUDIO = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.SQUIGGLY_WAVE,
            playheadShape = SeekbarPlayheadShape.DOT,
            colorMode = SeekbarColorMode.AUTO_THUMBNAIL,
            customColorArgb = DEFAULT_CUSTOM_COLOR_ARGB,
        )
        val DEFAULT_VIDEO = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.SLEEK_CAPSULE,
            playheadShape = SeekbarPlayheadShape.DOT,
            colorMode = SeekbarColorMode.APP_THEME,
            customColorArgb = DEFAULT_CUSTOM_COLOR_ARGB,
        )
        val DEFAULT_VAULT = SeekbarStyleConfig(
            trackStyle = SeekbarTrackStyle.SLEEK_CAPSULE,
            playheadShape = SeekbarPlayheadShape.DOT,
            colorMode = SeekbarColorMode.APP_THEME,
            customColorArgb = DEFAULT_CUSTOM_COLOR_ARGB,
        )

        fun defaultFor(scope: SeekbarScope): SeekbarStyleConfig = when (scope) {
            SeekbarScope.AUDIO -> DEFAULT_AUDIO
            SeekbarScope.VIDEO -> DEFAULT_VIDEO
            SeekbarScope.VAULT -> DEFAULT_VAULT
        }

        fun fromJsonObject(obj: JsonObject?, fallback: SeekbarStyleConfig): SeekbarStyleConfig {
            if (obj == null) return fallback
            val trackRaw = obj.get("track")?.takeIf { !it.isJsonNull }?.asString
            val headRaw = obj.get("playhead")?.takeIf { !it.isJsonNull }?.asString
            val colorModeRaw = obj.get("colorMode")?.takeIf { !it.isJsonNull }?.asString
            val customColor = runCatching {
                obj.get("customColor")?.takeIf { !it.isJsonNull }?.asInt
            }.getOrNull() ?: fallback.customColorArgb
            return SeekbarStyleConfig(
                trackStyle = SeekbarTrackStyle.fromId(trackRaw, fallback.trackStyle),
                playheadShape = SeekbarPlayheadShape.fromId(headRaw, fallback.playheadShape),
                colorMode = SeekbarColorMode.fromId(colorModeRaw, fallback.colorMode),
                customColorArgb = customColor or (0xFF shl 24),
            )
        }
    }
}
