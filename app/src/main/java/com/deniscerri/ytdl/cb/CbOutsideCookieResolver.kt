package com.deniscerri.ytdl.cb

import android.content.Context
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.auth.YouTubeSessionEngine
import com.deniscerri.ytdl.core.SessionOrchestrator
import com.deniscerri.ytdl.database.DBManager

data class CbResolvedOutsideCookies(
    val netscapeCookies: String,
    val fromYoutubeSessionEngine: Boolean,
)

/**
 * Main-process resolver that extracts ONLY the cookies matching the target website from the
 * main app's Cookie Center (live [YouTubeSessionEngine] for YouTube URLs + enabled Room cookie
 * rows filtered strictly through [CbOutsideCookieFilter]).
 *
 * Never writes any cookie file to disk and never forwards cookies belonging to other websites.
 */
object CbOutsideCookieResolver {

    suspend fun resolveForUrl(context: Context, rawUrl: String): CbResolvedOutsideCookies {
        val appCtx = context.applicationContext
        val targetUrl = CbUrlNormalizer.normalizeForExtraction(rawUrl)
        val isYoutube = CbUrlNormalizer.isYoutubeHost(targetUrl)
        val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)

        val chunks = ArrayList<String>(2)
        var fromYoutubeEngine = false

        // 1. Live persistent YouTube WebView session (ONLY for YouTube URLs, never other sites).
        if (isYoutube &&
            prefs.getBoolean(YouTubeSessionEngine.PREF_YOUTUBE_ACCOUNT_COOKIES, false) &&
            YouTubeSessionEngine.hasValidSession()
        ) {
            runCatching { SessionOrchestrator.checkAndHealYoutubeSessionIfNeeded(appCtx) }
            val liveRaw = runCatching { YouTubeSessionEngine.buildNetscapeCookies() }.getOrDefault("")
            val liveFiltered = CbOutsideCookieFilter.filterForUrl(liveRaw, targetUrl)
            if (liveFiltered.isNotBlank()) {
                chunks.add(liveFiltered)
                fromYoutubeEngine = true
            }
        }

        // 2. Enabled Cookie Center database entries — strictly filtered per Netscape line to targetUrl.
        val enabledRows = runCatching {
            DBManager.getInstance(appCtx).cookieDao.getAllEnabledCookies()
        }.getOrDefault(emptyList())
        if (enabledRows.isNotEmpty()) {
            val rawRows = enabledRows.joinToString("\n") { it.content.trim() }
            val rowsFiltered = CbOutsideCookieFilter.filterForUrl(rawRows, targetUrl)
            if (rowsFiltered.isNotBlank()) {
                chunks.add(rowsFiltered)
            }
        }

        if (chunks.isEmpty()) {
            return CbResolvedOutsideCookies(netscapeCookies = "", fromYoutubeSessionEngine = false)
        }

        // Final combined pass deduplicates (domain, path, name) while keeping live session entries first.
        val merged = CbOutsideCookieFilter.filterForUrl(chunks.joinToString("\n"), targetUrl)
        return CbResolvedOutsideCookies(
            netscapeCookies = merged,
            fromYoutubeSessionEngine = fromYoutubeEngine && merged.isNotBlank(),
        )
    }
}
