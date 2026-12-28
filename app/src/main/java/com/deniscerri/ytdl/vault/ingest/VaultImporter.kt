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
import com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
import com.deniscerri.ytdl.vault.crypto.VaultFileCipher
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Handles both ingestion paths into the Private Vault:
 * - **Flow A:** Streams media directly into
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
        val historyTitle: String? = null,
        val admittedWipeGen: Long = -1L,
    )

    internal data class SerializedTraceCleanup(
        val uuid: String,
        val filePath: String? = null,
        val contentUriString: String? = null,
        val playbackMediaId: String? = null,
        val historyId: Long? = null,
        val fileLength: Long = -1L,
        val fileLastModified: Long = -1L,
        val historyUrl: String? = null,
        val historyThumbUrl: String? = null,
        val historyTitle: String? = null,
        val schemaVersion: Int = CURRENT_TRACE_SCHEMA,
    ) {
        fun toJsonString(): String = JsonObject().apply {
            addProperty("schemaVersion", schemaVersion)
            addProperty("uuid", uuid)
            filePath?.let { addProperty("filePath", it) }
            contentUriString?.let { addProperty("contentUriString", it) }
            playbackMediaId?.let { addProperty("playbackMediaId", it) }
            historyId?.let { addProperty("historyId", it) }
            addProperty("fileLength", fileLength)
            addProperty("fileLastModified", fileLastModified)
            historyUrl?.let { addProperty("historyUrl", it) }
            historyThumbUrl?.let { addProperty("historyThumbUrl", it) }
            historyTitle?.let { addProperty("historyTitle", it) }
        }.toString()

        fun toPending(): PendingTraceCleanup = PendingTraceCleanup(
            uuid = uuid,
            filePath = filePath,
            contentUri = contentUriString?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() },
            playbackMediaId = playbackMediaId,
            historyId = historyId,
            fileLength = fileLength,
            fileLastModified = fileLastModified,
            historyUrl = historyUrl,
            historyThumbUrl = historyThumbUrl,
            historyTitle = historyTitle,
        )

        companion object {
            const val CURRENT_TRACE_SCHEMA = 1

            fun fromJsonString(raw: String): SerializedTraceCleanup? = runCatching {
                val obj = JsonParser.parseString(raw).asJsonObject
                fun optNullableStr(key: String): String? =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asString
                fun optLong(key: String, def: Long): Long =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asLong ?: def
                fun optNullableLong(key: String): Long? =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asLong
                fun optInt(key: String, def: Int): Int =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asInt ?: def

                val uuid = optNullableStr("uuid")
                if (uuid.isNullOrBlank()) return@runCatching null
                SerializedTraceCleanup(
                    uuid = uuid,
                    filePath = optNullableStr("filePath"),
                    contentUriString = optNullableStr("contentUriString"),
                    playbackMediaId = optNullableStr("playbackMediaId"),
                    historyId = optNullableLong("historyId"),
                    fileLength = optLong("fileLength", -1L),
                    fileLastModified = optLong("fileLastModified", -1L),
                    historyUrl = optNullableStr("historyUrl"),
                    historyThumbUrl = optNullableStr("historyThumbUrl"),
                    historyTitle = optNullableStr("historyTitle"),
                    schemaVersion = optInt("schemaVersion", 1),
                )
            }.getOrNull()

            fun fromPending(token: PendingTraceCleanup): SerializedTraceCleanup = SerializedTraceCleanup(
                uuid = token.uuid,
                filePath = token.filePath,
                contentUriString = token.contentUri?.toString(),
                playbackMediaId = token.playbackMediaId,
                historyId = token.historyId,
                fileLength = token.fileLength,
                fileLastModified = token.fileLastModified,
                historyUrl = token.historyUrl,
                historyThumbUrl = token.historyThumbUrl,
                historyTitle = token.historyTitle,
            )
        }
    }

    private const val TRACE_CLEANUP_PURPOSE = "trace_cleanup"
    private const val TRACE_CLEANUP_SUFFIX = ".trace.enc"
    internal val activeTraceCleanupUuids: MutableSet<String> = ConcurrentHashMap.newKeySet()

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

    /** The producer returns only after the downloader exits successfully. */
    suspend fun ingestStream(
        context: Context,
        produce: ((java.io.InputStream) -> Long) -> Long,
        progress: (Long) -> Unit,
        cancelled: () -> Boolean,
        preferredTitle: String,
        sourceUrl: String,
        durationFallbackMs: () -> Long = { 0L },
        originalFileName: String = "",
        originalFileNameFallback: (() -> String)? = null,
        originalDir: String = "",
        fromDownloadHistory: Boolean = false,
        author: String = "",
        website: String = "",
        thumbUrl: String = "",
        durationText: String = "",
        formatJson: String = "",
        downloadId: Long = 0L,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): String = withContext(Dispatchers.IO) {
        VaultStorage.awaitStartupRecovery(context)
        val startWipeGen = expectedWipeGen
        if (VaultStorage.wipeGeneration.get() != startWipeGen || VaultStorage.hasPendingCleanup(context)) {
            throw IOException("Vault wiped during ingest")
        }
        val envelope = VaultRepository.loadEnvelopeOrNull(context)
            ?: throw IllegalStateException("Vault is not initialized")
        val uuid = UUID.randomUUID().toString()
        val itemsDir = VaultStorage.itemsDir(context, decoy = false, createIfMissing = false)
        val itemSeed = VaultCryptoPrimitives.randomBytes(32)

        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        val metaFile = VaultStorage.metaFile(itemsDir, uuid)
        val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
        val wrapFile = VaultStorage.wrappedKeyFile(itemsDir, uuid)
        var committed = false

        try {
            val txStarted = VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                if (cancelled()) return@withVaultWriteAdmission false
                VaultStorage.itemsDir(context, decoy = false, createIfMissing = true)
                VaultStorage.beginIngestTransaction(itemsDir, uuid)
                true
            } ?: false
            if (!txStarted) throw IOException("Vault wiped during ingest")

            val length = produce { input ->
                VaultFileCipher.encryptStream(
                    input, VaultFileCipher.UNKNOWN_LENGTH, videoFile, itemSeed, uuid,
                    onProgress = { bytes, _ -> progress(bytes) },
                    isCancelled = { cancelled() || VaultStorage.wipeGeneration.get() != startWipeGen },
                    prepareParent = { parent ->
                        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            !cancelled() && (parent.exists() || parent.mkdirs())
                        } == true
                    },
                    commitFile = { tempFile, outputFile ->
                        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            !cancelled() && itemsDir.exists() && tempFile.renameTo(outputFile)
                        } == true
                    },
                ).payloadLength
            }
            if (cancelled() || VaultStorage.wipeGeneration.get() != startWipeGen) throw IOException("Cancelled download")
            VaultFileCipher.verifyFirstChunkAndHeader(videoFile, itemSeed, uuid)

            val effectiveFileName = originalFileNameFallback?.invoke()?.takeIf { it.isNotBlank() }
                ?: originalFileName
            val resolvedTitle = preferredTitle.trim()
                .ifEmpty { File(effectiveFileName).nameWithoutExtension.ifEmpty { "Private Video" } }

            val resolvedFileName = effectiveFileName.trim().ifEmpty { "video.mkv" }
            val meta = VaultItemMeta(
                id = uuid,
                title = resolvedTitle,
                originalFileName = resolvedFileName,
                durationMs = durationFallbackMs(),
                filesizeBytes = length,
                width = 0,
                height = 0,
                mimeType = inferMimeType(resolvedFileName),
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
                val sidecarsOk = VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                    if (cancelled() || !itemsDir.exists()) return@withVaultWriteAdmission false
                    VaultSidecarCrypto.writeEncryptedFile(
                        targetFile = metaFile,
                        rootKey = itemSeed,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META,
                        plaintext = metaBytes
                    )
                    // Only the authenticated gallery will decode a frame.
                    VaultStorage.writeChaffThumb(itemsDir, uuid)
                    true
                } ?: false
                if (!sidecarsOk) throw IOException("Vault wiped during ingest")
            } finally {
                metaBytes.fill(0)
            }

            if (cancelled() || VaultStorage.wipeGeneration.get() != startWipeGen) {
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
                    fos.fd.sync()
                }
                val published = VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                    if (cancelled() || !itemsDir.exists()) return@withVaultWriteAdmission false
                    tmpWrap.renameTo(wrapFile)
                } ?: false
                if (!published) {
                    throw IOException(
                        if (cancelled() || VaultStorage.wipeGeneration.get() != startWipeGen) "Vault wiped during ingest"
                        else "Failed to write sealed vault item key"
                    )
                }
            } catch (t: Throwable) {
                VaultStorage.overwriteAndDelete(tmpWrap)
                throw t
            }
            VaultStorage.normalizeTimestamp(wrapFile)
            VaultStorage.normalizeTimestamp(itemsDir)
            committed = true
            VaultStorage.commitIngestTransaction(itemsDir, uuid)

            // VA-H18: Mark ingest inactive BEFORE reconciling so unlocked Flow A downloads
            // promote immediately instead of being skipped by `isIngestActive(uuid)`.
            VaultStorage.markIngestInactive(uuid)
            VaultRepository.reconcilePendingIfUnlocked(context)
            uuid
        } catch (t: Throwable) {
            if (!committed) {
                VaultStorage.shredHeadAndDelete(videoFile)
                VaultStorage.overwriteAndDelete(metaFile)
                VaultStorage.overwriteAndDelete(thumbFile)
                VaultStorage.overwriteAndDelete(wrapFile)
                VaultStorage.commitIngestTransaction(itemsDir, uuid)
            }
            throw t
        } finally {
            VaultStorage.markIngestInactive(uuid)
            itemSeed.fill(0)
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
        VaultStorage.awaitStartupRecovery(context)
        val session = VaultSessionManager.snapshotOrNull()
            ?: throw IllegalStateException("Vault is locked")
        // Capture wipe generation at import admission BEFORE writing any encrypted bundle so a
        // full wipe racing with this import can never be adopted as a post-wipe generation (R-06).
        val admittedWipeGen = VaultStorage.wipeGeneration.get()
        val decoy = session.isDecoy
        val itemsDir = VaultStorage.itemsDir(context, decoy = decoy, createIfMissing = false)
        val uuid = UUID.randomUUID().toString()
        val itemSeed = VaultCryptoPrimitives.randomBytes(32)


        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        val metaFile = VaultStorage.metaFile(itemsDir, uuid)
        val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
        val itemKeyFile = VaultStorage.itemKeyFile(itemsDir, uuid)
        var extracted: VaultMediaExtractor.ExtractedMetadata? = null
        var committed = false

        try {
            session.cancelOnLock()
            val txStarted = VaultStorage.withVaultWriteAdmission(context, admittedWipeGen) {
                if (!session.isActive()) return@withVaultWriteAdmission false
                VaultStorage.itemsDir(context, decoy = decoy, createIfMissing = true)
                VaultStorage.beginIngestTransaction(itemsDir, uuid)
                true
            } ?: false
            if (!txStarted) throw IOException("Vault wiped during import")
            val resolvedFilePath = request.filePath?.takeIf { it.isNotBlank() }
                ?: request.contentUri?.let { resolveLocalFilePath(context, it) }
            val localFile = resolvedFilePath?.let(::File)?.takeIf { it.exists() && it.isFile && it.canRead() }
            val sourceUri = request.contentUri
            val sourceVersionBeforeImport = querySourceVersionSnapshot(context, localFile, sourceUri)
            val sourceLengthBeforeDelete = sourceVersionBeforeImport.fileLength
            val sourceLastModifiedBeforeDelete = sourceVersionBeforeImport.fileLastModified

            val matchedHistory = lookupHistoryItem(context, request.historyId, resolvedFilePath)

            val declaredSize = localFile?.length() ?: sourceUri?.let { queryUriDisplayNameAndSize(context, it).second }
            val rawDisplayName = request.originalFileName?.takeIf { it.isNotBlank() }
                ?: localFile?.name ?: sourceUri?.let { queryUriDisplayName(context, it) }
                ?: "video_${System.currentTimeMillis()}.mp4"
            val displayName = VaultStorage.sanitizeExportFileName(
                rawName = rawDisplayName,
                fallbackTitle = request.title,
                mimeType = request.mimeType ?: inferMimeType(rawDisplayName),
            )
            extracted = when {
                localFile != null -> VaultMediaExtractor.extractFromFile(localFile)
                sourceUri != null -> VaultMediaExtractor.extractFromUri(context, sourceUri)
                else -> throw IOException("No readable source file or URI provided")
            }
            val input = localFile?.inputStream() ?: sourceUri?.let { context.contentResolver.openInputStream(it) }
                ?: throw IOException("Unable to read selected video")
            val progressTotal = declaredSize?.takeIf { it > 0L }
                ?: request.sizeBytes.takeIf { it > 0L }
                ?: -1L
            val plaintextLength = input.use {
                VaultFileCipher.encryptStream(
                    it,
                    VaultFileCipher.UNKNOWN_LENGTH,
                    videoFile,
                    itemSeed,
                    uuid,
                    onProgress = onProgress?.let { cb ->
                        { written, total -> cb(written, if (total > 0L) total else progressTotal) }
                    },
                    isCancelled = { !session.isActive() || VaultStorage.wipeGeneration.get() != admittedWipeGen },
                    prepareParent = { parent ->
                        VaultStorage.withVaultWriteAdmission(context, admittedWipeGen) {
                            session.isActive() && (parent.exists() || parent.mkdirs())
                        } == true
                    },
                    commitFile = { tempFile, outputFile ->
                        VaultStorage.withVaultWriteAdmission(context, admittedWipeGen) {
                            session.isActive() && itemsDir.exists() && tempFile.renameTo(outputFile)
                        } == true
                    },
                ).payloadLength
            }
            if (declaredSize != null && declaredSize > 0 && plaintextLength < declaredSize) {
                throw IOException("Short read. Keeping original video.")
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
            // Wrap per-item random seed + sidecars under `withVaultWriteAdmission` so a stale import
            // finishing after `wipeEntireVault` can never recreate files in `items/` (HIGH-02).
            val metaBytes = meta.toJsonString().toByteArray(StandardCharsets.UTF_8)
            try {
                val bundleWritten = VaultStorage.withVaultWriteAdmission(context, admittedWipeGen) {
                    if (!session.isActive() || !itemsDir.exists()) return@withVaultWriteAdmission false
                    session.withActiveLease { leasedDek ->
                        VaultSidecarCrypto.writeEncryptedFile(
                            targetFile = itemKeyFile,
                            rootKey = leasedDek,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_ITEM_KEY,
                            plaintext = itemSeed
                        )
                    }
                    VaultSidecarCrypto.writeEncryptedFile(
                        targetFile = metaFile,
                        rootKey = itemSeed,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META,
                        plaintext = metaBytes
                    )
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
                    true
                } ?: false
                if (!bundleWritten) throw IOException("Vault wiped during import")
            } finally {
                metaBytes.fill(0)
            }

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
                historyTitle = matchedHistory?.title,
                admittedWipeGen = admittedWipeGen,
            )

            // Final pre-commit session & wipe-epoch check BEFORE touching the plaintext original.
            if (!session.isActive()) throw IOException("Expired import session")
            if (VaultStorage.wipeGeneration.get() != admittedWipeGen || VaultStorage.hasPendingCleanup(context)) {
                throw IOException("Vault wiped during import")
            }

            // DURABLE COMMIT BOUNDARY (H-01 & M-03):
            // Once the complete 4-file encrypted bundle is durably written, clear the ingest
            // transaction marker BEFORE touching the plaintext original so neither a post-commit
            // exception, lock cancellation, nor a crash during cleanup can ever roll back or
            // delete the committed vault copy.
            committed = true
            VaultStorage.commitIngestTransaction(itemsDir, uuid)
            val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = true)
            finalizeCommittedMove(
                uuid = uuid,
                resolvedTitle = resolvedTitle,
                cleanupDir = cleanupDir,
                cleanupToken = cleanupToken,
                deleteSource = {
                    attemptSourceDeletion(
                        context = context,
                        filePath = resolvedFilePath,
                        providedUri = request.contentUri,
                        expectedSnapshot = sourceVersionBeforeImport,
                        importedPayloadBytes = plaintextLength,
                    )
                },
                runCleanup = { cleanupTracesTracked(context, it) },
                persistRecordImpl = { d, r ->
                    persistPendingTraceCleanup(d, r, context = context, expectedWipeGen = admittedWipeGen)
                },
            )
        } catch (t: Throwable) {
            if (!committed) {
                VaultStorage.shredHeadAndDelete(videoFile)
                VaultStorage.overwriteAndDelete(metaFile)
                VaultStorage.overwriteAndDelete(thumbFile)
                VaultStorage.overwriteAndDelete(itemKeyFile)
                VaultStorage.commitIngestTransaction(itemsDir, uuid)
            }
            throw t
        } finally {
            VaultStorage.markIngestInactive(uuid)
            extracted?.thumbnailWebp?.fill(0)
            itemSeed.fill(0)
            session.close()
        }
    }

    /**
     * Post-commit source deletion + durable encrypted trace cleanup state machine (H-01, M-05).
     * Persisting the encrypted retry journal is mandatory BEFORE attempting source deletion: if
     * journaling fails, the original copy is left untouched and the committed vault copy is kept.
     * For Android 10+ `RequiresOsDeletePermission`, the journal remains persisted until either
     * cleanup succeeds or the user cancels the OS confirmation sheet.
     */
    internal suspend fun finalizeCommittedMove(
        uuid: String,
        resolvedTitle: String,
        cleanupDir: File,
        cleanupToken: PendingTraceCleanup,
        deleteSource: () -> SourceDeleteResult,
        runCleanup: suspend (PendingTraceCleanup) -> Boolean,
        persistRecordImpl: (File, SerializedTraceCleanup) -> File = { d, r -> persistPendingTraceCleanup(d, r) },
    ): MoveOutcome {
        activeTraceCleanupUuids.add(uuid)
        try {
            // M-05: Journal persistence is mandatory before touching the plaintext original.
            val persisted = try {
                persistRecordImpl(cleanupDir, SerializedTraceCleanup.fromPending(cleanupToken))
                true
            } catch (_: Throwable) {
                false
            }
            if (!persisted) {
                return MoveOutcome.ImportedNeedsManualDelete(
                    uuid = uuid,
                    title = resolvedTitle,
                    cleanupToken = cleanupToken,
                    reason = "Imported safely, but the cleanup journal could not be saved. Remove the original manually."
                )
            }

            val deleteResult = try {
                deleteSource()
            } catch (t: Throwable) {
                val sourceStillPresent = cleanupToken.filePath?.takeIf { it.isNotBlank() }?.let { File(it).exists() } == true
                if (sourceStillPresent) {
                    clearPendingTraceCleanup(cleanupDir, uuid)
                }
                // Source deletion may have already removed the file before throwing; never roll back
                // the committed vault item — surface as NeedsManualDelete if still present or keep retry.
                return if (!sourceStillPresent && !cleanupToken.filePath.isNullOrBlank()) {
                    runCatching {
                        val ok = withContext(NonCancellable + Dispatchers.IO) { runCleanup(cleanupToken) }
                        if (ok) clearPendingTraceCleanup(cleanupDir, uuid)
                    }
                    MoveOutcome.MovedAndDeleted(uuid, resolvedTitle)
                } else {
                    MoveOutcome.ImportedNeedsManualDelete(
                        uuid = uuid,
                        title = resolvedTitle,
                        cleanupToken = cleanupToken,
                        reason = t.message?.takeIf { it.isNotBlank() }
                            ?: "Imported safely, but automatic removal of the original copy was interrupted."
                    )
                }
            }

            return when (deleteResult) {
                is SourceDeleteResult.Deleted -> {
                    val cleanupOk = runCatching {
                        withContext(NonCancellable + Dispatchers.IO) { runCleanup(cleanupToken) }
                    }.getOrDefault(false)
                    if (cleanupOk) {
                        clearPendingTraceCleanup(cleanupDir, uuid)
                    }
                    MoveOutcome.MovedAndDeleted(uuid, resolvedTitle)
                }
                is SourceDeleteResult.NeedsPermission -> {
                    // M-05: Keep `.trace.enc` persisted BEFORE launching the OS delete confirmation.
                    // If the user approves and the app dies before resuming, startup recovery verifies
                    // the source is gone and scrubs traces; if the user cancels, VaultActivity clears it.
                    MoveOutcome.RequiresOsDeletePermission(
                        uuid = uuid,
                        title = resolvedTitle,
                        intentSender = deleteResult.intentSender,
                        cleanupToken = cleanupToken
                    )
                }
                is SourceDeleteResult.NotDeleted -> {
                    clearPendingTraceCleanup(cleanupDir, uuid)
                    MoveOutcome.ImportedNeedsManualDelete(
                        uuid = uuid,
                        title = resolvedTitle,
                        cleanupToken = cleanupToken,
                        reason = deleteResult.reason
                    )
                }
            }
        } finally {
            activeTraceCleanupUuids.remove(uuid)
        }
    }

    internal fun persistPendingTraceCleanup(
        cleanupDir: File,
        record: SerializedTraceCleanup,
        context: Context? = null,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): File = synchronized(VaultStorage.journalWriteLock) {
        VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
        cleanupDir.mkdirs()
        val target = File(cleanupDir, "${record.uuid}$TRACE_CLEANUP_SUFFIX")
        val tmp = File(cleanupDir, "${record.uuid}$TRACE_CLEANUP_SUFFIX.${System.nanoTime()}.writing")
        val jsonBytes = record.toJsonString().toByteArray(StandardCharsets.UTF_8)
        val encrypted = try {
            VaultEnvelopeCodec.encryptAuxBlob(jsonBytes, TRACE_CLEANUP_PURPOSE)
        } finally {
            jsonBytes.fill(0)
        }
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(encrypted)
                fos.flush()
                fos.fd.sync()
            }
            VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
            if (!VaultStorage.atomicReplaceFile(tmp, target)) {
                tmp.delete()
                throw IOException("Failed to persist encrypted trace cleanup record")
            }
            VaultStorage.syncParentDirectoryBestEffort(cleanupDir)
            VaultStorage.normalizeTimestamp(target)
            VaultStorage.normalizeTimestamp(cleanupDir)
            target
        } catch (t: Throwable) {
            VaultStorage.overwriteAndDelete(tmp, renameAfterZero = false)
            throw t
        } finally {
            encrypted.fill(0)
        }
    }

    fun clearPendingTraceCleanup(context: Context, uuid: String) {
        val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        clearPendingTraceCleanup(dir, uuid)
    }

    internal fun clearPendingTraceCleanup(cleanupDir: File, uuid: String): Boolean {
        val target = File(cleanupDir, "$uuid$TRACE_CLEANUP_SUFFIX")
        if (!target.exists()) return true
        return VaultStorage.overwriteAndDelete(target, renameAfterZero = false) && !target.exists()
    }

    /** Retries any persisted encrypted trace-cleanup records left behind by a crash or lock error. */
    suspend fun retryPendingTraceCleanups(context: Context) {
        retryPendingTraceCleanupsReturningRemaining(context)
    }

    internal enum class SourcePresence {
        PRESENT,
        ABSENT,
        UNKNOWN_RETRY,
    }

    internal suspend fun retryPendingTraceCleanupsReturningRemaining(context: Context): Int {
        val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        retryPendingTraceCleanupsInDir(
            cleanupDir = dir,
            activeUuids = activeTraceCleanupUuids,
            probeSourcePresence = { path, uriStr -> probeSourcePresenceOnDevice(context, path, uriStr) },
            runCleanup = { record -> cleanupTracesTracked(context, record.toPending()) },
        )
        return if (dir.exists() && dir.isDirectory) {
            dir.listFiles { _, name -> name.endsWith(TRACE_CLEANUP_SUFFIX) }?.size ?: 0
        } else {
            0
        }
    }

    private fun probeSourcePresenceOnDevice(
        context: Context,
        filePath: String?,
        contentUriString: String?,
    ): SourcePresence {
        if (!filePath.isNullOrBlank()) {
            return if (File(filePath).exists()) SourcePresence.PRESENT else SourcePresence.ABSENT
        }
        if (!contentUriString.isNullOrBlank()) {
            val uri = runCatching { Uri.parse(contentUriString) }.getOrNull() ?: return SourcePresence.ABSENT
            // Query provider metadata explicitly rather than trusting openAssetFileDescriptor errors (R-04).
            return try {
                val cursor = context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                ) ?: return SourcePresence.UNKNOWN_RETRY
                cursor.use { c ->
                    if (c.moveToFirst()) SourcePresence.PRESENT else SourcePresence.ABSENT
                }
            } catch (_: SecurityException) {
                SourcePresence.ABSENT
            } catch (_: IllegalArgumentException) {
                SourcePresence.ABSENT
            } catch (_: Throwable) {
                SourcePresence.UNKNOWN_RETRY
            }
        }
        return SourcePresence.ABSENT
    }

    internal suspend fun retryPendingTraceCleanupsInDir(
        cleanupDir: File,
        activeUuids: Set<String> = activeTraceCleanupUuids,
        isSourceStillPresent: ((filePath: String?, contentUriString: String?) -> Boolean)? = null,
        probeSourcePresence: ((filePath: String?, contentUriString: String?) -> SourcePresence)? = null,
        runCleanup: suspend (SerializedTraceCleanup) -> Boolean,
    ): Int {
        if (!cleanupDir.exists() || !cleanupDir.isDirectory) return 0
        // M-07: Scope temp-record sweep strictly to `.trace.enc.*.writing` so live `.export.enc.*.writing`
        // files are never touched, and skip any UUID currently executing in-process.
        cleanupDir.listFiles { _, name ->
            name.endsWith(".writing") && name.contains(TRACE_CLEANUP_SUFFIX)
        }?.forEach { temp ->
            val uuid = temp.name.substringBefore(TRACE_CLEANUP_SUFFIX)
            if (uuid in activeUuids) return@forEach
            VaultStorage.overwriteAndDelete(temp, renameAfterZero = false)
        }
        val files = cleanupDir.listFiles { _, name -> name.endsWith(TRACE_CLEANUP_SUFFIX) } ?: return 0
        var completed = 0
        for (file in files) {
            val fileUuid = file.name.removeSuffix(TRACE_CLEANUP_SUFFIX)
            if (fileUuid in activeUuids) continue
            val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
            val plain = when (val dec = VaultEnvelopeCodec.decryptAuxBlobResult(raw, TRACE_CLEANUP_PURPOSE)) {
                is VaultEnvelopeCodec.AuxDecryptResult.Plaintext -> dec.bytes
                is VaultEnvelopeCodec.AuxDecryptResult.TransientError -> {
                    // VA-L07: Transient Keystore hiccup — preserve record for next startup retry.
                    continue
                }
                is VaultEnvelopeCodec.AuxDecryptResult.InvalidOrCorrupted -> {
                    // Corrupt or belongs to a wiped Keystore key; discard safely.
                    VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                    continue
                }
            }
            val record = try {
                SerializedTraceCleanup.fromJsonString(String(plain, StandardCharsets.UTF_8))
            } finally {
                plain.fill(0)
            }
            if (record == null) {
                VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                continue
            }
            if (record.uuid in activeUuids) continue
            val presence = when {
                probeSourcePresence != null -> probeSourcePresence(record.filePath, record.contentUriString)
                isSourceStillPresent != null ->
                    if (isSourceStillPresent(record.filePath, record.contentUriString)) {
                        SourcePresence.PRESENT
                    } else {
                        SourcePresence.ABSENT
                    }
                else -> SourcePresence.ABSENT
            }
            when (presence) {
                SourcePresence.PRESENT -> {
                    // Source file was never actually deleted before the crash — do not scrub history traces.
                    VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                    continue
                }
                SourcePresence.UNKNOWN_RETRY -> {
                    // Provider unavailable — neither scrub nor discard; retry on a later startup.
                    continue
                }
                SourcePresence.ABSENT -> Unit
            }
            val ok = runCatching {
                withContext(NonCancellable + Dispatchers.IO) { runCleanup(record) }
            }.getOrDefault(false)
            if (ok) {
                VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                completed++
            }
        }
        return completed
    }

    /**
     * Purges YTDLnis's History row, PlaybackHistory row, LikedStore entry, active PlaybackController
     * queue items, FTS media search index, scrub thumbnail strips, artwork caches, FrameExtractor
     * cache thumbnail, pre-download traces, and refreshes MediaStore after the plaintext source
     * file has been deleted (including post-OS-delete confirmation callbacks).
     */
    suspend fun cleanupTraces(context: Context, token: PendingTraceCleanup) {
        val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        cleanupTracesInDir(
            cleanupDir = cleanupDir,
            token = token,
            context = context,
            runCleanup = { cleanupTracesTracked(context, it) },
        )
    }

    internal suspend fun cleanupTracesInDir(
        cleanupDir: File,
        token: PendingTraceCleanup,
        context: Context? = null,
        runCleanup: suspend (PendingTraceCleanup) -> Boolean,
    ): Boolean {
        val expectedWipeGen = if (token.admittedWipeGen >= 0L) {
            token.admittedWipeGen
        } else {
            VaultStorage.wipeGeneration.get()
        }
        activeTraceCleanupUuids.add(token.uuid)
        try {
            val existingRecord = File(cleanupDir, "${token.uuid}$TRACE_CLEANUP_SUFFIX")
            val persisted = existingRecord.exists() || runCatching {
                persistPendingTraceCleanup(
                    cleanupDir,
                    SerializedTraceCleanup.fromPending(token),
                    context = context,
                    expectedWipeGen = expectedWipeGen,
                )
                true
            }.getOrDefault(false)
            val ok = runCatching { runCleanup(token) }.getOrDefault(false)
            if (ok && persisted && VaultStorage.wipeGeneration.get() == expectedWipeGen) {
                clearPendingTraceCleanup(cleanupDir, token.uuid)
            }
            return ok
        } finally {
            activeTraceCleanupUuids.remove(token.uuid)
        }
    }

    private suspend fun cleanupTracesTracked(context: Context, token: PendingTraceCleanup): Boolean =
        withContext(NonCancellable + Dispatchers.IO) {
            var allOk = true
            val db = DBManager.getInstance(context)
            val path = token.filePath?.takeIf { it.isNotBlank() }
            val uriString = token.contentUri?.toString()

            if (path != null) {
                runCatching { FrameExtractor.deleteCachedFor(context, path, secureOverwrite = true) }.onFailure { allOk = false }
                if (token.fileLength >= 0L && token.fileLastModified >= 0L) {
                    if (!shredScrubThumbsFor(context, path, token.fileLength, token.fileLastModified)) {
                        allOk = false
                    }
                }
                runCatching { PlaybackArtworkLoader.evict(context, path) }
                runCatching { PlaybackArtworkLoader.evict(context, Uri.fromFile(File(path)).toString()) }
                runCatching { com.deniscerri.ytdl.ui.play.device.DeviceMediaRepository.scrubPathFromMetaCache(context, path) }
                runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
            }
            if (uriString != null) {
                runCatching { PlaybackArtworkLoader.evict(context, uriString) }
            }

            val absPathNormalized = path?.let { runCatching { File(it).absolutePath }.getOrDefault(it) }
            val mediaIds = buildSet {
                token.playbackMediaId?.takeIf { it.isNotBlank() }?.let { add(it) }
                token.historyId?.let { add("dl:$it") }
                if (path != null) {
                    add("local:$path")
                    add("device:video:file:${path.lowercase(Locale.ROOT)}")
                }
                if (absPathNormalized != null) {
                    add("local:$absPathNormalized")
                    add("device:video:file:${absPathNormalized.lowercase(Locale.ROOT)}")
                }
                token.contentUri?.let { uri ->
                    if (isMediaStoreUri(uri)) {
                        runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }?.let { id ->
                            add("device:video:$id")
                        }
                    } else {
                        resolveMediaDocumentsVideoId(uri)?.let { id -> add("device:video:$id") }
                    }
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
            if (!shredArtThumbs(context, mediaIds, pathsOrUris, token.historyThumbUrl)) {
                allOk = false
            }

            runCatching { PlaybackController.removeByMediaIdsOrPaths(mediaIds, pathsOrUris) }.onFailure { allOk = false }

            runCatching {
                LikedStore.init(context)
                LikedStore.all()
                    .filter { it.mediaId in mediaIds || (!it.localUri.isNullOrBlank() && it.localUri in pathsOrUris) }
                    .forEach { LikedStore.remove(it.mediaId) }
            }.onFailure { allOk = false }

            runCatching {
                mediaIds.forEach { db.playbackHistoryDao.delete(it) }
                pathsOrUris.forEach { db.playbackHistoryDao.deleteByLocalUri(it) }
            }.onFailure { allOk = false }

            // Purge media_search_index (and FTS triggers) so moved titles/paths vanish from Play search
            if (token.historyId != null) {
                runCatching { db.mediaSearchDao.deleteByHistoryId(token.historyId) }.onFailure { allOk = false }
            }
            runCatching {
                db.mediaSearchDao.deleteByMediaIdsOrPath(
                    mediaIds = if (mediaIds.isEmpty()) listOf("") else mediaIds.toList(),
                    filePath = path.orEmpty()
                )
            }.onFailure { allOk = false }

            runCatching {
                if (token.historyId != null) {
                    val h = db.historyDao.getHistoryItem(token.historyId)
                    if (h != null) {
                        removePathFromHistoryItem(db, h, path)
                    }
                }
                if (path != null) {
                    val targetAbs = absPathNormalized ?: path
                    db.historyDao.getAllHistoryList()
                        .filter { item ->
                            item.downloadPath.any { p ->
                                p.equals(path, ignoreCase = true) ||
                                    runCatching { File(p).absolutePath }.getOrDefault(p).equals(targetAbs, ignoreCase = true)
                            }
                        }
                        .forEach { item -> removePathFromHistoryItem(db, item, path) }
                }
            }.onFailure { allOk = false }

            if (!token.historyUrl.isNullOrBlank() || !token.historyThumbUrl.isNullOrBlank() || !token.historyTitle.isNullOrBlank()) {
                val scrubbed = runCatching {
                    VaultTraceScrubber.scrubForHistoryItem(
                        context = context,
                        url = token.historyUrl,
                        thumbUrl = token.historyThumbUrl,
                        title = token.historyTitle
                    )
                }.getOrDefault(false)
                if (!scrubbed) allOk = false
            }

            runCatching {
                db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
            }
            allOk
        }

    private fun shredScrubThumbsFor(
        context: Context,
        path: String,
        length: Long,
        lastModified: Long
    ): Boolean = shredScrubThumbsInDir(
        scrubRootDir = File(context.cacheDir, "scrub_thumbs"),
        path = path,
        length = length,
        lastModified = lastModified,
    )

    internal fun shredScrubThumbsInDir(
        scrubRootDir: File,
        path: String,
        length: Long,
        lastModified: Long,
        deleteFileImpl: (File) -> Boolean = { VaultStorage.overwriteAndDelete(it) },
    ): Boolean = runCatching {
        val absPath = File(path).absolutePath
        // VA-H09: Shred strips generated by current ScrubThumbnailStore.CACHE_VERSION ("360-kf2")
        // AND legacy "480-kf" cache strips.
        val versions = linkedSetOf(
            com.deniscerri.ytdl.ui.play.ScrubThumbnailStore.CACHE_VERSION,
            "480-kf",
        )
        var allRemoved = true
        for (version in versions) {
            val raw = "$absPath|$length|$lastModified|$version"
            val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
            val hex = digest.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            val dir = File(scrubRootDir, hex)
            if (!dir.exists()) continue
            if (!dir.isDirectory) {
                if (!deleteFileImpl(dir) || dir.exists()) allRemoved = false
                continue
            }
            val children = dir.listFiles()
            if (children == null) {
                allRemoved = false
                continue
            }
            for (child in children) {
                val ok = if (child.isFile) {
                    deleteFileImpl(child) && !child.exists()
                } else {
                    child.deleteRecursively() && !child.exists()
                }
                if (!ok) allRemoved = false
            }
            val dirRemoved = dir.delete() || !dir.exists()
            if (!dirRemoved) allRemoved = false
        }
        allRemoved
    }.getOrDefault(false)

    private fun shredArtThumbs(
        context: Context,
        mediaIds: Set<String>,
        pathsOrUris: Set<String>,
        historyThumbUrl: String?
    ): Boolean = shredArtThumbsInDir(
        artDir = File(context.cacheDir, "art_thumbs"),
        mediaIds = mediaIds,
        pathsOrUris = pathsOrUris,
        historyThumbUrl = historyThumbUrl,
    )

    internal fun shredArtThumbsInDir(
        artDir: File,
        mediaIds: Set<String>,
        pathsOrUris: Set<String>,
        historyThumbUrl: String?,
        deleteFileImpl: (File) -> Boolean = { VaultStorage.overwriteAndDelete(it) },
    ): Boolean = runCatching {
        if (!artDir.exists()) return@runCatching true
        if (!artDir.isDirectory) return@runCatching false
        var allRemoved = true
        // DeviceThumbnailLoader keys: sanitized mediaId -> "<safe>.webp"
        for (id in mediaIds) {
            val safe = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val f = File(artDir, "$safe.webp")
            if (f.exists() && (!deleteFileImpl(f) || f.exists())) {
                allRemoved = false
            }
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
            if (f.exists() && (!deleteFileImpl(f) || f.exists())) {
                allRemoved = false
            }
        }
        allRemoved
    }.getOrDefault(false)

    private suspend fun removePathFromHistoryItem(
        db: DBManager,
        item: com.deniscerri.ytdl.database.models.HistoryItem,
        path: String?
    ) {
        if (path == null || item.downloadPath.size <= 1) {
            db.historyDao.delete(item.id)
            return
        }
        val targetAbs = runCatching { File(path).absolutePath }.getOrDefault(path)
        val remaining = item.downloadPath.filterNot { p ->
            p.equals(path, ignoreCase = true) ||
                runCatching { File(p).absolutePath }.getOrDefault(p).equals(targetAbs, ignoreCase = true)
        }
        if (remaining.isEmpty()) {
            db.historyDao.delete(item.id)
        } else {
            db.historyDao.update(item.copy(downloadPath = remaining))
        }
    }

    internal data class SourceVersionSnapshot(
        val fileLength: Long = -1L,
        val fileLastModified: Long = -1L,
        val uriSize: Long = -1L,
        val uriDateModifiedSec: Long = -1L,
    )

    internal fun hasSourceChanged(
        expected: SourceVersionSnapshot,
        current: SourceVersionSnapshot,
        importedPayloadBytes: Long = -1L,
    ): Boolean {
        if (expected.fileLength >= 0L && current.fileLength >= 0L && current.fileLength != expected.fileLength) {
            return true
        }
        if (expected.fileLastModified > 0L && current.fileLastModified > 0L &&
            current.fileLastModified != expected.fileLastModified
        ) {
            return true
        }
        if (importedPayloadBytes > 0L && current.fileLength >= 0L && current.fileLength != importedPayloadBytes) {
            return true
        }
        if (expected.uriSize >= 0L && current.uriSize >= 0L && current.uriSize != expected.uriSize) {
            return true
        }
        if (expected.uriDateModifiedSec > 0L && current.uriDateModifiedSec > 0L &&
            current.uriDateModifiedSec != expected.uriDateModifiedSec
        ) {
            return true
        }
        if (importedPayloadBytes > 0L && current.uriSize >= 0L && current.uriSize != importedPayloadBytes) {
            return true
        }
        return false
    }

    private fun querySourceVersionSnapshot(
        context: Context,
        localFile: File?,
        uri: Uri?,
    ): SourceVersionSnapshot {
        val fileLen = if (localFile != null && localFile.exists() && localFile.isFile) localFile.length() else -1L
        val fileMod = if (localFile != null && localFile.exists() && localFile.isFile) localFile.lastModified() else -1L
        var uriSize = -1L
        var uriModSec = -1L
        if (uri != null) {
            runCatching {
                val projection = if (isMediaStoreUri(uri)) {
                    arrayOf(OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
                } else {
                    arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                }
                context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                            uriSize = c.getLong(sizeIdx)
                        }
                        val modCol = if (isMediaStoreUri(uri)) {
                            MediaStore.MediaColumns.DATE_MODIFIED
                        } else {
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED
                        }
                        val modIdx = c.getColumnIndex(modCol)
                        if (modIdx >= 0 && !c.isNull(modIdx)) {
                            uriModSec = c.getLong(modIdx)
                        }
                    }
                }
            }
        }
        return SourceVersionSnapshot(
            fileLength = fileLen,
            fileLastModified = fileMod,
            uriSize = uriSize,
            uriDateModifiedSec = uriModSec,
        )
    }

    internal sealed class SourceDeleteResult {
        object Deleted : SourceDeleteResult()
        data class NeedsPermission(val intentSender: IntentSender) : SourceDeleteResult()
        data class NotDeleted(val reason: String) : SourceDeleteResult()
    }

    private fun attemptSourceDeletion(
        context: Context,
        filePath: String?,
        providedUri: Uri?,
        expectedSnapshot: SourceVersionSnapshot = SourceVersionSnapshot(),
        importedPayloadBytes: Long = -1L,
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
            ?: providedUri?.let { resolveMediaDocumentsVideoId(it)?.let { id ->
                ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            } }
            ?: filePath?.let { findMediaStoreVideoUri(context, it) }

        // Validate that the original file/URI was NOT replaced or modified while encrypting.
        // If another process updated it mid-import, preserve the newer source and report conflict.
        val currentSnapshot = querySourceVersionSnapshot(context, localFile, providedUri ?: mediaUri)
        if (hasSourceChanged(expectedSnapshot, currentSnapshot, importedPayloadBytes)) {
            return SourceDeleteResult.NotDeleted(
                "Original video changed during import — kept the updated original for safety."
            )
        }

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
                VaultStorage.shredMediaHeadAndTailAndDelete(localFile)
                if (!localFile.exists()) {
                    runCatching { context.contentResolver.delete(mediaUri, null, null) }
                    return SourceDeleteResult.Deleted
                }
            }
        } else if (localFile != null && localFile.exists()) {
            // Not MediaStore-backed: scrub media head/tail + truncate before removing the file.
            VaultStorage.shredMediaHeadAndTailAndDelete(localFile)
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

    /** Maps Android 10+ SAF `com.android.providers.media.documents` `video:<id>` URIs to MediaStore IDs (VA-M17). */
    private fun resolveMediaDocumentsVideoId(uri: Uri): Long? {
        if (uri.scheme != "content" || uri.authority != "com.android.providers.media.documents") return null
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val parts = docId.split(":")
        if (parts.size == 2 && parts[0].equals("video", ignoreCase = true)) {
            return parts[1].toLongOrNull()?.takeIf { it > 0L }
        }
        return null
    }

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
