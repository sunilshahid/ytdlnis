package com.deniscerri.ytdl.work.background

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.repository.HistoryRepository
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.util.DownloadQueueUtil
import com.deniscerri.ytdl.util.Extensions.calculateNextTimeForObserving
import com.deniscerri.ytdl.util.Extensions.hasReachedEnd
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.ObserveAlarmScheduler
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.work.YTDLPCoroutineWorker
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class ObserveSourceWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {
    override suspend fun runWork(): Result {
        val sourceID = inputData.getLong("id", 0)
        if (sourceID == 0L) return Result.success()

        val notificationUtil = NotificationUtil(App.instance)
        val dbManager = DBManager.getInstance(context)
        val repo =
            ObserveSourcesRepository(dbManager.observeSourcesDao)
        val historyRepo = HistoryRepository(dbManager.historyDao)
        val commandTemplateDao = dbManager.commandTemplateDao
        val resultRepository = ResultRepository(dbManager.resultDao, commandTemplateDao, context)

        val item = runCatching { repo.getByID(sourceID) }.getOrNull() ?: return Result.success()
        if (item.status == ObserveSourcesRepository.SourceStatus.STOPPED) return Result.success()

        // Step 1: Check network & Trusted Home Wi-Fi policy FIRST before fetching anything
        val gate = com.deniscerri.ytdl.util.ObserveNetworkGuard.evaluateNetworkForRun(context, sourceID)
        if (!gate.allowed) {
            Log.i("observe", "Skipping observe run for ${item.name}: ${gate.reason}")
            com.deniscerri.ytdl.util.ObserveNetworkGuard.setLastSkipReason(context, sourceID, gate.reason)
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE && !item.hasReachedEnd(System.currentTimeMillis())) {
                ObserveAlarmScheduler(context).schedule(item)
            }
            return Result.success()
        }
        com.deniscerri.ytdl.util.ObserveNetworkGuard.setLastSkipReason(context, sourceID, null)

        val isVaultTarget = item.downloadItemTemplate.vaultMode
        val workerID = System.currentTimeMillis().toInt()
        val notification = if (isVaultTarget) {
            notificationUtil.createNeutralWorkerNotification()
        } else {
            notificationUtil.createObserveSourcesNotification(item.name)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            setForegroundAsync(
                ForegroundInfo(
                    workerID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            )
        } else {
            setForegroundAsync(ForegroundInfo(workerID, notification))
        }

        var finished = false
        try {
            val isWatchLater = com.deniscerri.ytdl.util.ObserveNetworkGuard.isWatchLaterUrl(item.url)
            val useCookies = com.deniscerri.ytdl.util.ObserveNetworkGuard.getSourceUseCookies(context, sourceID, item.url)
            val flatPlaylist = com.deniscerri.ytdl.util.ObserveNetworkGuard.isFlatPlaylistEnabled(context)
            val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)

            val list = runCatching {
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
            }.onFailure {
                Log.e("observe", it.toString())
            }.getOrElse { listOf() }.reversed()

            // Delete downloaded items not present in source if sync is enabled (never touch public history for Vault targets)
            if (!isVaultTarget && item.syncWithSource && item.alreadyProcessedLinks.isNotEmpty()) {
                val processedLinks = item.alreadyProcessedLinks
                val incomingKeys = list.mapTo(HashSet()) {
                    com.deniscerri.ytdl.util.ObserveNetworkGuard.canonicalVideoKey(it.url)
                }

                val linksNotPresentAnymore = processedLinks.filter { link ->
                    com.deniscerri.ytdl.util.ObserveNetworkGuard.canonicalVideoKey(link) !in incomingKeys
                }
                linksNotPresentAnymore.forEach {
                    val historyItems = historyRepo.getAllByURL(it)
                    historyItems.filter { h -> h.type == item.downloadItemTemplate.type }.forEach { h ->
                        historyRepo.delete(h, true)
                    }
                }
            }

            val ignoredKeys = item.ignoredLinks.mapTo(HashSet()) {
                com.deniscerri.ytdl.util.ObserveNetworkGuard.canonicalVideoKey(it)
            }
            val processedKeys = item.alreadyProcessedLinks.mapTo(HashSet()) {
                com.deniscerri.ytdl.util.ObserveNetworkGuard.canonicalVideoKey(it)
            }
            val toProcess = mutableListOf<ResultItem>()
            val newlyIgnoredUrls = mutableListOf<String>()

            // Filter what results need to be downloaded or skipped (canonical Video ID diff prevents re-downloading watched/deleted videos)
            for (result in list) {
                val url = result.url
                val canonicalKey = com.deniscerri.ytdl.util.ObserveNetworkGuard.canonicalVideoKey(url)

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
                    com.deniscerri.ytdl.util.ObserveNetworkGuard.isAlreadySynced(context, sourceID, url, isWatchLater)
                ) {
                    continue
                }

                toProcess.add(result)
            }

            if (newlyIgnoredUrls.isNotEmpty() && isWatchLater) {
                com.deniscerri.ytdl.util.ObserveNetworkGuard.markSynced(context, sourceID, newlyIgnoredUrls, isWatchLater = true)
            }

            val downloadItems = mutableListOf<DownloadItem>()
            toProcess.forEach {
                val string = Gson().toJson(item.downloadItemTemplate, DownloadItem::class.java)
                val downloadItem = Gson().fromJson(string, DownloadItem::class.java)
                downloadItem.title = it.title
                downloadItem.duration = it.duration
                downloadItem.website = it.website
                downloadItem.url = it.url
                downloadItem.thumb = it.thumb
                downloadItem.status = DownloadRepository.Status.Queued.toString()
                downloadItem.playlistTitle = it.playlistTitle
                downloadItem.playlistURL = it.playlistURL
                downloadItem.playlistIndex = it.playlistIndex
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
                DownloadQueueUtil(context).enqueue(downloadItems)
                val enqueuedUrls = downloadItems.map { it.url }
                item.alreadyProcessedLinks.addAll(enqueuedUrls)
                com.deniscerri.ytdl.util.ObserveNetworkGuard.markSynced(
                    context = context,
                    sourceId = sourceID,
                    urls = enqueuedUrls,
                    isWatchLater = isWatchLater,
                )
            }

            item.runCount += 1
            val currentTime = System.currentTimeMillis()
            finished = item.hasReachedEnd(currentTime)
            if (finished) item.status = ObserveSourcesRepository.SourceStatus.STOPPED
            withContext(Dispatchers.IO) { repo.update(item) }

        } catch (e: Exception) {
            Log.e("observe", "Observe run failed for ${item.name}", e)
        }

        if (!finished && item.status == ObserveSourcesRepository.SourceStatus.ACTIVE) {
            ObserveAlarmScheduler(context).schedule(item)
        }
        return Result.success()

    }

}