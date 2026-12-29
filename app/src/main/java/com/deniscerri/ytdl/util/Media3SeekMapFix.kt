package com.deniscerri.ytdl.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingSeekMap
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackAwareSeekMap

/**
 * Resolves a valid positive duration for seekable [SeekMap] instances whose container header
 * omitted total duration — most notably FFmpeg fragmented MP4 (`+empty_moov+frag_keyframe`)
 * streams parsed by Media3 1.11+'s `FragmentedMp4Extractor.MfraSeekMap`, which reports
 * `isSeekable() == true` with `durationUs == C.TIME_UNSET`.
 *
 * Queries `seekMap.getSeekPoints(Long.MAX_VALUE)` in O(1) without extra file I/O and takes the
 * maximum against [fallbackMetaDurationMs] so the seek bar, duration label, and +10s seeking
 * always have an accurate duration.
 */
@UnstableApi
internal object Media3SeekMapFix {

    fun resolveDurationUs(seekMap: SeekMap, fallbackMetaDurationMs: Long = 0L): Long {
        if (seekMap.durationUs != C.TIME_UNSET && seekMap.durationUs > 0L) return seekMap.durationUs
        val metaUs = if (fallbackMetaDurationMs in 1L..(Long.MAX_VALUE / 1000L)) {
            fallbackMetaDurationMs * 1000L
        } else {
            0L
        }
        val probedEndUs = if (seekMap.isSeekable) {
            runCatching { seekMap.getSeekPoints(Long.MAX_VALUE) }
                .getOrNull()
                ?.let { maxOf(it.first.timeUs, it.second.timeUs) }
                ?.takeIf { it > 0L }
                ?: 0L
        } else {
            0L
        }
        return maxOf(metaUs, probedEndUs)
    }

    fun wrapWithDuration(seekMap: SeekMap, durationUs: Long): SeekMap {
        if (durationUs <= 0L || seekMap.durationUs == durationUs) return seekMap
        return if (seekMap is TrackAwareSeekMap) {
            object : TrackAwareSeekMap {
                override fun isSeekable(): Boolean = seekMap.isSeekable
                override fun isSeekable(trackId: Int): Boolean = seekMap.isSeekable(trackId)
                override fun getDurationUs(): Long = durationUs
                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = seekMap.getSeekPoints(timeUs)
                override fun getSeekPoints(timeUs: Long, trackId: Int): SeekMap.SeekPoints =
                    seekMap.getSeekPoints(timeUs, trackId)
                override fun isEstimated(): Boolean = seekMap.isEstimated
            }
        } else {
            object : ForwardingSeekMap(seekMap) {
                override fun getDurationUs(): Long = durationUs
            }
        }
    }

    fun fixSeekableDurationIfMissing(seekMap: SeekMap, fallbackMetaDurationMs: Long = 0L): SeekMap {
        if (!seekMap.isSeekable || seekMap.durationUs > 0L) return seekMap
        val resolvedUs = resolveDurationUs(seekMap, fallbackMetaDurationMs)
        return if (resolvedUs > 0L) wrapWithDuration(seekMap, resolvedUs) else seekMap
    }

    /**
     * Wraps an [ExtractorsFactory] (defaulting to [DefaultExtractorsFactory]) so any seekable
     * [SeekMap] reporting `C.TIME_UNSET` / `<= 0` duration (e.g. exported Vault fMP4s or other
     * `empty_moov` fragmented MP4 files played in the main video player) automatically exposes
     * its real duration.
     */
    fun durationCompletingExtractorsFactory(
        delegate: ExtractorsFactory = DefaultExtractorsFactory(),
    ): ExtractorsFactory = object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

        override fun createExtractors(
            uri: Uri,
            responseHeaders: Map<String, List<String>>,
        ): Array<Extractor> = wrap(delegate.createExtractors(uri, responseHeaders))

        private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
            Array(extractors.size) { i ->
                object : ForwardingExtractor(extractors[i]) {
                    override fun init(output: ExtractorOutput) {
                        super.init(object : ForwardingExtractorOutput(output) {
                            override fun seekMap(seekMap: SeekMap) {
                                super.seekMap(fixSeekableDurationIfMissing(seekMap))
                            }
                        })
                    }
                }
            }
    }
}
