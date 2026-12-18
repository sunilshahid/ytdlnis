package com.deniscerri.ytdl.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.preference.PreferenceManager
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.SessionOrchestrator
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.util.Extensions.getMediaDuration
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.download.VaultDownloadJob
import com.deniscerri.ytdl.vault.download.VaultDownloadQueue
import com.deniscerri.ytdl.vault.ingest.VaultImporter
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Dedicated background worker for the separate Private Vault download queue.
 *
 * Completely isolated from public [DownloadWorker]:
 * - Uses a neutral WorkManager tag (`"media_sync"`) and unique work name (`"media_sync_queue"`).
 * - Uses its own neutral `VISIBILITY_SECRET` foreground notification ID (`1000000001`).
 * - Honors Vault Settings (`concurrentDownloads` 1..5 and `concurrentFragments` 1..16) dynamically.
 * - Never writes to `downloads`, `history`, `logs`, `WorkerEventBus`, or public notifications.
 * - Securely shreds `activeRequest` config files, ephemeral cookies, and `vault_tmp/{uuid}` in `finally` (V-06).
 * - Seals encrypted `.fail.enc` notices via `ingestPublicKeyB64` on error so failures never vanish silently (V-10).
 */
class VaultDownloadWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    override fun shouldReleaseServerOnFinish(): Boolean = true

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notifUtil = NotificationUtil(App.instance)
        val workNotif = notifUtil.createNeutralWorkerNotification()
        return ForegroundInfo(
            VAULT_FOREGROUND_NOTIFICATION_ID,
            workNotif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    override suspend fun runWork(): Result {
        if (isStopped) return Result.success()
        setForegroundSafely()

        val parentContext = currentCoroutineContext()
        val workerScope = CoroutineScope(
            parentContext + Dispatchers.IO + SupervisorJob(parentContext[Job.Key])
        )
        val dbManager = DBManager.getInstance(context)
        val ytdlpUtil = YTDLPUtil(context, dbManager.commandTemplateDao)
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val activeCoroutines = mutableListOf<Job>()

        while (!isStopped) {
            activeCoroutines.removeAll { !it.isActive }

            if (VaultDownloadQueue.isPausedAll.value) {
                break
            }

            val tuning = VaultRepository.getVaultDownloadTuning(context)
            val claimed = VaultDownloadQueue.claimNextJobs(tuning.concurrentDownloads)
            for (job in claimed) {
                val coroutine = workerScope.launch {
                    executeVaultJob(job, ytdlpUtil, sharedPreferences, tuning.concurrentFragments)
                }
                activeCoroutines.add(coroutine)
            }

            if (!VaultDownloadQueue.hasPendingOrActive() && activeCoroutines.none { it.isActive }) {
                break
            }

            // Wake up immediately on queue signal (enqueue, completion, tuning change) or 600ms tick
            withTimeoutOrNull(600L) {
                VaultDownloadQueue.signal.first()
            }
            delay(100L)
        }

        // Wait briefly for any finishing sealing jobs if worker wasn't stopped externally
        if (!isStopped) {
            activeCoroutines.forEach { runCatching { it.join() } }
        }
        runCatching { WorkManager.getInstance(context.applicationContext).pruneWork() }
        return Result.success()
    }

    private suspend fun executeVaultJob(
        job: VaultDownloadJob,
        ytdlpUtil: YTDLPUtil,
        sharedPreferences: android.content.SharedPreferences,
        concurrentFragments: Int,
    ) {
        val vaultUuid = job.jobUuid
        val processId = VaultDownloadQueue.processIdFor(vaultUuid)
        val tempFileDir = VaultStorage.tempDirForJob(context, vaultUuid)
        val workItem = job.item.copy(
            downloadPath = tempFileDir.absolutePath,
            customFileNameTemplate = vaultUuid,
            SaveThumb = false,
            incognito = true,
            extraCommands = "",
            vaultMode = true,
            vaultJobUuid = vaultUuid,
        )

        var lastActiveRequest: YTDLRequest? = null

        try {
            val isYoutube = workItem.url.contains("youtube.com", ignoreCase = true) ||
                workItem.url.contains("youtu.be", ignoreCase = true)
            val useCookies = sharedPreferences.getBoolean("use_cookies", false)

            SessionOrchestrator.withAutoRetry(
                context = context,
                jobId = processId,
                isYoutube = isYoutube,
                useCookies = useCookies,
                cookieTargetDir = tempFileDir,
                secureCookieOverwrite = true,
            ) {
                if (isYoutube) {
                    com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenCoordinator
                        .getOrMintForYtDlp(context, workItem.url)
                }

                val activeRequest = ytdlpUtil.buildYTDLRequest(
                    downloadItem = workItem,
                    vaultConcurrentFragmentsOverride = concurrentFragments,
                )
                lastActiveRequest?.let { prev -> FileUtil.scrubConfigFiles(prev, secureOverwrite = true) }
                lastActiveRequest = activeRequest

                RuntimeManager.getInstance().destroyProcessById(processId)
                RuntimeManager.getInstance().execute(
                    request = activeRequest,
                    processId = processId,
                    redirectErrorStream = false,
                    usingCacheDir = false,
                    envOverrides = mapOf("TMPDIR" to tempFileDir.absolutePath),
                ) { progress, _, line ->
                    VaultDownloadQueue.updateProgress(vaultUuid, progress.toInt(), line)
                }
            }

            // Locate staged media output inside isolated vault_tmp/{uuid}/
            val mediaFile = tempFileDir.listFiles()
                ?.filter { f ->
                    f.isFile && f.length() > 0L &&
                        f.name != ".nomedia" &&
                        !f.name.endsWith(".part", true) &&
                        !f.name.endsWith(".ytdl", true) &&
                        !f.name.endsWith(".tmp", true) &&
                        !f.name.endsWith(".txt", true) &&
                        !f.name.endsWith(".jpg", true) &&
                        !f.name.endsWith(".jpeg", true) &&
                        !f.name.endsWith(".png", true) &&
                        !f.name.endsWith(".webp", true)
                }
                ?.maxByOrNull { f -> f.length() }
                ?: throw IOException("No media output file produced by downloader")

            VaultDownloadQueue.markSealing(vaultUuid)

            val durationMs = runCatching {
                val d = mediaFile.getMediaDuration(context)
                if (d > 0) d * 1000L else 0L
            }.getOrDefault(0L)

            val cleanTitle = workItem.title.ifEmpty { workItem.playlistTitle }
            val safeBase = cleanTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
            val friendlyFileName = if (mediaFile.nameWithoutExtension == vaultUuid && safeBase.isNotEmpty()) {
                val ext = mediaFile.extension.ifBlank { "mp4" }
                "$safeBase.$ext"
            } else {
                mediaFile.name
            }

            VaultImporter.ingestStagedDownload(
                context = context,
                sourceFile = mediaFile,
                jobTempDir = tempFileDir,
                preferredTitle = cleanTitle,
                sourceUrl = workItem.url,
                durationFallbackMs = durationMs,
                originalFileName = friendlyFileName,
                originalDir = job.originalDownloadPath.ifBlank { FileUtil.getDefaultVideoPath() },
                fromDownloadHistory = true,
                author = workItem.author,
                website = workItem.website,
                thumbUrl = workItem.thumb,
                durationText = workItem.duration,
                formatJson = runCatching { Gson().toJson(workItem.format) }.getOrDefault(""),
                downloadId = 0L,
            )

            VaultDownloadQueue.completeJob(context, vaultUuid)
        } catch (t: Throwable) {
            VaultDownloadQueue.failJob(
                context = context,
                job = job,
                errorReason = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            // V-06: Always shred activeRequest's config files, ephemeral cookies, and vault_tmp/{uuid}
            FileUtil.scrubConfigFiles(lastActiveRequest, secureOverwrite = true)
            VaultDownloadQueue.scrubJobCookieFiles(context, vaultUuid)
            VaultStorage.releaseTempDirForJob(context, vaultUuid)
        }
    }

    companion object {
        const val VAULT_FOREGROUND_NOTIFICATION_ID = 1000000001
    }
}
