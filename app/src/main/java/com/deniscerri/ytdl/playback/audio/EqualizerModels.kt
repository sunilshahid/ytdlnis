package com.deniscerri.ytdl.playback.audio

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt

/**
 * Detected public audio output route for optional Per-Device EQ auto-switching.
 * Never persisted or logged by Private Vault sessions.
 */
enum class AudioOutputRoute(val id: String, val label: String) {
    SPEAKER("speaker", "Phone Speaker"),
    WIRED("wired", "3.5mm Wired"),
    USB_DAC("usb_dac", "USB DAC"),
    BLUETOOTH("bluetooth", "Bluetooth");

    companion object {
        fun fromId(raw: String?): AudioOutputRoute =
            entries.firstOrNull { it.id == raw } ?: SPEAKER
    }
}

/**
 * Saved EQ curve snapshot bound to a specific [AudioOutputRoute].
 */
data class EqualizerDeviceProfile(
    val enabled: Boolean = true,
    val presetId: String = EqualizerDefaults.PRESET_FLAT_ID,
    val bandGainsDb: List<Float> = EqualizerDefaults.FLAT_GAINS,
    val preampDb: Float = 0f,
    val autoPreampEnabled: Boolean = false,
    val bassBoostDb: Float = 0f,
    val trebleBoostDb: Float = 0f,
    val balance: Float = 0f,
    val crossfeedEnabled: Boolean = false,
)

/**
 * Immutable preset definition for the 10-band ISO audiophile equalizer.
 */
data class EqualizerPreset(
    val id: String,
    val name: String,
    val bandGainsDb: List<Float>,
    val preampDb: Float = 0f,
    val bassBoostDb: Float = 0f,
    val trebleBoostDb: Float = 0f,
    val isCustom: Boolean = false,
)

/**
 * Persistent state for the in-app Media3 10-band Equalizer & DSP chain.
 * Public Audio/Video stores this in SharedPreferences; Private Vault stores an independent copy
 * strictly inside encrypted `VaultSettings` (`cfg_0.bin` / `cfg_1.bin`).
 */
data class EqualizerState(
    val enabled: Boolean = false,
    val presetId: String = EqualizerDefaults.PRESET_FLAT_ID,
    val bandGainsDb: List<Float> = EqualizerDefaults.FLAT_GAINS,
    val preampDb: Float = 0f,
    val autoPreampEnabled: Boolean = false,
    val smoothCurveEnabled: Boolean = false,
    val bassBoostDb: Float = 0f,
    val trebleBoostDb: Float = 0f,
    val balance: Float = 0f,
    val limiterEnabled: Boolean = true,
    val crossfeedEnabled: Boolean = false,
    val applyToVideo: Boolean = true,
    val perDeviceProfilesEnabled: Boolean = false,
    val deviceProfiles: Map<String, EqualizerDeviceProfile> = emptyMap(),
    val customPresets: List<EqualizerPreset> = emptyList(),
) {
    fun allPresets(): List<EqualizerPreset> = EqualizerDefaults.BUILT_IN_PRESETS + customPresets

    fun activePresetName(): String {
        if (presetId == EqualizerDefaults.PRESET_CUSTOM_ID) return "Custom"
        return allPresets().firstOrNull { it.id == presetId }?.name ?: "Custom"
    }

    fun summaryLabel(activeForCurrentPlayer: Boolean = enabled): String {
        if (!activeForCurrentPlayer) return "Off"
        return activePresetName()
    }

    /**
     * Effective preamp gain in dB. When [autoPreampEnabled] is true, automatically attenuates
     * by the highest positive band + shelf boost so boosted frequencies never digitally clip.
     */
    fun effectivePreampDb(): Float {
        if (!autoPreampEnabled) return preampDb
        val maxBand = (bandGainsDb.maxOrNull() ?: 0f).coerceAtLeast(0f)
        val shelfAllowance = bassBoostDb.coerceAtLeast(0f) * 0.65f + trebleBoostDb.coerceAtLeast(0f) * 0.50f
        val neededCut = -(maxBand + shelfAllowance)
        return snapHalfDb(neededCut).coerceIn(EqualizerDefaults.MIN_GAIN_DB, 0f)
    }

    fun toDeviceProfile(): EqualizerDeviceProfile = EqualizerDeviceProfile(
        enabled = enabled,
        presetId = presetId,
        bandGainsDb = bandGainsDb.toList(),
        preampDb = preampDb,
        autoPreampEnabled = autoPreampEnabled,
        bassBoostDb = bassBoostDb,
        trebleBoostDb = trebleBoostDb,
        balance = balance,
        crossfeedEnabled = crossfeedEnabled,
    )

    fun withDeviceProfile(profile: EqualizerDeviceProfile): EqualizerState = copy(
        enabled = profile.enabled,
        presetId = profile.presetId,
        bandGainsDb = profile.bandGainsDb.toList(),
        preampDb = profile.preampDb,
        autoPreampEnabled = profile.autoPreampEnabled,
        bassBoostDb = profile.bassBoostDb,
        trebleBoostDb = profile.trebleBoostDb,
        balance = profile.balance,
        crossfeedEnabled = profile.crossfeedEnabled,
    ).normalized()

    fun normalized(): EqualizerState {
        val gains = List(EqualizerDefaults.BAND_COUNT) { i ->
            (bandGainsDb.getOrNull(i) ?: 0f)
                .takeIf { it.isFinite() }
                ?.coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
                ?: 0f
        }
        return copy(
            bandGainsDb = gains,
            preampDb = preampDb.takeIf { it.isFinite() }
                ?.coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB) ?: 0f,
            bassBoostDb = bassBoostDb.takeIf { it.isFinite() }
                ?.coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB) ?: 0f,
            trebleBoostDb = trebleBoostDb.takeIf { it.isFinite() }
                ?.coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB) ?: 0f,
            balance = balance.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
        )
    }

    fun toJsonObject(): JsonObject {
        val n = normalized()
        return JsonObject().apply {
            addProperty("enabled", n.enabled)
            addProperty("presetId", n.presetId)
            add("bandGainsDb", JsonArray().apply { n.bandGainsDb.forEach { add(it) } })
            addProperty("preampDb", n.preampDb)
            addProperty("autoPreampEnabled", n.autoPreampEnabled)
            addProperty("smoothCurveEnabled", n.smoothCurveEnabled)
            addProperty("bassBoostDb", n.bassBoostDb)
            addProperty("trebleBoostDb", n.trebleBoostDb)
            addProperty("balance", n.balance)
            addProperty("limiterEnabled", n.limiterEnabled)
            addProperty("crossfeedEnabled", n.crossfeedEnabled)
            addProperty("applyToVideo", n.applyToVideo)
            addProperty("perDeviceProfilesEnabled", n.perDeviceProfilesEnabled)
            if (n.deviceProfiles.isNotEmpty()) {
                add("deviceProfiles", JsonObject().apply {
                    n.deviceProfiles.forEach { (routeId, prof) ->
                        add(routeId, JsonObject().apply {
                            addProperty("enabled", prof.enabled)
                            addProperty("presetId", prof.presetId)
                            add("bandGainsDb", JsonArray().apply { prof.bandGainsDb.forEach { add(it) } })
                            addProperty("preampDb", prof.preampDb)
                            addProperty("autoPreampEnabled", prof.autoPreampEnabled)
                            addProperty("bassBoostDb", prof.bassBoostDb)
                            addProperty("trebleBoostDb", prof.trebleBoostDb)
                            addProperty("balance", prof.balance)
                            addProperty("crossfeedEnabled", prof.crossfeedEnabled)
                        })
                    }
                })
            }
            add("customPresets", JsonArray().apply {
                n.customPresets.forEach { p ->
                    add(JsonObject().apply {
                        addProperty("id", p.id)
                        addProperty("name", p.name)
                        add("bandGainsDb", JsonArray().apply { p.bandGainsDb.forEach { add(it) } })
                        addProperty("preampDb", p.preampDb)
                        addProperty("bassBoostDb", p.bassBoostDb)
                        addProperty("trebleBoostDb", p.trebleBoostDb)
                    })
                }
            })
        }
    }

    fun toJsonString(): String = toJsonObject().toString()

    companion object {
        fun fromJsonObject(o: JsonObject): EqualizerState {
            fun optBool(obj: JsonObject, k: String, d: Boolean) =
                obj.get(k)?.takeIf { !it.isJsonNull }?.asBoolean ?: d
            fun optFloat(obj: JsonObject, k: String, d: Float) =
                obj.get(k)?.takeIf { !it.isJsonNull }?.asFloat ?: d
            fun optStr(obj: JsonObject, k: String, d: String) =
                obj.get(k)?.takeIf { !it.isJsonNull }?.asString ?: d
            fun parseGains(obj: JsonObject): List<Float> {
                val arr = obj.get("bandGainsDb")?.takeIf { it.isJsonArray }?.asJsonArray
                return List(EqualizerDefaults.BAND_COUNT) { idx ->
                    if (arr != null && idx < arr.size()) {
                        runCatching { arr[idx].asFloat }.getOrDefault(0f)
                            .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
                    } else 0f
                }
            }

            val profiles = buildMap {
                val dpObj = o.get("deviceProfiles")?.takeIf { it.isJsonObject }?.asJsonObject
                dpObj?.entrySet()?.forEach { (routeId, el) ->
                    if (el.isJsonObject) {
                        val po = el.asJsonObject
                        put(
                            routeId,
                            EqualizerDeviceProfile(
                                enabled = optBool(po, "enabled", true),
                                presetId = optStr(po, "presetId", EqualizerDefaults.PRESET_FLAT_ID),
                                bandGainsDb = parseGains(po),
                                preampDb = optFloat(po, "preampDb", 0f),
                                autoPreampEnabled = optBool(po, "autoPreampEnabled", false),
                                bassBoostDb = optFloat(po, "bassBoostDb", 0f),
                                trebleBoostDb = optFloat(po, "trebleBoostDb", 0f),
                                balance = optFloat(po, "balance", 0f),
                                crossfeedEnabled = optBool(po, "crossfeedEnabled", false),
                            )
                        )
                    }
                }
            }

            val customs = buildList {
                if (o.has("customPresets") && o.get("customPresets").isJsonArray) {
                    o.getAsJsonArray("customPresets").forEach { el ->
                        runCatching {
                            val po = el.asJsonObject
                            val id = po.get("id")?.asString?.takeIf { it.isNotBlank() } ?: return@runCatching
                            val name = po.get("name")?.asString?.takeIf { it.isNotBlank() } ?: return@runCatching
                            add(
                                EqualizerPreset(
                                    id = id,
                                    name = name.take(36),
                                    bandGainsDb = parseGains(po),
                                    preampDb = optFloat(po, "preampDb", 0f)
                                        .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB),
                                    bassBoostDb = optFloat(po, "bassBoostDb", 0f)
                                        .coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB),
                                    trebleBoostDb = optFloat(po, "trebleBoostDb", 0f)
                                        .coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB),
                                    isCustom = true,
                                )
                            )
                        }
                    }
                }
            }.take(EqualizerDefaults.MAX_CUSTOM_PRESETS)

            return EqualizerState(
                enabled = optBool(o, "enabled", false),
                presetId = optStr(o, "presetId", EqualizerDefaults.PRESET_FLAT_ID),
                bandGainsDb = parseGains(o),
                preampDb = optFloat(o, "preampDb", 0f),
                autoPreampEnabled = optBool(o, "autoPreampEnabled", false),
                smoothCurveEnabled = optBool(o, "smoothCurveEnabled", false),
                bassBoostDb = optFloat(o, "bassBoostDb", 0f),
                trebleBoostDb = optFloat(o, "trebleBoostDb", 0f),
                balance = optFloat(o, "balance", 0f),
                limiterEnabled = optBool(o, "limiterEnabled", true),
                crossfeedEnabled = optBool(o, "crossfeedEnabled", false),
                applyToVideo = optBool(o, "applyToVideo", true),
                perDeviceProfilesEnabled = optBool(o, "perDeviceProfilesEnabled", false),
                deviceProfiles = profiles,
                customPresets = customs,
            ).normalized()
        }

        fun fromJsonString(raw: String?): EqualizerState {
            if (raw.isNullOrBlank()) return EqualizerState()
            return runCatching {
                fromJsonObject(JsonParser.parseString(raw).asJsonObject)
            }.getOrElse { EqualizerState() }
        }

        fun snapHalfDb(value: Float): Float =
            (value * 2f).roundToInt() / 2f
    }
}

object EqualizerDefaults {
    const val BAND_COUNT = 10
    const val SPECTRUM_BAR_COUNT = 24
    const val MIN_GAIN_DB = -12f
    const val MAX_GAIN_DB = 12f
    const val MAX_SHELF_DB = 10f
    const val MAX_CUSTOM_PRESETS = 20
    const val PRESET_FLAT_ID = "flat"
    const val PRESET_CUSTOM_ID = "custom"

    val BAND_FREQUENCIES_HZ = floatArrayOf(
        31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
    )

    val BAND_LABELS = listOf(
        "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
    )

    val FLAT_GAINS: List<Float> = List(BAND_COUNT) { 0f }

    /**
     * Smooth / linked band dragging helper: gently pulls ±1 (50%) and ±2 (18%) neighbor bands
     * along with the dragged band's delta so one-finger sculpting produces organic curves.
     */
    fun applySmoothCurve(currentGains: List<Float>, bandIndex: Int, targetDb: Float): List<Float> {
        val result = MutableList(BAND_COUNT) { i -> currentGains.getOrNull(i) ?: 0f }
        if (bandIndex !in 0 until BAND_COUNT) return result
        val snappedTarget = EqualizerState.snapHalfDb(targetDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        val delta = snappedTarget - result[bandIndex]
        result[bandIndex] = snappedTarget
        val weights = listOf(-2 to 0.18f, -1 to 0.50f, 1 to 0.50f, 2 to 0.18f)
        for ((offset, weight) in weights) {
            val idx = bandIndex + offset
            if (idx in 0 until BAND_COUNT) {
                result[idx] = EqualizerState.snapHalfDb(result[idx] + delta * weight)
                    .coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            }
        }
        return result
    }

    val BUILT_IN_PRESETS: List<EqualizerPreset> = listOf(
        EqualizerPreset(
            id = PRESET_FLAT_ID,
            name = "Flat",
            bandGainsDb = FLAT_GAINS,
            preampDb = 0f,
        ),
        EqualizerPreset(
            id = "bass_boost",
            name = "Bass Boost",
            bandGainsDb = listOf(5.5f, 5.0f, 4.0f, 2.0f, 0.5f, 0f, 0f, 0.5f, 1.0f, 1.5f),
            preampDb = -2.0f,
        ),
        EqualizerPreset(
            id = "vocal",
            name = "Vocal / Podcast",
            bandGainsDb = listOf(-3.0f, -2.0f, -1.0f, 1.0f, 3.0f, 4.0f, 3.5f, 2.0f, 0f, -1.0f),
            preampDb = -1.0f,
        ),
        EqualizerPreset(
            id = "rock",
            name = "Rock",
            bandGainsDb = listOf(4.0f, 3.0f, 1.5f, -1.0f, -1.5f, 0.5f, 2.5f, 3.5f, 4.0f, 4.5f),
            preampDb = -1.5f,
        ),
        EqualizerPreset(
            id = "pop",
            name = "Pop",
            bandGainsDb = listOf(-1.0f, 1.5f, 3.0f, 3.5f, 2.0f, 0f, -0.5f, 1.0f, 2.5f, 3.0f),
            preampDb = -1.0f,
        ),
        EqualizerPreset(
            id = "classical",
            name = "Classical",
            bandGainsDb = listOf(3.5f, 2.5f, 1.5f, 0.5f, -0.5f, -0.5f, 0f, 2.0f, 3.0f, 4.0f),
            preampDb = -1.0f,
        ),
        EqualizerPreset(
            id = "jazz",
            name = "Jazz",
            bandGainsDb = listOf(3.0f, 2.0f, 1.0f, 2.0f, -1.0f, -1.0f, 0.5f, 2.0f, 3.0f, 3.5f),
            preampDb = -1.0f,
        ),
        EqualizerPreset(
            id = "electronic",
            name = "Electronic",
            bandGainsDb = listOf(4.5f, 4.0f, 1.5f, 0f, -1.5f, 1.5f, 0.5f, 2.0f, 4.0f, 4.5f),
            preampDb = -1.5f,
        ),
        EqualizerPreset(
            id = "late_night",
            name = "Late Night",
            bandGainsDb = listOf(-2.5f, -1.5f, 0f, 1.5f, 2.5f, 2.5f, 2.0f, 1.0f, -1.0f, -2.0f),
            preampDb = 0f,
        ),
        EqualizerPreset(
            id = "headphone_clarity",
            name = "Headphone Clarity",
            bandGainsDb = listOf(2.0f, 1.5f, 0f, -1.0f, 0f, 1.0f, 2.5f, 3.5f, 3.0f, 2.0f),
            preampDb = -1.0f,
        ),
    )
}
