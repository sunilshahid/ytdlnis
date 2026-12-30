package com.deniscerri.ytdl.ui.compose.vault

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
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.vault.VaultFailedDownload
import com.deniscerri.ytdl.vault.VaultField
import com.deniscerri.ytdl.vault.VaultLayoutMode
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultThumbnailCache
import com.deniscerri.ytdl.vault.VaultUiItem
import com.deniscerri.ytdl.vault.download.VaultDownloadJob
import com.deniscerri.ytdl.vault.download.VaultDownloadStatus
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun VaultGalleryContent(
    items: List<VaultUiItem>,
    selectedIds: Set<String>,
    isSelectionMode: Boolean,
    isDecoy: Boolean,
    searchQuery: String,
    isSearchActive: Boolean,
    layoutMode: VaultLayoutMode,
    visibleFields: Set<VaultField>,
    onItemClick: (VaultUiItem) -> Unit,
    onItemLongClick: (VaultUiItem) -> Unit,
    onItemInfo: (VaultUiItem) -> Unit = {},
    onItemRename: (VaultUiItem) -> Unit,
    onItemExport: (VaultUiItem) -> Unit,
    onItemDelete: (VaultUiItem) -> Unit,
    onToggleSelectAll: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onDeleteSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onOpenOptionsSheet: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenConfidentialBrowser: () -> Unit = {},
    onLockVault: () -> Unit,
    onOpenPicker: () -> Unit,
    vaultQueueJobs: List<VaultDownloadJob> = emptyList(),
    isVaultQueuePaused: Boolean = false,
    failedVaultDownloads: List<VaultFailedDownload> = emptyList(),
    unresolvedExportCleanups: List<VaultRepository.UnresolvedExportCleanupItem> = emptyList(),
    unreadableVaultItems: List<VaultRepository.UnreadableVaultItem> = emptyList(),
    onPauseResumeVaultQueue: () -> Unit = {},
    onCancelVaultJob: (String) -> Unit = {},
    onCancelAllVaultJobs: () -> Unit = {},
    onRetryFailedVaultDownload: (VaultFailedDownload) -> Unit = {},
    onDismissFailedVaultDownload: (VaultFailedDownload) -> Unit = {},
    onRetryUnresolvedExportCleanups: () -> Unit = {},
    onDismissUnresolvedExportCleanup: (VaultRepository.UnresolvedExportCleanupItem) -> Unit = {},
    onInspectUnreadableItems: () -> Unit = {},
    onMenuVisibilityChange: (Boolean) -> Unit = {},
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var topMoreMenuExpanded by remember { mutableStateOf(false) }
    if (topMoreMenuExpanded) {
        DisposableEffect(Unit) {
            onMenuVisibilityChange(true)
            onDispose { onMenuVisibilityChange(false) }
        }
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.vault_selected_count, selectedIds.size),
                            fontWeight = FontWeight.Bold
                        )
                    },
                    navigationIcon = {
                        Box(modifier = Modifier.padding(start = 8.dp)) {
                            LiquidGlassIconButton(
                                onClick = onExitSelectionMode,
                                glowColor = MaterialTheme.colorScheme.primary,
                                size = 40.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_close_24),
                                    contentDescription = stringResource(R.string.close),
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
                                onClick = onToggleSelectAll,
                                glowColor = MaterialTheme.colorScheme.primary,
                                size = 40.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_select_all),
                                    contentDescription = stringResource(R.string.select_all),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            LiquidGlassIconButton(
                                onClick = onDeleteSelected,
                                glowColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.error,
                                size = 40.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_delete_24),
                                    contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            LiquidGlassIconButton(
                                onClick = onExportSelected,
                                glowColor = MaterialTheme.colorScheme.primary,
                                size = 40.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_drive_file_move_24),
                                    contentDescription = stringResource(R.string.vault_decrypt),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                )
            } else {
                TopAppBar(
                    title = {
                        // Never render a "Decoy" indicator — preserves plausible deniability
                        @Suppress("UNUSED_EXPRESSION")
                        isDecoy
                        Text(
                            text = stringResource(R.string.private_vault),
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
                                onClick = onOpenConfidentialBrowser,
                                glowColor = MaterialTheme.colorScheme.primary,
                                size = 38.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_cb_browser),
                                    contentDescription = stringResource(R.string.confidential_browser),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            LiquidGlassIconButton(
                                onClick = onToggleSearch,
                                glowColor = MaterialTheme.colorScheme.primary,
                                size = 38.dp,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_search),
                                    contentDescription = stringResource(R.string.search),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Box {
                                LiquidGlassIconButton(
                                    onClick = { topMoreMenuExpanded = true },
                                    glowColor = MaterialTheme.colorScheme.primary,
                                    size = 38.dp,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_more_vert_24),
                                        contentDescription = stringResource(R.string.more),
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = topMoreMenuExpanded,
                                    onDismissRequest = { topMoreMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("View options") },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.baseline_sort_24),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            topMoreMenuExpanded = false
                                            onOpenOptionsSheet()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.settings)) },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_settings),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            topMoreMenuExpanded = false
                                            onOpenSettings()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vault_lock_now)) },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_lock),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            topMoreMenuExpanded = false
                                            onLockVault()
                                        }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        },
        floatingActionButton = {
            if (!isSelectionMode) {
                FloatingActionButton(
                    onClick = onOpenPicker,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_plus),
                        contentDescription = stringResource(R.string.vault_add_video)
                    )
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Search Input Row
            AnimatedVisibility(
                visible = isSearchActive,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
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
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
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

            // Dedicated Private Vault Download Queue Banner (primary session only)
            if (!isDecoy && vaultQueueJobs.isNotEmpty()) {
                VaultQueueBannerCard(
                    jobs = vaultQueueJobs,
                    isPaused = isVaultQueuePaused,
                    onPauseResume = onPauseResumeVaultQueue,
                    onCancelJob = onCancelVaultJob,
                    onCancelAll = onCancelAllVaultJobs,
                )
            }

            // Sealed Failed / Interrupted Vault Downloads Banner (V-10, primary session only)
            if (!isDecoy && failedVaultDownloads.isNotEmpty()) {
                VaultFailedDownloadsBannerCard(
                    failedItems = failedVaultDownloads,
                    onRetry = onRetryFailedVaultDownload,
                    onDismiss = onDismissFailedVaultDownload,
                )
            }

            // Unresolved Interrupted Plaintext Export Cleanup Warning (primary session only)
            if (!isDecoy && unresolvedExportCleanups.isNotEmpty()) {
                VaultUnresolvedExportsBannerCard(
                    items = unresolvedExportCleanups,
                    onRetryAll = onRetryUnresolvedExportCleanups,
                    onDismiss = onDismissUnresolvedExportCleanup,
                )
            }

            // Unreadable / Damaged Vault Items Diagnostic Banner (primary session only)
            if (!isDecoy && unreadableVaultItems.isNotEmpty()) {
                VaultUnreadableItemsBannerCard(
                    count = unreadableVaultItems.size,
                    onReview = onInspectUnreadableItems,
                )
            }

            if (items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(bottom = 64.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_lock),
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(Modifier.height(20.dp))

                        Text(
                            text = if (searchQuery.isNotBlank()) stringResource(R.string.no_results) else stringResource(R.string.private_vault),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            textAlign = TextAlign.Center
                        )

                        Spacer(Modifier.height(8.dp))

                        Text(
                            text = if (searchQuery.isNotBlank()) stringResource(R.string.vault_search_hint) else stringResource(R.string.vault_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp)
                        )
                    }
                }
            } else {
                val layoutBoundsTransform = remember {
                    BoundsTransform { _, _ ->
                        spring(dampingRatio = 0.84f, stiffness = 360f)
                    }
                }
                SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = layoutMode,
                        transitionSpec = {
                            fadeIn(tween(220)) togetherWith fadeOut(tween(180))
                        },
                        label = "vault_gallery_layout_morph",
                        modifier = Modifier.fillMaxSize(),
                    ) { targetMode ->
                        if (targetMode == VaultLayoutMode.GRID) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 160.dp),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(items, key = { it.meta.id }) { item ->
                                    val isSelected = item.meta.id in selectedIds
                                    VaultItemGridCard(
                                        item = item,
                                        isSelected = isSelected,
                                        isSelectionMode = isSelectionMode,
                                        visibleFields = visibleFields,
                                        onClick = { onItemClick(item) },
                                        onLongClick = { onItemLongClick(item) },
                                        onInfo = { onItemInfo(item) },
                                        onRename = { onItemRename(item) },
                                        onExport = { onItemExport(item) },
                                        onDelete = { onItemDelete(item) },
                                        onMenuVisibilityChange = onMenuVisibilityChange,
                                        sharedTransitionScope = this@SharedTransitionLayout,
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = layoutBoundsTransform,
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                itemsIndexed(items, key = { _, it -> it.meta.id }) { index, item ->
                                    val isSelected = item.meta.id in selectedIds
                                    VaultItemListCard(
                                        item = item,
                                        isSelected = isSelected,
                                        isSelectionMode = isSelectionMode,
                                        visibleFields = visibleFields,
                                        shape = segmentedItemShape(index, items.size),
                                        onClick = { onItemClick(item) },
                                        onLongClick = { onItemLongClick(item) },
                                        onInfo = { onItemInfo(item) },
                                        onRename = { onItemRename(item) },
                                        onExport = { onItemExport(item) },
                                        onDelete = { onItemDelete(item) },
                                        onMenuVisibilityChange = onMenuVisibilityChange,
                                        sharedTransitionScope = this@SharedTransitionLayout,
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = layoutBoundsTransform,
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun VaultItemGridCard(
    item: VaultUiItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    visibleFields: Set<VaultField>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onInfo: () -> Unit = {},
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onMenuVisibilityChange: (Boolean) -> Unit = {},
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    if (menuExpanded) {
        DisposableEffect(Unit) {
            onMenuVisibilityChange(true)
            onDispose { onMenuVisibilityChange(false) }
        }
    }
    var isPressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = spring(
            dampingRatio = 0.45f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "grid_card_scale"
    )

    val latestOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)
    val latestOnLongClick by androidx.compose.runtime.rememberUpdatedState(onLongClick)

    val gridCardShape = RoundedCornerShape(16.dp)
    val sharedCardMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_card_${item.meta.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(gridCardShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_card_${item.meta.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    clipInOverlayDuringTransition = OverlayClip(gridCardShape),
                )
            }
        }
    } else Modifier
    val sharedThumbMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            val thumbShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_thumb_${item.meta.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_thumb_${item.meta.id}"),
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
            .pointerInput(item.meta.id, isSelectionMode) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = { latestOnClick() },
                    onLongPress = { latestOnLongClick() }
                )
            },
        shape = gridCardShape,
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
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                val context = LocalContext.current
                var displayBitmap by remember(item.meta.id, item.thumbnail) {
                    mutableStateOf(
                        item.thumbnail?.takeIf { !it.isRecycled }
                            ?: VaultThumbnailCache.getCached(item.meta.id)
                    )
                }
                LaunchedEffect(item.meta.id) {
                    val cur = displayBitmap
                    if (cur == null || cur.isRecycled) {
                        val loaded = VaultThumbnailCache.loadThumbnail(context, item.meta.id)
                        if (loaded != null && !loaded.isRecycled) {
                            displayBitmap = loaded
                        }
                    }
                }
                val bmp = displayBitmap?.takeIf { !it.isRecycled }
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.meta.title,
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

                if (item.meta.durationMs > 0L) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xCC000000)
                    ) {
                        Text(
                            text = formatDuration(item.meta.durationMs),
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.meta.title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    if (!isSelectionMode) {
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_more_vert_24),
                                    contentDescription = stringResource(R.string.more),
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.info)) },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.ic_info), contentDescription = null)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onInfo()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vault_rename)) },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.ic_edit), contentDescription = null)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onRename()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vault_decrypt)) },
                                    leadingIcon = {
                                        Icon(painterResource(R.drawable.baseline_drive_file_move_24), contentDescription = null)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onExport()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(
                                            painterResource(R.drawable.baseline_delete_24),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onDelete()
                                    }
                                )
                            }
                        }
                    }
                }

                val subtitle = buildSubtitle(item, visibleFields)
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
fun VaultItemListCard(
    item: VaultUiItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    visibleFields: Set<VaultField>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onInfo: () -> Unit = {},
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onMenuVisibilityChange: (Boolean) -> Unit = {},
    shape: Shape = RoundedCornerShape(16.dp),
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    boundsTransform: BoundsTransform? = null,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    if (menuExpanded) {
        DisposableEffect(Unit) {
            onMenuVisibilityChange(true)
            onDispose { onMenuVisibilityChange(false) }
        }
    }
    var isPressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.975f else 1f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = 520f,
        ),
        label = "list_card_scale"
    )

    val latestOnClick by androidx.compose.runtime.rememberUpdatedState(onClick)
    val latestOnLongClick by androidx.compose.runtime.rememberUpdatedState(onLongClick)

    val sharedCardMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            if (boundsTransform != null) {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_card_${item.meta.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(shape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_card_${item.meta.id}"),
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
                    sharedContentState = rememberSharedContentState(key = "vault_thumb_${item.meta.id}"),
                    animatedVisibilityScope = animatedVisibilityScope,
                    boundsTransform = boundsTransform,
                    clipInOverlayDuringTransition = OverlayClip(thumbShape),
                )
            } else {
                Modifier.sharedBounds(
                    sharedContentState = rememberSharedContentState(key = "vault_thumb_${item.meta.id}"),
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
            .pointerInput(item.meta.id, isSelectionMode) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = { latestOnClick() },
                    onLongPress = { latestOnLongClick() }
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
                val context = LocalContext.current
                var displayBitmap by remember(item.meta.id, item.thumbnail) {
                    mutableStateOf(
                        item.thumbnail?.takeIf { !it.isRecycled }
                            ?: VaultThumbnailCache.getCached(item.meta.id)
                    )
                }
                LaunchedEffect(item.meta.id) {
                    val cur = displayBitmap
                    if (cur == null || cur.isRecycled) {
                        val loaded = VaultThumbnailCache.loadThumbnail(context, item.meta.id)
                        if (loaded != null && !loaded.isRecycled) {
                            displayBitmap = loaded
                        }
                    }
                }
                val bmp = displayBitmap?.takeIf { !it.isRecycled }
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.meta.title,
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
                    text = item.meta.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.5.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val subtitle = buildSubtitle(item, visibleFields)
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

            if (item.meta.durationMs > 0L) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatDuration(item.meta.durationMs),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            if (!isSelectionMode) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.baseline_more_vert_24),
                            contentDescription = stringResource(R.string.more),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.info)) },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_info), contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onInfo()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_rename)) },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.ic_edit), contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.vault_decrypt)) },
                            leadingIcon = {
                                Icon(painterResource(R.drawable.baseline_drive_file_move_24), contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onExport()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    painterResource(R.drawable.baseline_delete_24),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun buildSubtitle(item: VaultUiItem, visibleFields: Set<VaultField>): String {
    val meta = item.meta
    val parts = mutableListOf<String>()
    if (VaultField.RESOLUTION in visibleFields && meta.width > 0 && meta.height > 0) {
        parts.add("${meta.width}×${meta.height}")
    }
    if (VaultField.SIZE in visibleFields && meta.filesizeBytes > 0L) {
        parts.add(formatFileSize(meta.filesizeBytes))
    }
    if (VaultField.DURATION in visibleFields && meta.durationMs > 0L) {
        parts.add(formatDuration(meta.durationMs))
    }
    if (VaultField.DATE in visibleFields && meta.dateAddedMs > 0L) {
        parts.add(
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                .format(java.util.Date(meta.dateAddedMs))
        )
    }
    if (VaultField.AUTHOR in visibleFields && meta.author.isNotBlank()) {
        parts.add(meta.author)
    }
    if (VaultField.WEBSITE in visibleFields && meta.website.isNotBlank()) {
        parts.add(meta.website)
    }
    return parts.joinToString(" · ")
}

private fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return ""
    val totalSeconds = durationMs / 1000L
    val h = totalSeconds / 3600L
    val m = (totalSeconds % 3600L) / 60L
    val s = totalSeconds % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

@Composable
private fun VaultQueueBannerCard(
    jobs: List<VaultDownloadJob>,
    isPaused: Boolean,
    onPauseResume: () -> Unit,
    onCancelJob: (String) -> Unit,
    onCancelAll: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val activeCount = jobs.count {
        it.status == VaultDownloadStatus.ACTIVE || it.status == VaultDownloadStatus.SEALING
    }
    val queuedCount = jobs.count {
        it.status == VaultDownloadStatus.QUEUED ||
            it.status == VaultDownloadStatus.PAUSED ||
            it.status == VaultDownloadStatus.WAITING_FOR_WIFI
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.22f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_download_rounded),
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vault_queue_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isPaused) {
                            stringResource(R.string.vault_queue_paused)
                        } else {
                            stringResource(R.string.vault_queue_active_summary, activeCount, queuedCount)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = onPauseResume,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(
                        painter = painterResource(
                            if (isPaused) R.drawable.ic_play_rounded else R.drawable.ic_pause_rounded
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(
                            if (isPaused) R.string.vault_queue_resume_all else R.string.vault_queue_pause_all
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onCancelAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        text = stringResource(R.string.vault_queue_cancel_all),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.error,
                    )
                }
            }

            val previewJobs = jobs.take(3)
            previewJobs.forEach { job ->
                val label = job.item.title.ifBlank { job.item.url }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val detail = when (job.status) {
                                VaultDownloadStatus.SEALING -> "Encrypting…"
                                VaultDownloadStatus.PAUSED -> stringResource(R.string.vault_queue_paused)
                                VaultDownloadStatus.WAITING_FOR_WIFI -> job.statusLine.ifBlank { "Waiting for Wi-Fi…" }
                                VaultDownloadStatus.QUEUED -> "Queued"
                                VaultDownloadStatus.ACTIVE -> {
                                    if (job.progress > 0) "${job.progress}% · ${job.statusLine}"
                                    else job.statusLine.ifBlank { "Downloading…" }
                                }
                            }
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { onCancelJob(job.jobUuid) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.baseline_close_24),
                                contentDescription = stringResource(R.string.cancel),
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (job.status == VaultDownloadStatus.ACTIVE && job.progress > 0) {
                        LinearProgressIndicator(
                            progress = { (job.progress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = cs.primary,
                            trackColor = cs.surfaceContainerHighest,
                        )
                    } else if (job.status == VaultDownloadStatus.ACTIVE || job.status == VaultDownloadStatus.SEALING) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = cs.primary,
                            trackColor = cs.surfaceContainerHighest,
                        )
                    }
                }
            }

            if (jobs.size > previewJobs.size) {
                Text(
                    text = "+${jobs.size - previewJobs.size} more in Vault Queue",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VaultFailedDownloadsBannerCard(
    failedItems: List<VaultFailedDownload>,
    onRetry: (VaultFailedDownload) -> Unit,
    onDismiss: (VaultFailedDownload) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = cs.errorContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.30f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_error_24),
                    contentDescription = null,
                    tint = cs.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.vault_failed_downloads_title, failedItems.size),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onErrorContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val previewFailed = failedItems.take(3)
            previewFailed.forEach { failed ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = failed.title.ifBlank { failed.url },
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = cs.onErrorContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (failed.errorReason.isNotBlank()) {
                            Text(
                                text = failed.errorReason,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onErrorContainer.copy(alpha = 0.80f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    TextButton(
                        onClick = { onRetry(failed) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh_rounded),
                            contentDescription = null,
                            tint = cs.onErrorContainer,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.vault_failed_retry),
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onErrorContainer,
                        )
                    }
                    IconButton(
                        onClick = { onDismiss(failed) },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.baseline_close_24),
                            contentDescription = stringResource(R.string.vault_failed_dismiss),
                            tint = cs.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (failedItems.size > previewFailed.size) {
                Text(
                    text = "+${failedItems.size - previewFailed.size} more failed",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onErrorContainer.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun VaultUnresolvedExportsBannerCard(
    items: List<VaultRepository.UnresolvedExportCleanupItem>,
    onRetryAll: () -> Unit,
    onDismiss: (VaultRepository.UnresolvedExportCleanupItem) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = cs.tertiaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, cs.tertiary.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_error_24),
                    contentDescription = null,
                    tint = cs.tertiary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Unfinished export cleanup (${items.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onTertiaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onRetryAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(
                        text = "Retry",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onTertiaryContainer,
                    )
                }
            }

            items.take(3).forEach { entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.targetLabel,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = cs.onTertiaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = entry.reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onTertiaryContainer.copy(alpha = 0.82f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onDismiss(entry) },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.baseline_close_24),
                            contentDescription = "Dismiss",
                            tint = cs.onTertiaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultUnreadableItemsBannerCard(
    count: Int,
    onReview: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.baseline_error_24),
                contentDescription = null,
                tint = cs.error,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$count unreadable Vault item${if (count == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = cs.onSurface,
                )
                Text(
                    text = "Files are preserved until you review or remove them.",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
            TextButton(onClick = onReview) {
                Text("Review", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
