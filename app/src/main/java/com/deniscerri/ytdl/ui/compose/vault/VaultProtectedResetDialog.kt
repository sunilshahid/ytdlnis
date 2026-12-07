package com.deniscerri.ytdl.ui.compose.vault

import android.app.Activity
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.vault.VaultBiometrics
import com.deniscerri.ytdl.vault.VaultRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CONFIRM_PHRASE = "DELETE VAULT"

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
 * Multi-layer anti-sabotage Vault reset dialog for forgotten Master Passwords:
 * 1. Mandatory OS Device Owner Authentication (PIN/Pattern/Password/Biometrics) on Android 7–16.
 * 2. Optional 24-hour safety cooldown (ON by default) that auto-cancels on normal vault unlock
 *    and posts zero notifications.
 * 3. Deliberate 5-second countdown + typed "DELETE VAULT" confirmation before wiping.
 */
@Composable
fun VaultProtectedResetDialog(
    onDismiss: () -> Unit,
    onResetComplete: () -> Unit,
    onAuthOverlayStateChange: (Boolean) -> Unit = {},
    onStateChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme

    var envelope by remember { mutableStateOf(VaultRepository.loadEnvelopeOrNull(context)) }
    var clockTick by remember { mutableIntStateOf(0) }
    var confirmText by remember { mutableStateOf("") }
    var countdownSec by remember { mutableIntStateOf(5) }
    var isWiping by remember { mutableStateOf(false) }
    var pendingAuthAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val deviceSecure = remember(context) { VaultBiometrics.isDeviceSecure(context) }

    val legacyAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        onAuthOverlayStateChange(false)
        val action = pendingAuthAction
        pendingAuthAction = null
        if (result.resultCode == Activity.RESULT_OK) {
            action?.invoke()
        } else {
            Toast.makeText(context, R.string.vault_reset_auth_failed, Toast.LENGTH_SHORT).show()
        }
    }

    val env = envelope
    if (env == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val pendingAtMs = env.pendingResetAtMs
    // Re-evaluate using monotonic clock (elapsedRealtime + BOOT_COUNT) on each clockTick (V-11)
    @Suppress("UNUSED_EXPRESSION")
    clockTick
    val cooldownRemainingMs = VaultRepository.getRemainingResetCooldownMs(context, env)
    val isCooldownScheduled = pendingAtMs > 0L && cooldownRemainingMs > 0L
    val isReadyToWipe = !env.resetCooldownEnabled || (pendingAtMs > 0L && cooldownRemainingMs == 0L)

    // Refresh cooldown clock every 15s while dialog is visible
    LaunchedEffect(isCooldownScheduled) {
        while (isCooldownScheduled) {
            delay(15_000L)
            clockTick++
        }
    }

    // 5-second deliberate delay before destructive wipe button can be clicked
    LaunchedEffect(isReadyToWipe) {
        if (isReadyToWipe) {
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
        if (!deviceSecure) {
            onAuthenticated()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            onAuthOverlayStateChange(true)
            VaultBiometrics.authenticateDeviceOwnerApi30Plus(
                context = context,
                title = title,
                subtitle = subtitle,
                onSuccess = {
                    onAuthOverlayStateChange(false)
                    onAuthenticated()
                },
                onFailure = {
                    onAuthOverlayStateChange(false)
                    Toast.makeText(context, R.string.vault_reset_auth_failed, Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            val intent = VaultBiometrics.createLegacyDeviceCredentialIntent(context, title, subtitle)
            if (intent != null) {
                pendingAuthAction = onAuthenticated
                onAuthOverlayStateChange(true)
                legacyAuthLauncher.launch(intent)
            } else {
                onAuthenticated()
            }
        }
    }

    fun executeWipeAndCreateNew() {
        isWiping = true
        scope.launch {
            runCatching {
                VaultRepository.resetAndWipeForNewVault(context)
            }.onSuccess {
                isWiping = false
                onStateChanged()
                onResetComplete()
            }.onFailure {
                isWiping = false
                Toast.makeText(context, it.message ?: "Reset failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isWiping) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isWiping,
            dismissOnClickOutside = !isWiping,
            securePolicy = SecureFlagPolicy.SecureOn
        ),
        icon = {
            Icon(
                painter = painterResource(R.drawable.baseline_security_24),
                contentDescription = null,
                tint = cs.error,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Text(
                text = stringResource(R.string.vault_reset_title),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.vault_reset_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )

                if (!deviceSecure) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.vault_reset_no_device_lock_warn),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error
                    )
                }

                Spacer(Modifier.height(12.dp))

                when {
                    isWiping -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = cs.error
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.vault_reset_wiping),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface
                            )
                        }
                    }

                    isCooldownScheduled -> {
                        val remStr = formatVaultCooldownRemaining(cooldownRemainingMs)
                        Text(
                            text = stringResource(R.string.vault_reset_scheduled_banner, remStr),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary
                        )
                    }

                    isReadyToWipe -> {
                        Text(
                            text = stringResource(R.string.vault_reset_type_prompt),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = confirmText,
                            onValueChange = { confirmText = it },
                            label = { Text(stringResource(R.string.vault_reset_type_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Characters,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Text
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = cs.error,
                                focusedLabelColor = cs.error,
                                cursorColor = cs.error
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    else -> {
                        Text(
                            text = stringResource(R.string.vault_reset_cooldown_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.primary
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!isWiping) {
                when {
                    isCooldownScheduled -> {
                        OutlinedButton(
                            onClick = {
                                VaultRepository.cancelPendingReset(context)
                                envelope = VaultRepository.loadEnvelopeOrNull(context)
                                onStateChanged()
                                Toast.makeText(context, R.string.vault_reset_cancelled_toast, Toast.LENGTH_SHORT).show()
                                onDismiss()
                            },
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = stringResource(R.string.vault_reset_cancel_button),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    isReadyToWipe -> {
                        val phraseMatches = confirmText.trim().equals(CONFIRM_PHRASE, ignoreCase = false)
                        val canExecute = phraseMatches && countdownSec == 0
                        Button(
                            onClick = {
                                requireDeviceOwnerAuth {
                                    executeWipeAndCreateNew()
                                }
                            },
                            enabled = canExecute,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.error,
                                contentColor = cs.onError
                            ),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = if (countdownSec > 0) {
                                    stringResource(R.string.vault_reset_wait_countdown, countdownSec)
                                } else {
                                    stringResource(R.string.vault_reset_wipe_now_button)
                                },
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    else -> {
                        Button(
                            onClick = {
                                requireDeviceOwnerAuth {
                                    VaultRepository.scheduleResetCooldown(context)
                                    envelope = VaultRepository.loadEnvelopeOrNull(context)
                                    clockTick++
                                    onStateChanged()
                                    Toast.makeText(context, R.string.vault_reset_scheduled_toast, Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.error,
                                contentColor = cs.onError
                            ),
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                text = stringResource(R.string.vault_reset_schedule_button),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (!isWiping) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    )
}
