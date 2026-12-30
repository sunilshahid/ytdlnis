package com.deniscerri.ytdl.ui.compose.play

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.play.device.DeviceFolder
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.ui.play.device.DeviceShowMode
import com.deniscerri.ytdl.ui.play.device.detail
import com.deniscerri.ytdl.ui.play.device.label
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.launch

enum class PlayDestination {
    HOME, LIKED, RECENT, DEVICE
}

/**
 * Full Compose Play & Media Library Screen.
 */
@Composable
fun PlayScreen(
    destination: PlayDestination,
    searchQuery: String,
    isGrid: Boolean,
    deviceShowMode: DeviceShowMode,
    deviceShowCarousel: Boolean,
    items: List<PlaybackItem>,
    itemSubtitles: Map<String, String>,
    itemLyricSnippets: Map<String, String> = emptyMap(),
    deviceFolders: List<DeviceFolder>,
    deviceMedia: List<DeviceMedia>,
    deviceSubtitles: Map<String, String>,
    deviceLyricSnippets: Map<String, String> = emptyMap(),
    selectedFolder: String?,
    hasDevicePermission: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    homeCount: Int,
    likedCount: Int,
    recentCount: Int,
    deviceCount: Int,
    onSelectDestination: (PlayDestination) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenViewOptions: () -> Unit,
    onClearHistory: () -> Unit,
    onTrackClick: (PlaybackItem) -> Unit,
    onToggleLike: (PlaybackItem) -> Unit,
    onPlayNext: (PlaybackItem) -> Unit,
    onAddToQueue: (PlaybackItem) -> Unit,
    canMoveTrackToVault: (PlaybackItem) -> Boolean,
    onMoveTracksToVault: (List<PlaybackItem>) -> Unit,
    onDeleteTracks: (List<PlaybackItem>) -> Unit,
    onDeviceFolderSelect: (String?) -> Unit,
    onDeviceMediaClick: (DeviceMedia) -> Unit,
    isDeviceMediaLiked: (DeviceMedia) -> Boolean,
    onToggleDeviceLike: (DeviceMedia) -> Unit,
    onPlayDeviceNext: (DeviceMedia) -> Unit,
    onAddDeviceToQueue: (DeviceMedia) -> Unit,
    onMoveDeviceMediaToVault: (List<DeviceMedia>) -> Unit,
    onDeleteDeviceMedia: (List<DeviceMedia>) -> Unit,
    onEnsureBottomBarVisible: () -> Unit = {},
    onRequestDevicePermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val vaultStealthEnabled = com.deniscerri.ytdl.ui.compose.vault.rememberVaultStealthEnabled()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var searchActive by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var selectedIds by remember(destination, selectedFolder) { mutableStateOf<Set<String>>(emptySet()) }
    val isSelectionMode = selectedIds.isNotEmpty()
    var selectionMenuExpanded by remember { mutableStateOf(false) }
    var pendingDeleteTracks by remember { mutableStateOf<List<PlaybackItem>>(emptyList()) }
    var pendingDeleteMedia by remember { mutableStateOf<List<DeviceMedia>>(emptyList()) }
    var infoPlaybackItem by remember { mutableStateOf<PlaybackItem?>(null) }
    var infoDeviceMedia by remember { mutableStateOf<DeviceMedia?>(null) }

    val visibleDeviceMedia = remember(deviceShowMode, selectedFolder, searchQuery, deviceFolders, deviceMedia) {
        if (deviceShowMode == DeviceShowMode.ALL_FOLDERS && selectedFolder == null && searchQuery.isBlank()) {
            deviceFolders.flatMap { it.items }
        } else {
            deviceMedia
        }
    }

    fun toggleSelection(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun enterSelection(id: String) {
        HapticUtil.performToggle(context, view)
        selectedIds = selectedIds + id
    }

    BackHandler(
        enabled = isSelectionMode || drawerState.isOpen || searchActive || (destination == PlayDestination.DEVICE && selectedFolder != null)
    ) {
        when {
            isSelectionMode -> selectedIds = emptySet()
            drawerState.isOpen -> scope.launch { drawerState.close() }
            searchActive -> {
                searchActive = false
                onSearchQueryChange("")
            }
            destination == PlayDestination.DEVICE && selectedFolder != null -> {
                onDeviceFolderSelect(null)
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !isSelectionMode,
        drawerContent = {
            PlayExpressiveDrawerSheet(
                destination = destination,
                homeCount = homeCount,
                likedCount = likedCount,
                recentCount = recentCount,
                deviceCount = deviceCount,
                onSelect = { target ->
                    HapticUtil.performTabSelect(context, view)
                    searchActive = false
                    selectedIds = emptySet()
                    onSelectDestination(target)
                    scope.launch { drawerState.close() }
                }
            )
        },
        modifier = modifier
    ) {
        val headerTop = rememberGradientHeaderTopPadding()
        val contentTopPadding = headerTop + 4.dp
        val cs = MaterialTheme.colorScheme

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(cs.surface)
        ) {
            AnimatedContent(
                targetState = destination,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.985f, animationSpec = tween(200))) togetherWith
                        fadeOut(tween(130))
                },
                label = "playDestinationTransition",
            ) { activeDest ->
                if (activeDest == PlayDestination.DEVICE) {
                    DeviceContent(
                        context = context,
                        hasPermission = hasDevicePermission,
                        showMode = deviceShowMode,
                        showCarousel = deviceShowCarousel,
                        isGrid = isGrid,
                        searchQuery = searchQuery,
                        folders = deviceFolders,
                        media = deviceMedia,
                        subtitles = deviceSubtitles,
                        lyricSnippets = deviceLyricSnippets,
                        selectedFolder = selectedFolder,
                        currentPlayingId = nowPlayingItem?.mediaId,
                        isPlaying = isPlaying,
                        selectedIds = selectedIds,
                        isSelectionMode = isSelectionMode,
                        topContentPadding = contentTopPadding,
                        onRequestPermission = onRequestDevicePermission,
                        onSelectFolder = onDeviceFolderSelect,
                        onMediaClick = { media ->
                            if (isSelectionMode) toggleSelection(media.mediaId) else onDeviceMediaClick(media)
                        },
                        onMediaLongClick = { media -> enterSelection(media.mediaId) },
                        isMediaLiked = isDeviceMediaLiked,
                        onToggleDeviceLike = onToggleDeviceLike,
                        onPlayDeviceNext = onPlayDeviceNext,
                        onAddDeviceToQueue = onAddDeviceToQueue,
                        showMoveToVault = !vaultStealthEnabled,
                        onMoveMediaToVault = { media -> onMoveDeviceMediaToVault(listOf(media)) },
                        onRequestDeleteMedia = { media -> pendingDeleteMedia = listOf(media) },
                        onShowMediaInfo = { media -> infoDeviceMedia = media },
                        onEnsureBottomBarVisible = onEnsureBottomBarVisible,
                    )
                } else {
                    LibraryContent(
                        destination = activeDest,
                        items = items,
                        itemSubtitles = itemSubtitles,
                        itemLyricSnippets = itemLyricSnippets,
                        isGrid = isGrid && activeDest != PlayDestination.HOME,
                        nowPlayingItem = nowPlayingItem,
                        isPlaying = isPlaying,
                        likedIds = likedIds,
                        selectedIds = selectedIds,
                        isSelectionMode = isSelectionMode,
                        topContentPadding = contentTopPadding,
                        onTrackClick = { item ->
                            if (isSelectionMode) toggleSelection(item.mediaId) else onTrackClick(item)
                        },
                        onTrackLongClick = { item -> enterSelection(item.mediaId) },
                        onToggleLike = onToggleLike,
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        canMoveToVault = { item -> !vaultStealthEnabled && canMoveTrackToVault(item) },
                        onMoveToVault = { item -> onMoveTracksToVault(listOf(item)) },
                        onRequestDeleteTrack = { item ->
                            if (activeDest == PlayDestination.HOME) {
                                pendingDeleteTracks = listOf(item)
                            } else {
                                onDeleteTracks(listOf(item))
                            }
                        },
                        onShowTrackInfo = { item -> infoPlaybackItem = item },
                        onEnsureBottomBarVisible = onEnsureBottomBarVisible,
                    )
                }
            }

            if (isSelectionMode) {
                SettingsStyleTopBar(
                    title = "${selectedIds.size} ${stringResource(R.string.selected)}",
                    onBack = {
                        HapticUtil.performTabSelect(context, view)
                        selectedIds = emptySet()
                    },
                    navigationIconRes = R.drawable.ic_back,
                    navigationContentDescription = stringResource(R.string.close),
                    isSearchAllowed = false,
                    modifier = Modifier.align(Alignment.TopCenter),
                    actions = {
                        GlassActionButton(
                            iconRes = R.drawable.ic_delete_rounded,
                            contentDescription = stringResource(R.string.delete),
                            iconTint = cs.error,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                if (destination == PlayDestination.DEVICE) {
                                    pendingDeleteMedia = visibleDeviceMedia.filter { it.mediaId in selectedIds }
                                } else if (destination == PlayDestination.HOME) {
                                    pendingDeleteTracks = items.filter { it.mediaId in selectedIds }
                                } else {
                                    val selected = items.filter { it.mediaId in selectedIds }
                                    selectedIds = emptySet()
                                    onDeleteTracks(selected)
                                }
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Box {
                            GlassActionButton(
                                iconRes = R.drawable.ic_more_vert_rounded,
                                contentDescription = stringResource(R.string.more),
                                onClick = { selectionMenuExpanded = true }
                            )
                            DropdownMenu(
                                expanded = selectionMenuExpanded,
                                onDismissRequest = { selectionMenuExpanded = false }
                            ) {
                                if (!vaultStealthEnabled) {
                                    val hasMovableSelected = if (destination == PlayDestination.DEVICE) {
                                        visibleDeviceMedia.any { it.mediaId in selectedIds && it.type == PlaybackType.VIDEO }
                                    } else {
                                        items.any { it.mediaId in selectedIds && canMoveTrackToVault(it) }
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(R.string.move_to_vault),
                                                color = if (hasMovableSelected) {
                                                    MaterialTheme.colorScheme.onSurface
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                                }
                                            )
                                        },
                                        enabled = hasMovableSelected,
                                        leadingIcon = {
                                            Icon(
                                                painterResource(R.drawable.ic_lock),
                                                null,
                                                Modifier.size(20.dp),
                                                tint = if (hasMovableSelected) {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                                }
                                            )
                                        },
                                        onClick = {
                                            selectionMenuExpanded = false
                                            if (destination == PlayDestination.DEVICE) {
                                                val selected = visibleDeviceMedia.filter { it.mediaId in selectedIds }
                                                selectedIds = emptySet()
                                                onMoveDeviceMediaToVault(selected)
                                            } else {
                                                val selected = items.filter { it.mediaId in selectedIds }
                                                selectedIds = emptySet()
                                                onMoveTracksToVault(selected)
                                            }
                                        }
                                    )
                                }
                                val allVisibleIds = if (destination == PlayDestination.DEVICE) {
                                    visibleDeviceMedia.map { it.mediaId }.toSet()
                                } else {
                                    items.map { it.mediaId }.toSet()
                                }
                                val allSelected = allVisibleIds.isNotEmpty() && allVisibleIds.all { it in selectedIds }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (allSelected) R.string.deselect_all else R.string.select_all
                                            )
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.ic_select_all_rounded), null, Modifier.size(20.dp))
                                    },
                                    onClick = {
                                        selectionMenuExpanded = false
                                        selectedIds = if (allSelected) emptySet() else allVisibleIds
                                    }
                                )
                            }
                        }
                    }
                )
            } else {
                val folderSubtitle = if (destination == PlayDestination.DEVICE && selectedFolder != null) {
                    selectedFolder.trim('/').substringAfterLast('/').ifBlank { selectedFolder }
                } else {
                    null
                }
                val inSubfolder = destination == PlayDestination.DEVICE && selectedFolder != null

                SettingsStyleTopBar(
                    title = when (destination) {
                        PlayDestination.HOME -> stringResource(R.string.play)
                        PlayDestination.LIKED -> stringResource(R.string.liked)
                        PlayDestination.RECENT -> stringResource(R.string.recently_played)
                        PlayDestination.DEVICE -> stringResource(R.string.device_files_title)
                    },
                    subtitle = folderSubtitle,
                    onBack = {
                        HapticUtil.performTabSelect(context, view)
                        if (inSubfolder) {
                            onDeviceFolderSelect(null)
                        } else {
                            scope.launch { drawerState.open() }
                        }
                    },
                    navigationIconRes = if (inSubfolder) R.drawable.ic_back else R.drawable.ic_menu,
                    navigationContentDescription = stringResource(if (inSubfolder) R.string.back else R.string.more),
                    isSearchAllowed = true,
                    isSearchActive = searchActive,
                    searchQuery = searchQuery,
                    searchHint = stringResource(R.string.search),
                    onSearchActiveChange = { active ->
                        searchActive = active
                        if (!active) onSearchQueryChange("")
                    },
                    onSearchQueryChange = onSearchQueryChange,
                    modifier = Modifier.align(Alignment.TopCenter),
                    actions = {
                        if (!searchActive) {
                            if ((destination == PlayDestination.RECENT || destination == PlayDestination.LIKED) && items.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                GlassActionButton(
                                    iconRes = R.drawable.ic_delete_sweep_rounded,
                                    contentDescription = stringResource(R.string.clear_history),
                                    onClick = {
                                        HapticUtil.performToggle(context, view)
                                        showClearConfirm = true
                                    }
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            GlassActionButton(
                                iconRes = R.drawable.ic_tune,
                                contentDescription = stringResource(R.string.device_view_options),
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onOpenViewOptions()
                                }
                            )
                        }
                    }
                )
            }
        }
    }

    if (showClearConfirm) {
        val isLiked = destination == PlayDestination.LIKED
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = {
                Text(
                    text = if (isLiked) stringResource(R.string.liked) else stringResource(R.string.clear_history),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (isLiked) {
                        stringResource(R.string.confirm_delete_history_desc)
                    } else {
                        stringResource(R.string.clear_history_confirmation)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (pendingDeleteMedia.isNotEmpty()) {
        val targets = pendingDeleteMedia
        AlertDialog(
            onDismissRequest = { pendingDeleteMedia = emptyList() },
            title = {
                Text(text = stringResource(R.string.delete), fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = if (targets.size == 1) {
                        stringResource(R.string.delete_device_file_confirm)
                    } else {
                        stringResource(R.string.delete_device_files_confirm_multi, targets.size)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteMedia = emptyList()
                        selectedIds = emptySet()
                        onDeleteDeviceMedia(targets)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMedia = emptyList() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (pendingDeleteTracks.isNotEmpty()) {
        val targets = pendingDeleteTracks
        AlertDialog(
            onDismissRequest = { pendingDeleteTracks = emptyList() },
            title = {
                Text(text = stringResource(R.string.delete), fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = if (targets.size == 1) {
                        stringResource(R.string.delete_device_file_confirm)
                    } else {
                        stringResource(R.string.delete_device_files_confirm_multi, targets.size)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteTracks = emptyList()
                        selectedIds = emptySet()
                        onDeleteTracks(targets)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTracks = emptyList() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    infoPlaybackItem?.let { item ->
        MediaInfoModalBottomSheet(
            titleHint = item.title,
            isVideoHint = item.type == PlaybackType.VIDEO,
            isVault = item.isVault,
            loadDetails = { MediaInfoInspector.inspectPlaybackItem(context, item) },
            onDismiss = { infoPlaybackItem = null },
        )
    }

    infoDeviceMedia?.let { media ->
        MediaInfoModalBottomSheet(
            titleHint = media.title,
            isVideoHint = media.type == PlaybackType.VIDEO,
            isVault = false,
            loadDetails = { MediaInfoInspector.inspectDeviceMedia(context, media) },
            onDismiss = { infoDeviceMedia = null },
        )
    }
}

@Composable
private fun PlayExpressiveDrawerSheet(
    destination: PlayDestination,
    homeCount: Int,
    likedCount: Int,
    recentCount: Int,
    deviceCount: Int,
    onSelect: (PlayDestination) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ModalDrawerSheet(
        drawerContainerColor = cs.surfaceContainerLow,
        drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
        modifier = Modifier
            .width(308.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp)
        ) {
            // Expressive header container
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.primary,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_music_downloaded),
                                contentDescription = null,
                                tint = cs.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.play),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface
                        )
                        Text(
                            text = "${homeCount + deviceCount} ${stringResource(R.string.all).lowercase()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            val entries = listOf(
                DrawerEntry(PlayDestination.HOME, stringResource(R.string.play), R.drawable.ic_music_downloaded, homeCount),
                DrawerEntry(PlayDestination.LIKED, stringResource(R.string.liked), R.drawable.ic_favorite, likedCount),
                DrawerEntry(PlayDestination.RECENT, stringResource(R.string.recently_played), R.drawable.ic_history, recentCount),
                DrawerEntry(PlayDestination.DEVICE, stringResource(R.string.device_files_title), R.drawable.baseline_folder_24, deviceCount),
            )

            entries.forEach { entry ->
                val selected = destination == entry.destination
                NavigationDrawerItem(
                    label = {
                        Text(
                            text = entry.title,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    icon = {
                        Icon(
                            painter = painterResource(entry.iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                    },
                    badge = if (entry.count > 0) {
                        {
                            Surface(
                                shape = CircleShape,
                                color = if (selected) cs.primary else cs.surfaceContainerHighest
                            ) {
                                Text(
                                    text = entry.count.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    } else null,
                    selected = selected,
                    onClick = { onSelect(entry.destination) },
                    shape = RoundedCornerShape(18.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = cs.primaryContainer,
                        selectedIconColor = cs.onPrimaryContainer,
                        selectedTextColor = cs.onPrimaryContainer,
                        unselectedContainerColor = cs.surfaceContainerLow,
                        unselectedIconColor = cs.onSurfaceVariant,
                        unselectedTextColor = cs.onSurface
                    ),
                    modifier = Modifier.padding(vertical = 3.dp)
                )
            }
        }
    }
}

private data class DrawerEntry(
    val destination: PlayDestination,
    val title: String,
    @param:DrawableRes val iconRes: Int,
    val count: Int,
)

@Composable
private fun ColumnScope.PlayItemOverflowMenu(
    isLiked: Boolean,
    canMoveToVault: Boolean,
    onDismiss: () -> Unit,
    onInfo: () -> Unit,
    onToggleLike: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onMoveToVault: () -> Unit,
    onDelete: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.info)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_info), contentDescription = null) },
        onClick = {
            onDismiss()
            onInfo()
        }
    )
    DropdownMenuItem(
        text = { Text(stringResource(if (isLiked) R.string.remove_from_liked else R.string.add_to_liked)) },
        onClick = {
            onDismiss()
            onToggleLike()
        }
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.play_next)) },
        onClick = {
            onDismiss()
            onPlayNext()
        }
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.add_to_queue)) },
        onClick = {
            onDismiss()
            onAddToQueue()
        }
    )
    if (canMoveToVault) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.move_to_vault)) },
            onClick = {
                onDismiss()
                onMoveToVault()
            }
        )
    }
    DropdownMenuItem(
        text = { Text(stringResource(R.string.delete)) },
        onClick = {
            onDismiss()
            onDelete()
        }
    )
}

@Composable
private fun LibraryContent(
    destination: PlayDestination,
    items: List<PlaybackItem>,
    itemSubtitles: Map<String, String>,
    itemLyricSnippets: Map<String, String>,
    isGrid: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    likedIds: Set<String>,
    selectedIds: Set<String>,
    isSelectionMode: Boolean,
    topContentPadding: Dp,
    onTrackClick: (PlaybackItem) -> Unit,
    onTrackLongClick: (PlaybackItem) -> Unit,
    onToggleLike: (PlaybackItem) -> Unit,
    onPlayNext: (PlaybackItem) -> Unit,
    onAddToQueue: (PlaybackItem) -> Unit,
    canMoveToVault: (PlaybackItem) -> Boolean,
    onMoveToVault: (PlaybackItem) -> Unit,
    onRequestDeleteTrack: (PlaybackItem) -> Unit,
    onShowTrackInfo: (PlaybackItem) -> Unit,
    onEnsureBottomBarVisible: () -> Unit = {},
) {
    if (items.isEmpty()) {
        LaunchedEffect(destination) {
            onEnsureBottomBarVisible()
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topContentPadding, start = 32.dp, end = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    painter = painterResource(
                        when (destination) {
                            PlayDestination.LIKED -> R.drawable.ic_favorite_border
                            PlayDestination.RECENT -> R.drawable.ic_history
                            else -> R.drawable.ic_music_downloaded
                        }
                    ),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = when (destination) {
                        PlayDestination.LIKED -> stringResource(R.string.liked_empty_title)
                        PlayDestination.RECENT -> stringResource(R.string.no_recent_plays)
                        else -> stringResource(R.string.play_something_hint)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    val playLayoutBoundsTransform = remember {
        BoundsTransform { _, _ -> spring(dampingRatio = 0.84f, stiffness = 360f) }
    }
    @OptIn(ExperimentalSharedTransitionApi::class)
    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
    AnimatedContent(
        targetState = isGrid,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
        label = "play_library_layout_morph",
        modifier = Modifier.fillMaxSize(),
    ) { targetGrid ->
    if (targetGrid) {
        val uniqueItems = remember(items) { items.distinctBy { it.mediaId } }
        val gridState = rememberLazyGridState()
        LaunchedEffect(gridState, uniqueItems.size) {
            snapshotFlow { !gridState.canScrollBackward && !gridState.canScrollForward }
                .distinctUntilChanged()
                .collect { fitsOnScreen ->
                    if (fitsOnScreen) onEnsureBottomBarVisible()
                }
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = 150.dp),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = topContentPadding,
                bottom = 96.dp
            ),
            modifier = Modifier.fillMaxSize()
        ) {
            items(uniqueItems.size, key = { index -> uniqueItems[index].mediaId }) { index ->
                val item = uniqueItems[index]
                val cardMod = with(this@SharedTransitionLayout) {
                    Modifier.sharedBounds(
                        sharedContentState = rememberSharedContentState(key = "play_lib_card_${item.mediaId}"),
                        animatedVisibilityScope = this@AnimatedContent,
                        boundsTransform = playLayoutBoundsTransform,
                        clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(16.dp)),
                    )
                }
                PlayTrackGridItem(
                    title = item.title,
                    modifier = cardMod,
                    subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                    lyricSnippet = itemLyricSnippets[item.mediaId],
                    artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                    fallbackArtworkUri = item.localUri,
                    durationText = item.durationMs?.toStringTimeStamp(),
                    isVideo = item.type == PlaybackType.VIDEO,
                    isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                    isSelected = item.mediaId in selectedIds,
                    isSelectionMode = isSelectionMode,
                    onClick = { onTrackClick(item) },
                    onLongClick = { onTrackLongClick(item) },
                    menuContent = { onDismiss ->
                        PlayItemOverflowMenu(
                            isLiked = item.mediaId in likedIds,
                            canMoveToVault = canMoveToVault(item),
                            onDismiss = onDismiss,
                            onInfo = { onShowTrackInfo(item) },
                            onToggleLike = { onToggleLike(item) },
                            onPlayNext = { onPlayNext(item) },
                            onAddToQueue = { onAddToQueue(item) },
                            onMoveToVault = { onMoveToVault(item) },
                            onDelete = { onRequestDeleteTrack(item) },
                        )
                    }
                )
            }
        }
    } else if (destination == PlayDestination.HOME) {
        val videoItems = remember(items) { items.filter { it.type == PlaybackType.VIDEO }.distinctBy { it.mediaId } }
        val audioItems = remember(items) { items.filter { it.type == PlaybackType.AUDIO }.distinctBy { it.mediaId } }
        val homeListState = rememberLazyListState()
        LaunchedEffect(homeListState, videoItems.size, audioItems.size) {
            snapshotFlow { !homeListState.canScrollBackward && !homeListState.canScrollForward }
                .distinctUntilChanged()
                .collect { fitsOnScreen ->
                    if (fitsOnScreen) onEnsureBottomBarVisible()
                }
        }
        LazyColumn(
            state = homeListState,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topContentPadding,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (videoItems.isNotEmpty()) {
                item(key = "home_video_header") {
                    PlaySectionHeader(
                        title = stringResource(R.string.video),
                        count = videoItems.size
                    )
                }
                itemsIndexed(videoItems, key = { _, item -> "video_${item.mediaId}" }) { index, item ->
                    val rowShape = segmentedItemShape(index, videoItems.size)
                    val cardMod = with(this@SharedTransitionLayout) {
                        Modifier.sharedBounds(
                            sharedContentState = rememberSharedContentState(key = "play_lib_card_${item.mediaId}"),
                            animatedVisibilityScope = this@AnimatedContent,
                            boundsTransform = playLayoutBoundsTransform,
                            clipInOverlayDuringTransition = OverlayClip(rowShape),
                        )
                    }
                    PlayTrackRow(
                        title = item.title,
                        modifier = cardMod,
                        subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                        lyricSnippet = itemLyricSnippets[item.mediaId],
                        artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                        fallbackArtworkUri = item.localUri,
                        durationText = item.durationMs?.toStringTimeStamp(),
                        formatBadge = extractFormatBadge(item.localUri),
                        isVideo = true,
                        isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                        isSelected = item.mediaId in selectedIds,
                        isSelectionMode = isSelectionMode,
                        shape = rowShape,
                        onClick = { onTrackClick(item) },
                        onLongClick = { onTrackLongClick(item) },
                        menuContent = { onDismiss ->
                            PlayItemOverflowMenu(
                                isLiked = item.mediaId in likedIds,
                                canMoveToVault = canMoveToVault(item),
                                onDismiss = onDismiss,
                                onInfo = { onShowTrackInfo(item) },
                                onToggleLike = { onToggleLike(item) },
                                onPlayNext = { onPlayNext(item) },
                                onAddToQueue = { onAddToQueue(item) },
                                onMoveToVault = { onMoveToVault(item) },
                                onDelete = { onRequestDeleteTrack(item) },
                            )
                        }
                    )
                }
            }

            if (videoItems.isNotEmpty() && audioItems.isNotEmpty()) {
                item(key = "home_section_spacer") {
                    Spacer(Modifier.height(10.dp))
                }
            }

            if (audioItems.isNotEmpty()) {
                item(key = "home_audio_header") {
                    PlaySectionHeader(
                        title = stringResource(R.string.audio),
                        count = audioItems.size
                    )
                }
                itemsIndexed(audioItems, key = { _, item -> "audio_${item.mediaId}" }) { index, item ->
                    val rowShape = segmentedItemShape(index, audioItems.size)
                    val cardMod = with(this@SharedTransitionLayout) {
                        Modifier.sharedBounds(
                            sharedContentState = rememberSharedContentState(key = "play_lib_card_${item.mediaId}"),
                            animatedVisibilityScope = this@AnimatedContent,
                            boundsTransform = playLayoutBoundsTransform,
                            clipInOverlayDuringTransition = OverlayClip(rowShape),
                        )
                    }
                    PlayTrackRow(
                        title = item.title,
                        modifier = cardMod,
                        subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                        lyricSnippet = itemLyricSnippets[item.mediaId],
                        artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                        fallbackArtworkUri = item.localUri,
                        durationText = item.durationMs?.toStringTimeStamp(),
                        formatBadge = extractFormatBadge(item.localUri),
                        isVideo = false,
                        isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                        isSelected = item.mediaId in selectedIds,
                        isSelectionMode = isSelectionMode,
                        shape = rowShape,
                        onClick = { onTrackClick(item) },
                        onLongClick = { onTrackLongClick(item) },
                        menuContent = { onDismiss ->
                            PlayItemOverflowMenu(
                                isLiked = item.mediaId in likedIds,
                                canMoveToVault = false,
                                onDismiss = onDismiss,
                                onInfo = { onShowTrackInfo(item) },
                                onToggleLike = { onToggleLike(item) },
                                onPlayNext = { onPlayNext(item) },
                                onAddToQueue = { onAddToQueue(item) },
                                onMoveToVault = {},
                                onDelete = { onRequestDeleteTrack(item) },
                            )
                        }
                    )
                }
            }
        }
    } else {
        // LIKED & RECENTLY PLAYED — clean compact Settings-style segmented containers
        val uniqueItems = remember(items) { items.distinctBy { it.mediaId } }
        val listState = rememberLazyListState()
        LaunchedEffect(listState, uniqueItems.size) {
            snapshotFlow { !listState.canScrollBackward && !listState.canScrollForward }
                .distinctUntilChanged()
                .collect { fitsOnScreen ->
                    if (fitsOnScreen) onEnsureBottomBarVisible()
                }
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topContentPadding,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "library_section_header") {
                PlaySectionHeader(
                    title = when (destination) {
                        PlayDestination.LIKED -> stringResource(R.string.liked)
                        PlayDestination.RECENT -> stringResource(R.string.recently_played)
                        else -> stringResource(R.string.play)
                    },
                    count = uniqueItems.size
                )
            }

            itemsIndexed(uniqueItems, key = { _, item -> item.mediaId }) { index, item ->
                val rowShape = segmentedItemShape(index, uniqueItems.size)
                val cardMod = with(this@SharedTransitionLayout) {
                    Modifier.sharedBounds(
                        sharedContentState = rememberSharedContentState(key = "play_lib_card_${item.mediaId}"),
                        animatedVisibilityScope = this@AnimatedContent,
                        boundsTransform = playLayoutBoundsTransform,
                        clipInOverlayDuringTransition = OverlayClip(rowShape),
                    )
                }
                PlayTrackRow(
                    title = item.title,
                    modifier = cardMod,
                    subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                    lyricSnippet = itemLyricSnippets[item.mediaId],
                    artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                    fallbackArtworkUri = item.localUri,
                    durationText = item.durationMs?.toStringTimeStamp(),
                    formatBadge = extractFormatBadge(item.localUri),
                    isVideo = item.type == PlaybackType.VIDEO,
                    isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                    isSelected = item.mediaId in selectedIds,
                    isSelectionMode = isSelectionMode,
                    shape = rowShape,
                    onClick = { onTrackClick(item) },
                    onLongClick = { onTrackLongClick(item) },
                    menuContent = { onDismiss ->
                        PlayItemOverflowMenu(
                            isLiked = item.mediaId in likedIds,
                            canMoveToVault = canMoveToVault(item),
                            onDismiss = onDismiss,
                            onInfo = { onShowTrackInfo(item) },
                            onToggleLike = { onToggleLike(item) },
                            onPlayNext = { onPlayNext(item) },
                            onAddToQueue = { onAddToQueue(item) },
                            onMoveToVault = { onMoveToVault(item) },
                            onDelete = { onRequestDeleteTrack(item) },
                        )
                    }
                )
            }
        }
    }
    }
    }
}

@Composable
private fun DeviceFolderCarouselRow(
    context: Context,
    folders: List<DeviceFolder>,
    selectedFolder: String?,
    onSelectFolder: (String?) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        item {
            FilterChip(
                selected = selectedFolder == null,
                onClick = { onSelectFolder(null) },
                label = { Text(stringResource(R.string.device_files_all_folders)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
        items(folders, key = { it.path }) { folder ->
            FilterChip(
                selected = selectedFolder == folder.path,
                onClick = { onSelectFolder(if (selectedFolder == folder.path) null else folder.path) },
                label = { Text("${folder.label(context)} (${folder.items.size})") }
            )
        }
    }
}

@Composable
private fun DeviceContent(
    context: Context,
    hasPermission: Boolean,
    showMode: DeviceShowMode,
    showCarousel: Boolean,
    isGrid: Boolean,
    searchQuery: String,
    folders: List<DeviceFolder>,
    media: List<DeviceMedia>,
    subtitles: Map<String, String>,
    lyricSnippets: Map<String, String>,
    selectedFolder: String?,
    currentPlayingId: String?,
    isPlaying: Boolean,
    selectedIds: Set<String>,
    isSelectionMode: Boolean,
    topContentPadding: Dp,
    onRequestPermission: () -> Unit,
    onSelectFolder: (String?) -> Unit,
    onMediaClick: (DeviceMedia) -> Unit,
    onMediaLongClick: (DeviceMedia) -> Unit,
    isMediaLiked: (DeviceMedia) -> Boolean,
    onToggleDeviceLike: (DeviceMedia) -> Unit,
    onPlayDeviceNext: (DeviceMedia) -> Unit,
    onAddDeviceToQueue: (DeviceMedia) -> Unit,
    showMoveToVault: Boolean = true,
    onMoveMediaToVault: (DeviceMedia) -> Unit,
    onRequestDeleteMedia: (DeviceMedia) -> Unit,
    onShowMediaInfo: (DeviceMedia) -> Unit,
    onEnsureBottomBarVisible: () -> Unit = {},
) {
    LaunchedEffect(media.size, folders.size, selectedFolder, hasPermission) {
        if (!hasPermission || (media.isEmpty() && folders.isEmpty())) {
            onEnsureBottomBarVisible()
        }
    }
    if (!hasPermission) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topContentPadding, start = 24.dp, end = 24.dp, bottom = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    painter = painterResource(R.drawable.ic_downloads),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.request_permission_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRequestPermission) {
                    Text(stringResource(R.string.device_files_permission_grant))
                }
            }
        }
        return
    }

    val showCarouselRow = showCarousel && folders.size > 1 && searchQuery.isBlank()

    fun LazyListScope.addCarouselIfVisible() {
        if (showCarouselRow) {
            item(key = "device_carousel") {
                DeviceFolderCarouselRow(
                    context = context,
                    folders = folders,
                    selectedFolder = selectedFolder,
                    onSelectFolder = onSelectFolder
                )
            }
        }
    }

    fun LazyGridScope.addGridCarouselIfVisible() {
        if (showCarouselRow) {
            item(key = "device_carousel_grid", span = { GridItemSpan(maxLineSpan) }) {
                DeviceFolderCarouselRow(
                    context = context,
                    folders = folders,
                    selectedFolder = selectedFolder,
                    onSelectFolder = onSelectFolder
                )
            }
        }
    }

    val showingFolderList = searchQuery.isBlank() &&
        selectedFolder == null &&
        showMode == DeviceShowMode.FOLDERS

    if (showingFolderList) {
        if (folders.isEmpty()) {
            DeviceEmptyBox(topContentPadding)
        } else if (isGrid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 156.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topContentPadding, bottom = 96.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                addGridCarouselIfVisible()
                items(folders, key = { it.path }) { folder ->
                    DeviceFolderGridCard(
                        title = folder.label(context),
                        detail = folder.detail(context),
                        onClick = { onSelectFolder(folder.path) }
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topContentPadding, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                addCarouselIfVisible()
                item(key = "device_folders_header") {
                    PlaySectionHeader(
                        title = stringResource(R.string.device_show_folders),
                        count = folders.size
                    )
                }
                itemsIndexed(folders, key = { _, folder -> folder.path }) { index, folder ->
                    DeviceFolderRow(
                        title = folder.label(context),
                        detail = folder.detail(context),
                        shape = segmentedItemShape(index, folders.size),
                        onClick = { onSelectFolder(folder.path) }
                    )
                }
            }
        }
        return
    }

    val showingGroupedFolders = searchQuery.isBlank() &&
        selectedFolder == null &&
        showMode == DeviceShowMode.ALL_FOLDERS

    if (showingGroupedFolders) {
        if (folders.isEmpty()) {
            DeviceEmptyBox(topContentPadding)
        } else if (isGrid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topContentPadding, bottom = 96.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                addGridCarouselIfVisible()
                folders.forEach { folder ->
                    item(key = "grid_hdr_${folder.path}", span = { GridItemSpan(maxLineSpan) }) {
                        PlaySectionHeader(title = folder.label(context), count = folder.items.size)
                    }
                    items(folder.items, key = { "grid_${folder.path}_${it.mediaId}" }) { item ->
                        PlayTrackGridItem(
                            title = item.title,
                            subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                            artworkUri = item.filePath ?: item.contentUri.toString(),
                            fallbackArtworkUri = item.albumArtUri?.toString(),
                            durationText = item.durationMs.takeIf { it > 0L }?.toStringTimeStamp(),
                            isVideo = item.type == PlaybackType.VIDEO,
                            isPlaying = currentPlayingId == item.mediaId && isPlaying,
                            isSelected = item.mediaId in selectedIds,
                            isSelectionMode = isSelectionMode,
                            onClick = { onMediaClick(item) },
                            onLongClick = { onMediaLongClick(item) },
                            menuContent = { onDismiss ->
                                PlayItemOverflowMenu(
                                    isLiked = isMediaLiked(item),
                                    canMoveToVault = showMoveToVault && item.type == PlaybackType.VIDEO,
                                    onDismiss = onDismiss,
                                    onInfo = { onShowMediaInfo(item) },
                                    onToggleLike = { onToggleDeviceLike(item) },
                                    onPlayNext = { onPlayDeviceNext(item) },
                                    onAddToQueue = { onAddDeviceToQueue(item) },
                                    onMoveToVault = { onMoveMediaToVault(item) },
                                    onDelete = { onRequestDeleteMedia(item) },
                                )
                            }
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topContentPadding, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                addCarouselIfVisible()
                folders.forEachIndexed { folderIdx, folder ->
                    item(key = "hdr_${folder.path}") {
                        if (folderIdx > 0) Spacer(Modifier.height(10.dp))
                        PlaySectionHeader(title = folder.label(context), count = folder.items.size)
                    }
                    val uniqueFolderItems = folder.items.distinctBy { it.mediaId }
                    itemsIndexed(uniqueFolderItems, key = { _, item -> "all_${folder.path}_${item.mediaId}" }) { idx, item ->
                        DeviceMediaRowItem(
                            item = item,
                            subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist ?: item.album,
                            lyricSnippet = lyricSnippets[item.mediaId],
                            isPlaying = currentPlayingId == item.mediaId && isPlaying,
                            isSelected = item.mediaId in selectedIds,
                            isSelectionMode = isSelectionMode,
                            shape = segmentedItemShape(idx, uniqueFolderItems.size),
                            onClick = { onMediaClick(item) },
                            onLongClick = { onMediaLongClick(item) },
                            menuContent = { onDismiss ->
                                PlayItemOverflowMenu(
                                    isLiked = isMediaLiked(item),
                                    canMoveToVault = showMoveToVault && item.type == PlaybackType.VIDEO,
                                    onDismiss = onDismiss,
                                    onInfo = { onShowMediaInfo(item) },
                                    onToggleLike = { onToggleDeviceLike(item) },
                                    onPlayNext = { onPlayDeviceNext(item) },
                                    onAddToQueue = { onAddDeviceToQueue(item) },
                                    onMoveToVault = { onMoveMediaToVault(item) },
                                    onDelete = { onRequestDeleteMedia(item) },
                                )
                            }
                        )
                    }
                }
            }
        }
        return
    }

    // Scoped subfolder view OR FILES mode OR active search
    if (media.isEmpty()) {
        DeviceEmptyBox(topContentPadding)
    } else {
        val uniqueMedia = remember(media) { media.distinctBy { it.mediaId } }
        val deviceBoundsTransform = remember {
            BoundsTransform { _, _ -> spring(dampingRatio = 0.84f, stiffness = 360f) }
        }
        @OptIn(ExperimentalSharedTransitionApi::class)
        SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = isGrid,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                label = "device_files_layout_morph",
                modifier = Modifier.fillMaxSize(),
            ) { targetGrid ->
                if (targetGrid) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topContentPadding, bottom = 96.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        addGridCarouselIfVisible()
                        items(uniqueMedia.size, key = { index -> uniqueMedia[index].mediaId }) { index ->
                            val item = uniqueMedia[index]
                            val cardMod = with(this@SharedTransitionLayout) {
                                Modifier.sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = "device_card_${item.mediaId}"),
                                    animatedVisibilityScope = this@AnimatedContent,
                                    boundsTransform = deviceBoundsTransform,
                                    clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(16.dp)),
                                )
                            }
                            PlayTrackGridItem(
                                title = item.title,
                                modifier = cardMod,
                                subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                                lyricSnippet = lyricSnippets[item.mediaId],
                                artworkUri = item.filePath ?: item.contentUri.toString(),
                                fallbackArtworkUri = item.albumArtUri?.toString(),
                                durationText = item.durationMs.takeIf { it > 0L }?.toStringTimeStamp(),
                                isVideo = item.type == PlaybackType.VIDEO,
                                isPlaying = currentPlayingId == item.mediaId && isPlaying,
                                isSelected = item.mediaId in selectedIds,
                                isSelectionMode = isSelectionMode,
                                onClick = { onMediaClick(item) },
                                onLongClick = { onMediaLongClick(item) },
                                menuContent = { onDismiss ->
                                    PlayItemOverflowMenu(
                                        isLiked = isMediaLiked(item),
                                        canMoveToVault = showMoveToVault && item.type == PlaybackType.VIDEO,
                                        onDismiss = onDismiss,
                                        onInfo = { onShowMediaInfo(item) },
                                        onToggleLike = { onToggleDeviceLike(item) },
                                        onPlayNext = { onPlayDeviceNext(item) },
                                        onAddToQueue = { onAddDeviceToQueue(item) },
                                        onMoveToVault = { onMoveMediaToVault(item) },
                                        onDelete = { onRequestDeleteMedia(item) },
                                    )
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topContentPadding, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        addCarouselIfVisible()
                        itemsIndexed(uniqueMedia, key = { _, item -> item.mediaId }) { index, item ->
                            val rowShape = segmentedItemShape(index, uniqueMedia.size)
                            val cardMod = with(this@SharedTransitionLayout) {
                                Modifier.sharedBounds(
                                    sharedContentState = rememberSharedContentState(key = "device_card_${item.mediaId}"),
                                    animatedVisibilityScope = this@AnimatedContent,
                                    boundsTransform = deviceBoundsTransform,
                                    clipInOverlayDuringTransition = OverlayClip(rowShape),
                                )
                            }
                            DeviceMediaRowItem(
                                item = item,
                                modifier = cardMod,
                                subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist ?: item.album,
                                lyricSnippet = lyricSnippets[item.mediaId],
                                isPlaying = currentPlayingId == item.mediaId && isPlaying,
                                isSelected = item.mediaId in selectedIds,
                                isSelectionMode = isSelectionMode,
                                shape = rowShape,
                                onClick = { onMediaClick(item) },
                                onLongClick = { onMediaLongClick(item) },
                                menuContent = { onDismiss ->
                                    PlayItemOverflowMenu(
                                        isLiked = isMediaLiked(item),
                                        canMoveToVault = showMoveToVault && item.type == PlaybackType.VIDEO,
                                        onDismiss = onDismiss,
                                        onInfo = { onShowMediaInfo(item) },
                                        onToggleLike = { onToggleDeviceLike(item) },
                                        onPlayNext = { onPlayDeviceNext(item) },
                                        onAddToQueue = { onAddDeviceToQueue(item) },
                                        onMoveToVault = { onMoveMediaToVault(item) },
                                        onDelete = { onRequestDeleteMedia(item) },
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceEmptyBox(topContentPadding: Dp = 0.dp) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topContentPadding, start = 32.dp, end = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(R.string.device_files_empty_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DeviceMediaRowItem(
    item: DeviceMedia,
    subtitle: String?,
    lyricSnippet: String? = null,
    isPlaying: Boolean,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    menuContent: @Composable ColumnScope.(onDismiss: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayTrackRow(
        title = item.title,
        modifier = modifier,
        subtitle = subtitle,
        lyricSnippet = lyricSnippet,
        artworkUri = item.filePath ?: item.contentUri.toString(),
        fallbackArtworkUri = item.albumArtUri?.toString(),
        durationText = item.durationMs.takeIf { it > 0L }?.toStringTimeStamp(),
        formatBadge = extractFormatBadge(item.filePath ?: item.displayName, item.mimeType),
        isVideo = item.type == PlaybackType.VIDEO,
        isPlaying = isPlaying,
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        shape = shape,
        onClick = onClick,
        onLongClick = onLongClick,
        menuContent = menuContent,
    )
}

@Composable
private fun DeviceFolderRow(
    title: String,
    detail: String,
    shape: Shape,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 520f),
        label = "folderRowScale",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_folder_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.5.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun DeviceFolderGridCard(
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(6.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_folder_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun extractFormatBadge(pathOrUri: String?, mimeType: String? = null): String? {
    val clean = pathOrUri?.substringBefore('?')?.substringBefore('#')
    val ext = clean?.substringAfterLast('/', clean)?.substringAfterLast('.', "")
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= 5 && it.all { ch -> ch.isLetterOrDigit() } }
        ?.uppercase()
    if (ext != null) return ext
    val mimeSub = mimeType?.substringAfter('/', "")?.substringBefore(';')
        ?.trim()?.uppercase()
    return when (mimeSub) {
        "MPEG" -> "MP3"
        "MP4" -> "MP4"
        "WEBM" -> "WEBM"
        "X-MATROSKA", "MATROSKA" -> "MKV"
        "OGG", "OPUS" -> "OPUS"
        "FLAC" -> "FLAC"
        "AAC", "MP4A-LATM" -> "M4A"
        else -> null
    }
}
