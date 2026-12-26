package com.deniscerri.ytdl.ui.compose.vault

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton
import com.deniscerri.ytdl.vault.VaultBiometrics
import com.deniscerri.ytdl.vault.VaultEnvelopeLoadState
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CONFIRM_PHRASE = "DELETE"

fun formatVaultCooldownRemaining(remainingMs: Long): String {
    val totalMinutes = ((remainingMs.coerceAtLeast(0L) + 59_999L) / 60_000L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        else -> "${minutes.coerceAtLeast(1L)}m"
    }
}

/**
 * Full-screen dual-mode Forgot Master Password screen matching [VaultSetupContent]:
 * 1. **Recover with 12-word Recovery Phrase**: unwraps the Primary Vault DEK and sets a new
 *    Master Password without deleting any encrypted videos (enforcing monotonic lockout/backoff).
 * 2. **Delete Vault (Anti-Sabotage Reset)**: OS Device Owner Authentication + optional 24h
 *    monotonic cooldown + 5-second delay + typed `DELETE` confirmation (greyed out until `DELETE`
 *    is typed, then red and clickable).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultProtectedResetDialog(
    onDismiss: () -> Unit,
    onResetComplete: () -> Unit,
    onRecovered: () -> Unit = {},
    onAuthOverlayStateChange: (Boolean) -> Unit = {},
    onStateChanged: () -> Unit = {},
    dismissOnStop: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    var envelopeLoaded by remember { mutableStateOf(false) }
    var envelope by remember { mutableStateOf<com.deniscerri.ytdl.vault.VaultEnvelope?>(null) }
    var isCorruptedEnvelope by remember { mutableStateOf(false) }
    // Default to Delete view if corrupted or a 24h reset cooldown is already pending; otherwise show Recovery Phrase first.
    var showDeleteMode by remember { mutableStateOf(false) }
    var clockTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(context) {
        val state = withContext(Dispatchers.IO) {
            VaultRepository.loadEnvelopeState(context)
        }
        when (state) {
            is VaultEnvelopeLoadState.Loaded -> {
                envelope = state.envelope
                isCorruptedEnvelope = false
                showDeleteMode = state.envelope.pendingResetAtMs > 0L
            }
            is VaultEnvelopeLoadState.Corrupted -> {
                envelope = null
                isCorruptedEnvelope = true
                showDeleteMode = true
            }
            is VaultEnvelopeLoadState.Missing -> {
                envelope = null
                isCorruptedEnvelope = false
            }
        }
        envelopeLoaded = true
    }

    // Non-saveable TextFieldState avoids persisting recovery phrases / passwords to SavedStateHandle.
    val phraseState = rememberRecoveryWords(allowLegacy = false)
    val newPasswordState = remember { TextFieldState() }
    val confirmPasswordState = remember { TextFieldState() }
    var newPasswordVisible by remember { mutableStateOf(false) }
    var confirmPasswordVisible by remember { mutableStateOf(false) }
    var recoveryError by remember { mutableStateOf<String?>(null) }
    var isRecovering by remember { mutableStateOf(false) }
    var lockoutDeadlineElapsedMs by remember { mutableStateOf(0L) }
    var lockoutRemainingSec by remember { mutableIntStateOf(0) }

    // Delete mode state
    var confirmText by remember { mutableStateOf("") }
    var countdownSec by remember { mutableIntStateOf(5) }
    var isWiping by remember { mutableStateOf(false) }
    var isUpdatingResetState by remember { mutableStateOf(false) }
    var pendingAuthAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var activeAuthCancellation by remember { mutableStateOf<CancellationSignal?>(null) }
    var authOverlayInFlight by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var deviceSecure by remember(context) { mutableStateOf(VaultBiometrics.isDeviceSecure(context)) }

    fun setAuthOverlay(inFlight: Boolean) {
        authOverlayInFlight = inFlight
        onAuthOverlayStateChange(inFlight)
    }

    fun wipeSensitiveInputs() {
        newPasswordVisible = false
        confirmPasswordVisible = false
        phraseState.clearText()
        newPasswordState.wipeAndClear()
        confirmPasswordState.wipeAndClear()
    }

    DisposableEffect(lifecycleOwner, context, dismissOnStop) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                newPasswordVisible = false
                confirmPasswordVisible = false
                if (!authOverlayInFlight) {
                    wipeSensitiveInputs()
                }
            }
            if (event == Lifecycle.Event.ON_STOP && dismissOnStop && !authOverlayInFlight && !isWiping && !isRecovering && !isUpdatingResetState) {
                wipeSensitiveInputs()
                onDismiss()
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                deviceSecure = VaultBiometrics.isDeviceSecure(context)
                if (authOverlayInFlight && activeAuthCancellation == null && pendingAuthAction == null) {
                    setAuthOverlay(false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeAuthCancellation?.cancel()
            activeAuthCancellation = null
            if (authOverlayInFlight) {
                setAuthOverlay(false)
            }
            wipeSensitiveInputs()
        }
    }

    val legacyAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        setAuthOverlay(false)
        val action = pendingAuthAction
        pendingAuthAction = null
        if (result.resultCode == Activity.RESULT_OK) {
            action?.invoke()
        } else {
            Toast.makeText(context, R.string.vault_reset_auth_failed, Toast.LENGTH_SHORT).show()
        }
    }

    if (!envelopeLoaded) {
        return
    }

    val env = envelope
    if (env == null && !isCorruptedEnvelope) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    // Initialize lockout countdown from envelope on open
    LaunchedEffect(env) {
        if (env != null) {
            val rem = VaultRepository.getRemainingLockoutMs(context, env)
            if (rem > 0L) {
                lockoutDeadlineElapsedMs = SystemClock.elapsedRealtime() + rem
            }
        }
    }

    // Monotonic lockout ticker for Recovery mode
    LaunchedEffect(lockoutDeadlineElapsedMs) {
        if (lockoutDeadlineElapsedMs <= 0L) {
            lockoutRemainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val remMs = lockoutDeadlineElapsedMs - SystemClock.elapsedRealtime()
            if (remMs <= 0L) {
                lockoutRemainingSec = 0
                lockoutDeadlineElapsedMs = 0L
                break
            }
            lockoutRemainingSec = ((remMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            delay(400L)
        }
    }

    val pendingAtMs = env?.pendingResetAtMs ?: 0L
    // Re-evaluate using monotonic clock (elapsedRealtime + BOOT_COUNT) on each clockTick (V-11)
    @Suppress("UNUSED_EXPRESSION")
    clockTick
    val cooldownRemainingMs = env?.let { VaultRepository.getRemainingResetCooldownMs(context, it) } ?: 0L
    val isCooldownScheduled = !isCorruptedEnvelope && pendingAtMs > 0L && cooldownRemainingMs > 0L
    val isReadyToWipe = isCorruptedEnvelope ||
        (env != null && (!env.resetCooldownEnabled || (pendingAtMs > 0L && cooldownRemainingMs == 0L)))

    // Refresh cooldown clock every 15s while screen is visible
    LaunchedEffect(showDeleteMode, isCooldownScheduled) {
        while (showDeleteMode && isCooldownScheduled) {
            delay(15_000L)
            clockTick++
        }
    }

    // 5-second deliberate delay before destructive wipe button can be clicked
    LaunchedEffect(showDeleteMode, isReadyToWipe) {
        if (showDeleteMode && isReadyToWipe) {
            countdownSec = 5
            while (countdownSec > 0) {
                delay(1000L)
                countdownSec--
            }
        }
    }

    fun requireDeviceOwnerAuth(onAuthenticated: () -> Unit) {
        val title = context.getString(R.string.vault_reset_device_auth_title)
        val subtitle = context.getString(R.string.vault_reset_device_auth_subtitle)
        val secureNow = VaultBiometrics.isDeviceSecure(context)
        deviceSecure = secureNow
        if (!secureNow) {
            // M-03: Never bypass device-owner authentication on unsecured devices.
            Toast.makeText(context, R.string.vault_reset_no_device_lock_warn, Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activeAuthCancellation?.cancel()
            setAuthOverlay(true)
            activeAuthCancellation = VaultBiometrics.authenticateDeviceOwnerApi30Plus(
                context = context,
                title = title,
                subtitle = subtitle,
                onSuccess = {
                    activeAuthCancellation = null
                    setAuthOverlay(false)
                    onAuthenticated()
                },
                onFailure = {
                    activeAuthCancellation = null
                    setAuthOverlay(false)
                    Toast.makeText(context, R.string.vault_reset_auth_failed, Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            val intent = VaultBiometrics.createLegacyDeviceCredentialIntent(context, title, subtitle)
            if (intent != null) {
                pendingAuthAction = onAuthenticated
                setAuthOverlay(true)
                legacyAuthLauncher.launch(intent)
            } else {
                // Fail closed when device reports secure lock screen but credential intent is unavailable.
                Toast.makeText(context, R.string.vault_reset_auth_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun executeWipeAndCreateNew() {
        isWiping = true
        scope.launch {
            runCatching {
                if (isCorruptedEnvelope) {
                    VaultRepository.forceResetCorruptedVault(context)
                } else {
                    VaultRepository.resetAndWipeForNewVault(context)
                }
            }.onSuccess { wipeResult ->
                isWiping = false
                if (!wipeResult.allClean) {
                    Toast.makeText(context, R.string.vault_wipe_incomplete_warn, Toast.LENGTH_LONG).show()
                    return@onSuccess
                }
                onStateChanged()
                onResetComplete()
            }.onFailure {
                isWiping = false
                Toast.makeText(context, it.message ?: "Reset failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun submitRecovery() {
        if (isRecovering || lockoutRemainingSec > 0 || isCorruptedEnvelope) return
        val nwSeq = newPasswordState.text
        val cfSeq = confirmPasswordState.text

        val phChars = phraseState.readChars()
        val nwChars = CharArray(nwSeq.length) { i -> nwSeq[i] }
        val cfChars = CharArray(cfSeq.length) { i -> cfSeq[i] }

        if (phChars.none { !it.isWhitespace() } || !VaultKeyfile.isValidBip39PhraseChars(phChars)) {
            phChars.fill('\u0000')
            nwChars.fill('\u0000')
            cfChars.fill('\u0000')
            recoveryError = context.getString(R.string.vault_recovery_phrase_invalid)
            return
        }
        if (!VaultPasswordPolicy.accepts(nwChars)) {
            phChars.fill('\u0000')
            nwChars.fill('\u0000')
            cfChars.fill('\u0000')
            recoveryError = context.getString(R.string.vault_password_requirements)
            return
        }
        if (!nwChars.contentEquals(cfChars)) {
            phChars.fill('\u0000')
            nwChars.fill('\u0000')
            cfChars.fill('\u0000')
            recoveryError = context.getString(R.string.vault_password_mismatch)
            return
        }
        cfChars.fill('\u0000')
        recoveryError = null
        isRecovering = true

        scope.launch {
            val result = try {
                runCatching {
                    VaultRepository.recoverWithPhraseAndSetPassword(context, phChars, nwChars)
                }
            } finally {
                phChars.fill('\u0000')
                nwChars.fill('\u0000')
            }
            isRecovering = false
            result.onSuccess { res ->
                when (res) {
                    is VaultRepository.PhraseRecoveryResult.Success -> {
                        wipeSensitiveInputs()
                        onStateChanged()
                        Toast.makeText(
                            context,
                            R.string.vault_forgot_recovered_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                        onRecovered()
                    }
                    is VaultRepository.PhraseRecoveryResult.LockedOut -> {
                        lockoutDeadlineElapsedMs = SystemClock.elapsedRealtime() + res.remainingMs
                        recoveryError = null
                    }
                    is VaultRepository.PhraseRecoveryResult.InvalidPhrase -> {
                        envelope = withContext(Dispatchers.IO) {
                            VaultRepository.loadEnvelopeOrNull(context)
                        }
                        onStateChanged()
                        if (res.autoWiped) {
                            wipeSensitiveInputs()
                            Toast.makeText(context, R.string.vault_auto_wiped, Toast.LENGTH_LONG).show()
                            onResetComplete()
                        } else if (res.pendingAutoWipeScheduled) {
                            recoveryError = context.getString(
                                R.string.vault_auto_wipe_pending_scheduled,
                                formatVaultCooldownRemaining(res.pendingAutoWipeRemainingMs)
                            )
                            if (res.backoffMs > 0L) {
                                lockoutDeadlineElapsedMs = SystemClock.elapsedRealtime() + res.backoffMs
                            }
                        } else {
                            recoveryError = res.remainingBeforeWipe?.let {
                                context.getString(R.string.vault_wrong_password_remaining, it)
                            } ?: context.getString(R.string.vault_recovery_phrase_invalid)
                            if (res.backoffMs > 0L) {
                                lockoutDeadlineElapsedMs = SystemClock.elapsedRealtime() + res.backoffMs
                            }
                        }
                    }
                    is VaultRepository.PhraseRecoveryResult.PasswordTooShort -> {
                        recoveryError = context.getString(R.string.vault_password_requirements)
                    }
                }
            }.onFailure { err ->
                recoveryError = err.message ?: context.getString(R.string.vault_recovery_phrase_invalid)
            }
        }
    }

    val busyNow = isWiping || isRecovering || isUpdatingResetState
    val accentColor = if (showDeleteMode) cs.error else cs.primary
    val badgeContainer = if (showDeleteMode) cs.errorContainer else cs.primaryContainer
    val badgeOnContainer = if (showDeleteMode) cs.onErrorContainer else cs.onPrimaryContainer

    val primaryInteractionSource = remember { MutableInteractionSource() }
    val primaryPressed by primaryInteractionSource.collectIsPressedAsState()
    val primaryScale by animateFloatAsState(
        targetValue = if (primaryPressed && !busyNow) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = 0.55f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "vault_forgot_cta_scale",
    )

    val scrollState = rememberScrollState()
    LaunchedEffect(showDeleteMode) {
        scrollState.scrollTo(0)
    }

    Dialog(
        onDismissRequest = { if (!busyNow) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = !busyNow,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        HardenComposeDialogWindow(protectScreenshots = true)
        val dialogView = LocalView.current
        SideEffect {
            (dialogView.parent as? DialogWindowProvider)?.window?.let { win ->
                win.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                win.setDimAmount(0f)
                @Suppress("DEPRECATION")
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }

        VaultNoPersonalizedLearningProvider {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.surface),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(accentColor.copy(alpha = 0.16f), Color.Transparent)
                            )
                        )
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .verticalScroll(scrollState)
                        .padding(horizontal = 22.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        LiquidGlassIconButton(
                            onClick = { if (!busyNow) onDismiss() },
                            glowColor = accentColor,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_back),
                                contentDescription = stringResource(R.string.back),
                                tint = cs.onSurface,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(accentColor.copy(alpha = 0.28f), Color.Transparent)
                                ),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(74.dp)
                                .clip(CircleShape)
                                .background(badgeContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (showDeleteMode) R.drawable.baseline_delete_24 else R.drawable.baseline_security_24
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(34.dp),
                                tint = badgeOnContainer,
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    Text(
                        text = stringResource(
                            if (showDeleteMode) R.string.vault_reset_title else R.string.vault_forgot_title
                        ),
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(Modifier.height(8.dp))

                    Text(
                        text = stringResource(
                            when {
                                isCorruptedEnvelope -> R.string.vault_corrupted_reset_intro
                                showDeleteMode -> R.string.vault_forgot_delete_intro
                                else -> R.string.vault_forgot_recovery_intro
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )

                    Spacer(Modifier.height(24.dp))

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(28.dp),
                        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
                        border = BorderStroke(
                            1.dp,
                            if (showDeleteMode) cs.error.copy(alpha = 0.28f) else cs.outlineVariant.copy(alpha = 0.45f),
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(22.dp),
                        ) {
                            if (!showDeleteMode) {
                                val fieldColors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = cs.primary,
                                    unfocusedBorderColor = cs.outlineVariant,
                                    focusedLabelColor = cs.primary,
                                    cursorColor = cs.primary,
                                )

                                RecoveryWords(phraseState, lockoutRemainingSec == 0 && !isRecovering)

                                Spacer(Modifier.height(14.dp))

                                Text(
                                    text = stringResource(R.string.vault_password_requirements),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )

                                Spacer(Modifier.height(6.dp))

                                OutlinedSecureTextField(
                                    state = newPasswordState,
                                    enabled = lockoutRemainingSec == 0 && !isRecovering,
                                    label = {
                                        Text(
                                            text = stringResource(R.string.vault_new_password_hint),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    textObfuscationMode = passwordDisplay(newPasswordState, newPasswordVisible),
                                    keyboardOptions = KeyboardOptions(
                                        autoCorrectEnabled = false,
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Next,
                                    ),
                                    trailingIcon = {
                                        IconButton(
                                            onClick = { newPasswordVisible = !newPasswordVisible },
                                            enabled = !isRecovering,
                                        ) {
                                            Icon(
                                                painter = painterResource(
                                                    if (newPasswordVisible) R.drawable.baseline_disabled_visible_24 else R.drawable.ic_lock
                                                ),
                                                contentDescription = null,
                                                tint = cs.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                Spacer(Modifier.height(14.dp))

                                OutlinedSecureTextField(
                                    state = confirmPasswordState,
                                    enabled = lockoutRemainingSec == 0 && !isRecovering,
                                    label = {
                                        Text(
                                            text = stringResource(R.string.vault_confirm_password_hint),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    textObfuscationMode = passwordDisplay(confirmPasswordState, confirmPasswordVisible),
                                    keyboardOptions = KeyboardOptions(
                                        autoCorrectEnabled = false,
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done,
                                    ),
                                    onKeyboardAction = KeyboardActionHandler { submitRecovery() },
                                    trailingIcon = {
                                        IconButton(
                                            onClick = { confirmPasswordVisible = !confirmPasswordVisible },
                                            enabled = !isRecovering,
                                        ) {
                                            Icon(
                                                painter = painterResource(
                                                    if (confirmPasswordVisible) R.drawable.baseline_disabled_visible_24 else R.drawable.ic_lock
                                                ),
                                                contentDescription = null,
                                                tint = cs.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                if (lockoutRemainingSec > 0) {
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = stringResource(R.string.vault_locked_out, lockoutRemainingSec),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = cs.error,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else if (!recoveryError.isNullOrBlank()) {
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = recoveryError!!,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = cs.error,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                Spacer(Modifier.height(22.dp))

                                val hasPhrase = phraseState.isValid
                                val hasNewPw = newPasswordState.text.length >= VaultPasswordPolicy.MIN_LENGTH
                                val hasConfirm = confirmPasswordState.text.length >= VaultPasswordPolicy.MIN_LENGTH
                                val canRecover = !isRecovering && lockoutRemainingSec == 0 && hasPhrase && hasNewPw && hasConfirm

                                Button(
                                    onClick = { submitRecovery() },
                                    enabled = canRecover,
                                    interactionSource = primaryInteractionSource,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                        disabledContainerColor = cs.primary.copy(alpha = 0.45f),
                                        disabledContentColor = cs.onPrimary.copy(alpha = 0.80f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .graphicsLayer {
                                            scaleX = primaryScale
                                            scaleY = primaryScale
                                        },
                                    shape = RoundedCornerShape(50),
                                ) {
                                    if (isRecovering) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                color = cs.onPrimary,
                                                strokeWidth = 2.4.dp,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                text = stringResource(R.string.vault_forgot_recovering),
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = stringResource(R.string.vault_forgot_recover_button),
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            } else {
                                if (!deviceSecure) {
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = cs.errorContainer.copy(alpha = 0.55f),
                                        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.35f)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vault_reset_no_device_lock_warn),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                color = cs.onErrorContainer,
                                            )
                                            Spacer(Modifier.height(10.dp))
                                            OutlinedButton(
                                                onClick = {
                                                    setAuthOverlay(true)
                                                    runCatching {
                                                        context.startActivity(
                                                            Intent(Settings.ACTION_SECURITY_SETTINGS)
                                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        )
                                                    }.onFailure {
                                                        setAuthOverlay(false)
                                                    }
                                                },
                                                shape = RoundedCornerShape(50),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(46.dp),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.vault_reset_open_security_settings),
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(16.dp))
                                }

                                when {
                                    isWiping -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp),
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(22.dp),
                                                strokeWidth = 2.5.dp,
                                                color = cs.error,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                text = stringResource(R.string.vault_reset_wiping),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onSurface,
                                            )
                                        }
                                    }

                                    isCooldownScheduled -> {
                                        val remStr = formatVaultCooldownRemaining(cooldownRemainingMs)
                                        Surface(
                                            shape = RoundedCornerShape(18.dp),
                                            color = cs.primaryContainer.copy(alpha = 0.55f),
                                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vault_reset_scheduled_banner, remStr),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(16.dp),
                                            )
                                        }
                                        Spacer(Modifier.height(20.dp))
                                        OutlinedButton(
                                            onClick = {
                                                if (busyNow) return@OutlinedButton
                                                isUpdatingResetState = true
                                                scope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        VaultRepository.cancelPendingReset(context)
                                                    }
                                                    envelope = withContext(Dispatchers.IO) {
                                                        VaultRepository.loadEnvelopeOrNull(context)
                                                    }
                                                    isUpdatingResetState = false
                                                    onStateChanged()
                                                    Toast.makeText(
                                                        context,
                                                        R.string.vault_reset_cancelled_toast,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    onDismiss()
                                                }
                                            },
                                            enabled = !busyNow,
                                            shape = RoundedCornerShape(50),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(52.dp),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vault_reset_cancel_button),
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }

                                    isReadyToWipe -> {
                                        if (isCorruptedEnvelope) {
                                            Surface(
                                                shape = RoundedCornerShape(18.dp),
                                                color = cs.errorContainer.copy(alpha = 0.50f),
                                                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.30f)),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.vault_corrupted_reset_banner),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = cs.onErrorContainer,
                                                    modifier = Modifier.padding(14.dp),
                                                )
                                            }
                                            Spacer(Modifier.height(14.dp))
                                        }
                                        Text(
                                            text = stringResource(R.string.vault_reset_type_prompt),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = cs.onSurface,
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        OutlinedTextField(
                                            value = confirmText,
                                            onValueChange = { confirmText = it },
                                            label = { Text(stringResource(R.string.vault_reset_type_hint)) },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(
                                                capitalization = KeyboardCapitalization.Characters,
                                                autoCorrectEnabled = false,
                                                keyboardType = KeyboardType.Text,
                                            ),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = cs.error,
                                                unfocusedBorderColor = cs.outlineVariant,
                                                focusedLabelColor = cs.error,
                                                cursorColor = cs.error,
                                            ),
                                            shape = RoundedCornerShape(16.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Spacer(Modifier.height(22.dp))
                                        val phraseMatches = confirmText.trim().equals(CONFIRM_PHRASE, ignoreCase = false)
                                        val canExecute = !busyNow && deviceSecure && phraseMatches && countdownSec == 0
                                        Button(
                                            onClick = {
                                                requireDeviceOwnerAuth {
                                                    executeWipeAndCreateNew()
                                                }
                                            },
                                            enabled = canExecute,
                                            interactionSource = primaryInteractionSource,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = cs.error,
                                                contentColor = cs.onError,
                                                disabledContainerColor = cs.onSurface.copy(alpha = 0.12f),
                                                disabledContentColor = cs.onSurface.copy(alpha = 0.38f),
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(54.dp)
                                                .graphicsLayer {
                                                    scaleX = primaryScale
                                                    scaleY = primaryScale
                                                },
                                            shape = RoundedCornerShape(50),
                                        ) {
                                            Text(
                                                text = if (countdownSec > 0) {
                                                    stringResource(R.string.vault_reset_wait_countdown, countdownSec)
                                                } else {
                                                    stringResource(R.string.vault_reset_wipe_now_button)
                                                },
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }

                                    else -> {
                                        Surface(
                                            shape = RoundedCornerShape(18.dp),
                                            color = cs.primaryContainer.copy(alpha = 0.50f),
                                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.25f)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vault_reset_cooldown_notice),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(16.dp),
                                            )
                                        }
                                        Spacer(Modifier.height(22.dp))
                                        Button(
                                            onClick = {
                                                requireDeviceOwnerAuth {
                                                    isUpdatingResetState = true
                                                    scope.launch {
                                                        val scheduled = withContext(Dispatchers.IO) {
                                                            VaultRepository.scheduleResetCooldown(context)
                                                        }
                                                        envelope = withContext(Dispatchers.IO) {
                                                            VaultRepository.loadEnvelopeOrNull(context)
                                                        }
                                                        isUpdatingResetState = false
                                                        clockTick++
                                                        onStateChanged()
                                                        if (scheduled != null) {
                                                            Toast.makeText(
                                                                context,
                                                                R.string.vault_reset_scheduled_toast,
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        } else {
                                                            Toast.makeText(
                                                                context,
                                                                R.string.vault_reset_no_device_lock_warn,
                                                                Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                    }
                                                }
                                            },
                                            enabled = !busyNow && deviceSecure,
                                            interactionSource = primaryInteractionSource,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = cs.error,
                                                contentColor = cs.onError,
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(54.dp)
                                                .graphicsLayer {
                                                    scaleX = primaryScale
                                                    scaleY = primaryScale
                                                },
                                            shape = RoundedCornerShape(50),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.vault_reset_schedule_button),
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!busyNow && !isCorruptedEnvelope) {
                        Spacer(Modifier.height(14.dp))
                        if (!showDeleteMode) {
                            TextButton(
                                onClick = {
                                    recoveryError = null
                                    confirmText = ""
                                    wipeSensitiveInputs()
                                    showDeleteMode = true
                                },
                                shape = RoundedCornerShape(50),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_delete_24),
                                    contentDescription = null,
                                    tint = cs.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.vault_forgot_delete_instead),
                                    color = cs.error,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        } else {
                            TextButton(
                                onClick = { showDeleteMode = false },
                                shape = RoundedCornerShape(50),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_security_24),
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.vault_forgot_back_to_recovery),
                                    color = cs.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}
