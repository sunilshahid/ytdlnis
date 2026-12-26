package com.deniscerri.ytdl.ui.compose.downloadcard

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.ui.compose.components.PicassoImage
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.vault.rememberVaultStealthEnabled
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.HapticUtil

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadConfigSheet(
    state: DownloadConfigState,
    incognito: Boolean,
    vaultMode: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onDownloadTypeChange: (DownloadType) -> Unit,
    onToggleIncognito: () -> Unit,
    onToggleVault: () -> Unit,
    onPickFormat: () -> Unit = {},
    onPickAudioFormat: () -> Unit = {},
    onPickCut: () -> Unit = {},
    onPickCrop: () -> Unit = {},
    onPickExtraCommands: () -> Unit = {},
    onPickSubtitles: () -> Unit = {},
    onPickSponsorBlock: () -> Unit = {},
    onPickLyrics: () -> Unit = {},
    onPickFilenameTemplate: () -> Unit = {},
    onScheduleClick: () -> Unit = {},
    onDownloadClick: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onSaveForLaterClick: () -> Unit = {},
    onDismiss: () -> Unit,
    onOpenUrlClick: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    isSubmitting: Boolean = false,
    onFormatPillBoundsChanged: (Rect) -> Unit = {},
    onAudioPillBoundsChanged: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val nestedScrollInterop = rememberNestedScrollInteropConnection()
    val cs = MaterialTheme.colorScheme

    CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .background(cs.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .nestedScroll(nestedScrollInterop)
                    .verticalScroll(scrollState)
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 114.dp)
            ) {
                // Drag handle bar
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(cs.primary.copy(alpha = 0.45f))
                )
                Spacer(modifier = Modifier.height(16.dp))

                // Header: Thumbnail + Title + Author
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.thumbUrl.isNotBlank()) {
                        PicassoImage(
                            downloadPreview = true,
                            url = state.thumbUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 84.dp, height = 56.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.title.ifBlank { stringResource(R.string.download) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (state.author.isNotBlank()) {
                            Text(
                                text = state.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Download Type Selector (Audio, Video, Command) — M3E Connected ButtonGroup
                val types = listOf(DownloadType.audio, DownloadType.video, DownloadType.command)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    types.forEachIndexed { index, type ->
                        val isSelected = state.downloadType == type
                        val label = when (type) {
                            DownloadType.audio -> stringResource(R.string.audio)
                            DownloadType.video -> stringResource(R.string.video)
                            DownloadType.command -> "CMD"
                            else -> type.name
                        }
                        val iconRes = when (type) {
                            DownloadType.audio -> R.drawable.ic_music_rounded
                            DownloadType.video -> R.drawable.ic_video_rounded
                            else -> R.drawable.ic_terminal_rounded
                        }
                        val shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            types.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        ToggleButton(
                            checked = isSelected,
                            onCheckedChange = {
                                HapticUtil.performTabSelect(context, view)
                                onDownloadTypeChange(type)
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
                            Icon(
                                painter = painterResource(iconRes),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Icon-Only Quick Tiles: Incognito, Private Vault & Schedule
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ConfigQuickTile(
                        iconRes = R.drawable.ic_incognito,
                        contentDesc = stringResource(R.string.incognito),
                        selected = incognito,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            onToggleIncognito()
                        },
                        modifier = Modifier.weight(1f),
                    )

                    if (state.downloadType == DownloadType.video && !rememberVaultStealthEnabled()) {
                        ConfigQuickTile(
                            iconRes = R.drawable.ic_lock,
                            contentDesc = stringResource(R.string.private_vault),
                            selected = vaultMode,
                            reduceMotion = reduceMotion,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                onToggleVault()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (!vaultMode) {
                        ConfigQuickTile(
                            iconRes = R.drawable.ic_schedule_rounded,
                            contentDesc = stringResource(R.string.schedule),
                            selected = false,
                            reduceMotion = reduceMotion,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onScheduleClick()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Type-specific flat grouped vertical options
                when (state.downloadType) {
                    DownloadType.audio -> {
                        AudioOptionsSection(
                            state = state,
                            reduceMotion = reduceMotion,
                            onEvent = onEvent,
                            onPickFormat = onPickFormat,
                            onPickLyrics = onPickLyrics,
                            onPickSponsorBlock = onPickSponsorBlock,
                            onPickCut = onPickCut,
                            onPickExtraCommands = onPickExtraCommands,
                            onPickFilenameTemplate = onPickFilenameTemplate,
                            onFormatPillBoundsChanged = onFormatPillBoundsChanged,
                        )
                    }
                    DownloadType.video -> {
                        VideoOptionsSection(
                            state = state,
                            reduceMotion = reduceMotion,
                            onEvent = onEvent,
                            onPickFormat = onPickFormat,
                            onPickAudioFormat = onPickAudioFormat,
                            onPickSubtitles = onPickSubtitles,
                            onPickSponsorBlock = onPickSponsorBlock,
                            onPickCut = onPickCut,
                            onPickCrop = onPickCrop,
                            onPickExtraCommands = onPickExtraCommands,
                            onPickFilenameTemplate = onPickFilenameTemplate,
                            onFormatPillBoundsChanged = onFormatPillBoundsChanged,
                            onAudioPillBoundsChanged = onAudioPillBoundsChanged,
                        )
                    }
                    DownloadType.command -> {
                        CommandOptionsSection(
                            state = state,
                            reduceMotion = reduceMotion,
                            onEvent = onEvent,
                            onPickExtraCommands = onPickExtraCommands,
                            onPickFilenameTemplate = onPickFilenameTemplate,
                        )
                    }
                    else -> {}
                }

                if (state.url.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    TextButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onOpenUrlClick()
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(
                            text = state.url,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Sticky Settings-style Bottom Gradient Bar (Cancel + Download)
            // Disallow parent BottomSheetBehavior touch interception while pressing the action bar
            // so slight thumb jitter on Cancel/Download never gets stolen as a sheet drag.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .pointerInput(view) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.pressed }) {
                                    view.parent?.requestDisallowInterceptTouchEvent(true)
                                }
                            }
                        }
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .background(
                        Brush.verticalGradient(
                            0.00f to cs.surface.copy(alpha = 0.00f),
                            0.32f to cs.surface.copy(alpha = 0.92f),
                            1.00f to cs.surface,
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            onDismiss()
                        },
                        enabled = !isSubmitting,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = {
                            if (!isSubmitting) {
                                HapticUtil.performTabSelect(context, view)
                                onDownloadClick()
                            }
                        },
                        enabled = !isSubmitting,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1.5f)
                            .heightIn(min = 48.dp),
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = cs.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.downloading))
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_download_rounded),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.download))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConfigQuickTile(
    @DrawableRes iconRes: Int,
    contentDesc: String,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }

    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 32.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "quickTileCorner",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (!reduceMotion && selected) 1.1f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "quickTileIconScale",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "quickTileBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "quickTileFg",
    )

    Surface(
        modifier = modifier
            .height(52.dp)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .semantics {
                contentDescription = contentDesc
                role = Role.Switch
            },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = if (!selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        } else null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDesc,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                tint = contentColor,
            )
        }
    }
}

@Composable
private fun ConfigSectionHeader(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        trailing?.invoke()
    }
}

@Composable
private fun ConfigSegmentedGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
private fun ConfigRowSurface(
    reduceMotion: Boolean,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(
                interactionSource = interactionSource,
                reduceMotion = reduceMotion,
                enabled = onClick != null,
            ),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = ripple(bounded = true),
                            onClick = onClick,
                        )
                    } else Modifier
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun SponsorBlockRow(
    enabled: Boolean,
    selectedFilters: List<String>,
    reduceMotion: Boolean,
    onToggle: (Boolean) -> Unit,
    onPickCategories: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    ConfigRowSurface(
        reduceMotion = reduceMotion,
        onClick = {
            HapticUtil.performToggle(context, view)
            onToggle(!enabled)
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sponsorblock),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (enabled && selectedFilters.isNotEmpty()) {
                    Text(
                        text = "${selectedFilters.size} active",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onPickCategories()
                    }
                ) {
                    Text("Categories")
                }
                YtdlSwitch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                )
            }
        }
    }
}

@Composable
private fun CutActionRow(
    cutStart: String,
    cutEnd: String,
    cutSections: String = "",
    reduceMotion: Boolean,
    onPickCut: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val summary = when {
        cutSections.isNotBlank() -> {
            val sections = cutSections.split(";").filter { it.isNotBlank() }
            if (sections.size > 1) "${sections.size} cuts · ${sections.first()}"
            else sections.firstOrNull()?.replace("-", " → ")
        }
        cutStart.isNotBlank() || cutEnd.isNotBlank() -> "${cutStart.ifBlank { "00:00" }} → ${cutEnd.ifBlank { "End" }}"
        else -> null
    }

    ConfigActionRow(
        title = stringResource(R.string.cut),
        summary = summary,
        iconRes = R.drawable.ic_cut,
        reduceMotion = reduceMotion,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            onPickCut()
        },
    )
}

@Composable
private fun FilenameTemplateRow(
    template: String,
    reduceMotion: Boolean,
    onPickFilenameTemplate: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    ConfigActionRow(
        title = stringResource(R.string.file_name_template),
        summary = template.takeIf { it.isNotBlank() },
        iconRes = R.drawable.ic_edit,
        reduceMotion = reduceMotion,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            onPickFilenameTemplate()
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioOptionsSection(
    state: DownloadConfigState,
    reduceMotion: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onPickFormat: () -> Unit,
    onPickLyrics: () -> Unit,
    onPickSponsorBlock: () -> Unit,
    onPickCut: () -> Unit,
    onPickExtraCommands: () -> Unit,
    onPickFilenameTemplate: () -> Unit,
    onFormatPillBoundsChanged: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current

    Column(modifier = Modifier.fillMaxWidth()) {
        ConfigSectionHeader(title = stringResource(R.string.audio))

        FormatSelectorPill(
            selectedFormat = state.selectedFormat,
            isAudio = true,
            reduceMotion = reduceMotion,
            onBoundsChanged = onFormatPillBoundsChanged,
            onClick = {
                HapticUtil.performTabSelect(context, view)
                onPickFormat()
            },
        )
        Spacer(modifier = Modifier.height(10.dp))

        // Format Card Group
        ConfigSegmentedGroup {
            ConfigRowSurface(reduceMotion = reduceMotion) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = "Container",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ConnectedOptionGroup(
                        options = listOf("mp3", "m4a", "opus", "flac", "wav"),
                        selectedOption = state.container,
                        labelTransform = { it.uppercase() },
                        onSelect = { onEvent(DownloadConfigEvent.SelectContainer(it)) },
                    )
                }
            }

            ConfigRowSurface(reduceMotion = reduceMotion) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = stringResource(R.string.bitrate),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ConnectedOptionGroup(
                        options = listOf("320", "256", "192", "128"),
                        selectedOption = state.audioBitrate,
                        labelTransform = { "${it}k" },
                        onSelect = { onEvent(DownloadConfigEvent.SelectAudioBitrate(it)) },
                    )
                }
            }
        }

        // Lyrics & Tags Card Group
        ConfigSectionHeader(title = "Lyrics & Tags")
        ConfigSegmentedGroup {
            ConfigRowSurface(
                reduceMotion = reduceMotion,
                onClick = {
                    HapticUtil.performToggle(context, view)
                    onEvent(DownloadConfigEvent.ToggleEmbedLyrics(!state.embedLyrics))
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.embed_lyrics),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        val lyricsDetail = buildList {
                            if (state.embedTtml) add("TTML")
                            if (state.saveLrc) add("Save .lrc")
                            if (state.customLyricsFile.isNotBlank()) add("Custom match")
                            if (state.lyricsOffset != 0L) add("${state.lyricsOffset}ms")
                        }.joinToString(" · ")
                        if (lyricsDetail.isNotBlank()) {
                            Text(
                                text = lyricsDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onPickLyrics()
                            }
                        ) {
                            Text("Options")
                        }
                        YtdlSwitch(
                            checked = state.embedLyrics,
                            onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedLyrics(it)) },
                        )
                    }
                }
            }

            ConfigSwitchRow(
                title = stringResource(R.string.embed_thumb),
                checked = state.embedThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.save_thumb),
                checked = state.saveThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSaveThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = "Crop Thumbnail",
                checked = state.cropThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleCropThumbnail(it)) }
            )
        }

        // Chapters & SponsorBlock Group
        ConfigSectionHeader(title = "Chapters & SponsorBlock")
        ConfigSegmentedGroup {
            ConfigSwitchRow(
                title = stringResource(R.string.split_by_chapters),
                checked = state.splitByChapters,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSplitByChapters(it)) }
            )
            SponsorBlockRow(
                enabled = state.sponsorBlock,
                selectedFilters = state.sponsorBlockFilters,
                reduceMotion = reduceMotion,
                onToggle = { onEvent(DownloadConfigEvent.ToggleSponsorBlock(it)) },
                onPickCategories = onPickSponsorBlock,
            )
        }

        // Tools & Output Group
        ConfigSectionHeader(title = "Tools & Output")
        ConfigSegmentedGroup {
            CutActionRow(
                cutStart = state.cutStart,
                cutEnd = state.cutEnd,
                cutSections = state.cutSections,
                reduceMotion = reduceMotion,
                onPickCut = onPickCut,
            )
            ConfigActionRow(
                title = stringResource(R.string.extra_commands),
                summary = state.extraCommands.takeIf { it.isNotBlank() },
                iconRes = R.drawable.ic_terminal_rounded,
                reduceMotion = reduceMotion,
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onPickExtraCommands()
                }
            )
            FilenameTemplateRow(
                template = state.customFileNameTemplate,
                reduceMotion = reduceMotion,
                onPickFilenameTemplate = onPickFilenameTemplate,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoOptionsSection(
    state: DownloadConfigState,
    reduceMotion: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onPickFormat: () -> Unit,
    onPickAudioFormat: () -> Unit = {},
    onPickSubtitles: () -> Unit,
    onPickSponsorBlock: () -> Unit,
    onPickCut: () -> Unit,
    onPickCrop: () -> Unit,
    onPickExtraCommands: () -> Unit,
    onPickFilenameTemplate: () -> Unit,
    onFormatPillBoundsChanged: (Rect) -> Unit = {},
    onAudioPillBoundsChanged: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val multiAudioTracks = remember(state.availableAudioFormats) {
        distinctMultiAudioTracks(state.availableAudioFormats)
    }
    val hasMultiAudioTracks = multiAudioTracks.size >= 2

    Column(modifier = Modifier.fillMaxWidth()) {
        ConfigSectionHeader(title = stringResource(R.string.video))

        FormatSelectorPill(
            selectedFormat = state.selectedFormat,
            isAudio = false,
            reduceMotion = reduceMotion,
            onBoundsChanged = onFormatPillBoundsChanged,
            onClick = {
                HapticUtil.performTabSelect(context, view)
                onPickFormat()
            },
        )
        AnimatedVisibility(visible = !state.removeAudio && !state.multiAudioEnabled) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(8.dp))
                FormatSelectorPill(
                    selectedFormat = state.selectedAudioFormat,
                    isAudio = true,
                    reduceMotion = reduceMotion,
                    fallbackTitle = stringResource(R.string.best_quality),
                    fallbackSubtitle = "Best audio · Tap to choose track",
                    onBoundsChanged = onAudioPillBoundsChanged,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onPickAudioFormat()
                    },
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))

        // Container + Multi-Audio Group
        ConfigSegmentedGroup {
            ConfigRowSurface(reduceMotion = reduceMotion) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Container",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        AnimatedVisibility(
                            visible = state.multiAudioEnabled,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Text(
                                    text = "Switched to MKV for multi-audio",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    ConnectedOptionGroup(
                        options = listOf("mp4", "mkv", "webm"),
                        selectedOption = state.container,
                        disabledOptions = if (state.multiAudioEnabled) setOf("mp4", "webm") else emptySet(),
                        labelTransform = { it.uppercase() },
                        onSelect = { onEvent(DownloadConfigEvent.SelectContainer(it)) },
                    )
                }
            }

            if (!state.removeAudio && !state.vaultMode) {
                MultiAudioSectionRows(
                    tracks = multiAudioTracks,
                    hasMultiAudioTracks = hasMultiAudioTracks,
                    formatsLoaded = state.availableFormats.isNotEmpty(),
                    enabled = state.multiAudioEnabled,
                    selectedIds = state.selectedMultiAudioIds,
                    defaultId = state.defaultMultiAudioId,
                    reduceMotion = reduceMotion,
                    onToggleMultiAudio = { onEvent(DownloadConfigEvent.ToggleMultiAudio(it)) },
                    onToggleTrack = { onEvent(DownloadConfigEvent.ToggleMultiAudioTrack(it)) },
                    onSetDefaultTrack = { onEvent(DownloadConfigEvent.SetDefaultMultiAudioTrack(it)) },
                )
            }
        }

        // Subtitles Group
        ConfigSectionHeader(title = stringResource(R.string.subtitles))
        ConfigSegmentedGroup {
            ConfigRowSurface(
                reduceMotion = reduceMotion,
                onClick = {
                    HapticUtil.performToggle(context, view)
                    onEvent(DownloadConfigEvent.ToggleEmbedSubtitles(!state.embedSubtitles))
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.embed_subtitles),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        if (state.subtitleLanguages.isNotBlank()) {
                            Text(
                                text = "Lang: ${state.subtitleLanguages}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                onPickSubtitles()
                            }
                        ) {
                            Text("Languages")
                        }
                        YtdlSwitch(
                            checked = state.embedSubtitles,
                            onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedSubtitles(it)) },
                        )
                    }
                }
            }
            ConfigSwitchRow(
                title = stringResource(R.string.save_subs),
                checked = state.writeSubtitles,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleWriteSubtitles(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.save_auto_subs),
                checked = state.writeAutoSubtitles,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleWriteAutoSubtitles(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.burn_subs),
                subtitle = if (state.vaultMode) "Unavailable in Private Vault" else null,
                checked = state.burnSubtitles && !state.vaultMode,
                enabled = !state.vaultMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleBurnSubtitles(it)) }
            )
        }

        // Thumbnails & Chapters Group
        ConfigSectionHeader(title = "Thumbnails & Chapters")
        ConfigSegmentedGroup {
            ConfigSwitchRow(
                title = stringResource(R.string.embed_thumb),
                checked = state.embedThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.save_thumb),
                subtitle = if (state.vaultMode) "Unavailable in Private Vault" else null,
                checked = state.saveThumbnail && !state.vaultMode,
                enabled = !state.vaultMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSaveThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.add_chapters),
                checked = state.embedChapters,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedChapters(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.split_by_chapters),
                subtitle = if (state.vaultMode) "Unavailable in Private Vault" else null,
                checked = state.splitByChapters && !state.vaultMode,
                enabled = !state.vaultMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSplitByChapters(it)) }
            )
        }

        // SponsorBlock & Playback Options Group
        ConfigSectionHeader(title = "SponsorBlock & Playback")
        ConfigSegmentedGroup {
            if (!state.vaultMode) {
                SponsorBlockRow(
                    enabled = state.sponsorBlock,
                    selectedFilters = state.sponsorBlockFilters,
                    reduceMotion = reduceMotion,
                    onToggle = { onEvent(DownloadConfigEvent.ToggleSponsorBlock(it)) },
                    onPickCategories = onPickSponsorBlock,
                )
            }
            ConfigSwitchRow(
                title = "Also Download As Audio",
                subtitle = if (state.vaultMode) "Unavailable in Private Vault" else null,
                checked = state.alsoDownloadAsAudio && !state.vaultMode,
                enabled = !state.vaultMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleAlsoDownloadAsAudio(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.remove_audio),
                checked = state.removeAudio,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleRemoveAudio(it)) }
            )
            ConfigSwitchRow(
                title = stringResource(R.string.recode_video),
                subtitle = if (state.vaultMode) "Unavailable in Private Vault" else null,
                checked = state.recodeVideo && !state.vaultMode,
                enabled = !state.vaultMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleRecodeVideo(it)) }
            )
            ConfigSwitchRow(
                title = "Compatibility Mode",
                subtitle = if (state.multiAudioEnabled) "Unavailable while Multi-audio is active" else null,
                checked = state.compatibilityMode,
                enabled = !state.multiAudioEnabled,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleCompatibilityMode(it)) }
            )
        }

        // Live Stream Group
        if (!state.vaultMode) {
            ConfigSectionHeader(title = stringResource(R.string.live_stream))
            ConfigSegmentedGroup {
                ConfigSwitchRow(
                    title = stringResource(R.string.live_from_start),
                    checked = state.liveFromStart,
                    reduceMotion = reduceMotion,
                    onCheckedChange = { onEvent(DownloadConfigEvent.ToggleLiveFromStart(it)) }
                )
                val waitEnabled = state.waitForVideoMinutes > 0
                ConfigRowSurface(
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        onEvent(DownloadConfigEvent.SetWaitForVideoMinutes(if (waitEnabled) 0 else 1))
                    },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.wait_for_video),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (waitEnabled) {
                                    Text(
                                        text = "${stringResource(R.string.retry_every)} ${state.waitForVideoMinutes} min",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            YtdlSwitch(
                                checked = waitEnabled,
                                onCheckedChange = { enabled ->
                                    onEvent(DownloadConfigEvent.SetWaitForVideoMinutes(if (enabled) 1 else 0))
                                },
                            )
                        }

                        AnimatedVisibility(visible = waitEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledTonalIconButton(
                                    onClick = {
                                        HapticUtil.performStepTick(context, view)
                                        val next = (state.waitForVideoMinutes - 1).coerceAtLeast(1)
                                        onEvent(DownloadConfigEvent.SetWaitForVideoMinutes(next))
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Text("−", fontWeight = FontWeight.Bold)
                                }
                                Text(
                                    text = "${state.waitForVideoMinutes} min",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                )
                                FilledTonalIconButton(
                                    onClick = {
                                        HapticUtil.performStepTick(context, view)
                                        val next = (state.waitForVideoMinutes + 1).coerceAtMost(120)
                                        onEvent(DownloadConfigEvent.SetWaitForVideoMinutes(next))
                                    },
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Text("+", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Tools & Output Group
        if (!state.vaultMode) {
            ConfigSectionHeader(title = "Tools & Output")
            ConfigSegmentedGroup {
                CutActionRow(
                    cutStart = state.cutStart,
                    cutEnd = state.cutEnd,
                    cutSections = state.cutSections,
                    reduceMotion = reduceMotion,
                    onPickCut = onPickCut,
                )
                ConfigActionRow(
                    title = stringResource(R.string.crop),
                    summary = if (state.cropValues.isNotBlank()) "Cropped (${state.cropValues})" else null,
                    iconRes = R.drawable.ic_crop_rounded,
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onPickCrop()
                    }
                )
                ConfigActionRow(
                    title = stringResource(R.string.extra_commands),
                    summary = state.extraCommands.takeIf { it.isNotBlank() },
                    iconRes = R.drawable.ic_terminal_rounded,
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onPickExtraCommands()
                    }
                )
                FilenameTemplateRow(
                    template = state.customFileNameTemplate,
                    reduceMotion = reduceMotion,
                    onPickFilenameTemplate = onPickFilenameTemplate,
                )
            }
        }
    }
}

@Composable
private fun CommandOptionsSection(
    state: DownloadConfigState,
    reduceMotion: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onPickExtraCommands: () -> Unit,
    onPickFilenameTemplate: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    Column(modifier = Modifier.fillMaxWidth()) {
        ConfigSectionHeader(title = stringResource(R.string.command))

        ConfigSegmentedGroup {
            ConfigRowSurface(reduceMotion = reduceMotion) {
                Box(modifier = Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = state.customCommand,
                        onValueChange = { onEvent(DownloadConfigEvent.SetCustomCommand(it)) },
                        label = { Text("Command Template / Options") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        shape = RoundedCornerShape(16.dp),
                    )
                }
            }
            ConfigActionRow(
                title = stringResource(R.string.extra_commands),
                summary = state.extraCommands.takeIf { it.isNotBlank() },
                iconRes = R.drawable.ic_terminal_rounded,
                reduceMotion = reduceMotion,
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onPickExtraCommands()
                }
            )
            FilenameTemplateRow(
                template = state.customFileNameTemplate,
                reduceMotion = reduceMotion,
                onPickFilenameTemplate = onPickFilenameTemplate,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FormatSelectorPill(
    selectedFormat: Format?,
    isAudio: Boolean,
    reduceMotion: Boolean,
    fallbackTitle: String = "Best / Default Format",
    fallbackSubtitle: String = "Tap to choose resolution & quality",
    onBoundsChanged: (Rect) -> Unit = {},
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val rootLocation = remember { IntArray(2) }
    val interactionSource = remember { MutableInteractionSource() }

    val titleText = selectedFormat?.let { f -> f.format_note.ifBlank { f.format_id } } ?: fallbackTitle
    val subtitleText = selectedFormat?.toFormatSubtitle(isAudio)?.takeIf { it.isNotBlank() } ?: fallbackSubtitle

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                view.rootView.getLocationOnScreen(rootLocation)
                val b = coords.boundsInWindow()
                onBoundsChanged(b.translate(rootLocation[0].toFloat(), rootLocation[1].toFloat()))
            }
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(if (isAudio) R.drawable.ic_music_rounded else R.drawable.ic_video_rounded),
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MultiAudioSectionRows(
    tracks: List<Format>,
    hasMultiAudioTracks: Boolean,
    formatsLoaded: Boolean,
    enabled: Boolean,
    selectedIds: List<String>,
    defaultId: String?,
    reduceMotion: Boolean,
    onToggleMultiAudio: (Boolean) -> Unit,
    onToggleTrack: (String) -> Unit,
    onSetDefaultTrack: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme

    val subtitle = when {
        enabled && selectedIds.size < 2 -> "Select at least 2 tracks to merge"
        enabled -> "${selectedIds.size} of ${tracks.size} tracks selected · MKV"
        hasMultiAudioTracks -> "Merge multiple language tracks"
        !formatsLoaded -> "Checking audio tracks…"
        else -> "Single audio track only"
    }

    ConfigRowSurface(
        reduceMotion = reduceMotion,
        onClick = if (hasMultiAudioTracks) {
            {
                HapticUtil.performToggle(context, view)
                onToggleMultiAudio(!enabled)
            }
        } else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (hasMultiAudioTracks) 1f else 0.5f)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = "Multi-audio",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled && selectedIds.size < 2) cs.error else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            YtdlSwitch(
                checked = enabled,
                enabled = hasMultiAudioTracks,
                onCheckedChange = { onToggleMultiAudio(it) },
            )
        }
    }

    val expandEnter = if (reduceMotion) {
        fadeIn(snap())
    } else {
        expandVertically(
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            expandFrom = Alignment.Top,
        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
    }
    val expandExit = if (reduceMotion) {
        fadeOut(snap())
    } else {
        shrinkVertically(
            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec())
    }

    AnimatedVisibility(
        visible = enabled && hasMultiAudioTracks,
        enter = expandEnter,
        exit = expandExit,
    ) {
        ConfigRowSurface(reduceMotion = reduceMotion) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "AUDIO TRACKS · TAP STAR FOR DEFAULT",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )

                tracks.forEach { track ->
                    val isSelected = track.format_id in selectedIds
                    val isDefault = isSelected && track.format_id == defaultId
                    val languageLabel = remember(track) { track.multiAudioLanguageLabel() }
                    val techLabel = remember(track) { track.multiAudioTechLabel() }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                onClick = {
                                    HapticUtil.performToggle(context, view)
                                    onToggleTrack(track.format_id)
                                },
                            )
                            .padding(start = 2.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = {
                                HapticUtil.performToggle(context, view)
                                onToggleTrack(track.format_id)
                            },
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        ) {
                            Text(
                                text = languageLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (techLabel.isNotBlank()) {
                                Text(
                                    text = techLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (isSelected) {
                            Surface(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onSetDefaultTrack(track.format_id)
                                },
                                shape = CircleShape,
                                color = if (isDefault) cs.primaryContainer else cs.surfaceContainerHighest,
                                contentColor = if (isDefault) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                border = if (!isDefault) {
                                    BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f))
                                } else null,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_stars_24),
                                        contentDescription = if (isDefault) "Default audio track" else "Set as default audio track",
                                        modifier = Modifier.size(14.dp),
                                        tint = if (isDefault) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.7f),
                                    )
                                    Text(
                                        text = if (isDefault) "Default" else "Set default",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isDefault) FontWeight.Bold else FontWeight.Medium,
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConnectedOptionGroup(
    options: List<String>,
    selectedOption: String,
    disabledOptions: Set<String> = emptySet(),
    labelTransform: (String) -> String = { it.uppercase() },
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val isSelected = selectedOption.equals(option, ignoreCase = true)
            val isDisabled = disabledOptions.any { it.equals(option, ignoreCase = true) }
            val shapes = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            ToggleButton(
                checked = isSelected,
                enabled = !isDisabled,
                onCheckedChange = {
                    if (!isDisabled) {
                        HapticUtil.performTabSelect(context, view)
                        onSelect(option)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (isDisabled) 0.38f else 1f),
                shapes = shapes,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) {
                Text(
                    text = labelTransform(option),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

@Composable
private fun ConfigSwitchRow(
    title: String,
    checked: Boolean,
    reduceMotion: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    ConfigRowSurface(
        reduceMotion = reduceMotion,
        onClick = if (enabled) {
            {
                HapticUtil.performToggle(context, view)
                onCheckedChange(!checked)
            }
        } else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.5f)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            YtdlSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
private fun ConfigActionRow(
    title: String,
    summary: String? = null,
    @DrawableRes iconRes: Int,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    ConfigRowSurface(
        reduceMotion = reduceMotion,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                modifier = Modifier
                    .size(20.dp)
                    .alpha(0.6f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
