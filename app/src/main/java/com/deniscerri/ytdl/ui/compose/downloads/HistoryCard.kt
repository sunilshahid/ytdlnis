@file:Suppress("DEPRECATION")

package com.deniscerri.ytdl.ui.compose.downloads

import android.text.format.DateFormat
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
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
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.FileUtil
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * In-memory cache of file-existence probes keyed by joined download paths.
 * Keeps `HistoryCard` first-frame composition free of synchronous main-thread
 * disk `stat()` syscalls while updating reactively from [Dispatchers.IO].
 */
private val historyFilePresenceCache = ConcurrentHashMap<String, Boolean>()
private val historyFilePresenceRevision = MutableStateFlow(0)

fun invalidateHistoryFilePresenceCache() {
    historyFilePresenceCache.clear()
    historyFilePresenceRevision.update { it + 1 }
}

@Composable
private fun rememberHistoryFilePresent(downloadPath: List<String>): Boolean {
    val rev by historyFilePresenceRevision.collectAsStateWithLifecycle()
    val cacheKey = remember(downloadPath) {
        downloadPath.filter { it.isNotBlank() }.joinToString(separator = "\u0000")
    }
    if (cacheKey.isEmpty()) return false
    val cached = historyFilePresenceCache[cacheKey]
    val present by produceState(
        initialValue = cached ?: true,
        key1 = cacheKey,
        key2 = rev,
    ) {
        val exists = withContext(Dispatchers.IO) {
            downloadPath.any { path -> path.isNotBlank() && FileUtil.exists(path) }
        }
        historyFilePresenceCache[cacheKey] = exists
        value = exists
    }
    return present
}

/**
 * Material 3 History Card (Phase 5).
 * Supports both the standard hero/backdrop design and the compact download card style.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DismissibleHistoryCard(
    item: HistoryItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    useDownloadCardDesign: Boolean,
    enableSwipe: Boolean,
    modifier: Modifier = Modifier,
    segmentedShape: Shape = RoundedCornerShape(20.dp),
    onSwipeLeft: () -> Unit = {},
    onSwipeRight: () -> Unit = {},
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onSelectToggle: () -> Unit = {},
    onActionClick: () -> Unit = {},
) {
    val activeShape = if (useDownloadCardDesign) segmentedShape else RoundedCornerShape(14.dp)

    if (enableSwipe) {
        val dismissState = rememberSwipeToDismissBoxState(
            confirmValueChange = { value ->
                when (value) {
                    SwipeToDismissBoxValue.EndToStart -> {
                        onSwipeLeft()
                        false
                    }
                    SwipeToDismissBoxValue.StartToEnd -> {
                        onSwipeRight()
                        false
                    }
                    SwipeToDismissBoxValue.Settled -> false
                }
            }
        )

        SwipeToDismissBox(
            state = dismissState,
            enableDismissFromStartToEnd = true,
            enableDismissFromEndToStart = true,
            modifier = modifier,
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
                    SwipeToDismissBoxValue.StartToEnd -> R.drawable.ic_refresh
                    SwipeToDismissBoxValue.EndToStart -> R.drawable.baseline_delete_24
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
                if (useDownloadCardDesign) {
                    HistoryDownloadCardDesign(
                        item = item,
                        isSelected = isSelected,
                        isSelectionMode = isSelectionMode,
                        shape = activeShape,
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onSelectToggle = onSelectToggle,
                        onActionClick = onActionClick,
                    )
                } else {
                    HistoryStandardCardDesign(
                        item = item,
                        isSelected = isSelected,
                        isSelectionMode = isSelectionMode,
                        shape = activeShape,
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onSelectToggle = onSelectToggle,
                        onActionClick = onActionClick,
                    )
                }
            }
        )
    } else {
        if (useDownloadCardDesign) {
            HistoryDownloadCardDesign(
                item = item,
                isSelected = isSelected,
                isSelectionMode = isSelectionMode,
                shape = activeShape,
                onClick = onClick,
                onLongClick = onLongClick,
                onSelectToggle = onSelectToggle,
                onActionClick = onActionClick,
                modifier = modifier,
            )
        } else {
            HistoryStandardCardDesign(
                item = item,
                isSelected = isSelected,
                isSelectionMode = isSelectionMode,
                shape = activeShape,
                onClick = onClick,
                onLongClick = onLongClick,
                onSelectToggle = onSelectToggle,
                onActionClick = onActionClick,
                modifier = modifier,
            )
        }
    }
}

/**
 * 16:9 Full Card history design preserving the previous hero overlay style.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryStandardCardDesign(
    item: HistoryItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSelectToggle: () -> Unit,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val dateTimeFormat = remember(context) {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm")
        SimpleDateFormat(pattern, Locale.getDefault())
    }

    val cardInteractionSource = remember { MutableInteractionSource() }
    val borderStroke = if (isSelected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else null

    val displayTitle = remember(item.title, item.url) {
        val raw = item.title.ifEmpty { item.url }
        if (raw.length > 100) raw.take(40) + "..." else raw
    }

    val dateFormatted = remember(item.time) {
        dateTimeFormat.format(Date(item.time * 1000L))
    }

    val filePresent = rememberHistoryFilePresent(item.downloadPath)
    val grayscaleFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }

    val typeIcon = when (item.type) {
        DownloadType.audio -> if (filePresent) R.drawable.ic_music_downloaded else R.drawable.ic_music
        DownloadType.video -> if (filePresent) R.drawable.ic_video_downloaded else R.drawable.ic_video
        DownloadType.command -> if (filePresent) R.drawable.ic_terminal else R.drawable.baseline_code_off_24
        else -> if (filePresent) R.drawable.ic_video_downloaded else R.drawable.ic_video
    }

    Surface(
        shape = shape,
        border = borderStroke,
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .bouncyPressScale(cardInteractionSource, reduceMotion = config.reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = cardInteractionSource,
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
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            // Background thumbnail (desaturated grayscale + dimmed when deleted, matching original YTDLnis)
            val localFallbackPath = remember(item.downloadPath) {
                item.downloadPath.firstOrNull { it.isNotBlank() }
            }
            PicassoImage(
                url = item.thumb,
                contentDescription = displayTitle,
                contentScale = ContentScale.Crop,
                colorFilter = if (filePresent) null else grayscaleFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (filePresent) 1f else 0.55f
                    },
                placeholderRes = R.drawable.ic_video,
                fallbackUri = if (filePresent) localFallbackPath else null,
            )

            // Scrim gradient for text contrast
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = if (filePresent) {
                                listOf(
                                    Color.Black.copy(alpha = 0.6f),
                                    Color.Black.copy(alpha = 0.25f),
                                    Color.Black.copy(alpha = 0.85f),
                                )
                            } else {
                                listOf(
                                    Color(0xFF1F1F1F).copy(alpha = 0.72f),
                                    Color(0xFF1F1F1F).copy(alpha = 0.55f),
                                    Color(0xFF1F1F1F).copy(alpha = 0.88f),
                                )
                            },
                        ),
                    ),
            )

            // Card content
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Top row: Checkbox / Title & Action Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (isSelectionMode) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onSelectToggle() },
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                            .graphicsLayer { alpha = if (filePresent) 1f else 0.58f },
                    ) {
                        Text(
                            text = displayTitle,
                            color = Color.White,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                shadow = Shadow(
                                    color = Color.Black,
                                    offset = Offset(2f, 2f),
                                    blurRadius = 3f,
                                ),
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
                                    shadow = Shadow(
                                        color = Color.Black,
                                        offset = Offset(2f, 2f),
                                        blurRadius = 3f,
                                    ),
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = if (filePresent) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(38.dp),
                        enabled = filePresent,
                        onClick = {
                            if (filePresent) {
                                onActionClick()
                            }
                        },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(typeIcon),
                                contentDescription = stringResource(R.string.share),
                                tint = if (filePresent) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Bottom row: Duration and Date/Time
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val durationText = if (item.downloadPath.size == 1) item.duration else "${item.downloadPath.size} files"
                    Text(
                        text = durationText,
                        color = Color.White.copy(alpha = 0.9f),
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            shadow = Shadow(
                                color = Color.Black,
                                offset = Offset(2f, 2f),
                                blurRadius = 3f,
                            ),
                        ),
                    )

                    Text(
                        text = dateFormatted,
                        color = Color.White.copy(alpha = 0.9f),
                        style = TextStyle(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            shadow = Shadow(
                                color = Color.Black,
                                offset = Offset(2f, 2f),
                                blurRadius = 3f,
                            ),
                        ),
                    )
                }
            }
        }
    }
}

/**
 * M3 Expressive Segmented Row (mini view) history card matching Settings & Logs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryDownloadCardDesign(
    item: HistoryItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onSelectToggle: () -> Unit,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val dateTimeFormat = remember(context) {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm")
        SimpleDateFormat(pattern, Locale.getDefault())
    }

    val cardInteractionSource = remember { MutableInteractionSource() }

    val filePresent = rememberHistoryFilePresent(item.downloadPath)
    val grayscaleFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }

    val containerColor by animateColorAsState(
        targetValue = when {
            isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            !filePresent -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        label = "historyCardColor",
    )
    val borderStroke = if (isSelected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else null

    val displayTitle = item.title.ifEmpty { item.url }
    val dateFormatted = remember(item.time) { dateTimeFormat.format(Date(item.time * 1000L)) }

    val typeIcon = when (item.type) {
        DownloadType.audio -> if (filePresent) R.drawable.ic_music_downloaded else R.drawable.ic_music
        DownloadType.video -> if (filePresent) R.drawable.ic_video_downloaded else R.drawable.ic_video
        DownloadType.command -> if (filePresent) R.drawable.ic_terminal else R.drawable.baseline_code_off_24
        else -> if (filePresent) R.drawable.ic_video_downloaded else R.drawable.ic_video
    }
    val typeLabel = when (item.type) {
        DownloadType.audio -> stringResource(R.string.audio)
        DownloadType.video -> stringResource(R.string.video)
        DownloadType.command -> "CMD"
        else -> stringResource(R.string.video)
    }

    Surface(
        shape = shape,
        color = containerColor,
        border = borderStroke,
        modifier = modifier
            .fillMaxWidth()
            .bouncyPressScale(cardInteractionSource, reduceMotion = config.reduceMotion)
            .clip(shape)
            .combinedClickable(
                interactionSource = cardInteractionSource,
                indication = androidx.compose.material3.ripple(bounded = true),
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelectionMode) {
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
                val localFallbackPath = remember(item.downloadPath) {
                    item.downloadPath.firstOrNull { it.isNotBlank() }
                }
                PicassoImage(
                    url = item.thumb,
                    contentDescription = displayTitle,
                    contentScale = ContentScale.Crop,
                    colorFilter = if (filePresent) null else grayscaleFilter,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (filePresent) 1f else 0.55f },
                    placeholderRes = R.drawable.ic_video,
                    fallbackUri = if (filePresent) localFallbackPath else null,
                )

                if (item.duration.isNotEmpty() && item.duration != "-1") {
                    Surface(
                        color = Color.Black.copy(alpha = 0.74f),
                        shape = RoundedCornerShape(5.dp),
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
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 4.dp)
                    .graphicsLayer { alpha = if (filePresent) 1f else 0.45f },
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = typeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    Text(
                        text = dateFormatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Surface(
                enabled = filePresent,
                onClick = {
                    if (filePresent) {
                        HapticUtil.performTabSelect(context, view)
                        onActionClick()
                    }
                },
                shape = CircleShape,
                color = if (filePresent) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(typeIcon),
                        contentDescription = stringResource(R.string.share),
                        tint = if (filePresent) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
