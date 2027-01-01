package com.deniscerri.ytdl.ui.compose.settings.appearance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.seekbar.SeekbarScope
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.ui.compose.components.StyledBackIcon
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.settings.SettingsCategory
import com.deniscerri.ytdl.ui.compose.settings.SettingsGroup
import com.deniscerri.ytdl.ui.compose.settings.SettingsPreference
import com.deniscerri.ytdl.ui.compose.shell.MainBottomBar
import com.deniscerri.ytdl.ui.compose.shell.ShellNavTab
import com.deniscerri.ytdl.ui.compose.theme.AppLookPreset
import com.deniscerri.ytdl.ui.compose.theme.AudioArtworkShape
import com.deniscerri.ytdl.ui.compose.theme.AudioBackdropStyle
import com.deniscerri.ytdl.ui.compose.theme.BackArrowStyle
import com.deniscerri.ytdl.ui.compose.theme.ButtonShapeStyle
import com.deniscerri.ytdl.ui.compose.theme.ButtonSurfaceStyle
import com.deniscerri.ytdl.ui.compose.theme.CardSurfaceStyle
import com.deniscerri.ytdl.ui.compose.theme.CornerRoundness
import com.deniscerri.ytdl.ui.compose.theme.DockIndicatorStyle
import com.deniscerri.ytdl.ui.compose.theme.DockLabelMode
import com.deniscerri.ytdl.ui.compose.theme.DockSize
import com.deniscerri.ytdl.ui.compose.theme.DockStyle
import com.deniscerri.ytdl.ui.compose.theme.IconThemeStyle
import com.deniscerri.ytdl.ui.compose.theme.MiniPlayerStyle
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.theme.TopHeaderStyle
import com.deniscerri.ytdl.ui.play.SeekbarStyleDialogFragment
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.roundToInt

/**
 * Interactive Super Customization Studio embedded cleanly inside Appearance Settings.
 * Updates Dock, Back/Action Buttons, Headers, Icons, Card Surfaces, Glass Intensity,
 * and Player Chrome live with zero Activity restarts.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CustomizationStudioSection() {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val config by ThemeController.config.collectAsStateWithLifecycle()
    val uiStyle = config.uiStyle

    var previewSelectedTabId by remember { mutableIntStateOf(1) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importInput by remember { mutableStateOf("") }

    val previewTabs = remember {
        listOf(
            ShellNavTab(1, R.string.home, R.drawable.ic_home),
            ShellNavTab(2, R.string.downloads, R.drawable.ic_downloads),
            ShellNavTab(3, R.string.play, R.drawable.ic_lyrics_play),
            ShellNavTab(4, R.string.more, R.drawable.ic_more),
        )
    }

    // ── 1. One-Tap Curated Looks ─────────────────────────────────────────────
    SettingsCategory(title = "Customization Studio · Quick Looks")

    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(AppLookPreset.entries, key = { it.id }) { preset ->
            val isActive = uiStyle == preset.uiStyle &&
                (preset.preferredThemeMode == null || config.mode == preset.preferredThemeMode)
            val cardBg by animateColorAsState(
                targetValue = if (isActive) cs.primaryContainer else cs.surfaceContainerHigh,
                animationSpec = tween(160),
                label = "look_preset_bg",
            )
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cardBg,
                border = BorderStroke(
                    width = if (isActive) 1.6.dp else 1.dp,
                    color = if (isActive) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                ),
                modifier = Modifier
                    .width(154.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        ThemeController.applyLookPreset(preset)
                    },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = preset.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = if (isActive) cs.onPrimaryContainer else cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isActive) {
                            Icon(
                                painter = painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = preset.subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = if (isActive) cs.onPrimaryContainer.copy(alpha = 0.82f) else cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(10.dp))

    // ── 2. Navigation Dock Studio ────────────────────────────────────────────
    SettingsCategory(title = "Navigation Dock Studio")

    // Live interactive Dock preview stage
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLowest,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Live Dock Preview · Tap tabs to test",
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            MainBottomBar(
                tabs = previewTabs,
                selectedId = previewSelectedTabId,
                onSelect = { previewSelectedTabId = it },
                onReselect = { previewSelectedTabId = it },
                visible = true,
                uiStyleOverride = uiStyle,
                modifier = if (uiStyle.dockStyle == DockStyle.CLASSIC_EDGE_TO_EDGE) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier
                },
            )
        }
    }

    Spacer(Modifier.height(8.dp))

    StudioChipGroupCard(
        title = "Dock Style",
        entries = DockStyle.entries,
        selected = uiStyle.dockStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { cur ->
                val adjustedLabel = when {
                    chosen == DockStyle.CLEAN_FROSTED_ICON_PILL -> DockLabelMode.HIDDEN
                    chosen == DockStyle.MINIMAL_DOT -> DockLabelMode.HIDDEN
                    chosen == DockStyle.CLASSIC_EDGE_TO_EDGE && cur.dockLabelMode == DockLabelMode.ACTIVE_ONLY -> DockLabelMode.ALWAYS
                    else -> cur.dockLabelMode
                }
                val adjustedIndicator = when (chosen) {
                    DockStyle.CLEAN_FROSTED_ICON_PILL -> DockIndicatorStyle.ICON_FILL_ONLY
                    DockStyle.MINIMAL_DOT -> DockIndicatorStyle.UNDERLINE_GLOW
                    DockStyle.M3E_PILL -> DockIndicatorStyle.M3E_MORPH_BADGE
                    else -> cur.dockIndicatorStyle
                }
                cur.copy(
                    dockStyle = chosen,
                    dockLabelMode = adjustedLabel,
                    dockIndicatorStyle = adjustedIndicator,
                )
            }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Dock Labels",
        entries = DockLabelMode.entries,
        selected = uiStyle.dockLabelMode,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(dockLabelMode = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioChipGroupCard(
        title = "Active Tab Indicator",
        entries = DockIndicatorStyle.entries,
        selected = uiStyle.dockIndicatorStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(dockIndicatorStyle = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Dock Height & Icon Size",
        entries = DockSize.entries,
        selected = uiStyle.dockSize,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(dockSize = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    Surface(
        shape = RoundedCornerShape(uiStyle.cornerRoundness.standaloneDp.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    HapticUtil.performTabSelect(context, view)
                    ThemeController.updateUiStyle { it.copy(dockAutoHideOnScroll = !it.dockAutoHideOnScroll) }
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Auto-Hide Dock on Scroll",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                Text(
                    text = if (uiStyle.dockAutoHideOnScroll) {
                        "Smoothly collapses while scrolling down"
                    } else {
                        "Always pinned and visible at the bottom"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            YtdlSwitch(
                checked = uiStyle.dockAutoHideOnScroll,
                onCheckedChange = { enabled ->
                    ThemeController.updateUiStyle { it.copy(dockAutoHideOnScroll = enabled) }
                },
            )
        }
    }

    Spacer(Modifier.height(12.dp))

    // ── 3. Back & Top Action Buttons Studio ──────────────────────────────────
    SettingsCategory(title = "Buttons, Back Arrow & Header")

    // Live interactive button + back arrow preview
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLowest,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidGlassIconButton(
                onClick = {},
                size = 42.dp,
                glowColor = cs.primary,
                ambientHalo = true,
                uiStyleOverride = uiStyle,
            ) {
                StyledBackIcon(
                    contentDescription = "Back preview",
                    tint = cs.primary,
                    modifier = Modifier.size(20.dp),
                    uiStyleOverride = uiStyle,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live Header Preview",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = "${uiStyle.buttonSurface.label} · ${uiStyle.buttonShape.label} · ${uiStyle.backArrowStyle.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LiquidGlassIconButton(
                onClick = {},
                size = 40.dp,
                glowColor = cs.primary,
                uiStyleOverride = uiStyle,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_search),
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            LiquidGlassIconButton(
                onClick = {},
                size = 40.dp,
                glowColor = cs.primary,
                uiStyleOverride = uiStyle,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))

    StudioChipGroupCard(
        title = "Button Surface",
        entries = ButtonSurfaceStyle.entries,
        selected = uiStyle.buttonSurface,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(buttonSurface = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioChipGroupCard(
        title = "Button Shape",
        entries = ButtonShapeStyle.entries,
        selected = uiStyle.buttonShape,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(buttonShape = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    // Back Arrow selector with live vector preview inside each chip
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Back Button Arrow",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            val arrowListState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    state = arrowListState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(end = 10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(BackArrowStyle.entries, key = { it.id }) { arrow ->
                        val selected = uiStyle.backArrowStyle == arrow
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.4f),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    HapticUtil.performTabSelect(context, view)
                                    ThemeController.updateUiStyle { it.copy(backArrowStyle = arrow) }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    painter = painterResource(arrow.iconRes),
                                    contentDescription = arrow.label,
                                    tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = arrow.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                if (arrowListState.canScrollBackward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(20.dp)
                            .height(36.dp)
                            .background(Brush.horizontalGradient(listOf(cs.surfaceContainer, Color.Transparent)))
                    )
                }
                if (arrowListState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(24.dp)
                            .height(36.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, cs.surfaceContainer)))
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Top Header Bar",
        entries = TopHeaderStyle.entries,
        selected = uiStyle.topHeaderStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(topHeaderStyle = chosen) }
        },
    )

    Spacer(Modifier.height(12.dp))

    // ── 4. Icons, Cards & Glass Surfaces ─────────────────────────────────────
    SettingsCategory(title = "Icons, Cards & Glass Surfaces")

    StudioChipGroupCard(
        title = "Icon Style",
        entries = IconThemeStyle.entries,
        selected = uiStyle.iconTheme,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(iconTheme = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Card Surface Style",
        entries = CardSurfaceStyle.entries,
        selected = uiStyle.cardSurfaceStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(cardSurfaceStyle = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Corner Roundness",
        entries = CornerRoundness.entries,
        selected = uiStyle.cornerRoundness,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(cornerRoundness = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    // Glass & Glow Intensity slider
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Glass & Glow Intensity",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                Surface(
                    shape = CircleShape,
                    color = cs.primaryContainer,
                ) {
                    Text(
                        text = "${(uiStyle.clampedGlassIntensity * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
            val glassSliderState = rememberSliderState(
                value = uiStyle.clampedGlassIntensity,
                trackRange = 0f..1f,
            )
            LaunchedEffect(uiStyle.clampedGlassIntensity) {
                if (kotlin.math.abs(glassSliderState.value - uiStyle.clampedGlassIntensity) > 0.01f) {
                    glassSliderState.value = uiStyle.clampedGlassIntensity
                }
            }
            Slider(
                state = glassSliderState,
                onValueChange = { v ->
                    glassSliderState.value = v
                    ThemeController.updateUiStyle { it.copy(glassIntensity = v.coerceIn(0f, 1f)) }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    Spacer(Modifier.height(12.dp))

    // ── 5. Player & Mini-Player Personalization ──────────────────────────────
    SettingsCategory(title = "Player & Mini-Player Chrome")

    StudioSegmentedRowCard(
        title = "Audio Player Backdrop",
        entries = AudioBackdropStyle.entries,
        selected = uiStyle.audioBackdropStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(audioBackdropStyle = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Audio Artwork Shape",
        entries = AudioArtworkShape.entries,
        selected = uiStyle.audioArtworkShape,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(audioArtworkShape = chosen) }
        },
    )

    Spacer(Modifier.height(6.dp))

    StudioSegmentedRowCard(
        title = "Mini-Player Style",
        entries = MiniPlayerStyle.entries,
        selected = uiStyle.miniPlayerStyle,
        labelOf = { it.label },
        onSelect = { chosen ->
            HapticUtil.performTabSelect(context, view)
            ThemeController.updateUiStyle { it.copy(miniPlayerStyle = chosen) }
        },
    )

    Spacer(Modifier.height(8.dp))

    // ── 6. Seekbar Shortcut + Theme Preset Export / Import / Reset ───────────
    SettingsGroup(title = "Studio Tools & Presets") {
        SettingsPreference(
            title = "Seekbar Style & Color Studio",
            summary = "Customize Audio & Video seekbar animations, playhead shapes & colors",
            iconRes = R.drawable.ic_tune,
            showChevron = true,
            onClick = {
                val act = context as? FragmentActivity
                if (act != null) {
                    SeekbarStyleDialogFragment.showSafely(
                        fragmentManager = act.supportFragmentManager,
                        initialScope = SeekbarScope.VIDEO,
                    )
                }
            },
        )
        SettingsPreference(
            title = "Copy Theme & Studio Preset",
            summary = "Copy your palette, dock, buttons, and layout settings as shareable JSON",
            iconRes = R.drawable.ic_copy_rounded,
            onClick = {
                val json = ThemeController.exportThemeCode()
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("YTDLnis Theme Preset", json))
                Toast.makeText(context, "Theme preset copied to clipboard", Toast.LENGTH_SHORT).show()
            },
        )
        SettingsPreference(
            title = "Import Theme Preset",
            summary = "Paste a JSON preset code to apply a complete look instantly",
            iconRes = R.drawable.ic_downloads,
            onClick = {
                importInput = ""
                showImportDialog = true
            },
        )
        SettingsPreference(
            title = "Reset Studio Layout",
            summary = "Restore default Liquid Glass dock, buttons, icons, and player chrome",
            iconRes = R.drawable.ic_refresh_rounded,
            showDivider = false,
            onClick = {
                ThemeController.resetUiStyle()
                Toast.makeText(context, "Customization Studio reset to defaults", Toast.LENGTH_SHORT).show()
            },
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Import Theme Preset") },
            text = {
                OutlinedTextField(
                    value = importInput,
                    onValueChange = { importInput = it },
                    label = { Text("Theme JSON code") },
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ok = ThemeController.importThemeCode(importInput)
                        showImportDialog = false
                        Toast.makeText(
                            context,
                            if (ok) "Theme preset applied" else "Invalid theme preset code",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun <T> StudioChipGroupCard(
    title: String,
    entries: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            val chipListState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    state = chipListState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(end = 10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(entries) { item ->
                        val isSelected = item == selected
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) cs.primaryContainer else cs.surfaceContainerHigh,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) cs.primary else cs.outlineVariant.copy(alpha = 0.4f),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelect(item) },
                        ) {
                            Text(
                                text = labelOf(item),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) cs.onPrimaryContainer else cs.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                if (chipListState.canScrollBackward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(20.dp)
                            .height(36.dp)
                            .background(Brush.horizontalGradient(listOf(cs.surfaceContainer, Color.Transparent)))
                    )
                }
                if (chipListState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(24.dp)
                            .height(36.dp)
                            .background(Brush.horizontalGradient(listOf(Color.Transparent, cs.surfaceContainer)))
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> StudioSegmentedRowCard(
    title: String,
    entries: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                entries.forEachIndexed { idx, item ->
                    val isSelected = item == selected
                    ToggleButton(
                        checked = isSelected,
                        onCheckedChange = { if (!isSelected) onSelect(item) },
                        modifier = Modifier.weight(1f),
                        shapes = when (idx) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(
                            text = labelOf(item),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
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
