@file:Suppress("DEPRECATION")

package com.deniscerri.ytdl.ui.compose.home

import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.compose.components.EmptyState
import com.deniscerri.ytdl.ui.compose.components.YtdlActionChip
import com.deniscerri.ytdl.ui.compose.components.YtdlChip
import com.deniscerri.ytdl.ui.compose.dialogs.FailedFetchesSheet
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.YtDlpErrorClassifier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Screen composable for the Home tab (Phase 4a & 4b).
 *
 * Implements:
 * - Classic MaterialToolbar-proportioned Header: "YTDL.Ex" (YTDL in brand red / theme primary, . in onSurface, Ex in green)
 * - M3 SearchBar with leading search lens and trailing overflow menu (more_vert) offering
 *   clear results / clear search history / copy URLs alongside the search-provider switch
 * - Search suggestions, provider chips, paged result cards,
 * - Playlist filter chips, multi-selection mode, and floating action buttons.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    modifier: Modifier = Modifier,
    onSearchQueryChange: (String) -> Unit = {},
    onSearch: (String) -> Unit = {},
    onSearchActiveChange: (Boolean) -> Unit = {},
    onProviderSelected: (String) -> Unit = {},
    onPlaylistFilterSelected: (String) -> Unit = {},
    onSuggestionClick: (String) -> Unit = {},
    onSuggestionLongClick: (String) -> Unit = {},
    onItemClick: (ResultItem) -> Unit = {},
    onItemLongClick: (ResultItem) -> Unit = {},
    onAudioClick: (ResultItem) -> Unit = {},
    onAudioLongClick: (ResultItem) -> Unit = {},
    onVideoClick: (ResultItem) -> Unit = {},
    onVideoLongClick: (ResultItem) -> Unit = {},
    onDownloadAllClick: () -> Unit = {},
    onDownloadSelectedClick: () -> Unit = {},
    onCopiedUrlClick: (String) -> Unit = {},
    onCloseSelectionMode: () -> Unit = {},
    onSelectAllClick: () -> Unit = {},
    onInvertSelectionClick: () -> Unit = {},
    onDeleteSelectedClick: () -> Unit = {},
    onDeleteHistoryItem: (String) -> Unit = {},
    onConfirmDeleteSelected: () -> Unit = {},
    onDeleteAllFailed: () -> Unit = {},
    onRetryAllFailed: () -> Unit = {},
    onRetryFailedItem: (ResultViewModel.FailedQuery) -> Unit = {},
    onDownloadAnywayFailed: (ResultViewModel.FailedQuery) -> Unit = {},
    onOpenCookies: () -> Unit = {},
    onUpdateSelected: (ResultViewModel.AvailableUpdate) -> Unit = {},
    onDismissUpdate: (ResultViewModel.AvailableUpdate) -> Unit = {},
    onDismissAllUpdates: () -> Unit = {},
    onClearResults: () -> Unit = {},
    onClearSearchHistory: () -> Unit = {},
    onCopyUrls: () -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }

    var queryToDelete by remember { mutableStateOf<String?>(null) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }
    var showFailedFetchesSheet by remember { mutableStateOf(false) }
    var showUpdatesDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = state.isSearchActive || state.isSelectionMode) {
        if (state.isSelectionMode) {
            onCloseSelectionMode()
        } else if (state.isSearchActive) {
            keyboardController?.hide()
            focusManager.clearFocus()
            onSearchActiveChange(false)
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (state.isSelectionMode) {
                // Contextual selection app bar
                TopAppBar(
                    title = {
                        Text(
                            text = "${state.selectedItemIds.size}",
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onCloseSelectionMode()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close_rounded),
                                contentDescription = stringResource(R.string.close),
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onSelectAllClick()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_select_all_rounded),
                                contentDescription = stringResource(R.string.select_all),
                            )
                        }
                        IconButton(onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onInvertSelectionClick()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_select_between),
                                contentDescription = stringResource(R.string.invert_selected),
                            )
                        }
                        IconButton(onClick = {
                            HapticUtil.performTabSelect(context, view)
                            showDeleteSelectedDialog = true
                            onDeleteSelectedClick()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete_rounded),
                                contentDescription = stringResource(R.string.delete),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                )
            }
        },
        floatingActionButton = {
            // Keep FABs cleanly above the floating Liquid Glass bottom bar (and MiniPlayer when active)
            val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
            val hasMiniPlayerFlow = remember(prefs) {
                PlaybackController.state
                    .map { pb ->
                        val item = pb.currentItem
                        val dismissed = prefs.getBoolean("playback_dismissed", false)
                        item != null && item.type != PlaybackType.VIDEO && (!dismissed || pb.playing)
                    }
                    .distinctUntilChanged()
            }
            val initialMiniPlayer = remember(prefs) {
                val pb = PlaybackController.state.value
                val item = pb.currentItem
                val dismissed = prefs.getBoolean("playback_dismissed", false)
                item != null && item.type != PlaybackType.VIDEO && (!dismissed || pb.playing)
            }
            val hasMiniPlayer by hasMiniPlayerFlow.collectAsState(initial = initialMiniPlayer)
            val fabBottomClearance by animateDpAsState(
                targetValue = if (hasMiniPlayer) 168.dp else 94.dp,
                animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
                label = "homeFabBottomClearance",
            )
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = fabBottomClearance),
            ) {
                // Copied URL FAB
                AnimatedVisibility(
                    visible = !state.copiedUrl.isNullOrBlank() && !state.isSearchActive && state.searchQuery.trim() != state.copiedUrl.trim(),
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) + scaleIn(initialScale = 0.88f, animationSpec = MaterialTheme.motionScheme.fastSpatialSpec()) + expandVertically(),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + scaleOut(targetScale = 0.88f, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) + shrinkVertically(),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { state.copiedUrl?.let { onCopiedUrlClick(it) } },
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_clipboard),
                                contentDescription = null,
                            )
                        },
                        text = { Text(stringResource(R.string.link_you_copied)) },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                // Download All FAB
                AnimatedVisibility(
                    visible = state.showDownloadAllFab && !state.isSelectionMode && !state.isSearchActive,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = onDownloadAllClick,
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_down),
                                contentDescription = null,
                            )
                        },
                        text = { Text(stringResource(R.string.download_all)) },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }

                // Download Selected FAB
                AnimatedVisibility(
                    visible = state.isSelectionMode && state.selectedItemIds.isNotEmpty(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = onDownloadSelectedClick,
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_down),
                                contentDescription = null,
                            )
                        },
                        text = { Text(stringResource(R.string.download)) },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            // 1. App Header / Logo: YTDL.Ex (matches classic MaterialToolbar position, TitleLarge weight & colors, with Ex in green)
            if (!state.isSelectionMode) {
                val headerCs = MaterialTheme.colorScheme
                val isDarkHeader = headerCs.surface.luminance() < 0.5f
                val ytdlColor = if (
                    !config.materialYou &&
                    config.paletteId.equals("blue", ignoreCase = true) &&
                    config.customSeed == null
                ) {
                    Color(0xFFD43C3B)
                } else {
                    headerCs.primary
                }
                val exGreenColor = if (isDarkHeader) Color(0xFF66BB6A) else Color(0xFF2E7D32)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (state.isSearchActive) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    onSearchActiveChange(false)
                                }
                            } else Modifier
                        )
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(
                                SpanStyle(
                                    color = ytdlColor,
                                    fontWeight = FontWeight.Normal,
                                )
                            ) {
                                append("YTDL")
                            }
                            withStyle(
                                SpanStyle(
                                    color = headerCs.onSurface,
                                    fontWeight = FontWeight.Normal,
                                )
                            ) {
                                append(".")
                            }
                            withStyle(
                                SpanStyle(
                                    color = exGreenColor,
                                    fontWeight = FontWeight.Normal,
                                )
                            ) {
                                append("Ex")
                            }
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )

                    if (state.availableUpdates.isNotEmpty()) {
                        YtdlActionChip(
                            label = "${stringResource(R.string.update)} (${state.availableUpdates.size})",
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                showUpdatesDialog = true
                            },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_update_app),
                                    contentDescription = null,
                                    tint = headerCs.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }
            }

            // 2. Settings-style Liquid Glass + Palette Search Bar (stays a bar, never hides content behind)
            if (!state.isSelectionMode) {
                var showOverflowMenu by remember { mutableStateOf(false) }
                val isUrl = Patterns.WEB_URL.matcher(state.searchQuery).matches()
                val cs = MaterialTheme.colorScheme
                val isDark = cs.surface.luminance() < 0.5f
                val paletteGlow = cs.primary

                val barInteraction = remember { MutableInteractionSource() }
                val barPressed by barInteraction.collectIsPressedAsState()
                val barScale by animateFloatAsState(
                    targetValue = if (!config.reduceMotion && barPressed) 0.985f else 1f,
                    animationSpec = if (config.reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                    label = "homeSearchBarScale",
                )

                val rimBrush = remember(isDark, cs, paletteGlow, state.isSearchActive) {
                    val activeBoost = if (state.isSearchActive) 0.72f else 0.42f
                    Brush.linearGradient(
                        colors = if (isDark) {
                            listOf(
                                Color.White.copy(alpha = 0.36f),
                                paletteGlow.copy(alpha = activeBoost * 0.5f),
                                paletteGlow.copy(alpha = activeBoost),
                            )
                        } else {
                            listOf(
                                cs.outlineVariant.copy(alpha = 0.78f),
                                paletteGlow.copy(alpha = activeBoost * 0.65f),
                                paletteGlow.copy(alpha = activeBoost),
                            )
                        }
                    )
                }

                val fillBrush = remember(isDark, cs, state.isSearchActive) {
                    Brush.verticalGradient(
                        if (isDark) {
                            listOf(
                                cs.surfaceContainerHighest.copy(alpha = 0.88f),
                                cs.surfaceContainer.copy(alpha = 0.78f),
                                cs.primaryContainer.copy(alpha = if (state.isSearchActive) 0.30f else 0.20f),
                            )
                        } else {
                            listOf(
                                cs.surfaceContainerLow.copy(alpha = 0.96f),
                                cs.surfaceContainerLowest.copy(alpha = 0.94f),
                                cs.primaryContainer.copy(alpha = if (state.isSearchActive) 0.42f else 0.26f),
                            )
                        }
                    )
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .graphicsLayer {
                                scaleX = barScale
                                scaleY = barScale
                            }
                            .shadow(
                                elevation = if (state.isSearchActive) 10.dp else if (isDark) 8.dp else 5.dp,
                                shape = RoundedCornerShape(28.dp),
                                ambientColor = paletteGlow.copy(alpha = if (isDark) 0.28f else 0.20f),
                                spotColor = Color.Black.copy(alpha = if (isDark) 0.35f else 0.12f),
                            )
                            .clip(RoundedCornerShape(28.dp))
                            .background(fillBrush)
                            .border(
                                width = if (state.isSearchActive) 1.4.dp else 1.1.dp,
                                brush = rimBrush,
                                shape = RoundedCornerShape(28.dp),
                            )
                            .clickable(
                                interactionSource = barInteraction,
                                indication = null,
                                onClick = {
                                    onSearchActiveChange(true)
                                    searchFocusRequester.requestFocus()
                                    keyboardController?.show()
                                }
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Leading back when search active OR palette search lens button
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(cs.primaryContainer.copy(alpha = 0.75f))
                                    .clickable {
                                        HapticUtil.performTabSelect(context, view)
                                        if (state.isSearchActive && state.searchQuery.isBlank()) {
                                            keyboardController?.hide()
                                            focusManager.clearFocus()
                                            onSearchActiveChange(false)
                                        } else if (state.searchQuery.isNotBlank()) {
                                            keyboardController?.hide()
                                            focusManager.clearFocus()
                                            onSearchActiveChange(false)
                                            onSearch(state.searchQuery)
                                        } else {
                                            onSearchActiveChange(true)
                                            searchFocusRequester.requestFocus()
                                            keyboardController?.show()
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (state.isSearchActive && state.searchQuery.isBlank()) R.drawable.ic_back
                                        else R.drawable.ic_search_rounded
                                    ),
                                    contentDescription = stringResource(R.string.search),
                                    modifier = Modifier.size(19.dp),
                                    tint = cs.primary,
                                )
                            }

                            Spacer(Modifier.width(10.dp))

                            BasicTextField(
                                value = state.searchQuery,
                                onValueChange = onSearchQueryChange,
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(searchFocusRequester)
                                    .onFocusChanged { focusState ->
                                        if (focusState.isFocused && !state.isSearchActive) {
                                            onSearchActiveChange(true)
                                        }
                                    },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = {
                                        if (state.searchQuery.isNotBlank()) {
                                            HapticUtil.performTabSelect(context, view)
                                            keyboardController?.hide()
                                            focusManager.clearFocus()
                                            onSearchActiveChange(false)
                                            onSearch(state.searchQuery)
                                        }
                                    }
                                ),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = cs.onSurface,
                                ),
                                cursorBrush = SolidColor(cs.primary),
                                decorationBox = { innerTextField ->
                                    if (state.searchQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.search_hint),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = cs.onSurfaceVariant.copy(alpha = 0.72f),
                                            maxLines = 1,
                                        )
                                    }
                                    innerTextField()
                                }
                            )

                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        onSearchQueryChange("")
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_close_rounded),
                                        contentDescription = stringResource(R.string.clear),
                                        modifier = Modifier.size(18.dp),
                                        tint = cs.onSurfaceVariant,
                                    )
                                }
                            }

                            Box {
                                IconButton(
                                    onClick = {
                                        HapticUtil.performTabSelect(context, view)
                                        showOverflowMenu = true
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_more_vert_rounded),
                                        contentDescription = stringResource(R.string.more),
                                        modifier = Modifier.size(20.dp),
                                        tint = cs.primary,
                                    )
                                }
                                // 3-dots menu strictly limited to: Clear history (results), Clear search history, Copy URLs
                                DropdownMenu(
                                    expanded = showOverflowMenu,
                                    onDismissRequest = { showOverflowMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.remove_results)) },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete_sweep_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        enabled = state.results.isNotEmpty(),
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showOverflowMenu = false
                                            onClearResults()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.remove_search_history)) },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_history),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showOverflowMenu = false
                                            onClearSearchHistory()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.copy_urls)) },
                                        leadingIcon = {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_copy_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        },
                                        enabled = state.results.isNotEmpty(),
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            showOverflowMenu = false
                                            onCopyUrls()
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // 3. Controls under search when search is tapped (providers + failed/update alerts)
                    AnimatedVisibility(
                        visible = state.isSearchActive,
                        enter = expandVertically(
                            animationSpec = if (config.reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec()
                        ) + fadeIn(animationSpec = if (config.reduceMotion) snap() else tween(160)),
                        exit = shrinkVertically(
                            animationSpec = if (config.reduceMotion) snap() else tween(150)
                        ) + fadeOut(animationSpec = tween(120)),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (!isUrl && state.providers.isNotEmpty()) {
                                ProviderChips(
                                    providers = state.providers,
                                    selectedProvider = state.selectedProvider,
                                    onProviderSelected = onProviderSelected,
                                )
                            }

                            if (state.failedQueries.isNotEmpty() || state.availableUpdates.isNotEmpty()) {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (state.failedQueries.isNotEmpty()) {
                                        item {
                                            YtdlActionChip(
                                                label = "${stringResource(R.string.failed_to_fetch)} (${state.failedQueries.size})",
                                                onClick = {
                                                    HapticUtil.performTabSelect(context, view)
                                                    showFailedFetchesSheet = true
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        painter = painterResource(R.drawable.baseline_error_24),
                                                        contentDescription = null,
                                                        tint = cs.error,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                    if (state.availableUpdates.isNotEmpty()) {
                                        item {
                                            YtdlActionChip(
                                                label = "${stringResource(R.string.update)} (${state.availableUpdates.size})",
                                                onClick = {
                                                    HapticUtil.performTabSelect(context, view)
                                                    showUpdatesDialog = true
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_download_rounded),
                                                        contentDescription = null,
                                                        tint = cs.primary,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3.5 Always-visible Top Error Banner when a fetch fails (surfaces bot detection &
            //     cookies-required errors clearly even after the search bar closes).
            AnimatedVisibility(
                visible = !state.isSelectionMode && state.failedQueries.isNotEmpty(),
                enter = expandVertically(
                    animationSpec = if (config.reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec()
                ) + fadeIn(animationSpec = if (config.reduceMotion) snap() else tween(160)),
                exit = shrinkVertically(
                    animationSpec = if (config.reduceMotion) snap() else tween(150)
                ) + fadeOut(animationSpec = tween(120)),
            ) {
                HomeFailedFetchBannerCard(
                    failedQueries = state.failedQueries,
                    onOpenCookies = {
                        HapticUtil.performTabSelect(context, view)
                        onOpenCookies()
                    },
                    onRetryAll = {
                        HapticUtil.performTabSelect(context, view)
                        onRetryAllFailed()
                    },
                    onOpenDetails = {
                        HapticUtil.performTabSelect(context, view)
                        showFailedFetchesSheet = true
                    },
                    onDismissAll = {
                        HapticUtil.performTabSelect(context, view)
                        onDeleteAllFailed()
                    },
                )
            }

            // 4. Playlist Filter Chips (if multiple playlists detected)
            if (state.playlistFilters.isNotEmpty() && !state.isSearchActive) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        YtdlChip(
                            label = stringResource(R.string.all),
                            selected = state.selectedPlaylistFilter.isEmpty(),
                            onClick = { onPlaylistFilterSelected("") },
                        )
                    }
                    itemsIndexed(state.playlistFilters, key = { index, filter -> "${filter}_$index" }) { _, filter ->
                        YtdlChip(
                            label = filter,
                            selected = state.selectedPlaylistFilter == filter,
                            onClick = { onPlaylistFilterSelected(filter) },
                        )
                    }
                }
            }

            // 5. Results Section + Non-blocking Search Suggestions Bar Overlay (never hides background results)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.isLoading && state.results.isEmpty()) {
                    // Centered large Material 3 loading indicator (no ghost shimmer cards)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ContainedLoadingIndicator(
                            modifier = Modifier.size(72.dp)
                        )
                    }
                } else if (state.results.isEmpty() && !state.isLoading && !state.isSearchActive && state.searchQuery.isNotBlank()) {
                    // Show EmptyState only if user searched and no results were found
                    EmptyState(
                        title = stringResource(R.string.no_results),
                        iconRes = R.drawable.ic_search_rounded,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = state.results.isNotEmpty(),
                    enter = fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) +
                            slideInVertically(
                                initialOffsetY = { it / 4 },
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            ),
                    exit = fadeOut(animationSpec = tween(150))
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 120.dp),
                    ) {
                        itemsIndexed(state.results, key = { index, item -> "${item.id}_${item.url}_$index" }) { _, item ->
                            ResultCard(
                                modifier = Modifier.animateItem(),
                                item = item,
                                isSelected = state.selectedItemIds.contains(item.id),
                                isSelectionMode = state.isSelectionMode,
                                onClick = { onItemClick(item) },
                                onLongClick = { onItemLongClick(item) },
                                onAudioClick = { onAudioClick(item) },
                                onAudioLongClick = { onAudioLongClick(item) },
                                onVideoClick = { onVideoClick(item) },
                                onVideoLongClick = { onVideoLongClick(item) },
                            )
                        }
                    }
                }

                // Tap anywhere on Home outside the search bar/suggestions to stop active search & hide suggestions
                if (state.isSearchActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                keyboardController?.hide()
                                focusManager.clearFocus()
                                onSearchActiveChange(false)
                            }
                    )
                }

                // Floating non-blocking search suggestions panel (lets content behind stay visible)
                if (state.isSearchActive && state.suggestions.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .align(Alignment.TopCenter),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                        ),
                        tonalElevation = 6.dp,
                        shadowElevation = 6.dp,
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp),
                            contentPadding = PaddingValues(vertical = 6.dp),
                        ) {
                            itemsIndexed(state.suggestions, key = { index, suggestion -> "${suggestion.type}_${suggestion.text}_$index" }) { _, suggestion ->
                                SearchSuggestionRow(
                                    item = suggestion,
                                    onClick = { query ->
                                        HapticUtil.performTabSelect(context, view)
                                        keyboardController?.hide()
                                        focusManager.clearFocus()
                                        onSearchActiveChange(false)
                                        onSuggestionClick(query)
                                    },
                                    onLongClick = { query ->
                                        queryToDelete = query
                                        onSuggestionLongClick(query)
                                    },
                                    onAppendToSearch = onSearchQueryChange,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog: Delete single search history suggestion
    if (queryToDelete != null) {
        val text = queryToDelete!!
        AlertDialog(
            onDismissRequest = { queryToDelete = null },
            title = {
                Text(stringResource(R.string.you_are_going_to_delete) + " \"$text\"!")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteHistoryItem(text)
                        queryToDelete = null
                    }
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { queryToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Dialog: Delete multiple selected items
    if (showDeleteSelectedDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteSelectedDialog = false },
            title = {
                Text(stringResource(R.string.you_are_going_to_delete_multiple_items))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onConfirmDeleteSelected()
                        showDeleteSelectedDialog = false
                    }
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSelectedDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // ModalBottomSheet: Failed Fetches
    if (showFailedFetchesSheet && state.failedQueries.isNotEmpty()) {
        FailedFetchesSheet(
            failedQueries = state.failedQueries,
            onDismiss = { showFailedFetchesSheet = false },
            onDeleteAll = {
                onDeleteAllFailed()
                showFailedFetchesSheet = false
            },
            onRetryAll = {
                onRetryAllFailed()
                showFailedFetchesSheet = false
            },
            onRetryItem = { query ->
                onRetryFailedItem(query)
                if (state.failedQueries.size <= 1) {
                    showFailedFetchesSheet = false
                }
            },
            onDownloadAnyway = { query ->
                onDownloadAnywayFailed(query)
                if (state.failedQueries.size <= 1) {
                    showFailedFetchesSheet = false
                }
            },
            onOpenCookies = {
                showFailedFetchesSheet = false
                onOpenCookies()
            },
        )
    }

    // Dialog: Available Updates
    if (showUpdatesDialog && state.availableUpdates.isNotEmpty()) {
        val summary = pluralStringResource(
            R.plurals.updates_available_summary,
            state.availableUpdates.size,
            state.availableUpdates.size,
        )
        AlertDialog(
            onDismissRequest = { showUpdatesDialog = false },
            title = {
                Column {
                    Text(
                        text = stringResource(R.string.update),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.availableUpdates, key = {
                        when (it) {
                            is ResultViewModel.AvailableUpdate.App -> "app_${it.release.tag_name}"
                            is ResultViewModel.AvailableUpdate.Package -> "pkg_${it.item.title}_${it.release.version}"
                        }
                    }) { update ->
                        val updateTitle = when (update) {
                            is ResultViewModel.AvailableUpdate.App -> stringResource(
                                R.string.version_ready_to_download,
                                update.release.tag_name
                            )
                            is ResultViewModel.AvailableUpdate.Package -> "${update.item.title} (${update.release.version})"
                        }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    showUpdatesDialog = false
                                    onUpdateSelected(update)
                                },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_down),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = updateTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                IconButton(onClick = { onDismissUpdate(update) }) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_close_24),
                                        contentDescription = stringResource(R.string.close),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDismissAllUpdates()
                        showUpdatesDialog = false
                    }
                ) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        )
    }
}

@Composable
private fun HomeFailedFetchBannerCard(
    failedQueries: List<ResultViewModel.FailedQuery>,
    onOpenCookies: () -> Unit,
    onRetryAll: () -> Unit,
    onOpenDetails: () -> Unit,
    onDismissAll: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val classifiedPairs = remember(failedQueries) {
        failedQueries.map { it to YtDlpErrorClassifier.classify(it.error) }
    }
    val featured = classifiedPairs.firstOrNull { it.second.requiresCookies }
        ?: classifiedPairs.lastOrNull()
        ?: return
    val info = featured.second
    val countSuffix = if (failedQueries.size > 1) " (${failedQueries.size})" else ""

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onOpenDetails),
        shape = RoundedCornerShape(20.dp),
        color = cs.errorContainer.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.32f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    painter = painterResource(R.drawable.baseline_error_24),
                    contentDescription = null,
                    tint = cs.error,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${info.headline}$countSuffix",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onErrorContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = info.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer.copy(alpha = 0.86f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismissAll,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_close_24),
                        contentDescription = stringResource(R.string.dismiss),
                        tint = cs.onErrorContainer,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (info.requiresCookies) {
                    FilledTonalButton(
                        onClick = onOpenCookies,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.baseline_cookie_24),
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Use Cookies",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                TextButton(
                    onClick = onOpenDetails,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        text = "Details",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onErrorContainer,
                    )
                }
                TextButton(
                    onClick = onRetryAll,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Text(
                        text = stringResource(R.string.retry),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onErrorContainer,
                    )
                }
            }
        }
    }
}
