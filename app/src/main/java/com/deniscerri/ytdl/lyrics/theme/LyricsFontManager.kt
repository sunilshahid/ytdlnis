package com.deniscerri.ytdl.lyrics.theme

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.compose.ui.text.font.FontFamily
import androidx.core.provider.FontRequest
import androidx.core.provider.FontsContractCompat
import com.deniscerri.ytdl.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Resolves built-in system fonts and curated on-demand downloadable Google Fonts with a 3-tier
 * pipeline:
 * 1. Persistent local disk cache (`filesDir/lyrics_fonts/<id>.ttf`) — instant offline load.
 * 2. Google Play Services Downloadable Fonts ([FontsContractCompat]) using real AOSP GMS certs.
 * 3. Direct Google Fonts CSS2 -> TTF fallback via OkHttp, cached atomically to disk so fonts work
 *    reliably even on older Android 9 GMS catalogs or de-Googled / MicroG devices.
 */
object LyricsFontManager {
    private val cache = ConcurrentHashMap<String, Typeface>()
    private val fontFamilyCache = ConcurrentHashMap<String, FontFamily>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val workerThread by lazy {
        HandlerThread("LyricsFontFetcher").apply { start() }
    }
    private val workerHandler by lazy { Handler(workerThread.looper) }
    private val diskAndHttpPool by lazy { Executors.newFixedThreadPool(3) }
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val ttfUrlRegex = Regex("""url\((https://[^)\s]+\.(?:ttf|otf))\)""", RegexOption.IGNORE_CASE)
    private const val DALVIK_UA = "Dalvik/2.1.0 (Linux; U; Android 9; Mobile)"

    fun isBuiltIn(fontId: String): Boolean =
        fontId == "system_sans" || fontId == "system_serif" || fontId == "system_mono"

    fun isLoaded(fontId: String): Boolean = isBuiltIn(fontId) || cache.containsKey(fontId)

    fun isLoading(fontId: String): Boolean = inFlight.contains(fontId)

    fun isFailed(fontId: String): Boolean = failed.contains(fontId) && !cache.containsKey(fontId)

    /** Pre-fetches a batch of Google Fonts (retrying previously failed entries when re-opened). */
    fun prefetch(context: Context, fontIds: Collection<String>) {
        val appContext = context.applicationContext
        for (id in fontIds) {
            if (isLoaded(id) || isLoading(id)) continue
            val option = LyricsThemeCatalog.FONTS.firstOrNull { it.id == id } ?: continue
            if (option.googleQuery.isNullOrBlank()) continue
            failed.remove(id)
            requestAsync(appContext, option)
        }
    }

    /** Retries a single font explicitly (e.g. user tapped an Offline row after reconnecting). */
    fun retry(context: Context, fontId: String) {
        if (isLoaded(fontId) || isLoading(fontId)) return
        val option = LyricsThemeCatalog.FONTS.firstOrNull { it.id == fontId } ?: return
        if (option.googleQuery.isNullOrBlank()) return
        failed.remove(fontId)
        requestAsync(context.applicationContext, option)
    }

    fun resolveBaseTypeface(context: Context, fontId: String): Typeface {
        val option = LyricsThemeCatalog.FONTS.firstOrNull { it.id == fontId }
        return when (option?.id) {
            null, "system_sans" -> Typeface.SANS_SERIF
            "system_serif" -> Typeface.SERIF
            "system_mono" -> Typeface.MONOSPACE
            else -> {
                cache[option.id]?.let { return it }
                if (!failed.contains(option.id)) {
                    requestAsync(context.applicationContext, option)
                }
                Typeface.SANS_SERIF
            }
        }
    }

    fun resolveWeightedTypeface(context: Context, fontId: String, weight: Int): Typeface {
        val base = resolveBaseTypeface(context, fontId)
        val clampedWeight = weight.coerceIn(100, 900)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, clampedWeight, false)
        } else {
            val style = if (clampedWeight >= 600) Typeface.BOLD else Typeface.NORMAL
            Typeface.create(base, style)
        }
    }

    fun resolveComposeFontFamily(context: Context, fontId: String, weight: Int = 500): FontFamily {
        val option = LyricsThemeCatalog.FONTS.firstOrNull { it.id == fontId }
        return when (option?.id) {
            null, "system_sans" -> FontFamily.SansSerif
            "system_serif" -> FontFamily.Serif
            "system_mono" -> FontFamily.Monospace
            else -> {
                val clampedWeight = weight.coerceIn(100, 900)
                val cacheKey = "${option.id}_$clampedWeight"
                if (cache.containsKey(option.id)) {
                    fontFamilyCache[cacheKey]?.let { return it }
                    val tf = resolveWeightedTypeface(context, fontId, clampedWeight)
                    return FontFamily(tf).also { fontFamilyCache[cacheKey] = it }
                }
                // Trigger async download if not already in flight or failed; return fallback until ready
                if (!failed.contains(option.id)) {
                    requestAsync(context.applicationContext, option)
                }
                FontFamily.SansSerif
            }
        }
    }

    private fun fontCacheFile(appContext: Context, fontId: String): File {
        val dir = File(appContext.filesDir, "lyrics_fonts")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$fontId.ttf")
    }

    private fun markLoaded(fontId: String, typeface: Typeface) {
        cache[fontId] = typeface
        failed.remove(fontId)
        inFlight.remove(fontId)
        _revision.update { it + 1 }
    }

    private fun markFailed(fontId: String) {
        inFlight.remove(fontId)
        failed.add(fontId)
        _revision.update { it + 1 }
    }

    private fun requestAsync(appContext: Context, option: LyricsFontOption) {
        val query = option.googleQuery ?: return
        if (!inFlight.add(option.id)) return
        _revision.update { it + 1 }

        // Tier 1: check persistent local disk cache off the main thread before hitting GMS/network
        diskAndHttpPool.execute {
            val cachedFile = fontCacheFile(appContext, option.id)
            if (cachedFile.isFile && cachedFile.length() > 1024L) {
                val loaded = runCatching { Typeface.createFromFile(cachedFile) }.getOrNull()
                if (loaded != null) {
                    markLoaded(option.id, loaded)
                    return@execute
                } else {
                    cachedFile.delete()
                }
            }

            // Tier 2: Google Play Services Downloadable Fonts
            val request = FontRequest(
                "com.google.android.gms.fonts",
                "com.google.android.gms",
                query,
                R.array.com_google_android_gms_fonts_certs
            )
            val gmsDispatched = runCatching {
                @Suppress("DEPRECATION")
                FontsContractCompat.requestFont(
                    appContext,
                    request,
                    object : FontsContractCompat.FontRequestCallback() {
                        override fun onTypefaceRetrieved(typeface: Typeface) {
                            markLoaded(option.id, typeface)
                        }

                        override fun onTypefaceRequestFailed(reason: Int) {
                            // Tier 3: direct Google Fonts CSS2 -> TTF fallback
                            downloadDirectFallback(appContext, option)
                        }
                    },
                    workerHandler
                )
            }.isSuccess

            if (!gmsDispatched) {
                downloadDirectFallback(appContext, option)
            }
        }
    }

    private fun downloadDirectFallback(appContext: Context, option: LyricsFontOption) {
        diskAndHttpPool.execute {
            val loaded = runCatching { fetchAndCacheFromGoogleFonts(appContext, option) }.getOrNull()
            if (loaded != null) {
                markLoaded(option.id, loaded)
            } else {
                markFailed(option.id)
            }
        }
    }

    private fun fetchAndCacheFromGoogleFonts(appContext: Context, option: LyricsFontOption): Typeface? {
        val (familyName, preferredWeight) = parseGoogleQuery(option.googleQuery, option.displayName)
        val encodedFamily = URLEncoder.encode(familyName, "UTF-8")
        val candidateCssUrls = buildList {
            if (preferredWeight != null && preferredWeight != 400) {
                add("https://fonts.googleapis.com/css2?family=$encodedFamily:wght@$preferredWeight&display=swap")
            }
            add("https://fonts.googleapis.com/css2?family=$encodedFamily&display=swap")
        }

        var ttfUrl: String? = null
        for (cssUrl in candidateCssUrls) {
            val cssReq = Request.Builder()
                .url(cssUrl)
                .header("User-Agent", DALVIK_UA)
                .build()
            val cssBody = httpClient.newCall(cssReq).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body.string()
            } ?: continue
            val match = ttfUrlRegex.find(cssBody)
            if (match != null) {
                ttfUrl = match.groupValues[1]
                break
            }
        }
        val resolvedTtfUrl = ttfUrl ?: return null

        val targetFile = fontCacheFile(appContext, option.id)
        val tmpFile = File(targetFile.parentFile, "${option.id}.ttf.part")
        val fontReq = Request.Builder()
            .url(resolvedTtfUrl)
            .header("User-Agent", DALVIK_UA)
            .build()
        httpClient.newCall(fontReq).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body.bytes()
            if (bytes.size < 1024) return null
            tmpFile.writeBytes(bytes)
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }
        return Typeface.createFromFile(targetFile)
    }

    private fun parseGoogleQuery(googleQuery: String?, fallbackName: String): Pair<String, Int?> {
        if (googleQuery.isNullOrBlank()) return fallbackName to null
        var name: String? = null
        var weight: Int? = null
        googleQuery.split('&').forEach { part ->
            val kv = part.split('=', limit = 2)
            if (kv.size == 2) {
                when (kv[0].trim()) {
                    "name" -> name = kv[1].trim()
                    "weight" -> weight = kv[1].trim().toIntOrNull()
                }
            }
        }
        return (name?.takeIf { it.isNotBlank() } ?: fallbackName) to weight
    }
}
