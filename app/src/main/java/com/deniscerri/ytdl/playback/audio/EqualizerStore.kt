package com.deniscerri.ytdl.playback.audio

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide reactive store for the 10-band Media3 Equalizer.
 *
 * - Public audio/video EQ settings live in app SharedPreferences (`ytdlnis_equalizer_state_v1`).
 * - Private Vault's opt-in flag (`vaultEqEnabled`) lives strictly in RAM while a Vault session
 *   is unlocked and is persisted only inside encrypted `VaultSettings` (never in public prefs).
 */
object EqualizerStore {
    private const val PREF_KEY = "ytdlnis_equalizer_state_v1"

    private val initLock = Any()
    @Volatile
    private var appPrefs: SharedPreferences? = null

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    /** Session-scoped RAM flag synced from encrypted `VaultSettings.equalizerEnabled`. */
    private val _vaultEqEnabled = MutableStateFlow(false)
    val vaultEqEnabled: StateFlow<Boolean> = _vaultEqEnabled.asStateFlow()

    /** Monotonic counter incremented on every config mutation for lock-free audio-thread polling. */
    private val versionCounter = AtomicLong(1L)
    val version: Long
        get() = versionCounter.get()

    fun init(context: Context) {
        if (appPrefs != null) return
        synchronized(initLock) {
            if (appPrefs != null) return
            val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            appPrefs = prefs
            val loaded = EqualizerState.fromJsonString(prefs.getString(PREF_KEY, null))
            _state.value = loaded
            versionCounter.incrementAndGet()
        }
    }

    fun setVaultEqEnabledInMemory(enabled: Boolean) {
        if (_vaultEqEnabled.value != enabled) {
            _vaultEqEnabled.value = enabled
            versionCounter.incrementAndGet()
        }
    }

    fun clearVaultSessionState() {
        setVaultEqEnabledInMemory(false)
    }

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    fun setApplyToVideo(apply: Boolean) = update { it.copy(applyToVideo = apply) }

    fun setLimiterEnabled(enabled: Boolean) = update { it.copy(limiterEnabled = enabled) }

    fun setBandGain(index: Int, gainDb: Float) {
        if (index !in 0 until EqualizerDefaults.BAND_COUNT) return
        val snapped = EqualizerState.snapHalfDb(gainDb)
            .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
        update { cur ->
            val updated = cur.bandGainsDb.toMutableList()
            while (updated.size < EqualizerDefaults.BAND_COUNT) updated.add(0f)
            updated[index] = snapped
            cur.copy(
                bandGainsDb = updated,
                presetId = EqualizerDefaults.PRESET_CUSTOM_ID,
            )
        }
    }

    fun setPreamp(preampDb: Float) {
        val snapped = EqualizerState.snapHalfDb(preampDb)
            .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
        update { it.copy(preampDb = snapped) }
    }

    fun setBassBoost(bassDb: Float) {
        val snapped = EqualizerState.snapHalfDb(bassDb).coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB)
        update { it.copy(bassBoostDb = snapped) }
    }

    fun setTrebleBoost(trebleDb: Float) {
        val snapped = EqualizerState.snapHalfDb(trebleDb).coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB)
        update { it.copy(trebleBoostDb = snapped) }
    }

    fun setBalance(balance: Float) {
        val clamped = ((balance * 20f).toInt() / 20f).coerceIn(-1f, 1f)
        update { it.copy(balance = clamped) }
    }

    fun selectPreset(presetId: String) {
        update { cur ->
            val preset = cur.allPresets().firstOrNull { it.id == presetId } ?: return@update cur
            cur.copy(
                enabled = true,
                presetId = preset.id,
                bandGainsDb = preset.bandGainsDb.toList(),
                preampDb = preset.preampDb,
                bassBoostDb = preset.bassBoostDb,
                trebleBoostDb = preset.trebleBoostDb,
            )
        }
    }

    fun resetToFlat() {
        update { cur ->
            cur.copy(
                presetId = EqualizerDefaults.PRESET_FLAT_ID,
                bandGainsDb = EqualizerDefaults.FLAT_GAINS,
                preampDb = 0f,
                bassBoostDb = 0f,
                trebleBoostDb = 0f,
                balance = 0f,
            )
        }
    }

    fun saveCustomPreset(rawName: String): EqualizerPreset? {
        val cleanName = rawName.trim().take(36)
        if (cleanName.isBlank()) return null
        var created: EqualizerPreset? = null
        update { cur ->
            val existing = cur.customPresets.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
            val preset = EqualizerPreset(
                id = existing?.id ?: "custom_${UUID.randomUUID().toString().take(8)}",
                name = cleanName,
                bandGainsDb = cur.bandGainsDb.toList(),
                preampDb = cur.preampDb,
                bassBoostDb = cur.bassBoostDb,
                trebleBoostDb = cur.trebleBoostDb,
                isCustom = true,
            )
            created = preset
            val nextList = (cur.customPresets.filterNot { it.id == preset.id } + preset)
                .takeLast(EqualizerDefaults.MAX_CUSTOM_PRESETS)
            cur.copy(
                presetId = preset.id,
                customPresets = nextList,
            )
        }
        return created
    }

    fun deleteCustomPreset(presetId: String) {
        update { cur ->
            val nextList = cur.customPresets.filterNot { it.id == presetId }
            val nextPresetId = if (cur.presetId == presetId) EqualizerDefaults.PRESET_CUSTOM_ID else cur.presetId
            cur.copy(
                presetId = nextPresetId,
                customPresets = nextList,
            )
        }
    }

    private fun update(transform: (EqualizerState) -> EqualizerState) {
        val next = synchronized(initLock) {
            val updated = transform(_state.value).normalized()
            _state.value = updated
            versionCounter.incrementAndGet()
            updated
        }
        appPrefs?.edit()?.putString(PREF_KEY, next.toJsonString())?.apply()
    }
}
