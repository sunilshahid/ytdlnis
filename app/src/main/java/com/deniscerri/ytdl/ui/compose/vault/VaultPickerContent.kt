package com.deniscerri.ytdl.ui.compose.vault

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.ui.play.device.DeviceThumbnailLoader
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.vault.VaultPickerField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun VaultPickerContent(
    state: VaultPickerState,
    thumbnailLoader: DeviceThumbnailLoader?,
    onToggleItem: (DeviceMedia) -> Unit,
    onToggleSelectAll: () -> Unit,
    onImportSelected: () -> Unit,
    onGrantPermission: () -> Unit,
    onSearchChange: (String) -> Unit,
    onToggleLayout: () -> Unit,
    onOpenOptions: () -> Unit,
    onBrowseSystem: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedCount = state.selectedIds.size
    var isSearchExpanded by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (selectedCount > 0) {
                            stringResource(R.string.vault_selected_count, selectedCount)
                        } else {
                            stringResource(R.string.vault_picker_title)
                        },
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 8.dp)) {
                        LiquidGlassIconButton(
                            onClick = onBackClick,
                            glowColor = MaterialTheme.colorScheme.primary,
                            size = 40.dp,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_back),
                                contentDescription = stringResource(R.string.back),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                },
                actions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        LiquidGlassIconButton(
                            onClick = {
                                val next = !isSearchExpanded
                                isSearchExpanded = next
                                if (!next && state.searchQuery.isNotEmpty()) {
                                    onSearchChange("")
                                }
                            },
                            glowColor = MaterialTheme.colorScheme.primary,
                            size = 38.dp,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_search),
                                contentDescription = stringResource(R.string.search),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        LiquidGlassIconButton(
                            onClick = onToggleSelectAll,
                            glowColor = MaterialTheme.colorScheme.primary,
                            size = 38.dp,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_select_all),
                                contentDescription = stringResource(R.string.select_all),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        LiquidGlassIconButton(
                            onClick = onOpenOptions,
                            glowColor = MaterialTheme.colorScheme.primary,
                            size = 38.dp,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_more_vert_24),
                                contentDescription = stringResource(R.string.more),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        LiquidGlassIconButton(
                            onClick = onBrowseSystem,
                            glowColor = MaterialTheme.colorScheme.primary,
                            size = 38.dp,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_folder_24),
                                contentDescription = stringResource(R.string.vault_picker_browse_system),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            if (selectedCount > 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    tonalElevation = 8.dp,
                    shadowElevation = 8.dp
                ) {
                    Box(modifier = Modifier.padding(16.dp)) {
                        Button(
                            onClick = onImportSelected,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lock),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.vault_picker_import_action, selectedCount),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            AnimatedVisibility(
                visible = isSearchExpanded,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    placeholder = { Text(stringResource(R.string.search)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_search),
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_close_24),
                                    contentDescription = stringResource(R.string.clear)
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(16.dp)
                )
            }

            when {
                !state.hasPermission -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_folder_24),
                                contentDescription = null,
                                modifier = Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.vault_picker_permission_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.vault_picker_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(20.dp))
                            Button(onClick = onGrantPermission) {
                                Text(stringResource(R.string.vault_picker_grant_permission))
                            }
                        }
                    }
                }

                state.isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.visibleVideos.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                painter = painterResource(R.drawable.ic_video),
                                contentDescription = null,
                                modifier = Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(R.string.vault_picker_empty),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                else -> {
                    val pickerBoundsTransform = remember {
                        BoundsTransform { _, _ ->
                            spring(dampingRatio = 0.84f, stiffness = 360f)
                        }
                    }
                    SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                        AnimatedContent(
                            targetState = state.isGridMode,
                            transitionSpec = {
                                fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                            },
                            label = "vault_picker_layout_morph",
                            modifier = Modifier.fillMaxSize(),
                        ) { targetIsGrid ->
                            if (targetIsGrid) {
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(minSize = 160.dp),
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    items(state.visibleVideos, key = { it.mediaId }) { media ->
                                        val isSelected = media.mediaId in state.selectedIds
                                        PickerGridCard(
                                            media = media,
                                            isSelected = isSelected,
                                            visibleFields = state.visibleFields,
                                            thumbnailLoader = thumbnailLoader,
                                            onClick = { onToggleItem(media) },
                                            sharedTransitionScope = this@SharedTransitionLayout,
                                            animatedVisibilityScope = this@AnimatedContent,
                                            boundsTransform = pickerBoundsTransform,
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    itemsIndexed(state.visibleVideos, key = { _, it -> it.mediaId }) { index, media ->
                                        val isSelected = media.mediaId in state.selectedIds
                                        PickerListCard(
                                            media = media,
                                            isSelected = isSelected,
                                            visibleFields = state.visibleFields,
                                            thumbnailLoader = thumbnailLoader,
                                            shape = segmentedItemShape(index, state.visibleVideos.size),
                                            onClick = { onToggleItem(media) },
                                            sharedTransitionScope = this@SharedTransitionLayout,
                                            animatedVisibilityScope = this@AnimatedContent,
                                            boundsTransform = pickerBoundsTransform,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PickerGridCard(
    media: DeviceMedia,
    isSelected: Boolean,
    visibleFields: Set<VaultPickerField>,
    thumbnailLoader: DeviceThumbnailLoader?,
    onClick: () -> Unit,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    modifier: Modifier = Modifier,
) {
    var thumbnail by remember(media.mediaId) {
        mutableStateOf(thumbnailLoader?.getCached(media))
    }
    var isPressed by remember { mutableStateOf(false) }

    LaunchedEffect(media.mediaId) {
        if (thumbnail == null && thumbnailLoader != null) {
            thumbnail = thumbnailLoader.getThumbnail(media)
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = spring(
            dampingRatio = 0.45f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "picker_grid_scale"
    )

    val latestOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)

    val gridShape = RoundedCornerShape(16.dp)
    val sharedCardMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_card_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(gridShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_card_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(gridShape),
                )
            }
        }
    } else Modifier
    val sharedThumbMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            val thumbShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_thumb_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_thumb_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            }
        }
    } else Modifier

    Card(
        modifier = modifier
            .then(sharedCardMod)
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(media.mediaId) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = { latestOnClick() }
                )
            },
        shape = gridShape,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 4.dp else 1.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .then(sharedThumbMod)
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF1E1E1E))
            ) {
                if (thumbnail != null && !thumbnail!!.isRecycled) {
                    Image(
                        bitmap = thumbnail!!.asImageBitmap(),
                        contentDescription = media.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_video),
                            contentDescription = null,
                            tint = Color(0x80FFFFFF),
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }

                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x66000000)),
                        contentAlignment = Alignment.TopStart
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(8.dp)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                val durationText = media.durationMs.takeIf { it > 0L }?.toStringTimeStamp().orEmpty()
                if (durationText.isNotBlank()) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xCC000000)
                    ) {
                        Text(
                            text = durationText,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = media.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val context = LocalContext.current
                val subtitle = remember(media, visibleFields) {
                    buildPickerSubtitle(context, media, visibleFields)
                }
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PickerListCard(
    media: DeviceMedia,
    isSelected: Boolean,
    visibleFields: Set<VaultPickerField>,
    thumbnailLoader: DeviceThumbnailLoader?,
    onClick: () -> Unit,
    shape: Shape = RoundedCornerShape(16.dp),
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    modifier: Modifier = Modifier,
) {
    var thumbnail by remember(media.mediaId) {
        mutableStateOf(thumbnailLoader?.getCached(media))
    }
    var isPressed by remember { mutableStateOf(false) }

    LaunchedEffect(media.mediaId) {
        if (thumbnail == null && thumbnailLoader != null) {
            thumbnail = thumbnailLoader.getThumbnail(media)
        }
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.975f else 1f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = 520f,
        ),
        label = "picker_list_scale"
    )

    val latestOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)

    val sharedCardMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_card_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(shape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_card_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(shape),
                )
            }
        }
    } else Modifier
    val thumbShape = RoundedCornerShape(12.dp)
    val sharedThumbMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_thumb_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "picker_thumb_${media.mediaId}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            }
        }
    } else Modifier

    Surface(
        modifier = modifier
            .then(sharedCardMod)
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .pointerInput(media.mediaId) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = { latestOnClick() }
                )
            },
        shape = shape,
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.68f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Compact square 46dp thumbnail matching outside PlayTrackRow
            Box(
                modifier = Modifier
                    .then(sharedThumbMod)
                    .size(46.dp)
                    .clip(thumbShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (thumbnail != null && !thumbnail!!.isRecycled) {
                    Image(
                        bitmap = thumbnail!!.asImageBitmap(),
                        contentDescription = media.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_video),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }

                if (!isSelected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.72f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_video),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(9.dp),
                        )
                    }
                }

                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = media.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.5.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val context = LocalContext.current
                val subtitle = remember(media, visibleFields) {
                    buildPickerSubtitle(context, media, visibleFields)
                }
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val durationText = media.durationMs.takeIf { it > 0L }?.toStringTimeStamp().orEmpty()
            if (durationText.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

private fun buildPickerSubtitle(
    context: android.content.Context,
    media: DeviceMedia,
    visibleFields: Set<VaultPickerField>
): String = buildList {
    if (VaultPickerField.PATH in visibleFields && media.folderName.isNotBlank()) {
        add(media.folderName)
    }
    if (VaultPickerField.RESOLUTION in visibleFields && media.width > 0 && media.height > 0) {
        add("${media.width}×${media.height}")
    }
    if (VaultPickerField.SIZE in visibleFields && media.sizeBytes > 0L) {
        add(Formatter.formatShortFileSize(context, media.sizeBytes))
    }
    if (VaultPickerField.DATE in visibleFields && media.dateAddedMs > 0L) {
        add(
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                .format(java.util.Date(media.dateAddedMs))
        )
    }
}.joinToString(" · ")
