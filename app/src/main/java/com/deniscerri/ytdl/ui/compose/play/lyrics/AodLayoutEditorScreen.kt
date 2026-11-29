package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.AodElementId
import com.deniscerri.ytdl.lyrics.theme.AodElementPlacement
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Interactive drag-and-drop & resizable Always-On Display Layout Editor.
 * Elements snap cleanly on a 2% grid and can be shown/hidden or reset to default at any time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AodLayoutEditorScreen(
    artPaletteColors: List<Int>?,
    onBackClick: () -> Unit,
    onPreviewAodClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val accent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }
    var selectedId by remember { mutableStateOf(AodElementId.LYRICS) }
    var isDraggingCenterAligned by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val topPadding = rememberGradientHeaderTopPadding()

    fun updateSelectedPlacement(transform: (AodElementPlacement) -> AodElementPlacement) {
        val latest = LyricsThemeStore.config.value.aodLayout
        val updated = latest.map { if (it.id == selectedId) transform(it) else it }
        LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
        ) {
            Spacer(Modifier.height(topPadding))

            // Visibility pills for every AOD widget (wrapped cleanly so Controls & Visualizer are always visible)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                config.aodLayout.forEach { placement ->
                    val isSelected = placement.id == selectedId
                    FilterChip(
                        selected = placement.visible,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            selectedId = placement.id
                            val updated = config.aodLayout.map {
                                if (it.id == placement.id) it.copy(visible = !it.visible) else it
                            }
                            LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
                        },
                        label = {
                            Text(
                                placement.id.label,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        leadingIcon = if (placement.visible) {
                            { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp)) }
                        } else null,
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = placement.visible,
                            borderColor = if (isSelected) accent else Color.White.copy(alpha = 0.28f),
                            selectedBorderColor = accent,
                        ),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color(0xFF14161D),
                            labelColor = Color.White,
                            selectedContainerColor = accent.copy(alpha = 0.25f),
                            selectedLabelColor = Color.White,
                        )
                    )
                }
            }

            // Interactive OLED Drag & Resize Canvas
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color.Black)
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp))
            ) {
                val canvasWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val canvasHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                val activeColors = config.resolvedGradientColors(artPaletteColors).map { Color(it) }
                val activeBrush = Brush.horizontalGradient(
                    if (activeColors.size >= 2) activeColors else listOf(activeColors.first(), activeColors.first())
                )
                val fontFamily = LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)

                // Magnetic horizontal center guide while dragging
                if (isDraggingCenterAligned) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(accent.copy(alpha = 0.45f))
                    )
                }

                config.aodLayout.filter { it.visible }.forEach { item ->
                    val isSelected = item.id == selectedId
                    val leftPx = item.xFrac * canvasWidthPx
                    val topPx = item.yFrac * canvasHeightPx
                    val boxW = maxWidth * item.wFrac
                    val boxH = maxHeight * item.hFrac

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                            .size(width = boxW, height = boxH)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (isSelected) accent.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.03f))
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) accent else Color.White.copy(alpha = 0.22f),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .clickable {
                                selectedId = item.id
                                HapticUtil.performTabSelect(context, view)
                            }
                            .pointerInput(item.id, canvasWidthPx, canvasHeightPx) {
                                detectDragGestures(
                                    onDragStart = { selectedId = item.id },
                                    onDragEnd = { isDraggingCenterAligned = false },
                                    onDragCancel = { isDraggingCenterAligned = false }
                                ) { change, dragAmount ->
                                    change.consume()
                                    val latest = LyricsThemeStore.config.value.aodLayout
                                    val cur = latest.firstOrNull { it.id == item.id } ?: return@detectDragGestures
                                    var newX = (cur.xFrac + dragAmount.x / canvasWidthPx)
                                        .coerceIn(0f, (1.0f - cur.wFrac).coerceAtLeast(0f))
                                    val newY = (cur.yFrac + dragAmount.y / canvasHeightPx)
                                        .coerceIn(0f, (1.0f - cur.hFrac).coerceAtLeast(0f))
                                    val centerX = newX + cur.wFrac * 0.5f
                                    if (abs(centerX - 0.5f) < 0.012f) {
                                        newX = (0.5f - cur.wFrac * 0.5f).coerceIn(0f, 1f)
                                        isDraggingCenterAligned = true
                                    } else {
                                        isDraggingCenterAligned = false
                                    }
                                    val updated = latest.map {
                                        if (it.id == item.id) it.copy(xFrac = newX, yFrac = newY) else it
                                    }
                                    LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
                                }
                            }
                    ) {
                        when (item.id) {
                            AodElementId.CLOCK -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "9:20",
                                        color = Color.White,
                                        fontSize = 36.sp,
                                        fontWeight = FontWeight.Light
                                    )
                                }
                            }
                            AodElementId.ALBUM_ART -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Surface(
                                        shape = CircleShape,
                                        color = accent.copy(alpha = 0.22f),
                                        border = BorderStroke(2.dp, accent.copy(alpha = 0.7f)),
                                        modifier = Modifier.size(64.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(painterResource(R.drawable.ic_lyrics), null, tint = accent)
                                        }
                                    }
                                }
                            }
                            AodElementId.LYRICS -> {
                                val align = when (config.alignment) {
                                    LyricsAlignment.LEFT -> TextAlign.Start
                                    LyricsAlignment.CENTER -> TextAlign.Center
                                    LyricsAlignment.RIGHT -> TextAlign.End
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        "Whisper to the morning sky",
                                        color = Color(config.inactiveColorArgb).copy(alpha = 0.6f),
                                        fontSize = 13.sp,
                                        textAlign = align,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "Painting colours on the dawn",
                                        style = TextStyle(
                                            fontFamily = fontFamily,
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight(config.activeFontWeight),
                                            brush = activeBrush
                                        ),
                                        textAlign = align,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "I can feel it in the air",
                                        color = Color(config.inactiveColorArgb).copy(alpha = 0.6f),
                                        fontSize = 13.sp,
                                        textAlign = align,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                            AodElementId.VISUALIZER -> {
                                LyricsVisualizerCanvas(
                                    style = config.visualizerStyle,
                                    colors = config.resolvedGradientColors(artPaletteColors),
                                    isPlaying = true,
                                    enabled = true,
                                    accurateMode = false,
                                    batterySaverAware = false,
                                    activeLineIndex = 1,
                                    alphaScale = 0.72f,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            AodElementId.CONTROLS -> {
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(painterResource(R.drawable.ic_skip_previous), null, tint = Color.White.copy(0.8f))
                                    Icon(painterResource(R.drawable.ic_pause_rounded), null, tint = accent, modifier = Modifier.size(30.dp))
                                    Icon(painterResource(R.drawable.ic_skip_next), null, tint = Color.White.copy(0.8f))
                                }
                            }
                        }

                        // Corner resize handle
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(24.dp)
                                .padding(4.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) accent else Color.White.copy(alpha = 0.35f))
                                .pointerInput(item.id, canvasWidthPx, canvasHeightPx) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        val latest = LyricsThemeStore.config.value.aodLayout
                                        val cur = latest.firstOrNull { it.id == item.id } ?: return@detectDragGestures
                                        val maxW = (1.0f - cur.xFrac).coerceAtLeast(0.16f)
                                        val maxH = (1.0f - cur.yFrac).coerceAtLeast(0.07f)
                                        var newW = (cur.wFrac + dragAmount.x / canvasWidthPx).coerceIn(0.16f, maxW)
                                        val newH = (cur.hFrac + dragAmount.y / canvasHeightPx).coerceIn(0.07f, maxH)
                                        if (cur.xFrac < 0.02f && newW > 0.96f) newW = 1.0f
                                        val updated = latest.map {
                                            if (it.id == item.id) it.copy(wFrac = newW, hFrac = newH) else it
                                        }
                                        LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
                                    }
                                }
                        )
                    }
                }
            }

            // Precision Nudge & Alignment Bar + Preview AOD CTA
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedId.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    NudgePillButton("←") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(xFrac = (cur.xFrac - 0.008f).coerceIn(0f, 1f - cur.wFrac))
                        }
                    }
                    NudgePillButton("↑") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(yFrac = (cur.yFrac - 0.008f).coerceIn(0f, 1f - cur.hFrac))
                        }
                    }
                    NudgePillButton("↓") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(yFrac = (cur.yFrac + 0.008f).coerceIn(0f, 1f - cur.hFrac))
                        }
                    }
                    NudgePillButton("→") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(xFrac = (cur.xFrac + 0.008f).coerceIn(0f, 1f - cur.wFrac))
                        }
                    }
                    NudgePillButton("Center") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(xFrac = ((1f - cur.wFrac) * 0.5f).coerceIn(0f, 1f))
                        }
                    }
                    NudgePillButton("Full W") {
                        HapticUtil.performTabSelect(context, view)
                        updateSelectedPlacement { cur ->
                            cur.copy(xFrac = 0f, wFrac = 1.0f)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Drag or nudge to align · Corner dot resizes",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = accent,
                        modifier = Modifier.clickable {
                            HapticUtil.performTabSelect(context, view)
                            onPreviewAodClick()
                        }
                    ) {
                        Text(
                            "Preview AOD",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.Black,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        SettingsStyleTopBar(
            title = "Customise layout",
            onBack = onBackClick,
            surfaceColor = Color.Black,
            actions = {
                GlassActionButton(
                    iconRes = R.drawable.baseline_reset_tv_24,
                    contentDescription = "Reset layout",
                    iconTint = accent,
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        LyricsThemeStore.resetAodLayout(context)
                    }
                )
            }
        )
    }
}

@Composable
private fun NudgePillButton(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF171A22),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
        )
    }
}
