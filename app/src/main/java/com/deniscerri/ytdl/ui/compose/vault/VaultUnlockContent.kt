package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.LiquidGlassIconButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultUnlockContent(
    errorMessage: String?,
    lockoutSeconds: Int?,
    canBiometricUnlock: Boolean,
    onUnlockPassword: (passwordChars: CharArray, recoveryPhraseChars: CharArray?) -> Unit,
    onUnlockBiometric: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
    busyLabel: String = "",
    hasPendingReset: Boolean = false,
    pendingResetRemainingMs: Long = 0L,
    hasPendingAutoWipe: Boolean = false,
    pendingAutoWipeRemainingMs: Long = 0L,
    keyfileRequired: Boolean = false,
    selectedKeyfileLabel: String? = null,
    onPickKeyfile: (() -> Unit)? = null,
    onForgotPassword: (() -> Unit)? = null,
    allowPasswordManagerAutofill: Boolean = false,
    onCooldownElapsed: () -> Unit = {},
    isBlackout: Boolean = false,
    titleOverride: String? = null,
    onBackClick: (() -> Unit)? = null,
) {
    // Non-saveable TextFieldState avoids persisting passwords into SavedStateHandle / InstanceState.
    val passwordState = remember { TextFieldState() }
    var passwordVisible by remember { mutableStateOf(false) }
    var useRecoveryPhrase by remember { mutableStateOf(false) }
    val recoveryPhraseState = rememberRecoveryWords(allowLegacy = true)
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                passwordVisible = false
                recoveryPhraseState.clearText()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            passwordState.wipeAndClear()
            recoveryPhraseState.clearText()
        }
    }

    LaunchedEffect(isBlackout) {
        if (isBlackout) {
            passwordVisible = false
            passwordState.wipeAndClear()
            recoveryPhraseState.clearText()
        }
    }

    val cs = MaterialTheme.colorScheme
    val isLockedOut = (lockoutSeconds ?: 0) > 0
    val hasPasswordInput = passwordState.text.any { !it.isWhitespace() } &&
        (!useRecoveryPhrase || recoveryPhraseState.isValid)
    val interactionSource = remember { MutableInteractionSource() }
    val isUnlockPressed by interactionSource.collectIsPressedAsState()

    val unlockScale by animateFloatAsState(
        targetValue = if (isUnlockPressed && !isBusy && !isLockedOut) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = 0.55f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "unlock_scale"
    )

    fun submitUnlock() {
        if (isLockedOut || isBusy || !hasPasswordInput) return
        val pwSeq = passwordState.text
        val pwChars = CharArray(pwSeq.length) { i -> pwSeq[i] }
        passwordState.wipeAndClear()

        val phraseChars = if (useRecoveryPhrase) {
            recoveryPhraseState.readChars().also { recoveryPhraseState.clearText() }
        } else null

        onUnlockPassword(pwChars, phraseChars)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surface)
    ) {
        // Subtle palette-driven top glow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            (if (isLockedOut) cs.error else cs.primary).copy(alpha = 0.16f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
                .imePadding(),
        ) {
            if (onBackClick != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    LiquidGlassIconButton(
                        onClick = { if (!isBusy) onBackClick() },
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
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 480.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(if (onBackClick != null) 14.dp else 28.dp))

            // Expressive lock shield with ambient palette halo
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                (if (isLockedOut) cs.error else cs.primary).copy(alpha = 0.28f),
                                Color.Transparent
                            )
                        ),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(if (isLockedOut) cs.errorContainer else cs.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_lock),
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = if (isLockedOut) cs.onErrorContainer else cs.onPrimaryContainer
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Text(
                text = titleOverride ?: stringResource(R.string.vault_unlock_title),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = cs.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(28.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHigh),
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(22.dp)
                ) {
                    OutlinedSecureTextField(
                        state = passwordState,
                        label = {
                            Text(
                                text = stringResource(R.string.vault_password_hint),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        enabled = !isLockedOut && !isBusy,
                        textObfuscationMode = passwordDisplay(passwordState, passwordVisible),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        onKeyboardAction = KeyboardActionHandler { submitUnlock() },
                        trailingIcon = {
                            IconButton(
                                onClick = { passwordVisible = !passwordVisible },
                                enabled = !isBusy
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (passwordVisible) R.drawable.baseline_disabled_visible_24 else R.drawable.ic_lock
                                    ),
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = cs.primary,
                            unfocusedBorderColor = cs.outlineVariant,
                            focusedLabelColor = cs.primary,
                            cursorColor = cs.primary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { base ->
                                if (allowPasswordManagerAutofill) {
                                    base.semantics { contentType = ContentType.Password }
                                } else {
                                    base
                                }
                            },
                        shape = RoundedCornerShape(16.dp)
                    )

                    if (keyfileRequired) {
                        Spacer(Modifier.height(12.dp))
                        if (!useRecoveryPhrase) {
                            FilledTonalButton(
                                onClick = { if (!isBusy) onPickKeyfile?.invoke() },
                                enabled = !isLockedOut && !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_key),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = selectedKeyfileLabel ?: "Select 2FA keyfile",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                TextButton(
                                    onClick = { useRecoveryPhrase = true },
                                    enabled = !isBusy,
                                ) {
                                    Text(
                                        text = "Lost keyfile? Use recovery phrase",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary,
                                    )
                                }
                            }
                        } else {
                            RecoveryWords(recoveryPhraseState, !isLockedOut && !isBusy)
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                TextButton(
                                    onClick = {
                                        useRecoveryPhrase = false
                                        recoveryPhraseState.clearText()
                                    },
                                    enabled = !isBusy,
                                ) {
                                    Text(
                                        text = "Use keyfile instead",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = cs.primary,
                                    )
                                }
                            }
                        }
                    }

                    if (isLockedOut) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.vault_locked_out, lockoutSeconds ?: 0),
                            color = cs.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (!errorMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = errorMessage,
                            color = cs.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(Modifier.height(22.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { submitUnlock() },
                            enabled = !isLockedOut && !isBusy && hasPasswordInput,
                            interactionSource = interactionSource,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                                disabledContainerColor = cs.primary.copy(alpha = 0.45f),
                                disabledContentColor = cs.onPrimary.copy(alpha = 0.8f),
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .graphicsLayer {
                                    scaleX = unlockScale
                                    scaleY = unlockScale
                                },
                            shape = RoundedCornerShape(50)
                        ) {
                            if (isBusy) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = cs.onPrimary,
                                        strokeWidth = 2.4.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = busyLabel.ifBlank { stringResource(R.string.vault_unlock_button) },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.vault_unlock_button),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        if (canBiometricUnlock && !isLockedOut && !keyfileRequired) {
                            Spacer(Modifier.width(12.dp))
                            FilledTonalButton(
                                onClick = { if (!isBusy) onUnlockBiometric() },
                                enabled = !isBusy,
                                contentPadding = PaddingValues(0.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = cs.secondaryContainer,
                                    contentColor = cs.onSecondaryContainer,
                                ),
                                modifier = Modifier.size(54.dp),
                                shape = CircleShape
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.baseline_security_24),
                                    contentDescription = stringResource(R.string.vault_biometric_title),
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }

                    if (hasPendingAutoWipe) {
                        var rem by remember(pendingAutoWipeRemainingMs) { mutableStateOf(pendingAutoWipeRemainingMs) }
                        LaunchedEffect(pendingAutoWipeRemainingMs) {
                            if (pendingAutoWipeRemainingMs <= 0L) return@LaunchedEffect
                            val end = android.os.SystemClock.elapsedRealtime() + pendingAutoWipeRemainingMs
                            while (rem > 0L) {
                                kotlinx.coroutines.delay(1000L)
                                rem = (end - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                            }
                            onCooldownElapsed()
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = stringResource(
                                R.string.vault_auto_wipe_pending_banner,
                                formatVaultCooldownRemaining(rem)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (hasPendingReset) {
                        var rem by remember(pendingResetRemainingMs) {
                            mutableStateOf(pendingResetRemainingMs.coerceAtLeast(0L))
                        }
                        LaunchedEffect(pendingResetRemainingMs) {
                            if (pendingResetRemainingMs <= 0L) return@LaunchedEffect
                            val end = android.os.SystemClock.elapsedRealtime() + pendingResetRemainingMs
                            while (rem > 0L) {
                                kotlinx.coroutines.delay(1000L)
                                rem = (end - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                            }
                            onCooldownElapsed()
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = if (rem > 0L) {
                                stringResource(R.string.vault_reset_scheduled_banner, formatVaultCooldownRemaining(rem))
                            } else {
                                stringResource(R.string.vault_reset_ready_summary)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (onForgotPassword != null) {
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(
                                onClick = { if (!isBusy) onForgotPassword() },
                                enabled = !isBusy
                            ) {
                                Text(
                                    text = stringResource(R.string.vault_forgot_password),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.primary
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
