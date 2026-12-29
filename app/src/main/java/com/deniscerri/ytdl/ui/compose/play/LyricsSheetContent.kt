package com.deniscerri.ytdl.ui.compose.play

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsLine
import com.deniscerri.ytdl.lyrics.LyricsProviderRegistry
import com.deniscerri.ytdl.lyrics.LyricsSource
import com.deniscerri.ytdl.lyrics.model.LyricsCandidate
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsVisualizerCanvas
import com.deniscerri.ytdl.ui.compose.play.lyrics.NoLyricsStage
import com.deniscerri.ytdl.ui.compose.play.lyrics.SyncedLyricsViewport
import com.deniscerri.ytdl.ui.compose.play.lyrics.rememberSmoothPlaybackPositionMs
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.play.lyrics.LyricsDisplayMode
import com.deniscerri.ytdl.ui.play.lyrics.LyricsLoadStatus
import com.deniscerri.ytdl.ui.play.lyrics.LyricsUiState
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import java.util.Locale
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheetContent(
    uiState: LyricsUiState,
    renderedDocument: LyricsDocument?,
    isPlaying: Boolean,
    playbackPositionMs: Long,
    playbackSpeed: Float,
    artGradientColors: List<Int>? = null,
    currentMode: LyricsDisplayMode,
    romanizeEnabled: Boolean,
    scrollAnchor: Float,
    fontScale: Float,
    onBackClick: () -> Unit,
    onLineClick: (LyricsLine) -> Unit,
    onSelectMode: (LyricsDisplayMode) -> Unit,
    onToggleRomanization: () -> Unit,
    onChangeOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onSearchClick: () -> Unit,
    onImportClick: () -> Unit,
    onSettingsClick: () -> Unit,
    animationsActive: Boolean = true,
    modifier: Modifier = Modifier
) {
    var showOffsetPill by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var isHeaderVisible by remember { mutableStateOf(true) }
    var headerRevealToken by remember { mutableIntStateOf(0) }

    val document = renderedDocument ?: uiState.document
    val item = uiState.item
    val offsetMs = document?.offsetMs ?: 0L

    LaunchedEffect(item?.mediaId, currentMode) {
        isHeaderVisible = true
        headerRevealToken++
    }

    // Automatically tuck away the mode selector pills after brief inactivity
    LaunchedEffect(isHeaderVisible, headerRevealToken) {
        if (!isHeaderVisible) return@LaunchedEffect
        delay(2600L)
        isHeaderVisible = false
    }

    val smoothPosMs by rememberSmoothPlaybackPositionMs(
        mediaId = item?.mediaId,
        positionMs = playbackPositionMs,
        isPlaying = isPlaying && animationsActive,
        playbackSpeed = playbackSpeed
    )
    val activeLineIndex by remember(document) {
        derivedStateOf {
            document?.activeLineIndex(smoothPosMs) ?: -1
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        // Sibling backdrop touch-blocker behind lyrics content so empty areas (including
        // NoLyricsStage) absorb taps without ever cancelling child button clicks on Final pass.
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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .zIndex(1f)
            ) {
                // Top Bar
                LyricsTopBar(
                    title = item?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.lyrics),
                    artist = item?.artist?.takeIf { it.isNotBlank() }.orEmpty(),
                    canRomanize = document != null && Romanizer.canRomanizeDocument(document),
                    romanizeEnabled = romanizeEnabled,
                    offsetMs = offsetMs,
                    showMoreMenu = showMoreMenu,
                    onShowMoreMenuChange = { showMoreMenu = it },
                    onBackClick = onBackClick,
                    onToggleRomanization = onToggleRomanization,
                    onToggleOffsetPill = { showOffsetPill = !showOffsetPill },
                    onSearchClick = onSearchClick,
                    onImportClick = onImportClick,
                    onSettingsClick = onSettingsClick
                )

                // Collapsible header controls (auto-hides after inactivity; only re-appears on deliberate scroll up)
                AnimatedVisibility(
                    visible = isHeaderVisible,
                    enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                    exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
                ) {
                    LyricsHeaderControls(
                        document = document,
                        currentMode = currentMode,
                        onSelectMode = { mode ->
                            headerRevealToken++
                            onSelectMode(mode)
                        }
                    )
                }
            }

            // Main Compose Lyrics Viewport or No-Lyrics Stage
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
            ) {
                val ctx = LocalContext.current
                val themeConfig by LyricsThemeStore.config.collectAsStateWithLifecycle()
                val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()
                val audioSessionId by PlaybackController.audioSessionId.collectAsStateWithLifecycle()

                val activeFont = remember(themeConfig.fontId, themeConfig.activeFontWeight, fontRev) {
                    LyricsFontManager.resolveComposeFontFamily(ctx, themeConfig.fontId, themeConfig.activeFontWeight)
                }
                val inactiveFont = remember(themeConfig.fontId, themeConfig.inactiveFontWeight, fontRev) {
                    LyricsFontManager.resolveComposeFontFamily(ctx, themeConfig.fontId, themeConfig.inactiveFontWeight)
                }

                val showVisualizerHere = animationsActive && themeConfig.visualizerEnabled &&
                    (document != null || themeConfig.visualizerShowNoLyricsAnim)

                if (showVisualizerHere) {
                    val visColors = remember(themeConfig, artGradientColors) {
                        themeConfig.resolvedGradientColors(artGradientColors)
                    }
                    LyricsVisualizerCanvas(
                        style = themeConfig.visualizerStyle,
                        colors = visColors,
                        isPlaying = isPlaying,
                        enabled = true,
                        accurateMode = themeConfig.visualizerAccurate,
                        batterySaverAware = themeConfig.batterySaverAware,
                        activeLineIndex = activeLineIndex,
                        playbackSpeed = playbackSpeed,
                        audioSessionId = audioSessionId,
                        alphaScale = themeConfig.visualizerBrightness,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(themeConfig.visualizerHeightDp.dp * 1.4f)
                            .align(Alignment.BottomCenter)
                    )
                }

                val isLoading = (uiState.status == LyricsLoadStatus.LOADING_LOCAL ||
                    uiState.status == LyricsLoadStatus.LOADING_NETWORK) && document == null

                if (document != null) {
                    SyncedLyricsViewport(
                        document = document,
                        positionMs = { smoothPosMs },
                        activeLineIndex = activeLineIndex,
                        isPlaying = isPlaying && animationsActive,
                        config = themeConfig,
                        artColors = artGradientColors,
                        activeFontFamily = activeFont,
                        inactiveFontFamily = inactiveFont,
                        mode = currentMode,
                        scrollAnchor = scrollAnchor,
                        fontScale = fontScale,
                        showRomanization = romanizeEnabled,
                        interactive = true,
                        showBackToCurrentPill = true,
                        edgeFadeHeight = 44.dp,
                        bottomClearance = if (showVisualizerHere) (themeConfig.visualizerHeightDp + 16).dp else 0.dp,
                        useEdgeBlur = true,
                        artworkUri = item?.artworkUri?.takeIf { it.isNotBlank() } ?: item?.localUri,
                        fallbackArtworkUri = item?.localUri,
                        onLineClick = onLineClick,
                        onScrollDirectionChange = { isScrollingUp ->
                            if (isScrollingUp) {
                                isHeaderVisible = true
                                headerRevealToken++
                            } else {
                                isHeaderVisible = false
                            }
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .widthIn(max = 640.dp)
                            .fillMaxSize()
                    )
                } else {
                    NoLyricsStage(
                        title = item?.title?.takeIf { it.isNotBlank() }.orEmpty(),
                        artist = item?.artist?.takeIf { it.isNotBlank() }.orEmpty(),
                        isLoading = isLoading,
                        isNothingPlaying = uiState.status == LyricsLoadStatus.IDLE || item == null,
                        showAmbientAnimation = themeConfig.visualizerShowNoLyricsAnim,
                        isPlaying = isPlaying,
                        config = themeConfig,
                        artColors = artGradientColors,
                        fontFamily = activeFont,
                        showActionButtons = true,
                        onSearchClick = onSearchClick,
                        onImportClick = onImportClick,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .widthIn(max = 640.dp)
                            .fillMaxSize()
                    )
                }
            }
        }

        // Floating Offset Pill
        AnimatedVisibility(
            visible = showOffsetPill,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 }),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            LyricsOffsetPill(
                offsetMs = offsetMs,
                onChangeOffset = onChangeOffset,
                onResetOffset = onResetOffset,
                onClose = { showOffsetPill = false }
            )
        }
    }
}

@Composable
private fun LyricsTopBar(
    title: String,
    artist: String,
    canRomanize: Boolean,
    romanizeEnabled: Boolean,
    offsetMs: Long,
    showMoreMenu: Boolean,
    onShowMoreMenuChange: (Boolean) -> Unit,
    onBackClick: () -> Unit,
    onToggleRomanization: () -> Unit,
    onToggleOffsetPill: () -> Unit,
    onSearchClick: () -> Unit,
    onImportClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassActionButton(
            iconRes = R.drawable.baseline_expand_more_24,
            contentDescription = stringResource(R.string.back),
            iconTint = MaterialTheme.colorScheme.onSurface,
            onClick = {
                HapticUtil.performTabSelect(context, view)
                onBackClick()
            }
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (artist.isNotBlank()) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (canRomanize) {
            GlassActionButton(
                iconRes = R.drawable.ic_translate,
                contentDescription = stringResource(R.string.lyrics_romanize_toggle_desc),
                iconTint = if (romanizeEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                onClick = {
                    HapticUtil.performToggle(context, view)
                    onToggleRomanization()
                }
            )
            Spacer(Modifier.width(8.dp))
        }

        Box {
            GlassActionButton(
                iconRes = R.drawable.baseline_more_vert_24,
                contentDescription = stringResource(R.string.more),
                iconTint = MaterialTheme.colorScheme.onSurface,
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onShowMoreMenuChange(true)
                }
            )

            DropdownMenu(
                expanded = showMoreMenu,
                onDismissRequest = { onShowMoreMenuChange(false) }
            ) {
                val offsetTitle = if (offsetMs == 0L) {
                    stringResource(R.string.lyrics_offset)
                } else {
                    val sign = if (offsetMs > 0) "+" else ""
                    val sec = String.format(Locale.US, "%.1fs", offsetMs / 1000.0)
                    stringResource(R.string.lyrics_offset_value, "$sign$sec")
                }
                DropdownMenuItem(
                    text = { Text(offsetTitle) },
                    onClick = {
                        onShowMoreMenuChange(false)
                        onToggleOffsetPill()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.lyrics_search_online)) },
                    onClick = {
                        onShowMoreMenuChange(false)
                        onSearchClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.lyrics_import_file)) },
                    onClick = {
                        onShowMoreMenuChange(false)
                        onImportClick()
                    }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.lyrics_settings)) },
                    onClick = {
                        onShowMoreMenuChange(false)
                        onSettingsClick()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LyricsHeaderControls(
    document: LyricsDocument?,
    currentMode: LyricsDisplayMode,
    onSelectMode: (LyricsDisplayMode) -> Unit
) {
    if (document == null) return
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val reduceMotion = ThemeController.config.collectAsStateWithLifecycle().value.reduceMotion

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        // Source and informational timing badge row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val sourceText = remember(document) {
                val providerDisplay = document.providerName
                    ?: document.providerId?.let { pid -> LyricsProviderRegistry.getProvider(pid)?.displayName ?: pid }
                when {
                    providerDisplay != null -> "From $providerDisplay"
                    document.source == LyricsSource.ONLINE -> "Online"
                    document.source == LyricsSource.EMBEDDED -> "Embedded"
                    document.source == LyricsSource.SIDECAR -> "Sidecar"
                    document.source == LyricsSource.CACHE -> "Cache"
                    document.source == LyricsSource.LRCLIB -> "LRCLIB"
                    document.source == LyricsSource.USER -> "User"
                    else -> ""
                }
            }

            Text(
                text = sourceText,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant
            )

            // Non-interactive status badge (no manual approximate-timing toggle)
            val badgeText = when {
                !document.isSynced -> stringResource(R.string.lyrics_badge_not_synced)
                document.hasWordTimings -> stringResource(R.string.lyrics_badge_word_synced)
                else -> stringResource(R.string.lyrics_badge_estimated_sync)
            }
            val badgeContainer = if (document.hasWordTimings) cs.primaryContainer else cs.surfaceContainerHigh
            val badgeContent = if (document.hasWordTimings) cs.onPrimaryContainer else cs.onSurfaceVariant

            Surface(
                shape = CircleShape,
                color = badgeContainer,
                contentColor = badgeContent,
                border = BorderStroke(
                    1.dp,
                    if (document.hasWordTimings) cs.primary.copy(alpha = 0.35f) else cs.outlineVariant.copy(alpha = 0.45f)
                )
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        // Queue / Running M3E morphing pill tabs for Lyrics Display Mode
        if (document.isSynced) {
            Spacer(modifier = Modifier.height(8.dp))
            val modes = remember {
                listOf(
                    "Focus" to LyricsDisplayMode.SIMPLE,
                    "Cinema" to LyricsDisplayMode.CINEMA,
                    "Synced" to LyricsDisplayMode.SYNCED,
                    "Word" to LyricsDisplayMode.WORD_BY_WORD,
                    "Karaoke" to LyricsDisplayMode.KARAOKE,
                    "Bilingual" to LyricsDisplayMode.BILINGUAL,
                    "Vinyl" to LyricsDisplayMode.VINYL_STAGE,
                    "Kinetic" to LyricsDisplayMode.KINETIC,
                )
            }
            val modeListState = rememberLazyListState()
            LaunchedEffect(currentMode) {
                val idx = modes.indexOfFirst { it.second == currentMode }
                if (idx >= 0) {
                    val visible = modeListState.layoutInfo.visibleItemsInfo.any { it.index == idx }
                    if (!visible) {
                        modeListState.animateScrollToItem(idx)
                    }
                }
            }
            LazyRow(
                state = modeListState,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(items = modes, key = { (_, mode) -> mode.name }) { (label, mode) ->
                    val isSelected = currentMode == mode
                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()

                    val cornerRadius by animateDpAsState(
                        targetValue = if (isSelected) 24.dp else 10.dp,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "lyricsModeTabCorner"
                    )
                    val scale by animateFloatAsState(
                        targetValue = if (!reduceMotion && isPressed) 0.94f else 1f,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "lyricsModeTabScale"
                    )
                    val containerColor by animateColorAsState(
                        targetValue = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "lyricsModeTabBg"
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "lyricsModeTabFg"
                    )

                    Surface(
                        selected = isSelected,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onSelectMode(mode)
                        },
                        shape = RoundedCornerShape(cornerRadius),
                        color = containerColor,
                        contentColor = contentColor,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                cs.primary.copy(alpha = 0.45f)
                            } else {
                                cs.outlineVariant.copy(alpha = 0.45f)
                            }
                        ),
                        interactionSource = interactionSource,
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            }
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsOffsetPill(
    offsetMs: Long,
    onChangeOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onClose: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { onChangeOffset(-500L) }, modifier = Modifier.size(36.dp)) {
                Text("-0.5s", style = MaterialTheme.typography.labelSmall)
            }

            val sign = if (offsetMs > 0) "+" else ""
            val sec = String.format(Locale.US, "%.1fs", offsetMs / 1000.0)
            val displayText = if (offsetMs == 0L) stringResource(R.string.lyrics_offset) else "$sign$sec"

            TextButton(onClick = onResetOffset) {
                Text(displayText, style = MaterialTheme.typography.labelMedium)
            }

            IconButton(onClick = { onChangeOffset(500L) }, modifier = Modifier.size(36.dp)) {
                Text("+0.5s", style = MaterialTheme.typography.labelSmall)
            }

            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(
                    painter = painterResource(R.drawable.baseline_close_24),
                    contentDescription = stringResource(R.string.cancel),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun LyricsSearchDialog(
    initialTitle: String,
    initialArtist: String,
    onDismiss: () -> Unit,
    onSearch: (title: String, artist: String?) -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    var artist by remember { mutableStateOf(initialArtist) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lyrics_search)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.lyrics_search_title_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text(stringResource(R.string.lyrics_search_artist_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (title.isNotBlank()) {
                        onSearch(title.trim(), artist.trim().takeIf { it.isNotBlank() })
                    }
                }
            ) {
                Text(stringResource(R.string.search))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun LyricsCandidatesDialog(
    candidates: List<LyricsCandidate>,
    currentDurationSec: Int,
    onDismiss: () -> Unit,
    onSelect: (LyricsCandidate) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lyrics)) },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                items(candidates) { candidate ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(candidate) }
                            .padding(vertical = 8.dp)
                    ) {
                        Text(
                            text = candidate.trackName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        val subtitle = listOfNotNull(
                            candidate.artistName?.takeIf { it.isNotBlank() },
                            candidate.albumName?.takeIf { it.isNotBlank() }
                        ).joinToString(" • ")
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val info = mutableListOf<String>()
                        info.add(candidate.providerName)
                        info.add(
                            when {
                                candidate.hasWordTimings -> stringResource(R.string.lyrics_badge_word_synced)
                                candidate.isSynced -> stringResource(R.string.lyrics_synced)
                                else -> stringResource(R.string.lyrics_plain)
                            }
                        )
                        if (candidate.durationSec > 0) {
                            var runtime = (candidate.durationSec * 1000L).toStringTimeStamp()
                            if (currentDurationSec > 0) {
                                val diff = candidate.durationSec - currentDurationSec
                                runtime += if (diff == 0) " (=)" else " (${if (diff > 0) "+" else ""}${diff}s)"
                            }
                            info.add(runtime)
                        }
                        Text(
                            text = info.joinToString(" • "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )

                        if (candidate.preview.isNotBlank()) {
                            Text(
                                text = candidate.preview,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
