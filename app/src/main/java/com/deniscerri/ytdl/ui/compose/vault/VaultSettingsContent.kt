package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.segmentedItemShape
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.VaultTheftSensitivity

private const val SCREENSHOT_CONFIRM_PHRASE = "ALLOW SCREENSHOTS"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VaultSettingsContent(
    settings: VaultSettingsData,
    onToggleBiometric: (Boolean) -> Unit,
    onTogglePasswordManager: (Boolean) -> Unit,
    onToggleStealth: (Boolean) -> Unit,
    onSaveStealthPin: (CharArray) -> Unit,
    onSetupDecoy: () -> Unit,
    onClearDecoy: () -> Unit,
    onChangePassword: () -> Unit,
    onSelectAutoWipe: () -> Unit,
    onToggleResetCooldown: (Boolean) -> Unit,
    onToggleKeepOpen: (Boolean) -> Unit,
    onToggleScrubPreviewMini: (Boolean) -> Unit = {},
    onToggleScreenshotProtection: (Boolean) -> Unit,
    onSelectInactivityLock: () -> Unit,
    onSelectTheftSensitivity: (VaultTheftSensitivity) -> Unit,
    onToggleDeviceBound: (Boolean) -> Unit,
    onToggleKeyfile: (Boolean) -> Unit,
    onSetConcurrentDownloads: (Int) -> Unit = {},
    onSetConcurrentFragments: (Int) -> Unit = {},
    onWipeVault: () -> Unit,
    onOverlayVisibilityChange: (Boolean) -> Unit = {},
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stealthPinState = remember { TextFieldState() }
    var showDisableScreenshotDialog by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { stealthPinState.clearText() }
    }
    LaunchedEffect(settings.stealthEnabled) {
        if (!settings.stealthEnabled) {
            stealthPinState.clearText()
        }
    }

    val cs = MaterialTheme.colorScheme

    if (showDisableScreenshotDialog) {
        DisposableEffect(Unit) {
            onOverlayVisibilityChange(true)
            onDispose { onOverlayVisibilityChange(false) }
        }
        var confirmInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showDisableScreenshotDialog = false },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            icon = {
                Icon(
                    painter = painterResource(R.drawable.baseline_security_24),
                    contentDescription = null,
                    tint = cs.error,
                    modifier = Modifier.size(26.dp),
                )
            },
            title = {
                Text(
                    text = "Allow screenshots?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                HardenComposeDialogWindow(protectScreenshots = true)
                VaultNoPersonalizedLearningProvider {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Disabling protection exposes Vault screens to screenshots, screen recorders, and Recents thumbnails.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Type $SCREENSHOT_CONFIRM_PHRASE to continue:",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = confirmInput,
                            onValueChange = { confirmInput = it },
                            label = { Text(SCREENSHOT_CONFIRM_PHRASE) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Characters,
                                autoCorrectEnabled = false,
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDisableScreenshotDialog = false
                        onToggleScreenshotProtection(false)
                    },
                    enabled = confirmInput.trim() == SCREENSHOT_CONFIRM_PHRASE,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    shape = RoundedCornerShape(50),
                ) {
                    Text("Turn off", maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDisableScreenshotDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.vault_settings),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                },
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 8.dp)) {
                        LiquidGlassIconButton(
                            onClick = onBackClick,
                            glowColor = cs.primary,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_back),
                                contentDescription = stringResource(R.string.back),
                                tint = cs.onSurface,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = cs.surface
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            // ── 1. Security & Unlock (M3E Segmented Group) ──────────────────
            VaultSettingsGroupHeader(text = stringResource(R.string.vault_setting_section_security))
            val secRows = buildList<@Composable (Shape) -> Unit> {
                if (settings.biometricAvailable) {
                    add { shape ->
                        val bioAllowed = !settings.keyfileEnabled
                        VaultSegmentedSwitchRow(
                            title = stringResource(R.string.vault_setting_biometrics),
                            subtitle = if (bioAllowed) {
                                stringResource(R.string.vault_setting_biometrics_summary)
                            } else {
                                stringResource(R.string.vault_biometric_disabled_by_keyfile)
                            },
                            checked = settings.biometricEnabled && bioAllowed,
                            enabled = bioAllowed,
                            iconRes = R.drawable.baseline_security_24,
                            shape = shape,
                            onCheckedChange = onToggleBiometric,
                        )
                    }
                }
                add { shape ->
                    VaultSegmentedActionRow(
                        title = stringResource(R.string.vault_setting_change_password),
                        subtitle = settings.kdfLabel,
                        iconRes = R.drawable.ic_lock,
                        shape = shape,
                        onClick = onChangePassword,
                    )
                }
                if (settings.deviceBoundSupported) {
                    add { shape ->
                        VaultSegmentedSwitchRow(
                            title = "Device-bound key",
                            subtitle = if (settings.deviceBoundEnabled) "Hardware Keystore bound" else "Bind decryption to this phone",
                            checked = settings.deviceBoundEnabled,
                            iconRes = R.drawable.baseline_security_24,
                            shape = shape,
                            onCheckedChange = onToggleDeviceBound,
                        )
                    }
                }
                add { shape ->
                    VaultSegmentedSwitchRow(
                        title = "2FA Keyfile (optional)",
                        subtitle = if (settings.keyfileEnabled) "Required + 12-word backup" else "Password + offline keyfile",
                        checked = settings.keyfileEnabled,
                        iconRes = R.drawable.ic_key,
                        shape = shape,
                        onCheckedChange = onToggleKeyfile,
                    )
                }
                add { shape ->
                    VaultSegmentedSwitchRow(
                        title = stringResource(R.string.vault_setting_password_manager),
                        subtitle = stringResource(R.string.vault_setting_password_manager_summary),
                        checked = settings.passwordManagerEnabled,
                        iconRes = R.drawable.ic_key,
                        shape = shape,
                        onCheckedChange = onTogglePasswordManager,
                    )
                }
                add { shape ->
                    VaultSegmentedActionRow(
                        title = stringResource(R.string.vault_setting_auto_wipe),
                        subtitle = when {
                            settings.autoWipeThreshold <= 0 ->
                                stringResource(R.string.vault_auto_wipe_off)
                            settings.resetCooldownEnabled ->
                                stringResource(R.string.vault_auto_wipe_attempts_cooldown, settings.autoWipeThreshold)
                            else ->
                                stringResource(R.string.vault_auto_wipe_attempts_immediate, settings.autoWipeThreshold)
                        },
                        iconRes = R.drawable.baseline_error_24,
                        shape = shape,
                        onClick = onSelectAutoWipe,
                    )
                }
                add { shape ->
                    VaultSegmentedSwitchRow(
                        title = stringResource(R.string.vault_setting_reset_cooldown),
                        subtitle = stringResource(R.string.vault_setting_reset_cooldown_summary),
                        checked = settings.resetCooldownEnabled,
                        iconRes = R.drawable.ic_clock,
                        shape = shape,
                        onCheckedChange = onToggleResetCooldown,
                    )
                }
            }
            VaultSegmentedGroup(rows = secRows)

            Spacer(Modifier.height(18.dp))

            // ── 2. Active Protection (M3E Segmented Group) ──────────────────
            VaultSettingsGroupHeader(text = "Active Protection")
            val protectionRows = listOf<@Composable (Shape) -> Unit>(
                { shape ->
                    VaultSegmentedSwitchRow(
                        title = "Block screenshots",
                        subtitle = if (settings.screenshotProtectionEnabled) "Protected (FLAG_SECURE)" else "Allowed (less secure)",
                        checked = settings.screenshotProtectionEnabled,
                        iconRes = R.drawable.baseline_disabled_visible_24,
                        shape = shape,
                        onCheckedChange = { enable ->
                            if (enable) {
                                onToggleScreenshotProtection(true)
                            } else {
                                showDisableScreenshotDialog = true
                            }
                        },
                    )
                },
                { shape ->
                    VaultTheftSensitivityRow(
                        selected = settings.theftLockSensitivity,
                        shape = shape,
                        onSelect = onSelectTheftSensitivity,
                    )
                },
                { shape ->
                    VaultSegmentedActionRow(
                        title = "Inactivity auto-lock",
                        subtitle = formatInactivityLabel(settings.inactivityLockSeconds),
                        iconRes = R.drawable.ic_clock,
                        shape = shape,
                        onClick = onSelectInactivityLock,
                    )
                },
            )
            VaultSegmentedGroup(rows = protectionRows)

            Spacer(Modifier.height(18.dp))

            // ── 3. Stealth & Decoy (M3E Segmented Group) ────────────────────
            VaultSettingsGroupHeader(text = stringResource(R.string.vault_setting_section_stealth))
            val stealthRows = buildList<@Composable (Shape) -> Unit> {
                add { shape ->
                    VaultSegmentedSwitchRow(
                        title = stringResource(R.string.vault_setting_stealth_mode),
                        subtitle = stringResource(R.string.vault_setting_stealth_summary),
                        checked = settings.stealthEnabled,
                        iconRes = R.drawable.baseline_disabled_visible_24,
                        shape = shape,
                        onCheckedChange = onToggleStealth,
                    )
                }
                if (settings.stealthEnabled) {
                    add { shape ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = shape,
                            color = cs.surfaceContainer,
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.vault_setting_stealth_pin_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedSecureTextField(
                                        state = stealthPinState,
                                        label = {
                                            Text(
                                                text = if (settings.stealthPinConfigured) {
                                                    stringResource(R.string.vault_setting_stealth_pin_set_hint)
                                                } else {
                                                    "PIN"
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        textObfuscationMode = TextObfuscationMode.Hidden,
                                        keyboardOptions = KeyboardOptions(
                                            autoCorrectEnabled = false,
                                            keyboardType = KeyboardType.NumberPassword
                                        ),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = cs.primary,
                                            focusedLabelColor = cs.primary,
                                        ),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Button(
                                        onClick = {
                                            val seq = stealthPinState.text
                                            val chars = CharArray(seq.length) { i -> seq[i] }
                                            stealthPinState.clearText()
                                            onSaveStealthPin(chars)
                                        },
                                        enabled = stealthPinState.text.length >= 4,
                                        shape = RoundedCornerShape(50),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vault_setting_stealth_save_pin),
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                add { shape ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = shape,
                        color = cs.surfaceContainer,
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(cs.secondaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.baseline_security_24),
                                        contentDescription = null,
                                        tint = cs.onSecondaryContainer,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.vault_setting_decoy_password),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (settings.decoyConfigured) {
                                            stringResource(R.string.vault_setting_decoy_active)
                                        } else {
                                            stringResource(R.string.vault_setting_decoy_not_set)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(modifier = Modifier.fillMaxWidth()) {
                                FilledTonalButton(
                                    onClick = onSetupDecoy,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Text(
                                        text = if (settings.decoyConfigured) {
                                            stringResource(R.string.vault_setting_decoy_change)
                                        } else {
                                            "Set decoy"
                                        },
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                if (settings.decoyConfigured) {
                                    Spacer(Modifier.width(10.dp))
                                    OutlinedButton(
                                        onClick = onClearDecoy,
                                        shape = RoundedCornerShape(50),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vault_setting_clear_decoy),
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            VaultSegmentedGroup(rows = stealthRows)

            Spacer(Modifier.height(18.dp))

            // ── 4. Vault Downloads (Separate Queue Tuning) ──────────────────
            VaultSettingsGroupHeader(text = stringResource(R.string.vault_setting_section_downloads))
            VaultSegmentedGroup(
                rows = listOf(
                    { shape ->
                        VaultSegmentedStepperRow(
                            title = stringResource(R.string.vault_setting_concurrent_downloads),
                            subtitle = stringResource(
                                R.string.vault_setting_concurrent_downloads_summary,
                                settings.concurrentDownloads
                            ),
                            value = settings.concurrentDownloads,
                            minValue = 1,
                            maxValue = VaultSettings.MAX_CONCURRENT_DOWNLOADS,
                            iconRes = R.drawable.ic_concurrent_downloads,
                            shape = shape,
                            onValueChange = onSetConcurrentDownloads,
                        )
                    },
                    { shape ->
                        VaultSegmentedStepperRow(
                            title = stringResource(R.string.vault_setting_concurrent_fragments),
                            subtitle = stringResource(
                                R.string.vault_setting_concurrent_fragments_summary,
                                settings.concurrentFragments
                            ),
                            value = settings.concurrentFragments,
                            minValue = 1,
                            maxValue = VaultSettings.MAX_CONCURRENT_FRAGMENTS,
                            iconRes = R.drawable.baseline_downloading_24,
                            shape = shape,
                            onValueChange = onSetConcurrentFragments,
                        )
                    },
                )
            )

            Spacer(Modifier.height(18.dp))

            // ── 5. Player & Session ─────────────────────────────────────────
            VaultSettingsGroupHeader(text = stringResource(R.string.vault_setting_section_player))
            VaultSegmentedGroup(
                rows = listOf(
                    { shape ->
                        VaultScrubPreviewModeRow(
                            scrubPreviewMini = settings.scrubPreviewMini,
                            shape = shape,
                            onSelectMini = onToggleScrubPreviewMini,
                        )
                    },
                    { shape ->
                        VaultSegmentedSwitchRow(
                            title = stringResource(R.string.vault_setting_keep_open_on_back),
                            subtitle = stringResource(R.string.vault_setting_keep_open_summary),
                            checked = settings.keepOpenInSession,
                            iconRes = R.drawable.ic_clock,
                            shape = shape,
                            onCheckedChange = onToggleKeepOpen,
                        )
                    },
                )
            )

            Spacer(Modifier.height(22.dp))

            // ── 5. Danger Zone ──────────────────────────────────────────────
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = cs.errorContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.35f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vault_setting_section_danger),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = cs.error,
                        )
                        Text(
                            text = "Erase all vault videos and keys",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onWipeVault,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.error,
                            contentColor = cs.onError,
                        ),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            text = stringResource(R.string.vault_setting_wipe_all),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun formatInactivityLabel(seconds: Int): String = when {
    seconds <= 0 -> "Off"
    seconds < 60 -> "${seconds}s idle"
    else -> "${seconds / 60} min idle"
}

@Composable
private fun VaultSettingsGroupHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 10.dp, bottom = 8.dp),
    )
}

@Composable
private fun VaultSegmentedGroup(
    rows: List<@Composable (Shape) -> Unit>,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        rows.forEachIndexed { index, row ->
            row(segmentedItemShape(index, rows.size))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VaultScrubPreviewModeRow(
    scrubPreviewMini: Boolean,
    shape: Shape,
    onSelectMini: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val options = listOf(
        false to stringResource(R.string.vault_setting_scrub_preview_live),
        true to stringResource(R.string.vault_setting_scrub_preview_mini),
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = cs.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_video),
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vault_setting_scrub_preview),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(R.string.vault_setting_scrub_preview_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                options.forEachIndexed { idx, (mini, label) ->
                    val shapes = if (idx == 0) {
                        ButtonGroupDefaults.connectedLeadingButtonShapes()
                    } else {
                        ButtonGroupDefaults.connectedTrailingButtonShapes()
                    }
                    ToggleButton(
                        checked = scrubPreviewMini == mini,
                        onCheckedChange = { onSelectMini(mini) },
                        modifier = Modifier.weight(1f),
                        shapes = shapes,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (scrubPreviewMini == mini) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun VaultTheftSensitivityRow(
    selected: VaultTheftSensitivity,
    shape: Shape,
    onSelect: (VaultTheftSensitivity) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val options = listOf(
        VaultTheftSensitivity.BALANCED to "Balanced",
        VaultTheftSensitivity.STRICT to "Strict",
        VaultTheftSensitivity.OFF to "Off",
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = cs.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_security_24),
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Snatch lock",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Motion-sensor theft lock",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                options.forEachIndexed { idx, (mode, label) ->
                    val shapes = when (idx) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = selected == mode,
                        onCheckedChange = { onSelect(mode) },
                        modifier = Modifier.weight(1f),
                        shapes = shapes,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected == mode) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultSegmentedSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    iconRes: Int,
    shape: Shape,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "vault_switch_row_scale",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.58f
            }
            .clip(shape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = { onCheckedChange(!checked) },
            ),
        shape = shape,
        color = cs.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(if (checked && enabled) cs.primaryContainer else cs.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = if (checked && enabled) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            YtdlSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
private fun VaultSegmentedStepperRow(
    title: String,
    subtitle: String,
    value: Int,
    minValue: Int,
    maxValue: Int,
    iconRes: Int,
    shape: Shape,
    onValueChange: (Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = cs.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = cs.onPrimaryContainer,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilledTonalIconButton(
                    onClick = { if (value > minValue) onValueChange(value - 1) },
                    enabled = value > minValue,
                    modifier = Modifier.size(32.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surfaceContainerHigh,
                        contentColor = cs.onSurface,
                    ),
                ) {
                    Text(
                        text = "−",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = cs.primaryContainer,
                ) {
                    Text(
                        text = value.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = cs.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                FilledTonalIconButton(
                    onClick = { if (value < maxValue) onValueChange(value + 1) },
                    enabled = value < maxValue,
                    modifier = Modifier.size(32.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = cs.surfaceContainerHigh,
                        contentColor = cs.onSurface,
                    ),
                ) {
                    Text(
                        text = "+",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultSegmentedActionRow(
    title: String,
    subtitle: String,
    iconRes: Int,
    shape: Shape,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "vault_action_row_scale",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        shape = shape,
        color = cs.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(cs.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = cs.onSecondaryContainer,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
