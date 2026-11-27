package com.deniscerri.ytdl.ui.compose.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager.SORTING
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.repository.HistoryRepository.HistorySortType
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.YtdlChip
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Screen displaying the History tab (Phase 5).
 * Replaces `fragment_history.xml`, `history_sort_sheet.xml`, `history_other_filters_sheet.xml`,
 * and `HistoryPaginatedAdapter`.
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@Composable
fun HistoryDownloadScreen(
    items: PagingItems<HistoryItem>,
    totalCount: Int,
    selectedIds: Set<Long>,
    searchQuery: String,
    sortType: HistorySortType,
    sortOrder: SORTING,
    typeFilter: String,
    statusFilter: HistoryViewModel.HistoryStatus,
    websiteFilter: String,
    websiteList: List<String>,
    filterBadgeCount: Int,
    useDownloadCardDesign: Boolean,
    enableSwipe: Boolean,
    showDownloadQueueButton: Boolean,
    modifier: Modifier = Modifier,
    lazyListState: LazyListState = rememberLazyListState(),
    onSearchQueryChange: (String) -> Unit = {},
    onSortChange: (HistorySortType) -> Unit = {},
    onTypeFilterChange: (String) -> Unit = {},
    onStatusFilterChange: (HistoryViewModel.HistoryStatus) -> Unit = {},
    onWebsiteFilterChange: (String) -> Unit = {},
    onToggleCardDesign: () -> Unit = {},
    onCardClick: (HistoryItem) -> Unit = {},
    onCardLongClick: (HistoryItem) -> Unit = {},
    onSelectToggle: (Long) -> Unit = {},
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
    onSelectBetween: () -> Unit = {},
    onClearSelection: () -> Unit = {},
    onActionClick: (HistoryItem) -> Unit = {},
    onSwipeLeft: (HistoryItem) -> Unit = {},
    onSwipeRight: (HistoryItem) -> Unit = {},
    onNavigateToQueue: () -> Unit = {},
    onClearAllHistory: (Boolean) -> Unit = {},
    onClearDeletedHistory: () -> Unit = {},
    onClearDuplicateHistory: () -> Unit = {},
    onCopyAllUrls: () -> Unit = {},
    onDeleteSelected: (Boolean) -> Unit = {},
    onShareSelected: () -> Unit = {},
    onCopySelectedUrls: () -> Unit = {},
    onMoveSelectedToVault: () -> Unit = {},
    onRedownloadSelected: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val isSelectionMode = selectedIds.isNotEmpty()
    var isSearchActive by remember { mutableStateOf(false) }
    var showFilterSortSheet by remember { mutableStateOf(false) }
    var showDeleteAllDialog by remember { mutableStateOf(false) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }
    var showDeleteDeletedDialog by remember { mutableStateOf(false) }
    var showDeleteDuplicatesDialog by remember { mutableStateOf(false) }
    val headerTop = rememberGradientHeaderTopPadding()
    val surfaceColor = MaterialTheme.colorScheme.surface
    val cs = MaterialTheme.colorScheme

    val sortLabel = when (sortType) {
        HistorySortType.DATE -> stringResource(R.string.date_added)
        HistorySortType.TITLE -> stringResource(R.string.title)
        HistorySortType.AUTHOR -> stringResource(R.string.author)
        HistorySortType.FILESIZE -> stringResource(R.string.file_size)
    }
    val sortIcon = if (sortOrder == SORTING.DESC) R.drawable.ic_up else R.drawable.ic_down

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor),
    ) {
        if (totalCount == 0 && items.itemCount == 0) {
            EmptyState(
                iconRes = R.drawable.ic_no_results,
                title = stringResource(R.string.history_is_empty),
                message = stringResource(R.string.no_downloads_yet),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp, vertical = 72.dp),
            )
        } else {
            LazyColumn(
                state = lazyListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = headerTop + 4.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(if (useDownloadCardDesign) 2.dp else 12.dp),
            ) {
                item(key = "m3e_filter_bar") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (useDownloadCardDesign) 10.dp else 2.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // M3 Expressive Connected Type Filter Group (All | Audio | Video | CMD)
                        val typeOptions = listOf(
                            "" to stringResource(R.string.all),
                            DownloadType.audio.toString() to stringResource(R.string.audio),
                            DownloadType.video.toString() to stringResource(R.string.video),
                            DownloadType.command.toString() to "CMD",
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            typeOptions.forEachIndexed { index, (typeKey, label) ->
                                val selected = typeFilter == typeKey
                                val shapes = when (index) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    typeOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                }
                                ToggleButton(
                                    checked = selected,
                                    onCheckedChange = {
                                        HapticUtil.performTabSelect(context, view)
                                        onTypeFilterChange(if (selected && typeKey.isNotEmpty()) "" else typeKey)
                                    },
                                    modifier = Modifier.weight(1f),
                                    shapes = shapes,
                                    colors = ToggleButtonDefaults.colors(
                                        containerColor = cs.surfaceContainerHigh,
                                        contentColor = cs.onSurfaceVariant,
                                        checkedContainerColor = cs.primaryContainer,
                                        checkedContentColor = cs.onPrimaryContainer,
                                    ),
                                ) {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        // Compact utility row: Filters & Sort + Quick View Switch + Active Filter Pills
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    showFilterSortSheet = true
                                },
                                shape = CircleShape,
                                color = if (filterBadgeCount > 0) cs.secondaryContainer else cs.surfaceContainerHigh,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(sortIcon),
                                        contentDescription = null,
                                        tint = cs.primary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (filterBadgeCount > 0) "$sortLabel · $filterBadgeCount" else sortLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_filter_alt_24),
                                        contentDescription = null,
                                        tint = if (filterBadgeCount > 0) cs.primary else cs.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }

                            Surface(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onToggleCardDesign()
                                },
                                shape = CircleShape,
                                color = if (useDownloadCardDesign) cs.tertiaryContainer else cs.surfaceContainerHigh,
                                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_view_grid),
                                        contentDescription = null,
                                        tint = if (useDownloadCardDesign) cs.onTertiaryContainer else cs.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = if (useDownloadCardDesign) "Segmented" else "16:9 Card",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = if (useDownloadCardDesign) cs.onTertiaryContainer else cs.onSurface,
                                        maxLines = 1,
                                    )
                                }
                            }

                            if (statusFilter != HistoryViewModel.HistoryStatus.ALL) {
                                val statusLabel = if (statusFilter == HistoryViewModel.HistoryStatus.NOT_DELETED) {
                                    stringResource(R.string.not_deleted)
                                } else {
                                    stringResource(R.string.deleted)
                                }
                                Surface(
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        onStatusFilterChange(HistoryViewModel.HistoryStatus.ALL)
                                    },
                                    shape = CircleShape,
                                    color = cs.primaryContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.onPrimaryContainer,
                                        )
                                        Icon(
                                            painter = painterResource(R.drawable.baseline_close_24),
                                            contentDescription = stringResource(R.string.clear),
                                            tint = cs.onPrimaryContainer,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }

                            if (websiteFilter.isNotEmpty()) {
                                Surface(
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        onWebsiteFilterChange("")
                                    },
                                    shape = CircleShape,
                                    color = cs.primaryContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = websiteFilter,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = cs.onPrimaryContainer,
                                            maxLines = 1,
                                        )
                                        Icon(
                                            painter = painterResource(R.drawable.baseline_close_24),
                                            contentDescription = stringResource(R.string.clear),
                                            tint = cs.onPrimaryContainer,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                items(
                    count = items.itemCount,
                    key = { index -> val item = items[index]; if (item != null && item.id != 0L) "${item.id}_$index" else "$index" },
                    contentType = { "history_item" },
                ) { index ->
                    val item = items[index]
                    if (item != null) {
                        DismissibleHistoryCard(
                            item = item,
                            isSelected = selectedIds.contains(item.id),
                            isSelectionMode = isSelectionMode,
                            useDownloadCardDesign = useDownloadCardDesign,
                            enableSwipe = enableSwipe,
                            segmentedShape = segmentedItemShape(index, items.itemCount),
                            onSwipeLeft = { onSwipeLeft(item) },
                            onSwipeRight = { onSwipeRight(item) },
                            onClick = { onCardClick(item) },
                            onLongClick = { onCardLongClick(item) },
                            onSelectToggle = { onSelectToggle(item.id) },
                            onActionClick = { onActionClick(item) },
                        )
                    }
                }
            }
        }

        // Settings-style gradient top header (no Back button on root tab; Search expands Settings pill)
        if (isSelectionMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0.00f to surfaceColor,
                            0.58f to surfaceColor,
                            0.82f to surfaceColor.copy(alpha = 0.82f),
                            1.00f to surfaceColor.copy(alpha = 0.00f),
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassActionButton(
                    iconRes = R.drawable.ic_close_rounded,
                    contentDescription = stringResource(R.string.close),
                    onClick = onClearSelection,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "${selectedIds.size} ${stringResource(R.string.selected)}",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                GlassActionButton(
                    iconRes = R.drawable.ic_refresh_rounded,
                    contentDescription = stringResource(R.string.redownload),
                    onClick = onRedownloadSelected,
                )
                Spacer(Modifier.width(6.dp))
                GlassActionButton(
                    iconRes = R.drawable.ic_share,
                    contentDescription = stringResource(R.string.share),
                    onClick = onShareSelected,
                )
                Spacer(Modifier.width(6.dp))
                GlassActionButton(
                    iconRes = R.drawable.ic_delete_rounded,
                    contentDescription = stringResource(R.string.delete),
                    iconTint = cs.error,
                    onClick = { showDeleteSelectedDialog = true },
                )
                Spacer(Modifier.width(6.dp))
                var selectionMenuExpanded by remember { mutableStateOf(false) }
                Box {
                    GlassActionButton(
                        iconRes = R.drawable.ic_more_vert_rounded,
                        contentDescription = stringResource(R.string.more),
                        onClick = { selectionMenuExpanded = true },
                    )
                    DropdownMenu(
                        expanded = selectionMenuExpanded,
                        onDismissRequest = { selectionMenuExpanded = false },
                    ) {
                        if (selectedIds.size == 2) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.select_between)) },
                                onClick = {
                                    selectionMenuExpanded = false
                                    onSelectBetween()
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_select_between), null, Modifier.size(20.dp))
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.select_all)) },
                            onClick = {
                                selectionMenuExpanded = false
                                onSelectAll()
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_select_all_rounded), null, Modifier.size(20.dp))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.invert_selected)) },
                            onClick = {
                                selectionMenuExpanded = false
                                onInvertSelection()
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_select_all_rounded), null, Modifier.size(20.dp))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy_urls)) },
                            onClick = {
                                selectionMenuExpanded = false
                                onCopySelectedUrls()
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_copy_rounded), null, Modifier.size(20.dp))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.private_vault)) },
                            onClick = {
                                selectionMenuExpanded = false
                                onMoveSelectedToVault()
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(20.dp))
                            },
                        )
                    }
                }
            }
        } else {
            SettingsStyleTopBar(
                title = stringResource(R.string.search_history),
                onBack = null,
                isSearchAllowed = true,
                isSearchActive = isSearchActive,
                searchQuery = searchQuery,
                searchHint = stringResource(R.string.search_history_hint),
                onSearchActiveChange = { active ->
                    isSearchActive = active
                    if (!active) onSearchQueryChange("")
                },
                onSearchQueryChange = onSearchQueryChange,
                modifier = Modifier.align(Alignment.TopCenter),
                actions = {
                    if (showDownloadQueueButton) {
                        Spacer(Modifier.width(8.dp))
                        GlassActionButton(
                            iconRes = R.drawable.ic_download_rounded,
                            contentDescription = stringResource(R.string.downloads),
                            onClick = onNavigateToQueue,
                        )
                    }

                    Spacer(Modifier.width(8.dp))
                    var overflowExpanded by remember { mutableStateOf(false) }
                    Box {
                        GlassActionButton(
                            iconRes = R.drawable.ic_more_vert_rounded,
                            contentDescription = stringResource(R.string.more),
                            onClick = { overflowExpanded = true },
                        )
                        DropdownMenu(
                            expanded = overflowExpanded,
                            onDismissRequest = { overflowExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (filterBadgeCount > 0) "Filters & Sort ($filterBadgeCount)"
                                        else "Filters & Sort"
                                    )
                                },
                                onClick = {
                                    overflowExpanded = false
                                    showFilterSortSheet = true
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.baseline_filter_alt_24), null, Modifier.size(20.dp))
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(if (useDownloadCardDesign) "Switch to 16:9 Full Card" else "Switch to Segmented Rows")
                                },
                                onClick = {
                                    overflowExpanded = false
                                    onToggleCardDesign()
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_view_grid), null, Modifier.size(20.dp))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.clear_history)) },
                                onClick = {
                                    overflowExpanded = false
                                    showDeleteAllDialog = true
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_delete_sweep_rounded), null, Modifier.size(20.dp))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.delete)) },
                                onClick = {
                                    overflowExpanded = false
                                    showDeleteDeletedDialog = true
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_delete_rounded), null, Modifier.size(20.dp))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.remove_duplicates)) },
                                onClick = {
                                    overflowExpanded = false
                                    showDeleteDuplicatesDialog = true
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_delete_sweep_rounded), null, Modifier.size(20.dp))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.copy_urls)) },
                                onClick = {
                                    overflowExpanded = false
                                    onCopyAllUrls()
                                },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_copy_rounded), null, Modifier.size(20.dp))
                                },
                            )
                        }
                    }
                },
            )
        }
    }

    // Unified M3 Expressive Filter, Sort & View Bottom Sheet
    if (showFilterSortSheet) {
        HistoryFilterSortSheet(
            sortType = sortType,
            sortOrder = sortOrder,
            statusFilter = statusFilter,
            websiteFilter = websiteFilter,
            websiteList = websiteList,
            useDownloadCardDesign = useDownloadCardDesign,
            onSortChange = onSortChange,
            onStatusFilterChange = onStatusFilterChange,
            onWebsiteFilterChange = onWebsiteFilterChange,
            onToggleCardDesign = onToggleCardDesign,
            onResetAll = {
                onStatusFilterChange(HistoryViewModel.HistoryStatus.ALL)
                onWebsiteFilterChange("")
                onTypeFilterChange("")
            },
            onDismiss = { showFilterSortSheet = false },
        )
    }

    // Delete All Confirmation Dialog
    if (showDeleteAllDialog) {
        var deleteFilesToo by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            title = { Text(stringResource(R.string.you_are_going_to_delete_multiple_items)) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    Checkbox(
                        checked = deleteFilesToo,
                        onCheckedChange = { deleteFilesToo = it },
                    )
                    Text(
                        text = stringResource(R.string.delete_files_too),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showDeleteAllDialog = false
                    onClearAllHistory(deleteFilesToo)
                }) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Delete Selected Confirmation Dialog
    if (showDeleteSelectedDialog) {
        var deleteFilesToo by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDeleteSelectedDialog = false },
            title = { Text(stringResource(R.string.you_are_going_to_delete_multiple_items)) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    Checkbox(
                        checked = deleteFilesToo,
                        onCheckedChange = { deleteFilesToo = it },
                    )
                    Text(
                        text = stringResource(R.string.delete_files_too),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showDeleteSelectedDialog = false
                    onDeleteSelected(deleteFilesToo)
                }) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSelectedDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Remove Deleted History Confirmation Dialog
    if (showDeleteDeletedDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDeletedDialog = false },
            title = { Text(stringResource(R.string.confirm_delete_history)) },
            text = { Text(stringResource(R.string.confirm_delete_history_desc)) },
            confirmButton = {
                Button(onClick = {
                    showDeleteDeletedDialog = false
                    onClearDeletedHistory()
                }) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDeletedDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Remove Duplicates Confirmation Dialog
    if (showDeleteDuplicatesDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDuplicatesDialog = false },
            title = { Text(stringResource(R.string.confirm_delete_history)) },
            text = { Text(stringResource(R.string.confirm_delete_history_desc)) },
            confirmButton = {
                Button(onClick = {
                    showDeleteDuplicatesDialog = false
                    onClearDuplicateHistory()
                }) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDuplicatesDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@Composable
private fun HistoryFilterSortSheet(
    sortType: HistorySortType,
    sortOrder: SORTING,
    statusFilter: HistoryViewModel.HistoryStatus,
    websiteFilter: String,
    websiteList: List<String>,
    useDownloadCardDesign: Boolean,
    onSortChange: (HistorySortType) -> Unit,
    onStatusFilterChange: (HistoryViewModel.HistoryStatus) -> Unit,
    onWebsiteFilterChange: (String) -> Unit,
    onToggleCardDesign: () -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val sortIcon = if (sortOrder == SORTING.DESC) R.drawable.ic_up else R.drawable.ic_down

    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Filters & Sort",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onResetAll()
                    }
                ) {
                    Text(stringResource(R.string.clear))
                }
            }

            Spacer(Modifier.height(10.dp))

            // 1. Card Layout Connected Switch
            Text(
                text = "Card style",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            val layoutOptions = listOf(
                true to "Segmented Rows",
                false to "16:9 Full Card",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                layoutOptions.forEachIndexed { idx, (isSegmented, label) ->
                    val checked = useDownloadCardDesign == isSegmented
                    ToggleButton(
                        checked = checked,
                        onCheckedChange = {
                            if (!checked) {
                                HapticUtil.performTabSelect(context, view)
                                onToggleCardDesign()
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shapes = if (idx == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                        else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(text = label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 2. Sort By Segmented Rows
            Text(
                text = stringResource(R.string.sort_by),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            val sortOptions = listOf(
                HistorySortType.DATE to stringResource(R.string.date_added),
                HistorySortType.TITLE to stringResource(R.string.title),
                HistorySortType.AUTHOR to stringResource(R.string.author),
                HistorySortType.FILESIZE to stringResource(R.string.file_size),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                sortOptions.forEachIndexed { idx, (type, label) ->
                    val isActive = type == sortType
                    Surface(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onSortChange(type)
                        },
                        shape = segmentedItemShape(idx, sortOptions.size),
                        color = if (isActive) cs.primaryContainer.copy(alpha = 0.65f) else cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                color = if (isActive) cs.onPrimaryContainer else cs.onSurface,
                            )
                            if (isActive) {
                                Icon(
                                    painter = painterResource(sortIcon),
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 3. File Status Connected Switch
            Text(
                text = stringResource(R.string.status),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            val statusOptions = listOf(
                HistoryViewModel.HistoryStatus.ALL to stringResource(R.string.all),
                HistoryViewModel.HistoryStatus.NOT_DELETED to stringResource(R.string.not_deleted),
                HistoryViewModel.HistoryStatus.DELETED to stringResource(R.string.deleted),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                statusOptions.forEachIndexed { idx, (status, label) ->
                    val checked = statusFilter == status
                    val shapes = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        statusOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = checked,
                        onCheckedChange = {
                            HapticUtil.performTabSelect(context, view)
                            onStatusFilterChange(status)
                        },
                        modifier = Modifier.weight(1f),
                        shapes = shapes,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(text = label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (websiteList.size >= 2) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.websites),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    websiteList.forEach { site ->
                        val selected = websiteFilter.equals(site, ignoreCase = true)
                        YtdlChip(
                            selected = selected,
                            onClick = {
                                onWebsiteFilterChange(if (selected) "" else site)
                            },
                            label = site,
                        )
                    }
                }
            }
        }
    }
}
