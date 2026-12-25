package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeCatalog
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun LyricsSegmentedGroupCard(
    index: Int = 0,
    count: Int = 1,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = segmentedItemShape(index, count)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = containerColor,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
fun DynamicAccentSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accentColor: Color,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    YtdlSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = accentColor,
            checkedBorderColor = Color.Transparent,
            checkedIconColor = accentColor,
            uncheckedThumbColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.85f),
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            uncheckedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
            uncheckedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    )
}

@Composable
fun DynamicAccentSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    steps: Int = 0,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    @Suppress("DEPRECATION")
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        enabled = enabled,
        modifier = modifier,
        colors = SliderDefaults.colors(
            thumbColor = accentColor,
            activeTrackColor = accentColor,
            inactiveTrackColor = accentColor.copy(alpha = 0.22f),
        )
    )
}

private val PREVIEW_SAMPLE_LINES = listOf(
    "Painting colours on the dawn",
    "I can feel it in the air",
    "Every heartbeat tells a story",
    "And mine begins with you",
    "Whisper to the morning sky",
)

private const val PREVIEW_LINE_DURATION_MS = 2600L

/**
 * Sticky live preview pinned at top of Theming screen.
 * Driven by ONE unified timeline clock (`timelineMs`) so active line switching and word progress
 * never drift apart, with generous OLED room so spacing, gradients, fonts, and effects are unmistakable.
 */
@Composable
fun StickyLiveLyricsPreview(
    config: LyricsThemeConfig,
    artColors: List<Int>?,
    modifier: Modifier = Modifier,
    animationsPaused: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

    var userPaused by remember { mutableStateOf(false) }
    var timelineMs by remember { mutableLongStateOf(1050L) }

    val totalDurationMs = PREVIEW_SAMPLE_LINES.size * PREVIEW_LINE_DURATION_MS
    val effectivelyPlaying = !animationsPaused && !userPaused
    LaunchedEffect(effectivelyPlaying) {
        if (!effectivelyPlaying) return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                val dtMs = if (lastNs == 0L) 16L else ((ns - lastNs) / 1_000_000L).coerceIn(0L, 64L)
                lastNs = ns
                timelineMs = (timelineMs + dtMs) % totalDurationMs
            }
        }
    }

    val lineIndex by remember(totalDurationMs) {
        derivedStateOf {
            val pos = timelineMs.coerceIn(0L, totalDurationMs - 1L)
            ((pos / PREVIEW_LINE_DURATION_MS) % PREVIEW_SAMPLE_LINES.size).toInt()
        }
    }

    @Suppress("UNUSED_EXPRESSION")
    fontRev
    val activeFontFamily = remember(config.fontId, config.activeFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)
    }
    val inactiveFontFamily = remember(config.fontId, config.inactiveFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.inactiveFontWeight)
    }

    val activeColorInts = remember(config, artColors) {
        config.resolvedGradientColors(artColors)
    }
    val activeColors = remember(activeColorInts) { activeColorInts.map { Color(it) } }
    val accentColor = remember(activeColors) { activeColors.firstOrNull() ?: Color(0xFFFF7A6B) }
    val inactiveColor = remember(config.inactiveColorArgb, config.inactiveContrast) {
        Color(config.inactiveColorArgb).copy(alpha = config.inactiveContrast.neighborAlpha.coerceIn(0.32f, 0.85f))
    }

    val textAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> TextAlign.Start
        LyricsAlignment.CENTER -> TextAlign.Center
        LyricsAlignment.RIGHT -> TextAlign.End
    }
    val horizontalAlign = when (config.alignment) {
        LyricsAlignment.LEFT -> Alignment.Start
        LyricsAlignment.CENTER -> Alignment.CenterHorizontally
        LyricsAlignment.RIGHT -> Alignment.End
    }

    val prevLine = PREVIEW_SAMPLE_LINES[(lineIndex + PREVIEW_SAMPLE_LINES.size - 1) % PREVIEW_SAMPLE_LINES.size]
    val currLine = PREVIEW_SAMPLE_LINES[lineIndex]
    val nextLine = PREVIEW_SAMPLE_LINES[(lineIndex + 1) % PREVIEW_SAMPLE_LINES.size]
    val previewInterGap = (config.interLineSpacingDp * 0.62f).coerceIn(4f, 38f).dp

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF06080E),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
            ) {
                if (config.visualizerEnabled) {
                    LyricsVisualizerCanvas(
                        style = config.visualizerStyle,
                        colors = activeColorInts,
                        isPlaying = effectivelyPlaying,
                        enabled = true,
                        accurateMode = false,
                        batterySaverAware = config.batterySaverAware,
                        activeLineIndex = lineIndex,
                        alphaScale = config.visualizerBrightness,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .align(Alignment.BottomCenter)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.Center)
                        .padding(
                            start = 18.dp,
                            end = 18.dp,
                            top = 10.dp,
                            bottom = if (config.visualizerEnabled) 32.dp else 10.dp
                        ),
                    horizontalAlignment = horizontalAlign,
                    verticalArrangement = Arrangement.spacedBy(previewInterGap, Alignment.CenterVertically)
                ) {
                    Text(
                        text = prevLine,
                        color = inactiveColor,
                        fontFamily = inactiveFontFamily,
                        fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                        fontSize = (config.inactiveSizeSp * 0.84f).coerceIn(11f, 20f).sp,
                        letterSpacing = config.letterSpacingSp.sp,
                        textAlign = textAlign,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )

                    WordSyncedActiveLine(
                        line = null,
                        lineIndex = -1,
                        doc = null,
                        fallbackText = currLine,
                        positionMs = { timelineMs.coerceIn(0L, totalDurationMs - 1L) },
                        syntheticLineProgress = {
                            val pos = timelineMs.coerceIn(0L, totalDurationMs - 1L)
                            ((pos % PREVIEW_LINE_DURATION_MS).toFloat() / PREVIEW_LINE_DURATION_MS).coerceIn(0f, 1f)
                        },
                        isPlaying = effectivelyPlaying,
                        config = config,
                        activeColors = activeColors,
                        fontFamily = activeFontFamily,
                        fontSizeSp = (config.activeSizeSp * 0.88f).coerceIn(17f, 32f),
                        applyLineEntrance = effectivelyPlaying,
                        entranceKey = lineIndex,
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = nextLine,
                        color = inactiveColor,
                        fontFamily = inactiveFontFamily,
                        fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                        fontSize = (config.inactiveSizeSp * 0.84f).coerceIn(11f, 20f).sp,
                        letterSpacing = config.letterSpacingSp.sp,
                        textAlign = textAlign,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Minimal unified timeline bar (Play/Pause, Replay, Scrub)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.04f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        userPaused = !userPaused
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        painter = painterResource(
                            if (userPaused) R.drawable.ic_play_rounded else R.drawable.ic_pause_rounded
                        ),
                        contentDescription = if (userPaused) "Play preview" else "Pause preview",
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        timelineMs = 0L
                        userPaused = false
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_reset_tv_24),
                        contentDescription = "Replay preview",
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(15.dp)
                    )
                }

                PreviewScrubSlider(
                    timelineMs = { timelineMs.coerceIn(0L, totalDurationMs - 1L) },
                    totalDurationMs = totalDurationMs,
                    accentColor = accentColor,
                    onSeek = { timelineMs = it },
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp),
                )
            }
        }
    }
}

@Composable
private fun PreviewScrubSlider(
    timelineMs: () -> Long,
    totalDurationMs: Long,
    accentColor: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    @Suppress("DEPRECATION")
    Slider(
        value = timelineMs().toFloat(),
        onValueChange = { onSeek(it.toLong().coerceIn(0L, totalDurationMs - 1L)) },
        valueRange = 0f..(totalDurationMs - 1L).toFloat(),
        modifier = modifier,
        colors = SliderDefaults.colors(
            thumbColor = accentColor,
            activeTrackColor = accentColor,
            inactiveTrackColor = Color.White.copy(alpha = 0.16f),
        )
    )
}

/**
 * LyricGlow-inspired Custom Colour Picker with polar HSV color wheel, brightness slider,
 * live before/after swatch preview, and #RRGGBB hex editor.
 */
@Composable
fun CustomColorPickerDialog(
    initialColorArgb: Int,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val initialHsv = remember(initialColorArgb) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initialColorArgb, it) }
    }
    var hue by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[0]) }
    var sat by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(initialColorArgb) { mutableFloatStateOf(initialHsv[2]) }
    var hexText by remember(initialColorArgb) { mutableStateOf(LyricsThemeCatalog.hexColor(initialColorArgb)) }

    val pickedArgb = android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))
    val picked = Color(pickedArgb)

    LaunchedEffect(hue, sat, value) {
        hexText = LyricsThemeCatalog.hexColor(pickedArgb)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Before / After color bar (matching LyricGlow C0833k)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .width(56.dp)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(initialColorArgb))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(picked)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    )
                }

                // Polar HSV Color Wheel (matching LyricGlow C0837o)
                PolarHsvColorWheel(
                    hue = hue,
                    saturation = sat,
                    brightness = value,
                    onHueSatChange = { h, s ->
                        hue = h
                        sat = s
                    },
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .aspectRatio(1f)
                )

                // Brightness slider
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Brightness", style = MaterialTheme.typography.labelLarge)
                        Text("${(value * 100f).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    }
                    @Suppress("DEPRECATION")
                    Slider(
                        value = value,
                        onValueChange = { value = it.coerceIn(0.05f, 1f) },
                        valueRange = 0.05f..1f,
                        modifier = Modifier.fillMaxWidth(),
                        colors = SliderDefaults.colors(
                            thumbColor = picked,
                            activeTrackColor = picked,
                            inactiveTrackColor = picked.copy(alpha = 0.25f)
                        )
                    )
                }

                OutlinedTextField(
                    value = hexText,
                    onValueChange = { raw ->
                        hexText = raw
                        LyricsThemeCatalog.parseHexOrNull(raw)?.let { argb ->
                            val hsv = FloatArray(3)
                            android.graphics.Color.colorToHSV(argb, hsv)
                            hue = hsv[0]
                            sat = hsv[1]
                            value = hsv[2]
                        }
                    },
                    label = { Text("Hex (#RRGGBB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(pickedArgb) }) {
                Text("Apply", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun PolarHsvColorWheel(
    hue: Float,
    saturation: Float,
    brightness: Float,
    onHueSatChange: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hueColors = remember {
        listOf(
            Color(android.graphics.Color.HSVToColor(floatArrayOf(0f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(60f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(120f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(180f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(240f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(300f, 1f, 1f))),
            Color(android.graphics.Color.HSVToColor(floatArrayOf(360f, 1f, 1f))),
        )
    }

    fun handlePoint(pos: Offset, w: Float, h: Float) {
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = (min(w, h) * 0.5f).coerceAtLeast(1f)
        val dx = pos.x - cx
        val dy = pos.y - cy
        val dist = hypot(dx, dy)
        val newSat = (dist / r).coerceIn(0f, 1f)
        var angleDeg = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
        if (angleDeg < 0f) angleDeg += 360f
        onHueSatChange(angleDeg, newSat)
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    handlePoint(offset, size.width.toFloat(), size.height.toFloat())
                }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    handlePoint(change.position, size.width.toFloat(), size.height.toFloat())
                }
            }
    ) {
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        val radius = (min(size.width, size.height) * 0.5f).coerceAtLeast(1f)

        // Full-spectrum sweep wheel
        drawCircle(
            brush = Brush.sweepGradient(colors = hueColors, center = center),
            radius = radius,
            center = center,
        )
        // White saturation gradient from center outward
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, Color.Transparent),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )
        // Brightness darkening veil
        val dimAlpha = (1f - brightness.coerceIn(0f, 1f))
        if (dimAlpha > 0.01f) {
            drawCircle(
                color = Color.Black.copy(alpha = dimAlpha),
                radius = radius,
                center = center,
            )
        }
        // Selection reticle
        val rad = Math.toRadians(hue.toDouble())
        val dist = saturation.coerceIn(0f, 1f) * radius
        val thumb = Offset(
            x = center.x + (cos(rad) * dist).toFloat(),
            y = center.y + (sin(rad) * dist).toFloat(),
        )
        drawCircle(
            color = Color.White,
            radius = 9.dp.toPx(),
            center = thumb,
            style = Stroke(width = 2.5.dp.toPx()),
        )
        drawCircle(
            color = Color.Black,
            radius = 7.dp.toPx(),
            center = thumb,
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

@Composable
fun ColorSwatchRow(
    swatches: List<Int>,
    selectedArgb: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        swatches.forEach { argb ->
            val selected = (argb and 0xFFFFFF) == (selectedArgb and 0xFFFFFF)
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled) {
                        HapticUtil.performToggle(context, view)
                        onSelect(argb)
                    },
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.Black)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(if (selected) 24.dp else 29.dp)
                        .clip(CircleShape)
                        .background(Color(argb).copy(alpha = if (enabled) 1f else 0.35f))
                        .border(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.22f),
                            shape = CircleShape
                        )
                )
            }
        }
    }
}
