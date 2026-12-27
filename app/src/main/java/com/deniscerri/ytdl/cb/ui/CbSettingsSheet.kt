package com.deniscerri.ytdl.cb.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.cb.CbDockPosition
import com.deniscerri.ytdl.cb.CbDohProvider
import com.deniscerri.ytdl.cb.CbDownloadAction
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.cb.CbFireBehavior
import com.deniscerri.ytdl.cb.CbPublicMeta
import com.deniscerri.ytdl.cb.CbSearchEngine
import com.deniscerri.ytdl.cb.CbStorageMode
import com.deniscerri.ytdl.cb.CbTabViewStyle
import com.deniscerri.ytdl.ui.compose.components.InputDialog
import com.deniscerri.ytdl.ui.compose.components.PreferenceCard
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.SingleChoiceDialog
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.ui.compose.settings.SettingsDangerButton
import com.deniscerri.ytdl.ui.compose.settings.SettingsGroup
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoCardSpec
import com.deniscerri.ytdl.ui.compose.settings.bento.BentoGrid
import com.deniscerri.ytdl.ui.compose.vault.HardenComposeDialogWindow
import com.deniscerri.ytdl.ui.compose.vault.VaultNoPersonalizedLearningProvider
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.vault.VaultTheftSensitivity

private const val CB_SCREENSHOT_CONFIRM_PHRASE = "ALLOW SCREENSHOTS"

enum class CbSettingsSection(val id: String, val title: String) {
    APPEARANCE("appearance", "Appearance & Search"),
    COOKIES_FIRE("cookies_fire", "Cookies & Fire"),
    DOWNLOADS("downloads", "Downloads"),
    VPN_PRIVACY("vpn_privacy", "VPN & Privacy"),
    SECURITY("security", "Security"),
}

/**
 * Material 3 Expressive Settings for Confidential Browser matching YTDLnis's main Settings:
 * - Root Bento Grid ("Settings") with 5 category cards + live summaries.
 * - Sub-pages using [SettingsGroup], [PreferenceCard], [YtdlSwitch], and [SingleChoiceDialog].
 * - Exact Vault-style typed confirmation dialog ("ALLOW SCREENSHOTS") for screenshot protection.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CbSettingsSheet(
    publicMeta: CbPublicMeta,
    settings: CbEncryptedSettings,
    fireproofDomains: Set<String>,
    privateVaultInitialized: Boolean,
    activeSection: CbSettingsSection?,
    onSelectSection: (CbSettingsSection?) -> Unit,
    onUpdatePublicMeta: (CbPublicMeta) -> Unit,
    onUpdateSettings: (CbEncryptedSettings) -> Unit,
    onRemoveFireproofDomain: (String) -> Unit,
    onWipeBrowser: () -> Unit,
    onSecureDialogVisibilityChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmWipe by remember { mutableStateOf(false) }
    var showDisableScreenshotDialog by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val headerTopPadding = rememberGradientHeaderTopPadding()

    val bentoCards = remember(publicMeta, settings, fireproofDomains.size, privateVaultInitialized) {
        val dockLabel = if (publicMeta.dockPosition == CbDockPosition.BOTTOM) "Bottom dock" else "Top dock"
        val storageLabel = if (settings.storageMode == CbStorageMode.EPHEMERAL) "Pure RAM" else "Encrypted Vault"
        val fireproofNote = if (fireproofDomains.isNotEmpty()) " • ${fireproofDomains.size} Fireproof" else ""
        val destLabel = if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT && privateVaultInitialized) {
            "Private Vault"
        } else {
            "Regular Downloads"
        }
        val vpnLabel = when {
            publicMeta.vpnKillSwitchEnabled -> "Kill-Switch ON"
            publicMeta.vpnReminderEnabled -> "Reminder ON"
            else -> "Reminder OFF"
        }
        val secLabel = if (settings.screenshotProtectionEnabled) {
            "Screenshots blocked"
        } else {
            "Screenshots allowed"
        }

        listOf(
            BentoCardSpec(
                id = CbSettingsSection.APPEARANCE.id,
                title = CbSettingsSection.APPEARANCE.title,
                subtitle = "$dockLabel • ${settings.searchEngine.displayName}",
                iconRes = R.drawable.baseline_color_lens_24,
                hue = 295f,
                shape = MaterialShapes.Flower,
                fullWidth = true,
                minHeight = 148,
            ),
            BentoCardSpec(
                id = CbSettingsSection.COOKIES_FIRE.id,
                title = CbSettingsSection.COOKIES_FIRE.title,
                subtitle = "$storageLabel$fireproofNote",
                iconRes = R.drawable.ic_cb_fire,
                hue = 20f,
                shape = MaterialShapes.Cookie6Sided,
                fullWidth = false,
                minHeight = 152,
            ),
            BentoCardSpec(
                id = CbSettingsSection.DOWNLOADS.id,
                title = CbSettingsSection.DOWNLOADS.title,
                subtitle = destLabel,
                iconRes = R.drawable.ic_downloads,
                hue = 250f,
                shape = MaterialShapes.Cookie9Sided,
                fullWidth = false,
                minHeight = 152,
            ),
            BentoCardSpec(
                id = CbSettingsSection.VPN_PRIVACY.id,
                title = CbSettingsSection.VPN_PRIVACY.title,
                subtitle = vpnLabel,
                iconRes = R.drawable.ic_cb_shield_vpn,
                hue = 190f,
                shape = MaterialShapes.Gem,
                fullWidth = false,
                minHeight = 152,
            ),
            BentoCardSpec(
                id = CbSettingsSection.SECURITY.id,
                title = CbSettingsSection.SECURITY.title,
                subtitle = secLabel,
                iconRes = R.drawable.baseline_security_24,
                hue = 145f,
                shape = MaterialShapes.Clover4Leaf,
                fullWidth = false,
                minHeight = 152,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surface)
            .navigationBarsPadding(),
    ) {
        AnimatedContent(
            targetState = activeSection,
            transitionSpec = {
                if (targetState != null && initialState == null) {
                    (slideInHorizontally { it / 3 } + fadeIn()).togetherWith(
                        slideOutHorizontally { -it / 4 } + fadeOut()
                    )
                } else {
                    (slideInHorizontally { -it / 3 } + fadeIn()).togetherWith(
                        slideOutHorizontally { it / 4 } + fadeOut()
                    )
                }
            },
            label = "cb_settings_nav",
        ) { section ->
            if (section == null) {
                BentoGrid(
                    cards = bentoCards,
                    contentPadding = PaddingValues(
                        start = 14.dp,
                        end = 14.dp,
                        top = headerTopPadding + 6.dp,
                        bottom = 28.dp,
                    ),
                    onCardClick = { card ->
                        CbSettingsSection.entries.firstOrNull { it.id == card.id }?.let(onSelectSection)
                    },
                    onCardLongClick = { card ->
                        CbSettingsSection.entries.firstOrNull { it.id == card.id }?.let(onSelectSection)
                    },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = headerTopPadding + 4.dp, bottom = 28.dp),
                ) {
                    when (section) {
                        CbSettingsSection.APPEARANCE -> {
                            SettingsGroup(title = "Layout") {
                                CbListPreference(
                                    title = "Toolbar dock position",
                                    iconRes = R.drawable.ic_cb_browser,
                                    entries = listOf("Bottom Dock", "Top Dock"),
                                    selectedIndex = if (publicMeta.dockPosition == CbDockPosition.BOTTOM) 0 else 1,
                                    onSelect = { idx ->
                                        onUpdatePublicMeta(
                                            publicMeta.copy(
                                                dockPosition = if (idx == 0) CbDockPosition.BOTTOM else CbDockPosition.TOP
                                            )
                                        )
                                    },
                                )
                                CbListPreference(
                                    title = "Tab switcher style",
                                    iconRes = R.drawable.ic_settings,
                                    entries = listOf("Privacy Cards (Zero Thumbnails)", "RAM Thumbnails (Erased on lock)"),
                                    selectedIndex = if (settings.tabViewStyle == CbTabViewStyle.PRIVACY_CARDS) 0 else 1,
                                    onSelect = { idx ->
                                        onUpdateSettings(
                                            settings.copy(
                                                tabViewStyle = if (idx == 0) CbTabViewStyle.PRIVACY_CARDS else CbTabViewStyle.VISUAL_THUMBNAILS
                                            )
                                        )
                                    },
                                )
                                CbSwitchPreference(
                                    title = "Desktop site by default",
                                    summary = "Request desktop versions of websites for new tabs",
                                    iconRes = R.drawable.ic_cb_browser,
                                    checked = settings.desktopModeDefault,
                                    onCheckedChange = { onUpdateSettings(settings.copy(desktopModeDefault = it)) },
                                )
                            }

                            Spacer(Modifier.height(6.dp))

                            SettingsGroup(title = "Search") {
                                CbListPreference(
                                    title = "Search engine",
                                    iconRes = R.drawable.ic_search_rounded,
                                    entries = CbSearchEngine.entries.map { it.displayName },
                                    selectedIndex = CbSearchEngine.entries.indexOf(settings.searchEngine).coerceAtLeast(0),
                                    onSelect = { idx ->
                                        onUpdateSettings(settings.copy(searchEngine = CbSearchEngine.entries[idx]))
                                    },
                                )
                                if (settings.searchEngine == CbSearchEngine.CUSTOM) {
                                    CbTextPreference(
                                        title = "Custom search URL",
                                        summary = settings.customSearchUrl.ifBlank { "Tap to set https://…/?q=%s" },
                                        iconRes = R.drawable.ic_link,
                                        initialValue = settings.customSearchUrl,
                                        hint = "https://searx.example/search?q=%s",
                                        onConfirm = { url ->
                                            val trimmed = url.trim()
                                            if (trimmed.startsWith("https://") && trimmed.contains("%s")) {
                                                onUpdateSettings(settings.copy(customSearchUrl = trimmed))
                                            }
                                        },
                                    )
                                }
                                CbSwitchPreference(
                                    title = "Live search suggestions",
                                    summary = "OFF by default. Turning on sends partial text while typing.",
                                    iconRes = R.drawable.ic_search_rounded,
                                    checked = settings.liveSearchSuggestions,
                                    onCheckedChange = { onUpdateSettings(settings.copy(liveSearchSuggestions = it)) },
                                )
                            }
                        }

                        CbSettingsSection.COOKIES_FIRE -> {
                            SettingsGroup(title = "Session Storage") {
                                CbListPreference(
                                    title = "Storage mode",
                                    iconRes = R.drawable.baseline_cookie_24,
                                    entries = listOf("Pure Ephemeral (RAM-only)", "Encrypted Session Vault (AES-256-GCM)"),
                                    selectedIndex = if (settings.storageMode == CbStorageMode.EPHEMERAL) 0 else 1,
                                    onSelect = { idx ->
                                        onUpdateSettings(
                                            settings.copy(
                                                storageMode = if (idx == 0) CbStorageMode.EPHEMERAL else CbStorageMode.ENCRYPTED_SESSION
                                            )
                                        )
                                    },
                                )
                                if (settings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                                    CbSwitchPreference(
                                        title = "Keep encrypted cookies",
                                        summary = "Re-injected into Gecko private RAM on unlock",
                                        iconRes = R.drawable.baseline_cookie_24,
                                        checked = settings.persistCookies,
                                        onCheckedChange = { onUpdateSettings(settings.copy(persistCookies = it)) },
                                    )
                                    CbSwitchPreference(
                                        title = "Keep encrypted bookmarks",
                                        summary = "Stored inside AES-256-GCM browser vault",
                                        iconRes = R.drawable.ic_cb_bookmark,
                                        checked = settings.persistBookmarks,
                                        onCheckedChange = { onUpdateSettings(settings.copy(persistBookmarks = it)) },
                                    )
                                    CbSwitchPreference(
                                        title = "Restore open tabs on unlock",
                                        summary = "Preserved across normal Lock; always wiped on Fire",
                                        iconRes = R.drawable.ic_cb_browser,
                                        checked = settings.persistTabs,
                                        onCheckedChange = { onUpdateSettings(settings.copy(persistTabs = it)) },
                                    )
                                }
                            }

                            Spacer(Modifier.height(6.dp))

                            SettingsGroup(title = "Fire Button") {
                                CbListPreference(
                                    title = "Fire button behavior",
                                    iconRes = R.drawable.ic_cb_fire,
                                    entries = listOf("Direct Burn (1-tap)", "Confirm Before Burn"),
                                    selectedIndex = if (settings.fireBehavior == CbFireBehavior.DIRECT_BURN) 0 else 1,
                                    onSelect = { idx ->
                                        onUpdateSettings(
                                            settings.copy(
                                                fireBehavior = if (idx == 0) CbFireBehavior.DIRECT_BURN else CbFireBehavior.CONFIRM_BEFORE_BURN
                                            )
                                        )
                                    },
                                )
                                CbSwitchPreference(
                                    title = "Keep bookmarks on Fire",
                                    summary = "When off, Fire keeps only Fireproof site bookmarks",
                                    iconRes = R.drawable.ic_cb_bookmark,
                                    checked = settings.keepBookmarksOnFire,
                                    onCheckedChange = { onUpdateSettings(settings.copy(keepBookmarksOnFire = it)) },
                                )
                            }

                            Spacer(Modifier.height(6.dp))

                            SettingsGroup(title = "Fireproof Sites (${fireproofDomains.size})") {
                                if (fireproofDomains.isEmpty()) {
                                    PreferenceCard(
                                        title = "No Fireproof sites yet",
                                        summary = "While visiting a site, open the menu and tap Fireproof This Site to preserve its logins across Fire.",
                                        iconRes = R.drawable.ic_cb_fire,
                                    )
                                } else {
                                    fireproofDomains.sorted().forEach { domain ->
                                        PreferenceCard(
                                            title = domain,
                                            summary = "Cookies kept across Fire burn",
                                            iconRes = R.drawable.ic_cb_fire,
                                            trailing = {
                                                IconButton(onClick = { onRemoveFireproofDomain(domain) }) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_close_rounded),
                                                        contentDescription = "Remove Fireproof",
                                                        tint = cs.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        CbSettingsSection.DOWNLOADS -> {
                            SettingsGroup(title = "In-Browser Downloads") {
                                CbListPreference(
                                    title = "When tapping Download",
                                    iconRes = R.drawable.ic_download_rounded,
                                    entries = listOf("Show Config Sheet", "Direct 1-Tap Preset"),
                                    selectedIndex = if (settings.downloadAction == CbDownloadAction.ASK_CONFIG_SHEET) 0 else 1,
                                    onSelect = { idx ->
                                        onUpdateSettings(
                                            settings.copy(
                                                downloadAction = if (idx == 0) CbDownloadAction.ASK_CONFIG_SHEET else CbDownloadAction.DIRECT_PRESET
                                            )
                                        )
                                    },
                                )
                                // Only relevant when user chooses format per video (not when resolution is already pre-selected).
                                if (settings.downloadAction == CbDownloadAction.ASK_CONFIG_SHEET) {
                                    CbSwitchPreference(
                                        title = stringResource(R.string.quick_download_title),
                                        summary = stringResource(R.string.quick_download_summary),
                                        iconRes = R.drawable.ic_downloads,
                                        checked = settings.dontFetchData,
                                        onCheckedChange = { onUpdateSettings(settings.copy(dontFetchData = it)) },
                                    )
                                }
                                val destEntries = if (privateVaultInitialized) {
                                    listOf("Private Vault (Zero-Disk)", "Regular Downloads")
                                } else {
                                    listOf("Regular Downloads")
                                }
                                val destIdx = if (privateVaultInitialized) {
                                    if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT) 0 else 1
                                } else 0
                                CbListPreference(
                                    title = "Default destination",
                                    iconRes = R.drawable.ic_lock,
                                    entries = destEntries,
                                    selectedIndex = destIdx,
                                    onSelect = { idx ->
                                        onUpdateSettings(
                                            settings.copy(
                                                downloadDestination = if (privateVaultInitialized && idx == 0) {
                                                    CbDownloadDestination.PRIVATE_VAULT
                                                } else {
                                                    CbDownloadDestination.REGULAR_DOWNLOADS
                                                }
                                            )
                                        )
                                    },
                                )
                                if (settings.downloadAction == CbDownloadAction.DIRECT_PRESET) {
                                    val presetEntries = listOf("4K (2160p)", "1080p Full HD", "720p HD", "480p", "Audio Only")
                                    val presetIdx = when {
                                        settings.directPresetAudioOnly -> 4
                                        settings.directPresetQuality >= 2160 -> 0
                                        settings.directPresetQuality >= 1080 -> 1
                                        settings.directPresetQuality >= 720 -> 2
                                        else -> 3
                                    }
                                    CbListPreference(
                                        title = "Direct preset format",
                                        iconRes = R.drawable.ic_downloads,
                                        entries = presetEntries,
                                        selectedIndex = presetIdx,
                                        onSelect = { idx ->
                                            val updated = when (idx) {
                                                0 -> settings.copy(directPresetAudioOnly = false, directPresetQuality = 2160)
                                                1 -> settings.copy(directPresetAudioOnly = false, directPresetQuality = 1080)
                                                2 -> settings.copy(directPresetAudioOnly = false, directPresetQuality = 720)
                                                3 -> settings.copy(directPresetAudioOnly = false, directPresetQuality = 480)
                                                else -> settings.copy(directPresetAudioOnly = true)
                                            }
                                            onUpdateSettings(updated)
                                        },
                                    )
                                }
                            }
                        }

                        CbSettingsSection.VPN_PRIVACY -> {
                            SettingsGroup(title = "VPN Guard") {
                                CbSwitchPreference(
                                    title = "VPN launch reminder",
                                    summary = "Ask to connect Proton VPN / Windscribe before loading pages",
                                    iconRes = R.drawable.ic_cb_shield_vpn,
                                    checked = publicMeta.vpnReminderEnabled,
                                    onCheckedChange = { onUpdatePublicMeta(publicMeta.copy(vpnReminderEnabled = it)) },
                                )
                                CbSwitchPreference(
                                    title = "Strict VPN Kill-Switch",
                                    summary = "Block all page loads automatically if VPN drops",
                                    iconRes = R.drawable.baseline_security_24,
                                    checked = publicMeta.vpnKillSwitchEnabled,
                                    onCheckedChange = {
                                        onUpdatePublicMeta(
                                            publicMeta.copy(
                                                vpnKillSwitchEnabled = it,
                                                vpnReminderEnabled = if (it) true else publicMeta.vpnReminderEnabled,
                                            )
                                        )
                                    },
                                )
                            }

                            Spacer(Modifier.height(6.dp))

                            SettingsGroup(title = "Network & Anti-Tracking") {
                                CbListPreference(
                                    title = "DNS-over-HTTPS (DoH)",
                                    iconRes = R.drawable.ic_cb_shield_vpn,
                                    entries = CbDohProvider.entries.map { it.displayName },
                                    selectedIndex = CbDohProvider.entries.indexOf(settings.dohProvider).coerceAtLeast(0),
                                    onSelect = { idx ->
                                        onUpdateSettings(settings.copy(dohProvider = CbDohProvider.entries[idx]))
                                    },
                                )
                                CbSwitchPreference(
                                    title = "Strict Anti-Fingerprinting (RFP)",
                                    summary = "Tor-style fingerprint resistance (may break dark mode or trigger CAPTCHAs)",
                                    iconRes = R.drawable.baseline_security_24,
                                    checked = settings.strictAntiFingerprinting,
                                    onCheckedChange = { onUpdateSettings(settings.copy(strictAntiFingerprinting = it)) },
                                )
                                CbSwitchPreference(
                                    title = "Allow external app links",
                                    summary = "Keep OFF to prevent websites from escaping into Chrome or YouTube",
                                    iconRes = R.drawable.ic_link,
                                    checked = settings.allowExternalLinks,
                                    onCheckedChange = { onUpdateSettings(settings.copy(allowExternalLinks = it)) },
                                )
                            }
                        }

                        CbSettingsSection.SECURITY -> {
                            SettingsGroup(title = "Active Protection") {
                                CbSwitchPreference(
                                    title = "Block screenshots",
                                    summary = if (settings.screenshotProtectionEnabled) {
                                        "Protected (FLAG_SECURE)"
                                    } else {
                                        "Allowed (less secure)"
                                    },
                                    iconRes = R.drawable.baseline_disabled_visible_24,
                                    checked = settings.screenshotProtectionEnabled,
                                    onCheckedChange = { enable ->
                                        if (enable) {
                                            onUpdateSettings(settings.copy(screenshotProtectionEnabled = true))
                                        } else {
                                            showDisableScreenshotDialog = true
                                        }
                                    },
                                )
                                val lockValues = listOf(0, 30, 60, 300)
                                val lockLabels = listOf("Immediately", "30 seconds", "1 minute", "5 minutes")
                                CbListPreference(
                                    title = "Auto-lock in background",
                                    iconRes = R.drawable.ic_clock,
                                    entries = lockLabels,
                                    selectedIndex = lockValues.indexOf(settings.autoLockSeconds).coerceAtLeast(0),
                                    onSelect = { idx ->
                                        onUpdateSettings(settings.copy(autoLockSeconds = lockValues[idx]))
                                    },
                                )
                                val sensEntries = VaultTheftSensitivity.entries
                                CbListPreference(
                                    title = "Snatch / Theft protection",
                                    iconRes = R.drawable.baseline_security_24,
                                    entries = sensEntries.map {
                                        it.name.lowercase().replaceFirstChar { ch -> ch.uppercase() }
                                    },
                                    selectedIndex = sensEntries.indexOf(publicMeta.theftSensitivity).coerceAtLeast(0),
                                    onSelect = { idx ->
                                        onUpdatePublicMeta(publicMeta.copy(theftSensitivity = sensEntries[idx]))
                                    },
                                )
                                CbSwitchPreference(
                                    title = "Auto-clear browser clipboard",
                                    summary = "Clears URLs copied inside Confidential Browser on Lock or Fire",
                                    iconRes = R.drawable.ic_link,
                                    checked = settings.clipboardAutoClear,
                                    onCheckedChange = { onUpdateSettings(settings.copy(clipboardAutoClear = it)) },
                                )
                            }

                            Spacer(Modifier.height(16.dp))

                            SettingsDangerButton(
                                text = "Wipe & Reset Confidential Browser",
                                onClick = { confirmWipe = true },
                            )
                        }
                    }
                }
            }
        }

        // Floating Settings-style top bar with Liquid Glass back button
        SettingsStyleTopBar(
            title = activeSection?.title ?: "Settings",
            onBack = {
                if (activeSection != null) onSelectSection(null) else onBack()
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }

    if (showDisableScreenshotDialog) {
        DisposableEffect(Unit) {
            onSecureDialogVisibilityChange(true)
            onDispose { onSecureDialogVisibilityChange(false) }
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
                            text = "Disabling protection exposes unlocked Confidential Browser screens to screenshots and screen recorders. Unlock and Setup screens always remain protected.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Type $CB_SCREENSHOT_CONFIRM_PHRASE to continue:",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = confirmInput,
                            onValueChange = { confirmInput = it },
                            label = { Text(CB_SCREENSHOT_CONFIRM_PHRASE) },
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
                        onUpdateSettings(settings.copy(screenshotProtectionEnabled = false))
                    },
                    enabled = confirmInput.trim() == CB_SCREENSHOT_CONFIRM_PHRASE,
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

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Wipe Confidential Browser?") },
            text = {
                Text("Permanently shreds all encrypted browser cookies, bookmarks, Fireproof sites, and browser settings. Private Vault media is untouched.")
            },
            confirmButton = {
                TextButton(onClick = { confirmWipe = false; onWipeBrowser() }) {
                    Text("Wipe Everything", color = cs.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun CbSwitchPreference(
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
private fun CbListPreference(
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

@Composable
private fun CbTextPreference(
    title: String,
    summary: String,
    @DrawableRes iconRes: Int,
    initialValue: String,
    hint: String,
    onConfirm: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var showDialog by remember { mutableStateOf(false) }

    PreferenceCard(
        title = title,
        summary = summary,
        iconRes = iconRes,
        showChevron = true,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            showDialog = true
        },
    )

    if (showDialog) {
        InputDialog(
            title = title,
            initialValue = initialValue,
            hint = hint,
            onConfirm = { newVal ->
                onConfirm(newVal)
                showDialog = false
            },
            onDismiss = { showDialog = false },
        )
    }
}
