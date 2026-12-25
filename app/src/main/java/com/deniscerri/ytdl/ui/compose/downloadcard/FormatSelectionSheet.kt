package com.deniscerri.ytdl.ui.compose.downloadcard

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.settings.GlassIconButton
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction

/**
 * Full-bleed edge-to-edge format selection screen matching Settings' layered top-gradient UI.
 *
 * Uses Settings' Liquid Glass Back button (no bottom Dismiss bar), connected M3E ToggleButtons
 * (Audio | Video | All), seamless full-bleed LazyColumn (outer 28dp corners applied only to
 * first/last items so scrolled rows are never sliced by a viewport cutout), and haptics.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FormatSelectionSheet(
    formats: List<Format>,
    selectedFormat: Format?,
    onFormatSelected: (Format) -> Unit,
    onShowFormatDetails: (Format) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initialCategory: String = "ALL",
    isLoading: Boolean = false,
    onFetchFormats: (() -> Unit)? = null,
    canMultiSelectAudio: Boolean = false,
    selectedAudioFormats: List<Format> = emptyList(),
    onAudioFormatsSelected: ((List<Format>) -> Unit)? = null
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion

    var categoryFilter by remember(initialCategory) { mutableStateOf(initialCategory) }
    var sortOrder by remember { mutableStateOf("filesize") } // filesize, resolution, codec, id
    var headerHeightPx by remember { mutableIntStateOf(0) }

    BackHandler(onBack = onDismiss)

    val usingGenericPresets = formats.isEmpty()
    val effectiveFormats = remember(formats, context) {
        if (formats.isNotEmpty()) {
            formats
        } else {
            val formatUtil = FormatUtil(context)
            formatUtil.getGenericVideoFormats(context.resources) +
                formatUtil.getGenericAudioFormats(context.resources)
        }
    }

    val filteredFormats = remember(effectiveFormats, categoryFilter, sortOrder) {
        val list = when (categoryFilter) {
            "VIDEO" -> effectiveFormats.filter { !it.isAudioOnlyFormat() }
            "AUDIO" -> effectiveFormats.filter { it.isAudioOnlyFormat() }
            else -> effectiveFormats
        }
        when (sortOrder) {
            "filesize" -> list.sortedByDescending { it.filesize }
            "resolution" -> list.sortedByDescending { (it.width ?: 0) * (it.height ?: 0) }
            "codec" -> list.sortedBy { it.vcodec }
            "id" -> list.sortedBy { it.format_id }
            else -> list
        }
    }

    val cs = MaterialTheme.colorScheme
    val surfaceColor = cs.surface
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val headerTopPadding = remember(headerHeightPx, statusBarTop, density) {
        if (headerHeightPx > 0) with(density) { headerHeightPx.toDp() }
        else statusBarTop + 126.dp
    }

    CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(surfaceColor)
        ) {
            // Layer 0: Full-bleed scrollable format list (no viewport cutout clip)
            if (isLoading) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = headerTopPadding,
                            bottom = navBarBottom + 24.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    repeat(5) { idx ->
                        val shape = RoundedCornerShape(
                            topStart = if (idx == 0) 28.dp else 4.dp,
                            topEnd = if (idx == 0) 28.dp else 4.dp,
                            bottomStart = if (idx == 4) 28.dp else 4.dp,
                            bottomEnd = if (idx == 4) 28.dp else 4.dp,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(68.dp)
                                .clip(shape)
                                .background(cs.surfaceContainer)
                        )
                    }
                }
            } else {
                val multiSelectedIds = remember(selectedAudioFormats) {
                    selectedAudioFormats.map { it.format_id }.toSet()
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = headerTopPadding,
                        bottom = navBarBottom + 28.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (usingGenericPresets && onFetchFormats != null) {
                        item(key = "generic_presets_fetch_banner") {
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = cs.secondaryContainer,
                                contentColor = cs.onSecondaryContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 12.dp),
                                    ) {
                                        Text(
                                            text = "Generic quality presets",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "Fetch live streams if you want exact tracks",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSecondaryContainer.copy(alpha = 0.8f),
                                        )
                                    }
                                    val fetchInteraction = remember { MutableInteractionSource() }
                                    Surface(
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            onFetchFormats()
                                        },
                                        shape = CircleShape,
                                        color = cs.primary,
                                        contentColor = cs.onPrimary,
                                        interactionSource = fetchInteraction,
                                        modifier = Modifier.bouncyPressScale(fetchInteraction, reduceMotion = reduceMotion),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_refresh_rounded),
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = "Fetch",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    itemsIndexed(
                        items = filteredFormats,
                        key = { index, it -> "${it.format_id}_$index" },
                    ) { index, format ->
                        val isAudioFmt = format.isAudioOnlyFormat()
                        val isSelected = if (canMultiSelectAudio && isAudioFmt && onAudioFormatsSelected != null) {
                            format.format_id in multiSelectedIds
                        } else {
                            selectedFormat?.format_id == format.format_id
                        }
                        FormatRow(
                            format = format,
                            isSelected = isSelected,
                            isFirst = index == 0,
                            isLast = index == filteredFormats.lastIndex,
                            reduceMotion = reduceMotion,
                            onSelect = {
                                HapticUtil.performToggle(context, view)
                                if (canMultiSelectAudio && isAudioFmt && onAudioFormatsSelected != null) {
                                    val updated = if (format.format_id in multiSelectedIds) {
                                        selectedAudioFormats.filterNot { it.format_id == format.format_id }
                                    } else {
                                        selectedAudioFormats + format
                                    }
                                    onAudioFormatsSelected(updated)
                                } else {
                                    onFormatSelected(format)
                                }
                            },
                            onDetails = {
                                HapticUtil.performTabSelect(context, view)
                                onShowFormatDetails(format)
                            }
                        )
                    }
                    if (canMultiSelectAudio && selectedAudioFormats.isNotEmpty() && onAudioFormatsSelected != null) {
                        item(key = "multi_audio_confirm_spacer") {
                            Spacer(Modifier.height(72.dp))
                        }
                    }
                }

                if (canMultiSelectAudio && selectedAudioFormats.isNotEmpty() && onAudioFormatsSelected != null) {
                    Surface(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onAudioFormatsSelected(selectedAudioFormats)
                            onDismiss()
                        },
                        shape = CircleShape,
                        color = cs.primary,
                        contentColor = cs.onPrimary,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp),
                    ) {
                        Text(
                            text = "Confirm ${selectedAudioFormats.size} audio ${if (selectedAudioFormats.size == 1) "track" else "tracks"}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
            }

            // Layer 1: Smooth Top-Solid to Bottom-Translucent Gradient Header (Settings style)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .onSizeChanged { headerHeightPx = it.height }
                    .background(
                        Brush.verticalGradient(
                            0.00f to surfaceColor,
                            0.68f to surfaceColor,
                            0.88f to surfaceColor.copy(alpha = 0.85f),
                            1.00f to surfaceColor.copy(alpha = 0.00f),
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .padding(bottom = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(
                        onClick = onDismiss,
                        glowColor = cs.primary,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_back),
                            contentDescription = stringResource(R.string.back),
                            modifier = Modifier.size(20.dp),
                            tint = cs.primary,
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    Text(
                        text = stringResource(R.string.select_format),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    Spacer(Modifier.width(8.dp))

                    Surface(
                        shape = CircleShape,
                        color = cs.surfaceContainerHigh,
                        contentColor = cs.onSurfaceVariant,
                    ) {
                        Text(
                            text = when {
                                isLoading -> "Fetching..."
                                usingGenericPresets -> "${filteredFormats.size} presets"
                                else -> "${filteredFormats.size} formats"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }

                    if (onFetchFormats != null && !isLoading) {
                        Spacer(Modifier.width(6.dp))
                        GlassIconButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onFetchFormats()
                            },
                            glowColor = cs.primary,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_refresh_rounded),
                                contentDescription = stringResource(R.string.update_formats),
                                modifier = Modifier.size(18.dp),
                                tint = cs.primary,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Connected 3-Tab Filter Selector matching DownloadConfigSheet (Audio | Video | All)
                val categories = listOf(
                    Triple("AUDIO", stringResource(R.string.audio), R.drawable.ic_music_rounded),
                    Triple("VIDEO", stringResource(R.string.video), R.drawable.ic_video_rounded),
                    Triple("ALL", stringResource(R.string.all), null),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    categories.forEachIndexed { index, (catKey, label, iconRes) ->
                        val isSelected = categoryFilter == catKey
                        val shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            categories.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        ToggleButton(
                            checked = isSelected,
                            onCheckedChange = {
                                HapticUtil.performTabSelect(context, view)
                                categoryFilter = catKey
                            },
                            modifier = Modifier.weight(1f),
                            shapes = shapes,
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.primaryContainer,
                                checkedContentColor = cs.onPrimaryContainer,
                            ),
                        ) {
                            if (iconRes != null) {
                                Icon(
                                    painter = painterResource(iconRes),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                text = label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Layer 2: Soft bottom gradient scrim over navigation bar (no Dismiss button bar needed)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .height(navBarBottom + 32.dp)
                    .background(
                        Brush.verticalGradient(
                            0.00f to surfaceColor.copy(alpha = 0.00f),
                            0.62f to surfaceColor.copy(alpha = 0.85f),
                            1.00f to surfaceColor,
                        )
                    )
            )
        }
    }
}

/**
 * Full-screen Dialog host with smooth M3E container-transform open & reverse close animation
 * expanding from and collapsing smoothly back into [sourceBoundsInScreen] (the resolution pill).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FormatSelectionDialogOverlay(
    formats: List<Format>,
    selectedFormat: Format?,
    initialCategory: String = "ALL",
    isLoading: Boolean = false,
    onFetchFormats: (() -> Unit)? = null,
    sourceBoundsInScreen: Rect?,
    onFormatSelected: (Format) -> Unit,
    onDismissFinished: () -> Unit,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val motionScheme = MaterialTheme.motionScheme
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val progress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    var isClosing by remember { mutableStateOf(false) }
    var detailFormat by remember { mutableStateOf<Format?>(null) }

    LaunchedEffect(Unit) {
        if (!reduceMotion) {
            progress.animateTo(1f, motionScheme.defaultSpatialSpec())
        }
    }

    fun closeAnimated() {
        if (isClosing) return
        isClosing = true
        scope.launch {
            if (!reduceMotion) {
                // Use a bounded tween instead of an asymptotic spring so the full-screen Dialog
                // unmounts briskly without an invisible settling tail blocking taps underneath.
                progress.animateTo(0f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
            }
            onDismissFinished()
        }
    }

    Dialog(
        onDismissRequest = { closeAnimated() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        val view = LocalView.current
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(0f)
            if (isClosing) {
                dialogWindow?.addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                )
            }
        }

        val rootLoc = remember { IntArray(2) }

        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
        ) {
            SideEffect {
                view.rootView.getLocationOnScreen(rootLoc)
            }
            val cw = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val ch = constraints.maxHeight.toFloat().coerceAtLeast(1f)

            val localStartRect = remember(sourceBoundsInScreen, rootLoc[0], rootLoc[1], cw, ch) {
                if (sourceBoundsInScreen != null && !sourceBoundsInScreen.isEmpty) {
                    sourceBoundsInScreen.translate(-rootLoc[0].toFloat(), -rootLoc[1].toFloat())
                } else {
                    val fallbackW = (cw * 0.85f).coerceAtLeast(1f)
                    val fallbackH = with(density) { 58.dp.toPx() }
                    Rect(
                        left = (cw - fallbackW) / 2f,
                        top = ch * 0.42f,
                        right = (cw + fallbackW) / 2f,
                        bottom = ch * 0.42f + fallbackH,
                    )
                }
            }

            val p = progress.value.coerceIn(0f, 1f)
            val curLeft = lerpFloat(localStartRect.left, 0f, p)
            val curTop = lerpFloat(localStartRect.top, 0f, p)
            val curW = lerpFloat(localStartRect.width, cw, p).coerceAtLeast(1f)
            val curH = lerpFloat(localStartRect.height, ch, p).coerceAtLeast(1f)
            val startCornerPx = (localStartRect.height / 2f).coerceAtMost(with(density) { 32.dp.toPx() })
            val curCornerDp = with(density) { lerpFloat(startCornerPx, 0f, p).toDp() }
            val containerBg = lerp(cs.primaryContainer, cs.surface, p)
            // Keep content partially visible down into the tail of collapse, and dissolve container
            // smoothly into the underlying FormatSelectorPill so no blank opaque box lingers.
            val contentAlpha = if (isClosing) {
                (p / 0.60f).coerceIn(0f, 1f)
            } else {
                ((p - 0.14f) / 0.86f).coerceIn(0f, 1f)
            }
            val containerAlpha = if (isClosing) {
                (p / 0.28f).coerceIn(0f, 1f)
            } else {
                1f
            }

            // Soft backdrop scrim synchronized with container progress
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f * p))
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                    .width(with(density) { curW.toDp() })
                    .height(with(density) { curH.toDp() })
                    .graphicsLayer { alpha = containerAlpha }
                    .clip(RoundedCornerShape(curCornerDp))
                    .background(containerBg)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = contentAlpha }
                ) {
                    FormatSelectionSheet(
                        formats = formats,
                        selectedFormat = selectedFormat,
                        initialCategory = initialCategory,
                        isLoading = isLoading,
                        onFetchFormats = onFetchFormats,
                        onFormatSelected = { format ->
                            if (!isClosing) {
                                onFormatSelected(format)
                                closeAnimated()
                            }
                        },
                        onShowFormatDetails = { detailFormat = it },
                        onDismiss = { closeAnimated() },
                    )
                }
            }

            if (detailFormat != null) {
                YtdlBottomSheet(
                    onDismissRequest = { detailFormat = null },
                ) {
                    FormatDetailsSheet(
                        format = detailFormat!!,
                        onDismiss = { detailFormat = null }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun FormatRow(
    format: Format,
    isSelected: Boolean,
    isFirst: Boolean = false,
    isLast: Boolean = false,
    reduceMotion: Boolean = false,
    onSelect: () -> Unit,
    onDetails: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }

    val topCorner by animateDpAsState(
        targetValue = when {
            isSelected -> 16.dp
            isFirst -> 28.dp
            else -> 4.dp
        },
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "formatRowTopCorner",
    )
    val bottomCorner by animateDpAsState(
        targetValue = when {
            isSelected -> 16.dp
            isLast -> 28.dp
            else -> 4.dp
        },
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "formatRowBottomCorner",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "formatRowBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "formatRowFg",
    )
    val dotScale by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "formatDotScale",
    )

    Surface(
        shape = RoundedCornerShape(
            topStart = topCorner,
            topEnd = topCorner,
            bottomStart = bottomCorner,
            bottomEnd = bottomCorner,
        ),
        color = containerColor,
        contentColor = contentColor,
        border = if (isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        } else null,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = onSelect,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Animated selection radio indicator
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .border(
                        width = 2.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        },
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (dotScale > 0.01f) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .graphicsLayer {
                                scaleX = dotScale
                                scaleY = dotScale
                            }
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = format.format_note.ifBlank { format.format_id },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Uniform non-wrapping single-line metadata row (container pill + codec + fps + filesize)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (format.container.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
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
                                text = format.container.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }

                    val isAudioRow = format.isAudioOnlyFormat()
                    val codec = if (isAudioRow) {
                        format.acodec
                    } else {
                        format.vcodec.takeIf { it != "none" && it.isNotBlank() } ?: format.acodec
                    }
                    if (codec.isNotBlank() && codec != "none") {
                        Text(
                            text = codec,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isSelected) {
                                contentColor.copy(alpha = 0.85f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }

                    if (isAudioRow) {
                        val bitrateLabel = format.formattedAudioBitrate()
                        if (bitrateLabel != null && !format.format_note.contains("kbps", ignoreCase = true)) {
                            Text(
                                text = bitrateLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) {
                                    contentColor.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        val langCode = format.lang.orEmpty()
                        if (langCode.isNotBlank() && !langCode.equals("None", ignoreCase = true)) {
                            Text(
                                text = langCode,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) {
                                    contentColor.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else {
                        val fps = format.fps.orEmpty()
                        if (fps.isNotBlank() && fps != "0") {
                            Text(
                                text = "${fps}fps",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) {
                                    contentColor.copy(alpha = 0.85f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    if (format.filesize > 0L) {
                        Text(
                            text = FileUtil.convertFileSize(format.filesize),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            IconButton(
                onClick = onDetails,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_info),
                    contentDescription = "Details",
                    tint = if (isSelected) contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}


