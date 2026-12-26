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
                            if (seekMap.isSeekable) {
                                super.seekMap(seekMap)
                                return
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
