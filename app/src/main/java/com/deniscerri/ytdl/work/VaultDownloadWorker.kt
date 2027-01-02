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

            // Vortex Engine zero-disk Vault execution path (falls back in-place to yt-dlp on SabrFallbackToYtDlp)
            val vortexSpec = job.vortexJobSpec
            if (vortexSpec != null) {
                val fellBackToYtDlp = executeVaultVortexJob(
                    job = job,
                    rawSpec = vortexSpec,
                    processId = processId,
                    tempFileDir = tempFileDir,
                    generation = generation,
                    cancelled = cancelled,
                )
                if (!fellBackToYtDlp) {
                    return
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
            val forceIpv4 = sharedPreferences.getBoolean("force_ipv4", false)
            if (forceIpv4) {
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
            val tuning = VaultRepository.getVaultDownloadTuning(context)
            val totalMemGb = deviceTotalMemGb()
            val fragmentBudget = computeVaultFragmentBudget(
                requestedFragments = tuning.concurrentFragments,
                concurrentDownloads = tuning.concurrentDownloads,
                totalMemGb = totalMemGb,
            )
            val fragmentRetriesRaw = sharedPreferences.getString("fragment_retries", "").orEmpty().trim()
            val fragmentRetries = when {
                fragmentRetriesRaw.equals("infinite", ignoreCase = true) -> 6
                else -> (fragmentRetriesRaw.toIntOrNull() ?: 3).coerceIn(1, 6)
            }
            val socketTimeoutSec = socketTimeout.toDoubleOrNull()?.takeIf { it > 0.0 }?.coerceIn(5.0, 120.0) ?: 20.0
            val ffmpegExe = runCatching {
                if (RuntimeManager.ffmpegLocation.isAvailable) {
                    RuntimeManager.ffmpegLocation.executable.absolutePath
                } else ""
            }.getOrDefault("")
            val extraPayload = mapOf<String, Any?>(
                "want_mp4" to wantMp4,
                "remove_audio" to prefs.removeAudio,
                "no_check_certs" to noCheckCertificates,
                "ca_file" to RuntimeManager.sslCertFilePath().orEmpty(),
                "ffmpeg_threads" to recommendedFfmpegThreads(totalMemGb),
                "ffmpeg_exe" to ffmpegExe,
                "concurrent_fragments" to fragmentBudget.workers,
                "max_fragment_ram_bytes" to fragmentBudget.maxRamBytes,
                "fragment_retries" to fragmentRetries,
                "socket_timeout" to socketTimeoutSec,
                "proxy" to proxy,
                "force_ipv4" to forceIpv4,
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

    private suspend fun executeVaultVortexJob(
        job: VaultDownloadJob,
        rawSpec: com.deniscerri.ytdl.idm.VortexJobSpec,
        processId: String,
        tempFileDir: java.io.File,
        generation: Long,
        cancelled: () -> Boolean,
    ): Boolean {
        val vaultUuid = job.jobUuid
        val item = job.item
        val isVpnBlocked = {
            val cbMeta = com.deniscerri.ytdl.cb.CbStorage.loadPublicMeta(context)
            cbMeta.vpnKillSwitchEnabled && !com.deniscerri.ytdl.cb.CbVpnGuard.isVpnCurrentlyActive(context)
        }
        val effectiveSpec = if (rawSpec.cookieSource == com.deniscerri.ytdl.cb.CbCookieSource.APP_COOKIES && !rawSpec.isDecoy) {
            val resolved = com.deniscerri.ytdl.cb.CbOutsideCookieResolver.resolveForUrl(context, rawSpec.url)
            if (resolved.netscapeCookies.isBlank()) {
                throw IOException("No enabled outside cookies found for this site in Cookie Center")
            }
            rawSpec.copy(netscapeCookies = resolved.netscapeCookies, cookieHeader = "")
        } else {
            rawSpec
        }

        val tuning = VaultRepository.getVaultDownloadTuning(context)
        val totalMemGb = deviceTotalMemGb()
        val budget = computeVaultFragmentBudget(
            requestedFragments = effectiveSpec.connections.coerceAtLeast(2),
            concurrentDownloads = tuning.concurrentDownloads,
            totalMemGb = totalMemGb,
        )
        val maxRamBytes = budget.maxRamBytes.coerceAtLeast(12 * 1024 * 1024)
        val maxWorkers = budget.workers.coerceIn(1, 8)
        val baseClient = com.deniscerri.ytdl.idm.network.VortexHttpClientFactory.createBaseClient(context)
        val adaptiveClient = com.deniscerri.ytdl.idm.network.VortexHttpClientFactory.createAdaptiveClient(context)

        val cleanTitle = effectiveSpec.title.ifBlank { item.title }.ifBlank { "Private video" }
        val safeName = cleanTitle.replace(Regex("""[\\/:*?"<>|]"""), "_")
        var resolvedExt = com.deniscerri.ytdl.idm.engine.VortexRemuxer.resolveOutputContainer(
            requestedContainer = effectiveSpec.container,
            videoCodecHint = effectiveSpec.videoCodecHint,
            audioCodecHint = effectiveSpec.audioCodecHint,
            audioOnly = effectiveSpec.audioOnly,
        )
        var resolvedDurationMs = effectiveSpec.durationMs
        var lastUiUpdate = 0L

        fun onVortexProgress(snap: com.deniscerri.ytdl.idm.engine.VortexProgressSnapshot) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (snap.statusText.isBlank() && now - lastUiUpdate < 350L) return
            lastUiUpdate = now
            val text = if (snap.statusText.isNotBlank()) {
                snap.statusText
            } else {
                val pct = snap.progressPercent
                val dl = android.text.format.Formatter.formatShortFileSize(context, snap.downloadedBytes)
                val total = if (snap.totalBytes > 0L) {
                    " / ${android.text.format.Formatter.formatShortFileSize(context, snap.totalBytes)}"
                } else ""
                val spd = if (snap.speedBytesPerSec > 0L) {
                    " · ${android.text.format.Formatter.formatShortFileSize(context, snap.speedBytesPerSec)}/s"
                } else ""
                val phasePrefix = snap.phase.trim().takeIf { it.isNotEmpty() }?.let { "[$it] " } ?: ""
                val pctPrefix = if (pct > 0) "$pct% · " else ""
                "$phasePrefix$pctPrefix$dl$total$spd"
            }
            VaultDownloadQueue.updateProgress(vaultUuid, snap.progressPercent, text)
        }

        val transferLock = com.deniscerri.ytdl.idm.engine.VortexTransferLock.acquire(context, "vortex_vault")
        try {
            VaultImporter.ingestStream(
                progress = { bytes ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastUiUpdate >= 500L) {
                        lastUiUpdate = now
                        VaultDownloadQueue.updateProgress(vaultUuid, 0, android.text.format.Formatter.formatFileSize(context, bytes))
                    }
                },
                context = context,
                produce = { consume ->
                    var consumedBytes = 0L
                    val consumeUnit: (java.io.InputStream) -> Unit = { inp ->
                        consumedBytes = consume(inp)
                    }
                    when (effectiveSpec.kind) {
                        com.deniscerri.ytdl.idm.IdmMediaKind.YOUTUBE_SABR -> {
                            val exec = sabrVaultExecutor
                                ?: throw com.deniscerri.ytdl.idm.engine.SabrFallbackToYtDlp("Native SABR Vault executor unavailable")
                            val (ext, durMs) = exec(
                                context,
                                effectiveSpec,
                                tempFileDir,
                                processId,
                                maxRamBytes,
                                cancelled,
                                isVpnBlocked,
                                ::onVortexProgress,
                                consumeUnit,
                            )
                            resolvedExt = ext
                            if (durMs > 0L) resolvedDurationMs = durMs
                        }

                        com.deniscerri.ytdl.idm.IdmMediaKind.HLS,
                        com.deniscerri.ytdl.idm.IdmMediaKind.DASH -> {
                            val (ext, durSec) = com.deniscerri.ytdl.idm.engine.VortexAdaptiveDownloader.streamToVault(
                                client = adaptiveClient,
                                processId = processId,
                                workDir = tempFileDir,
                                spec = effectiveSpec,
                                maxRamBytes = maxRamBytes,
                                maxWorkers = maxWorkers,
                                isCancelled = cancelled,
                                isVpnBlocked = isVpnBlocked,
                                onProgress = ::onVortexProgress,
                                consumeOutput = consumeUnit,
                            )
                            resolvedExt = ext
                            if (durSec > 0.0) resolvedDurationMs = (durSec * 1000.0).toLong()
                        }

                        com.deniscerri.ytdl.idm.IdmMediaKind.VIDEO,
                        com.deniscerri.ytdl.idm.IdmMediaKind.AUDIO -> {
                            val separateAudio = effectiveSpec.audioUrl?.takeIf { it.isNotBlank() }
                            if (separateAudio != null) {
                                val videoCap = ((maxRamBytes.toDouble() * 0.80).toInt()).coerceAtLeast(4 * 1024 * 1024)
                                val audioCap = (maxRamBytes - videoCap).coerceAtLeast(2 * 1024 * 1024)
                                com.deniscerri.ytdl.idm.engine.VortexRemuxer.streamDualToVault(
                                    processId = processId,
                                    workDir = tempFileDir,
                                    outputExt = resolvedExt,
                                    isMpegTsHls = false,
                                    audioCodecHint = effectiveSpec.audioCodecHint,
                                    cancelled = { cancelled() || isVpnBlocked() },
                                    feedTracks = { feeder ->
                                        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                                            kotlinx.coroutines.coroutineScope {
                                                val vJob = launch {
                                                    val vOut = object : java.io.OutputStream() {
                                                        override fun write(b: Int) = feeder.writeVideo(byteArrayOf(b.toByte()), 1)
                                                        override fun write(b: ByteArray, off: Int, len: Int) {
                                                            val slice = if (off == 0 && len == b.size) b else b.copyOfRange(off, off + len)
                                                            feeder.writeVideo(slice, slice.size)
                                                        }
                                                    }
                                                    com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.streamToVault(
                                                        baseClient = baseClient,
                                                        config = com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.RequestConfig(
                                                            url = effectiveSpec.url,
                                                            headers = effectiveSpec.headers,
                                                            cookieHeader = effectiveSpec.cookieHeader,
                                                            netscapeCookies = effectiveSpec.netscapeCookies,
                                                            maxConnections = (maxWorkers - 1).coerceAtLeast(1),
                                                            phaseLabel = "Video",
                                                            isCancelled = cancelled,
                                                            isVpnBlocked = isVpnBlocked,
                                                            onProgress = ::onVortexProgress,
                                                        ),
                                                        maxRamBytes = videoCap,
                                                        output = vOut,
                                                    )
                                                    feeder.finishVideo()
                                                }
                                                val aJob = launch {
                                                    val aOut = object : java.io.OutputStream() {
                                                        override fun write(b: Int) = feeder.writeAudio(byteArrayOf(b.toByte()), 1)
                                                        override fun write(b: ByteArray, off: Int, len: Int) {
                                                            val slice = if (off == 0 && len == b.size) b else b.copyOfRange(off, off + len)
                                                            feeder.writeAudio(slice, slice.size)
                                                        }
                                                    }
                                                    com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.streamToVault(
                                                        baseClient = baseClient,
                                                        config = com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.RequestConfig(
                                                            url = separateAudio,
                                                            headers = effectiveSpec.headers,
                                                            cookieHeader = effectiveSpec.cookieHeader,
                                                            netscapeCookies = effectiveSpec.netscapeCookies,
                                                            maxConnections = 1,
                                                            isCancelled = cancelled,
                                                            isVpnBlocked = isVpnBlocked,
                                                        ),
                                                        maxRamBytes = audioCap,
                                                        output = aOut,
                                                    )
                                                    feeder.finishAudio()
                                                }
                                                vJob.join()
                                                aJob.join()
                                            }
                                        }
                                    },
                                    consumeOutput = consumeUnit,
                                )
                            } else {
                                // Direct zero-disk progressive RAM pipe straight into VaultImporter!
                                val pipedIn = java.io.PipedInputStream(64 * 1024)
                                val pipedOut = java.io.PipedOutputStream(pipedIn)
                                val producerErr = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
                                val producer = kotlin.concurrent.thread(isDaemon = true, name = "vortex-vault-prog") {
                                    try {
                                        pipedOut.use { out ->
                                            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                                                com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.streamToVault(
                                                    baseClient = baseClient,
                                                    config = com.deniscerri.ytdl.idm.engine.VortexSegmentedDownloader.RequestConfig(
                                                        url = effectiveSpec.url,
                                                        headers = effectiveSpec.headers,
                                                        cookieHeader = effectiveSpec.cookieHeader,
                                                        netscapeCookies = effectiveSpec.netscapeCookies,
                                                        maxConnections = maxWorkers,
                                                        phaseLabel = "Video",
                                                        isCancelled = cancelled,
                                                        isVpnBlocked = isVpnBlocked,
                                                        onProgress = ::onVortexProgress,
                                                    ),
                                                    maxRamBytes = maxRamBytes,
                                                    output = out,
                                                )
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        producerErr.compareAndSet(null, t)
                                        runCatching { pipedOut.close() }
                                        runCatching { pipedIn.close() }
                                    }
                                }
                                try {
                                    var consumeErr: Throwable? = null
                                    try {
                                        pipedIn.use { inp -> consumeUnit(inp) }
                                    } catch (t: Throwable) {
                                        consumeErr = t
                                    }
                                    producer.join(5_000L)
                                    producerErr.get()?.let { throw it }
                                    if (consumeErr != null) throw consumeErr
                                } finally {
                                    runCatching { pipedIn.close() }
                                    runCatching { pipedOut.close() }
                                }
                            }
                        }
                    }
                    VaultDownloadQueue.markSealing(vaultUuid)
                    consumedBytes
                },
                cancelled = cancelled,
                preferredTitle = cleanTitle,
                sourceUrl = effectiveSpec.pageUrl.ifBlank { effectiveSpec.url },
                originalFileName = "$safeName.$resolvedExt",
                originalFileNameFallback = { "$safeName.$resolvedExt" },
                durationFallbackMs = { resolvedDurationMs },
                originalDir = job.originalDownloadPath.ifBlank { FileUtil.getDefaultVideoPath() },
                fromDownloadHistory = false,
                author = item.author,
                website = item.website,
                thumbUrl = "",
                durationText = item.duration,
                formatJson = Gson().toJson(item.format),
                expectedWipeGen = generation,
            )
            VaultDownloadQueue.completeJob(context, vaultUuid)
            return false
        } catch (_: com.deniscerri.ytdl.idm.engine.SabrFallbackToYtDlp) {
            VaultDownloadQueue.updateProgress(vaultUuid, 0, "Switching to yt-dlp…")
            return true
        } finally {
            transferLock.close()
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

    private fun deviceTotalMemGb(): Double = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
    }.getOrDefault(4.0)

    private fun recommendedFfmpegThreads(totalMemGb: Double = deviceTotalMemGb()): Int {
        val halfCores = (Runtime.getRuntime().availableProcessors().coerceAtLeast(2) / 2).coerceAtLeast(1)
        val ramCap = when {
            totalMemGb <= 4.5 -> 2
            totalMemGb <= 8.5 -> 3
            else -> 4
        }
        return minOf(halfCores, ramCap).coerceAtLeast(1)
    }

    internal data class VaultFragmentBudget(
        val workers: Int,
        val maxRamBytes: Int,
    )

    companion object {
        /** Optional Phase 7 SABR Vault executor hook registered by `VortexYoutubeSabrDownloader`. */
        @Volatile
        var sabrVaultExecutor: (
            (
                context: Context,
                spec: com.deniscerri.ytdl.idm.VortexJobSpec,
                workDir: java.io.File,
                processId: String,
                maxRamBytes: Int,
                isCancelled: () -> Boolean,
                isVpnBlocked: () -> Boolean,
                onProgress: (com.deniscerri.ytdl.idm.engine.VortexProgressSnapshot) -> Unit,
                consumeOutput: (java.io.InputStream) -> Unit,
            ) -> Pair<String, Long>
        )? = null

        /**
         * Computes RAM-safe per-job worker concurrency and total in-flight RAM sliding-window cap
         * for Private Vault's RAM-only HLS fragment prefetcher.
         */
        internal fun computeVaultFragmentBudget(
            requestedFragments: Int,
            concurrentDownloads: Int,
            totalMemGb: Double,
        ): VaultFragmentBudget {
            val req = requestedFragments.coerceIn(1, com.deniscerri.ytdl.vault.VaultSettings.MAX_CONCURRENT_FRAGMENTS)
            if (req <= 1) return VaultFragmentBudget(workers = 1, maxRamBytes = 0)
            val jobs = concurrentDownloads.coerceIn(1, com.deniscerri.ytdl.vault.VaultSettings.MAX_CONCURRENT_DOWNLOADS)
            val mib = 1024 * 1024
            val (workerCap, totalPoolMib, minJobMib, maxJobMib) = when {
                totalMemGb <= 4.5 -> listOf(4, 24, 8, 20)
                totalMemGb <= 8.5 -> listOf(6, 48, 12, 32)
                else -> listOf(8, 64, 16, 48)
            }
            val perJobMib = (totalPoolMib / jobs).coerceIn(minJobMib, maxJobMib)
            val workers = minOf(req, workerCap).coerceAtLeast(1)
            return VaultFragmentBudget(
                workers = workers,
                maxRamBytes = perJobMib * mib,
            )
        }

        // Resolve only. Calling FFmpegFD (or the hardened RAM-only HLS prefetcher feeding
        // FFmpeg via anonymous os.pipe() FDs) excludes disk-writing native fragment downloaders,
        // the normal merger, and all file-based post-processors.
        internal val VAULT_PIPE = """
            import io, json, os, re, shutil, socket, ssl, struct, subprocess, sys, threading, time, urllib.parse
            sys.path.insert(0, sys.argv[1])
            import yt_dlp
            from yt_dlp.downloader.external import FFmpegFD

            _ZERO_64K = b'\x00' * 65536

            def zero_bytearray(buf):
                if not buf:
                    return
                mv = memoryview(buf)
                try:
                    n = len(mv)
                    pos = 0
                    while pos < n:
                        step = 65536 if (n - pos) > 65536 else (n - pos)
                        mv[pos:pos + step] = _ZERO_64K[:step]
                        pos += step
                finally:
                    mv.release()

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

            def _parse_byterange(spec, prev_end):
                parts = spec.strip().split('@', 1)
                length = int(parts[0])
                if length <= 0:
                    return None
                if len(parts) == 2 and parts[1].strip():
                    start = int(parts[1])
                elif prev_end is not None:
                    start = prev_end + 1
                else:
                    return None
                if start < 0:
                    return None
                return (start, start + length - 1)

            def parse_hls_vod_manifest(ydl, fmt, depth=0):
                url = fmt.get('url') or ''
                if not url.startswith(('http://', 'https://')) or depth > 1:
                    return None
                hdrs = dict(fmt.get('http_headers') or {})
                try:
                    req_cls = getattr(getattr(yt_dlp, 'networking', None), 'Request', None)
                    req = req_cls(url, headers=hdrs) if req_cls is not None else url
                    with ydl.urlopen(req) as resp:
                        status = getattr(resp, 'status', 200)
                        if status is not None and not (200 <= status < 300):
                            return None
                        raw = resp.read(4 * 1024 * 1024 + 1)
                        if not raw or len(raw) > 4 * 1024 * 1024:
                            return None
                        final_url = getattr(resp, 'url', None) or url
                except Exception:
                    return None
                if b'#EXTM3U' not in raw[:512]:
                    return None
                text = raw.decode('utf-8', 'ignore')
                lines = [ln.strip() for ln in text.splitlines() if ln.strip()]

                # Master playlist check: only resolve unambiguous single-variant master playlists
                if any(ln.startswith('#EXT-X-STREAM-INF') for ln in lines):
                    variants = []
                    expect_uri = False
                    for ln in lines:
                        if ln.startswith('#EXT-X-STREAM-INF'):
                            expect_uri = True
                        elif expect_uri and not ln.startswith('#'):
                            v_url = urllib.parse.urljoin(final_url, ln)
                            if v_url.startswith(('http://', 'https://')):
                                variants.append(v_url)
                            expect_uri = False
                    if len(variants) == 1 and depth == 0:
                        sub_fmt = dict(fmt)
                        sub_fmt['url'] = variants[0]
                        return parse_hls_vod_manifest(ydl, sub_fmt, depth=1)
                    return None

                if not any(ln == '#EXT-X-ENDLIST' or ln.startswith('#EXT-X-ENDLIST:') for ln in lines):
                    return None

                segments = []
                pending_br = None
                prev_br_end = None
                for ln in lines:
                    if ln.startswith('#EXT-X-DISCONTINUITY'):
                        return None
                    if ln.startswith('#EXT-X-MAP:'):
                        # fMP4/CMAF (.m4s) HLS segments must be demuxed by FFmpeg's native HLS
                        # demuxer (FFmpegFD) rather than raw-concatenated into a pipe:<fd>,
                        # avoiding malformed moof/trun offsets in Media3's FragmentedMp4Extractor.
                        return None
                    if ln.startswith('#EXT-X-KEY:'):
                        m_method = re.search(r'METHOD=([^,\s]+)', ln)
                        method = (m_method.group(1) if m_method else '').strip().strip('"').upper()
                        if method != 'NONE':
                            return None
                        continue
                    if ln.startswith('#EXT-X-BYTERANGE:'):
                        br = _parse_byterange(ln.split(':', 1)[1], prev_br_end)
                        if br is None:
                            return None
                        pending_br = br
                        prev_br_end = br[1]
                        continue
                    if ln.startswith('#'):
                        continue
                    seg_url = urllib.parse.urljoin(final_url, ln)
                    if not seg_url.startswith(('http://', 'https://')):
                        return None
                    segments.append((seg_url, pending_br))
                    pending_br = None

                if len(segments) < 2:
                    return None
                return segments

            def run_concurrent_hls_pipeline(
                ydl, opts, formats, info,
                use_mp4, remove_audio, has_hls_aac_audio,
                no_check_certs, ca_file, ff_threads,
                ffmpeg_exe, workers, max_ram_bytes,
                frag_retries, sock_timeout, proxy_url, force_ipv4,
            ):
                if workers <= 1 or max_ram_bytes <= 0:
                    return False
                if not ffmpeg_exe or not os.path.isfile(ffmpeg_exe):
                    return False
                if proxy_url and not proxy_url.lower().startswith(('http://', 'https://')):
                    return False
                try:
                    import urllib3
                    import urllib3.util.connection as u3_conn
                except Exception:
                    return False

                # Pre-VST2 validation: parse every HLS stream BEFORE emitting VST2 so any
                # unsupported/live/encrypted/discontinuity playlist falls back cleanly to FFmpegFD.
                parsed_streams = {}
                for idx, fmt in enumerate(formats):
                    proto = fmt.get('protocol') or ''
                    if proto in ('m3u8', 'm3u8_native'):
                        segs = parse_hls_vod_manifest(ydl, fmt)
                        if segs is None:
                            return False
                        parsed_streams[idx] = segs
                if not parsed_streams:
                    return False

                if force_ipv4:
                    u3_conn.allowed_gai_family = lambda: socket.AF_INET

                if no_check_certs:
                    ssl_ctx = ssl._create_unverified_context()
                else:
                    ssl_ctx = ssl.create_default_context(cafile=ca_file if ca_file else None)

                # Compute per-stream independent budgets & worker counts (prevents dual-pipe deadlock)
                piped_indices = sorted(parsed_streams.keys())
                stream_configs = {}
                if len(piped_indices) == 1:
                    i0 = piped_indices[0]
                    w0 = max(1, min(workers, len(parsed_streams[i0])))
                    stream_configs[i0] = (w0, max_ram_bytes)
                else:
                    audio_idxs = [
                        i for i in piped_indices
                        if formats[i].get('vcodec') in ('none', '', None)
                        and formats[i].get('acodec') not in ('none', '', None)
                    ]
                    if len(audio_idxs) == 1 and len(piped_indices) == 2:
                        a_idx = audio_idxs[0]
                        v_idx = [i for i in piped_indices if i != a_idx][0]
                        a_budget = max(3 * 1024 * 1024, max_ram_bytes // 5)
                        v_budget = max(5 * 1024 * 1024, max_ram_bytes - a_budget)
                        stream_configs[v_idx] = (max(1, min(workers, len(parsed_streams[v_idx]))), v_budget)
                        stream_configs[a_idx] = (max(1, min(2, workers, len(parsed_streams[a_idx]))), a_budget)
                    else:
                        each_budget = max(4 * 1024 * 1024, max_ram_bytes // len(piped_indices))
                        each_w = max(1, min(workers, max(2, workers // len(piped_indices))))
                        for i in piped_indices:
                            stream_configs[i] = (max(1, min(each_w, len(parsed_streams[i]))), each_budget)

                total_workers = sum(cfg[0] for cfg in stream_configs.values())
                pool_timeout = urllib3.Timeout(connect=min(15.0, sock_timeout), read=sock_timeout)
                pool_kwargs = dict(
                    num_pools=8,
                    maxsize=total_workers + 4,
                    ssl_context=ssl_ctx,
                    retries=False,
                    timeout=pool_timeout,
                )
                http_pool = (
                    urllib3.ProxyManager(proxy_url, **pool_kwargs)
                    if proxy_url
                    else urllib3.PoolManager(**pool_kwargs)
                )

                cookie_lock = threading.Lock()
                def cookies_header_for(target_url):
                    with cookie_lock:
                        c_list = ydl.cookiejar.get_cookies_for_url(target_url)
                        if not c_list:
                            return ''
                        return '; '.join(f'{c.name}={c.value}' for c in c_list)

                def fetch_segment(seg_url, byte_range, base_headers, origin_host, abort_ev):
                    last_err = None
                    for attempt in range(frag_retries + 1):
                        if abort_ev.is_set():
                            return None
                        cur_url = seg_url
                        try:
                            for _hop in range(10):
                                if abort_ev.is_set():
                                    return None
                                if not cur_url.startswith(('http://', 'https://')):
                                    raise RuntimeError('Disallowed redirect scheme')
                                cur_host = (urllib.parse.urlparse(cur_url).hostname or '').lower()
                                hdrs = {}
                                for k, v in base_headers.items():
                                    kl = k.lower()
                                    if kl in ('cookie', 'authorization') and cur_host != origin_host:
                                        continue
                                    if kl == 'cookie':
                                        continue
                                    hdrs[k] = v
                                cookie_str = cookies_header_for(cur_url)
                                if cookie_str:
                                    hdrs['Cookie'] = cookie_str
                                elif cur_host == origin_host:
                                    for k, v in base_headers.items():
                                        if k.lower() == 'cookie' and v:
                                            hdrs['Cookie'] = v
                                            break
                                if byte_range is not None:
                                    hdrs['Range'] = f'bytes={byte_range[0]}-{byte_range[1]}'
                                resp = http_pool.request(
                                    'GET', cur_url,
                                    headers=hdrs,
                                    preload_content=False,
                                    redirect=False,
                                )
                                try:
                                    st = resp.status
                                    if st in (301, 302, 303, 307, 308):
                                        loc = resp.headers.get('Location')
                                        if not loc:
                                            raise RuntimeError(f'HTTP {st} without Location')
                                        try:
                                            resp.drain_conn()
                                        except Exception:
                                            pass
                                        cur_url = urllib.parse.urljoin(cur_url, loc)
                                        continue
                                    if st in (401, 403, 404, 410):
                                        sys.stderr.write(f'HTTP error {st} on HLS segment\n')
                                        sys.stderr.flush()
                                        return None
                                    if not (200 <= st < 300):
                                        raise RuntimeError(f'HTTP {st}')
                                    buf = bytearray()
                                    for chunk in resp.stream(65536, decode_content=False):
                                        if abort_ev.is_set():
                                            zero_bytearray(buf)
                                            return None
                                        if chunk:
                                            buf.extend(chunk)
                                    return buf
                                finally:
                                    try:
                                        resp.release_conn()
                                    except Exception:
                                        pass
                            raise RuntimeError('Too many redirects')
                        except Exception as exc:
                            last_err = exc
                            if abort_ev.is_set() or attempt >= frag_retries:
                                break
                            time.sleep(min(2.0, 0.35 * (2 ** attempt)))
                    if last_err is not None:
                        sys.stderr.write(f'HLS segment error: {sanitize_err(last_err)}\n')
                        sys.stderr.flush()
                    return None

                # Create anonymous kernel pipes for each HLS stream
                pipes = {}
                read_fds = []
                try:
                    for idx in piped_indices:
                        r_fd, w_fd = os.pipe()
                        pipes[idx] = (r_fd, w_fd)
                        read_fds.append(r_fd)
                except Exception:
                    for r_fd, w_fd in pipes.values():
                        for fd in (r_fd, w_fd):
                            try:
                                os.close(fd)
                            except OSError:
                                pass
                    http_pool.clear()
                    return False

                # Build direct ffmpeg command (no extra ffmpeg -version fork, clean pipe:<fd> inputs)
                cmd = [ffmpeg_exe, '-y', '-hide_banner', '-loglevel', 'error']
                ff_env = os.environ.copy()
                if proxy_url:
                    ff_env['HTTP_PROXY'] = proxy_url
                    ff_env['http_proxy'] = proxy_url

                for idx, fmt in enumerate(formats):
                    if idx in pipes:
                        r_fd, _ = pipes[idx]
                        cmd.extend(['-i', f'pipe:{r_fd}'])
                    else:
                        f_url = fmt.get('url') or ''
                        f_proto = fmt.get('protocol') or ''
                        if f_url.startswith(('http://', 'https://')):
                            c_list = ydl.cookiejar.get_cookies_for_url(f_url)
                            if c_list:
                                cmd.extend(['-cookies', ''.join(
                                    f'{c.name}={c.value}; path={c.path}; domain={c.domain};\r\n'
                                    for c in c_list
                                )])
                            hdrs = fmt.get('http_headers') or opts.get('http_headers')
                            if hdrs:
                                cmd.extend(['-headers', ''.join(f'{k}: {v}\r\n' for k, v in hdrs.items())])
                            if f_url.startswith('https://'):
                                if no_check_certs:
                                    cmd.extend(['-tls_verify', '0'])
                                elif ca_file:
                                    cmd.extend(['-tls_verify', '1', '-ca_file', ca_file])
                            if f_proto in ('http', 'https'):
                                cmd.extend(['-reconnect', '1', '-reconnect_streamed', '1', '-reconnect_delay_max', '5'])
                        cmd.extend(['-i', f_url])

                cmd.extend(['-c', 'copy'])
                if len(formats) > 1:
                    for idx, fmt in enumerate(formats):
                        if remove_audio and fmt.get('vcodec') in ('none', '', None):
                            continue
                        stream_num = fmt.get('manifest_stream_number', 0)
                        cmd.extend(['-map', f'{idx}:{stream_num}'])
                cmd.extend(['-xerror', '-avoid_negative_ts', 'make_zero'])
                if ff_threads > 0:
                    cmd.extend(['-threads', str(ff_threads)])
                if remove_audio:
                    cmd.append('-an')
                elif has_hls_aac_audio and use_mp4:
                    cmd.extend(['-bsf:a', 'aac_adtstoasc'])
                if use_mp4:
                    cmd.extend(['-f', 'mp4', '-movflags', '+empty_moov+delay_moov+frag_keyframe+default_base_moof'])
                else:
                    cmd.extend(['-f', 'matroska'])
                cmd.append('pipe:1')

                # Emit VST2 header ONLY after all manifests and pipes are ready
                sys.stdout.buffer.write(struct.pack('>4sqB', b'VST2', int((info.get('duration') or 0) * 1000), 1 if use_mp4 else 0))
                sys.stdout.buffer.flush()

                proc = subprocess.Popen(
                    cmd,
                    stdin=subprocess.DEVNULL,
                    stdout=1,
                    stderr=2,
                    pass_fds=tuple(read_fds),
                    env=ff_env,
                )
                # CRITICAL: Close read ends in parent immediately so an early FFmpeg crash
                # delivers instant BrokenPipeError instead of hanging writer threads forever.
                for r_fd in read_fds:
                    try:
                        os.close(r_fd)
                    except OSError:
                        pass

                abort_ev = threading.Event()
                stream_failed = threading.Event()
                stream_conds = {idx: threading.Condition() for idx in piped_indices}

                def trigger_abort(is_failure=True):
                    if is_failure:
                        stream_failed.set()
                    abort_ev.set()
                    try:
                        proc.kill()
                    except Exception:
                        pass
                    for c in stream_conds.values():
                        with c:
                            c.notify_all()

                def run_single_stream(idx, w_fd, segments, n_workers, budget_bytes, cond):
                    fmt = formats[idx]
                    base_hdrs = dict(opts.get('http_headers') or {})
                    base_hdrs.update(fmt.get('http_headers') or {})
                    origin_host = (urllib.parse.urlparse(fmt.get('url') or '').hostname or '').lower()
                    state = {
                        'next_fetch': 0,
                        'next_write': 0,
                        'buffered': 0,
                        'in_flight': 0,
                        'ready': {},
                    }
                    total = len(segments)

                    def worker_loop():
                        while True:
                            with cond:
                                while True:
                                    if abort_ev.is_set():
                                        return
                                    seq = state['next_fetch']
                                    if seq >= total:
                                        return
                                    # Always admit next_write unconditionally (deadlock-free),
                                    # otherwise gate lookahead by per-stream RAM budget & window.
                                    if (seq == state['next_write']) or (
                                        state['buffered'] < budget_bytes
                                        and (len(state['ready']) + state['in_flight']) < (n_workers * 2)
                                    ):
                                        state['next_fetch'] = seq + 1
                                        state['in_flight'] += 1
                                        break
                                    cond.wait(timeout=0.5)
                            seg_url, seg_br = segments[seq]
                            buf = fetch_segment(seg_url, seg_br, base_hdrs, origin_host, abort_ev)
                            with cond:
                                state['in_flight'] -= 1
                                if buf is None or abort_ev.is_set():
                                    if buf is not None:
                                        zero_bytearray(buf)
                                    if not abort_ev.is_set():
                                        trigger_abort(is_failure=True)
                                    cond.notify_all()
                                    return
                                state['ready'][seq] = buf
                                state['buffered'] += len(buf)
                                cond.notify_all()

                    w_threads = [
                        threading.Thread(target=worker_loop, daemon=True)
                        for _ in range(n_workers)
                    ]
                    for t in w_threads:
                        t.start()

                    try:
                        while True:
                            with cond:
                                while True:
                                    if abort_ev.is_set():
                                        return
                                    seq = state['next_write']
                                    if seq >= total:
                                        return
                                    buf = state['ready'].pop(seq, None)
                                    if buf is not None:
                                        state['next_write'] = seq + 1
                                        state['buffered'] -= len(buf)
                                        cond.notify_all()
                                        break
                                    cond.wait(timeout=0.5)
                            try:
                                mv = memoryview(buf)
                                try:
                                    written = 0
                                    total_len = len(mv)
                                    while written < total_len:
                                        if abort_ev.is_set():
                                            return
                                        n = os.write(w_fd, mv[written:written + 65536])
                                        if n <= 0:
                                            raise BrokenPipeError()
                                        written += n
                                finally:
                                    mv.release()
                            except OSError:
                                trigger_abort(is_failure=True)
                                return
                            finally:
                                zero_bytearray(buf)
                    finally:
                        try:
                            os.close(w_fd)
                        except OSError:
                            pass
                        for t in w_threads:
                            t.join(timeout=5.0)
                        with cond:
                            for leftover in state['ready'].values():
                                zero_bytearray(leftover)
                            state['ready'].clear()
                            state['buffered'] = 0

                stream_threads = []
                for idx in piped_indices:
                    _, w_fd = pipes[idx]
                    n_w, b_bytes = stream_configs[idx]
                    t = threading.Thread(
                        target=run_single_stream,
                        args=(idx, w_fd, parsed_streams[idx], n_w, b_bytes, stream_conds[idx]),
                        daemon=True,
                    )
                    stream_threads.append(t)
                    t.start()

                try:
                    for t in stream_threads:
                        t.join()
                    retval = proc.wait()
                finally:
                    if proc.poll() is None:
                        try:
                            proc.kill()
                            proc.wait(timeout=2.0)
                        except Exception:
                            pass
                    try:
                        http_pool.clear()
                    except Exception:
                        pass

                if stream_failed.is_set() or abort_ev.is_set() or retval != 0:
                    raise SystemExit(5)
                return True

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
                ffmpeg_exe = payload.get('ffmpeg_exe') or opts.get('ffmpeg_location') or shutil.which('ffmpeg') or ''
                conc_frags = int(payload.get('concurrent_fragments') or 1)
                max_ram_bytes = int(payload.get('max_fragment_ram_bytes') or 0)
                frag_retries = int(payload.get('fragment_retries') or 3)
                sock_timeout = float(payload.get('socket_timeout') or 20.0)
                proxy_url = (payload.get('proxy') or '').strip()
                force_ipv4 = bool(payload.get('force_ipv4'))

                # YouTube HLS audio (e.g. 233/234) and third-party single-stream HLS (.m3u8)
                # deliver MPEG-TS segments carrying raw ADTS AAC without container-level extradata:
                # Matroska rejects or produces decoder-incompatible tracks without CodecPrivate,
                # whereas fMP4 with +delay_moov waits for packet #1 (after explicit or movenc's
                # auto-inserted aac_adtstoasc) so esds AudioSpecificConfig is always written cleanly.
                is_hls = any(f.get('protocol') in ('m3u8', 'm3u8_native') for f in formats)
                audio_formats = [
                    f for f in formats
                    if (len(formats) == 1 and f.get('acodec') != 'none')
                    or (len(formats) > 1 and f.get('acodec') not in ('none', '') and f.get('vcodec') in ('none', '', None))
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

                # Fast path: RAM-only concurrent HLS prefetcher over anonymous os.pipe() FDs.
                # Falls back transparently to FFmpegFD before VST2 if any playlist is ineligible.
                if is_hls and conc_frags > 1 and max_ram_bytes > 0:
                    handled = run_concurrent_hls_pipeline(
                        ydl=ydl, opts=opts, formats=formats, info=info,
                        use_mp4=use_mp4, remove_audio=remove_audio,
                        has_hls_aac_audio=has_hls_aac_audio,
                        no_check_certs=no_check_certs, ca_file=ca_file,
                        ff_threads=ff_threads, ffmpeg_exe=ffmpeg_exe,
                        workers=conc_frags, max_ram_bytes=max_ram_bytes,
                        frag_retries=frag_retries, sock_timeout=sock_timeout,
                        proxy_url=proxy_url, force_ipv4=force_ipv4,
                    )
                    if handled:
                        raise SystemExit(0)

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
                    out_args.extend(['-f', 'mp4', '-movflags', '+empty_moov+delay_moov+frag_keyframe+default_base_moof'])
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
