package com.deniscerri.ytdl.cb.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbAuthMode
import com.deniscerri.ytdl.cb.CbCryptoEngine
import com.deniscerri.ytdl.cb.CbDockPosition
import com.deniscerri.ytdl.cb.CbDownloadAction
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.cb.CbFireBehavior
import com.deniscerri.ytdl.cb.CbPublicMeta
import com.deniscerri.ytdl.cb.CbSearchEngine
import com.deniscerri.ytdl.cb.CbStorageMode
import com.deniscerri.ytdl.ui.compose.vault.passwordDisplay
import com.deniscerri.ytdl.ui.compose.vault.wipeAndClear

data class CbSetupSubmission(
    val publicMeta: CbPublicMeta,
    val encryptedSettings: CbEncryptedSettings,
    val standalonePasswordChars: CharArray? = null,
    val standaloneRecoveryPhraseChars: CharArray? = null,
)

/**
 * 4-step Material 3 Expressive setup wizard for Confidential Browser:
 * 1. Security & Access (Link with Private Vault vs Standalone password + 12-word recovery phrase)
 * 2. Cookies & Storage (Pure Ephemeral RAM-only vs Encrypted Session Vault)
 * 3. Layout, Search & Fire (Top vs Bottom dock preview, Search engine, Live suggestions OFF, Fire mode)
 * 4. Downloads & VPN (Config sheet vs Direct preset, Destination, VPN reminder / Kill-Switch)
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun CbSetupContent(
    privateVaultInitialized: Boolean,
    isBusy: Boolean,
    errorText: String?,
    onCompleteSetup: (CbSetupSubmission) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var step by remember { mutableIntStateOf(0) }
    var authMode by remember(privateVaultInitialized) {
        mutableStateOf(
            if (privateVaultInitialized) CbAuthMode.LINKED_TO_VAULT else CbAuthMode.STANDALONE
        )
    }

    // Standalone credentials
    val pwdState = rememberTextFieldState()
    val confirmPwdState = rememberTextFieldState()
    var showPwd by remember { mutableStateOf(false) }
    val recoveryWords = remember { CbCryptoEngine.generateRecoveryPhraseWords() }
    var recoverySavedConfirmed by remember { mutableStateOf(false) }

    // Step 2: Storage
    var storageMode by remember { mutableStateOf(CbStorageMode.EPHEMERAL) }
    var persistCookies by remember { mutableStateOf(true) }
    var persistBookmarks by remember { mutableStateOf(true) }
    var persistTabs by remember { mutableStateOf(false) }

    // Step 3: Layout, Search & Fire
    var dockPosition by remember { mutableStateOf(CbDockPosition.BOTTOM) }
    var searchEngine by remember { mutableStateOf(CbSearchEngine.DUCKDUCKGO) }
    var customSearchUrl by remember { mutableStateOf("") }
    var fireBehavior by remember { mutableStateOf(CbFireBehavior.DIRECT_BURN) }

    // Step 4: Downloads & VPN
    var downloadAction by remember { mutableStateOf(CbDownloadAction.ASK_CONFIG_SHEET) }
    var downloadDestination by remember(privateVaultInitialized) {
        mutableStateOf(
            if (privateVaultInitialized) CbDownloadDestination.PRIVATE_VAULT
            else CbDownloadDestination.REGULAR_DOWNLOADS
        )
    }
    var directPresetQuality by remember { mutableIntStateOf(1080) }
    var directPresetAudioOnly by remember { mutableStateOf(false) }
    var vpnReminderEnabled by remember { mutableStateOf(true) }
    var vpnKillSwitchEnabled by remember { mutableStateOf(false) }

    var validationError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            pwdState.wipeAndClear()
            confirmPwdState.wipeAndClear()
        }
    }

    val totalSteps = 4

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
            IconButton(
                onClick = {
                    validationError = null
                    if (step > 0) step-- else onBack()
                }
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_back),
                    contentDescription = "Back",
                )
            }
            Text(
                text = "Confidential Browser (${step + 1}/$totalSteps)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.size(48.dp))
        }

        LinearProgressIndicator(
            progress = { (step + 1f) / totalSteps.toFloat() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
        )

        AnimatedContent(
            targetState = step,
            modifier = Modifier.weight(1f),
            label = "cb_setup_step",
        ) { currentStep ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (currentStep) {
                    0 -> {
                        Text(
                            text = "Choose how to protect your browser",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Confidential Browser runs in an isolated process with private RAM browsing, zero disk history, and instant Fire burn.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        SetupOptionCard(
                            selected = authMode == CbAuthMode.LINKED_TO_VAULT,
                            enabled = privateVaultInitialized,
                            title = "Link with Private Vault",
                            badge = if (privateVaultInitialized) "Recommended" else "Set up Vault first",
                            subtitle = "Shares your Private Vault password, biometrics, snatch protection, and Stealth mode. Unlocking with your Decoy password opens an isolated decoy browser.",
                            iconRes = R.drawable.ic_lock,
                            onClick = {
                                if (privateVaultInitialized) {
                                    authMode = CbAuthMode.LINKED_TO_VAULT
                                    validationError = null
                                }
                            },
                        )

                        SetupOptionCard(
                            selected = authMode == CbAuthMode.STANDALONE,
                            enabled = true,
                            title = "Separate Browser Password",
                            badge = "Standalone",
                            subtitle = "Independent Argon2id password and 12-word recovery phrase. Works with or without Private Vault.",
                            iconRes = R.drawable.ic_key,
                            onClick = {
                                authMode = CbAuthMode.STANDALONE
                                validationError = null
                            },
                        )

                        if (authMode == CbAuthMode.STANDALONE) {
                            Spacer(Modifier.height(4.dp))
                            val pwdMode = passwordDisplay(pwdState, showPwd)
                            OutlinedSecureTextField(
                                state = pwdState,
                                textObfuscationMode = pwdMode,
                                label = { Text("Browser Password (min 8 chars)") },
                                trailingIcon = {
                                    TextButton(onClick = { showPwd = !showPwd }) {
                                        Text(if (showPwd) "Hide" else "Show")
                                    }
                                },
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val confirmMode = passwordDisplay(confirmPwdState, showPwd)
                            OutlinedSecureTextField(
                                state = confirmPwdState,
                                textObfuscationMode = confirmMode,
                                label = { Text("Confirm Browser Password") },
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text(
                                        text = "12-Word Recovery Phrase",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "Write these words down safely. They are the only way to recover encrypted cookies/bookmarks if you forget this password.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        recoveryWords.forEachIndexed { idx, word ->
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                            ) {
                                                Text(
                                                    text = "${idx + 1}. $word",
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { recoverySavedConfirmed = !recoverySavedConfirmed },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = recoverySavedConfirmed,
                                            onCheckedChange = { recoverySavedConfirmed = it },
                                        )
                                        Text(
                                            text = "I have saved my 12-word recovery phrase",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        Text(
                            text = "Cookies & session storage",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "GeckoView always runs in private RAM mode so unencrypted cookies, cache, and history are never written to flash. You can change this anytime in Browser Settings.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        SetupOptionCard(
                            selected = storageMode == CbStorageMode.EPHEMERAL,
                            enabled = true,
                            title = "Pure Ephemeral (RAM-Only)",
                            badge = "Zero Disk",
                            subtitle = "Nothing is ever saved to disk — not even encrypted. Locking or closing wipes everything.",
                            iconRes = R.drawable.ic_cb_fire,
                            onClick = { storageMode = CbStorageMode.EPHEMERAL },
                        )

                        SetupOptionCard(
                            selected = storageMode == CbStorageMode.ENCRYPTED_SESSION,
                            enabled = true,
                            title = "Encrypted Session Vault",
                            badge = "AES-256-GCM",
                            subtitle = "Saves selected logins/bookmarks strictly encrypted on Lock and loads them into RAM on unlock. Tapping Fire burns everything except Fireproof sites.",
                            iconRes = R.drawable.baseline_cookie_24,
                            onClick = { storageMode = CbStorageMode.ENCRYPTED_SESSION },
                        )

                        if (storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "What to keep encrypted across unlocks",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    SetupToggleRow("Cookies & site logins", "Re-injected into RAM only while unlocked", persistCookies) {
                                        persistCookies = it
                                    }
                                    SetupToggleRow("Bookmarks & Fireproof sites", "Encrypted favorites & trusted domains", persistBookmarks) {
                                        persistBookmarks = it
                                    }
                                    SetupToggleRow("Open tabs", "Restore open tab URLs after Lock (always cleared on Fire)", persistTabs) {
                                        persistTabs = it
                                    }
                                }
                            }
                        }
                    }

                    2 -> {
                        Text(
                            text = "Toolbar, Search & Fire",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )

                        Text(
                            text = "Dock position",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            DockPreviewCard(
                                title = "Bottom Dock",
                                subtitle = "1-hand reach",
                                isBottom = true,
                                selected = dockPosition == CbDockPosition.BOTTOM,
                                onClick = { dockPosition = CbDockPosition.BOTTOM },
                                modifier = Modifier.weight(1f),
                            )
                            DockPreviewCard(
                                title = "Top Dock",
                                subtitle = "Classic layout",
                                isBottom = false,
                                selected = dockPosition == CbDockPosition.TOP,
                                onClick = { dockPosition = CbDockPosition.TOP },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Default search engine",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CbSearchEngine.entries.forEach { engine ->
                                FilterChip(
                                    selected = searchEngine == engine,
                                    onClick = { searchEngine = engine },
                                    label = { Text(engine.displayName) },
                                )
                            }
                        }
                        if (searchEngine == CbSearchEngine.CUSTOM) {
                            OutlinedTextField(
                                value = customSearchUrl,
                                onValueChange = { customSearchUrl = it },
                                label = { Text("Custom search URL (use %s for query)") },
                                placeholder = { Text("https://searx.example/search?q=%s") },
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Live search suggestions are OFF by default so keystrokes are never sent while typing (controllable in Settings).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }

                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Fire button behavior",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = fireBehavior == CbFireBehavior.DIRECT_BURN,
                                onClick = { fireBehavior = CbFireBehavior.DIRECT_BURN },
                                label = { Text("Direct Burn (1-tap)") },
                                modifier = Modifier.weight(1f),
                            )
                            FilterChip(
                                selected = fireBehavior == CbFireBehavior.CONFIRM_BEFORE_BURN,
                                onClick = { fireBehavior = CbFireBehavior.CONFIRM_BEFORE_BURN },
                                label = { Text("Confirm First") },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    else -> {
                        Text(
                            text = "Downloads & VPN Gate",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )

                        Text(
                            text = "When tapping Download inside the URL bar",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = downloadAction == CbDownloadAction.ASK_CONFIG_SHEET,
                                onClick = { downloadAction = CbDownloadAction.ASK_CONFIG_SHEET },
                                label = { Text("Show Config Sheet") },
                                modifier = Modifier.weight(1f),
                            )
                            FilterChip(
                                selected = downloadAction == CbDownloadAction.DIRECT_PRESET,
                                onClick = { downloadAction = CbDownloadAction.DIRECT_PRESET },
                                label = { Text("Direct 1-Tap Preset") },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (downloadAction == CbDownloadAction.DIRECT_PRESET) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (q, label) ->
                                    FilterChip(
                                        selected = !directPresetAudioOnly && directPresetQuality == q,
                                        onClick = {
                                            directPresetAudioOnly = false
                                            directPresetQuality = q
                                        },
                                        label = { Text(label) },
                                    )
                                }
                                FilterChip(
                                    selected = directPresetAudioOnly,
                                    onClick = { directPresetAudioOnly = true },
                                    label = { Text("Audio Only") },
                                )
                            }
                        }

                        Text(
                            text = "Default download destination",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = downloadDestination == CbDownloadDestination.PRIVATE_VAULT,
                                enabled = privateVaultInitialized,
                                onClick = { downloadDestination = CbDownloadDestination.PRIVATE_VAULT },
                                label = { Text("Private Vault") },
                                modifier = Modifier.weight(1f),
                            )
                            FilterChip(
                                selected = downloadDestination == CbDownloadDestination.REGULAR_DOWNLOADS,
                                onClick = { downloadDestination = CbDownloadDestination.REGULAR_DOWNLOADS },
                                label = { Text("Regular Downloads") },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Spacer(Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "VPN Protection",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                SetupToggleRow(
                                    title = "Remind to connect VPN on launch",
                                    subtitle = "Prompts for Proton VPN / Windscribe before loading pages when VPN is off",
                                    checked = vpnReminderEnabled,
                                    onCheckedChange = { vpnReminderEnabled = it },
                                )
                                SetupToggleRow(
                                    title = "Strict VPN Kill-Switch",
                                    subtitle = "Block all browsing whenever VPN is disconnected",
                                    checked = vpnKillSwitchEnabled,
                                    onCheckedChange = {
                                        vpnKillSwitchEnabled = it
                                        if (it) vpnReminderEnabled = true
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        val activeError = validationError ?: errorText
        if (!activeError.isNullOrBlank()) {
            Text(
                text = activeError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { validationError = null; step-- },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Text("Back")
                }
            }
            Button(
                onClick = {
                    validationError = null
                    if (step == 0 && authMode == CbAuthMode.STANDALONE) {
                        val p1 = pwdState.text
                        val p2 = confirmPwdState.text
                        when {
                            p1.length < 8 -> {
                                validationError = "Password must be at least 8 characters."
                                return@Button
                            }
                            p1.toString() != p2.toString() -> {
                                validationError = "Passwords do not match."
                                return@Button
                            }
                            !recoverySavedConfirmed -> {
                                validationError = "Please confirm that you saved the 12-word recovery phrase."
                                return@Button
                            }
                        }
                    }
                    if (step == 2 && searchEngine == CbSearchEngine.CUSTOM) {
                        val trimmed = customSearchUrl.trim()
                        if (!trimmed.startsWith("https://") || !trimmed.contains("%s")) {
                            validationError = "Custom search URL must start with https:// and include %s."
                            return@Button
                        }
                    }
                    if (step < totalSteps - 1) {
                        step++
                    } else {
                        val pwdChars = if (authMode == CbAuthMode.STANDALONE) {
                            CharArray(pwdState.text.length) { pwdState.text[it] }.also {
                                pwdState.wipeAndClear()
                                confirmPwdState.wipeAndClear()
                            }
                        } else null
                        val recChars = if (authMode == CbAuthMode.STANDALONE) {
                            recoveryWords.joinToString(" ").toCharArray()
                        } else null
                        onCompleteSetup(
                            CbSetupSubmission(
                                publicMeta = CbPublicMeta(
                                    initialized = true,
                                    authMode = authMode,
                                    dockPosition = dockPosition,
                                    vpnReminderEnabled = vpnReminderEnabled,
                                    vpnKillSwitchEnabled = vpnKillSwitchEnabled,
                                ),
                                encryptedSettings = CbEncryptedSettings(
                                    searchEngine = searchEngine,
                                    customSearchUrl = customSearchUrl.trim(),
                                    liveSearchSuggestions = false,
                                    storageMode = storageMode,
                                    persistCookies = persistCookies,
                                    persistBookmarks = persistBookmarks,
                                    persistTabs = persistTabs,
                                    fireBehavior = fireBehavior,
                                    downloadAction = downloadAction,
                                    downloadDestination = downloadDestination,
                                    directPresetQuality = directPresetQuality,
                                    directPresetAudioOnly = directPresetAudioOnly,
                                ),
                                standalonePasswordChars = pwdChars,
                                standaloneRecoveryPhraseChars = recChars,
                            )
                        )
                    }
                },
                enabled = !isBusy,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .weight(if (step > 0) 1.5f else 1f)
                    .height(50.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(
                        text = if (step < totalSteps - 1) "Continue" else "Finish Setup",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupOptionCard(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    badge: String,
    subtitle: String,
    iconRes: Int,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val border = if (selected) {
        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = container,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHighest
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DockPreviewCard(
    title: String,
    subtitle: String,
    isBottom: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .align(if (isBottom) Alignment.BottomCenter else Alignment.TopCenter),
                ) {}
            }
            Spacer(Modifier.height(8.dp))
            Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SetupToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
