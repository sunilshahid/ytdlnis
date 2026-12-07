package com.deniscerri.ytdl.vault.download

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.util.EphemeralCookieExporter
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.VaultFailedDownload
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.ingest.VaultTraceScrubber
import com.deniscerri.ytdl.work.VaultDownloadWorker
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class VaultDownloadStatus {
    QUEUED,
    ACTIVE,
    PAUSED,
    SEALING,
}

data class VaultDownloadJob(
    val jobUuid: String,
    val item: DownloadItem,
    val originalDownloadPath: String,
    val status: VaultDownloadStatus = VaultDownloadStatus.QUEUED,
    val progress: Int = 0,
    val statusLine: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Dedicated, completely isolated in-RAM download queue for Direct-to-Vault downloads.
 *
 * Security & reliability guarantees:
 * - Zero Room `downloads` rows, zero `logs` rows, zero public WorkManager `"download"` overlap.
 * - Controlled exclusively by Vault Settings (`concurrentDownloads` 1..5 & `concurrentFragments` 1..16)
 *   and Vault-internal Pause/Resume/Cancel actions — public `Pause All` / `Cancel All` can never
 *   expose, pause, deadlock, or destroy Private Vault jobs (V-01).
 * - Seals an asymmetric-encrypted `.inflight.enc` recovery stub on enqueue and `.fail.enc` notice
 *   on error using `ingestPublicKeyB64` so neither failures nor OS process kills silently lose jobs (V-10).
 */
object VaultDownloadQueue {

    const val WORK_TAG = "vault_download"
    const val UNIQUE_WORK_NAME = "vault_download_queue"

    private val lock = Any()
    private val userCancelledUuids = ConcurrentHashMap.newKeySet<String>()

    private val _jobs = MutableStateFlow<List<VaultDownloadJob>>(emptyList())
    val jobs: StateFlow<List<VaultDownloadJob>> = _jobs.asStateFlow()

    private val _isPausedAll = MutableStateFlow(false)
    val isPausedAll: StateFlow<Boolean> = _isPausedAll.asStateFlow()

    private val _completedVersion = MutableStateFlow(0L)
    val completedVersion: StateFlow<Long> = _completedVersion.asStateFlow()

    private val _signal = MutableSharedFlow<Unit>(extraBufferCapacity = 32)
    val signal: SharedFlow<Unit> = _signal.asSharedFlow()

    init {
        registerWipeHook()
    }

    fun registerWipeHook() {
        VaultStorage.onWipeCancelQueue = { ctx -> cancelAll(ctx) }
    }

    fun processIdFor(jobUuid: String): String = "vault_$jobUuid"

    fun hasPendingOrActive(): Boolean = synchronized(lock) {
        _jobs.value.any {
            it.status == VaultDownloadStatus.QUEUED ||
                it.status == VaultDownloadStatus.ACTIVE ||
                it.status == VaultDownloadStatus.SEALING
        }
    }

    fun activeJobUuids(): Set<String> = synchronized(lock) {
        _jobs.value.mapTo(HashSet()) { it.jobUuid }
    }

    /**
     * Enqueues one or more video items directly into the isolated Private Vault download queue.
     * Scrubs pre-download traces (`results`, `searchHistory`, `Processing`, `info.json`, Picasso)
     * immediately before starting [VaultDownloadWorker].
     */
    suspend fun enqueue(context: Context, rawItems: List<DownloadItem>): Int {
        val appCtx = context.applicationContext
        registerWipeHook()
        if (rawItems.isEmpty()) return 0

        // V-02: Scrub pre-download plaintext traces from Room, info.json, and image caches immediately.
        VaultTraceScrubber.scrubPreDownloadTraces(appCtx, rawItems)

        if (!VaultRepository.isInitialized(appCtx)) return 0

        // V-04 / V-10: Private Vault only accepts video downloads.
        val validItems = rawItems.filter { it.type == DownloadType.video && it.url.isNotBlank() }
        if (validItems.isEmpty()) return 0

        val gson = Gson()
        val addedJobs = mutableListOf<VaultDownloadJob>()
        val pausedNow = _isPausedAll.value

        for (raw in validItems) {
            val jobUuid = raw.vaultJobUuid.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val cleanVideoPrefs = raw.videoPreferences.copy(alsoDownloadAsAudio = false)
            val sanitized = raw.copy(
                id = 0L,
                downloadPath = "",
                customFileNameTemplate = jobUuid,
                extraCommands = "",
                SaveThumb = false,
                incognito = true,
                downloadStartTime = 0L,
                logID = null,
                vaultMode = true,
                vaultJobUuid = jobUuid,
                videoPreferences = cleanVideoPrefs,
            )
            val origDir = raw.downloadPath.takeIf { it.isNotBlank() } ?: FileUtil.getDefaultVideoPath()
            val stub = VaultFailedDownload(
                id = jobUuid,
                url = sanitized.url,
                title = sanitized.title.ifBlank { sanitized.playlistTitle },
                author = sanitized.author,
                duration = sanitized.duration,
                website = sanitized.website,
                thumb = sanitized.thumb,
                formatJson = runCatching { gson.toJson(sanitized.format) }.getOrDefault(""),
                originalDir = origDir,
                errorReason = "",
                failedAtMs = System.currentTimeMillis(),
            )
            VaultRepository.sealInFlightDownloadStub(appCtx, stub)

            addedJobs.add(
                VaultDownloadJob(
                    jobUuid = jobUuid,
                    item = sanitized,
                    originalDownloadPath = origDir,
                    status = if (pausedNow) VaultDownloadStatus.PAUSED else VaultDownloadStatus.QUEUED,
                )
            )
        }

        synchronized(lock) {
            val existingUuids = _jobs.value.mapTo(HashSet()) { it.jobUuid }
            val uniqueNew = addedJobs.filter { it.jobUuid !in existingUuids }
            if (uniqueNew.isNotEmpty()) {
                _jobs.value = _jobs.value + uniqueNew
            }
        }
        _signal.tryEmit(Unit)

        if (!pausedNow) {
            ensureWorkerRunning(appCtx)
        }
        return addedJobs.size
    }

    /**
     * Queues a raw video URL directly from inside the unlocked Private Vault (V-02 recommendation)
     * so the URL never touches Home search history, `results`, or Picasso caches.
     */
    suspend fun enqueueDirectUrl(context: Context, rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val container = sp.getString("video_format", "mp4").orEmpty().ifBlank { "mp4" }
        val item = DownloadItem(
            id = 0L,
            url = url,
            title = "",
            author = "",
            thumb = "",
            duration = "",
            type = DownloadType.video,
            format = Format(),
            container = container,
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = FileUtil.getDefaultVideoPath(),
            website = "",
            downloadSize = "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(),
            extraCommands = "",
            customFileNameTemplate = "",
            SaveThumb = false,
            status = "Queued",
            downloadStartTime = 0L,
            logID = null,
            playlistURL = null,
            incognito = true,
            vaultMode = true,
            vaultJobUuid = "",
        )
        return enqueue(context, listOf(item)) > 0
    }

    /** Retries a sealed failed/interrupted Vault download and shreds its `.fail.enc` notice. */
    suspend fun retryFailed(context: Context, failed: VaultFailedDownload): Boolean {
        val appCtx = context.applicationContext
        VaultRepository.dismissSealedFailedDownload(appCtx, failed.id)
        val parsedFormat = failed.formatJson.takeIf { it.isNotBlank() }?.let { json ->
            runCatching { Gson().fromJson(json, Format::class.java) }.getOrNull()
        } ?: Format()
        val sp = PreferenceManager.getDefaultSharedPreferences(appCtx)
        val container = parsedFormat.container.ifBlank {
            sp.getString("video_format", "mp4").orEmpty().ifBlank { "mp4" }
        }
        val item = DownloadItem(
            id = 0L,
            url = failed.url,
            title = failed.title,
            author = failed.author,
            thumb = failed.thumb,
            duration = failed.duration,
            type = DownloadType.video,
            format = parsedFormat,
            container = container,
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = failed.originalDir.ifBlank { FileUtil.getDefaultVideoPath() },
            website = failed.website,
            downloadSize = "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(),
            extraCommands = "",
            customFileNameTemplate = "",
            SaveThumb = false,
            status = "Queued",
            downloadStartTime = 0L,
            logID = null,
            playlistURL = null,
            incognito = true,
            vaultMode = true,
            vaultJobUuid = "",
        )
        val count = enqueue(appCtx, listOf(item))
        _completedVersion.value = _completedVersion.value + 1L
        return count > 0
    }

    /** Called by Vault Settings whenever Concurrent Downloads or Concurrent Fragments changes. */
    fun notifyTuningChanged(context: Context) {
        _signal.tryEmit(Unit)
        if (!_isPausedAll.value && hasPendingOrActive()) {
            ensureWorkerRunning(context.applicationContext)
        }
    }

    fun pauseAll(context: Context) {
        val appCtx = context.applicationContext
        val toKill = mutableListOf<String>()
        synchronized(lock) {
            _isPausedAll.value = true
            _jobs.value = _jobs.value.map { job ->
                when (job.status) {
                    VaultDownloadStatus.ACTIVE -> {
                        toKill.add(job.jobUuid)
                        job.copy(status = VaultDownloadStatus.PAUSED, statusLine = "Paused")
                    }
                    VaultDownloadStatus.QUEUED -> {
                        job.copy(status = VaultDownloadStatus.PAUSED, statusLine = "Paused")
                    }
                    else -> job
                }
            }
        }
        WorkManager.getInstance(appCtx).cancelAllWorkByTag(WORK_TAG)
        toKill.forEach { uuid ->
            runCatching { RuntimeManager.getInstance().destroyProcessById(processIdFor(uuid)) }
            scrubJobCookieFiles(appCtx, uuid)
        }
        _signal.tryEmit(Unit)
    }

    fun resumeAll(context: Context) {
        val appCtx = context.applicationContext
        var hasWork = false
        synchronized(lock) {
            _isPausedAll.value = false
            _jobs.value = _jobs.value.map { job ->
                if (job.status == VaultDownloadStatus.PAUSED) {
                    hasWork = true
                    job.copy(status = VaultDownloadStatus.QUEUED, statusLine = "")
                } else {
                    if (job.status == VaultDownloadStatus.QUEUED || job.status == VaultDownloadStatus.ACTIVE) {
                        hasWork = true
                    }
                    job
                }
            }
        }
        _signal.tryEmit(Unit)
        if (hasWork) {
            ensureWorkerRunning(appCtx)
        }
    }

    fun cancelJob(context: Context, jobUuid: String) {
        val appCtx = context.applicationContext
        userCancelledUuids.add(jobUuid)
        synchronized(lock) {
            _jobs.value = _jobs.value.filterNot { it.jobUuid == jobUuid }
        }
        runCatching { RuntimeManager.getInstance().destroyProcessById(processIdFor(jobUuid)) }
        scrubJobCookieFiles(appCtx, jobUuid)
        VaultStorage.releaseTempDirForJob(appCtx, jobUuid)
        VaultRepository.removeInFlightDownloadStub(appCtx, jobUuid)
        _signal.tryEmit(Unit)
    }

    fun cancelAll(context: Context) {
        val appCtx = context.applicationContext
        val allUuids: List<String>
        synchronized(lock) {
            allUuids = _jobs.value.map { it.jobUuid }
            allUuids.forEach { userCancelledUuids.add(it) }
            _jobs.value = emptyList()
            _isPausedAll.value = false
        }
        runCatching { WorkManager.getInstance(appCtx).cancelAllWorkByTag(WORK_TAG) }
        allUuids.forEach { uuid ->
            runCatching { RuntimeManager.getInstance().destroyProcessById(processIdFor(uuid)) }
            scrubJobCookieFiles(appCtx, uuid)
            VaultStorage.releaseTempDirForJob(appCtx, uuid)
            VaultRepository.removeInFlightDownloadStub(appCtx, uuid)
        }
        _signal.tryEmit(Unit)
    }

    // ── Worker-internal coordination API ─────────────────────────────────────

    internal fun claimNextJobs(maxConcurrent: Int): List<VaultDownloadJob> = synchronized(lock) {
        if (_isPausedAll.value) return emptyList()
        val limit = maxConcurrent.coerceIn(1, com.deniscerri.ytdl.vault.VaultSettings.MAX_CONCURRENT_DOWNLOADS)
        val currentList = _jobs.value
        val runningCount = currentList.count {
            it.status == VaultDownloadStatus.ACTIVE || it.status == VaultDownloadStatus.SEALING
        }
        val slotsAvailable = (limit - runningCount).coerceAtLeast(0)
        if (slotsAvailable == 0) return emptyList()

        val claimed = mutableListOf<VaultDownloadJob>()
        val updated = currentList.map { job ->
            if (claimed.size < slotsAvailable && job.status == VaultDownloadStatus.QUEUED) {
                val active = job.copy(status = VaultDownloadStatus.ACTIVE, statusLine = "Starting…")
                claimed.add(active)
                active
            } else {
                job
            }
        }
        if (claimed.isNotEmpty()) {
            _jobs.value = updated
        }
        claimed
    }

    internal fun updateProgress(jobUuid: String, progress: Int, line: String) {
        val clamped = progress.coerceIn(0, 100)
        synchronized(lock) {
            val cur = _jobs.value
            val idx = cur.indexOfFirst { it.jobUuid == jobUuid }
            if (idx < 0) return
            val existing = cur[idx]
            if (existing.status != VaultDownloadStatus.ACTIVE) return
            val next = cur.toMutableList()
            next[idx] = existing.copy(
                progress = if (clamped > 0) clamped else existing.progress,
                statusLine = line.take(120),
            )
            _jobs.value = next
        }
    }

    internal fun markSealing(jobUuid: String) {
        synchronized(lock) {
            _jobs.value = _jobs.value.map { job ->
                if (job.jobUuid == jobUuid) {
                    job.copy(status = VaultDownloadStatus.SEALING, progress = 100, statusLine = "Encrypting…")
                } else job
            }
        }
    }

    internal fun completeJob(context: Context, jobUuid: String) {
        userCancelledUuids.remove(jobUuid)
        VaultRepository.removeInFlightDownloadStub(context.applicationContext, jobUuid)
        synchronized(lock) {
            _jobs.value = _jobs.value.filterNot { it.jobUuid == jobUuid }
        }
        _completedVersion.value = _completedVersion.value + 1L
        _signal.tryEmit(Unit)
    }

    internal fun failJob(context: Context, job: VaultDownloadJob, errorReason: String) {
        val appCtx = context.applicationContext
        val uuid = job.jobUuid
        // If user explicitly cancelled this job, do not record a failure notice.
        if (userCancelledUuids.remove(uuid)) {
            VaultRepository.removeInFlightDownloadStub(appCtx, uuid)
            _signal.tryEmit(Unit)
            return
        }
        // If user paused the vault queue, keep the job paused & keep .inflight.enc intact.
        val isCurrentlyPaused = synchronized(lock) {
            _isPausedAll.value || _jobs.value.any { it.jobUuid == uuid && it.status == VaultDownloadStatus.PAUSED }
        }
        if (isCurrentlyPaused) {
            _signal.tryEmit(Unit)
            return
        }

        val failedNotice = VaultFailedDownload(
            id = uuid,
            url = job.item.url,
            title = job.item.title.ifBlank { job.item.playlistTitle.ifBlank { job.item.url } },
            author = job.item.author,
            duration = job.item.duration,
            website = job.item.website,
            thumb = job.item.thumb,
            formatJson = runCatching { Gson().toJson(job.item.format) }.getOrDefault(""),
            originalDir = job.originalDownloadPath,
            errorReason = errorReason.trim().take(240),
            failedAtMs = System.currentTimeMillis(),
        )
        VaultRepository.sealFailedDownloadNotice(appCtx, failedNotice)
        VaultRepository.removeInFlightDownloadStub(appCtx, uuid)
        synchronized(lock) {
            _jobs.value = _jobs.value.filterNot { it.jobUuid == uuid }
        }
        _completedVersion.value = _completedVersion.value + 1L
        _signal.tryEmit(Unit)
    }

    internal fun scrubJobCookieFiles(context: Context, jobUuid: String) {
        val jobId = processIdFor(jobUuid)
        runCatching {
            val f1 = EphemeralCookieExporter.getEphemeralCookieFile(context, jobId)
            if (f1.exists()) VaultStorage.overwriteAndDelete(f1)
            val f2 = File(context.cacheDir, "cookies_job_$jobId.txt")
            if (f2.exists()) VaultStorage.overwriteAndDelete(f2)
            val f3 = File(File(context.cacheDir, "auth_cookies"), "cookies_job_$jobId.txt")
            if (f3.exists()) VaultStorage.overwriteAndDelete(f3)
        }
    }

    private fun ensureWorkerRunning(context: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val allowMetered = sp.getBoolean("metered_networks", true)
        val constraints = Constraints.Builder().apply {
            if (!allowMetered) setRequiredNetworkType(NetworkType.UNMETERED)
        }.build()

        val request = OneTimeWorkRequestBuilder<VaultDownloadWorker>()
            .addTag(WORK_TAG)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}
