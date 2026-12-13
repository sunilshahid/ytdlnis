package com.deniscerri.ytdl.ui.play.lyrics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Generates 32 normalized spectrum levels (0f..1f) for all visualizer styles.
 * Supports:
 * - Ambient mode (zero permissions, procedural harmonics synced to playback + active line pulse)
 * - Accurate mode (`android.media.audiofx.Visualizer` FFT capture on ExoPlayer audioSessionId when
 *   RECORD_AUDIO is granted and device audio volume > 0; automatically falls back to Ambient otherwise).
 *
 * All native [Visualizer] attach/release IPC runs serialized on a single background executor so
 * audio-HAL calls never block or race on the main thread when switching overlays/settings.
 */
class AudioVisualizerSampler(
    context: Context,
    private val bandCount: Int = 32
) {
    private val appContext = context.applicationContext
    private val visualizerLock = Any()

    @Volatile
    private var nativeVisualizer: Visualizer? = null

    @Volatile
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    @Volatile
    private var latestFftLevels = FloatArray(bandCount)

    private var smoothed = FloatArray(bandCount)

    @Volatile
    private var hasFreshFftData = false

    @Volatile
    private var lastFftTimestampMs = 0L

    private var rollingPeak = 28f

    fun isBatterySaverActive(batterySaverAware: Boolean): Boolean {
        if (!batterySaverAware) return false
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isPowerSaveMode
    }

    fun updateAccurateBinding(enabled: Boolean, accurate: Boolean, audioSessionId: Int, isPlaying: Boolean) {
        val hasMicPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val shouldAttach = enabled && accurate && isPlaying && hasMicPerm &&
            audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0

        visualizerExecutor.execute {
            synchronized(visualizerLock) {
                if (!shouldAttach) {
                    releaseVisualizerLocked()
                    return@execute
                }
                val existing = nativeVisualizer
                if (existing != null && attachedSessionId == audioSessionId) {
                    runCatching {
                        if (!existing.enabled) existing.enabled = true
                    }.onFailure {
                        releaseVisualizerLocked()
                    }
                    return@execute
                }
                releaseVisualizerLocked()
                var created: Visualizer? = null
                runCatching {
                    val maxRate = Visualizer.getMaxCaptureRate().coerceAtLeast(1000)
                    val range = Visualizer.getCaptureSizeRange()
                    val captureSize = range.getOrElse(1) { 512 }.coerceIn(range.getOrElse(0) { 128 }, 1024)
                    val vis = Visualizer(audioSessionId).also { created = it }
                    vis.captureSize = captureSize
                    vis.setDataCaptureListener(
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
                    vis.enabled = true
                    nativeVisualizer = vis
                    attachedSessionId = audioSessionId
                }.onFailure {
                    created?.let { v ->
                        runCatching { v.enabled = false }
                        runCatching { v.release() }
                    }
                    releaseVisualizerLocked()
                }
            }
        }
    }

    private fun computeBandsFromFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins <= 4) return
        val maxMusicalBin = min(bins - 1, max(48, (bins * 0.36f).toInt()))
        val raw = FloatArray(bandCount)
        var nonZero = false
        var frameMax = 1f

        for (band in 0 until bandCount) {
            val f0 = band.toFloat() / bandCount
            val f1 = (band + 1f) / bandCount
            val lo = max(1, maxMusicalBin.toDouble().pow(f0.toDouble()).toInt())
            val hi = max(lo, min(maxMusicalBin, maxMusicalBin.toDouble().pow(f1.toDouble()).toInt()))
            var sum = 0f
            for (k in lo..hi) {
                val r = fft[2 * k].toInt()
                val im = fft[2 * k + 1].toInt()
                sum += hypot(r.toFloat(), im.toFloat())
            }
            val avg = sum / (hi - lo + 1)
            val tiltBoost = 0.85f + f0 * 4.4f
            val weighted = avg * tiltBoost
            if (weighted > frameMax) frameMax = weighted
            if (avg > 0.7f) nonZero = true
            raw[band] = weighted
        }

        rollingPeak = max(16f, max(frameMax, rollingPeak * 0.985f))
        val denom = ln(1f + rollingPeak * 0.35f).coerceAtLeast(1f)
        val out = FloatArray(bandCount)
        val meanEnergy = raw.average().toFloat()

        for (i in 0 until bandCount) {
            val left = raw[max(0, i - 1)]
            val right = raw[min(bandCount - 1, i + 1)]
            val spatial = left * 0.22f + raw[i] * 0.56f + right * 0.22f
            val combined = spatial + meanEnergy * 0.14f
            val normalized = (ln(1f + combined * 0.35f) / denom).coerceIn(0f, 1f)
            out[i] = normalized
        }

        latestFftLevels = out
        hasFreshFftData = nonZero
        if (nonZero) {
            lastFftTimestampMs = android.os.SystemClock.elapsedRealtime()
        }
    }

    private val audioManager: AudioManager? by lazy {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private var cachedMediaMuted = false
    private var lastMuteCheckMs = 0L

    private fun isMediaMuted(nowMs: Long): Boolean {
        if (nowMs - lastMuteCheckMs >= 500L) {
            lastMuteCheckMs = nowMs
            cachedMediaMuted = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 1) == 0
        }
        return cachedMediaMuted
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
        val fftSnapshot = latestFftLevels
        val useAccurateNow = isPlaying && accurate && nativeVisualizer != null &&
            !isMediaMuted(now) && hasFreshFftData && (now - lastFftTimestampMs) < 900L

        for (i in 0 until bandCount) {
            val target = when {
                !isPlaying -> 0.03f + 0.02f * sin(timeSec * 1.4f + i * 0.35f)
                useAccurateNow -> max(0.06f, fftSnapshot[i])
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
        hasFreshFftData = false
        visualizerExecutor.execute {
            synchronized(visualizerLock) {
                releaseVisualizerLocked()
            }
        }
    }

    private fun releaseVisualizerLocked() {
        val vis = nativeVisualizer
        nativeVisualizer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
        hasFreshFftData = false
        if (vis != null) {
            runCatching { vis.enabled = false }
            runCatching { vis.release() }
        }
    }

    companion object {
        private val visualizerExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "AudioVisualizerIPC").apply { isDaemon = true }
        }
    }
}
