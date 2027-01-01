package com.deniscerri.ytdl.vault.ingest

import android.content.Context
import android.net.Uri
import android.os.FileObserver
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.util.Media3SeekMapFix
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.deniscerri.ytdl.vault.VaultItemMeta
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.VaultThumbnailCache
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultFileCipher
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Strictly RAM-only Vault container repair / remux utility.
 *
 * Security invariants:
 * - Zero plaintext bytes ever touch disk: decrypted chunks stream through FFmpeg's anonymous
 *   kernel `pipe:0` (stdin) and remuxed bytes flow back out of `pipe:1` (stdout) straight into
 *   [VaultFileCipher.encryptStream].
 * - Active [FileObserver] watches FFmpeg's private temp working directory and aborts immediately
 *   if any file is created on disk.
 * - Registers an emergency [Closeable] with [VaultSessionManager] so locking the Vault kills
 *   FFmpeg (`destroyForcibly`) synchronously from any thread.
 * - Verifies the staged encrypted output with both [VaultFileCipher.verifyFirstChunkAndHeader]
 *   AND Media3's pure-JVM demuxer before atomically replacing `$uuid.video.enc` under
 *   [VaultStorage.withVaultWriteAdmission].
 */
object VaultVideoRepairer {

    enum class RemuxMode {
        LOSSLESS_MP4,
        REBUILD_AAC_MP4,
        LOSSLESS_MATROSKA,
        REBUILD_AAC_MATROSKA,
    }

    sealed class RepairResult {
        data class Repaired(
            val mode: RemuxMode,
            val newSizeBytes: Long,
        ) : RepairResult()

        data class Failed(
            val reason: String,
            val lockedDuringRepair: Boolean = false,
        ) : RepairResult()
    }

    internal data class ContainerProbe(
        val sniffed: Boolean = false,
        val hasVideo: Boolean = false,
        val videoMime: String? = null,
        val videoSamplesRead: Int = 0,
        val audioMime: String? = null,
        val audioHasInitData: Boolean = false,
        val audioSamplesRead: Int = 0,
        val durationMs: Long = 0L,
        val parseError: String? = null,
    ) {
        val isMp4IncompatibleCodec: Boolean
            get() {
                val v = videoMime.orEmpty().lowercase()
                val a = audioMime.orEmpty().lowercase()
                return v.contains("vp8") ||
                    v.contains("theora") ||
                    v.contains("wmv") ||
                    a.contains("vorbis") ||
                    a.contains("opus") ||
                    a.contains("flac") ||
                    a.contains("raw")
            }

        val needsAacConfigRebuild: Boolean
            get() = MimeTypes.AUDIO_AAC.equals(audioMime, ignoreCase = true) && !audioHasInitData

        val isPlayableMp4Candidate: Boolean
            get() = sniffed &&
                parseError == null &&
                hasVideo &&
                videoSamplesRead > 0 &&
                (!MimeTypes.AUDIO_AAC.equals(audioMime, ignoreCase = true) ||
                    (audioHasInitData && audioSamplesRead > 0))

        val isPlayableMatroskaCandidate: Boolean
            get() = sniffed &&
                parseError == null &&
                hasVideo &&
                videoSamplesRead > 0 &&
                (!MimeTypes.AUDIO_AAC.equals(audioMime, ignoreCase = true) || audioHasInitData)
    }

    internal fun selectCandidateModes(initialProbe: ContainerProbe): List<RemuxMode> {
        val err = initialProbe.parseError.orEmpty()
        val looksLikeBrokenCodecPrivate = err.contains("length=1", ignoreCase = true) ||
            err.contains("index=1", ignoreCase = true) ||
            err.contains("AudioSpecificConfig", ignoreCase = true) ||
            err.contains("esds", ignoreCase = true)
        return when {
            initialProbe.isMp4IncompatibleCodec && (initialProbe.needsAacConfigRebuild || looksLikeBrokenCodecPrivate) ->
                listOf(RemuxMode.REBUILD_AAC_MATROSKA, RemuxMode.LOSSLESS_MATROSKA)
            initialProbe.isMp4IncompatibleCodec ->
                listOf(RemuxMode.LOSSLESS_MATROSKA, RemuxMode.REBUILD_AAC_MATROSKA)
            initialProbe.needsAacConfigRebuild || looksLikeBrokenCodecPrivate ->
                listOf(RemuxMode.REBUILD_AAC_MP4, RemuxMode.REBUILD_AAC_MATROSKA)
            initialProbe.parseError != null ->
                listOf(
                    RemuxMode.LOSSLESS_MP4,
                    RemuxMode.REBUILD_AAC_MP4,
                    RemuxMode.LOSSLESS_MATROSKA,
                    RemuxMode.REBUILD_AAC_MATROSKA,
                )
            else ->
                listOf(RemuxMode.LOSSLESS_MP4, RemuxMode.REBUILD_AAC_MP4, RemuxMode.LOSSLESS_MATROSKA)
        }
    }

    internal fun buildFfmpegRepairCommand(
        ffmpegExe: String,
        mode: RemuxMode,
        threads: Int = 2,
    ): List<String> = buildList {
        add(ffmpegExe)
        add("-y")
        add("-hide_banner")
        add("-loglevel")
        add("error")
        add("-fflags")
        add("+genpts+discardcorrupt")
        add("-i")
        add("pipe:0")
        // Capital V selects real video stream while excluding attached cover-art MJPEG thumbnails.
        add("-map")
        add("0:V:0")
        add("-map")
        add("0:a:0?")
        add("-sn")
        add("-dn")
        when (mode) {
            RemuxMode.LOSSLESS_MP4, RemuxMode.LOSSLESS_MATROSKA -> {
                add("-c")
                add("copy")
            }
            RemuxMode.REBUILD_AAC_MP4, RemuxMode.REBUILD_AAC_MATROSKA -> {
                add("-c:v")
                add("copy")
                add("-c:a")
                add("aac")
                add("-b:a")
                add("192k")
            }
        }
        add("-max_muxing_queue_size")
        add("1024")
        add("-xerror")
        add("-avoid_negative_ts")
        add("make_zero")
        if (threads > 0) {
            add("-threads")
            add(threads.toString())
        }
        when (mode) {
            RemuxMode.LOSSLESS_MP4, RemuxMode.REBUILD_AAC_MP4 -> {
                add("-f")
                add("mp4")
                add("-movflags")
                add("+empty_moov+delay_moov+frag_keyframe+default_base_moof")
            }
            RemuxMode.LOSSLESS_MATROSKA, RemuxMode.REBUILD_AAC_MATROSKA -> {
                add("-f")
                add("matroska")
            }
        }
        add("pipe:1")
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun repairVaultVideo(
        context: Context,
        uuid: String,
        onProgress: ((percent: Int, stageLabel: String) -> Unit)? = null,
    ): RepairResult = withContext(Dispatchers.IO) {
        if (!VaultStorage.isValidUuid(uuid)) {
            return@withContext RepairResult.Failed("Invalid Vault item")
        }
        VaultStorage.awaitStartupRecovery(context)
        if (!RuntimeManager.initialized) {
            RuntimeManager.init(context.applicationContext)
        }
        val ffmpegExe = runCatching {
            if (RuntimeManager.ffmpegLocation.isAvailable) {
                RuntimeManager.ffmpegLocation.executable.absolutePath
            } else {
                ""
            }
        }.getOrDefault("")
        if (ffmpegExe.isBlank() || !File(ffmpegExe).isFile) {
            return@withContext RepairResult.Failed("FFmpeg runtime is not installed")
        }

        val startWipeGen = VaultStorage.wipeGeneration.get()
        val snap = VaultSessionManager.snapshotOrNull()
            ?: return@withContext RepairResult.Failed("Vault is locked", lockedDuringRepair = true)

        snap.use { session ->
            if (!session.isActive()) {
                return@withContext RepairResult.Failed("Vault is locked", lockedDuringRepair = true)
            }
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            val metaFile = VaultStorage.metaFile(itemsDir, uuid)
            if (!videoFile.isFile || !metaFile.isFile) {
                return@withContext RepairResult.Failed("Vault video file is missing")
            }

            val itemRoot = runCatching {
                session.withActiveLease { dek ->
                    VaultRepository.resolveItemRootKey(itemsDir, uuid, dek)
                }
            }.getOrNull() ?: return@withContext RepairResult.Failed("Unable to resolve Vault item key")

            val stagedFile = File(itemsDir, "${videoFile.name}.repair.tmp")
            val tempJobUuid = UUID.randomUUID().toString()
            val repairTempDir = VaultStorage.tempDirForJob(context, tempJobUuid)
            VaultStorage.markIngestActive(uuid)
            VaultStorage.markSidecarTempActive(stagedFile.name)

            try {
                val origHeader = VaultHeader.readAndVerify(videoFile, itemRoot)
                val origLength = origHeader.payloadLength
                if (origLength <= 0L) {
                    return@withContext RepairResult.Failed("Vault video is empty")
                }

                val isStillValid = {
                    session.isActive() && VaultStorage.wipeGeneration.get() == startWipeGen
                }

                onProgress?.invoke(0, "Inspecting stream…")
                val initialProbe = probeEncryptedFileWithMedia3(
                    file = videoFile,
                    rootKey = itemRoot,
                    uuid = uuid,
                    isActive = isStillValid,
                )
                if (!isStillValid()) {
                    return@withContext RepairResult.Failed("Vault locked during repair", lockedDuringRepair = true)
                }

                val candidateModes = selectCandidateModes(initialProbe)

                var lastFailureReason = "Could not remux this container from stream"
                var committedMode: RemuxMode? = null
                var committedHeader: VaultHeader? = null
                var verifiedProbe: ContainerProbe? = null

                for ((attemptIdx, mode) in candidateModes.withIndex()) {
                    if (!isStillValid()) {
                        return@withContext RepairResult.Failed("Vault locked during repair", lockedDuringRepair = true)
                    }
                    VaultStorage.shredHeadAndDelete(stagedFile)
                    val stageLabel = when (mode) {
                        RemuxMode.REBUILD_AAC_MP4 -> "Rebuilding MP4 audio header in RAM…"
                        RemuxMode.REBUILD_AAC_MATROSKA -> "Rebuilding MKV audio header in RAM…"
                        RemuxMode.LOSSLESS_MATROSKA -> "Remuxing Matroska in RAM…"
                        RemuxMode.LOSSLESS_MP4 -> "Remuxing container in RAM…"
                    }
                    onProgress?.invoke(if (attemptIdx == 0) 2 else 5, stageLabel)

                    val runOutcome = runSingleRamRemuxPass(
                        ffmpegExe = ffmpegExe,
                        mode = mode,
                        sourceFile = videoFile,
                        stagedOutputFile = stagedFile,
                        rootKey = itemRoot,
                        uuid = uuid,
                        sourcePayloadLength = origLength,
                        workDir = repairTempDir,
                        sessionGeneration = session.generation,
                        startWipeGen = startWipeGen,
                        context = context,
                        isStillValid = isStillValid,
                        onProgressPct = { pct -> onProgress?.invoke(pct, stageLabel) },
                    )
                    if (!isStillValid()) {
                        VaultStorage.shredHeadAndDelete(stagedFile)
                        return@withContext RepairResult.Failed("Vault locked during repair", lockedDuringRepair = true)
                    }
                    if (!runOutcome.succeeded || runOutcome.newHeader == null) {
                        VaultStorage.shredHeadAndDelete(stagedFile)
                        lastFailureReason = runOutcome.errorReason ?: lastFailureReason
                        // If FFmpeg couldn't even read the input (e.g. non-seekable moov at EOF),
                        // retrying with a different audio encoder will fail the exact same way.
                        if (runOutcome.inputUnreadable) break
                        continue
                    }

                    onProgress?.invoke(98, "Verifying repaired video…")
                    val postProbe = try {
                        VaultFileCipher.verifyFirstChunkAndHeader(stagedFile, itemRoot, uuid)
                        probeEncryptedFileWithMedia3(
                            file = stagedFile,
                            rootKey = itemRoot,
                            uuid = uuid,
                            isActive = isStillValid,
                        )
                    } catch (t: Throwable) {
                        ContainerProbe(parseError = VideoPlayerUtil.sanitizeTechnicalErrorText(t.message) ?: "Verification failed")
                    }

                    val isMatroskaOut = mode == RemuxMode.LOSSLESS_MATROSKA || mode == RemuxMode.REBUILD_AAC_MATROSKA
                    val postOk = if (isMatroskaOut) {
                        postProbe.isPlayableMatroskaCandidate
                    } else {
                        postProbe.isPlayableMp4Candidate
                    }

                    if (postOk) {
                        committedMode = mode
                        committedHeader = runOutcome.newHeader
                        verifiedProbe = postProbe
                        break
                    } else {
                        VaultStorage.shredHeadAndDelete(stagedFile)
                        lastFailureReason = postProbe.parseError
                            ?: if (postProbe.needsAacConfigRebuild) "Audio header still incomplete" else "Repaired output failed verification"
                    }
                }

                val finalMode = committedMode
                val finalHeader = committedHeader
                val finalProbe = verifiedProbe
                if (finalMode == null || finalHeader == null) {
                    VaultStorage.shredHeadAndDelete(stagedFile)
                    return@withContext RepairResult.Failed(lastFailureReason)
                }

                // Atomically replace videoFile & refresh encrypted metadata under vault write admission.
                val swapped = session.withActiveLease { _ ->
                    VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                        if (!session.isActive() || !videoFile.exists() || !stagedFile.exists()) {
                            return@withVaultWriteAdmission false
                        }
                        if (!stagedFile.renameTo(videoFile)) {
                            return@withVaultWriteAdmission false
                        }
                        VaultStorage.normalizeTimestamp(videoFile)

                        // Update encrypted VaultItemMeta with refreshed size / mime / duration if needed
                        if (metaFile.exists()) {
                            val oldMetaBytes = VaultSidecarCrypto.readEncryptedFile(
                                sourceFile = metaFile,
                                rootKey = itemRoot,
                                itemId = uuid,
                                purpose = VaultSidecarCrypto.PURPOSE_META,
                            )
                            val updatedMeta = try {
                                val oldMeta = VaultItemMeta.fromJsonString(String(oldMetaBytes, StandardCharsets.UTF_8))
                                val isMkv = finalMode == RemuxMode.LOSSLESS_MATROSKA || finalMode == RemuxMode.REBUILD_AAC_MATROSKA
                                val targetMime = if (isMkv) "video/x-matroska" else "video/mp4"
                                val targetExt = if (isMkv) "mkv" else "mp4"
                                val updatedName = if (oldMeta.originalFileName.isNotBlank()) {
                                    val base = oldMeta.originalFileName.substringBeforeLast('.', oldMeta.originalFileName)
                                    "$base.$targetExt"
                                } else {
                                    "video.$targetExt"
                                }
                                val resolvedDur = when {
                                    oldMeta.durationMs > 0L -> oldMeta.durationMs
                                    (finalProbe?.durationMs ?: 0L) > 0L -> finalProbe!!.durationMs
                                    else -> 0L
                                }
                                oldMeta.copy(
                                    filesizeBytes = finalHeader.payloadLength,
                                    mimeType = targetMime,
                                    originalFileName = updatedName,
                                    durationMs = resolvedDur,
                                    cipherVersion = finalHeader.version,
                                )
                            } finally {
                                oldMetaBytes.fill(0)
                            }
                            val newMetaBytes = updatedMeta.toJsonString().toByteArray(StandardCharsets.UTF_8)
                            try {
                                VaultSidecarCrypto.writeEncryptedFile(
                                    targetFile = metaFile,
                                    rootKey = itemRoot,
                                    itemId = uuid,
                                    purpose = VaultSidecarCrypto.PURPOSE_META,
                                    plaintext = newMetaBytes,
                                )
                            } finally {
                                newMetaBytes.fill(0)
                            }
                        }
                        VaultStorage.normalizeTimestamp(itemsDir)
                        true
                    } ?: false
                }

                if (!swapped) {
                    VaultStorage.shredHeadAndDelete(stagedFile)
                    return@withContext RepairResult.Failed(
                        if (!isStillValid()) "Vault locked during repair" else "Could not finalize repaired video",
                        lockedDuringRepair = !isStillValid(),
                    )
                }

                VaultThumbnailCache.invalidate(uuid)
                onProgress?.invoke(100, "Done")
                RepairResult.Repaired(mode = finalMode, newSizeBytes = finalHeader.payloadLength)
            } catch (t: Throwable) {
                VaultStorage.shredHeadAndDelete(stagedFile)
                val locked = !session.isActive()
                val msg = if (locked) {
                    "Vault locked during repair"
                } else {
                    VideoPlayerUtil.sanitizeTechnicalErrorText(t.message) ?: "Unable to repair video"
                }
                RepairResult.Failed(msg, lockedDuringRepair = locked)
            } finally {
                VaultStorage.markSidecarTempInactive(stagedFile.name)
                VaultStorage.markIngestInactive(uuid)
                VaultStorage.releaseTempDirForJob(context, tempJobUuid)
                itemRoot.fill(0)
            }
        }
    }

    private data class PassOutcome(
        val succeeded: Boolean,
        val newHeader: VaultHeader? = null,
        val errorReason: String? = null,
        val inputUnreadable: Boolean = false,
    )

    private fun runSingleRamRemuxPass(
        ffmpegExe: String,
        mode: RemuxMode,
        sourceFile: File,
        stagedOutputFile: File,
        rootKey: ByteArray,
        uuid: String,
        sourcePayloadLength: Long,
        workDir: File,
        sessionGeneration: Long,
        startWipeGen: Long,
        context: Context,
        isStillValid: () -> Boolean,
        onProgressPct: (Int) -> Unit,
    ): PassOutcome {
        val unexpectedDiskWrite = AtomicBoolean(false)
        @Suppress("DEPRECATION")
        val observer = object : FileObserver(
            workDir.absolutePath,
            FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.MODIFY,
        ) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && path != ".nomedia") {
                    unexpectedDiskWrite.set(true)
                }
            }
        }

        val cmd = buildFfmpegRepairCommand(ffmpegExe = ffmpegExe, mode = mode, threads = 2)
        val pb = ProcessBuilder(cmd).apply {
            directory(workDir)
            val env = environment()
            RuntimeManager.getEnvironment().forEach { (k, v) ->
                if (v != null) env[k] = v
            }
            env["TMPDIR"] = workDir.absolutePath
            env["HOME"] = workDir.absolutePath
        }

        var process: Process? = null
        val emergencyCloser = Closeable {
            runCatching { process?.destroyForcibly() }
        }
        val cancelled = { !isStillValid() || unexpectedDiskWrite.get() }
        val stderrLines = StringBuilder()
        val feederError = AtomicReference<Throwable?>(null)

        try {
            observer.startWatching()
            val proc = pb.start()
            process = proc
            if (!VaultSessionManager.registerActiveResource(emergencyCloser, sessionGeneration)) {
                proc.destroyForcibly()
                return PassOutcome(succeeded = false, errorReason = "Vault is locked")
            }

            // Drain stderr asynchronously so FFmpeg never blocks on a full stderr pipe.
            val stderrThread = Thread({
                runCatching {
                    proc.errorStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val l = line!!.trim()
                            if (l.isNotEmpty() && stderrLines.length < 2048) {
                                if (stderrLines.isNotEmpty()) stderrLines.append('\n')
                                stderrLines.append(l.take(240))
                            }
                        }
                    }
                }
            }, "vault-repair-stderr").apply { isDaemon = true; start() }

            // Feed decrypted chunks directly into FFmpeg's anonymous kernel stdin pipe (pipe:0).
            val feederThread = Thread({
                var lastPct = -1
                try {
                    proc.outputStream.use { stdin ->
                        VaultFileCipher.decryptToStream(
                            file = sourceFile,
                            rootKey = rootKey,
                            uuid = uuid,
                            output = stdin,
                            onProgress = { written, total ->
                                if (total > 0L) {
                                    val pct = ((written * 94L) / total).toInt().coerceIn(1, 94)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgressPct(pct)
                                    }
                                }
                            },
                            isCancelled = cancelled,
                        )
                    }
                } catch (t: Throwable) {
                    feederError.set(t)
                    runCatching { proc.destroyForcibly() }
                }
            }, "vault-repair-stdin").apply { isDaemon = true; start() }

            // Read FFmpeg's anonymous kernel stdout pipe (pipe:1) directly into encrypted staged output.
            var encryptError: Throwable? = null
            var newHeader: VaultHeader? = null
            try {
                proc.inputStream.use { stdout ->
                    newHeader = VaultFileCipher.encryptStream(
                        input = stdout,
                        plaintextLength = VaultFileCipher.UNKNOWN_LENGTH,
                        outputFile = stagedOutputFile,
                        rootKey = rootKey,
                        uuid = uuid,
                        isCancelled = cancelled,
                        prepareParent = { parent ->
                            VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                                !cancelled() && (parent.exists() || parent.mkdirs())
                            } == true
                        },
                        commitFile = { tempFile, outputFile ->
                            VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                                !cancelled() && tempFile.renameTo(outputFile)
                            } == true
                        },
                    )
                }
            } catch (t: Throwable) {
                encryptError = t
                runCatching { proc.destroyForcibly() }
            }

            runCatching { feederThread.join(5_000L) }
            val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            runCatching { stderrThread.join(1_500L) }

            if (unexpectedDiskWrite.get()) {
                return PassOutcome(succeeded = false, errorReason = "Aborted: unexpected temporary file write")
            }
            if (cancelled()) {
                return PassOutcome(succeeded = false, errorReason = "Vault locked during repair")
            }

            val rawStderr = stderrLines.toString()
            val inputUnreadable = rawStderr.contains("moov atom not found", ignoreCase = true) ||
                rawStderr.contains("Invalid data found when processing input", ignoreCase = true) ||
                rawStderr.contains("partial file", ignoreCase = true)

            if (exitCode != 0 || encryptError != null || newHeader == null) {
                val friendlyErr = when {
                    rawStderr.contains("moov atom not found", ignoreCase = true) ||
                        rawStderr.contains("partial file", ignoreCase = true) ->
                        "Stream remux not supported for non-fragmented MP4 (moov at end)"
                    rawStderr.isNotBlank() -> {
                        val lastLine = rawStderr.lineSequence().lastOrNull { it.isNotBlank() }
                        RuntimeManager.classifyVaultStderrLine(lastLine.orEmpty())?.second
                            ?: VideoPlayerUtil.sanitizeTechnicalErrorText(lastLine)
                            ?: "FFmpeg remux failed (exit $exitCode)"
                    }
                    encryptError != null ->
                        VideoPlayerUtil.sanitizeTechnicalErrorText(encryptError.message) ?: "Remux stream failed"
                    feederError.get() != null ->
                        VideoPlayerUtil.sanitizeTechnicalErrorText(feederError.get()?.message) ?: "Source decrypt failed"
                    else -> "FFmpeg remux failed (exit $exitCode)"
                }
                return PassOutcome(
                    succeeded = false,
                    errorReason = friendlyErr,
                    inputUnreadable = inputUnreadable,
                )
            }

            // Sanity-check output isn't suspiciously truncated (< 10% of input for >= 1 MiB video)
            if (sourcePayloadLength >= 1_048_576L && newHeader.payloadLength < sourcePayloadLength / 10L) {
                return PassOutcome(
                    succeeded = false,
                    errorReason = "Remuxed output was truncated",
                )
            }

            return PassOutcome(succeeded = true, newHeader = newHeader)
        } finally {
            runCatching { observer.stopWatching() }
            VaultSessionManager.unregisterActiveResource(emergencyCloser)
            runCatching { process?.destroyForcibly() }
        }
    }

    @UnstableApi
    internal fun probeEncryptedFileWithMedia3(
        file: File,
        rootKey: ByteArray,
        uuid: String,
        isActive: () -> Boolean,
    ): ContainerProbe {
        val ds = LocalEncryptedFileDataSource(file, rootKey, uuid, isActive)
        var matchedExtractor: Extractor? = null
        return try {
            val uri = Uri.parse("vault://$uuid")
            val totalLength = ds.open(DataSpec(uri))
            var input = DefaultExtractorInput(ds, 0L, totalLength)
            val candidates = DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(false)
                .setMatroskaExtractorFlags(androidx.media3.extractor.mkv.MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
                .createExtractors(uri, emptyMap())
            for (candidate in candidates) {
                if (!isActive()) return ContainerProbe(parseError = "Vault locked")
                val ok = try {
                    candidate.sniff(input)
                } catch (_: Throwable) {
                    false
                } finally {
                    input.resetPeekPosition()
                }
                if (ok) {
                    matchedExtractor = candidate
                    break
                }
            }
            val extractor = matchedExtractor ?: return ContainerProbe(
                sniffed = false,
                parseError = "Unrecognized container format",
            )

            var videoMime: String? = null
            var audioMime: String? = null
            var audioHasInit = false
            var videoSamples = 0
            var audioSamples = 0
            var durationUs = 0L

            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    return object : TrackOutput {
                        override fun format(format: Format) {
                            when (type) {
                                C.TRACK_TYPE_VIDEO -> {
                                    if (videoMime == null) videoMime = format.sampleMimeType
                                }
                                C.TRACK_TYPE_AUDIO -> {
                                    if (audioMime == null) {
                                        audioMime = format.sampleMimeType
                                        audioHasInit = format.initializationData.isNotEmpty()
                                    }
                                }
                            }
                        }

                        override fun sampleData(
                            input: androidx.media3.common.DataReader,
                            length: Int,
                            allowEndOfInput: Boolean,
                            sampleDataPart: Int,
                        ): Int {
                            val skipBuf = ByteArray(minOf(length, 4096))
                            var remaining = length
                            var totalRead = 0
                            try {
                                while (remaining > 0) {
                                    val r = input.read(skipBuf, 0, minOf(remaining, skipBuf.size))
                                    if (r == C.RESULT_END_OF_INPUT) {
                                        return if (totalRead > 0) totalRead else if (allowEndOfInput) C.RESULT_END_OF_INPUT else throw java.io.EOFException()
                                    }
                                    totalRead += r
                                    remaining -= r
                                }
                                return totalRead
                            } finally {
                                skipBuf.fill(0)
                            }
                        }

                        override fun sampleData(
                            data: androidx.media3.common.util.ParsableByteArray,
                            length: Int,
                            sampleDataPart: Int,
                        ) {
                            data.skipBytes(length)
                        }

                        override fun sampleMetadata(
                            timeUs: Long,
                            flags: Int,
                            size: Int,
                            offset: Int,
                            cryptoData: TrackOutput.CryptoData?,
                        ) {
                            when (type) {
                                C.TRACK_TYPE_VIDEO -> videoSamples++
                                C.TRACK_TYPE_AUDIO -> audioSamples++
                            }
                        }
                    }
                }

                override fun endTracks() = Unit

                override fun seekMap(seekMap: SeekMap) {
                    val resolved = Media3SeekMapFix.resolveDurationUs(seekMap)
                    if (resolved > durationUs) durationUs = resolved
                }
            })

            val positionHolder = PositionHolder()
            var iterations = 0
            // Matroska emits 1 read() per EBML element and 60fps fMP4 fragments can hold 120-240
            // video samples before the audio traf, so allow up to 4,096 reads (< 25ms in RAM).
            while (iterations < 4_096 && isActive()) {
                iterations++
                val res = extractor.read(input, positionHolder)
                if (res == Extractor.RESULT_END_OF_INPUT) break
                if (res == Extractor.RESULT_SEEK) {
                    val seekPos = positionHolder.position
                    ds.close()
                    val newLen = ds.open(DataSpec(uri, seekPos, C.LENGTH_UNSET.toLong()))
                    val remainingTotal = if (newLen != C.LENGTH_UNSET.toLong()) seekPos + newLen else C.LENGTH_UNSET.toLong()
                    input = DefaultExtractorInput(ds, seekPos, remainingTotal)
                }
                val videoReady = videoMime != null && videoSamples >= 1
                val audioReady = audioMime == null || audioSamples >= 1
                if (videoReady && audioReady) break
            }

            ContainerProbe(
                sniffed = true,
                hasVideo = videoMime != null,
                videoMime = videoMime,
                videoSamplesRead = videoSamples,
                audioMime = audioMime,
                audioHasInitData = audioHasInit,
                audioSamplesRead = audioSamples,
                durationMs = if (durationUs > 0L) durationUs / 1_000L else 0L,
                parseError = null,
            )
        } catch (t: Throwable) {
            ContainerProbe(
                sniffed = matchedExtractor != null,
                parseError = VideoPlayerUtil.sanitizeTechnicalErrorText(t.message) ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { matchedExtractor?.release() }
            runCatching { ds.close() }
        }
    }

    /**
     * Private RAM-only random-access [BaseDataSource] reading directly from a specific encrypted
     * Vault container file (used strictly during in-process Media3 probing & post-repair checks).
     */
    @UnstableApi
    private class LocalEncryptedFileDataSource(
        private val file: File,
        private val rootKey: ByteArray,
        private val uuid: String,
        private val isActive: () -> Boolean,
    ) : BaseDataSource(false) {
        private var header: VaultHeader? = null
        private var itemKey: ByteArray? = null
        private var keySpec: SecretKeySpec? = null
        private var raf: RandomAccessFile? = null
        private var gcmCipher: Cipher? = null
        private var cachedChunkIndex: Long = -1L
        private var cachedChunkPlain: ByteArray? = null
        private var cachedChunkEnc: ByteArray? = null
        private var cachedChunkValidLen: Int = 0
        private var currentPosition: Long = 0L
        private var bytesRemaining: Long = 0L
        private var activeUri: Uri? = null

        override fun open(dataSpec: DataSpec): Long {
            close()
            if (!isActive()) throw IOException("Vault is locked")
            val hdr = VaultHeader.readAndVerify(file, rootKey)
            if (!VaultHeader.isAuthenticatedGcmVersion(hdr.version)) {
                throw IOException("Unsupported vault format version")
            }
            if (dataSpec.position < 0L || dataSpec.position > hdr.payloadLength) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            val derived = hdr.deriveItemKey(rootKey, uuid)
            try {
                header = hdr
                itemKey = derived
                keySpec = SecretKeySpec(derived, "AES")
                raf = RandomAccessFile(file, "r")
                gcmCipher = Cipher.getInstance("AES/GCM/NoPadding")
                cachedChunkPlain = ByteArray(hdr.chunkSize)
                cachedChunkEnc = ByteArray(hdr.chunkSize + VaultCryptoPrimitives.GCM_TAG_BYTES)
                cachedChunkIndex = -1L
                cachedChunkValidLen = 0
                currentPosition = dataSpec.position
                val available = hdr.payloadLength - dataSpec.position
                bytesRemaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(dataSpec.length, available)
                activeUri = dataSpec.uri
                return bytesRemaining
            } catch (t: Throwable) {
                close()
                if (t is IOException) throw t
                throw IOException("Failed to open encrypted probe source", t)
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!isActive()) {
                close()
                throw IOException("Vault locked")
            }
            if (length == 0) return 0
            if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
            val hdr = header ?: throw IOException("Probe source closed")
            val chunkSize = hdr.chunkSize.toLong()
            val chunkIndex = currentPosition / chunkSize
            val offsetInChunk = (currentPosition % chunkSize).toInt()
            if (cachedChunkIndex != chunkIndex) {
                loadChunk(hdr, chunkIndex)
            }
            val plain = cachedChunkPlain ?: throw IOException("Probe buffer cleared")
            val available = cachedChunkValidLen - offsetInChunk
            if (available <= 0) return C.RESULT_END_OF_INPUT
            val toCopy = minOf(length.toLong(), bytesRemaining, available.toLong()).toInt()
            System.arraycopy(plain, offsetInChunk, buffer, offset, toCopy)
            currentPosition += toCopy
            bytesRemaining -= toCopy
            return toCopy
        }

        private fun loadChunk(hdr: VaultHeader, chunkIndex: Long) {
            val randomAccess = raf ?: throw IOException("Closed")
            val spec = keySpec ?: throw IOException("Key zeroized")
            val cipher = gcmCipher ?: throw IOException("Cipher missing")
            val chunkSizeLong = hdr.chunkSize.toLong()
            val expectedPlainLen = minOf(chunkSizeLong, hdr.payloadLength - chunkIndex * chunkSizeLong).toInt()
            val encLen = expectedPlainLen + VaultCryptoPrimitives.GCM_TAG_BYTES
            val stride = chunkSizeLong + VaultCryptoPrimitives.GCM_TAG_BYTES.toLong()
            val fileOffset = VaultHeader.HEADER_SIZE.toLong() + chunkIndex * stride
            val encBuf = cachedChunkEnc ?: throw IOException("Enc buffer cleared")
            val plainOut = cachedChunkPlain ?: throw IOException("Plain buffer cleared")
            try {
                randomAccess.seek(fileOffset)
                randomAccess.readFully(encBuf, 0, encLen)
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    spec,
                    GCMParameterSpec(
                        VaultCryptoPrimitives.GCM_TAG_BITS,
                        VaultCryptoPrimitives.gcmChunkNonce(hdr.baseNonce, chunkIndex),
                    ),
                )
                cipher.updateAAD(VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex))
                val decLen = cipher.doFinal(encBuf, 0, encLen, plainOut, 0)
                if (decLen != expectedPlainLen) throw IOException("Chunk length mismatch")
                cachedChunkIndex = chunkIndex
                cachedChunkValidLen = decLen
            } finally {
                encBuf.fill(0, 0, encLen)
            }
        }

        override fun getUri(): Uri? = activeUri

        override fun close() {
            itemKey?.fill(0)
            itemKey = null
            keySpec = null
            cachedChunkPlain?.fill(0)
            cachedChunkPlain = null
            cachedChunkEnc?.fill(0)
            cachedChunkEnc = null
            cachedChunkIndex = -1L
            cachedChunkValidLen = 0
            gcmCipher = null
            header = null
            activeUri = null
            bytesRemaining = 0L
            runCatching { raf?.close() }
            raf = null
        }
    }
}
