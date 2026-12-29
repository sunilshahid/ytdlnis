package com.deniscerri.ytdl.playback.audio

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide reactive store for the 10-band Media3 Equalizer with **strict Private Vault isolation**:
 *
 * - **Public Audio/Video (`state`)** is stored in app SharedPreferences (`ytdlnis_equalizer_state_v1`)
 *   and supports optional Per-Device Auto-Switching across Speaker / 3.5mm Wired / USB DAC / Bluetooth.
 * - **Private Vault (`vaultState`)** lives **strictly in RAM** while a Vault session is unlocked,
 *   is persisted ONLY inside encrypted `VaultSettings` (`cfg_0.bin` / `cfg_1.bin`), NEVER reads or
 *   writes public SharedPreferences, and is immediately zeroed back to Flat/Off on Vault lock.
 */
object EqualizerStore {
    private const val PREF_KEY = "ytdlnis_equalizer_state_v1"

    private val initLock = Any()
    @Volatile
    private var appPrefs: SharedPreferences? = null

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    /** Strictly isolated RAM-only EqualizerState for the active unlocked Private Vault session. */
    private val _vaultState = MutableStateFlow(EqualizerState())
    val vaultState: StateFlow<EqualizerState> = _vaultState.asStateFlow()

    /** Ephemeral hold-to-bypass flag for instant A/B raw comparison (never persisted). */
    private val _bypassHeld = MutableStateFlow(false)
    val bypassHeld: StateFlow<Boolean> = _bypassHeld.asStateFlow()

    /** Live detected public audio output route (never logged or used inside Private Vault). */
    private val _activeRoute = MutableStateFlow(AudioOutputRoute.SPEAKER)
    val activeRoute: StateFlow<AudioOutputRoute> = _activeRoute.asStateFlow()

    /** Live zero-permission 24-bar FFT spectrum streams (computed ONLY while EQ sheet is open). */
    private val _publicSpectrum = MutableStateFlow(FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT))
    val publicSpectrum: StateFlow<FloatArray> = _publicSpectrum.asStateFlow()

    private val _vaultSpectrum = MutableStateFlow(FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT))
    val vaultSpectrum: StateFlow<FloatArray> = _vaultSpectrum.asStateFlow()

    private val publicSpectrumObservers = AtomicInteger(0)
    private val vaultSpectrumObservers = AtomicInteger(0)

    private val versionCounter = AtomicLong(1L)
    val version: Long get() = versionCounter.get()

    private val vaultVersionCounter = AtomicLong(1L)
    val vaultVersion: Long get() = vaultVersionCounter.get()

    fun init(context: Context) {
        if (appPrefs != null) return
        synchronized(initLock) {
            if (appPrefs != null) return
            val appCtx = context.applicationContext
            val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)
            appPrefs = prefs
            val loaded = EqualizerState.fromJsonString(prefs.getString(PREF_KEY, null))
            _state.value = loaded
            versionCounter.incrementAndGet()
            registerAudioRouteMonitor(appCtx)
        }
    }

    // ── Vault-isolated RAM state (zero public SharedPreferences touch) ───────

    fun loadVaultState(vaultEq: EqualizerState) {
        synchronized(initLock) {
            _vaultState.value = vaultEq.copy(
                applyToVideo = true,
                perDeviceProfilesEnabled = false,
                deviceProfiles = emptyMap(),
            ).normalized()
            vaultVersionCounter.incrementAndGet()
        }
    }

    fun updateVaultState(transform: (EqualizerState) -> EqualizerState): EqualizerState =
        synchronized(initLock) {
            val updated = transform(_vaultState.value).copy(
                applyToVideo = true,
                perDeviceProfilesEnabled = false,
                deviceProfiles = emptyMap(),
            ).normalized()
            _vaultState.value = updated
            vaultVersionCounter.incrementAndGet()
            updated
        }

    fun clearVaultSessionState() {
        synchronized(initLock) {
            _vaultState.value = EqualizerState()
            vaultVersionCounter.incrementAndGet()
        }
        _vaultSpectrum.value = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
        _bypassHeld.value = false
    }

    // ── Hold-to-bypass & Zero-permission Live FFT Spectrum ───────────────────

    fun setBypassHeld(held: Boolean) {
        if (_bypassHeld.value != held) {
            _bypassHeld.value = held
        }
    }

    fun acquireSpectrumObserver(isVault: Boolean) {
        if (isVault) vaultSpectrumObservers.incrementAndGet()
        else publicSpectrumObservers.incrementAndGet()
    }

    fun releaseSpectrumObserver(isVault: Boolean) {
        if (isVault) {
            if (vaultSpectrumObservers.decrementAndGet().coerceAtLeast(0) == 0) {
                vaultSpectrumObservers.set(0)
                _vaultSpectrum.value = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
            }
        } else {
            if (publicSpectrumObservers.decrementAndGet().coerceAtLeast(0) == 0) {
                publicSpectrumObservers.set(0)
                _publicSpectrum.value = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
            }
        }
    }

    fun isSpectrumObserved(isVault: Boolean): Boolean =
        if (isVault) vaultSpectrumObservers.get() > 0 else publicSpectrumObservers.get() > 0

    internal fun publishSpectrum(isVault: Boolean, bars: FloatArray) {
        if (isVault) _vaultSpectrum.value = bars
        else _publicSpectrum.value = bars
    }

    // ── Unified State Transforms (reused cleanly by Public & Vault) ──────────

    fun transformBandGain(cur: EqualizerState, index: Int, gainDb: Float): EqualizerState {
        if (index !in 0 until EqualizerDefaults.BAND_COUNT) return cur
        val nextGains = if (cur.smoothCurveEnabled) {
            EqualizerDefaults.applySmoothCurve(cur.bandGainsDb, index, gainDb)
        } else {
            val snapped = EqualizerState.snapHalfDb(gainDb)
                .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB)
            cur.bandGainsDb.toMutableList().apply {
                while (size < EqualizerDefaults.BAND_COUNT) add(0f)
                this[index] = snapped
            }
        }
        return cur.copy(
            bandGainsDb = nextGains,
            presetId = EqualizerDefaults.PRESET_CUSTOM_ID,
        )
    }

    fun transformSelectPreset(cur: EqualizerState, presetId: String): EqualizerState {
        val preset = cur.allPresets().firstOrNull { it.id == presetId } ?: return cur
        return cur.copy(
            enabled = true,
            presetId = preset.id,
            bandGainsDb = preset.bandGainsDb.toList(),
            preampDb = preset.preampDb,
            bassBoostDb = preset.bassBoostDb,
            trebleBoostDb = preset.trebleBoostDb,
        )
    }

    fun transformResetToFlat(cur: EqualizerState): EqualizerState = cur.copy(
        presetId = EqualizerDefaults.PRESET_FLAT_ID,
        bandGainsDb = EqualizerDefaults.FLAT_GAINS,
        preampDb = 0f,
        bassBoostDb = 0f,
        trebleBoostDb = 0f,
        balance = 0f,
    )

    fun transformSaveCustomPreset(cur: EqualizerState, rawName: String): EqualizerState {
        val cleanName = rawName.trim().take(36)
        if (cleanName.isBlank()) return cur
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
        val nextList = (cur.customPresets.filterNot { it.id == preset.id } + preset)
            .takeLast(EqualizerDefaults.MAX_CUSTOM_PRESETS)
        return cur.copy(
            presetId = preset.id,
            customPresets = nextList,
        )
    }

    fun transformDeleteCustomPreset(cur: EqualizerState, presetId: String): EqualizerState {
        val nextList = cur.customPresets.filterNot { it.id == presetId }
        val nextPresetId = if (cur.presetId == presetId) EqualizerDefaults.PRESET_CUSTOM_ID else cur.presetId
        return cur.copy(
            presetId = nextPresetId,
            customPresets = nextList,
        )
    }

    // ── Public Audio/Video Mutators ──────────────────────────────────────────

    fun setEnabled(enabled: Boolean) = updatePublic { it.copy(enabled = enabled) }

    fun setApplyToVideo(apply: Boolean) = updatePublic(recordRouteProfile = false) { it.copy(applyToVideo = apply) }

    fun setLimiterEnabled(enabled: Boolean) = updatePublic(recordRouteProfile = false) { it.copy(limiterEnabled = enabled) }

    fun setAutoPreampEnabled(enabled: Boolean) = updatePublic { it.copy(autoPreampEnabled = enabled) }

    fun setSmoothCurveEnabled(enabled: Boolean) = updatePublic(recordRouteProfile = false) { it.copy(smoothCurveEnabled = enabled) }

    fun setCrossfeedEnabled(enabled: Boolean) = updatePublic { it.copy(crossfeedEnabled = enabled) }

    fun setPerDeviceProfilesEnabled(enabled: Boolean) = updatePublic(recordRouteProfile = false) { cur ->
        val nextProfiles = if (enabled) {
            cur.deviceProfiles + (_activeRoute.value.id to cur.toDeviceProfile())
        } else {
            cur.deviceProfiles
        }
        cur.copy(
            perDeviceProfilesEnabled = enabled,
            deviceProfiles = nextProfiles,
        )
    }

    fun setBandGain(index: Int, gainDb: Float) = updatePublic { cur ->
        transformBandGain(cur, index, gainDb)
    }

    fun setPreamp(preampDb: Float) = updatePublic { cur ->
        cur.copy(
            autoPreampEnabled = false,
            preampDb = EqualizerState.snapHalfDb(preampDb)
                .coerceIn(EqualizerDefaults.MIN_GAIN_DB, EqualizerDefaults.MAX_GAIN_DB),
        )
    }

    fun setBassBoost(bassDb: Float) = updatePublic { cur ->
        cur.copy(
            bassBoostDb = EqualizerState.snapHalfDb(bassDb).coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB)
        )
    }

    fun setTrebleBoost(trebleDb: Float) = updatePublic { cur ->
        cur.copy(
            trebleBoostDb = EqualizerState.snapHalfDb(trebleDb).coerceIn(0f, EqualizerDefaults.MAX_SHELF_DB)
        )
    }

    fun setBalance(balance: Float) = updatePublic { cur ->
        val clamped = ((balance * 20f).toInt() / 20f).coerceIn(-1f, 1f)
        cur.copy(balance = clamped)
    }

    fun selectPreset(presetId: String) = updatePublic { cur ->
        transformSelectPreset(cur, presetId)
    }

    fun resetToFlat() = updatePublic { cur ->
        transformResetToFlat(cur)
    }

    fun saveCustomPreset(rawName: String) = updatePublic { cur ->
        transformSaveCustomPreset(cur, rawName)
    }

    fun deleteCustomPreset(presetId: String) = updatePublic { cur ->
        transformDeleteCustomPreset(cur, presetId)
    }

    private fun updatePublic(
        recordRouteProfile: Boolean = true,
        transform: (EqualizerState) -> EqualizerState,
    ) {
        val next = synchronized(initLock) {
            val base = transform(_state.value).normalized()
            val updated = if (recordRouteProfile && base.perDeviceProfilesEnabled) {
                base.copy(deviceProfiles = base.deviceProfiles + (_activeRoute.value.id to base.toDeviceProfile()))
            } else {
                base
            }
            _state.value = updated
            versionCounter.incrementAndGet()
            updated
        }
        appPrefs?.edit()?.putString(PREF_KEY, next.toJsonString())?.apply()
    }

    // ── Public Audio Device Route Monitoring (API 23+) ───────────────────────

    private fun registerAudioRouteMonitor(appCtx: Context) {
        val am = runCatching { appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull() ?: return
        refreshAudioRoute(am, applyProfile = false)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                refreshAudioRoute(am, applyProfile = true)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                refreshAudioRoute(am, applyProfile = true)
            }
        }
        runCatching { am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper())) }
    }

    private fun refreshAudioRoute(am: AudioManager, applyProfile: Boolean) {
        val route = detectCurrentRoute(am)
        val prev = _activeRoute.value
        _activeRoute.value = route
        if (!applyProfile || route == prev) return
        val next = synchronized(initLock) {
            val cur = _state.value
            if (!cur.perDeviceProfilesEnabled) return
            val saved = cur.deviceProfiles[route.id] ?: return
            val switched = cur.withDeviceProfile(saved)
            _state.value = switched
            versionCounter.incrementAndGet()
            switched
        }
        appPrefs?.edit()?.putString(PREF_KEY, next.toJsonString())?.apply()
    }

    private fun detectCurrentRoute(am: AudioManager): AudioOutputRoute {
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        var hasUsb = false
        var hasWired = false
        var hasBluetooth = false
        for (dev in outputs) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> hasUsb = true

                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_LINE_ANALOG -> hasWired = true

                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> hasBluetooth = true

                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET || dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                    ) {
                        hasBluetooth = true
                    }
                }
            }
        }
        return when {
            hasUsb -> AudioOutputRoute.USB_DAC
            hasWired -> AudioOutputRoute.WIRED
            hasBluetooth -> AudioOutputRoute.BLUETOOTH
            else -> AudioOutputRoute.SPEAKER
        }
    }
}
