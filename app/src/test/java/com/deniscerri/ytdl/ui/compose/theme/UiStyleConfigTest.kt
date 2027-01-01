package com.deniscerri.ytdl.ui.compose.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStyleConfigTest {

    @Test
    fun allUiStyleEnumsRoundTripAndFallbackSafely() {
        assertEquals(5, DockStyle.entries.size)
        assertEquals(3, DockLabelMode.entries.size)
        assertEquals(4, DockIndicatorStyle.entries.size)
        assertEquals(3, DockSize.entries.size)
        assertEquals(5, ButtonSurfaceStyle.entries.size)
        assertEquals(4, ButtonShapeStyle.entries.size)
        assertEquals(4, BackArrowStyle.entries.size)
        assertEquals(4, IconThemeStyle.entries.size)
        assertEquals(3, TopHeaderStyle.entries.size)
        assertEquals(3, CornerRoundness.entries.size)
        assertEquals(3, CardSurfaceStyle.entries.size)
        assertEquals(3, AudioBackdropStyle.entries.size)
        assertEquals(3, AudioArtworkShape.entries.size)
        assertEquals(3, MiniPlayerStyle.entries.size)

        DockStyle.entries.forEach { assertEquals(it, DockStyle.fromId(it.id)) }
        DockLabelMode.entries.forEach { assertEquals(it, DockLabelMode.fromId(it.id)) }
        DockIndicatorStyle.entries.forEach { assertEquals(it, DockIndicatorStyle.fromId(it.id)) }
        DockSize.entries.forEach { assertEquals(it, DockSize.fromId(it.id)) }
        ButtonSurfaceStyle.entries.forEach { assertEquals(it, ButtonSurfaceStyle.fromId(it.id)) }
        ButtonShapeStyle.entries.forEach { assertEquals(it, ButtonShapeStyle.fromId(it.id)) }
        BackArrowStyle.entries.forEach { assertEquals(it, BackArrowStyle.fromId(it.id)) }
        IconThemeStyle.entries.forEach { assertEquals(it, IconThemeStyle.fromId(it.id)) }
        TopHeaderStyle.entries.forEach { assertEquals(it, TopHeaderStyle.fromId(it.id)) }
        CornerRoundness.entries.forEach { assertEquals(it, CornerRoundness.fromId(it.id)) }
        CardSurfaceStyle.entries.forEach { assertEquals(it, CardSurfaceStyle.fromId(it.id)) }
        AudioBackdropStyle.entries.forEach { assertEquals(it, AudioBackdropStyle.fromId(it.id)) }
        AudioArtworkShape.entries.forEach { assertEquals(it, AudioArtworkShape.fromId(it.id)) }
        MiniPlayerStyle.entries.forEach { assertEquals(it, MiniPlayerStyle.fromId(it.id)) }

        assertEquals(DockStyle.LIQUID_GLASS, DockStyle.fromId("unknown_val"))
        assertEquals(BackArrowStyle.CLASSIC_ARROW, BackArrowStyle.fromId(null))
        assertEquals(CardSurfaceStyle.SEGMENTED_M3E, CardSurfaceStyle.fromId(""))
    }

    @Test
    fun uiStyleConfigJsonRoundTripClampsGlassIntensityAndSurvivesCorruptInput() {
        val custom = UiStyleConfig(
            dockStyle = DockStyle.CLEAN_FROSTED_ICON_PILL,
            dockLabelMode = DockLabelMode.HIDDEN,
            dockIndicatorStyle = DockIndicatorStyle.ICON_FILL_ONLY,
            dockSize = DockSize.SPACIOUS,
            dockAutoHideOnScroll = false,
            buttonSurface = ButtonSurfaceStyle.CRISP_OUTLINE,
            buttonShape = ButtonShapeStyle.M3E_COOKIE,
            backArrowStyle = BackArrowStyle.MINIMAL_CHEVRON,
            iconTheme = IconThemeStyle.COLORFUL_BADGES,
            topHeaderStyle = TopHeaderStyle.FLOATING_PILL,
            cornerRoundness = CornerRoundness.EXPRESSIVE,
            cardSurfaceStyle = CardSurfaceStyle.OUTLINED_MINIMAL,
            glassIntensity = 1.8f, // must clamp to 1.0f
            audioBackdropStyle = AudioBackdropStyle.MESH_GRADIENT,
            audioArtworkShape = AudioArtworkShape.VINYL_DISC,
            miniPlayerStyle = MiniPlayerStyle.COMPACT_CAPSULE,
        )

        val encoded = custom.toJsonString()
        val decoded = UiStyleConfig.fromJsonString(encoded)
        assertEquals(custom.copy(glassIntensity = 1.0f), decoded)
        assertEquals(1.0f, decoded.clampedGlassIntensity, 0.0001f)

        assertEquals(UiStyleConfig.DEFAULT, UiStyleConfig.fromJsonString("{broken json"))
        assertEquals(UiStyleConfig.DEFAULT, UiStyleConfig.fromJsonString(null))
    }

    @Test
    fun lookPresetsAndThemeCodeExportImportWorkCleanly() {
        assertEquals(5, AppLookPreset.entries.size)
        assertEquals(DockStyle.CLEAN_FROSTED_ICON_PILL, AppLookPreset.CLEAN_ICON_MINIMAL.uiStyle.dockStyle)
        assertEquals(DockLabelMode.HIDDEN, AppLookPreset.CLEAN_ICON_MINIMAL.uiStyle.dockLabelMode)
        assertEquals(ThemeMode.OLED, AppLookPreset.OLED_STEALTH.preferredThemeMode)
        assertEquals(CardSurfaceStyle.OUTLINED_MINIMAL, AppLookPreset.OLED_STEALTH.uiStyle.cardSurfaceStyle)

        val sampleConfig = ThemeConfig(
            mode = ThemeMode.DUSK,
            paletteId = "blue",
            uiStyle = AppLookPreset.M3E_EXPRESSIVE.uiStyle,
        )
        val exported = ThemeController.exportThemeCode(sampleConfig)
        assertTrue(exported.contains("m3e_pill"))
        assertTrue(exported.contains("m3e_cookie"))

        assertTrue(ThemeController.importThemeCode(exported))
        assertEquals(ThemeMode.DUSK, ThemeController.config.value.mode)
        assertEquals(AppLookPreset.M3E_EXPRESSIVE.uiStyle, ThemeController.config.value.uiStyle)

        assertFalse(ThemeController.importThemeCode("not valid json"))
        ThemeController.resetUiStyle()
        assertEquals(UiStyleConfig.DEFAULT, ThemeController.config.value.uiStyle)
    }
}
