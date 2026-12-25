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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsGradientMode
import com.deniscerri.ytdl.lyrics.theme.LyricsInactiveContrast
import com.deniscerri.ytdl.lyrics.theme.LyricsLineAnimation
import com.deniscerri.ytdl.lyrics.theme.LyricsLineSpacingPreset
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
    currentAnchor: Float = 0.42f,
    onAnchorChange: ((Float) -> Unit)? = null,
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

            // Pinned Sticky Live Preview card right below top bar (runs smoothly while scrolling)
            StickyLiveLyricsPreview(
                config = config,
                artColors = artPaletteColors,
                animationsPaused = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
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
                        currentAnchor = currentAnchor,
                        onAnchorChange = onAnchorChange,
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
                        ColorPickerTarget.ACTIVE -> cur.copy(
                            useAlbumArtColors = false,
                            activeColorArgb = picked,
                            useActiveGradient = false,
                        )
                        is ColorPickerTarget.GradientStop -> {
                            val updatedStops = cur.customGradientStops.toMutableList().apply {
                                while (size <= target.index) add(0xFFFF6B9D.toInt())
                                set(target.index, picked)
                            }
                            cur.copy(
                                useAlbumArtColors = false,
                                useActiveGradient = true,
                                gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                customGradientStops = updatedStops,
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
    val view = LocalView.current

    LyricsSegmentedGroupCard(index = 0, count = if (config.useActiveGradient) 6 else 5) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Colours", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = {
                    HapticUtil.performToggle(context, view)
                    LyricsThemeStore.resetColorsAndGradients(context)
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("Reset", style = MaterialTheme.typography.labelMedium, color = dynamicAccent)
            }
        }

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
        Text("Inactive line contrast", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LyricsInactiveContrast.entries.forEach { mode ->
                val selected = config.inactiveContrast == mode
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(inactiveContrast = mode) }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) dynamicAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.5.dp, if (selected) dynamicAccent else Color.Transparent),
                ) {
                    Box(modifier = Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) dynamicAccent else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
        Text(
            config.inactiveContrast.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(4.dp))
        Text("Inactive text colour", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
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
                    LyricsThemeStore.update(context) {
                        it.copy(
                            useAlbumArtColors = false,
                            activeColorArgb = picked,
                            useActiveGradient = false,
                        )
                    }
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
        if (config.useAlbumArtColors) {
            Text(
                "Album art colours are currently active — tap any preset or custom stop below to switch.",
                style = MaterialTheme.typography.bodySmall,
                color = dynamicAccent
            )
        }
        presetRows.forEach { chunk ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                chunk.forEach { preset ->
                    val isSelected = !config.useAlbumArtColors && config.gradientPresetId == preset.id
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
                                    it.copy(
                                        useAlbumArtColors = false,
                                        useActiveGradient = true,
                                        gradientPresetId = preset.id,
                                        customGradientStops = preset.colors,
                                        customGradientAngleDeg = preset.angleDeg,
                                    )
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

        // Gradient Engine mode selector (5 GPU-accelerated OKLCH modes)
        Spacer(Modifier.height(4.dp))
        Text("Gradient engine", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        var showGradientModeMenu by remember { mutableStateOf(false) }
        Box {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { showGradientModeMenu = true },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(config.gradientMode.label, style = MaterialTheme.typography.bodyLarge)
                    Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), contentDescription = null)
                }
            }
            DropdownMenu(expanded = showGradientModeMenu, onDismissRequest = { showGradientModeMenu = false }) {
                LyricsGradientMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                mode.label,
                                fontWeight = if (mode == config.gradientMode) FontWeight.Bold else FontWeight.Normal,
                                color = if (mode == config.gradientMode) dynamicAccent else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(gradientMode = mode) }
                            showGradientModeMenu = false
                        }
                    )
                }
            }
        }
        Text(
            config.gradientMode.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (config.gradientMode == LyricsGradientMode.AURORA_DRIFT ||
            config.gradientMode == LyricsGradientMode.BEAT_AMBIENT ||
            config.gradientMode == LyricsGradientMode.IRIDESCENT_FOIL
        ) {
            Text(
                "Gradient speed: ${String.format(java.util.Locale.US, "%.1f×", config.gradientSpeed)}",
                style = MaterialTheme.typography.labelLarge
            )
            DynamicAccentSlider(
                value = config.gradientSpeed,
                onValueChange = { v ->
                    LyricsThemeStore.updateDebounced(context) { it.copy(gradientSpeed = v.coerceIn(0.3f, 2.0f)) }
                },
                valueRange = 0.3f..2.0f,
                accentColor = dynamicAccent
            )
        }
        if (config.gradientMode == LyricsGradientMode.AURORA_DRIFT) {
            Text(
                "Gradient spread: ${String.format(java.util.Locale.US, "%.1f×", config.gradientSpread)}",
                style = MaterialTheme.typography.labelLarge
            )
            DynamicAccentSlider(
                value = config.gradientSpread,
                onValueChange = { v ->
                    LyricsThemeStore.updateDebounced(context) { it.copy(gradientSpread = v.coerceIn(0.6f, 1.8f)) }
                },
                valueRange = 0.6f..1.8f,
                accentColor = dynamicAccent
            )
        }
        if (config.gradientMode == LyricsGradientMode.SPECULAR_PRISM ||
            config.wordHighlightStyle == LyricsWordHighlightStyle.CLEAN_WORD_FILL
        ) {
            Text(
                "Specular core shine: ${(config.specularIntensity * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge
            )
            DynamicAccentSlider(
                value = config.specularIntensity,
                onValueChange = { v ->
                    LyricsThemeStore.updateDebounced(context) { it.copy(specularIntensity = v.coerceIn(0f, 0.65f)) }
                },
                valueRange = 0f..0.65f,
                accentColor = dynamicAccent
            )
        }
        if (config.gradientMode == LyricsGradientMode.IRIDESCENT_FOIL) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Tilt-reactive metallic sheen", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Tilting your phone glides the reflection across lit letters (auto-pauses off-screen).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DynamicAccentSwitch(
                    checked = config.foilTiltReactive,
                    onCheckedChange = { checked ->
                        LyricsThemeStore.update(context) { it.copy(foilTiltReactive = checked) }
                    },
                    accentColor = dynamicAccent
                )
            }
        }

        // LyricGlow-inspired 2–5 Stop Advanced Gradient builder
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleAdvanced() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Advanced gradient (${config.customGradientStops.size}/5 stops)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Build a custom 2–5 colour gradient with full colour wheel control.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        painter = painterResource(
                            if (advancedExpanded) R.drawable.baseline_expand_more_24 else R.drawable.ic_baseline_keyboard_arrow_right_24
                        ),
                        contentDescription = null
                    )
                }

                // Live 2–5 stop OKLCH gradient bar preview
                val previewStops = remember(config.customGradientStops) {
                    com.deniscerri.ytdl.lyrics.theme.LyricsGradientEngine.buildEnrichedOklchStops(
                        config.customGradientStops.map { Color(it) },
                        oledLift = false,
                        subdivisionsPerSegment = 2,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brush.horizontalGradient(previewStops))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
                        .clickable { onToggleAdvanced() }
                )

                AnimatedVisibility(visible = advancedExpanded) {
                    val stops = config.customGradientStops.take(5).ifEmpty {
                        listOf(0xFFFFD166.toInt(), 0xFFFF6B9D.toInt())
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        stops.forEachIndexed { idx, stopArgb ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clip(CircleShape)
                                                .background(Color(stopArgb))
                                                .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                                        )
                                        Text(
                                            "Stop ${idx + 1}",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            LyricsThemeCatalog.hexColor(stopArgb),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (stops.size > 2) {
                                        IconButton(
                                            onClick = {
                                                HapticUtil.performToggle(context, view)
                                                LyricsThemeStore.update(context) { cur ->
                                                    val nextStops = cur.customGradientStops.toMutableList()
                                                    if (idx in nextStops.indices && nextStops.size > 2) {
                                                        nextStops.removeAt(idx)
                                                    }
                                                    cur.copy(
                                                        useAlbumArtColors = false,
                                                        useActiveGradient = true,
                                                        gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                                        customGradientStops = nextStops,
                                                    )
                                                }
                                            },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.baseline_close_24),
                                                contentDescription = "Remove stop ${idx + 1}",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }

                                ColorSwatchRow(
                                    swatches = LyricsThemeCatalog.COLOR_SWATCHES,
                                    selectedArgb = stopArgb,
                                    enabled = true,
                                    onSelect = { picked ->
                                        LyricsThemeStore.update(context) { cur ->
                                            val nextStops = cur.customGradientStops.toMutableList().apply {
                                                while (size <= idx) add(0xFFFF6B9D.toInt())
                                                set(idx, picked)
                                            }
                                            cur.copy(
                                                useAlbumArtColors = false,
                                                useActiveGradient = true,
                                                gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                                customGradientStops = nextStops,
                                            )
                                        }
                                    }
                                )

                                OutlinedButton(
                                    onClick = { onOpenColorPicker(ColorPickerTarget.GradientStop(idx)) },
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.baseline_color_lens_24),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Custom colour")
                                }
                            }
                        }

                        if (stops.size < 5) {
                            OutlinedButton(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    LyricsThemeStore.update(context) { cur ->
                                        val nextStops = cur.customGradientStops.toMutableList()
                                        if (nextStops.size < 5) {
                                            val lastColor = Color(nextStops.lastOrNull() ?: 0xFFFF6B9D.toInt())
                                            val added = com.deniscerri.ytdl.lyrics.theme.LyricsGradientEngine
                                                .shiftOklch(lastColor, deltaHueDeg = 48f, deltaL = 0.04f)
                                            val argb = android.graphics.Color.rgb(
                                                (added.red * 255f).roundToInt().coerceIn(0, 255),
                                                (added.green * 255f).roundToInt().coerceIn(0, 255),
                                                (added.blue * 255f).roundToInt().coerceIn(0, 255),
                                            )
                                            nextStops.add(argb)
                                        }
                                        cur.copy(
                                            useAlbumArtColors = false,
                                            useActiveGradient = true,
                                            gradientPresetId = LyricsThemeCatalog.CUSTOM_GRADIENT_ID,
                                            customGradientStops = nextStops,
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Add colour (${stops.size}/5)", fontWeight = FontWeight.SemiBold, color = dynamicAccent)
                            }
                        } else {
                            Text(
                                "Maximum of 5 colours reached.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                                        useAlbumArtColors = false,
                                        useActiveGradient = true,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlacementAndFontCard(
    config: LyricsThemeConfig,
    dynamicAccent: Color,
    currentAnchor: Float,
    onAnchorChange: ((Float) -> Unit)?,
    showFontMenu: Boolean,
    onShowFontMenuChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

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

        // Active vertical placement presets + fine slider (shared across Synced, Word, Karaoke, Focus & Cinema)
        if (onAnchorChange != null) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Vertical position", style = MaterialTheme.typography.labelLarge)
                Text(
                    text = "${(currentAnchor * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = dynamicAccent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            val verticalPresets = remember {
                listOf(
                    "Top" to 0.25f,
                    "Upper" to 0.38f,
                    "Center" to 0.50f,
                    "Lower" to 0.62f,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                verticalPresets.forEach { (label, presetVal) ->
                    val selected = kotlin.math.abs(currentAnchor - presetVal) < 0.045f
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                onAnchorChange(presetVal)
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) dynamicAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = BorderStroke(
                            1.5.dp,
                            if (selected) dynamicAccent else Color.Transparent
                        )
                    ) {
                        Box(
                            modifier = Modifier.padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) dynamicAccent else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
            DynamicAccentSlider(
                value = currentAnchor.coerceIn(0.20f, 0.72f),
                onValueChange = { onAnchorChange(it.coerceIn(0.20f, 0.72f)) },
                valueRange = 0.20f..0.72f,
                accentColor = dynamicAccent
            )
        }

        Spacer(Modifier.height(4.dp))
        Text("Font gallery (${LyricsThemeCatalog.FONTS.size} styles)", style = MaterialTheme.typography.labelLarge)
        val currentFont = LyricsThemeCatalog.FONTS.firstOrNull { it.id == config.fontId }
            ?: LyricsThemeCatalog.FONTS.first()
        val currentFontFamily = remember(currentFont.id, fontRev) {
            LyricsFontManager.resolveComposeFontFamily(context, currentFont.id, 500)
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable {
                    HapticUtil.performTabSelect(context, view)
                    onShowFontMenuChange(true)
                },
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        currentFont.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = currentFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        currentFont.sampleText,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = currentFontFamily,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), contentDescription = null)
            }
        }

        if (showFontMenu) {
            VisualFontGallerySheet(
                selectedFontId = config.fontId,
                dynamicAccent = dynamicAccent,
                onSelect = { fontId ->
                    HapticUtil.performTabSelect(context, view)
                    LyricsThemeStore.update(context) { it.copy(fontId = fontId) }
                    onShowFontMenuChange(false)
                },
                onDismiss = { onShowFontMenuChange(false) }
            )
        }

        Text(
            "Tap to browse live styled previews across Modern Sans, Serif, Display & Hindi/Devanagari fonts.",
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
    val view = LocalView.current

    val cardOffset = if (config.useActiveGradient) 1 else 0
    val totalCards = 5 + cardOffset
    LyricsSegmentedGroupCard(index = 2 + cardOffset, count = totalCards) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Size & spacing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = {
                    HapticUtil.performToggle(context, view)
                    LyricsThemeStore.resetTypographyAndSpacing(context)
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("Reset", style = MaterialTheme.typography.labelMedium, color = dynamicAccent)
            }
        }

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
            "Wrapped line height: ${String.format(java.util.Locale.US, "%.2f×", config.lineHeightFactor)}",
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

        // Dedicated Inter-Line Spacing control ("Spacing between two lines")
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Spacing between lines", style = MaterialTheme.typography.labelLarge)
            Text(
                "${config.interLineSpacingDp} dp",
                style = MaterialTheme.typography.labelMedium,
                color = dynamicAccent,
                fontWeight = FontWeight.SemiBold
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LyricsLineSpacingPreset.entries.forEach { preset ->
                val selected = kotlin.math.abs(config.interLineSpacingDp - preset.gapDp) <= 2
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            HapticUtil.performTabSelect(context, view)
                            LyricsThemeStore.update(context) { it.copy(interLineSpacingDp = preset.gapDp) }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) dynamicAccent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.5.dp, if (selected) dynamicAccent else Color.Transparent),
                ) {
                    Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) dynamicAccent else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
        DynamicAccentSlider(
            value = config.interLineSpacingDp.toFloat(),
            onValueChange = { v ->
                val snapped = ((v / 2f).roundToInt() * 2).coerceIn(8, 64)
                LyricsThemeStore.updateDebounced(context) { it.copy(interLineSpacingDp = snapped) }
            },
            valueRange = 8f..64f,
            accentColor = dynamicAccent
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Extra breathing on wrapped & bilingual lines", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    "Keeps main script + romanisation paired tightly while separating consecutive lyric blocks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DynamicAccentSwitch(
                checked = config.extraMultiLineBreathing,
                onCheckedChange = { checked ->
                    LyricsThemeStore.update(context) { it.copy(extraMultiLineBreathing = checked) }
                },
                accentColor = dynamicAccent
            )
        }

        Text("Sub-line / romanisation gap: ${config.bilingualSubLineGapDp} dp", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.bilingualSubLineGapDp.toFloat(),
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(bilingualSubLineGapDp = v.roundToInt().coerceIn(2, 14)) }
            },
            valueRange = 2f..14f,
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Word-by-word effect", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            TextButton(
                onClick = {
                    HapticUtil.performToggle(context, view)
                    LyricsThemeStore.resetAnimations(context)
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("Reset", style = MaterialTheme.typography.labelMedium, color = dynamicAccent)
            }
        }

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
        val sungFadePct = (config.sungWordFade * 100f).roundToInt().coerceIn(0, 100)
        Text(
            text = if (sungFadePct == 0) "Previous word fade: Off" else "Previous word fade: $sungFadePct%",
            style = MaterialTheme.typography.labelLarge
        )
        Text(
            text = "Dims already-sung words behind the active word; the full line lights up evenly when finished",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DynamicAccentSlider(
            value = config.sungWordFade,
            onValueChange = { v ->
                val snapped = ((v * 20f).roundToInt() / 20f).coerceIn(0f, 1f)
                LyricsThemeStore.updateDebounced(context) { it.copy(sungWordFade = snapped) }
            },
            valueRange = 0f..1f,
            accentColor = dynamicAccent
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VisualFontGallerySheet(
    selectedFontId: String,
    dynamicAccent: Color,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()
    val categories = remember {
        listOf("All") + LyricsThemeCatalog.FONTS.map { it.category }.distinct()
    }
    var activeCategory by remember { mutableStateOf("All") }
    val filteredFonts = remember(activeCategory) {
        if (activeCategory == "All") LyricsThemeCatalog.FONTS
        else LyricsThemeCatalog.FONTS.filter { it.category == activeCategory }
    }

    // Pre-fetch visible category fonts immediately on open so every preview swaps into its real typeface live
    LaunchedEffect(filteredFonts) {
        LyricsFontManager.prefetch(context, filteredFonts.map { it.id })
    }

    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Font gallery",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${filteredFonts.size} curated lyrics typefaces",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(categories, key = { it }) { cat ->
                    val selected = cat == activeCategory
                    FilterChip(
                        selected = selected,
                        onClick = { activeCategory = cat },
                        label = {
                            Text(
                                text = cat,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = dynamicAccent.copy(alpha = 0.22f),
                            selectedLabelColor = dynamicAccent,
                        )
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp)
            ) {
                items(filteredFonts, key = { it.id }) { fontOpt ->
                    val isSelected = fontOpt.id == selectedFontId
                    val isLoading = remember(fontOpt.id, fontRev) { LyricsFontManager.isLoading(fontOpt.id) }
                    val isFailed = remember(fontOpt.id, fontRev) { LyricsFontManager.isFailed(fontOpt.id) }
                    val family = remember(fontOpt.id, fontRev) {
                        LyricsFontManager.resolveComposeFontFamily(context, fontOpt.id, 500)
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                if (isFailed) {
                                    LyricsFontManager.retry(context, fontOpt.id)
                                }
                                onSelect(fontOpt.id)
                            },
                        shape = RoundedCornerShape(16.dp),
                        color = if (isSelected) {
                            dynamicAccent.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) dynamicAccent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = fontOpt.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontFamily = family,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isSelected) dynamicAccent else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = fontOpt.category,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = fontOpt.sampleText,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontFamily = family,
                                    fontSize = 17.sp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            when {
                                isLoading -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = dynamicAccent
                                    )
                                }
                                isFailed -> {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                                    ) {
                                        Text(
                                            text = "Offline",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                isSelected -> {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(dynamicAccent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_check),
                                            contentDescription = null,
                                            tint = Color.Black,
                                            modifier = Modifier.size(14.dp)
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
}
