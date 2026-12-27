package com.deniscerri.ytdl.cb.ui

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.deniscerri.ytdl.ui.compose.components.PreferenceCard
import com.deniscerri.ytdl.ui.compose.components.SingleChoiceDialog
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.settings.GlassIconButton
import com.deniscerri.ytdl.ui.compose.settings.SettingsGroup
import com.deniscerri.ytdl.ui.compose.vault.passwordDisplay
import com.deniscerri.ytdl.ui.compose.vault.wipeAndClear
import com.deniscerri.ytdl.util.HapticUtil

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
    var dontFetchData by remember { mutableStateOf(false) }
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
            .navigationBarsPadding(),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            GlassIconButton(
                onClick = {
                    validationError = null
                    if (step > 0) step-- else onBack()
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
                text = "Setup (${step + 1}/$totalSteps)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.size(44.dp))
        }

        LinearProgressIndicator(
            progress = { (step + 1f) / totalSteps.toFloat() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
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
                    .padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (currentStep) {
                    0 -> {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "Choose how to protect your browser",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Runs in an isolated process with private RAM browsing, zero disk history, and instant Fire burn.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            SetupOptionCard(
                                selected = authMode == CbAuthMode.LINKED_TO_VAULT,
                                enabled = privateVaultInitialized,
                                title = "Link with Private Vault",
                                badge = if (privateVaultInitialized) "Recommended" else "Set up Vault first",
                                subtitle = "Shares your Private Vault password, biometrics, snatch protection, and Stealth mode. Decoy password opens an isolated decoy browser.",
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
                                Spacer(Modifier.height(2.dp))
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
                                    shape = RoundedCornerShape(22.dp),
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
                                            text = "Write these words down safely. They are the only way to recover encrypted cookies and bookmarks if you forget this password.",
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
                    }

                    1 -> {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "Cookies & session storage",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "GeckoView always runs in private RAM mode so unencrypted cookies, cache, and history are never written to flash. You can change this anytime in Settings.",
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
                                subtitle = "Saves selected logins and bookmarks encrypted on Lock and loads them into RAM on unlock. Tapping Fire burns everything except Fireproof sites.",
                                iconRes = R.drawable.baseline_cookie_24,
                                onClick = { storageMode = CbStorageMode.ENCRYPTED_SESSION },
                            )
                        }

                        if (storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                            SettingsGroup(title = "Keep encrypted across unlocks") {
                                SetupSwitchPreference(
                                    title = "Cookies & site logins",
                                    summary = "Re-injected into RAM only while unlocked",
                                    iconRes = R.drawable.baseline_cookie_24,
                                    checked = persistCookies,
                                    onCheckedChange = { persistCookies = it },
                                )
                                SetupSwitchPreference(
                                    title = "Bookmarks & Fireproof sites",
                                    summary = "Encrypted favorites & trusted domains",
                                    iconRes = R.drawable.ic_cb_bookmark,
                                    checked = persistBookmarks,
                                    onCheckedChange = { persistBookmarks = it },
                                )
                                SetupSwitchPreference(
                                    title = "Open tabs",
                                    summary = "Restore open tab URLs after Lock (always cleared on Fire)",
                                    iconRes = R.drawable.ic_cb_browser,
                                    checked = persistTabs,
                                    onCheckedChange = { persistTabs = it },
                                )
                            }
                        }
                    }

                    2 -> {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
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
                        }

                        SettingsGroup(title = "Search & Fire") {
                            SetupListPreference(
                                title = "Default search engine",
                                iconRes = R.drawable.ic_search_rounded,
                                entries = CbSearchEngine.entries.map { it.displayName },
                                selectedIndex = CbSearchEngine.entries.indexOf(searchEngine).coerceAtLeast(0),
                                onSelect = { idx -> searchEngine = CbSearchEngine.entries[idx] },
                            )
                            SetupListPreference(
                                title = "Fire button behavior",
                                iconRes = R.drawable.ic_cb_fire,
                                entries = listOf("Direct Burn (1-tap)", "Confirm Before Burn"),
                                selectedIndex = if (fireBehavior == CbFireBehavior.DIRECT_BURN) 0 else 1,
                                onSelect = { idx ->
                                    fireBehavior = if (idx == 0) CbFireBehavior.DIRECT_BURN
                                    else CbFireBehavior.CONFIRM_BEFORE_BURN
                                },
                            )
                        }

                        if (searchEngine == CbSearchEngine.CUSTOM) {
                            OutlinedTextField(
                                value = customSearchUrl,
                                onValueChange = { customSearchUrl = it },
                                label = { Text("Custom search URL (use %s for query)") },
                                placeholder = { Text("https://searx.example/search?q=%s") },
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                        ) {
                            Text(
                                text = "Live search suggestions are OFF by default so keystrokes are never sent while typing (controllable in Settings).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }

                    else -> {
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Downloads & VPN Gate",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Choose how in-browser video downloads and VPN checks behave.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        SettingsGroup(title = "Downloads") {
                            SetupListPreference(
                                title = "When tapping Download",
                                iconRes = R.drawable.ic_download_rounded,
                                entries = listOf("Show Config Sheet", "Direct 1-Tap Preset"),
                                selectedIndex = if (downloadAction == CbDownloadAction.ASK_CONFIG_SHEET) 0 else 1,
                                onSelect = { idx ->
                                    downloadAction = if (idx == 0) CbDownloadAction.ASK_CONFIG_SHEET
                                    else CbDownloadAction.DIRECT_PRESET
                                },
                            )
                            if (downloadAction == CbDownloadAction.ASK_CONFIG_SHEET) {
                                SetupSwitchPreference(
                                    title = "Don't fetch data",
                                    summary = "Continue with the download process immediately, without fetching data beforehand",
                                    iconRes = R.drawable.ic_downloads,
                                    checked = dontFetchData,
                                    onCheckedChange = { dontFetchData = it },
                                )
                            }
                            if (downloadAction == CbDownloadAction.DIRECT_PRESET) {
                                val presetOptions = listOf(
                                    "4K (2160p)",
                                    "1080p Full HD",
                                    "720p HD",
                                    "480p",
                                    "Audio Only",
                                )
                                val presetIndex = when {
                                    directPresetAudioOnly -> 4
                                    directPresetQuality >= 2160 -> 0
                                    directPresetQuality >= 1080 -> 1
                                    directPresetQuality >= 720 -> 2
                                    else -> 3
                                }
                                SetupListPreference(
                                    title = "Direct preset format",
                                    iconRes = R.drawable.ic_settings,
                                    entries = presetOptions,
                                    selectedIndex = presetIndex,
                                    onSelect = { idx ->
                                        when (idx) {
                                            0 -> { directPresetAudioOnly = false; directPresetQuality = 2160 }
                                            1 -> { directPresetAudioOnly = false; directPresetQuality = 1080 }
                                            2 -> { directPresetAudioOnly = false; directPresetQuality = 720 }
                                            3 -> { directPresetAudioOnly = false; directPresetQuality = 480 }
                                            else -> { directPresetAudioOnly = true }
                                        }
                                    },
                                )
                            }
                            val destEntries = if (privateVaultInitialized) {
                                listOf("Private Vault (Zero-Disk)", "Regular Downloads")
                            } else {
                                listOf("Regular Downloads")
                            }
                            val destIdx = if (privateVaultInitialized) {
                                if (downloadDestination == CbDownloadDestination.PRIVATE_VAULT) 0 else 1
                            } else 0
                            SetupListPreference(
                                title = "Default destination",
                                iconRes = R.drawable.ic_lock,
                                entries = destEntries,
                                selectedIndex = destIdx,
                                onSelect = { idx ->
                                    downloadDestination = if (privateVaultInitialized && idx == 0) {
                                        CbDownloadDestination.PRIVATE_VAULT
                                    } else {
                                        CbDownloadDestination.REGULAR_DOWNLOADS
                                    }
                                },
                            )
                        }

                        SettingsGroup(title = "VPN Protection") {
                            SetupSwitchPreference(
                                title = "Remind to connect VPN on launch",
                                summary = "Prompts for Proton VPN / Windscribe before loading pages when VPN is off",
                                iconRes = R.drawable.ic_cb_shield_vpn,
                                checked = vpnReminderEnabled,
                                onCheckedChange = { vpnReminderEnabled = it },
                            )
                            SetupSwitchPreference(
                                title = "Strict VPN Kill-Switch",
                                summary = "Block all browsing whenever VPN is disconnected",
                                iconRes = R.drawable.baseline_security_24,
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

        val activeError = validationError ?: errorText
        if (!activeError.isNullOrBlank()) {
            Text(
                text = activeError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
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
                                    dontFetchData = dontFetchData,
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
    @DrawableRes iconRes: Int,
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
        shape = RoundedCornerShape(24.dp),
        color = container,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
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
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SetupSwitchPreference(
    title: String,
    summary: String,
    @DrawableRes iconRes: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    PreferenceCard(
        title = title,
        summary = summary,
        iconRes = iconRes,
        onClick = {
            HapticUtil.performToggle(context, view)
            onCheckedChange(!checked)
        },
        trailing = {
            YtdlSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        },
    )
}

@Composable
private fun SetupListPreference(
    title: String,
    @DrawableRes iconRes: Int,
    entries: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var showDialog by remember { mutableStateOf(false) }

    PreferenceCard(
        title = title,
        summary = entries.getOrElse(selectedIndex) { "" },
        iconRes = iconRes,
        showChevron = true,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            showDialog = true
        },
    )

    if (showDialog) {
        SingleChoiceDialog(
            title = title,
            options = entries,
            selectedIndex = selectedIndex,
            onSelect = { idx ->
                onSelect(idx)
                showDialog = false
            },
            onDismiss = { showDialog = false },
        )
    }
}
