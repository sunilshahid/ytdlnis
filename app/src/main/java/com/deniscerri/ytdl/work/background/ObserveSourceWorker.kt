package com.deniscerri.ytdl.work.background

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.repository.HistoryRepository
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.util.DownloadQueueUtil
import com.deniscerri.ytdl.util.Extensions.hasReachedEnd
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.ObserveAlarmScheduler
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.work.YTDLPCoroutineWorker
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ObserveSourceWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    private var preparedItem: ObserveSourcesItem? = null

    override fun shouldReleaseServerOnFinish(): Boolean = true

    override suspend fun shouldRunBeforeServerSetup(): Boolean {
        val sourceID = inputData.getLong("id", 0L)
        if (sourceID == 0L) return false

        val dbManager = DBManager.getInstance(context)
        val repo = ObserveSourcesRepository(dbManager.observeSourcesDao)
        val item = runCatching { repo.getByID(sourceID) }.getOrNull() ?: return false
        if (item.status == ObserveSourcesRepository.SourceStatus.STOPPED) return false

        // Step 1: Check network & Trusted Home Wi-Fi policy BEFORE starting any foreground service
        // or auxiliary PO-token server.
        val gate = ObserveNetworkGuard.evaluateNetworkForRun(context, sourceID)
        if (!gate.allowed) {
            Log.i("observe", "Skipping observe run for ${item.name}: ${gate.reason}")
            ObserveNetworkGuard.setLastSkipReason(context, sourceID, gate.reason)
            runCatching {
                NotificationManagerCompat.from(context)
                    .cancel(ObserveNetworkGuard.notificationIdForSource(sourceID))
            }
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                !item.hasReachedEnd(System.currentTimeMillis())
            ) {
                ObserveAlarmScheduler(context).schedule(item)
            }
            return false
        }

        ObserveNetworkGuard.setLastSkipReason(context, sourceID, null)
        if (ObserveNetworkGuard.isWatchLaterUrl(item.url) && !ObserveNetworkGuard.hasCookiesConfigured(context)) {
            Log.w("observe", "Skipping Watch Later observe run for ${item.name}: no cookies configured")
            ObserveNetworkGuard.setLastSkipReason(context, sourceID, "Sign in or import YouTube cookies for Watch Later")
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                !item.hasReachedEnd(System.currentTimeMillis())
            ) {
                ObserveAlarmScheduler(context).schedule(item)
            }
            return false
        }
        preparedItem = item
        return true
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val sourceID = inputData.getLong("id", 0L)
        val item = preparedItem ?: runCatching {
            if (sourceID != 0L) {
                DBManager.getInstance(context).observeSourcesDao.getByID(sourceID)
            } else null
        }.getOrNull()
        val isVaultTarget = item?.downloadItemTemplate?.vaultMode == true
        val title = item?.name.orEmpty()
        return buildForegroundInfo(sourceID, title, isVaultTarget)
    }

    private fun buildForegroundInfo(
        sourceID: Long,
        title: String,
        isVaultTarget: Boolean,
    ): ForegroundInfo {
        val notificationUtil = NotificationUtil(App.instance)
        val notificationId = ObserveNetworkGuard.notificationIdForSource(sourceID)
        val notification = if (isVaultTarget) {
            notificationUtil.createNeutralWorkerNotification()
        } else {
            notificationUtil.createObserveSourcesNotification(title)
        }
        return if (Build.VERSION.SDK_INT >= 33) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    override suspend fun runWork(): Result {
        val sourceID = inputData.getLong("id", 0L)
        if (sourceID == 0L) return Result.success()

        val dbManager = DBManager.getInstance(context)
        val repo = ObserveSourcesRepository(dbManager.observeSourcesDao)
        val historyRepo = HistoryRepository(dbManager.historyDao)
        val commandTemplateDao = dbManager.commandTemplateDao
        val resultRepository = ResultRepository(dbManager.resultDao, commandTemplateDao, context)

        val item = preparedItem ?: runCatching { repo.getByID(sourceID) }.getOrNull() ?: return Result.success()
        if (item.status == ObserveSourcesRepository.SourceStatus.STOPPED) return Result.success()

        // Re-verify network right before showing any foreground notification (in case Wi-Fi changed
        // while waiting for auxiliary services).
        val gate = ObserveNetworkGuard.evaluateNetworkForRun(context, sourceID)
        if (!gate.allowed) {
            Log.i("observe", "Skipping observe run for ${item.name}: ${gate.reason}")
            ObserveNetworkGuard.setLastSkipReason(context, sourceID, gate.reason)
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                !item.hasReachedEnd(System.currentTimeMillis())
            ) {
                ObserveAlarmScheduler(context).schedule(item)
            }
            return Result.success()
        }
        ObserveNetworkGuard.setLastSkipReason(context, sourceID, null)

        val isVaultTarget = item.downloadItemTemplate.vaultMode
        val notificationId = ObserveNetworkGuard.notificationIdForSource(sourceID)
        try {
            setForeground(buildForegroundInfo(sourceID, item.name, isVaultTarget))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w("observe", "Unable to promote ObserveSourceWorker to foreground: ${e.message}")
        }

        var finished = false
        try {
            val isWatchLater = ObserveNetworkGuard.isWatchLaterUrl(item.url)
            val useCookies = ObserveNetworkGuard.getSourceUseCookies(context, sourceID, item.url)
            val flatPlaylist = ObserveNetworkGuard.isFlatPlaylistEnabled(context)
            val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)

            val fetchedList = withTimeoutOrNull(OBSERVE_FETCH_TIMEOUT_MS) {
                if (isWatchLater || useCookies || flatPlaylist) {
                    ytdlpUtil.getObserveSourceResults(
                        url = item.url,
                        useCookies = useCookies,
                        forceFlatPlaylist = flatPlaylist || isWatchLater,
                    )
                } else {
                    resultRepository.getResultsFromSource(
                        item.url,
                        resetResults = false,
                        addToResults = false,
                        singleItem = false,
                    )
                }
            }
            if (fetchedList == null) {
                Log.w("observe", "Observe fetch timed out for ${item.name}")
                ObserveNetworkGuard.setLastSkipReason(context, sourceID, "Check timed out · will retry next cycle")
                if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                    !item.hasReachedEnd(System.currentTimeMillis())
                ) {
                    ObserveAlarmScheduler(context).schedule(item)
                }
                return Result.success()
            }
            if (fetchedList.isEmpty() && item.getOnlyNewUploads && item.runCount == 0) {
                // Never advance runCount from 0 on an empty first scan (e.g. expired cookies / transient error),
                // otherwise the next successful scan would download the entire pre-existing backlog.
                Log.w("observe", "Empty initial scan for ${item.name}; keeping baseline uninitialized")
                ObserveNetworkGuard.setLastSkipReason(
                    context,
                    sourceID,
                    if (isWatchLater) "No Watch Later videos read · check YouTube cookies" else "No videos found on initial scan"
                )
                if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                    !item.hasReachedEnd(System.currentTimeMillis())
                ) {
                    ObserveAlarmScheduler(context).schedule(item)
                }
                return Result.success()
            }
            val list = fetchedList.reversed()

            // Delete downloaded items not present in source if sync is enabled (never touch public history for Vault targets)
            if (!isVaultTarget && item.syncWithSource && item.alreadyProcessedLinks.isNotEmpty()) {
                val processedLinks = item.alreadyProcessedLinks
                val incomingKeys = list.mapTo(HashSet()) {
                    ObserveNetworkGuard.canonicalVideoKey(it.url)
                }

                val linksNotPresentAnymore = processedLinks.filter { link ->
                    ObserveNetworkGuard.canonicalVideoKey(link) !in incomingKeys
                }
                linksNotPresentAnymore.forEach {
                    val historyItems = historyRepo.getAllByURL(it)
                    historyItems.filter { h -> h.type == item.downloadItemTemplate.type }.forEach { h ->
                        historyRepo.delete(h, true)
                    }
                }
            }

            val ignoredKeys = item.ignoredLinks.mapTo(HashSet()) {
                ObserveNetworkGuard.canonicalVideoKey(it)
            }
            val processedKeys = item.alreadyProcessedLinks.mapTo(HashSet()) {
                ObserveNetworkGuard.canonicalVideoKey(it)
            }
            val toProcess = mutableListOf<ResultItem>()
            val newlyIgnoredUrls = mutableListOf<String>()

            // Filter what results need to be downloaded or skipped (canonical Video ID diff prevents re-downloading watched/deleted videos)
            for (result in list) {
                val url = result.url
                val canonicalKey = ObserveNetworkGuard.canonicalVideoKey(url)

                if (item.ignoredLinks.contains(url) || canonicalKey in ignoredKeys) {
                    continue
                }

                val history = if (isVaultTarget) emptyList() else historyRepo.getAllByURLAndType(url, item.downloadItemTemplate.type)
                val hasHistory = history.isNotEmpty()
                val hasExistingFile = history.any { h -> h.downloadPath.any { path -> FileUtil.exists(path) } }

                // First-run "only new uploads" — ONLY if truly new (no history exists)
                if (item.getOnlyNewUploads && item.runCount == 0 && !hasHistory) {
                    item.ignoredLinks.add(url)
                    ignoredKeys.add(canonicalKey)
                    newlyIgnoredUrls.add(url)
                    continue
                }

                // Retry missing downloads overrides everything except ignoredLinks (non-vault only)
                if (!isVaultTarget && item.retryMissingDownloads && (!hasHistory || !hasExistingFile)) {
                    toProcess.add(result)
                    continue
                }

                if (item.alreadyProcessedLinks.contains(url) ||
                    canonicalKey in processedKeys ||
                    ObserveNetworkGuard.isAlreadySynced(context, sourceID, url, isWatchLater)
                ) {
                    continue
                }

                toProcess.add(result)
            }

            if (newlyIgnoredUrls.isNotEmpty() && isWatchLater) {
                ObserveNetworkGuard.markSynced(context, sourceID, newlyIgnoredUrls, isWatchLater = true)
            }

            val downloadItems = mutableListOf<DownloadItem>()
            toProcess.forEach {
                val string = Gson().toJson(item.downloadItemTemplate, DownloadItem::class.java)
                val downloadItem = Gson().fromJson(string, DownloadItem::class.java)
                downloadItem.title = it.title
                downloadItem.author = it.author
                downloadItem.duration = it.duration
                downloadItem.website = it.website
                downloadItem.url = it.url
                downloadItem.thumb = it.thumb
                downloadItem.status = DownloadRepository.Status.Queued.toString()
                // Download each discovered item directly by its own video URL instead of re-scanning
                // playlistURL (e.g. Watch Later list=WL) via --match-filter inside DownloadWorker.
                downloadItem.playlistTitle = it.playlistTitle
                downloadItem.playlistURL = null
                downloadItem.playlistIndex = null
                downloadItem.downloadStartTime = 0L
                downloadItem.id = 0L
                if (isVaultTarget) {
                    downloadItem.vaultMode = true
                    downloadItem.incognito = true
                    downloadItem.SaveThumb = false
                    downloadItem.videoPreferences.alsoDownloadAsAudio = false
                }
                downloadItems.add(downloadItem)
            }

            if (downloadItems.isNotEmpty()) {
                val enqueueResult = DownloadQueueUtil(context).enqueue(downloadItems)
                val duplicateIds = enqueueResult.duplicates.mapTo(HashSet()) { it.downloadItemID }
                val duplicateUrls = if (duplicateIds.isNotEmpty()) {
                    downloadItems.filter { it.id in duplicateIds }.map { it.url }
                } else {
                    emptyList()
                }
                val confirmedUrls = (
                    enqueueResult.queued.map { it.url } +
                        enqueueResult.vaultQueued.map { it.url } +
                        duplicateUrls
                    ).distinct()
                if (confirmedUrls.isNotEmpty()) {
                    item.alreadyProcessedLinks.addAll(confirmedUrls)
                    ObserveNetworkGuard.markSynced(
                        context = context,
                        sourceId = sourceID,
                        urls = confirmedUrls,
                        isWatchLater = isWatchLater,
                    )
                }
            }

            item.runCount += 1
            val currentTime = System.currentTimeMillis()
            finished = item.hasReachedEnd(currentTime)
            if (finished) item.status = ObserveSourcesRepository.SourceStatus.STOPPED
            withContext(Dispatchers.IO) { repo.update(item) }

        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e("observe", "Observe run failed for ${item.name}", e)
        } finally {
            runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
        }

        if (!finished && item.status == ObserveSourcesRepository.SourceStatus.ACTIVE) {
            ObserveAlarmScheduler(context).schedule(item)
        }
        return Result.success()

    }

    companion object {
        private const val OBSERVE_FETCH_TIMEOUT_MS = 90_000L
    }

}