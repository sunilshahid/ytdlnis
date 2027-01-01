package com.deniscerri.ytdl.playback.seekbar

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent store for Audio & Public Video Seekbar Styles, plus a strictly RAM-only
 * state channel for Private Vault (persisted exclusively inside encrypted `cfg_0/1.bin`).
 */
object SeekbarStyleStore {

    private const val KEY_AUDIO_TRACK = "seekbar_audio_track_style"
    private const val KEY_AUDIO_PLAYHEAD = "seekbar_audio_playhead_shape"
    private const val KEY_VIDEO_TRACK = "seekbar_video_track_style"
    private const val KEY_VIDEO_PLAYHEAD = "seekbar_video_playhead_shape"
    private const val KEY_VIDEO_COLOR_MODE = "seekbar_video_color_mode"
    private const val KEY_VIDEO_CUSTOM_COLOR = "seekbar_video_custom_color"

    @Volatile
    private var initialized = false

    @Volatile
    private var appPrefs: SharedPreferences? = null

    private val _audioStyle = MutableStateFlow(SeekbarStyleConfig.DEFAULT_AUDIO)
    val audioStyle: StateFlow<SeekbarStyleConfig> = _audioStyle.asStateFlow()

    private val _videoStyle = MutableStateFlow(SeekbarStyleConfig.DEFAULT_VIDEO)
    val videoStyle: StateFlow<SeekbarStyleConfig> = _videoStyle.asStateFlow()

    /** Strictly RAM-only Vault style — never reads from or writes to public SharedPreferences. */
    private val _vaultStyle = MutableStateFlow(SeekbarStyleConfig.DEFAULT_VAULT)
    val vaultStyle: StateFlow<SeekbarStyleConfig> = _vaultStyle.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            appPrefs = prefs
            _audioStyle.value = SeekbarStyleConfig(
                trackStyle = SeekbarTrackStyle.fromId(
                    prefs.getString(KEY_AUDIO_TRACK, null),
                    SeekbarStyleConfig.DEFAULT_AUDIO.trackStyle,
                ),
                playheadShape = SeekbarPlayheadShape.fromId(
                    prefs.getString(KEY_AUDIO_PLAYHEAD, null),
                    SeekbarStyleConfig.DEFAULT_AUDIO.playheadShape,
                ),
            )
            _videoStyle.value = SeekbarStyleConfig(
                trackStyle = SeekbarTrackStyle.fromId(
                    prefs.getString(KEY_VIDEO_TRACK, null),
                    SeekbarStyleConfig.DEFAULT_VIDEO.trackStyle,
                ),
                playheadShape = SeekbarPlayheadShape.fromId(
                    prefs.getString(KEY_VIDEO_PLAYHEAD, null),
                    SeekbarStyleConfig.DEFAULT_VIDEO.playheadShape,
                ),
                colorMode = SeekbarColorMode.fromId(
                    prefs.getString(KEY_VIDEO_COLOR_MODE, null),
                    SeekbarStyleConfig.DEFAULT_VIDEO.colorMode,
                ),
                customColorArgb = prefs.getInt(
                    KEY_VIDEO_CUSTOM_COLOR,
                    SeekbarStyleConfig.DEFAULT_CUSTOM_COLOR_ARGB,
                ) or (0xFF shl 24),
            )
            initialized = true
        }
    }

    fun current(scope: SeekbarScope): SeekbarStyleConfig = when (scope) {
        SeekbarScope.AUDIO -> _audioStyle.value
        SeekbarScope.VIDEO -> _videoStyle.value
        SeekbarScope.VAULT -> _vaultStyle.value
    }

    fun stateFlow(scope: SeekbarScope): StateFlow<SeekbarStyleConfig> = when (scope) {
        SeekbarScope.AUDIO -> audioStyle
        SeekbarScope.VIDEO -> videoStyle
        SeekbarScope.VAULT -> vaultStyle
    }

    fun updatePublicStyle(scope: SeekbarScope, config: SeekbarStyleConfig) {
        when (scope) {
            SeekbarScope.AUDIO -> {
                _audioStyle.value = config
                appPrefs?.edit()
                    ?.putString(KEY_AUDIO_TRACK, config.trackStyle.id)
                    ?.putString(KEY_AUDIO_PLAYHEAD, config.playheadShape.id)
                    ?.apply()
            }
            SeekbarScope.VIDEO -> {
                _videoStyle.value = config
                appPrefs?.edit()
                    ?.putString(KEY_VIDEO_TRACK, config.trackStyle.id)
                    ?.putString(KEY_VIDEO_PLAYHEAD, config.playheadShape.id)
                    ?.putString(KEY_VIDEO_COLOR_MODE, config.colorMode.id)
                    ?.putInt(KEY_VIDEO_CUSTOM_COLOR, config.customColorArgb)
                    ?.apply()
            }
            SeekbarScope.VAULT -> {
                // Vault persists strictly via encrypted VaultSettings, never SharedPreferences.
                _vaultStyle.value = config
            }
        }
    }

    fun resetPublicDefaults() {
        updatePublicStyle(SeekbarScope.AUDIO, SeekbarStyleConfig.DEFAULT_AUDIO)
        updatePublicStyle(SeekbarScope.VIDEO, SeekbarStyleConfig.DEFAULT_VIDEO)
    }

    /** Loads decrypted Vault seekbar style into RAM for the active unlocked session. */
    fun loadVaultStyle(config: SeekbarStyleConfig) {
        _vaultStyle.value = config
    }

    /** Clears in-memory Vault seekbar style on Vault lock or wipe. */
    fun clearVaultStyle() {
        _vaultStyle.value = SeekbarStyleConfig.DEFAULT_VAULT
    }
}
