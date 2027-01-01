package com.deniscerri.ytdl.ui.compose.settings

import android.os.Build
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.SingleChoiceDialog
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.ui.compose.settings.appearance.CustomizationStudioSection
import com.deniscerri.ytdl.ui.compose.settings.appearance.PaletteMakerSheet
import com.deniscerri.ytdl.ui.compose.settings.appearance.PaletteSwatch
import com.deniscerri.ytdl.ui.compose.settings.appearance.ScallopedButton
import com.deniscerri.ytdl.ui.compose.settings.appearance.ThemePreviewCard
import com.deniscerri.ytdl.ui.compose.theme.CustomPalette
import com.deniscerri.ytdl.ui.compose.theme.PaletteCatalog
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.theme.ThemeMode
import com.deniscerri.ytdl.ui.compose.theme.buildColorScheme
import com.deniscerri.ytdl.ui.compose.theme.resolveScheme
import com.deniscerri.ytdl.ui.compose.theme.toDusk
import com.deniscerri.ytdl.ui.compose.theme.toOled
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.ThemeUtil

@Composable
fun AppearanceSettingsScreen(
    onOpenIconPicker: (() -> Unit)? = null,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val isSystemDark = com.deniscerri.ytdl.ui.compose.theme.isOsInDarkMode(isSystemInDarkTheme())

    var showIconPicker by remember { mutableStateOf(false) }
    var showPaletteMaker by remember { mutableStateOf(false) }
    var editingCustomPalette by remember { mutableStateOf<CustomPalette?>(null) }
    var showFontDialog by remember { mutableStateOf(false) }

    val supported = remember { LocaleUtil.supportedLocales(context) }
    var currentLanguageSummary by remember {
        mutableStateOf(LocaleUtil.displayName(LocaleUtil.currentLocale(), supported))
    }
    var showLanguageDialog by remember { mutableStateOf(false) }

    val currentFont = prefs.getString("app_font", "system") ?: "system"

    val hideThumbnailsEntries = stringArrayResource(R.array.hide_thumbnail).toList()
    val hideThumbnailsValues = stringArrayResource(R.array.hide_thumbnail_values).toList()

    val modifyCardEntries = stringArrayResource(R.array.modify_download_card).toList()
    val modifyCardValues = stringArrayResource(R.array.modify_download_card_values).toList()

    var currentIconValue by remember {
        mutableStateOf(
            prefs.getString("ytdlnis_icon", "Default").orEmpty().ifBlank { "Default" }
        )
    }
    val selectedAppIcon = remember(currentIconValue) {
        ThemeUtil.availableIcons.firstOrNull { it.activityAlias.equals(currentIconValue, ignoreCase = true) }
            ?: ThemeUtil.AppIcon.Default
    }
    val currentIconSummary = stringResource(selectedAppIcon.nameResource)

    SettingsScreenColumn(modifier = modifier) {
        // Section: Theme
        SettingsCategory(title = stringResource(R.string.Theme))

        val themeModes = listOf(
            ThemeMode.SYSTEM to stringResource(R.string.system),
            ThemeMode.LIGHT to stringResource(R.string.light),
            ThemeMode.DUSK to stringResource(R.string.theme_dusk),
            ThemeMode.DARK to stringResource(R.string.dark),
            ThemeMode.OLED to stringResource(R.string.theme_oled),
        )

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        ) {
            items(themeModes) { (mode, label) ->
                val previewDark = when (mode) {
                    ThemeMode.LIGHT -> false
                    ThemeMode.SYSTEM -> isSystemDark
                    else -> true
                }
                val previewScheme = remember(mode, previewDark, config) {
                    resolveScheme(context, config.copy(mode = mode), previewDark)
                }
                ThemePreviewCard(
                    title = label,
                    mode = mode,
                    previewScheme = previewScheme,
                    selected = config.mode == mode,
                    onClick = {
                        ThemeController.update { it.copy(mode = mode) }
                    }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Section: Palette
        SettingsCategory(title = stringResource(R.string.palette))

        val swatchDark = when (config.mode) {
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> isSystemDark
            else -> true
        }

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        ) {
            items(PaletteCatalog.entries, key = { it.id }) { entry ->
                val scheme = remember(entry.id, swatchDark, config.mode, config.highContrast) {
                    val base = buildColorScheme(
                        seed = entry.seed,
                        dark = swatchDark,
                        variant = entry.variant,
                        contrast = if (config.highContrast) 1.0 else 0.0,
                    )
                    when (config.mode) {
                        ThemeMode.DUSK -> base.toDusk(0.0, 0.0)
                        ThemeMode.OLED -> base.toOled()
                        else -> base
                    }
                }
                val isSelected = !config.materialYou && config.paletteId == entry.id
                PaletteSwatch(
                    primaryColor = scheme.primary,
                    secondaryContainerColor = scheme.secondaryContainer,
                    tertiaryColor = scheme.tertiary,
                    surfaceColor = scheme.surface,
                    selected = isSelected,
                    label = stringResource(entry.nameRes),
                    onClick = {
                        ThemeController.update {
                            it.copy(paletteId = entry.id, customSeed = null, materialYou = false)
                        }
                    },
                )
            }

            items(config.customPalettes, key = { it.id }) { custom ->
                val customScheme = remember(custom, swatchDark, config.mode, config.highContrast) {
                    val base = buildColorScheme(
                        seed = custom.primarySeed,
                        dark = swatchDark,
                        variant = custom.variant,
                        contrast = if (config.highContrast) 1.0 else 0.0,
                        secondarySeed = custom.secondarySeed,
                        tertiarySeed = custom.tertiarySeed,
                    )
                    when (config.mode) {
                        ThemeMode.DUSK -> base.toDusk(0.0, 0.0)
                        ThemeMode.OLED -> base.toOled()
                        else -> base
                    }
                }
                val isSelected = !config.materialYou && config.paletteId == custom.id
                PaletteSwatch(
                    primaryColor = customScheme.primary,
                    secondaryContainerColor = customScheme.secondaryContainer,
                    tertiaryColor = customScheme.tertiary,
                    surfaceColor = customScheme.surface,
                    selected = isSelected,
                    label = custom.name,
                    onClick = {
                        ThemeController.selectCustomPalette(custom)
                    },
                    onLongClick = {
                        editingCustomPalette = custom
                        showPaletteMaker = true
                    },
                )
            }

            // Scalloped Button for "+ Make" custom palette
            item(key = "make_custom_palette") {
                ScallopedButton(
                    label = stringResource(R.string.palette_make),
                    onClick = {
                        editingCustomPalette = null
                        showPaletteMaker = true
                    },
                )
            }
        }

        val activeCustom = config.activeCustomPalette()
        if (activeCustom != null && !config.materialYou) {
            Spacer(Modifier.height(6.dp))
            SettingsGroup {
                SettingsPreference(
                    title = "${stringResource(R.string.palette_edit)}: ${activeCustom.name}",
                    summary = stringResource(R.string.palette_edit_summary),
                    iconRes = R.drawable.baseline_color_lens_24,
                    showChevron = true,
                    showDivider = false,
                    onClick = {
                        editingCustomPalette = activeCustom
                        showPaletteMaker = true
                    },
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Super Customization Studio (Quick Looks, Dock, Buttons & Back Arrow, Cards, Glass, Player Chrome)
        CustomizationStudioSection()

        Spacer(Modifier.height(8.dp))

        // Section: Color & type
        SettingsGroup(title = stringResource(R.string.color_and_type)) {
            // Material You switch (API 31+)
            SettingsSwitchPreference(
                title = stringResource(R.string.material_you),
                summary = stringResource(R.string.material_you_summary),
                key = "material_you",
                defaultValue = false,
                enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                iconRes = R.drawable.baseline_color_lens_24,
                onCheckedChange = { isChecked ->
                    ThemeController.update { it.copy(materialYou = isChecked) }
                    (context as? android.app.Activity)?.let { activity ->
                        ThemeUtil.updateTheme(activity)
                    }
                }
            )

            // Font
            SettingsPreference(
                title = stringResource(R.string.font),
                summary = if (currentFont == "space_grotesk") stringResource(R.string.font_space_grotesk) else stringResource(R.string.font_system),
                iconRes = R.drawable.baseline_format_size_24,
                showChevron = true,
                onClick = { showFontDialog = true }
            )

            // High contrast
            SettingsSwitchPreference(
                title = stringResource(R.string.high_contrast),
                summary = stringResource(R.string.pure_theme_summary),
                key = "high_contrast",
                defaultValue = false,
                showDivider = false,
                iconRes = R.drawable.ic_theme_circle,
                onCheckedChange = { isChecked ->
                    ThemeController.update { it.copy(highContrast = isChecked) }
                }
            )
        }

        Spacer(Modifier.height(8.dp))

        // Section: Motion & feel
        SettingsGroup(title = stringResource(R.string.motion_and_feel)) {
            SettingsSwitchPreference(
                title = stringResource(R.string.haptics_enabled),
                summary = stringResource(R.string.haptics_summary),
                key = "haptics_enabled",
                defaultValue = true,
                iconRes = R.drawable.ic_clock,
            )

            SettingsSwitchPreference(
                title = stringResource(R.string.smooth_motion),
                summary = stringResource(R.string.smooth_motion_summary),
                key = "smooth_motion",
                defaultValue = true,
                iconRes = R.drawable.ic_speed,
            )

            SettingsSwitchPreference(
                title = stringResource(R.string.reduce_motion),
                summary = stringResource(R.string.reduce_motion_summary),
                key = "reduce_motion",
                defaultValue = false,
                iconRes = R.drawable.baseline_loop_24,
                onCheckedChange = { isChecked ->
                    ThemeController.update { it.copy(reduceMotion = isChecked) }
                }
            )

            SettingsSwitchPreference(
                title = stringResource(R.string.glass_dock),
                summary = stringResource(R.string.glass_dock_summary),
                key = "glass_dock",
                defaultValue = false,
                iconRes = R.drawable.ic_lines,
            )

            SettingsSwitchPreference(
                title = stringResource(R.string.fullscreen_mode),
                summary = stringResource(R.string.fullscreen_mode_summary),
                key = "fullscreen_mode",
                defaultValue = false,
                iconRes = R.drawable.ic_aspect_ratio,
            )

            SettingsSwitchPreference(
                title = stringResource(R.string.compact_mode),
                summary = stringResource(R.string.compact_mode_summary),
                key = "compact_mode",
                defaultValue = false,
                showDivider = false,
                iconRes = R.drawable.ic_card,
                onCheckedChange = { isChecked ->
                    ThemeController.update { it.copy(compact = isChecked) }
                }
            )
        }

        Spacer(Modifier.height(8.dp))

        // Section: App icon
        SettingsGroup(title = stringResource(R.string.app_icon)) {
            SettingsPreference(
                title = stringResource(R.string.app_icon),
                summary = currentIconSummary,
                iconRes = R.drawable.ic_frame,
                showDivider = false,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AdaptiveAppIconPreview(
                            iconRes = selectedAppIcon.iconResource,
                            contentDescription = currentIconSummary,
                            size = 34.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                },
                onClick = {
                    if (onOpenIconPicker != null) onOpenIconPicker() else showIconPicker = true
                }
            )
        }

        Spacer(Modifier.height(8.dp))

        // Section: Layout
        SettingsGroup(title = stringResource(R.string.appearance)) {
            // Hide thumbnails
            SettingsMultiSelectListPreference(
                title = stringResource(R.string.hide_thumbnails),
                dialogTitle = stringResource(R.string.hide_thumbnails),
                key = "hide_thumbnails",
                defaultValue = emptySet(),
                entries = hideThumbnailsEntries,
                entryValues = hideThumbnailsValues,
                iconRes = R.drawable.baseline_hide_image_24,
            )

            // Modify download card
            SettingsMultiSelectListPreference(
                title = stringResource(R.string.modify_download_card),
                dialogTitle = stringResource(R.string.modify_download_card),
                key = "modify_download_card",
                defaultValue = modifyCardValues.toSet(),
                entries = modifyCardEntries,
                entryValues = modifyCardValues,
                iconRes = R.drawable.ic_card,
            )

            // Language (placed at bottom of Appearance group)
            SettingsPreference(
                title = stringResource(R.string.language),
                summary = currentLanguageSummary,
                iconRes = R.drawable.baseline_translate_24,
                showChevron = true,
                showDivider = false,
                onClick = {
                    if (LocaleUtil.systemPickerAvailable()) {
                        runCatching { context.startActivity(LocaleUtil.systemPickerIntent(context)) }
                    } else {
                        showLanguageDialog = true
                    }
                }
            )
        }

        // Reset
        ResetPreferencesPreference(
            onReset = {
                ThemeController.resetUiStyle()
                onReset()
            }
        )
    }

    if (showLanguageDialog) {
        val locales = supported
            .map { it to LocaleUtil.displayName(it, supported) }
            .sortedBy { it.second.lowercase() }
        val names = listOf(stringResource(R.string.system)) + locales.map { it.second }
        val current = LocaleUtil.currentLocale().toLanguageTag()
        val checkedIndex = if (!LocaleUtil.isOverridden()) 0
        else locales.indexOfFirst { it.first.toLanguageTag() == current }.let { if (it >= 0) it + 1 else 0 }

        SingleChoiceDialog(
            title = stringResource(R.string.language),
            options = names,
            selectedIndex = checkedIndex,
            onSelect = { which ->
                LocaleUtil.setAppLocale(if (which == 0) null else locales[which - 1].first)
                currentLanguageSummary = LocaleUtil.displayName(LocaleUtil.currentLocale(), supported)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showFontDialog) {
        val fontOptions = listOf(
            stringResource(R.string.font_system),
            stringResource(R.string.font_space_grotesk)
        )
        val selectedIdx = if (currentFont == "space_grotesk") 1 else 0
        SingleChoiceDialog(
            title = stringResource(R.string.font),
            options = fontOptions,
            selectedIndex = selectedIdx,
            onSelect = { which ->
                val chosen = if (which == 1) "space_grotesk" else "system"
                prefs.edit().putString("app_font", chosen).apply()
                showFontDialog = false
            },
            onDismiss = { showFontDialog = false }
        )
    }

    if (showPaletteMaker) {
        PaletteMakerSheet(
            editing = editingCustomPalette,
            initialMode = config.mode,
            onSave = { palette ->
                ThemeController.upsertCustomPalette(palette, applyImmediately = true)
            },
            onDelete = { id ->
                ThemeController.deleteCustomPalette(id)
            },
            onDismiss = {
                showPaletteMaker = false
                editingCustomPalette = null
            },
        )
    }

    if (showIconPicker) {
        AppIconPickerDialog(
            currentIcon = selectedAppIcon.activityAlias,
            onSelectIcon = { appIcon ->
                prefs.edit().putString("ytdlnis_icon", appIcon.activityAlias).apply()
                currentIconValue = appIcon.activityAlias
                val theme = prefs.getString("ytdlnis_theme", "System") ?: "System"
                (context as? android.app.Activity)?.let { activity ->
                    ThemeUtil.updateAppIcon(activity, theme, appIcon.activityAlias)
                }
                Toast.makeText(context, context.getString(appIcon.nameResource), Toast.LENGTH_SHORT).show()
                showIconPicker = false
            },
            onDismiss = { showIconPicker = false }
        )
    }
}

/**
 * Renders Android `<adaptive-icon>` mipmap drawables safely inside Jetpack Compose.
 * Compose's `painterResource` throws on `<adaptive-icon>` XML resources, so we rasterize the
 * platform `Drawable` into an `ImageBitmap` and clip it into a circular launcher badge matching
 * the classic `app_icon_item.xml` (`CircleImageView`) design.
 */
@Composable
fun AdaptiveAppIconPreview(
    @DrawableRes iconRes: Int,
    contentDescription: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = remember(size, density) { with(density) { size.roundToPx().coerceAtLeast(48) } }
    val bitmap = remember(iconRes, sizePx) {
        runCatching {
            ContextCompat.getDrawable(context, iconRes)
                ?.toBitmap(width = sizePx, height = sizePx)
                ?.asImageBitmap()
        }.getOrNull()
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(size * 0.72f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppIconPickerDialog(
    currentIcon: String,
    onSelectIcon: (ThemeUtil.AppIcon) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    YtdlBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.app_icon),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(ThemeUtil.availableIcons, key = { it.activityAlias }) { icon ->
                    val isSelected = icon.activityAlias.equals(currentIcon, ignoreCase = true)
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .clickable {
                                HapticUtil.performTabSelect(context, view)
                                onSelectIcon(icon)
                            },
                        shape = RoundedCornerShape(20.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = if (isSelected) {
                            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        } else {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        },
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
                        ) {
                            Box(contentAlignment = Alignment.BottomEnd) {
                                AdaptiveAppIconPreview(
                                    iconRes = icon.iconResource,
                                    contentDescription = stringResource(icon.nameResource),
                                    size = 56.dp,
                                )
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_check),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(icon.nameResource),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
