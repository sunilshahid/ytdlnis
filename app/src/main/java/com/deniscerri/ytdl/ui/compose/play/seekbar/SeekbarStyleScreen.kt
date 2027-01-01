package com.deniscerri.ytdl.ui.compose.play.seekbar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode
import com.deniscerri.ytdl.playback.seekbar.SeekbarPlayheadShape
import com.deniscerri.ytdl.playback.seekbar.SeekbarScope
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig
import com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore
import com.deniscerri.ytdl.playback.seekbar.SeekbarTrackStyle
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.ui.play.SeekbarCanvasRenderer
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.roundToInt

/**
 * Reusable zero-recomposition Compose canvas hosting [SeekbarCanvasRenderer].
 * Used by both [AudioPlayerScrubber] and the live [SeekbarStyleScreen] previews.
 */
@Composable
fun ExpressiveSeekbarCanvas(
    config: SeekbarStyleConfig,
    progressProvider: () -> Float,
    bufferedProvider: () -> Float = { 0f },
    timeSecProvider: () -> Float,
    playBlendProvider: () -> Float,
    scrubBlendProvider: () -> Float = { 0f },
    scrubVelocityProvider: () -> Float = { 0f },
    playedColor: Color,
    unplayedColor: Color,
    bufferedColor: Color = unplayedColor,
    headColor: Color = playedColor,
    barHeight: Dp = 4.dp,
    baseHeadRadius: Dp = 6.5.dp,
    horizontalInset: Dp = 10.dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val renderer = remember { SeekbarCanvasRenderer() }
    val playedArgb = playedColor.toArgb()
    val unplayedArgb = unplayedColor.toArgb()
    val bufferedArgb = bufferedColor.toArgb()
    val headArgb = headColor.toArgb()
    val barHeightPx = with(density) { barHeight.toPx() }
    val headRadiusPx = with(density) { baseHeadRadius.toPx() }
    val insetPx = with(density) { horizontalInset.toPx() }
    val densityVal = density.density

    Canvas(modifier = modifier) {
        val left = insetPx
        val right = (size.width - insetPx).coerceAtLeast(left + 1f)
        val centerY = size.height * 0.5f
        drawIntoCanvas { canvas ->
            renderer.drawComplete(
                canvas = canvas.nativeCanvas,
                left = left,
                right = right,
                centerY = centerY,
                barHeightPx = barHeightPx,
                baseHeadRadiusPx = headRadiusPx,
                density = densityVal,
                progress = progressProvider(),
                bufferedProgress = bufferedProvider(),
                config = config,
                playedColor = playedArgb,
                unplayedColor = unplayedArgb,
                bufferedColor = bufferedArgb,
                headColor = headArgb,
                timeSec = timeSecProvider(),
                playBlend = playBlendProvider(),
                scrubBlend = scrubBlendProvider(),
                scrubVelocity = scrubVelocityProvider(),
            )
        }
    }
}

/**
 * Full-screen interactive Material 3 Expressive Seekbar Style picker.
 *
 * - Public mode (`isVault = false`): switches cleanly between **Audio** and **Video** players,
 *   reading/writing [SeekbarStyleStore].
 * - Vault mode (`isVault = true`): completely isolated from public preferences; edits and persists
 *   strictly via [vaultStyle] / [onVaultStyleChange] into encrypted `VaultSettings`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeekbarStyleScreen(
    isVault: Boolean = false,
    initialScope: SeekbarScope = if (isVault) SeekbarScope.VAULT else SeekbarScope.AUDIO,
    vaultStyle: SeekbarStyleConfig = SeekbarStyleConfig.DEFAULT_VAULT,
    onVaultStyleChange: ((SeekbarStyleConfig) -> Unit)? = null,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme

    if (!isVault) {
        remember(context) {
            SeekbarStyleStore.init(context)
            true
        }
    }

    var activeScope by remember(isVault, initialScope) {
        mutableStateOf(if (isVault) SeekbarScope.VAULT else initialScope)
    }
    val audioStyle by SeekbarStyleStore.audioStyle.collectAsStateWithLifecycle()
    val videoStyle by SeekbarStyleStore.videoStyle.collectAsStateWithLifecycle()

    val currentConfig = when {
        isVault -> vaultStyle
        activeScope == SeekbarScope.VIDEO -> videoStyle
        else -> audioStyle
    }

    fun applyConfig(next: SeekbarStyleConfig) {
        if (isVault) {
            onVaultStyleChange?.invoke(next)
        } else {
            SeekbarStyleStore.updatePublicStyle(activeScope, next)
        }
    }

    // Single shared 60 fps animation clock driving ALL previews on screen (zero recompositions/frame!)
    val animTimeSec = remember { mutableFloatStateOf(0f) }
    var previewPlaying by remember { mutableStateOf(true) }
    var previewProgress by remember { mutableFloatStateOf(0.56f) }
    var previewScrubbing by remember { mutableStateOf(false) }
    var previewScrubVelocity by remember { mutableFloatStateOf(0f) }

    val previewPlayBlend by animateFloatAsState(
        targetValue = if (previewPlaying) 1f else 0f,
        animationSpec = tween(220),
        label = "seekbar_preview_play_blend",
    )
    val previewScrubBlend by animateFloatAsState(
        targetValue = if (previewScrubbing) 1f else 0f,
        animationSpec = tween(140),
        label = "seekbar_preview_scrub_blend",
    )

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    animTimeSec.floatValue += dt
                    if (previewPlaying && !previewScrubbing) {
                        var nextP = previewProgress + dt * 0.032f
                        if (nextP > 0.94f) nextP = 0.16f
                        previewProgress = nextP
                    }
                    if (!previewScrubbing) {
                        previewScrubVelocity *= 0.85f
                    }
                }
                lastNanos = frameNanos
            }
        }
    }

    val previewDurationSec = 225 // 3:45 demo track
    val elapsedSec = (previewProgress * previewDurationSec).roundToInt().coerceIn(0, previewDurationSec)
    val elapsedLabel = remember(elapsedSec) {
        "%d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    }
    val showColorPicker = isVault || activeScope == SeekbarScope.VIDEO
    val targetPreviewAccent = when {
        !showColorPicker -> cs.primary
        currentConfig.colorMode == SeekbarColorMode.CUSTOM -> Color(currentConfig.customColorArgb)
        currentConfig.colorMode == SeekbarColorMode.AUTO_THUMBNAIL -> Color(0xFF38BDF8)
        else -> cs.primary
    }
    val previewAccentColor by animateColorAsState(
        targetValue = targetPreviewAccent,
        animationSpec = tween(220),
        label = "seekbar_preview_accent",
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = cs.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Seekbar Style",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isVault) {
                            Text(
                                text = "Private Vault · Encrypted",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                },
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 8.dp)) {
                        LiquidGlassIconButton(
                            onClick = onBackClick,
                            glowColor = cs.primary,
                            size = 40.dp,
                        ) {
                            com.deniscerri.ytdl.ui.compose.components.StyledBackIcon(
                                contentDescription = stringResource(R.string.back),
                                tint = cs.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                },
                actions = {
                    FilledTonalIconButton(
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            applyConfig(SeekbarStyleConfig.defaultFor(if (isVault) SeekbarScope.VAULT else activeScope))
                        },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                        ),
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(38.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_refresh_rounded),
                            contentDescription = "Reset default",
                            modifier = Modifier.size(19.dp),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = cs.surface,
                ),
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            // ── Scope Switcher (Audio | Video) — omitted in Vault for strict isolation ──
            if (!isVault) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    val scopes = listOf(
                        SeekbarScope.AUDIO to Pair("Audio Player", R.drawable.ic_music_downloaded),
                        SeekbarScope.VIDEO to Pair("Video Player", R.drawable.ic_video),
                    )
                    scopes.forEachIndexed { idx, (scope, meta) ->
                        val selected = activeScope == scope
                        ToggleButton(
                            checked = selected,
                            onCheckedChange = {
                                if (!selected) {
                                    HapticUtil.performTabSelect(context, view)
                                    activeScope = scope
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shapes = if (idx == 0) {
                                ButtonGroupDefaults.connectedLeadingButtonShapes()
                            } else {
                                ButtonGroupDefaults.connectedTrailingButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            colors = ToggleButtonDefaults.colors(
                                containerColor = cs.surfaceContainerHigh,
                                contentColor = cs.onSurfaceVariant,
                                checkedContainerColor = cs.primaryContainer,
                                checkedContentColor = cs.onPrimaryContainer,
                            ),
                        ) {
                            Icon(
                                painter = painterResource(meta.second),
                                contentDescription = null,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = meta.first,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            // ── Pinned Live Interactive Preview Card ───────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainerHigh,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.28f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Live Preview",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = cs.primary,
                            )
                            Text(
                                text = currentConfig.summaryLabel(),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        FilledTonalIconButton(
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                previewPlaying = !previewPlaying
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = cs.primaryContainer,
                                contentColor = cs.onPrimaryContainer,
                            ),
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (previewPlaying) R.drawable.ic_pause_rounded else R.drawable.ic_play_rounded
                                ),
                                contentDescription = if (previewPlaying) "Pause preview" else "Play preview",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    // Draggable live seekbar preview row
                    val insetPx = with(LocalDensity.current) { 10.dp.toPx() }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = cs.primary,
                        ) {
                            Text(
                                text = elapsedLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.onPrimary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .padding(horizontal = 6.dp)
                                .pointerInput(Unit) {
                                    fun fracAt(x: Float): Float {
                                        val span = (size.width - insetPx * 2f).coerceAtLeast(1f)
                                        return ((x - insetPx) / span).coerceIn(0f, 1f)
                                    }
                                    detectTapGestures { offset ->
                                        HapticUtil.performStepTick(context, view)
                                        previewProgress = fracAt(offset.x)
                                    }
                                }
                                .pointerInput(Unit) {
                                    fun fracAt(x: Float): Float {
                                        val span = (size.width - insetPx * 2f).coerceAtLeast(1f)
                                        return ((x - insetPx) / span).coerceIn(0f, 1f)
                                    }
                                    var lastStep = -1
                                    detectHorizontalDragGestures(
                                        onDragStart = { offset ->
                                            previewScrubbing = true
                                            val f = fracAt(offset.x)
                                            previewProgress = f
                                            lastStep = (f * 20f).roundToInt()
                                            HapticUtil.performStepTick(context, view)
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            val f = fracAt(change.position.x)
                                            previewProgress = f
                                            previewScrubVelocity = (dragAmount / 18f).coerceIn(-1f, 1f)
                                            val step = (f * 20f).roundToInt()
                                            if (step != lastStep) {
                                                lastStep = step
                                                HapticUtil.performStepTick(context, view)
                                            }
                                        },
                                        onDragEnd = { previewScrubbing = false },
                                        onDragCancel = { previewScrubbing = false },
                                    )
                                },
                        ) {
                            ExpressiveSeekbarCanvas(
                                config = currentConfig,
                                progressProvider = { previewProgress },
                                bufferedProvider = { (previewProgress + 0.20f).coerceAtMost(1f) },
                                timeSecProvider = { animTimeSec.floatValue },
                                playBlendProvider = { previewPlayBlend },
                                scrubBlendProvider = { previewScrubBlend },
                                scrubVelocityProvider = { previewScrubVelocity },
                                playedColor = previewAccentColor,
                                unplayedColor = cs.onSurface.copy(alpha = 0.16f),
                                bufferedColor = cs.onSurface.copy(alpha = 0.28f),
                                headColor = previewAccentColor,
                                barHeight = 4.dp,
                                baseHeadRadius = 6.5.dp,
                                horizontalInset = 10.dp,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Surface(
                            shape = CircleShape,
                            color = cs.surfaceContainerHighest,
                        ) {
                            Text(
                                text = "3:45",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // ── Scrollable Studio Body (Playhead Shapes + 10 Live Track Cards) ─────────
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                item(key = "playhead_header") {
                    Text(
                        text = "Playhead Shape",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = cs.primary,
                        modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                    )
                }

                item(key = "playhead_strip") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(SeekbarPlayheadShape.entries, key = { it.id }) { shape ->
                            val selected = currentConfig.playheadShape == shape
                            PlayheadShapeChipCard(
                                shape = shape,
                                selected = selected,
                                timeSecProvider = { animTimeSec.floatValue },
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    applyConfig(currentConfig.copy(playheadShape = shape))
                                },
                            )
                        }
                    }
                }

                if (showColorPicker) {
                    item(key = "seekbar_color_header") {
                        Text(
                            text = "Seekbar Color",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = cs.primary,
                            modifier = Modifier.padding(start = 24.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                        )
                    }

                    item(key = "seekbar_color_modes") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            SeekbarColorMode.entries.forEachIndexed { idx, mode ->
                                val selected = currentConfig.colorMode == mode
                                ToggleButton(
                                    checked = selected,
                                    onCheckedChange = {
                                        if (!selected) {
                                            HapticUtil.performTabSelect(context, view)
                                            applyConfig(currentConfig.copy(colorMode = mode))
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shapes = when (idx) {
                                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        SeekbarColorMode.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 9.dp),
                                    colors = ToggleButtonDefaults.colors(
                                        containerColor = cs.surfaceContainerHigh,
                                        contentColor = cs.onSurfaceVariant,
                                        checkedContainerColor = cs.primaryContainer,
                                        checkedContentColor = cs.onPrimaryContainer,
                                    ),
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    if (currentConfig.colorMode == SeekbarColorMode.CUSTOM) {
                        item(key = "seekbar_color_swatches") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                items(SeekbarStyleConfig.COLOR_SWATCHES, key = { it.first }) { (name, argb) ->
                                    val isSelected = currentConfig.customColorArgb == argb
                                    val swatchColor = Color(argb)
                                    val checkTint = if (argb == 0xFFFFFFFF.toInt() || argb == 0xFFFBBF24.toInt() || argb == 0xFF00E5FF.toInt()) {
                                        Color(0xFF101318)
                                    } else {
                                        Color.White
                                    }
                                    Surface(
                                        shape = CircleShape,
                                        color = swatchColor,
                                        border = BorderStroke(
                                            width = if (isSelected) 2.5.dp else 1.dp,
                                            color = if (isSelected) cs.onSurface else cs.outlineVariant.copy(alpha = 0.55f),
                                        ),
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                HapticUtil.performTabSelect(context, view)
                                                applyConfig(
                                                    currentConfig.copy(
                                                        colorMode = SeekbarColorMode.CUSTOM,
                                                        customColorArgb = argb,
                                                    )
                                                )
                                            },
                                    ) {
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_check),
                                                    contentDescription = name,
                                                    tint = checkTint,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "track_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 20.dp, top = 16.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Track Animation",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = cs.primary,
                        )
                        Text(
                            text = "${SeekbarTrackStyle.entries.size} live styles",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                itemsIndexed(SeekbarTrackStyle.entries, key = { _, style -> style.id }) { index, style ->
                    val selected = currentConfig.trackStyle == style
                    val cardShape = segmentedItemShape(index, SeekbarTrackStyle.entries.size)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 2.dp),
                    ) {
                        TrackAnimationCard(
                            trackStyle = style,
                            playheadShape = currentConfig.playheadShape,
                            accentColor = previewAccentColor,
                            selected = selected,
                            shape = cardShape,
                            timeSecProvider = { animTimeSec.floatValue },
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                applyConfig(currentConfig.copy(trackStyle = style))
                            },
                        )
                    }
                }

                item(key = "nav_spacer") {
                    Spacer(Modifier.navigationBarsPadding())
                }
            }
        }
    }
}

@Composable
private fun PlayheadShapeChipCard(
    shape: SeekbarPlayheadShape,
    selected: Boolean,
    timeSecProvider: () -> Float,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (selected) cs.primaryContainer else cs.surfaceContainer,
        animationSpec = tween(150),
        label = "playhead_chip_bg",
    )
    val headColor = if (selected) cs.primary else cs.onSurfaceVariant
    val headArgb = headColor.toArgb()
    val density = LocalDensity.current
    val renderer = remember { SeekbarCanvasRenderer() }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(
            width = if (selected) 1.6.dp else 1.dp,
            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.4f),
        ),
        modifier = Modifier
            .width(82.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier.size(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (shape == SeekbarPlayheadShape.NONE) {
                    // Minimal clean dash line representing "None"
                    Box(
                        modifier = Modifier
                            .width(22.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(headColor.copy(alpha = 0.72f))
                    )
                } else {
                    val baseR = with(density) { 7.5.dp.toPx() }
                    val densityVal = density.density
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawIntoCanvas { canvas ->
                            renderer.drawPlayhead(
                                canvas = canvas.nativeCanvas,
                                headX = size.width * 0.5f,
                                centerY = size.height * 0.5f,
                                baseRadiusPx = baseR,
                                density = densityVal,
                                shape = shape,
                                headColor = headArgb,
                                timeSec = timeSecProvider(),
                                playBlend = 1f,
                                scrubBlend = if (selected) 0.2f else 0f,
                            )
                        }
                    }
                }
            }
            Text(
                text = shape.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TrackAnimationCard(
    trackStyle: SeekbarTrackStyle,
    playheadShape: SeekbarPlayheadShape,
    accentColor: Color,
    selected: Boolean,
    shape: androidx.compose.ui.graphics.Shape,
    timeSecProvider: () -> Float,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (selected) cs.primaryContainer.copy(alpha = 0.58f) else cs.surfaceContainer,
        animationSpec = tween(150),
        label = "track_card_bg",
    )
    val previewConfig = remember(trackStyle, playheadShape) {
        SeekbarStyleConfig(trackStyle = trackStyle, playheadShape = playheadShape)
    }

    Surface(
        shape = shape,
        color = containerColor,
        border = if (selected) BorderStroke(1.5.dp, cs.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = trackStyle.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = trackStyle.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.82f) else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (selected) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(cs.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = "Selected",
                            tint = cs.onPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            // Live 60 fps mini seekbar preview of THIS exact track style
            ExpressiveSeekbarCanvas(
                config = previewConfig,
                progressProvider = { 0.62f },
                bufferedProvider = { 0.82f },
                timeSecProvider = timeSecProvider,
                playBlendProvider = { 1f },
                scrubBlendProvider = { if (selected) 0.12f else 0f },
                playedColor = accentColor,
                unplayedColor = cs.onSurface.copy(alpha = 0.16f),
                bufferedColor = cs.onSurface.copy(alpha = 0.25f),
                headColor = accentColor,
                barHeight = 3.6.dp,
                baseHeadRadius = 5.5.dp,
                horizontalInset = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp),
            )
        }
    }
}
