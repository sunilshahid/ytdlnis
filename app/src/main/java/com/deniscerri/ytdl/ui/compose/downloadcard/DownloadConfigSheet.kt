package com.deniscerri.ytdl.ui.compose.downloadcard

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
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
    onPickCut: () -> Unit = {},
    onPickCrop: () -> Unit = {},
    onPickExtraCommands: () -> Unit = {},
    onPickSubtitles: () -> Unit = {},
    onScheduleClick: () -> Unit = {},
    onDownloadClick: () -> Unit,
    onSaveForLaterClick: () -> Unit = {},
    onDismiss: () -> Unit,
    onOpenUrlClick: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    onFormatPillBoundsChanged: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = config.reduceMotion
    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .nestedScroll(nestedScrollInterop)
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // Drag handle bar
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        )
        Spacer(modifier = Modifier.height(16.dp))

        // Header: Thumbnail + Title + Author
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.thumbUrl.isNotBlank()) {
                PicassoImage(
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
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (state.author.isNotBlank()) {
                    Text(
                        text = state.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    DownloadType.command -> stringResource(R.string.command)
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
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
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
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Icon-Only Quick Tiles: Private Vault, Incognito & Schedule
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

        Spacer(modifier = Modifier.height(16.dp))

        // Type-specific options (Settings-style 28dp / 2dp gap / 4dp inner rows)
        when (state.downloadType) {
            DownloadType.audio -> {
                AudioOptionsSection(
                    state = state,
                    reduceMotion = reduceMotion,
                    onEvent = onEvent,
                    onPickFormat = onPickFormat,
                    onPickExtraCommands = onPickExtraCommands,
                    onFormatPillBoundsChanged = onFormatPillBoundsChanged,
                )
            }
            DownloadType.video -> {
                VideoOptionsSection(
                    state = state,
                    reduceMotion = reduceMotion,
                    onEvent = onEvent,
                    onPickFormat = onPickFormat,
                    onPickCrop = onPickCrop,
                    onPickExtraCommands = onPickExtraCommands,
                    onPickSubtitles = onPickSubtitles,
                    onFormatPillBoundsChanged = onFormatPillBoundsChanged,
                )
            }
            DownloadType.command -> {
                CommandOptionsSection(
                    state = state,
                    reduceMotion = reduceMotion,
                    onEvent = onEvent,
                    onPickExtraCommands = onPickExtraCommands,
                )
            }
            else -> {}
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Cut / Range Section (collapsible / toggleable)
        CutRangeSection(
            cutStart = state.cutStart,
            cutEnd = state.cutEnd,
            mergeCuts = state.mergeCuts,
            reduceMotion = reduceMotion,
            onRangeChanged = { start, end -> onEvent(DownloadConfigEvent.SetCutRange(start, end)) },
            onToggleMergeCuts = { onEvent(DownloadConfigEvent.ToggleMergeCuts(it)) },
            onOpenCutPlayer = onPickCut,
        )

        Spacer(modifier = Modifier.height(20.dp))

        // Action Buttons: Cancel + Download
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onDismiss()
                },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.cancel))
            }

            Button(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onDownloadClick()
                },
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1.5f)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_download_rounded),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.download))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (state.url.isNotBlank()) {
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
    val isPressed by interactionSource.collectIsPressedAsState()

    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 32.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "quickTileCorner",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (!reduceMotion && isPressed) 0.94f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "quickTilePress",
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
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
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
            .padding(start = 10.dp, end = 4.dp, bottom = 6.dp),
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConfigRowSurface(
    reduceMotion: Boolean,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (!reduceMotion && onClick != null && isPressed) 0.96f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "configRowScale",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioOptionsSection(
    state: DownloadConfigState,
    reduceMotion: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onPickFormat: () -> Unit,
    onPickExtraCommands: () -> Unit,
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

        ConfigSegmentedGroup {
            // Container row (connected ToggleButtons matching Audio/Video/Command)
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

            // Bitrate row (connected ToggleButtons matching Audio/Video/Command)
            ConfigRowSurface(reduceMotion = reduceMotion) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = "Bitrate",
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

            ConfigSwitchRow(
                title = "Embed Lyrics",
                checked = state.embedLyrics,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedLyrics(it)) }
            )
            ConfigSwitchRow(
                title = "Embed Thumbnail",
                checked = state.embedThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = "Crop Thumbnail",
                checked = state.cropThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleCropThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = "Split by Chapters",
                checked = state.splitByChapters,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSplitByChapters(it)) }
            )
            ConfigSwitchRow(
                title = "SponsorBlock",
                checked = state.sponsorBlock,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSponsorBlock(it)) }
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
    onPickCrop: () -> Unit,
    onPickExtraCommands: () -> Unit,
    onPickSubtitles: () -> Unit,
    onFormatPillBoundsChanged: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val view = LocalView.current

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
        Spacer(modifier = Modifier.height(10.dp))

        ConfigSegmentedGroup {
            // Container row (connected ToggleButtons matching Audio/Video/Command)
            ConfigRowSurface(reduceMotion = reduceMotion) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = "Container",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ConnectedOptionGroup(
                        options = listOf("mp4", "mkv", "webm"),
                        selectedOption = state.container,
                        labelTransform = { it.uppercase() },
                        onSelect = { onEvent(DownloadConfigEvent.SelectContainer(it)) },
                    )
                }
            }

            // Subtitles row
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Embed Subtitles",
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
                title = "Embed Chapters",
                checked = state.embedChapters,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedChapters(it)) }
            )
            ConfigSwitchRow(
                title = "Embed Thumbnail",
                checked = state.embedThumbnail,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleEmbedThumbnail(it)) }
            )
            ConfigSwitchRow(
                title = "Recode Video",
                checked = state.recodeVideo,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleRecodeVideo(it)) }
            )
            ConfigSwitchRow(
                title = "Compatibility Mode",
                checked = state.compatibilityMode,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleCompatibilityMode(it)) }
            )
            ConfigSwitchRow(
                title = "Also Download As Audio",
                checked = state.alsoDownloadAsAudio,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleAlsoDownloadAsAudio(it)) }
            )
            ConfigSwitchRow(
                title = "Remove Audio",
                checked = state.removeAudio,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleRemoveAudio(it)) }
            )
            ConfigSwitchRow(
                title = "SponsorBlock",
                checked = state.sponsorBlock,
                reduceMotion = reduceMotion,
                onCheckedChange = { onEvent(DownloadConfigEvent.ToggleSponsorBlock(it)) }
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
        }
    }
}

@Composable
private fun CommandOptionsSection(
    state: DownloadConfigState,
    reduceMotion: Boolean,
    onEvent: (DownloadConfigEvent) -> Unit,
    onPickExtraCommands: () -> Unit,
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
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FormatSelectorPill(
    selectedFormat: Format?,
    isAudio: Boolean,
    reduceMotion: Boolean,
    onBoundsChanged: (Rect) -> Unit = {},
    onClick: () -> Unit,
) {
    val view = LocalView.current
    val rootLocation = remember { IntArray(2) }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (!reduceMotion && isPressed) 0.965f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "formatPillScale",
    )

    val titleText = selectedFormat?.let { f -> f.format_note.ifBlank { f.format_id } } ?: "Best / Default Format"
    val subtitleText = selectedFormat?.let { f ->
        buildList {
            if (f.container.isNotBlank()) add(f.container.uppercase())
            val codec = if (isAudio) f.acodec else f.vcodec.takeIf { it != "none" && it.isNotBlank() } ?: f.acodec
            if (codec.isNotBlank() && codec != "none") add(codec)
            val fps = f.fps.orEmpty()
            if (!isAudio && fps.isNotBlank() && fps != "0") add("${fps}fps")
            if (f.filesize > 0L) add(FileUtil.convertFileSize(f.filesize))
        }.joinToString(" · ")
    }?.takeIf { it.isNotBlank() } ?: "Tap to choose resolution & quality"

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
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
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
private fun ConnectedOptionGroup(
    options: List<String>,
    selectedOption: String,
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
            val shapes = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            ToggleButton(
                checked = isSelected,
                onCheckedChange = {
                    HapticUtil.performTabSelect(context, view)
                    onSelect(option)
                },
                modifier = Modifier.weight(1f),
                shapes = shapes,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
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
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    ConfigRowSurface(
        reduceMotion = reduceMotion,
        onClick = {
            HapticUtil.performToggle(context, view)
            onCheckedChange(!checked)
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
            )
            YtdlSwitch(
                checked = checked,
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

@Composable
private fun CutRangeSection(
    cutStart: String,
    cutEnd: String,
    mergeCuts: Boolean,
    reduceMotion: Boolean,
    onRangeChanged: (start: String, end: String) -> Unit,
    onToggleMergeCuts: (Boolean) -> Unit,
    onOpenCutPlayer: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var expanded by remember { mutableStateOf(cutStart.isNotBlank() || cutEnd.isNotBlank()) }

    ConfigSegmentedGroup {
        ConfigRowSurface(
            reduceMotion = reduceMotion,
            onClick = {
                HapticUtil.performTabSelect(context, view)
                expanded = !expanded
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cut),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Cut / Timestamp Range",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Text(
                    text = if (expanded) "Hide" else "Show",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                ConfigRowSurface(reduceMotion = reduceMotion) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = cutStart,
                            onValueChange = { onRangeChanged(it, cutEnd) },
                            label = { Text("Start (00:00:00)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = cutEnd,
                            onValueChange = { onRangeChanged(cutStart, it) },
                            label = { Text("End (00:00:00)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                ConfigSwitchRow(
                    title = stringResource(R.string.merge_cuts),
                    checked = mergeCuts,
                    reduceMotion = reduceMotion,
                    onCheckedChange = onToggleMergeCuts,
                )

                ConfigActionRow(
                    title = "Open Cut Player",
                    iconRes = R.drawable.ic_cut,
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onOpenCutPlayer()
                    }
                )
            }
        }
    }
}

