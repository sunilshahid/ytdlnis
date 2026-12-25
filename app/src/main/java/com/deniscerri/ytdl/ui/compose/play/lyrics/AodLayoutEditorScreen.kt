package com.deniscerri.ytdl.ui.compose.play.lyrics

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.AodAlbumArtStyle
import com.deniscerri.ytdl.lyrics.theme.AodElementId
import com.deniscerri.ytdl.lyrics.theme.AodElementPlacement
import com.deniscerri.ytdl.lyrics.theme.AodPhotoMode
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodAlbumArtWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodAnalogClockWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodDigitalClockWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodPhotoWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodProgressBarWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodSongInfoWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodWeatherRepository
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodWeatherWidget
import com.deniscerri.ytdl.ui.play.lyrics.aod.CitySearchResult
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val EDITOR_SAMPLE_LINES = listOf(
    "Shadows soften on the quiet street",
    "Golden echoes drift across the bay",
    "Every streetlight keeps the night awake",
    "Whisper to the morning sky",
    "Painting colours on the dawn",
    "I can feel it in the air",
    "Hold this rhythm till the morning comes",
    "Stars surrender to a velvet haze",
    "Carry softly every silver sound"
)

/**
 * Interactive drag-and-drop & resizable Always-On Display Layout Editor supporting all 10 AOD
 * components, dynamic multi-line Lyrics stretching, overlap highlight, and widget customization.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AodLayoutEditorScreen(
    artPaletteColors: List<Int>?,
    onBackClick: () -> Unit,
    onPreviewAodClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()
    val reduceMotion = ThemeController.config.collectAsStateWithLifecycle().value.reduceMotion
    val accent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }
    var selectedId by remember { mutableStateOf(AodElementId.LYRICS) }
    var isDraggingCenterAligned by remember { mutableStateOf(false) }
    var fittedLyricsLinesCount by remember { mutableIntStateOf(3) }
    var showWeatherDialog by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val topPadding = rememberGradientHeaderTopPadding()

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { uris ->
        if (uris.isNotEmpty()) {
            val saved = uris.map { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                uri.toString()
            }
            LyricsThemeStore.update(context) { it.copy(aodPhotoUris = saved) }
        }
    }

    fun updateSelectedPlacement(transform: (AodElementPlacement) -> AodElementPlacement) {
        val latest = LyricsThemeStore.config.value.aodLayout
        val updated = latest.map { if (it.id == selectedId) transform(it) else it }
        LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
    }

    val visibleItems = remember(config.aodLayout) { config.aodLayout.filter { it.visible } }
    val overlappingIds = remember(visibleItems) { findOverlappingIds(visibleItems) }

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

            // Queue / Running M3E morphing pill strip for toggling & focusing all 10 AOD widgets
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = config.aodLayout,
                    key = { it.id.name }
                ) { placement ->
                    val isFocused = placement.id == selectedId
                    val isVisible = placement.visible
                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()

                    val cornerRadius by animateDpAsState(
                        targetValue = if (isVisible) 24.dp else 10.dp,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "aodChipCorner"
                    )
                    val scale by animateFloatAsState(
                        targetValue = if (!reduceMotion && isPressed) 0.94f else 1f,
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "aodChipScale"
                    )
                    val containerColor by animateColorAsState(
                        targetValue = when {
                            isVisible && isFocused -> accent.copy(alpha = 0.28f)
                            isVisible -> accent.copy(alpha = 0.16f)
                            else -> Color(0xFF14161D)
                        },
                        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "aodChipBg"
                    )
                    val borderColor = when {
                        isFocused -> accent
                        isVisible -> accent.copy(alpha = 0.48f)
                        else -> Color.White.copy(alpha = 0.20f)
                    }

                    Surface(
                        selected = isVisible,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            selectedId = placement.id
                            val updated = config.aodLayout.map {
                                if (it.id == placement.id) it.copy(visible = !it.visible) else it
                            }
                            LyricsThemeStore.update(context) { it.copy(aodLayout = updated) }
                        },
                        shape = RoundedCornerShape(cornerRadius),
                        color = containerColor,
                        contentColor = Color.White,
                        border = BorderStroke(if (isFocused) 1.5.dp else 1.dp, borderColor),
                        interactionSource = interactionSource,
                        modifier = Modifier.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (isVisible) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Text(
                                text = placement.id.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isFocused || isVisible) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Interactive OLED Drag & Resize Canvas
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color.Black)
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp))
            ) {
                val canvasWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val canvasHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                val activeColors = remember(config, artPaletteColors) {
                    config.resolvedGradientColors(artPaletteColors).map { Color(it) }
                }
                val fontFamily = remember(config.fontId, config.activeFontWeight, fontRev) {
                    LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)
                }
                val inactiveFont = remember(config.fontId, config.inactiveFontWeight, fontRev) {
                    LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.inactiveFontWeight)
                }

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

                visibleItems.forEach { item ->
                    val isSelected = item.id == selectedId
                    val isOverlapping = item.id in overlappingIds
                    val leftPx = item.xFrac * canvasWidthPx
                    val topPx = item.yFrac * canvasHeightPx
                    val boxW = maxWidth * item.wFrac
                    val boxH = maxHeight * item.hFrac

                    val borderStrokeColor = when {
                        isOverlapping -> Color(0xFFFF6B6B)
                        isSelected -> accent
                        else -> Color.White.copy(alpha = 0.22f)
                    }

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
                            .size(width = boxW, height = boxH)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                when {
                                    isOverlapping -> Color(0xFFFF6B6B).copy(alpha = 0.08f)
                                    isSelected -> accent.copy(alpha = 0.08f)
                                    else -> Color.White.copy(alpha = 0.03f)
                                }
                            )
                            .border(
                                width = if (isSelected || isOverlapping) 1.5.dp else 1.dp,
                                color = borderStrokeColor,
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
                            AodElementId.CLOCK_DIGITAL -> AodDigitalClockWidget(
                                fontFamily = fontFamily,
                                liveTick = true
                            )
                            AodElementId.CLOCK_ANALOG -> AodAnalogClockWidget(
                                accent = accent,
                                liveTick = false
                            )
                            AodElementId.WEATHER -> AodWeatherWidget(
                                city = config.aodWeatherCity,
                                lat = config.aodWeatherLat,
                                lon = config.aodWeatherLon,
                                useFahrenheit = config.aodWeatherUseFahrenheit,
                                accent = accent
                            )
                            AodElementId.ALBUM_ART -> AodAlbumArtWidget(
                                artworkUrl = null,
                                fallbackArtworkUri = null,
                                style = config.aodAlbumArtStyle,
                                accent = accent,
                                isPlaying = false
                            )
                            AodElementId.PHOTO -> AodPhotoWidget(
                                photoUris = config.aodPhotoUris,
                                mode = config.aodPhotoMode,
                                cycleSec = config.aodPhotoCycleSec,
                                accent = accent,
                                emptyHint = "Tap Add photos below"
                            )
                            AodElementId.LYRICS -> {
                                val align = when (config.alignment) {
                                    LyricsAlignment.LEFT -> TextAlign.Start
                                    LyricsAlignment.CENTER -> TextAlign.Center
                                    LyricsAlignment.RIGHT -> TextAlign.End
                                }
                                val previewActiveSp = (config.activeSizeSp * 0.72f).coerceIn(14f, 28f)
                                val previewInactiveSp = (config.inactiveSizeSp * 0.70f).coerceIn(11f, 20f)
                                val previewInterGapDp = (config.interLineSpacingDp * 0.45f).coerceIn(3f, 24f)
                                val rowCostDp = max(24f, previewInactiveSp * config.lineHeightFactor + previewInterGapDp)
                                val usableHeightDp = (boxH.value - 18f).coerceAtLeast(24f)
                                val lineCount = (usableHeightDp / rowCostDp).toInt().coerceIn(1, EDITOR_SAMPLE_LINES.size)
                                androidx.compose.runtime.SideEffect {
                                    if (fittedLyricsLinesCount != lineCount) {
                                        fittedLyricsLinesCount = lineCount
                                    }
                                }
                                val centerIdx = EDITOR_SAMPLE_LINES.size / 2
                                val half = lineCount / 2
                                val startIdx = (centerIdx - half).coerceIn(0, EDITOR_SAMPLE_LINES.size - lineCount)
                                val slice = EDITOR_SAMPLE_LINES.subList(startIdx, startIdx + lineCount)
                                val activeSliceIdx = centerIdx - startIdx
                                val enrichedActiveColors = remember(activeColors) {
                                    com.deniscerri.ytdl.lyrics.theme.LyricsGradientEngine.buildEnrichedOklchStops(
                                        activeColors,
                                        oledLift = true,
                                        subdivisionsPerSegment = 2,
                                    )
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(previewInterGapDp.dp, Alignment.CenterVertically)
                                ) {
                                    slice.forEachIndexed { i, lineText ->
                                        val dist = abs(i - activeSliceIdx)
                                        if (dist == 0) {
                                            Text(
                                                text = lineText,
                                                style = TextStyle(
                                                    fontFamily = fontFamily,
                                                    fontSize = previewActiveSp.sp,
                                                    fontWeight = FontWeight(config.activeFontWeight.coerceIn(100, 900)),
                                                    letterSpacing = config.letterSpacingSp.sp,
                                                    brush = angledLinearBrush(enrichedActiveColors, 500f, 60f, config.resolvedAngleDeg())
                                                ),
                                                textAlign = align,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            val fadeAlpha = when (dist) {
                                                1 -> config.inactiveContrast.neighborAlpha
                                                2 -> (config.inactiveContrast.neighborAlpha * 0.68f).coerceAtLeast(config.inactiveContrast.farAlpha)
                                                else -> config.inactiveContrast.farAlpha
                                            }
                                            Text(
                                                text = lineText,
                                                color = Color(config.inactiveColorArgb).copy(alpha = fadeAlpha),
                                                fontFamily = inactiveFont,
                                                fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                                                fontSize = previewInactiveSp.sp,
                                                letterSpacing = config.letterSpacingSp.sp,
                                                textAlign = align,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }
                            AodElementId.PROGRESS_BAR -> AodProgressBarWidget(
                                positionMs = { 84_000L },
                                durationMs = 225_000L,
                                activeColors = activeColors
                            )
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
                            AodElementId.SONG_INFO -> AodSongInfoWidget(
                                title = "Midnight Skyline",
                                artist = "Sample Artist",
                                activeColors = activeColors,
                                alignment = config.alignment,
                                fontFamily = fontFamily,
                                angleDeg = config.resolvedAngleDeg()
                            )
                            AodElementId.VISUALIZER -> {
                                LyricsVisualizerCanvas(
                                    style = config.visualizerStyle,
                                    colors = config.resolvedGradientColors(artPaletteColors),
                                    isPlaying = true,
                                    enabled = true,
                                    accurateMode = false,
                                    batterySaverAware = false,
                                    activeLineIndex = 1,
                                    alphaScale = config.visualizerBrightness,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        // Corner resize handle (stretching Lyrics vertically reveals more lines)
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
                                        val maxW = (1.0f - cur.xFrac).coerceAtLeast(0.14f)
                                        val maxH = (1.0f - cur.yFrac).coerceAtLeast(0.05f)
                                        var newW = (cur.wFrac + dragAmount.x / canvasWidthPx).coerceIn(0.14f, maxW)
                                        val newH = (cur.hFrac + dragAmount.y / canvasHeightPx).coerceIn(0.05f, maxH)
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

            // Widget-specific Inspector + Nudge Controls + Preview AOD CTA
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WidgetInspectorStrip(
                    selectedId = selectedId,
                    fittedLyricsLines = fittedLyricsLinesCount,
                    config = config,
                    accent = accent,
                    onPickAlbumArtStyle = { style ->
                        LyricsThemeStore.update(context) { it.copy(aodAlbumArtStyle = style) }
                    },
                    onOpenWeatherPicker = { showWeatherDialog = true },
                    onToggleFahrenheit = {
                        LyricsThemeStore.update(context) {
                            it.copy(aodWeatherUseFahrenheit = !it.aodWeatherUseFahrenheit)
                        }
                    },
                    onAddPhotos = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onTogglePhotoMode = {
                        LyricsThemeStore.update(context) {
                            it.copy(
                                aodPhotoMode = if (it.aodPhotoMode == AodPhotoMode.SINGLE) {
                                    AodPhotoMode.ALBUM
                                } else AodPhotoMode.SINGLE
                            )
                        }
                    },
                    onPhotoCycleSecChange = { sec ->
                        LyricsThemeStore.update(context) { it.copy(aodPhotoCycleSec = sec) }
                    },
                    onClearPhotos = {
                        LyricsThemeStore.update(context) { it.copy(aodPhotoUris = emptyList()) }
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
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
                    val hintText = if (overlappingIds.isNotEmpty()) {
                        "Red border indicates overlapping widgets"
                    } else {
                        "Drag or nudge · Stretchy Lyrics box adds lines automatically"
                    }
                    Text(
                        text = hintText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overlappingIds.isNotEmpty()) Color(0xFFFF6B6B) else Color.White.copy(alpha = 0.65f),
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

        if (showWeatherDialog) {
            WeatherCitySearchDialog(
                initialQuery = config.aodWeatherCity,
                accent = accent,
                onDismiss = { showWeatherDialog = false },
                onSelectCity = { result ->
                    showWeatherDialog = false
                    val label = result.displayLabel
                    LyricsThemeStore.update(context) {
                        it.copy(
                            aodWeatherCity = label,
                            aodWeatherLat = result.lat,
                            aodWeatherLon = result.lon
                        )
                    }
                    scope.launch {
                        AodWeatherRepository.fetchWeather(result.lat, result.lon, label, forceRefresh = true)
                    }
                }
            )
        }
    }
}

@Composable
private fun WidgetInspectorStrip(
    selectedId: AodElementId,
    fittedLyricsLines: Int,
    config: com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig,
    accent: Color,
    onPickAlbumArtStyle: (AodAlbumArtStyle) -> Unit,
    onOpenWeatherPicker: () -> Unit,
    onToggleFahrenheit: () -> Unit,
    onAddPhotos: () -> Unit,
    onTogglePhotoMode: () -> Unit,
    onPhotoCycleSecChange: (Int) -> Unit,
    onClearPhotos: () -> Unit,
) {
    when (selectedId) {
        AodElementId.ALBUM_ART -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Disc:", color = Color.White.copy(alpha = 0.68f), fontSize = 11.sp)
                AodAlbumArtStyle.entries.forEach { style ->
                    InspectorOptionPill(
                        label = style.label,
                        selected = config.aodAlbumArtStyle == style,
                        accent = accent,
                        onClick = { onPickAlbumArtStyle(style) }
                    )
                }
            }
        }
        AodElementId.WEATHER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InspectorOptionPill(
                    label = config.aodWeatherCity.takeIf { it.isNotBlank() }?.let { "City: $it" } ?: "Choose city",
                    selected = config.aodWeatherCity.isNotBlank(),
                    accent = accent,
                    onClick = onOpenWeatherPicker
                )
                InspectorOptionPill(
                    label = if (config.aodWeatherUseFahrenheit) "Unit: °F" else "Unit: °C",
                    selected = true,
                    accent = accent,
                    onClick = onToggleFahrenheit
                )
            }
        }
        AodElementId.PHOTO -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    InspectorOptionPill(
                        label = "Add photos (${config.aodPhotoUris.size})",
                        selected = config.aodPhotoUris.isNotEmpty(),
                        accent = accent,
                        onClick = onAddPhotos
                    )
                    InspectorOptionPill(
                        label = config.aodPhotoMode.label,
                        selected = config.aodPhotoMode == AodPhotoMode.ALBUM,
                        accent = accent,
                        onClick = onTogglePhotoMode
                    )
                    if (config.aodPhotoUris.isNotEmpty()) {
                        InspectorOptionPill(
                            label = "Clear",
                            selected = false,
                            accent = Color(0xFFFF6B6B),
                            onClick = onClearPhotos
                        )
                    }
                }
                if (config.aodPhotoMode == AodPhotoMode.ALBUM && config.aodPhotoUris.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Slide ${config.aodPhotoCycleSec}s",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 11.sp
                        )
                        DynamicAccentSlider(
                            value = config.aodPhotoCycleSec.toFloat(),
                            onValueChange = { onPhotoCycleSecChange(it.roundToInt()) },
                            valueRange = 5f..60f,
                            accentColor = accent,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        AodElementId.LYRICS -> {
            Text(
                text = "Lyrics box fits ~$fittedLyricsLines lines at current height — drag corner handle vertically for more or fewer lines",
                color = accent.copy(alpha = 0.85f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        else -> Unit
    }
}

@Composable
private fun InspectorOptionPill(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.22f) else Color(0xFF171A22),
        border = BorderStroke(1.dp, if (selected) accent else Color.White.copy(alpha = 0.16f)),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun WeatherCitySearchDialog(
    initialQuery: String,
    accent: Color,
    onDismiss: () -> Unit,
    onSelectCity: (CitySearchResult) -> Unit,
) {
    var query by remember { mutableStateOf(initialQuery) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<CitySearchResult>>(emptyList()) }

    LaunchedEffect(query) {
        val q = query.trim()
        if (q.length < 2) {
            results = emptyList()
            return@LaunchedEffect
        }
        delay(320L)
        searching = true
        results = AodWeatherRepository.searchCities(q)
        searching = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose weather city") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("City name (e.g. Tokyo, London)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (searching) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                        Text("Searching cities…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(results) { city ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectCity(city) }
                        ) {
                            Text(
                                text = city.displayLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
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

private fun findOverlappingIds(items: List<AodElementPlacement>): Set<AodElementId> {
    if (items.size < 2) return emptySet()
    val eps = 0.008f
    val overlaps = HashSet<AodElementId>()
    for (i in 0 until items.lastIndex) {
        val a = items[i]
        val aRight = a.xFrac + a.wFrac
        val aBottom = a.yFrac + a.hFrac
        for (j in (i + 1) until items.size) {
            val b = items[j]
            val bRight = b.xFrac + b.wFrac
            val bBottom = b.yFrac + b.hFrac
            val overlapX = a.xFrac < bRight - eps && b.xFrac < aRight - eps
            val overlapY = a.yFrac < bBottom - eps && b.yFrac < aBottom - eps
            if (overlapX && overlapY) {
                overlaps.add(a.id)
                overlaps.add(b.id)
            }
        }
    }
    return overlaps
}
