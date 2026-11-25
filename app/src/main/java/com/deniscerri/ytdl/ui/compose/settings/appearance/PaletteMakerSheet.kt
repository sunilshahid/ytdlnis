package com.deniscerri.ytdl.ui.compose.settings.appearance

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.toShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.theme.CustomPalette
import com.deniscerri.ytdl.ui.compose.theme.PaletteVariant
import com.deniscerri.ytdl.ui.compose.theme.ThemeMode
import com.deniscerri.ytdl.ui.compose.theme.buildColorScheme
import com.deniscerri.ytdl.ui.compose.theme.schemeFor
import com.deniscerri.ytdl.ui.compose.theme.toDusk
import com.deniscerri.ytdl.ui.compose.theme.toOled
import com.deniscerri.ytdl.util.HapticUtil
import com.google.android.material.color.utilities.Hct
import java.util.UUID

private val QUICK_SEED_COLORS = listOf(
    0xFF0058CB.toInt(), 0xFF3B82F6.toInt(), 0xFF00ACC1.toInt(), 0xFF00A86B.toInt(),
    0xFF7CB342.toInt(), 0xFFFBC02D.toInt(), 0xFFFF8F00.toInt(), 0xFFE53935.toInt(),
    0xFFEC4899.toInt(), 0xFFA855F7.toInt(), 0xFF5E35B1.toInt(), 0xFF795548.toInt(),
)

private enum class SeedSlotTarget { PRIMARY, SECONDARY, TERTIARY }

/**
 * Full custom palette builder sheet with live UI preview, 3 independent seed slots
 * (Primary + auto/custom Secondary & Tertiary), HCT Hue/Chroma/Tone sliders, hex input,
 * Material Color Utilities style variants, and multi-palette CRUD.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun PaletteMakerSheet(
    editing: CustomPalette?,
    initialMode: ThemeMode,
    onSave: (CustomPalette) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val systemDark = isSystemInDarkTheme()

    var name by remember(editing) { mutableStateOf(editing?.name ?: "My Palette") }
    var primarySeed by remember(editing) { mutableIntStateOf(editing?.primarySeed ?: QUICK_SEED_COLORS[1]) }
    var secondarySeed by remember(editing) { mutableStateOf(editing?.secondarySeed) }
    var tertiarySeed by remember(editing) { mutableStateOf(editing?.tertiarySeed) }
    var variant by remember(editing) { mutableStateOf(editing?.variant ?: PaletteVariant.TONAL_SPOT) }
    var activeSlot by remember { mutableStateOf(SeedSlotTarget.PRIMARY) }

    var previewMode by remember(initialMode) {
        mutableStateOf(
            when (initialMode) {
                ThemeMode.SYSTEM -> if (systemDark) ThemeMode.DARK else ThemeMode.LIGHT
                else -> initialMode
            }
        )
    }

    val activeSeedColorInt = when (activeSlot) {
        SeedSlotTarget.PRIMARY -> primarySeed
        SeedSlotTarget.SECONDARY -> secondarySeed ?: primarySeed
        SeedSlotTarget.TERTIARY -> tertiarySeed ?: primarySeed
    }
    val initialHct = remember(activeSeedColorInt) { Hct.fromInt(activeSeedColorInt) }
    var hue by remember(activeSlot, activeSeedColorInt) { mutableFloatStateOf(initialHct.hue.toFloat()) }
    var chroma by remember(activeSlot, activeSeedColorInt) { mutableFloatStateOf(initialHct.chroma.toFloat().coerceIn(0f, 84f)) }
    var tone by remember(activeSlot, activeSeedColorInt) { mutableFloatStateOf(initialHct.tone.toFloat().coerceIn(20f, 82f)) }
    var hexText by remember(activeSlot, activeSeedColorInt) {
        mutableStateOf(String.format("%06X", 0xFFFFFF and activeSeedColorInt))
    }

    fun applyActiveColor(argb: Int) {
        when (activeSlot) {
            SeedSlotTarget.PRIMARY -> primarySeed = argb
            SeedSlotTarget.SECONDARY -> secondarySeed = argb
            SeedSlotTarget.TERTIARY -> tertiarySeed = argb
        }
    }

    fun applyHctSliders() {
        val argb = Hct.from(hue.toDouble(), chroma.toDouble(), tone.toDouble()).toInt()
        hexText = String.format("%06X", 0xFFFFFF and argb)
        applyActiveColor(argb)
    }

    val isPreviewDark = previewMode != ThemeMode.LIGHT
    val previewScheme = remember(primarySeed, secondarySeed, tertiarySeed, variant, previewMode) {
        val base = buildColorScheme(
            seed = primarySeed,
            dark = isPreviewDark,
            variant = variant,
            secondarySeed = secondarySeed,
            tertiarySeed = tertiarySeed,
        )
        when (previewMode) {
            ThemeMode.DUSK -> {
                val s = schemeFor(primarySeed, dark = true, variant = variant, contrast = 0.0)
                base.toDusk(s.neutralPalette.hue, s.neutralPalette.chroma)
            }
            ThemeMode.OLED -> base.toOled()
            else -> base
        }
    }

    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (editing != null) stringResource(R.string.palette_edit) else stringResource(R.string.palette_make),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )

            // Pinned Live Mini Preview wrapped in the draft ColorScheme (stays visible while scrubbing sliders)
            MaterialTheme(colorScheme = previewScheme) {
                PaletteLivePreview(
                    paletteName = name.ifBlank { stringResource(R.string.palette_custom) },
                )
            }

            // Pinned Preview theme selector
            val previewModes = listOf(
                ThemeMode.LIGHT to stringResource(R.string.light),
                ThemeMode.DUSK to stringResource(R.string.theme_dusk),
                ThemeMode.DARK to stringResource(R.string.dark),
                ThemeMode.OLED to stringResource(R.string.theme_oled),
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                previewModes.forEachIndexed { idx, (m, label) ->
                    SegmentedButton(
                        selected = previewMode == m,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            previewMode = m
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = previewModes.size),
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 3 Seed Slots
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SeedSlotCard(
                    title = "Primary",
                    color = Color(primarySeed),
                    isAuto = false,
                    selected = activeSlot == SeedSlotTarget.PRIMARY,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        activeSlot = SeedSlotTarget.PRIMARY
                    },
                    modifier = Modifier.weight(1f),
                )
                SeedSlotCard(
                    title = "Secondary",
                    color = secondarySeed?.let(::Color) ?: previewScheme.secondary,
                    isAuto = secondarySeed == null,
                    selected = activeSlot == SeedSlotTarget.SECONDARY,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        activeSlot = SeedSlotTarget.SECONDARY
                    },
                    modifier = Modifier.weight(1f),
                )
                SeedSlotCard(
                    title = "Tertiary",
                    color = tertiarySeed?.let(::Color) ?: previewScheme.tertiary,
                    isAuto = tertiarySeed == null,
                    selected = activeSlot == SeedSlotTarget.TERTIARY,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        activeSlot = SeedSlotTarget.TERTIARY
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            // Auto vs Custom toggle for Secondary / Tertiary
            if (activeSlot != SeedSlotTarget.PRIMARY) {
                val isAuto = if (activeSlot == SeedSlotTarget.SECONDARY) secondarySeed == null else tertiarySeed == null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (activeSlot == SeedSlotTarget.SECONDARY) "Secondary derivation" else "Tertiary derivation",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = isAuto,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                if (activeSlot == SeedSlotTarget.SECONDARY) secondarySeed = null else tertiarySeed = null
                            },
                            label = { Text("Auto") },
                        )
                        FilterChip(
                            selected = !isAuto,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                val fallback = Hct.from(
                                    ((hue + 60f) % 360f).toDouble(),
                                    chroma.coerceAtLeast(36f).toDouble(),
                                    55.0
                                ).toInt()
                                if (activeSlot == SeedSlotTarget.SECONDARY && secondarySeed == null) {
                                    secondarySeed = fallback
                                } else if (activeSlot == SeedSlotTarget.TERTIARY && tertiarySeed == null) {
                                    tertiarySeed = fallback
                                }
                            },
                            label = { Text("Custom") },
                        )
                    }
                }
            }

            // Hue / Chroma / Tone Sliders
            val hueStops = remember {
                (0..12).map { step -> Color(Hct.from(step * 30.0, 60.0, 62.0).toInt()) }
            }
            TrackSlider(
                label = "Hue",
                value = hue,
                valueRange = 0f..360f,
                brush = Brush.horizontalGradient(hueStops),
                onValueChange = {
                    hue = it
                    applyHctSliders()
                },
            )

            val chromaLow = Color(Hct.from(hue.toDouble(), 0.0, tone.toDouble()).toInt())
            val chromaHigh = Color(Hct.from(hue.toDouble(), 84.0, tone.toDouble()).toInt())
            TrackSlider(
                label = "Intensity",
                value = chroma,
                valueRange = 0f..84f,
                brush = Brush.horizontalGradient(listOf(chromaLow, chromaHigh)),
                onValueChange = {
                    chroma = it
                    applyHctSliders()
                },
            )

            val toneDark = Color(Hct.from(hue.toDouble(), chroma.toDouble(), 20.0).toInt())
            val toneBright = Color(Hct.from(hue.toDouble(), chroma.toDouble(), 82.0).toInt())
            TrackSlider(
                label = "Tone",
                value = tone,
                valueRange = 20f..82f,
                brush = Brush.horizontalGradient(listOf(toneDark, toneBright)),
                onValueChange = {
                    tone = it
                    applyHctSliders()
                },
            )

            // Quick swatches
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(QUICK_SEED_COLORS) { colorInt ->
                    val isDotSelected = activeSeedColorInt == colorInt
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(colorInt))
                            .then(
                                if (isDotSelected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                else Modifier
                            )
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                applyActiveColor(colorInt)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isDotSelected) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }

            // Hex + Name inputs
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { raw ->
                        val cleaned = raw.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                        hexText = cleaned
                        if (cleaned.length == 6) {
                            val parsed = (0xFF000000.toInt() or cleaned.toInt(16))
                            applyActiveColor(parsed)
                        }
                    },
                    label = { Text("Hex") },
                    prefix = { Text("#") },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(Color(activeSeedColorInt))
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(0.9f),
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    label = { Text("Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1.1f),
                )
            }

            // Palette Variant / Style chips
            Text(
                text = "Style",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val variantLabels = listOf(
                        PaletteVariant.TONAL_SPOT to "Balanced",
                        PaletteVariant.VIBRANT to "Vivid",
                        PaletteVariant.EXPRESSIVE to "Expressive",
                        PaletteVariant.NEUTRAL to "Soft",
                        PaletteVariant.CONTENT to "Content",
                        PaletteVariant.FIDELITY to "Fidelity",
                    )
                    variantLabels.forEach { (v, label) ->
                        FilterChip(
                            selected = variant == v,
                            onClick = {
                                HapticUtil.performTabSelect(context, view)
                                variant = v
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            // Pinned Bottom Actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing != null) {
                    OutlinedButton(
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            onDelete(editing.id)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text(stringResource(R.string.delete))
                    }
                } else {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.cancel))
                    }
                }

                Spacer(Modifier.weight(1f))

                Button(
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        val saved = CustomPalette(
                            id = editing?.id ?: "custom_${UUID.randomUUID().toString().take(8)}",
                            name = name.trim().ifBlank { "Custom" },
                            primarySeed = primarySeed,
                            secondarySeed = secondarySeed,
                            tertiarySeed = tertiarySeed,
                            variant = variant,
                        )
                        onSave(saved)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Text(
                        if (editing != null) stringResource(R.string.save)
                        else stringResource(R.string.save) + " & Apply"
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PaletteLivePreview(paletteName: String) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = cs.surface,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Mock Top Bar with palette-tinted buttons & title
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_back),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = paletteName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(cs.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        tint = cs.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            // Mock Featured Card + Action
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(MaterialShapes.Sunny.toShape())
                            .background(cs.primary),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Settings Preview",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = cs.onPrimaryContainer,
                        )
                        Text(
                            text = "Cards, toggles & accents",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimaryContainer.copy(alpha = 0.78f),
                        )
                    }
                    Surface(shape = CircleShape, color = cs.primary) {
                        Text(
                            text = "Apply",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // Mock Segmented Setting Row + Toggle + Tertiary Pill
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(cs.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(cs.onSecondaryContainer),
                        )
                    }
                    Text(
                        text = "Container & surface",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(shape = CircleShape, color = cs.tertiaryContainer) {
                        Text(
                            text = "Tertiary",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    // Mock active switch pill
                    Box(
                        modifier = Modifier
                            .size(width = 32.dp, height = 18.dp)
                            .clip(CircleShape)
                            .background(cs.primary)
                            .padding(2.dp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(cs.onPrimary)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SeedSlotCard(
    title: String,
    color: Color,
    isAuto: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.5.dp else 1.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "seedSlotBorder",
    )
    val wellShape = if (selected) MaterialShapes.Cookie9Sided.toShape() else CircleShape

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = borderWidth,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(wellShape)
                    .background(color),
                contentAlignment = Alignment.Center,
            ) {
                if (isAuto) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_stars_24),
                        contentDescription = null,
                        tint = if (color.luminance() > 0.5f) Color.Black else Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
            if (isAuto) {
                Text(
                    text = "Auto",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    brush: Brush,
    onValueChange: (Float) -> Unit,
) {
    val sliderState = rememberSliderState(
        value = value,
        trackRange = valueRange,
    )
    LaunchedEffect(value) {
        if (sliderState.value != value) {
            sliderState.value = value
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .clip(CircleShape)
                    .background(brush)
            )
            Slider(
                state = sliderState,
                onValueChange = { newVal ->
                    sliderState.value = newVal
                    onValueChange(newVal)
                },
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
            )
        }
    }
}
