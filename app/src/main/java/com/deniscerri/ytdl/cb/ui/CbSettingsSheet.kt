package com.deniscerri.ytdl.cb.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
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
import com.deniscerri.ytdl.cb.CbDownloadEngine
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
import java.util.Locale

private const val CB_SCREENSHOT_CONFIRM_PHRASE = "ALLOW SCREENSHOTS"

enum class CbSettingsSection(val id: String, val title: String) {
    APPEARANCE("appearance", "Appearance & Search"),
    COOKIES_FIRE("cookies_fire", "Cookies & Fire"),
    DOWNLOADS("downloads", "Downloads"),
    VPN_PRIVACY("vpn_privacy", "VPN & Privacy"),
    EXTENSIONS("extensions", "Extensions"),
    SECURITY("security", "Security"),
}

private data class CbSettingsSearchEntry(
    val title: String,
    val summary: String,
    val section: CbSettingsSection,
    @param:DrawableRes val iconRes: Int,
    val keywords: String,
)

private val CB_SETTINGS_SEARCH_CATALOG = listOf(
    CbSettingsSearchEntry(
        title = "Toolbar dock position",
        summary = "Move address bar & dock between Bottom and Top",
        section = CbSettingsSection.APPEARANCE,
        iconRes = R.drawable.ic_cb_browser,
        keywords = "toolbar dock bar position bottom top address url layout appearance",
    ),
    CbSettingsSearchEntry(
        title = "Tab switcher style",
        summary = "Choose Privacy Cards or RAM Thumbnails",
        section = CbSettingsSection.APPEARANCE,
        iconRes = R.drawable.ic_settings,
        keywords = "tab switcher privacy cards thumbnails previews grid view style",
    ),
    CbSettingsSearchEntry(
        title = "Desktop site by default",
        summary = "Request desktop versions of pages on new tabs",
        section = CbSettingsSection.APPEARANCE,
        iconRes = R.drawable.ic_cb_browser,
        keywords = "desktop mobile user agent site layout pc",
    ),
    CbSettingsSearchEntry(
        title = "Search engine",
        summary = "DuckDuckGo, Startpage, Brave Search, Qwant, or Custom SearXNG",
        section = CbSettingsSection.APPEARANCE,
        iconRes = R.drawable.ic_search_rounded,
        keywords = "search engine duckduckgo startpage brave qwant searxng custom url",
    ),
    CbSettingsSearchEntry(
        title = "Live search suggestions",
        summary = "Control whether keystrokes are sent while typing",
        section = CbSettingsSection.APPEARANCE,
        iconRes = R.drawable.ic_search_rounded,
        keywords = "live search suggestions autocomplete typing keystrokes privacy",
    ),
    CbSettingsSearchEntry(
        title = "Storage mode",
        summary = "Pure Ephemeral RAM-only vs Encrypted Session Vault",
        section = CbSettingsSection.COOKIES_FIRE,
        iconRes = R.drawable.baseline_cookie_24,
        keywords = "storage mode ram ephemeral encrypted session vault cookies save disk",
    ),
    CbSettingsSearchEntry(
        title = "Keep encrypted cookies & logins",
        summary = "Re-inject encrypted cookies into Gecko private RAM on unlock",
        section = CbSettingsSection.COOKIES_FIRE,
        iconRes = R.drawable.baseline_cookie_24,
        keywords = "cookies logins stay signed in persist encrypted session",
    ),
    CbSettingsSearchEntry(
        title = "Keep encrypted bookmarks & open tabs",
        summary = "Control encrypted favorites and tab restoration",
        section = CbSettingsSection.COOKIES_FIRE,
        iconRes = R.drawable.ic_cb_bookmark,
        keywords = "bookmarks favorites pinned sites open tabs restore",
    ),
    CbSettingsSearchEntry(
        title = "Fire button behavior & Fireproof sites",
        summary = "Direct 1-tap burn or confirm first, plus trusted domains",
        section = CbSettingsSection.COOKIES_FIRE,
        iconRes = R.drawable.ic_cb_fire,
        keywords = "fire burn wipe clear confirm fireproof trusted domains duckduckgo",
    ),
    CbSettingsSearchEntry(
        title = "Download engine",
        summary = "Switch between Vortex Engine (IDM) and yt-dlp",
        section = CbSettingsSection.DOWNLOADS,
        iconRes = R.drawable.ic_downloads,
        keywords = "engine idm vortex ytdlp downloader sniffer multi connection turbo speed",
    ),
    CbSettingsSearchEntry(
        title = "When tapping Download",
        summary = "Show Config Sheet or Direct 1-Tap Preset",
        section = CbSettingsSection.DOWNLOADS,
        iconRes = R.drawable.ic_download_rounded,
        keywords = "download button action config sheet preset resolution quality 4k 1080p 720p audio",
    ),
    CbSettingsSearchEntry(
        title = "Don't fetch data",
        summary = "Skip fetching video formats before downloading",
        section = CbSettingsSection.DOWNLOADS,
        iconRes = R.drawable.ic_downloads,
        keywords = "dont fetch data quick download immediate formats metadata skip fetch",
    ),
    CbSettingsSearchEntry(
        title = "Default download destination",
        summary = "Private Vault (zero-disk) or Regular Downloads",
        section = CbSettingsSection.DOWNLOADS,
        iconRes = R.drawable.ic_lock,
        keywords = "destination vault regular downloads direct to vault save video",
    ),
    CbSettingsSearchEntry(
        title = "VPN launch reminder & Kill-Switch",
        summary = "Prompt for Proton VPN / Windscribe or block loads without VPN",
        section = CbSettingsSection.VPN_PRIVACY,
        iconRes = R.drawable.ic_cb_shield_vpn,
        keywords = "vpn proton windscribe mullvad wireguard reminder kill switch block network",
    ),
    CbSettingsSearchEntry(
        title = "DNS-over-HTTPS (DoH)",
        summary = "Encrypted DNS via Cloudflare, Quad9, NextDNS, or System/VPN",
        section = CbSettingsSection.VPN_PRIVACY,
        iconRes = R.drawable.ic_cb_shield_vpn,
        keywords = "dns doh cloudflare quad9 nextdns encrypted resolver",
    ),
    CbSettingsSearchEntry(
        title = "Strict Anti-Fingerprinting (RFP)",
        summary = "Tor-style fingerprint protection and external link blocking",
        section = CbSettingsSection.VPN_PRIVACY,
        iconRes = R.drawable.baseline_security_24,
        keywords = "fingerprint rfp resist tracking external links chrome youtube escape",
    ),
    CbSettingsSearchEntry(
        title = "Extensions & Ad Blockers",
        summary = "Install uBlock Origin, Privacy Badger, Dark Reader, SponsorBlock, Decentraleyes",
        section = CbSettingsSection.EXTENSIONS,
        iconRes = R.drawable.ic_code,
        keywords = "extensions addons plugins ublock origin adblock ad blocker privacy badger dark reader sponsorblock decentraleyes xpi firefox",
    ),
    CbSettingsSearchEntry(
        title = "Block screenshots",
        summary = "Toggle FLAG_SECURE screenshot protection with confirmation phrase",
        section = CbSettingsSection.SECURITY,
        iconRes = R.drawable.baseline_disabled_visible_24,
        keywords = "screenshot allow screenshots screen capture recorder flag_secure block",
    ),
    CbSettingsSearchEntry(
        title = "Auto-lock & Snatch protection",
        summary = "Background lock timeout, theft sensitivity, clipboard auto-clear",
        section = CbSettingsSection.SECURITY,
        iconRes = R.drawable.ic_clock,
        keywords = "auto lock timeout background snatch theft motion accelerometer clipboard wipe reset",
    ),
)

private fun filterCbSettingsCatalog(query: String): List<CbSettingsSearchEntry> {
    val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return emptyList()
    return CB_SETTINGS_SEARCH_CATALOG.filter { entry ->
        val haystack = "${entry.title} ${entry.summary} ${entry.section.title} ${entry.keywords}"
            .lowercase(Locale.ROOT)
        tokens.all { tok -> haystack.contains(tok) }
    }
}

/**
 * Material 3 Expressive Settings for Confidential Browser matching YTDLnis's main Settings:
 * - Natural-language RAM-only search inside [SettingsStyleTopBar].
 * - Balanced 6-card Bento Grid ("Settings") with live summaries.
 * - Sub-pages with elevate-while-scrolled top bar, [SettingsGroup], [PreferenceCard],
 *   [YtdlSwitch], and [SingleChoiceDialog].
 * - Full GeckoView Extensions Manager + Vault-style "ALLOW SCREENSHOTS" dialog.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CbSettingsSheet(
    publicMeta: CbPublicMeta,
    settings: CbEncryptedSettings,
    fireproofDomains: Set<String>,
    installedExtensions: List<CbInstalledExtension>,
    installingExtensionUrls: Set<String>,
    privateVaultInitialized: Boolean,
    activeSection: CbSettingsSection?,
    onSelectSection: (CbSettingsSection?) -> Unit,
    onUpdatePublicMeta: (CbPublicMeta) -> Unit,
    onUpdateSettings: (CbEncryptedSettings) -> Unit,
    onRemoveFireproofDomain: (String) -> Unit,
    onInstallExtension: (xpiUrl: String) -> Unit,
    onToggleExtension: (extensionId: String, enabled: Boolean) -> Unit,
    onUninstallExtension: (extensionId: String) -> Unit,
    onOpenExtensionOptions: (extensionId: String) -> Unit,
    onWipeBrowser: () -> Unit,
    onSecureDialogVisibilityChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmWipe by remember { mutableStateOf(false) }
    var showDisableScreenshotDialog by remember { mutableStateOf(false) }
    var isSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var subPageScrolled by remember(activeSection) { mutableStateOf(false) }

    val cs = MaterialTheme.colorScheme
    val headerTopPadding = rememberGradientHeaderTopPadding()

    val topBarSurface by animateColorAsState(
        targetValue = if (subPageScrolled && !isSearchActive) {
            cs.surfaceContainerLow
        } else {
            cs.surface
        },
        label = "cb_settings_topbar_surface",
    )

    val bentoCards = remember(
        publicMeta,
        settings,
        fireproofDomains.size,
        installedExtensions,
        privateVaultInitialized,
    ) {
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
        val enabledExtCount = installedExtensions.count { it.enabled }
        val extLabel = when {
            installedExtensions.isEmpty() -> "uBlock, Dark Reader…"
            enabledExtCount == 1 -> "1 active"
            else -> "$enabledExtCount active"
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
                fullWidth = false,
                minHeight = 152,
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
                subtitle = "${settings.downloadEngine.shortLabel} • $destLabel",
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
                id = CbSettingsSection.EXTENSIONS.id,
                title = CbSettingsSection.EXTENSIONS.title,
                subtitle = extLabel,
                badge = enabledExtCount.takeIf { it > 0 },
                iconRes = R.drawable.ic_code,
                hue = 330f,
                shape = MaterialShapes.SoftBurst,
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

    val searchMatches = remember(searchQuery) { filterCbSettingsCatalog(searchQuery) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surface)
            .navigationBarsPadding(),
    ) {
        if (isSearchActive && searchQuery.isNotBlank()) {
            // Live natural-language Settings Search results (100% RAM-only)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(top = headerTopPadding + 6.dp, bottom = 28.dp),
            ) {
                if (searchMatches.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "No matching browser settings for \"$searchQuery\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                } else {
                    SettingsGroup(title = "Matches (${searchMatches.size})") {
                        searchMatches.forEach { hit ->
                            PreferenceCard(
                                title = hit.title,
                                summary = "${hit.section.title} • ${hit.summary}",
                                iconRes = hit.iconRes,
                                showChevron = true,
                                onClick = {
                                    isSearchActive = false
                                    searchQuery = ""
                                    onSelectSection(hit.section)
                                },
                            )
                        }
                    }
                }
            }
        } else {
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
                    subPageScrolled = false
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
                    val scrollState = rememberScrollState()
                    subPageScrolled = scrollState.value > 8

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState)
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
                                SettingsGroup(title = "Download Engine") {
                                    val engineEntries = listOf(
                                        CbDownloadEngine.VORTEX_IDM.displayName,
                                        CbDownloadEngine.YT_DLP.displayName,
                                    )
                                    val engineIdx = if (settings.downloadEngine == CbDownloadEngine.VORTEX_IDM) 0 else 1
                                    CbListPreference(
                                        title = "Download engine",
                                        iconRes = R.drawable.ic_downloads,
                                        entries = engineEntries,
                                        selectedIndex = engineIdx,
                                        onSelect = { idx ->
                                            val chosen = if (idx == 0) CbDownloadEngine.VORTEX_IDM else CbDownloadEngine.YT_DLP
                                            onUpdateSettings(settings.copy(downloadEngine = chosen))
                                        },
                                    )
                                }

                                Spacer(Modifier.height(6.dp))

                                SettingsGroup(title = "Destination") {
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
                                }

                                Spacer(Modifier.height(6.dp))

                                if (settings.downloadEngine == CbDownloadEngine.VORTEX_IDM) {
                                    SettingsGroup(title = "Vortex Engine") {
                                        val connOptions = listOf(1, 4, 8, 16)
                                        val connLabels = listOf(
                                            "1 (Single)",
                                            "4 (Balanced)",
                                            "8 (Fast — Recommended)",
                                            "16 (Max)",
                                        )
                                        val connIdx = connOptions.indexOfFirst { it >= settings.vortexConnections }
                                            .takeIf { it >= 0 } ?: 2
                                        CbListPreference(
                                            title = "Parallel connections",
                                            iconRes = R.drawable.ic_download_rounded,
                                            entries = connLabels,
                                            selectedIndex = connIdx,
                                            onSelect = { idx ->
                                                onUpdateSettings(settings.copy(vortexConnections = connOptions[idx]))
                                            },
                                        )
                                        CbSwitchPreference(
                                            title = "Deep stream sniffing",
                                            summary = "Detect disguised HLS/DASH manifests and instant resolutions passively",
                                            iconRes = R.drawable.ic_search_rounded,
                                            checked = settings.vortexDeepSniffing,
                                            onCheckedChange = { onUpdateSettings(settings.copy(vortexDeepSniffing = it)) },
                                        )
                                    }
                                } else {
                                    SettingsGroup(title = "yt-dlp Options") {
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
                                        title = "VPN Kill-Switch (app-level)",
                                        summary = "Stop loads & downloads if VPN drops. For kernel-level guarantee, also enable Android Always-on VPN lockdown.",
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
                                        title = "Safe Browsing protection",
                                        summary = "Warn against malware & phishing sites (disable if you prefer zero Safe Browsing list updates)",
                                        iconRes = R.drawable.ic_cb_shield_vpn,
                                        checked = settings.safeBrowsingEnabled,
                                        onCheckedChange = { onUpdateSettings(settings.copy(safeBrowsingEnabled = it)) },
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

                            CbSettingsSection.EXTENSIONS -> {
                                if (installedExtensions.isNotEmpty()) {
                                    SettingsGroup(title = "Installed (${installedExtensions.size})") {
                                        installedExtensions.forEach { ext ->
                                            val ver = ext.version.takeIf { it.isNotBlank() }?.let { "v$it • " }.orEmpty()
                                            val privNote = if (ext.allowedInPrivateBrowsing) "Private mode ON" else "Private mode OFF"
                                            PreferenceCard(
                                                title = ext.name,
                                                summary = "$ver$privNote",
                                                iconRes = R.drawable.ic_code,
                                                onClick = if (ext.optionsPageUrl.isNotBlank() && ext.enabled) {
                                                    { onOpenExtensionOptions(ext.id) }
                                                } else null,
                                                trailing = {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        if (ext.optionsPageUrl.isNotBlank() && ext.enabled) {
                                                            IconButton(
                                                                onClick = { onOpenExtensionOptions(ext.id) },
                                                                modifier = Modifier.size(34.dp),
                                                            ) {
                                                                Icon(
                                                                    painter = painterResource(R.drawable.ic_settings),
                                                                    contentDescription = "Extension options",
                                                                    tint = cs.primary,
                                                                    modifier = Modifier.size(18.dp),
                                                                )
                                                            }
                                                        }
                                                        YtdlSwitch(
                                                            checked = ext.enabled,
                                                            onCheckedChange = { onToggleExtension(ext.id, it) },
                                                        )
                                                        Spacer(Modifier.width(4.dp))
                                                        IconButton(
                                                            onClick = { onUninstallExtension(ext.id) },
                                                            modifier = Modifier.size(32.dp),
                                                        ) {
                                                            Icon(
                                                                painter = painterResource(R.drawable.ic_close_rounded),
                                                                contentDescription = "Uninstall extension",
                                                                tint = cs.onSurfaceVariant,
                                                                modifier = Modifier.size(17.dp),
                                                            )
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(6.dp))
                                }

                                SettingsGroup(title = "Privacy Add-ons (Mozilla AMO)") {
                                    val installedIds = remember(installedExtensions) {
                                        installedExtensions.mapTo(HashSet()) { it.id }
                                    }
                                    CbExtensionCatalog.curated.forEach { item ->
                                        val isInstalled = item.id in installedIds
                                        val isInstalling = item.xpiUrl in installingExtensionUrls
                                        PreferenceCard(
                                            title = item.name,
                                            summary = item.summary,
                                            iconRes = R.drawable.ic_code,
                                            trailing = {
                                                when {
                                                    isInstalling -> {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier
                                                                .padding(end = 8.dp)
                                                                .size(22.dp),
                                                            strokeWidth = 2.4.dp,
                                                        )
                                                    }
                                                    isInstalled -> {
                                                        Surface(
                                                            shape = RoundedCornerShape(50),
                                                            color = cs.secondaryContainer,
                                                        ) {
                                                            Text(
                                                                text = "Installed",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = cs.onSecondaryContainer,
                                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                            )
                                                        }
                                                    }
                                                    else -> {
                                                        FilledTonalButton(
                                                            onClick = { onInstallExtension(item.xpiUrl) },
                                                            shape = RoundedCornerShape(50),
                                                        ) {
                                                            Text("Install", style = MaterialTheme.typography.labelMedium)
                                                        }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }

                                Spacer(Modifier.height(6.dp))

                                SettingsGroup(title = "Custom Add-on") {
                                    CbTextPreference(
                                        title = "Install from HTTPS .xpi URL",
                                        summary = "Install any Firefox Android signed extension from addons.mozilla.org",
                                        iconRes = R.drawable.ic_link,
                                        initialValue = "",
                                        hint = "https://addons.mozilla.org/firefox/downloads/latest/.../latest.xpi",
                                        onConfirm = { url ->
                                            val trimmed = url.trim()
                                            if (trimmed.startsWith("https://", ignoreCase = true)) {
                                                onInstallExtension(trimmed)
                                            }
                                        },
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = cs.surfaceContainerLow,
                                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = "Installed extensions run inside private RAM tabs with telemetry disabled by default. Downloads route through your active VPN and are cleanly removed if you Wipe & Reset Confidential Browser.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(14.dp),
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
                                            onUpdateSettings(
                                                settings.copy(
                                                    schemaVersion = CbEncryptedSettings.CURRENT_SCHEMA_VERSION,
                                                    autoLockSeconds = lockValues[idx],
                                                )
                                            )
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
        }

        // Floating Settings-style top bar with natural-language search + elevate-while-scrolled
        Column(modifier = Modifier.align(Alignment.TopCenter)) {
            SettingsStyleTopBar(
                title = activeSection?.title ?: "Settings",
                onBack = {
                    when {
                        isSearchActive -> {
                            isSearchActive = false
                            searchQuery = ""
                        }
                        activeSection != null -> onSelectSection(null)
                        else -> onBack()
                    }
                },
                isSearchAllowed = activeSection == null,
                isSearchActive = isSearchActive,
                searchQuery = searchQuery,
                searchHint = "Search settings (e.g. uBlock, VPN, screenshots)…",
                onSearchActiveChange = { active ->
                    isSearchActive = active
                    if (!active) searchQuery = ""
                },
                onSearchQueryChange = { searchQuery = it },
                surfaceColor = topBarSurface,
            )
            if (subPageScrolled && !isSearchActive) {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            }
        }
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
                Text("Permanently shreds all encrypted browser cookies, bookmarks, Fireproof sites, installed extensions, and browser settings. Private Vault media is untouched.")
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
