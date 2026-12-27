package com.deniscerri.ytdl.cb.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import com.deniscerri.ytdl.vault.VaultTheftSensitivity

/**
 * Full Material 3 Expressive settings screen for Confidential Browser.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CbSettingsSheet(
    publicMeta: CbPublicMeta,
    settings: CbEncryptedSettings,
    fireproofDomains: Set<String>,
    privateVaultInitialized: Boolean,
    onUpdatePublicMeta: (CbPublicMeta) -> Unit,
    onUpdateSettings: (CbEncryptedSettings) -> Unit,
    onRemoveFireproofDomain: (String) -> Unit,
    onWipeBrowser: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmWipe by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
            }
            Text(
                text = "Confidential Browser Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Layout & Search
            SettingsCard("Appearance & Search") {
                Text("Toolbar dock position", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = publicMeta.dockPosition == CbDockPosition.BOTTOM,
                        onClick = { onUpdatePublicMeta(publicMeta.copy(dockPosition = CbDockPosition.BOTTOM)) },
                        label = { Text("Bottom Dock") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = publicMeta.dockPosition == CbDockPosition.TOP,
                        onClick = { onUpdatePublicMeta(publicMeta.copy(dockPosition = CbDockPosition.TOP)) },
                        label = { Text("Top Dock") },
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text("Tab switcher style", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = settings.tabViewStyle == CbTabViewStyle.PRIVACY_CARDS,
                        onClick = { onUpdateSettings(settings.copy(tabViewStyle = CbTabViewStyle.PRIVACY_CARDS)) },
                        label = { Text("Privacy Cards") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = settings.tabViewStyle == CbTabViewStyle.VISUAL_THUMBNAILS,
                        onClick = { onUpdateSettings(settings.copy(tabViewStyle = CbTabViewStyle.VISUAL_THUMBNAILS)) },
                        label = { Text("RAM Thumbnails") },
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(4.dp))
                Text("Search engine", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CbSearchEngine.entries.forEach { engine ->
                        FilterChip(
                            selected = settings.searchEngine == engine,
                            onClick = { onUpdateSettings(settings.copy(searchEngine = engine)) },
                            label = { Text(engine.displayName) },
                        )
                    }
                }
                if (settings.searchEngine == CbSearchEngine.CUSTOM) {
                    OutlinedTextField(
                        value = settings.customSearchUrl,
                        onValueChange = { onUpdateSettings(settings.copy(customSearchUrl = it)) },
                        label = { Text("Custom URL template (%s)") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                SettingsSwitchRow(
                    title = "Live search suggestions",
                    subtitle = "OFF by default. Turning on sends partial text while typing.",
                    checked = settings.liveSearchSuggestions,
                    onCheckedChange = { onUpdateSettings(settings.copy(liveSearchSuggestions = it)) },
                )
            }

            // 2. Cookies, Storage & Fireproof
            SettingsCard("Encrypted Cookies, Storage & Fire") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = settings.storageMode == CbStorageMode.EPHEMERAL,
                        onClick = { onUpdateSettings(settings.copy(storageMode = CbStorageMode.EPHEMERAL)) },
                        label = { Text("Pure RAM") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = settings.storageMode == CbStorageMode.ENCRYPTED_SESSION,
                        onClick = { onUpdateSettings(settings.copy(storageMode = CbStorageMode.ENCRYPTED_SESSION)) },
                        label = { Text("Encrypted Vault") },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (settings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                    SettingsSwitchRow(
                        title = "Keep encrypted cookies",
                        subtitle = "Re-injected into Gecko private RAM on unlock",
                        checked = settings.persistCookies,
                        onCheckedChange = { onUpdateSettings(settings.copy(persistCookies = it)) },
                    )
                    SettingsSwitchRow(
                        title = "Keep encrypted bookmarks",
                        subtitle = "Stored inside AES-256-GCM browser vault",
                        checked = settings.persistBookmarks,
                        onCheckedChange = { onUpdateSettings(settings.copy(persistBookmarks = it)) },
                    )
                    SettingsSwitchRow(
                        title = "Restore open tabs on unlock",
                        subtitle = "Preserved across normal Lock; always wiped on Fire",
                        checked = settings.persistTabs,
                        onCheckedChange = { onUpdateSettings(settings.copy(persistTabs = it)) },
                    )
                }

                Text("Fire button behavior", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = settings.fireBehavior == CbFireBehavior.DIRECT_BURN,
                        onClick = { onUpdateSettings(settings.copy(fireBehavior = CbFireBehavior.DIRECT_BURN)) },
                        label = { Text("Direct Burn (1-tap)") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = settings.fireBehavior == CbFireBehavior.CONFIRM_BEFORE_BURN,
                        onClick = { onUpdateSettings(settings.copy(fireBehavior = CbFireBehavior.CONFIRM_BEFORE_BURN)) },
                        label = { Text("Confirm First") },
                        modifier = Modifier.weight(1f),
                    )
                }

                SettingsSwitchRow(
                    title = "Keep bookmarks on Fire",
                    subtitle = "When off, Fire keeps only Fireproof site bookmarks",
                    checked = settings.keepBookmarksOnFire,
                    onCheckedChange = { onUpdateSettings(settings.copy(keepBookmarksOnFire = it)) },
                )

                if (fireproofDomains.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Fireproof sites (${fireproofDomains.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        fireproofDomains.sorted().forEach { domain ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = domain,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                    IconButton(
                                        onClick = { onRemoveFireproofDomain(domain) },
                                        modifier = Modifier.size(22.dp),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_close_rounded),
                                            contentDescription = "Remove Fireproof",
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Downloads
            SettingsCard("Downloads") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = settings.downloadAction == CbDownloadAction.ASK_CONFIG_SHEET,
                        onClick = { onUpdateSettings(settings.copy(downloadAction = CbDownloadAction.ASK_CONFIG_SHEET)) },
                        label = { Text("Show Config Sheet") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = settings.downloadAction == CbDownloadAction.DIRECT_PRESET,
                        onClick = { onUpdateSettings(settings.copy(downloadAction = CbDownloadAction.DIRECT_PRESET)) },
                        label = { Text("Direct 1-Tap Preset") },
                        modifier = Modifier.weight(1f),
                    )
                }

                Text("Default destination", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT,
                        enabled = privateVaultInitialized,
                        onClick = { onUpdateSettings(settings.copy(downloadDestination = CbDownloadDestination.PRIVATE_VAULT)) },
                        label = { Text("Private Vault") },
                        modifier = Modifier.weight(1f),
                    )
                    FilterChip(
                        selected = settings.downloadDestination == CbDownloadDestination.REGULAR_DOWNLOADS,
                        onClick = { onUpdateSettings(settings.copy(downloadDestination = CbDownloadDestination.REGULAR_DOWNLOADS)) },
                        label = { Text("Regular Downloads") },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (settings.downloadAction == CbDownloadAction.DIRECT_PRESET) {
                    Text("Direct preset quality", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (q, lbl) ->
                            FilterChip(
                                selected = !settings.directPresetAudioOnly && settings.directPresetQuality == q,
                                onClick = { onUpdateSettings(settings.copy(directPresetAudioOnly = false, directPresetQuality = q)) },
                                label = { Text(lbl) },
                            )
                        }
                        FilterChip(
                            selected = settings.directPresetAudioOnly,
                            onClick = { onUpdateSettings(settings.copy(directPresetAudioOnly = true)) },
                            label = { Text("Audio Only") },
                        )
                    }
                }
            }

            // 4. VPN & Network Privacy
            SettingsCard("VPN & Network Privacy") {
                SettingsSwitchRow(
                    title = "VPN launch reminder",
                    subtitle = "Ask to connect Proton VPN / Windscribe before loading pages",
                    checked = publicMeta.vpnReminderEnabled,
                    onCheckedChange = { onUpdatePublicMeta(publicMeta.copy(vpnReminderEnabled = it)) },
                )
                SettingsSwitchRow(
                    title = "Strict VPN Kill-Switch",
                    subtitle = "Block all page loads automatically if VPN drops",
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
                Text("DNS-over-HTTPS (DoH)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CbDohProvider.entries.forEach { doh ->
                        FilterChip(
                            selected = settings.dohProvider == doh,
                            onClick = { onUpdateSettings(settings.copy(dohProvider = doh)) },
                            label = { Text(doh.displayName) },
                        )
                    }
                }
                SettingsSwitchRow(
                    title = "Strict Anti-Fingerprinting (RFP)",
                    subtitle = "Tor-style fingerprint resistance (may break dark mode or trigger CAPTCHAs)",
                    checked = settings.strictAntiFingerprinting,
                    onCheckedChange = { onUpdateSettings(settings.copy(strictAntiFingerprinting = it)) },
                )
            }

            // 5. Security & Physical Hardening
            SettingsCard("Security & Anti-Snatch") {
                Text("Auto-lock in background", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Immediate", 30 to "30s", 60 to "1 min", 300 to "5 min").forEach { (sec, label) ->
                        FilterChip(
                            selected = settings.autoLockSeconds == sec,
                            onClick = { onUpdateSettings(settings.copy(autoLockSeconds = sec)) },
                            label = { Text(label) },
                        )
                    }
                }

                Text("Snatch / Theft protection", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    VaultTheftSensitivity.entries.forEach { sens ->
                        FilterChip(
                            selected = publicMeta.theftSensitivity == sens,
                            onClick = { onUpdatePublicMeta(publicMeta.copy(theftSensitivity = sens)) },
                            label = { Text(sens.name.lowercase().replaceFirstChar { it.uppercase() }) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                SettingsSwitchRow(
                    title = "Auto-clear browser clipboard",
                    subtitle = "Clears URLs copied inside Confidential Browser on Lock or Fire",
                    checked = settings.clipboardAutoClear,
                    onCheckedChange = { onUpdateSettings(settings.copy(clipboardAutoClear = it)) },
                )
                SettingsSwitchRow(
                    title = "Allow external app links",
                    subtitle = "Keep OFF to prevent websites from escaping into Chrome/YouTube apps",
                    checked = settings.allowExternalLinks,
                    onCheckedChange = { onUpdateSettings(settings.copy(allowExternalLinks = it)) },
                )

                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = { confirmWipe = true },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Wipe & Reset Confidential Browser", fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(16.dp))
        }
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
                    Text("Wipe Everything", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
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
