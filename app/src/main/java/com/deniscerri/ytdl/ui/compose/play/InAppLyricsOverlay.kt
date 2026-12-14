package com.deniscerri.ytdl.ui.compose.play

import android.app.Activity
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.model.LyricsCandidate
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.ui.play.lyrics.LyricsDisplayMode
import com.deniscerri.ytdl.ui.play.lyrics.LyricsViewModel
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class InAppLyricsTrackMeta(
    val currentItem: PlaybackItem? = null,
    val playing: Boolean = false,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1f,
)

private const val PREF_INAPP_LYRICS_MODE = "lyrics_display_mode"
private const val PREF_INAPP_LYRICS_ROMANIZE = "lyrics_romanize"
private const val PREF_INAPP_LYRICS_SCROLL_ANCHOR = "lyrics_scroll_anchor"
private const val PREF_INAPP_LYRICS_FONT_SCALE = "lyrics_font_scale"

private tailrec fun android.content.Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/**
 * In-tree Jetpack Compose Lyrics overlay hosted inside [com.deniscerri.ytdl.ui.compose.shell.MainShellScreen].
 *
 * Eliminates the extra Dialog window + 1440p EGL surface allocation of a DialogFragment and delivers
 * guaranteed 60 FPS spring slide-up open and slide-down close animations on every Android version.
 */
@Composable
fun InAppLyricsOverlay(
    onClose: () -> Unit,
    onOpenSettings: (LyricsDocument?) -> Unit,
    animationsActive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val scope = rememberCoroutineScope()

    val viewModel = remember(activity) {
        val owner = (activity as? ViewModelStoreOwner)
            ?: error("InAppLyricsOverlay requires a ViewModelStoreOwner host")
        ViewModelProvider(owner)[LyricsViewModel::class.java]
    }

    LaunchedEffect(Unit) {
        PlaybackController.init(context)
        LyricsThemeStore.init(context)
    }

    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    var romanizeEnabled by remember { mutableStateOf(prefs.getBoolean(PREF_INAPP_LYRICS_ROMANIZE, false)) }
    var displayModeState by remember { mutableStateOf(LyricsDisplayMode.SYNCED) }
    var scrollAnchorState by remember { mutableFloatStateOf(prefs.getFloat(PREF_INAPP_LYRICS_SCROLL_ANCHOR, 0.42f)) }
    var fontScaleState by remember { mutableFloatStateOf(prefs.getFloat(PREF_INAPP_LYRICS_FONT_SCALE, 1.0f)) }
    var renderedDocument by remember { mutableStateOf<LyricsDocument?>(null) }
    var artGradientStopsState by remember { mutableStateOf<List<Int>?>(null) }
    var coloredForMediaId by remember { mutableStateOf<String?>(null) }

    var showSearchDialog by remember { mutableStateOf(false) }
    var searchCandidates by remember { mutableStateOf<List<LyricsCandidate>?>(null) }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            when (key) {
                PREF_INAPP_LYRICS_SCROLL_ANCHOR -> scrollAnchorState = sp.getFloat(key, 0.42f)
                PREF_INAPP_LYRICS_FONT_SCALE -> fontScaleState = sp.getFloat(key, 1.0f)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    val importLyricsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.importLyrics(uri)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val effectiveAnimationsActive = animationsActive && lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    val uiState by viewModel.state.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.STARTED)
    val trackMetaFlow = remember {
        PlaybackController.state
            .map {
                InAppLyricsTrackMeta(
                    currentItem = it.currentItem,
                    playing = it.playing,
                    durationMs = it.durationMs,
                    playbackSpeed = it.playbackSpeed,
                )
            }
            .distinctUntilChanged()
    }
    val initialMeta = remember {
        PlaybackController.state.value.let {
            InAppLyricsTrackMeta(it.currentItem, it.playing, it.durationMs, it.playbackSpeed)
        }
    }
    val trackMeta by trackMetaFlow.collectAsStateWithLifecycle(
        initialValue = initialMeta,
        minActiveState = Lifecycle.State.STARTED,
    )
    val posFlow = remember { PlaybackController.state.map { it.positionMs }.distinctUntilChanged() }
    val playbackPositionMs by posFlow.collectAsStateWithLifecycle(
        initialValue = PlaybackController.state.value.positionMs,
        minActiveState = Lifecycle.State.STARTED,
    )

    // Sync track changes to LyricsViewModel
    LaunchedEffect(trackMeta.currentItem?.mediaId) {
        val item = trackMeta.currentItem
        viewModel.onItemChanged(item, trackMeta.durationMs)
    }

    // Keep screen awake while lyrics are open and audio is playing
    DisposableEffect(activity, trackMeta.playing) {
        val window = activity?.window
        if (trackMeta.playing) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Toast messages from LyricsViewModel
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    // Extract HSL album art palette when item changes
    LaunchedEffect(uiState.item?.mediaId) {
        val item = uiState.item ?: return@LaunchedEffect
        if (coloredForMediaId == item.mediaId) return@LaunchedEffect
        coloredForMediaId = item.mediaId
        val artPalette = PlaybackColors.lyricsArtPalette(context, item)
        artGradientStopsState = artPalette?.gradientStops()
    }

    // Update rendered document + saved display mode + romanization
    LaunchedEffect(uiState.document, romanizeEnabled) {
        val doc = uiState.document
        if (doc == null) {
            renderedDocument = null
            return@LaunchedEffect
        }
        val prev = renderedDocument
        val sameContent = prev != null &&
            prev.mediaId == doc.mediaId &&
            prev.lines.size == doc.lines.size &&
            prev.lines.zip(doc.lines).all { (a, b) -> a.text == b.text }
        if (sameContent) {
            val base = prev.withOffset(doc.offsetMs)
            renderedDocument = if (romanizeEnabled && Romanizer.canRomanizeDocument(doc)) {
                Romanizer.romanizeDocument(doc)
            } else {
                base
            }
        } else {
            val savedMode = prefs.getString(PREF_INAPP_LYRICS_MODE, null)?.let { name ->
                runCatching { LyricsDisplayMode.valueOf(name) }.getOrNull()
            }
            displayModeState = when {
                !doc.isSynced -> LyricsDisplayMode.SYNCED
                savedMode != null -> savedMode
                doc.hasWordTimings -> LyricsDisplayMode.KARAOKE
                else -> LyricsDisplayMode.SYNCED
            }
            renderedDocument = if (romanizeEnabled && Romanizer.canRomanizeDocument(doc)) {
                Romanizer.romanizeDocument(doc)
            } else {
                doc
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // Full-bleed sibling backdrop blocker behind lyrics content so touches on empty space or
        // inset margins never pass through to AudioPlayerScreen underneath, without intercepting
        // PointerEventPass.Final on buttons above it.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            LyricsSheetContent(
            uiState = uiState,
            renderedDocument = renderedDocument,
            isPlaying = trackMeta.playing,
            playbackPositionMs = playbackPositionMs,
            playbackSpeed = trackMeta.playbackSpeed,
            artGradientColors = artGradientStopsState,
            currentMode = displayModeState,
            romanizeEnabled = romanizeEnabled,
            scrollAnchor = scrollAnchorState,
            fontScale = fontScaleState,
            onBackClick = onClose,
            onLineClick = { line ->
                val start = line.startMs
                if (start != null) {
                    val offset = renderedDocument?.offsetMs ?: 0L
                    PlaybackController.seekTo((start + offset).coerceAtLeast(0L))
                }
            },
            onSelectMode = { mode ->
                val doc = renderedDocument
                if (doc != null && doc.isSynced) {
                    displayModeState = mode
                    prefs.edit().putString(PREF_INAPP_LYRICS_MODE, mode.name).apply()
                }
            },
            onToggleRomanization = {
                romanizeEnabled = !romanizeEnabled
                prefs.edit().putBoolean(PREF_INAPP_LYRICS_ROMANIZE, romanizeEnabled).apply()
            },
            onChangeOffset = { delta -> viewModel.changeOffset(delta) },
            onResetOffset = { viewModel.resetOffset() },
            onSearchClick = { showSearchDialog = true },
            onImportClick = { importLyricsLauncher.launch(arrayOf("*/*")) },
            onSettingsClick = { onOpenSettings(renderedDocument) },
            animationsActive = effectiveAnimationsActive,
        )
        }

        if (showSearchDialog) {
            LyricsSearchDialog(
                initialTitle = uiState.item?.title.orEmpty(),
                initialArtist = uiState.item?.artist.orEmpty(),
                onDismiss = { showSearchDialog = false },
                onSearch = { title, artist ->
                    showSearchDialog = false
                    scope.launch {
                        try {
                            Toast.makeText(context, R.string.lyrics_searching_providers, Toast.LENGTH_SHORT).show()
                            val candidates = viewModel.findCandidates(title, artist)
                            if (candidates.isEmpty()) {
                                Toast.makeText(context, R.string.lyrics_not_found, Toast.LENGTH_SHORT).show()
                            } else {
                                searchCandidates = candidates
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(context, R.string.lyrics_not_found, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
        }

        val candidates = searchCandidates
        if (!candidates.isNullOrEmpty()) {
            val currentDurationSec = (renderedDocument?.lines?.lastOrNull()?.endMs?.let { it / 1000L }
                ?: (trackMeta.durationMs / 1000L)).toInt()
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
