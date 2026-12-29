package com.deniscerri.ytdl.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin RBJ Biquad DSP engine (10-band ISO peaking EQ + Low-Shelf Bass + High-Shelf Treble
 * + Preamp + Stereo Balance + Soft-Clip Limiter) implemented as a Media3 [BaseAudioProcessor].
 *
 * Key properties:
 * - Zero OEM `android.media.audiofx.Equalizer` dependencies — consistent on every Android device
 *   including hi-fi direct DAC paths (e.g. LG V30 Quad DAC).
 * - Zero OS broadcasts or external AudioEffect bindings — 100% private in-process RAM DSP safe
 *   for Private Vault video playback.
 * - Always registered in the active audio pipeline; when bypassed, copies PCM straight through
 *   with negligible overhead so live toggling takes effect immediately without restarting playback.
 * - Double-precision Direct Form II Transposed biquads avoid 31 Hz quantization noise.
 */
@UnstableApi
class EqualizerAudioProcessor(
    private val isVaultPlayer: Boolean = false,
    private val isVideoPlayback: () -> Boolean = { false },
) : BaseAudioProcessor() {

    private var appliedVersion: Long = -1L
    private var dspChain: EqualizerDspChain? = null

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount !in 1..8 || inputAudioFormat.sampleRate <= 0) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        appliedVersion = -1L
        dspChain = EqualizerDspChain(
            sampleRateHz = inputAudioFormat.sampleRate,
            channelCount = inputAudioFormat.channelCount,
        )
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        dspChain?.resetFilterState()
    }

    override fun onReset() {
        dspChain = null
        appliedVersion = -1L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val chain = dspChain
        val state = EqualizerStore.state.value
        val active = shouldProcess(state)

        if (!active || chain == null) {
            // Fast passthrough: keep filter states clean if user toggles EQ back on later
            if (chain != null && appliedVersion != 0L) {
                chain.resetFilterState()
                appliedVersion = 0L
            }
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val currentVer = EqualizerStore.version
        if (appliedVersion != currentVer) {
            chain.updateParameters(state)
            appliedVersion = currentVer
        }

        val out = replaceOutputBuffer(remaining)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> chain.processPcm16(inputBuffer, out)
            C.ENCODING_PCM_FLOAT -> chain.processPcmFloat(inputBuffer, out)
            else -> out.put(inputBuffer)
        }
        out.flip()
    }

    private fun shouldProcess(state: EqualizerState): Boolean {
        if (isVaultPlayer) {
            return EqualizerStore.vaultEqEnabled.value && state.enabled
        }
        if (!state.enabled) return false
        if (isVideoPlayback() && !state.applyToVideo) return false
        return true
    }
}

/**
 * Pure JVM biquad filter coefficients and math (decoupled from Android/Media3 classes so
 * frequency response, soft limiting, and balance can be verified directly in JVM unit tests).
 */
internal data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
    val active: Boolean,
) {
    fun magnitudeSquaredAt(freqHz: Double, sampleRateHz: Double): Double {
        if (!active) return 1.0
        val w = 2.0 * PI * freqHz / sampleRateHz
        val cosW = cos(w)
        val sinW = sin(w)
        val cos2W = cos(2.0 * w)
        val sin2W = sin(2.0 * w)

        val numRe = b0 + b1 * cosW + b2 * cos2W
        val numIm = -(b1 * sinW + b2 * sin2W)
        val denRe = 1.0 + a1 * cosW + a2 * cos2W
        val denIm = -(a1 * sinW + a2 * sin2W)
        val denMagSq = denRe * denRe + denIm * denIm
        if (denMagSq <= 1e-18) return 1.0
        return (numRe * numRe + numIm * numIm) / denMagSq
    }

    companion object {
        val IDENTITY = BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0, active = false)

        /** Standard RBJ Audio EQ Cookbook peaking filter (Q = 1.414 ≈ 1 octave spacing). */
        fun peaking(freqHz: Double, sampleRateHz: Double, gainDb: Double, q: Double = 1.41421356): BiquadCoeffs {
            if (abs(gainDb) < 0.05 || sampleRateHz <= 0.0) return IDENTITY
            val safeFreq = freqHz.coerceIn(10.0, sampleRateHz * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * safeFreq / sampleRateHz
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)

            val b0 = 1.0 + alpha * a
            val b1 = -2.0 * cosW0
            val b2 = 1.0 - alpha * a
            val a0 = 1.0 + alpha / a
            val a1 = -2.0 * cosW0
            val a2 = 1.0 - alpha / a

            return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0, active = true)
        }

        /** RBJ low-shelf filter for smooth Bass Boost control (default 80 Hz). */
        fun lowShelf(freqHz: Double, sampleRateHz: Double, gainDb: Double, slope: Double = 0.85): BiquadCoeffs {
            if (abs(gainDb) < 0.05 || sampleRateHz <= 0.0) return IDENTITY
            val safeFreq = freqHz.coerceIn(20.0, sampleRateHz * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * safeFreq / sampleRateHz
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = (sinW0 / 2.0) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

            val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
            val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
            val a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha

            return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0, active = true)
        }

        /** RBJ high-shelf filter for smooth Treble Boost control (default 10 kHz). */
        fun highShelf(freqHz: Double, sampleRateHz: Double, gainDb: Double, slope: Double = 0.85): BiquadCoeffs {
            if (abs(gainDb) < 0.05 || sampleRateHz <= 0.0) return IDENTITY
            val safeFreq = freqHz.coerceIn(200.0, sampleRateHz * 0.45)
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * safeFreq / sampleRateHz
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = (sinW0 / 2.0) * sqrt((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

            val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
            val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
            val a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha

            return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0, active = true)
        }

        /** Computes the combined transfer-function magnitude in dB at [freqHz] for UI plotting & tests. */
        fun totalResponseDb(state: EqualizerState, freqHz: Double, sampleRateHz: Double = 48_000.0): Double {
            var magSq = 1.0
            for (i in 0 until EqualizerDefaults.BAND_COUNT) {
                val gain = state.bandGainsDb.getOrNull(i)?.toDouble() ?: 0.0
                if (abs(gain) >= 0.05) {
                    val c = peaking(EqualizerDefaults.BAND_FREQUENCIES_HZ[i].toDouble(), sampleRateHz, gain)
                    magSq *= c.magnitudeSquaredAt(freqHz, sampleRateHz)
                }
            }
            if (state.bassBoostDb >= 0.05f) {
                magSq *= lowShelf(80.0, sampleRateHz, state.bassBoostDb.toDouble()).magnitudeSquaredAt(freqHz, sampleRateHz)
            }
            if (state.trebleBoostDb >= 0.05f) {
                magSq *= highShelf(10_000.0, sampleRateHz, state.trebleBoostDb.toDouble()).magnitudeSquaredAt(freqHz, sampleRateHz)
            }
            val filterDb = if (magSq > 1e-18) 10.0 * log10(magSq) else -120.0
            return filterDb + state.preampDb.toDouble()
        }
    }
}

/**
 * Stateful multi-channel Direct Form II Transposed biquad chain + preamp + balance + soft limiter.
 * Pure JVM (no Android classes) so unit tests can drive PCM buffers directly.
 */
internal class EqualizerDspChain(
    private val sampleRateHz: Int,
    private val channelCount: Int,
) {
    // 10 ISO bands + 1 low shelf (bass) + 1 high shelf (treble) = 12 stages
    private val totalStages = EqualizerDefaults.BAND_COUNT + 2
    private val coeffs = Array(totalStages) { BiquadCoeffs.IDENTITY }
    private val z1 = Array(totalStages) { DoubleArray(channelCount) }
    private val z2 = Array(totalStages) { DoubleArray(channelCount) }

    private var preampLinear = 1.0
    private var leftGain = 1.0
    private var rightGain = 1.0
    private var limiterEnabled = true
    private var anyFilterActive = false

    fun updateParameters(state: EqualizerState) {
        val sr = sampleRateHz.toDouble()
        var active = false
        for (i in 0 until EqualizerDefaults.BAND_COUNT) {
            val g = state.bandGainsDb.getOrNull(i)?.toDouble() ?: 0.0
            val c = BiquadCoeffs.peaking(EqualizerDefaults.BAND_FREQUENCIES_HZ[i].toDouble(), sr, g)
            coeffs[i] = c
            if (c.active) active = true
        }
        val bass = BiquadCoeffs.lowShelf(80.0, sr, state.bassBoostDb.toDouble())
        coeffs[EqualizerDefaults.BAND_COUNT] = bass
        if (bass.active) active = true

        val treble = BiquadCoeffs.highShelf(10_000.0, sr, state.trebleBoostDb.toDouble())
        coeffs[EqualizerDefaults.BAND_COUNT + 1] = treble
        if (treble.active) active = true

        anyFilterActive = active
        preampLinear = 10.0.pow(state.preampDb.toDouble() / 20.0)
        val bal = state.balance.toDouble().coerceIn(-1.0, 1.0)
        leftGain = if (bal > 0.0) (1.0 - bal).coerceIn(0.0, 1.0) else 1.0
        rightGain = if (bal < 0.0) (1.0 + bal).coerceIn(0.0, 1.0) else 1.0
        limiterEnabled = state.limiterEnabled
    }

    fun resetFilterState() {
        for (s in 0 until totalStages) {
            z1[s].fill(0.0)
            z2[s].fill(0.0)
        }
    }

    fun processSample(sample: Double, channel: Int): Double {
        var x = if (sample.isFinite()) sample else 0.0
        if (anyFilterActive) {
            for (s in 0 until totalStages) {
                val c = coeffs[s]
                if (!c.active) continue
                val z1Arr = z1[s]
                val z2Arr = z2[s]
                val y = c.b0 * x + z1Arr[channel]
                z1Arr[channel] = c.b1 * x - c.a1 * y + z2Arr[channel]
                z2Arr[channel] = c.b2 * x - c.a2 * y
                x = y
            }
        }
        x *= preampLinear
        if (channelCount >= 2) {
            if (channel == 0) x *= leftGain
            else if (channel == 1) x *= rightGain
        }
        if (!x.isFinite()) return 0.0
        return if (limiterEnabled) softLimit(x) else x.coerceIn(-1.0, 1.0)
    }

    fun processPcm16(input: ByteBuffer, output: ByteBuffer) {
        val frameBytes = channelCount * 2
        val frames = input.remaining() / frameBytes
        for (f in 0 until frames) {
            for (ch in 0 until channelCount) {
                val sampleShort = input.short
                val norm = sampleShort.toDouble() / 32768.0
                val outNorm = processSample(norm, ch)
                val scaled = (outNorm * 32767.0).toInt().coerceIn(-32768, 32767)
                output.putShort(scaled.toShort())
            }
        }
        // Copy any trailing partial-frame bytes untouched if present
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    fun processPcmFloat(input: ByteBuffer, output: ByteBuffer) {
        val frameBytes = channelCount * 4
        val frames = input.remaining() / frameBytes
        for (f in 0 until frames) {
            for (ch in 0 until channelCount) {
                val norm = input.float.toDouble()
                val outNorm = processSample(norm, ch)
                output.putFloat(outNorm.toFloat())
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    companion object {
        private const val LIMITER_KNEE = 0.88
        private const val LIMITER_HEADROOM = 1.0 - LIMITER_KNEE

        /**
         * Transparent below [LIMITER_KNEE] (linear passthrough), smoothly compressing peaks
         * above 0.88 via `tanh` asymptotically toward 1.0 so boosted bass never harsh-clips.
         */
        fun softLimit(x: Double): Double {
            val ax = abs(x)
            if (ax <= LIMITER_KNEE) return x
            val excess = (ax - LIMITER_KNEE) / LIMITER_HEADROOM
            val limited = LIMITER_KNEE + LIMITER_HEADROOM * tanh(excess)
            return if (x >= 0.0) limited else -limited
        }

        /** Utility for tests: RMS amplitude of a single-channel sine wave processed through this chain. */
        fun measureToneRms(
            state: EqualizerState,
            freqHz: Double,
            sampleRateHz: Int = 48_000,
            amplitude: Double = 0.25,
            totalSamples: Int = 4096,
            settleSamples: Int = 1024,
        ): Double {
            val chain = EqualizerDspChain(sampleRateHz, 1)
            chain.updateParameters(state)
            var sumSq = 0.0
            var count = 0
            val omega = 2.0 * PI * freqHz / sampleRateHz.toDouble()
            for (n in 0 until totalSamples) {
                val s = amplitude * sin(omega * n)
                val out = chain.processSample(s, 0)
                if (n >= settleSamples) {
                    sumSq += out * out
                    count++
                }
            }
            return if (count > 0) hypot(sqrt(sumSq / count), 0.0) else 0.0
        }
    }
}
