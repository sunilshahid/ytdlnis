package com.deniscerri.ytdl.vault

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.preference.PreferenceManager
import androidx.work.WorkManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenCoordinator
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultDevicePepper
import com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Manages the app-private, backup-excluded directory layout for the Private Vault:
 * - `no_backup/vault/.nomedia`
 * - `no_backup/vault/vault_envelope.bin` (fixed 4096-byte opaque envelope)
 * - `no_backup/vault/cfg_0.bin` & `cfg_1.bin` (always-present 4096-byte opaque settings slots)
 * - `no_backup/vault/items/{uuid}.(video|meta|thumb|itemkey|wrap|fail|inflight).enc`
 *   (unified pool for primary items, decoy items, and indistinguishable chaff bundles)
 * - `no_backup/vault_tmp/{uuid}/` (isolated ephemeral Flow A yt-dlp/ffmpeg working dirs)
 */
object VaultStorage {

    private const val VAULT_DIR_NAME = "vault"
    private const val ITEMS_DIR_NAME = "items"
    private const val LEGACY_DECOY_ITEMS_DIR_NAME = "decoy_items"
    private const val TMP_DIR_NAME = "vault_tmp"
    private const val CLEANUP_PENDING_MARKER_NAME = "vault_cleanup_pending.marker"
    private const val ENVELOPE_OPAQUE_FILE_NAME = "vault_envelope.bin"
    private const val ENVELOPE_LEGACY_FILE_NAME = "vault_envelope.json"
    private const val SETTINGS_SLOT_0_FILE_NAME = "cfg_0.bin"
    private const val SETTINGS_SLOT_1_FILE_NAME = "cfg_1.bin"
    private const val LEGACY_SETTINGS_FILE_NAME = "vault_settings.enc"
    private const val LEGACY_DECOY_SETTINGS_FILE_NAME = "decoy_settings.enc"

    private const val CHAFF_TARGET_COUNT = 3
    private const val VIDEO_HEAD_SHRED_BYTES = 65_536L
    private const val SHRED_CHUNK_BYTES = 65_536
    private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** Monotonic epoch incremented on every full wipe so racing Flow A workers abort before finalizing. */
    val wipeGeneration = AtomicLong(0L)

    private val activeJobTempUuids = ConcurrentHashMap.newKeySet<String>()
    private val activeIngestUuids = ConcurrentHashMap.newKeySet<String>()
    private val activeSidecarTempNames = ConcurrentHashMap.newKeySet<String>()

    /**
     * Serializes auxiliary journal writes (`*.export.enc`, `*.trace.enc`) against Keystore key
     * deletion and directory erasure in [wipeEntireVault] so a stale operation can never recreate
     * a Keystore key or journal after wipe (R-06).
     *
     * Strict lock hierarchy (never reversed):
     * `envelopeLock` -> `journalWriteLock` -> `vaultFilesLock` -> `tempDirLock`.
     */
    internal val vaultFilesLock = ReentrantReadWriteLock()

    /**
     * Runs a fast vault file-write/rename admission check under the shared [vaultFilesLock] read
     * lock while guaranteeing [wipeEntireVault] cannot delete/re-create concurrently (VA-C02).
     * Returns `null` when the vault was wiped or has a cleanup pending.
     */
    internal inline fun <T> withVaultWriteAdmission(
        context: Context,
        expectedWipeGen: Long,
        block: () -> T,
    ): T? = vaultFilesLock.read {
        if (hasPendingCleanup(context) || wipeGeneration.get() != expectedWipeGen) {
            return@read null
        }
        block()
    }

    /**
     * Central export filename sanitizer (VA-H11): strips SAF document prefixes (`primary:Movies/...`)
     * and path separators, removes illegal filesystem characters, rejects `.`/`..`, and preserves
     * extension within 180 UTF-8 bytes.
     */
    internal fun sanitizeExportFileName(
        rawName: String?,
        fallbackTitle: String = "",
        mimeType: String = "video/mp4",
    ): String {
        val defaultExt = when (mimeType.trim().lowercase(java.util.Locale.ROOT)) {
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "video/x-msvideo" -> "avi"
            "video/3gpp" -> "3gp"
            else -> "mp4"
        }
        fun cleanLeaf(input: String): String {
            var leaf = input.trim()
                .substringAfterLast('/')
                .substringAfterLast('\\')
            // SAF ExternalStorageProvider lastPathSegment can look like "primary:clip.mp4"
            if (leaf.contains(':')) {
                val afterColon = leaf.substringAfterLast(':').trim()
                if (afterColon.isNotBlank()) leaf = afterColon
            }
            leaf = leaf.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
                .replace(Regex("""\s+"""), " ")
                .trim(' ', '.')
            if (leaf == "." || leaf == ".." || leaf.isBlank()) return ""
            return leaf
        }

        val cleanedRaw = rawName?.let(::cleanLeaf).orEmpty()
        val chosen = if (cleanedRaw.isNotEmpty()) {
            cleanedRaw
        } else {
            val base = cleanLeaf(fallbackTitle).ifEmpty { "Private Video" }
            if (base.contains('.')) base else "$base.$defaultExt"
        }

        val dot = chosen.lastIndexOf('.')
        val hasExt = dot > 0 && dot < chosen.length - 1 && (chosen.length - dot) <= 10
        val ext = if (hasExt) chosen.substring(dot) else ".$defaultExt"
        var base = (if (hasExt) chosen.substring(0, dot) else chosen).trim(' ', '.')
        if (base.isEmpty() || base == "." || base == "..") base = "Private Video"

        val maxBaseBytes = (180 - ext.toByteArray(Charsets.UTF_8).size).coerceAtLeast(16)
        if (base.toByteArray(Charsets.UTF_8).size > maxBaseBytes) {
            val sb = StringBuilder()
            var used = 0
            for (ch in base) {
                val len = ch.toString().toByteArray(Charsets.UTF_8).size
                if (used + len > maxBaseBytes) break
                sb.append(ch)
                used += len
            }
            base = sb.toString().trim(' ', '.').ifEmpty { "Private Video" }
        }
        return "$base$ext"
    }

    internal val journalWriteLock = Any()

    // Serializes registration + removal so the startup sweep can never delete a staging dir
    // between a worker registering its UUID and creating the directory (and vice versa).
    private val tempDirLock = Any()

    enum class RecoveryStage {
        WIPE_HOOK,
        PENDING_WIPE_CLEANUP,
        ORPHAN_TEMP_DIRS,
        INCOMPLETE_INGESTS,
        PENDING_ITEM_DELETES,
        PENDING_TRACE_CLEANUPS,
        INTERRUPTED_EXPORT_TEMPS,
    }

    data class StartupRecoveryResult(
        val completedStages: Set<RecoveryStage>,
        val failedStages: Map<RecoveryStage, String>,
        val incompleteStages: Map<RecoveryStage, Int> = emptyMap(),
    ) {
        val succeeded: Boolean get() = failedStages.isEmpty() && incompleteStages.isEmpty()
        val wipeCleanupFailed: Boolean get() = RecoveryStage.PENDING_WIPE_CLEANUP in failedStages
    }

    internal data class ExternalSweepOutcome(
        val unresolvedCount: Int,
        val verified: Boolean,
        val timedOut: Boolean = false,
        val error: String? = null,
    )

    internal const val EXTERNAL_SWEEP_TIMEOUT_MS = 2_000L
    private const val RECOVERY_RETRY_COOLDOWN_MS = 3_000L
    private val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recoveryLock = Any()
    private val completedRecoveryStages = LinkedHashSet<RecoveryStage>()
    private var activeRecoveryJob: Deferred<StartupRecoveryResult>? = null
    private var lastRecoveryResult: StartupRecoveryResult? = null
    private var lastRecoveryAttemptMs: Long = 0L

    /** Optional hook registered by VaultDownloadQueue so wipeEntireVault cancels vault downloads cleanly. */
    @Volatile
    var onWipeCancelQueue: ((Context) -> Unit)? = null

    fun isValidUuid(uuid: String?): Boolean = !uuid.isNullOrBlank() && UUID_REGEX.matches(uuid)

    fun vaultDir(context: Context, createIfMissing: Boolean = true): File =
        File(context.noBackupFilesDir, VAULT_DIR_NAME).apply {
            if (createIfMissing) {
                if (!exists()) mkdirs()
                ensureNoMedia(this)
            }
        }

    /**
     * Unified encrypted items pool. Both primary and decoy vaults share `no_backup/vault/items/`
     * so an examiner inspecting flash storage cannot detect a hidden primary vault when decoy
     * mode is unlocked.
     */
    fun itemsDir(
        context: Context,
        @Suppress("UNUSED_PARAMETER") decoy: Boolean = false,
        createIfMissing: Boolean = true
    ): File =
        File(vaultDir(context, createIfMissing = createIfMissing), ITEMS_DIR_NAME).apply {
            if (createIfMissing) {
                if (!exists()) mkdirs()
                ensureNoMedia(this)
            }
        }

    /** Legacy directory only checked during transparent one-time migration into unified `items/`. */
    fun legacyDecoyItemsDir(context: Context): File =
        File(File(context.noBackupFilesDir, VAULT_DIR_NAME), LEGACY_DECOY_ITEMS_DIR_NAME)

    fun tempRootDir(context: Context): File =
        File(context.noBackupFilesDir, TMP_DIR_NAME).apply {
            if (!exists()) mkdirs()
            ensureNoMedia(this)
        }

    /** True when [uuid] is currently registered as an in-process vault job staging dir. */
    fun isJobActive(uuid: String): Boolean = activeJobTempUuids.contains(uuid)

    /**
     * Read-only lookup for an existing job staging dir. Never calls `mkdirs()`, writes `.nomedia`,
     * or registers [jobUuid] in [activeJobTempUuids] (VA-C02 / HIGH-02).
     */
    fun existingTempDirForJob(context: Context, jobUuid: String): File =
        File(File(context.applicationContext.noBackupFilesDir, TMP_DIR_NAME), jobUuid)

    fun tempDirForJob(context: Context, jobUuid: String): File {
        synchronized(tempDirLock) {
            activeJobTempUuids.add(jobUuid)
            return File(tempRootDir(context), jobUuid).apply {
                if (!exists()) mkdirs()
                ensureNoMedia(this)
            }
        }
    }

    fun releaseTempDirForJob(context: Context, jobUuid: String) {
        synchronized(tempDirLock) {
            activeJobTempUuids.remove(jobUuid)
            runCatching { secureDeleteRecursively(File(tempRootDir(context), jobUuid)) }
        }
    }

    /** Opaque fixed-size 4096-byte binary envelope (`vault_envelope.bin`). Side-effect-free on reads. */
    fun envelopeFile(context: Context, createIfMissing: Boolean = false): File =
        File(vaultDir(context, createIfMissing = createIfMissing), ENVELOPE_OPAQUE_FILE_NAME)

    /** Legacy plaintext JSON envelope kept solely for transparent one-time migration & shredding. */
    fun legacyEnvelopeFile(context: Context, createIfMissing: Boolean = false): File =
        File(vaultDir(context, createIfMissing = createIfMissing), ENVELOPE_LEGACY_FILE_NAME)

    /** Fixed-size 4096-byte opaque settings slot file (`cfg_0.bin` or `cfg_1.bin`). */
    fun settingsSlotFile(context: Context, slotIndex: Int, createIfMissing: Boolean = false): File =
        File(
            vaultDir(context, createIfMissing = createIfMissing),
            if (slotIndex == 1) SETTINGS_SLOT_1_FILE_NAME else SETTINGS_SLOT_0_FILE_NAME
        )

    /** Legacy settings filenames kept solely for transparent one-time migration & shredding. */
    fun legacySettingsFile(context: Context, decoy: Boolean = false): File =
        File(
            vaultDir(context, createIfMissing = false),
            if (decoy) LEGACY_DECOY_SETTINGS_FILE_NAME else LEGACY_SETTINGS_FILE_NAME
        )

    /**
     * Ensures both `cfg_0.bin` and `cfg_1.bin` exist on disk at identical 4096-byte length,
     * initializing any absent slot with uniform cryptographic random chaff.
     */
    fun ensureBothSettingsSlotsExist(context: Context) {
        vaultDir(context, createIfMissing = true)
        for (slot in 0..1) {
            val f = settingsSlotFile(context, slot, createIfMissing = true)
            if (!f.exists() || f.length() != VaultSidecarCrypto.TARGET_SETTINGS_BYTES.toLong()) {
                runCatching {
                    val chaff = VaultCryptoPrimitives.randomBytes(VaultSidecarCrypto.TARGET_SETTINGS_BYTES)
                    try {
                        FileOutputStream(f).use { fos ->
                            fos.write(chaff)
                            fos.flush()
                            fos.fd.sync()
                        }
                    } finally {
                        chaff.fill(0)
                    }
                    normalizeTimestamp(f)
                }
            }
        }
        normalizeTimestamp(vaultDir(context, createIfMissing = false))
    }

    /**
     * Seeds indistinguishable random chaff bundles in `items/` (matching real `.video.enc`,
     * `.meta.enc`, `.thumb.enc`, `.itemkey.enc` sizes and epoch-0 timestamps) so undecryptable
     * bundles are always present even without a decoy vault.
     */
    fun seedChaffItemsIfNeeded(context: Context, count: Int = CHAFF_TARGET_COUNT) {
        runCatching {
            val dir = itemsDir(context)
            val existingMetaCount = dir.listFiles { _, name -> name.endsWith(".meta.enc") }?.size ?: 0
            if (existingMetaCount >= count) return
            val toCreate = count - existingMetaCount
            repeat(toCreate) {
                val uuid = UUID.randomUUID().toString()
                writeRandomFile(videoFile(dir, uuid), VaultHeader.PADDING_BOUNDARY_BYTES.toInt())
                writeRandomFile(metaFile(dir, uuid), VaultSidecarCrypto.TARGET_META_BYTES)
                writeRandomFile(thumbFile(dir, uuid), VaultSidecarCrypto.TARGET_THUMB_BYTES)
                writeRandomFile(itemKeyFile(dir, uuid), VaultSidecarCrypto.TARGET_ITEM_KEY_BYTES)
            }
            normalizeTimestamp(dir)
        }
    }

    /** Writes a random 64 KiB chaff thumbnail file (used when thumbnail extraction fails so bundle structure matches chaff). */
    fun writeChaffThumb(itemsDir: File, uuid: String) {
        runCatching {
            writeRandomFile(thumbFile(itemsDir, uuid), VaultSidecarCrypto.TARGET_THUMB_BYTES)
        }
    }

    private fun writeRandomFile(file: File, totalBytes: Int) {
        FileOutputStream(file).use { out ->
            var remaining = totalBytes
            while (remaining > 0) {
                val chunk = minOf(remaining, SHRED_CHUNK_BYTES)
                val rnd = VaultCryptoPrimitives.randomBytes(chunk)
                out.write(rnd)
                remaining -= chunk
            }
            out.flush()
            out.fd.sync()
        }
        normalizeTimestamp(file)
    }

    /**
     * One-time migration moving any legacy `decoy_items/` files into the unified `items/` pool
     * and securely removing the legacy `decoy_items/` folder so decoy structure never leaks on disk.
     */
    fun migrateLegacyDecoyDirIfPresent(context: Context) {
        runCatching {
            val legacyDir = legacyDecoyItemsDir(context)
            if (!legacyDir.exists() || !legacyDir.isDirectory) return
            val unified = itemsDir(context)
            legacyDir.listFiles()?.forEach { child ->
                if (child.isFile && child.name != ".nomedia") {
                    val dest = File(unified, child.name)
                    if (!dest.exists()) {
                        if (!child.renameTo(dest)) {
                            child.copyTo(dest, overwrite = true)
                            overwriteAndDelete(child)
                        }
                        normalizeTimestamp(dest)
                    } else {
                        overwriteAndDelete(child)
                    }
                }
            }
            secureDeleteRecursively(legacyDir)
            normalizeTimestamp(unified)
            normalizeTimestamp(vaultDir(context, createIfMissing = false))
        }
    }

    fun normalizeTimestamp(file: File) {
        runCatching { file.setLastModified(0L) }
    }

    fun videoFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.video.enc")
    fun metaFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.meta.enc")
    fun thumbFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.thumb.enc")
    fun itemKeyFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.itemkey.enc")
    fun wrappedKeyFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.wrap.enc")
    fun failedNoticeFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.fail.enc")
    fun inFlightStubFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.inflight.enc")
    fun ingestTxFile(itemsDir: File, uuid: String): File = File(itemsDir, "$uuid.ingest.tx")

    data class IngestRecoverySummary(
        val reclaimedIncompleteUuids: Int,
        val preservedCommittedUuids: Int,
        val sweptTempFiles: Int,
    )

    fun markIngestActive(uuid: String) {
        if (uuid.isNotBlank()) activeIngestUuids.add(uuid)
    }

    fun markIngestInactive(uuid: String) {
        activeIngestUuids.remove(uuid)
    }

    fun isIngestActive(uuid: String): Boolean = activeIngestUuids.contains(uuid)

    fun markSidecarTempActive(tempFileName: String) {
        if (tempFileName.isNotBlank()) activeSidecarTempNames.add(tempFileName)
    }

    fun markSidecarTempInactive(tempFileName: String) {
        activeSidecarTempNames.remove(tempFileName)
    }

    fun isSidecarTempActive(tempFileName: String): Boolean = activeSidecarTempNames.contains(tempFileName)

    /**
     * Must be called while holding [journalWriteLock]. Rejects auxiliary journal persistence or
     * Keystore key access if a wipe has occurred or is pending since [expectedWipeGen] (R-06).
     */
    internal fun assertJournalWriteAllowed(context: Context?, expectedWipeGen: Long) {
        check(Thread.holdsLock(journalWriteLock))
        if (wipeGeneration.get() != expectedWipeGen) {
            throw IOException("Vault wiped during operation; refusing to persist recovery journal")
        }
        if (context != null && hasPendingCleanup(context)) {
            throw IOException("Vault wipe cleanup pending; refusing to persist recovery journal")
        }
    }

    /**
     * Bounded wait for in-flight exports/trace cleanups to finish abort rollback during wipe.
     * Callers MUST NOT hold [journalWriteLock] while waiting (R-06).
     */
    internal fun awaitActiveTransactionsDrain(
        timeoutMs: Long = 2_000L,
        pollIntervalMs: Long = 15L,
        isIdle: () -> Boolean,
    ): Boolean {
        check(!Thread.holdsLock(journalWriteLock))
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!isIdle()) {
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(pollIntervalMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return isIdle()
            }
        }
        return true
    }

    /**
     * Runs a pre-wipe external cleanup sweep on an isolated daemon worker with a strict timeout
     * bound so a hung SAF/removable-storage provider can never delay cryptographic key destruction
     * inside [wipeEntireVault] (R-06).
     */
    internal fun runBoundedExternalSweep(
        timeoutMs: Long = EXTERNAL_SWEEP_TIMEOUT_MS,
        sweep: () -> ExternalSweepOutcome,
    ): ExternalSweepOutcome {
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<ExternalSweepOutcome?>(null)
        val errorRef = AtomicReference<Throwable?>(null)
        val worker = Thread(
            {
                try {
                    resultRef.set(sweep())
                } catch (t: Throwable) {
                    errorRef.set(t)
                } finally {
                    latch.countDown()
                }
            },
            "vault-wipe-ext-sweep",
        ).apply { isDaemon = true }
        worker.start()

        val finished = try {
            latch.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            worker.interrupt()
            return ExternalSweepOutcome(
                unresolvedCount = 1,
                verified = false,
                timedOut = true,
                error = "external_sweep_timeout",
            )
        }
        errorRef.get()?.let { err ->
            return ExternalSweepOutcome(
                unresolvedCount = 1,
                verified = false,
                timedOut = false,
                error = err.javaClass.simpleName,
            )
        }
        return resultRef.get() ?: ExternalSweepOutcome(
            unresolvedCount = 1,
            verified = false,
            timedOut = false,
            error = "external_sweep_empty",
        )
    }

    /**
     * Runs all crash-recovery stages inside an application-owned coroutine scope (immune to caller
     * cancellation), isolating each stage so a single failure never skips later stages, and allowing
     * controlled selective retry of failed or incomplete stages (e.g. disconnected removable storage)
     * on subsequent calls (R-05, M-07).
     */
    suspend fun runStartupRecoveryOnce(
        context: Context,
        forceRetryFailed: Boolean = false,
    ): StartupRecoveryResult {
        val appCtx = context.applicationContext
        return runStartupRecoveryInternal(
            forceRetryFailed = forceRetryFailed,
            stages = listOf(
                RecoveryStage.WIPE_HOOK to {
                    com.deniscerri.ytdl.vault.download.VaultDownloadQueue.registerWipeHook()
                    0
                },
                RecoveryStage.PENDING_WIPE_CLEANUP to {
                    val res = retryPendingCleanupIfNeeded(appCtx)
                    if (res != null && !res.allClean) {
                        throw IOException("Pending vault wipe incomplete: ${res.errors.joinToString()}")
                    }
                    0
                },
                RecoveryStage.ORPHAN_TEMP_DIRS to {
                    wipeOrphanedTempDirs(appCtx)
                    0
                },
                RecoveryStage.INCOMPLETE_INGESTS to {
                    recoverIncompleteIngests(appCtx)
                    0
                },
                RecoveryStage.PENDING_ITEM_DELETES to {
                    VaultRepository.cleanupPendingItemDeletes(appCtx)
                },
                RecoveryStage.PENDING_TRACE_CLEANUPS to {
                    com.deniscerri.ytdl.vault.ingest.VaultImporter.retryPendingTraceCleanupsReturningRemaining(appCtx)
                },
                RecoveryStage.INTERRUPTED_EXPORT_TEMPS to {
                    val summary = VaultRepository.cleanupInterruptedExportTempsDetailed(appCtx)
                    summary.pendingRetry + summary.needsUserAttention
                },
            ),
        )
    }

    /**
     * Suspends until startup recovery completes (triggering recovery lazily on an app-owned scope
     * if needed). Fails closed if critical pending-wipe cleanup did not succeed; non-wipe stage
     * failures or remaining external-storage retries do not brick Vault access and are selectively
     * retried on later calls.
     */
    suspend fun awaitStartupRecovery(context: Context): StartupRecoveryResult {
        val res = runStartupRecoveryOnce(context, forceRetryFailed = false)
        if (res.wipeCleanupFailed || hasPendingCleanup(context)) {
            throw IllegalStateException("Vault wipe cleanup is incomplete and must finish before vault operations")
        }
        return res
    }

    internal suspend fun runStartupRecoveryInternal(
        forceRetryFailed: Boolean = false,
        nowMs: () -> Long = { System.currentTimeMillis() },
        stages: List<Pair<RecoveryStage, suspend () -> Int>>,
    ): StartupRecoveryResult {
        val jobToAwait: Deferred<StartupRecoveryResult> = synchronized(recoveryLock) {
            val running = activeRecoveryJob
            if (running != null && running.isActive) {
                running
            } else {
                val previous = lastRecoveryResult
                if (previous != null && previous.succeeded) {
                    return previous
                }
                if (
                    !forceRetryFailed &&
                    previous != null &&
                    !previous.wipeCleanupFailed &&
                    (nowMs() - lastRecoveryAttemptMs) < RECOVERY_RETRY_COOLDOWN_MS
                ) {
                    return previous
                }
                val pendingStages = stages.filter { (stage, _) -> stage !in completedRecoveryStages }
                val started = recoveryScope.async {
                    val failed = LinkedHashMap<RecoveryStage, String>()
                    val incomplete = LinkedHashMap<RecoveryStage, Int>()
                    for ((stage, action) in pendingStages) {
                        try {
                            val remaining = action().coerceAtLeast(0)
                            if (remaining == 0) {
                                synchronized(recoveryLock) {
                                    completedRecoveryStages.add(stage)
                                }
                            } else {
                                incomplete[stage] = remaining
                            }
                        } catch (t: Throwable) {
                            failed[stage] = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                        }
                    }
                    synchronized(recoveryLock) {
                        val result = StartupRecoveryResult(
                            completedStages = completedRecoveryStages.toSet(),
                            failedStages = failed.toMap(),
                            incompleteStages = incomplete.toMap(),
                        )
                        lastRecoveryResult = result
                        lastRecoveryAttemptMs = nowMs()
                        activeRecoveryJob = null
                        result
                    }
                }
                activeRecoveryJob = started
                started
            }
        }
        // Cancelling a caller's await() cancels ONLY the caller, never the app-owned recovery job.
        return jobToAwait.await()
    }

    /** Test seam resetting startup recovery state for isolated JVM boundary tests. */
    internal fun resetStartupRecoveryForTest(markSucceeded: Boolean = false) {
        synchronized(recoveryLock) {
            activeRecoveryJob?.cancel()
            activeRecoveryJob = null
            completedRecoveryStages.clear()
            if (markSucceeded) {
                completedRecoveryStages.addAll(RecoveryStage.entries)
                lastRecoveryResult = StartupRecoveryResult(
                    completedStages = RecoveryStage.entries.toSet(),
                    failedStages = emptyMap(),
                )
            } else {
                lastRecoveryResult = null
            }
            lastRecoveryAttemptMs = 0L
        }
    }

    internal fun currentStartupRecoveryResultForTest(): StartupRecoveryResult? =
        synchronized(recoveryLock) { lastRecoveryResult }

    /**
     * Begins a durable ingest transaction (M-03) by creating an opaque `{uuid}.ingest.tx` marker
     * before writing bulk encrypted media. Startup recovery uses this marker to reclaim partial
     * files left behind by a mid-ingest crash without ever touching chaff, legacy, or committed items.
     */
    fun beginIngestTransaction(itemsDir: File, uuid: String): File {
        markIngestActive(uuid)
        itemsDir.mkdirs()
        val txFile = ingestTxFile(itemsDir, uuid)
        FileOutputStream(txFile).use { fos ->
            fos.write(VaultCryptoPrimitives.randomBytes(16))
            fos.flush()
            fos.fd.sync()
        }
        normalizeTimestamp(txFile)
        normalizeTimestamp(itemsDir)
        return txFile
    }

    /** Marks a durable ingest transaction complete by removing `{uuid}.ingest.tx`. */
    fun commitIngestTransaction(itemsDir: File, uuid: String) {
        val txFile = ingestTxFile(itemsDir, uuid)
        if (txFile.exists()) {
            overwriteAndDelete(txFile)
        }
        normalizeTimestamp(itemsDir)
    }

    /**
     * Startup recovery for interrupted Flow A / Flow B vault ingests (M-03).
     *
     * Rules:
     * 1. Sweeps leftover `*.writing` and `*.tmp` staging files inside `itemsDir` (never used by
     *    committed, legacy, or chaff entries), skipping any UUID actively running in-process.
     * 2. For every leftover `{uuid}.ingest.tx`:
     *    - If the full 4-file committed bundle (`video.enc`, `meta.enc`, `thumb.enc`, plus
     *      `wrap.enc` or `itemkey.enc`) already exists on disk, the crash happened right before
     *      marker deletion: **preserve all 4 committed files** and remove only `.ingest.tx`.
     *    - Otherwise, the bundle is genuinely incomplete: securely delete only that UUID's
     *      partial files and `.ingest.tx`.
     */
    fun recoverIncompleteIngests(context: Context): IngestRecoverySummary {
        val itemsDir = itemsDir(context, createIfMissing = false)
        return recoverIncompleteIngestsInDir(itemsDir)
    }

    internal fun recoverIncompleteIngestsInDir(itemsDir: File): IngestRecoverySummary {
        if (!itemsDir.exists() || !itemsDir.isDirectory) {
            return IngestRecoverySummary(0, 0, 0)
        }
        var sweptTemps = 0
        var preserved = 0
        var reclaimed = 0

        // 1) Sweep incomplete atomic-write temp files (`*.writing` / `*.tmp`) in itemsDir.
        itemsDir.listFiles { _, name -> name.endsWith(".writing") || name.endsWith(".tmp") }
            ?.forEach { temp ->
                if (isSidecarTempActive(temp.name)) return@forEach
                val prefixUuid = temp.name.substringBefore('.')
                if (isValidUuid(prefixUuid) && isIngestActive(prefixUuid)) return@forEach
                if (temp.name.contains(".video.enc.")) {
                    shredHeadAndDelete(temp)
                } else {
                    overwriteAndDelete(temp, renameAfterZero = false)
                }
                sweptTemps++
            }

        // 2) Reconcile leftover `{uuid}.ingest.tx` transaction markers.
        itemsDir.listFiles { _, name -> name.endsWith(".ingest.tx") }
            ?.forEach { txFile ->
                val uuid = txFile.name.removeSuffix(".ingest.tx")
                if (!isValidUuid(uuid) || isIngestActive(uuid)) return@forEach

                val video = videoFile(itemsDir, uuid)
                val meta = metaFile(itemsDir, uuid)
                val thumb = thumbFile(itemsDir, uuid)
                val wrap = wrappedKeyFile(itemsDir, uuid)
                val itemKey = itemKeyFile(itemsDir, uuid)

                val bundleComplete =
                    video.exists() && video.length() > VaultHeader.HEADER_SIZE &&
                        meta.exists() && meta.length() > 0L &&
                        thumb.exists() && thumb.length() > 0L &&
                        ((wrap.exists() && wrap.length() > 0L) || (itemKey.exists() && itemKey.length() > 0L))

                if (bundleComplete) {
                    // Crash occurred after final key commit and before txFile unlink — NEVER delete valid data!
                    overwriteAndDelete(txFile)
                    preserved++
                } else {
                    shredHeadAndDelete(video)
                    overwriteAndDelete(meta)
                    overwriteAndDelete(thumb)
                    overwriteAndDelete(wrap)
                    overwriteAndDelete(itemKey)
                    overwriteAndDelete(txFile)
                    reclaimed++
                }
            }

        if (sweptTemps > 0 || preserved > 0 || reclaimed > 0) {
            normalizeTimestamp(itemsDir)
        }
        return IngestRecoverySummary(
            reclaimedIncompleteUuids = reclaimed,
            preservedCommittedUuids = preserved,
            sweptTempFiles = sweptTemps,
        )
    }

    fun pendingCleanupDir(context: Context, createIfMissing: Boolean = true): File {
        val dir = File(vaultDir(context, createIfMissing), "pending_cleanup")
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
            ensureNoMedia(dir)
            normalizeTimestamp(dir)
        }
        return dir
    }

    /**
     * Sweeps any orphaned `noBackupFilesDir/vault_tmp/<uuid>` staging folders left behind by a kill
     * or crash while skipping any job currently running in-process.
     */
    fun wipeOrphanedTempDirs(context: Context) {
        runCatching {
            val root = File(context.noBackupFilesDir, TMP_DIR_NAME)
            if (!root.exists()) return
            val children = root.listFiles() ?: return
            children.forEach { child ->
                if (child.name == ".nomedia") return@forEach
                synchronized(tempDirLock) {
                    if (child.isDirectory && isJobActive(child.name)) return@forEach
                    secureDeleteRecursively(child)
                }
            }
        }
    }

    fun cleanupPendingMarkerFile(context: Context): File =
        File(context.applicationContext.noBackupFilesDir, CLEANUP_PENDING_MARKER_NAME)

    fun hasPendingCleanup(context: Context): Boolean =
        cleanupPendingMarkerFile(context).exists()

    /** Retries an interrupted or incomplete Vault wipe on startup before exposing Vault UI. */
    internal fun retryPendingCleanupIfNeeded(context: Context): VaultWipeResult? =
        synchronized(VaultRepository.envelopeLock) {
            if (!hasPendingCleanup(context)) return null
            wipeEntireVault(context)
        }

    private fun generationFile(context: Context) = File(context.noBackupFilesDir, "vault_generation")

    internal fun beginGeneration(context: Context) {
        check(Thread.holdsLock(VaultRepository.envelopeLock))
        check(!hasPendingCleanup(context) && !VaultRepository.isInitialized(context))
        val dir = vaultDir(context, createIfMissing = false)
        if (dir.exists()) {
            val hasRecoverableMedia = dir.walkTopDown().any { f ->
                f.isFile && (f.name.endsWith(".video.enc") || f.name == ENVELOPE_OPAQUE_FILE_NAME || f.name == ENVELOPE_LEGACY_FILE_NAME)
            }
            val onlyEmptyOrNoMedia = dir.walkTopDown().all { f ->
                f.isDirectory || f.name == ".nomedia"
            }
            if (!onlyEmptyOrNoMedia) {
                check(!hasRecoverableMedia) {
                    "Incomplete vault. Existing files must be recovered before setup."
                }
                // VA-C02: Self-heal unreferenced non-media remnants (e.g. post-wipe `.nomedia`,
                // orphaned `.tmp`, or stale notice files when no envelope or `.video.enc` exists)
                // so Vault setup is never permanently bricked.
                val cleaned = wipeDirectoriesAndVerify(
                    vaultDir = dir,
                    tmpDir = File(context.applicationContext.noBackupFilesDir, TMP_DIR_NAME),
                )
                check(cleaned.allClean) {
                    "Incomplete vault. Existing files must be recovered before setup."
                }
            }
        }
        FileOutputStream(generationFile(context)).use {
            it.write(java.util.UUID.randomUUID().toString().toByteArray())
            it.fd.sync()
        }
    }

    internal fun markerMatches(marker: File, generation: String): Boolean =
        !marker.exists() || runCatching { marker.readText() == generation }.getOrDefault(false)

    /**
     * Validates whether a wipe may proceed given [marker], [genFile], and envelope files (CRIT-03):
     * - No marker: fresh wipe allowed.
     * - Marker + genFile present: allowed ONLY when marker UUID matches `genFile` (prevents an old
     *   stale marker from targeting a replacement vault).
     * - Marker present + genFile absent: allowed ONLY when no replacement vault envelope exists
     *   (recovers cleanly from a crash during finalization after `genFile` was removed).
     */
    internal fun isWipeMarkerAuthorized(
        marker: File,
        genFile: File,
        envFile: File,
        legacyEnvFile: File,
    ): Boolean {
        if (!marker.exists()) return true
        if (genFile.exists()) {
            val gen = runCatching { genFile.readText() }.getOrNull()
            return !gen.isNullOrBlank() && markerMatches(marker, gen)
        }
        return !envFile.exists() && !legacyEnvFile.exists()
    }

    /**
     * Finalizes a verified-clean wipe in crash-safe order (CRIT-03):
     * 1. Delete and verify `!marker.exists()` FIRST.
     * 2. Delete [genFile] ONLY AFTER [marker] is gone.
     * That way a crash between steps leaves either a retryable matching `(marker, genFile)` pair
     * or zero marker — never an unmatchable orphan marker.
     */
    internal fun finalizeWipeMarkers(marker: File, genFile: File): Boolean {
        val markerGone = runCatching { (!marker.exists() || marker.delete()) && !marker.exists() }
            .getOrDefault(false)
        if (!markerGone) return false
        if (genFile.exists()) {
            runCatching { overwriteAndDelete(genFile, renameAfterZero = false) }
        }
        return true
    }

    /**
     * Pure directory wipe + verification helper (used by [wipeEntireVault] and isolated JVM tests).
     * Never silently swallows deletion failures; reports every surviving path and error.
     */
    internal fun wipeDirectoriesAndVerify(vaultDir: File, tmpDir: File): VaultWipeResult {
        val errors = mutableListOf<String>()
        runCatching { secureDeleteVaultDirectory(vaultDir) }
            .onFailure { errors.add("vault_dir:${it.javaClass.simpleName}:${it.message.orEmpty()}") }
        runCatching { secureDeleteRecursively(tmpDir) }
            .onFailure { errors.add("tmp_dir:${it.javaClass.simpleName}:${it.message.orEmpty()}") }

        val remaining = mutableListOf<String>()
        if (vaultDir.exists()) {
            remaining.add(vaultDir.name)
            vaultDir.walkTopDown().maxDepth(3).filter { it != vaultDir }.take(10).forEach {
                remaining.add("${vaultDir.name}/${it.relativeTo(vaultDir).path}")
            }
        }
        if (tmpDir.exists()) {
            remaining.add(tmpDir.name)
            tmpDir.walkTopDown().maxDepth(3).filter { it != tmpDir }.take(10).forEach {
                remaining.add("${tmpDir.name}/${it.relativeTo(tmpDir).path}")
            }
        }
        return VaultWipeResult(
            allClean = remaining.isEmpty() && errors.isEmpty(),
            remainingPaths = remaining,
            errors = errors,
        )
    }

    /**
     * Completely destroys every vault file, key sidecar, staging temp dir, pending queue,
     * observe vault traces, and keystore handle, returning a verified [VaultWipeResult].
     * Persists a cleanup-pending marker until full destruction is verified so interrupted or
     * partially failed wipes are automatically retried on next startup (M-04).
     */
    internal fun wipeEntireVault(context: Context): VaultWipeResult {
        check(Thread.holdsLock(VaultRepository.envelopeLock))
        wipeGeneration.incrementAndGet()
        val appCtx = context.applicationContext
        val marker = cleanupPendingMarkerFile(appCtx)
        val errors = mutableListOf<String>()

        VaultSessionManager.lockAndZeroize()
        val genFile = generationFile(appCtx)
        val envFile = envelopeFile(appCtx, createIfMissing = false)
        val legacyEnvFile = legacyEnvelopeFile(appCtx, createIfMissing = false)
        if (!isWipeMarkerAuthorized(marker, genFile, envFile, legacyEnvFile)) {
            return VaultWipeResult(false, emptyList(), listOf("generation_mismatch"), externalCleanupVerified = false)
        }
        val generation = runCatching {
            if (genFile.exists()) genFile.readText() else "pending"
        }.getOrNull()
        if (generation.isNullOrBlank()) {
            return VaultWipeResult(false, emptyList(), listOf("generation_mismatch"), externalCleanupVerified = false)
        }
        if (!marker.exists()) runCatching {
            val tmp = File(marker.parentFile, marker.name + ".writing")
            FileOutputStream(tmp).use { fos ->
                fos.write(generation.toByteArray())
                fos.flush()
                fos.fd.sync()
            }
            check(tmp.renameTo(marker))
        }.getOrElse {
            return VaultWipeResult(false, emptyList(), listOf("marker_write"), externalCleanupVerified = false)
        }
        runCatching { onWipeCancelQueue?.invoke(appCtx) }
            .onFailure { errors.add("cancel_queue:${it.javaClass.simpleName}") }
        // VA-H03: Always cancel vault WorkManager jobs and volatile pending store even on cold-start
        // wipes triggered before VaultDownloadQueue registers `onWipeCancelQueue`.
        runCatching {
            val wm = WorkManager.getInstance(appCtx)
            wm.cancelAllWorkByTag(com.deniscerri.ytdl.vault.download.VaultDownloadQueue.WORK_TAG)
            wm.cancelAllWorkByTag("vault_download")
            wm.cancelUniqueWork(com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.UNIQUE_WORK_NAME)
        }.onFailure { errors.add("cancel_wm:${it.javaClass.simpleName}") }
        runCatching { com.deniscerri.ytdl.vault.ingest.VaultPendingDownloadStore.clearAll() }
        runCatching { com.deniscerri.ytdl.ui.compose.components.DownloadPreviewMemoryCache.clear() }
        runCatching { com.deniscerri.ytdl.util.CrashListener.clearBreadcrumbs() }

        // R-06 / VA-C02: Bounded shutdown wait (without holding journalWriteLock or vaultFilesLock)
        // so in-flight export/trace/ingest rollbacks triggered by lockAndZeroize() and queue cancel
        // can finish cleanly before we sweep journals and destroy Keystore keys.
        awaitActiveTransactionsDrain(
            timeoutMs = 2_000L,
            isIdle = {
                VaultRepository.activeExportTxIds.isEmpty() &&
                    com.deniscerri.ytdl.vault.ingest.VaultImporter.activeTraceCleanupUuids.isEmpty() &&
                    activeIngestUuids.isEmpty() &&
                    activeJobTempUuids.isEmpty()
            },
        )

        // Bounded best-effort pre-key-deletion sweep of unpublished external export temps and trace
        // records (never deletes PUBLISHED user exports). A hung SAF/removable-storage provider is
        // cut off after EXTERNAL_SWEEP_TIMEOUT_MS so cryptographic erasure is never delayed, while
        // any timeout or exception explicitly sets externalCleanupVerified = false (R-06).
        val sweepOutcome = runBoundedExternalSweep(timeoutMs = EXTERNAL_SWEEP_TIMEOUT_MS) {
            var sweepOk = true
            var unresolved = 0
            val exportSweep = runCatching {
                VaultRepository.cleanupInterruptedExportTempsDetailed(appCtx, persistRetryUpdates = false)
            }.onFailure {
                sweepOk = false
            }.getOrNull()
            if (exportSweep != null) {
                unresolved += exportSweep.pendingRetry + exportSweep.needsUserAttention + exportSweep.abandonedByTtl
            }
            val traceRemaining = runCatching {
                runBlocking(Dispatchers.IO) {
                    com.deniscerri.ytdl.vault.ingest.VaultImporter.retryPendingTraceCleanupsReturningRemaining(appCtx)
                }
            }.onFailure {
                sweepOk = false
            }.getOrNull()
            if (traceRemaining != null) {
                unresolved += traceRemaining
            }
            unresolved += VaultRepository.activeExportTxIds.size +
                com.deniscerri.ytdl.vault.ingest.VaultImporter.activeTraceCleanupUuids.size
            ExternalSweepOutcome(
                unresolvedCount = unresolved,
                verified = sweepOk && unresolved == 0,
                error = if (sweepOk) null else "external_sweep_error",
            )
        }
        val unresolvedExternal = sweepOutcome.unresolvedCount
        val externalVerified = sweepOutcome.verified && unresolvedExternal == 0

        // Coordinate Keystore key destruction + vault directory wipe under journalWriteLock and
        // vaultFilesLock.write so no stale operation can recreate a Keystore key, journal, sidecar,
        // or `.nomedia` after erasure (R-06, VA-C02, VA-H03).
        val dirResult = synchronized(journalWriteLock) {
            vaultFilesLock.write {
                wipeGeneration.incrementAndGet()
                runCatching { check(VaultBiometrics.deleteKey(appCtx)) }
                    .onFailure { errors.add("bio_key:${it.javaClass.simpleName}") }
                runCatching { check(VaultDevicePepper.deleteKey()) }
                    .onFailure { errors.add("pepper_key:${it.javaClass.simpleName}") }
                runCatching { check(VaultEnvelopeCodec.deleteKey()) }
                    .onFailure { errors.add("envelope_key:${it.javaClass.simpleName}") }
                runCatching { PoTokenCoordinator.clearPlayerTokenCache() }
                runCatching { com.deniscerri.ytdl.search.SemanticSearchEngine.invalidateSettingsCache(appCtx) }

                // Purge default prefs markers linking Observe Sources to the Private Vault.
                runCatching {
                    PreferenceManager.getDefaultSharedPreferences(appCtx).edit()
                        .remove("observe_default_vault_target")
                        .commit().also { check(it) }
                }.onFailure { errors.add("prefs:${it.javaClass.simpleName}") }

                // Purge vault-related Room rows, Observe alarms/workers, and separate Observe prefs,
                // plus checkpoint WAL (VA-H03).
                val dbPurge: suspend () -> Unit = {
                    val db = DBManager.getInstance(appCtx)
                    runCatching { db.downloadDao.deleteAllVaultDownloads() }
                        .onFailure { errors.add("db_downloads:${it.javaClass.simpleName}") }
                    runCatching {
                        val scheduler = com.deniscerri.ytdl.util.ObserveAlarmScheduler(appCtx)
                        val vaultSources = db.observeSourcesDao.getAllSources()
                            .filter { it.downloadItemTemplate.vaultMode }
                        for (src in vaultSources) {
                            runCatching { scheduler.cancel(src.id) }
                            runCatching {
                                com.deniscerri.ytdl.util.ObserveNetworkGuard.clearSourceMeta(appCtx, src.id)
                            }
                            db.observeSourcesDao.delete(src.id)
                        }
                    }.onFailure { errors.add("db_observe:${it.javaClass.simpleName}") }
                    runCatching {
                        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
                    }.onFailure { errors.add("db_wal:${it.javaClass.simpleName}") }
                }
                runCatching { runBlocking(Dispatchers.IO) { dbPurge() } }
                    .onFailure { errors.add("db_purge") }

                runCatching { WorkManager.getInstance(appCtx).pruneWork() }

                // CRIT-04: Wipe linked Confidential Browser encrypted blobs & metadata alongside
                // Private Vault so Stealth mode does not leak and recreating Vault never triggers
                // an AEADBadTagException crash loop in `:cb`.
                runCatching {
                    val cbMeta = com.deniscerri.ytdl.cb.CbStorage.loadPublicMeta(appCtx)
                    if (cbMeta.initialized && cbMeta.authMode == com.deniscerri.ytdl.cb.CbAuthMode.LINKED_TO_VAULT) {
                        com.deniscerri.ytdl.cb.CbStorage.wipeAllBrowserData(appCtx)
                    }
                }.onFailure { errors.add("cb_wipe:${it.javaClass.simpleName}") }

                // Cryptographically shred key sidecars, envelopes, settings, and video headers before deletion.
                synchronized(tempDirLock) {
                    val res = wipeDirectoriesAndVerify(
                        vaultDir = File(appCtx.noBackupFilesDir, VAULT_DIR_NAME),
                        tmpDir = File(appCtx.noBackupFilesDir, TMP_DIR_NAME),
                    )
                    activeJobTempUuids.clear()
                    res
                }
            }
        }

        val allErrors = errors.apply { addAll(dirResult.errors) }
        var verifiedClean = dirResult.remainingPaths.isEmpty() && allErrors.isEmpty()
        if (verifiedClean) {
            verifiedClean = finalizeWipeMarkers(marker, genFile)
            if (!verifiedClean) errors.add("marker_delete")
        }
        return VaultWipeResult(
            allClean = verifiedClean,
            remainingPaths = dirResult.remainingPaths,
            errors = allErrors,
            unresolvedExternalCount = unresolvedExternal,
            externalCleanupVerified = externalVerified,
        )
    }

    fun ensureNoMedia(dir: File) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val nomedia = File(dir, ".nomedia")
            if (!nomedia.exists()) nomedia.createNewFile()
            normalizeTimestamp(nomedia)
            normalizeTimestamp(dir)
        }
    }

    /**
     * Syncs a file descriptor to storage using `Os.fsync(fd)` on Android so the exact kernel
     * `ErrnoException.errno` is preserved (R-02).
     *
     * When [allowUnsupported] is true (SAF/MediaStore provider FDs), ONLY positively identified
     * unsupported-operation errnos (`EINVAL`, `EOPNOTSUPP`, `ENOSYS`) are tolerated; real or
     * indeterminate failures (`EIO`, `ENOSPC`, `EDQUOT`, `EROFS`, `EBADF`, `SyncFailedException`,
     * or unknown errnos) ALWAYS throw so the caller preserves the encrypted vault copy.
     */
    fun syncFileDescriptor(fd: FileDescriptor, allowUnsupported: Boolean = false) {
        syncFileDescriptorInternal(
            fd = fd,
            allowUnsupported = allowUnsupported,
            invokeOsFsync = { targetFd ->
                if (android.os.Build.VERSION.SDK_INT > 0) {
                    Os.fsync(targetFd)
                } else {
                    targetFd.sync()
                }
            },
        )
    }

    internal fun syncFileDescriptorInternal(
        fd: FileDescriptor,
        allowUnsupported: Boolean,
        invokeOsFsync: (FileDescriptor) -> Unit,
        extractErrno: (Throwable) -> Int? = ::extractErrnoFromThrowable,
        isUnsupportedErrno: (Int) -> Boolean = ::isUnsupportedSyncErrno,
    ) {
        try {
            invokeOsFsync(fd)
        } catch (t: Throwable) {
            val errno = extractErrno(t)
            if (allowUnsupported && errno != null && isUnsupportedErrno(errno)) {
                return
            }
            if (t is IOException) throw t
            throw IOException(
                if (errno != null) "fsync failed (errno=$errno): ${t.message}" else "fsync failed: ${t.message}",
                t,
            )
        }
    }

    internal fun extractErrnoFromThrowable(t: Throwable): Int? {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is ErrnoException) return cur.errno
            cur = cur.cause
        }
        return null
    }

    internal fun isUnsupportedSyncErrno(errno: Int): Boolean {
        return runCatching {
            errno == OsConstants.EINVAL ||
                errno == OsConstants.EOPNOTSUPP ||
                errno == OsConstants.ENOSYS
        }.getOrDefault(false)
    }

    /**
     * Atomically replaces [dst] with [src]. Uses POSIX `rename(2)` via `File.renameTo` first
     * (atomic replace on Android/Linux), and on API 26+ or host JVM (where Windows NTFS rejects
     * `File.renameTo` onto an existing file) falls back to `Files.move(..., REPLACE_EXISTING)`.
     */
    fun atomicReplaceFile(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        val sdkInt = android.os.Build.VERSION.SDK_INT
        if (sdkInt == 0 || sdkInt >= android.os.Build.VERSION_CODES.O) {
            return runCatching {
                java.nio.file.Files.move(
                    src.toPath(),
                    dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.recoverCatching {
                java.nio.file.Files.move(
                    src.toPath(),
                    dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
        }
        return false
    }

    /** Best-effort directory fsync after POSIX rename (never fails on Android FUSE/sdcardfs or JVM). */
    fun syncParentDirectoryBestEffort(dir: File?) {
        if (dir == null || !dir.exists() || !dir.isDirectory) return
        runCatching {
            val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                runCatching { Os.close(fd) }
            }
        }
    }

    /**
     * Fast cryptographic head-shred (< 1 ms): overwrites the first [maxBytes] (64 KiB by default,
     * covering the entire 84-byte header + chunk 0) of a large encrypted video file with zeros,
     * truncates to 0 bytes and syncs **in place** while the tracked path remains stable, then
     * optionally renames the empty file to an opaque name and deletes.
     */
    fun shredHeadAndDelete(
        file: File,
        maxBytes: Long = VIDEO_HEAD_SHRED_BYTES,
        renameAfterZero: Boolean = true,
    ): Boolean {
        if (!file.exists()) return true
        if (!file.isFile) return runCatching { file.delete() || !file.exists() }.getOrDefault(false)
        runCatching {
            val size = file.length()
            if (size > 0L && maxBytes > 0L) {
                var remaining = minOf(size, maxBytes)
                val zeros = ByteArray(SHRED_CHUNK_BYTES)
                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val chunk = minOf(zeros.size.toLong(), remaining).toInt()
                        raf.write(zeros, 0, chunk)
                        remaining -= chunk
                    }
                    raf.setLength(0L)
                    raf.fd.sync()
                }
            }
        }
        val target = if (renameAfterZero && !file.name.startsWith(".tmp_") && file.length() == 0L) {
            renameToRandomOpaque(file)
        } else {
            file
        }
        return runCatching { (target.delete() || !target.exists()) && !file.exists() }.getOrDefault(false)
    }

    /**
     * Best-effort secure removal of a plaintext temp file or small key/metadata artifact (M-06):
     * overwrites its contents with zeros in 64 KiB chunks, truncates to 0 bytes, and fsyncs
     * **in place while the tracked path stays stable**, then optionally renames the 0-byte file
     * to an opaque random filename before unlinking.
     *
     * Because renaming happens only *after* truncation to 0 bytes, a crash mid-overwrite never
     * orphans untracked plaintext under a random name.
     *
     * Note: On log-structured flash filesystems (F2FS + UFS/eMMC wear-leveling), in-place zeroing
     * is defense-in-depth alongside Android FBE and cannot guarantee physical flash-cell erasure.
     */
    fun overwriteAndDelete(
        file: File,
        renameAfterZero: Boolean = true,
    ): Boolean {
        if (!file.exists()) return true
        if (!file.isFile) return runCatching { file.delete() || !file.exists() }.getOrDefault(false)
        runCatching {
            val size = file.length()
            if (size > 0L) {
                val zeros = ByteArray(minOf(size, SHRED_CHUNK_BYTES.toLong()).toInt())
                RandomAccessFile(file, "rw").use { raf ->
                    var written = 0L
                    while (written < size) {
                        val chunk = minOf(zeros.size.toLong(), size - written).toInt()
                        raf.write(zeros, 0, chunk)
                        written += chunk
                    }
                    raf.setLength(0L)
                    raf.fd.sync()
                }
            }
        }
        val target = if (renameAfterZero && !file.name.startsWith(".tmp_") && file.length() == 0L) {
            renameToRandomOpaque(file)
        } else {
            file
        }
        return runCatching { (target.delete() || !target.exists()) && !file.exists() }.getOrDefault(false)
    }

    /**
     * Bounded secure removal for large media files (> 4 MiB): zeroes the head and tail (destroying
     * container headers, moov/EBML/Cues indices, and trailing atoms), truncates to 0 bytes, fsyncs,
     * and unlinks without stalling 30s or doubling F2FS allocation on multi-GB files (VA-M17).
     * Small files (<= 4 MiB) are overwritten completely via [overwriteAndDelete].
     */
    fun shredMediaHeadAndTailAndDelete(
        file: File,
        maxShredBytes: Long = 4L * 1024L * 1024L,
        renameAfterZero: Boolean = true,
    ): Boolean {
        if (!file.exists()) return true
        if (!file.isFile) return runCatching { file.delete() || !file.exists() }.getOrDefault(false)
        val size = file.length()
        if (size <= maxShredBytes) {
            return overwriteAndDelete(file, renameAfterZero = renameAfterZero)
        }
        runCatching {
            val half = (maxShredBytes / 2L).coerceAtLeast(SHRED_CHUNK_BYTES.toLong())
            val zeros = ByteArray(SHRED_CHUNK_BYTES)
            RandomAccessFile(file, "rw").use { raf ->
                // Zero head
                var rem = minOf(half, size)
                raf.seek(0L)
                while (rem > 0L) {
                    val chunk = minOf(zeros.size.toLong(), rem).toInt()
                    raf.write(zeros, 0, chunk)
                    rem -= chunk
                }
                // Zero tail
                val tailStart = (size - half).coerceAtLeast(half)
                if (tailStart < size) {
                    rem = size - tailStart
                    raf.seek(tailStart)
                    while (rem > 0L) {
                        val chunk = minOf(zeros.size.toLong(), rem).toInt()
                        raf.write(zeros, 0, chunk)
                        rem -= chunk
                    }
                }
                raf.setLength(0L)
                raf.fd.sync()
            }
        }
        val target = if (renameAfterZero && !file.name.startsWith(".tmp_") && file.length() == 0L) {
            renameToRandomOpaque(file)
        } else {
            file
        }
        return runCatching { (target.delete() || !target.exists()) && !file.exists() }.getOrDefault(false)
    }

    private fun renameToRandomOpaque(file: File): File {
        val parent = file.parentFile ?: return file
        val randomName = VaultCryptoPrimitives.randomBytes(8)
            .joinToString("") { "%02x".format(it) }
        val renamed = File(parent, randomName)
        return if (!renamed.exists() && runCatching { file.renameTo(renamed) }.getOrDefault(false)) {
            renamed
        } else {
            file
        }
    }

    private fun secureDeleteVaultDirectory(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) {
            file.listFiles()?.forEach { secureDeleteVaultDirectory(it) }
            runCatching { file.delete() }
        } else if (file.isFile) {
            if (file.name.endsWith(".video.enc")) {
                shredHeadAndDelete(file)
            } else {
                overwriteAndDelete(file)
            }
        }
    }

    /** Depth-first removal where every regular file is overwritten before deletion. */
    private fun secureDeleteRecursively(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { secureDeleteRecursively(it) }
        }
        if (file.isFile) {
            overwriteAndDelete(file)
        } else {
            runCatching { file.delete() }
        }
    }
}
