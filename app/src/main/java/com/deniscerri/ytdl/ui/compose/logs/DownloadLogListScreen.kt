package com.deniscerri.ytdl.ui.compose.logs

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.LogItem
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Download-log list styled with Settings' M3 Expressive segmented containers.
 *
 * Uses opaque `surfaceContainer` segmented cards (`28 dp` outer, `4 dp` inner seams) and only
 * draws the tonal swipe-delete background while actively swiping so red never bleeds behind rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadLogListScreen(
    logs: List<LogItem>,
    selectedIds: Set<Long>,
    swipeGestures: Boolean,
    onBack: () -> Unit,
    onOpen: (LogItem) -> Unit,
    onToggleSelection: (LogItem) -> Unit,
    onDeleteAll: () -> Unit,
    onDelete: (LogItem) -> Unit,
    onUndoDelete: (LogItem) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val headerTop = rememberGradientHeaderTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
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
                itemsIndexed(logs, key = { _, item -> item.id }) { index, item ->
                    val isFirst = index == 0
                    val isLast = index == logs.lastIndex
                    val selected = selectedIds.contains(item.id)
                    val shape = RoundedCornerShape(
                        topStart = if (selected) 16.dp else if (isFirst) 28.dp else 4.dp,
                        topEnd = if (selected) 16.dp else if (isFirst) 28.dp else 4.dp,
                        bottomStart = if (selected) 16.dp else if (isLast) 28.dp else 4.dp,
                        bottomEnd = if (selected) 16.dp else if (isLast) 28.dp else 4.dp,
                    )

                    val card: @Composable () -> Unit = {
                        LogCard(
                            item = item,
                            selected = selected,
                            shape = shape,
                            reduceMotion = reduceMotion,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                if (selectedIds.isEmpty()) onOpen(item) else onToggleSelection(item)
                            },
                            onLongClick = {
                                HapticUtil.performToggle(context, view)
                                onToggleSelection(item)
                            },
                        )
                    }

                    if (swipeGestures) {
                        @Suppress("DEPRECATION")
                        val dismissState = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value == SwipeToDismissBoxValue.EndToStart) {
                                    HapticUtil.performToggle(context, view)
                                    onDelete(item)
                                    scope.launch {
                                        val result = snackbarHostState.showSnackbar(
                                            message = context.getString(R.string.you_are_going_to_delete) + ": " + item.title,
                                            actionLabel = context.getString(R.string.undo),
                                            duration = SnackbarDuration.Indefinite,
                                        )
                                        if (result == SnackbarResult.ActionPerformed) onUndoDelete(item)
                                    }
                                    true
                                } else {
                                    false
                                }
                            },
                        )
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

        if (logs.isEmpty()) {
            EmptyState(
                title = stringResource(R.string.no_results),
                iconRes = R.drawable.ic_no_results,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        SettingsStyleTopBar(
            title = stringResource(R.string.logs),
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
            actions = {
                Spacer(Modifier.width(8.dp))
                LogListOverflow(onDeleteAll)
            },
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
        )
    }
}

@Composable
private fun LogListOverflow(onDeleteAll: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassActionButton(
            iconRes = R.drawable.baseline_more_vert_24,
            contentDescription = stringResource(R.string.more),
            onClick = {
                HapticUtil.performTabSelect(context, view)
                expanded = true
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.remove_all)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete_all),
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onDeleteAll()
                },
            )
        }
    }
}

@Composable
private fun SwipeDeleteBackground(
    visible: Boolean,
    shape: RoundedCornerShape,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LogCard(
    item: LogItem,
    selected: Boolean,
    shape: RoundedCornerShape,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme

    Surface(
        shape = shape,
        color = if (selected) cs.primaryContainer else cs.surfaceContainer,
        contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
        border = if (selected) BorderStroke(1.5.dp, cs.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(cs.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_file_open_24),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = cs.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val typeIcon = when (item.downloadType) {
                        DownloadType.audio -> R.drawable.ic_music
                        DownloadType.video -> R.drawable.ic_video
                        DownloadType.command -> R.drawable.ic_terminal
                        else -> null
                    }
                    val typeLabel = when (item.downloadType) {
                        DownloadType.audio -> R.string.audio
                        DownloadType.video -> R.string.video
                        DownloadType.command -> R.string.command
                        else -> null
                    }
                    if (typeIcon != null && typeLabel != null) {
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            painter = painterResource(typeIcon),
                            contentDescription = stringResource(typeLabel),
                            modifier = Modifier.size(18.dp),
                            tint = cs.primary,
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val time = remember(item.downloadTime) {
                        SimpleDateFormat(
                            DateFormat.getBestDateTimePattern(
                                Locale.getDefault(),
                                "ddMMMyyyy - HH:mm",
                            ),
                            Locale.getDefault(),
                        ).format(item.downloadTime)
                    }
                    LogChip(
                        text = time,
                        container = cs.primaryContainer,
                        content = cs.onPrimaryContainer,
                    )

                    if (item.format.format_note != "?" && item.format.format_note != "") {
                        LogChip(
                            text = item.format.format_note.uppercase(),
                            container = cs.secondaryContainer,
                            content = cs.onSecondaryContainer,
                        )
                    }

                    val fileSize = FileUtil.convertFileSize(item.format.filesize)
                    if (fileSize != "?") {
                        LogChip(
                            text = fileSize,
                            container = cs.secondaryContainer,
                            content = cs.onSecondaryContainer,
                        )
                    }

                    val codecText = when {
                        item.format.encoding != "" -> item.format.encoding.uppercase()
                        item.format.vcodec != "none" && item.format.vcodec != "" ->
                            item.format.vcodec.uppercase()
                        else -> item.format.acodec.uppercase()
                    }
                    if (codecText != "" && codecText != "none") {
                        LogChip(
                            text = codecText,
                            container = cs.secondaryContainer,
                            content = cs.onSecondaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LogChip(text: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(container)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = content,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
