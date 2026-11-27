package com.deniscerri.ytdl.ui.compose.observesources

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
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
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.new_source),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                itemsIndexed(items, key = { _, it -> it.id }) { idx, item ->
                    ObserveSourceCard(
                        item = item,
                        isRunning = runningIds.contains(item.id),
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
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
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.new_source),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                items(items, key = { it.id }) { item ->
                    ObserveSourceCard(
                        item = item,
                        isRunning = runningIds.contains(item.id),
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
