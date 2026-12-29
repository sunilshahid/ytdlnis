package com.deniscerri.ytdl.ui.compose.vault

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import com.deniscerri.ytdl.vault.VaultPasswordPolicy
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import com.deniscerri.ytdl.vault.VaultSettings

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VaultSetupContent(
    errorMessage: String?,
    onCreateVault: (passwordChars: CharArray, confirmChars: CharArray, autoWipeThreshold: Int) -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
    busyLabel: String = "",
    isBlackout: Boolean = false,
    onBackClick: (() -> Unit)? = null,
) {
    // Non-saveable TextFieldState avoids saving passwords to SavedStateHandle / InstanceState.
    val passwordState = remember { TextFieldState() }
    val confirmState = remember { TextFieldState() }
    var passwordVisible by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    var selectedAutoWipe by remember { mutableIntStateOf(VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD) }
    var localHintError by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                passwordVisible = false
                confirmVisible = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            passwordState.wipeAndClear()
            confirmState.wipeAndClear()
        }
    }

    LaunchedEffect(isBlackout) {
        if (isBlackout) {
            passwordVisible = false
            confirmVisible = false
            passwordState.wipeAndClear()
            confirmState.wipeAndClear()
        }
    }

    LaunchedEffect(passwordState.text, confirmState.text) {
        if (localHintError != null) localHintError = null
    }

    val cs = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && !isBusy) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = 0.55f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "vault_create_btn_scale"
    )

    val tooShortMsg = stringResource(R.string.vault_password_requirements)
    val mismatchMsg = stringResource(R.string.vault_password_mismatch)

    fun submitVaultCreation() {
        if (isBusy) return
        val pwSeq = passwordState.text
        val cfSeq = confirmState.text
        val pwChars = CharArray(pwSeq.length) { i -> pwSeq[i] }
        val cfChars = CharArray(cfSeq.length) { i -> cfSeq[i] }
        when {
            !VaultPasswordPolicy.accepts(pwChars) -> {
                pwChars.fill('\u0000')
                cfChars.fill('\u0000')
                localHintError = tooShortMsg
            }
            !pwChars.contentEquals(cfChars) -> {
                pwChars.fill('\u0000')
                cfChars.fill('\u0000')
                localHintError = mismatchMsg
            }
            else -> {
                localHintError = null
                passwordState.wipeAndClear()
                confirmState.wipeAndClear()
                onCreateVault(pwChars, cfChars, selectedAutoWipe)
            }
        }
    }

    val displayedError = localHintError ?: errorMessage

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surface)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(cs.primary.copy(alpha = 0.16f), Color.Transparent)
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
                    Spacer(Modifier.height(if (onBackClick != null) 8.dp else 18.dp))

            Box(
                modifier = Modifier
                    .size(96.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(cs.primary.copy(alpha = 0.28f), Color.Transparent)
                        ),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(74.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_lock),
                        contentDescription = null,
                        modifier = Modifier.size(34.dp),
                        tint = cs.onPrimaryContainer
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Text(
                text = stringResource(R.string.vault_setup_title),
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                color = cs.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.vault_setup_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp)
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
                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = cs.primary,
                        unfocusedBorderColor = cs.outlineVariant,
                        focusedLabelColor = cs.primary,
                        cursorColor = cs.primary,
                    )

                    Text(stringResource(R.string.vault_password_requirements), style = MaterialTheme.typography.bodySmall)

                    OutlinedSecureTextField(
                        state = passwordState,
                        enabled = !isBusy,
                        label = {
                            Text(
                                text = stringResource(R.string.vault_password_hint),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        textObfuscationMode = passwordDisplay(passwordState, passwordVisible),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Next
                        ),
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
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    )

                    Spacer(Modifier.height(14.dp))

                    OutlinedSecureTextField(
                        state = confirmState,
                        enabled = !isBusy,
                        label = {
                            Text(
                                text = stringResource(R.string.vault_confirm_password_hint),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        textObfuscationMode = passwordDisplay(confirmState, confirmVisible),
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        onKeyboardAction = KeyboardActionHandler { submitVaultCreation() },
                        trailingIcon = {
                            IconButton(
                                onClick = { confirmVisible = !confirmVisible },
                                enabled = !isBusy
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (confirmVisible) R.drawable.baseline_disabled_visible_24 else R.drawable.ic_lock
                                    ),
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant
                                )
                            }
                        },
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    )

                    Spacer(Modifier.height(16.dp))

                    Text(
                        text = stringResource(R.string.vault_setup_auto_wipe_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vault_setup_auto_wipe_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    val autoWipeChoices = listOf(
                        0 to stringResource(R.string.vault_auto_wipe_off),
                        5 to "5",
                        10 to "10",
                        20 to "20",
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        autoWipeChoices.forEachIndexed { idx, (attempts, label) ->
                            val shapes = when (idx) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                autoWipeChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            }
                            ToggleButton(
                                checked = selectedAutoWipe == attempts,
                                onCheckedChange = { if (!isBusy) selectedAutoWipe = attempts },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                                shapes = shapes,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                                colors = ToggleButtonDefaults.colors(
                                    containerColor = cs.surfaceContainer,
                                    contentColor = cs.onSurfaceVariant,
                                    checkedContainerColor = cs.primaryContainer,
                                    checkedContentColor = cs.onPrimaryContainer,
                                ),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selectedAutoWipe == attempts) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    if (!displayedError.isNullOrBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = displayedError,
                            color = cs.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(Modifier.height(22.dp))

                    Button(
                        onClick = { submitVaultCreation() },
                        enabled = !isBusy,
                        interactionSource = interactionSource,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                            disabledContainerColor = cs.primary.copy(alpha = 0.55f),
                            disabledContentColor = cs.onPrimary.copy(alpha = 0.85f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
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
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = busyLabel.ifBlank { stringResource(R.string.vault_creating_vault) },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.vault_create_button),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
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
