package com.deniscerri.ytdl.ui.compose.play

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.play.device.DeviceFolder
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import kotlinx.coroutines.launch

enum class PlayDestination {
    HOME, LIKED, RECENT, DEVICE
}

/**
 * Full Compose Play & Media Library Screen (Phase 6a).
 */
@Composable
fun PlayScreen(
    destination: PlayDestination,
    searchQuery: String,
    isGrid: Boolean,
    items: List<PlaybackItem>,
    recentItems: List<PlaybackItem>,
    deviceFolders: List<DeviceFolder>,
    deviceMedia: List<DeviceMedia>,
    selectedFolder: String?,
    hasDevicePermission: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    onSelectDestination: (PlayDestination) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleLayoutMode: () -> Unit,
    onTrackClick: (PlaybackItem) -> Unit,
    onTrackMenuClick: (PlaybackItem) -> Unit,
    onShuffle: () -> Unit,
    onPlayAll: () -> Unit,
    onDeviceFolderSelect: (String?) -> Unit,
    onDeviceMediaClick: (DeviceMedia) -> Unit,
    onDeviceMediaMenuClick: (DeviceMedia) -> Unit,
    onRequestDevicePermission: () -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var searchActive by remember { mutableStateOf(false) }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.width(300.dp)
            ) {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_music_downloaded),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.play),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(Modifier.height(8.dp))

                NavigationDrawerItem(
                    label = { Text(stringResource(R.string.play)) },
                    icon = { Icon(painter = painterResource(R.drawable.ic_music_downloaded), contentDescription = null) },
                    selected = destination == PlayDestination.HOME,
                    onClick = {
                        onSelectDestination(PlayDestination.HOME)
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )

                NavigationDrawerItem(
                    label = { Text(stringResource(R.string.liked)) },
                    icon = { Icon(painter = painterResource(R.drawable.ic_favorite), contentDescription = null) },
                    selected = destination == PlayDestination.LIKED,
                    onClick = {
                        onSelectDestination(PlayDestination.LIKED)
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )

                NavigationDrawerItem(
                    label = { Text(stringResource(R.string.recently_played)) },
                    icon = { Icon(painter = painterResource(R.drawable.ic_history), contentDescription = null) },
                    selected = destination == PlayDestination.RECENT,
                    onClick = {
                        onSelectDestination(PlayDestination.RECENT)
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )

                NavigationDrawerItem(
                    label = { Text(stringResource(R.string.device_files_title)) },
                    icon = { Icon(painter = painterResource(R.drawable.ic_downloads), contentDescription = null) },
                    selected = destination == PlayDestination.DEVICE,
                    onClick = {
                        onSelectDestination(PlayDestination.DEVICE)
                        scope.launch { drawerState.close() }
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
            }
        },
        modifier = modifier
    ) {
        val headerTop = rememberGradientHeaderTopPadding()
        val contentTopPadding = headerTop + 4.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
        ) {
            if (destination == PlayDestination.DEVICE) {
                DeviceContent(
                    hasPermission = hasDevicePermission,
                    folders = deviceFolders,
                    media = deviceMedia,
                    selectedFolder = selectedFolder,
                    currentPlayingId = nowPlayingItem?.mediaId,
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
                    isGrid = isGrid && destination != PlayDestination.HOME,
                    nowPlayingItem = nowPlayingItem,
                    isPlaying = isPlaying,
                    topContentPadding = contentTopPadding,
                    onShuffle = onShuffle,
                    onPlayAll = onPlayAll,
                    onTrackClick = onTrackClick,
                    onTrackMenuClick = onTrackMenuClick,
                )
            }

            SettingsStyleTopBar(
                title = when (destination) {
                    PlayDestination.HOME -> stringResource(R.string.play)
                    PlayDestination.LIKED -> stringResource(R.string.liked)
                    PlayDestination.RECENT -> stringResource(R.string.recently_played)
                    PlayDestination.DEVICE -> stringResource(R.string.device_files_title)
                },
                onBack = { scope.launch { drawerState.open() } },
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
                    if (!searchActive && destination != PlayDestination.HOME && destination != PlayDestination.DEVICE) {
                        GlassActionButton(
                            iconRes = if (isGrid) R.drawable.ic_chapter_list else R.drawable.ic_view_grid,
                            contentDescription = null,
                            onClick = onToggleLayoutMode
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun LibraryContent(
    destination: PlayDestination,
    items: List<PlaybackItem>,
    isGrid: Boolean,
    nowPlayingItem: PlaybackItem?,
    isPlaying: Boolean,
    topContentPadding: Dp,
    onShuffle: () -> Unit,
    onPlayAll: () -> Unit,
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
                    painter = painterResource(R.drawable.ic_music_downloaded),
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
                    subtitle = item.artist,
                    artworkUri = item.artworkUri,
                    durationText = item.durationMs?.toStringTimeStamp(),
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
                        subtitle = item.artist,
                        artworkUri = item.artworkUri,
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
                        subtitle = item.artist,
                        artworkUri = item.artworkUri,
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
            item(key = "library_quick_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onShuffle,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(painter = painterResource(R.drawable.ic_shuffle), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.shuffle))
                    }

                    Button(
                        onClick = onPlayAll,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(painter = painterResource(R.drawable.ic_lyrics_play), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.download_all))
                    }
                }
            }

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
                    subtitle = item.artist,
                    artworkUri = item.artworkUri,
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
    hasPermission: Boolean,
    folders: List<DeviceFolder>,
    media: List<DeviceMedia>,
    selectedFolder: String?,
    currentPlayingId: String?,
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
        if (folders.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    FilterChip(
                        selected = selectedFolder == null,
                        onClick = { onSelectFolder(null) },
                        label = { Text(stringResource(R.string.all)) }
                    )
                }
                items(folders) { folder ->
                    FilterChip(
                        selected = selectedFolder == folder.path,
                        onClick = { onSelectFolder(if (selectedFolder == folder.path) null else folder.path) },
                        label = { Text("${folder.path.substringAfterLast('/').ifEmpty { folder.path }} (${folder.items.size})") }
                    )
                }
            }
        }

        if (media.isEmpty()) {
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
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(media, key = { index, item -> "${item.storeId}_$index" }) { index, item ->
                    PlayTrackRow(
                        title = item.title,
                        subtitle = item.artist ?: item.album,
                        artworkUri = item.albumArtUri?.toString() ?: item.filePath ?: item.contentUri.toString(),
                        durationText = item.durationMs.toStringTimeStamp(),
                        formatBadge = extractFormatBadge(item.filePath ?: item.displayName, item.mimeType),
                        isVideo = item.type == PlaybackType.VIDEO,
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
