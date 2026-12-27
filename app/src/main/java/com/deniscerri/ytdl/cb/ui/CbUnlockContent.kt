package com.deniscerri.ytdl.cb.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbAuthMode
import com.deniscerri.ytdl.ui.compose.settings.GlassIconButton
import com.deniscerri.ytdl.ui.compose.vault.passwordDisplay
import com.deniscerri.ytdl.ui.compose.vault.wipeAndClear

/**
 * Unlock & Recovery screen for Confidential Browser.
 *
 * - In [CbAuthMode.STANDALONE], verifies password via Argon2id or recovers via 12-word BIP-39 phrase.
 * - In [CbAuthMode.LINKED_TO_VAULT], offers 1-tap handoff back through Private Vault unlock.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CbUnlockContent(
    authMode: CbAuthMode,
    isBusy: Boolean,
    errorText: String?,
    lockoutRemainingMs: Long,
    onUnlockStandalone: (passwordChars: CharArray) -> Unit,
    onRecoverStandalone: (phraseChars: CharArray, newPasswordChars: CharArray) -> Unit,
    onUnlockWithPrivateVault: () -> Unit,
    onResetBrowserData: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var recoveryMode by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    var showConfirmReset by remember { mutableStateOf(false) }

    val passwordState = rememberTextFieldState()
    val recoveryPhraseState = rememberTextFieldState()
    val newPasswordState = rememberTextFieldState()
    val confirmNewPasswordState = rememberTextFieldState()
    var localError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            passwordState.wipeAndClear()
            recoveryPhraseState.wipeAndClear()
            newPasswordState.wipeAndClear()
            confirmNewPasswordState.wipeAndClear()
        }
    }

    val isLockedOut = lockoutRemainingMs > 0L

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            GlassIconButton(
                onClick = {
                    if (recoveryMode) {
                        recoveryMode = false
                        localError = null
                    } else {
                        onBack()
                    }
                },
                glowColor = MaterialTheme.colorScheme.primary,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_back),
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = if (recoveryMode) "Recover Browser" else "Confidential Browser",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.size(44.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(if (recoveryMode) R.drawable.ic_key else R.drawable.ic_cb_browser),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(38.dp),
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = when {
                    recoveryMode -> "Enter 12-Word Recovery Phrase"
                    else -> "Unlock Confidential Browser"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = when {
                    authMode == CbAuthMode.LINKED_TO_VAULT ->
                        "Authenticate to open your isolated RAM browsing session."
                    recoveryMode ->
                        "Enter the 12 words saved during setup and choose a new password to preserve encrypted sessions."
                    else ->
                        "RAM-only private browsing with encrypted cookies & storage."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(24.dp))

            if (authMode == CbAuthMode.LINKED_TO_VAULT) {
                Button(
                    onClick = onUnlockWithPrivateVault,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_lock),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("Unlock", fontWeight = FontWeight.SemiBold)
                }
            } else if (!recoveryMode) {
                val obfuscation = passwordDisplay(passwordState, showPassword)
                OutlinedSecureTextField(
                    state = passwordState,
                    textObfuscationMode = obfuscation,
                    enabled = !isBusy && !isLockedOut,
                    label = { Text("Browser Password") },
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(if (showPassword) "Hide" else "Show")
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = {
                        if (!isBusy && !isLockedOut && passwordState.text.isNotEmpty()) {
                            val chars = CharArray(passwordState.text.length) { passwordState.text[it] }
                            passwordState.wipeAndClear()
                            onUnlockStandalone(chars)
                        }
                    },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val chars = CharArray(passwordState.text.length) { passwordState.text[it] }
                        passwordState.wipeAndClear()
                        onUnlockStandalone(chars)
                    },
                    enabled = !isBusy && !isLockedOut && passwordState.text.isNotEmpty(),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text("Unlock", fontWeight = FontWeight.SemiBold)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = { recoveryMode = true; localError = null }) {
                        Text("Forgot password?")
                    }
                    TextButton(onClick = { showConfirmReset = !showConfirmReset }) {
                        Text("Reset browser", color = MaterialTheme.colorScheme.error)
                    }
                }

                if (showConfirmReset) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "Wipe Confidential Browser?",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Permanently deletes encrypted browser cookies, bookmarks, and settings. Your Private Vault videos are untouched.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(10.dp))
                            FilledTonalButton(onClick = onResetBrowserData) {
                                Text("Confirm Wipe & Start Fresh")
                            }
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    state = recoveryPhraseState,
                    enabled = !isBusy && !isLockedOut,
                    label = { Text("12-word recovery phrase (space-separated)") },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                val newObf = passwordDisplay(newPasswordState, showPassword)
                OutlinedSecureTextField(
                    state = newPasswordState,
                    textObfuscationMode = newObf,
                    enabled = !isBusy && !isLockedOut,
                    label = { Text("New Password (min 8 chars)") },
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(if (showPassword) "Hide" else "Show")
                        }
                    },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                val confObf = passwordDisplay(confirmNewPasswordState, showPassword)
                OutlinedSecureTextField(
                    state = confirmNewPasswordState,
                    textObfuscationMode = confObf,
                    enabled = !isBusy && !isLockedOut,
                    label = { Text("Confirm New Password") },
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val phrase = CharArray(recoveryPhraseState.text.length) { recoveryPhraseState.text[it] }
                        val newPwd = CharArray(newPasswordState.text.length) { newPasswordState.text[it] }
                        val confPwd = CharArray(confirmNewPasswordState.text.length) { confirmNewPasswordState.text[it] }
                        val wordCount = String(phrase).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.size
                        when {
                            wordCount != 12 -> {
                                phrase.fill('\u0000'); newPwd.fill('\u0000'); confPwd.fill('\u0000')
                                localError = "Please enter all 12 recovery words."
                            }
                            newPwd.size < 8 -> {
                                phrase.fill('\u0000'); newPwd.fill('\u0000'); confPwd.fill('\u0000')
                                localError = "New password must be at least 8 characters."
                            }
                            !newPwd.contentEquals(confPwd) -> {
                                phrase.fill('\u0000'); newPwd.fill('\u0000'); confPwd.fill('\u0000')
                                localError = "Passwords do not match."
                            }
                            else -> {
                                confPwd.fill('\u0000')
                                localError = null
                                recoveryPhraseState.wipeAndClear()
                                newPasswordState.wipeAndClear()
                                confirmNewPasswordState.wipeAndClear()
                                onRecoverStandalone(phrase, newPwd)
                            }
                        }
                    },
                    enabled = !isBusy && !isLockedOut,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text("Recover & Set New Password", fontWeight = FontWeight.SemiBold)
                }
            }

            if (isLockedOut) {
                Spacer(Modifier.height(12.dp))
                val secs = ((lockoutRemainingMs + 999L) / 1000L).coerceAtLeast(1L)
                Text(
                    text = "Too many attempts. Try again in ${secs}s.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium,
                )
            }

            val shownError = localError ?: errorText
            if (!shownError.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = shownError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
