package com.deniscerri.ytdl.ui.compose.play.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsLineAnimation
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeCatalog
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.lyrics.theme.LyricsWordEffect
import com.deniscerri.ytdl.lyrics.theme.LyricsWordHighlightStyle
import com.deniscerri.ytdl.ui.compose.components.GlassActionButton
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.roundToInt

/**
 * Lyrics Theme Engine Screen:
 * - Pinned Sticky Live Preview + Reset action
 * - Dynamic accent tinting across active sliders & switches
 * - Colours & 14 Preset Gradients + Custom Gradient Accordion
 * - Left / Center / Right placement + 15 Google Fonts + Weight/Size/Spacing sliders
 * - 8 Line Animations + Duration + 8 Word Effects + Per-word reveal slider
 */
@Composable
fun LyricsThemingScreen(
    artPaletteColors: List<Int>?,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

    @Suppress("UNUSED_EXPRESSION")
    fontRev

    val dynamicAccent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }

    var colorDialogTarget by remember { mutableStateOf<ColorPickerTarget?>(null) }
    var advancedGradientExpanded by remember { mutableStateOf(config.gradientPresetId == LyricsThemeCatalog.CUSTOM_GRADIENT_ID) }
    var showFontMenu by remember { mutableStateOf(false) }
    var showLineAnimMenu by remember { mutableStateOf(false) }
    var showWordEffectMenu by remember { mutableStateOf(false) }

    val topPadding = rememberGradientHeaderTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        val listState = rememberLazyListState()
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(Modifier.height(topPadding))

            // Pinned Sticky Live Preview card right below top bar — pauses heavy preview animation during active scroll
            StickyLiveLyricsPreview(
                config = config,
                artColors = artPaletteColors,
                animationsPaused = listState.isScrollInProgress,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Card 1a: Colours & Album Art Swatches
                item(key = "theming_colors", contentType = "colors") {
                    ColoursAndSwatchesCard(
                        config = config,
                        dynamicAccent = dynamicAccent,
                        onOpenColorPicker = { target -> colorDialogTarget = target }
                    )
                }

                // Card 1b: Preset & Custom Gradients (split out so 14 gradient tiles recycle independently)
                if (config.useActiveGradient) {
                    item(key = "theming_gradients", contentType = "gradients") {
                        GradientsCard(
                            config = config,
                            dynamicAccent = dynamicAccent,
                            advancedExpanded = advancedGradientExpanded,
                            onToggleAdvanced = { advancedGradientExpanded = !advancedGradientExpanded },
                            onOpenColorPicker = { target -> colorDialogTarget = target }
                        )
                    }
                }

                // Card 2: Placement & Font
                item(key = "theming_placement", contentType = "placement") {
                    PlacementAndFontCard(
                        config = config,
                        dynamicAccent = dynamicAccent,
                        showFontMenu = showFontMenu,
                        onShowFontMenuChange = { showFontMenu = it }
                    )
                }

                // Card 3: Size & Spacing
                item(key = "theming_sizing", contentType = "sizing") {
                    SizeAndSpacingCard(
                        config = config,
                        dynamicAccent = dynamicAccent
                    )
                }

                // Card 4: Line Animations
                item(key = "theming_line_anim", contentType = "line_anim") {
                    LineAnimationsCard(
                        config = config,
                        dynamicAccent = dynamicAccent,
                        showMenu = showLineAnimMenu,
                        onShowMenuChange = { showLineAnimMenu = it }
                    )
                }

                // Card 5: Word-by-Word Effect
                item(key = "theming_word_fx", contentType = "word_fx") {
                    WordEffectsCard(
                        config = config,
                        dynamicAccent = dynamicAccent,
                        showMenu = showWordEffectMenu,
                        onShowMenuChange = { showWordEffectMenu = it }
                    )
                }
            }
        }

        SettingsStyleTopBar(
            title = "Theming",
            onBack = onBackClick,
            actions = {
                GlassActionButton(
                    iconRes = R.drawable.baseline_reset_tv_24,
                    contentDescription = "Reset to default",
                    iconTint = dynamicAccent,
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        LyricsThemeStore.resetTheming(context)
                    }
                )
            }
        )
    }

    colorDialogTarget?.let { target ->
        val initialArgb = when (target) {
            ColorPickerTarget.INACTIVE -> config.inactiveColorArgb
            ColorPickerTarget.ACTIVE -> config.activeColorArgb
            is ColorPickerTarget.GradientStop -> config.customGradientStops.getOrElse(target.index) { 0xFFFF6B9D.toInt() }
        }
        val title = when (target) {
            ColorPickerTarget.INACTIVE -> "Inactive text colour"
            ColorPickerTarget.ACTIVE -> "Active text colour"
            is ColorPickerTarget.GradientStop -> "Gradient stop ${target.index + 1}"
        }
        CustomColorPickerDialog(
            initialColorArgb = initialArgb,
            title = title,
            onDismiss = { colorDialogTarget = null },
            onConfirm = { picked ->
                LyricsThemeStore.update(context) { cur ->
                    when (target) {
                        ColorPickerTarget.INACTIVE -> cur.copy(inactiveColorArgb = picked)
                        ColorPickerTarget.ACTIVE -> cur.copy(activeColorArgb = picked, useActiveGradient = false)
                        is ColorPickerTarget.GradientStop -> {
                            val updatedStops = cur.customGradientStops.toMutableList().apply {
                                while (size <= target.index) add(0xFFFF6B9D.toInt())
                                set(target.index, picked)
                            }
                            cur.copy(
                                useActiveGradient = true,
                                gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                customGradientStops = updatedStops
                            )
                        }
                    }
                }
                colorDialogTarget = null
            }
        )
    }
}

private sealed interface ColorPickerTarget {
    data object INACTIVE : ColorPickerTarget
    data object ACTIVE : ColorPickerTarget
    data class GradientStop(val index: Int) : ColorPickerTarget
}

@Composable
private fun ColoursAndSwatchesCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    onOpenColorPicker: (ColorPickerTarget) -> Unit,
) {
    val context = LocalContext.current

    LyricsSegmentedGroupCard(index = 0, count = if (config.useActiveGradient) 6 else 5) {
        Text("Colours", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Use album art colours", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    "Recolours the lyrics from each song's cover art — songs with no artwork fall back below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DynamicAccentSwitch(
                checked = config.useAlbumArtColors,
                onCheckedChange = { checked ->
                    LyricsThemeStore.update(context) { it.copy(useAlbumArtColors = checked) }
                },
                accentColor = dynamicAccent
            )
        }

        Spacer(Modifier.height(4.dp))
        Text("Inactive text", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        ColorSwatchRow(
            swatches = LyricsThemeCatalog.COLOR_SWATCHES,
            selectedArgb = config.inactiveColorArgb,
            enabled = true,
            onSelect = { picked ->
                LyricsThemeStore.update(context) { it.copy(inactiveColorArgb = picked) }
            }
        )
        OutlinedButton(
            onClick = { onOpenColorPicker(ColorPickerTarget.INACTIVE) },
            shape = RoundedCornerShape(50),
        ) {
            Icon(painterResource(R.drawable.baseline_color_lens_24), contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Select custom colour")
        }

        val singleColorEnabled = !config.useActiveGradient
        Column(modifier = Modifier.alpha(if (singleColorEnabled) 1f else 0.45f)) {
            Text("Active text", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            ColorSwatchRow(
                swatches = LyricsThemeCatalog.COLOR_SWATCHES,
                selectedArgb = config.activeColorArgb,
                enabled = singleColorEnabled,
                onSelect = { picked ->
                    LyricsThemeStore.update(context) { it.copy(activeColorArgb = picked) }
                }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { onOpenColorPicker(ColorPickerTarget.ACTIVE) },
                enabled = singleColorEnabled,
                shape = RoundedCornerShape(50),
            ) {
                Icon(painterResource(R.drawable.baseline_color_lens_24), contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Select custom colour")
            }
            if (!singleColorEnabled) {
                Text(
                    "Turn off gradient below to pick a single colour.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Use gradient on active text", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            DynamicAccentSwitch(
                checked = config.useActiveGradient,
                onCheckedChange = { checked ->
                    LyricsThemeStore.update(context) { it.copy(useActiveGradient = checked) }
                },
                accentColor = dynamicAccent
            )
        }
    }
}

@Composable
private fun GradientsCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    advancedExpanded: Boolean,
    onToggleAdvanced: () -> Unit,
    onOpenColorPicker: (ColorPickerTarget) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val presetRows = remember { LyricsThemeCatalog.PRESET_GRADIENTS.chunked(3) }
    val presetBrushes = remember {
        LyricsThemeCatalog.PRESET_GRADIENTS.associate { preset ->
            preset.id to Brush.horizontalGradient(preset.colors.map { Color(it) })
        }
    }

    LyricsSegmentedGroupCard(index = 1, count = 6) {
        Text("Preset gradients", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        presetRows.forEach { chunk ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                chunk.forEach { preset ->
                    val isSelected = config.gradientPresetId == preset.id
                    val brush = presetBrushes[preset.id] ?: Brush.horizontalGradient(listOf(dynamicAccent, dynamicAccent))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(brush)
                            .border(
                                width = if (isSelected) 2.5.dp else 1.dp,
                                color = if (isSelected) Color.White else Color.White.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                LyricsThemeStore.update(context) {
                                    it.copy(useActiveGradient = true, gradientPresetId = preset.id)
                                }
                            }
                    )
                }
                repeat(3 - chunk.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        val selectedPreset = remember(config.gradientPresetId) {
            LyricsThemeCatalog.PRESET_GRADIENTS.firstOrNull { it.id == config.gradientPresetId }
        }
        if (selectedPreset != null) {
            Text(
                "${selectedPreset.name} — ${selectedPreset.subtitle}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                selectedPreset.pairHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Advanced gradient accordion
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleAdvanced() }
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Advanced gradient", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null
                    )
                }
                AnimatedVisibility(visible = advancedExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Tap any gradient stop to build a custom active palette.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            config.customGradientStops.take(4).forEachIndexed { idx, argb ->
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .border(2.dp, Color.White, CircleShape)
                                        .clickable { onOpenColorPicker(ColorPickerTarget.GradientStop(idx)) }
                                )
                            }
                        }
                        Text(
                            "Gradient angle: ${config.customGradientAngleDeg.roundToInt()}°",
                            style = MaterialTheme.typography.labelLarge
                        )
                        DynamicAccentSlider(
                            value = config.customGradientAngleDeg,
                            onValueChange = { angle ->
                                LyricsThemeStore.updateDebounced(context) {
                                    it.copy(
                                        gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                        customGradientAngleDeg = angle
                                    )
                                }
                            },
                            valueRange = 0f..180f,
                            accentColor = dynamicAccent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlacementAndFontCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    showFontMenu: Boolean,
    onShowFontMenuChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    val cardOffset = if (config.useActiveGradient) 1 else 0
    val totalCards = 5 + cardOffset
    LyricsSegmentedGroupCard(index = 1 + cardOffset, count = totalCards) {
        Text("Placement & Font", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        // Left / Center / Right segmented pill
        Text("Lyrics alignment", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LyricsAlignment.entries.forEach { alignment ->
                val selected = config.alignment == alignment
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(alignment = alignment) }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) dynamicAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(
                        1.5.dp,
                        if (selected) dynamicAccent else Color.Transparent
                    )
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = alignment.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) dynamicAccent else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Text("Family", style = MaterialTheme.typography.labelLarge)
        val currentFont = LyricsThemeCatalog.FONTS.firstOrNull { it.id == config.fontId }
            ?: LyricsThemeCatalog.FONTS.first()

        Box {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onShowFontMenuChange(true) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        currentFont.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = LyricsFontManager.resolveComposeFontFamily(context, currentFont.id)
                    )
                    Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), contentDescription = null)
                }
            }

            DropdownMenu(
                expanded = showFontMenu,
                onDismissRequest = { onShowFontMenuChange(false) }
            ) {
                LyricsThemeCatalog.FONTS.forEach { fontOpt ->
                    val family = LyricsFontManager.resolveComposeFontFamily(context, fontOpt.id)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = fontOpt.displayName,
                                fontFamily = family,
                                fontWeight = if (fontOpt.id == config.fontId) FontWeight.Bold else FontWeight.Normal,
                                color = if (fontOpt.id == config.fontId) dynamicAccent else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(fontId = fontOpt.id) }
                            onShowFontMenuChange(false)
                        }
                    )
                }
            }
        }

        Text(
            "Google Fonts download on demand the first time you pick them (requires an active network connection).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text("Active weight: ${config.activeFontWeight}", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.activeFontWeight.toFloat(),
            onValueChange = { v ->
                val snapped = ((v / 100f).roundToInt() * 100).coerceIn(300, 900)
                LyricsThemeStore.updateDebounced(context) { it.copy(activeFontWeight = snapped) }
            },
            valueRange = 300f..900f,
            steps = 5,
            accentColor = dynamicAccent
        )

        Text("Inactive weight: ${config.inactiveFontWeight}", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.inactiveFontWeight.toFloat(),
            onValueChange = { v ->
                val snapped = ((v / 100f).roundToInt() * 100).coerceIn(200, 800)
                LyricsThemeStore.updateDebounced(context) { it.copy(inactiveFontWeight = snapped) }
            },
            valueRange = 200f..800f,
            steps = 5,
            accentColor = dynamicAccent
        )
    }
}

@Composable
private fun SizeAndSpacingCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
) {
    val context = LocalContext.current

    val cardOffset = if (config.useActiveGradient) 1 else 0
    val totalCards = 5 + cardOffset
    LyricsSegmentedGroupCard(index = 2 + cardOffset, count = totalCards) {
        Text("Size & spacing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        Text("Active size: ${config.activeSizeSp.roundToInt()} sp", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.activeSizeSp,
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(activeSizeSp = v) }
            },
            valueRange = 18f..48f,
            accentColor = dynamicAccent
        )

        Text("Inactive size: ${config.inactiveSizeSp.roundToInt()} sp", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.inactiveSizeSp,
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(inactiveSizeSp = v) }
            },
            valueRange = 12f..32f,
            accentColor = dynamicAccent
        )

        Text(
            "Line height factor: ${String.format(java.util.Locale.US, "%.2f×", config.lineHeightFactor)}",
            style = MaterialTheme.typography.labelLarge
        )
        DynamicAccentSlider(
            value = config.lineHeightFactor,
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(lineHeightFactor = v) }
            },
            valueRange = 1.0f..1.8f,
            accentColor = dynamicAccent
        )

        Text(
            "Letter spacing: ${String.format(java.util.Locale.US, "%.2f sp", config.letterSpacingSp)}",
            style = MaterialTheme.typography.labelLarge
        )
        DynamicAccentSlider(
            value = config.letterSpacingSp,
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(letterSpacingSp = v) }
            },
            valueRange = -0.5f..4.0f,
            accentColor = dynamicAccent
        )
    }
}

@Composable
private fun LineAnimationsCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    showMenu: Boolean,
    onShowMenuChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    val cardOffset = if (config.useActiveGradient) 1 else 0
    val totalCards = 5 + cardOffset
    LyricsSegmentedGroupCard(index = 3 + cardOffset, count = totalCards) {
        Text("Line animations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Line appearance", style = MaterialTheme.typography.labelLarge)

        Box {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onShowMenuChange(true) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(config.lineAnimation.label, style = MaterialTheme.typography.bodyLarge)
                    Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), contentDescription = null)
                }
            }

            DropdownMenu(expanded = showMenu, onDismissRequest = { onShowMenuChange(false) }) {
                LyricsLineAnimation.entries.forEach { anim ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                anim.label,
                                fontWeight = if (anim == config.lineAnimation) FontWeight.Bold else FontWeight.Normal,
                                color = if (anim == config.lineAnimation) dynamicAccent else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(lineAnimation = anim) }
                            onShowMenuChange(false)
                        }
                    )
                }
            }
        }

        Text(
            config.lineAnimation.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text("Line transition: ${config.lineTransitionMs} ms", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.lineTransitionMs.toFloat(),
            onValueChange = { v ->
                val snapped = ((v / 25f).roundToInt() * 25).coerceIn(0, 1500)
                LyricsThemeStore.updateDebounced(context) { it.copy(lineTransitionMs = snapped) }
            },
            valueRange = 0f..1500f,
            accentColor = dynamicAccent
        )
    }
}

@Composable
private fun WordEffectsCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    showMenu: Boolean,
    onShowMenuChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    val cardOffset = if (config.useActiveGradient) 1 else 0
    val totalCards = 5 + cardOffset
    LyricsSegmentedGroupCard(index = 4 + cardOffset, count = totalCards) {
        Text("Word-by-word effect", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        Text("Highlight mode", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LyricsWordHighlightStyle.entries.forEach { modeOpt ->
                val selected = config.wordHighlightStyle == modeOpt
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(wordHighlightStyle = modeOpt) }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) dynamicAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(
                        1.5.dp,
                        if (selected) dynamicAccent else Color.Transparent
                    )
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (modeOpt == LyricsWordHighlightStyle.KARAOKE_GLOW_SWEEP) "Karaoke Glow" else "Clean Word Fill",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) dynamicAccent else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Text(
            config.wordHighlightStyle.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(4.dp))
        Text("Effect", style = MaterialTheme.typography.labelLarge)

        Box {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onShowMenuChange(true) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(config.wordEffect.label, style = MaterialTheme.typography.bodyLarge)
                    Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), contentDescription = null)
                }
            }

            DropdownMenu(expanded = showMenu, onDismissRequest = { onShowMenuChange(false) }) {
                LyricsWordEffect.entries.forEach { eff ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                eff.label,
                                fontWeight = if (eff == config.wordEffect) FontWeight.Bold else FontWeight.Normal,
                                color = if (eff == config.wordEffect) dynamicAccent else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(wordEffect = eff) }
                            onShowMenuChange(false)
                        }
                    )
                }
            }
        }

        Text(
            config.wordEffect.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Text("Per-word reveal: ${config.perWordRevealMs} ms", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.perWordRevealMs.toFloat(),
            onValueChange = { v ->
                val snapped = ((v / 25f).roundToInt() * 25).coerceIn(50, 800)
                LyricsThemeStore.updateDebounced(context) { it.copy(perWordRevealMs = snapped) }
            },
            valueRange = 50f..800f,
            accentColor = dynamicAccent
        )
    }
}
