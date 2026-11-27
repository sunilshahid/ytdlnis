package com.deniscerri.ytdl.ui.compose.commands

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager.SORTING
import com.deniscerri.ytdl.database.models.CommandTemplate
import com.deniscerri.ytdl.database.repository.CommandTemplateRepository.CommandTemplateSortType
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Command templates (Phase 3). Replaces `fragment_command_templates.xml`,
 * `command_template_item.xml`, `command_templates_sort_sheet.xml` and `TemplatesAdapter`.
 *
 * Behaviour kept 1:1: the chip row (new / shortcuts / sort), live search, empty state only when the
 * table itself is empty, swipe-left delete with confirmation, long-press multi-select handled by the
 * AppCompat `ActionMode` in the host fragment, and the import/export overflow actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommandTemplatesScreen(
    templates: List<CommandTemplate>,
    isTableEmpty: Boolean,
    selectedIds: Set<Long>,
    sortType: CommandTemplateSortType,
    sortOrder: SORTING,
    swipeGestures: Boolean,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onNewTemplate: () -> Unit,
    onOpenShortcuts: () -> Unit,
    onSortTypeSelected: (CommandTemplateSortType) -> Unit,
    onOpenTemplate: (CommandTemplate) -> Unit,
    onToggleSelection: (CommandTemplate) -> Unit,
    onClearSelection: () -> Unit = {},
    onSelectAll: () -> Unit = {},
    onInvertSelection: () -> Unit = {},
    onSelectBetween: () -> Unit = {},
    onDeleteSelected: () -> Unit = {},
    onExportSelectedToClipboard: () -> Unit = {},
    onDeleteTemplate: (CommandTemplate) -> Unit,
    onExportToClipboard: () -> Unit,
    onImportFromClipboard: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val isSelectionMode = selectedIds.isNotEmpty()
    var searchActive by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showSortSheet by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val headerTop = rememberGradientHeaderTopPadding()
    val surfaceColor = MaterialTheme.colorScheme.surface
    val cs = MaterialTheme.colorScheme

    fun closeSearch() {
        searchActive = false
        keyboard?.hide()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(surfaceColor)
            .navigationBarsPadding(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = headerTop + 4.dp,
                bottom = 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "actions_strip") {
                TemplatesActionStrip(
                    onNewTemplate = onNewTemplate,
                    onOpenShortcuts = onOpenShortcuts,
                )
            }

            itemsIndexed(templates, key = { _, item -> item.id }) { index, item ->
                val isFirst = index == 0
                val isLast = index == templates.lastIndex
                val selected = selectedIds.contains(item.id)
                val shape = RoundedCornerShape(
                    topStart = if (selected) 18.dp else if (isFirst) 28.dp else 4.dp,
                    topEnd = if (selected) 18.dp else if (isFirst) 28.dp else 4.dp,
                    bottomStart = if (selected) 18.dp else if (isLast) 28.dp else 4.dp,
                    bottomEnd = if (selected) 18.dp else if (isLast) 28.dp else 4.dp,
                )

                val card: @Composable () -> Unit = {
                    CommandTemplateCard(
                        item = item,
                        selected = selected,
                        shape = shape,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            if (selectedIds.isEmpty()) onOpenTemplate(item)
                            else onToggleSelection(item)
                        },
                        onLongClick = {
                            HapticUtil.performToggle(context, view)
                            onToggleSelection(item)
                        },
                    )
                }

                if (swipeGestures) {
                    val dismissState = rememberSwipeToDismissBoxState()
                    LaunchedEffect(dismissState.currentValue) {
                        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
                            HapticUtil.performToggle(context, view)
                            onDeleteTemplate(item)
                            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                        }
                    }
                    val isSwiping = dismissState.targetValue != SwipeToDismissBoxValue.Settled
                    SwipeToDismissBox(
                        state = dismissState,
                        enableDismissFromStartToEnd = false,
                        backgroundContent = { SwipeDeleteBackground(visible = isSwiping, shape = shape) },
                    ) {
                        card()
                    }
                } else {
                    card()
                }
            }
        }

        // `no_results` is only shown when the table had no rows at all, not per filter.
        if (isTableEmpty) {
            EmptyState(
                title = stringResource(R.string.no_results),
                iconRes = R.drawable.ic_no_results,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (isSelectionMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0.00f to surfaceColor,
                            0.72f to surfaceColor.copy(alpha = 0.88f),
                            0.90f to surfaceColor.copy(alpha = 0.40f),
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
                    iconRes = R.drawable.ic_select_all_rounded,
                    contentDescription = stringResource(R.string.select_all),
                    onClick = onSelectAll,
                )
                Spacer(Modifier.width(6.dp))
                GlassActionButton(
                    iconRes = R.drawable.ic_delete_rounded,
                    contentDescription = stringResource(R.string.delete),
                    iconTint = cs.error,
                    onClick = onDeleteSelected,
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
                            text = { Text(stringResource(R.string.export_from_clipboard)) },
                            onClick = {
                                selectionMenuExpanded = false
                                onExportSelectedToClipboard()
                            },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_copy_rounded), null, Modifier.size(20.dp))
                            },
                        )
                    }
                }
            }
        } else {
            SettingsStyleTopBar(
                title = "CMD templates",
                onBack = onBack,
                isSearchAllowed = true,
                isSearchActive = searchActive,
                searchQuery = query,
                searchHint = stringResource(R.string.search_command_hint),
                onSearchActiveChange = { active ->
                    if (!active) {
                        query = ""
                        onSearchQueryChanged("")
                        closeSearch()
                    } else {
                        searchActive = true
                    }
                },
                onSearchQueryChange = { newQuery ->
                    query = newQuery
                    onSearchQueryChanged(newQuery)
                },
                modifier = Modifier.align(Alignment.TopCenter),
                actions = {
                    Spacer(Modifier.width(8.dp))
                    TemplatesOverflowMenu(
                        sortType = sortType,
                        sortOrder = sortOrder,
                        onSortClick = { showSortSheet = true },
                        onImport = onImportFromClipboard,
                        onExport = onExportToClipboard,
                    )
                },
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
        )
    }

    if (showSortSheet) {
        SortTemplatesSheet(
            sortType = sortType,
            sortOrder = sortOrder,
            onSortTypeSelected = onSortTypeSelected,
            onDismiss = { showSortSheet = false },
        )
    }
}

@Composable
private fun TemplatesOverflowMenu(
    sortType: CommandTemplateSortType,
    sortOrder: SORTING,
    onSortClick: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassActionButton(
            iconRes = R.drawable.baseline_more_vert_24,
            contentDescription = stringResource(R.string.more),
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("${stringResource(R.string.sort_by)}: ${sortTypeLabel(sortType)}") },
                leadingIcon = {
                    Icon(
                        painter = painterResource(sortOrderIcon(sortOrder)),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                onClick = {
                    expanded = false
                    onSortClick()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.import_from_clipboard)) },
                onClick = {
                    expanded = false
                    onImport()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.export_from_clipboard)) },
                onClick = {
                    expanded = false
                    onExport()
                },
            )
        }
    }
}

@Composable
private fun TemplatesActionStrip(
    onNewTemplate: () -> Unit,
    onOpenShortcuts: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = onNewTemplate,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_plus),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.new_template), maxLines = 1)
        }
        Surface(
            onClick = onOpenShortcuts,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_shortcut),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.shortcuts),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun sortTypeLabel(sortType: CommandTemplateSortType): String = when (sortType) {
    CommandTemplateSortType.DATE -> stringResource(R.string.date_added)
    CommandTemplateSortType.TITLE -> stringResource(R.string.title)
    CommandTemplateSortType.LENGTH -> stringResource(R.string.length)
}

private fun sortOrderIcon(sortOrder: SORTING): Int = when (sortOrder) {
    SORTING.ASC -> R.drawable.ic_up
    SORTING.DESC -> R.drawable.ic_down
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortTemplatesSheet(
    sortType: CommandTemplateSortType,
    sortOrder: SORTING,
    onSortTypeSelected: (CommandTemplateSortType) -> Unit,
    onDismiss: () -> Unit,
) {
    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.sort_by),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            val sortOptions = listOf(
                CommandTemplateSortType.DATE to stringResource(R.string.date_added),
                CommandTemplateSortType.TITLE to stringResource(R.string.title),
                CommandTemplateSortType.LENGTH to stringResource(R.string.length),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                sortOptions.forEachIndexed { idx, (type, label) ->
                    SortRow(
                        text = label,
                        selected = sortType == type,
                        sortOrder = sortOrder,
                        shape = segmentedItemShape(idx, sortOptions.size),
                        onClick = { onSortTypeSelected(type) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SortRow(
    text: String,
    selected: Boolean,
    sortOrder: SORTING,
    shape: Shape,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Icon(
                    painter = painterResource(sortOrderIcon(sortOrder)),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * M3 Expressive segmented card matching Settings & Logs: opaque `surfaceContainer`,
 * `28 dp` outer corners, `4 dp` inner seams, and bouncy press physics.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommandTemplateCard(
    item: CommandTemplate,
    selected: Boolean,
    shape: Shape,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    var appeared by remember(item.id) { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (appeared) 1f else 0.92f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 260,
            easing = androidx.compose.animation.core.CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
        ),
        label = "commandTemplatePop",
    )
    LaunchedEffect(item.id) { appeared = true }
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceContainer,
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = item.title,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(4.dp))

            Text(
                text = item.content,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            TemplatesBadgeRow(item = item)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplatesBadgeRow(item: CommandTemplate) {
    val hasAny = item.preferredCommandTemplate ||
        item.useAsExtraCommand ||
        item.useAsExtraCommandDataFetching ||
        item.urlRegex.isNotEmpty()
    if (!hasAny) return

    Spacer(Modifier.height(8.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (item.preferredCommandTemplate) {
            TemplateBadge(
                text = stringResource(R.string.preferred_command_template),
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        if (item.useAsExtraCommand) {
            val extraAudio = if (item.useAsExtraCommandAudio) stringResource(R.string.audio) else null
            val extraVideo = if (item.useAsExtraCommandVideo) stringResource(R.string.video) else null
            val text = stringResource(R.string.extra_command) + " " + listOfNotNull(
                extraAudio,
                extraVideo,
            ).joinToString(" ", "[", "]", -1)
            TemplateBadge(
                text = text,
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        if (item.useAsExtraCommandDataFetching) {
            TemplateBadge(
                text = stringResource(R.string.data_fetching_extra_command),
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (item.urlRegex.isNotEmpty()) {
            TemplateBadge(
                text = "URL Regex: ${item.urlRegex.joinToString(", ")}",
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

/** `rounded_corner.xml` + the FAB text styles: 5 dp corners, 12 sp bold, 30 dp min width. */
@Composable
private fun TemplateBadge(text: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 30.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(container)
            .padding(horizontal = 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = content,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Tonal swipe-to-delete background shown ONLY while actively swiping. */
@Composable
private fun SwipeDeleteBackground(
    visible: Boolean,
    shape: Shape,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(if (visible) MaterialTheme.colorScheme.errorContainer else Color.Transparent)
            .padding(end = 24.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (visible) {
            Icon(
                painter = painterResource(R.drawable.baseline_delete_24),
                contentDescription = stringResource(R.string.delete),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}
