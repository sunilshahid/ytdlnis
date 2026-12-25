package com.deniscerri.ytdl.ui.compose.play.lyrics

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
import kotlin.math.roundToInt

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

private data class PreviewSampleLine(
    val text: String,
    val subLine: String? = null,
    val durationMs: Long = 2600L,
)

private enum class PreviewSamplePreset(val label: String, val lines: List<PreviewSampleLine>) {
    STANDARD(
        "Standard",
        listOf(
            PreviewSampleLine("Painting colours on the dawn", durationMs = 2600L),
            PreviewSampleLine("I can feel it in the air", durationMs = 2400L),
            PreviewSampleLine("Every heartbeat tells a story", durationMs = 2600L),
            PreviewSampleLine("And mine begins with you", durationMs = 2400L),
            PreviewSampleLine("Whisper to the morning sky", durationMs = 2500L),
        )
    ),
    WRAPPED(
        "Long Wrap",
        listOf(
            PreviewSampleLine("Watching the city lights dissolve across the midnight horizon", durationMs = 3400L),
            PreviewSampleLine("Every single syllable drifts smoothly from the first row onto the next", durationMs = 3600L),
            PreviewSampleLine("Hold on until the golden sunrise paints the quiet sky again", durationMs = 3400L),
        )
    ),
    BILINGUAL(
        "Bilingual",
        listOf(
            PreviewSampleLine("देखो मेरी आँखों में आज क्या लिखा है", "Dekho meri aankhon mein aaj kya likha hai", 3000L),
            PreviewSampleLine("चाँदनी रातों में दिल ये कह रहा है", "Chaandni raaton mein dil ye keh raha hai", 3000L),
            PreviewSampleLine("तेरे बिना हर लम्हा अधूरा सा लगे", "Tere bina har lamha adhoora sa lage", 3000L),
        )
    ),
    RTL(
        "RTL",
        listOf(
            PreviewSampleLine("أرى نور الفجر يملأ السماء بالسلام", durationMs = 3000L),
            PreviewSampleLine("كل نبضة في القلب تحكي قصة جميلة", durationMs = 3000L),
            PreviewSampleLine("نسيم الليل يهمس بألحان هادئة", durationMs = 3000L),
        )
    ),
}

/**
 * Sticky live preview pinned at top of Theming screen.
 * Driven by ONE unified timeline clock (`timelineMs`) so active line switching and word progress
 * never drift apart, with Play/Pause, Replay, Scrub, and Standard / Long Wrap / Bilingual / RTL presets.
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

    var selectedPreset by remember { mutableStateOf(PreviewSamplePreset.STANDARD) }
    var userPaused by remember { mutableStateOf(false) }
    var timelineMs by remember { mutableLongStateOf(950L) }

    val sampleLines = selectedPreset.lines
    val lineStarts = remember(sampleLines) {
        var acc = 0L
        LongArray(sampleLines.size) { i ->
            val start = acc
            acc += sampleLines[i].durationMs
            start
        }
    }
    val totalDurationMs = remember(sampleLines) {
        sampleLines.sumOf { it.durationMs }.coerceAtLeast(1000L)
    }

    val effectivelyPlaying = !animationsPaused && !userPaused
    LaunchedEffect(effectivelyPlaying, totalDurationMs) {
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

    val currentPos = timelineMs.coerceIn(0L, totalDurationMs - 1L)
    var lineIndex = 0
    for (i in lineStarts.indices) {
        if (currentPos >= lineStarts[i]) lineIndex = i else break
    }
    val currSample = sampleLines[lineIndex]
    val lineLocalMs = (currentPos - lineStarts[lineIndex]).coerceAtLeast(0L)
    val lineProgress = (lineLocalMs.toFloat() / currSample.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)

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
        Color(config.inactiveColorArgb).copy(alpha = config.inactiveContrast.neighborAlpha.coerceIn(0.24f, 0.78f))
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

    val prevSample = sampleLines[(lineIndex + sampleLines.size - 1) % sampleLines.size]
    val nextSample = sampleLines[(lineIndex + 1) % sampleLines.size]
    val previewInterGap = (config.interLineSpacingDp * 0.50f).coerceIn(4f, 24f).dp
    val previewSubGap = config.bilingualSubLineGapDp.coerceIn(2, 12).dp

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
                    .height(176.dp)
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
                        alphaScale = 0.36f,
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
                        .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = if (config.visualizerEnabled) 36.dp else 12.dp),
                    horizontalAlignment = horizontalAlign,
                    verticalArrangement = Arrangement.spacedBy(previewInterGap)
                ) {
                    Text(
                        text = prevSample.text,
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

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = horizontalAlign,
                        verticalArrangement = Arrangement.spacedBy(previewSubGap)
                    ) {
                        WordSyncedActiveLine(
                            line = null,
                            lineIndex = -1,
                            doc = null,
                            fallbackText = currSample.text,
                            positionMs = { currentPos },
                            syntheticLineProgress = { lineProgress },
                            isPlaying = effectivelyPlaying,
                            config = config,
                            activeColors = activeColors,
                            fontFamily = activeFontFamily,
                            fontSizeSp = (config.activeSizeSp * 0.88f).coerceIn(17f, 32f),
                            applyLineEntrance = effectivelyPlaying,
                            entranceKey = "${selectedPreset.name}_$lineIndex",
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (!currSample.subLine.isNullOrBlank()) {
                            Text(
                                text = currSample.subLine,
                                color = accentColor.copy(alpha = 0.85f),
                                fontFamily = inactiveFontFamily,
                                fontSize = (config.inactiveSizeSp * 0.72f).coerceIn(10f, 16f).sp,
                                textAlign = textAlign,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    Text(
                        text = nextSample.text,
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

            // Unified Timeline Controls: Play/Pause, Replay, Scrub + Sample Preset Chips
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

                @Suppress("DEPRECATION")
                Slider(
                    value = currentPos.toFloat(),
                    onValueChange = { timelineMs = it.toLong().coerceIn(0L, totalDurationMs - 1L) },
                    valueRange = 0f..(totalDurationMs - 1L).toFloat(),
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor,
                        inactiveTrackColor = Color.White.copy(alpha = 0.16f),
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White.copy(alpha = 0.03f))
                    .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PreviewSamplePreset.entries.forEach { preset ->
                    val selected = preset == selectedPreset
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                selectedPreset = preset
                                timelineMs = 0L
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) accentColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f),
                        border = BorderStroke(
                            1.dp,
                            if (selected) accentColor.copy(alpha = 0.75f) else Color.Transparent,
                        )
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) accentColor else Color.White.copy(alpha = 0.68f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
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
