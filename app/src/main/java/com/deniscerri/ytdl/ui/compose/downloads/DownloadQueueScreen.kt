package com.deniscerri.ytdl.ui.compose.downloads

import android.app.Activity
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.DiffUtil
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.DownloadItemSimple
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.Extensions.toListString
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.work.DownloadWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tabs available in the Download Queue Screen (Phase 5).
 */
enum class DownloadTab(val titleRes: Int) {
    RUNNING(R.string.running),
    QUEUED(R.string.in_queue),
    SCHEDULED(R.string.scheduled),
    CANCELLED(R.string.cancelled),
    ERRORED(R.string.errored),
    SAVED(R.string.saved)
}

private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<DownloadItemSimple>() {
    override fun areItemsTheSame(oldItem: DownloadItemSimple, newItem: DownloadItemSimple): Boolean =
        oldItem.id == newItem.id

    override fun areContentsTheSame(oldItem: DownloadItemSimple, newItem: DownloadItemSimple): Boolean =
        oldItem == newItem
}

/**
 * Main Download Queue screen hosting tabs for Active, Queued, Scheduled, Cancelled, Errored, and Saved (Phase 5).
 *
 * Replaces `fragment_download_queue_main_screen.xml` and `fragment_downloads.xml`.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DownloadQueueScreen(
    downloadViewModel: DownloadViewModel,
    modifier: Modifier = Modifier,
    initialTab: DownloadTab = DownloadTab.RUNNING,
    targetTab: DownloadTab? = null,
    progressEvents: Map<Long, DownloadWorker.WorkerProgress> = emptyMap(),
    onBack: (() -> Unit)? = null,
    onTabChanged: ((DownloadTab) -> Unit)? = null,
    onNavigateToLog: (Long) -> Unit = {},
    onShowDetailsCard: (Long) -> Unit = {},
    preferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(LocalContext.current),
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val coroutineScope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = initialTab.ordinal) { DownloadTab.entries.size }
    val tabRowState = rememberLazyListState()

    // Synchronize programmatic tab switches
    LaunchedEffect(targetTab) {
        targetTab?.let {
            pagerState.animateScrollToPage(it.ordinal)
        }
    }

    // Counts for badging
    val activeCount by downloadViewModel.activePausedDownloadsCount.collectAsStateWithLifecycle(0)
    val queuedCount by downloadViewModel.queuedDownloadsCount.collectAsStateWithLifecycle(0)
    val scheduledCount by downloadViewModel.scheduledDownloadsCount.collectAsStateWithLifecycle(0)
    val cancelledCount by downloadViewModel.cancelledDownloadsCount.collectAsStateWithLifecycle(0)
    val erroredCount by downloadViewModel.erroredDownloadsCount.collectAsStateWithLifecycle(0)
    val savedCount by downloadViewModel.savedDownloadsCount.collectAsStateWithLifecycle(0)

    val showCounts = remember(preferences) {
        preferences.getBoolean("show_count_downloads", false)
    }

    var useBigCardDesign by remember(preferences) {
        mutableStateOf(preferences.getBoolean("queue_use_big_card_design", true))
    }

    var reorderQueuedMode by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    // Collapsible tab row driven by vertical scroll inside the pager lists
    var tabBarHeightPx by remember { mutableIntStateOf(0) }
    var tabCollapseOffsetPx by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(pagerState.currentPage) {
        tabRowState.animateScrollToItem(pagerState.currentPage)
        tabCollapseOffsetPx = 0f
        onTabChanged?.invoke(DownloadTab.entries[pagerState.currentPage])
    }

    val tabCollapseConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val maxHide = tabBarHeightPx.toFloat()
                if (maxHide <= 0f) return Offset.Zero
                val delta = available.y
                if (delta == 0f) return Offset.Zero
                val previous = tabCollapseOffsetPx
                val updated = (previous + delta).coerceIn(-maxHide, 0f)
                val consumed = updated - previous
                tabCollapseOffsetPx = updated
                return Offset(0f, consumed)
            }
        }
    }

    // Pause / Resume All state
    val pausedAllState by downloadViewModel.pausedAllDownloadsFlow.collectAsStateWithLifecycle(
        DownloadViewModel.PausedAllDownloadsState.HIDDEN
    )
    val headerTop = rememberGradientHeaderTopPadding()
    val currentTab = DownloadTab.entries[pagerState.currentPage]

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = headerTop)
                .nestedScroll(tabCollapseConnection),
        ) {
            LazyRow(
                state = tabRowState,
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .onSizeChanged { size ->
                        if (size.height > 0 && tabBarHeightPx == 0) {
                            tabBarHeightPx = size.height
                        }
                    }
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        if (placeable.height > 0) {
                            tabBarHeightPx = placeable.height
                        }
                        val visibleHeight = (placeable.height + tabCollapseOffsetPx)
                            .roundToInt()
                            .coerceIn(0, placeable.height)
                        layout(placeable.width, visibleHeight) {
                            placeable.placeRelative(0, tabCollapseOffsetPx.roundToInt())
                        }
                    },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                itemsIndexed(DownloadTab.entries) { index, tab ->
                    val count = when (tab) {
                        DownloadTab.RUNNING -> activeCount
                        DownloadTab.QUEUED -> queuedCount
                        DownloadTab.SCHEDULED -> scheduledCount
                        DownloadTab.CANCELLED -> cancelledCount
                        DownloadTab.ERRORED -> erroredCount
                        DownloadTab.SAVED -> savedCount
                    }
                    val isSelected = pagerState.currentPage == index
                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()

                    val cornerRadius by animateDpAsState(
                        targetValue = if (isSelected) 24.dp else 10.dp,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "queueTabCorner",
                    )
                    val scale by animateFloatAsState(
                        targetValue = if (!reduceMotion && isPressed) 0.94f else 1f,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "queueTabScale",
                    )
                    val containerColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "queueTabBg",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "queueTabFg",
                    )

                    Surface(
                        selected = isSelected,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(index)
                            }
                        },
                        shape = RoundedCornerShape(cornerRadius),
                        color = containerColor,
                        contentColor = contentColor,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                            }
                        ),
                        interactionSource = interactionSource,
                        modifier = Modifier.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(tab.titleRes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                            if (showCounts && count > 0) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    },
                                    contentColor = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                ) {
                                    Text(
                                        text = count.toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (DownloadTab.entries[page]) {
                    DownloadTab.RUNNING -> {
                        val activeDownloads by downloadViewModel.activePausedDownloads.collectAsStateWithLifecycle(emptyList())
                        ActiveDownloadsContent(
                            items = activeDownloads,
                            progressEvents = progressEvents,
                            useBigCardDesign = useBigCardDesign,
                            onPauseClick = { itemId ->
                                coroutineScope.launch(Dispatchers.IO) {
                                    downloadViewModel.pauseDownload(itemId)
                                }
                            },
                            onResumeClick = { itemId ->
                                downloadViewModel.resumeDownload(itemId)
                            },
                            onCancelClick = { itemId ->
                                coroutineScope.launch(Dispatchers.IO) {
                                    downloadViewModel.cancelDownload(itemId)
                                }
                            },
                            onOutputClick = { item ->
                                if (item.logID != null && item.logID != 0L) {
                                    onNavigateToLog(item.logID!!)
                                }
                            }
                        )
                    }

                    DownloadTab.QUEUED -> {
                        QueuedTabContent(
                            downloadViewModel = downloadViewModel,
                            preferences = preferences,
                            useBigCardDesign = useBigCardDesign,
                            isReorderMode = reorderQueuedMode,
                            onShowDetailsCard = onShowDetailsCard,
                        )
                    }

                    DownloadTab.SCHEDULED -> {
                        ScheduledTabContent(
                            downloadViewModel = downloadViewModel,
                            scheduledCount = scheduledCount,
                            preferences = preferences,
                            useBigCardDesign = useBigCardDesign,
                            onShowDetailsCard = onShowDetailsCard,
                        )
                    }

                    DownloadTab.CANCELLED -> {
                        CancelledTabContent(
                            downloadViewModel = downloadViewModel,
                            cancelledCount = cancelledCount,
                            preferences = preferences,
                            useBigCardDesign = useBigCardDesign,
                            onShowDetailsCard = onShowDetailsCard,
                        )
                    }

                    DownloadTab.ERRORED -> {
                        ErroredTabContent(
                            downloadViewModel = downloadViewModel,
                            erroredCount = erroredCount,
                            preferences = preferences,
                            useBigCardDesign = useBigCardDesign,
                            onShowDetailsCard = onShowDetailsCard,
                        )
                    }

                    DownloadTab.SAVED -> {
                        SavedTabContent(
                            downloadViewModel = downloadViewModel,
                            savedCount = savedCount,
                            preferences = preferences,
                            useBigCardDesign = useBigCardDesign,
                            onShowDetailsCard = onShowDetailsCard,
                        )
                    }
                }
            }
        }

        SettingsStyleTopBar(
            title = stringResource(R.string.download_queue),
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
            actions = {
                if (pausedAllState == DownloadViewModel.PausedAllDownloadsState.RESUME) {
                    Spacer(Modifier.width(8.dp))
                    GlassActionButton(
                        iconRes = R.drawable.ic_play_rounded,
                        contentDescription = stringResource(R.string.resume_all),
                        onClick = {
                            coroutineScope.launch { downloadViewModel.resumeAllDownloads() }
                        },
                    )
                } else if (pausedAllState == DownloadViewModel.PausedAllDownloadsState.PAUSE) {
                    Spacer(Modifier.width(8.dp))
                    GlassActionButton(
                        iconRes = R.drawable.ic_pause_rounded,
                        contentDescription = stringResource(R.string.pause_all),
                        onClick = {
                            coroutineScope.launch { downloadViewModel.pauseAllDownloads() }
                        },
                    )
                }

                Spacer(Modifier.width(8.dp))
                Box {
                    GlassActionButton(
                        iconRes = R.drawable.ic_more_vert_rounded,
                        contentDescription = stringResource(R.string.more),
                        onClick = { showMenu = !showMenu },
                    )
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (useBigCardDesign) "Segmented view"
                                    else "Card view"
                                )
                            },
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                showMenu = false
                                useBigCardDesign = !useBigCardDesign
                                preferences.edit().putBoolean("queue_use_big_card_design", useBigCardDesign).apply()
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_view_grid),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                        )

                        when (currentTab) {
                            DownloadTab.RUNNING -> {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.remove_downloading)) },
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        showMenu = false
                                        UiUtil.showGenericDeleteAllDialog(context) {
                                            downloadViewModel.cancelAllDownloads()
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_delete_sweep_rounded),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                )
                            }

                            DownloadTab.QUEUED -> {
                                if (queuedCount > 0) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (reorderQueuedMode) "Done reordering"
                                                else "Reorder"
                                            )
                                        },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            reorderQueuedMode = !reorderQueuedMode
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_up),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.copy_urls)) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            coroutineScope.launch {
                                                val urls = withContext(Dispatchers.IO) {
                                                    downloadViewModel.getURLsByStatus(
                                                        listOf(
                                                            DownloadRepository.Status.Queued,
                                                            DownloadRepository.Status.QueuedPaused,
                                                        )
                                                    )
                                                }
                                                (context as? Activity)?.let {
                                                    UiUtil.copyToClipboard(urls.joinToString("\n"), it)
                                                }
                                            }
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

                            DownloadTab.SCHEDULED -> {
                                if (scheduledCount > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_now)) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            coroutineScope.launch(Dispatchers.IO) {
                                                downloadViewModel.resetScheduleItemForAllScheduledItemsAndStartDownload()
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_download_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.copy_urls)) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            coroutineScope.launch {
                                                val urls = withContext(Dispatchers.IO) {
                                                    downloadViewModel.getURLsByStatus(listOf(DownloadRepository.Status.Scheduled))
                                                }
                                                (context as? Activity)?.let {
                                                    UiUtil.copyToClipboard(urls.joinToString("\n"), it)
                                                }
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_copy_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            UiUtil.showGenericDeleteAllDialog(context) {
                                                downloadViewModel.deleteScheduled()
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete_rounded),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                }
                            }

                            DownloadTab.CANCELLED,
                            DownloadTab.ERRORED,
                            DownloadTab.SAVED -> {
                                val tabCount = when (currentTab) {
                                    DownloadTab.CANCELLED -> cancelledCount
                                    DownloadTab.ERRORED -> erroredCount
                                    DownloadTab.SAVED -> savedCount
                                }
                                val tabStatus = when (currentTab) {
                                    DownloadTab.CANCELLED -> DownloadRepository.Status.Cancelled
                                    DownloadTab.ERRORED -> DownloadRepository.Status.Error
                                    DownloadTab.SAVED -> DownloadRepository.Status.Saved
                                }
                                if (tabCount > 0) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.download_all)) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            coroutineScope.launch {
                                                val ids = withContext(Dispatchers.IO) {
                                                    downloadViewModel.getIDsByStatus(listOf(tabStatus))
                                                }
                                                downloadViewModel.reQueueDownloadItems(ids)
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_download_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.copy_urls)) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            coroutineScope.launch {
                                                val urls = withContext(Dispatchers.IO) {
                                                    downloadViewModel.getURLsByStatus(listOf(tabStatus))
                                                }
                                                (context as? Activity)?.let {
                                                    UiUtil.copyToClipboard(urls.joinToString("\n"), it)
                                                }
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_copy_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showMenu = false
                                            UiUtil.showGenericDeleteAllDialog(context) {
                                                when (currentTab) {
                                                    DownloadTab.CANCELLED -> downloadViewModel.deleteCancelled()
                                                    DownloadTab.ERRORED -> downloadViewModel.deleteErrored()
                                                    DownloadTab.SAVED -> downloadViewModel.deleteSaved()
                                                }
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete_rounded),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.remove_all)) },
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                showMenu = false
                                UiUtil.showGenericDeleteAllDialog(context) {
                                    downloadViewModel.deleteAll()
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_delete_sweep_rounded),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        )
                    }
                }
            },
        )
    }
}

/** Alias for callers expecting [DownloadsMainScreen]. */
@Composable
fun DownloadsMainScreen(
    downloadViewModel: DownloadViewModel,
    modifier: Modifier = Modifier,
    initialTab: DownloadTab = DownloadTab.RUNNING,
    targetTab: DownloadTab? = null,
    progressEvents: Map<Long, DownloadWorker.WorkerProgress> = emptyMap(),
    onBack: (() -> Unit)? = null,
    onTabChanged: ((DownloadTab) -> Unit)? = null,
    onNavigateToLog: (Long) -> Unit = {},
    onShowDetailsCard: (Long) -> Unit = {},
    preferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(LocalContext.current),
) {
    DownloadQueueScreen(
        downloadViewModel = downloadViewModel,
        modifier = modifier,
        initialTab = initialTab,
        targetTab = targetTab,
        progressEvents = progressEvents,
        onBack = onBack,
        onTabChanged = onTabChanged,
        onNavigateToLog = onNavigateToLog,
        onShowDetailsCard = onShowDetailsCard,
        preferences = preferences,
    )
}

@Composable
private fun QueuedTabContent(
    downloadViewModel: DownloadViewModel,
    preferences: SharedPreferences,
    useBigCardDesign: Boolean,
    isReorderMode: Boolean,
    onShowDetailsCard: (Long) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagingItems = downloadViewModel.queuedDownloads.collectAsPagingItems(DIFF_CALLBACK)

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val enableSwipe = remember(preferences) {
        val gestures = preferences.getStringSet(
            "swipe_gesture",
            context.resources.getStringArray(R.array.swipe_gestures_values).toSet()
        ) ?: emptySet()
        gestures.contains("queued")
    }

    QueueDownloadScreen(
        items = pagingItems,
        selectedIds = selectedIds,
        isReorderMode = isReorderMode,
        enableSwipe = enableSwipe,
        useBigCardDesign = useBigCardDesign,
        onCardClick = { item ->
            onShowDetailsCard(item.id)
        },
        onCardLongClick = { item ->
            selectedIds = if (selectedIds.contains(item.id)) selectedIds - item.id else selectedIds + item.id
        },
        onSelectToggle = { id ->
            selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
        },
        onSelectAll = {
            coroutineScope.launch {
                val allIds = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        emptyList(),
                        listOf(DownloadRepository.Status.Queued, DownloadRepository.Status.QueuedPaused)
                    )
                }
                selectedIds = allIds.toSet()
            }
        },
        onInvertSelection = {
            coroutineScope.launch {
                val inverted = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        selectedIds.toList(),
                        listOf(DownloadRepository.Status.Queued, DownloadRepository.Status.QueuedPaused)
                    )
                }
                selectedIds = inverted.toSet()
            }
        },
        onSelectBetween = {
            if (selectedIds.size == 2) {
                coroutineScope.launch {
                    val sorted = selectedIds.sorted()
                    val middle = withContext(Dispatchers.IO) {
                        downloadViewModel.getIDsBetweenTwoItems(
                            sorted.first(),
                            sorted.last(),
                            listOf(DownloadRepository.Status.Queued, DownloadRepository.Status.QueuedPaused).toListString()
                        )
                    }
                    selectedIds = selectedIds + middle
                }
            }
        },
        onClearSelection = {
            selectedIds = emptySet()
        },
        onMoveToTop = { id ->
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtTopOfQueue(listOf(id))
            }
        },
        onMoveToBottom = { id ->
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtBottomOfQueue(listOf(id))
            }
        },
        onMoveUp = { item ->
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtTopOfQueue(listOf(item.id))
            }
        },
        onMoveDown = { item ->
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtTopOfQueue(listOf(item.id))
            }
        },
        onCancelItem = { item ->
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.cancelDownload(item.id)
            }
        },
        onDeleteSelected = {
            val toDelete = selectedIds.toList()
            selectedIds = emptySet()
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    for (id in toDelete) {
                        downloadViewModel.cancelDownloadOnly(id)
                    }
                    downloadViewModel.deleteAllWithID(toDelete)
                }
            }
            deleteDialog.show()
        },
        onMoveSelectedToTop = {
            val toMove = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtTopOfQueue(toMove)
            }
        },
        onMoveSelectedToBottom = {
            val toMove = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.putAtBottomOfQueue(toMove)
            }
        },
        onCopySelectedUrls = {
            val toCopy = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByIds(toCopy)
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
        onSwipeLeft = { item ->
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete) + ": " + item.title.ifEmpty { item.url })
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    downloadViewModel.cancelDownloadOnly(item.id)
                    downloadViewModel.deleteDownload(item.id)
                }
            }
            deleteDialog.show()
        }
    )
}

@Composable
private fun ScheduledTabContent(
    downloadViewModel: DownloadViewModel,
    scheduledCount: Int,
    preferences: SharedPreferences,
    useBigCardDesign: Boolean,
    onShowDetailsCard: (Long) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagingItems = downloadViewModel.scheduledDownloads.collectAsPagingItems(DIFF_CALLBACK)

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val enableSwipe = remember(preferences) {
        val gestures = preferences.getStringSet(
            "swipe_gesture",
            context.resources.getStringArray(R.array.swipe_gestures_values).toSet()
        ) ?: emptySet()
        gestures.contains("scheduled")
    }

    ScheduledDownloadScreen(
        items = pagingItems,
        totalCount = scheduledCount,
        selectedIds = selectedIds,
        enableSwipe = enableSwipe,
        useBigCardDesign = useBigCardDesign,
        onDownloadNowForAll = {
            coroutineScope.launch(Dispatchers.IO) {
                downloadViewModel.resetScheduleItemForAllScheduledItemsAndStartDownload()
            }
        },
        onDeleteAll = {
            UiUtil.showGenericDeleteAllDialog(context) {
                downloadViewModel.deleteScheduled()
            }
        },
        onCopyAllUrls = {
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByStatus(listOf(DownloadRepository.Status.Scheduled))
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
        onDownloadNow = { item ->
            coroutineScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        downloadViewModel.resetScheduleTimeForItemsAndStartDownload(listOf(item.id))
                    }
                }.onFailure {
                    Toast.makeText(context, it.message, Toast.LENGTH_LONG).show()
                }
            }
        },
        onDeleteItem = { item ->
            coroutineScope.launch {
                val deletedItem = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.deleteDownload(deletedItem.id)
            }
        },
        onCardClick = { item ->
            onShowDetailsCard(item.id)
        },
        onCardLongClick = { item ->
            selectedIds = if (selectedIds.contains(item.id)) selectedIds - item.id else selectedIds + item.id
        },
        onSelectToggle = { id ->
            selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
        },
        onSelectAll = {
            coroutineScope.launch {
                val allIds = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        emptyList(),
                        listOf(DownloadRepository.Status.Scheduled)
                    )
                }
                selectedIds = allIds.toSet()
            }
        },
        onInvertSelection = {
            coroutineScope.launch {
                val inverted = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        selectedIds.toList(),
                        listOf(DownloadRepository.Status.Scheduled)
                    )
                }
                selectedIds = inverted.toSet()
            }
        },
        onSelectBetween = {
            if (selectedIds.size == 2) {
                coroutineScope.launch {
                    val sorted = selectedIds.sorted()
                    val middle = withContext(Dispatchers.IO) {
                        downloadViewModel.getIDsBetweenTwoItems(
                            sorted.first(),
                            sorted.last(),
                            listOf(DownloadRepository.Status.Scheduled).toListString()
                        )
                    }
                    selectedIds = selectedIds + middle
                }
            }
        },
        onClearSelection = {
            selectedIds = emptySet()
        },
        onDownloadSelected = {
            val toDownload = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        downloadViewModel.resetScheduleTimeForItemsAndStartDownload(toDownload)
                    }
                }.onFailure {
                    Toast.makeText(context, it.message, Toast.LENGTH_LONG).show()
                }
            }
        },
        onDeleteSelected = {
            val toDelete = selectedIds.toList()
            selectedIds = emptySet()
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    downloadViewModel.deleteAllWithID(toDelete)
                }
            }
            deleteDialog.show()
        },
        onCopySelectedUrls = {
            val toCopy = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByIds(toCopy)
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
    )
}

@Composable
private fun CancelledTabContent(
    downloadViewModel: DownloadViewModel,
    cancelledCount: Int,
    preferences: SharedPreferences,
    useBigCardDesign: Boolean,
    onShowDetailsCard: (Long) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagingItems = downloadViewModel.cancelledDownloads.collectAsPagingItems(DIFF_CALLBACK)

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val enableSwipe = remember(preferences) {
        val gestures = preferences.getStringSet(
            "swipe_gesture",
            context.resources.getStringArray(R.array.swipe_gestures_values).toSet()
        ) ?: emptySet()
        gestures.contains("cancelled")
    }

    SavedDownloadScreen(
        items = pagingItems,
        totalCount = cancelledCount,
        selectedIds = selectedIds,
        tabTitle = stringResource(R.string.cancelled),
        enableSwipe = enableSwipe,
        useBigCardDesign = useBigCardDesign,
        onDownloadAll = {
            coroutineScope.launch {
                val ids = withContext(Dispatchers.IO) {
                    downloadViewModel.getIDsByStatus(listOf(DownloadRepository.Status.Cancelled))
                }
                downloadViewModel.reQueueDownloadItems(ids)
            }
        },
        onDeleteAll = {
            UiUtil.showGenericDeleteAllDialog(context) {
                downloadViewModel.deleteCancelled()
            }
        },
        onCopyAllUrls = {
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByStatus(listOf(DownloadRepository.Status.Cancelled))
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
        onActionClick = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.queueDownloads(listOf(itm))
            }
        },
        onDeleteItem = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.deleteDownload(itm.id)
            }
        },
        onCardClick = { item ->
            onShowDetailsCard(item.id)
        },
        onCardLongClick = { item ->
            selectedIds = if (selectedIds.contains(item.id)) selectedIds - item.id else selectedIds + item.id
        },
        onSelectToggle = { id ->
            selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
        },
        onSelectAll = {
            coroutineScope.launch {
                val allIds = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        emptyList(),
                        listOf(DownloadRepository.Status.Cancelled)
                    )
                }
                selectedIds = allIds.toSet()
            }
        },
        onInvertSelection = {
            coroutineScope.launch {
                val inverted = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        selectedIds.toList(),
                        listOf(DownloadRepository.Status.Cancelled)
                    )
                }
                selectedIds = inverted.toSet()
            }
        },
        onSelectBetween = {
            if (selectedIds.size == 2) {
                coroutineScope.launch {
                    val sorted = selectedIds.sorted()
                    val middle = withContext(Dispatchers.IO) {
                        downloadViewModel.getIDsBetweenTwoItems(
                            sorted.first(),
                            sorted.last(),
                            listOf(DownloadRepository.Status.Cancelled).toListString()
                        )
                    }
                    selectedIds = selectedIds + middle
                }
            }
        },
        onClearSelection = {
            selectedIds = emptySet()
        },
        onDownloadSelected = {
            val toDownload = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                downloadViewModel.reQueueDownloadItems(toDownload)
            }
        },
        onDeleteSelected = {
            val toDelete = selectedIds.toList()
            selectedIds = emptySet()
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    downloadViewModel.deleteAllWithID(toDelete)
                }
            }
            deleteDialog.show()
        },
        onCopySelectedUrls = {
            val toCopy = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByIds(toCopy)
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
    )
}

@Composable
private fun ErroredTabContent(
    downloadViewModel: DownloadViewModel,
    erroredCount: Int,
    preferences: SharedPreferences,
    useBigCardDesign: Boolean,
    onShowDetailsCard: (Long) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagingItems = downloadViewModel.erroredDownloads.collectAsPagingItems(DIFF_CALLBACK)

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val enableSwipe = remember(preferences) {
        val gestures = preferences.getStringSet(
            "swipe_gesture",
            context.resources.getStringArray(R.array.swipe_gestures_values).toSet()
        ) ?: emptySet()
        gestures.contains("errored")
    }

    SavedDownloadScreen(
        items = pagingItems,
        totalCount = erroredCount,
        selectedIds = selectedIds,
        tabTitle = stringResource(R.string.errored),
        enableSwipe = enableSwipe,
        useBigCardDesign = useBigCardDesign,
        isErroredTab = true,
        onDownloadAll = {
            coroutineScope.launch {
                val ids = withContext(Dispatchers.IO) {
                    downloadViewModel.getIDsByStatus(listOf(DownloadRepository.Status.Error))
                }
                downloadViewModel.reQueueDownloadItems(ids)
            }
        },
        onDeleteAll = {
            UiUtil.showGenericDeleteAllDialog(context) {
                downloadViewModel.deleteErrored()
            }
        },
        onCopyAllUrls = {
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByStatus(listOf(DownloadRepository.Status.Error))
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
        onActionClick = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.queueDownloads(listOf(itm))
            }
        },
        onDeleteItem = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.deleteDownload(itm.id)
            }
        },
        onCardClick = { item ->
            onShowDetailsCard(item.id)
        },
        onCardLongClick = { item ->
            selectedIds = if (selectedIds.contains(item.id)) selectedIds - item.id else selectedIds + item.id
        },
        onSelectToggle = { id ->
            selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
        },
        onSelectAll = {
            coroutineScope.launch {
                val allIds = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        emptyList(),
                        listOf(DownloadRepository.Status.Error)
                    )
                }
                selectedIds = allIds.toSet()
            }
        },
        onInvertSelection = {
            coroutineScope.launch {
                val inverted = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        selectedIds.toList(),
                        listOf(DownloadRepository.Status.Error)
                    )
                }
                selectedIds = inverted.toSet()
            }
        },
        onSelectBetween = {
            if (selectedIds.size == 2) {
                coroutineScope.launch {
                    val sorted = selectedIds.sorted()
                    val middle = withContext(Dispatchers.IO) {
                        downloadViewModel.getIDsBetweenTwoItems(
                            sorted.first(),
                            sorted.last(),
                            listOf(DownloadRepository.Status.Error).toListString()
                        )
                    }
                    selectedIds = selectedIds + middle
                }
            }
        },
        onClearSelection = {
            selectedIds = emptySet()
        },
        onDownloadSelected = {
            val toDownload = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                downloadViewModel.reQueueDownloadItems(toDownload)
            }
        },
        onDeleteSelected = {
            val toDelete = selectedIds.toList()
            selectedIds = emptySet()
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    downloadViewModel.deleteAllWithID(toDelete)
                }
            }
            deleteDialog.show()
        },
        onCopySelectedUrls = {
            val toCopy = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByIds(toCopy)
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
    )
}

@Composable
private fun SavedTabContent(
    downloadViewModel: DownloadViewModel,
    savedCount: Int,
    preferences: SharedPreferences,
    useBigCardDesign: Boolean,
    onShowDetailsCard: (Long) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagingItems = downloadViewModel.savedDownloads.collectAsPagingItems(DIFF_CALLBACK)

    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val enableSwipe = remember(preferences) {
        val gestures = preferences.getStringSet(
            "swipe_gesture",
            context.resources.getStringArray(R.array.swipe_gestures_values).toSet()
        ) ?: emptySet()
        gestures.contains("saved")
    }

    SavedDownloadScreen(
        items = pagingItems,
        totalCount = savedCount,
        selectedIds = selectedIds,
        tabTitle = stringResource(R.string.saved),
        enableSwipe = enableSwipe,
        useBigCardDesign = useBigCardDesign,
        onDownloadAll = {
            coroutineScope.launch {
                val ids = withContext(Dispatchers.IO) {
                    downloadViewModel.getIDsByStatus(listOf(DownloadRepository.Status.Saved))
                }
                downloadViewModel.reQueueDownloadItems(ids)
            }
        },
        onDeleteAll = {
            UiUtil.showGenericDeleteAllDialog(context) {
                downloadViewModel.deleteSaved()
            }
        },
        onCopyAllUrls = {
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByStatus(listOf(DownloadRepository.Status.Saved))
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
        onActionClick = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.queueDownloads(listOf(itm))
            }
        },
        onDeleteItem = { item ->
            coroutineScope.launch {
                val itm = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemByID(item.id)
                }
                downloadViewModel.deleteDownload(itm.id)
            }
        },
        onCardClick = { item ->
            onShowDetailsCard(item.id)
        },
        onCardLongClick = { item ->
            selectedIds = if (selectedIds.contains(item.id)) selectedIds - item.id else selectedIds + item.id
        },
        onSelectToggle = { id ->
            selectedIds = if (selectedIds.contains(id)) selectedIds - id else selectedIds + id
        },
        onSelectAll = {
            coroutineScope.launch {
                val allIds = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        emptyList(),
                        listOf(DownloadRepository.Status.Saved)
                    )
                }
                selectedIds = allIds.toSet()
            }
        },
        onInvertSelection = {
            coroutineScope.launch {
                val inverted = withContext(Dispatchers.IO) {
                    downloadViewModel.getItemIDsNotPresentIn(
                        selectedIds.toList(),
                        listOf(DownloadRepository.Status.Saved)
                    )
                }
                selectedIds = inverted.toSet()
            }
        },
        onSelectBetween = {
            if (selectedIds.size == 2) {
                coroutineScope.launch {
                    val sorted = selectedIds.sorted()
                    val middle = withContext(Dispatchers.IO) {
                        downloadViewModel.getIDsBetweenTwoItems(
                            sorted.first(),
                            sorted.last(),
                            listOf(DownloadRepository.Status.Saved).toListString()
                        )
                    }
                    selectedIds = selectedIds + middle
                }
            }
        },
        onClearSelection = {
            selectedIds = emptySet()
        },
        onDownloadSelected = {
            val toDownload = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                downloadViewModel.reQueueDownloadItems(toDownload)
            }
        },
        onDeleteSelected = {
            val toDelete = selectedIds.toList()
            selectedIds = emptySet()
            val deleteDialog = MaterialAlertDialogBuilder(context)
            deleteDialog.setTitle(context.getString(R.string.you_are_going_to_delete_multiple_items))
            deleteDialog.setNegativeButton(context.getString(R.string.cancel)) { d, _ -> d.cancel() }
            deleteDialog.setPositiveButton(context.getString(R.string.ok)) { _, _ ->
                coroutineScope.launch {
                    downloadViewModel.deleteAllWithID(toDelete)
                }
            }
            deleteDialog.show()
        },
        onCopySelectedUrls = {
            val toCopy = selectedIds.toList()
            selectedIds = emptySet()
            coroutineScope.launch {
                val urls = withContext(Dispatchers.IO) {
                    downloadViewModel.getURLsByIds(toCopy)
                }
                (context as? Activity)?.let { UiUtil.copyToClipboard(urls.joinToString("\n"), it) }
            }
        },
    )
}
