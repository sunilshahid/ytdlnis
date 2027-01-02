package com.deniscerri.ytdl.cb

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.idm.network.VortexHeaderSanitizer
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.deniscerri.ytdl.receiver.ShareActivity
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.download.VaultDownloadQueue
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Main-process download & zero-disk metadata dispatcher receiving RAM-only requests from `:cb`
 * over [CbKeyBridgeService].
 *
 * - Private Vault requests go straight to [VaultDownloadQueue.enqueue] with RAM-only Netscape
 *   cookies and HTTP headers — NEVER touching Room `downloads` DB or writing a plaintext `cookies.txt`.
 * - Zero-disk metadata fetch extracts real title, duration, formats, and RAM-only thumbnail bytes
 *   via `RuntimeManager.streamVault` (`cachedir=False`), leaving zero Room/cache artifacts.
 * - Regular Downloads hand off cleanly to YTDLnis's standard download flow (`ShareActivity`).
 */
object CbDownloadDispatcher {

    private val activeFetches = ConcurrentHashMap<String, AtomicBoolean>()
    private val cancelledFetchIds = ConcurrentHashMap.newKeySet<String>()
    private val activeManifestProbes = ConcurrentHashMap<String, AtomicBoolean>()
    private val cancelledProbeIds = ConcurrentHashMap.newKeySet<String>()

    fun register() {
        CbKeyBridgeService.downloadDispatchHandler = { req ->
            dispatch(req)
        }
        CbKeyBridgeService.mediaFetchHandler = { req ->
            fetchMediaInfo(req)
        }
        CbKeyBridgeService.mediaFetchCancelHandler = { requestId ->
            cancelMediaFetch(requestId)
        }
        CbKeyBridgeService.manifestProbeHandler = { req ->
            probeManifest(req)
        }
        CbKeyBridgeService.manifestProbeCancelHandler = { requestId ->
            cancelManifestProbe(requestId)
        }
        CbKeyBridgeService.vortexEnqueueHandler = { req ->
            enqueueVortexJob(req)
        }
        CbKeyBridgeService.vortexRefreshHandler = { req ->
            refreshVortexLink(req)
        }
        com.deniscerri.ytdl.idm.youtube.VortexYoutubeSabrDownloader.register()
    }

    private fun enqueueVortexJob(
        req: CbKeyBridgeService.CbVortexEnqueueRequest,
    ): CbKeyBridgeService.CbDownloadDispatchResult {
        if (isVpnKillSwitchBlocking(req.context)) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "VPN Kill-Switch active — reconnect VPN first",
            )
        }
        val parsedSpec = runCatching {
            com.google.gson.Gson().fromJson(req.specJson, com.deniscerri.ytdl.idm.VortexJobSpec::class.java)
        }.getOrNull() ?: return CbKeyBridgeService.CbDownloadDispatchResult(
            accepted = false,
            errorMessage = "Invalid Vortex job specification",
        )
        if (!VortexHeaderSanitizer.isSafeHttpUrl(parsedSpec.url)) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "Unsupported stream URL",
            )
        }
        val safeCookieSource = if (parsedSpec.isDecoy && parsedSpec.cookieSource == CbCookieSource.APP_COOKIES) {
            CbCookieSource.TAB_COOKIES
        } else {
            parsedSpec.cookieSource
        }
        val hydratedSpec = parsedSpec.copy(
            cookieSource = safeCookieSource,
            netscapeCookies = if (safeCookieSource == CbCookieSource.TAB_COOKIES) req.netscapeCookies else "",
            cookieHeader = if (safeCookieSource == CbCookieSource.TAB_COOKIES) req.cookieHeader else "",
        )
        if (hydratedSpec.destinationVault) {
            if (hydratedSpec.audioOnly) {
                return CbKeyBridgeService.CbDownloadDispatchResult(
                    accepted = false,
                    errorMessage = "Private Vault supports video downloads only",
                )
            }
            val ok = runCatching {
                runBlocking(Dispatchers.IO) {
                    VaultDownloadQueue.enqueueVortex(req.context, hydratedSpec)
                }
            }.getOrDefault(false)
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = ok,
                errorMessage = if (ok) null else "Could not queue encrypted Vault download",
            )
        }
        val itemId = runCatching {
            runBlocking(Dispatchers.IO) {
                com.deniscerri.ytdl.idm.engine.VortexTransferManager.enqueueNormalJob(req.context, hydratedSpec)
            }
        }.getOrDefault(-1L)
        return CbKeyBridgeService.CbDownloadDispatchResult(
            accepted = itemId > 0L,
            errorMessage = if (itemId > 0L) null else "Could not queue Vortex download",
        )
    }

    private fun refreshVortexLink(
        req: CbKeyBridgeService.CbVortexRefreshRequest,
    ): CbKeyBridgeService.CbDownloadDispatchResult {
        if (isVpnKillSwitchBlocking(req.context)) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "VPN Kill-Switch active — reconnect VPN first",
            )
        }
        val parsedSpec = runCatching {
            com.google.gson.Gson().fromJson(req.specJson, com.deniscerri.ytdl.idm.VortexJobSpec::class.java)
        }.getOrNull() ?: return CbKeyBridgeService.CbDownloadDispatchResult(
            accepted = false,
            errorMessage = "Invalid refresh specification",
        )
        if (!VortexHeaderSanitizer.isSafeHttpUrl(parsedSpec.url)) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "Unsupported stream URL",
            )
        }
        val hydrated = parsedSpec.copy(
            netscapeCookies = if (parsedSpec.cookieSource == CbCookieSource.TAB_COOKIES) req.netscapeCookies else "",
            cookieHeader = if (parsedSpec.cookieSource == CbCookieSource.TAB_COOKIES) req.cookieHeader else "",
        )
        val ok = runCatching {
            runBlocking(Dispatchers.IO) {
                com.deniscerri.ytdl.idm.engine.VortexTransferManager.refreshExpiredLink(
                    req.context,
                    req.downloadItemId,
                    hydrated,
                )
            }
        }.getOrDefault(false)
        return CbKeyBridgeService.CbDownloadDispatchResult(
            accepted = ok,
            errorMessage = if (ok) null else "Could not refresh download link",
        )
    }

    fun cancelManifestProbe(requestId: String) {
        if (requestId.isBlank()) return
        if (cancelledProbeIds.size > 64) {
            cancelledProbeIds.clear()
        }
        cancelledProbeIds.add(requestId)
        activeManifestProbes[requestId]?.set(true)
    }

    fun cancelMediaFetch(requestId: String) {
        if (requestId.isBlank()) return
        if (cancelledFetchIds.size > 64) {
            cancelledFetchIds.clear()
        }
        cancelledFetchIds.add(requestId)
        activeFetches[requestId]?.set(true)
        runCatching { RuntimeManager.destroyProcessById(mediaFetchProcessId(requestId)) }
    }

    private fun mediaFetchProcessId(requestId: String): String = "cbmeta_$requestId"

    private fun isVpnKillSwitchBlocking(context: Context): Boolean {
        val meta = CbStorage.loadPublicMeta(context)
        return meta.vpnKillSwitchEnabled && !CbVpnGuard.isVpnCurrentlyActive(context)
    }

    private fun dispatch(
        req: CbKeyBridgeService.CbDownloadDispatchRequest,
    ): CbKeyBridgeService.CbDownloadDispatchResult {
        if (isVpnKillSwitchBlocking(req.context)) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "VPN Kill-Switch active — reconnect VPN first",
            )
        }
        val directStream = req.directStreamUrl?.trim()?.takeIf { it.startsWith("http") }
        val targetUrl = directStream ?: CbUrlNormalizer.normalizeForExtraction(req.pageUrl)
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = false,
                errorMessage = "Unsupported URL",
            )
        }

        if (req.destinationVault) {
            if (req.audioOnly) {
                return CbKeyBridgeService.CbDownloadDispatchResult(
                    accepted = false,
                    errorMessage = "Private Vault supports video downloads only",
                )
            }
            val isYoutube = CbUrlNormalizer.isYoutubeHost(targetUrl)
            val host = CbDomainMatcher.extractHostFromUrl(req.pageUrl.ifBlank { targetUrl })
            val targetHost = CbDomainMatcher.extractHostFromUrl(targetUrl).ifBlank { host }
            val useOutsideCookies = req.cookieSource == CbCookieSource.APP_COOKIES
            val safeCookies = when (req.cookieSource) {
                CbCookieSource.NO_COOKIES -> null
                CbCookieSource.APP_COOKIES -> {
                    val resolved = runBlocking(Dispatchers.IO) {
                        CbOutsideCookieResolver.resolveForUrl(req.context, targetUrl)
                    }
                    if (resolved.netscapeCookies.isBlank()) {
                        return CbKeyBridgeService.CbDownloadDispatchResult(
                            accepted = false,
                            errorMessage = "No enabled outside cookies for ${targetHost.ifBlank { "this site" }} in Cookie Center",
                        )
                    }
                    // Outside cookies are resolved fresh per-target-host inside VaultDownloadWorker
                    // so raw cookies are never persisted into encrypted retry stubs.
                    null
                }
                CbCookieSource.TAB_COOKIES -> {
                    if (isYoutube && !CbUrlNormalizer.hasSignedInYoutubeCookies(req.netscapeCookies)) {
                        null
                    } else {
                        req.netscapeCookies?.takeIf { it.isNotBlank() }
                    }
                }
            }
            val chosenFormatId = req.selectedFormatId?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (req.quality > 0) "${req.quality}p" else "best"
            val fmt = Format(
                format_id = chosenFormatId,
                container = req.container?.takeUnless { it.equals("Default", ignoreCase = true) }.orEmpty(),
                format_note = if (req.quality > 0) "${req.quality}p" else chosenFormatId,
                _height = req.quality.takeIf { it > 0 }?.toString(),
            )
            val audioIds = arrayListOf<String>().apply {
                req.selectedAudioFormatId?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            val item = DownloadItem(
                id = 0L,
                url = targetUrl,
                title = req.title.ifBlank { host.ifBlank { "Private video" } },
                author = "",
                thumb = "",
                duration = "",
                type = DownloadType.video,
                format = fmt,
                container = req.container?.takeUnless { it.isBlank() } ?: "Default",
                downloadSections = "",
                allFormats = mutableListOf(),
                downloadPath = FileUtil.getDefaultVideoPath(),
                website = host,
                downloadSize = "",
                playlistTitle = "",
                audioPreferences = AudioPreferences(),
                videoPreferences = VideoPreferences(audioFormatIDs = audioIds),
                extraCommands = "",
                customFileNameTemplate = "",
                SaveThumb = false,
                status = "Queued",
                downloadStartTime = 0L,
                logID = null,
                incognito = true,
                vaultMode = true,
            )
            // HIGH-01: Acknowledge ONLY after VaultDownloadQueue actually accepts and seals `.inflight.enc`.
            val enqueued = runCatching {
                runBlocking(Dispatchers.IO) {
                    VaultDownloadQueue.enqueue(
                        context = req.context,
                        rawItems = listOf(item),
                        forceUseCookies = false,
                        ephemeralNetscapeCookies = safeCookies,
                        ephemeralUserAgent = req.userAgent?.takeIf { it.isNotBlank() },
                        ephemeralReferer = req.referer?.takeIf { it.isNotBlank() },
                        isolateFromMainAppSession = true,
                        useOutsideAppCookies = useOutsideCookies,
                    ) > 0
                }
            }.getOrDefault(false)
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = enqueued,
                errorMessage = if (enqueued) null else "Could not queue encrypted Vault download",
            )
        }

        // Regular Downloads (HIGH-01): honor all user-selected options instead of forwarding URL only.
        if (req.openFullDownloader) {
            val shareIntent = Intent(req.context, ShareActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, targetUrl)
                putExtra("TYPE", if (req.audioOnly) DownloadType.audio.name else DownloadType.video.name)
                putExtra(ShareActivity.EXTRA_CB_TITLE, req.title)
                putExtra(ShareActivity.EXTRA_CB_QUALITY, req.quality)
                putExtra(ShareActivity.EXTRA_CB_CONTAINER, req.container)
                putExtra(ShareActivity.EXTRA_CB_FORMAT_ID, req.selectedFormatId)
                putExtra(ShareActivity.EXTRA_CB_AUDIO_FORMAT_ID, req.selectedAudioFormatId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                req.context.startActivity(shareIntent)
                true
            }.getOrDefault(false)
            return CbKeyBridgeService.CbDownloadDispatchResult(
                accepted = started,
                errorMessage = if (started) null else "Could not open YTDLnis Downloader",
            )
        }

        val dlType = if (req.audioOnly) DownloadType.audio else DownloadType.video
        val chosenFormatId = req.selectedFormatId?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (req.audioOnly) "best" else if (req.quality > 0) "${req.quality}p" else "best"
        val cleanContainer = req.container?.takeUnless { it.isBlank() || it.equals("Default", ignoreCase = true) }.orEmpty()
        val fmt = Format(
            format_id = chosenFormatId,
            container = cleanContainer,
            format_note = if (!req.audioOnly && req.quality > 0) "${req.quality}p" else chosenFormatId,
            _height = if (!req.audioOnly) req.quality.takeIf { it > 0 }?.toString() else null,
        )
        val audioIds = arrayListOf<String>().apply {
            if (!req.audioOnly) {
                req.selectedAudioFormatId?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val host = CbDomainMatcher.extractHostFromUrl(req.pageUrl.ifBlank { targetUrl })
        val regularItem = DownloadItem(
            id = 0L,
            url = targetUrl,
            title = req.title.ifBlank { host.ifBlank { "Downloaded media" } },
            author = "",
            thumb = "",
            duration = "",
            type = dlType,
            format = fmt,
            container = cleanContainer.ifBlank { "Default" },
            downloadSections = "",
            allFormats = mutableListOf(),
            downloadPath = if (req.audioOnly) FileUtil.getDefaultAudioPath() else FileUtil.getDefaultVideoPath(),
            website = host,
            downloadSize = "",
            playlistTitle = "",
            audioPreferences = AudioPreferences(),
            videoPreferences = VideoPreferences(audioFormatIDs = audioIds),
            extraCommands = "",
            customFileNameTemplate = "",
            SaveThumb = false,
            status = "Queued",
            downloadStartTime = 0L,
            logID = null,
            incognito = true,
            vaultMode = false,
        )
        val queued = runCatching {
            runBlocking(Dispatchers.IO) {
                val db = DBManager.getInstance(req.context)
                val dao = db.downloadDao
                val lastOrder = dao.getLastQueueOrder()
                val insertedId = dao.insert(regularItem.copy(queueOrder = lastOrder + 1))
                if (insertedId <= 0L) return@runBlocking false
                val cookiesToPass = when (req.cookieSource) {
                    CbCookieSource.NO_COOKIES -> ""
                    CbCookieSource.TAB_COOKIES -> req.netscapeCookies.orEmpty()
                    CbCookieSource.APP_COOKIES -> {
                        CbOutsideCookieResolver.resolveForUrl(req.context, targetUrl).netscapeCookies
                    }
                }
                com.deniscerri.ytdl.idm.engine.VortexSecretStore.putYtDlpAuth(
                    insertedId,
                    com.deniscerri.ytdl.idm.engine.VortexSecretStore.EphemeralYtDlpAuth(
                        netscapeCookies = cookiesToPass,
                        userAgent = req.userAgent.orEmpty(),
                        referer = req.referer.orEmpty(),
                        cookieSource = req.cookieSource,
                    ),
                )
                com.deniscerri.ytdl.database.repository.DownloadRepository(dao)
                    .startDownloadWorker(listOf(regularItem.copy(id = insertedId)), req.context)
                true
            }
        }.getOrDefault(false)
        return CbKeyBridgeService.CbDownloadDispatchResult(
            accepted = queued,
            errorMessage = if (queued) null else "Could not queue download",
        )
    }

    /**
     * Zero-disk, RAM-only yt-dlp metadata & format fetcher for Confidential Browser.
     * Never touches Room DB, Picasso cache, or persistent yt-dlp cache.
     */
    private fun fetchMediaInfo(req: CbKeyBridgeService.CbMediaFetchRequest): CbKeyBridgeService.CbMediaFetchResult {
        val ctx = req.context
        if (isVpnKillSwitchBlocking(ctx)) {
            return CbKeyBridgeService.CbMediaFetchResult(
                ok = false,
                errorMessage = "VPN Kill-Switch active — reconnect VPN first",
            )
        }
        val url = CbUrlNormalizer.normalizeForExtraction(req.url)
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return CbKeyBridgeService.CbMediaFetchResult(ok = false, errorMessage = "Unsupported URL")
        }

        val requestId = req.requestId.ifBlank { UUID.randomUUID().toString() }
        val jobId = mediaFetchProcessId(requestId)
        val cancelFlag = AtomicBoolean(cancelledFetchIds.remove(requestId))
        activeFetches[requestId] = cancelFlag
        if (cancelFlag.get()) {
            activeFetches.remove(requestId, cancelFlag)
            return CbKeyBridgeService.CbMediaFetchResult(ok = false, errorMessage = "Fetch cancelled")
        }
        val tempDir = VaultStorage.tempDirForJob(ctx, jobId)
        try {
            val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)
            val dbManager = DBManager.getInstance(ctx)
            val ytdlpUtil = YTDLPUtil(ctx, dbManager.commandTemplateDao)

            val isYoutube = CbUrlNormalizer.isYoutubeHost(url)
            val targetHost = CbDomainMatcher.extractHostFromUrl(url)
            var usingOutsideYtSessionEngine = false
            val effectiveCookies = when (req.cookieSource) {
                CbCookieSource.NO_COOKIES -> ""
                CbCookieSource.APP_COOKIES -> {
                    val resolved = runBlocking(Dispatchers.IO) {
                        CbOutsideCookieResolver.resolveForUrl(ctx, url)
                    }
                    if (resolved.netscapeCookies.isBlank()) {
                        return CbKeyBridgeService.CbMediaFetchResult(
                            ok = false,
                            errorMessage = "No enabled outside cookies found for ${targetHost.ifBlank { "this website" }} — add or enable them in Cookie Center",
                        )
                    }
                    usingOutsideYtSessionEngine = isYoutube && resolved.fromYoutubeSessionEngine
                    resolved.netscapeCookies
                }
                CbCookieSource.TAB_COOKIES -> {
                    val hasSignedInTabYt = isYoutube &&
                        CbUrlNormalizer.hasSignedInYoutubeCookies(req.netscapeCookies)
                    if (isYoutube && !hasSignedInTabYt) {
                        // Never forward anonymous GeckoView guest cookies (`VISITOR_INFO1_LIVE`/`SOCS`)
                        // alongside an anonymous PoToken — mismatched visitor_data triggers YouTube rejections.
                        ""
                    } else {
                        req.netscapeCookies.orEmpty()
                    }
                }
            }
            val hasEffectiveSignedInYtCookies = isYoutube &&
                CbUrlNormalizer.hasSignedInYoutubeCookies(effectiveCookies)

            val request = YTDLRequest(emptyList())
                .addOption("--ignore-config")
                .addOption("--no-playlist")
                .addOption("--quiet")
                .addOption("--no-warnings")
                .addOption("-R", "1")
            if (sharedPreferences.getBoolean("no_check_certificates", false)) {
                request.addOption("--no-check-certificates")
            }

            val compatOptions = mutableListOf("manifest-filesize-approx")
            if (isYoutube) {
                compatOptions.add("no-youtube-unavailable-videos")
            }
            request.addOption("--compat-options", compatOptions.joinToString(","))

            if (sharedPreferences.getBoolean("force_ipv4", false)) {
                request.addOption("-4")
            }
            val proxy = sharedPreferences.getString("proxy", "").orEmpty().trim()
            if (proxy.isNotBlank()) {
                request.addOption("--proxy", proxy)
            }
            val socketTimeout = sharedPreferences.getString("socket_timeout", "10").orEmpty().trim()
            val effectiveTimeout = socketTimeout.takeIf { it.toDoubleOrNull()?.let { v -> v > 0.0 } == true } ?: "10"
            request.addOption("--socket-timeout", effectiveTimeout)

            // Prepare BotGuard PoToken BEFORE starting the yt-dlp extraction timer so cold WebView
            // initialization never starves extraction timeout. Never caches private video IDs in
            // main-process RAM (skipCache = true) and never mixes anonymous PoTokens with signed-in cookies.
            if (isYoutube && (!hasEffectiveSignedInYtCookies || usingOutsideYtSessionEngine)) {
                if (cancelFlag.get() || isVpnKillSwitchBlocking(ctx)) {
                    return CbKeyBridgeService.CbMediaFetchResult(ok = false, errorMessage = "Fetch cancelled")
                }
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    ytdlpUtil.prepareVaultExtractor(
                        request = request,
                        url = url,
                        allowSessionCookies = usingOutsideYtSessionEngine,
                        skipCache = true,
                        isolateFromMainAppSession = true,
                        forceSessionCookies = usingOutsideYtSessionEngine,
                    )
                }
            }
            if (cancelFlag.get()) {
                return CbKeyBridgeService.CbMediaFetchResult(ok = false, errorMessage = "Fetch cancelled")
            }
            if (isVpnKillSwitchBlocking(ctx)) {
                return CbKeyBridgeService.CbMediaFetchResult(
                    ok = false,
                    errorMessage = "VPN Kill-Switch active — reconnect VPN first",
                )
            }
            request.addCommands(listOf("--", url))

            val cbHttpHeaders = if (!isYoutube) {
                buildMap<String, String> {
                    req.userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                    req.referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
                }
            } else {
                emptyMap()
            }
            val extraPayload = mapOf<String, Any?>(
                "cb_http_headers" to cbHttpHeaders.takeIf { it.isNotEmpty() },
            )

            val startMs = SystemClock.elapsedRealtime()
            val cancelled = {
                cancelFlag.get() ||
                    isVpnKillSwitchBlocking(ctx) ||
                    SystemClock.elapsedRealtime() - startMs > FETCH_TIMEOUT_MS
            }

            return RuntimeManager.streamVault(
                request = request,
                processId = jobId,
                directory = tempDir,
                script = CB_INFO_PIPE,
                cookies = effectiveCookies,
                cancelled = cancelled,
                extraPayload = extraPayload,
            ) { input ->
                val dis = DataInputStream(BufferedInputStream(input, 8192))
                val magic = try {
                    dis.readInt()
                } catch (_: java.io.EOFException) {
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = when {
                            isVpnKillSwitchBlocking(ctx) -> "VPN Kill-Switch stopped format fetch"
                            cancelFlag.get() -> "Format fetch cancelled"
                            cancelled() -> "Format fetch timed out — tap Retry or use quick quality"
                            else -> "Could not extract formats for this page"
                        },
                    )
                }
                if (magic == 0x43424D45) { // "CBME"
                    val errLen = runCatching { dis.readInt() }.getOrDefault(0)
                    val errMsg = if (errLen in 1..MAX_ERROR_BYTES) {
                        val errBytes = ByteArray(errLen)
                        runCatching {
                            dis.readFully(errBytes)
                            String(errBytes, StandardCharsets.UTF_8)
                        }.getOrNull()
                    } else null
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = friendlyFetchError(errMsg, req.cookieSource),
                    )
                }
                if (magic != 0x43424D31) { // "CBM1"
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = "No downloadable formats found on this page",
                    )
                }
                val jsonLen = dis.readInt()
                if (jsonLen <= 0 || jsonLen > MAX_META_JSON_BYTES) {
                    return@streamVault CbKeyBridgeService.CbMediaFetchResult(
                        ok = false,
                        errorMessage = "Metadata response invalid",
                    )
                }
                val jsonBytes = ByteArray(jsonLen)
                dis.readFully(jsonBytes)
                val jsonText = String(jsonBytes, StandardCharsets.UTF_8)

                val thumbLen = dis.readInt()
                val thumbBytes = if (thumbLen in 1..MAX_THUMB_BYTES) {
                    ByteArray(thumbLen).also { dis.readFully(it) }
                } else {
                    null
                }
                CbKeyBridgeService.CbMediaFetchResult(
                    ok = true,
                    jsonMeta = jsonText,
                    thumbnailBytes = thumbBytes,
                )
            }
        } catch (t: Throwable) {
            return CbKeyBridgeService.CbMediaFetchResult(
                ok = false,
                errorMessage = when {
                    isVpnKillSwitchBlocking(ctx) -> "VPN Kill-Switch stopped format fetch"
                    cancelFlag.get() -> "Format fetch cancelled"
                    else -> friendlyFetchError(t.message, req.cookieSource)
                },
            )
        } finally {
            activeFetches.remove(requestId, cancelFlag)
            cancelledFetchIds.remove(requestId)
            VaultStorage.releaseTempDirForJob(ctx, jobId)
        }
    }

    private fun friendlyFetchError(raw: String?, cookieSource: CbCookieSource): String {
        val clean = com.deniscerri.ytdl.util.YtDlpErrorClassifier.extractCleanErrorLine(raw)
        if (clean.isEmpty()) return "No downloadable formats found on this page"
        val lower = clean.lowercase(java.util.Locale.ROOT)
        if ("read interrupted" in lower || "cancelled download" in lower || "timed out" in lower) {
            return "Format fetch timed out — tap Retry or pick a quick preset"
        }
        if ("unsupported url" in lower) {
            return "No downloadable media detected on this page"
        }
        val classified = com.deniscerri.ytdl.util.YtDlpErrorClassifier.classify(clean)
        return when (classified.category) {
            com.deniscerri.ytdl.util.YtDlpErrorCategory.BOT_CHECK_COOKIES ->
                if (cookieSource == CbCookieSource.APP_COOKIES) {
                    "Bot detection — outside cookies may be expired (refresh in Cookie Center)"
                } else {
                    "Bot detection — cookies required"
                }
            com.deniscerri.ytdl.util.YtDlpErrorCategory.LOGIN_REQUIRED ->
                if (cookieSource == CbCookieSource.APP_COOKIES) {
                    "Sign-in required — outside cookies may be expired (refresh in Cookie Center)"
                } else {
                    "Sign-in / cookies required"
                }
            com.deniscerri.ytdl.util.YtDlpErrorCategory.UNAVAILABLE ->
                "This video is unavailable or geo-restricted"
            else -> clean.take(140)
        }
    }

    /**
     * Zero-disk, RAM-only HLS/DASH manifest fetcher invoked on-demand from `:cb` when a captured
     * manifest was not inline-teed by the WebExtension. Enforces VPN Kill-Switch, `.cache(null)`,
     * manual cross-host redirect header stripping, and a hard `2 MiB` body cap.
     */
    private fun probeManifest(req: CbKeyBridgeService.CbManifestProbeRequest): CbKeyBridgeService.CbManifestProbeResult {
        val ctx = req.context
        if (isVpnKillSwitchBlocking(ctx)) {
            return CbKeyBridgeService.CbManifestProbeResult(
                ok = false,
                errorMessage = "VPN Kill-Switch active — reconnect VPN first",
            )
        }
        val parsedUrl = VortexHeaderSanitizer.parseAllowedHttpUrl(req.url)
            ?: return CbKeyBridgeService.CbManifestProbeResult(
                ok = false,
                errorMessage = "Unsupported manifest URL",
            )

        val requestId = req.requestId.ifBlank { UUID.randomUUID().toString() }
        val cancelFlag = AtomicBoolean(cancelledProbeIds.remove(requestId))
        activeManifestProbes[requestId] = cancelFlag
        if (cancelFlag.get()) {
            activeManifestProbes.remove(requestId, cancelFlag)
            return CbKeyBridgeService.CbManifestProbeResult(ok = false, errorMessage = "Probe cancelled")
        }

        try {
            val rawHeaders = parseHeadersJson(req.headersJson)
            val safeHeaders = VortexHeaderSanitizer.sanitizeHeaders(rawHeaders)
            val effectiveNetscape = when (req.cookieSource) {
                CbCookieSource.NO_COOKIES -> null
                CbCookieSource.APP_COOKIES -> {
                    val resolved = runBlocking(Dispatchers.IO) {
                        CbOutsideCookieResolver.resolveForUrl(ctx, parsedUrl.toString())
                    }
                    resolved.netscapeCookies.takeIf { it.isNotBlank() }
                }
                CbCookieSource.TAB_COOKIES -> req.netscapeCookies?.takeIf { it.isNotBlank() }
            }
            val effectiveCookieHeader = when (req.cookieSource) {
                CbCookieSource.NO_COOKIES -> ""
                CbCookieSource.APP_COOKIES -> VortexHeaderSanitizer.netscapeToCookieHeader(
                    effectiveNetscape,
                    parsedUrl.toString(),
                )
                CbCookieSource.TAB_COOKIES -> VortexHeaderSanitizer.resolveCookieHeaderForUrl(
                    targetUrl = parsedUrl.toString(),
                    originalUrl = parsedUrl.toString(),
                    explicitCookieHeader = req.cookieHeader,
                    netscapeCookies = effectiveNetscape,
                )
            }

            val reqBuilder = Request.Builder().url(parsedUrl)
            for ((name, value) in safeHeaders) {
                reqBuilder.header(name, value)
            }
            if (effectiveCookieHeader.isNotEmpty()) {
                reqBuilder.header("Cookie", effectiveCookieHeader)
            }

            val client = VortexHttpClientFactory.createProbeClient(ctx)
            val response = VortexHeaderSanitizer.executeWithSafeRedirects(
                client = client,
                initialRequest = reqBuilder.build(),
                isVpnBlocked = { cancelFlag.get() || isVpnKillSwitchBlocking(ctx) },
                netscapeCookies = effectiveNetscape,
            )
            response.use { resp ->
                if (!resp.isSuccessful) {
                    return CbKeyBridgeService.CbManifestProbeResult(
                        ok = false,
                        finalUrl = resp.request.url.toString(),
                        errorMessage = "HTTP ${resp.code}",
                    )
                }
                val body = resp.body
                val contentLength = body.contentLength()
                if (contentLength > MAX_MANIFEST_PROBE_BYTES) {
                    return CbKeyBridgeService.CbManifestProbeResult(
                        ok = false,
                        finalUrl = resp.request.url.toString(),
                        errorMessage = "Manifest exceeds 2 MiB limit",
                    )
                }
                val buf = ByteArray(8192)
                val baos = ByteArrayOutputStream()
                var total = 0
                try {
                    body.byteStream().use { input ->
                        while (true) {
                            if (cancelFlag.get() || isVpnKillSwitchBlocking(ctx)) {
                                return CbKeyBridgeService.CbManifestProbeResult(
                                    ok = false,
                                    errorMessage = "Probe cancelled",
                                )
                            }
                            val n = input.read(buf)
                            if (n < 0) break
                            if (total + n > MAX_MANIFEST_PROBE_BYTES) {
                                return CbKeyBridgeService.CbManifestProbeResult(
                                    ok = false,
                                    errorMessage = "Manifest exceeds 2 MiB limit",
                                )
                            }
                            baos.write(buf, 0, n)
                            total += n
                        }
                    }
                    val text = String(baos.toByteArray(), StandardCharsets.UTF_8)
                    return CbKeyBridgeService.CbManifestProbeResult(
                        ok = true,
                        body = text,
                        finalUrl = resp.request.url.toString(),
                        contentType = resp.header("Content-Type").orEmpty(),
                    )
                } finally {
                    buf.fill(0)
                }
            }
        } catch (t: Throwable) {
            return CbKeyBridgeService.CbManifestProbeResult(
                ok = false,
                errorMessage = when {
                    isVpnKillSwitchBlocking(ctx) -> "VPN Kill-Switch stopped manifest probe"
                    cancelFlag.get() -> "Probe cancelled"
                    else -> t.message ?: "Manifest probe failed"
                },
            )
        } finally {
            activeManifestProbes.remove(requestId, cancelFlag)
            cancelledProbeIds.remove(requestId)
        }
    }

    private fun parseHeadersJson(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            buildMap<String, String> {
                for ((k, v) in obj.entrySet()) {
                    if (v != null && !v.isJsonNull) {
                        put(k, v.asString)
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private const val FETCH_TIMEOUT_MS = 45_000L
    private const val MAX_META_JSON_BYTES = 256 * 1024
    private const val MAX_THUMB_BYTES = 262_144
    private const val MAX_ERROR_BYTES = 1024
    private const val MAX_MANIFEST_PROBE_BYTES = 2 * 1024 * 1024

    private val CB_INFO_PIPE = """
        import io, json, re, struct, sys
        sys.path.insert(0, sys.argv[1])
        import yt_dlp

        def emit_error(msg):
            clean = re.sub(r'\x1b\[[0-9;]*m', '', str(msg or ''))
            clean = ' '.join(clean.split()).replace('ERROR:', '').strip()
            err_bytes = clean.encode('utf-8', errors='replace')[:240]
            sys.stdout.buffer.write(struct.pack('>4sI', b'CBME', len(err_bytes)))
            if err_bytes:
                sys.stdout.buffer.write(err_bytes)
            sys.stdout.buffer.flush()

        def codec_family(raw, is_audio=False):
            c = (raw or '').strip().lower()
            if not c or c == 'none':
                return ''
            if is_audio:
                if 'opus' in c:
                    return 'OPUS'
                if 'mp4a' in c or 'aac' in c:
                    return 'AAC'
                if 'mp3' in c:
                    return 'MP3'
                if 'vorbis' in c:
                    return 'VORBIS'
                return c.split('.')[0].upper()[:8]
            if c.startswith(('av01', 'av1')):
                return 'AV1'
            if c.startswith(('vp09', 'vp9')):
                return 'VP9'
            if c.startswith(('avc1', 'h264')):
                return 'H.264'
            if c.startswith(('hev1', 'hvc1', 'hevc', 'h265')):
                return 'HEVC'
            return c.split('.')[0].upper()[:8]

        def is_usable_format(f):
            url = f.get('url') or ''
            if f.get('has_drm') or not url.startswith(('http://', 'https://')):
                return False
            ext = (f.get('ext') or '').lower()
            if ext in ('mhtml', 'jpg', 'jpeg', 'png', 'webp', 'vtt', 'srv1', 'srv2', 'srv3'):
                return False
            proto = (f.get('protocol') or '').lower()
            if proto in ('http', 'https', 'm3u8', 'm3u8_native'):
                if f.get('hls_aes') or f.get('extra_param_to_segment_url') or f.get('extra_param_to_key_url'):
                    return False
                return True
            if proto == 'http_dash_segments':
                manifest = f.get('manifest_url') or ''
                return manifest.startswith(('http://', 'https://')) and url == manifest
            return False

        payload = json.load(sys.stdin)
        _, _, urls, opts = yt_dlp.parse_options(payload['args'])
        if len(urls) != 1:
            emit_error('Unsupported URL')
            raise SystemExit(0)
        if payload.get('cookies'):
            opts['cookiefile'] = io.StringIO(payload['cookies'])
        cb_hdrs = payload.get('cb_http_headers')
        if isinstance(cb_hdrs, dict) and cb_hdrs:
            hdrs = dict(opts.get('http_headers') or {})
            hdrs.update(cb_hdrs)
            opts['http_headers'] = hdrs
        opts.update(
            ignoreerrors=False,
            logtostderr=True, cachedir=False, allow_playlist_files=False,
            check_formats=None, writesubtitles=False, writeautomaticsub=False,
            writethumbnail=False, write_all_thumbnails=False, writeinfojson=False,
            writedescription=False, writeannotations=False, writelink=False,
        )

        with yt_dlp.YoutubeDL(opts) as ydl:
            try:
                info = ydl.extract_info(urls[0], download=False)
            except Exception as exc:
                emit_error(str(exc))
                raise SystemExit(0)

            if not info:
                emit_error('No downloadable media found on this page')
                raise SystemExit(0)

            if info.get('_type') == 'playlist' and info.get('entries'):
                first_entry = next((e for e in info['entries'] if e), None)
                if first_entry:
                    info = first_entry

            raw_formats = info.get('formats') or ([info] if info.get('url') else [])
            duration = int(info.get('duration') or 0)

            best_video = {}
            best_audio = {}
            video_exts = ('mp4', 'mkv', 'webm', 'mov', 'm4v', 'flv', 'ts', 'm3u8', '3gp')
            for f in raw_formats:
                if not is_usable_format(f):
                    continue
                fid = str(f.get('format_id') or '').strip()
                if not fid:
                    continue
                vcodec = f.get('vcodec') or 'none'
                acodec = f.get('acodec') or 'none'
                height = int(f.get('height') or 0)
                fps = int(round(f.get('fps') or 0))
                tbr = float(f.get('tbr') or f.get('vbr') or f.get('abr') or 0.0)
                fsize = int(f.get('filesize') or f.get('filesize_approx') or 0)
                if fsize <= 0 and duration > 0 and tbr > 0:
                    fsize = int((tbr * 1000.0 / 8.0) * duration)
                ext = str(f.get('ext') or '')
                ext_lower = ext.lower()
                proto = (f.get('protocol') or '').lower()
                if proto in ('m3u8', 'm3u8_native'):
                    proto_label = 'HLS'
                elif proto == 'http_dash_segments':
                    proto_label = 'DASH'
                else:
                    proto_label = ''

                is_unknown_video = (vcodec == 'none' and acodec == 'none' and (height >= 144 or ext_lower in video_exts))
                if (vcodec != 'none' and height >= 144) or is_unknown_video:
                    cfam = codec_family(vcodec, is_audio=False)
                    has_audio = acodec != 'none' or is_unknown_video
                    # ASTRA-3: Keep high-FPS (>=50) and standard-FPS (<=49) as separate tiers so
                    # 1080p30 is never silently hidden behind 1080p60 on mid-range hardware.
                    fps_tier = 1 if fps >= 50 else 0
                    key = (height, fps_tier, cfam, proto_label, ext_lower, fid if height < 144 else '')
                    score = (1 if fsize > 0 else 0, tbr, 1 if has_audio else 0, fps)
                    prev = best_video.get(key)
                    if prev is None or score > prev[0]:
                        if height >= 144:
                            label = f"{height}p{fps}" if fps >= 50 else f"{height}p"
                        else:
                            label = str(f.get('format_note') or ext.upper() or 'Video').strip()[:20]
                        best_video[key] = (score, {
                            'formatId': fid,
                            'label': label,
                            'height': height,
                            'fps': fps,
                            'codecLabel': cfam,
                            'ext': ext,
                            'filesizeBytes': fsize,
                            'isAudioOnly': False,
                            'hasAudio': has_audio,
                            'tbrKbps': round(tbr, 1),
                            'protocolLabel': proto_label,
                        })
                elif vcodec == 'none' and acodec != 'none':
                    afam = codec_family(acodec, is_audio=True)
                    abr = float(f.get('abr') or tbr or 0.0)
                    akey = (afam or ext_lower, proto_label)
                    prev = best_audio.get(akey)
                    if prev is None or abr > prev[0]:
                        kbps_txt = f" {int(round(abr))}k" if abr > 0 else ""
                        title_fam = afam or ext.upper() or 'Audio'
                        best_audio[akey] = (abr, {
                            'formatId': fid,
                            'label': f"{title_fam}{kbps_txt}",
                            'height': 0,
                            'fps': 0,
                            'codecLabel': afam,
                            'ext': ext,
                            'filesizeBytes': fsize,
                            'isAudioOnly': True,
                            'hasAudio': True,
                            'tbrKbps': round(abr, 1),
                            'protocolLabel': proto_label,
                        })

            # BUG-03 (refined per Astra): Never blindly drop unknown-codec formats; only suppress
            # an unknown-codec twin when a known-codec entry ALREADY exists for the exact same
            # (height, fps_tier, protocolLabel, ext). Distinct protocols (e.g. Direct vs HLS) stay
            # visible with clear protocol labels.
            known_video_buckets = set()
            for v_entry in best_video.values():
                v = v_entry[1]
                if v['codecLabel'] and v['height'] >= 144:
                    known_video_buckets.add((
                        v['height'],
                        1 if v['fps'] >= 50 else 0,
                        v['protocolLabel'],
                        v['ext'].lower(),
                    ))

            codec_rank = {'H.264': 3, 'VP9': 2, 'AV1': 1, 'HEVC': 1}
            video_list = []
            for v_entry in best_video.values():
                v = v_entry[1]
                if not v['codecLabel'] and v['height'] >= 144:
                    bucket = (v['height'], 1 if v['fps'] >= 50 else 0, v['protocolLabel'], v['ext'].lower())
                    if bucket in known_video_buckets:
                        continue
                video_list.append(v)
            video_list.sort(key=lambda x: (x['height'], x['fps'], codec_rank.get(x['codecLabel'], 0), 1 if x['filesizeBytes'] > 0 else 0, x['tbrKbps']), reverse=True)
            audio_list = [a[1] for a in best_audio.values()]
            audio_list.sort(key=lambda x: x['tbrKbps'], reverse=True)

            if not video_list and not audio_list:
                emit_error('No downloadable formats found on this page')
                raise SystemExit(0)

            out_obj = {
                'title': str(info.get('title') or ''),
                'uploader': str(info.get('uploader') or info.get('channel') or ''),
                'durationSec': duration,
                'formats': video_list[:16] + audio_list[:4],
            }
            json_bytes = json.dumps(out_obj, ensure_ascii=False).encode('utf-8')

            thumb_bytes = b''
            thumb_url = info.get('thumbnail') or ''
            if isinstance(thumb_url, str) and thumb_url.startswith(('http://', 'https://')):
                try:
                    req_cls = getattr(getattr(yt_dlp, 'networking', None), 'Request', None)
                    t_req = req_cls(thumb_url) if req_cls is not None else thumb_url
                    with ydl.urlopen(t_req) as resp:
                        raw = resp.read(262145)
                        if raw and len(raw) <= 262144:
                            thumb_bytes = raw
                except Exception:
                    thumb_bytes = b''

            sys.stdout.buffer.write(struct.pack('>4sI', b'CBM1', len(json_bytes)))
            sys.stdout.buffer.write(json_bytes)
            sys.stdout.buffer.write(struct.pack('>I', len(thumb_bytes)))
            if thumb_bytes:
                sys.stdout.buffer.write(thumb_bytes)
            sys.stdout.buffer.flush()
    """.trimIndent()
}
