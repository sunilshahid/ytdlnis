package com.deniscerri.ytdl.ui.compose.observesources

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Observe sources screen (Phase 3).
 *
 * Hosts the grid of [ObserveSourceCard] items, the new source action chip,
 * and the overflow delete-all action.
 *
 * Replaces `fragment_observe_sources.xml`, `observe_sources_item.xml` and `ObserveSourcesAdapter`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObserveSourcesScreen(
    items: List<ObserveSourcesItem>,
    runningIds: Set<Long>,
    onBack: () -> Unit,
    onNewSource: () -> Unit,
    onDeleteAll: () -> Unit,
    onItemClick: (ObserveSourcesItem) -> Unit,
    onItemLongClick: (ObserveSourcesItem) -> Unit,
    modifier: Modifier = Modifier,
    enqueuedIds: Set<Long> = emptySet(),
    networkTick: Long = 0L,
    networkPolicySummary: String = "",
    isWaitingForNetwork: Boolean = false,
    networkStatusText: String = "",
    onWatchLaterQuickAdd: () -> Unit = {},
    onOpenObserveSettings: () -> Unit = {},
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val view = LocalView.current
    val gridSize = remember(context) {
        context.resources.getInteger(R.integer.grid_size).coerceAtLeast(1)
    }
    val headerTop = rememberGradientHeaderTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding(),
    ) {
        if (gridSize == 1) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = headerTop + 4.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "new_source_bar") {
                    ObserveTopActionBar(
                        networkPolicySummary = networkPolicySummary,
                        isWaitingForNetwork = isWaitingForNetwork,
                        networkStatusText = networkStatusText,
                        onNewSource = onNewSource,
                        onWatchLaterQuickAdd = onWatchLaterQuickAdd,
                        onOpenObserveSettings = onOpenObserveSettings,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }

                itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                    ObserveSourceCard(
                        item = item,
                        isRunning = runningIds.contains(item.id),
                        isQueued = enqueuedIds.contains(item.id),
                        networkTick = networkTick,
                        onClick = { onItemClick(item) },
                        onLongClick = { onItemLongClick(item) },
                        shape = segmentedItemShape(idx, items.size),
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(gridSize),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = headerTop + 4.dp,
                    bottom = 24.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(span = { GridItemSpan(gridSize) }) {
                    ObserveTopActionBar(
                        networkPolicySummary = networkPolicySummary,
                        isWaitingForNetwork = isWaitingForNetwork,
                        networkStatusText = networkStatusText,
                        onNewSource = onNewSource,
                        onWatchLaterQuickAdd = onWatchLaterQuickAdd,
                        onOpenObserveSettings = onOpenObserveSettings,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }

                items(items, key = { it.id }) { item ->
                    ObserveSourceCard(
                        item = item,
                        isRunning = runningIds.contains(item.id),
                        isQueued = enqueuedIds.contains(item.id),
                        networkTick = networkTick,
                        onClick = { onItemClick(item) },
                        onLongClick = { onItemLongClick(item) },
                    )
                }
            }
        }

        if (items.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.no_results),
                iconRes = R.drawable.ic_no_results,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        SettingsStyleTopBar(
            title = stringResource(R.string.observe_sources),
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
            actions = {
                Spacer(Modifier.width(8.dp))
                GlassActionButton(
                    iconRes = R.drawable.ic_settings,
                    contentDescription = stringResource(R.string.settings),
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onOpenObserveSettings()
                    },
                )
                Spacer(Modifier.width(6.dp))
                Box {
                    GlassActionButton(
                        iconRes = R.drawable.baseline_more_vert_24,
                        contentDescription = stringResource(R.string.more),
                        onClick = { menuExpanded = true },
                    )
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Observe Settings") },
                            onClick = {
                                menuExpanded = false
                                onOpenObserveSettings()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete_all_sources)) },
                            onClick = {
                                menuExpanded = false
                                onDeleteAll()
                            },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun ObserveTopActionBar(
    networkPolicySummary: String,
    isWaitingForNetwork: Boolean,
    networkStatusText: String,
    onNewSource: () -> Unit,
    onWatchLaterQuickAdd: () -> Unit,
    onOpenObserveSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onNewSource()
                },
                shape = CircleShape,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_plus),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.new_source),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }

            OutlinedButton(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onWatchLaterQuickAdd()
                },
                shape = CircleShape,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_cookie_24),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Watch Later",
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        if (networkPolicySummary.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        onOpenObserveSettings()
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.metered_networks),
                        contentDescription = null,
                        tint = if (isWaitingForNetwork) cs.error else cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Observe Network & Defaults",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = networkPolicySummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (networkStatusText.isNotBlank()) {
                            Text(
                                text = networkStatusText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (isWaitingForNetwork) cs.error else cs.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
