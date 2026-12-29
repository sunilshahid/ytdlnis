package com.deniscerri.ytdl.vault.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.SeekMap
import com.deniscerri.ytdl.util.Media3SeekMapFix
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import java.io.File

@UnstableApi
internal class VaultExtractorsFactory(
    private val context: Context,
    private val itemsDir: File,
) : ExtractorsFactory {
    private val delegate = DefaultExtractorsFactory()
    private val generation = VaultSessionManager.generation()

    override fun createExtractors(): Array<Extractor> = delegate.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val extractors = delegate.createExtractors(uri, responseHeaders)
        val uuid = uri.host ?: return extractors
        if (uri.scheme != "vault") return extractors
        return Array(extractors.size) { i ->
            object : ForwardingExtractor(extractors[i]) {
                override fun init(output: ExtractorOutput) {
                    super.init(object : ForwardingExtractorOutput(output) {
                        private var replacement: SeekMap? = null
                        override fun seekMap(seekMap: SeekMap) {
                            if (seekMap.isSeekable && seekMap.durationUs > 0L) {
                                super.seekMap(seekMap)
                                return
                            }
                            // Media3 1.11+'s FragmentedMp4Extractor emits MfraSeekMap with
                            // isSeekable=true and durationUs=C.TIME_UNSET for FFmpeg +empty_moov
                            // fMP4 streams. Preserve its O(1) seek table while filling durationUs.
                            if (seekMap.isSeekable) {
                                val metaDurMs = if (VaultSessionManager.isGenerationActive(generation)) {
                                    runCatching { VaultRepository.loadItemMetaSync(context, uuid)?.durationMs ?: 0L }
                                        .getOrDefault(0L)
                                } else {
                                    0L
                                }
                                val resolvedUs = Media3SeekMapFix.resolveDurationUs(seekMap, metaDurMs)
                                if (resolvedUs > 0L) {
                                    super.seekMap(Media3SeekMapFix.wrapWithDuration(seekMap, resolvedUs))
                                    return
                                }
                            }
                            // Called on Media3's loader thread, never the UI thread.
                            if (replacement == null) replacement = buildIndex(uuid, seekMap.durationUs)
                            super.seekMap(replacement ?: seekMap)
                        }
                    })
                }
            }
        }
    }

    private fun buildIndex(uuid: String, reportedUs: Long): SeekMap? {
        if (!VaultSessionManager.isGenerationActive(generation)) return null
        val source = VaultMediaDataSource.openOrNull(itemsDir, uuid) {
            if (VaultSessionManager.isGenerationActive(generation)) VaultSessionManager.getKeyCopyOrNull() else null
        } ?: return null
        val index = source.use { reader ->
            VaultStreamIndex(reader.size) { offset, buffer, size ->
                reader.readAt(offset, buffer, 0, size)
            }.scan()
        } ?: return null
        if (!VaultSessionManager.isGenerationActive(generation)) return null
        val meta = VaultRepository.loadItemMetaSync(context, uuid)
        // VA-H12: Scan BEFORE resolving durationUs so piped videos with missing header/meta
        // duration still recover a seekable SeekMap from `index.timesUs.last()`.
        val durationUs = when {
            reportedUs > 0L -> reportedUs
            meta != null && meta.durationMs in 1..Long.MAX_VALUE / 1000 -> meta.durationMs * 1000L
            index.timesUs.isNotEmpty() && index.timesUs.last() > 0L -> index.timesUs.last()
            else -> return null
        }
        return IndexSeekMap(index.positions, index.timesUs, durationUs)
    }
}
