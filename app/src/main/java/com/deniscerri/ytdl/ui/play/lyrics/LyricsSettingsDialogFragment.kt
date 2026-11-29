package com.deniscerri.ytdl.ui.play.lyrics

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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

/**
 * Full-screen Lyrics Studio, Theme Engine, Visualizers, Overlay & AOD settings dialog.
 */
class LyricsSettingsDialogFragment : ComposeDialogFragment() {

    private var lyricsView: KaraokeLyricsView? = null
    @Suppress("unused")
    private var renderedDocument: LyricsDocument? = null
    private var initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB

    private var currentAnchor by mutableFloatStateOf(0.35f)
    private var currentScale by mutableFloatStateOf(1.0f)
    private var providers by mutableStateOf<List<LyricsProvider>>(emptyList())
    private val providerEnabledMap = mutableStateMapOf<String, Boolean>()

    companion object {
        fun newInstance(
            lyricsView: KaraokeLyricsView? = null,
            renderedDocument: LyricsDocument? = null,
            initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB,
        ): LyricsSettingsDialogFragment {
            val fragment = LyricsSettingsDialogFragment()
            fragment.lyricsView = lyricsView
            fragment.renderedDocument = renderedDocument
            fragment.initialRoute = initialRoute
            return fragment
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.FullScreenLyricsTheme)
        LyricsThemeStore.init(requireContext())
        PlaybackController.init(requireContext())

        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        currentAnchor = prefs.getFloat("lyrics_scroll_anchor", 0.35f)
        currentScale = prefs.getFloat("lyrics_font_scale", 1.0f)

        val ordered = LyricsProviderRegistry.ordered(requireContext())
        providers = ordered
        ordered.forEach { provider ->
            providerEnabledMap[provider.id] = provider.isEnabled(requireContext())
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setWindowAnimations(R.style.LyricsFullScreenAnimation)
        }
    }

    @Composable
    override fun Content() {
        val prefs = remember { PreferenceManager.getDefaultSharedPreferences(requireContext()) }
        val pb by PlaybackController.state.collectAsStateWithLifecycle()
        var artColors by remember { mutableStateOf<List<Int>?>(null) }

        LaunchedEffect(pb.currentItem?.mediaId) {
            val item = pb.currentItem
            artColors = if (item != null) {
                com.deniscerri.ytdl.util.PlaybackColors.lyricsArtPalette(requireContext(), item)?.gradientStops()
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
                lyricsView?.setFocusFraction(chosen)
            },
            onScaleChange = { chosen ->
                currentScale = chosen
                prefs.edit().putFloat("lyrics_font_scale", chosen).apply()
                lyricsView?.setTextScale(chosen)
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
                startActivity(
                    Intent(requireContext(), AodLyricsActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            },
            onSyncOverlayService = {
                FloatingLyricsService.syncState(requireContext())
            },
            onDismiss = { dismiss() }
        )
    }
}
