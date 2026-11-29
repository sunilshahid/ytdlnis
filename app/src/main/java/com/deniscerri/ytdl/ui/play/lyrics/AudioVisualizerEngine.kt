package com.deniscerri.ytdl.ui.play.lyrics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Generates 32 normalized spectrum levels (0f..1f) for all visualizer styles.
 * Supports:
 * - Ambient mode (zero permissions, procedural harmonics synced to playback + active line pulse)
 * - Accurate mode (`android.media.audiofx.Visualizer` FFT capture on ExoPlayer audioSessionId when
 *   RECORD_AUDIO is granted and device audio volume > 0; automatically falls back to Ambient otherwise).
 */
class AudioVisualizerSampler(
    private val context: Context,
    private val bandCount: Int = 32
) {
    private var nativeVisualizer: Visualizer? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var latestFftLevels = FloatArray(bandCount)
    private var smoothed = FloatArray(bandCount)
    private var hasFreshFftData = false
    private var lastFftTimestampMs = 0L

    fun isBatterySaverActive(batterySaverAware: Boolean): Boolean {
        if (!batterySaverAware) return false
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isPowerSaveMode
    }

    fun updateAccurateBinding(enabled: Boolean, accurate: Boolean, audioSessionId: Int, isPlaying: Boolean) {
        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val shouldAttach = enabled && accurate && isPlaying && hasMicPerm &&
            audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0

        if (!shouldAttach) {
            releaseVisualizer()
            return
        }
        if (nativeVisualizer != null && attachedSessionId == audioSessionId) {
            runCatching {
                if (nativeVisualizer?.enabled == false) nativeVisualizer?.enabled = true
            }
            return
        }
        releaseVisualizer()
        runCatching {
            val maxRate = Visualizer.getMaxCaptureRate()
            val captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            val vis = Visualizer(audioSessionId).apply {
                this.captureSize = captureSize
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(
                            visualizer: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) = Unit

                        override fun onFftDataCapture(
                            visualizer: Visualizer?,
                            fft: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (fft == null || fft.size < 4) return
                            computeBandsFromFft(fft)
                        }
                    },
                    maxRate / 2,
                    false,
                    true
                )
                setEnabled(true)
            }
            nativeVisualizer = vis
            attachedSessionId = audioSessionId
        }.onFailure {
            releaseVisualizer()
        }
    }

    private fun computeBandsFromFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins <= 2) return
        val out = FloatArray(bandCount)
        var nonZero = false
        for (band in 0 until bandCount) {
            // Focus on audible musical bins (logarithmic grouping across first 60% of FFT bins)
            val startFrac = (band.toFloat() / bandCount)
            val endFrac = ((band + 1).toFloat() / bandCount)
            val lo = max(1, (startFrac * startFrac * bins * 0.6f).toInt())
            val hi = max(lo + 1, min(bins - 1, (endFrac * endFrac * bins * 0.6f).toInt()))
            var sum = 0f
            for (k in lo..hi) {
                val r = fft[2 * k].toInt()
                val im = fft[2 * k + 1].toInt()
                sum += hypot(r.toFloat(), im.toFloat())
            }
            val avg = sum / (hi - lo + 1)
            val normalized = (avg / 42f).coerceIn(0f, 1f)
            if (normalized > 0.02f) nonZero = true
            out[band] = normalized
        }
        latestFftLevels = out
        hasFreshFftData = nonZero
        if (nonZero) {
            lastFftTimestampMs = android.os.SystemClock.elapsedRealtime()
        }
    }

    private fun isMediaMuted(): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    /**
     * Updates and returns [smoothed] levels using either real FFT or organic playback-driven ambient motion.
     */
    fun sampleLevels(
        timeSec: Float,
        isPlaying: Boolean,
        accurate: Boolean,
        activeLinePulse: Float,
        playbackSpeed: Float
    ): FloatArray {
        val now = android.os.SystemClock.elapsedRealtime()
        val useAccurateNow = isPlaying && accurate && nativeVisualizer != null &&
            !isMediaMuted() && hasFreshFftData && (now - lastFftTimestampMs) < 900L

        for (i in 0 until bandCount) {
            val target = when {
                !isPlaying -> 0.03f + 0.02f * sin(timeSec * 1.4f + i * 0.35f)
                useAccurateNow -> max(0.06f, latestFftLevels[i])
                else -> {
                    val x = i.toFloat() / (bandCount - 1).coerceAtLeast(1)
                    val envelope = 0.45f + 0.55f * sin(x * Math.PI.toFloat())
                    val speed = playbackSpeed.coerceIn(0.6f, 2f)
                    val w1 = 0.5f + 0.5f * sin(timeSec * 3.1f * speed + i * 0.45f)
                    val w2 = 0.5f + 0.5f * cos(timeSec * 5.2f * speed - i * 0.72f)
                    val w3 = 0.5f + 0.5f * sin(timeSec * 1.9f * speed + i * 0.18f)
                    val raw = (0.48f * w1 + 0.32f * w2 + 0.20f * w3) * envelope
                    (0.14f + raw * 0.76f + activeLinePulse * 0.22f * envelope).coerceIn(0.08f, 1f)
                }
            }
            val prev = smoothed[i]
            val factor = if (target > prev) 0.38f else 0.16f
            smoothed[i] = (prev + (target - prev) * factor).coerceIn(0.02f, 1f)
        }
        return smoothed
    }

    fun releaseVisualizer() {
        runCatching {
            nativeVisualizer?.enabled = false
            nativeVisualizer?.release()
        }
        nativeVisualizer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        hasFreshFftData = false
    }
}
