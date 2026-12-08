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
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves built-in system fonts and 30+ curated on-demand downloadable Google Fonts via
 * [FontsContractCompat] without needing external Compose google-fonts dependencies in offline
 * Gradle builds.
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

    fun resolveBaseTypeface(context: Context, fontId: String): Typeface {
        val option = LyricsThemeCatalog.FONTS.firstOrNull { it.id == fontId }
        return when (option?.id) {
            null, "system_sans" -> Typeface.SANS_SERIF
            "system_serif" -> Typeface.SERIF
            "system_mono" -> Typeface.MONOSPACE
            else -> {
                cache[option.id]?.let { return it }
                if (!failed.contains(option.id)) {
                    requestAsync(context, option)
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
                val rev = _revision.value
                val clampedWeight = weight.coerceIn(100, 900)
                val key = "${option.id}_${clampedWeight}_$rev"
                fontFamilyCache[key]?.let { return it }
                val tf = resolveWeightedTypeface(context, fontId, clampedWeight)
                val family = FontFamily(tf)
                if (cache.containsKey(option.id)) {
                    fontFamilyCache[key] = family
                }
                family
            }
        }
    }

    private fun requestAsync(context: Context, option: LyricsFontOption) {
        val query = option.googleQuery ?: return
        if (!inFlight.add(option.id)) return
        _revision.value = _revision.value + 1
        val appContext = context.applicationContext
        val request = FontRequest(
            "com.google.android.gms.fonts",
            "com.google.android.gms",
            query,
            R.array.com_google_android_gms_fonts_certs
        )
        runCatching {
            @Suppress("DEPRECATION")
            FontsContractCompat.requestFont(
                appContext,
                request,
                object : FontsContractCompat.FontRequestCallback() {
                    override fun onTypefaceRetrieved(typeface: Typeface) {
                        cache[option.id] = typeface
                        failed.remove(option.id)
                        inFlight.remove(option.id)
                        _revision.value = _revision.value + 1
                    }

                    override fun onTypefaceRequestFailed(reason: Int) {
                        inFlight.remove(option.id)
                        failed.add(option.id)
                        _revision.value = _revision.value + 1
                    }
                },
                workerHandler
            )
        }.onFailure {
            inFlight.remove(option.id)
            failed.add(option.id)
            _revision.value = _revision.value + 1
        }
    }
}
