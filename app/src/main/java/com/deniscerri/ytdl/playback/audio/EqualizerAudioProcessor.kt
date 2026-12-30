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
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin RBJ Biquad DSP engine (10-band ISO peaking EQ + Low-Shelf Bass + High-Shelf Treble
 * + Auto/Manual Preamp + Meier/Bauer Headphone Crossfeed + Stereo Balance + Soft-Clip Limiter
 * + Zero-Permission 128-point Radix-2 Live FFT Spectrum) implemented as a Media3 [BaseAudioProcessor].
 *
 * Security & Performance guarantees:
 * - Private Vault players read ONLY [EqualizerStore.vaultState] (RAM-only, encrypted in VaultSettings),
 *   never touching public SharedPreferences or external OS AudioEffect APIs.
 * - Live FFT runs ONLY while an Equalizer sheet is open on screen (0% CPU when closed, zero
 *   `RECORD_AUDIO` permission) and wipes its buffers on reset / Vault lock.
 * - Hold-to-Bypass ([EqualizerStore.bypassHeld]) toggles raw audio instantly for A/B listening.
 */
@UnstableApi
class EqualizerAudioProcessor(
    private val isVaultPlayer: Boolean = false,
    private val isVideoPlayback: () -> Boolean = { false },
) : BaseAudioProcessor() {

    private var appliedVersion: Long = -1L
    private var dspChain: EqualizerDspChain? = null
    private var spectrumAnalyzer: RealtimeSpectrumAnalyzer? = null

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
        spectrumAnalyzer = RealtimeSpectrumAnalyzer(
            sampleRateHz = inputAudioFormat.sampleRate,
            channelCount = inputAudioFormat.channelCount,
        )
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        dspChain?.resetFilterState()
        spectrumAnalyzer?.reset()
    }

    override fun onReset() {
        dspChain?.resetFilterState()
        dspChain = null
        spectrumAnalyzer?.reset()
        spectrumAnalyzer = null
        appliedVersion = -1L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val chain = dspChain
        val scope = when {
            isVaultPlayer -> EqualizerScope.VAULT
            isVideoPlayback() -> EqualizerScope.VIDEO
            else -> EqualizerScope.AUDIO
        }
        val state = EqualizerStore.currentState(scope)
        val active = state.enabled && !EqualizerStore.bypassHeld.value
        val observeSpectrum = EqualizerStore.isSpectrumObserved(isVaultPlayer)

        if (!active || chain == null) {
            if (chain != null && appliedVersion != 0L) {
                chain.resetFilterState()
                appliedVersion = 0L
            }
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            if (observeSpectrum) {
                feedSpectrumFromOutput(out)
            }
            return
        }

        val scopedVersion = (scope.ordinal.toLong() shl 48) xor (EqualizerStore.versionFor(scope) and 0x0000_FFFF_FFFF_FFFFL)
        if (appliedVersion != scopedVersion) {
            chain.updateParameters(state)
            appliedVersion = scopedVersion
        }

        val out = replaceOutputBuffer(remaining)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> chain.processPcm16(inputBuffer, out)
            C.ENCODING_PCM_FLOAT -> chain.processPcmFloat(inputBuffer, out)
            else -> out.put(inputBuffer)
        }
        out.flip()

        if (observeSpectrum) {
            feedSpectrumFromOutput(out)
        }
    }

    private fun feedSpectrumFromOutput(outBuf: ByteBuffer) {
        val analyzer = spectrumAnalyzer ?: return
        val dup = outBuf.duplicate().order(outBuf.order())
        val bars = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> analyzer.ingestPcm16(dup)
            C.ENCODING_PCM_FLOAT -> analyzer.ingestPcmFloat(dup)
            else -> null
        }
        if (bars != null) {
            EqualizerStore.publishSpectrum(isVaultPlayer, bars)
        }
    }
}

/**
 * Pure JVM biquad filter coefficients and math (decoupled from Android/Media3 classes so
 * frequency response, soft limiting, crossfeed, and balance can be verified in JVM unit tests).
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
            return filterDb + state.effectivePreampDb().toDouble()
        }
    }
}

/**
 * Stateful multi-channel Direct Form II Transposed biquad chain + Auto/Manual Preamp
 * + Meier/Bauer Headphone Crossfeed + Stereo Balance + Soft-Clip Limiter.
 */
internal class EqualizerDspChain(
    private val sampleRateHz: Int,
    private val channelCount: Int,
) {
    private val totalStages = EqualizerDefaults.BAND_COUNT + 2
    private val coeffs = Array(totalStages) { BiquadCoeffs.IDENTITY }
    private val z1 = Array(totalStages) { DoubleArray(channelCount) }
    private val z2 = Array(totalStages) { DoubleArray(channelCount) }

    // Meier/Bauer 700 Hz one-pole low-pass crossfeed state (stereo only)
    private val crossfeedAlpha = 1.0 - exp(-2.0 * PI * 700.0 / sampleRateHz.coerceAtLeast(8_000).toDouble())
    private var cfLowL = 0.0
    private var cfLowR = 0.0
    private val frameScratch = DoubleArray(channelCount)

    private var preampLinear = 1.0
    private var leftGain = 1.0
    private var rightGain = 1.0
    private var limiterEnabled = true
    private var crossfeedEnabled = false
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
        preampLinear = 10.0.pow(state.effectivePreampDb().toDouble() / 20.0)
        val bal = state.balance.toDouble().coerceIn(-1.0, 1.0)
        leftGain = if (bal > 0.0) (1.0 - bal).coerceIn(0.0, 1.0) else 1.0
        rightGain = if (bal < 0.0) (1.0 + bal).coerceIn(0.0, 1.0) else 1.0
        limiterEnabled = state.limiterEnabled
        crossfeedEnabled = state.crossfeedEnabled && channelCount >= 2
    }

    fun resetFilterState() {
        for (s in 0 until totalStages) {
            z1[s].fill(0.0)
            z2[s].fill(0.0)
        }
        cfLowL = 0.0
        cfLowR = 0.0
    }

    private fun runBiquadsAndPreamp(sample: Double, channel: Int): Double {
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
        return x * preampLinear
    }

    private fun finishSample(x: Double, channel: Int): Double {
        var out = x
        if (channelCount >= 2) {
            if (channel == 0) out *= leftGain
            else if (channel == 1) out *= rightGain
        }
        if (!out.isFinite()) return 0.0
        return if (limiterEnabled) softLimit(out) else out.coerceIn(-1.0, 1.0)
    }

    fun processSample(sample: Double, channel: Int): Double =
        finishSample(runBiquadsAndPreamp(sample, channel), channel)

    private fun applyCrossfeedInPlace(frame: DoubleArray) {
        if (!crossfeedEnabled || frame.size < 2) return
        val l = frame[0]
        val r = frame[1]
        cfLowL += crossfeedAlpha * (l - cfLowL)
        cfLowR += crossfeedAlpha * (r - cfLowR)
        // Subtle Meier-inspired acoustic crossfeed (~-9.5 dB cross-bleed, unity mono sum)
        val direct = 0.78
        val cross = 0.22
        frame[0] = direct * l + cross * cfLowR
        frame[1] = direct * r + cross * cfLowL
    }

    fun processStereoFrame(left: Double, right: Double): Pair<Double, Double> {
        frameScratch[0] = runBiquadsAndPreamp(left, 0)
        frameScratch[1] = runBiquadsAndPreamp(right, 1)
        applyCrossfeedInPlace(frameScratch)
        return finishSample(frameScratch[0], 0) to finishSample(frameScratch[1], 1)
    }

    fun processPcm16(input: ByteBuffer, output: ByteBuffer) {
        val frameBytes = channelCount * 2
        val frames = input.remaining() / frameBytes
        for (f in 0 until frames) {
            for (ch in 0 until channelCount) {
                val norm = input.short.toDouble() / 32768.0
                frameScratch[ch] = runBiquadsAndPreamp(norm, ch)
            }
            applyCrossfeedInPlace(frameScratch)
            for (ch in 0 until channelCount) {
                val outNorm = finishSample(frameScratch[ch], ch)
                val scaled = (outNorm * 32767.0).toInt().coerceIn(-32768, 32767)
                output.putShort(scaled.toShort())
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    fun processPcmFloat(input: ByteBuffer, output: ByteBuffer) {
        val frameBytes = channelCount * 4
        val frames = input.remaining() / frameBytes
        for (f in 0 until frames) {
            for (ch in 0 until channelCount) {
                frameScratch[ch] = runBiquadsAndPreamp(input.float.toDouble(), ch)
            }
            applyCrossfeedInPlace(frameScratch)
            for (ch in 0 until channelCount) {
                output.putFloat(finishSample(frameScratch[ch], ch).toFloat())
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    companion object {
        private const val LIMITER_KNEE = 0.88
        private const val LIMITER_HEADROOM = 1.0 - LIMITER_KNEE

        fun softLimit(x: Double): Double {
            val ax = abs(x)
            if (ax <= LIMITER_KNEE) return x
            val excess = (ax - LIMITER_KNEE) / LIMITER_HEADROOM
            val limited = LIMITER_KNEE + LIMITER_HEADROOM * tanh(excess)
            return if (x >= 0.0) limited else -limited
        }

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

/**
 * Lightweight zero-permission 512-point Radix-2 Cooley-Tukey FFT spectrum analyzer mapped onto
 * 24 log-spaced bars (31 Hz .. 16 kHz) with 3-tap spatial wave smoothing for fluid rendering
 * behind the EQ curve. Only fed while an Equalizer sheet is visible on screen.
 */
internal class RealtimeSpectrumAnalyzer(
    private val sampleRateHz: Int,
    private val channelCount: Int,
) {
    private val ring = FloatArray(FFT_SIZE)
    private var writePos = 0
    private var samplesSincePublish = 0
    private val publishStrideSamples = (sampleRateHz / 45).coerceAtLeast(FFT_SIZE / 2)

    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val rawBars = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
    private val smoothed = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
    private val window = DoubleArray(FFT_SIZE) { i ->
        0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1).toDouble()))
    }
    private val barBinRanges: Array<IntRange> = buildBarRanges(sampleRateHz)

    fun reset() {
        ring.fill(0f)
        re.fill(0.0)
        im.fill(0.0)
        smoothed.fill(0f)
        writePos = 0
        samplesSincePublish = 0
    }

    fun ingestPcm16(buffer: ByteBuffer): FloatArray? {
        val frameBytes = channelCount * 2
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return null
        val step = if (frames > FFT_SIZE * 2) frames / FFT_SIZE else 1
        var f = 0
        while (f < frames) {
            var sum = 0f
            val base = buffer.position() + f * frameBytes
            for (ch in 0 until channelCount) {
                sum += buffer.getShort(base + ch * 2).toFloat() / 32768f
            }
            ring[writePos] = sum / channelCount.toFloat()
            writePos = (writePos + 1) and (FFT_SIZE - 1)
            f += step
        }
        samplesSincePublish += frames
        if (samplesSincePublish < publishStrideSamples) return null
        samplesSincePublish = 0
        return computeBarsSnapshot()
    }

    fun ingestPcmFloat(buffer: ByteBuffer): FloatArray? {
        val frameBytes = channelCount * 4
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return null
        val step = if (frames > FFT_SIZE * 2) frames / FFT_SIZE else 1
        var f = 0
        while (f < frames) {
            var sum = 0f
            val base = buffer.position() + f * frameBytes
            for (ch in 0 until channelCount) {
                sum += buffer.getFloat(base + ch * 4)
            }
            ring[writePos] = sum / channelCount.toFloat()
            writePos = (writePos + 1) and (FFT_SIZE - 1)
            f += step
        }
        samplesSincePublish += frames
        if (samplesSincePublish < publishStrideSamples) return null
        samplesSincePublish = 0
        return computeBarsSnapshot()
    }

    fun computeFromMonoSamples(mono: FloatArray): FloatArray {
        val count = minOf(mono.size, FFT_SIZE)
        ring.fill(0f)
        for (i in 0 until count) ring[i] = mono[i]
        writePos = count and (FFT_SIZE - 1)
        return computeBarsSnapshot(applyTemporalSmoothing = false)
    }

    private fun computeBarsSnapshot(applyTemporalSmoothing: Boolean = true): FloatArray {
        for (i in 0 until FFT_SIZE) {
            val idx = (writePos + i) and (FFT_SIZE - 1)
            re[i] = ring[idx].toDouble() * window[i]
            im[i] = 0.0
        }
        fftInPlace(re, im)

        val normScale = 2.0 / FFT_SIZE.toDouble()
        for (b in rawBars.indices) {
            val range = barBinRanges[b]
            var peakMag = 0.0
            for (bin in range) {
                val mag = hypot(re[bin], im[bin]) * normScale
                if (mag > peakMag) peakMag = mag
            }
            val db = 20.0 * log10(peakMag.coerceAtLeast(1e-5))
            // Map -58 dB .. -4 dB cleanly onto 0f .. 1f
            rawBars[b] = ((db + 58.0) / 54.0).toFloat().coerceIn(0f, 1f)
        }

        // 3-tap spatial smoothing so adjacent bars form a fluid wave instead of jagged spikes
        val out = FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT)
        for (b in out.indices) {
            val level = if (applyTemporalSmoothing) {
                val left = rawBars[(b - 1).coerceAtLeast(0)]
                val center = rawBars[b]
                val right = rawBars[(b + 1).coerceAtMost(rawBars.lastIndex)]
                (0.20f * left + 0.60f * center + 0.20f * right).coerceIn(0f, 1f)
            } else {
                rawBars[b]
            }
            if (applyTemporalSmoothing) {
                val prev = smoothed[b]
                smoothed[b] = if (level > prev) prev + (level - prev) * 0.42f else prev * 0.86f
                out[b] = smoothed[b]
            } else {
                out[b] = level
            }
        }
        return out
    }

    companion object {
        const val FFT_SIZE = 512

        private fun buildBarRanges(sampleRateHz: Int): Array<IntRange> {
            val sr = sampleRateHz.coerceAtLeast(8_000).toDouble()
            val nyquistBin = (FFT_SIZE / 2) - 1
            val minLog = ln(30.0)
            val maxLog = ln(minOf(18_000.0, sr * 0.48))
            val n = EqualizerDefaults.SPECTRUM_BAR_COUNT
            return Array(n) { i ->
                val f0 = exp(minLog + (i.toDouble() / n.toDouble()) * (maxLog - minLog))
                val f1 = exp(minLog + ((i + 1).toDouble() / n.toDouble()) * (maxLog - minLog))
                val b0 = ((f0 * FFT_SIZE / sr).toInt()).coerceIn(1, nyquistBin)
                val b1 = ((f1 * FFT_SIZE / sr).toInt()).coerceIn(b0, nyquistBin)
                b0..b1
            }
        }

        private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2.0 * PI / len
                val wLenRe = cos(ang)
                val wLenIm = sin(ang)
                var i = 0
                while (i < n) {
                    var wRe = 1.0
                    var wIm = 0.0
                    val half = len shr 1
                    for (k in 0 until half) {
                        val uRe = re[i + k]
                        val uIm = im[i + k]
                        val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                        val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                        re[i + k] = uRe + vRe
                        im[i + k] = uIm + vIm
                        re[i + k + half] = uRe - vRe
                        im[i + k + half] = uIm - vIm
                        val nextRe = wRe * wLenRe - wIm * wLenIm
                        wIm = wRe * wLenIm + wIm * wLenRe
                        wRe = nextRe
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
