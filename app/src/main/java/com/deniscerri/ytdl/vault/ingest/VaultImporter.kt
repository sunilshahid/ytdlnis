package com.deniscerri.ytdl.vault.ingest

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.playback.LikedStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.util.FrameExtractor
import com.deniscerri.ytdl.vault.VaultItemMeta
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultFileCipher
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Handles both ingestion paths into the Private Vault:
 * - **Flow A (`ingestStagedDownload`):** Encrypts a finished `vault_tmp/{jobUuid}/` download into
 *   `noBackupFilesDir/vault/items/{uuid}.*` using an RSA-OAEP sealed per-item seed (works even when
 *   the vault is locked).
 * - **Flow B (`moveVideoToVault`):** Streams an existing local video file or SAF `content://` URI
 *   into the unlocked vault, verifies chunk 0 + header MAC, attempts deterministic source deletion
 *   (including Android 10+ OS confirmation sheets), and purges all YTDLnis/MediaStore references.
 */
object VaultImporter {

    data class MoveSourceRequest(
        val title: String,
        val filePath: String? = null,
        val contentUri: Uri? = null,
        val originalFileName: String? = null,
        val mimeType: String? = null,
        val durationMs: Long = 0L,
        val sizeBytes: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
        val playbackMediaId: String? = null,
        val historyId: Long? = null
    )

    data class PendingTraceCleanup(
        val uuid: String,
        val filePath: String?,
        val contentUri: Uri?,
        val playbackMediaId: String?,
        val historyId: Long?,
        val fileLength: Long = -1L,
        val fileLastModified: Long = -1L,
        val historyUrl: String? = null,
        val historyThumbUrl: String? = null,
        val historyTitle: String? = null
    )

    sealed class MoveOutcome {
        data class MovedAndDeleted(val uuid: String, val title: String) : MoveOutcome()
        data class RequiresOsDeletePermission(
            val uuid: String,
            val title: String,
            val intentSender: IntentSender,
            val cleanupToken: PendingTraceCleanup
        ) : MoveOutcome()

        data class ImportedNeedsManualDelete(
            val uuid: String,
            val title: String,
            val cleanupToken: PendingTraceCleanup,
            val reason: String
        ) : MoveOutcome()
    }

    /**
     * Flow A: seals a finished yt-dlp download from [jobTempDir] into `vault/items/`.
     * Caller must wipe [jobTempDir] in `finally`.
     */
    suspend fun ingestStagedDownload(
        context: Context,
        sourceFile: File,
        jobTempDir: File,
        preferredTitle: String,
        sourceUrl: String,
        durationFallbackMs: Long = 0L,
        originalFileName: String = "",
        originalDir: String = "",
        fromDownloadHistory: Boolean = false,
        author: String = "",
        website: String = "",
        thumbUrl: String = "",
        durationText: String = "",
        formatJson: String = "",
        downloadId: Long = 0L
    ): String = withContext(Dispatchers.IO) {
        val startWipeGen = VaultStorage.wipeGeneration.get()
        val envelope = VaultRepository.loadEnvelopeOrNull(context)
            ?: throw IllegalStateException("Vault is not initialized")
        if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() <= 0L) {
            throw IOException("Staged download missing or empty")
        }

        val uuid = UUID.randomUUID().toString()
        val itemsDir = VaultStorage.itemsDir(context, decoy = false)
        val itemSeed = VaultCryptoPrimitives.randomBytes(32)
        val extracted = VaultMediaExtractor.extractFromFile(context, sourceFile, jobTempDir)

        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        val metaFile = VaultStorage.metaFile(itemsDir, uuid)
        val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
        val wrapFile = VaultStorage.wrappedKeyFile(itemsDir, uuid)

        try {
            val length = sourceFile.length()
            sourceFile.inputStream().buffered(64 * 1024).use { input ->
                VaultFileCipher.encryptStream(
                    input = input,
                    plaintextLength = length,
                    outputFile = videoFile,
                    rootKey = itemSeed,
                    uuid = uuid,
                    cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                    isCancelled = { VaultStorage.wipeGeneration.get() != startWipeGen }
                )
            }
            VaultFileCipher.verifyFirstChunkAndHeader(videoFile, itemSeed, uuid)

            val resolvedTitle = preferredTitle.trim()
                .ifEmpty { extracted.embeddedTitle.orEmpty().trim() }
                .ifEmpty { sourceFile.nameWithoutExtension.ifEmpty { "Private Video" } }

            val resolvedFileName = originalFileName.trim().ifEmpty { sourceFile.name }
            val meta = VaultItemMeta(
                id = uuid,
                title = resolvedTitle,
                originalFileName = resolvedFileName,
                durationMs = if (extracted.durationMs > 0L) extracted.durationMs else durationFallbackMs,
                filesizeBytes = length,
                width = extracted.width,
                height = extracted.height,
                mimeType = extracted.mimeType ?: inferMimeType(sourceFile.name),
                dateAddedMs = System.currentTimeMillis(),
                sourceUrl = sourceUrl,
                cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                originalFilePath = "",
                originalDir = originalDir,
                fromDownloadHistory = fromDownloadHistory,
                author = author,
                website = website,
                thumbUrl = thumbUrl,
                durationText = durationText,
                formatJson = formatJson,
                historyTimeSec = System.currentTimeMillis() / 1000L,
                downloadId = downloadId
            )
            val metaBytes = meta.toJsonString().toByteArray(StandardCharsets.UTF_8)
            try {
                VaultSidecarCrypto.writeEncryptedFile(
                    targetFile = metaFile,
                    rootKey = itemSeed,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_META,
                    plaintext = metaBytes
                )
            } finally {
                metaBytes.fill(0)
            }

            val thumbWebp = extracted.thumbnailWebp
            if (thumbWebp != null) {
                VaultSidecarCrypto.writeEncryptedFile(
                    targetFile = thumbFile,
                    rootKey = itemSeed,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_THUMB,
                    plaintext = thumbWebp
                )
            } else {
                VaultStorage.writeChaffThumb(itemsDir, uuid)
            }

            if (VaultStorage.wipeGeneration.get() != startWipeGen) {
                throw IOException("Vault wiped during ingest")
            }

            val publicKeyDer = VaultCryptoPrimitives.decodeBase64(envelope.ingestPublicKeyB64)
            val sealed = VaultIngestSeal.sealSecret(
                publicKeyDer = publicKeyDer,
                secretBytes = itemSeed,
                contextLabel = VaultIngestSeal.contextLabel("wrap", uuid)
            )
            val tmpWrap = File(itemsDir, "${wrapFile.name}.${UUID.randomUUID()}.writing")
            try {
                FileOutputStream(tmpWrap).use { fos ->
                    fos.write(sealed)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (VaultStorage.wipeGeneration.get() != startWipeGen) {
                    throw IOException("Vault wiped during ingest")
                }
                if (!tmpWrap.renameTo(wrapFile)) {
                    throw IOException("Failed to write sealed vault item key")
                }
            } catch (t: Throwable) {
                VaultStorage.overwriteAndDelete(tmpWrap)
                throw t
            }
            VaultStorage.normalizeTimestamp(wrapFile)
            VaultStorage.normalizeTimestamp(itemsDir)

            VaultRepository.reconcilePendingIfUnlocked(context)
            uuid
        } catch (t: Throwable) {
            VaultStorage.shredHeadAndDelete(videoFile)
            VaultStorage.overwriteAndDelete(metaFile)
            VaultStorage.overwriteAndDelete(thumbFile)
            VaultStorage.overwriteAndDelete(wrapFile)
            throw t
        } finally {
            itemSeed.fill(0)
            extracted.thumbnailWebp?.fill(0)
        }
    }

    /**
     * Flow B: streams an unlocked vault import from a local file or SAF/MediaStore [Uri], verifies
     * the encrypted container, attempts to delete the plaintext original, and removes YTDLnis traces.
     */
    suspend fun moveVideoToVault(
        context: Context,
        request: MoveSourceRequest,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null
    ): MoveOutcome = withContext(Dispatchers.IO) {
        val session = VaultSessionManager.snapshotOrNull()
            ?: throw IllegalStateException("Vault is locked")
        val dek = session.dek
        val decoy = session.isDecoy
        val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
        val uuid = UUID.randomUUID().toString()
        val itemSeed = VaultCryptoPrimitives.randomBytes(32)
        val jobTempDir = VaultStorage.tempDirForJob(context, "import_$uuid")

        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        val metaFile = VaultStorage.metaFile(itemsDir, uuid)
        val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
        val itemKeyFile = VaultStorage.itemKeyFile(itemsDir, uuid)
        var extracted: VaultMediaExtractor.ExtractedMetadata? = null

        try {
            session.cancelOnLock()
            val resolvedFilePath = request.filePath?.takeIf { it.isNotBlank() }
                ?: request.contentUri?.let { resolveLocalFilePath(context, it) }
            val localFile = resolvedFilePath?.let(::File)?.takeIf { it.exists() && it.isFile && it.canRead() }
            val sourceLengthBeforeDelete = localFile?.length() ?: -1L
            val sourceLastModifiedBeforeDelete = localFile?.lastModified() ?: -1L
            val sourceUri = request.contentUri

            val matchedHistory = lookupHistoryItem(context, request.historyId, resolvedFilePath)

            var tempCopy: File? = null
            var effectiveFile: File?
            val displayName: String
            var plaintextLength: Long

            if (localFile != null) {
                effectiveFile = localFile
                displayName = request.originalFileName?.takeIf { it.isNotBlank() } ?: localFile.name
                plaintextLength = localFile.length()
                extracted = VaultMediaExtractor.extractFromFile(context, localFile, jobTempDir)
            } else if (sourceUri != null) {
                val probed = queryUriDisplayNameAndSize(context, sourceUri)
                displayName = request.originalFileName?.takeIf { it.isNotBlank() }
                    ?: probed.first?.takeIf { it.isNotBlank() }
                    ?: "video_${System.currentTimeMillis()}.mp4"
                val knownSize = probed.second.takeIf { it > 0L }
                    ?: runCatching {
                        context.contentResolver.openAssetFileDescriptor(sourceUri, "r")?.use { it.length }
                    }.getOrNull()?.takeIf { it > 0L }

                if (knownSize != null) {
                    effectiveFile = null
                    plaintextLength = knownSize
                    extracted = VaultMediaExtractor.extractFromUri(context, sourceUri)
                } else {
                    // Provider with unknown or 0 reported size: stage into backup-excluded temp dir first.
                    val staged = stageUriToTempFile(context, sourceUri, jobTempDir, onProgress)
                    tempCopy = staged
                    effectiveFile = staged
                    plaintextLength = staged.length()
                    extracted = VaultMediaExtractor.extractFromFile(context, staged, jobTempDir)
                }
            } else {
                throw IOException("No readable source file or URI provided")
            }

            if (plaintextLength <= 0L) {
                throw IOException("Selected video file is empty")
            }

            val isLockedCancel = { !session.isActive() }
            if (effectiveFile != null) {
                effectiveFile.inputStream().buffered(64 * 1024).use { input ->
                    VaultFileCipher.encryptStream(
                        input = input,
                        plaintextLength = plaintextLength,
                        outputFile = videoFile,
                        rootKey = itemSeed,
                        uuid = uuid,
                        cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                        onProgress = onProgress,
                        isCancelled = isLockedCancel
                    )
                }
            } else {
                val uriToRead = sourceUri!!
                try {
                    context.contentResolver.openInputStream(uriToRead)?.buffered(64 * 1024)?.use { input ->
                        VaultFileCipher.encryptStream(
                            input = input,
                            plaintextLength = plaintextLength,
                            outputFile = videoFile,
                            rootKey = itemSeed,
                            uuid = uuid,
                            cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                            onProgress = onProgress,
                            isCancelled = isLockedCancel
                        )
                    } ?: throw IOException("Unable to read selected video")
                } catch (_: IOException) {
                    if (!session.isActive()) {
                        throw IOException("Vault locked during import")
                    }
                    // Fallback if provider's reported OpenableColumns.SIZE differed from actual stream EOF.
                    VaultStorage.shredHeadAndDelete(videoFile)
                    val staged = stageUriToTempFile(context, uriToRead, jobTempDir, onProgress)
                    tempCopy = staged
                    effectiveFile = staged
                    plaintextLength = staged.length()
                    if (plaintextLength <= 0L) throw IOException("Selected video file is empty")
                    val prevExtracted = extracted
                    if (prevExtracted.thumbnailWebp == null || prevExtracted.durationMs <= 0L) {
                        prevExtracted.thumbnailWebp?.fill(0)
                        extracted = VaultMediaExtractor.extractFromFile(context, staged, jobTempDir)
                    }
                    staged.inputStream().buffered(64 * 1024).use { input ->
                        VaultFileCipher.encryptStream(
                            input = input,
                            plaintextLength = plaintextLength,
                            outputFile = videoFile,
                            rootKey = itemSeed,
                            uuid = uuid,
                            cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                            onProgress = onProgress,
                            isCancelled = isLockedCancel
                        )
                    }
                }
            }

            VaultFileCipher.verifyFirstChunkAndHeader(videoFile, itemSeed, uuid)
            val metaExtracted = extracted

            val resolvedTitle = request.title.trim()
                .ifEmpty { matchedHistory?.title?.trim().orEmpty() }
                .ifEmpty { metaExtracted.embeddedTitle.orEmpty().trim() }
                .ifEmpty { File(displayName).nameWithoutExtension.ifEmpty { "Private Video" } }

            val originalPathValue = resolvedFilePath.orEmpty()
            val originalDirValue = originalPathValue
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { File(it).parent }.getOrNull() }
                .orEmpty()

            val meta = VaultItemMeta(
                id = uuid,
                title = resolvedTitle,
                originalFileName = displayName,
                durationMs = when {
                    metaExtracted.durationMs > 0L -> metaExtracted.durationMs
                    request.durationMs > 0L -> request.durationMs
                    else -> 0L
                },
                filesizeBytes = plaintextLength,
                width = if (metaExtracted.width > 0) metaExtracted.width else request.width,
                height = if (metaExtracted.height > 0) metaExtracted.height else request.height,
                mimeType = request.mimeType?.takeIf { it.isNotBlank() }
                    ?: metaExtracted.mimeType
                    ?: inferMimeType(displayName),
                dateAddedMs = System.currentTimeMillis(),
                sourceUrl = matchedHistory?.url.orEmpty(),
                cipherVersion = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
                originalFilePath = originalPathValue,
                originalDir = originalDirValue,
                fromDownloadHistory = matchedHistory != null,
                author = matchedHistory?.author.orEmpty(),
                website = matchedHistory?.website.orEmpty(),
                thumbUrl = matchedHistory?.thumb.orEmpty(),
                durationText = matchedHistory?.duration.orEmpty(),
                formatJson = matchedHistory?.let { runCatching { Gson().toJson(it.format) }.getOrDefault("") }.orEmpty(),
                historyTimeSec = matchedHistory?.time ?: 0L,
                downloadId = matchedHistory?.downloadId ?: 0L
            )

            if (!session.isActive()) throw IOException("Expired import session")
            // Wrap per-item random seed under active session DEK so every Flow B item (real or decoy)
            // has identical sidecars to Flow A & chaff bundles and can be cryptographically shredded on delete.
            VaultSidecarCrypto.writeEncryptedFile(
                targetFile = itemKeyFile,
                rootKey = dek,
                itemId = uuid,
                purpose = VaultSidecarCrypto.PURPOSE_ITEM_KEY,
                plaintext = itemSeed
            )

            val metaBytes = meta.toJsonString().toByteArray(StandardCharsets.UTF_8)
            try {
                VaultSidecarCrypto.writeEncryptedFile(
                    targetFile = metaFile,
                    rootKey = itemSeed,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_META,
                    plaintext = metaBytes
                )
            } finally {
                metaBytes.fill(0)
            }

            val thumbWebp = metaExtracted.thumbnailWebp
            if (thumbWebp != null) {
                VaultSidecarCrypto.writeEncryptedFile(
                    targetFile = thumbFile,
                    rootKey = itemSeed,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_THUMB,
                    plaintext = thumbWebp
                )
            } else {
                VaultStorage.writeChaffThumb(itemsDir, uuid)
            }

            // Scrub the staged plaintext copy from vault_tmp before removing it.
            tempCopy?.let { VaultStorage.overwriteAndDelete(it) }

            val cleanupToken = PendingTraceCleanup(
                uuid = uuid,
                filePath = resolvedFilePath,
                contentUri = request.contentUri,
                playbackMediaId = request.playbackMediaId,
                historyId = request.historyId ?: matchedHistory?.id,
                fileLength = sourceLengthBeforeDelete,
                fileLastModified = sourceLastModifiedBeforeDelete,
                historyUrl = matchedHistory?.url,
                historyThumbUrl = matchedHistory?.thumb,
                historyTitle = matchedHistory?.title
            )

            if (!session.isActive()) throw IOException("Expired import session")
            when (val deleteResult = attemptSourceDeletion(context, resolvedFilePath, request.contentUri)) {
                is SourceDeleteResult.Deleted -> {
                    cleanupTraces(context, cleanupToken)
                    MoveOutcome.MovedAndDeleted(uuid, resolvedTitle)
                }
                is SourceDeleteResult.NeedsPermission -> {
                    MoveOutcome.RequiresOsDeletePermission(
                        uuid = uuid,
                        title = resolvedTitle,
                        intentSender = deleteResult.intentSender,
                        cleanupToken = cleanupToken
                    )
                }
                is SourceDeleteResult.NotDeleted -> {
                    MoveOutcome.ImportedNeedsManualDelete(
                        uuid = uuid,
                        title = resolvedTitle,
                        cleanupToken = cleanupToken,
                        reason = deleteResult.reason
                    )
                }
            }
        } catch (t: Throwable) {
            VaultStorage.shredHeadAndDelete(videoFile)
            VaultStorage.overwriteAndDelete(metaFile)
            VaultStorage.overwriteAndDelete(thumbFile)
            VaultStorage.overwriteAndDelete(itemKeyFile)
            throw t
        } finally {
            extracted?.thumbnailWebp?.fill(0)
            itemSeed.fill(0)
            session.close()
            VaultStorage.releaseTempDirForJob(context, "import_$uuid")
        }
    }

    /**
     * Purges YTDLnis's History row, PlaybackHistory row, LikedStore entry, active PlaybackController
     * queue items, FTS media search index, scrub thumbnail strips, artwork caches, FrameExtractor
     * cache thumbnail, pre-download traces, and refreshes MediaStore after the plaintext source
     * file has been deleted.
     */
    suspend fun cleanupTraces(context: Context, token: PendingTraceCleanup) = withContext(Dispatchers.IO) {
        val db = DBManager.getInstance(context)
        val path = token.filePath?.takeIf { it.isNotBlank() }
        val uriString = token.contentUri?.toString()

        if (path != null) {
            FrameExtractor.deleteCachedFor(context, path, secureOverwrite = true)
            if (token.fileLength >= 0L && token.fileLastModified >= 0L) {
                shredScrubThumbsFor(context, path, token.fileLength, token.fileLastModified)
            }
            runCatching { PlaybackArtworkLoader.evict(context, path) }
            runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
        }
        if (uriString != null) {
            runCatching { PlaybackArtworkLoader.evict(context, uriString) }
        }

        val mediaIds = buildSet {
            token.playbackMediaId?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (path != null) {
                add("local:$path")
            }
            if (uriString != null) {
                add(uriString)
            }
        }
        val pathsOrUris = buildSet {
            if (path != null) {
                add(path)
                add(Uri.fromFile(File(path)).toString())
            }
            if (uriString != null) add(uriString)
        }

        // Shred any DeviceThumbnailLoader / PlaybackArtworkLoader WebP files in cacheDir/art_thumbs/
        shredArtThumbs(context, mediaIds, pathsOrUris, token.historyThumbUrl)

        PlaybackController.removeByMediaIdsOrPaths(mediaIds, pathsOrUris)

        LikedStore.init(context)
        LikedStore.all()
            .filter { it.mediaId in mediaIds || (!it.localUri.isNullOrBlank() && it.localUri in pathsOrUris) }
            .forEach { LikedStore.remove(it.mediaId) }

        mediaIds.forEach { db.playbackHistoryDao.delete(it) }
        pathsOrUris.forEach { db.playbackHistoryDao.deleteByLocalUri(it) }

        // Purge media_search_index (and FTS triggers) so moved titles/paths vanish from Play search
        if (token.historyId != null) {
            runCatching { db.mediaSearchDao.deleteByHistoryId(token.historyId) }
        }
        runCatching {
            db.mediaSearchDao.deleteByMediaIdsOrPath(
                mediaIds = if (mediaIds.isEmpty()) listOf("") else mediaIds.toList(),
                filePath = path.orEmpty()
            )
        }

        if (token.historyId != null) {
            val h = db.historyDao.getHistoryItem(token.historyId)
            if (h != null) {
                removePathFromHistoryItem(db, h, path)
            }
        }
        if (path != null) {
            db.historyDao.getAllHistoryList()
                .filter { item -> item.downloadPath.any { it == path } }
                .forEach { item -> removePathFromHistoryItem(db, item, path) }
        }

        if (!token.historyUrl.isNullOrBlank() || !token.historyThumbUrl.isNullOrBlank() || !token.historyTitle.isNullOrBlank()) {
            VaultTraceScrubber.scrubForHistoryItem(
                context = context,
                url = token.historyUrl,
                thumbUrl = token.historyThumbUrl,
                title = token.historyTitle
            )
        }

        runCatching {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
        }
    }

    private fun shredScrubThumbsFor(
        context: Context,
        path: String,
        length: Long,
        lastModified: Long
    ) {
        runCatching {
            val absPath = File(path).absolutePath
            val raw = "$absPath|$length|$lastModified|480-kf"
            val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
            val hex = digest.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            val dir = File(File(context.cacheDir, "scrub_thumbs"), hex)
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { child ->
                    if (child.isFile) VaultStorage.overwriteAndDelete(child)
                }
                dir.delete()
            }
        }
    }

    private fun shredArtThumbs(
        context: Context,
        mediaIds: Set<String>,
        pathsOrUris: Set<String>,
        historyThumbUrl: String?
    ) {
        runCatching {
            val artDir = File(context.cacheDir, "art_thumbs")
            if (!artDir.exists() || !artDir.isDirectory) return
            // DeviceThumbnailLoader keys: sanitized mediaId -> "<safe>.webp"
            for (id in mediaIds) {
                val safe = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val f = File(artDir, "$safe.webp")
                if (f.exists()) VaultStorage.overwriteAndDelete(f)
            }
            // PlaybackArtworkLoader keys: MD5(sourceKey) -> "<hex>.webp"
            val md5 = MessageDigest.getInstance("MD5")
            val artKeys = buildSet {
                addAll(pathsOrUris)
                historyThumbUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            for (key in artKeys) {
                val hex = md5.digest(key.toByteArray(StandardCharsets.UTF_8))
                    .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                val f = File(artDir, "$hex.webp")
                if (f.exists()) VaultStorage.overwriteAndDelete(f)
            }
        }
    }

    private suspend fun removePathFromHistoryItem(
        db: DBManager,
        item: com.deniscerri.ytdl.database.models.HistoryItem,
        path: String?
    ) {
        if (path == null || item.downloadPath.size <= 1) {
            db.historyDao.delete(item.id)
            return
        }
        val remaining = item.downloadPath.filterNot { it == path }
        if (remaining.isEmpty()) {
            db.historyDao.delete(item.id)
        } else {
            db.historyDao.update(item.copy(downloadPath = remaining))
        }
    }

    private sealed class SourceDeleteResult {
        object Deleted : SourceDeleteResult()
        data class NeedsPermission(val intentSender: IntentSender) : SourceDeleteResult()
        data class NotDeleted(val reason: String) : SourceDeleteResult()
    }

    private fun attemptSourceDeletion(
        context: Context,
        filePath: String?,
        providedUri: Uri?
    ): SourceDeleteResult {
        val localFile = filePath?.let(::File)
        if (localFile != null && !localFile.exists() && providedUri == null) {
            return SourceDeleteResult.Deleted
        }

        // Prefer the OS-mediated delete flow (ContentResolver.delete / createDeleteRequest
        // confirmation sheet) for MediaStore-backed files; direct File.delete() is only a last
        // resort for non-MediaStore paths or legacy-storage devices where the OS flow is
        // unavailable.
        val mediaUri = providedUri?.takeIf { isMediaStoreUri(it) }
            ?: filePath?.let { findMediaStoreVideoUri(context, it) }

        if (mediaUri != null) {
            try {
                val deletedRows = context.contentResolver.delete(mediaUri, null, null)
                if (deletedRows > 0 && (localFile == null || !localFile.exists())) {
                    return SourceDeleteResult.Deleted
                }
            } catch (sec: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                    return SourceDeleteResult.NeedsPermission(sec.userAction.actionIntent.intentSender)
                }
            } catch (_: Throwable) {
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val pendingIntent = runCatching {
                    MediaStore.createDeleteRequest(context.contentResolver, listOf(mediaUri))
                }.getOrNull()
                if (pendingIntent != null) {
                    return SourceDeleteResult.NeedsPermission(pendingIntent.intentSender)
                }
            }

            // OS flow unavailable or failed without a confirmation sheet (e.g. legacy storage
            // where the app still holds write permission). Fall back to direct removal — the
            // plaintext contents are overwritten first since this deletion proceeds without
            // further user interaction. For MediaStore-backed items never overwrite before the
            // OS confirmation (the user may cancel the sheet).
            if (localFile != null && localFile.exists()) {
                VaultStorage.overwriteAndDelete(localFile)
                if (!localFile.exists()) {
                    runCatching { context.contentResolver.delete(mediaUri, null, null) }
                    return SourceDeleteResult.Deleted
                }
            }
        } else if (localFile != null && localFile.exists()) {
            // Not MediaStore-backed: scrub the plaintext before removing the file.
            VaultStorage.overwriteAndDelete(localFile)
            if (!localFile.exists()) return SourceDeleteResult.Deleted
        }

        if (providedUri != null && DocumentsContract.isDocumentUri(context, providedUri)) {
            val docDeleted = runCatching {
                DocumentsContract.deleteDocument(context.contentResolver, providedUri)
            }.getOrDefault(false)
            if (docDeleted) return SourceDeleteResult.Deleted
            return SourceDeleteResult.NotDeleted(
                "This file provider did not grant delete permission for the original copy."
            )
        }

        if (localFile != null && !localFile.exists()) {
            return SourceDeleteResult.Deleted
        }

        return SourceDeleteResult.NotDeleted(
            "Android storage permissions prevented automatic deletion of the original copy."
        )
    }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

    private fun findMediaStoreVideoUri(context: Context, filePath: String): Uri? {
        return runCatching {
            val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.Video.Media._ID)
            val selection = "${MediaStore.Video.Media.DATA} = ?"
            context.contentResolver.query(collection, projection, selection, arrayOf(filePath), null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        ContentUris.withAppendedId(collection, id)
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    fun queryUriDisplayName(context: Context, uri: Uri): String? =
        queryUriDisplayNameAndSize(context, uri).first?.takeIf { it.isNotBlank() }

    private fun lookupHistoryItem(
        context: Context,
        historyId: Long?,
        resolvedFilePath: String?
    ): HistoryItem? = runCatching {
        val dao = DBManager.getInstance(context).historyDao
        if (historyId != null && historyId > 0L) {
            dao.getHistoryItem(historyId)?.let { return@runCatching it }
        }
        if (!resolvedFilePath.isNullOrBlank()) {
            val normalized = File(resolvedFilePath).absolutePath
            dao.getAllHistoryList().firstOrNull { item ->
                item.downloadPath.any { path ->
                    !path.startsWith("content://") && File(path).absolutePath.equals(normalized, ignoreCase = true)
                }
            }
        } else {
            null
        }
    }.getOrNull()

    private fun stageUriToTempFile(
        context: Context,
        sourceUri: Uri,
        jobTempDir: File,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)?
    ): File {
        val staged = File(jobTempDir, "saf_staged.bin")
        staged.delete()
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(staged).use { out ->
                val buf = ByteArray(64 * 1024)
                var copied = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        out.write(buf, 0, read)
                        copied += read
                        onProgress?.invoke(copied, -1L)
                    }
                }
                out.flush()
            }
        } ?: throw IOException("Unable to open selected video")
        return staged
    }

    /**
     * Best-effort resolution of a filesystem path from a SAF or MediaStore URI so we know the
     * exact original folder/path for moving, trace cleanup, and restoring back on Decrypt.
     */
    private fun resolveLocalFilePath(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") {
            val p = uri.path
            if (!p.isNullOrBlank() && File(p).let { it.exists() && it.isFile }) return p
        }
        if (uri.scheme != "content") return null

        if (DocumentsContract.isDocumentUri(context, uri)) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val colonIdx = docId.indexOf(':')
                    if (colonIdx > 0) {
                        val volume = docId.substring(0, colonIdx)
                        val relPath = docId.substring(colonIdx + 1).trimStart('/')
                        if (volume.equals("primary", ignoreCase = true)) {
                            @Suppress("DEPRECATION")
                            val candidate = File(Environment.getExternalStorageDirectory(), relPath).absolutePath
                            if (File(candidate).let { it.exists() && it.isFile }) return candidate
                        }
                    }
                }
                "com.android.providers.media.documents" -> {
                    val colonIdx = docId.indexOf(':')
                    if (colonIdx > 0 && docId.substring(0, colonIdx) == "video") {
                        val id = docId.substring(colonIdx + 1).toLongOrNull()
                        if (id != null) {
                            val mediaUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                            queryMediaDataColumn(context, mediaUri)?.let { return it }
                        }
                    }
                }
                "com.android.providers.downloads.documents" -> {
                    if (docId.startsWith("raw:")) {
                        val raw = docId.removePrefix("raw:")
                        if (File(raw).let { it.exists() && it.isFile }) return raw
                    }
                    val numId = docId.toLongOrNull()
                    if (numId != null) {
                        val dlUri = ContentUris.withAppendedId(Uri.parse("content://downloads/public_downloads"), numId)
                        queryMediaDataColumn(context, dlUri)?.let { return it }
                    }
                }
            }
        }
        return queryMediaDataColumn(context, uri)
    }

    @Suppress("DEPRECATION")
    private fun queryMediaDataColumn(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATA),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (idx >= 0) {
                    val path = cursor.getString(idx)
                    if (!path.isNullOrBlank() && File(path).let { it.exists() && it.isFile }) path else null
                } else null
            } else null
        }
    }.getOrNull()

    private fun queryUriDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun inferMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "3gp" -> "video/3gpp"
            else -> "video/*"
        }
    }
}
