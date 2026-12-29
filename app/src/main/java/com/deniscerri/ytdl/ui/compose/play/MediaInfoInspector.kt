package com.deniscerri.ytdl.ui.compose.play

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.lyrics.LyricsFormat
import com.deniscerri.ytdl.lyrics.LyricsProviderRegistry
import com.deniscerri.ytdl.lyrics.LyricsTagReader
import com.deniscerri.ytdl.lyrics.parse.LyricsParserRegistry
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.search.MediaSearchIndexer
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.Media3SeekMapFix
import com.deniscerri.ytdl.vault.VaultItemMeta
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.playback.VaultDataSource
import com.deniscerri.ytdl.vault.playback.VaultMediaDataSource
import com.deniscerri.ytdl.vault.playback.VaultStreamIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class VideoStreamInfo(
    val containerLabel: String? = null,
    val codecLabel: String? = null,
    val resolutionLabel: String? = null,
    val aspectRatioLabel: String? = null,
    val frameRateLabel: String? = null,
    val bitrateLabel: String? = null,
    val colorInfoLabel: String? = null,
    val rotationLabel: String? = null,
    val durationMs: Long = 0L,
)

data class AudioStreamInfo(
    val trackTitle: String = "Audio Stream",
    val codecLabel: String? = null,
    val bitrateLabel: String? = null,
    val sampleRateLabel: String? = null,
    val channelsLabel: String? = null,
    val bitDepthLabel: String? = null,
    val languageLabel: String? = null,
)

data class MediaInfoDetails(
    val title: String,
    val subtitle: String? = null,
    val artworkUri: String? = null,
    val fallbackArtworkUri: String? = null,
    val isVideo: Boolean = false,
    val isVault: Boolean = false,
    val highlightBadges: List<String> = emptyList(),
    val containerLabel: String? = null,
    val durationMs: Long = 0L,
    val videoStream: VideoStreamInfo? = null,
    val audioStreams: List<AudioStreamInfo> = emptyList(),
    val subtitleTracks: List<String> = emptyList(),
    val metadataRows: List<Pair<String, String>> = emptyList(),
    val storageRows: List<Pair<String, String>> = emptyList(),
    val fullPath: String? = null,
    val vaultHeaderLabel: String? = null,
)

internal object MediaInfoInspector {

    private data class ExoTrackSnapshot(
        val durationMs: Long = 0L,
        val videoContainerMime: String? = null,
        val videoSampleMime: String? = null,
        val videoCodecs: String? = null,
        val width: Int = 0,
        val height: Int = 0,
        val frameRate: Float = -1f,
        val videoBitrateBps: Int = -1,
        val rotationDegrees: Int = 0,
        val colorInfo: String? = null,
        val audioTracks: List<ExoAudioEntry> = emptyList(),
        val subtitleLabels: List<String> = emptyList(),
    )

    private data class ExoAudioEntry(
        val containerMime: String? = null,
        val sampleMime: String? = null,
        val codecs: String? = null,
        val bitrateBps: Int = -1,
        val sampleRateHz: Int = -1,
        val channelCount: Int = -1,
        val pcmEncoding: Int = C.ENCODING_INVALID,
        val language: String? = null,
        val label: String? = null,
    )

    private data class ExtractedTracks(
        val containerMime: String? = null,
        val videoMime: String? = null,
        val videoCodecs: String? = null,
        val width: Int = 0,
        val height: Int = 0,
        val rotation: Int = 0,
        val frameRate: Double? = null,
        val videoBitrateBps: Int = -1,
        val videoProfile: Int = -1,
        val colorInfo: String? = null,
        val maxDurationMs: Long = 0L,
        val audioTracks: List<ExtractedAudioTrack> = emptyList(),
        val subtitleTracks: List<String> = emptyList(),
    )

    private data class ExtractedAudioTrack(
        val mime: String? = null,
        val codecs: String? = null,
        val bitrateBps: Int = -1,
        val sampleRateHz: Int = -1,
        val channelCount: Int = -1,
        val pcmEncoding: Int = C.ENCODING_INVALID,
        val aacProfile: Int = -1,
        val language: String? = null,
        val label: String? = null,
    )

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun captureExoSnapshot(player: Player?): ExoTrackSnapshot? {
        if (player == null) return null
        val durationMs = runCatching { player.duration }.getOrDefault(0L).coerceAtLeast(0L)
        val groups = runCatching { player.currentTracks.groups }.getOrNull().orEmpty()
        var videoContainer: String? = null
        var videoSample: String? = null
        var videoCodecs: String? = null
        var width = 0
        var height = 0
        var fps = -1f
        var videoBr = -1
        var rotation = 0
        var colorInfo: String? = null
        val audioEntries = mutableListOf<ExoAudioEntry>()
        val subtitles = mutableListOf<String>()

        for (group in groups) {
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (i in 0 until group.length) {
                        if (!group.isTrackSelected(i) && videoSample != null) continue
                        val fmt = group.getTrackFormat(i)
                        videoContainer = fmt.containerMimeType ?: videoContainer
                        videoSample = fmt.sampleMimeType ?: videoSample
                        videoCodecs = fmt.codecs ?: videoCodecs
                        if (fmt.width > 0) width = fmt.width
                        if (fmt.height > 0) height = fmt.height
                        if (fmt.frameRate > 0f) fps = fmt.frameRate
                        val br = firstPositive(fmt.bitrate, fmt.averageBitrate, fmt.peakBitrate)
                        if (br > 0) videoBr = br
                        if (fmt.rotationDegrees != 0) rotation = fmt.rotationDegrees
                        colorInfo = formatMedia3ColorInfo(fmt.colorInfo) ?: colorInfo
                        if (group.isTrackSelected(i)) break
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        audioEntries.add(
                            ExoAudioEntry(
                                containerMime = fmt.containerMimeType,
                                sampleMime = fmt.sampleMimeType,
                                codecs = fmt.codecs,
                                bitrateBps = firstPositive(fmt.bitrate, fmt.averageBitrate, fmt.peakBitrate),
                                sampleRateHz = fmt.sampleRate,
                                channelCount = fmt.channelCount,
                                pcmEncoding = fmt.pcmEncoding,
                                language = fmt.language,
                                label = fmt.label,
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val lang = formatLanguageCode(fmt.language) ?: fmt.label?.takeIf { it.isNotBlank() }
                        val subMime = formatSubtitleCodecLabel(fmt.sampleMimeType)
                        val desc = listOfNotNull(lang, subMime).joinToString(" · ").ifBlank { "Track ${subtitles.size + 1}" }
                        if (desc !in subtitles) subtitles.add(desc)
                    }
                }
            }
        }
        return ExoTrackSnapshot(
            durationMs = durationMs,
            videoContainerMime = videoContainer,
            videoSampleMime = videoSample,
            videoCodecs = videoCodecs,
            width = width,
            height = height,
            frameRate = fps,
            videoBitrateBps = videoBr,
            rotationDegrees = rotation,
            colorInfo = colorInfo,
            audioTracks = audioEntries,
            subtitleLabels = subtitles,
        )
    }

    /**
     * Inspects a public (non-Vault) [PlaybackItem] from Play Library or VideoPlayerActivity.
     * Note: [player] is sampled on the calling (main) thread before switching to [Dispatchers.IO].
     */
    suspend fun inspectPlaybackItem(
        context: Context,
        item: PlaybackItem,
        player: Player? = null,
    ): MediaInfoDetails {
        val exo = captureExoSnapshot(player)
        return withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val isVideo = item.type == PlaybackType.VIDEO || exo?.videoSampleMime != null

            if (item.isVault) {
                return@withContext buildLiveVaultFallbackDetails(item, exo, isVideo)
            }

            val resolvedPath = MediaSearchIndexer.resolveFilePath(appCtx, item.localUri, item.extras)
            val localFile = resolvedPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.isFile }
            val contentUri = item.localUri?.takeIf { it.startsWith("content://") }?.let { runCatching { Uri.parse(it) }.getOrNull() }

            inspectPublicSource(
                appCtx = appCtx,
                title = item.title,
                subtitle = item.artist?.takeIf { it.isNotBlank() },
                artworkUri = item.artworkUri ?: item.localUri,
                fallbackArtworkUri = item.localUri,
                isVideo = isVideo,
                localFile = localFile,
                contentUri = contentUri,
                rawUriString = item.localUri,
                fallbackFileName = localFile?.name,
                fallbackFolderName = item.folderName,
                fallbackDurationMs = item.durationMs ?: 0L,
                fallbackAlbum = item.album,
                sourceLabel = when (item.source) {
                    PlaybackSource.DOWNLOAD -> "YTDLnis Download"
                    PlaybackSource.LOCAL -> "Device Storage"
                    PlaybackSource.YOUTUBE -> "Online Stream"
                },
                mediaIdForLyrics = if (!isVideo) item.mediaId else null,
                exo = exo,
            )
        }
    }

    /**
     * Inspects a public [DeviceMedia] item from Play → Device Files.
     */
    suspend fun inspectDeviceMedia(
        context: Context,
        item: DeviceMedia,
    ): MediaInfoDetails = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val isVideo = item.type == PlaybackType.VIDEO
        val localFile = item.filePath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.isFile }
        inspectPublicSource(
            appCtx = appCtx,
            title = item.title,
            subtitle = item.artist?.takeIf { it.isNotBlank() },
            artworkUri = item.filePath ?: item.contentUri.toString(),
            fallbackArtworkUri = item.albumArtUri?.toString(),
            isVideo = isVideo,
            localFile = localFile,
            contentUri = item.contentUri,
            rawUriString = item.filePath ?: item.contentUri.toString(),
            fallbackFileName = item.displayName.takeIf { it.isNotBlank() },
            fallbackFolderName = item.folderName.takeIf { it.isNotBlank() },
            fallbackDurationMs = item.durationMs,
            fallbackAlbum = item.album,
            sourceLabel = "Device Storage",
            mediaIdForLyrics = null,
            exo = null,
            fallbackFileSizeBytes = item.sizeBytes,
            fallbackModifiedMs = item.dateAddedMs,
            fallbackMimeType = item.mimeType,
        )
    }

    /**
     * Strictly in-process, RAM-only forensic-safe inspector for an encrypted Private Vault item.
     * Uses Media3's pure-JVM extractors over [VaultDataSource] — zero temporary files are written
     * to disk, Android's OS `media.extractor` service is never invoked, all probe buffers are
     * zeroed in `finally`, and no internal UUIDs or `no_backup` filesystem paths are ever exposed.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun inspectVaultItem(
        context: Context,
        meta: VaultItemMeta,
        itemsDir: File,
        player: Player? = null,
    ): MediaInfoDetails {
        val sessionGen = VaultSessionManager.generation()
        val exo = captureExoSnapshot(player)
        return withContext(Dispatchers.IO) {
            if (!VaultSessionManager.isGenerationActive(sessionGen)) {
                return@withContext MediaInfoDetails(
                    title = "Private Video",
                    isVideo = true,
                    isVault = true,
                )
            }
            var magicContainer: String? = null
            var isFragmentedMp4 = false
            var extracted = ExtractedTracks()
            var streamIndexDurationMs = 0L

            // 1. Primary probe: Media3 pure-JVM demuxer over VaultDataSource (100% in-process RAM;
            //    natively parses AV1, Opus-in-MP4, WebM, MKV, fMP4, HEVC, VP9, subtitles on API 26+).
            if (VaultSessionManager.isGenerationActive(sessionGen)) {
                val vaultUri = Uri.parse("vault://${meta.id}")
                extracted = probeWithMedia3Extractors(
                    uri = vaultUri,
                    dataSourceFactory = {
                        VaultDataSource(itemsDir) {
                            if (VaultSessionManager.isGenerationActive(sessionGen)) {
                                VaultSessionManager.getKeyCopyOrNull()
                            } else null
                        }
                    },
                    isActive = { VaultSessionManager.isGenerationActive(sessionGen) },
                    wipeScratch = true,
                )
            }

            // 2. Container header magic (64 bytes for EBML "webm" DocType) + fMP4 detection + fallback duration
            if (VaultSessionManager.isGenerationActive(sessionGen)) {
                VaultMediaDataSource.openOrNull(itemsDir, meta.id) {
                    if (VaultSessionManager.isGenerationActive(sessionGen)) {
                        VaultSessionManager.getKeyCopyOrNull()
                    } else null
                }?.use { ds ->
                    val magic = ByteArray(64)
                    try {
                        val readCount = runCatching { ds.readAt(0L, magic, 0, magic.size) }.getOrDefault(0)
                        if (readCount >= 8) {
                            magicContainer = detectContainerFromMagic(magic, readCount)
                        }
                    } finally {
                        magic.fill(0)
                    }
                    if (!VaultSessionManager.isGenerationActive(sessionGen)) return@use
                    if (magicContainer == "MP4") {
                        isFragmentedMp4 = detectFragmentedMp4InSource(ds)
                    }
                    val needsDurationScan =
                        (exo?.durationMs ?: 0L) <= 0L &&
                            meta.durationMs <= 0L &&
                            extracted.maxDurationMs <= 0L
                    if (needsDurationScan && VaultSessionManager.isGenerationActive(sessionGen)) {
                        val table = runCatching {
                            VaultStreamIndex(ds.size) { offset, buf, len ->
                                ds.readAt(offset, buf, 0, len)
                            }.scan()
                        }.getOrNull()
                        val lastUs = table?.timesUs?.lastOrNull() ?: 0L
                        if (lastUs > 0L) streamIndexDurationMs = lastUs / 1000L
                    }
                }
            }
            if (!VaultSessionManager.isGenerationActive(sessionGen)) {
                return@withContext MediaInfoDetails(
                    title = "Private Video",
                    isVideo = true,
                    isVault = true,
                )
            }

            val ext = meta.originalFileName.substringAfterLast('.', "").takeIf { it.length in 2..5 }
            val containerLabel = when {
                isFragmentedMp4 -> "MP4 (Fragmented)"
                magicContainer != null -> magicContainer
                else -> formatVideoContainerLabel(
                    ext,
                    extracted.containerMime ?: exo?.videoContainerMime ?: meta.mimeType,
                    isVideo = true,
                )
            }
            val durationMs = listOf(
                exo?.durationMs ?: 0L,
                meta.durationMs,
                extracted.maxDurationMs,
                streamIndexDurationMs,
            ).firstOrNull { it > 0L } ?: 0L

            val width = firstPositive(exo?.width ?: 0, extracted.width, meta.width)
            val height = firstPositive(exo?.height ?: 0, extracted.height, meta.height)
            val rotation = exo?.rotationDegrees?.takeIf { it != 0 } ?: extracted.rotation
            val fpsValue = exo?.frameRate?.takeIf { it > 0f }?.toDouble()
                ?: extracted.frameRate?.takeIf { it > 0.0 }

            val videoMime = exo?.videoSampleMime ?: extracted.videoMime
            val videoCodecs = exo?.videoCodecs ?: extracted.videoCodecs
            val videoCodecLabel = formatVideoCodecLabel(videoMime, videoCodecs, extracted.videoProfile)
            val overallBitrateBps = if (meta.filesizeBytes > 0L && durationMs > 1_000L) {
                ((meta.filesizeBytes * 8_000L) / durationMs).toInt().takeIf { it > 0 } ?: -1
            } else -1
            val videoBrBps = firstPositive(exo?.videoBitrateBps ?: -1, extracted.videoBitrateBps)
            val videoBitrateLabel = when {
                videoBrBps > 0 -> formatBitrateBps(videoBrBps)
                overallBitrateBps > 0 -> "~${formatBitrateBps(overallBitrateBps)} (overall)"
                else -> null
            }

            val videoStream = if (videoCodecLabel != null || (width > 0 && height > 0)) {
                VideoStreamInfo(
                    containerLabel = containerLabel,
                    codecLabel = videoCodecLabel,
                    resolutionLabel = if (width > 0 && height > 0) "$width × $height" else null,
                    aspectRatioLabel = if (width > 0 && height > 0) formatAspectRatio(width, height) else null,
                    frameRateLabel = formatFrameRate(fpsValue),
                    bitrateLabel = videoBitrateLabel,
                    colorInfoLabel = exo?.colorInfo ?: extracted.colorInfo,
                    rotationLabel = if (rotation != 0) "${rotation}°" else null,
                    durationMs = durationMs,
                )
            } else null

            val audioStreams = mergeAudioStreams(exo?.audioTracks.orEmpty(), extracted.audioTracks)
            val subtitleTracks = mergeSubtitleLabels(exo?.subtitleLabels.orEmpty(), extracted.subtitleTracks)

            val primaryBadge = when {
                magicContainer == "WebM" || extracted.containerMime?.contains("webm", true) == true -> "WEBM"
                magicContainer?.startsWith("Matroska") == true -> "MKV"
                magicContainer == "MP4" -> "MP4"
                !ext.isNullOrBlank() -> ext.uppercase(Locale.ROOT)
                else -> "VIDEO"
            }
            val sizeLabel = formatPreciseFileSize(meta.filesizeBytes)
            val highlightBadges = buildList {
                add(primaryBadge)
                if (height > 0) add("${minOf(width.takeIf { it > 0 } ?: height, height)}p")
                formatCompactFpsBadge(fpsValue)?.let { add(it) }
                shortVideoCodecBadge(videoMime, videoCodecs)?.let { add(it) }
                audioStreams.firstOrNull()?.codecLabel?.let { shortAudioCodecBadge(it) }?.let { add(it) }
                sizeLabel?.let { add(it) }
            }.distinct()

            val metadataRows = buildList {
                meta.author.takeIf { it.isNotBlank() }?.let { add("Author" to it) }
                meta.website.takeIf { it.isNotBlank() }?.let { add("Source site" to it) }
                if (meta.dateAddedMs > 0L) {
                    formatDateLabel(meta.dateAddedMs)?.let { add("Added to Vault" to it) }
                }
                if (meta.lastPositionMs >= 1_000L) {
                    add("Last position" to meta.lastPositionMs.toStringTimeStamp())
                }
            }

            val cipherLabel = when (meta.cipherVersion) {
                VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> "AES-256-GCM · V5 Padded Stream"
                VaultHeader.VERSION_GCM_CHUNKS_PADDED -> "AES-256-GCM · V4 Padded"
                VaultHeader.VERSION_GCM_CHUNKS -> "AES-256-GCM · V3 Chunked"
                else -> "AES-256-GCM Encrypted"
            }
            val storageRows = buildList {
                add("Encryption" to cipherLabel)
                containerLabel?.let { add("Container" to it) }
                if (meta.filesizeBytes > 0L) {
                    val precise = formatPreciseFileSize(meta.filesizeBytes)
                    val formattedBytes = String.format(Locale.US, "%,d bytes", meta.filesizeBytes)
                    add("Plaintext size" to if (precise != null) "$precise ($formattedBytes)" else formattedBytes)
                }
                meta.originalFileName.takeIf { it.isNotBlank() }?.let { add("Original name" to it) }
                add("Inspection" to "In-process RAM · zero disk/OS IPC")
            }

            MediaInfoDetails(
                title = meta.title.ifBlank { "Private Video" },
                subtitle = meta.author.takeIf { it.isNotBlank() } ?: meta.website.takeIf { it.isNotBlank() },
                artworkUri = null,
                fallbackArtworkUri = null,
                isVideo = true,
                isVault = true,
                highlightBadges = highlightBadges,
                containerLabel = containerLabel,
                durationMs = durationMs,
                videoStream = videoStream,
                audioStreams = audioStreams,
                subtitleTracks = subtitleTracks,
                metadataRows = metadataRows,
                storageRows = storageRows,
                fullPath = null,
                vaultHeaderLabel = "Private Vault (Encrypted)",
            )
        }
    }

    private fun buildLiveVaultFallbackDetails(
        item: PlaybackItem,
        exo: ExoTrackSnapshot?,
        isVideo: Boolean,
    ): MediaInfoDetails {
        val durationMs = listOf(exo?.durationMs ?: 0L, item.durationMs ?: 0L).firstOrNull { it > 0L } ?: 0L
        val videoCodec = formatVideoCodecLabel(exo?.videoSampleMime, exo?.videoCodecs, -1)
        val audioStreams = mergeAudioStreams(exo?.audioTracks.orEmpty(), emptyList())
        val container = formatVideoContainerLabel(
            null,
            exo?.videoContainerMime ?: exo?.audioTracks?.firstOrNull()?.containerMime,
            isVideo = isVideo,
        )
        val exoW = exo?.width ?: 0
        val exoH = exo?.height ?: 0
        val videoStream = if (isVideo && (videoCodec != null || exoW > 0)) {
            VideoStreamInfo(
                containerLabel = container,
                codecLabel = videoCodec,
                resolutionLabel = if (exoW > 0 && exoH > 0) "$exoW × $exoH" else null,
                aspectRatioLabel = if (exoW > 0 && exoH > 0) formatAspectRatio(exoW, exoH) else null,
                frameRateLabel = formatFrameRate(exo?.frameRate?.takeIf { it > 0f }?.toDouble()),
                bitrateLabel = exo?.videoBitrateBps?.takeIf { it > 0 }?.let { formatBitrateBps(it) },
                colorInfoLabel = exo?.colorInfo,
                durationMs = durationMs,
            )
        } else null
        return MediaInfoDetails(
            title = item.title,
            subtitle = item.artist?.takeIf { it.isNotBlank() },
            isVideo = isVideo,
            isVault = true,
            highlightBadges = listOfNotNull(
                if (isVideo) "VAULT" else "AUDIO",
                videoCodec?.let { shortVideoCodecBadge(exo?.videoSampleMime, exo?.videoCodecs) },
                audioStreams.firstOrNull()?.codecLabel?.let { shortAudioCodecBadge(it) },
            ).distinct(),
            containerLabel = container,
            durationMs = durationMs,
            videoStream = videoStream,
            audioStreams = audioStreams,
            subtitleTracks = exo?.subtitleLabels.orEmpty(),
            storageRows = listOf("Storage" to "Private Vault (Encrypted)"),
            vaultHeaderLabel = "Private Vault (Encrypted)",
        )
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun inspectPublicSource(
        appCtx: Context,
        title: String,
        subtitle: String?,
        artworkUri: String?,
        fallbackArtworkUri: String?,
        isVideo: Boolean,
        localFile: File?,
        contentUri: Uri?,
        rawUriString: String?,
        fallbackFileName: String?,
        fallbackFolderName: String?,
        fallbackDurationMs: Long,
        fallbackAlbum: String?,
        sourceLabel: String,
        mediaIdForLyrics: String?,
        exo: ExoTrackSnapshot?,
        fallbackFileSizeBytes: Long = -1L,
        fallbackModifiedMs: Long = 0L,
        fallbackMimeType: String? = null,
    ): MediaInfoDetails {
        var fileName = localFile?.name ?: fallbackFileName
        var fileSizeBytes = localFile?.length()?.takeIf { it > 0L } ?: fallbackFileSizeBytes
        val folderName = localFile?.parentFile?.name?.takeIf { it.isNotBlank() } ?: fallbackFolderName
        val fullPath = localFile?.absolutePath
        val modifiedMs = localFile?.lastModified()?.takeIf { it > 0L } ?: fallbackModifiedMs
        var ext = localFile?.extension?.takeIf { it.isNotBlank() }
            ?: fileName?.substringAfterLast('.', "")?.takeIf { it.length in 2..5 }

        if ((fileSizeBytes <= 0L || fileName.isNullOrBlank()) && contentUri != null) {
            runCatching {
                appCtx.contentResolver.query(
                    contentUri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && fileName.isNullOrBlank()) {
                            fileName = c.getString(nameIdx)?.takeIf { it.isNotBlank() }
                        }
                        if (sizeIdx >= 0 && fileSizeBytes <= 0L && !c.isNull(sizeIdx)) {
                            fileSizeBytes = c.getLong(sizeIdx)
                        }
                    }
                }
            }
            val resolvedName = fileName
            if (ext.isNullOrBlank() && !resolvedName.isNullOrBlank() && resolvedName.contains('.')) {
                ext = resolvedName.substringAfterLast('.').takeIf { it.length in 2..5 }
            }
        }

        // 64-byte magic probe for accurate container detection (covers EBML "webm" DocType at bytes 20..36)
        var magicContainer: String? = null
        var isFragmentedMp4 = false
        if (localFile != null) {
            runCatching {
                localFile.inputStream().use { ins ->
                    val magic = ByteArray(64)
                    val n = ins.read(magic)
                    if (n >= 8) magicContainer = detectContainerFromMagic(magic, n)
                }
            }
            if (magicContainer == "MP4") {
                isFragmentedMp4 = detectFragmentedMp4InFile(localFile)
            }
        } else if (contentUri != null) {
            runCatching {
                appCtx.contentResolver.openInputStream(contentUri)?.use { ins ->
                    val magic = ByteArray(64)
                    val n = ins.read(magic)
                    if (n >= 8) magicContainer = detectContainerFromMagic(magic, n)
                }
            }
        }

        // Primary track probe: Media3 1.11+ pure-JVM extractors (full AV1, Opus-in-MP4, WebM,
        // MKV, fMP4, HEVC, VP9, FLAC, AC-3, subtitles on Android 8/9/10+ identically).
        val probeUri = when {
            localFile != null -> Uri.fromFile(localFile)
            contentUri != null -> contentUri
            else -> null
        }
        val media3Tracks = if (probeUri != null) {
            probeWithMedia3Extractors(
                uri = probeUri,
                dataSourceFactory = { DefaultDataSource.Factory(appCtx).createDataSource() },
                isActive = { true },
                wipeScratch = false,
            )
        } else ExtractedTracks()

        // Fallback to Android MediaExtractor only if Media3 found no video/audio tracks
        val extracted = if (media3Tracks.videoMime != null || media3Tracks.audioTracks.isNotEmpty()) {
            media3Tracks
        } else {
            when {
                localFile != null -> probeWithPlatformMediaExtractor { it.setDataSource(localFile.absolutePath) }
                contentUri != null -> probeWithPlatformMediaExtractor { it.setDataSource(appCtx, contentUri, null) }
                else -> ExtractedTracks()
            }
        }

        // MediaMetadataRetriever for rich ID3/MP4/FLAC tags, overall bitrate, dimensions, artwork
        var mmrMime: String? = null
        var mmrBitrateBps = -1
        var mmrSampleRateHz = -1
        var mmrBitsPerSample = -1
        var mmrWidth = 0
        var mmrHeight = 0
        var mmrRotation = 0
        var mmrDurationMs = 0L
        var mmrAlbum: String? = null
        var mmrAlbumArtist: String? = null
        var mmrYearOrDateRaw: String? = null
        var mmrGenre: String? = null
        var mmrTrackNum: String? = null
        var mmrFrameRate: Double? = null
        var embeddedArtBytes: ByteArray? = null

        if (localFile != null || contentUri != null) {
            val mmr = MediaMetadataRetriever()
            try {
                if (localFile != null) mmr.setDataSource(localFile.absolutePath)
                else if (contentUri != null) mmr.setDataSource(appCtx, contentUri)

                mmrMime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                mmrBitrateBps = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: -1
                mmrDurationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                mmrWidth = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                mmrHeight = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                mmrRotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                mmrAlbum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }
                mmrAlbumArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() }
                mmrYearOrDateRaw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.takeIf { it.isNotBlank() }
                    ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.takeIf { it.isNotBlank() }
                mmrGenre = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.takeIf { it.isNotBlank() }
                mmrTrackNum = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.takeIf { it.isNotBlank() }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    mmrSampleRateHz = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: -1
                    mmrBitsPerSample = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() ?: -1
                } else {
                    mmrSampleRateHz = runCatching { mmr.extractMetadata(38)?.toIntOrNull() ?: -1 }.getOrDefault(-1)
                }
                mmrFrameRate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toDoubleOrNull()?.takeIf { it > 0.0 }
                if (!isVideo) {
                    embeddedArtBytes = runCatching { mmr.embeddedPicture }.getOrNull()
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { mmr.release() }
            }
        }

        if (!isVideo && embeddedArtBytes == null && !rawUriString.isNullOrBlank()) {
            embeddedArtBytes = runCatching { LyricsTagReader.readEmbeddedArtwork(appCtx, rawUriString) }.getOrNull()
        }
        val artworkDimensions = embeddedArtBytes?.let { bytes ->
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) "${opts.outWidth} × ${opts.outHeight} px" else null
            }.getOrNull()
        }

        val effectiveIsVideo = isVideo || extracted.videoMime != null || exo?.videoSampleMime != null || (mmrWidth > 0 && mmrHeight > 0)
        val durationMs = listOf(
            exo?.durationMs ?: 0L,
            extracted.maxDurationMs,
            fallbackDurationMs,
            mmrDurationMs,
        ).firstOrNull { it > 0L } ?: 0L

        val containerLabel = when {
            isFragmentedMp4 -> "MP4 (Fragmented)"
            magicContainer != null -> magicContainer
            else -> formatVideoContainerLabel(
                ext,
                extracted.containerMime ?: exo?.videoContainerMime ?: mmrMime ?: fallbackMimeType,
                isVideo = effectiveIsVideo,
            )
        }

        val width = firstPositive(exo?.width ?: 0, extracted.width, mmrWidth)
        val height = firstPositive(exo?.height ?: 0, extracted.height, mmrHeight)
        val rotation = listOf(exo?.rotationDegrees ?: 0, extracted.rotation, mmrRotation).firstOrNull { it != 0 } ?: 0
        val fpsValue = listOfNotNull(
            exo?.frameRate?.takeIf { it > 0f }?.toDouble(),
            extracted.frameRate?.takeIf { it > 0.0 },
            mmrFrameRate?.takeIf { it > 0.0 },
        ).firstOrNull()

        val overallBitrateBps = when {
            mmrBitrateBps > 0 -> mmrBitrateBps
            fileSizeBytes > 0L && durationMs > 1_000L -> ((fileSizeBytes * 8_000L) / durationMs).toInt().takeIf { it > 0 } ?: -1
            else -> -1
        }

        val videoMime = exo?.videoSampleMime ?: extracted.videoMime
        val videoCodecs = exo?.videoCodecs ?: extracted.videoCodecs
        val videoCodecLabel = formatVideoCodecLabel(videoMime, videoCodecs, extracted.videoProfile)
        val videoBrBps = firstPositive(exo?.videoBitrateBps ?: -1, extracted.videoBitrateBps)
        val videoBitrateLabel = when {
            videoBrBps > 0 -> formatBitrateBps(videoBrBps)
            overallBitrateBps > 0 -> "~${formatBitrateBps(overallBitrateBps)} (overall)"
            else -> null
        }

        val videoStream = if (effectiveIsVideo && (videoCodecLabel != null || (width > 0 && height > 0))) {
            VideoStreamInfo(
                containerLabel = containerLabel,
                codecLabel = videoCodecLabel,
                resolutionLabel = if (width > 0 && height > 0) "$width × $height" else null,
                aspectRatioLabel = if (width > 0 && height > 0) formatAspectRatio(width, height) else null,
                frameRateLabel = formatFrameRate(fpsValue),
                bitrateLabel = videoBitrateLabel,
                colorInfoLabel = exo?.colorInfo ?: extracted.colorInfo,
                rotationLabel = if (rotation != 0) "${rotation}°" else null,
                durationMs = durationMs,
            )
        } else null

        val mergedAudio = mergeAudioStreams(
            exoAudio = exo?.audioTracks.orEmpty(),
            extractedAudio = extracted.audioTracks,
            fallbackBitrateBps = if (!effectiveIsVideo) overallBitrateBps else -1,
            fallbackSampleRateHz = if (!effectiveIsVideo) mmrSampleRateHz else -1,
            fallbackBitsPerSample = if (!effectiveIsVideo) mmrBitsPerSample else -1,
            fallbackMime = if (!effectiveIsVideo) (mmrMime ?: fallbackMimeType) else null,
        )
        val subtitleTracks = mergeSubtitleLabels(exo?.subtitleLabels.orEmpty(), extracted.subtitleTracks)

        val lyricsStatus = if (!effectiveIsVideo && mediaIdForLyrics != null) {
            resolveLyricsStatus(appCtx, mediaIdForLyrics, rawUriString)
        } else if (!effectiveIsVideo && !rawUriString.isNullOrBlank()) {
            resolveEmbeddedLyricsStatus(appCtx, rawUriString)
        } else null

        val primaryBadge = ext?.uppercase(Locale.ROOT)
            ?: when {
                magicContainer == "WebM" || extracted.containerMime?.contains("webm", true) == true -> "WEBM"
                magicContainer?.startsWith("Matroska") == true -> if (effectiveIsVideo) "MKV" else "MKA"
                magicContainer == "MP4" -> if (effectiveIsVideo) "MP4" else "M4A"
                else -> if (effectiveIsVideo) "VIDEO" else "AUDIO"
            }

        val sizeLabel = formatPreciseFileSize(fileSizeBytes)
        val highlightBadges = if (effectiveIsVideo) {
            buildList {
                add(primaryBadge)
                if (height > 0) add("${minOf(width.takeIf { it > 0 } ?: height, height)}p")
                formatCompactFpsBadge(fpsValue)?.let { add(it) }
                shortVideoCodecBadge(videoMime, videoCodecs)?.let { add(it) }
                mergedAudio.firstOrNull()?.codecLabel?.let { shortAudioCodecBadge(it) }?.let { add(it) }
                sizeLabel?.let { add(it) }
            }.distinct()
        } else {
            val firstAudio = mergedAudio.firstOrNull()
            buildList {
                add(primaryBadge)
                firstAudio?.bitrateLabel?.let { add(it) }
                firstAudio?.sampleRateLabel?.let { add(it) }
                firstAudio?.bitDepthLabel?.let { add(it) }
                firstAudio?.channelsLabel?.substringBefore(" (")?.let { add(it) }
                sizeLabel?.let { add(it) }
            }.distinct()
        }

        val formattedDate = formatMetadataDateOrYear(mmrYearOrDateRaw)
        val metadataRows = buildList {
            if (!effectiveIsVideo) {
                (fallbackAlbum?.takeIf { it.isNotBlank() } ?: mmrAlbum)?.let { add("Album" to it) }
                mmrAlbumArtist?.takeIf { !it.equals(subtitle, ignoreCase = true) }?.let { add("Album artist" to it) }
                formattedDate?.let { (label, value) -> add(label to value) }
                mmrGenre?.let { add("Genre" to it) }
                mmrTrackNum?.let { add("Track" to it) }
                artworkDimensions?.let { add("Artwork" to it) }
                lyricsStatus?.let { add("Lyrics" to it) }
            } else {
                subtitle?.let { add("Author" to it) }
                mmrAlbum?.let { add("Album / Series" to it) }
                formattedDate?.let { (label, value) -> add(label to value) }
                mmrGenre?.let { add("Genre" to it) }
            }
        }

        val storageRows = buildList {
            if (sourceLabel.isNotBlank()) add("Source" to sourceLabel)
            containerLabel?.let { add("Container" to it) }
            if (fileSizeBytes > 0L) {
                val formattedBytes = String.format(Locale.US, "%,d bytes", fileSizeBytes)
                add("File size" to if (sizeLabel != null) "$sizeLabel ($formattedBytes)" else formattedBytes)
            }
            fileName?.takeIf { it.isNotBlank() }?.let { add("File name" to it) }
            folderName?.takeIf { it.isNotBlank() }?.let { add("Folder" to it) }
            if (modifiedMs > 0L) formatDateLabel(modifiedMs)?.let { add("Modified" to it) }
        }

        return MediaInfoDetails(
            title = title,
            subtitle = subtitle,
            artworkUri = artworkUri,
            fallbackArtworkUri = fallbackArtworkUri,
            isVideo = effectiveIsVideo,
            isVault = false,
            highlightBadges = highlightBadges,
            containerLabel = containerLabel,
            durationMs = durationMs,
            videoStream = videoStream,
            audioStreams = mergedAudio,
            subtitleTracks = subtitleTracks,
            metadataRows = metadataRows,
            storageRows = storageRows,
            fullPath = fullPath,
        )
    }

    /**
     * In-process Media3 demuxer probe supporting AV1, Opus-in-MP4, WebM, MKV, fMP4, VP9, HEVC,
     * FLAC, AC-3, and embedded subtitles across all Android versions (API 26+) with zero disk
     * writes and bounded RAM/read budgets.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun probeWithMedia3Extractors(
        uri: Uri,
        dataSourceFactory: () -> DataSource,
        isActive: () -> Boolean,
        wipeScratch: Boolean,
    ): ExtractedTracks {
        val scratch = ByteArray(4096)
        var dataSource: DataSource? = null
        var matchedExtractor: Extractor? = null
        return try {
            if (!isActive()) return ExtractedTracks()
            val ds = dataSourceFactory()
            dataSource = ds
            val openLength = ds.open(DataSpec(uri))
            val totalLength = if (openLength != C.LENGTH_UNSET.toLong()) openLength else C.LENGTH_UNSET.toLong()
            var input = DefaultExtractorInput(ds, 0L, totalLength)

            val factory = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(false)
            val candidates = factory.createExtractors(uri, emptyMap())
            for (candidate in candidates) {
                if (!isActive()) return ExtractedTracks()
                val sniffed = try {
                    candidate.sniff(input)
                } catch (_: Throwable) {
                    false
                } finally {
                    input.resetPeekPosition()
                }
                if (sniffed) {
                    matchedExtractor = candidate
                    break
                }
            }
            val extractor = matchedExtractor ?: return ExtractedTracks()

            val formats = LinkedHashMap<Int, Pair<Int, Format?>>()
            var primaryVideoTrackId = -1
            val videoPts = LongArray(28)
            var videoPtsCount = 0
            var tracksEnded = false
            var seekMap: SeekMap? = null
            var bytesDrainedAfterHeaders = 0L

            val output = object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    if (!formats.containsKey(id)) {
                        formats[id] = type to null
                    }
                    if (type == C.TRACK_TYPE_VIDEO && primaryVideoTrackId < 0) {
                        primaryVideoTrackId = id
                    }
                    return object : TrackOutput {
                        override fun format(format: Format) {
                            formats[id] = type to format
                            if (type == C.TRACK_TYPE_VIDEO && primaryVideoTrackId < 0) {
                                primaryVideoTrackId = id
                            }
                        }

                        override fun sampleData(
                            inputReader: DataReader,
                            length: Int,
                            allowEndOfInput: Boolean,
                            sampleDataPart: Int,
                        ): Int {
                            if (!isActive()) throw EOFException("Session inactive")
                            val toRead = minOf(length, scratch.size)
                            val read = inputReader.read(scratch, 0, toRead)
                            if (read == C.RESULT_END_OF_INPUT) {
                                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                                throw EOFException()
                            }
                            if (tracksEnded) bytesDrainedAfterHeaders += read
                            return read
                        }

                        override fun sampleData(
                            data: ParsableByteArray,
                            length: Int,
                            sampleDataPart: Int,
                        ) {
                            data.skipBytes(length)
                            if (tracksEnded) bytesDrainedAfterHeaders += length
                        }

                        override fun sampleMetadata(
                            timeUs: Long,
                            flags: Int,
                            size: Int,
                            offset: Int,
                            cryptoData: TrackOutput.CryptoData?,
                        ) {
                            if (id == primaryVideoTrackId && timeUs >= 0L && videoPtsCount < videoPts.size) {
                                videoPts[videoPtsCount++] = timeUs
                            }
                        }
                    }
                }

                override fun endTracks() {
                    tracksEnded = true
                }

                override fun seekMap(sm: SeekMap) {
                    seekMap = sm
                }
            }

            extractor.init(output)
            val posHolder = PositionHolder()
            var iterations = 0
            var seeks = 0
            val maxIterations = 640
            val maxSampleBytes = 12L * 1024L * 1024L

            while (iterations++ < maxIterations && isActive()) {
                val primaryVideoFmt = if (primaryVideoTrackId >= 0) formats[primaryVideoTrackId]?.second else null
                val hasDeclaredFps = (primaryVideoFmt?.frameRate ?: -1f) > 0f
                val haveEnoughFpsSamples = primaryVideoTrackId < 0 || hasDeclaredFps || videoPtsCount >= 18
                if (tracksEnded && seekMap != null && haveEnoughFpsSamples) break
                if (tracksEnded && bytesDrainedAfterHeaders >= maxSampleBytes) break

                val res = try {
                    extractor.read(input, posHolder)
                } catch (_: EOFException) {
                    Extractor.RESULT_END_OF_INPUT
                }
                when (res) {
                    Extractor.RESULT_END_OF_INPUT -> break
                    Extractor.RESULT_SEEK -> {
                        val seekPos = posHolder.position
                        if (++seeks > 32 || seekPos < 0L || (totalLength > 0L && seekPos >= totalLength)) break
                        ds.close()
                        val rem = ds.open(DataSpec.Builder().setUri(uri).setPosition(seekPos).build())
                        val newLen = if (rem != C.LENGTH_UNSET.toLong()) seekPos + rem else totalLength
                        input = DefaultExtractorInput(ds, seekPos, newLen)
                    }
                }
            }

            var containerMime: String? = null
            var videoMime: String? = null
            var videoCodecs: String? = null
            var width = 0
            var height = 0
            var rotation = 0
            var declaredFps: Double? = null
            var videoBitrate = -1
            var colorInfo: String? = null
            val audioTracks = mutableListOf<ExtractedAudioTrack>()
            val subtitleTracks = mutableListOf<String>()

            for ((_, pair) in formats) {
                val (type, fmt) = pair
                if (fmt == null) continue
                if (containerMime == null && !fmt.containerMimeType.isNullOrBlank()) {
                    containerMime = fmt.containerMimeType
                }
                when (type) {
                    C.TRACK_TYPE_VIDEO -> {
                        if (videoMime == null) {
                            videoMime = fmt.sampleMimeType
                            videoCodecs = fmt.codecs
                            width = fmt.width.coerceAtLeast(0)
                            height = fmt.height.coerceAtLeast(0)
                            rotation = fmt.rotationDegrees
                            declaredFps = fmt.frameRate.takeIf { it > 0f }?.toDouble()
                            videoBitrate = firstPositive(fmt.bitrate, fmt.averageBitrate, fmt.peakBitrate)
                            colorInfo = formatMedia3ColorInfo(fmt.colorInfo)
                        }
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        audioTracks.add(
                            ExtractedAudioTrack(
                                mime = fmt.sampleMimeType,
                                codecs = fmt.codecs,
                                bitrateBps = firstPositive(fmt.bitrate, fmt.averageBitrate, fmt.peakBitrate),
                                sampleRateHz = fmt.sampleRate,
                                channelCount = fmt.channelCount,
                                pcmEncoding = fmt.pcmEncoding,
                                language = fmt.language,
                                label = fmt.label,
                            )
                        )
                    }
                    C.TRACK_TYPE_TEXT -> {
                        val lang = formatLanguageCode(fmt.language) ?: fmt.label?.takeIf { it.isNotBlank() }
                        val subCodec = formatSubtitleCodecLabel(fmt.sampleMimeType)
                        val desc = listOfNotNull(lang, subCodec).joinToString(" · ")
                            .ifBlank { "Track ${subtitleTracks.size + 1}" }
                        if (desc !in subtitleTracks) subtitleTracks.add(desc)
                    }
                }
            }

            val finalFps = declaredFps ?: if (videoPtsCount >= 4) {
                estimateFrameRateFromTimestampsUs(videoPts.copyOf(videoPtsCount))
            } else null

            val resolvedDurUs = seekMap?.let { Media3SeekMapFix.resolveDurationUs(it) } ?: 0L
            val durMs = if (resolvedDurUs > 0L) resolvedDurUs / 1000L else 0L

            ExtractedTracks(
                containerMime = containerMime,
                videoMime = videoMime,
                videoCodecs = videoCodecs,
                width = width,
                height = height,
                rotation = rotation,
                frameRate = finalFps,
                videoBitrateBps = videoBitrate,
                videoProfile = -1,
                colorInfo = colorInfo,
                maxDurationMs = durMs,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
            )
        } catch (_: Throwable) {
            ExtractedTracks()
        } finally {
            runCatching { matchedExtractor?.release() }
            runCatching { dataSource?.close() }
            if (wipeScratch) scratch.fill(0)
        }
    }

    private fun probeWithPlatformMediaExtractor(configure: (MediaExtractor) -> Unit): ExtractedTracks {
        val extractor = MediaExtractor()
        return try {
            configure(extractor)
            val trackCount = extractor.trackCount
            var videoTrackIdx = -1
            var videoMime: String? = null
            var width = 0
            var height = 0
            var rotation = 0
            var declaredFps: Double? = null
            var videoBitrate = -1
            var videoProfile = -1
            var colorInfo: String? = null
            var maxDurMs = 0L
            val audioTracks = mutableListOf<ExtractedAudioTrack>()
            val subtitleTracks = mutableListOf<String>()

            for (i in 0 until trackCount) {
                val fmt = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                val durUs = fmt.optLong(MediaFormat.KEY_DURATION)
                if (durUs > 0L) maxDurMs = maxOf(maxDurMs, durUs / 1000L)

                when {
                    mime.startsWith("video/") -> {
                        if (videoTrackIdx < 0) {
                            videoTrackIdx = i
                            videoMime = mime
                            width = fmt.optInt(MediaFormat.KEY_WIDTH)
                            height = fmt.optInt(MediaFormat.KEY_HEIGHT)
                            rotation = fmt.optInt(MediaFormat.KEY_ROTATION)
                            declaredFps = fmt.optFloatOrInt(MediaFormat.KEY_FRAME_RATE)?.takeIf { it > 0.0 }
                            videoBitrate = fmt.optInt(MediaFormat.KEY_BIT_RATE)
                            videoProfile = fmt.optInt(MediaFormat.KEY_PROFILE)
                            colorInfo = formatPlatformColorInfo(
                                standard = fmt.optInt(MediaFormat.KEY_COLOR_STANDARD),
                                transfer = fmt.optInt(MediaFormat.KEY_COLOR_TRANSFER),
                                range = fmt.optInt(MediaFormat.KEY_COLOR_RANGE),
                            )
                        }
                    }
                    mime.startsWith("audio/") -> {
                        val pcmEnc = fmt.optInt(MediaFormat.KEY_PCM_ENCODING).takeIf { it > 0 } ?: C.ENCODING_INVALID
                        audioTracks.add(
                            ExtractedAudioTrack(
                                mime = mime,
                                bitrateBps = fmt.optInt(MediaFormat.KEY_BIT_RATE),
                                sampleRateHz = fmt.optInt(MediaFormat.KEY_SAMPLE_RATE),
                                channelCount = fmt.optInt(MediaFormat.KEY_CHANNEL_COUNT),
                                pcmEncoding = pcmEnc,
                                aacProfile = fmt.optInt(MediaFormat.KEY_AAC_PROFILE),
                                language = fmt.optString(MediaFormat.KEY_LANGUAGE),
                            )
                        )
                    }
                    mime.startsWith("text/") || mime.contains("subtitle") || mime.contains("cea-") || mime.contains("vobsub") || mime.contains("pgs") -> {
                        val lang = formatLanguageCode(fmt.optString(MediaFormat.KEY_LANGUAGE))
                        val codec = formatSubtitleCodecLabel(mime)
                        val label = listOfNotNull(lang, codec).joinToString(" · ").ifBlank { "Track ${subtitleTracks.size + 1}" }
                        subtitleTracks.add(label)
                    }
                }
            }

            val finalFps = declaredFps ?: if (videoTrackIdx >= 0) {
                runCatching {
                    extractor.selectTrack(videoTrackIdx)
                    val pts = LongArray(32)
                    var count = 0
                    while (count < pts.size) {
                        val t = extractor.sampleTime
                        if (t < 0L) break
                        pts[count++] = t
                        if (!extractor.advance()) break
                    }
                    estimateFrameRateFromTimestampsUs(pts.copyOf(count))
                }.getOrNull()
            } else null

            ExtractedTracks(
                videoMime = videoMime,
                width = width,
                height = height,
                rotation = rotation,
                frameRate = finalFps,
                videoBitrateBps = videoBitrate,
                videoProfile = videoProfile,
                colorInfo = colorInfo,
                maxDurationMs = maxDurMs,
                audioTracks = audioTracks,
                subtitleTracks = subtitleTracks,
            )
        } catch (_: Throwable) {
            ExtractedTracks()
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun mergeAudioStreams(
        exoAudio: List<ExoAudioEntry>,
        extractedAudio: List<ExtractedAudioTrack>,
        fallbackBitrateBps: Int = -1,
        fallbackSampleRateHz: Int = -1,
        fallbackBitsPerSample: Int = -1,
        fallbackMime: String? = null,
    ): List<AudioStreamInfo> {
        val count = maxOf(exoAudio.size, extractedAudio.size)
        if (count == 0) {
            val hasFallback = fallbackMime != null || fallbackBitrateBps > 0 || fallbackSampleRateHz > 0
            if (!hasFallback) return emptyList()
            return listOf(
                AudioStreamInfo(
                    trackTitle = "Audio Stream",
                    codecLabel = formatAudioCodecLabel(fallbackMime, null, -1),
                    bitrateLabel = fallbackBitrateBps.takeIf { it > 0 }?.let { formatBitrateBps(it) },
                    sampleRateLabel = formatSampleRate(fallbackSampleRateHz),
                    bitDepthLabel = fallbackBitsPerSample.takeIf { it > 0 }?.let { "$it-bit" },
                )
            )
        }
        return (0 until count).map { i ->
            val exo = exoAudio.getOrNull(i)
            val ext = extractedAudio.getOrNull(i)
            val mime = exo?.sampleMime ?: ext?.mime ?: if (i == 0) fallbackMime else null
            val codecs = exo?.codecs ?: ext?.codecs
            val brBps = firstPositive(exo?.bitrateBps ?: -1, ext?.bitrateBps ?: -1, if (i == 0) fallbackBitrateBps else -1)
            val srHz = firstPositive(exo?.sampleRateHz ?: -1, ext?.sampleRateHz ?: -1, if (i == 0) fallbackSampleRateHz else -1)
            val ch = firstPositive(exo?.channelCount ?: -1, ext?.channelCount ?: -1)
            val pcmEnc = exo?.pcmEncoding?.takeIf { it != C.ENCODING_INVALID }
                ?: ext?.pcmEncoding?.takeIf { it != C.ENCODING_INVALID }
                ?: C.ENCODING_INVALID
            val bitDepth = when {
                i == 0 && fallbackBitsPerSample > 0 -> "$fallbackBitsPerSample-bit"
                else -> formatPcmBitDepth(pcmEnc)
            }
            val lang = formatLanguageCode(exo?.language ?: ext?.language)
            val trackLabel = (exo?.label ?: ext?.label)?.takeIf { it.isNotBlank() }
            val title = when {
                count == 1 -> "Audio Stream"
                !lang.isNullOrBlank() -> "Audio Track ${i + 1} ($lang)"
                trackLabel != null -> "Audio Track ${i + 1} ($trackLabel)"
                else -> "Audio Track ${i + 1}"
            }
            AudioStreamInfo(
                trackTitle = title,
                codecLabel = formatAudioCodecLabel(mime, codecs, ext?.aacProfile ?: -1),
                bitrateLabel = brBps.takeIf { it > 0 }?.let { formatBitrateBps(it) },
                sampleRateLabel = formatSampleRate(srHz),
                channelsLabel = formatChannelLayout(ch),
                bitDepthLabel = bitDepth,
                languageLabel = lang,
            )
        }
    }

    private fun mergeSubtitleLabels(exoSubs: List<String>, extractedSubs: List<String>): List<String> =
        if (exoSubs.isNotEmpty()) exoSubs else extractedSubs

    private suspend fun resolveLyricsStatus(appCtx: Context, mediaId: String, localUri: String?): String? =
        runCatching {
            val cached = DBManager.getInstance(appCtx).lyricsCacheDao.getByMediaId(mediaId)
            if (cached != null && cached.rawLyrics.isNotBlank()) {
                val parsed = LyricsParserRegistry.parse(
                    raw = cached.rawLyrics,
                    formatHint = runCatching { LyricsFormat.valueOf(cached.format) }.getOrNull(),
                )
                val syncText = when {
                    parsed.hasWordTimings -> "Word-synced"
                    parsed.isSynced || cached.isSynced -> "Line-synced"
                    else -> "Plain text"
                }
                val prov = cached.providerId?.let { pid ->
                    LyricsProviderRegistry.getProvider(pid)?.displayName ?: pid
                } ?: when (cached.source.uppercase(Locale.ROOT)) {
                    "EMBEDDED" -> "Embedded"
                    "SIDECAR" -> "Sidecar (.lrc)"
                    "LRCLIB" -> "LRCLIB"
                    "USER" -> "Imported"
                    "ONLINE" -> "Online"
                    else -> cached.source
                }
                "$syncText · $prov"
            } else {
                resolveEmbeddedLyricsStatus(appCtx, localUri) ?: "Not cached"
            }
        }.getOrNull()

    private fun resolveEmbeddedLyricsStatus(appCtx: Context, localUri: String?): String? {
        if (localUri.isNullOrBlank()) return null
        return runCatching {
            val emb = LyricsTagReader.read(appCtx, localUri) ?: return@runCatching null
            val parsed = LyricsParserRegistry.parse(raw = emb.raw, formatHint = emb.format)
            val syncText = when {
                parsed.hasWordTimings -> "Word-synced"
                parsed.isSynced -> "Line-synced"
                else -> "Plain text"
            }
            "$syncText · Embedded"
        }.getOrNull()
    }

    // ── Pure helpers (unit-testable) ───────────────────────────────────────────

    /**
     * Estimates playback frame rate from a small sample of presentation timestamps (microseconds).
     * Sorts PTSs first so B-frame decode order never produces negative or doubled deltas, then
     * computes FPS from the median positive frame interval.
     */
    internal fun estimateFrameRateFromTimestampsUs(timestampsUs: LongArray): Double? {
        if (timestampsUs.size < 4) return null
        val sorted = timestampsUs.sortedArray()
        val deltas = ArrayList<Long>(sorted.size - 1)
        for (i in 1 until sorted.size) {
            val dt = sorted[i] - sorted[i - 1]
            if (dt in 2_000L..250_000L) { // 4 fps .. 500 fps
                deltas.add(dt)
            }
        }
        if (deltas.size < 3) return null
        deltas.sort()
        val medianDeltaUs = deltas[deltas.size / 2]
        if (medianDeltaUs <= 0L) return null
        val fps = 1_000_000.0 / medianDeltaUs.toDouble()
        return fps.takeIf { it in 4.0..240.0 }
    }

    internal fun formatAspectRatio(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val ratio = width.toDouble() / height.toDouble()
        val known = listOf(
            16.0 / 9.0 to "16:9",
            9.0 / 16.0 to "9:16",
            4.0 / 3.0 to "4:3",
            3.0 / 4.0 to "3:4",
            21.0 / 9.0 to "21:9",
            18.0 / 9.0 to "2:1",
            1.0 to "1:1",
            3.0 / 2.0 to "3:2",
            2.0 / 3.0 to "2:3",
            16.0 / 10.0 to "16:10",
            5.0 / 4.0 to "5:4",
        )
        known.firstOrNull { (target, _) -> abs(ratio - target) / target <= 0.025 }?.let { return it.second }
        val g = gcd(width, height)
        val rw = width / g
        val rh = height / g
        return if (rw <= 32 && rh <= 32) "$rw:$rh" else String.format(Locale.US, "%.2f:1", ratio)
    }

    private fun gcd(a: Int, b: Int): Int {
        var x = a
        var y = b
        while (y != 0) {
            val t = x % y
            x = y
            y = t
        }
        return x.coerceAtLeast(1)
    }

    internal fun formatFrameRate(fps: Double?): String? {
        if (fps == null || fps <= 0.0 || !fps.isFinite()) return null
        val roundedInt = fps.roundToInt()
        return when {
            abs(fps - 23.976) < 0.03 -> "23.98 fps"
            abs(fps - 29.97) < 0.03 -> "29.97 fps"
            abs(fps - 59.94) < 0.05 -> "59.94 fps"
            abs(fps - roundedInt) < 0.08 -> "$roundedInt fps"
            else -> String.format(Locale.US, "%.2f fps", fps)
        }
    }

    private fun formatCompactFpsBadge(fps: Double?): String? {
        if (fps == null || fps <= 0.0 || !fps.isFinite()) return null
        val rounded = fps.roundToInt()
        return if (rounded in 1..240) "$rounded fps" else null
    }

    internal fun formatMetadataDateOrYear(raw: String?): Pair<String, String>? {
        val clean = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // Match YYYYMMDD (e.g. YouTube/yt-dlp "20261015") or YYYY-MM-DD / YYYYMMDDTHHMMSSZ
        val compact = Regex("""^(\d{4})(\d{2})(\d{2})(?:$|T|\s)""").find(clean)
            ?: Regex("""^(\d{4})-(\d{2})-(\d{2})(?:$|T|\s)""").find(clean)
        if (compact != null) {
            val year = compact.groupValues[1].toIntOrNull()
            val month = compact.groupValues[2].toIntOrNull()
            val day = compact.groupValues[3].toIntOrNull()
            if (year != null && year in 1900..2199 && month != null && month in 1..12 && day != null && day in 1..31) {
                val cal = Calendar.getInstance(Locale.US).apply {
                    isLenient = false
                    set(year, month - 1, day, 0, 0, 0)
                }
                val formatted = runCatching {
                    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(cal.time)
                }.getOrNull()
                if (formatted != null) return "Date" to formatted
            }
        }
        val yearOnly = Regex("""^(\d{4})\b""").find(clean)?.groupValues?.get(1)
        if (yearOnly != null) return "Year" to yearOnly
        return "Year" to clean
    }

    internal fun detectContainerFromMagic(magic: ByteArray, length: Int): String? {
        if (length >= 4 &&
            magic[0] == 0x1A.toByte() && magic[1] == 0x45.toByte() &&
            magic[2] == 0xDF.toByte() && magic[3] == 0xA3.toByte()
        ) {
            val ascii = String(magic, 0, length, Charsets.ISO_8859_1)
            return if (ascii.contains("webm", ignoreCase = true)) "WebM" else "Matroska (MKV)"
        }
        if (length >= 8 &&
            magic[4] == 'f'.code.toByte() && magic[5] == 't'.code.toByte() &&
            magic[6] == 'y'.code.toByte() && magic[7] == 'p'.code.toByte()
        ) {
            return "MP4"
        }
        if (length >= 4 &&
            magic[0] == 'O'.code.toByte() && magic[1] == 'g'.code.toByte() &&
            magic[2] == 'g'.code.toByte() && magic[3] == 'S'.code.toByte()
        ) {
            return "Ogg"
        }
        if (length >= 4 &&
            magic[0] == 'f'.code.toByte() && magic[1] == 'L'.code.toByte() &&
            magic[2] == 'a'.code.toByte() && magic[3] == 'C'.code.toByte()
        ) {
            return "FLAC"
        }
        return null
    }

    private fun detectFragmentedMp4InSource(ds: VaultMediaDataSource): Boolean = runCatching {
        val len = ds.size
        if (len < 16L) return@runCatching false
        val tail = ByteArray(16)
        try {
            if (ds.readAt(len - 16L, tail, 0, 16) == 16 &&
                tail[4] == 'm'.code.toByte() && tail[5] == 'f'.code.toByte() &&
                tail[6] == 'r'.code.toByte() && tail[7] == 'o'.code.toByte()
            ) {
                return@runCatching true
            }
        } finally {
            tail.fill(0)
        }
        val head = ByteArray(minOf(4096L, len).toInt())
        try {
            val n = ds.readAt(0L, head, 0, head.size)
            containsAsciiFourCc(head, n, "mvex") || containsAsciiFourCc(head, n, "moof")
        } finally {
            head.fill(0)
        }
    }.getOrDefault(false)

    private fun detectFragmentedMp4InFile(file: File): Boolean = runCatching {
        val len = file.length()
        if (len < 16L) return@runCatching false
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(len - 16L)
            val tail = ByteArray(16)
            raf.readFully(tail)
            if (tail[4] == 'm'.code.toByte() && tail[5] == 'f'.code.toByte() &&
                tail[6] == 'r'.code.toByte() && tail[7] == 'o'.code.toByte()
            ) {
                return@use true
            }
            raf.seek(0L)
            val head = ByteArray(minOf(4096L, len).toInt())
            val n = raf.read(head)
            containsAsciiFourCc(head, n, "mvex") || containsAsciiFourCc(head, n, "moof")
        }
    }.getOrDefault(false)

    private fun containsAsciiFourCc(buf: ByteArray, len: Int, fourCc: String): Boolean {
        if (len < 4 || fourCc.length != 4) return false
        val b0 = fourCc[0].code.toByte()
        val b1 = fourCc[1].code.toByte()
        val b2 = fourCc[2].code.toByte()
        val b3 = fourCc[3].code.toByte()
        for (i in 0..(len - 4)) {
            if (buf[i] == b0 && buf[i + 1] == b1 && buf[i + 2] == b2 && buf[i + 3] == b3) return true
        }
        return false
    }

    internal fun formatVideoCodecLabel(mime: String?, codecs: String?, profile: Int): String? {
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        val c = codecs.orEmpty().lowercase(Locale.ROOT)
        val base = when {
            m.contains("av01") || c.startsWith("av01") -> "AV1 (AOMedia)"
            m.contains("avc") || c.startsWith("avc") || c.startsWith("h264") -> "H.264 (MPEG-4 AVC)"
            m.contains("hevc") || c.startsWith("hev") || c.startsWith("hvc") -> "H.265 (HEVC)"
            m.contains("vp9") || c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
            m.contains("vp8") || c.startsWith("vp8") -> "VP8"
            m.contains("mp4v") -> "MPEG-4 Visual"
            m.contains("mpeg2") -> "MPEG-2"
            !codecs.isNullOrBlank() -> codecs
            !mime.isNullOrBlank() -> mime
            else -> null
        } ?: return null

        val profileTag = when {
            m.contains("av01") || c.startsWith("av01") -> {
                val parts = c.split('.')
                val p = parts.getOrNull(1)?.toIntOrNull()
                val bitDepth = parts.getOrNull(3)?.toIntOrNull()
                val pName = when (p) {
                    0 -> "Main"
                    1 -> "High"
                    2 -> "Professional"
                    else -> null
                }
                val bd = bitDepth?.takeIf { it in listOf(8, 10, 12) }?.let { "$it-bit" }
                listOfNotNull(pName, bd).joinToString(" · ").takeIf { it.isNotBlank() }
            }
            m.contains("avc") || c.startsWith("avc1.") || c.startsWith("avc3.") -> {
                val fromInt = when (profile) {
                    1 -> "Baseline"
                    2 -> "Main"
                    8 -> "High"
                    16 -> "High 10"
                    else -> null
                }
                fromInt ?: when {
                    c.startsWith("avc1.42") || c.startsWith("avc3.42") -> "Baseline"
                    c.startsWith("avc1.4d") || c.startsWith("avc3.4d") -> "Main"
                    c.startsWith("avc1.64") || c.startsWith("avc3.64") -> "High"
                    c.startsWith("avc1.6e") || c.startsWith("avc3.6e") -> "High 10"
                    else -> null
                }
            }
            m.contains("hevc") || c.startsWith("hvc1.") || c.startsWith("hev1.") -> {
                val fromInt = when (profile) {
                    1 -> "Main"
                    2 -> "Main 10"
                    else -> null
                }
                fromInt ?: when {
                    c.startsWith("hvc1.1.") || c.startsWith("hev1.1.") -> "Main"
                    c.startsWith("hvc1.2.") || c.startsWith("hev1.2.") -> "Main 10"
                    else -> null
                }
            }
            else -> null
        }
        return if (profileTag != null) "$base · $profileTag" else base
    }

    private fun shortVideoCodecBadge(mime: String?, codecs: String?): String? {
        val s = (mime ?: codecs).orEmpty().lowercase(Locale.ROOT)
        return when {
            s.contains("av01") -> "AV1"
            s.contains("avc") || s.contains("h264") -> "H.264"
            s.contains("hevc") || s.contains("hvc") || s.contains("hev") -> "HEVC"
            s.contains("vp9") || s.contains("vp09") -> "VP9"
            s.contains("vp8") -> "VP8"
            else -> null
        }
    }

    private fun shortAudioCodecBadge(codecLabel: String): String? {
        val l = codecLabel.lowercase(Locale.ROOT)
        return when {
            l.contains("opus") -> "OPUS"
            l.contains("flac") -> "FLAC"
            l.contains("alac") -> "ALAC"
            l.contains("aac") -> "AAC"
            l.contains("mp3") -> "MP3"
            l.contains("vorbis") -> "VORBIS"
            l.contains("e-ac-3") -> "EAC3"
            l.contains("ac-3") -> "AC3"
            l.contains("pcm") -> "PCM"
            else -> null
        }
    }

    private fun formatAudioCodecLabel(mime: String?, codecs: String?, aacProfile: Int): String? {
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        val c = codecs.orEmpty().lowercase(Locale.ROOT)
        return when {
            m.contains("opus") || c.contains("opus") -> "Opus"
            m.contains("flac") || c.contains("flac") -> "FLAC (Lossless)"
            m.contains("alac") || c.contains("alac") -> "ALAC (Lossless)"
            m == "audio/mpeg" || m.contains("mp3") -> "MP3 (MPEG Layer III)"
            m.contains("mp4a") || m.contains("aac") || c.startsWith("mp4a") -> when {
                c.contains("mp4a.40.29") || aacProfile == 29 -> "MPEG AAC (HE-AAC v2)"
                c.contains("mp4a.40.5") || aacProfile == 5 -> "MPEG AAC (HE-AAC)"
                c.contains("mp4a.40.2") || aacProfile == 2 -> "MPEG AAC (LC)"
                else -> "MPEG AAC"
            }
            m.contains("vorbis") || c.contains("vorbis") -> "Vorbis"
            m.contains("eac3") -> "Dolby Digital Plus (E-AC-3)"
            m.contains("ac3") -> "Dolby Digital (AC-3)"
            m.contains("raw") || m.contains("pcm") -> "PCM (Uncompressed)"
            !codecs.isNullOrBlank() -> codecs
            !mime.isNullOrBlank() -> mime
            else -> null
        }
    }

    private fun formatVideoContainerLabel(ext: String?, mime: String?, isVideo: Boolean): String? {
        val e = ext?.trim()?.lowercase(Locale.ROOT)
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        return when {
            e == "webm" || m.contains("webm") -> "WebM"
            e == "mp4" || e == "m4v" || (isVideo && m.contains("mp4")) -> "MP4"
            e == "m4a" || (!isVideo && m.contains("mp4")) -> "MP4 / M4A"
            e == "mkv" || (isVideo && m.contains("matroska")) -> "Matroska (MKV)"
            e == "mka" || (!isVideo && m.contains("matroska")) -> "Matroska (MKA)"
            e == "opus" -> "Ogg / Opus"
            e == "ogg" || m.contains("ogg") -> "Ogg"
            e == "flac" || m.contains("flac") -> "FLAC"
            e == "mp3" || m == "audio/mpeg" -> "MP3"
            e == "wav" || m.contains("wav") -> "WAV (RIFF)"
            e == "mov" || m.contains("quicktime") -> "QuickTime (MOV)"
            e == "ts" || m.contains("mp2t") -> "MPEG-TS"
            !e.isNullOrBlank() -> e.uppercase(Locale.ROOT)
            !mime.isNullOrBlank() -> mime
            else -> null
        }
    }

    private fun formatSubtitleCodecLabel(mime: String?): String? {
        val m = mime.orEmpty().lowercase(Locale.ROOT)
        return when {
            m.contains("subrip") || m.contains("srt") -> "SRT"
            m.contains("vtt") -> "WebVTT"
            m.contains("ssa") || m.contains("ass") -> "ASS/SSA"
            m.contains("ttml") -> "TTML"
            m.contains("cea-608") -> "CEA-608"
            m.contains("cea-708") -> "CEA-708"
            m.contains("pgs") -> "PGS"
            m.contains("vobsub") -> "VobSub"
            m.contains("tx3g") -> "Timed Text (tx3g)"
            else -> null
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun formatMedia3ColorInfo(info: ColorInfo?): String? {
        if (info == null) return null
        val std = when (info.colorSpace) {
            C.COLOR_SPACE_BT709 -> "BT.709"
            C.COLOR_SPACE_BT2020 -> "BT.2020"
            C.COLOR_SPACE_BT601 -> "BT.601"
            else -> null
        }
        val tr = when (info.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            C.COLOR_TRANSFER_HLG -> "HLG"
            C.COLOR_TRANSFER_SDR -> "SDR"
            C.COLOR_TRANSFER_SRGB -> "sRGB"
            else -> null
        }
        val rng = when (info.colorRange) {
            C.COLOR_RANGE_FULL -> "Full"
            C.COLOR_RANGE_LIMITED -> "Limited"
            else -> null
        }
        val depth = info.lumaBitdepth.takeIf { it in listOf(8, 10, 12) }?.let { "$it-bit" }
        return listOfNotNull(std, tr, rng, depth).joinToString(" · ").takeIf { it.isNotBlank() }
    }

    private fun formatPlatformColorInfo(standard: Int, transfer: Int, range: Int): String? {
        val std = when (standard) {
            MediaFormat.COLOR_STANDARD_BT709 -> "BT.709"
            MediaFormat.COLOR_STANDARD_BT2020 -> "BT.2020"
            MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC -> "BT.601"
            else -> null
        }
        val tr = when (transfer) {
            MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> "SDR"
            else -> null
        }
        val rng = when (range) {
            MediaFormat.COLOR_RANGE_FULL -> "Full"
            MediaFormat.COLOR_RANGE_LIMITED -> "Limited"
            else -> null
        }
        return listOfNotNull(std, tr, rng).joinToString(" · ").takeIf { it.isNotBlank() }
    }

    private fun formatBitrateBps(bps: Int): String {
        val kbps = bps / 1000.0
        return if (kbps >= 1000.0) {
            String.format(Locale.US, "%.2f Mbps", kbps / 1000.0)
        } else {
            "${kbps.roundToInt()} kbps"
        }
    }

    private fun formatSampleRate(hz: Int): String? {
        if (hz <= 0) return null
        return if (hz % 1000 == 0) "${hz / 1000} kHz"
        else String.format(Locale.US, "%.1f kHz", hz / 1000.0)
    }

    private fun formatChannelLayout(channels: Int): String? = when (channels) {
        1 -> "Mono (1.0)"
        2 -> "Stereo (2.0)"
        6 -> "5.1 Surround"
        8 -> "7.1 Surround"
        else -> if (channels > 0) "$channels channels" else null
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun formatPcmBitDepth(encoding: Int): String? = when (encoding) {
        C.ENCODING_PCM_8BIT -> "8-bit"
        C.ENCODING_PCM_16BIT -> "16-bit"
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "24-bit"
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "32-bit"
        C.ENCODING_PCM_FLOAT -> "32-bit float"
        else -> null
    }

    private fun formatLanguageCode(lang: String?): String? {
        val clean = lang?.trim()?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) } ?: return null
        return runCatching {
            Locale.forLanguageTag(clean).getDisplayName(Locale.getDefault()).replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
        }.getOrDefault(clean)
    }

    private fun formatPreciseFileSize(bytes: Long): String? {
        if (bytes <= 0L) return null
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    private fun formatDateLabel(epochMs: Long): String? = runCatching {
        SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(epochMs))
    }.getOrNull()

    private fun firstPositive(vararg values: Int): Int = values.firstOrNull { it > 0 } ?: 0

    private fun MediaFormat.optInt(key: String): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(0) else 0

    private fun MediaFormat.optLong(key: String): Long =
        if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(0L) else 0L

    private fun MediaFormat.optString(key: String): String? =
        if (containsKey(key)) runCatching { getString(key) }.getOrNull() else null

    private fun MediaFormat.optFloatOrInt(key: String): Double? {
        if (!containsKey(key)) return null
        runCatching { getFloat(key).toDouble() }.getOrNull()?.takeIf { it > 0.0 }?.let { return it }
        runCatching { getInteger(key).toDouble() }.getOrNull()?.takeIf { it > 0.0 }?.let { return it }
        return null
    }
}
