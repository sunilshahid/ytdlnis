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
            parentContext + Dispatchers.IO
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
                    executeVaultJob(job, ytdlpUtil, sharedPreferences)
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
    ) {
        val vaultUuid = job.jobUuid
        val processId = VaultDownloadQueue.processIdFor(vaultUuid)
        val tempFileDir = VaultStorage.tempDirForJob(context, vaultUuid)
        val item = job.item
        val workerJob = currentCoroutineContext()[Job]
        val generation = VaultStorage.wipeGeneration.get()
        val unexpectedWrite = java.util.concurrent.atomic.AtomicBoolean(false)
        @Suppress("DEPRECATION")
        val observer = object : android.os.FileObserver(tempFileDir.absolutePath,
            android.os.FileObserver.CREATE or android.os.FileObserver.MOVED_TO or android.os.FileObserver.MODIFY) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && path != ".nomedia") unexpectedWrite.set(true)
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
            val url = item.url.trim()
            require(url.startsWith("https://") || url.startsWith("http://")) { "Unsupported media URL" }
            val host = android.net.Uri.parse(url).host.orEmpty().lowercase()
            val youtube = host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
            val useCookies = sharedPreferences.getBoolean("use_cookies", false)
            if (youtube && useCookies) SessionOrchestrator.checkAndHealYoutubeSessionIfNeeded(context)
            val cookies = if (useCookies) vaultCookies(youtube) else ""
            val videoId = item.format.format_id
            val limit = videoId.substringBefore("_").removeSuffix("p").toIntOrNull()
            val video = when {
                videoId.isBlank() || videoId == "best" || videoId == context.getString(com.deniscerri.ytdl.R.string.best_quality) -> "bv"
                videoId == "worst" || videoId == context.getString(com.deniscerri.ytdl.R.string.worst_quality) -> "wv"
                limit != null && videoId.contains("p_") -> "bv[height<=$limit]"
                videoId.matches(Regex("[0-9]{2,5}p")) -> "bv[height<=${videoId.dropLast(1)}]"
                else -> videoId.also { require(it.matches(Regex("[a-zA-Z0-9._-]+"))) { "Unsupported vault video selection" } }
            }
            val audio = prefs.audioFormatIDs.singleOrNull()?.takeUnless { it.contains("kbps_ytdlnisgeneric") || it.isBlank() }
                ?: if (video == "wv") "wa" else "ba"
            require(prefs.audioFormatIDs.size <= 1 && audio.matches(Regex("[a-zA-Z0-9._-]+"))) {
                "Select one audio stream for Vault"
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
            val selector = if (prefs.removeAudio) {
                listOf(video, alternate, combined).distinct().joinToString("/")
            } else {
                listOf("$video+$audio", "$video+ba", "$alternate+$audio", "$alternate+ba",
                    "$fallback[acodec!=none]", combined).distinct().joinToString("/")
            }
            val mp4 = item.container.equals("mp4", ignoreCase = true)
            val extension = if (mp4) "mp4" else "mkv"
            val mux = if (mp4) "-f mp4 -movflags +empty_moov+frag_keyframe+default_base_moof" else "-f matroska"
            var duration = 0L
            val request = YTDLRequest(emptyList())
                .addOption("--ignore-config").addOption("--no-playlist")
                .addOption("--no-part").addOption("--no-continue").addOption("--no-progress")
                .addOption("--abort-on-unavailable-fragments").addOption("--fixup", "never")
                .addOption("--quiet").addOption("--no-warnings")
                .addOption("-f", selector)
                .addOption("--downloader", "ffmpeg")
                .addOption("--downloader-args", "ffmpeg_o:-xerror $mux" + if (prefs.removeAudio) " -an" else "")
                .addOption("-o", "-")
            if (youtube) ytdlpUtil.prepareVaultExtractor(request, url)
            request.addCommands(listOf("--", url))
            if (cancelled()) throw IOException("Cancelled download")
            val cleanTitle = item.title.ifEmpty { item.playlistTitle }.ifBlank { "Private video" }
            val safeName = cleanTitle.replace(Regex("""[\\/:*?"<>|]"""), "_")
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
                    RuntimeManager.streamVault(request, processId, tempFileDir, VAULT_PIPE, cookies, cancelled) { input ->
                        val stream = java.io.BufferedInputStream(input, 8192)
                        val framed = java.io.DataInputStream(stream)
                        when (framed.readInt()) {
                            0x56535431 -> Unit
                            0x56455252 -> throw IOException(when (framed.readUnsignedByte()) {
                                1 -> "Vault could not resolve the video formats"
                                2 -> "Vault requires a non-live video"
                                3 -> "No compatible unprotected video stream"
                                else -> "Vault extraction failed"
                            })
                            else -> throw IOException("Invalid vault stream header")
                        }
                        duration = framed.readLong().coerceAtLeast(0L)
                        stream.mark(8)
                        val first = try { framed.readInt() } catch (_: java.io.EOFException) {
                            throw IOException("FFmpeg could not start the selected video and audio streams")
                        }
                        val valid = if (mp4) framed.readInt() == 0x66747970 else first == 0x1a45dfa3
                        stream.reset()
                        if (!valid) throw IOException("Unexpected video container")
                        consume(stream)
                    }.also { VaultDownloadQueue.markSealing(vaultUuid) }
                },
                cancelled = cancelled,
                preferredTitle = cleanTitle,
                sourceUrl = url,
                originalFileName = "$safeName.$extension",
                durationFallbackMs = { duration },
                originalDir = job.originalDownloadPath.ifBlank { FileUtil.getDefaultVideoPath() },
                fromDownloadHistory = true,
                author = item.author, website = item.website, thumbUrl = item.thumb,
                durationText = item.duration, formatJson = Gson().toJson(item.format),
            )
            VaultDownloadQueue.completeJob(context, vaultUuid)
        } catch (t: Throwable) {
            VaultDownloadQueue.failJob(
                context = context,
                job = job,
                errorReason = if (unexpectedWrite.get()) "Unexpected temporary file" else t.message ?: t.javaClass.simpleName,
            )
        } finally {
            observer.stopWatching()
            VaultDownloadQueue.scrubJobCookieFiles(context, vaultUuid)
            VaultStorage.releaseTempDirForJob(context, vaultUuid)
        }
    }

    private fun vaultCookies(youtube: Boolean): String {
        val session = com.deniscerri.ytdl.auth.YouTubeSessionEngine
        if (youtube && PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(session.PREF_YOUTUBE_ACCOUNT_COOKIES, false) && session.hasValidSession()) {
            return session.buildNetscapeCookies()
        }
        val rows = DBManager.getInstance(context).cookieDao.getAllEnabledCookies()
        if (rows.isEmpty()) return ""
        return rows.joinToString("\n", prefix = "# Netscape HTTP Cookie File\n", postfix = "\n") { it.content.trim() }
    }

    companion object {
        // Resolve only. Calling FFmpegFD directly excludes native fragment downloaders,
        // the normal merger and all file-based post-processors.
        private val VAULT_PIPE = """
            import io, json, sys
            sys.path.insert(0, sys.argv[1])
            import yt_dlp
            from yt_dlp.downloader.external import FFmpegFD
            def fail(code):
                sys.stdout.buffer.write(b'VERR' + bytes([code]))
                sys.stdout.buffer.flush()
                raise SystemExit(code)

            def compatible(f):
                return (not f.get('has_drm')
                        and f.get('protocol') in ('http', 'https', 'm3u8', 'm3u8_native', 'http_dash_segments')
                        and (f.get('url') or '').startswith(('http://', 'https://')))

            class VaultResolver(yt_dlp.YoutubeDL):
                def _select_formats(self, formats, selector):
                    # Filter before selection so a rejected candidate can fall back
                    # without making a second network request or testing on disk.
                    eligible = [f for f in formats if compatible(f)]
                    if not eligible:
                        fail(3)
                    return super()._select_formats(eligible, selector)
            payload = json.load(sys.stdin)
            _, _, urls, opts = yt_dlp.parse_options(payload['args'])
            if len(urls) != 1:
                raise SystemExit(2)
            if payload['cookies']:
                opts['cookiefile'] = io.StringIO(payload['cookies'])
            # Even download=False can probe a format by downloading media into a .tmp
            # file. False (unlike None) disables automatic __needs_testing probes.
            opts.update(
                logtostderr=True, cachedir=False, allow_playlist_files=False,
                check_formats=False, writesubtitles=False, writeautomaticsub=False,
                writethumbnail=False, write_all_thumbnails=False, writeinfojson=False,
                writedescription=False, writeannotations=False, writelink=False,
            )
            with VaultResolver(opts) as ydl:
                try:
                    info = ydl.extract_info(urls[0], download=False)
                except Exception:
                    fail(1)
                if not info or info.get('_type', 'video') != 'video' or info.get('is_live'):
                    fail(2)
                formats = info.get('requested_formats') or [info]
                if not all(map(compatible, formats)) or not any(f.get('vcodec') != 'none' for f in formats):
                    fail(3)
                import struct
                sys.stdout.buffer.write(struct.pack('>4sq', b'VST1', int((info.get('duration') or 0) * 1000)))
                sys.stdout.buffer.flush()
                info['ext'] = 'mkv'
                ok, _ = FFmpegFD(ydl, opts).download('-', info)
                if not ok:
                    raise SystemExit(5)
        """.trimIndent()

        const val VAULT_FOREGROUND_NOTIFICATION_ID = 1000000001
    }
}
