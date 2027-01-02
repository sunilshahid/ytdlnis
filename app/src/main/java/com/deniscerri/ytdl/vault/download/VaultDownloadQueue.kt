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
    WAITING_FOR_WIFI,
}

data class VaultDownloadJob(
    val jobUuid: String,
    val item: DownloadItem,
    val originalDownloadPath: String,
    val status: VaultDownloadStatus = VaultDownloadStatus.QUEUED,
    val progress: Int = 0,
    val statusLine: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val forceUseCookies: Boolean = false,
    val observeSourceId: Long? = null,
    val observeDedupToken: String? = null,
    /** RAM-only Netscape cookies from Confidential Browser (never persisted to disk or crash stubs). */
    val ephemeralNetscapeCookies: String? = null,
    val ephemeralUserAgent: String? = null,
    val ephemeralReferer: String? = null,
    /** When true (Confidential Browser jobs), never fall back to main-app YouTube cookies/session. */
    val isolateFromMainAppSession: Boolean = false,
    /** Explicit opt-in from Confidential Browser to use domain-scoped outside Cookie Center cookies. */
    val useOutsideAppCookies: Boolean = false,
    /** Wipe generation observed at enqueue admission; stale jobs are dropped if Vault wipes. */
    val admittedWipeGeneration: Long = VaultStorage.wipeGeneration.get(),
    /** RAM-only Vortex Engine job specification (never written to disk, Room, or crash stubs). */
    val vortexJobSpec: com.deniscerri.ytdl.idm.VortexJobSpec? = null,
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

    const val WORK_TAG = "media_sync"
    const val UNIQUE_WORK_NAME = "media_sync_queue"
    private const val LEGACY_WORK_TAG = "vault_download"

    private val lock = Any()
    private val userCancelledUuids = ConcurrentHashMap.newKeySet<String>()
    private var workerLoopActive = false
    private var followUpWorkEnqueued = false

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

    /** Tokens currently active/queued/paused for [sourceId] so Observe never double-enqueues them. */
    fun activeObserveTokens(sourceId: Long): Set<String> = synchronized(lock) {
        _jobs.value
            .filter { it.observeSourceId == sourceId && !it.observeDedupToken.isNullOrBlank() }
            .mapTo(HashSet()) { it.observeDedupToken!! }
    }

    /** Clears all in-RAM queue metadata on fatal crash or emergency shutdown. */
    fun clearInMemoryState() {
        synchronized(lock) {
            _jobs.value = emptyList()
            _isPausedAll.value = false
            workerLoopActive = false
            followUpWorkEnqueued = false
        }
        userCancelledUuids.clear()
    }

    internal fun admitJobsIfSameGeneration(
        newJobs: List<VaultDownloadJob>,
        admittedWipeGen: Long,
        hasPendingCleanup: () -> Boolean,
    ): Boolean = synchronized(lock) {
        if (VaultStorage.wipeGeneration.get() != admittedWipeGen || hasPendingCleanup()) {
            false
        } else {
            val existingUuids = _jobs.value.mapTo(HashSet()) { it.jobUuid }
            val uniqueNew = newJobs.filter { it.jobUuid !in existingUuids }
            if (uniqueNew.isNotEmpty()) {
                _jobs.value = _jobs.value + uniqueNew
            }
            true
        }
    }

    internal fun dropStaleJob(jobUuid: String) {
        synchronized(lock) {
            _jobs.value = _jobs.value.filterNot { it.jobUuid == jobUuid }
        }
        _signal.tryEmit(Unit)
    }

    internal fun onWorkerStarted() {
        synchronized(lock) {
            workerLoopActive = true
            followUpWorkEnqueued = false
        }
    }

    /**
     * Atomically transitions the active worker loop to idle ONLY when zero runnable jobs remain.
     * Returns `true` when the worker may safely exit, or `false` when new work arrived so the
     * worker must stay in its loop and drain it.
     */
    internal fun tryExitWorker(): Boolean = synchronized(lock) {
        val hasMore = !_isPausedAll.value && _jobs.value.any {
            it.status == VaultDownloadStatus.QUEUED ||
                it.status == VaultDownloadStatus.ACTIVE ||
                it.status == VaultDownloadStatus.SEALING
        }
        if (hasMore) {
            false
        } else {
            workerLoopActive = false
            followUpWorkEnqueued = false
            true
        }
    }

    internal fun onWorkerStopped() {
        synchronized(lock) {
            workerLoopActive = false
            followUpWorkEnqueued = false
        }
    }

    /**
     * Decides whether a new WorkManager `APPEND_OR_REPLACE` request must be scheduled (bounded
     * to at most one chained follow-up while a worker loop is active so jobs arriving during
     * worker teardown can never be silently dropped as under `ExistingWorkPolicy.KEEP`).
     */
    internal fun shouldScheduleFollowUpWorkLocked(): Boolean = synchronized(lock) {
        if (!workerLoopActive) {
            followUpWorkEnqueued = true
            true
        } else if (!followUpWorkEnqueued) {
            followUpWorkEnqueued = true
            true
        } else {
            false
        }
    }

    internal fun seedJobForTest(job: VaultDownloadJob) {
        synchronized(lock) {
            _jobs.value = _jobs.value.filterNot { it.jobUuid == job.jobUuid } + job
        }
    }

    /**
     * Canonical sanitizer for Vault streaming downloads (VA-H01): strips unsupported global defaults
     * (`sponsorBlockFilters`, `recodeVideo`, `burnSubs`, `splitByChapters`, `liveFromStart`,
     * `cropValues`, `downloadSections`, `extraCommands`, multi-audio > 1 track) and splits merged
     * `videoId+audioId` selectors so VaultDownloadWorker never rejects valid quality choices.
     */
    internal fun sanitizeForVaultStreaming(raw: DownloadItem, jobUuid: String): DownloadItem {
        val rawFmtId = raw.format.format_id.trim()
        val splitParts = if (rawFmtId.contains('+')) {
            rawFmtId.split('+').map { it.trim() }.filter { it.isNotBlank() }
        } else {
            emptyList()
        }
        val cleanFormat = if (splitParts.size == 2) {
            raw.format.copy(format_id = splitParts[0])
        } else {
            raw.format.copy()
        }
        val singleAudioIds = ArrayList<String>().apply {
            val existing = raw.videoPreferences.audioFormatIDs
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && !it.contains("kbps_ytdlnisgeneric") }
            val chosen = existing ?: splitParts.getOrNull(1)
            if (!chosen.isNullOrBlank()) add(chosen)
        }
        val cleanVideoPrefs = raw.videoPreferences.copy(
            embedSubs = false,
            writeSubs = false,
            writeAutoSubs = false,
            burnSubs = false,
            splitByChapters = false,
            alsoDownloadAsAudio = false,
            recodeVideo = false,
            cropValues = "",
            liveFromStart = false,
            sponsorBlockFilters = arrayListOf(),
            audioFormatIDs = singleAudioIds,
        )
        return raw.copy(
            id = 0L,
            type = DownloadType.video,
            format = cleanFormat,
            downloadPath = "",
            downloadSections = "",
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
    }

    /**
     * Enqueues one or more video items directly into the isolated Private Vault download queue.
     * Uses commit-first handoff (VA-C01): only deletes any replaced public Room row (`raw.id > 0L`)
     * AFTER the Vault envelope is verified loaded and `.inflight.enc` is durably sealed.
     */
    suspend fun enqueue(
        context: Context,
        rawItems: List<DownloadItem>,
        forceUseCookies: Boolean = false,
        observeSourceId: Long? = null,
        observeDedupTokens: Map<String, String> = emptyMap(),
        ephemeralNetscapeCookies: String? = null,
        ephemeralUserAgent: String? = null,
        ephemeralReferer: String? = null,
        isolateFromMainAppSession: Boolean = false,
        useOutsideAppCookies: Boolean = false,
    ): Int = enqueueInternal(
        context = context,
        rawItems = rawItems,
        forceUseCookies = forceUseCookies,
        observeSourceId = observeSourceId,
        observeDedupTokens = observeDedupTokens,
        ephemeralNetscapeCookies = ephemeralNetscapeCookies,
        ephemeralUserAgent = ephemeralUserAgent,
        ephemeralReferer = ephemeralReferer,
        isolateFromMainAppSession = isolateFromMainAppSession,
        useOutsideAppCookies = useOutsideAppCookies,
    )

    internal suspend fun enqueueInternal(
        context: Context,
        rawItems: List<DownloadItem>,
        forceUseCookies: Boolean = false,
        observeSourceId: Long? = null,
        observeDedupTokens: Map<String, String> = emptyMap(),
        ephemeralNetscapeCookies: String? = null,
        ephemeralUserAgent: String? = null,
        ephemeralReferer: String? = null,
        isolateFromMainAppSession: Boolean = false,
        useOutsideAppCookies: Boolean = false,
        beforeQueueInsertForTest: (() -> Unit)? = null,
    ): Int {
        val appCtx = context.applicationContext
        registerWipeHook()
        if (rawItems.isEmpty()) return 0

        // Capture wipe generation BEFORE any I/O so an in-progress enqueue can never survive a
        // concurrent Vault wipe and insert stale jobs into the queue or a replacement Vault.
        val admittedWipeGen = VaultStorage.wipeGeneration.get()
        if (VaultStorage.hasPendingCleanup(appCtx)) return 0

        // VA-M04 / VA-C01: Verify Vault envelope is validly loaded BEFORE modifying any Room rows.
        if (VaultRepository.loadEnvelopeState(appCtx) !is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded) {
            return 0
        }

        // V-04 / V-10: Private Vault only accepts video downloads.
        val validItems = rawItems.filter { it.type == DownloadType.video && it.url.isNotBlank() }
        if (validItems.isEmpty()) return 0

        val gson = Gson()
        val addedJobs = mutableListOf<VaultDownloadJob>()
        val acceptedRawItems = mutableListOf<DownloadItem>()
        val pausedNow = _isPausedAll.value
        val db = com.deniscerri.ytdl.database.DBManager.getInstance(appCtx)

        for (raw in validItems) {
            if (VaultStorage.wipeGeneration.get() != admittedWipeGen || VaultStorage.hasPendingCleanup(appCtx)) {
                break
            }
            val jobUuid = raw.vaultJobUuid.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val sanitized = sanitizeForVaultStreaming(raw, jobUuid)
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
                container = sanitized.container,
                removeAudio = sanitized.videoPreferences.removeAudio,
                audioFormatIds = sanitized.videoPreferences.audioFormatIDs.toList(),
                observeSourceId = observeSourceId,
                observeDedupToken = observeDedupTokens[raw.url],
                forceUseCookies = forceUseCookies,
                isolateFromMainAppSession = isolateFromMainAppSession,
                useOutsideAppCookies = useOutsideAppCookies,
            )
            if (!VaultRepository.sealInFlightDownloadStub(appCtx, stub, admittedWipeGen)) {
                continue
            }

            // VA-C01: Commit-first handoff — now that `.inflight.enc` is durably sealed, cancel
            // and delete any pre-existing Room download row (`Queued`/`Scheduled`/`Saved`/`Error`...)
            // and its log/cache dir so DownloadWorker can never also download it in plaintext.
            if (raw.id > 0L) {
                runCatching { RuntimeManager.getInstance().destroyProcessById(raw.id.toString()) }
                raw.logID?.let { logId -> runCatching { db.logDao.delete(logId) } }
                runCatching { db.downloadDao.delete(raw.id) }
                runCatching {
                    val publicCacheDir = File(FileUtil.getCacheDownloadsPath(appCtx), raw.id.toString())
                    if (publicCacheDir.exists()) publicCacheDir.deleteRecursively()
                }
            }

            acceptedRawItems.add(raw)
            addedJobs.add(
                VaultDownloadJob(
                    jobUuid = jobUuid,
                    item = sanitized,
                    originalDownloadPath = origDir,
                    status = if (pausedNow) VaultDownloadStatus.PAUSED else VaultDownloadStatus.QUEUED,
                    forceUseCookies = forceUseCookies,
                    observeSourceId = observeSourceId,
                    observeDedupToken = observeDedupTokens[raw.url],
                    ephemeralNetscapeCookies = ephemeralNetscapeCookies,
                    ephemeralUserAgent = ephemeralUserAgent,
                    ephemeralReferer = ephemeralReferer,
                    isolateFromMainAppSession = isolateFromMainAppSession,
                    useOutsideAppCookies = useOutsideAppCookies,
                    admittedWipeGeneration = admittedWipeGen,
                )
            )
        }

        if (addedJobs.isEmpty()) return 0

        // V-02: Scrub pre-download plaintext traces from Room, info.json, and image caches.
        VaultTraceScrubber.scrubPreDownloadTraces(appCtx, acceptedRawItems)
        beforeQueueInsertForTest?.invoke()

        val admittedToQueue = admitJobsIfSameGeneration(
            newJobs = addedJobs,
            admittedWipeGen = admittedWipeGen,
            hasPendingCleanup = { VaultStorage.hasPendingCleanup(appCtx) },
        )
        if (!admittedToQueue) {
            addedJobs.forEach { VaultRepository.removeInFlightDownloadStub(appCtx, it.jobUuid) }
            return 0
        }
        _signal.tryEmit(Unit)

        if (!pausedNow) {
            ensureWorkerRunning(appCtx)
        }
        return addedJobs.size
    }

    /**
     * Enqueues a Private Vault Vortex Engine download completely outside Room `downloads`,
     * sealing only a non-secret `.inflight.enc` recovery stub and keeping cookies/headers/tokens
     * strictly inside process-local RAM.
     */
    suspend fun enqueueVortex(
        context: Context,
        spec: com.deniscerri.ytdl.idm.VortexJobSpec,
    ): Boolean {
        val appCtx = context.applicationContext
        registerWipeHook()
        if (spec.audioOnly || spec.url.isBlank()) return false

        val admittedWipeGen = VaultStorage.wipeGeneration.get()
        if (VaultStorage.hasPendingCleanup(appCtx)) return false
        if (VaultRepository.loadEnvelopeState(appCtx) !is com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded) {
            return false
        }

        val jobUuid = spec.jobId.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val host = com.deniscerri.ytdl.cb.CbDomainMatcher.extractHostFromUrl(spec.pageUrl.ifBlank { spec.url })
        val fallbackUrl = spec.sabrContext?.canonicalWatchUrl?.takeIf { it.isNotBlank() }
            ?: spec.pageUrl.takeIf { it.startsWith("http") }
            ?: spec.url
        val resolvedExt = com.deniscerri.ytdl.idm.engine.VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
            audioOnly = false,
        )
        val fmt = Format(
            format_id = if (spec.targetHeight > 0) "${spec.targetHeight}p" else "best",
            container = resolvedExt,
            format_note = if (spec.targetHeight > 0) "${spec.targetHeight}p" else spec.kind.name,
            _height = spec.targetHeight.takeIf { it > 0 }?.toString(),
        )
        val item = DownloadItem(
            id = 0L,
            url = fallbackUrl,
            title = spec.title.ifBlank { host.ifBlank { "Private video" } },
            author = "",
            thumb = "",
            duration = "",
            type = DownloadType.video,
            format = fmt,
            container = resolvedExt,
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = "",
            website = host,
            downloadSize = "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(),
            extraCommands = "",
            customFileNameTemplate = jobUuid,
            SaveThumb = false,
            status = "Queued",
            downloadStartTime = 0L,
            logID = null,
            incognito = true,
            vaultMode = true,
            vaultJobUuid = jobUuid,
            downloadEngine = if (spec.kind == com.deniscerri.ytdl.idm.IdmMediaKind.YOUTUBE_SABR) {
                DownloadItem.ENGINE_VORTEX_SABR
            } else {
                DownloadItem.ENGINE_VORTEX
            },
        )

        val stub = VaultFailedDownload(
            id = jobUuid,
            url = fallbackUrl,
            title = item.title,
            author = "",
            duration = "",
            website = host,
            thumb = "",
            formatJson = runCatching { Gson().toJson(fmt) }.getOrDefault(""),
            originalDir = FileUtil.getDefaultVideoPath(),
            errorReason = "",
            failedAtMs = System.currentTimeMillis(),
            container = resolvedExt,
            removeAudio = false,
            audioFormatIds = emptyList(),
            forceUseCookies = false,
            isolateFromMainAppSession = true,
            useOutsideAppCookies = spec.cookieSource == com.deniscerri.ytdl.cb.CbCookieSource.APP_COOKIES && !spec.isDecoy,
        )
        if (!VaultRepository.sealInFlightDownloadStub(appCtx, stub, admittedWipeGen)) {
            return false
        }

        val pausedNow = _isPausedAll.value
        val job = VaultDownloadJob(
            jobUuid = jobUuid,
            item = item,
            originalDownloadPath = FileUtil.getDefaultVideoPath(),
            status = if (pausedNow) VaultDownloadStatus.PAUSED else VaultDownloadStatus.QUEUED,
            ephemeralNetscapeCookies = spec.netscapeCookies.takeIf { it.isNotBlank() },
            ephemeralUserAgent = spec.headers["User-Agent"] ?: spec.headers["user-agent"],
            ephemeralReferer = spec.headers["Referer"] ?: spec.headers["referer"] ?: spec.pageUrl.takeIf { it.isNotBlank() },
            isolateFromMainAppSession = true,
            useOutsideAppCookies = spec.cookieSource == com.deniscerri.ytdl.cb.CbCookieSource.APP_COOKIES && !spec.isDecoy,
            admittedWipeGeneration = admittedWipeGen,
            vortexJobSpec = spec.copy(jobId = jobUuid, destinationVault = true),
        )
        val admitted = admitJobsIfSameGeneration(
            newJobs = listOf(job),
            admittedWipeGen = admittedWipeGen,
            hasPendingCleanup = { VaultStorage.hasPendingCleanup(appCtx) },
        )
        if (!admitted) {
            VaultRepository.removeInFlightDownloadStub(appCtx, jobUuid)
            return false
        }
        _signal.tryEmit(Unit)
        if (!pausedNow) {
            ensureWorkerRunning(appCtx)
        }
        return true
    }

    /** Retries a sealed failed/interrupted Vault download and shreds its `.fail.enc` notice only after enqueue succeeds (VA-L02). */
    suspend fun retryFailed(context: Context, failed: VaultFailedDownload): Boolean {
        val appCtx = context.applicationContext
        val parsedFormat = failed.formatJson.takeIf { it.isNotBlank() }?.let { json ->
            runCatching { Gson().fromJson(json, Format::class.java) }.getOrNull()
        } ?: Format()
        val sp = PreferenceManager.getDefaultSharedPreferences(appCtx)
        val container = failed.container.ifBlank {
            sp.getString("video_format", "").orEmpty().ifBlank { "mkv" }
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
            videoPreferences = VideoPreferences(
                removeAudio = failed.removeAudio,
                audioFormatIDs = ArrayList(failed.audioFormatIds),
            ),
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
        val dedupMap = if (failed.observeSourceId != null && !failed.observeDedupToken.isNullOrBlank()) {
            mapOf(failed.url to failed.observeDedupToken)
        } else {
            emptyMap()
        }
        val count = enqueue(
            context = appCtx,
            rawItems = listOf(item),
            forceUseCookies = failed.forceUseCookies,
            observeSourceId = failed.observeSourceId,
            observeDedupTokens = dedupMap,
            isolateFromMainAppSession = failed.isolateFromMainAppSession,
            useOutsideAppCookies = failed.useOutsideAppCookies,
        )
        if (count > 0) {
            VaultRepository.dismissSealedFailedDownload(appCtx, failed.id)
            _completedVersion.value = _completedVersion.value + 1L
        }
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
                    VaultDownloadStatus.QUEUED,
                    VaultDownloadStatus.WAITING_FOR_WIFI -> {
                        job.copy(status = VaultDownloadStatus.PAUSED, statusLine = "Paused")
                    }
                    else -> job
                }
            }
        }
        WorkManager.getInstance(appCtx).cancelAllWorkByTag(WORK_TAG)
        WorkManager.getInstance(appCtx).cancelAllWorkByTag(LEGACY_WORK_TAG)
        toKill.forEach { uuid ->
            runCatching { RuntimeManager.getInstance().destroyProcessById(processIdFor(uuid)) }
            scrubJobCookieFiles(appCtx, uuid)
            // Shred temporary config/URL .txt files while preserving .part fragments for resume.
            // Never call `tempDirForJob` here (it mkdirs & registers activeJobTempUuids, VA-C02/HIGH-02).
            runCatching {
                val jobDir = VaultStorage.existingTempDirForJob(appCtx, uuid)
                if (jobDir.exists() && jobDir.isDirectory) {
                    jobDir.listFiles()?.forEach { f ->
                        if (f.isFile && f.name.endsWith(".txt", ignoreCase = true)) {
                            VaultStorage.overwriteAndDelete(f)
                        }
                    }
                }
            }
        }
        _signal.tryEmit(Unit)
    }

    fun resumeAll(context: Context) {
        val appCtx = context.applicationContext
        var hasWork = false
        synchronized(lock) {
            _isPausedAll.value = false
            _jobs.value = _jobs.value.map { job ->
                when (job.status) {
                    VaultDownloadStatus.PAUSED -> {
                        hasWork = true
                        job.copy(status = VaultDownloadStatus.QUEUED, statusLine = "")
                    }
                    VaultDownloadStatus.WAITING_FOR_WIFI -> {
                        val srcId = job.observeSourceId
                        val allowedNow = srcId == null ||
                            com.deniscerri.ytdl.util.ObserveNetworkGuard.evaluateNetworkForRun(appCtx, srcId).allowed
                        if (allowedNow) {
                            hasWork = true
                            job.copy(status = VaultDownloadStatus.QUEUED, statusLine = "")
                        } else {
                            job
                        }
                    }
                    VaultDownloadStatus.QUEUED,
                    VaultDownloadStatus.ACTIVE -> {
                        hasWork = true
                        job
                    }
                    VaultDownloadStatus.SEALING -> job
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
        runCatching {
            val wm = WorkManager.getInstance(appCtx)
            wm.cancelAllWorkByTag(WORK_TAG)
            wm.cancelAllWorkByTag(LEGACY_WORK_TAG)
            wm.pruneWork()
        }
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

    internal fun requeueOnWorkerStop(jobUuid: String, reasonLine: String = "Waiting to resume…") {
        synchronized(lock) {
            if (_isPausedAll.value) return
            _jobs.value = _jobs.value.map { job ->
                if (job.jobUuid == jobUuid &&
                    (job.status == VaultDownloadStatus.ACTIVE || job.status == VaultDownloadStatus.SEALING)
                ) {
                    job.copy(status = VaultDownloadStatus.QUEUED, statusLine = reasonLine)
                } else job
            }
        }
        _signal.tryEmit(Unit)
    }

    /**
     * Parks an Observe-originated Vault job in [VaultDownloadStatus.WAITING_FOR_WIFI] (CRIT-07)
     * so `claimNextJobs()` and `hasPendingOrActive()` exclude it until Wi-Fi reconnects.
     */
    internal fun markWaitingForWifi(jobUuid: String, reasonLine: String = "Waiting for Wi-Fi…") {
        synchronized(lock) {
            if (_isPausedAll.value) return
            _jobs.value = _jobs.value.map { job ->
                if (job.jobUuid == jobUuid &&
                    (job.status == VaultDownloadStatus.ACTIVE || job.status == VaultDownloadStatus.QUEUED)
                ) {
                    job.copy(status = VaultDownloadStatus.WAITING_FOR_WIFI, statusLine = reasonLine.take(120))
                } else job
            }
        }
        _signal.tryEmit(Unit)
    }

    /**
     * Promotes any [VaultDownloadStatus.WAITING_FOR_WIFI] jobs whose Observe network gate is now
     * satisfied back to [VaultDownloadStatus.QUEUED] and wakes `VaultDownloadWorker` (CRIT-07).
     */
    fun resumeWaitingForWifiJobs(context: Context): Int {
        val appCtx = context.applicationContext
        var promoted = 0
        synchronized(lock) {
            if (_isPausedAll.value) return 0
            _jobs.value = _jobs.value.map { job ->
                if (job.status == VaultDownloadStatus.WAITING_FOR_WIFI) {
                    val srcId = job.observeSourceId
                    val allowed = srcId == null ||
                        com.deniscerri.ytdl.util.ObserveNetworkGuard.evaluateNetworkForRun(appCtx, srcId).allowed
                    if (allowed) {
                        promoted++
                        job.copy(status = VaultDownloadStatus.QUEUED, statusLine = "")
                    } else {
                        job
                    }
                } else {
                    job
                }
            }
        }
        if (promoted > 0) {
            _signal.tryEmit(Unit)
            ensureWorkerRunning(appCtx)
        }
        return promoted
    }

    internal suspend fun completeJob(context: Context, jobUuid: String) {
        val appCtx = context.applicationContext
        val startWipeGen = VaultStorage.wipeGeneration.get()
        userCancelledUuids.remove(jobUuid)
        VaultRepository.removeInFlightDownloadStub(appCtx, jobUuid)
        val completedJob: VaultDownloadJob?
        synchronized(lock) {
            completedJob = _jobs.value.firstOrNull { it.jobUuid == jobUuid }
            _jobs.value = _jobs.value.filterNot { it.jobUuid == jobUuid }
        }
        // VA-H01 / VA-M02 / HIGH-11: Commit Observe `vh:` dedup token inside a Room @Transaction
        // so concurrent ObserveSourceWorker runs never overwrite each other's updates.
        val srcId = completedJob?.observeSourceId
        val dedupToken = completedJob?.observeDedupToken
        if (srcId != null && !dedupToken.isNullOrBlank() &&
            VaultStorage.wipeGeneration.get() == startWipeGen &&
            !VaultStorage.hasPendingCleanup(appCtx)
        ) {
            runCatching {
                val dao = com.deniscerri.ytdl.database.DBManager.getInstance(appCtx).observeSourcesDao
                if (VaultStorage.wipeGeneration.get() == startWipeGen) {
                    dao.appendProcessedLinkIfVault(srcId, dedupToken)
                }
            }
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
            container = job.item.container,
            removeAudio = job.item.videoPreferences.removeAudio,
            audioFormatIds = job.item.videoPreferences.audioFormatIDs.toList(),
            observeSourceId = job.observeSourceId,
            observeDedupToken = job.observeDedupToken,
            forceUseCookies = job.forceUseCookies,
            isolateFromMainAppSession = job.isolateFromMainAppSession,
            useOutsideAppCookies = job.useOutsideAppCookies,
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
            // VA-C02: Never call `VaultStorage.tempDirForJob` during cleanup (it mkdirs & writes
            // `.nomedia`, resurrecting `vault_tmp/` after wipe). Inspect the path read-only.
            val isolated = File(File(File(context.noBackupFilesDir, "vault_tmp"), jobUuid), "cookies.txt")
            if (isolated.exists()) VaultStorage.overwriteAndDelete(isolated)
            val f1 = EphemeralCookieExporter.getEphemeralCookieFile(context, jobId)
            if (f1.exists()) VaultStorage.overwriteAndDelete(f1)
            val f2 = File(context.cacheDir, "cookies_job_$jobId.txt")
            if (f2.exists()) VaultStorage.overwriteAndDelete(f2)
            val f3 = File(File(context.cacheDir, "auth_cookies"), "cookies_job_$jobId.txt")
            if (f3.exists()) VaultStorage.overwriteAndDelete(f3)
        }
    }

    private fun ensureWorkerRunning(context: Context) {
        if (!shouldScheduleFollowUpWorkLocked()) return
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val allowMetered = sp.getBoolean("metered_networks", true)
        val constraints = Constraints.Builder().apply {
            if (!allowMetered) setRequiredNetworkType(NetworkType.UNMETERED)
        }.build()

        val request = OneTimeWorkRequestBuilder<VaultDownloadWorker>()
            .addTag(WORK_TAG)
            .setConstraints(constraints)
            .build()

        // Use APPEND_OR_REPLACE instead of KEEP so an enqueue arriving during the worker's
        // exit transition chains a guaranteed follow-up execution instead of being ignored.
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
}
