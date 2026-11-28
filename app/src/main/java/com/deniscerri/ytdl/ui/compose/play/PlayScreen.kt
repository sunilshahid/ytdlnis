package com.deniscerri.ytdl.ui.compose.play

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
    deviceFolders: List<DeviceFolder>,
    deviceMedia: List<DeviceMedia>,
    deviceSubtitles: Map<String, String>,
    selectedFolder: String?,
    hasDevicePermission: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    homeCount: Int,
    likedCount: Int,
    recentCount: Int,
    deviceCount: Int,
    onSelectDestination: (PlayDestination) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenViewOptions: () -> Unit,
    onClearHistory: () -> Unit,
    onTrackClick: (PlaybackItem) -> Unit,
    onTrackMenuClick: (PlaybackItem) -> Unit,
    onDeviceFolderSelect: (String?) -> Unit,
    onDeviceMediaClick: (DeviceMedia) -> Unit,
    onDeviceMediaMenuClick: (DeviceMedia) -> Unit,
    onRequestDevicePermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var searchActive by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    BackHandler(
        enabled = drawerState.isOpen || searchActive || (destination == PlayDestination.DEVICE && selectedFolder != null)
    ) {
        when {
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
            if (destination == PlayDestination.DEVICE) {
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
                    selectedFolder = selectedFolder,
                    currentPlayingId = nowPlayingItem?.mediaId,
                    isPlaying = isPlaying,
                    topContentPadding = contentTopPadding,
                    onRequestPermission = onRequestDevicePermission,
                    onSelectFolder = onDeviceFolderSelect,
                    onMediaClick = onDeviceMediaClick,
                    onMediaMenuClick = onDeviceMediaMenuClick,
                )
            } else {
                LibraryContent(
                    destination = destination,
                    items = items,
                    itemSubtitles = itemSubtitles,
                    isGrid = isGrid && destination != PlayDestination.HOME,
                    nowPlayingItem = nowPlayingItem,
                    isPlaying = isPlaying,
                    topContentPadding = contentTopPadding,
                    onTrackClick = onTrackClick,
                    onTrackMenuClick = onTrackMenuClick,
                )
            }

            val folderSubtitle = if (destination == PlayDestination.DEVICE && selectedFolder != null) {
                selectedFolder.trim('/').substringAfterLast('/').ifBlank { selectedFolder }
            } else {
                null
            }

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
                    scope.launch { drawerState.open() }
                },
                navigationIconRes = R.drawable.ic_menu,
                navigationContentDescription = stringResource(R.string.more),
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
                            GlassActionButton(
                                iconRes = R.drawable.ic_delete_sweep_rounded,
                                contentDescription = stringResource(R.string.clear_history),
                                onClick = {
                                    HapticUtil.performToggle(context, view)
                                    showClearConfirm = true
                                }
                            )
                        }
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
private fun LibraryContent(
    destination: PlayDestination,
    items: List<PlaybackItem>,
    itemSubtitles: Map<String, String>,
    isGrid: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    topContentPadding: Dp,
    onTrackClick: (PlaybackItem) -> Unit,
    onTrackMenuClick: (PlaybackItem) -> Unit,
) {
    if (items.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topContentPadding),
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    if (isGrid) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = topContentPadding,
                bottom = 24.dp
            ),
            modifier = Modifier.fillMaxSize()
        ) {
            items(items.size, key = { index -> "${items[index].mediaId}_$index" }) { index ->
                val item = items[index]
                PlayTrackGridItem(
                    title = item.title,
                    subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                    artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                    fallbackArtworkUri = item.localUri,
                    durationText = item.durationMs?.toStringTimeStamp(),
                    isVideo = item.type == PlaybackType.VIDEO,
                    isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                    onClick = { onTrackClick(item) },
                    onMenuClick = { onTrackMenuClick(item) }
                )
            }
        }
    } else if (destination == PlayDestination.HOME) {
        val videoItems = remember(items) { items.filter { it.type == PlaybackType.VIDEO } }
        val audioItems = remember(items) { items.filter { it.type == PlaybackType.AUDIO } }
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topContentPadding,
                bottom = 24.dp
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
                itemsIndexed(videoItems, key = { index, item -> "video_${item.mediaId}_$index" }) { index, item ->
                    PlayTrackRow(
                        title = item.title,
                        subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                        artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                        fallbackArtworkUri = item.localUri,
                        durationText = item.durationMs?.toStringTimeStamp(),
                        formatBadge = extractFormatBadge(item.localUri),
                        isVideo = true,
                        isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                        shape = segmentedItemShape(index, videoItems.size),
                        onClick = { onTrackClick(item) },
                        onMenuClick = { onTrackMenuClick(item) }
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
                itemsIndexed(audioItems, key = { index, item -> "audio_${item.mediaId}_$index" }) { index, item ->
                    PlayTrackRow(
                        title = item.title,
                        subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                        artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                        fallbackArtworkUri = item.localUri,
                        durationText = item.durationMs?.toStringTimeStamp(),
                        formatBadge = extractFormatBadge(item.localUri),
                        isVideo = false,
                        isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                        shape = segmentedItemShape(index, audioItems.size),
                        onClick = { onTrackClick(item) },
                        onMenuClick = { onTrackMenuClick(item) }
                    )
                }
            }
        }
    } else {
        // LIKED & RECENTLY PLAYED — clean compact Settings-style segmented containers
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topContentPadding,
                bottom = 24.dp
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
                    count = items.size
                )
            }

            itemsIndexed(items, key = { index, item -> "${item.mediaId}_$index" }) { index, item ->
                PlayTrackRow(
                    title = item.title,
                    subtitle = itemSubtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                    artworkUri = item.artworkUri?.takeIf { it.isNotBlank() } ?: item.localUri,
                    fallbackArtworkUri = item.localUri,
                    durationText = item.durationMs?.toStringTimeStamp(),
                    formatBadge = extractFormatBadge(item.localUri),
                    isVideo = item.type == PlaybackType.VIDEO,
                    isPlaying = nowPlayingItem?.mediaId == item.mediaId && isPlaying,
                    shape = segmentedItemShape(index, items.size),
                    onClick = { onTrackClick(item) },
                    onMenuClick = { onTrackMenuClick(item) }
                )
            }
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
    selectedFolder: String?,
    currentPlayingId: String?,
    isPlaying: Boolean,
    topContentPadding: Dp,
    onRequestPermission: () -> Unit,
    onSelectFolder: (String?) -> Unit,
    onMediaClick: (DeviceMedia) -> Unit,
    onMediaMenuClick: (DeviceMedia) -> Unit,
) {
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRequestPermission) {
                    Text(stringResource(R.string.device_files_permission_grant))
                }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topContentPadding)
    ) {
        if (showCarousel && folders.size > 1 && searchQuery.isBlank()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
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

        val showingFolderList = searchQuery.isBlank() &&
            selectedFolder == null &&
            showMode == DeviceShowMode.FOLDERS

        if (showingFolderList) {
            if (folders.isEmpty()) {
                DeviceEmptyBox()
            } else if (isGrid) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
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
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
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
                DeviceEmptyBox()
            } else if (isGrid) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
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
                                onClick = { onMediaClick(item) },
                                onMenuClick = { onMediaMenuClick(item) }
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    folders.forEachIndexed { folderIdx, folder ->
                        item(key = "hdr_${folder.path}") {
                            if (folderIdx > 0) Spacer(Modifier.height(10.dp))
                            PlaySectionHeader(title = folder.label(context), count = folder.items.size)
                        }
                        itemsIndexed(folder.items, key = { idx, item -> "all_${folder.path}_${item.mediaId}_$idx" }) { idx, item ->
                            DeviceMediaRowItem(
                                item = item,
                                subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist ?: item.album,
                                isPlaying = currentPlayingId == item.mediaId,
                                shape = segmentedItemShape(idx, folder.items.size),
                                onClick = { onMediaClick(item) },
                                onMenuClick = { onMediaMenuClick(item) }
                            )
                        }
                    }
                }
            }
            return
        }

        // Scoped folder view OR FILES mode OR active search
        if (selectedFolder != null && searchQuery.isBlank()) {
            Surface(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(CircleShape)
                    .clickable { onSelectFolder(null) },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_back),
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.device_files_all_folders),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        if (media.isEmpty()) {
            DeviceEmptyBox()
        } else if (isGrid) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(media.size, key = { index -> "${media[index].mediaId}_$index" }) { index ->
                    val item = media[index]
                    PlayTrackGridItem(
                        title = item.title,
                        subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist,
                        artworkUri = item.filePath ?: item.contentUri.toString(),
                        fallbackArtworkUri = item.albumArtUri?.toString(),
                        durationText = item.durationMs.takeIf { it > 0L }?.toStringTimeStamp(),
                        isVideo = item.type == PlaybackType.VIDEO,
                        isPlaying = currentPlayingId == item.mediaId && isPlaying,
                        onClick = { onMediaClick(item) },
                        onMenuClick = { onMediaMenuClick(item) }
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(media, key = { index, item -> "${item.mediaId}_$index" }) { index, item ->
                    DeviceMediaRowItem(
                        item = item,
                        subtitle = subtitles[item.mediaId]?.takeIf { it.isNotBlank() } ?: item.artist ?: item.album,
                        isPlaying = currentPlayingId == item.mediaId,
                        shape = segmentedItemShape(index, media.size),
                        onClick = { onMediaClick(item) },
                        onMenuClick = { onMediaMenuClick(item) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceEmptyBox() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(R.string.device_files_empty_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DeviceMediaRowItem(
    item: DeviceMedia,
    subtitle: String?,
    isPlaying: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onMenuClick: () -> Unit,
) {
    PlayTrackRow(
        title = item.title,
        subtitle = subtitle,
        artworkUri = item.filePath ?: item.contentUri.toString(),
        fallbackArtworkUri = item.albumArtUri?.toString(),
        durationText = item.durationMs.takeIf { it > 0L }?.toStringTimeStamp(),
        formatBadge = extractFormatBadge(item.filePath ?: item.displayName, item.mimeType),
        isVideo = item.type == PlaybackType.VIDEO,
        isPlaying = isPlaying,
        shape = shape,
        onClick = onClick,
        onMenuClick = onMenuClick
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
