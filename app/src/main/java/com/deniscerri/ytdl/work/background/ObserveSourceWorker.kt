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
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class ObserveSourceWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    private var preparedItem: ObserveSourcesItem? = null

    override fun shouldReleaseServerOnFinish(): Boolean = true

    override suspend fun shouldUseBgUtilsServer(): Boolean =
        preparedItem?.downloadItemTemplate?.vaultMode != true

    override suspend fun shouldRunBeforeServerSetup(): Boolean {
        val sourceID = inputData.getLong("id", 0L)
        if (sourceID == 0L) return false

        val dbManager = DBManager.getInstance(context)
        val repo = ObserveSourcesRepository(dbManager.observeSourcesDao)
        val item = runCatching { repo.getByID(sourceID) }.getOrNull() ?: return false
        if (item.status == ObserveSourcesRepository.SourceStatus.STOPPED) return false

        // VA-M04: Abort cleanly before fetching or advancing runCount when Vault envelope is unavailable.
        val isVaultTarget = item.downloadItemTemplate.vaultMode
        if (isVaultTarget &&
            com.deniscerri.ytdl.vault.VaultRepository.loadEnvelopeState(context) !is
                com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded
        ) {
            return false
        }

        // Step 1: Check network & Trusted Home Wi-Fi policy BEFORE starting any foreground service
        // or auxiliary PO-token server.
        val logLabel = if (isVaultTarget) "source #$sourceID" else item.name
        val gate = ObserveNetworkGuard.evaluateNetworkForRun(context, sourceID)
        if (!gate.allowed) {
            Log.i("observe", "Skipping observe run for $logLabel: ${gate.reason}")
            ObserveNetworkGuard.markPendingWifiCheck(context, sourceID, gate.reason)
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
            Log.w("observe", "Skipping Watch Later observe run for $logLabel: no cookies configured")
            ObserveNetworkGuard.clearPendingWifiCheck(context, sourceID)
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
        val startWipeGen = com.deniscerri.ytdl.vault.VaultStorage.wipeGeneration.get()

        // Re-verify network right before showing any foreground notification (in case Wi-Fi changed
        // while waiting for auxiliary services).
        val isVaultTarget = item.downloadItemTemplate.vaultMode
        if (isVaultTarget &&
            com.deniscerri.ytdl.vault.VaultRepository.loadEnvelopeState(context) !is
                com.deniscerri.ytdl.vault.VaultEnvelopeLoadState.Loaded
        ) {
            return Result.success()
        }
        val logLabel = if (isVaultTarget) "source #$sourceID" else item.name
        val gate = ObserveNetworkGuard.evaluateNetworkForRun(context, sourceID)
        if (!gate.allowed) {
            Log.i("observe", "Skipping observe run for $logLabel: ${gate.reason}")
            ObserveNetworkGuard.markPendingWifiCheck(context, sourceID, gate.reason)
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE &&
                !item.hasReachedEnd(System.currentTimeMillis())
            ) {
                ObserveAlarmScheduler(context).schedule(item)
            }
            return Result.success()
        }
        ObserveNetworkGuard.setLastSkipReason(context, sourceID, null)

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
                if (isVaultTarget || isWatchLater || useCookies || flatPlaylist) {
                    ytdlpUtil.getObserveSourceResults(
                        url = item.url,
                        useCookies = useCookies,
                        forceFlatPlaylist = flatPlaylist || isWatchLater,
                        isVaultTarget = isVaultTarget,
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
                Log.w("observe", "Observe fetch timed out for $logLabel")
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
                Log.w("observe", "Empty initial scan for $logLabel; keeping baseline uninitialized")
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

            val ignoredKeys = item.ignoredLinks.mapTo(HashSet()) { entry ->
                if (entry.startsWith(VAULT_HASH_PREFIX)) entry else ObserveNetworkGuard.canonicalVideoKey(entry)
            }
            val processedKeys = item.alreadyProcessedLinks.mapTo(HashSet()) { entry ->
                if (entry.startsWith(VAULT_HASH_PREFIX)) entry else ObserveNetworkGuard.canonicalVideoKey(entry)
            }
            val activeVaultTokens = if (isVaultTarget) {
                com.deniscerri.ytdl.vault.download.VaultDownloadQueue.activeObserveTokens(sourceID)
            } else {
                emptySet()
            }
            val toProcess = mutableListOf<ResultItem>()
            val newlyIgnoredUrls = mutableListOf<String>()
            val newlyIgnoredStoredLinks = mutableListOf<String>()
            val newlyProcessedLinks = mutableListOf<String>()

            // Filter what results need to be downloaded or skipped (canonical Video ID diff prevents re-downloading watched/deleted videos)
            for (result in list) {
                val url = result.url
                val canonicalKey = ObserveNetworkGuard.canonicalVideoKey(url)
                val vaultToken = if (isVaultTarget) vaultDedupToken(canonicalKey) else null
                val storedLink = vaultToken ?: url

                if (item.ignoredLinks.contains(url) ||
                    canonicalKey in ignoredKeys ||
                    (vaultToken != null && vaultToken in ignoredKeys)
                ) {
                    continue
                }

                val history = if (isVaultTarget) emptyList() else historyRepo.getAllByURLAndType(url, item.downloadItemTemplate.type)
                val hasHistory = history.isNotEmpty()
                val hasExistingFile = history.any { h -> h.downloadPath.any { path -> FileUtil.exists(path) } }

                // First-run "only new uploads" — ONLY if truly new (no history exists)
                if (item.getOnlyNewUploads && item.runCount == 0 && !hasHistory) {
                    item.ignoredLinks.add(storedLink)
                    newlyIgnoredStoredLinks.add(storedLink)
                    ignoredKeys.add(vaultToken ?: canonicalKey)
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
                    (vaultToken != null && (vaultToken in processedKeys || vaultToken in activeVaultTokens)) ||
                    (!isVaultTarget && ObserveNetworkGuard.isAlreadySynced(context, sourceID, url, isWatchLater))
                ) {
                    continue
                }

                toProcess.add(result)
            }

            if (!isVaultTarget && newlyIgnoredUrls.isNotEmpty() && isWatchLater) {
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
                    downloadItem.videoPreferences.burnSubs = false
                    downloadItem.videoPreferences.recodeVideo = false
                    downloadItem.videoPreferences.splitByChapters = false
                    downloadItem.videoPreferences.sponsorBlockFilters = arrayListOf()
                    downloadItem.videoPreferences.liveFromStart = false
                    downloadItem.videoPreferences.cropValues = ""
                    downloadItem.downloadSections = ""
                    downloadItem.extraCommands = ""
                }
                downloadItems.add(downloadItem)
            }

            if (downloadItems.isNotEmpty()) {
                if (isVaultTarget) {
                    // VA-H01 / VA-M02: Route directly with per-source cookie & network metadata;
                    // `VaultDownloadQueue.completeJob` appends `vh:` dedup tokens only once ingest commits.
                    if (com.deniscerri.ytdl.vault.VaultStorage.wipeGeneration.get() == startWipeGen &&
                        !com.deniscerri.ytdl.vault.VaultStorage.hasPendingCleanup(context)
                    ) {
                        val dedupByUrl = downloadItems.associate { dl ->
                            dl.url to vaultDedupToken(ObserveNetworkGuard.canonicalVideoKey(dl.url))
                        }
                        com.deniscerri.ytdl.vault.download.VaultDownloadQueue.enqueue(
                            context = context,
                            rawItems = downloadItems,
                            forceUseCookies = useCookies || isWatchLater,
                            observeSourceId = sourceID,
                            observeDedupTokens = dedupByUrl,
                        )
                    }
                } else {
                    val enqueueResult = DownloadQueueUtil(context).enqueue(downloadItems)
                    val duplicateIds = enqueueResult.duplicates.mapTo(HashSet()) { it.downloadItemID }
                    val duplicateUrls = if (duplicateIds.isNotEmpty()) {
                        downloadItems.filter { it.id in duplicateIds }.map { it.url }
                    } else {
                        emptyList()
                    }
                    val confirmedUrls = (enqueueResult.queued.map { it.url } + duplicateUrls).distinct()
                    if (confirmedUrls.isNotEmpty()) {
                        newlyProcessedLinks.addAll(confirmedUrls)
                        ObserveNetworkGuard.markSynced(
                            context = context,
                            sourceId = sourceID,
                            urls = confirmedUrls,
                            isWatchLater = isWatchLater,
                        )
                    }
                }
            }

            // VA-H03: If Vault was wiped or this source was deleted while fetch ran, never write back
            // `last_check_ms_<id>` or re-arm alarms.
            if (isVaultTarget &&
                (com.deniscerri.ytdl.vault.VaultStorage.wipeGeneration.get() != startWipeGen ||
                    withContext(Dispatchers.IO) { repo.getAll().none { it.id == sourceID } })
            ) {
                finished = true
                return Result.success()
            }

            // HIGH-11: Merge scan deltas onto the latest Room row inside a @Transaction so
            // concurrent VaultDownloadQueue.completeJob dedup writes are never overwritten.
            val currentTime = System.currentTimeMillis()
            val projectedItem = item.copy(runCount = item.runCount + 1)
            finished = projectedItem.hasReachedEnd(currentTime)
            val updatedRow = withContext(Dispatchers.IO) {
                dbManager.observeSourcesDao.recordObserveRunCompletion(
                    sourceId = sourceID,
                    addProcessedLinks = newlyProcessedLinks,
                    addIgnoredLinks = newlyIgnoredStoredLinks,
                    incrementRunCount = true,
                    newStatus = if (finished) ObserveSourcesRepository.SourceStatus.STOPPED else null,
                )
            }
            if (updatedRow == null) {
                finished = true
                return Result.success()
            }
            item.runCount = updatedRow.runCount
            item.status = updatedRow.status
            ObserveNetworkGuard.markCheckedNow(context, sourceID, currentTime)

        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (isVaultTarget) {
                Log.e("observe", "Observe run failed for $logLabel (${e.javaClass.simpleName})")
            } else {
                Log.e("observe", "Observe run failed for $logLabel", e)
            }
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
        private const val VAULT_HASH_PREFIX = "vh:"

        internal fun vaultDedupToken(canonicalKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonicalKey.toByteArray(StandardCharsets.UTF_8))
            return VAULT_HASH_PREFIX + digest.joinToString("") { "%02x".format(it) }
        }
    }

}