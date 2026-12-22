package com.deniscerri.ytdl.util.extractors.newpipe

import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.auth.YouTubeSessionEngine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.File
import java.util.concurrent.TimeUnit

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

class NewPipeDownloaderImpl(builder: OkHttpClient.Builder) : Downloader() {
    private var client: OkHttpClient = builder.readTimeout(30, TimeUnit.SECONDS).build()

    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        var requestBody: RequestBody? = null
        if (dataToSend != null) {
            requestBody = okhttp3.RequestBody.Companion.run { dataToSend.toRequestBody(null) }
        }

        val requestBuilder: okhttp3.Request.Builder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody).url(url)
            .addHeader("User-Agent", USER_AGENT)

        for ((headerName, headerValueList) in headers) {
            if (headerValueList.size > 1) {
                requestBuilder.removeHeader(headerName)
                for (headerValue in headerValueList) {
                    requestBuilder.addHeader(headerName, headerValue)
                }
            } else if (headerValueList.size == 1) {
                requestBuilder.header(headerName, headerValueList[0])
            }
        }

        val host = request.url().toHttpUrlOrNull()?.host?.lowercase().orEmpty()
        if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            val origin = if (host == "music.youtube.com") {
                YouTubeSessionEngine.YOUTUBE_MUSIC_URL
            } else {
                YouTubeSessionEngine.YOUTUBE_DESKTOP_URL
            }
            val cookies = getYoutubeCookies(origin)
            if (cookies.isNotEmpty()) {
                val existing = headers.entries
                    .firstOrNull { it.key.equals("Cookie", true) }?.value.orEmpty()
                    .flatMap { it.split(";") }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !cookies.containsKey(it.substringBefore("=")) }
                val merged = existing + cookies.map { "${it.key}=${it.value}" }
                requestBuilder.header("Cookie", merged.joinToString("; "))

                if (request.url().contains("/youtubei/")) {
                    YouTubeSessionEngine.buildSapisidAuthHeader(cookies, origin)?.let { auth ->
                        requestBuilder.header("Authorization", auth)
                        requestBuilder.header("X-Goog-AuthUser", YouTubeSessionEngine.getCachedSessionAuthUser(App.instance))
                        YouTubeSessionEngine.getCachedSessionPageId(App.instance)?.let { pageId ->
                            requestBuilder.header("X-Goog-PageId", pageId)
                        }
                        requestBuilder.header("X-Origin", origin)
                        requestBuilder.header("Origin", origin)
                    }
                }
            } else {
                // Unauthenticated request: send EU consent bypass cookie without any user identity.
                val existing = headers.entries
                    .firstOrNull { it.key.equals("Cookie", true) }?.value.orEmpty()
                    .flatMap { it.split(";") }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("SOCS=") }
                val merged = existing + "SOCS=CAI"
                requestBuilder.header("Cookie", merged.joinToString("; "))
            }
        }

        val response: okhttp3.Response = client.newCall(requestBuilder.build()).execute()

        if (response.code == 429) {
            response.close()
            throw ReCaptchaException("reCaptcha Challenge requested", url)
        }

        val body = response.body
        val responseBodyToReturn = body.string()
        val latestUrl = response.request.url.toString()
        return Response(
            response.code, response.message, response.headers.toMultimap(),
            responseBodyToReturn, latestUrl
        )
    }

    private var cachedCookies: Map<String, String> = emptyMap()
    private var cachedStamp = -1L

    private fun getYoutubeCookies(originUrl: String): Map<String, String> {
        val prefs = PreferenceManager.getDefaultSharedPreferences(App.instance)
        if (prefs.getBoolean("incognito", false)) return emptyMap()
        val cookiesEnabled = prefs.getBoolean(YouTubeSessionEngine.PREF_USE_COOKIES, false) ||
            prefs.getBoolean(YouTubeSessionEngine.PREF_YOUTUBE_ACCOUNT_COOKIES, false)
        if (!cookiesEnabled) return emptyMap()

        if (YouTubeSessionEngine.hasValidSession()) {
            val live = YouTubeSessionEngine.getYoutubeCookieMap(originUrl)
            if (live.isNotEmpty()) return live
        }

        val file = File(App.instance.cacheDir, "cookies.txt")
        if (!file.exists()) {
            cachedStamp = -1L
            cachedCookies = emptyMap()
            return cachedCookies
        }
        val stamp = file.lastModified() xor file.length()
        if (stamp != cachedStamp) {
            cachedCookies = extractCookies(file, targetDomains = listOf("youtube.com"))
            cachedStamp = stamp
        }
        return cachedCookies
    }

    fun extractCookies(file: File, targetDomains: List<String> = listOf("youtube.com")): Map<String, String> {
        if (!file.exists()) return emptyMap()

        return file.useLines { lines ->
            lines
                .map { it.trim() }
                // HttpOnly cookies are exported as "#HttpOnly_<domain>", keep them
                .map { it.removePrefix("#HttpOnly_") }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { it.split("\t") }
                .filter { it.size >= 7 }
                .filter { columns ->
                    val domain = columns[0].lowercase().trimStart('.')
                    targetDomains.any { domain == it || domain.endsWith(".$it") }
                }
                .associate { it[5] to it[6] }
        }
    }
}