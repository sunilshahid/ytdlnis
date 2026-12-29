package com.deniscerri.ytdl.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.preference.PreferenceManager
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.SessionOrchestrator
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.vault.download.VaultDownloadStatus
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
 * - Honors the queue concurrency limit. No native fragment staging.
 * - Never writes to `downloads`, `history`, `logs`, `WorkerEventBus`, or public notifications.
 * - Streams binary media into the encrypted writer without a download output directory.
 * - Seals encrypted `.fail.enc` notices via `ingestPublicKeyB64` on error so failures never vanish silently (V-10).
 */
class VaultDownloadWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    override fun shouldReleaseServerOnFinish(): Boolean = true

    override suspend fun shouldUseBgUtilsServer(): Boolean = false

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
        VaultStorage.awaitStartupRecovery(context)
        if (isStopped) return Result.success()
        setForegroundSafely()

        val parentContext = currentCoroutineContext()
        val workerScope = CoroutineScope(
            parentContext + Dispatchers.IO
        )
        val dbManager = DBManager.getInstance(context)
        val ytdlpUtil = YTDLPUtil(context, dbManager.commandTemplateDao)
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val activeCoroutines = mutableListOf<Job>()
        VaultDownloadQueue.onWorkerStarted()
        try {
            while (!isStopped) {
                activeCoroutines.removeAll { !it.isActive }

                if (VaultDownloadQueue.isPausedAll.value) {
                    VaultDownloadQueue.onWorkerStopped()
                    break
                }

                val tuning = VaultRepository.getVaultDownloadTuning(context)
                val claimed = VaultDownloadQueue.claimNextJobs(tuning.concurrentDownloads)
                for (job in claimed) {
                    val coroutine = workerScope.launch {
                        executeVaultJob(job, ytdlpUtil, sharedPreferences)
                    }
                    activeCoroutines.add(coroutine)
                }

                if (!VaultDownloadQueue.hasPendingOrActive() && activeCoroutines.none { it.isActive }) {
                    // Atomically check & transition worker state to idle under queue lock so
                    // newly arrived jobs never strand between loop check and Result.success().
                    if (VaultDownloadQueue.tryExitWorker()) {
                        break
                    }
                    continue
                }

                // Wake up immediately on queue signal (enqueue, completion, tuning change) or 600ms tick
                withTimeoutOrNull(600L) {
                    VaultDownloadQueue.signal.first()
                }
                delay(100L)
            }

            if (!isStopped) {
                activeCoroutines.forEach { runCatching { it.join() } }
                return Result.success()
            }
            return if (VaultDownloadQueue.hasPendingOrActive() && !VaultDownloadQueue.isPausedAll.value) {
                Result.retry()
            } else {
                Result.success()
            }
        } finally {
            VaultDownloadQueue.onWorkerStopped()
        }
    }

    private suspend fun executeVaultJob(
        job: VaultDownloadJob,
        ytdlpUtil: YTDLPUtil,
        sharedPreferences: android.content.SharedPreferences,
    ) {
        val vaultUuid = job.jobUuid
        val generation = job.admittedWipeGeneration
        if (VaultStorage.wipeGeneration.get() != generation || VaultStorage.hasPendingCleanup(context)) {
            VaultDownloadQueue.dropStaleJob(vaultUuid)
            return
        }
        val processId = VaultDownloadQueue.processIdFor(vaultUuid)
        val tempFileDir = VaultStorage.tempDirForJob(context, vaultUuid)
        // HIGH-04: Pre-create isolated `.deno_cache` inside tempFileDir BEFORE starting FileObserver
        // so Deno's JS runtime cache never triggers false-positive `"Unexpected temporary file"`
        // aborts while still being shredded by `releaseTempDirForJob` in `finally`.
        val denoCacheDir = java.io.File(tempFileDir, ".deno_cache").apply { mkdirs() }
        val item = job.item
        val workerJob = currentCoroutineContext()[Job]
        val unexpectedWrite = java.util.concurrent.atomic.AtomicBoolean(false)
        @Suppress("DEPRECATION")
        val observer = object : android.os.FileObserver(tempFileDir.absolutePath,
            android.os.FileObserver.CREATE or android.os.FileObserver.MOVED_TO or android.os.FileObserver.MODIFY) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && path != ".nomedia" && path != ".deno_cache") unexpectedWrite.set(true)
            }
        }
        val cancelled = {
            unexpectedWrite.get() || isStopped || workerJob?.isActive == false || generation != VaultStorage.wipeGeneration.get() ||
                VaultDownloadQueue.jobs.value.none {
                    it.jobUuid == vaultUuid && it.status in setOf(VaultDownloadStatus.ACTIVE, VaultDownloadStatus.SEALING)
                }
        }
        try {
            observer.startWatching()
            val prefs = item.videoPreferences
            require(item.downloadSections.isBlank() && prefs.cropValues.isBlank() &&
                !prefs.recodeVideo && !prefs.burnSubs && !prefs.splitByChapters &&
                prefs.sponsorBlockFilters.isEmpty() && !prefs.liveFromStart) {
                "Vault streaming does not support edits, chapters, or subtitle burning"
            }
            // VA-M02 / CRIT-07: Enforce Observe source's Home/Unmetered Wi-Fi policy and park
            // job in WAITING_FOR_WIFI (excluded from claiming) so worker exits instead of spinning.
            val observeSrcId = job.observeSourceId
            if (observeSrcId != null) {
                val gate = com.deniscerri.ytdl.util.ObserveNetworkGuard.evaluateNetworkForRun(context, observeSrcId)
                if (!gate.allowed) {
                    com.deniscerri.ytdl.util.ObserveNetworkGuard.markPendingWifiCheck(context, observeSrcId, gate.reason)
                    VaultDownloadQueue.markWaitingForWifi(vaultUuid, gate.reason ?: "Waiting for Wi-Fi…")
                    return
                }
            }
            // CRIT-05: Enforce Confidential Browser VPN Kill-Switch on CB-originated Vault jobs.
            if (job.isolateFromMainAppSession) {
                val cbMeta = com.deniscerri.ytdl.cb.CbStorage.loadPublicMeta(context)
                if (cbMeta.vpnKillSwitchEnabled && !com.deniscerri.ytdl.cb.CbVpnGuard.isVpnCurrentlyActive(context)) {
                    throw IOException("VPN Kill-Switch active — connect VPN before downloading")
                }
            }
            val rawUrl = item.url.trim()
            val url = com.deniscerri.ytdl.cb.CbUrlNormalizer.normalizeForExtraction(rawUrl)
            require(url.startsWith("https://") || url.startsWith("http://")) { "Unsupported media URL" }
            val host = android.net.Uri.parse(url).host.orEmpty().lowercase()
            val youtube = host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
            val hasSignedInCbYtCookies = youtube && !job.useOutsideAppCookies &&
                com.deniscerri.ytdl.cb.CbUrlNormalizer.hasSignedInYoutubeCookies(job.ephemeralNetscapeCookies)
            val useCookies = !job.isolateFromMainAppSession &&
                (job.forceUseCookies || sharedPreferences.getBoolean("use_cookies", false))
            var usingOutsideYtSessionEngine = false
            val cookies = when {
                job.useOutsideAppCookies -> {
                    val resolved = com.deniscerri.ytdl.cb.CbOutsideCookieResolver.resolveForUrl(context, url)
                    if (resolved.netscapeCookies.isBlank()) {
                        throw IOException(
                            "No enabled outside cookies found for ${host.ifBlank { "this website" }} — add or enable them in Cookie Center"
                        )
                    }
                    usingOutsideYtSessionEngine = youtube && resolved.fromYoutubeSessionEngine
                    resolved.netscapeCookies
                }
                job.isolateFromMainAppSession -> {
                    if (youtube) {
                        if (hasSignedInCbYtCookies) job.ephemeralNetscapeCookies.orEmpty() else ""
                    } else {
                        job.ephemeralNetscapeCookies.orEmpty()
                    }
                }
                !job.ephemeralNetscapeCookies.isNullOrBlank() -> job.ephemeralNetscapeCookies
                else -> {
                    if (youtube && useCookies) SessionOrchestrator.checkAndHealYoutubeSessionIfNeeded(context)
                    if (useCookies) vaultCookies(url, youtube) else ""
                }
            }
            val videoId = item.format.format_id
            val limit = videoId.substringBefore("_").removeSuffix("p").toIntOrNull()
            val video = when {
                videoId.isBlank() || videoId == "best" || videoId == context.getString(com.deniscerri.ytdl.R.string.best_quality) -> "bv"
                videoId == "worst" || videoId == context.getString(com.deniscerri.ytdl.R.string.worst_quality) -> "wv"
                limit != null && videoId.contains("p_") -> "bv[height<=$limit]"
                videoId.matches(Regex("[0-9]{2,5}p")) -> "bv[height<=${videoId.dropLast(1)}]"
                else -> videoId.also {
                    require(!it.startsWith("-") && it.matches(Regex("[a-zA-Z0-9._:@-]+"))) {
                        "Unsupported vault video selection"
                    }
                }
            }
            val rawAudioId = prefs.audioFormatIDs.singleOrNull()
                ?.takeUnless { it.contains("kbps_ytdlnisgeneric") || it.isBlank() }
            val audio = rawAudioId ?: if (video == "wv") "wa" else "ba"
            require(
                prefs.audioFormatIDs.size <= 1 &&
                    !audio.startsWith("-") &&
                    audio.matches(Regex("[a-zA-Z0-9._:@-]+"))
            ) {
                "Select one audio stream for Vault"
            }
            val audioLangSelector = rawAudioId?.takeIf { it.matches(Regex(".*-[0-9]+")) }?.let { id ->
                val lang = item.allFormats.find { it.format_id == id }?.lang?.trim()
                    ?.takeIf {
                        it.isNotBlank() && !it.equals("none", ignoreCase = true) &&
                            it.matches(Regex("[a-zA-Z0-9_-]+"))
                    }
                val baseId = id.substringBefore("-")
                if (lang != null && baseId.matches(Regex("[a-zA-Z0-9._:@]+"))) {
                    "ba[format_id~='^($baseId)'][language^=$lang]"
                } else {
                    null
                }
            }
            val fallback = when {
                video == "bv" -> "b"
                video == "wv" -> "w"
                video.startsWith("bv[") -> video.removePrefix("bv").let { "b$it" }
                else -> video
            }
            // Extracting again can change format IDs. Keep the selected resolution
            // as a ceiling, and never silently drop audio when an audio ID expires.
            val height = item.format.height?.takeIf { it > 0 }
                ?: Regex("""(\d{2,5})p""").find(item.format.format_note)?.groupValues?.get(1)?.toIntOrNull()
            val alternate = if (video.startsWith("bv[") || video == "wv" || video == "bv") video
                else height?.let { "bv[height<=$it]" } ?: "bv"
            val combined = alternate.replaceFirst("bv", "b").replaceFirst("wv", "w")
            val isExplicitFormatId = video != "bv" && video != "wv" && !video.startsWith("bv[")
            val selector = if (prefs.removeAudio) {
                listOf(video, alternate, combined).distinct().joinToString("/")
            } else {
                buildList {
                    if (audioLangSelector != null) add("$video+$audioLangSelector")
                    add("$video+$audio")
                    add("$video+ba")
                    if (isExplicitFormatId) {
                        // Preserve exact muxed / unknown-codec non-YouTube selection before falling back.
                        add("$video[acodec!=none]")
                        add(video)
                    }
                    if (audioLangSelector != null) add("$alternate+$audioLangSelector")
                    add("$alternate+$audio")
                    add("$alternate+ba")
                    add("$fallback[acodec!=none]")
                    add(combined)
                }.distinct().joinToString("/")
            }
            val wantMp4 = item.container.equals("mp4", ignoreCase = true)
            var actualMp4 = wantMp4
            var duration = 0L
            val noCheckCertificates = sharedPreferences.getBoolean("no_check_certificates", false)
            val request = YTDLRequest(emptyList())
                .addOption("--ignore-config").addOption("--no-playlist")
                .addOption("--no-part").addOption("--no-continue").addOption("--no-progress")
                .addOption("--abort-on-unavailable-fragments").addOption("--fixup", "never")
                .addOption("--quiet").addOption("--no-warnings")
                .addOption("-f", selector)
                .addOption("--downloader", "ffmpeg")
                .addOption("-o", "-")
            if (noCheckCertificates) {
                request.addOption("--no-check-certificates")
            }
            if (sharedPreferences.getBoolean("force_ipv4", false)) {
                request.addOption("-4")
            }
            if (sharedPreferences.getBoolean("use_header", false)) {
                val customUa = sharedPreferences.getString("useragent_header", "").orEmpty().trim()
                if (customUa.isNotBlank()) {
                    request.addOption("--add-header", "User-Agent:$customUa")
                }
            }
            val proxy = sharedPreferences.getString("proxy", "").orEmpty().trim()
            if (proxy.isNotBlank()) {
                request.addOption("--proxy", proxy)
            }
            val socketTimeout = sharedPreferences.getString("socket_timeout", "").orEmpty().trim()
            if (socketTimeout.isNotBlank() && socketTimeout.toDoubleOrNull()?.let { it > 0.0 } == true) {
                request.addOption("--socket-timeout", socketTimeout)
            }
            val retries = sharedPreferences.getString("retries", "").orEmpty().trim()
            if (retries.isNotBlank() && (retries.equals("infinite", ignoreCase = true) || retries.toIntOrNull()?.let { it >= 0 } == true)) {
                request.addOption("--retries", retries)
            }
            // HIGH-08: Never mix an anonymous guest PoToken with signed-in cookies from either
            // Confidential Browser OR imported `cookieDao` rows (only mint session PoToken when
            // backed by YouTubeSessionEngine or when running anonymously without signed-in cookies).
            val hasAnySignedInYtCookies = youtube &&
                com.deniscerri.ytdl.cb.CbUrlNormalizer.hasSignedInYoutubeCookies(cookies)
            val usingSessionEngineCookies = usingOutsideYtSessionEngine || (
                !job.isolateFromMainAppSession &&
                    youtube &&
                    sharedPreferences.getBoolean(com.deniscerri.ytdl.auth.YouTubeSessionEngine.PREF_YOUTUBE_ACCOUNT_COOKIES, false) &&
                    com.deniscerri.ytdl.auth.YouTubeSessionEngine.hasValidSession()
                )
            if (youtube && !hasSignedInCbYtCookies && (!hasAnySignedInYtCookies || usingSessionEngineCookies)) {
                ytdlpUtil.prepareVaultExtractor(
                    request = request,
                    url = url,
                    allowSessionCookies = usingSessionEngineCookies && cookies.isNotBlank(),
                    skipCache = true,
                    isolateFromMainAppSession = job.isolateFromMainAppSession,
                    forceSessionCookies = usingOutsideYtSessionEngine,
                )
            }
            request.addCommands(listOf("--", url))
            if (cancelled()) throw IOException("Cancelled download")
            val cleanTitle = item.title.ifEmpty { item.playlistTitle }.ifBlank { "Private video" }
            val safeName = cleanTitle.replace(Regex("""[\\/:*?"<>|]"""), "_")
            // Only forward browser User-Agent/Referer for non-YouTube sites; YouTube extractor sets
            // client-specific headers (Android/Web/PoToken) that must not be overwritten.
            val cbHttpHeaders = if (!youtube) {
                buildMap<String, String> {
                    job.ephemeralUserAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                    job.ephemeralReferer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                }
            } else {
                emptyMap()
            }
            val extraPayload = mapOf<String, Any?>(
                "want_mp4" to wantMp4,
                "remove_audio" to prefs.removeAudio,
                "no_check_certs" to noCheckCertificates,
                "ca_file" to RuntimeManager.sslCertFilePath().orEmpty(),
                "ffmpeg_threads" to recommendedFfmpegThreads(),
                "cb_http_headers" to cbHttpHeaders.takeIf { it.isNotEmpty() },
            )
            var lastUpdate = 0L
            VaultImporter.ingestStream(
                progress = { bytes ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastUpdate >= 500) {
                        lastUpdate = now
                        VaultDownloadQueue.updateProgress(vaultUuid, 0, android.text.format.Formatter.formatFileSize(context, bytes))
                    }
                },
                context = context,
                produce = { consume ->
                    RuntimeManager.streamVault(
                        request = request,
                        processId = processId,
                        directory = tempFileDir,
                        script = VAULT_PIPE,
                        cookies = cookies,
                        cancelled = cancelled,
                        extraPayload = extraPayload,
                        extraEnv = mapOf("DENO_DIR" to denoCacheDir.absolutePath),
                    ) { input ->
                        val stream = java.io.BufferedInputStream(input, 8192)
                        val framed = java.io.DataInputStream(stream)
                        val headerMagic = try {
                            framed.readInt()
                        } catch (_: java.io.EOFException) {
                            throw RuntimeManager.VaultStreamStartException(
                                "Vault extractor closed before sending media header"
                            )
                        }
                        when (headerMagic) {
                            0x56535432 -> { // VST2: durationMs (8B) + containerFlag (1B: 1=mp4, 0=mkv)
                                duration = framed.readLong().coerceAtLeast(0L)
                                actualMp4 = framed.readUnsignedByte() == 1
                            }
                            0x56535431 -> { // VST1 legacy framing
                                duration = framed.readLong().coerceAtLeast(0L)
                            }
                            0x56455232 -> { // VER2: code (1B) + msgLen (2B) + sanitized UTF-8 detail
                                val errCode = framed.readUnsignedByte()
                                val msgLen = framed.readUnsignedShort()
                                val detail = if (msgLen in 1..256) {
                                    val errBuf = ByteArray(msgLen)
                                    runCatching {
                                        framed.readFully(errBuf)
                                        String(errBuf, java.nio.charset.StandardCharsets.UTF_8).trim()
                                    }.getOrDefault("")
                                } else ""
                                val classifiedDetail = if (detail.isNotBlank()) {
                                    val c = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(detail)
                                    when (c.category) {
                                        com.deniscerri.ytdl.util.YtDlpErrorCategory.BOT_CHECK_COOKIES ->
                                            "Bot detection — cookies required"
                                        com.deniscerri.ytdl.util.YtDlpErrorCategory.LOGIN_REQUIRED ->
                                            "Sign-in / cookies required"
                                        else -> c.cleanErrorLine.ifBlank { detail }
                                    }
                                } else ""
                                val baseMsg = when (errCode) {
                                    1 -> classifiedDetail.ifBlank { "Vault could not resolve video formats" }
                                    2 -> "Vault does not support live streams"
                                    3 -> "No compatible unprotected video stream"
                                    4 -> "Vault streaming supports one video at a time (playlist detected)"
                                    5 -> "Could not extract a playable video from this page"
                                    else -> classifiedDetail.ifBlank { "Vault extraction failed" }
                                }
                                throw IOException(baseMsg)
                            }
                            0x56455252 -> throw IOException(when (framed.readUnsignedByte()) {
                                1 -> "Vault could not resolve the video formats"
                                2 -> "Vault does not support live streams"
                                3 -> "No compatible unprotected video stream"
                                4 -> "Vault streaming supports one video at a time (playlist detected)"
                                5 -> "Could not extract a playable video from this page"
                                else -> "Vault extraction failed"
                            })
                            else -> throw IOException("Invalid vault stream header")
                        }
                        stream.mark(8)
                        val first = try { framed.readInt() } catch (_: java.io.EOFException) {
                            throw RuntimeManager.VaultStreamStartException(
                                "FFmpeg could not start the selected video and audio streams"
                            )
                        }
                        val second = try { framed.readInt() } catch (_: java.io.EOFException) {
                            throw RuntimeManager.VaultStreamStartException(
                                "FFmpeg could not start the selected video and audio streams"
                            )
                        }
                        val valid = if (actualMp4) second == 0x66747970 else first == 0x1a45dfa3
                        stream.reset()
                        if (!valid) throw IOException("Unexpected video container")
                        consume(stream)
                    }.also { VaultDownloadQueue.markSealing(vaultUuid) }
                },
                cancelled = cancelled,
                preferredTitle = cleanTitle,
                sourceUrl = url,
                originalFileName = "$safeName.${if (wantMp4) "mp4" else "mkv"}",
                originalFileNameFallback = { "$safeName.${if (actualMp4) "mp4" else "mkv"}" },
                durationFallbackMs = { duration },
                originalDir = job.originalDownloadPath.ifBlank { FileUtil.getDefaultVideoPath() },
                // HIGH-10: Direct-to-Vault / CB / Observe downloads never originated from public
                // Downloads History; keeping this false prevents export from leaking private URLs
                // or thumbnails into Room `history`.
                fromDownloadHistory = false,
                author = item.author, website = item.website, thumbUrl = item.thumb,
                durationText = item.duration, formatJson = Gson().toJson(item.format),
                expectedWipeGen = generation,
            )
            VaultDownloadQueue.completeJob(context, vaultUuid)
        } catch (t: Throwable) {
            if (VaultStorage.wipeGeneration.get() != generation || VaultStorage.hasPendingCleanup(context)) {
                VaultDownloadQueue.dropStaleJob(vaultUuid)
            } else if (isStopped && !unexpectedWrite.get() && !VaultDownloadQueue.isPausedAll.value) {
                VaultDownloadQueue.requeueOnWorkerStop(vaultUuid)
            } else {
                VaultDownloadQueue.failJob(
                    context = context,
                    job = job,
                    errorReason = if (unexpectedWrite.get()) "Unexpected temporary file" else t.message ?: t.javaClass.simpleName,
                )
            }
        } finally {
            observer.stopWatching()
            runCatching { com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenCoordinator.clearPlayerTokenCache() }
            VaultDownloadQueue.scrubJobCookieFiles(context, vaultUuid)
            VaultStorage.releaseTempDirForJob(context, vaultUuid)
        }
    }

    private fun vaultCookies(targetUrl: String, youtube: Boolean): String {
        val session = com.deniscerri.ytdl.auth.YouTubeSessionEngine
        if (youtube && PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(session.PREF_YOUTUBE_ACCOUNT_COOKIES, false) && session.hasValidSession()) {
            return com.deniscerri.ytdl.cb.CbOutsideCookieFilter.filterForUrl(
                session.buildNetscapeCookies(),
                targetUrl,
            )
        }
        val rows = DBManager.getInstance(context).cookieDao.getAllEnabledCookies()
        if (rows.isEmpty()) return ""
        val combined = rows.joinToString("\n") { it.content.trim() }
        return com.deniscerri.ytdl.cb.CbOutsideCookieFilter.filterForUrl(combined, targetUrl)
    }

    private fun recommendedFfmpegThreads(): Int {
        val halfCores = (Runtime.getRuntime().availableProcessors().coerceAtLeast(2) / 2).coerceAtLeast(1)
        val totalMemGb = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val info = android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        }.getOrDefault(4.0)
        val ramCap = when {
            totalMemGb <= 4.5 -> 2
            totalMemGb <= 8.5 -> 3
            else -> 4
        }
        return minOf(halfCores, ramCap).coerceAtLeast(1)
    }

    companion object {
        // Resolve only. Calling FFmpegFD directly excludes native fragment downloaders,
        // the normal merger and all file-based post-processors.
        private val VAULT_PIPE = """
            import io, json, re, struct, sys, urllib.parse
            sys.path.insert(0, sys.argv[1])
            import yt_dlp
            from yt_dlp.downloader.external import FFmpegFD

            def sanitize_err(msg):
                clean = re.sub(r'\x1b\[[0-9;]*m', '', str(msg or ''))
                clean = re.sub(r'https?://\S+', '[url]', clean)
                clean = ' '.join(clean.split()).replace('ERROR:', '').strip()
                return clean[:160]

            def fail(code, detail=''):
                msg_bytes = sanitize_err(detail).encode('utf-8', errors='replace')[:180] if detail else b''
                sys.stdout.buffer.write(struct.pack('>4sBH', b'VER2', code, len(msg_bytes)))
                if msg_bytes:
                    sys.stdout.buffer.write(msg_bytes)
                sys.stdout.buffer.flush()
                raise SystemExit(code)

            def compatible(f):
                proto = f.get('protocol')
                url = f.get('url') or ''
                if f.get('has_drm') or not url.startswith(('http://', 'https://')):
                    return False
                if proto in ('http', 'https', 'm3u8', 'm3u8_native'):
                    if (f.get('hls_aes') or f.get('extra_param_to_segment_url')
                            or f.get('extra_param_to_key_url')):
                        return False
                    return True
                if proto == 'http_dash_segments':
                    manifest = f.get('manifest_url') or ''
                    return manifest.startswith(('http://', 'https://')) and url == manifest
                return False

            def codec_prefix(val):
                return (val or '').strip().lower().split('.')[0]

            class VaultResolver(yt_dlp.YoutubeDL):
                def _select_formats(self, formats, selector):
                    # Filter before selection so a rejected candidate can fall back
                    # without making a second network request or testing on disk.
                    eligible = [f for f in formats if compatible(f)]
                    if not eligible:
                        fail(3)
                    return super()._select_formats(eligible, selector)

                def _probe_http(self, url, headers, read_bytes=64):
                    req_cls = getattr(getattr(yt_dlp, 'networking', None), 'Request', None)
                    req = req_cls(url, headers=headers) if req_cls is not None else url
                    with self.urlopen(req) as resp:
                        status = getattr(resp, 'status', 200)
                        if status is not None and not (200 <= status < 300):
                            return None
                        return resp.read(read_bytes)

                def _check_formats(self, formats, warning=True):
                    # Zero-disk in-RAM probe for __needs_testing formats (e.g. YouTube 616
                    # Premium or newly-uploaded HLS) so 403/broken streams fall back cleanly
                    # without ever creating a temporary file.
                    for f in formats:
                        working = f.get('__working')
                        if working is not None:
                            if working:
                                yield f
                            continue
                        ok = False
                        try:
                            url = f.get('url') or ''
                            proto = f.get('protocol') or ''
                            hdrs = dict(f.get('http_headers') or {})
                            if proto in ('m3u8', 'm3u8_native'):
                                data = self._probe_http(url, hdrs, read_bytes=65536)
                                if data and b'#EXTM3U' in data:
                                    text = data.decode('utf-8', 'ignore')
                                    seg = next(
                                        (ln.strip() for ln in text.splitlines()
                                         if ln.strip() and not ln.strip().startswith('#')),
                                        None,
                                    )
                                    if seg:
                                        seg_url = urllib.parse.urljoin(url, seg)
                                        if seg_url.startswith(('http://', 'https://')):
                                            ok = bool(self._probe_http(seg_url, hdrs, read_bytes=64))
                            else:
                                probe_hdrs = dict(hdrs)
                                probe_hdrs['Range'] = 'bytes=0-63'
                                ok = bool(self._probe_http(url, probe_hdrs, read_bytes=64))
                        except Exception:
                            ok = False
                        f['__working'] = ok
                        if ok:
                            f.pop('__needs_testing', None)
                            yield f

            payload = json.load(sys.stdin)
            _, _, urls, opts = yt_dlp.parse_options(payload['args'])
            if len(urls) != 1:
                raise SystemExit(2)
            if payload.get('cookies'):
                opts['cookiefile'] = io.StringIO(payload['cookies'])
            cb_hdrs = payload.get('cb_http_headers')
            if isinstance(cb_hdrs, dict) and cb_hdrs:
                hdrs = dict(opts.get('http_headers') or {})
                hdrs.update(cb_hdrs)
                opts['http_headers'] = hdrs
            # check_formats=None delegates __needs_testing formats to VaultResolver._check_formats
            # (purely in RAM, zero .tmp files on disk).
            # BUG-02: ignoreerrors=False prevents yt_dlp.parse_options's 'only_download' default
            # from swallowing DownloadError into info=None (which previously misreported as live!).
            opts.update(
                ignoreerrors=False,
                logtostderr=True, cachedir=False, allow_playlist_files=False,
                check_formats=None, writesubtitles=False, writeautomaticsub=False,
                writethumbnail=False, write_all_thumbnails=False, writeinfojson=False,
                writedescription=False, writeannotations=False, writelink=False,
            )
            with VaultResolver(opts) as ydl:
                try:
                    info = ydl.extract_info(urls[0], download=False)
                except Exception as exc:
                    fail(1, str(exc))
                if not info:
                    fail(5)
                if info.get('_type') == 'playlist':
                    entries = [e for e in (info.get('entries') or []) if e]
                    if len(entries) == 1:
                        info = entries[0]
                    else:
                        fail(4)
                if info.get('is_live'):
                    fail(2)
                if info.get('_type', 'video') != 'video':
                    fail(5)
                formats = info.get('requested_formats') or [info]
                video_exts = ('mp4', 'mkv', 'webm', 'mov', 'm4v', 'flv', 'ts', 'm3u8', '3gp')
                has_video_stream = any(
                    (f.get('vcodec') not in ('none', ''))
                    or (
                        f.get('vcodec') == 'none'
                        and f.get('acodec') in ('none', '', None)
                        and (int(f.get('height') or 0) > 0 or (f.get('ext') or '').lower() in video_exts)
                    )
                    for f in formats
                )
                if not all(map(compatible, formats)) or not has_video_stream:
                    fail(3)

                want_mp4 = bool(payload.get('want_mp4'))
                remove_audio = bool(payload.get('remove_audio'))
                no_check_certs = bool(payload.get('no_check_certs'))
                ca_file = payload.get('ca_file') or ''
                ff_threads = int(payload.get('ffmpeg_threads') or 0)

                # YouTube HLS audio (e.g. 233/234) and third-party single-stream HLS (.m3u8)
                # deliver MPEG-TS segments carrying raw ADTS AAC without extradata:
                # Matroska rejects or produces decoder-incompatible tracks without CodecPrivate,
                # whereas fMP4 lets FFmpeg's movenc auto-apply aac_adtstoasc safely only when
                # ADTS AAC is present (and we pass explicit -bsf:a aac_adtstoasc when known AAC).
                is_hls = any(f.get('protocol') in ('m3u8', 'm3u8_native') for f in formats)
                audio_formats = [
                    f for f in formats
                    if f.get('acodec') not in ('none', '') and (len(formats) == 1 or f.get('vcodec') in ('none', '', None))
                ]
                has_hls_aac_audio = (not remove_audio) and bool(audio_formats) and all(
                    f.get('protocol') in ('m3u8', 'm3u8_native')
                    and (
                        codec_prefix(f.get('acodec')) in ('aac', 'mp4a')
                        or (
                            len(formats) > 1
                            and f.get('vcodec') in ('none', '', None)
                            and codec_prefix(f.get('acodec')) in ('', 'unknown')
                        )
                    )
                    for f in audio_formats
                )
                mp4_incompatible = any(
                    codec_prefix(f.get('vcodec')) in ('vp8', 'theora', 'wmv1', 'wmv2', 'wmv3', 'rv10', 'rv20', 'rv30', 'rv40', 'flv1')
                    or ((not remove_audio) and codec_prefix(f.get('acodec')) in ('vorbis', 'opus', 'flac', 'pcm_s16le', 'pcm_s24le', 'wmav1', 'wmav2'))
                    for f in formats
                )
                use_mp4 = (has_hls_aac_audio or (is_hls and not remove_audio) or want_mp4) and not mp4_incompatible

                ext_args = dict(opts.get('external_downloader_args') or {})
                for idx, fmt in enumerate(formats, 1):
                    in_args = list(ext_args.get(f'ffmpeg_i{idx}', []))
                    f_url = fmt.get('url') or ''
                    f_proto = fmt.get('protocol') or ''
                    if f_url.startswith('https://'):
                        if no_check_certs:
                            in_args.extend(['-tls_verify', '0'])
                        elif ca_file:
                            in_args.extend(['-tls_verify', '1', '-ca_file', ca_file])
                    if f_proto in ('http', 'https'):
                        in_args.extend(['-reconnect', '1', '-reconnect_streamed', '1', '-reconnect_delay_max', '5'])
                    if in_args:
                        ext_args[f'ffmpeg_i{idx}'] = in_args

                out_args = ['-loglevel', 'error', '-xerror', '-avoid_negative_ts', 'make_zero']
                if ff_threads > 0:
                    out_args.extend(['-threads', str(ff_threads)])
                if remove_audio:
                    out_args.append('-an')
                elif has_hls_aac_audio and use_mp4:
                    out_args.extend(['-bsf:a', 'aac_adtstoasc'])
                if use_mp4:
                    out_args.extend(['-f', 'mp4', '-movflags', '+empty_moov+frag_keyframe+default_base_moof'])
                else:
                    out_args.extend(['-f', 'matroska'])
                ext_args['ffmpeg_o'] = out_args
                opts['external_downloader_args'] = ext_args

                sys.stdout.buffer.write(struct.pack('>4sqB', b'VST2', int((info.get('duration') or 0) * 1000), 1 if use_mp4 else 0))
                sys.stdout.buffer.flush()
                info['ext'] = 'mkv'
                ok, _ = FFmpegFD(ydl, opts).download('-', info)
                if not ok:
                    raise SystemExit(5)
        """.trimIndent()

        const val VAULT_FOREGROUND_NOTIFICATION_ID = 1000000001
    }
}
