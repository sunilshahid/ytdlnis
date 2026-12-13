package com.deniscerri.ytdl.ui.play.lyrics

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsProvider
import com.deniscerri.ytdl.lyrics.LyricsProviderRegistry
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.compose.host.ComposeDialogFragment
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsStudioHostScreen
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsStudioRoute
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodLyricsActivity
import com.deniscerri.ytdl.ui.play.lyrics.overlay.FloatingLyricsService
import com.deniscerri.ytdl.util.CrashListener
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Full-screen Lyrics Studio, Theme Engine, Visualizers, Overlay & AOD settings dialog.
 */
class LyricsSettingsDialogFragment : ComposeDialogFragment() {

    @Suppress("unused")
    private var renderedDocument: LyricsDocument? = null
    private var initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB

    private var currentAnchor by mutableFloatStateOf(0.35f)
    private var currentScale by mutableFloatStateOf(1.0f)
    private var providers by mutableStateOf<List<LyricsProvider>>(emptyList())
    private val providerEnabledMap = mutableStateMapOf<String, Boolean>()

    companion object {
        private const val ARG_INITIAL_ROUTE = "initial_route"

        fun newInstance(
            renderedDocument: LyricsDocument? = null,
            initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB,
        ): LyricsSettingsDialogFragment {
            val fragment = LyricsSettingsDialogFragment()
            fragment.renderedDocument = renderedDocument
            fragment.initialRoute = initialRoute
            fragment.arguments = Bundle().apply {
                putString(ARG_INITIAL_ROUTE, initialRoute.name)
            }
            return fragment
        }

        fun showSafely(
            fragmentManager: FragmentManager,
            tag: String = "lyricsSettings",
            renderedDocument: LyricsDocument? = null,
            initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB,
        ): Boolean {
            if (fragmentManager.isDestroyed) return false
            if (fragmentManager.findFragmentByTag(tag) != null) return false
            CrashListener.breadcrumb("Open LyricsSettingsDialogFragment (route=${initialRoute.name})")
            val dialog = newInstance(renderedDocument = renderedDocument, initialRoute = initialRoute)
            return runCatching {
                fragmentManager.beginTransaction()
                    .add(dialog, tag)
                    .commitAllowingStateLoss()
                true
            }.onFailure { err ->
                CrashListener.recordNonFatal("LyricsSettingsShow", err)
            }.getOrDefault(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.FullScreenLyricsTheme)
        arguments?.getString(ARG_INITIAL_ROUTE)?.let { raw ->
            runCatching { LyricsStudioRoute.valueOf(raw) }.getOrNull()?.let { initialRoute = it }
        }
        val appCtx = requireContext().applicationContext
        LyricsThemeStore.init(appCtx)
        PlaybackController.init(appCtx)

        val prefs = PreferenceManager.getDefaultSharedPreferences(appCtx)
        currentAnchor = runCatching { prefs.getFloat("lyrics_scroll_anchor", 0.35f) }
            .getOrDefault(0.35f).coerceIn(0.20f, 0.72f)
        currentScale = runCatching { prefs.getFloat("lyrics_font_scale", 1.0f) }
            .getOrDefault(1.0f).coerceIn(0.7f, 1.8f)

        val ordered = LyricsProviderRegistry.ordered(appCtx)
        providers = ordered
        ordered.forEach { provider ->
            providerEnabledMap[provider.id] = provider.isEnabled(appCtx)
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(R.style.LyricsFullScreenAnimation)
            val isIncognito = context?.let { ctx ->
                runCatching {
                    PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("incognito", false)
                }.getOrDefault(false)
            } ?: false
            if (isIncognito) {
                addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    @Composable
    override fun Content() {
        val localCtx = LocalContext.current
        val appCtx = remember(localCtx) { localCtx.applicationContext }
        val prefs = remember(appCtx) { PreferenceManager.getDefaultSharedPreferences(appCtx) }

        // Only observe currentItem changes (NOT the 500ms positionMs ticker) so playing a song
        // never forces full-tree recompositions of Lyrics Settings twice a second.
        val currentItemFlow = remember {
            PlaybackController.state
                .map { it.currentItem }
                .distinctUntilChanged { a, b -> a?.mediaId == b?.mediaId }
        }
        val currentItem by currentItemFlow.collectAsStateWithLifecycle(
            initialValue = PlaybackController.state.value.currentItem
        )
        var artColors by remember { mutableStateOf<List<Int>?>(null) }

        LaunchedEffect(currentItem?.mediaId) {
            val item = currentItem
            artColors = if (item != null) {
                runCatching {
                    com.deniscerri.ytdl.util.PlaybackColors.lyricsArtPalette(appCtx, item)?.gradientStops()
                }.onFailure { err ->
                    CrashListener.recordNonFatal("LyricsSettingsPalette", err)
                }.getOrNull()
            } else null
        }

        LyricsStudioHostScreen(
            artPaletteColors = artColors,
            currentAnchor = currentAnchor,
            currentScale = currentScale,
            providers = providers,
            providerEnabledMap = providerEnabledMap,
            initialRoute = initialRoute,
            onAnchorChange = { chosen ->
                currentAnchor = chosen
                prefs.edit().putFloat("lyrics_scroll_anchor", chosen).apply()
            },
            onScaleChange = { chosen ->
                currentScale = chosen
                prefs.edit().putFloat("lyrics_font_scale", chosen).apply()
            },
            onProviderToggle = { provider, enabled ->
                providerEnabledMap[provider.id] = enabled
                prefs.edit().putBoolean("lyrics_provider_${provider.id}", enabled).apply()
            },
            onMoveProvider = { index, delta ->
                val target = index + delta
                if (index in providers.indices && target in providers.indices) {
                    val list = providers.toMutableList()
                    val item = list.removeAt(index)
                    list.add(target, item)
                    providers = list
                    prefs.edit().putString(
                        "lyrics_provider_order",
                        LyricsProviderRegistry.serializeOrder(list.map { it.id }),
                    ).apply()
                }
            },
            onLaunchAodPreview = {
                val host = context ?: return@LyricsStudioHostScreen
                runCatching {
                    host.startActivity(
                        Intent(host, AodLyricsActivity::class.java)
                            .putExtra(AodLyricsActivity.EXTRA_IS_PREVIEW, true)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }.onFailure { err -> CrashListener.recordNonFatal("LaunchAodPreview", err) }
            },
            onSyncOverlayService = {
                runCatching { FloatingLyricsService.syncState(appCtx) }
                    .onFailure { err -> CrashListener.recordNonFatal("SyncOverlayService", err) }
            },
            onDismiss = { dismissAllowingStateLoss() }
        )
    }
}
