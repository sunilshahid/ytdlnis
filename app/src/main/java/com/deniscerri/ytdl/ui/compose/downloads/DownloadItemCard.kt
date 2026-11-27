@file:Suppress("DEPRECATION")

package com.deniscerri.ytdl.ui.compose.downloads

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItemSimple
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.HapticUtil

/**
 * Material 3 Download Item Card (Phase 5).
 *
 * Used for Queue, Scheduled, Saved, Cancelled, and Errored download tabs.
 * Supports:
 * - 16:9 thumbnail with duration badge
 * - Title and metadata pills (type, file size, format note, codec)
 * - Multi-select mode with selection border / checkbox
 * - Reorder mode with drag handles / up-down actions
 * - Swipe-to-dismiss (swipe left for delete/cancel, swipe right for restart/download)
 * - Scheduled time header
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadItemCard(
    item: DownloadItemSimple,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    isSelectionMode: Boolean = false,
    isReorderMode: Boolean = false,
    useBigCardDesign: Boolean = false,
    segmentedShape: Shape = RoundedCornerShape(20.dp),
    scheduledTimeText: String? = null,
    enableSwipeLeft: Boolean = false,
    enableSwipeRight: Boolean = false,
    onSwipeLeft: () -> Unit = {},
    onSwipeRight: () -> Unit = {},
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onSelectToggle: () -> Unit = {},
    onMoveUp: (() -> Unit)? = null,
    onMoveDown: (() -> Unit)? = null,
    trailingAction: @Composable (() -> Unit)? = null,
) {
    val activeShape = if (useBigCardDesign) RoundedCornerShape(14.dp) else segmentedShape

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        if (!scheduledTimeText.isNullOrBlank()) {
            Text(
                text = scheduledTimeText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }

        if (enableSwipeLeft || enableSwipeRight) {
            val dismissState = rememberSwipeToDismissBoxState(
                confirmValueChange = { value ->
                    when (value) {
                        SwipeToDismissBoxValue.EndToStart -> {
                            if (enableSwipeLeft) {
                                onSwipeLeft()
                            }
                            false
                        }
                        SwipeToDismissBoxValue.StartToEnd -> {
                            if (enableSwipeRight) {
                                onSwipeRight()
                            }
                            false
                        }
                        SwipeToDismissBoxValue.Settled -> false
                    }
                }
            )

            SwipeToDismissBox(
                state = dismissState,
                enableDismissFromStartToEnd = enableSwipeRight,
                enableDismissFromEndToStart = enableSwipeLeft,
                backgroundContent = {
                    val isSwiping = dismissState.targetValue != SwipeToDismissBoxValue.Settled
                    val direction = dismissState.dismissDirection
                    val alignment = when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                        SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
                        else -> Alignment.Center
                    }
                    val color = if (!isSwiping) {
                        Color.Transparent
                    } else when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                        SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                        else -> Color.Transparent
                    }
                    val icon = if (!isSwiping) null else when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> R.drawable.ic_download_rounded
                        SwipeToDismissBoxValue.EndToStart -> R.drawable.ic_delete_rounded
                        else -> null
                    }
                    val iconTint = when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.onPrimaryContainer
                        SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.onErrorContainer
                        else -> Color.Transparent
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(activeShape)
                            .background(color)
                            .padding(horizontal = 24.dp),
                        contentAlignment = alignment,
                    ) {
                        if (icon != null) {
                            Icon(
                                painter = painterResource(icon),
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                },
                content = {
                    if (useBigCardDesign) {
                        DownloadItemBigCardContent(
                            item = item,
                            shape = activeShape,
                            isSelected = isSelected,
                            isSelectionMode = isSelectionMode,
                            isReorderMode = isReorderMode,
                            onClick = onClick,
                            onLongClick = onLongClick,
                            onSelectToggle = onSelectToggle,
                            onMoveUp = onMoveUp,
                            onMoveDown = onMoveDown,
                            trailingAction = trailingAction,
                        )
                    } else {
                        DownloadItemCardContent(
                            item = item,
                            shape = activeShape,
                            isSelected = isSelected,
                            isSelectionMode = isSelectionMode,
                            isReorderMode = isReorderMode,
                            onClick = onClick,
                            onLongClick = onLongClick,
                            onSelectToggle = onSelectToggle,
                            onMoveUp = onMoveUp,
                            onMoveDown = onMoveDown,
                            trailingAction = trailingAction,
                        )
                    }
                }
            )
        } else {
            if (useBigCardDesign) {
                DownloadItemBigCardContent(
                    item = item,
                    shape = activeShape,
                    isSelected = isSelected,
                    isSelectionMode = isSelectionMode,
                    isReorderMode = isReorderMode,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onSelectToggle = onSelectToggle,
                    onMoveUp = onMoveUp,
                    onMoveDown = onMoveDown,
                    trailingAction = trailingAction,
                )
            } else {
                DownloadItemCardContent(
                    item = item,
                    shape = activeShape,
                    isSelected = isSelected,
                    isSelectionMode = isSelectionMode,
                    isReorderMode = isReorderMode,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onSelectToggle = onSelectToggle,
                    onMoveUp = onMoveUp,
                    onMoveDown = onMoveDown,
                    trailingAction = trailingAction,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadItemCardContent(
    item: DownloadItemSimple,
    shape: Shape,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    isReorderMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSelectToggle: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    trailingAction: @Composable (() -> Unit)?,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val cardInteractionSource = remember { MutableInteractionSource() }

    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        label = "cardColor",
    )
    val borderStroke = if (isSelected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else null

    val displayTitle = item.title.ifEmpty { item.playlistTitle.ifEmpty { item.url } }

    val formatPills = remember(item.format, item.type) {
        val pills = mutableListOf<String>()
        val note = item.format.format_note.uppercase().replace("\n", " ").trim()
        if (note.isNotEmpty()) pills.add(note)
        val container = item.format.container.uppercase().trim()
        if (container.isNotEmpty()) pills.add(container)
        val size = FileUtil.convertFileSize(item.format.filesize)
        if (size.isNotEmpty() && size != "?") pills.add(size)
        val codec = item.format.vcodec.ifEmpty { item.format.acodec }.uppercase().trim()
        if (codec.isNotEmpty() && codec != "NONE") pills.add(codec)
        pills
    }

    Surface(
        shape = shape,
        color = containerColor,
        border = borderStroke,
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(cardInteractionSource, reduceMotion = themeConfig.reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = cardInteractionSource,
                indication = androidx.compose.material3.ripple(bounded = true),
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    if (isSelectionMode) {
                        onSelectToggle()
                    } else {
                        onClick()
                    }
                },
                onLongClick = {
                    HapticUtil.performToggle(context, view)
                    onLongClick()
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Reorder actions or Multi-select checkbox
            if (isReorderMode) {
                Column(
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(end = 6.dp),
                ) {
                    if (onMoveUp != null) {
                        IconButton(onClick = onMoveUp, modifier = Modifier.size(26.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.ic_up),
                                contentDescription = stringResource(R.string.lyrics_move_up),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (onMoveDown != null) {
                        IconButton(onClick = onMoveDown, modifier = Modifier.size(26.dp)) {
                            Icon(
                                painter = painterResource(R.drawable.ic_down),
                                contentDescription = stringResource(R.string.lyrics_move_down),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            } else if (isSelectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onSelectToggle() },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }

            // Compact 16:9 thumbnail tightly matching Option A row height
            Box(
                modifier = Modifier
                    .width(106.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                PicassoImage(
                    url = item.thumb,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    placeholderRes = R.drawable.ic_video,
                )

                if (item.duration.isNotEmpty() && item.duration != "-1") {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp),
                    ) {
                        Text(
                            text = item.duration,
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }

                if (item.incognito) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_nightly),
                            contentDescription = stringResource(R.string.incognito),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .size(15.dp)
                                .padding(2.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Title + Metadata Pills (strictly single-line pills so row stays compact)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 4.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (item.author.isNotEmpty()) {
                    Text(
                        text = item.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Pills row — capped to 1 line with ellipsis
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val typeIcon = when (item.type) {
                        DownloadType.audio -> R.drawable.ic_music_rounded
                        DownloadType.video -> R.drawable.ic_video_rounded
                        DownloadType.command -> R.drawable.ic_terminal_rounded
                        else -> R.drawable.ic_music_rounded
                    }
                    val typeLabel = when (item.type) {
                        DownloadType.audio -> stringResource(R.string.audio)
                        DownloadType.video -> stringResource(R.string.video)
                        DownloadType.command -> "CMD"
                        else -> stringResource(R.string.audio)
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                painter = painterResource(typeIcon),
                                contentDescription = typeLabel,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = typeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    formatPills.firstOrNull()?.let { pillText ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Text(
                                text = pillText,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            // Trailing action
            if (trailingAction != null) {
                trailingAction()
            }
        }
    }
}

/**
 * 16:9 Full Card design for Queue, Scheduled, Cancelled, Errored, and Saved tabs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadItemBigCardContent(
    item: DownloadItemSimple,
    shape: Shape,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    isReorderMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSelectToggle: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    trailingAction: @Composable (() -> Unit)?,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val interactionSource = remember { MutableInteractionSource() }
    val displayTitle = item.title.ifEmpty { item.playlistTitle.ifEmpty { item.url } }
    val borderStroke = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null

    val typeLabel = when (item.type) {
        DownloadType.audio -> stringResource(R.string.audio)
        DownloadType.video -> stringResource(R.string.video)
        DownloadType.command -> "CMD"
        else -> stringResource(R.string.audio)
    }
    val sizeText = remember(item.format) {
        FileUtil.convertFileSize(item.format.filesize).takeIf { it.isNotEmpty() && it != "?" }
    }

    Surface(
        shape = shape,
        border = borderStroke,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .bouncyPressScale(interactionSource, reduceMotion = themeConfig.reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    if (isSelectionMode) onSelectToggle() else onClick()
                },
                onLongClick = {
                    HapticUtil.performToggle(context, view)
                    onLongClick()
                },
            ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            PicassoImage(
                url = item.thumb,
                contentDescription = displayTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                placeholderRes = R.drawable.ic_video,
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.6f),
                                Color.Black.copy(alpha = 0.25f),
                                Color.Black.copy(alpha = 0.85f),
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (isReorderMode) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(end = 8.dp),
                        ) {
                            if (onMoveUp != null) {
                                IconButton(onClick = onMoveUp, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_up),
                                        contentDescription = stringResource(R.string.lyrics_move_up),
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            if (onMoveDown != null) {
                                IconButton(onClick = onMoveDown, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_down),
                                        contentDescription = stringResource(R.string.lyrics_move_down),
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    } else if (isSelectionMode) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onSelectToggle() },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                    ) {
                        Text(
                            text = displayTitle,
                            color = Color.White,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                shadow = Shadow(Color.Black, Offset(2f, 2f), 3f),
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.author.isNotEmpty()) {
                            Text(
                                text = item.author,
                                color = Color.White.copy(alpha = 0.9f),
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    shadow = Shadow(Color.Black, Offset(2f, 2f), 3f),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }

                    if (trailingAction != null) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        ) {
                            trailingAction()
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = typeLabel,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        if (sizeText != null) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = sizeText,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    if (item.duration.isNotEmpty() && item.duration != "-1") {
                        Text(
                            text = item.duration,
                            color = Color.White.copy(alpha = 0.95f),
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                shadow = Shadow(Color.Black, Offset(2f, 2f), 3f),
                            ),
                        )
                    }
                }
            }
        }
    }
}
