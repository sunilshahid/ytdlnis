package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.util.HapticUtil
import kotlinx.coroutines.delay
import kotlin.math.PI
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

private val SAMPLE_LINES = listOf(
    "Painting colours on the dawn",
    "I can feel it in the air",
    "Every heartbeat tells a story",
    "And mine begins with you",
    "Whisper to the morning sky",
)

/**
 * Sticky live preview pinned at top of Theming screen. Cycles sample lyrics smoothly at 60fps
 * using the live font, weight, size, alignment, gradient/solid color, word effect & visualizer.
 */
@Composable
fun StickyLiveLyricsPreview(
    config: LyricsThemeConfig,
    artColors: List<Int>?,
    onResetClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

    var lineIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2600L)
            lineIndex = (lineIndex + 1) % SAMPLE_LINES.size
        }
    }

    val sweepAnim = rememberInfiniteTransition(label = "previewSweep")
    val lineSweepProgress by sweepAnim.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "lineSweep"
    )

    @Suppress("UNUSED_EXPRESSION")
    fontRev
    val activeFontFamily = remember(config.fontId, config.activeFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.activeFontWeight)
    }
    val inactiveFontFamily = remember(config.fontId, config.inactiveFontWeight, fontRev) {
        LyricsFontManager.resolveComposeFontFamily(context, config.fontId, config.inactiveFontWeight)
    }

    val activeColors = config.resolvedGradientColors(artColors).map { Color(it) }
    val inactiveColor = Color(config.inactiveColorArgb).copy(alpha = 0.72f)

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

    val prevLine = SAMPLE_LINES[(lineIndex + SAMPLE_LINES.size - 1) % SAMPLE_LINES.size]
    val currLine = SAMPLE_LINES[lineIndex]
    val nextLine = SAMPLE_LINES[(lineIndex + 1) % SAMPLE_LINES.size]

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF0A0D16),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
        ) {
            if (config.visualizerEnabled) {
                LyricsVisualizerCanvas(
                    style = config.visualizerStyle,
                    colors = config.resolvedGradientColors(artColors),
                    isPlaying = true,
                    enabled = true,
                    accurateMode = false,
                    batterySaverAware = config.batterySaverAware,
                    activeLineIndex = lineIndex,
                    alphaScale = 0.42f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp)
                        .align(Alignment.BottomCenter)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = horizontalAlign,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = prevLine,
                    color = inactiveColor,
                    fontFamily = inactiveFontFamily,
                    fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                    fontSize = (config.inactiveSizeSp * 0.88f).coerceIn(12f, 22f).sp,
                    letterSpacing = config.letterSpacingSp.sp,
                    textAlign = textAlign,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )

                val words = remember(currLine) { currLine.split(" ") }
                val activeBrush = remember(activeColors) {
                    Brush.horizontalGradient(
                        if (activeColors.size >= 2) activeColors else listOf(activeColors.first(), activeColors.first())
                    )
                }

                // Live word-by-word animated active preview line
                val displayText = if (config.wordEffect == LyricsWordEffect.NONE) {
                    buildAnnotatedString {
                        append(currLine)
                        addStyle(
                            SpanStyle(brush = activeBrush),
                            0,
                            currLine.length
                        )
                    }
                } else {
                    buildAnnotatedString {
                        var cursor = 0
                        words.forEachIndexed { idx, w ->
                            val startFrac = idx.toFloat() / words.size
                            val endFrac = (idx + 1f) / words.size
                            val wordProgress = ((lineSweepProgress - startFrac) / (endFrac - startFrac).coerceAtLeast(0.01f))
                                .coerceIn(0f, 1f)
                            val color = if (wordProgress >= 0.35f) {
                                activeColors[idx % activeColors.size]
                            } else {
                                inactiveColor.copy(alpha = 0.5f + 0.5f * wordProgress)
                            }
                            append(w)
                            if (wordProgress > 0.1f) {
                                addStyle(SpanStyle(color = color), cursor, cursor + w.length)
                            } else {
                                addStyle(SpanStyle(color = inactiveColor.copy(alpha = 0.45f)), cursor, cursor + w.length)
                            }
                            cursor += w.length
                            if (idx < words.lastIndex) {
                                append(" ")
                                cursor += 1
                            }
                        }
                    }
                }

                val bounceDy = if (config.wordEffect == LyricsWordEffect.BOUNCE || config.wordEffect == LyricsWordEffect.WAVE) {
                    (-3f * sin(lineSweepProgress * PI * words.size)).toFloat()
                } else 0f

                Text(
                    text = displayText,
                    style = TextStyle(
                        fontFamily = activeFontFamily,
                        fontWeight = FontWeight(config.activeFontWeight.coerceIn(100, 900)),
                        fontSize = (config.activeSizeSp * 0.92f).coerceIn(18f, 34f).sp,
                        lineHeight = (config.activeSizeSp * 0.92f * config.lineHeightFactor).sp,
                        letterSpacing = config.letterSpacingSp.sp,
                        brush = if (config.wordEffect == LyricsWordEffect.WIPE || config.wordEffect == LyricsWordEffect.NONE) activeBrush else null,
                    ),
                    textAlign = textAlign,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = bounceDy
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                        .then(
                            if (config.wordEffect == LyricsWordEffect.WIPE) {
                                Modifier.drawWithContent {
                                    drawContent()
                                    val sweepX = size.width * lineSweepProgress
                                    val feather = 42.dp.toPx()
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colorStops = arrayOf(
                                                0f to Color.Black,
                                                ((sweepX - feather * 0.4f) / size.width.coerceAtLeast(1f)).coerceIn(0.01f, 0.98f) to Color.Black,
                                                ((sweepX + feather * 0.6f) / size.width.coerceAtLeast(1f)).coerceIn(0.02f, 0.99f) to Color.Black.copy(alpha = 0.35f),
                                                1f to Color.Black.copy(alpha = 0.35f)
                                            )
                                        ),
                                        blendMode = BlendMode.DstIn
                                    )
                                }
                            } else Modifier
                        )
                )

                Text(
                    text = nextLine,
                    color = inactiveColor,
                    fontFamily = inactiveFontFamily,
                    fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                    fontSize = (config.inactiveSizeSp * 0.88f).coerceIn(12f, 22f).sp,
                    letterSpacing = config.letterSpacingSp.sp,
                    textAlign = textAlign,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        HapticUtil.performToggle(context, view)
                        onResetClick()
                    },
                color = Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_reset_tv_24),
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.9f),
                    )
                }
            }
        }
    }
}

@Composable
fun CustomColorPickerDialog(
    initialColorArgb: Int,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val initialColor = Color(initialColorArgb)
    var red by remember { mutableFloatStateOf(initialColor.red) }
    var green by remember { mutableFloatStateOf(initialColor.green) }
    var blue by remember { mutableFloatStateOf(initialColor.blue) }
    var hexText by remember { mutableStateOf(LyricsThemeCatalog.hexColor(initialColorArgb)) }

    val picked = Color(red, green, blue, 1f)
    val pickedArgb = picked.toArgb()

    LaunchedEffect(red, green, blue) {
        hexText = LyricsThemeCatalog.hexColor(pickedArgb)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(picked)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                )
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { raw ->
                        hexText = raw
                        LyricsThemeCatalog.parseHexOrNull(raw)?.let { argb ->
                            val c = Color(argb)
                            red = c.red
                            green = c.green
                            blue = c.blue
                        }
                    },
                    label = { Text("Hex (#RRGGBB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ColorChannelSlider("R", red, Color(0xFFFF5252)) { red = it }
                ColorChannelSlider("G", green, Color(0xFF4CAF50)) { green = it }
                ColorChannelSlider("B", blue, Color(0xFF448AFF)) { blue = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(pickedArgb) }) {
                Text("Apply")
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
private fun ColorChannelSlider(
    label: String,
    value: Float,
    tint: Color,
    onValueChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(20.dp)
        )
        @Suppress("DEPRECATION")
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = tint, activeTrackColor = tint)
        )
        Text(
            text = (value * 255f).roundToInt().toString(),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.width(32.dp)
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
                    .background(Color(argb).copy(alpha = if (enabled) 1f else 0.35f))
                    .border(
                        width = if (selected) 2.5.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.25f),
                        shape = CircleShape
                    )
                    .clickable(enabled = enabled) {
                        HapticUtil.performToggle(context, view)
                        onSelect(argb)
                    }
            )
        }
    }
}
