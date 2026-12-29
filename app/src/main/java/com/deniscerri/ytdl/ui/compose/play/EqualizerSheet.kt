package com.deniscerri.ytdl.ui.compose.play

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.audio.BiquadCoeffs
import com.deniscerri.ytdl.playback.audio.EqualizerDefaults
import com.deniscerri.ytdl.playback.audio.EqualizerPreset
import com.deniscerri.ytdl.playback.audio.EqualizerState
import com.deniscerri.ytdl.playback.audio.EqualizerStore
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.HapticUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Material 3 Expressive 10-band Equalizer & DSP sheet shared across Audio Player,
 * Video Player settings, and Private Vault Video Player (with strict Vault privacy isolation).
 */
@Composable
fun EqualizerSheetContent(
    isVaultSession: Boolean = false,
    onVaultEqToggled: ((Boolean) -> Unit)? = null,
    onUserInteraction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    EqualizerStore.init(context)

    val eqState by EqualizerStore.state.collectAsStateWithLifecycle()
    val vaultEqOn by EqualizerStore.vaultEqEnabled.collectAsStateWithLifecycle()
    val effectiveActive = if (isVaultSession) vaultEqOn && eqState.enabled else eqState.enabled
    val contentAlpha by animateFloatAsState(
        targetValue = if (effectiveActive) 1f else 0.52f,
        animationSpec = tween(180),
        label = "eq_content_alpha",
    )

    var showSaveDialog by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var pendingDeletePreset by remember { mutableStateOf<EqualizerPreset?>(null) }

    val systemEqIntent = remember(isVaultSession) {
        if (isVaultSession) null
        else Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, PlaybackController.audioSessionId.value)
        }.takeIf { it.resolveActivity(context.packageManager) != null }
    }

    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ── 1. Header ────────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (effectiveActive) cs.primaryContainer else cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_equalizer),
                    contentDescription = null,
                    tint = if (effectiveActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Equalizer",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                )
                Text(
                    text = when {
                        isVaultSession && !vaultEqOn -> "Disabled in Private Vault"
                        !eqState.enabled -> "Off · 10-band in-app DSP"
                        else -> "${eqState.activePresetName()} · 10-band DSP"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FilledTonalIconButton(
                onClick = {
                    onUserInteraction?.invoke()
                    HapticUtil.performTabSelect(context, view)
                    EqualizerStore.resetToFlat()
                },
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                ),
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh_rounded),
                    contentDescription = "Reset to Flat",
                    modifier = Modifier.size(18.dp),
                )
            }
            YtdlSwitch(
                checked = if (isVaultSession) effectiveActive else eqState.enabled,
                onCheckedChange = { checked ->
                    onUserInteraction?.invoke()
                    HapticUtil.performTabSelect(context, view)
                    if (isVaultSession) {
                        onVaultEqToggled?.invoke(checked)
                        EqualizerStore.setVaultEqEnabledInMemory(checked)
                        if (checked && !eqState.enabled) {
                            EqualizerStore.setEnabled(true)
                        }
                    } else {
                        EqualizerStore.setEnabled(checked)
                    }
                },
            )
        }

        // ── 2. Presets Strip ────────────────────────────────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 4.dp),
            ) {
                items(eqState.allPresets(), key = { it.id }) { preset ->
                    val selected = eqState.presetId == preset.id && effectiveActive
                    val chipBg by animateColorAsState(
                        targetValue = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
                        animationSpec = tween(150),
                        label = "eq_preset_bg",
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = chipBg,
                        border = BorderStroke(
                            width = if (selected) 1.4.dp else 1.dp,
                            color = if (selected) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onUserInteraction?.invoke()
                                HapticUtil.performTabSelect(context, view)
                                EqualizerStore.selectPreset(preset.id)
                                if (isVaultSession && !vaultEqOn) {
                                    onVaultEqToggled?.invoke(true)
                                    EqualizerStore.setVaultEqEnabledInMemory(true)
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = 12.dp,
                                end = if (preset.isCustom) 8.dp else 12.dp,
                                top = 8.dp,
                                bottom = 8.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (preset.isCustom) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_close_24),
                                    contentDescription = "Delete preset",
                                    tint = if (selected) cs.onPrimaryContainer.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            onUserInteraction?.invoke()
                                            pendingDeletePreset = preset
                                        },
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cs.secondaryContainer,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable {
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        presetNameInput = ""
                        showSaveDialog = true
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_save_24),
                        contentDescription = null,
                        tint = cs.onSecondaryContainer,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Save",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSecondaryContainer,
                    )
                }
            }
        }

        // ── 3. Live Frequency Response Curve ────────────────────────────────
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = cs.surfaceContainerHigh,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Frequency Response",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = "Double-tap any band to reset",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant.copy(alpha = 0.78f),
                    )
                }
                FrequencyResponseGraph(
                    state = eqState,
                    lineColor = cs.primary,
                    gridColor = cs.outlineVariant.copy(alpha = 0.45f),
                    zeroLineColor = cs.outline.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp),
                )
            }
        }

        // ── 4. 10-Band Vertical Slider Deck ─────────────────────────────────
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = cs.surfaceContainerHigh,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (bandIdx in 0 until EqualizerDefaults.BAND_COUNT) {
                    val gain = eqState.bandGainsDb.getOrNull(bandIdx) ?: 0f
                    VerticalEqBandColumn(
                        label = EqualizerDefaults.BAND_LABELS[bandIdx],
                        gainDb = gain,
                        accentColor = cs.primary,
                        trackColor = cs.surfaceContainerHighest,
                        textColor = cs.onSurface,
                        mutedColor = cs.onSurfaceVariant,
                        onGainChanged = { newGain ->
                            onUserInteraction?.invoke()
                            if (abs(newGain) < 0.01f && abs(gain) >= 0.4f) {
                                HapticUtil.performTabSelect(context, view)
                            }
                            if (!eqState.enabled) EqualizerStore.setEnabled(true)
                            if (isVaultSession && !vaultEqOn) {
                                onVaultEqToggled?.invoke(true)
                                EqualizerStore.setVaultEqEnabledInMemory(true)
                            }
                            EqualizerStore.setBandGain(bandIdx, newGain)
                        },
                        onResetBand = {
                            onUserInteraction?.invoke()
                            HapticUtil.performTabSelect(context, view)
                            EqualizerStore.setBandGain(bandIdx, 0f)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ── 5. Preamp, Bass/Treble Shelves, Balance & Limiter ───────────────
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = cs.surfaceContainerHigh,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .alpha(contentAlpha),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EqLabeledSlider(
                    title = "Preamp",
                    valueText = formatDb(eqState.preampDb),
                    value = eqState.preampDb,
                    valueRange = EqualizerDefaults.MIN_GAIN_DB..EqualizerDefaults.MAX_GAIN_DB,
                    onReset = {
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        EqualizerStore.setPreamp(0f)
                    },
                    onValueChange = {
                        onUserInteraction?.invoke()
                        EqualizerStore.setPreamp(it)
                    },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    EqLabeledSlider(
                        title = "Bass Boost",
                        valueText = "+${formatPlainDb(eqState.bassBoostDb)}",
                        value = eqState.bassBoostDb,
                        valueRange = 0f..EqualizerDefaults.MAX_SHELF_DB,
                        onReset = {
                            onUserInteraction?.invoke()
                            EqualizerStore.setBassBoost(0f)
                        },
                        onValueChange = {
                            onUserInteraction?.invoke()
                            if (!eqState.enabled && it > 0f) EqualizerStore.setEnabled(true)
                            EqualizerStore.setBassBoost(it)
                        },
                        modifier = Modifier.weight(1f),
                    )
                    EqLabeledSlider(
                        title = "Treble Boost",
                        valueText = "+${formatPlainDb(eqState.trebleBoostDb)}",
                        value = eqState.trebleBoostDb,
                        valueRange = 0f..EqualizerDefaults.MAX_SHELF_DB,
                        onReset = {
                            onUserInteraction?.invoke()
                            EqualizerStore.setTrebleBoost(0f)
                        },
                        onValueChange = {
                            onUserInteraction?.invoke()
                            if (!eqState.enabled && it > 0f) EqualizerStore.setEnabled(true)
                            EqualizerStore.setTrebleBoost(it)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                EqLabeledSlider(
                    title = "Stereo Balance",
                    valueText = formatBalance(eqState.balance),
                    value = eqState.balance,
                    valueRange = -1f..1f,
                    onReset = {
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        EqualizerStore.setBalance(0f)
                    },
                    onValueChange = {
                        onUserInteraction?.invoke()
                        EqualizerStore.setBalance(it)
                    },
                )

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Soft-Clip Limiter",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Prevents distortion when boosting bass or gain",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    YtdlSwitch(
                        checked = eqState.limiterEnabled,
                        onCheckedChange = {
                            onUserInteraction?.invoke()
                            HapticUtil.performTabSelect(context, view)
                            EqualizerStore.setLimiterEnabled(it)
                        },
                    )
                }

                if (!isVaultSession) {
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Apply to Video Player",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "Use this equalizer for both Audio and Video playback",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        YtdlSwitch(
                            checked = eqState.applyToVideo,
                            onCheckedChange = {
                                onUserInteraction?.invoke()
                                HapticUtil.performTabSelect(context, view)
                                EqualizerStore.setApplyToVideo(it)
                            },
                        )
                    }
                }
            }
        }

        // ── 6. Optional System / Hardware DAC Audio Panel (Non-Vault only) ──
        if (systemEqIntent != null) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cs.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        runCatching { context.startActivity(systemEqIntent) }
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tune),
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "System Audio Effects",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Open device / hardware DAC sound panel",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Custom Preset") },
            text = {
                OutlinedTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it.take(36) },
                    singleLine = true,
                    label = { Text("Preset name") },
                    placeholder = { Text("e.g. IEM Warm, Night Bass") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = presetNameInput.trim().isNotEmpty(),
                    onClick = {
                        EqualizerStore.saveCustomPreset(presetNameInput)
                        showSaveDialog = false
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    pendingDeletePreset?.let { preset ->
        AlertDialog(
            onDismissRequest = { pendingDeletePreset = null },
            title = { Text("Delete preset?") },
            text = { Text("Remove \"${preset.name}\" from your saved equalizer presets?") },
            confirmButton = {
                Button(
                    onClick = {
                        EqualizerStore.deleteCustomPreset(preset.id)
                        pendingDeletePreset = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePreset = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun FrequencyResponseGraph(
    state: EqualizerState,
    lineColor: Color,
    gridColor: Color,
    zeroLineColor: Color,
    modifier: Modifier = Modifier,
) {
    val curveDb = remember(
        state.bandGainsDb,
        state.preampDb,
        state.bassBoostDb,
        state.trebleBoostDb,
    ) {
        val sampleCount = 64
        val minLog = ln(20.0)
        val maxLog = ln(20_000.0)
        FloatArray(sampleCount) { i ->
            val t = i.toDouble() / (sampleCount - 1).toDouble()
            val freq = kotlin.math.exp(minLog + t * (maxLog - minLog))
            BiquadCoeffs.totalResponseDb(state, freq).toFloat().coerceIn(-15f, 15f)
        }
    }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val padTop = 6.dp.toPx()
        val padBottom = 6.dp.toPx()
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)
        val zeroY = padTop + usableH * 0.5f

        fun dbToY(db: Float): Float {
            val norm = ((15f - db.coerceIn(-15f, 15f)) / 30f)
            return padTop + norm * usableH
        }

        // Gridlines: +12, +6, 0, -6, -12 dB
        listOf(12f, 6f, -6f, -12f).forEach { db ->
            val y = dbToY(db)
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
        }
        drawLine(zeroLineColor, Offset(0f, zeroY), Offset(w, zeroY), strokeWidth = 1.2.dp.toPx())

        // Vertical octave guide ticks
        val minLog = ln(20.0)
        val maxLog = ln(20_000.0)
        EqualizerDefaults.BAND_FREQUENCIES_HZ.forEach { hz ->
            val x = (((ln(hz.toDouble()) - minLog) / (maxLog - minLog)) * w).toFloat()
            drawLine(gridColor.copy(alpha = 0.55f), Offset(x, padTop), Offset(x, h - padBottom), strokeWidth = 0.8.dp.toPx())
        }

        val strokePath = Path()
        val fillPath = Path()
        for (i in curveDb.indices) {
            val x = (i.toFloat() / (curveDb.size - 1).toFloat()) * w
            val y = dbToY(curveDb[i])
            if (i == 0) {
                strokePath.moveTo(x, y)
                fillPath.moveTo(x, zeroY)
                fillPath.lineTo(x, y)
            } else {
                strokePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, zeroY)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    lineColor.copy(alpha = 0.28f),
                    lineColor.copy(alpha = 0.04f),
                    lineColor.copy(alpha = 0.22f),
                ),
            ),
        )
        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun VerticalEqBandColumn(
    label: String,
    gainDb: Float,
    accentColor: Color,
    trackColor: Color,
    textColor: Color,
    mutedColor: Color,
    onGainChanged: (Float) -> Unit,
    onResetBand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnGainChanged by rememberUpdatedState(onGainChanged)
    val latestOnReset by rememberUpdatedState(onResetBand)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = formatCompactDb(gainDb),
            fontSize = 9.5.sp,
            fontWeight = if (abs(gainDb) >= 0.1f) FontWeight.Bold else FontWeight.Medium,
            color = if (abs(gainDb) >= 0.1f) accentColor else mutedColor,
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { latestOnReset() },
                        onTap = { offset ->
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            val frac = (1f - (offset.y / h)).coerceIn(0f, 1f)
                            val db = EqualizerDefaults.MIN_GAIN_DB +
                                frac * (EqualizerDefaults.MAX_GAIN_DB - EqualizerDefaults.MIN_GAIN_DB)
                            latestOnGainChanged(db)
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val frac = (1f - (change.position.y / h)).coerceIn(0f, 1f)
                        val db = EqualizerDefaults.MIN_GAIN_DB +
                            frac * (EqualizerDefaults.MAX_GAIN_DB - EqualizerDefaults.MIN_GAIN_DB)
                        latestOnGainChanged(db)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .width(22.dp)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp),
            ) {
                val trackW = 5.dp.toPx()
                val cx = size.width / 2f
                val h = size.height.coerceAtLeast(1f)
                val zeroY = h * 0.5f
                val frac = ((gainDb - EqualizerDefaults.MIN_GAIN_DB) /
                    (EqualizerDefaults.MAX_GAIN_DB - EqualizerDefaults.MIN_GAIN_DB)).coerceIn(0f, 1f)
                val thumbY = (1f - frac) * h

                // Background rail
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(cx - trackW / 2f, 0f),
                    size = Size(trackW, h),
                    cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
                )
                // Center 0 dB notch
                drawLine(
                    color = mutedColor.copy(alpha = 0.45f),
                    start = Offset(cx - 5.dp.toPx(), zeroY),
                    end = Offset(cx + 5.dp.toPx(), zeroY),
                    strokeWidth = 1.dp.toPx(),
                )
                // Active bipolar fill from 0 dB to thumb
                val topY = minOf(zeroY, thumbY)
                val barH = abs(thumbY - zeroY)
                if (barH > 0.5f) {
                    drawRoundRect(
                        color = accentColor,
                        topLeft = Offset(cx - trackW / 2f, topY),
                        size = Size(trackW, barH),
                        cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
                    )
                }
                // Thumb pill
                drawCircle(
                    color = accentColor,
                    radius = 7.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f),
                    radius = 2.6.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
            }
        }

        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor.copy(alpha = 0.86f),
            maxLines = 1,
            softWrap = false,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun EqLabeledSlider(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onReset: () -> Unit,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = cs.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onReset)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        @Suppress("DEPRECATION")
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = cs.primary,
                activeTrackColor = cs.primary,
                inactiveTrackColor = cs.surfaceContainerHighest,
            ),
            modifier = Modifier.height(32.dp),
        )
    }
}

private fun formatDb(db: Float): String {
    val r = (db * 10f).roundToInt() / 10f
    return when {
        r > 0f -> "+${formatPlainDb(r)}"
        r < 0f -> formatPlainDb(r)
        else -> "0 dB"
    }
}

private fun formatPlainDb(db: Float): String {
    val r = (db * 10f).roundToInt() / 10f
    val isInt = abs(r - r.roundToInt()) < 0.05f
    return if (isInt) "${r.roundToInt()} dB" else String.format(Locale.US, "%.1f dB", r)
}

private fun formatCompactDb(db: Float): String {
    val r = (db * 10f).roundToInt() / 10f
    if (abs(r) < 0.05f) return "0"
    val isInt = abs(r - r.roundToInt()) < 0.05f
    val prefix = if (r > 0f) "+" else ""
    return if (isInt) "$prefix${r.roundToInt()}" else String.format(Locale.US, "%s%.1f", prefix, r)
}

private fun formatBalance(balance: Float): String {
    val pct = (balance * 100f).roundToInt()
    return when {
        abs(pct) < 3 -> "Center"
        pct < 0 -> "L ${-pct}%"
        else -> "R $pct%"
    }
}

/**
 * Presents [EqualizerSheetContent] inside a Material 3 [BottomSheetDialog] for Activity-based
 * video players ([com.deniscerri.ytdl.ui.play.VideoPlayerActivity] and
 * [com.deniscerri.ytdl.vault.ui.VaultVideoPlayerActivity]), preserving Vault window hardening
 * and overlay tracking callbacks.
 */
fun showEqualizerBottomSheetDialog(
    context: Context,
    isVaultSession: Boolean = false,
    secureWindow: Boolean = false,
    onVaultEqToggled: ((Boolean) -> Unit)? = null,
    onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
    onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
    onUserInteraction: (() -> Unit)? = null,
): BottomSheetDialog {
    val dialog = BottomSheetDialog(context)
    if (isVaultSession || secureWindow) {
        com.deniscerri.ytdl.vault.VaultRuntimeGuard.hardenWindow(
            dialog.window,
            protectScreenshots = secureWindow,
        )
    }
    val composeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent {
            YtdlnisTheme {
                EqualizerSheetContent(
                    isVaultSession = isVaultSession,
                    onVaultEqToggled = onVaultEqToggled,
                    onUserInteraction = onUserInteraction,
                )
            }
        }
    }
    dialog.setContentView(composeView)
    dialog.setOnShowListener {
        onDialogVisibilityChange?.invoke(true)
        dialog.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.let { sheet ->
                sheet.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                BottomSheetBehavior.from(sheet).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
    }
    dialog.setOnDismissListener {
        onDialogVisibilityChange?.invoke(false)
    }
    onDialogCreated?.invoke(dialog)
    dialog.show()
    return dialog
}
