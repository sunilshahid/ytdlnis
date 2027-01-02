package com.deniscerri.ytdl.ui.compose.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.deniscerri.ytdl.database.repository.DownloadRepository
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.DownloadItemSimple
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape

/**
 * Screen displaying Saved, Cancelled, or Errored Downloads tabs (Phase 5).
 * Replaces `generic_list.xml` usage in Saved, Cancelled, and Errored fragments.
 */
@Composable
fun SavedDownloadScreen(
    items: PagingItems<DownloadItemSimple>,
    totalCount: Int,
    selectedIds: Set<Long>,
    tabTitle: String,
    enableSwipe: Boolean,
    modifier: Modifier = Modifier,
    useBigCardDesign: Boolean = false,
    isErroredTab: Boolean = false,
    showSelectionBar: Boolean = true,
    topContentPadding: Dp = 8.dp,
    listState: LazyListState = rememberLazyListState(),
    onDownloadAll: () -> Unit = {},
    onDeleteAll: () -> Unit = {},
    onCopyAllUrls: () -> Unit = {},
    onActionClick: (DownloadItemSimple) -> Unit = {},
    onRefreshExpiredLink: ((DownloadItemSimple) -> Unit)? = null,
    onAdjustClick: ((DownloadItemSimple) -> Unit)? = null,
    onDeleteItem: (DownloadItemSimple) -> Unit = {},
    onCardClick: (DownloadItemSimple) -> Unit = {},
    onCardLongClick: (DownloadItemSimple) -> Unit = {},
    onSelectToggle: (Long) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
    onSelectBetween: () -> Unit = {},
    onClearSelection: () -> Unit = {},
    onDownloadSelected: () -> Unit = {},
    onDeleteSelected: () -> Unit = {},
    onCopySelectedUrls: () -> Unit = {},
) {
    val isSelectionMode = selectedIds.isNotEmpty()

    Column(modifier = modifier.fillMaxSize()) {
        // Selection Action Bar (shown only when hosted outside DownloadQueueScreen)
        AnimatedVisibility(
            visible = showSelectionBar && isSelectionMode,
            enter = slideInVertically() + fadeIn(),
            exit = slideOutVertically() + fadeOut(),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClearSelection) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close_rounded),
                            contentDescription = stringResource(R.string.close),
                        )
                    }

                    Text(
                        text = "${selectedIds.size} ${stringResource(R.string.selected)}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )

                    IconButton(onClick = onDownloadSelected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_download_rounded),
                            contentDescription = stringResource(R.string.download),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    IconButton(onClick = onDeleteSelected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete_rounded),
                            contentDescription = stringResource(R.string.delete),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }

                    var menuExpanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_more_vert_rounded),
                                contentDescription = stringResource(R.string.more),
                            )
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            if (selectedIds.size == 2) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.select_between)) },
                                    onClick = {
                                        menuExpanded = false
                                        onSelectBetween()
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_select_between),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.select_all)) },
                                onClick = {
                                    menuExpanded = false
                                    onSelectAll()
                                },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_select_all_rounded),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.invert_selected)) },
                                onClick = {
                                    menuExpanded = false
                                    onInvertSelection()
                                },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_select_all_rounded),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.copy_urls)) },
                                onClick = {
                                    menuExpanded = false
                                    onCopySelectedUrls()
                                },
                                leadingIcon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_copy_rounded),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        // List or Empty State
        Box(modifier = Modifier.fillMaxSize()) {
            if (totalCount == 0 && items.itemCount == 0) {
                EmptyState(
                    iconRes = R.drawable.ic_no_results,
                    title = tabTitle,
                    message = stringResource(R.string.queue_empty),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topContentPadding, start = 24.dp, end = 24.dp, bottom = 24.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topContentPadding, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(if (useBigCardDesign) 12.dp else 2.dp),
                ) {
                    items(
                        count = items.itemCount,
                        key = { index -> val item = items[index]; if (item != null && item.id != 0L) "${item.id}_$index" else "$index" },
                        contentType = { "saved_download" },
                    ) { index ->
                        val item = items[index]
                        if (item != null) {
                            val actionIcon = if (isErroredTab && item.logID != null && item.logID != 0L) {
                                R.drawable.ic_terminal_rounded
                            } else {
                                R.drawable.ic_refresh_rounded
                            }

                            DownloadItemCard(
                                item = item,
                                isSelected = selectedIds.contains(item.id),
                                isSelectionMode = isSelectionMode,
                                useBigCardDesign = useBigCardDesign,
                                segmentedShape = segmentedItemShape(index, items.itemCount),
                                enableSwipeLeft = enableSwipe,
                                enableSwipeRight = enableSwipe,
                                onSwipeLeft = { onDeleteItem(item) },
                                onSwipeRight = { onActionClick(item) },
                                onClick = { onCardClick(item) },
                                onLongClick = { onCardLongClick(item) },
                                onSelectToggle = { onSelectToggle(item.id) },
                                trailingAction = {
                                    val isLinkExpired = item.status == DownloadRepository.Status.LinkExpired.toString()
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isLinkExpired && onRefreshExpiredLink != null) {
                                            FilledTonalButton(
                                                onClick = { onRefreshExpiredLink(item) },
                                                shape = RoundedCornerShape(18.dp),
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                                ),
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_refresh_rounded),
                                                    contentDescription = "Refresh Link",
                                                    modifier = Modifier.size(15.dp),
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    text = "Refresh",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        } else {
                                            if (onAdjustClick != null) {
                                                IconButton(onClick = { onAdjustClick(item) }) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_edit),
                                                        contentDescription = stringResource(R.string.configure_download),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            }
                                            IconButton(onClick = { onActionClick(item) }) {
                                                Icon(
                                                    painter = painterResource(actionIcon),
                                                    contentDescription = stringResource(R.string.download),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
