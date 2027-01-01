package com.deniscerri.ytdl.ui.compose.theme

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.json.JSONArray
import org.json.JSONObject

data class CustomPalette(
    val id: String,
    val name: String,
    val primarySeed: Int,
    val secondarySeed: Int? = null,
    val tertiarySeed: Int? = null,
    val variant: PaletteVariant = PaletteVariant.TONAL_SPOT,
)

data class ThemeConfig(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val paletteId: String = "blue",
    val customSeed: Int? = null,
    val customPalettes: List<CustomPalette> = emptyList(),
    val materialYou: Boolean = false,
    val highContrast: Boolean = false,
    val compact: Boolean = false,
    val reduceMotion: Boolean = false,
    val uiStyle: UiStyleConfig = UiStyleConfig.DEFAULT,
) {
    fun activeCustomPalette(): CustomPalette? =
        customPalettes.firstOrNull { it.id == paletteId }
}

object ThemeController {
    private const val KEY_CUSTOM_PALETTES = "custom_palettes"
    private const val KEY_UI_STYLE_CONFIG = "ui_style_config_json"

    private val _config = MutableStateFlow(ThemeConfig())
    val config: StateFlow<ThemeConfig> = _config.asStateFlow()

    private var prefs: SharedPreferences? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun init(context: Context) {
        if (prefs != null) return
        val sp = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        prefs = sp
        _config.value = readConfig(sp)

        listener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPreferences, key ->
            when (key) {
                "ytdlnis_theme", "theme_accent", "custom_palette_seed", KEY_CUSTOM_PALETTES,
                KEY_UI_STYLE_CONFIG, "material_you", "high_contrast", "compact_mode", "reduce_motion" -> {
                    _config.value = readConfig(sharedPreferences)
                }
            }
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun readConfig(sp: SharedPreferences): ThemeConfig {
        val themeStr = sp.getString("ytdlnis_theme", "System") ?: "System"
        val mode = when (themeStr.lowercase()) {
            "light" -> ThemeMode.LIGHT
            "dusk" -> ThemeMode.DUSK
            "dark" -> ThemeMode.DARK
            "oled" -> ThemeMode.OLED
            else -> ThemeMode.SYSTEM
        }
        val accentStr = sp.getString("theme_accent", "blue") ?: "blue"
        val customSeed = if (sp.contains("custom_palette_seed")) sp.getInt("custom_palette_seed", 0) else null
        var customPalettes = decodeCustomPalettes(sp.getString(KEY_CUSTOM_PALETTES, null))
        if (customPalettes.isEmpty() && customSeed != null) {
            customPalettes = listOf(
                CustomPalette(
                    id = "custom",
                    name = "Custom",
                    primarySeed = customSeed,
                )
            )
        }

        val materialYou = if (sp.contains("material_you")) {
            sp.getBoolean("material_you", false)
        } else {
            accentStr.equals("Default", ignoreCase = true)
        }
        val highContrast = sp.getBoolean("high_contrast", false)
        val compact = sp.getBoolean("compact_mode", false)
        val reduceMotion = sp.getBoolean("reduce_motion", false)
        val uiStyle = UiStyleConfig.fromJsonString(sp.getString(KEY_UI_STYLE_CONFIG, null))

        return ThemeConfig(
            mode = mode,
            paletteId = if (accentStr.equals("Default", ignoreCase = true)) "blue" else accentStr,
            customSeed = customSeed,
            customPalettes = customPalettes,
            materialYou = materialYou,
            highContrast = highContrast,
            compact = compact,
            reduceMotion = reduceMotion,
            uiStyle = uiStyle,
        )
    }

    fun update(transform: (ThemeConfig) -> ThemeConfig) {
        val next = transform(_config.value)
        _config.value = next
        prefs?.edit()?.apply {
            putString("ytdlnis_theme", when (next.mode) {
                ThemeMode.LIGHT -> "Light"
                ThemeMode.DUSK -> "Dusk"
                ThemeMode.DARK -> "Dark"
                ThemeMode.OLED -> "OLED"
                ThemeMode.SYSTEM -> "System"
            })
            putString("theme_accent", next.paletteId)
            if (next.customSeed != null) {
                putInt("custom_palette_seed", next.customSeed)
            } else {
                remove("custom_palette_seed")
            }
            if (next.customPalettes.isNotEmpty()) {
                putString(KEY_CUSTOM_PALETTES, encodeCustomPalettes(next.customPalettes))
            } else {
                remove(KEY_CUSTOM_PALETTES)
            }
            putBoolean("material_you", next.materialYou)
            putBoolean("high_contrast", next.highContrast)
            putBoolean("compact_mode", next.compact)
            putBoolean("reduce_motion", next.reduceMotion)
            putString(KEY_UI_STYLE_CONFIG, next.uiStyle.toJsonString())
            apply()
        }
    }

    fun updateUiStyle(transform: (UiStyleConfig) -> UiStyleConfig) {
        update { cur -> cur.copy(uiStyle = transform(cur.uiStyle)) }
    }

    fun applyLookPreset(preset: AppLookPreset) {
        update { cur ->
            cur.copy(
                mode = preset.preferredThemeMode ?: cur.mode,
                uiStyle = preset.uiStyle,
            )
        }
    }

    fun resetUiStyle() {
        update { cur -> cur.copy(uiStyle = UiStyleConfig.DEFAULT) }
    }

    /** Exports the active non-private visual configuration (Theme + Palette + UI Style) as JSON. */
    fun exportThemeCode(current: ThemeConfig = _config.value): String = JsonObject().apply {
        addProperty("schema", 1)
        addProperty("mode", current.mode.name)
        addProperty("paletteId", current.paletteId)
        addProperty("materialYou", current.materialYou)
        addProperty("highContrast", current.highContrast)
        addProperty("compact", current.compact)
        addProperty("reduceMotion", current.reduceMotion)
        add("uiStyle", current.uiStyle.toJsonObject())
    }.toString()

    /** Imports a JSON theme preset exported via [exportThemeCode]. Returns true on success. */
    fun importThemeCode(rawJson: String): Boolean = runCatching {
        val elem = JsonParser.parseString(rawJson.trim())
        if (!elem.isJsonObject) return@runCatching false
        val obj = elem.asJsonObject
        val uiStyleObj = obj.get("uiStyle")?.takeIf { it.isJsonObject }?.asJsonObject
        val parsedStyle = UiStyleConfig.fromJsonObject(uiStyleObj)
        val modeStr = obj.get("mode")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val parsedMode = runCatching { ThemeMode.valueOf(modeStr) }.getOrNull()
        val paletteId = obj.get("paletteId")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()
        fun optBool(key: String, def: Boolean): Boolean =
            runCatching { obj.get(key)?.takeIf { !it.isJsonNull }?.asBoolean }.getOrNull() ?: def
        update { cur ->
            val validPalette = when {
                paletteId.isBlank() -> cur.paletteId
                PaletteCatalog.entries.any { it.id == paletteId } -> paletteId
                cur.customPalettes.any { it.id == paletteId } -> paletteId
                else -> cur.paletteId
            }
            cur.copy(
                mode = parsedMode ?: cur.mode,
                paletteId = validPalette,
                materialYou = optBool("materialYou", cur.materialYou),
                highContrast = optBool("highContrast", cur.highContrast),
                compact = optBool("compact", cur.compact),
                reduceMotion = optBool("reduceMotion", cur.reduceMotion),
                uiStyle = parsedStyle,
            )
        }
        true
    }.getOrDefault(false)

    fun upsertCustomPalette(palette: CustomPalette, applyImmediately: Boolean = true) {
        update { cur ->
            val updatedList = cur.customPalettes
                .filterNot { it.id == palette.id }
                .plus(palette)
            cur.copy(
                customPalettes = updatedList,
                paletteId = if (applyImmediately) palette.id else cur.paletteId,
                customSeed = if (applyImmediately) palette.primarySeed else cur.customSeed,
                materialYou = if (applyImmediately) false else cur.materialYou,
            )
        }
    }

    fun deleteCustomPalette(id: String) {
        update { cur ->
            val remaining = cur.customPalettes.filterNot { it.id == id }
            val wasSelected = cur.paletteId == id
            cur.copy(
                customPalettes = remaining,
                paletteId = if (wasSelected) PaletteCatalog.entries.first().id else cur.paletteId,
                customSeed = if (wasSelected) null else cur.customSeed,
            )
        }
    }

    fun selectCustomPalette(palette: CustomPalette) {
        update { cur ->
            cur.copy(
                paletteId = palette.id,
                customSeed = palette.primarySeed,
                materialYou = false,
            )
        }
    }

    private fun encodeCustomPalettes(list: List<CustomPalette>): String {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("primarySeed", p.primarySeed)
                    if (p.secondarySeed != null) put("secondarySeed", p.secondarySeed)
                    if (p.tertiarySeed != null) put("tertiarySeed", p.tertiarySeed)
                    put("variant", p.variant.name)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeCustomPalettes(raw: String?): List<CustomPalette> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val variantName = obj.optString("variant", PaletteVariant.TONAL_SPOT.name)
                    val variant = runCatching { PaletteVariant.valueOf(variantName) }
                        .getOrDefault(PaletteVariant.TONAL_SPOT)
                    add(
                        CustomPalette(
                            id = obj.getString("id"),
                            name = obj.optString("name", "Custom"),
                            primarySeed = obj.getInt("primarySeed"),
                            secondarySeed = if (obj.has("secondarySeed")) obj.getInt("secondarySeed") else null,
                            tertiarySeed = if (obj.has("tertiarySeed")) obj.getInt("tertiarySeed") else null,
                            variant = variant,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

fun resolveScheme(context: Context, config: ThemeConfig, dark: Boolean): ColorScheme {
    val dynamic = config.materialYou && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val customPalette = config.activeCustomPalette()
    val entry = PaletteCatalog.byId(config.paletteId)
    val effectiveSeed = customPalette?.primarySeed ?: config.customSeed ?: entry.seed
    val effectiveVariant = customPalette?.variant ?: entry.variant

    val base = when {
        dynamic && dark -> dynamicDarkColorScheme(context)
        dynamic -> dynamicLightColorScheme(context)
        else -> buildColorScheme(
            seed = effectiveSeed,
            dark = dark,
            variant = effectiveVariant,
            contrast = if (config.highContrast) 1.0 else 0.0,
            secondarySeed = customPalette?.secondarySeed,
            tertiarySeed = customPalette?.tertiarySeed,
        )
    }
    return when (config.mode) {
        ThemeMode.DUSK -> {
            val s = schemeFor(
                seed = effectiveSeed,
                dark = true,
                variant = effectiveVariant,
                contrast = 0.0,
            )
            base.toDusk(s.neutralPalette.hue, s.neutralPalette.chroma)
        }
        ThemeMode.OLED -> base.toOled()
        else -> base
    }
}
