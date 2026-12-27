package com.deniscerri.ytdl.cb

import android.content.Intent
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.AudioPreferences
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.VideoPreferences
import com.deniscerri.ytdl.receiver.ShareActivity
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.download.VaultDownloadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Main-process download dispatcher receiving RAM-only download requests from `:cb` over
 * [CbKeyBridgeService].
 *
 * - Private Vault requests go straight to [VaultDownloadQueue.enqueue] with RAM-only Netscape
 *   cookies and HTTP headers — NEVER touching Room `downloads` DB or writing a plaintext `cookies.txt`.
 * - Regular Downloads hand off cleanly to YTDLnis's standard download flow (`ShareActivity`).
 */
object CbDownloadDispatcher {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun register() {
        CbKeyBridgeService.downloadDispatchHandler = { req ->
            dispatch(req)
        }
    }

    private fun dispatch(req: CbKeyBridgeService.CbDownloadDispatchRequest): Boolean {
        val targetUrl = req.directStreamUrl?.takeIf { it.startsWith("http") } ?: req.pageUrl.trim()
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            return false
        }

        if (req.destinationVault) {
            val qualityId = if (req.quality > 0) "${req.quality}p" else "best"
            val fmt = Format(
                format_id = qualityId,
                container = req.container?.takeUnless { it.equals("Default", ignoreCase = true) }.orEmpty(),
                format_note = if (req.quality > 0) "${req.quality}p" else "best",
                _height = req.quality.takeIf { it > 0 }?.toString(),
            )
            val host = CbDomainMatcher.extractHostFromUrl(req.pageUrl.ifBlank { targetUrl })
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
                videoPreferences = VideoPreferences(),
                extraCommands = "",
                customFileNameTemplate = "",
                SaveThumb = false,
                status = "Queued",
                downloadStartTime = 0L,
                logID = null,
                incognito = true,
                vaultMode = true,
            )
            scope.launch {
                VaultDownloadQueue.enqueue(
                    context = req.context,
                    rawItems = listOf(item),
                    forceUseCookies = false,
                    ephemeralNetscapeCookies = req.netscapeCookies?.takeIf { it.isNotBlank() },
                    ephemeralUserAgent = req.userAgent?.takeIf { it.isNotBlank() },
                    ephemeralReferer = req.referer?.takeIf { it.isNotBlank() },
                )
            }
            return true
        }

        // Regular Downloads: open YTDLnis's standard ShareActivity bottom sheet cleanly.
        val shareIntent = Intent(req.context, ShareActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, targetUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            req.context.startActivity(shareIntent)
            true
        }.getOrDefault(false)
    }
}
