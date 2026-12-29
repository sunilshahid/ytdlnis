package com.deniscerri.ytdl.playback.audio

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt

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
 */
data class EqualizerState(
    val enabled: Boolean = false,
    val presetId: String = EqualizerDefaults.PRESET_FLAT_ID,
    val bandGainsDb: List<Float> = EqualizerDefaults.FLAT_GAINS,
    val preampDb: Float = 0f,
    val bassBoostDb: Float = 0f,
    val trebleBoostDb: Float = 0f,
    val balance: Float = 0f,
    val limiterEnabled: Boolean = true,
    val applyToVideo: Boolean = true,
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

    fun toJsonString(): String {
        val n = normalized()
        return JsonObject().apply {
            addProperty("enabled", n.enabled)
            addProperty("presetId", n.presetId)
            add("bandGainsDb", JsonArray().apply { n.bandGainsDb.forEach { add(it) } })
            addProperty("preampDb", n.preampDb)
            addProperty("bassBoostDb", n.bassBoostDb)
            addProperty("trebleBoostDb", n.trebleBoostDb)
            addProperty("balance", n.balance)
            addProperty("limiterEnabled", n.limiterEnabled)
            addProperty("applyToVideo", n.applyToVideo)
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
        }.toString()
    }

    companion object {
        fun fromJsonString(raw: String?): EqualizerState {
            if (raw.isNullOrBlank()) return EqualizerState()
            return runCatching {
                val o = JsonParser.parseString(raw).asJsonObject
                fun optBool(k: String, d: Boolean) = o.get(k)?.takeIf { !it.isJsonNull }?.asBoolean ?: d
                fun optFloat(k: String, d: Float) = o.get(k)?.takeIf { !it.isJsonNull }?.asFloat ?: d
                fun optStr(k: String, d: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asString ?: d

                val gains = if (o.has("bandGainsDb") && o.get("bandGainsDb").isJsonArray) {
                    val arr = o.getAsJsonArray("bandGainsDb")
                    List(EqualizerDefaults.BAND_COUNT) { idx ->
                        if (idx < arr.size()) runCatching { arr[idx].asFloat }.getOrDefault(0f) else 0f
                    }
                } else EqualizerDefaults.FLAT_GAINS

                val customs = buildList {
                    if (o.has("customPresets") && o.get("customPresets").isJsonArray) {
                        o.getAsJsonArray("customPresets").forEach { el ->
                            runCatching {
                                val po = el.asJsonObject
                                val id = po.get("id")?.asString?.takeIf { it.isNotBlank() } ?: return@runCatching
                                val name = po.get("name")?.asString?.takeIf { it.isNotBlank() } ?: return@runCatching
                                val pArr = po.getAsJsonArray("bandGainsDb")
                                val pGains = List(EqualizerDefaults.BAND_COUNT) { idx ->
                                    if (pArr != null && idx < pArr.size()) {
                                        runCatching { pArr[idx].asFloat }.getOrDefault(0f)
                                            .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
                                    } else 0f
                                }
                                add(
                                    EqualizerPreset(
                                        id = id,
                                        name = name.take(36),
                                        bandGainsDb = pGains,
                                        preampDb = po.get("preampDb")?.asFloat
                                            ?.coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
                                            ?: 0f,
                                        bassBoostDb = po.get("bassBoostDb")?.asFloat
                                            ?.coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB) ?: 0f,
                                        trebleBoostDb = po.get("trebleBoostDb")?.asFloat
                                            ?.coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB) ?: 0f,
                                        isCustom = true,
                                    )
                                )
                            }
                        }
                    }
                }.take(EqualizerDefaults.MAX_CUSTOM_PRESETS)

                EqualizerState(
                    enabled = optBool("enabled", false),
                    presetId = optStr("presetId", EqualizerDefaults.PRESET_FLAT_ID),
                    bandGainsDb = gains,
                    preampDb = optFloat("preampDb", 0f),
                    bassBoostDb = optFloat("bassBoostDb", 0f),
                    trebleBoostDb = optFloat("trebleBoostDb", 0f),
                    balance = optFloat("balance", 0f),
                    limiterEnabled = optBool("limiterEnabled", true),
                    applyToVideo = optBool("applyToVideo", true),
                    customPresets = customs,
                ).normalized()
            }.getOrElse { EqualizerState() }
        }

        fun snapHalfDb(value: Float): Float =
            (value * 2f).roundToInt() / 2f
    }
}

object EqualizerDefaults {
    const val BAND_COUNT = 10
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
