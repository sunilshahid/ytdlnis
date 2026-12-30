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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.platform.LocalConfiguration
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
import com.deniscerri.ytdl.playback.audio.EqualizerScope
import com.deniscerri.ytdl.playback.audio.EqualizerState
import com.deniscerri.ytdl.playback.audio.EqualizerStore
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.HapticUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Material 3 Expressive 10-band Equalizer & DSP sheet shared across Audio Player,
 * Video Player settings, and Private Vault Video Player — each with its own independent EQ state.
 *
 * When [scope] is [EqualizerScope.VAULT] (or [isVaultSession] is true), reads & mutates ONLY
 * [EqualizerStore.vaultState] and notifies [onVaultStatePersist] so Vault EQ never shares presets
 * or writes to public SharedPreferences.
 */
@Composable
fun EqualizerSheetContent(
    isVaultSession: Boolean = false,
    scope: EqualizerScope = if (isVaultSession) EqualizerScope.VAULT else EqualizerScope.AUDIO,
    onVaultStatePersist: ((EqualizerState) -> Unit)? = null,
    onUserInteraction: (() -> Unit)? = null,
    sheetBackgroundColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier: Modifier = Modifier,
) {
    val effectiveScope = if (isVaultSession) EqualizerScope.VAULT else scope
    val isVault = effectiveScope == EqualizerScope.VAULT
    val isVideo = effectiveScope == EqualizerScope.VIDEO
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val config = LocalConfiguration.current
    val isCompactHeight = config.screenHeightDp < 520

    EqualizerStore.init(context)

    // Activate zero-permission live FFT ONLY while this sheet is visible on screen (0% CPU when closed)
    DisposableEffect(isVault) {
        EqualizerStore.acquireSpectrumObserver(isVault)
        onDispose {
            EqualizerStore.releaseSpectrumObserver(isVault)
            EqualizerStore.setBypassHeld(false)
        }
    }

    val eqState by EqualizerStore.stateFlowFor(effectiveScope)
        .collectAsStateWithLifecycle()
    val spectrumBars by (if (isVault) EqualizerStore.vaultSpectrum else EqualizerStore.publicSpectrum)
        .collectAsStateWithLifecycle()
    val bypassHeld by EqualizerStore.bypassHeld.collectAsStateWithLifecycle()
    val activeRoute by EqualizerStore.activeRoute.collectAsStateWithLifecycle()

    val effectiveActive = eqState.enabled && !bypassHeld
    val contentAlpha by animateFloatAsState(
        targetValue = if (effectiveActive) 1f else 0.54f,
        animationSpec = tween(160),
        label = "eq_content_alpha",
    )

    fun mutateVault(transform: (EqualizerState) -> EqualizerState) {
        val updated = EqualizerStore.updateVaultState(transform)
        onVaultStatePersist?.invoke(updated)
    }

    fun setBand(index: Int, db: Float) {
        if (isVault) {
            mutateVault { cur ->
                val activeCur = if (!cur.enabled) cur.copy(enabled = true) else cur
                EqualizerStore.transformBandGain(activeCur, index, db)
            }
        } else {
            if (!eqState.enabled) EqualizerStore.setEnabled(true, effectiveScope)
            EqualizerStore.setBandGain(index, db, effectiveScope)
        }
    }

    var showSaveDialog by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var pendingDeletePreset by remember { mutableStateOf<EqualizerPreset?>(null) }

    val systemEqIntent = remember(isVault) {
        if (isVault) null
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
        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 10.dp else 12.dp),
    ) {
        // ── 1. Header ────────────────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (effectiveActive) cs.primaryContainer else cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_equalizer),
                    contentDescription = null,
                    tint = if (effectiveActive) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (effectiveScope) {
                        EqualizerScope.VAULT -> "Vault EQ"
                        EqualizerScope.VIDEO -> "Video EQ"
                        EqualizerScope.AUDIO -> "Audio EQ"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                val dspTag = if (effectiveScope == EqualizerScope.VAULT) "Private RAM" else "10-band"
                Text(
                    text = when {
                        bypassHeld -> "Bypassed (Raw)"
                        !eqState.enabled -> "Off · $dspTag"
                        else -> "${eqState.activePresetName()} · $dspTag"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (bypassHeld) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Hold-to-Bypass A/B compare pill
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (bypassHeld) cs.primaryContainer else cs.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    if (bypassHeld) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                onUserInteraction?.invoke()
                                HapticUtil.performTabSelect(context, view)
                                EqualizerStore.setBypassHeld(true)
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    EqualizerStore.setBypassHeld(false)
                                }
                            },
                        )
                    },
            ) {
                Text(
                    text = if (bypassHeld) "Raw" else "A/B",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (bypassHeld) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                )
            }

            FilledTonalIconButton(
                onClick = {
                    onUserInteraction?.invoke()
                    HapticUtil.performTabSelect(context, view)
                    if (isVault) mutateVault { EqualizerStore.transformResetToFlat(it) }
                    else EqualizerStore.resetToFlat(effectiveScope)
                },
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurfaceVariant,
                ),
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh_rounded),
                    contentDescription = "Reset to Flat",
                    modifier = Modifier.size(18.dp),
                )
            }
            YtdlSwitch(
                checked = eqState.enabled,
                onCheckedChange = { checked ->
                    onUserInteraction?.invoke()
                    HapticUtil.performTabSelect(context, view)
                    if (isVault) mutateVault { it.copy(enabled = checked) }
                    else EqualizerStore.setEnabled(checked, effectiveScope)
                },
            )
        }

        // ── 2. Presets Strip with Soft Right-Edge Fading Gradient ───────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(end = 26.dp),
                ) {
                    items(eqState.allPresets(), key = { it.id }) { preset ->
                        val selected = eqState.presetId == preset.id && eqState.enabled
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
                                    if (isVault) mutateVault { EqualizerStore.transformSelectPreset(it, preset.id) }
                                    else EqualizerStore.selectPreset(preset.id, effectiveScope)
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
                // Soft fading gradient edge before Save button (eliminates abrupt text cut-off)
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(28.dp)
                        .height(36.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, sheetBackgroundColor),
                            )
                        )
                )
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

        // ── 3. Interactive Frequency Response Curve + Live Zero-Permission FFT ─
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
                        maxLines = 1,
                        softWrap = false,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Drag · 2× tap reset",
                        fontSize = 10.5.sp,
                        color = cs.onSurfaceVariant.copy(alpha = 0.78f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Subtle +12 / 0 / -12 dB vertical axis labels
                    Column(
                        modifier = Modifier
                            .height(if (isCompactHeight) 68.dp else 88.dp)
                            .padding(end = 5.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text("+12", fontSize = 8.5.sp, color = cs.onSurfaceVariant.copy(alpha = 0.72f))
                        Text("0", fontSize = 8.5.sp, color = cs.onSurfaceVariant.copy(alpha = 0.85f), fontWeight = FontWeight.SemiBold)
                        Text("-12", fontSize = 8.5.sp, color = cs.onSurfaceVariant.copy(alpha = 0.72f))
                    }
                    FrequencyResponseGraph(
                        state = eqState,
                        spectrumBars = spectrumBars,
                        lineColor = cs.primary,
                        spectrumColor = cs.primary.copy(alpha = 0.22f),
                        gridColor = cs.outlineVariant.copy(alpha = 0.45f),
                        zeroLineColor = cs.outline.copy(alpha = 0.55f),
                        onGraphTouchBand = { bandIdx, targetDb ->
                            onUserInteraction?.invoke()
                            setBand(bandIdx, targetDb)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(if (isCompactHeight) 68.dp else 88.dp),
                    )
                }
            }
        }

        // ── 4. 10-Band Vertical Slider Deck + Smooth Curve Toggle ───────────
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
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "10-Band Graphic EQ",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (eqState.smoothCurveEnabled) cs.primaryContainer else cs.surfaceContainerHighest,
                        border = BorderStroke(
                            1.dp,
                            if (eqState.smoothCurveEnabled) cs.primary else cs.outlineVariant.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onUserInteraction?.invoke()
                                HapticUtil.performTabSelect(context, view)
                                val next = !eqState.smoothCurveEnabled
                                if (isVault) mutateVault { it.copy(smoothCurveEnabled = next) }
                                else EqualizerStore.setSmoothCurveEnabled(next, effectiveScope)
                            },
                    ) {
                        Text(
                            text = if (eqState.smoothCurveEnabled) "Smooth Curve · On" else "Smooth Curve",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (eqState.smoothCurveEnabled) FontWeight.Bold else FontWeight.Medium,
                            color = if (eqState.smoothCurveEnabled) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (bandIdx in 0 until EqualizerDefaults.BAND_COUNT) {
                        val gain = eqState.bandGainsDb.getOrNull(bandIdx) ?: 0f
                        VerticalEqBandColumn(
                            label = EqualizerDefaults.BAND_LABELS[bandIdx],
                            gainDb = gain,
                            sliderHeightDp = if (isCompactHeight) 114.dp else 146.dp,
                            accentColor = cs.primary,
                            trackColor = cs.surfaceContainerHighest,
                            textColor = cs.onSurface,
                            mutedColor = cs.onSurfaceVariant,
                            onGainChanged = { newGain ->
                                onUserInteraction?.invoke()
                                if (abs(newGain) < 0.01f && abs(gain) >= 0.4f) {
                                    HapticUtil.performTabSelect(context, view)
                                }
                                setBand(bandIdx, newGain)
                            },
                            onResetBand = {
                                onUserInteraction?.invoke()
                                HapticUtil.performTabSelect(context, view)
                                if (isVault) {
                                    mutateVault { cur ->
                                        val updated = cur.bandGainsDb.toMutableList()
                                        updated[bandIdx] = 0f
                                        cur.copy(bandGainsDb = updated, presetId = EqualizerDefaults.PRESET_CUSTOM_ID)
                                    }
                                } else {
                                    val prevSmooth = eqState.smoothCurveEnabled
                                    if (prevSmooth) EqualizerStore.setSmoothCurveEnabled(false, effectiveScope)
                                    EqualizerStore.setBandGain(bandIdx, 0f, effectiveScope)
                                    if (prevSmooth) EqualizerStore.setSmoothCurveEnabled(true, effectiveScope)
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // ── 5. Preamp (Auto + Manual), Bass/Treble, Balance, Crossfeed & Limiter ─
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
                val shownPreamp = eqState.effectivePreampDb()
                EqLabeledSlider(
                    title = if (eqState.autoPreampEnabled) "Preamp (Auto)" else "Preamp",
                    valueText = formatDb(shownPreamp),
                    value = shownPreamp,
                    valueRange = EqualizerDefaults.MIN_GAIN_DB..EqualizerDefaults.MAX_GAIN_DB,
                    onReset = {
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        if (isVault) mutateVault { it.copy(autoPreampEnabled = false, preampDb = 0f) }
                        else EqualizerStore.setPreamp(0f, effectiveScope)
                    },
                    onValueChange = { v ->
                        onUserInteraction?.invoke()
                        if (isVault) {
                            mutateVault {
                                it.copy(
                                    autoPreampEnabled = false,
                                    preampDb = EqualizerState.snapHalfDb(v),
                                )
                            }
                        } else {
                            EqualizerStore.setPreamp(v, effectiveScope)
                        }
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
                            if (isVault) mutateVault { it.copy(bassBoostDb = 0f) }
                            else EqualizerStore.setBassBoost(0f, effectiveScope)
                        },
                        onValueChange = { v ->
                            onUserInteraction?.invoke()
                            if (isVault) {
                                mutateVault { cur ->
                                    cur.copy(
                                        enabled = cur.enabled || v > 0f,
                                        bassBoostDb = EqualizerState.snapHalfDb(v),
                                    )
                                }
                            } else {
                                if (!eqState.enabled && v > 0f) EqualizerStore.setEnabled(true, effectiveScope)
                                EqualizerStore.setBassBoost(v, effectiveScope)
                            }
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
                            if (isVault) mutateVault { it.copy(trebleBoostDb = 0f) }
                            else EqualizerStore.setTrebleBoost(0f, effectiveScope)
                        },
                        onValueChange = { v ->
                            onUserInteraction?.invoke()
                            if (isVault) {
                                mutateVault { cur ->
                                    cur.copy(
                                        enabled = cur.enabled || v > 0f,
                                        trebleBoostDb = EqualizerState.snapHalfDb(v),
                                    )
                                }
                            } else {
                                if (!eqState.enabled && v > 0f) EqualizerStore.setEnabled(true, effectiveScope)
                                EqualizerStore.setTrebleBoost(v, effectiveScope)
                            }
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
                        if (isVault) mutateVault { it.copy(balance = 0f) }
                        else EqualizerStore.setBalance(0f, effectiveScope)
                    },
                    onValueChange = { v ->
                        onUserInteraction?.invoke()
                        if (isVault) {
                            val clamped = ((v * 20f).toInt() / 20f).coerceIn(-1f, 1f)
                            mutateVault { it.copy(balance = clamped) }
                        } else {
                            EqualizerStore.setBalance(v, effectiveScope)
                        }
                    },
                )

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))

                EqSwitchRow(
                    title = "Auto-Preamp",
                    subtitle = "Automatically lower gain to prevent clipping when boosting bands",
                    checked = eqState.autoPreampEnabled,
                    onCheckedChange = { checked ->
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        if (isVault) mutateVault { it.copy(autoPreampEnabled = checked) }
                        else EqualizerStore.setAutoPreampEnabled(checked, effectiveScope)
                    },
                )

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))

                EqSwitchRow(
                    title = "Soft-Clip Limiter",
                    subtitle = "Smoothly protects peaks against harsh digital distortion",
                    checked = eqState.limiterEnabled,
                    onCheckedChange = { checked ->
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        if (isVault) mutateVault { it.copy(limiterEnabled = checked) }
                        else EqualizerStore.setLimiterEnabled(checked, effectiveScope)
                    },
                )

                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))

                EqSwitchRow(
                    title = "Headphone Crossfeed",
                    subtitle = "Subtle L/R acoustic blend for a natural soundstage on headphones",
                    checked = eqState.crossfeedEnabled,
                    onCheckedChange = { checked ->
                        onUserInteraction?.invoke()
                        HapticUtil.performTabSelect(context, view)
                        if (isVault) mutateVault { it.copy(crossfeedEnabled = checked) }
                        else EqualizerStore.setCrossfeedEnabled(checked, effectiveScope)
                    },
                )

                if (!isVault) {
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.3f))
                    EqSwitchRow(
                        title = "Per-Device Auto-Switch",
                        subtitle = "Active route: ${activeRoute.label} · saves separate ${if (isVideo) "video" else "audio"} curve per output",
                        checked = eqState.perDeviceProfilesEnabled,
                        onCheckedChange = { checked ->
                            onUserInteraction?.invoke()
                            HapticUtil.performTabSelect(context, view)
                            EqualizerStore.setPerDeviceProfilesEnabled(checked, effectiveScope)
                        },
                    )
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
                        if (isVault) mutateVault { EqualizerStore.transformSaveCustomPreset(it, presetNameInput) }
                        else EqualizerStore.saveCustomPreset(presetNameInput, effectiveScope)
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
                        if (isVault) mutateVault { EqualizerStore.transformDeleteCustomPreset(it, preset.id) }
                        else EqualizerStore.deleteCustomPreset(preset.id, effectiveScope)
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
private fun EqSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
        }
        YtdlSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun FrequencyResponseGraph(
    state: EqualizerState,
    spectrumBars: FloatArray,
    lineColor: Color,
    spectrumColor: Color,
    gridColor: Color,
    zeroLineColor: Color,
    onGraphTouchBand: (bandIdx: Int, targetDb: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnTouch by rememberUpdatedState(onGraphTouchBand)
    val latestTargets by rememberUpdatedState(spectrumBars)
    val displayedBars = remember { FloatArray(EqualizerDefaults.SPECTRUM_BAR_COUNT) }
    var spectrumFrameTick by remember { mutableIntStateOf(0) }

    // 60 fps display-synced chase loop for liquid-smooth bar rise and gentle gravity decay
    LaunchedEffect(Unit) {
        var lastNs = 0L
        while (true) {
            withFrameNanos { nowNs ->
                val dt = if (lastNs == 0L) {
                    1f / 60f
                } else {
                    ((nowNs - lastNs) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)
                }
                lastNs = nowNs
                val attack = 1f - exp((-dt * 24f).toDouble()).toFloat()
                val release = 1f - exp((-dt * 8.5f).toDouble()).toFloat()
                val targets = latestTargets
                var changed = false
                for (i in displayedBars.indices) {
                    val target = targets.getOrNull(i)?.coerceIn(0f, 1f) ?: 0f
                    val cur = displayedBars[i]
                    val next = if (target > cur) {
                        cur + (target - cur) * attack
                    } else {
                        cur + (target - cur) * release
                    }
                    val clamped = if (next < 0.004f && target < 0.004f) 0f else next
                    if (abs(clamped - cur) > 0.001f) {
                        displayedBars[i] = clamped
                        changed = true
                    }
                }
                if (changed) {
                    spectrumFrameTick++
                }
            }
        }
    }

    val curveDb = remember(
        state.bandGainsDb,
        state.preampDb,
        state.autoPreampEnabled,
        state.bassBoostDb,
        state.trebleBoostDb,
    ) {
        val sampleCount = 64
        val minLog = ln(20.0)
        val maxLog = ln(20_000.0)
        FloatArray(sampleCount) { i ->
            val t = i.toDouble() / (sampleCount - 1).toDouble()
            val freq = exp(minLog + t * (maxLog - minLog))
            BiquadCoeffs.totalResponseDb(state, freq).toFloat().coerceIn(-15f, 15f)
        }
    }

    fun mapOffsetToBandAndDb(offset: Offset, width: Float, height: Float) {
        if (width <= 1f || height <= 1f) return
        val xFrac = (offset.x / width).coerceIn(0f, 1f)
        val minLog = ln(20.0)
        val maxLog = ln(20_000.0)
        val freq = exp(minLog + xFrac * (maxLog - minLog))
        var nearestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in EqualizerDefaults.BAND_FREQUENCIES_HZ.indices) {
            val d = abs(ln(freq) - ln(EqualizerDefaults.BAND_FREQUENCIES_HZ[i].toDouble()))
            if (d < bestDist) {
                bestDist = d
                nearestIdx = i
            }
        }
        val yFrac = (1f - (offset.y / height)).coerceIn(0f, 1f)
        val targetDb = EqualizerDefaults.MIN_GAIN_DB +
            yFrac * (EqualizerDefaults.MAX_GAIN_DB - EqualizerDefaults.MIN_GAIN_DB)
        latestOnTouch(nearestIdx, targetDb)
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    mapOffsetToBandAndDb(offset, size.width.toFloat(), size.height.toFloat())
                }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    mapOffsetToBandAndDb(change.position, size.width.toFloat(), size.height.toFloat())
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val padTop = 5.dp.toPx()
        val padBottom = 5.dp.toPx()
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)
        val zeroY = padTop + usableH * 0.5f

        fun dbToY(db: Float): Float {
            val norm = ((15f - db.coerceIn(-15f, 15f)) / 30f)
            return padTop + norm * usableH
        }

        // Liquid-smooth 60 fps zero-permission FFT spectrum bars behind the EQ curve
        val tickRead = spectrumFrameTick
        if (tickRead >= 0 && displayedBars.isNotEmpty()) {
            val barCount = displayedBars.size
            val slotW = w / barCount.toFloat()
            val barW = (slotW * 0.64f).coerceAtLeast(2.dp.toPx())
            val bottomY = h - padBottom
            for (i in 0 until barCount) {
                val lvl = displayedBars[i].coerceIn(0f, 1f)
                if (lvl <= 0.008f) continue
                val barH = (lvl * usableH * 0.92f).coerceAtLeast(1.5.dp.toPx())
                val left = i * slotW + (slotW - barW) * 0.5f
                val topY = bottomY - barH
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            spectrumColor.copy(alpha = (spectrumColor.alpha * 1.45f).coerceAtMost(0.45f)),
                            spectrumColor.copy(alpha = (spectrumColor.alpha * 0.25f).coerceAtLeast(0.03f)),
                        ),
                        startY = topY,
                        endY = bottomY,
                    ),
                    topLeft = Offset(left, topY),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }
        }

        // Gridlines: +12, +6, 0, -6, -12 dB
        listOf(12f, 6f, -6f, -12f).forEach { db ->
            val y = dbToY(db)
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
        }
        drawLine(zeroLineColor, Offset(0f, zeroY), Offset(w, zeroY), strokeWidth = 1.2.dp.toPx())

        val minLog = ln(20.0)
        val maxLog = ln(20_000.0)
        EqualizerDefaults.BAND_FREQUENCIES_HZ.forEach { hz ->
            val x = (((ln(hz.toDouble()) - minLog) / (maxLog - minLog)) * w).toFloat()
            drawLine(gridColor.copy(alpha = 0.5f), Offset(x, padTop), Offset(x, h - padBottom), strokeWidth = 0.8.dp.toPx())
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
    sliderHeightDp: androidx.compose.ui.unit.Dp,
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
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
                .height(sliderHeightDp)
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

                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(cx - trackW / 2f, 0f),
                    size = Size(trackW, h),
                    cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
                )
                drawLine(
                    color = mutedColor.copy(alpha = 0.45f),
                    start = Offset(cx - 5.dp.toPx(), zeroY),
                    end = Offset(cx + 5.dp.toPx(), zeroY),
                    strokeWidth = 1.dp.toPx(),
                )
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
 * Shared solid M3E sheet chrome wrapper for Activity-hosted [BottomSheetDialog]s so Light and Dark
 * themes always render a cohesive rounded-top `surfaceContainerLow` sheet (never transparent black
 * or dark-gray Activity XML theme bleeding behind light Compose cards), centered nicely in landscape.
 */
@Composable
fun PlayerM3BottomSheetContainer(
    modifier: Modifier = Modifier,
    content: @Composable (sheetBg: Color) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetBg = cs.surfaceContainerLow
    Box(
        modifier = modifier
            .fillMaxWidth()
            .displayCutoutPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            color = sheetBg,
            contentColor = cs.onSurface,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 6.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(cs.onSurfaceVariant.copy(alpha = 0.4f)),
                )
                content(sheetBg)
            }
        }
    }
}

/**
 * Presents [EqualizerSheetContent] inside a Material 3 [BottomSheetDialog] with solid M3E surface
 * chrome, landscape max-width constraint, and strict Vault window/privacy hardening.
 */
fun showEqualizerBottomSheetDialog(
    context: Context,
    isVaultSession: Boolean = false,
    scope: EqualizerScope = if (isVaultSession) EqualizerScope.VAULT else EqualizerScope.AUDIO,
    secureWindow: Boolean = false,
    onVaultStatePersist: ((EqualizerState) -> Unit)? = null,
    onDialogVisibilityChange: ((Boolean) -> Unit)? = null,
    onDialogCreated: ((BottomSheetDialog) -> Unit)? = null,
    onUserInteraction: (() -> Unit)? = null,
): BottomSheetDialog {
    val effectiveScope = if (isVaultSession) EqualizerScope.VAULT else scope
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
                PlayerM3BottomSheetContainer { sheetBg ->
                    EqualizerSheetContent(
                        isVaultSession = isVaultSession,
                        scope = effectiveScope,
                        onVaultStatePersist = onVaultStatePersist,
                        onUserInteraction = onUserInteraction,
                        sheetBackgroundColor = sheetBg,
                    )
                }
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
