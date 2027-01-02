package com.deniscerri.ytdl.idm.engine

import android.content.Context
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.cb.CbCookieSource
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbOutsideCookieResolver
import com.deniscerri.ytdl.cb.CbStorage
import com.deniscerri.ytdl.cb.CbVpnGuard
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.idm.IdmMediaKind
import com.deniscerri.ytdl.idm.VortexJobSpec
import com.deniscerri.ytdl.idm.manifest.IdmFilenameResolver
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.deniscerri.ytdl.util.Extensions.getMediaDuration
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.WorkerEventBus
import com.deniscerri.ytdl.work.DownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates Normal (non-Vault) Vortex Engine downloads inside YTDLnis's unified Room
 * `downloads` queue:
 * - Inserts a real [DownloadItem] (`downloadEngine = "vortex"` / `"vortex_sabr"`) so existing
 *   Downloads tabs, Pause/Resume/Cancel controls, notifications, and History work natively.
 * - Keeps cookies, auth headers, and SABR tokens strictly in process-local RAM ([VortexSecretStore]).
 * - Publishes live [VortexProgressSnapshot] telemetry via [progressByItemId] for multi-segment
 *   UI bars and `WorkerEventBus` text lines.
 * - Handles `LinkExpired` cleanly by preserving `.part` + `.vortex.meta` until the user taps
 *   **Refresh Link**, and supports seamless same-row `yt-dlp` fallback on [SabrFallbackToYtDlp].
 */
object VortexTransferManager {

    private val cancelFlags = ConcurrentHashMap<Long, AtomicBoolean>()
    private val _progressByItemId = MutableStateFlow<Map<Long, VortexProgressSnapshot>>(emptyMap())
    val progressByItemId: StateFlow<Map<Long, VortexProgressSnapshot>> = _progressByItemId.asStateFlow()

    /** Optional Phase 7 SABR executor hook registered by `VortexYoutubeSabrDownloader`. */
    @Volatile
    var sabrNormalExecutor: (
        suspend (
            context: Context,
            spec: VortexJobSpec,
            tempDir: File,
            processId: String,
            isCancelled: () -> Boolean,
            isVpnBlocked: () -> Boolean,
            onProgress: (VortexProgressSnapshot) -> Unit,
        ) -> File
    )? = null

    fun cancelActive(itemId: Long) {
        cancelFlags[itemId]?.set(true)
        runCatching { RuntimeManager.getInstance().destroyProcessById("vortex_$itemId") }
    }

    fun isVpnKillSwitchBlocking(context: Context): Boolean {
        val meta = CbStorage.loadPublicMeta(context)
        return meta.vpnKillSwitchEnabled && !CbVpnGuard.isVpnCurrentlyActive(context)
    }

    /**
     * Inserts a Normal Vortex job into Room `downloads`, caches secrets in [VortexSecretStore],
     * and wakes [DownloadWorker]. Returns the inserted `DownloadItem.id` (> 0) or -1 on error.
     */
    suspend fun enqueueNormalJob(context: Context, spec: VortexJobSpec): Long {
        val appCtx = context.applicationContext
        val db = DBManager.getInstance(appCtx)
        val dao = db.downloadDao
        val repo = DownloadRepository(dao)

        val resolvedExt = VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
            audioOnly = spec.audioOnly,
        )
        val safeFilename = spec.filename.ifBlank {
            IdmFilenameResolver.resolve(spec.title, null, spec.url, resolvedExt)
        }
        val engineTag = if (spec.kind == IdmMediaKind.YOUTUBE_SABR) {
            DownloadItem.ENGINE_VORTEX_SABR
        } else {
            DownloadItem.ENGINE_VORTEX
        }
        val host = CbDomainMatcher.extractHostFromUrl(spec.pageUrl.ifBlank { spec.url })
        val fmtNote = buildString {
            if (spec.audioOnly) {
                append(spec.audioCodecHint.ifBlank { "AUDIO" })
            } else {
                if (spec.targetHeight > 0) append("${spec.targetHeight}p") else append(spec.kind.name)
                if (spec.videoCodecHint.isNotBlank()) append(" ${spec.videoCodecHint}")
            }
        }
        val fmt = Format(
            format_id = if (spec.kind == IdmMediaKind.YOUTUBE_SABR) "sabr" else "vortex",
            container = resolvedExt,
            format_note = fmtNote,
            filesize = spec.totalBytes.coerceAtLeast(0L),
            _height = spec.targetHeight.takeIf { it > 0 }?.toString(),
        )
        val lastOrder = withContext(Dispatchers.IO) { dao.getLastQueueOrder() }
        val item = DownloadItem(
            id = 0L,
            url = spec.pageUrl.ifBlank { spec.url },
            title = spec.title.ifBlank { safeFilename.substringBeforeLast('.') },
            author = "",
            thumb = "",
            duration = if (spec.durationMs > 0L) (spec.durationMs / 1000L).toInt().toStringDuration(Locale.US) else "",
            type = if (spec.audioOnly) DownloadType.audio else DownloadType.video,
            format = fmt,
            container = resolvedExt,
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = if (spec.audioOnly) FileUtil.getDefaultAudioPath() else FileUtil.getDefaultVideoPath(),
            website = host,
            downloadSize = if (spec.totalBytes > 0L) Formatter.formatFileSize(appCtx, spec.totalBytes) else "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(),
            extraCommands = "",
            customFileNameTemplate = safeFilename.substringBeforeLast('.'),
            SaveThumb = false,
            status = DownloadRepository.Status.Queued.toString(),
            downloadStartTime = 0L,
            logID = null,
            incognito = true,
            queueOrder = lastOrder + 1,
            vaultMode = false,
            downloadEngine = engineTag,
        )

        val itemId = withContext(Dispatchers.IO) { dao.insert(item) }
        if (itemId <= 0L) return -1L
        val inserted = item.copy(id = itemId)
        val finalSpec = spec.copy(jobId = itemId.toString(), filename = safeFilename)
        VortexSecretStore.putVortexSpec(itemId, finalSpec)

        // Seed initial checkpoint metadata (non-secret) so Pause/Refresh always knows pageUrl & stream kind
        val tempDir = File(FileUtil.getCacheDownloadsPath(appCtx), itemId.toString()).apply { mkdirs() }
        runCatching {
            VortexCheckpointStore.save(
                tempDir,
                VortexCheckpointStore.Checkpoint(
                    kind = finalSpec.kind.name,
                    streamUrl = finalSpec.url,
                    audioUrl = finalSpec.audioUrl,
                    pageUrl = finalSpec.pageUrl,
                    title = finalSpec.title,
                    filename = finalSpec.filename,
                    container = finalSpec.container,
                    audioOnly = finalSpec.audioOnly,
                    connections = finalSpec.connections,
                    totalBytes = finalSpec.totalBytes,
                    etag = finalSpec.etag,
                    lastModified = finalSpec.lastModified,
                    videoCodecHint = finalSpec.videoCodecHint,
                    audioCodecHint = finalSpec.audioCodecHint,
                    dashVideoRepId = finalSpec.dashVideoRepId,
                    dashAudioRepId = finalSpec.dashAudioRepId,
                ),
            )
        }

        repo.startDownloadWorker(listOf(inserted), appCtx)
        return itemId
    }

    /**
     * Refreshes an expired Normal Vortex download (`Status.LinkExpired`) with freshly captured
     * stream URL, headers, and cookies, keeping `.part` and `.vortex.meta` byte/segment offsets
     * intact, and restarts [DownloadWorker].
     */
    suspend fun refreshExpiredLink(
        context: Context,
        downloadItemId: Long,
        freshSpec: VortexJobSpec,
    ): Boolean {
        val appCtx = context.applicationContext
        val db = DBManager.getInstance(appCtx)
        val dao = db.downloadDao
        val item = withContext(Dispatchers.IO) { dao.getNullableDownloadById(downloadItemId) } ?: return false

        val tempDir = File(FileUtil.getCacheDownloadsPath(appCtx), downloadItemId.toString())
        val existingCp = VortexCheckpointStore.load(tempDir)
        val mergedSpec = freshSpec.copy(
            jobId = downloadItemId.toString(),
            title = item.title.ifBlank { freshSpec.title },
            filename = existingCp?.filename?.takeIf { it.isNotBlank() } ?: freshSpec.filename,
            container = existingCp?.container?.takeIf { it.isNotBlank() } ?: freshSpec.container,
            audioOnly = existingCp?.audioOnly ?: freshSpec.audioOnly,
        )
        VortexSecretStore.putVortexSpec(downloadItemId, mergedSpec)

        if (existingCp != null) {
            runCatching {
                VortexCheckpointStore.save(
                    tempDir,
                    existingCp.copy(
                        streamUrl = mergedSpec.url,
                        audioUrl = mergedSpec.audioUrl ?: existingCp.audioUrl,
                        etag = mergedSpec.etag ?: existingCp.etag,
                        lastModified = mergedSpec.lastModified ?: existingCp.lastModified,
                    ),
                )
            }
        }

        item.status = DownloadRepository.Status.Queued.toString()
        withContext(Dispatchers.IO) { dao.update(item) }
        DownloadRepository(dao).startDownloadWorker(listOf(item), appCtx)
        return true
    }

    /**
     * Executes a Normal Vortex [DownloadItem] from inside [DownloadWorker].
     *
     * Returns `true` ONLY when a [SabrFallbackToYtDlp] requests transparent same-row handoff
     * to `DownloadWorker`'s `yt-dlp` pipeline (having already updated `downloadItem.downloadEngine`
     * to `ytdlp` and `downloadItem.url` to the canonical watch URL). Returns `false` when Vortex
     * fully handled the job (completed, paused, cancelled, LinkExpired, or errored).
     */
    suspend fun executeNormalDownload(
        context: Context,
        downloadItem: DownloadItem,
        tempFileDir: File,
        isWorkerStopped: () -> Boolean,
    ): Boolean {
        val appCtx = context.applicationContext
        val itemId = downloadItem.id
        val db = DBManager.getInstance(appCtx)
        val dao = db.downloadDao
        val historyDao = db.historyDao
        val notificationUtil = NotificationUtil(appCtx)
        val cancelFlag = AtomicBoolean(false)
        cancelFlags[itemId] = cancelFlag

        val isCancelled = {
            cancelFlag.get() || isWorkerStopped()
        }
        val isVpnBlocked = {
            isVpnKillSwitchBlocking(appCtx)
        }

        val processId = "vortex_$itemId"
        val spec = resolveEffectiveSpec(appCtx, downloadItem, tempFileDir)
        if (spec == null) {
            // Process restarted after pause and no stream URL is recoverable -> prompt Refresh Link
            downloadItem.status = DownloadRepository.Status.LinkExpired.toString()
            withContext(Dispatchers.IO) { dao.update(downloadItem) }
            WorkerEventBus.post(
                DownloadWorker.WorkerProgress(0, "Link expired — tap Refresh Link", itemId, downloadItem.logID)
            )
            notificationUtil.cancelDownloadNotification(itemId.toInt())
            cancelFlags.remove(itemId)
            return false
        }

        fun publishProgress(snap: VortexProgressSnapshot) {
            _progressByItemId.value = _progressByItemId.value + (itemId to snap)
            val pct = snap.progressPercent
            val line = formatProgressLine(appCtx, snap)
            WorkerEventBus.post(DownloadWorker.WorkerProgress(pct, line, itemId, downloadItem.logID))
            notificationUtil.updateDownloadNotification(
                itemId.toInt(),
                line,
                pct,
                0,
                downloadItem.title.ifEmpty { downloadItem.url },
                NotificationUtil.DOWNLOAD_SERVICE_CHANNEL_ID,
            )
        }

        try {
            val baseClient = VortexHttpClientFactory.createBaseClient(appCtx)
            val adaptiveClient = VortexHttpClientFactory.createAdaptiveClient(appCtx)

            val finalTempFile: File = when (spec.kind) {
                IdmMediaKind.YOUTUBE_SABR -> {
                    val exec = sabrNormalExecutor
                        ?: throw SabrFallbackToYtDlp("Native SABR engine not initialized")
                    exec(appCtx, spec, tempFileDir, processId, isCancelled, isVpnBlocked, ::publishProgress)
                }
                IdmMediaKind.HLS, IdmMediaKind.DASH -> {
                    VortexAdaptiveDownloader.downloadToDisk(
                        client = adaptiveClient,
                        processId = processId,
                        spec = spec,
                        tempDir = tempFileDir,
                        isCancelled = isCancelled,
                        isVpnBlocked = isVpnBlocked,
                        onProgress = ::publishProgress,
                    ).outputFile
                }
                IdmMediaKind.VIDEO, IdmMediaKind.AUDIO -> {
                    executeProgressiveNormal(
                        baseClient = baseClient,
                        processId = processId,
                        spec = spec,
                        tempDir = tempFileDir,
                        isCancelled = isCancelled,
                        isVpnBlocked = isVpnBlocked,
                        onProgress = ::publishProgress,
                    )
                }
            }

            // Move final file to user's download folder via FileUtil.moveFile
            val outDir = finalTempFile.parentFile ?: tempFileDir
            val keepCache = PreferenceManager.getDefaultSharedPreferences(appCtx).getBoolean("keep_cache", false)
            val movedPaths = FileUtil.moveFile(outDir, appCtx, downloadItem.downloadPath, keepCache) { movePct ->
                WorkerEventBus.post(
                    DownloadWorker.WorkerProgress(movePct, "Moving file… $movePct%", itemId, downloadItem.logID)
                )
            }
            val finalPaths = movedPaths.ifEmpty { listOf(finalTempFile.absolutePath) }
            FileUtil.scanMedia(finalPaths, appCtx)

            if (!downloadItem.incognito && finalPaths.isNotEmpty()) {
                val firstFile = File(finalPaths.first())
                val durSec = firstFile.getMediaDuration(appCtx)
                if (durSec > 0) downloadItem.duration = durSec.toStringDuration(Locale.US)
                downloadItem.format.filesize = firstFile.length()
                downloadItem.format.container = firstFile.extension

                val historyItem = HistoryItem(
                    id = 0L,
                    url = downloadItem.url,
                    title = downloadItem.title.ifEmpty { firstFile.nameWithoutExtension },
                    author = downloadItem.author,
                    duration = downloadItem.duration,
                    thumb = downloadItem.thumb,
                    type = downloadItem.type,
                    time = System.currentTimeMillis() / 1000L,
                    downloadPath = finalPaths,
                    website = downloadItem.website,
                    format = downloadItem.format,
                    filesize = firstFile.length(),
                    downloadId = itemId,
                    command = "vortex",
                    searchTags = downloadItem.searchTags,
                )
                val histId = historyDao.insert(historyItem)
                com.deniscerri.ytdl.search.MediaSearchIndexer.indexHistoryItemAsync(
                    context = appCtx,
                    historyItem = historyItem.copy(id = histId),
                    isIncognitoOrVault = downloadItem.incognito || downloadItem.vaultMode,
                )
            }

            withContext(Dispatchers.Main) {
                notificationUtil.cancelDownloadNotification(itemId.toInt())
                if (!downloadItem.incognito) {
                    val confTmp = Configuration(appCtx.resources.configuration)
                    confTmp.setLocale(LocaleUtil.currentLocale())
                    val localizedRes = appCtx.createConfigurationContext(confTmp).resources
                    notificationUtil.createDownloadFinished(
                        itemId,
                        downloadItem.title,
                        downloadItem.type,
                        finalPaths,
                        localizedRes,
                    )
                }
            }

            VortexCheckpointStore.delete(tempFileDir)
            runCatching { tempFileDir.deleteRecursively() }
            VortexSecretStore.removeVortexSpec(itemId)
            withContext(Dispatchers.IO) { dao.delete(itemId) }
            return false
        } catch (fallback: SabrFallbackToYtDlp) {
            // Same-row transparent fallback to yt-dlp
            val canonicalUrl = spec.sabrContext?.canonicalWatchUrl?.takeIf { it.isNotBlank() }
                ?: spec.pageUrl.takeIf { it.isNotBlank() }
                ?: downloadItem.url
            downloadItem.url = canonicalUrl
            downloadItem.downloadEngine = DownloadItem.ENGINE_YTDLP
            withContext(Dispatchers.IO) { dao.update(downloadItem) }
            VortexSecretStore.removeVortexSpec(itemId)
            WorkerEventBus.post(
                DownloadWorker.WorkerProgress(0, "Switching to yt-dlp…", itemId, downloadItem.logID)
            )
            return true
        } catch (expired: VortexLinkExpiredException) {
            // Preserve .part + .vortex.meta so user can tap "Refresh Link" and continue from exact offset!
            VortexSecretStore.removeVortexSpec(itemId)
            downloadItem.status = DownloadRepository.Status.LinkExpired.toString()
            withContext(Dispatchers.IO) { dao.update(downloadItem) }
            notificationUtil.cancelDownloadNotification(itemId.toInt())
            WorkerEventBus.post(
                DownloadWorker.WorkerProgress(0, "Link expired (HTTP ${expired.httpCode}) — tap Refresh Link", itemId, downloadItem.logID)
            )
            return false
        } catch (_: VortexCancelledException) {
            // Keep .part + .vortex.meta if Paused; clean up if Cancelled
            notificationUtil.cancelDownloadNotification(itemId.toInt())
            val latestStatus = withContext(Dispatchers.IO) { dao.getNullableDownloadById(itemId)?.status }
            if (latestStatus != DownloadRepository.Status.Paused.toString()) {
                VortexSecretStore.removeVortexSpec(itemId)
                VortexCheckpointStore.delete(tempFileDir)
                runCatching { tempFileDir.deleteRecursively() }
            }
            return false
        } catch (t: Throwable) {
            notificationUtil.cancelDownloadNotification(itemId.toInt())
            VortexSecretStore.removeVortexSpec(itemId)
            downloadItem.status = DownloadRepository.Status.Error.toString()
            withContext(Dispatchers.IO) { dao.update(downloadItem) }
            WorkerEventBus.post(
                DownloadWorker.WorkerProgress(100, t.message ?: "Vortex download failed", itemId, downloadItem.logID)
            )
            return false
        } finally {
            cancelFlags.remove(itemId)
            _progressByItemId.value = _progressByItemId.value - itemId
        }
    }

    private suspend fun executeProgressiveNormal(
        baseClient: okhttp3.OkHttpClient,
        processId: String,
        spec: VortexJobSpec,
        tempDir: File,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
    ): File {
        val outExt = VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
            audioOnly = spec.audioOnly,
        )
        val baseStem = spec.filename.substringBeforeLast('.').ifBlank { "media" }
        val outDir = File(tempDir, "out").apply { mkdirs() }
        val finalOutFile = File(outDir, "$baseStem.$outExt")

        val videoPart = File(tempDir, "media.part")
        val cpBase = VortexCheckpointStore.Checkpoint(
            kind = spec.kind.name,
            streamUrl = spec.url,
            audioUrl = spec.audioUrl,
            pageUrl = spec.pageUrl,
            title = spec.title,
            filename = spec.filename,
            container = spec.container,
            audioOnly = spec.audioOnly,
            connections = spec.connections,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
        )

        val videoRes = VortexSegmentedDownloader.downloadToFile(
            baseClient = baseClient,
            config = VortexSegmentedDownloader.RequestConfig(
                url = spec.url,
                headers = spec.headers,
                cookieHeader = spec.cookieHeader,
                netscapeCookies = spec.netscapeCookies,
                maxConnections = spec.connections,
                isCancelled = isCancelled,
                isVpnBlocked = isVpnBlocked,
                onProgress = onProgress,
            ),
            tempDir = tempDir,
            partFile = videoPart,
            checkpointBase = cpBase,
            saveCheckpoints = true,
        )

        val separateAudioUrl = if (!spec.audioOnly) spec.audioUrl?.takeIf { it.isNotBlank() } else null
        if (separateAudioUrl != null) {
            val audioPart = File(tempDir, "audio.part")
            val audioRes = VortexSegmentedDownloader.downloadToFile(
                baseClient = baseClient,
                config = VortexSegmentedDownloader.RequestConfig(
                    url = separateAudioUrl,
                    headers = spec.headers,
                    cookieHeader = spec.cookieHeader,
                    netscapeCookies = spec.netscapeCookies,
                    maxConnections = spec.connections.coerceAtMost(4),
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                ),
                tempDir = tempDir,
                partFile = audioPart,
                saveCheckpoints = false,
            )
            onProgress(VortexProgressSnapshot(downloadedBytes = videoRes.totalBytes, totalBytes = videoRes.totalBytes, statusText = "Remuxing…"))
            VortexRemuxer.remuxDiskFiles(
                processId = processId,
                workDir = tempDir,
                videoInput = videoRes.file,
                audioInput = audioRes.file,
                outputFile = finalOutFile,
                outputExt = outExt,
                isMpegTsHls = false,
                audioCodecHint = spec.audioCodecHint,
                audioOnly = false,
                cancelled = isCancelled,
            )
            return finalOutFile
        }

        // Single progressive file: move straight into `out/` (fast O(1) rename on same filesystem!)
        if (!videoRes.file.renameTo(finalOutFile)) {
            videoRes.file.copyTo(finalOutFile, overwrite = true)
            videoRes.file.delete()
        }
        return finalOutFile
    }

    private suspend fun resolveEffectiveSpec(
        context: Context,
        downloadItem: DownloadItem,
        tempDir: File,
    ): VortexJobSpec? {
        val ramSpec = VortexSecretStore.getVortexSpec(downloadItem.id)
        if (ramSpec != null) {
            return if (ramSpec.cookieSource == CbCookieSource.APP_COOKIES && !ramSpec.isDecoy) {
                val resolved = withContext(Dispatchers.IO) {
                    CbOutsideCookieResolver.resolveForUrl(context, ramSpec.url)
                }
                ramSpec.copy(netscapeCookies = resolved.netscapeCookies)
            } else {
                ramSpec
            }
        }
        // Fallback after process kill/restart: reconstruct non-secret spec from `.vortex.meta`
        val cp = VortexCheckpointStore.load(tempDir) ?: return null
        if (cp.streamUrl.isBlank()) return null
        val kind = runCatching { IdmMediaKind.valueOf(cp.kind) }.getOrDefault(IdmMediaKind.VIDEO)
        if (kind == IdmMediaKind.YOUTUBE_SABR) {
            // SABR requires live RAM poToken + ustreamerConfig; trigger LinkExpired so user refreshes
            return null
        }
        return VortexJobSpec(
            jobId = downloadItem.id.toString(),
            url = cp.streamUrl,
            pageUrl = cp.pageUrl.ifBlank { downloadItem.url },
            audioUrl = cp.audioUrl,
            kind = kind,
            title = cp.title.ifBlank { downloadItem.title },
            filename = cp.filename,
            cookieSource = CbCookieSource.NO_COOKIES,
            destinationVault = false,
            connections = cp.connections,
            container = cp.container,
            audioOnly = cp.audioOnly,
            videoCodecHint = cp.videoCodecHint,
            audioCodecHint = cp.audioCodecHint,
            totalBytes = cp.totalBytes,
            etag = cp.etag,
            lastModified = cp.lastModified,
            dashVideoRepId = cp.dashVideoRepId,
            dashAudioRepId = cp.dashAudioRepId,
        )
    }

    private fun formatProgressLine(context: Context, snap: VortexProgressSnapshot): String {
        if (snap.statusText.isNotBlank()) return snap.statusText
        val dl = Formatter.formatShortFileSize(context, snap.downloadedBytes.coerceAtLeast(0L))
        val speed = if (snap.speedBytesPerSec > 0L) {
            "${Formatter.formatShortFileSize(context, snap.speedBytesPerSec)}/s"
        } else ""
        val total = if (snap.totalBytes > 0L) Formatter.formatShortFileSize(context, snap.totalBytes) else ""
        val eta = if (snap.etaSeconds in 1L..86_400L) formatEta(snap.etaSeconds) else ""
        val conn = if (snap.activeWorkers > 1) "${snap.activeWorkers}×" else ""
        return buildList {
            if (total.isNotBlank()) add("$dl / $total") else add(dl)
            if (speed.isNotBlank()) add(speed)
            if (eta.isNotBlank()) add("ETA $eta")
            if (conn.isNotBlank()) add(conn)
        }.joinToString(" · ")
    }

    private fun formatEta(sec: Long): String {
        val m = sec / 60L
        val s = sec % 60L
        return if (m >= 60L) {
            String.format(Locale.US, "%dh%02dm", m / 60L, m % 60L)
        } else if (m > 0L) {
            String.format(Locale.US, "%dm%02ds", m, s)
        } else {
            "${s}s"
        }
    }
}
