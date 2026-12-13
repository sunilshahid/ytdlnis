package com.deniscerri.ytdl.ui.play.lyrics

import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.model.LyricsCandidate
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.compose.play.LyricsCandidatesDialog
import com.deniscerri.ytdl.ui.compose.play.LyricsSearchDialog
import com.deniscerri.ytdl.ui.compose.play.LyricsSheetContent
import com.deniscerri.ytdl.ui.compose.theme.YtdlTheme
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.launch

/**
 * Full-screen, 60 FPS Compose lyrics experience powered by [SyncedLyricsViewport].
 */
class LyricsSheetFragment : DialogFragment() {

    private lateinit var viewModel: LyricsViewModel
    private var renderedDocument by mutableStateOf<LyricsDocument?>(null)
    private var coloredForMediaId: String? = null

    private var romanizeEnabled by mutableStateOf(false)
    private var displayModeState by mutableStateOf(LyricsDisplayMode.SYNCED)
    private var scrollAnchorState by mutableFloatStateOf(0.42f)
    private var fontScaleState by mutableFloatStateOf(1.0f)
    private var isPlayingState by mutableStateOf(false)
    private var artGradientStopsState by mutableStateOf<List<Int>?>(null)

    private var prefsRef: SharedPreferences? = null
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            PREF_LYRICS_SCROLL_ANCHOR -> scrollAnchorState = prefs.getFloat(key, 0.42f)
            PREF_LYRICS_FONT_SCALE -> fontScaleState = prefs.getFloat(key, 1.0f)
        }
    }

    // Dialog states
    private var showSearchDialog by mutableStateOf(false)
    private var searchCandidates by mutableStateOf<List<LyricsCandidate>?>(null)
    private var isSettingsOverlayOpen by mutableStateOf(false)
    private var sheetVisible by mutableStateOf(false)
    private var isDismissing = false

    private fun animateDismiss() {
        if (isDismissing) return
        isDismissing = true
        sheetVisible = false
        lifecycleScope.launch {
            kotlinx.coroutines.delay(260L)
            if (isAdded) dismissAllowingStateLoss()
        }
    }

    private val settingsOverlayCallbacks = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is LyricsSettingsDialogFragment) isSettingsOverlayOpen = true
        }

        override fun onFragmentStopped(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is LyricsSettingsDialogFragment) isSettingsOverlayOpen = false
        }

        override fun onFragmentDestroyed(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is LyricsSettingsDialogFragment) isSettingsOverlayOpen = false
        }
    }

    private val importLyricsLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) viewModel.importLyrics(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.FullScreenLyricsTheme)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        PlaybackController.init(requireContext())
        com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore.init(requireContext())
        viewModel = ViewModelProvider(requireActivity())[LyricsViewModel::class.java]

        val lyricsPrefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        prefsRef = lyricsPrefs
        lyricsPrefs.registerOnSharedPreferenceChangeListener(prefListener)
        romanizeEnabled = lyricsPrefs.getBoolean(PREF_LYRICS_ROMANIZE, false)
        scrollAnchorState = lyricsPrefs.getFloat(PREF_LYRICS_SCROLL_ANCHOR, 0.42f)
        fontScaleState = lyricsPrefs.getFloat(PREF_LYRICS_FONT_SCALE, 1.0f)

        val playback = PlaybackController.state.value
        viewModel.onItemChanged(playback.currentItem, playback.durationMs)
        observe()

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlTheme {
                    val uiState by viewModel.state.collectAsState()
                    val playbackState by PlaybackController.state.collectAsState()

                    LaunchedEffect(Unit) {
                        sheetVisible = true
                    }

                    AnimatedVisibility(
                        visible = sheetVisible,
                        enter = slideInVertically(
                            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                            initialOffsetY = { it },
                        ) + fadeIn(tween(200)),
                        exit = slideOutVertically(
                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                            targetOffsetY = { it },
                        ) + fadeOut(tween(180)),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        LyricsSheetContent(
                            uiState = uiState,
                            renderedDocument = renderedDocument,
                            isPlaying = playbackState.playing,
                            playbackPositionMs = playbackState.positionMs,
                            playbackSpeed = playbackState.playbackSpeed,
                            artGradientColors = artGradientStopsState,
                            currentMode = displayModeState,
                            romanizeEnabled = romanizeEnabled,
                            scrollAnchor = scrollAnchorState,
                            fontScale = fontScaleState,
                            onBackClick = { animateDismiss() },
                            onLineClick = { line ->
                                val start = line.startMs
                                if (start != null) {
                                    val offset = renderedDocument?.offsetMs ?: 0L
                                    PlaybackController.seekTo((start + offset).coerceAtLeast(0L))
                                }
                            },
                            onSelectMode = { mode -> selectMode(mode) },
                            onToggleRomanization = { toggleRomanization() },
                            onChangeOffset = { delta -> viewModel.changeOffset(delta) },
                            onResetOffset = { viewModel.resetOffset() },
                            onSearchClick = { showSearchDialog = true },
                            onImportClick = { importLyricsLauncher.launch(arrayOf("*/*")) },
                            onSettingsClick = {
                                if (LyricsSettingsDialogFragment.showSafely(
                                        fragmentManager = parentFragmentManager,
                                        tag = "lyricsSettings",
                                        renderedDocument = renderedDocument,
                                    )
                                ) {
                                    isSettingsOverlayOpen = true
                                }
                            },
                            animationsActive = !isSettingsOverlayOpen && sheetVisible,
                        )
                    }

                    if (showSearchDialog) {
                        LyricsSearchDialog(
                            initialTitle = uiState.item?.title.orEmpty(),
                            initialArtist = uiState.item?.artist.orEmpty(),
                            onDismiss = { showSearchDialog = false },
                            onSearch = { title, artist ->
                                showSearchDialog = false
                                performSearch(title, artist)
                            }
                        )
                    }

                    val candidates = searchCandidates
                    if (!candidates.isNullOrEmpty()) {
                        val currentDurationSec = (renderedDocument?.lines?.lastOrNull()?.endMs?.let { it / 1000L }
                            ?: (playbackState.durationMs / 1000L)).toInt()

                        LyricsCandidatesDialog(
                            candidates = candidates,
                            currentDurationSec = currentDurationSec,
                            onDismiss = { searchCandidates = null },
                            onSelect = { candidate ->
                                searchCandidates = null
                                viewModel.applyCandidate(candidate)
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        return object : android.app.Dialog(requireContext(), theme) {
            @Deprecated("Deprecated in Java")
            override fun onBackPressed() {
                animateDismiss()
            }
        }.apply {
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            window?.setWindowAnimations(0)
        }
    }

    override fun onStart() {
        super.onStart()
        parentFragmentManager.registerFragmentLifecycleCallbacks(settingsOverlayCallbacks, false)
        isSettingsOverlayOpen = parentFragmentManager.findFragmentByTag("lyricsSettings") != null
        dialog?.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (isPlayingState) {
                addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun onStop() {
        parentFragmentManager.unregisterFragmentLifecycleCallbacks(settingsOverlayCallbacks)
        dialog?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    private fun updateKeepScreenOn(playing: Boolean) {
        if (playing) {
            dialog?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            dialog?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun observe() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect { state ->
                        applyLyricsColors(state.item)
                        val doc = state.document
                        if (doc !== renderedDocument) {
                            updateRenderedDocument(doc)
                        }
                    }
                }
                launch {
                    viewModel.messages.collect { message ->
                        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
                    }
                }
                launch {
                    PlaybackController.state.collect { playback ->
                        playback.currentItem?.let {
                            viewModel.onItemChanged(it, playback.durationMs)
                        }
                        isPlayingState = playback.playing
                        updateKeepScreenOn(isPlayingState)
                    }
                }
            }
        }
    }

    private fun updateRenderedDocument(document: LyricsDocument?) {
        if (document == null) {
            renderedDocument = null
            return
        }

        if (isSameLyricsContent(document, renderedDocument)) {
            renderedDocument = renderedDocument!!.withOffset(document.offsetMs)
        } else {
            val savedModeName = PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getString(PREF_LYRICS_MODE, null)
            val savedMode = savedModeName?.let { name ->
                runCatching { LyricsDisplayMode.valueOf(name) }.getOrNull()
            }
            val initialMode = when {
                !document.isSynced -> LyricsDisplayMode.SYNCED
                savedMode != null -> savedMode
                document.hasWordTimings -> LyricsDisplayMode.KARAOKE
                else -> LyricsDisplayMode.SYNCED
            }
            displayModeState = initialMode
            applyRomanization(document, romanizeEnabled)
        }
    }

    private fun isSameLyricsContent(a: LyricsDocument?, b: LyricsDocument?): Boolean {
        if (a == null || b == null) return false
        if (a === b) return true
        if (a.mediaId != b.mediaId || a.lines.size != b.lines.size) return false
        return a.lines.zip(b.lines).all { (x, y) -> x.text == y.text }
    }

    private fun applyRomanization(doc: LyricsDocument, enabled: Boolean) {
        renderedDocument = if (enabled && Romanizer.canRomanizeDocument(doc)) {
            Romanizer.romanizeDocument(doc)
        } else {
            doc
        }
    }

    private fun selectMode(mode: LyricsDisplayMode) {
        val document = renderedDocument ?: return
        if (!document.isSynced) return
        displayModeState = mode
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putString(PREF_LYRICS_MODE, mode.name)
            .apply()
    }

    private fun toggleRomanization() {
        val doc = renderedDocument ?: return
        romanizeEnabled = !romanizeEnabled
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putBoolean(PREF_LYRICS_ROMANIZE, romanizeEnabled)
            .apply()
        applyRomanization(doc, romanizeEnabled)
    }

    private fun applyLyricsColors(item: com.deniscerri.ytdl.playback.model.PlaybackItem?) {
        if (item == null || coloredForMediaId == item.mediaId) return
        coloredForMediaId = item.mediaId
        lifecycleScope.launch {
            val artPalette = PlaybackColors.lyricsArtPalette(requireContext(), item)
            artGradientStopsState = artPalette?.gradientStops()
        }
    }

    private fun performSearch(title: String, artist: String?) {
        lifecycleScope.launch {
            try {
                Toast.makeText(requireContext(), R.string.lyrics_searching_providers, Toast.LENGTH_SHORT).show()
                val candidates = viewModel.findCandidates(title, artist)
                if (!isAdded) return@launch
                if (candidates.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.lyrics_not_found, Toast.LENGTH_SHORT).show()
                } else {
                    searchCandidates = candidates
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAdded) {
                    Toast.makeText(requireContext(), R.string.lyrics_not_found, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroyView() {
        prefsRef?.unregisterOnSharedPreferenceChangeListener(prefListener)
        prefsRef = null
        renderedDocument = null
        coloredForMediaId = null
        super.onDestroyView()
    }

    companion object {
        private const val PREF_LYRICS_MODE = "lyrics_display_mode"
        private const val PREF_LYRICS_ROMANIZE = "lyrics_romanization_enabled"
        private const val PREF_LYRICS_SCROLL_ANCHOR = "lyrics_scroll_anchor"
        private const val PREF_LYRICS_FONT_SCALE = "lyrics_font_scale"
    }
}
