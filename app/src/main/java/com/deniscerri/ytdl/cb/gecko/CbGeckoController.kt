package com.deniscerri.ytdl.cb.gecko

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.deniscerri.ytdl.cb.CbCookieEntry
import com.deniscerri.ytdl.cb.CbDohProvider
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.cb.CbProfileSlot
import com.deniscerri.ytdl.cb.CbSearchEngine
import com.deniscerri.ytdl.cb.CbSessionManager
import com.deniscerri.ytdl.cb.CbStorage
import com.deniscerri.ytdl.cb.CbTabSnapshot
import com.deniscerri.ytdl.cb.CbTabViewStyle
import com.deniscerri.ytdl.cb.CbUrlNormalizer
import com.deniscerri.ytdl.cb.ui.CbDetectedMedia
import com.deniscerri.ytdl.cb.ui.CbDomAssistResult
import com.deniscerri.ytdl.cb.ui.CbDomVideoElement
import com.deniscerri.ytdl.cb.ui.CbInstalledExtension
import com.deniscerri.ytdl.cb.ui.CbLoadError
import com.deniscerri.ytdl.cb.ui.CbTabUiModel
import com.deniscerri.ytdl.cb.ui.CbWebChoiceItem
import com.deniscerri.ytdl.cb.ui.CbWebDateTimeKind
import com.deniscerri.ytdl.cb.ui.CbWebPromptRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class CbUrlCookieBundle(
    val netscapeCookies: String,
    val userAgent: String,
    val cookieHeader: String = "",
)

data class CbExtensionPromptRequest(
    val extensionId: String,
    val extensionName: String,
    val isUpdate: Boolean,
    val permissions: List<String>,
    val origins: List<String>,
    val onDecision: (allow: Boolean) -> Unit,
)

/**
 * Isolated `:cb` process controller wrapping a single hardened Mozilla [GeckoRuntime],
 * multi-tab private [GeckoSession] pool, and the built-in WebExtension bridge (`cb_extension`).
 *
 * Security & RAM guarantees:
 * - Always creates sessions with `usePrivateMode(true)`, `useTrackingProtection(true)`, and
 *   `suspendMediaWhenInactive(true)`.
 * - Isolates Primary vs Decoy Gecko profiles via `-profile <no_backup/cb_gecko_profiles/{slot}>`
 *   and scrubs ephemeral caches on Fire/shutdown.
 * - Disables WebRTC (`media.peerconnection.enabled = false`), disk HTTP/media cache, WebAuthn/GMS,
 *   search suggestions, telemetry/studies, prefetch, captive portal, battery/beacon/geo APIs,
 *   autofill, and remote debugging.
 * - Hibernates background tabs (`setActive(false)` + `PRIORITY_DEFAULT`).
 * - Suppresses lock-screen media notifications via [MediaSession.Delegate] and pauses media on lock.
 * - Enforces VPN Kill-Switch, LNA blocking, explicit extension permission review, and blocks
 *   external app URI escapes by default.
 */
class CbGeckoController(
    context: Context,
    private val isVpnBlockedProvider: () -> Boolean,
    private val onVpnBlockedNavigation: () -> Unit,
    private val onExternalSchemeBlocked: (String) -> Unit,
    private val onExternalDownloadIntercepted: (url: String, contentType: String) -> Unit,
    private val onFullscreenChanged: (Boolean) -> Unit,
    private val onCheckpointSessionRequested: () -> Unit,
    private val onExtensionPermissionPrompt: ((CbExtensionPromptRequest) -> Unit)? = null,
    private val onWebPrompt: ((CbWebPromptRequest) -> Unit)? = null,
    private val onWebPromptDismissed: ((CbWebPromptRequest) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private class ManagedTab(
        val id: String,
        val session: GeckoSession,
        var model: CbTabUiModel,
        var activeMediaSession: MediaSession? = null,
        @Volatile var scrollY: Int = 0,
    )

    private var runtime: GeckoRuntime? = null
    private var attachedView: GeckoView? = null
    private val tabs = mutableListOf<ManagedTab>()
    private var activeTabId: String? = null

    private val _tabsState = MutableStateFlow<List<CbTabUiModel>>(emptyList())
    val tabsState: StateFlow<List<CbTabUiModel>> = _tabsState.asStateFlow()

    private val _activeTabIdState = MutableStateFlow<String?>(null)
    val activeTabIdState: StateFlow<String?> = _activeTabIdState.asStateFlow()

    private val _isBridgeReady = MutableStateFlow(false)
    val isBridgeReady: StateFlow<Boolean> = _isBridgeReady.asStateFlow()

    private val _extensionsState = MutableStateFlow<List<CbInstalledExtension>>(emptyList())
    val extensionsState: StateFlow<List<CbInstalledExtension>> = _extensionsState.asStateFlow()

    private val userExtensionsById = ConcurrentHashMap<String, WebExtension>()
    private val pendingUserInstallUrls = ConcurrentHashMap.newKeySet<String>()
    private val pendingPromptDeniers = ConcurrentHashMap.newKeySet<() -> Unit>()
    private val pendingWebPromptDismissers = ConcurrentHashMap.newKeySet<() -> Unit>()

    @Volatile
    private var nativePort: WebExtension.Port? = null
    private val bridgeReadyDeferred = CompletableDeferred<Unit>()
    private val reqSeq = AtomicInteger(1)
    private val pendingRpc = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private var isShutDown = false

    fun initialize(
        settings: CbEncryptedSettings,
        profileSlot: CbProfileSlot = CbProfileSlot.PRIMARY,
    ) {
        if (runtime != null || isShutDown) return

        val configYaml = writePrivacyConfigYaml(settings)
        val profileDir = CbStorage.geckoProfileDir(appContext, profileSlot)
        val safeBrowsingMode = if (settings.safeBrowsingEnabled) {
            ContentBlocking.SafeBrowsing.DEFAULT
        } else {
            ContentBlocking.SafeBrowsing.NONE
        }
        val cbSettingsBuilder = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .safeBrowsing(safeBrowsingMode)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
            .emailTrackerBlockingPrivateMode(true)
            .strictSocialTrackingProtection(true)
            .cookiePurging(true)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)

        val runtimeBuilder = GeckoRuntimeSettings.Builder()
            .arguments(arrayOf("-profile", profileDir.absolutePath))
            .configFilePath(configYaml.absolutePath)
            .contentBlocking(cbSettingsBuilder.build())
            .globalPrivacyControlEnabled(true)
            .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
            .loginAutofillEnabled(false)
            .creditCardSecurityCodeEnabled(false)
            .translationsOfferPopup(false)
            .lowMemoryDetection(true)
            .remoteDebuggingEnabled(false)
            .consoleOutput(false)
            .debugLogging(false)
            .aboutConfigEnabled(false)
            .setLnaEnabled(true)
            .setLnaBlocking(true)
            .setLnaBlockTrackers(true)

        if (settings.dohProvider != CbDohProvider.OFF && settings.dohProvider.trrUri.isNotBlank()) {
            runtimeBuilder
                .trustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_ONLY)
                .trustedRecursiveResolverUri(settings.dohProvider.trrUri)
        } else {
            runtimeBuilder.trustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_DISABLED)
        }

        val rt: GeckoRuntime = synchronized(runtimeLock) {
            val existing = sharedRuntime
            if (existing != null && !sharedRuntimeShutDown) {
                if (sharedRuntimeProfileSlot != null && sharedRuntimeProfileSlot != profileSlot) {
                    throw IllegalStateException("GeckoRuntime profile slot mismatch")
                }
                existing
            } else {
                val created = GeckoRuntime.create(appContext, runtimeBuilder.build())
                // Avoid spawning excessive isolated content processes on 4 GB devices while still isolating
                // high-value sites (login / COOP).
                runCatching {
                    created.settings.setWebContentIsolationStrategy(GeckoRuntimeSettings.STRATEGY_ISOLATE_HIGH_VALUE)
                }
                sharedRuntime = created
                sharedRuntimeProfileSlot = profileSlot
                sharedRuntimeShutDown = false
                created
            }
        }
        runtime = rt
        applyRuntimeSettings(settings)

        CbSessionManager.registerGeckoShutdownHook {
            shutdown(terminateRuntime = true)
        }

        configureExtensionPromptDelegate(rt)
        installBuiltInBridgeExtension(rt)
        refreshExtensions()
    }

    fun applyRuntimeSettings(settings: CbEncryptedSettings) {
        val rt = runtime ?: return
        runCatching {
            val s = rt.settings
            s.setGlobalPrivacyControl(true)
            s.setFingerprintingProtection(settings.strictAntiFingerprinting)
            s.setFingerprintingProtectionPrivateBrowsing(settings.strictAntiFingerprinting)
            s.contentBlocking.setSafeBrowsing(
                if (settings.safeBrowsingEnabled) ContentBlocking.SafeBrowsing.DEFAULT
                else ContentBlocking.SafeBrowsing.NONE
            )
            if (settings.dohProvider != CbDohProvider.OFF && settings.dohProvider.trrUri.isNotBlank()) {
                s.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_ONLY)
                s.setTrustedRecursiveResolverUri(settings.dohProvider.trrUri)
            } else {
                s.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_DISABLED)
            }
        }
    }

    fun attachGeckoView(view: GeckoView) {
        attachedView = view
        view.setAutofillEnabled(false)
        val active = currentManagedTab()
        if (active != null && view.session !== active.session) {
            view.setSession(active.session)
        }
    }

    fun detachGeckoView(view: GeckoView) {
        if (attachedView === view) {
            runCatching { view.releaseSession() }
            attachedView = null
        }
    }

    fun ensureAtLeastOneTab(initialSnapshots: List<CbTabSnapshot> = emptyList()) {
        if (tabs.isNotEmpty()) return
        if (initialSnapshots.isNotEmpty()) {
            var restoredActiveId: String? = null
            initialSnapshots.take(MAX_TABS).forEach { snap ->
                val tab = createTabInternal(
                    initialUrl = snap.url.takeIf { it.startsWith("http") },
                    initialTitle = snap.title.ifBlank { "Private Tab" },
                    activate = false,
                )
                if (snap.isActive) restoredActiveId = tab.id
            }
            selectTab(restoredActiveId ?: tabs.first().id)
        } else {
            createNewTab(initialUrl = null, activate = true)
        }
    }

    fun createNewTab(initialUrl: String? = null, activate: Boolean = true): String {
        val tab = createTabInternal(initialUrl = initialUrl, initialTitle = "New Tab", activate = activate)
        return tab.id
    }

    private fun createTabInternal(
        initialUrl: String?,
        initialTitle: String,
        activate: Boolean,
        openSession: Boolean = true,
    ): ManagedTab {
        val rt = checkNotNull(runtime) { "GeckoRuntime not initialized" }
        val desktopDefault = CbSessionManager.settings.desktopModeDefault
        val sessionSettings = GeckoSessionSettings.Builder()
            .usePrivateMode(true)
            .useTrackingProtection(true)
            .suspendMediaWhenInactive(true)
            .userAgentMode(
                if (desktopDefault) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            )
            .viewportMode(
                if (desktopDefault) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            )
            .build()

        val id = UUID.randomUUID().toString()
        val session = GeckoSession(sessionSettings)
        val managed = ManagedTab(
            id = id,
            session = session,
            model = CbTabUiModel(
                id = id,
                url = initialUrl.orEmpty(),
                title = initialTitle,
                desktopMode = desktopDefault,
            ),
        )
        wireSessionDelegates(managed)
        if (openSession) {
            session.open(rt)
        }
        tabs.add(managed)

        if (openSession) {
            if (activate) {
                selectTab(id)
            } else {
                session.setActive(false)
                session.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
                publishTabsState()
            }
            if (!initialUrl.isNullOrBlank()) {
                loadResolvedUrl(id, initialUrl)
            }
        } else {
            // Unopened session handed back to GeckoView (e.g. target="_blank" in onNewSession);
            // GeckoView opens it immediately after return, so activate it on the next UI pass.
            publishTabsState()
            if (activate) {
                mainHandler.post {
                    if (!isShutDown && tabs.any { it.id == id }) {
                        selectTab(id)
                    }
                }
            }
        }
        return managed
    }

    fun selectTab(tabId: String) {
        val target = tabs.firstOrNull { it.id == tabId } ?: return
        val prev = currentManagedTab()
        if (prev != null && prev.id != target.id) {
            captureTabThumbnailIfEnabled(prev)
            prev.activeMediaSession?.pause()
            prev.session.setActive(false)
            prev.session.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
        }
        activeTabId = target.id
        target.session.setActive(true)
        target.session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        attachedView?.let { gv ->
            if (gv.session !== target.session) {
                gv.releaseSession()
                gv.setSession(target.session)
            }
        }
        publishTabsState()
    }

    fun closeTab(tabId: String) {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return
        val removed = tabs.removeAt(index)
        val wasActive = activeTabId == tabId
        removed.activeMediaSession?.stop()
        if (attachedView?.session === removed.session) {
            attachedView?.releaseSession()
        }
        runCatching { removed.session.close() }
        eraseBitmapIfPresent(removed.model.thumbnail)

        if (tabs.isEmpty()) {
            activeTabId = null
            createNewTab(initialUrl = null, activate = true)
        } else if (wasActive) {
            val nextTab = tabs[index.coerceAtMost(tabs.lastIndex)]
            selectTab(nextTab.id)
        } else {
            publishTabsState()
        }
    }

    fun submitInput(rawInput: String) {
        val active = currentManagedTab() ?: return
        val settings = CbSessionManager.settings
        val resolved = CbSearchEngine.resolveNavigationInput(
            rawInput = rawInput,
            engine = settings.searchEngine,
            customTemplate = settings.customSearchUrl,
        )
        loadResolvedUrl(active.id, resolved)
    }

    fun loadUrlInActiveTab(url: String) {
        val active = currentManagedTab() ?: return
        loadResolvedUrl(active.id, url)
    }

    private fun loadResolvedUrl(tabId: String, url: String) {
        if (isVpnBlockedProvider()) {
            onVpnBlockedNavigation()
            return
        }
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        tab.model = tab.model.copy(url = url, detectedMedia = emptyList(), loadError = null)
        publishTabsState()
        clearBridgeMediaCacheAsync()
        tab.session.loadUri(url)
    }

    fun goBack(): Boolean {
        val active = currentManagedTab() ?: return false
        return if (active.model.canGoBack) {
            active.session.goBack()
            true
        } else {
            false
        }
    }

    fun goForward() {
        val active = currentManagedTab() ?: return
        if (active.model.canGoForward) active.session.goForward()
    }

    fun reloadOrStop() {
        val active = currentManagedTab() ?: return
        if (active.model.isLoading) {
            active.session.stop()
        } else if (!active.model.isBlank) {
            if (isVpnBlockedProvider()) {
                onVpnBlockedNavigation()
                return
            }
            if (active.model.loadError != null && active.model.url.startsWith("http", ignoreCase = true)) {
                loadResolvedUrl(active.id, active.model.url)
            } else {
                active.model = active.model.copy(loadError = null)
                publishTabsState()
                active.session.reload()
            }
        }
    }

    fun canActiveTabScrollUp(): Boolean {
        val tab = currentManagedTab() ?: return true
        return tab.scrollY > 4
    }

    fun reloadActiveTab() {
        val active = currentManagedTab() ?: return
        if (active.model.isBlank) return
        if (isVpnBlockedProvider()) {
            onVpnBlockedNavigation()
            return
        }
        if (active.model.loadError != null && active.model.url.startsWith("http", ignoreCase = true)) {
            loadResolvedUrl(active.id, active.model.url)
        } else {
            active.scrollY = 0
            active.model = active.model.copy(loadError = null)
            publishTabsState()
            clearBridgeMediaCacheAsync()
            active.session.reload()
        }
    }

    fun toggleDesktopMode() {
        val active = currentManagedTab() ?: return
        val nextDesktop = !active.model.desktopMode
        active.session.settings.setUserAgentMode(
            if (nextDesktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        active.session.settings.setViewportMode(
            if (nextDesktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
        active.model = active.model.copy(desktopMode = nextDesktop)
        publishTabsState()
        if (!active.model.isBlank) {
            active.session.reload()
        }
    }

    fun exitFullscreen() {
        currentManagedTab()?.session?.exitFullScreen()
    }

    fun pauseAllMedia() {
        tabs.forEach { tab ->
            runCatching { tab.activeMediaSession?.pause() }
        }
    }

    /**
     * Immediately stops all active page loads and pauses media across every tab (e.g. when the
     * VPN tunnel drops while Kill-Switch is enabled).
     */
    fun stopAllTabs() {
        tabs.forEach { tab ->
            runCatching { tab.session.stop() }
            runCatching { tab.activeMediaSession?.pause() }
            if (tab.model.isLoading) {
                tab.model = tab.model.copy(isLoading = false, progress = 0)
            }
        }
        publishTabsState()
    }

    fun activeTabModel(): CbTabUiModel? = currentManagedTab()?.model

    fun snapshotTabs(): List<CbTabSnapshot> = tabs
        .filter { !it.model.isBlank && it.model.url.startsWith("http") }
        .map { tab ->
            CbTabSnapshot(
                id = tab.id,
                url = tab.model.url,
                title = tab.model.title,
                isActive = tab.id == activeTabId,
            )
        }

    // --- Built-in WebExtension Bridge (RAM Cookies + Read-Only Media Stream Observer) ---

    suspend fun awaitBridgeReady(timeoutMs: Long = 3_000L): Boolean {
        return withTimeoutOrNull(timeoutMs) { bridgeReadyDeferred.await(); true } == true
    }

    suspend fun importCookies(cookies: List<CbCookieEntry>): Int {
        if (cookies.isEmpty()) return 0
        if (!awaitBridgeReady()) return 0
        val arr = JSONArray()
        for (c in cookies) {
            val o = JSONObject()
                .put("name", c.name)
                .put("value", c.value)
                .put("domain", c.domain)
                .put("path", c.path)
                .put("secure", c.secure)
                .put("httpOnly", c.httpOnly)
                .put("sameSite", c.sameSite)
                .put("firstPartyDomain", c.firstPartyDomain)
                .put("partitionTopLevelSite", c.partitionTopLevelSite)
            if (c.expiresAtEpochSec != null) {
                o.put("expiresAtEpochSec", c.expiresAtEpochSec)
            }
            arr.put(o)
        }
        val resp = sendBridgeRpc(
            JSONObject().put("cmd", "import_cookies").put("cookies", arr),
            timeoutMs = 5_000L,
        )
        return resp?.optInt("count", 0) ?: 0
    }

    suspend fun exportCookies(): List<CbCookieEntry> {
        if (!awaitBridgeReady(1_500L)) return emptyList()
        val resp = sendBridgeRpc(JSONObject().put("cmd", "export_cookies"), timeoutMs = 4_000L)
            ?: return emptyList()
        val arr = resp.optJSONArray("cookies") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val exp = if (o.isNull("expiresAtEpochSec")) null else o.optLong("expiresAtEpochSec", 0L)
                add(
                    CbCookieEntry(
                        name = o.optString("name", ""),
                        value = o.optString("value", ""),
                        domain = o.optString("domain", ""),
                        path = o.optString("path", "/"),
                        expiresAtEpochSec = exp,
                        secure = o.optBoolean("secure", true),
                        httpOnly = o.optBoolean("httpOnly", false),
                        sameSite = o.optString("sameSite", "lax"),
                        firstPartyDomain = o.optString("firstPartyDomain", ""),
                        partitionTopLevelSite = o.optString("partitionTopLevelSite", ""),
                    )
                )
            }
        }
    }

    suspend fun clearNonFireproofCookies(allowedDomains: Set<String>) {
        if (!awaitBridgeReady(1_500L)) return
        val arr = JSONArray()
        allowedDomains.forEach { arr.put(it) }
        sendBridgeRpc(
            JSONObject().put("cmd", "clear_non_fireproof_cookies").put("allowedDomains", arr),
            timeoutMs = 3_000L,
        )
    }

    /**
     * Reads cookies strictly for [targetUrl] scoped to the originating tab's [topLevelUrl]
     * partition boundary directly out of Gecko's private RAM store without touching disk,
     * returning Netscape format (for yt-dlp StringIO), HTTP `Cookie:` header, and the real
     * captured User-Agent (respecting Desktop vs Mobile mode).
     */
    suspend fun getCookiesForUrl(
        targetUrl: String,
        topLevelUrl: String? = null,
        cookieStoreId: String = "",
    ): CbUrlCookieBundle {
        val defaultUa = runCatching { GeckoSession.getDefaultUserAgent() }.getOrDefault("")
        if (!awaitBridgeReady(1_500L)) {
            return CbUrlCookieBundle(netscapeCookies = "", userAgent = defaultUa)
        }
        val activeUrl = _activeTabIdState.value?.let { id ->
            _tabsState.value.firstOrNull { it.id == id }?.url
        }.orEmpty()
        val effectiveTopLevel = topLevelUrl?.takeIf { it.isNotBlank() } ?: activeUrl
        val payload = JSONObject()
            .put("cmd", "get_cookies_for_url")
            .put("url", targetUrl)
            .put("topLevelUrl", effectiveTopLevel)
        if (cookieStoreId.isNotBlank()) {
            payload.put("cookieStoreId", cookieStoreId)
        }
        val resp = sendBridgeRpc(
            payload,
            timeoutMs = 3_000L,
        )
        val capturedUa = resp?.optString("userAgent", "").orEmpty().trim()
        return CbUrlCookieBundle(
            netscapeCookies = resp?.optString("netscapeCookies", "").orEmpty(),
            userAgent = capturedUa.ifBlank { defaultUa },
            cookieHeader = resp?.optString("cookieHeader", "").orEmpty(),
        )
    }

    suspend fun setSnifferConfig(deepSniffing: Boolean) {
        if (!awaitBridgeReady(1_500L)) return
        sendBridgeRpc(
            JSONObject()
                .put("cmd", "set_sniffer_config")
                .put("deepSniffing", deepSniffing),
            timeoutMs = 2_000L,
        )
    }

    suspend fun scanDomMedia(): CbDomAssistResult? {
        if (!awaitBridgeReady(1_500L)) return null
        val resp = sendBridgeRpc(
            JSONObject().put("cmd", "scan_dom_media"),
            timeoutMs = 2_500L,
        ) ?: return null
        if (!resp.optBoolean("ok", false)) return null
        val data = resp.optJSONObject("data") ?: return null
        val vids = buildList {
            val arr = data.optJSONArray("videoElements")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CbDomVideoElement(
                            src = o.optString("src", ""),
                            isAudio = o.optBoolean("isAudio", false),
                            width = o.optInt("width", 0),
                            height = o.optInt("height", 0),
                            durationSec = o.optDouble("duration", 0.0).takeIf { it.isFinite() } ?: 0.0,
                            currentTimeSec = o.optDouble("currentTime", 0.0).takeIf { it.isFinite() } ?: 0.0,
                            posterUrl = o.optString("poster", ""),
                        )
                    )
                }
            }
        }
        val remoteConfigs = buildList {
            val arr = data.optJSONArray("remoteConfigUrls")
            if (arr != null) {
                val limit = minOf(arr.length(), 4)
                for (i in 0 until limit) {
                    val u = arr.optString(i, "").trim()
                    if (u.startsWith("http://") || u.startsWith("https://")) {
                        add(u)
                    }
                }
            }
        }
        return CbDomAssistResult(
            pageUrl = data.optString("pageUrl", ""),
            pageTitle = data.optString("pageTitle", ""),
            ogTitle = data.optString("ogTitle", ""),
            mediaTitle = data.optString("mediaTitle", ""),
            posterUrl = data.optString("posterUrl", ""),
            videoElements = vids,
            remoteConfigUrls = remoteConfigs,
        )
    }

    // --- User Privacy Extensions (GeckoView WebExtensionController) ---

    private fun configureExtensionPromptDelegate(rt: GeckoRuntime) {
        rt.webExtensionController.setPromptDelegate(object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<out String>,
                origins: Array<out String>,
                dataCollectionPermissions: Array<out String>,
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                // HIGH-05: Only permit installs initiated from Confidential Browser's Extensions tab,
                // require explicit UI review of requested permissions & host origins, and ALWAYS
                // deny telemetry / data collection (`false`).
                val promptHandler = onExtensionPermissionPrompt
                if (pendingUserInstallUrls.isEmpty() || promptHandler == null || isShutDown) {
                    return GeckoResult.fromValue(
                        WebExtension.PermissionPromptResponse(false, false, false)
                    )
                }
                val result = GeckoResult<WebExtension.PermissionPromptResponse>()
                val decided = AtomicBoolean(false)
                var denierRef: (() -> Unit)? = null
                val finish: (Boolean) -> Unit = { allow ->
                    if (decided.compareAndSet(false, true)) {
                        denierRef?.let { pendingPromptDeniers.remove(it) }
                        result.complete(
                            WebExtension.PermissionPromptResponse(
                                allow,
                                allow,
                                false,
                            )
                        )
                    }
                }
                val denier: () -> Unit = { finish(false) }
                denierRef = denier
                pendingPromptDeniers.add(denier)
                val name = extension.metaData.name?.takeIf { it.isNotBlank() } ?: extension.id
                mainHandler.post {
                    if (isShutDown) {
                        finish(false)
                    } else {
                        promptHandler(
                            CbExtensionPromptRequest(
                                extensionId = extension.id,
                                extensionName = name,
                                isUpdate = false,
                                permissions = permissions.toList(),
                                origins = origins.toList(),
                                onDecision = finish,
                            )
                        )
                    }
                }
                return result
            }

            override fun onUpdatePrompt(
                extension: WebExtension,
                permissions: Array<out String>,
                origins: Array<out String>,
                dataCollectionPermissions: Array<out String>,
            ): GeckoResult<AllowOrDeny> {
                // HIGH-05: Never silently grant escalated permissions on extension updates.
                val promptHandler = onExtensionPermissionPrompt
                if (promptHandler == null || isShutDown) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                val result = GeckoResult<AllowOrDeny>()
                val decided = AtomicBoolean(false)
                var denierRef: (() -> Unit)? = null
                val finish: (Boolean) -> Unit = { allow ->
                    if (decided.compareAndSet(false, true)) {
                        denierRef?.let { pendingPromptDeniers.remove(it) }
                        result.complete(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                    }
                }
                val denier: () -> Unit = { finish(false) }
                denierRef = denier
                pendingPromptDeniers.add(denier)
                val name = extension.metaData.name?.takeIf { it.isNotBlank() } ?: extension.id
                mainHandler.post {
                    if (isShutDown) {
                        finish(false)
                    } else {
                        promptHandler(
                            CbExtensionPromptRequest(
                                extensionId = extension.id,
                                extensionName = name,
                                isUpdate = true,
                                permissions = permissions.toList(),
                                origins = origins.toList(),
                                onDecision = finish,
                            )
                        )
                    }
                }
                return result
            }
        })
    }

    fun refreshExtensions() {
        val controller = runtime?.webExtensionController ?: return
        controller.list().accept(
            { list ->
                val installed = mutableListOf<CbInstalledExtension>()
                userExtensionsById.clear()
                list?.forEach { ext ->
                    if (ext == null || ext.isBuiltIn || ext.id == BRIDGE_EXTENSION_ID) return@forEach
                    userExtensionsById[ext.id] = ext
                    val meta = ext.metaData
                    installed.add(
                        CbInstalledExtension(
                            id = ext.id,
                            name = meta.name?.takeIf { it.isNotBlank() } ?: ext.id,
                            version = meta.version.orEmpty(),
                            description = meta.description.orEmpty(),
                            enabled = meta.enabled,
                            allowedInPrivateBrowsing = meta.allowedInPrivateBrowsing,
                            optionsPageUrl = meta.optionsPageUrl.orEmpty(),
                        )
                    )
                }
                installed.sortBy { it.name.lowercase(Locale.ROOT) }
                _extensionsState.value = installed
            },
            { /* non-fatal */ },
        )
    }

    fun installExtension(
        xpiUrl: String,
        onComplete: (Boolean, String?) -> Unit,
    ) {
        val trimmed = xpiUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            onComplete(false, "Extension URL must use HTTPS.")
            return
        }
        if (isVpnBlockedProvider()) {
            mainHandler.post { onVpnBlockedNavigation() }
            onComplete(false, "Connect VPN first (Kill-Switch active).")
            return
        }
        val controller = runtime?.webExtensionController
        if (controller == null) {
            onComplete(false, "Browser engine is still starting.")
            return
        }
        pendingUserInstallUrls.add(trimmed)
        controller.install(trimmed, WebExtensionController.INSTALLATION_METHOD_MANAGER).accept(
            { ext ->
                pendingUserInstallUrls.remove(trimmed)
                if (ext == null) {
                    refreshExtensions()
                    onComplete(false, "Extension installation returned empty result.")
                    return@accept
                }
                controller.setAllowedInPrivateBrowsing(ext, true).accept(
                    {
                        refreshExtensions()
                        onComplete(true, null)
                    },
                    {
                        refreshExtensions()
                        onComplete(true, null)
                    },
                )
            },
            { err ->
                pendingUserInstallUrls.remove(trimmed)
                refreshExtensions()
                onComplete(false, err?.message ?: "Failed to install extension.")
            },
        )
    }

    fun setExtensionEnabled(
        extensionId: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val controller = runtime?.webExtensionController ?: run { onComplete(false); return }
        val ext = userExtensionsById[extensionId] ?: run { onComplete(false); return }
        val op = if (enabled) {
            controller.enable(ext, WebExtensionController.EnableSource.USER)
        } else {
            controller.disable(ext, WebExtensionController.EnableSource.USER)
        }
        op.accept(
            { updated ->
                if (enabled && updated != null && !updated.metaData.allowedInPrivateBrowsing) {
                    controller.setAllowedInPrivateBrowsing(updated, true).accept(
                        { refreshExtensions(); onComplete(true) },
                        { refreshExtensions(); onComplete(true) },
                    )
                } else {
                    refreshExtensions()
                    onComplete(true)
                }
            },
            {
                refreshExtensions()
                onComplete(false)
            },
        )
    }

    fun uninstallExtension(
        extensionId: String,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val controller = runtime?.webExtensionController ?: run { onComplete(false); return }
        val ext = userExtensionsById[extensionId] ?: run { onComplete(false); return }
        controller.uninstall(ext).accept(
            {
                userExtensionsById.remove(extensionId)
                refreshExtensions()
                onComplete(true)
            },
            {
                refreshExtensions()
                onComplete(false)
            },
        )
    }

    fun openExtensionOptions(extensionId: String): Boolean {
        val ext = userExtensionsById[extensionId] ?: return false
        val url = ext.metaData.optionsPageUrl?.takeIf { it.isNotBlank() } ?: return false
        createNewTab(initialUrl = url, activate = true)
        return true
    }

    fun uninstallAllUserExtensions() {
        val controller = runtime?.webExtensionController ?: return
        userExtensionsById.values.toList().forEach { ext ->
            runCatching { controller.uninstall(ext) }
        }
        userExtensionsById.clear()
        _extensionsState.value = emptyList()
    }

    fun dismissPendingWebPrompts() {
        pendingWebPromptDismissers.toList().forEach { runCatching { it() } }
        pendingWebPromptDismissers.clear()
    }

    fun shutdown(terminateRuntime: Boolean = true) {
        if (isShutDown) return
        isShutDown = true
        pendingUserInstallUrls.clear()
        pendingPromptDeniers.toList().forEach { runCatching { it() } }
        pendingPromptDeniers.clear()
        dismissPendingWebPrompts()
        pendingRpc.values.forEach { it.cancel() }
        pendingRpc.clear()
        if (terminateRuntime) {
            runCatching { nativePort?.disconnect() }
            synchronized(runtimeLock) {
                if (sharedNativePort === nativePort) sharedNativePort = null
            }
        } else {
            // Detach port callbacks from this torn-down controller while keeping the shared
            // process-wide GeckoRuntime & bridge port warm for activity recreation.
            nativePort?.setDelegate(null)
        }
        nativePort = null
        tabs.forEach { tab ->
            runCatching { tab.activeMediaSession?.stop() }
            runCatching { tab.session.close() }
            eraseBitmapIfPresent(tab.model.thumbnail)
        }
        tabs.clear()
        activeTabId = null
        attachedView?.let { runCatching { it.releaseSession() } }
        attachedView = null
        if (terminateRuntime) {
            synchronized(runtimeLock) {
                sharedRuntimeShutDown = true
                sharedRuntime = null
                sharedRuntimeProfileSlot = null
                sharedNativePort = null
            }
            runCatching { runtime?.shutdown() }
        }
        runtime = null
    }

    // --- Internals ---

    private fun currentManagedTab(): ManagedTab? = tabs.firstOrNull { it.id == activeTabId }

    private fun findTabForDetectedUrl(matchUrl: String): ManagedTab? {
        if (matchUrl.isBlank()) return null
        val noFrag = matchUrl.substringBefore('#')
        tabs.firstOrNull { it.model.url.substringBefore('#') == noFrag }?.let { return it }
        tabs.firstOrNull { CbUrlNormalizer.isSameLogicalDocument(it.model.url, matchUrl) }?.let { return it }
        return null
    }

    private fun publishTabsState() {
        _tabsState.value = tabs.map { it.model }
        _activeTabIdState.value = activeTabId
    }

    private fun bindNativePort(port: WebExtension.Port) {
        nativePort = port
        synchronized(runtimeLock) {
            sharedNativePort = port
        }
        port.setDelegate(object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, p: WebExtension.Port) {
                handleBridgePortMessage(message)
            }

            override fun onDisconnect(p: WebExtension.Port) {
                if (nativePort === p) {
                    nativePort = null
                    _isBridgeReady.value = false
                }
                synchronized(runtimeLock) {
                    if (sharedNativePort === p) sharedNativePort = null
                }
            }
        })
        _isBridgeReady.value = true
        bridgeReadyDeferred.complete(Unit)
    }

    private fun installBuiltInBridgeExtension(rt: GeckoRuntime) {
        val existingPort = synchronized(runtimeLock) { sharedNativePort }
        if (existingPort != null) {
            bindNativePort(existingPort)
        }
        val controller = rt.webExtensionController
        controller.ensureBuiltIn(BRIDGE_EXTENSION_URI, BRIDGE_EXTENSION_ID).accept(
            { ext ->
                if (ext == null) return@accept
                controller.setAllowedInPrivateBrowsing(ext, true).accept(
                    { allowedExt ->
                        val target = allowedExt ?: ext
                        target.setMessageDelegate(
                            object : WebExtension.MessageDelegate {
                                override fun onConnect(port: WebExtension.Port) {
                                    bindNativePort(port)
                                }
                            },
                            NATIVE_APP_NAME,
                        )
                    },
                    { /* non-fatal */ },
                )
            },
            { /* non-fatal */ },
        )
    }

    private fun handleBridgePortMessage(rawMessage: Any) {
        val obj = rawMessage as? JSONObject ?: return
        when (obj.optString("type")) {
            "bridge_ready" -> {
                _isBridgeReady.value = true
                bridgeReadyDeferred.complete(Unit)
            }
            "response" -> {
                val reqId = obj.optString("reqId")
                pendingRpc.remove(reqId)?.complete(obj)
            }
            "media_detected" -> {
                val streamUrl = obj.optString("url")
                if (streamUrl.isBlank()) return
                val headersObj = obj.optJSONObject("headers")
                val headersMap = buildMap<String, String> {
                    if (headersObj != null) {
                        val keys = headersObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = headersObj.optString(k, "")
                            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                        }
                    }
                }
                val detected = CbDetectedMedia(
                    url = streamUrl,
                    kind = obj.optString("kind", "VIDEO"),
                    isManifest = obj.optBoolean("isManifest", false),
                    contentType = obj.optString("contentType", ""),
                    contentLength = obj.optLong("contentLength", 0L),
                    documentUrl = obj.optString("documentUrl", ""),
                    topLevelUrl = obj.optString("topLevelUrl", ""),
                    cookieStoreId = obj.optString("cookieStoreId", ""),
                    requestHeaders = headersMap,
                    etag = obj.optString("etag", ""),
                    lastModified = obj.optString("lastModified", ""),
                    supportsRanges = obj.optBoolean("supportsRanges", false),
                    suggestedFilename = obj.optString("suggestedFilename", ""),
                    manifestBody = obj.optString("manifestBody", ""),
                    qualityHint = obj.optInt("qualityHint", 0),
                )
                mainHandler.post {
                    val matchUrl = detected.topLevelUrl.ifBlank { detected.documentUrl }
                    val target = findTabForDetectedUrl(matchUrl) ?: currentManagedTab() ?: return@post
                    val existingIdx = target.model.detectedMedia.indexOfFirst { it.url == detected.url }
                    val updated = if (existingIdx >= 0) {
                        val prev = target.model.detectedMedia[existingIdx]
                        // Upgrade existing entry if manifestBody or richer headers arrived
                        val merged = prev.copy(
                            manifestBody = detected.manifestBody.ifBlank { prev.manifestBody },
                            contentLength = if (detected.contentLength > 0L) detected.contentLength else prev.contentLength,
                            requestHeaders = if (detected.requestHeaders.isNotEmpty()) detected.requestHeaders else prev.requestHeaders,
                            suggestedFilename = detected.suggestedFilename.ifBlank { prev.suggestedFilename },
                            etag = detected.etag.ifBlank { prev.etag },
                            lastModified = detected.lastModified.ifBlank { prev.lastModified },
                            supportsRanges = detected.supportsRanges || prev.supportsRanges,
                            qualityHint = if (detected.qualityHint > 0) detected.qualityHint else prev.qualityHint,
                        )
                        target.model.detectedMedia.toMutableList().apply { set(existingIdx, merged) }
                    } else {
                        (listOf(detected) + target.model.detectedMedia).take(MAX_MEDIA_PER_TAB)
                    }
                    target.model = target.model.copy(detectedMedia = updated)
                    publishTabsState()
                }
            }
            "yt_catalog_detected" -> {
                val videoId = obj.optString("videoId", "")
                val catalogJson = obj.optString("catalogJson", "")
                val topUrl = obj.optString("topLevelUrl", "")
                if (videoId.isBlank() || catalogJson.isBlank()) return
                val catalogParsed = runCatching { JSONObject(catalogJson) }.getOrNull()
                val catalogSabrUrl = catalogParsed
                    ?.optJSONObject("streamingData")
                    ?.optString("serverAbrStreamingUrl", "")
                    .orEmpty()
                val catalogUstreamer = catalogParsed
                    ?.optJSONObject("playerConfig")
                    ?.optString("videoPlaybackUstreamerConfig", "")
                    .orEmpty()
                mainHandler.post {
                    val target = findTabForDetectedUrl(topUrl) ?: currentManagedTab() ?: return@post
                    val prev = target.model.youtubeState
                    val next = if (prev != null && prev.videoId == videoId) {
                        prev.copy(
                            catalogJson = catalogJson,
                            sabrStreamingUrl = prev.sabrStreamingUrl.ifBlank { catalogSabrUrl },
                            ustreamerConfigB64 = prev.ustreamerConfigB64.ifBlank { catalogUstreamer },
                        )
                    } else {
                        com.deniscerri.ytdl.cb.ui.CbYoutubeTabState(
                            videoId = videoId,
                            catalogJson = catalogJson,
                            sabrStreamingUrl = catalogSabrUrl,
                            ustreamerConfigB64 = catalogUstreamer,
                        )
                    }
                    target.model = target.model.copy(youtubeState = next)
                    publishTabsState()
                }
            }
            "yt_sabr_context" -> {
                val videoId = obj.optString("videoId", "")
                val streamingUrl = obj.optString("streamingUrl", "")
                val ustreamer = obj.optString("ustreamerConfigB64", "")
                val clientInfo = obj.optString("clientInfoB64", "")
                val poToken = obj.optString("poTokenB64", "")
                val topUrl = obj.optString("topLevelUrl", "")
                if (videoId.isBlank() || streamingUrl.isBlank()) return
                val ctxList = buildList {
                    val arr = obj.optJSONArray("sabrContexts")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val t = item.optInt("type", 0)
                            val v = item.optString("valueB64", "")
                            if (t > 0 && v.isNotBlank()) {
                                add(com.deniscerri.ytdl.idm.VortexSabrContextItem(type = t, valueB64 = v))
                            }
                        }
                    }
                }
                mainHandler.post {
                    val target = findTabForDetectedUrl(topUrl) ?: currentManagedTab() ?: return@post
                    val prev = target.model.youtubeState
                    val next = if (prev != null && prev.videoId == videoId) {
                        prev.copy(
                            sabrStreamingUrl = streamingUrl,
                            ustreamerConfigB64 = ustreamer.ifBlank { prev.ustreamerConfigB64 },
                            clientInfoB64 = clientInfo.ifBlank { prev.clientInfoB64 },
                            poTokenB64 = poToken.ifBlank { prev.poTokenB64 },
                            sabrContexts = if (ctxList.isNotEmpty()) ctxList else prev.sabrContexts,
                        )
                    } else {
                        com.deniscerri.ytdl.cb.ui.CbYoutubeTabState(
                            videoId = videoId,
                            sabrStreamingUrl = streamingUrl,
                            ustreamerConfigB64 = ustreamer,
                            clientInfoB64 = clientInfo,
                            poTokenB64 = poToken,
                            sabrContexts = ctxList,
                        )
                    }
                    target.model = target.model.copy(youtubeState = next)
                    publishTabsState()
                }
            }
        }
    }

    private fun clearBridgeMediaCacheAsync() {
        val port = nativePort ?: return
        val payload = JSONObject()
            .put("cmd", "clear_tab_media")
            .put("reqId", "clr_${reqSeq.getAndIncrement()}")
        mainHandler.post { runCatching { port.postMessage(payload) } }
    }

    private suspend fun sendBridgeRpc(payload: JSONObject, timeoutMs: Long): JSONObject? {
        val port = nativePort ?: return null
        val reqId = "r_${reqSeq.getAndIncrement()}"
        payload.put("reqId", reqId)
        val deferred = CompletableDeferred<JSONObject>()
        pendingRpc[reqId] = deferred
        mainHandler.post {
            runCatching { port.postMessage(payload) }.onFailure {
                pendingRpc.remove(reqId)?.cancel()
            }
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (result == null) pendingRpc.remove(reqId)
        return result
    }

    private fun wireSessionDelegates(tab: ManagedTab) {
        val session = tab.session

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                val nextUrl = url.orEmpty()
                val sameDocument = com.deniscerri.ytdl.cb.CbUrlNormalizer.isSameLogicalDocument(tab.model.url, nextUrl)
                if (!sameDocument) {
                    tab.scrollY = 0
                }
                val nextYtVideoId = extractYoutubeVideoId(nextUrl)
                val keepYoutubeState = sameDocument || (
                    !nextYtVideoId.isNullOrBlank() &&
                        tab.model.youtubeState?.videoId == nextYtVideoId
                )
                val retainedMedia = if (sameDocument) {
                    tab.model.detectedMedia
                } else {
                    tab.model.detectedMedia.filter { m ->
                        val docRef = m.topLevelUrl.ifBlank { m.documentUrl }
                        docRef.isNotBlank() && CbUrlNormalizer.isSameLogicalDocument(docRef, nextUrl)
                    }
                }
                tab.model = tab.model.copy(
                    url = nextUrl,
                    isSecure = nextUrl.startsWith("https://", ignoreCase = true),
                    detectedMedia = retainedMedia,
                    youtubeState = if (keepYoutubeState) tab.model.youtubeState else null,
                )
                publishTabsState()
            }

            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) {
                tab.model = tab.model.copy(canGoBack = canGoBack)
                publishTabsState()
            }

            override fun onCanGoForward(s: GeckoSession, canGoForward: Boolean) {
                tab.model = tab.model.copy(canGoForward = canGoForward)
                publishTabsState()
            }

            override fun onLoadRequest(
                s: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri.trim()
                val lower = uri.lowercase(Locale.ROOT)
                if (lower == "about:blank" || lower.startsWith("moz-extension://")) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    if (isVpnBlockedProvider()) {
                        mainHandler.post { onVpnBlockedNavigation() }
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }
                // Block external app escapes (intent://, youtube://, mailto:, tel:, etc.) by default.
                mainHandler.post { onExternalSchemeBlocked(uri) }
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                if (isVpnBlockedProvider()) {
                    mainHandler.post { onVpnBlockedNavigation() }
                    return GeckoResult.fromValue(null)
                }
                if (tabs.size >= MAX_TABS) {
                    loadResolvedUrl(tab.id, uri)
                    return GeckoResult.fromValue(null)
                }
                val created = createTabInternal(
                    initialUrl = uri.takeIf { it.startsWith("http", ignoreCase = true) },
                    initialTitle = "New Tab",
                    activate = true,
                    openSession = false,
                )
                return GeckoResult.fromValue(created.session)
            }

            override fun onLoadError(
                s: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                val failedUrl = uri?.takeIf { it.isNotBlank() } ?: tab.model.url
                val (errTitle, errDesc) = describeLoadError(error)
                tab.model = tab.model.copy(
                    url = failedUrl,
                    isLoading = false,
                    progress = 0,
                    loadError = CbLoadError(
                        url = failedUrl,
                        code = error.code,
                        category = error.category,
                        title = errTitle,
                        description = errDesc,
                    ),
                )
                publishTabsState()
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) {
                tab.scrollY = 0
                val nextYtVideoId = extractYoutubeVideoId(url)
                val keepYoutubeState = !nextYtVideoId.isNullOrBlank() &&
                    tab.model.youtubeState?.videoId == nextYtVideoId
                clearBridgeMediaCacheAsync()
                tab.model = tab.model.copy(
                    url = url,
                    isLoading = true,
                    progress = 8,
                    detectedMedia = emptyList(),
                    youtubeState = if (keepYoutubeState) tab.model.youtubeState else null,
                    loadError = null,
                )
                publishTabsState()
            }

            override fun onProgressChange(s: GeckoSession, progress: Int) {
                tab.model = tab.model.copy(
                    isLoading = progress in 1..99,
                    progress = progress,
                )
                publishTabsState()
            }

            override fun onPageStop(s: GeckoSession, success: Boolean) {
                tab.model = tab.model.copy(
                    isLoading = false,
                    progress = 100,
                )
                publishTabsState()
                if (success) {
                    onCheckpointSessionRequested()
                }
            }

            override fun onSecurityChange(
                s: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                tab.model = tab.model.copy(isSecure = securityInfo.isSecure)
                publishTabsState()
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                val clean = title?.trim().orEmpty()
                if (clean.isNotEmpty()) {
                    tab.model = tab.model.copy(title = clean)
                    publishTabsState()
                }
            }

            override fun onFullScreen(s: GeckoSession, fullScreen: Boolean) {
                mainHandler.post { onFullscreenChanged(fullScreen) }
            }

            override fun onExternalResponse(s: GeckoSession, response: WebResponse) {
                // Never forward to Android's public DownloadManager; route to our Confidential Download Sheet.
                val respUri = response.uri
                val ct = response.headers.entries
                    .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
                    ?.value.orEmpty()
                runCatching { response.body?.close() }
                if (respUri.startsWith("http://", ignoreCase = true) || respUri.startsWith("https://", ignoreCase = true)) {
                    mainHandler.post { onExternalDownloadIntercepted(respUri, ct) }
                }
            }

            override fun onCloseRequest(s: GeckoSession) {
                mainHandler.post { closeTab(tab.id) }
            }
        }

        // Strict permission hardening: deny Location, Notifications, Camera, Mic, LNA, Persistent Storage by default.
        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onAndroidPermissionsRequest(
                s: GeckoSession,
                permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback,
            ) {
                callback.reject()
            }

            override fun onContentPermissionRequest(
                s: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                val decision = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ->
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else -> GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                }
                return GeckoResult.fromValue(decision)
            }

            override fun onMediaPermissionRequest(
                s: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                callback.reject()
            }
        }

        // Suppress OS lock-screen media notifications & track handle to pause on lock/background.
        session.mediaSessionDelegate = object : MediaSession.Delegate {
            override fun onActivated(s: GeckoSession, mediaSession: MediaSession) {
                tab.activeMediaSession = mediaSession
            }

            override fun onDeactivated(s: GeckoSession, mediaSession: MediaSession) {
                if (tab.activeMediaSession === mediaSession) {
                    tab.activeMediaSession = null
                }
            }
        }

        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(s: GeckoSession, scrollX: Int, scrollY: Int) {
                tab.scrollY = scrollY
            }
        }

        session.promptDelegate = object : GeckoSession.PromptDelegate {
            private fun <T : GeckoSession.PromptDelegate.BasePrompt> dispatchPrompt(
                prompt: T,
                buildRequest: (complete: (GeckoSession.PromptDelegate.PromptResponse) -> Unit, dismiss: () -> Unit) -> CbWebPromptRequest,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val handler = onWebPrompt
                if (handler == null || isShutDown) {
                    return GeckoResult.fromValue(prompt.dismiss())
                }
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                val completed = AtomicBoolean(false)
                var dismisserRef: (() -> Unit)? = null
                var reqRef: CbWebPromptRequest? = null

                val finish: (GeckoSession.PromptDelegate.PromptResponse) -> Unit = { response ->
                    if (completed.compareAndSet(false, true)) {
                        dismisserRef?.let { pendingWebPromptDismissers.remove(it) }
                        result.complete(response)
                        reqRef?.let { r -> mainHandler.post { onWebPromptDismissed?.invoke(r) } }
                    }
                }
                val dismissAction: () -> Unit = { finish(prompt.dismiss()) }
                dismisserRef = dismissAction
                pendingWebPromptDismissers.add(dismissAction)

                val request = buildRequest(finish, dismissAction)
                reqRef = request

                prompt.setDelegate(object : GeckoSession.PromptDelegate.PromptInstanceDelegate {
                    override fun onPromptDismiss(p: GeckoSession.PromptDelegate.BasePrompt) {
                        dismissAction()
                    }
                })

                mainHandler.post {
                    if (isShutDown || completed.get()) {
                        dismissAction()
                    } else {
                        handler(request)
                    }
                }
                return result
            }

            override fun onChoicePrompt(
                s: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val flatChoices = mutableListOf<CbWebChoiceItem>()
                fun flatten(
                    arr: Array<out GeckoSession.PromptDelegate.ChoicePrompt.Choice>?,
                    indent: Int,
                ) {
                    if (arr == null) return
                    for (c in arr) {
                        val sub = c.items
                        val hasChildren = sub != null && sub.isNotEmpty()
                        flatChoices.add(
                            CbWebChoiceItem(
                                id = c.id,
                                label = c.label,
                                selected = c.selected,
                                disabled = c.disabled,
                                isGroupHeader = hasChildren,
                                isSeparator = c.separator,
                                indentLevel = indent,
                            )
                        )
                        if (hasChildren) {
                            flatten(sub, indent + 1)
                        }
                    }
                }
                flatten(prompt.choices, 0)
                return dispatchPrompt(prompt) { complete, dismiss ->
                    CbWebPromptRequest.Choice(
                        title = prompt.title.orEmpty(),
                        message = prompt.message.orEmpty(),
                        isMultiple = prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MULTIPLE,
                        isMenu = prompt.type == GeckoSession.PromptDelegate.ChoicePrompt.Type.MENU,
                        choices = flatChoices,
                        onConfirmSingle = { id -> complete(prompt.confirm(id)) },
                        onConfirmMultiple = { ids -> complete(prompt.confirm(ids.toTypedArray())) },
                        onDismiss = dismiss,
                    )
                }
            }

            override fun onAlertPrompt(
                s: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchPrompt(prompt) { _, dismiss ->
                    CbWebPromptRequest.Alert(
                        title = prompt.title.orEmpty(),
                        message = prompt.message.orEmpty(),
                        onDismiss = dismiss,
                    )
                }

            override fun onButtonPrompt(
                s: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchPrompt(prompt) { complete, dismiss ->
                    CbWebPromptRequest.Confirm(
                        title = prompt.title.orEmpty(),
                        message = prompt.message.orEmpty(),
                        onResult = { positive ->
                            val btn = if (positive) {
                                GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE
                            } else {
                                GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE
                            }
                            complete(prompt.confirm(btn))
                        },
                        onDismiss = dismiss,
                    )
                }

            override fun onTextPrompt(
                s: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> =
                dispatchPrompt(prompt) { complete, dismiss ->
                    CbWebPromptRequest.TextInput(
                        title = prompt.title.orEmpty(),
                        message = prompt.message.orEmpty(),
                        defaultValue = prompt.defaultValue.orEmpty(),
                        onConfirm = { text -> complete(prompt.confirm(text)) },
                        onDismiss = dismiss,
                    )
                }

            override fun onDateTimePrompt(
                s: GeckoSession,
                prompt: GeckoSession.PromptDelegate.DateTimePrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val kind = when (prompt.type) {
                    GeckoSession.PromptDelegate.DateTimePrompt.Type.TIME -> CbWebDateTimeKind.TIME
                    GeckoSession.PromptDelegate.DateTimePrompt.Type.DATETIME_LOCAL -> CbWebDateTimeKind.DATETIME_LOCAL
                    GeckoSession.PromptDelegate.DateTimePrompt.Type.MONTH -> CbWebDateTimeKind.MONTH
                    GeckoSession.PromptDelegate.DateTimePrompt.Type.WEEK -> CbWebDateTimeKind.WEEK
                    else -> CbWebDateTimeKind.DATE
                }
                return dispatchPrompt(prompt) { complete, dismiss ->
                    CbWebPromptRequest.DateTime(
                        title = prompt.title.orEmpty(),
                        kind = kind,
                        defaultValue = prompt.defaultValue.orEmpty(),
                        minValue = prompt.minValue.orEmpty(),
                        maxValue = prompt.maxValue.orEmpty(),
                        onConfirm = { isoVal -> complete(prompt.confirm(isoVal)) },
                        onDismiss = dismiss,
                    )
                }
            }
        }
    }

    private fun captureTabThumbnailIfEnabled(tab: ManagedTab) {
        if (CbSessionManager.settings.tabViewStyle != CbTabViewStyle.VISUAL_THUMBNAILS) return
        if (tab.model.isBlank) return
        val gv = attachedView ?: return
        if (gv.session !== tab.session) return
        val gen = CbSessionManager.generation()
        runCatching {
            gv.capturePixels().accept(
                { raw ->
                    if (raw == null || raw.isRecycled) return@accept
                    val scaled = downscaleMutableThumbnail(raw)
                    if (scaled !== raw && !raw.isRecycled) raw.recycle()
                    if (scaled != null && CbSessionManager.registerBitmap(scaled, gen)) {
                        val old = tab.model.thumbnail
                        tab.model = tab.model.copy(thumbnail = scaled)
                        publishTabsState()
                        if (old != null && old !== scaled) eraseBitmapIfPresent(old)
                    }
                },
                { /* ignore capture failure */ },
            )
        }
    }

    private fun downscaleMutableThumbnail(src: Bitmap): Bitmap? {
        if (src.width <= 0 || src.height <= 0) return null
        val targetW = 320
        val scale = (targetW.toFloat() / src.width.toFloat()).coerceAtMost(1f)
        val w = (src.width * scale).toInt().coerceAtLeast(1)
        val h = (src.height * scale).toInt().coerceAtLeast(1)
        return runCatching {
            val scaled = Bitmap.createScaledBitmap(src, w, h, true)
            if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.RGB_565, true).also {
                if (scaled !== src) scaled.recycle()
            }
        }.getOrNull()
    }

    private fun eraseBitmapIfPresent(bmp: Bitmap?) {
        if (bmp == null) return
        runCatching { if (!bmp.isRecycled && bmp.isMutable) bmp.eraseColor(0) }
        runCatching { if (!bmp.isRecycled) bmp.recycle() }
    }

    private fun describeLoadError(error: WebRequestError): Pair<String, String> = when (error.code) {
        WebRequestError.ERROR_OFFLINE ->
            "No internet connection" to "Your device appears to be offline. Check Wi-Fi, mobile data, or your VPN tunnel."
        WebRequestError.ERROR_UNKNOWN_HOST ->
            "Address not found" to "Couldn't resolve this domain. Check the spelling, or verify your VPN / DNS-over-HTTPS settings."
        WebRequestError.ERROR_NET_TIMEOUT ->
            "Connection timed out" to "The server took too long to respond. Try again or switch VPN servers."
        WebRequestError.ERROR_CONNECTION_REFUSED ->
            "Connection refused" to "The remote server actively refused the connection."
        WebRequestError.ERROR_NET_RESET, WebRequestError.ERROR_NET_INTERRUPT ->
            "Connection interrupted" to "The network connection dropped while loading this page."
        WebRequestError.ERROR_REDIRECT_LOOP ->
            "Too many redirects" to "This page redirected in a loop and could not finish loading."
        WebRequestError.ERROR_HTTPS_ONLY ->
            "HTTPS-Only blocked insecure site" to "This website does not support encrypted HTTPS connections."
        WebRequestError.ERROR_SECURITY_SSL,
        WebRequestError.ERROR_SECURITY_BAD_CERT,
        WebRequestError.ERROR_BAD_HSTS_CERT ->
            "Secure connection failed" to "The site's TLS certificate could not be verified safely."
        WebRequestError.ERROR_CONTENT_CRASHED ->
            "Tab ran out of memory" to "The page renderer was reclaimed by Android. Tap Try Again to reload cleanly."
        WebRequestError.ERROR_PROXY_CONNECTION_REFUSED,
        WebRequestError.ERROR_UNKNOWN_PROXY_HOST ->
            "Proxy or VPN unreachable" to "Traffic could not route through the active proxy or VPN tunnel."
        else ->
            "Page couldn't load" to "A network or content error interrupted loading (code ${error.code})."
    }

    private fun writePrivacyConfigYaml(settings: CbEncryptedSettings): File {
        val dir = CbStorage.geckoTempDir(appContext)
        val yaml = File(dir, "geckoview-config.yaml")
        val content = """
            prefs:
              media.peerconnection.enabled: false
              media.peerconnection.ice.default_address_only: true
              security.webauth.webauthn: false
              browser.cache.disk.enable: false
              browser.cache.disk.capacity: 0
              browser.cache.offline.enable: false
              browser.cache.memory.enable: true
              browser.cache.memory.capacity: 32768
              browser.privatebrowsing.forceMediaMemoryCache: true
              media.cache_size: 0
              browser.sessionstore.interval: 999999999
              browser.search.suggest.enabled: false
              cookiebanners.service.mode.privateBrowsing: 1
              dom.battery.enabled: false
              beacon.enabled: false
              geo.enabled: false
              datareporting.healthreport.uploadEnabled: false
              datareporting.policy.dataSubmissionEnabled: false
              toolkit.telemetry.enabled: false
              toolkit.telemetry.unified: false
              app.shield.optoutstudies.enabled: false
              network.captive-portal-service.enabled: false
              network.connectivity-service.enabled: false
              network.dns.disablePrefetch: true
              network.prefetch-next: false
              network.predictor.enabled: false
              network.http.speculative-parallel-limit: 0
              dom.push.enabled: false
              extensions.update.enabled: false
              extensions.blocklist.enabled: false
              fission.webContentIsolationStrategy: 2
              dom.ipc.processCount: 2
              dom.ipc.processCount.webIsolated: 1
              dom.ipc.processCount.webLargeAllocation: 1
              privacy.resistFingerprinting: ${settings.strictAntiFingerprinting}
        """.trimIndent()
        yaml.writeText(content, StandardCharsets.UTF_8)
        return yaml
    }

    companion object {
        private val runtimeLock = Any()
        @Volatile
        private var sharedRuntime: GeckoRuntime? = null
        @Volatile
        private var sharedRuntimeProfileSlot: CbProfileSlot? = null
        @Volatile
        private var sharedRuntimeShutDown: Boolean = false
        @Volatile
        private var sharedNativePort: WebExtension.Port? = null

        private const val BRIDGE_EXTENSION_URI = "resource://android/assets/cb_extension/"
        private const val BRIDGE_EXTENSION_ID = "ytdlnis-cb@deniscerri.ytdl"
        private const val NATIVE_APP_NAME = "ytdlnis_cb"
        private const val MAX_TABS = 12
        private const val MAX_MEDIA_PER_TAB = 20

        private val YT_PATH_ID_REGEX = Regex("/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})")

        internal fun extractYoutubeVideoId(rawUrl: String?): String? {
            if (rawUrl.isNullOrBlank()) return null
            return runCatching {
                val uri = Uri.parse(rawUrl)
                val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
                if (host != "youtube.com" && !host.endsWith(".youtube.com") && host != "youtu.be") {
                    return null
                }
                if (host == "youtu.be") {
                    val seg = uri.pathSegments.firstOrNull()?.takeIf { it.length == 11 }
                    return seg
                }
                uri.getQueryParameter("v")?.takeIf { it.length == 11 }
                    ?: YT_PATH_ID_REGEX.find(uri.path.orEmpty())?.groupValues?.getOrNull(1)
            }.getOrNull()
        }
    }
}
