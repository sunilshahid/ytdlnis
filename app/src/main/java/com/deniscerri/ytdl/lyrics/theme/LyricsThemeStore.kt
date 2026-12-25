package com.deniscerri.ytdl.lyrics.theme

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared reactive store for all Lyrics Studio, Theme Engine, Visualizer, Floating Overlay, and AOD settings.
 * Backed directly by default SharedPreferences so XML/Compose legacy keys stay interoperable cleanly.
 */
object LyricsThemeStore {
    private val _config = MutableStateFlow(LyricsThemeConfig())
    val config: StateFlow<LyricsThemeConfig> = _config.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedLayoutRef: List<AodElementPlacement>? = null

    @Volatile
    private var cachedLayoutJson: String = ""

    fun init(context: Context): StateFlow<LyricsThemeConfig> {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
                    _config.value = readFromPrefs(prefs)
                    initialized = true
                }
            }
        }
        return config
    }

    fun refresh(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        _config.value = readFromPrefs(prefs)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingPersistRunnable: Runnable? = null

    fun update(context: Context, transform: (LyricsThemeConfig) -> LyricsThemeConfig) {
        init(context)
        val updated = transform(_config.value)
        _config.value = updated
        pendingPersistRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingPersistRunnable = null
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        writeToPrefs(prefs, updated)
    }

    /**
     * Updates live in-memory theme state immediately (for smooth slider drags) while coalescing
     * SharedPreferences writes so rapid drag frames never spam 55-key preference edits.
     */
    fun updateDebounced(
        context: Context,
        delayMs: Long = 220L,
        transform: (LyricsThemeConfig) -> LyricsThemeConfig,
    ) {
        init(context)
        val updated = transform(_config.value)
        if (updated == _config.value) return
        _config.value = updated
        val appCtx = context.applicationContext
        pendingPersistRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingPersistRunnable = null
            val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)
            writeToPrefs(prefs, _config.value)
        }
        pendingPersistRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    fun resetTheming(context: Context) {
        update(context) { current ->
            val def = LyricsThemeConfig()
            current.copy(
                useAlbumArtColors = def.useAlbumArtColors,
                inactiveColorArgb = def.inactiveColorArgb,
                inactiveContrast = def.inactiveContrast,
                activeColorArgb = def.activeColorArgb,
                useActiveGradient = def.useActiveGradient,
                gradientPresetId = def.gradientPresetId,
                gradientMode = def.gradientMode,
                gradientSpeed = def.gradientSpeed,
                gradientSpread = def.gradientSpread,
                specularIntensity = def.specularIntensity,
                foilTiltReactive = def.foilTiltReactive,
                customGradientStops = def.customGradientStops,
                customGradientAngleDeg = def.customGradientAngleDeg,
                alignment = def.alignment,
                fontId = def.fontId,
                activeFontWeight = def.activeFontWeight,
                inactiveFontWeight = def.inactiveFontWeight,
                activeSizeSp = def.activeSizeSp,
                inactiveSizeSp = def.inactiveSizeSp,
                lineHeightFactor = def.lineHeightFactor,
                interLineSpacingDp = def.interLineSpacingDp,
                bilingualSubLineGapDp = def.bilingualSubLineGapDp,
                extraMultiLineBreathing = def.extraMultiLineBreathing,
                letterSpacingSp = def.letterSpacingSp,
                lineAnimation = def.lineAnimation,
                lineTransitionMs = def.lineTransitionMs,
                wordHighlightStyle = def.wordHighlightStyle,
                wordEffect = def.wordEffect,
                perWordRevealMs = def.perWordRevealMs,
                sungTextGlowStrength = def.sungTextGlowStrength,
            )
        }
        // Keep legacy `lyrics_font_scale` aligned cleanly
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            .edit().putFloat("lyrics_font_scale", 1.0f).apply()
    }

    fun resetColorsAndGradients(context: Context) {
        update(context) { current ->
            val def = LyricsThemeConfig()
            current.copy(
                useAlbumArtColors = def.useAlbumArtColors,
                inactiveColorArgb = def.inactiveColorArgb,
                inactiveContrast = def.inactiveContrast,
                activeColorArgb = def.activeColorArgb,
                useActiveGradient = def.useActiveGradient,
                gradientPresetId = def.gradientPresetId,
                gradientMode = def.gradientMode,
                gradientSpeed = def.gradientSpeed,
                gradientSpread = def.gradientSpread,
                specularIntensity = def.specularIntensity,
                foilTiltReactive = def.foilTiltReactive,
                customGradientStops = def.customGradientStops,
                customGradientAngleDeg = def.customGradientAngleDeg,
            )
        }
    }

    fun resetTypographyAndSpacing(context: Context) {
        update(context) { current ->
            val def = LyricsThemeConfig()
            current.copy(
                alignment = def.alignment,
                fontId = def.fontId,
                activeFontWeight = def.activeFontWeight,
                inactiveFontWeight = def.inactiveFontWeight,
                activeSizeSp = def.activeSizeSp,
                inactiveSizeSp = def.inactiveSizeSp,
                lineHeightFactor = def.lineHeightFactor,
                interLineSpacingDp = def.interLineSpacingDp,
                bilingualSubLineGapDp = def.bilingualSubLineGapDp,
                extraMultiLineBreathing = def.extraMultiLineBreathing,
                letterSpacingSp = def.letterSpacingSp,
            )
        }
    }

    fun resetAnimations(context: Context) {
        update(context) { current ->
            val def = LyricsThemeConfig()
            current.copy(
                lineAnimation = def.lineAnimation,
                lineTransitionMs = def.lineTransitionMs,
                wordHighlightStyle = def.wordHighlightStyle,
                wordEffect = def.wordEffect,
                perWordRevealMs = def.perWordRevealMs,
                sungTextGlowStrength = def.sungTextGlowStrength,
            )
        }
    }

    fun resetAodLayout(context: Context) {
        update(context) { it.copy(aodLayout = DEFAULT_AOD_LAYOUT) }
    }

    private fun SharedPreferences.safeBool(key: String, def: Boolean): Boolean =
        runCatching { getBoolean(key, def) }.getOrDefault(def)

    private fun SharedPreferences.safeInt(key: String, def: Int): Int =
        runCatching { getInt(key, def) }.getOrDefault(def)

    private fun SharedPreferences.safeFloat(key: String, def: Float): Float =
        runCatching { getFloat(key, def) }.getOrDefault(def)

    private fun SharedPreferences.safeString(key: String, def: String?): String? =
        runCatching { getString(key, def) }.getOrDefault(def)

    private fun readFromPrefs(prefs: SharedPreferences): LyricsThemeConfig {
        val def = LyricsThemeConfig()
        val stopsRaw = prefs.safeString(KEY_CUSTOM_GRADIENT_STOPS, null)
        val customStops = stopsRaw?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.size >= 2 } ?: def.customGradientStops

        val photoRaw = prefs.safeString(KEY_AOD_PHOTO_URIS, null)
        val photoUris = photoRaw?.split("|")?.filter { it.isNotBlank() } ?: emptyList()

        val alignName = prefs.safeString(KEY_ALIGNMENT, def.alignment.name)
        val inactiveContrastName = prefs.safeString(KEY_INACTIVE_CONTRAST, def.inactiveContrast.name)
        val gradientModeName = prefs.safeString(KEY_GRADIENT_MODE, def.gradientMode.name)
        val lineAnimName = prefs.safeString(KEY_LINE_ANIMATION, def.lineAnimation.name)
        val wordStyleName = prefs.safeString(KEY_WORD_HIGHLIGHT_STYLE, def.wordHighlightStyle.name)
        val wordEffectName = prefs.safeString(KEY_WORD_EFFECT, def.wordEffect.name)
        val visStyleName = prefs.safeString(KEY_VISUALIZER_STYLE, def.visualizerStyle.name)
        val tapActionName = prefs.safeString(KEY_FLOATING_TAP_ACTION, def.floatingTapAction.name)
        val artStyleName = prefs.safeString(KEY_AOD_ALBUM_ART_STYLE, def.aodAlbumArtStyle.name)
        val photoModeName = prefs.safeString(KEY_AOD_PHOTO_MODE, def.aodPhotoMode.name)
        val latRaw = prefs.safeString(KEY_AOD_WEATHER_LAT, null)?.toDoubleOrNull() ?: Double.NaN
        val lonRaw = prefs.safeString(KEY_AOD_WEATHER_LON, null)?.toDoubleOrNull() ?: Double.NaN

        val layoutRaw = prefs.safeString(KEY_AOD_LAYOUT, null)
        val layout = LyricsThemeCatalog.deserializeLayout(layoutRaw)
        cachedLayoutRef = layout
        cachedLayoutJson = layoutRaw ?: LyricsThemeCatalog.serializeLayout(layout)

        return LyricsThemeConfig(
            overlayMasterEnabled = prefs.safeBool(KEY_OVERLAY_MASTER, def.overlayMasterEnabled),
            batterySaverAware = prefs.safeBool(KEY_BATTERY_SAVER_AWARE, def.batterySaverAware),
            showLyricNotification = prefs.safeBool(KEY_LYRIC_NOTIFICATION, def.showLyricNotification),
            floatingEnabled = prefs.safeBool(KEY_FLOATING_ENABLED, def.floatingEnabled),
            floatingBubbleMode = prefs.safeBool(KEY_FLOATING_BUBBLE, def.floatingBubbleMode),
            floatingOpenFullScreen = prefs.safeBool(KEY_FLOATING_FULLSCREEN, def.floatingOpenFullScreen),
            floatingHideResizeHandles = prefs.safeBool(KEY_FLOATING_HIDE_HANDLES, def.floatingHideResizeHandles),
            floatingTapAction = runCatching { FloatingTapAction.valueOf(tapActionName ?: "") }
                .getOrDefault(def.floatingTapAction),
            floatingCardWidthDp = prefs.safeInt(KEY_FLOATING_WIDTH, def.floatingCardWidthDp).coerceIn(220, 480),
            floatingCardHeightDp = prefs.safeInt(KEY_FLOATING_HEIGHT, def.floatingCardHeightDp).coerceIn(150, 560),
            floatingBgOpacity = prefs.safeFloat(KEY_FLOATING_BG_OPACITY, def.floatingBgOpacity).coerceIn(0f, 1f),
            floatingTextOpacity = prefs.safeFloat(KEY_FLOATING_TEXT_OPACITY, def.floatingTextOpacity).coerceIn(0.30f, 1f),
            aodEnabled = prefs.safeBool(KEY_AOD_ENABLED, def.aodEnabled),
            aodClockAboveLyrics = prefs.safeBool(KEY_AOD_CLOCK_ABOVE, def.aodClockAboveLyrics),
            aodAutoBrightness = prefs.safeBool(KEY_AOD_AUTO_BRIGHTNESS, def.aodAutoBrightness),
            aodBrightness = prefs.safeFloat(KEY_AOD_BRIGHTNESS, def.aodBrightness).coerceIn(0.01f, 1.0f),
            aodBlurredArtBg = prefs.safeBool(KEY_AOD_BLURRED_ART_BG, def.aodBlurredArtBg),
            aodBlurStrength = prefs.safeFloat(KEY_AOD_BLUR_STRENGTH, def.aodBlurStrength).coerceIn(0f, 1f),
            aodShowRomanization = prefs.safeBool(KEY_AOD_SHOW_ROMANIZATION, def.aodShowRomanization),
            autoDismissNoLyrics = prefs.safeBool(KEY_AUTO_DISMISS_NO_LYRICS, def.autoDismissNoLyrics),
            aodAlbumArtStyle = runCatching { AodAlbumArtStyle.valueOf(artStyleName ?: "") }
                .getOrDefault(def.aodAlbumArtStyle),
            aodWeatherCity = prefs.safeString(KEY_AOD_WEATHER_CITY, def.aodWeatherCity) ?: def.aodWeatherCity,
            aodWeatherLat = latRaw,
            aodWeatherLon = lonRaw,
            aodWeatherUseFahrenheit = prefs.safeBool(KEY_AOD_WEATHER_FAHRENHEIT, def.aodWeatherUseFahrenheit),
            aodPhotoUris = photoUris,
            aodPhotoMode = runCatching { AodPhotoMode.valueOf(photoModeName ?: "") }
                .getOrDefault(def.aodPhotoMode),
            aodPhotoCycleSec = prefs.safeInt(KEY_AOD_PHOTO_CYCLE_SEC, def.aodPhotoCycleSec).coerceIn(5, 180),
            aodLayout = layout,
            useAlbumArtColors = prefs.safeBool(KEY_USE_ART_COLORS, def.useAlbumArtColors),
            inactiveColorArgb = prefs.safeInt(KEY_INACTIVE_COLOR, def.inactiveColorArgb),
            inactiveContrast = runCatching { LyricsInactiveContrast.valueOf(inactiveContrastName ?: "") }
                .getOrDefault(def.inactiveContrast),
            activeColorArgb = prefs.safeInt(KEY_ACTIVE_COLOR, def.activeColorArgb),
            useActiveGradient = prefs.safeBool(KEY_USE_GRADIENT, def.useActiveGradient),
            gradientPresetId = prefs.safeString(KEY_GRADIENT_PRESET, def.gradientPresetId) ?: def.gradientPresetId,
            gradientMode = runCatching { LyricsGradientMode.valueOf(gradientModeName ?: "") }
                .getOrDefault(def.gradientMode),
            gradientSpeed = prefs.safeFloat(KEY_GRADIENT_SPEED, def.gradientSpeed).coerceIn(0.3f, 2.0f),
            gradientSpread = prefs.safeFloat(KEY_GRADIENT_SPREAD, def.gradientSpread).coerceIn(0.6f, 1.8f),
            specularIntensity = prefs.safeFloat(KEY_SPECULAR_INTENSITY, def.specularIntensity).coerceIn(0f, 0.65f),
            foilTiltReactive = prefs.safeBool(KEY_FOIL_TILT_REACTIVE, def.foilTiltReactive),
            customGradientStops = customStops,
            customGradientAngleDeg = prefs.safeFloat(KEY_GRADIENT_ANGLE, def.customGradientAngleDeg),
            alignment = runCatching { LyricsAlignment.valueOf(alignName ?: "") }.getOrDefault(def.alignment),
            fontId = prefs.safeString(KEY_FONT_ID, def.fontId) ?: def.fontId,
            activeFontWeight = prefs.safeInt(KEY_ACTIVE_WEIGHT, def.activeFontWeight).coerceIn(100, 900),
            inactiveFontWeight = prefs.safeInt(KEY_INACTIVE_WEIGHT, def.inactiveFontWeight).coerceIn(100, 900),
            activeSizeSp = prefs.safeFloat(KEY_ACTIVE_SIZE_SP, def.activeSizeSp).coerceIn(18f, 48f),
            inactiveSizeSp = prefs.safeFloat(KEY_INACTIVE_SIZE_SP, def.inactiveSizeSp).coerceIn(12f, 32f),
            lineHeightFactor = prefs.safeFloat(KEY_LINE_HEIGHT, def.lineHeightFactor).coerceIn(1.0f, 1.8f),
            interLineSpacingDp = prefs.safeInt(KEY_INTER_LINE_SPACING_DP, def.interLineSpacingDp).coerceIn(8, 64),
            bilingualSubLineGapDp = prefs.safeInt(KEY_BILINGUAL_SUBLINE_GAP_DP, def.bilingualSubLineGapDp).coerceIn(2, 14),
            extraMultiLineBreathing = prefs.safeBool(KEY_EXTRA_MULTILINE_BREATHING, def.extraMultiLineBreathing),
            letterSpacingSp = prefs.safeFloat(KEY_LETTER_SPACING, def.letterSpacingSp).coerceIn(-1.0f, 4.0f),
            lineAnimation = runCatching { LyricsLineAnimation.valueOf(lineAnimName ?: "") }
                .getOrDefault(def.lineAnimation),
            lineTransitionMs = prefs.safeInt(KEY_LINE_TRANSITION_MS, def.lineTransitionMs).coerceIn(0, 1500),
            wordHighlightStyle = runCatching { LyricsWordHighlightStyle.valueOf(wordStyleName ?: "") }
                .getOrDefault(def.wordHighlightStyle),
            wordEffect = runCatching { LyricsWordEffect.valueOf(wordEffectName ?: "") }
                .getOrDefault(def.wordEffect),
            perWordRevealMs = prefs.safeInt(KEY_PER_WORD_REVEAL_MS, def.perWordRevealMs).coerceIn(50, 800),
            sungTextGlowStrength = prefs.safeFloat(KEY_SUNG_TEXT_GLOW_STRENGTH, def.sungTextGlowStrength).coerceIn(0f, 1f),
            visualizerEnabled = prefs.safeBool(KEY_VISUALIZER_ENABLED, def.visualizerEnabled),
            visualizerStyle = runCatching { VisualizerStyle.valueOf(visStyleName ?: "") }
                .getOrDefault(def.visualizerStyle),
            visualizerHeightDp = prefs.safeInt(KEY_VISUALIZER_HEIGHT, def.visualizerHeightDp).coerceIn(32, 160),
            visualizerBrightness = prefs.safeFloat(KEY_VISUALIZER_BRIGHTNESS, def.visualizerBrightness).coerceIn(0.15f, 1.0f),
            visualizerAccurate = prefs.safeBool(KEY_VISUALIZER_ACCURATE, def.visualizerAccurate),
            visualizerShowNoLyricsAnim = prefs.safeBool(KEY_VISUALIZER_NO_LYRICS_ANIM, def.visualizerShowNoLyricsAnim),
            lyricsLanguage = prefs.safeString(KEY_LANGUAGE, def.lyricsLanguage) ?: def.lyricsLanguage,
            localLyricsFolderUri = prefs.safeString(KEY_LOCAL_FOLDER_URI, null),
            localLyricsFolderName = prefs.safeString(KEY_LOCAL_FOLDER_NAME, null),
        )
    }

    private fun writeToPrefs(prefs: SharedPreferences, c: LyricsThemeConfig) {
        val serializedLayout = if (cachedLayoutRef === c.aodLayout && cachedLayoutJson.isNotEmpty()) {
            cachedLayoutJson
        } else {
            LyricsThemeCatalog.serializeLayout(c.aodLayout).also {
                cachedLayoutRef = c.aodLayout
                cachedLayoutJson = it
            }
        }
        prefs.edit().apply {
            putBoolean(KEY_OVERLAY_MASTER, c.overlayMasterEnabled)
            putBoolean(KEY_BATTERY_SAVER_AWARE, c.batterySaverAware)
            putBoolean(KEY_LYRIC_NOTIFICATION, c.showLyricNotification)
            putBoolean(KEY_FLOATING_ENABLED, c.floatingEnabled)
            putBoolean(KEY_FLOATING_BUBBLE, c.floatingBubbleMode)
            putBoolean(KEY_FLOATING_FULLSCREEN, c.floatingOpenFullScreen)
            putBoolean(KEY_FLOATING_HIDE_HANDLES, c.floatingHideResizeHandles)
            putString(KEY_FLOATING_TAP_ACTION, c.floatingTapAction.name)
            putInt(KEY_FLOATING_WIDTH, c.floatingCardWidthDp)
            putInt(KEY_FLOATING_HEIGHT, c.floatingCardHeightDp)
            putFloat(KEY_FLOATING_BG_OPACITY, c.floatingBgOpacity)
            putFloat(KEY_FLOATING_TEXT_OPACITY, c.floatingTextOpacity)
            putBoolean(KEY_AOD_ENABLED, c.aodEnabled)
            putBoolean(KEY_AOD_CLOCK_ABOVE, c.aodClockAboveLyrics)
            putBoolean(KEY_AOD_AUTO_BRIGHTNESS, c.aodAutoBrightness)
            putFloat(KEY_AOD_BRIGHTNESS, c.aodBrightness)
            putBoolean(KEY_AOD_BLURRED_ART_BG, c.aodBlurredArtBg)
            putFloat(KEY_AOD_BLUR_STRENGTH, c.aodBlurStrength)
            putBoolean(KEY_AOD_SHOW_ROMANIZATION, c.aodShowRomanization)
            putBoolean(KEY_AUTO_DISMISS_NO_LYRICS, c.autoDismissNoLyrics)
            putString(KEY_AOD_ALBUM_ART_STYLE, c.aodAlbumArtStyle.name)
            putString(KEY_AOD_WEATHER_CITY, c.aodWeatherCity)
            putString(KEY_AOD_WEATHER_LAT, if (c.aodWeatherLat.isNaN()) "" else c.aodWeatherLat.toString())
            putString(KEY_AOD_WEATHER_LON, if (c.aodWeatherLon.isNaN()) "" else c.aodWeatherLon.toString())
            putBoolean(KEY_AOD_WEATHER_FAHRENHEIT, c.aodWeatherUseFahrenheit)
            putString(KEY_AOD_PHOTO_URIS, c.aodPhotoUris.joinToString("|"))
            putString(KEY_AOD_PHOTO_MODE, c.aodPhotoMode.name)
            putInt(KEY_AOD_PHOTO_CYCLE_SEC, c.aodPhotoCycleSec)
            putString(KEY_AOD_LAYOUT, serializedLayout)
            putBoolean(KEY_USE_ART_COLORS, c.useAlbumArtColors)
            putInt(KEY_INACTIVE_COLOR, c.inactiveColorArgb)
            putString(KEY_INACTIVE_CONTRAST, c.inactiveContrast.name)
            putInt(KEY_ACTIVE_COLOR, c.activeColorArgb)
            putBoolean(KEY_USE_GRADIENT, c.useActiveGradient)
            putString(KEY_GRADIENT_PRESET, c.gradientPresetId)
            putString(KEY_GRADIENT_MODE, c.gradientMode.name)
            putFloat(KEY_GRADIENT_SPEED, c.gradientSpeed)
            putFloat(KEY_GRADIENT_SPREAD, c.gradientSpread)
            putFloat(KEY_SPECULAR_INTENSITY, c.specularIntensity)
            putBoolean(KEY_FOIL_TILT_REACTIVE, c.foilTiltReactive)
            putString(KEY_CUSTOM_GRADIENT_STOPS, c.customGradientStops.joinToString(","))
            putFloat(KEY_GRADIENT_ANGLE, c.customGradientAngleDeg)
            putString(KEY_ALIGNMENT, c.alignment.name)
            putString(KEY_FONT_ID, c.fontId)
            putInt(KEY_ACTIVE_WEIGHT, c.activeFontWeight)
            putInt(KEY_INACTIVE_WEIGHT, c.inactiveFontWeight)
            putFloat(KEY_ACTIVE_SIZE_SP, c.activeSizeSp)
            putFloat(KEY_INACTIVE_SIZE_SP, c.inactiveSizeSp)
            putFloat(KEY_LINE_HEIGHT, c.lineHeightFactor)
            putInt(KEY_INTER_LINE_SPACING_DP, c.interLineSpacingDp)
            putInt(KEY_BILINGUAL_SUBLINE_GAP_DP, c.bilingualSubLineGapDp)
            putBoolean(KEY_EXTRA_MULTILINE_BREATHING, c.extraMultiLineBreathing)
            putFloat(KEY_LETTER_SPACING, c.letterSpacingSp)
            putString(KEY_LINE_ANIMATION, c.lineAnimation.name)
            putInt(KEY_LINE_TRANSITION_MS, c.lineTransitionMs)
            putString(KEY_WORD_HIGHLIGHT_STYLE, c.wordHighlightStyle.name)
            putString(KEY_WORD_EFFECT, c.wordEffect.name)
            putInt(KEY_PER_WORD_REVEAL_MS, c.perWordRevealMs)
            putFloat(KEY_SUNG_TEXT_GLOW_STRENGTH, c.sungTextGlowStrength)
            putBoolean(KEY_VISUALIZER_ENABLED, c.visualizerEnabled)
            putString(KEY_VISUALIZER_STYLE, c.visualizerStyle.name)
            putInt(KEY_VISUALIZER_HEIGHT, c.visualizerHeightDp)
            putFloat(KEY_VISUALIZER_BRIGHTNESS, c.visualizerBrightness)
            putBoolean(KEY_VISUALIZER_ACCURATE, c.visualizerAccurate)
            putBoolean(KEY_VISUALIZER_NO_LYRICS_ANIM, c.visualizerShowNoLyricsAnim)
            putString(KEY_LANGUAGE, c.lyricsLanguage)
            putString(KEY_LOCAL_FOLDER_URI, c.localLyricsFolderUri)
            putString(KEY_LOCAL_FOLDER_NAME, c.localLyricsFolderName)
        }.apply()
    }

    const val KEY_OVERLAY_MASTER = "lyrics_overlay_master_enabled"
    const val KEY_BATTERY_SAVER_AWARE = "lyrics_battery_saver_aware"
    const val KEY_LYRIC_NOTIFICATION = "lyrics_show_notification"
    const val KEY_FLOATING_ENABLED = "lyrics_floating_enabled"
    const val KEY_FLOATING_BUBBLE = "lyrics_floating_bubble"
    const val KEY_FLOATING_FULLSCREEN = "lyrics_floating_fullscreen"
    const val KEY_FLOATING_HIDE_HANDLES = "lyrics_floating_hide_handles"
    const val KEY_FLOATING_TAP_ACTION = "lyrics_floating_tap_action"
    const val KEY_FLOATING_WIDTH = "lyrics_floating_width_dp"
    const val KEY_FLOATING_HEIGHT = "lyrics_floating_height_dp"
    const val KEY_FLOATING_BG_OPACITY = "lyrics_floating_bg_opacity"
    const val KEY_FLOATING_TEXT_OPACITY = "lyrics_floating_text_opacity"
    const val KEY_AOD_ENABLED = "lyrics_aod_enabled"
    const val KEY_AOD_CLOCK_ABOVE = "lyrics_aod_clock_above"
    const val KEY_AOD_AUTO_BRIGHTNESS = "lyrics_aod_auto_brightness"
    const val KEY_AOD_BRIGHTNESS = "lyrics_aod_brightness"
    const val KEY_AOD_BLURRED_ART_BG = "lyrics_aod_blurred_art_bg"
    const val KEY_AOD_BLUR_STRENGTH = "lyrics_aod_blur_strength"
    const val KEY_AOD_SHOW_ROMANIZATION = "lyrics_aod_show_romanization"
    const val KEY_AUTO_DISMISS_NO_LYRICS = "lyrics_auto_dismiss_no_lyrics"
    const val KEY_AOD_ALBUM_ART_STYLE = "lyrics_aod_album_art_style"
    const val KEY_AOD_WEATHER_CITY = "lyrics_aod_weather_city"
    const val KEY_AOD_WEATHER_LAT = "lyrics_aod_weather_lat"
    const val KEY_AOD_WEATHER_LON = "lyrics_aod_weather_lon"
    const val KEY_AOD_WEATHER_FAHRENHEIT = "lyrics_aod_weather_fahrenheit"
    const val KEY_AOD_PHOTO_URIS = "lyrics_aod_photo_uris"
    const val KEY_AOD_PHOTO_MODE = "lyrics_aod_photo_mode"
    const val KEY_AOD_PHOTO_CYCLE_SEC = "lyrics_aod_photo_cycle_sec"
    const val KEY_AOD_LAYOUT = "lyrics_aod_layout_json"
    const val KEY_USE_ART_COLORS = "lyrics_theme_use_art_colors"
    const val KEY_INACTIVE_COLOR = "lyrics_theme_inactive_color"
    const val KEY_INACTIVE_CONTRAST = "lyrics_theme_inactive_contrast"
    const val KEY_ACTIVE_COLOR = "lyrics_theme_active_color"
    const val KEY_USE_GRADIENT = "lyrics_theme_use_gradient"
    const val KEY_GRADIENT_PRESET = "lyrics_theme_gradient_preset"
    const val KEY_GRADIENT_MODE = "lyrics_theme_gradient_mode"
    const val KEY_GRADIENT_SPEED = "lyrics_theme_gradient_speed"
    const val KEY_GRADIENT_SPREAD = "lyrics_theme_gradient_spread"
    const val KEY_SPECULAR_INTENSITY = "lyrics_theme_specular_intensity"
    const val KEY_FOIL_TILT_REACTIVE = "lyrics_theme_foil_tilt_reactive"
    const val KEY_CUSTOM_GRADIENT_STOPS = "lyrics_theme_custom_gradient_stops"
    const val KEY_GRADIENT_ANGLE = "lyrics_theme_gradient_angle"
    const val KEY_ALIGNMENT = "lyrics_theme_alignment"
    const val KEY_FONT_ID = "lyrics_theme_font_id"
    const val KEY_ACTIVE_WEIGHT = "lyrics_theme_active_weight"
    const val KEY_INACTIVE_WEIGHT = "lyrics_theme_inactive_weight"
    const val KEY_ACTIVE_SIZE_SP = "lyrics_theme_active_size_sp"
    const val KEY_INACTIVE_SIZE_SP = "lyrics_theme_inactive_size_sp"
    const val KEY_LINE_HEIGHT = "lyrics_theme_line_height"
    const val KEY_INTER_LINE_SPACING_DP = "lyrics_theme_inter_line_spacing_dp"
    const val KEY_BILINGUAL_SUBLINE_GAP_DP = "lyrics_theme_bilingual_subline_gap_dp"
    const val KEY_EXTRA_MULTILINE_BREATHING = "lyrics_theme_extra_multiline_breathing"
    const val KEY_LETTER_SPACING = "lyrics_theme_letter_spacing"
    const val KEY_LINE_ANIMATION = "lyrics_theme_line_animation"
    const val KEY_LINE_TRANSITION_MS = "lyrics_theme_line_transition_ms"
    const val KEY_WORD_HIGHLIGHT_STYLE = "lyrics_theme_word_highlight_style"
    const val KEY_WORD_EFFECT = "lyrics_theme_word_effect"
    const val KEY_PER_WORD_REVEAL_MS = "lyrics_theme_per_word_reveal_ms"
    const val KEY_SUNG_TEXT_GLOW_STRENGTH = "lyrics_theme_sung_text_glow_strength"
    const val KEY_VISUALIZER_ENABLED = "lyrics_visualizer_enabled"
    const val KEY_VISUALIZER_STYLE = "lyrics_visualizer_style"
    const val KEY_VISUALIZER_HEIGHT = "lyrics_visualizer_height_dp"
    const val KEY_VISUALIZER_BRIGHTNESS = "lyrics_visualizer_brightness"
    const val KEY_VISUALIZER_ACCURATE = "lyrics_visualizer_accurate"
    const val KEY_VISUALIZER_NO_LYRICS_ANIM = "lyrics_visualizer_no_lyrics_anim"
    const val KEY_LANGUAGE = "lyrics_language"
    const val KEY_LOCAL_FOLDER_URI = "lyrics_local_folder_uri"
    const val KEY_LOCAL_FOLDER_NAME = "lyrics_local_folder_name"
}
