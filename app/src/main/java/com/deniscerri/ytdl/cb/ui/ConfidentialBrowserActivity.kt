package com.deniscerri.ytdl.cb.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.deniscerri.ytdl.R
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.cb.CbAuthMode
import com.deniscerri.ytdl.cb.CbBookmarkEntry
import com.deniscerri.ytdl.cb.CbCookieSource
import com.deniscerri.ytdl.cb.CbCryptoEngine
import com.deniscerri.ytdl.cb.CbDockPosition
import com.deniscerri.ytdl.cb.CbDomainMatcher
import com.deniscerri.ytdl.cb.CbDownloadAction
import com.deniscerri.ytdl.cb.CbDownloadDestination
import com.deniscerri.ytdl.cb.CbDownloadEngine
import com.deniscerri.ytdl.cb.CbEncryptedSettings
import com.deniscerri.ytdl.cb.CbFireBehavior
import com.deniscerri.ytdl.cb.CbKeyBridgeService
import com.deniscerri.ytdl.cb.CbPersistedState
import com.deniscerri.ytdl.cb.CbProfileSlot
import com.deniscerri.ytdl.cb.CbPublicMeta
import com.deniscerri.ytdl.cb.CbSessionManager
import com.deniscerri.ytdl.cb.CbStorage
import com.deniscerri.ytdl.cb.CbStorageMode
import com.deniscerri.ytdl.cb.CbUrlNormalizer
import com.deniscerri.ytdl.cb.CbVpnGuard
import com.deniscerri.ytdl.cb.gecko.CbExtensionPromptRequest
import com.deniscerri.ytdl.cb.gecko.CbGeckoController
import com.deniscerri.ytdl.idm.CbTabIdmState
import com.deniscerri.ytdl.idm.manifest.IdmStreamCatalog
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.compose.vault.VaultNoPersonalizedLearningProvider
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultTheftDetector
import com.deniscerri.ytdl.vault.ui.VaultActivity
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoView
import java.util.UUID

/**
 * Isolated Confidential Browser host running strictly in `android:process=":cb"`.
 *
 * Security & lifecycle invariants:
 * - Always enforces `FLAG_SECURE`, Recents snapshot block, tapjacking filter, and Incognito IME.
 * - Claims linked Browser Data Keys (BDK) exclusively over the UID-verified non-exported
 *   [CbKeyBridgeService] RAM Binder (never via Intent extras).
 * - Runs Mozilla GeckoView 162 strictly in private RAM mode (`usePrivateMode(true)`) with
 *   built-in WebExtension cookie bridging & passive read-only media stream detection.
 * - Immediately burns RAM and kills `:cb` on 🔥 Fire, snatch/theft motion, or linked Vault lock.
 */
class ConfidentialBrowserActivity : AppCompatActivity() {

    private enum class Stage {
        LOADING,
        SETUP,
        UNLOCK,
        VPN_GATE,
        BROWSER,
    }

    private enum class BrowserOverlay {
        NONE,
        TABS,
        SETTINGS,
    }

    private var stage by mutableStateOf(Stage.LOADING)
    private var overlay by mutableStateOf(BrowserOverlay.NONE)
    private var activeSettingsSection by mutableStateOf<CbSettingsSection?>(null)
    private var secureDialogVisible by mutableStateOf(false)
    private var publicMeta by mutableStateOf(CbPublicMeta())
    private var encryptedSettings by mutableStateOf(CbEncryptedSettings())
    private var persistedState by mutableStateOf(CbPersistedState())
    private var vaultBridgeStatus by mutableStateOf(
        CbKeyBridgeService.VaultBridgeStatus(
            initialized = false,
            unlocked = false,
            stealthEnabled = false,
            ingestPublicKeyB64 = null,
        )
    )
    private var isBusy by mutableStateOf(false)
    private var errorText by mutableStateOf<String?>(null)
    private var lockoutRemainingMs by mutableLongStateOf(0L)
    private var showConfirmFireDialog by mutableStateOf(false)
    private var showFireBurnOverlay by mutableStateOf(false)
    private var fireBurnWorkReady = false
    private var fireBurnAnimDone = false
    private var installingExtensionUrls by mutableStateOf<Set<String>>(emptySet())
    private var isFullscreen by mutableStateOf(false)
    private var pendingExternalUriPrompt by mutableStateOf<String?>(null)
    private var pendingExtensionPrompt by mutableStateOf<CbExtensionPromptRequest?>(null)
    private var pendingWebPrompt by mutableStateOf<CbWebPromptRequest?>(null)
    private var downloadSheetRequest by mutableStateOf<DownloadSheetRequest?>(null)
    private var idmDownloadSheetVisible by mutableStateOf(false)
    private var probedManifestBodies by mutableStateOf<Map<String, String>>(emptyMap())
    private var probedRemoteConfigMedia by mutableStateOf<List<CbDetectedMedia>>(emptyList())
    private var probedRemoteConfigUrls by mutableStateOf<Set<String>>(emptySet())
    private var hasLazyRescannedOnSheetOpen by mutableStateOf(false)
    private var domAssistResult by mutableStateOf<CbDomAssistResult?>(null)
    private var isProbingManifests by mutableStateOf(false)
    private var isRescanningDom by mutableStateOf(false)
    private var refreshJobId by mutableLongStateOf(-1L)
    private var refreshOriginUrl by mutableStateOf<String?>(null)
    private var lastIdmContextTabId: String = ""
    private var lastIdmContextUrl: String = ""
    private var isFetchingMedia by mutableStateOf(false)
    private var fetchedMediaInfo by mutableStateOf<CbFetchedMediaInfo?>(null)
    private var mediaFetchError by mutableStateOf<String?>(null)

    private data class DownloadSheetRequest(
        val pageUrl: String,
        val pageTitle: String,
        val detectedMedia: List<CbDetectedMedia>,
        val preselectedDirectUrl: String? = null,
    )

    private lateinit var vpnGuard: CbVpnGuard
    private lateinit var theftDetector: VaultTheftDetector
    private var geckoController: CbGeckoController? = null

    private var bridgeBinder: IBinder? = null
    private var bridgeBound = false
    private var pendingHandoffToken: String? = null
    private var lockVaultOnClose: Boolean = false
    private var externalActivityLaunchInFlight: Boolean = false
    private var lastCopiedBrowserText: String? = null
    private var backgroundLockAtElapsedMs: Long = 0L
    private var checkpointJob: Job? = null
    private var downloadFetchJob: Job? = null
    private var activeFetchRequestId: String? = null
    private var manifestProbeJob: Job? = null
    private val activeManifestProbeIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private var closingInFlight = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var fireBurnForceKillRunnable: Runnable? = null

    private val remoteVaultLockCallback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (getCallingUid() != android.os.Process.myUid()) {
                throw SecurityException("Cross-UID callback to ConfidentialBrowserActivity denied")
            }
            if (code == CbKeyBridgeService.CALLBACK_ON_VAULT_LOCKED) {
                data.enforceInterface(CbKeyBridgeService.CALLBACK_DESCRIPTOR)
                mainHandler.post {
                    if (showFireBurnOverlay) {
                        forceFinishFireBurnNow()
                    } else if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT && CbSessionManager.isUnlocked.value) {
                        lockAndClose(fastKill = true)
                    }
                }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                if (showFireBurnOverlay || closingInFlight) {
                    forceFinishFireBurnNow()
                } else if (CbSessionManager.isUnlocked.value) {
                    lockAndClose(fastKill = true, forceLockLinkedVault = true)
                }
            }
        }
    }

    private val bridgeConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bridgeBinder = service
            if (service != null) {
                CbKeyBridgeService.clientRegisterLockCallback(
                    remote = service,
                    localCallback = remoteVaultLockCallback,
                    lockVaultOnDeath = lockVaultOnClose,
                )
            }
            lifecycleScope.launch { resolveInitialStage(service) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeBinder = null
            // HIGH-12a: Revoke linked session immediately on main-process bridge loss rather than
            // leaving `:cb` unlocked while Private Vault may have died, locked, or restarted.
            if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT && CbSessionManager.isUnlocked.value) {
                mainHandler.post { lockAndClose(fastKill = true) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VaultRuntimeGuard.applyWindowSecurity(this, protectScreenshots = true)
        VaultRuntimeGuard.hardenView(window.decorView, allowAutofill = false)

        pendingHandoffToken = intent?.getStringExtra(EXTRA_HANDOFF_TOKEN)
        intent?.removeExtra(EXTRA_HANDOFF_TOKEN)
        lockVaultOnClose = intent?.getBooleanExtra(EXTRA_LOCK_VAULT_ON_CLOSE, false) == true
        val incomingRefreshId = intent?.getLongExtra(EXTRA_REFRESH_JOB_ID, -1L) ?: -1L
        val incomingRefreshUrl = intent?.getStringExtra(EXTRA_REFRESH_ORIGIN_URL)
        intent?.removeExtra(EXTRA_REFRESH_JOB_ID)
        intent?.removeExtra(EXTRA_REFRESH_ORIGIN_URL)
        if (incomingRefreshId > 0L && !incomingRefreshUrl.isNullOrBlank()) {
            refreshJobId = incomingRefreshId
            refreshOriginUrl = incomingRefreshUrl
        }

        publicMeta = CbStorage.loadPublicMeta(applicationContext)
        vpnGuard = CbVpnGuard(applicationContext)
        theftDetector = VaultTheftDetector(
            context = applicationContext,
            onSnatchDetected = {
                mainHandler.post { executeFireBurn(syncCookiesFirst = false, animate = false) }
            },
        )

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleSystemBack()
                }
            },
        )

        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOffReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenOffReceiver, filter)
            }
        }

        val bindIntent = Intent(this, CbKeyBridgeService::class.java)
        bridgeBound = bindService(bindIntent, bridgeConnection, Context.BIND_AUTO_CREATE)
        if (!bridgeBound) {
            lifecycleScope.launch { resolveInitialStage(null) }
        }

        setContent {
            YtdlnisTheme {
                VaultNoPersonalizedLearningProvider {
                    val vpnStatus by vpnGuard.status.collectAsState()
                    val controller = geckoController
                    val tabsState = controller?.tabsState?.collectAsState()?.value ?: emptyList()
                    val activeId = controller?.activeTabIdState?.collectAsState()?.value
                    val installedExtensions = controller?.extensionsState?.collectAsState()?.value ?: emptyList()
                    val activeTab = tabsState.firstOrNull { it.id == activeId }
                        ?: tabsState.firstOrNull()
                        ?: CbTabUiModel(id = "empty")

                    LaunchedEffect(
                        stage,
                        encryptedSettings.screenshotProtectionEnabled,
                        secureDialogVisible,
                        showConfirmFireDialog,
                        pendingExtensionPrompt,
                    ) {
                        refreshWindowSecurity()
                    }

                    // CRIT-06: Live VPN Kill-Switch enforcement — if VPN disconnects while browsing
                    // with Kill-Switch enabled, immediately abort active page loads and format fetch
                    // and return to the VPN gate.
                    LaunchedEffect(stage, vpnStatus.isVpnActive, publicMeta.vpnKillSwitchEnabled) {
                        if (stage == Stage.BROWSER && publicMeta.vpnKillSwitchEnabled && !vpnStatus.isVpnActive) {
                            geckoController?.stopAllTabs()
                            clearDownloadFetchState()
                            cancelActiveManifestProbes()
                            downloadSheetRequest = null
                            idmDownloadSheetVisible = false
                            Toast.makeText(
                                this@ConfidentialBrowserActivity,
                                "VPN disconnected — Kill-Switch stopped active loads",
                                Toast.LENGTH_SHORT,
                            ).show()
                            stage = Stage.VPN_GATE
                        }
                    }

                    // Keep Vortex probed manifests & DOM assist scoped strictly to active tab + logical document
                    LaunchedEffect(activeTab.id, activeTab.url) {
                        val sameTab = activeTab.id == lastIdmContextTabId
                        val sameDoc = sameTab && CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, activeTab.url)
                        if (!sameDoc) {
                            cancelActiveManifestProbes()
                            probedManifestBodies = emptyMap()
                            probedRemoteConfigMedia = emptyList()
                            probedRemoteConfigUrls = emptySet()
                            hasLazyRescannedOnSheetOpen = false
                            domAssistResult = null
                            lastIdmContextTabId = activeTab.id
                            lastIdmContextUrl = activeTab.url
                        }
                    }

                    // Proactively probe same-origin remoteConfigUrls (e.g. lazy mediaDefinitions / get_media)
                    // once DOM assist discovers them so sibling resolutions appear before manual player switches.
                    LaunchedEffect(stage, activeTab.id, activeTab.url, domAssistResult?.remoteConfigUrls) {
                        if (stage != Stage.BROWSER) return@LaunchedEffect
                        if (encryptedSettings.downloadEngine != CbDownloadEngine.VORTEX_IDM) return@LaunchedEffect
                        val candidates = domAssistResult?.remoteConfigUrls.orEmpty()
                            .filter { it !in probedRemoteConfigUrls && isSameOriginUrl(activeTab.url, it) }
                        if (candidates.isNotEmpty()) {
                            probeUnresolvedManifestsForTab(activeTab)
                        }
                    }

                    // Automatic zero-network DOM/runtime media discovery after page finishes loading
                    // so Vimeo watch pages, embedded players, HLS demos, and multi-resolution players
                    // light up the toolbar download badge & full quality list immediately.
                    LaunchedEffect(
                        stage,
                        activeTab.id,
                        activeTab.url,
                        activeTab.isLoading,
                        encryptedSettings.downloadEngine,
                    ) {
                        if (stage != Stage.BROWSER) return@LaunchedEffect
                        if (encryptedSettings.downloadEngine != CbDownloadEngine.VORTEX_IDM) return@LaunchedEffect
                        val url = activeTab.url
                        if (activeTab.isBlank || activeTab.isLoading || !url.startsWith("http")) return@LaunchedEffect
                        val ctrl = geckoController ?: return@LaunchedEffect
                        delay(600L)
                        if (!CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, url)) return@LaunchedEffect
                        val firstScan = runCatching { ctrl.scanDomMedia() }.getOrNull()
                        if (firstScan != null && CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, url)) {
                            domAssistResult = firstScan
                        }
                        val latestAfterFirst = ctrl.activeTabModel()
                        val stillEmpty = (latestAfterFirst?.detectedMedia.isNullOrEmpty()) &&
                            latestAfterFirst?.youtubeState == null &&
                            (firstScan?.videoElements.isNullOrEmpty())
                        if (stillEmpty) {
                            delay(1_800L)
                            if (!CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, url)) return@LaunchedEffect
                            val secondScan = runCatching { ctrl.scanDomMedia() }.getOrNull()
                            if (secondScan != null &&
                                secondScan.videoElements.isNotEmpty() &&
                                CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, url)
                            ) {
                                domAssistResult = secondScan
                            }
                        }
                    }

                    val activeTabIdmState = remember(
                        activeTab.url,
                        activeTab.title,
                        activeTab.detectedMedia,
                        activeTab.youtubeState,
                        probedManifestBodies,
                        probedRemoteConfigMedia,
                        domAssistResult,
                    ) {
                        val ytGroup = activeTab.youtubeState?.let { yt ->
                            com.deniscerri.ytdl.idm.youtube.YoutubePlayerResponseParser.parseToMediaGroup(
                                catalogJson = yt.catalogJson,
                                pageUrl = activeTab.url,
                                hasSabrContext = yt.hasSabrContext,
                                sabrStreamingUrl = yt.sabrStreamingUrl,
                            )
                        }
                        val combinedDetected = (activeTab.detectedMedia + probedRemoteConfigMedia).distinctBy { it.url }
                        IdmStreamCatalog.buildState(
                            pageUrl = activeTab.url,
                            pageTitle = activeTab.title,
                            detectedMedia = combinedDetected,
                            probedManifestBodies = probedManifestBodies,
                            domAssist = domAssistResult,
                            extraGroups = listOfNotNull(ytGroup),
                        )
                    }

                    BrowserScreenRouter(
                        stage = stage,
                        overlay = overlay,
                        activeSettingsSection = activeSettingsSection,
                        publicMeta = publicMeta,
                        settings = encryptedSettings,
                        persistedState = persistedState,
                        vaultInitialized = vaultBridgeStatus.initialized,
                        vpnStatus = vpnStatus,
                        tabs = tabsState,
                        activeTab = activeTab,
                        activeTabIdmState = activeTabIdmState,
                        installedExtensions = installedExtensions,
                        installingExtensionUrls = installingExtensionUrls,
                        showFireBurnOverlay = showFireBurnOverlay,
                        isFullscreen = isFullscreen,
                        isBusy = isBusy,
                        errorText = errorText,
                        lockoutRemainingMs = lockoutRemainingMs,
                        showConfirmFireDialog = showConfirmFireDialog,
                        pendingExternalUri = pendingExternalUriPrompt,
                        pendingExtensionPrompt = pendingExtensionPrompt,
                        pendingWebPrompt = pendingWebPrompt,
                        downloadSheetRequest = downloadSheetRequest,
                        idmDownloadSheetVisible = idmDownloadSheetVisible,
                        isProbingManifests = isProbingManifests,
                        isRescanningDom = isRescanningDom,
                        isRefreshLinkMode = refreshJobId > 0L,
                        onDismissRefreshBanner = {
                            refreshJobId = -1L
                            refreshOriginUrl = null
                        },
                        isFetchingMedia = isFetchingMedia,
                        fetchedMediaInfo = fetchedMediaInfo,
                        mediaFetchError = mediaFetchError,
                        geckoController = controller,
                        onDismissConfirmFire = { showConfirmFireDialog = false },
                        onConfirmFire = {
                            showConfirmFireDialog = false
                            executeFireBurn(syncCookiesFirst = true, animate = true)
                        },
                        onFireBurnAnimationDone = {
                            fireBurnAnimDone = true
                            finishFireBurnIfReady()
                        },
                        onDismissExternalUri = { pendingExternalUriPrompt = null },
                        onConfirmExternalUri = { uri ->
                            pendingExternalUriPrompt = null
                            externalActivityLaunchInFlight = true
                            runCatching {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }.onFailure {
                                externalActivityLaunchInFlight = false
                            }
                        },
                        onResolveExtensionPrompt = { allow ->
                            val req = pendingExtensionPrompt
                            pendingExtensionPrompt = null
                            req?.onDecision?.invoke(allow)
                        },
                        onDismissDownloadSheet = {
                            downloadSheetRequest = null
                            clearDownloadFetchState()
                        },
                        onDismissIdmDownloadSheet = {
                            idmDownloadSheetVisible = false
                            cancelActiveManifestProbes()
                        },
                        onRescanIdmPage = {
                            triggerDomRescanAndProbe(activeTab)
                        },
                        onSwitchIdmToYtDlp = {
                            idmDownloadSheetVisible = false
                            cancelActiveManifestProbes()
                            openYtDlpDownloadSheet(activeTab)
                        },
                        onSubmitVortexDownload = { submission ->
                            idmDownloadSheetVisible = false
                            cancelActiveManifestProbes()
                            handleVortexSubmission(submission)
                        },
                        onRequestMediaFetch = { cookieSource ->
                            downloadSheetRequest?.pageUrl?.let { startDownloadMetadataFetch(it, cookieSource) }
                        },
                        onSkipMediaFetch = {
                            cancelActiveMediaFetch()
                            isFetchingMedia = false
                            mediaFetchError = null
                        },
                        onSubmitDownload = { submission ->
                            downloadSheetRequest = null
                            clearDownloadFetchState()
                            handleDownloadSubmission(submission)
                        },
                        onCompleteSetup = { submission -> handleCompleteSetup(submission) },
                        onUnlockStandalone = { chars -> handleStandaloneUnlock(chars) },
                        onRecoverStandalone = { phrase, newPwd -> handleStandaloneRecovery(phrase, newPwd) },
                        onUnlockWithVault = { openVaultForLinkedUnlock() },
                        onResetBrowserData = { handleWipeAllBrowserData() },
                        onOpenVpnApp = { vpn ->
                            vpnGuard.createLaunchIntent(vpn.packageName)?.let { launchIntent ->
                                externalActivityLaunchInFlight = true
                                runCatching { startActivity(launchIntent) }.onFailure {
                                    externalActivityLaunchInFlight = false
                                }
                            }
                        },
                        onRefreshVpn = { vpnGuard.refresh() },
                        onVpnGateContinue = { dontRemind ->
                            if (dontRemind) {
                                val nextMeta = publicMeta.copy(vpnReminderEnabled = false)
                                CbStorage.savePublicMeta(applicationContext, nextMeta)
                                publicMeta = nextMeta
                            }
                            enterBrowserWorkspace()
                        },
                        onSubmitUrl = { raw -> controller?.submitInput(raw) },
                        onNavigateUrl = { url -> controller?.loadUrlInActiveTab(url) },
                        onDownloadTap = { handleDockDownloadTap(activeTab) },
                        onFireTap = {
                            if (encryptedSettings.fireBehavior == CbFireBehavior.CONFIRM_BEFORE_BURN) {
                                showConfirmFireDialog = true
                            } else {
                                executeFireBurn(syncCookiesFirst = true, animate = true)
                            }
                        },
                        onTabsTap = { overlay = BrowserOverlay.TABS },
                        onSelectTab = { id ->
                            controller?.selectTab(id)
                            overlay = BrowserOverlay.NONE
                        },
                        onCloseTab = { id -> controller?.closeTab(id) },
                        onNewTab = {
                            controller?.createNewTab(initialUrl = null, activate = true)
                            overlay = BrowserOverlay.NONE
                        },
                        onBackPage = { controller?.goBack() },
                        onForwardPage = { controller?.goForward() },
                        onReloadOrStop = { controller?.reloadOrStop() },
                        onPullToRefresh = { controller?.reloadActiveTab() },
                        onToggleDesktopSite = { controller?.toggleDesktopMode() },
                        onToggleFireproof = { handleToggleFireproof(activeTab.url) },
                        onToggleBookmark = { handleToggleBookmark(activeTab) },
                        onAddPinnedSite = { title, url -> handleAddPinnedSite(title, url) },
                        onRemoveBookmark = { id -> handleRemoveBookmark(id) },
                        onCopyUrl = {
                            if (!activeTab.isBlank) {
                                copySensitiveToClipboard("Confidential URL", activeTab.url)
                                Toast.makeText(this@ConfidentialBrowserActivity, "URL copied (auto-clears on lock)", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenVpnGate = { stage = Stage.VPN_GATE },
                        onOpenSettings = {
                            activeSettingsSection = null
                            overlay = BrowserOverlay.SETTINGS
                            geckoController?.refreshExtensions()
                        },
                        onOpenStorageSettings = {
                            activeSettingsSection = CbSettingsSection.COOKIES_FIRE
                            overlay = BrowserOverlay.SETTINGS
                        },
                        onOpenExtensions = {
                            activeSettingsSection = CbSettingsSection.EXTENSIONS
                            overlay = BrowserOverlay.SETTINGS
                            geckoController?.refreshExtensions()
                        },
                        onSelectSettingsSection = { section ->
                            activeSettingsSection = section
                            if (section == CbSettingsSection.EXTENSIONS) {
                                geckoController?.refreshExtensions()
                            }
                        },
                        onInstallExtension = { xpiUrl -> handleInstallExtension(xpiUrl) },
                        onToggleExtension = { extId, enabled ->
                            geckoController?.setExtensionEnabled(extId, enabled)
                        },
                        onUninstallExtension = { extId ->
                            geckoController?.uninstallExtension(extId) { ok ->
                                if (ok) {
                                    Toast.makeText(this@ConfidentialBrowserActivity, "Extension removed", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onOpenExtensionOptions = { extId ->
                            if (geckoController?.openExtensionOptions(extId) == true) {
                                activeSettingsSection = null
                                overlay = BrowserOverlay.NONE
                            }
                        },
                        onSecureDialogVisibilityChange = { visible ->
                            secureDialogVisible = visible
                            refreshWindowSecurity()
                        },
                        onCloseOverlay = {
                            activeSettingsSection = null
                            overlay = BrowserOverlay.NONE
                        },
                        onUpdatePublicMeta = { nextMeta ->
                            CbStorage.savePublicMeta(applicationContext, nextMeta)
                            publicMeta = nextMeta
                            theftDetector.start(nextMeta.theftSensitivity)
                        },
                        onUpdateSettings = { nextSettings ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching { CbSessionManager.updateSettings(applicationContext, nextSettings) }
                                withContext(Dispatchers.Main) {
                                    encryptedSettings = CbSessionManager.settings
                                    persistedState = CbSessionManager.persistedState
                                    refreshWindowSecurity()
                                    geckoController?.applyRuntimeSettings(nextSettings)
                                    lifecycleScope.launch {
                                        geckoController?.setSnifferConfig(nextSettings.vortexDeepSniffing)
                                    }
                                }
                            }
                        },
                        onRemoveFireproofDomain = { domain ->
                            handleToggleFireproof(domain)
                        },
                        onLockAndExit = { lockAndClose(fastKill = false) },
                        onExitBeforeUnlock = { finishAndRemoveTask() },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vpnGuard.start()
        if (CbSessionManager.isUnlocked.value && backgroundLockAtElapsedMs > 0L) {
            val timeoutSec = CbSessionManager.settings.autoLockSeconds
            if (timeoutSec > 0 && SystemClock.elapsedRealtime() - backgroundLockAtElapsedMs >= timeoutSec * 1000L) {
                lockAndClose(fastKill = true, forceLockLinkedVault = true)
                return
            }
            backgroundLockAtElapsedMs = 0L
        }
    }

    override fun onResume() {
        super.onResume()
        externalActivityLaunchInFlight = false
        refreshWindowSecurity()
        vpnGuard.refresh()
        if (stage == Stage.VPN_GATE && vpnGuard.status.value.isVpnActive) {
            enterBrowserWorkspace()
        }
        if (CbSessionManager.isUnlocked.value && stage == Stage.BROWSER) {
            theftDetector.start(publicMeta.theftSensitivity)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (showFireBurnOverlay) {
            forceFinishFireBurnNow()
            return
        }
        if (CbSessionManager.isUnlocked.value &&
            !externalActivityLaunchInFlight &&
            CbSessionManager.settings.autoLockSeconds == 0
        ) {
            lockAndClose(fastKill = true, forceLockLinkedVault = true)
        }
    }

    override fun onPause() {
        super.onPause()
        theftDetector.stop()
        geckoController?.pauseAllMedia()
        if (showFireBurnOverlay) {
            dismissPendingWebPrompts()
            forceFinishFireBurnNow()
            return
        }
        if (CbSessionManager.isUnlocked.value && !externalActivityLaunchInFlight) {
            val timeoutSec = CbSessionManager.settings.autoLockSeconds
            if (timeoutSec == 0) {
                dismissPendingWebPrompts()
                lockAndClose(fastKill = true, forceLockLinkedVault = true)
            } else {
                backgroundLockAtElapsedMs = SystemClock.elapsedRealtime()
                scheduleSessionCheckpoint()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        theftDetector.notifyOrientationChanged()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val freshToken = intent.getStringExtra(EXTRA_HANDOFF_TOKEN)
        intent.removeExtra(EXTRA_HANDOFF_TOKEN)
        if (!freshToken.isNullOrBlank()) {
            pendingHandoffToken = freshToken
        }
        if (intent.hasExtra(EXTRA_LOCK_VAULT_ON_CLOSE)) {
            lockVaultOnClose = intent.getBooleanExtra(EXTRA_LOCK_VAULT_ON_CLOSE, false)
            bridgeBinder?.let { remote ->
                CbKeyBridgeService.clientRegisterLockCallback(
                    remote = remote,
                    localCallback = remoteVaultLockCallback,
                    lockVaultOnDeath = lockVaultOnClose,
                )
            }
        }
        val incomingRefreshId = intent.getLongExtra(EXTRA_REFRESH_JOB_ID, -1L)
        val incomingRefreshUrl = intent.getStringExtra(EXTRA_REFRESH_ORIGIN_URL)
        intent.removeExtra(EXTRA_REFRESH_JOB_ID)
        intent.removeExtra(EXTRA_REFRESH_ORIGIN_URL)
        if (incomingRefreshId > 0L && !incomingRefreshUrl.isNullOrBlank()) {
            refreshJobId = incomingRefreshId
            refreshOriginUrl = incomingRefreshUrl
            if (stage == Stage.BROWSER) {
                geckoController?.loadUrlInActiveTab(incomingRefreshUrl)
            }
        }
        if (!CbSessionManager.isUnlocked.value) {
            lifecycleScope.launch { resolveInitialStage(bridgeBinder) }
        }
    }

    override fun onDestroy() {
        fireBurnForceKillRunnable?.let { mainHandler.removeCallbacks(it) }
        fireBurnForceKillRunnable = null
        dismissPendingExtensionPromptAsDenied()
        dismissPendingWebPrompts()
        clearDownloadFetchState()
        cancelActiveManifestProbes()
        vpnGuard.stop()
        theftDetector.stop()
        checkpointJob?.cancel()
        if (!closingInFlight) {
            // Release GeckoSessions/views cleanly without tearing down the process-wide GeckoRuntime,
            // so reopening ConfidentialBrowserActivity in the same `:cb` process never triggers
            // GeckoView's "Only one GeckoRuntime instance is allowed" crash.
            runCatching { geckoController?.shutdown(terminateRuntime = false) }
            geckoController = null
        }
        runCatching { unregisterReceiver(screenOffReceiver) }
        if (bridgeBound) {
            bridgeBinder?.let { CbKeyBridgeService.clientUnregisterLockCallback(it, remoteVaultLockCallback) }
            runCatching { unbindService(bridgeConnection) }
            bridgeBound = false
        }
        super.onDestroy()
    }

    private fun handleSystemBack() {
        if (pendingWebPrompt != null) {
            dismissPendingWebPrompts()
            return
        }
        if (isFullscreen) {
            geckoController?.exitFullscreen()
            setFullscreenSystemBars(false)
            return
        }
        if (idmDownloadSheetVisible) {
            idmDownloadSheetVisible = false
            cancelActiveManifestProbes()
            return
        }
        if (downloadSheetRequest != null) {
            downloadSheetRequest = null
            clearDownloadFetchState()
            return
        }
        if (overlay == BrowserOverlay.SETTINGS && activeSettingsSection != null) {
            activeSettingsSection = null
            return
        }
        if (overlay != BrowserOverlay.NONE) {
            activeSettingsSection = null
            overlay = BrowserOverlay.NONE
            return
        }
        if (stage == Stage.BROWSER) {
            if (geckoController?.goBack() == true) return
            lockAndClose(fastKill = false)
            return
        }
        finishAndRemoveTask()
    }

    private suspend fun resolveInitialStage(remote: IBinder?) {
        val status = withContext(Dispatchers.IO) {
            remote?.let { CbKeyBridgeService.clientQueryVaultStatus(it) }
                ?: CbKeyBridgeService.VaultBridgeStatus(
                    initialized = false,
                    unlocked = false,
                    stealthEnabled = false,
                    ingestPublicKeyB64 = null,
                )
        }
        vaultBridgeStatus = status
        val metaState = withContext(Dispatchers.IO) { CbStorage.loadPublicMetaState(applicationContext) }
        when (metaState) {
            is CbStorage.CbPublicMetaLoadState.Corrupted -> {
                // HIGH-14: Fail closed on corrupted metadata instead of silently resetting to Setup.
                publicMeta = CbPublicMeta(initialized = true)
                errorText = "Browser metadata is corrupted. Use Reset Browser Data to start fresh."
                stage = Stage.UNLOCK
                return
            }
            is CbStorage.CbPublicMetaLoadState.Missing -> {
                publicMeta = CbPublicMeta()
                stage = Stage.SETUP
                return
            }
            is CbStorage.CbPublicMetaLoadState.Loaded -> {
                publicMeta = metaState.meta
            }
        }

        if (!publicMeta.initialized) {
            stage = Stage.SETUP
            return
        }

        if (CbSessionManager.isUnlocked.value) {
            // HIGH-12a: Never bypass renewed Vault lock-status validation when linked to Vault.
            if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT && !status.unlocked) {
                lockAndClose(fastKill = true)
                return
            }
            syncLocalSessionState()
            proceedAfterUnlock()
            return
        }

        if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
            val token = pendingHandoffToken
            pendingHandoffToken = null
            if (!token.isNullOrBlank() && remote != null) {
                val claimed = withContext(Dispatchers.IO) {
                    CbKeyBridgeService.clientClaimLinkedSession(remote, token)
                }
                if (claimed != null) {
                    val unlockedOk = withContext(Dispatchers.IO) {
                        val slot = if (claimed.isDecoy) CbProfileSlot.DECOY else CbProfileSlot.PRIMARY
                        val stagedJson = if (!claimed.isDecoy) {
                            CbKeyBridgeService.clientClaimSetupSettings(remote)
                        } else null
                        if (!stagedJson.isNullOrBlank()) {
                            runCatching {
                                val parsed = CbStorage.parseEncryptedSettings(
                                    JsonParser.parseString(stagedJson).asJsonObject
                                )
                                CbStorage.saveEncryptedSettings(applicationContext, claimed.bdk, slot, parsed)
                            }
                        }
                        try {
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = claimed.bdk,
                                slot = slot,
                                decoy = claimed.isDecoy,
                                ingestPublicKeyB64 = claimed.ingestPublicKeyB64,
                            )
                            true
                        } catch (_: java.security.GeneralSecurityException) {
                            // CRIT-04: Stale linked browser blobs from a previously wiped Vault
                            // cannot decrypt under the new Vault's BDK — reset linked CB cleanly
                            // instead of entering an uncaught AEADBadTagException crash loop.
                            CbStorage.wipeAllBrowserData(applicationContext)
                            false
                        }
                    }
                    if (!unlockedOk) {
                        publicMeta = CbPublicMeta()
                        encryptedSettings = CbEncryptedSettings()
                        persistedState = CbPersistedState()
                        Toast.makeText(
                            this,
                            "Previous linked browser data was cleared after Vault reset. Set up Confidential Browser again.",
                            Toast.LENGTH_LONG,
                        ).show()
                        stage = Stage.SETUP
                        return
                    }
                    syncLocalSessionState()
                    proceedAfterUnlock()
                    return
                }
            }
            stage = Stage.UNLOCK
        } else {
            refreshStandaloneLockout()
            stage = Stage.UNLOCK
        }
    }

    private fun shouldForceSecureWindow(): Boolean =
        stage == Stage.LOADING ||
            stage == Stage.SETUP ||
            stage == Stage.UNLOCK ||
            secureDialogVisible ||
            showConfirmFireDialog ||
            pendingExtensionPrompt != null

    private fun refreshWindowSecurity() {
        val protect = shouldForceSecureWindow() || encryptedSettings.screenshotProtectionEnabled
        VaultRuntimeGuard.applyWindowSecurity(this, protectScreenshots = protect)
    }

    private fun syncLocalSessionState() {
        encryptedSettings = CbSessionManager.settings
        persistedState = CbSessionManager.persistedState
        refreshWindowSecurity()
    }

    private fun handleCompleteSetup(submission: CbSetupSubmission) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (submission.publicMeta.authMode == CbAuthMode.STANDALONE) {
                        val pwd = submission.standalonePasswordChars ?: error("Missing browser password")
                        val phrase = submission.standaloneRecoveryPhraseChars ?: error("Missing recovery phrase")
                        try {
                            val created = CbCryptoEngine.createStandaloneEnvelope(
                                passwordChars = pwd,
                                recoveryPhraseChars = phrase,
                            )
                            CbStorage.saveStandaloneEnvelope(applicationContext, created.envelope)
                            CbStorage.savePublicMeta(applicationContext, submission.publicMeta)
                            CbStorage.saveEncryptedSettings(
                                applicationContext,
                                created.bdk,
                                CbProfileSlot.STANDALONE,
                                submission.encryptedSettings,
                            )
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = created.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        } finally {
                            pwd.fill('\u0000')
                            phrase.fill('\u0000')
                        }
                    } else {
                        CbStorage.savePublicMeta(applicationContext, submission.publicMeta)
                        bridgeBinder?.let { remote ->
                            CbKeyBridgeService.clientStageSetupSettings(
                                remote,
                                Gson().toJson(submission.encryptedSettings),
                            )
                        }
                    }
                }
                publicMeta = submission.publicMeta
                if (submission.publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
                    openVaultForLinkedUnlock()
                } else {
                    syncLocalSessionState()
                    proceedAfterUnlock()
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Setup failed"
            } finally {
                isBusy = false
            }
        }
    }

    private fun handleStandaloneUnlock(passwordChars: CharArray) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                val bootCount = currentBootCount()
                val outcome = withContext(Dispatchers.IO) {
                    val env = CbStorage.loadStandaloneEnvelope(applicationContext)
                        ?: error("Standalone browser envelope missing")
                    val res = CbCryptoEngine.unlockStandalone(
                        envelope = env,
                        passwordChars = passwordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = bootCount,
                    )
                    when (res) {
                        is CbCryptoEngine.StandaloneUnlockOutcome.Success -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = res.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        }
                        is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                        }
                        is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut -> Unit
                    }
                    res
                }
                when (outcome) {
                    is CbCryptoEngine.StandaloneUnlockOutcome.Success -> {
                        lockoutRemainingMs = 0L
                        syncLocalSessionState()
                        proceedAfterUnlock()
                    }
                    is CbCryptoEngine.StandaloneUnlockOutcome.LockedOut -> {
                        startLockoutCountdown(outcome.remainingMs)
                    }
                    is CbCryptoEngine.StandaloneUnlockOutcome.WrongPassword -> {
                        errorText = "Incorrect password."
                        if (outcome.backoffMs > 0L) startLockoutCountdown(outcome.backoffMs)
                    }
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Unlock failed"
            } finally {
                passwordChars.fill('\u0000')
                isBusy = false
            }
        }
    }

    private fun handleStandaloneRecovery(phraseChars: CharArray, newPasswordChars: CharArray) {
        isBusy = true
        errorText = null
        lifecycleScope.launch {
            try {
                val bootCount = currentBootCount()
                val outcome = withContext(Dispatchers.IO) {
                    val env = CbStorage.loadStandaloneEnvelope(applicationContext)
                        ?: error("Standalone browser envelope missing")
                    val res = CbCryptoEngine.recoverStandalone(
                        envelope = env,
                        recoveryPhraseChars = phraseChars,
                        newPasswordChars = newPasswordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = bootCount,
                    )
                    when (res) {
                        is CbCryptoEngine.StandaloneRecoveryOutcome.Success -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                            CbSessionManager.unlockWithBdk(
                                context = applicationContext,
                                bdk = res.bdk,
                                slot = CbProfileSlot.STANDALONE,
                                decoy = false,
                                ingestPublicKeyB64 = vaultBridgeStatus.ingestPublicKeyB64,
                            )
                        }
                        is CbCryptoEngine.StandaloneRecoveryOutcome.InvalidPhrase -> {
                            CbStorage.saveStandaloneEnvelope(applicationContext, res.updatedEnvelope)
                        }
                        is CbCryptoEngine.StandaloneRecoveryOutcome.LockedOut -> Unit
                    }
                    res
                }
                when (outcome) {
                    is CbCryptoEngine.StandaloneRecoveryOutcome.Success -> {
                        Toast.makeText(this@ConfidentialBrowserActivity, "Password reset successfully", Toast.LENGTH_SHORT).show()
                        syncLocalSessionState()
                        proceedAfterUnlock()
                    }
                    is CbCryptoEngine.StandaloneRecoveryOutcome.LockedOut -> startLockoutCountdown(outcome.remainingMs)
                    is CbCryptoEngine.StandaloneRecoveryOutcome.InvalidPhrase -> {
                        errorText = "Recovery phrase did not match."
                        if (outcome.backoffMs > 0L) startLockoutCountdown(outcome.backoffMs)
                    }
                }
            } catch (t: Throwable) {
                errorText = t.message ?: "Recovery failed"
            } finally {
                phraseChars.fill('\u0000')
                newPasswordChars.fill('\u0000')
                isBusy = false
            }
        }
    }

    private fun handleWipeAllBrowserData() {
        lifecycleScope.launch {
            geckoController?.uninstallAllUserExtensions()
            geckoController?.shutdown()
            geckoController = null
            withContext(Dispatchers.IO) {
                CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = false)
                CbStorage.wipeAllBrowserData(applicationContext)
            }
            publicMeta = CbPublicMeta()
            encryptedSettings = CbEncryptedSettings()
            persistedState = CbPersistedState()
            overlay = BrowserOverlay.NONE
            activeSettingsSection = null
            secureDialogVisible = false
            errorText = null
            stage = Stage.SETUP
        }
    }

    private fun openVaultForLinkedUnlock() {
        val vaultIntent = VaultActivity.createIntent(this).apply {
            putExtra(VaultActivity.EXTRA_OPEN_CB_AFTER_UNLOCK, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(vaultIntent)
        finish()
    }

    private fun proceedAfterUnlock() {
        vpnGuard.refresh()
        val vpnActive = vpnGuard.status.value.isVpnActive
        if (!vpnActive && (publicMeta.vpnReminderEnabled || publicMeta.vpnKillSwitchEnabled)) {
            stage = Stage.VPN_GATE
        } else {
            enterBrowserWorkspace()
        }
    }

    private fun enterBrowserWorkspace() {
        stage = Stage.BROWSER
        theftDetector.start(publicMeta.theftSensitivity)

        if (geckoController != null) return

        val controller = CbGeckoController(
            context = applicationContext,
            isVpnBlockedProvider = { publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive },
            onVpnBlockedNavigation = {
                Toast.makeText(this, "VPN Kill-Switch blocked load — reconnect VPN first", Toast.LENGTH_SHORT).show()
                stage = Stage.VPN_GATE
            },
            onExternalSchemeBlocked = { uri ->
                if (encryptedSettings.allowExternalLinks) {
                    pendingExternalUriPrompt = uri
                } else {
                    Toast.makeText(this, "Blocked external app link for privacy", Toast.LENGTH_SHORT).show()
                }
            },
            onExternalDownloadIntercepted = { url, _ ->
                val tab = geckoController?.activeTabModel()
                downloadSheetRequest = DownloadSheetRequest(
                    pageUrl = tab?.url?.ifBlank { url } ?: url,
                    pageTitle = tab?.title.orEmpty(),
                    detectedMedia = tab?.detectedMedia ?: emptyList(),
                    preselectedDirectUrl = url,
                )
            },
            onFullscreenChanged = { full ->
                setFullscreenSystemBars(full)
            },
            onCheckpointSessionRequested = {
                scheduleSessionCheckpoint()
            },
            onExtensionPermissionPrompt = { request ->
                dismissPendingExtensionPromptAsDenied()
                pendingExtensionPrompt = request
            },
            onWebPrompt = { request ->
                pendingWebPrompt = request
            },
            onWebPromptDismissed = { request ->
                if (pendingWebPrompt === request) {
                    pendingWebPrompt = null
                }
            },
        )
        val initialized = runCatching {
            controller.initialize(encryptedSettings, CbSessionManager.profileSlot)
            true
        }.getOrElse {
            // Profile slot switched (e.g. Primary -> Decoy) or runtime already terminated in `:cb`.
            // Terminate `:cb` cleanly so the next launch starts with a fresh isolated GeckoRuntime.
            finishAndRemoveTask()
            android.os.Process.killProcess(android.os.Process.myPid())
            false
        }
        if (!initialized) return
        geckoController = controller

        // Import encrypted cookies into Gecko's private RAM store BEFORE loading restored tabs.
        lifecycleScope.launch {
            val curSettings = CbSessionManager.settings
            val curState = CbSessionManager.persistedState
            controller.setSnifferConfig(curSettings.vortexDeepSniffing)
            if (curSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION &&
                curSettings.persistCookies &&
                curState.cookies.isNotEmpty()
            ) {
                controller.importCookies(curState.cookies)
            }
            val tabsToRestore = if (curSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION && curSettings.persistTabs) {
                curState.tabs
            } else {
                emptyList()
            }
            controller.ensureAtLeastOneTab(tabsToRestore)
            val targetRefreshUrl = refreshOriginUrl
            if (refreshJobId > 0L && !targetRefreshUrl.isNullOrBlank()) {
                controller.loadUrlInActiveTab(targetRefreshUrl)
            }
        }
    }

    private fun setFullscreenSystemBars(full: Boolean) {
        isFullscreen = full
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (full) {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun scheduleSessionCheckpoint() {
        val settings = CbSessionManager.settings
        if (settings.storageMode != CbStorageMode.ENCRYPTED_SESSION) return
        val controller = geckoController ?: return
        checkpointJob?.cancel()
        checkpointJob = lifecycleScope.launch {
            delay(800L)
            persistCurrentSessionSnapshot(controller)
        }
    }

    private suspend fun persistCurrentSessionSnapshot(controller: CbGeckoController) {
        val settings = CbSessionManager.settings
        if (settings.storageMode != CbStorageMode.ENCRYPTED_SESSION || !CbSessionManager.isUnlocked.value) return
        val exportedCookies = if (settings.persistCookies) {
            controller.exportCookies()
        } else {
            emptyList()
        }
        val tabSnaps = if (settings.persistTabs) {
            controller.snapshotTabs()
        } else {
            emptyList()
        }
        val current = CbSessionManager.persistedState
        val next = current.copy(
            cookies = exportedCookies,
            bookmarks = if (settings.persistBookmarks) current.bookmarks else emptyList(),
            tabs = tabSnaps,
            updatedAtMs = System.currentTimeMillis(),
        )
        withContext(Dispatchers.IO) {
            CbSessionManager.updateAndPersistState(applicationContext, next)
        }
        persistedState = CbSessionManager.persistedState
    }

    private fun handleToggleFireproof(urlOrDomain: String) {
        val norm = CbDomainMatcher.normalizeDomain(urlOrDomain)
        if (norm.isEmpty()) return
        lifecycleScope.launch {
            val isNow = withContext(Dispatchers.IO) {
                CbSessionManager.toggleFireproofDomain(applicationContext, norm)
            }
            persistedState = CbSessionManager.persistedState
            Toast.makeText(
                this@ConfidentialBrowserActivity,
                if (isNow) "$norm is now Fireproof" else "Removed $norm from Fireproof",
                Toast.LENGTH_SHORT,
            ).show()
            if (isNow) scheduleSessionCheckpoint()
        }
    }

    private fun handleToggleBookmark(tab: CbTabUiModel) {
        if (tab.isBlank) return
        lifecycleScope.launch {
            val current = CbSessionManager.persistedState
            val existing = current.bookmarks.firstOrNull { it.url == tab.url }
            val nextBookmarks = if (existing != null) {
                current.bookmarks.filterNot { it.url == tab.url }
            } else {
                current.bookmarks + CbBookmarkEntry(
                    id = UUID.randomUUID().toString(),
                    title = tab.title.ifBlank { CbDomainMatcher.extractHostFromUrl(tab.url) },
                    url = tab.url,
                    addedAtMs = System.currentTimeMillis(),
                )
            }
            val next = current.copy(bookmarks = nextBookmarks, updatedAtMs = System.currentTimeMillis())
            withContext(Dispatchers.IO) {
                CbSessionManager.updateAndPersistState(applicationContext, next)
            }
            persistedState = CbSessionManager.persistedState
            Toast.makeText(
                this@ConfidentialBrowserActivity,
                if (existing != null) "Bookmark removed" else "Saved encrypted bookmark",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun handleAddPinnedSite(title: String, url: String) {
        lifecycleScope.launch {
            val current = CbSessionManager.persistedState
            if (current.bookmarks.any { it.url == url }) {
                Toast.makeText(this@ConfidentialBrowserActivity, "Site already pinned", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val next = current.copy(
                bookmarks = current.bookmarks + CbBookmarkEntry(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    url = url,
                    addedAtMs = System.currentTimeMillis(),
                ),
                updatedAtMs = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) {
                CbSessionManager.updateAndPersistState(applicationContext, next)
            }
            persistedState = CbSessionManager.persistedState
            Toast.makeText(this@ConfidentialBrowserActivity, "Pinned encrypted site", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleRemoveBookmark(bookmarkId: String) {
        lifecycleScope.launch {
            val current = CbSessionManager.persistedState
            val next = current.copy(
                bookmarks = current.bookmarks.filterNot { it.id == bookmarkId },
                updatedAtMs = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) {
                CbSessionManager.updateAndPersistState(applicationContext, next)
            }
            persistedState = CbSessionManager.persistedState
        }
    }

    private fun handleInstallExtension(xpiUrl: String) {
        val controller = geckoController ?: return
        if (xpiUrl in installingExtensionUrls) return
        installingExtensionUrls = installingExtensionUrls + xpiUrl
        controller.installExtension(xpiUrl) { ok, err ->
            mainHandler.post {
                installingExtensionUrls = installingExtensionUrls - xpiUrl
                Toast.makeText(
                    this@ConfidentialBrowserActivity,
                    if (ok) "Extension installed & enabled for Private mode" else (err ?: "Extension install failed"),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun dismissPendingExtensionPromptAsDenied() {
        val pending = pendingExtensionPrompt
        pendingExtensionPrompt = null
        pending?.onDecision?.invoke(false)
    }

    private fun dismissPendingWebPrompts() {
        val current = pendingWebPrompt
        pendingWebPrompt = null
        current?.onDismiss?.invoke()
        geckoController?.dismissPendingWebPrompts()
    }

    private fun handleDockDownloadTap(tab: CbTabUiModel) {
        if (tab.isBlank || !tab.url.startsWith("http")) return
        if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) {
            Toast.makeText(this, "VPN Kill-Switch blocked download — reconnect VPN first", Toast.LENGTH_SHORT).show()
            stage = Stage.VPN_GATE
            return
        }
        val settings = encryptedSettings
        if (settings.downloadEngine == CbDownloadEngine.VORTEX_IDM || refreshJobId > 0L) {
            idmDownloadSheetVisible = true
            probeUnresolvedManifestsForTab(tab)
            val combinedDetected = (tab.detectedMedia + probedRemoteConfigMedia).distinctBy { it.url }
            val currentState = IdmStreamCatalog.buildState(
                pageUrl = tab.url,
                pageTitle = tab.title,
                detectedMedia = combinedDetected,
                probedManifestBodies = probedManifestBodies,
                domAssist = domAssistResult,
            )
            val visibleVariants = currentState.groups.sumOf { it.variants.size }
            val needsLazyRescan = tab.youtubeState == null &&
                !hasLazyRescannedOnSheetOpen &&
                (domAssistResult == null || visibleVariants <= 1)
            if (needsLazyRescan) {
                hasLazyRescannedOnSheetOpen = true
                triggerDomRescanAndProbe(tab)
            }
            return
        }
        if (settings.downloadAction == CbDownloadAction.DIRECT_PRESET) {
            val dest = if (settings.downloadDestination == CbDownloadDestination.PRIVATE_VAULT && vaultBridgeStatus.initialized) {
                CbDownloadDestination.PRIVATE_VAULT
            } else {
                CbDownloadDestination.REGULAR_DOWNLOADS
            }
            handleDownloadSubmission(
                CbDownloadSubmission(
                    targetUrl = tab.url,
                    pageUrl = tab.url,
                    title = tab.title.ifBlank { CbDomainMatcher.extractHostFromUrl(tab.url) },
                    destination = dest,
                    quality = settings.directPresetQuality,
                    audioOnly = settings.directPresetAudioOnly && dest == CbDownloadDestination.REGULAR_DOWNLOADS,
                    container = "Default",
                    cookieSource = CbCookieSource.TAB_COOKIES,
                    isDirectStream = false,
                )
            )
        } else {
            openYtDlpDownloadSheet(tab)
        }
    }

    private fun openYtDlpDownloadSheet(tab: CbTabUiModel) {
        clearDownloadFetchState()
        downloadSheetRequest = DownloadSheetRequest(
            pageUrl = tab.url,
            pageTitle = tab.title,
            detectedMedia = tab.detectedMedia,
        )
        if (!encryptedSettings.dontFetchData) {
            startDownloadMetadataFetch(tab.url, CbCookieSource.TAB_COOKIES)
        }
    }

    private fun cancelActiveManifestProbes() {
        manifestProbeJob?.cancel()
        manifestProbeJob = null
        isProbingManifests = false
        val remote = bridgeBinder
        val ids = synchronized(activeManifestProbeIds) {
            val copy = activeManifestProbeIds.toList()
            activeManifestProbeIds.clear()
            copy
        }
        if (remote != null) {
            for (id in ids) {
                CbKeyBridgeService.clientCancelManifestProbe(remote, id)
            }
        }
    }

    private fun triggerDomRescanAndProbe(tab: CbTabUiModel) {
        val controller = geckoController ?: return
        if (isRescanningDom) return
        isRescanningDom = true
        lifecycleScope.launch {
            try {
                val res = controller.scanDomMedia()
                if (res != null && CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, tab.url)) {
                    domAssistResult = res
                }
            } finally {
                isRescanningDom = false
            }
            val latestTab = geckoController?.activeTabModel() ?: tab
            probeUnresolvedManifestsForTab(latestTab)
        }
    }

    private fun probeUnresolvedManifestsForTab(tab: CbTabUiModel) {
        val remote = bridgeBinder ?: return
        val combinedInitial = (tab.detectedMedia + probedRemoteConfigMedia).distinctBy { it.url }
        val state = IdmStreamCatalog.buildState(
            pageUrl = tab.url,
            pageTitle = tab.title,
            detectedMedia = combinedInitial,
            probedManifestBodies = probedManifestBodies,
            domAssist = domAssistResult,
        )
        val pendingUrls = state.unresolvedManifestUrls.filterNot { it in probedManifestBodies }
        val pendingRemoteConfigs = domAssistResult?.remoteConfigUrls.orEmpty()
            .filter { it !in probedRemoteConfigUrls && isSameOriginUrl(tab.url, it) }
            .take(4)
        if (pendingUrls.isEmpty() && pendingRemoteConfigs.isEmpty()) return

        cancelActiveManifestProbes()
        isProbingManifests = true
        val targetDocUrl = tab.url

        manifestProbeJob = lifecycleScope.launch {
            try {
                // Step 1: Fetch compact same-origin remote media config JSONs (e.g. lazy mediaDefinitions / get_media)
                for (configUrl in pendingRemoteConfigs) {
                    if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) break
                    probedRemoteConfigUrls = probedRemoteConfigUrls + configUrl
                    val reqId = UUID.randomUUID().toString()
                    activeManifestProbeIds.add(reqId)
                    val cookieBundle = geckoController?.getCookiesForUrl(
                        targetUrl = configUrl,
                        topLevelUrl = targetDocUrl,
                    )
                    val headersMap = buildMap<String, String> {
                        if (targetDocUrl.startsWith("http")) put("Referer", targetDocUrl)
                        put("Accept", "application/json, text/plain, */*")
                        cookieBundle?.userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                    }
                    val probeResult = withContext(Dispatchers.IO) {
                        CbKeyBridgeService.clientProbeManifest(
                            remote = remote,
                            url = configUrl,
                            headersJson = Gson().toJson(headersMap),
                            netscapeCookies = cookieBundle?.netscapeCookies,
                            cookieHeader = cookieBundle?.cookieHeader,
                            cookieSource = CbCookieSource.TAB_COOKIES,
                            requestId = reqId,
                        )
                    }
                    activeManifestProbeIds.remove(reqId)
                    if (!CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, targetDocUrl)) break
                    if (probeResult.ok && !probeResult.body.isNullOrBlank()) {
                        val extracted = extractMediaFromRemoteConfigJson(
                            body = probeResult.body,
                            configUrl = probeResult.finalUrl?.ifBlank { configUrl } ?: configUrl,
                            pageUrl = targetDocUrl,
                        )
                        if (extracted.isNotEmpty()) {
                            probedRemoteConfigMedia = (probedRemoteConfigMedia + extracted).distinctBy { it.url }
                        }
                    }
                }

                // Step 2: Probe unresolved HLS/DASH manifests (including any newly found via remote configs)
                val latestTab = geckoController?.activeTabModel() ?: tab
                val combinedAfterConfig = (latestTab.detectedMedia + probedRemoteConfigMedia).distinctBy { it.url }
                val latestState = IdmStreamCatalog.buildState(
                    pageUrl = targetDocUrl,
                    pageTitle = latestTab.title,
                    detectedMedia = combinedAfterConfig,
                    probedManifestBodies = probedManifestBodies,
                    domAssist = domAssistResult,
                )
                val mediaByUrl = combinedAfterConfig.associateBy { it.url }
                val manifestsToProbe = latestState.unresolvedManifestUrls
                    .filterNot { it in probedManifestBodies }
                    .take(4)

                for (manifestUrl in manifestsToProbe) {
                    if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) break
                    val reqId = UUID.randomUUID().toString()
                    activeManifestProbeIds.add(reqId)
                    val captured = mediaByUrl[manifestUrl]
                    val topUrl = captured?.topLevelUrl?.ifBlank { targetDocUrl } ?: targetDocUrl
                    val cookieBundle = geckoController?.getCookiesForUrl(
                        targetUrl = manifestUrl,
                        topLevelUrl = topUrl,
                    )
                    val headersMap = buildMap<String, String> {
                        captured?.requestHeaders?.forEach { (k, v) -> put(k, v) }
                        if (!containsKey("Referer") && topUrl.startsWith("http")) put("Referer", topUrl)
                        cookieBundle?.userAgent?.takeIf { it.isNotBlank() && !containsKey("User-Agent") }?.let {
                            put("User-Agent", it)
                        }
                    }
                    val headersJson = Gson().toJson(headersMap)
                    val probeResult = withContext(Dispatchers.IO) {
                        CbKeyBridgeService.clientProbeManifest(
                            remote = remote,
                            url = manifestUrl,
                            headersJson = headersJson,
                            netscapeCookies = cookieBundle?.netscapeCookies,
                            cookieHeader = cookieBundle?.cookieHeader,
                            cookieSource = CbCookieSource.TAB_COOKIES,
                            requestId = reqId,
                        )
                    }
                    activeManifestProbeIds.remove(reqId)
                    if (!CbUrlNormalizer.isSameLogicalDocument(lastIdmContextUrl, targetDocUrl)) break
                    if (probeResult.ok && !probeResult.body.isNullOrBlank()) {
                        probedManifestBodies = probedManifestBodies + (manifestUrl to probeResult.body)
                    }
                }
            } finally {
                isProbingManifests = false
            }
        }
    }

    private fun isSameOriginUrl(pageUrl: String, candidateUrl: String): Boolean {
        val a = runCatching { Uri.parse(pageUrl) }.getOrNull() ?: return false
        val b = runCatching { Uri.parse(candidateUrl) }.getOrNull() ?: return false
        val schemeA = a.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
        val schemeB = b.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (schemeA != "http" && schemeA != "https") return false
        if (schemeA != schemeB) return false
        val hostA = a.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        val hostB = b.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (hostA.isBlank() || hostA != hostB) return false
        val portA = if (a.port > 0) a.port else if (schemeA == "https") 443 else 80
        val portB = if (b.port > 0) b.port else if (schemeB == "https") 443 else 80
        return portA == portB
    }

    private fun extractMediaFromRemoteConfigJson(
        body: String,
        configUrl: String,
        pageUrl: String,
    ): List<CbDetectedMedia> {
        val trimmed = body.removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return emptyList()
        val root = runCatching { JsonParser.parseString(trimmed) }.getOrNull() ?: return emptyList()
        val results = mutableListOf<CbDetectedMedia>()
        val seen = HashSet<String>()
        val skipRe = Regex("(?:thumb|sprite|poster|preview|teaser|storyboard|avatar|banner|\\.jpg|\\.jpeg|\\.png|\\.webp|\\.gif|\\.vtt|\\.srt)", RegexOption.IGNORE_CASE)
        val heightRe = Regex("(4320|2880|2160|1440|1080|720|540|480|360|240)")

        fun resolveUrl(raw: String): String? {
            val cleaned = raw.trim().replace("\\/", "/")
            if (cleaned.isBlank() || cleaned.startsWith("blob:") || cleaned.startsWith("data:")) return null
            if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) return cleaned
            if (cleaned.startsWith("//")) return "https:$cleaned"
            return runCatching { java.net.URI(configUrl).resolve(cleaned).toString() }.getOrNull()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        fun emitCandidate(rawUrl: String, qualityHint: Int, formatHint: String) {
            val resolved = resolveUrl(rawUrl) ?: return
            if (skipRe.containsMatchIn(resolved) || !seen.add(resolved)) return
            val lower = resolved.lowercase(java.util.Locale.ROOT)
            val pathOnly = lower.substringBefore('?').substringBefore('#')
            val kind = when {
                lower.contains(".m3u8") || formatHint.equals("hls", ignoreCase = true) -> "HLS"
                lower.contains(".mpd") || formatHint.equals("dash", ignoreCase = true) -> "DASH"
                pathOnly.endsWith(".mp4") || pathOnly.endsWith(".webm") || pathOnly.endsWith(".mov") ||
                    formatHint.equals("mp4", ignoreCase = true) -> "VIDEO"
                pathOnly.endsWith(".mp3") || pathOnly.endsWith(".m4a") || pathOnly.endsWith(".opus") -> "AUDIO"
                else -> return
            }
            val parsedH = if (qualityHint > 0) qualityHint else {
                heightRe.find(resolved)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            }
            results.add(
                CbDetectedMedia(
                    url = resolved,
                    kind = kind,
                    isManifest = kind == "HLS" || kind == "DASH",
                    documentUrl = pageUrl,
                    topLevelUrl = pageUrl,
                    qualityHint = parsedH,
                    source = "network",
                )
            )
        }

        fun walk(el: com.google.gson.JsonElement?, depth: Int, inheritedH: Int) {
            if (el == null || el.isJsonNull || depth > 6 || results.size >= 16) return
            if (el.isJsonArray) {
                val arr = el.asJsonArray
                val lim = minOf(arr.size(), 40)
                for (i in 0 until lim) walk(arr.get(i), depth + 1, inheritedH)
                return
            }
            if (!el.isJsonObject) return
            val obj = el.asJsonObject
            var curH = inheritedH
            for (qk in listOf("quality", "height", "resolution", "label", "size")) {
                val qEl = obj.get(qk)
                if (qEl != null && qEl.isJsonPrimitive) {
                    val m = heightRe.find(qEl.asString)
                    val h = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    if (h >= 144) {
                        curH = h
                        break
                    }
                }
            }
            val fmtHint = obj.get("format")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            for (uk in listOf("videoUrl", "hlsUrl", "mp4Url", "manifestUrl", "streamUrl", "file", "src", "url")) {
                val uEl = obj.get(uk)
                if (uEl != null && uEl.isJsonPrimitive && uEl.asJsonPrimitive.isString) {
                    emitCandidate(uEl.asString, curH, fmtHint)
                }
            }
            for ((k, v) in obj.entrySet()) {
                if (v.isJsonObject || v.isJsonArray) {
                    val kLower = k.lowercase(java.util.Locale.ROOT)
                    if (kLower.contains("thumb") || kLower.contains("sprite") || kLower.contains("ad")) continue
                    walk(v, depth + 1, curH)
                }
            }
        }

        walk(root, 0, 0)
        return results
    }

    private fun handleVortexSubmission(submission: CbVortexSubmission) {
        if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) {
            Toast.makeText(this, "VPN Kill-Switch blocked download — reconnect VPN first", Toast.LENGTH_SHORT).show()
            stage = Stage.VPN_GATE
            return
        }
        val remote = bridgeBinder
        if (remote == null) {
            Toast.makeText(this, "Download bridge unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        val variant = submission.selectedVariant
        val audioTrack = submission.selectedAudioTrack
        val targetUrl = if (submission.audioOnly) {
            audioTrack?.mediaUrl
        } else {
            variant?.mediaPlaylistUrl
        }.orEmpty()
        if (targetUrl.isBlank()) {
            Toast.makeText(this, "No stream selected", Toast.LENGTH_SHORT).show()
            return
        }
        val allowOutside = !CbSessionManager.isDecoy
        val effectiveSource = if (submission.cookieSource == CbCookieSource.APP_COOKIES && !allowOutside) {
            CbCookieSource.TAB_COOKIES
        } else {
            submission.cookieSource
        }
        val pageUrl = submission.group.sourceRequest.topLevelUrl.ifBlank {
            geckoController?.activeTabModel()?.url.orEmpty()
        }
        val separateAudioUrl = if (!submission.audioOnly && variant?.hasMuxedAudio == false) {
            audioTrack?.mediaUrl?.takeIf { it.isNotBlank() && it != targetUrl }
        } else {
            null
        }
        val resolvedExt = com.deniscerri.ytdl.idm.engine.VortexRemuxer.resolveOutputContainer(
            requestedContainer = submission.container,
            videoCodecHint = variant?.codecFamily.orEmpty(),
            audioCodecHint = audioTrack?.codecFamily.orEmpty(),
            audioOnly = submission.audioOnly,
        )
        val safeFilename = com.deniscerri.ytdl.idm.manifest.IdmFilenameResolver.resolve(
            preferredTitle = submission.title,
            suggestedFilename = submission.group.sourceRequest.suggestedFilename,
            url = targetUrl,
            targetExt = resolvedExt,
        )
        val isDash = submission.group.kind == com.deniscerri.ytdl.idm.IdmMediaKind.DASH
        val primaryInlineBody = if (isDash) {
            submission.group.inlineManifestBody.takeIf { it.isNotBlank() }
                ?: probedManifestBodies[submission.group.sourceRequest.url]
        } else {
            probedManifestBodies[targetUrl]
                ?: submission.group.inlineManifestBody.takeIf { it.isNotBlank() && targetUrl == submission.group.sourceRequest.url }
        }

        geckoController?.pauseAllMedia()
        lifecycleScope.launch {
            val cookieBundle = if (effectiveSource == CbCookieSource.TAB_COOKIES) {
                geckoController?.getCookiesForUrl(
                    targetUrl = targetUrl,
                    topLevelUrl = pageUrl.ifBlank { targetUrl },
                )
            } else {
                null
            }
            val mergedHeaders = buildMap<String, String> {
                submission.group.sourceRequest.headers.forEach { (k, v) -> put(k, v) }
                if (!containsKey("Referer") && pageUrl.startsWith("http")) put("Referer", pageUrl)
                cookieBundle?.userAgent?.takeIf { it.isNotBlank() && !containsKey("User-Agent") }?.let {
                    put("User-Agent", it)
                }
            }
            val ytState = geckoController?.activeTabModel()?.youtubeState
            val sabrContext = if (submission.group.kind == com.deniscerri.ytdl.idm.IdmMediaKind.YOUTUBE_SABR) {
                val vid = submission.group.youtubeVideoId.ifBlank { ytState?.videoId.orEmpty() }
                val streamUrl = ytState?.sabrStreamingUrl?.takeIf { it.isNotBlank() }
                    ?: submission.group.sourceRequest.url
                val vSpec = if (!submission.audioOnly && variant != null && variant.itag > 0) {
                    com.deniscerri.ytdl.idm.VortexSabrFormatSpec(
                        itag = variant.itag,
                        lastModifiedUs = variant.lastModifiedUs,
                        xtags = variant.xtags,
                        mimeType = variant.mimeType,
                        width = variant.width,
                        height = variant.height,
                        fps = variant.fps,
                        bitrateBps = variant.bandwidthBps,
                        isHdr = variant.isHdr,
                    )
                } else null
                val aSpec = if (audioTrack != null && audioTrack.itag > 0) {
                    com.deniscerri.ytdl.idm.VortexSabrFormatSpec(
                        itag = audioTrack.itag,
                        lastModifiedUs = audioTrack.lastModifiedUs,
                        xtags = audioTrack.xtags,
                        mimeType = audioTrack.mimeType,
                        bitrateBps = audioTrack.bitrateKbps * 1000L,
                        isDrc = audioTrack.isDrc,
                        isVoiceBoost = audioTrack.isVoiceBoost,
                        audioTrackId = audioTrack.audioTrackId,
                    )
                } else null
                com.deniscerri.ytdl.idm.VortexSabrJobContext(
                    videoId = vid,
                    streamingUrl = streamUrl,
                    ustreamerConfigB64 = ytState?.ustreamerConfigB64.orEmpty(),
                    clientInfoB64 = ytState?.clientInfoB64.orEmpty(),
                    poTokenB64 = ytState?.poTokenB64.orEmpty(),
                    sabrContexts = ytState?.sabrContexts.orEmpty(),
                    selectedVideoFormat = vSpec,
                    selectedAudioFormat = aSpec,
                    durationMs = (submission.group.durationSec * 1000.0).toLong().coerceAtLeast(0L),
                    canonicalWatchUrl = if (vid.isNotBlank()) "https://www.youtube.com/watch?v=$vid" else pageUrl,
                )
            } else {
                null
            }
                val combinedTotalBytes = if (submission.audioOnly) {
                    audioTrack?.exactSizeBytes?.takeIf { it > 0L } ?: -1L
                } else {
                    val vSize = variant?.exactSizeBytes?.takeIf { it > 0L }
                        ?: variant?.estimatedSizeBytes?.takeIf { it > 0L }
                        ?: 0L
                    val aSize = if (variant?.hasMuxedAudio == false) {
                        audioTrack?.exactSizeBytes?.takeIf { it > 0L } ?: 0L
                    } else 0L
                    (vSize + aSize).takeIf { it > 0L } ?: submission.group.sourceRequest.totalBytes
                }
                val spec = com.deniscerri.ytdl.idm.VortexJobSpec(
                url = if (isDash) submission.group.sourceRequest.url else targetUrl,
                pageUrl = pageUrl,
                audioUrl = separateAudioUrl,
                kind = submission.group.kind,
                title = submission.title,
                filename = safeFilename,
                headers = mergedHeaders,
                cookieSource = effectiveSource,
                destinationVault = submission.destination == CbDownloadDestination.PRIVATE_VAULT,
                connections = submission.connections,
                container = submission.container,
                audioOnly = submission.audioOnly,
                videoCodecHint = variant?.codecFamily.orEmpty(),
                audioCodecHint = audioTrack?.codecFamily.orEmpty(),
                targetHeight = variant?.height ?: 0,
                durationMs = (submission.group.durationSec * 1000.0).toLong().coerceAtLeast(0L),
                totalBytes = combinedTotalBytes,
                etag = submission.group.sourceRequest.etag,
                lastModified = submission.group.sourceRequest.lastModified,
                inlineManifestBody = primaryInlineBody,
                dashVideoRepId = variant?.dashTrackPlan?.representationId,
                dashAudioRepId = audioTrack?.dashTrackPlan?.representationId,
                isDecoy = CbSessionManager.isDecoy,
                sabrContext = sabrContext,
            )
            val specJson = Gson().toJson(spec)
            val pendingRefreshId = refreshJobId
            if (pendingRefreshId > 0L) {
                val refreshRes = withContext(Dispatchers.IO) {
                    CbKeyBridgeService.clientRefreshVortexLink(
                        remote = remote,
                        downloadItemId = pendingRefreshId,
                        specJson = specJson,
                        netscapeCookies = cookieBundle?.netscapeCookies,
                        cookieHeader = cookieBundle?.cookieHeader,
                    )
                }
                if (refreshRes.accepted) {
                    refreshJobId = -1L
                    refreshOriginUrl = null
                    Toast.makeText(
                        this@ConfidentialBrowserActivity,
                        "Link refreshed — resuming download",
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    Toast.makeText(
                        this@ConfidentialBrowserActivity,
                        refreshRes.errorMessage ?: "Could not refresh download link",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                return@launch
            }
            val dispatchResult = withContext(Dispatchers.IO) {
                CbKeyBridgeService.clientEnqueueVortexJob(
                    remote = remote,
                    specJson = specJson,
                    netscapeCookies = cookieBundle?.netscapeCookies,
                    cookieHeader = cookieBundle?.cookieHeader,
                )
            }
            val msg = when {
                !dispatchResult.accepted -> dispatchResult.errorMessage ?: "Could not queue Vortex download"
                spec.destinationVault -> "Vortex streaming encrypted to Private Vault"
                else -> "Started Vortex download (${spec.connections}×)"
            }
            Toast.makeText(
                this@ConfidentialBrowserActivity,
                msg,
                if (dispatchResult.accepted) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun cancelActiveMediaFetch() {
        val reqId = activeFetchRequestId
        activeFetchRequestId = null
        downloadFetchJob?.cancel()
        downloadFetchJob = null
        if (!reqId.isNullOrBlank()) {
            bridgeBinder?.let { CbKeyBridgeService.clientCancelMediaFetch(it, reqId) }
        }
    }

    private fun clearDownloadFetchState() {
        cancelActiveMediaFetch()
        isFetchingMedia = false
        mediaFetchError = null
        val oldBmp = fetchedMediaInfo?.thumbnail
        fetchedMediaInfo = null
        if (oldBmp != null) {
            CbSessionManager.zeroAndDeferRecycleBitmap(oldBmp)
        }
    }

    private fun startDownloadMetadataFetch(
        url: String,
        cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
    ) {
        val remote = bridgeBinder ?: return
        if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) {
            mediaFetchError = "VPN Kill-Switch active — reconnect VPN first"
            stage = Stage.VPN_GATE
            return
        }
        val allowOutside = !CbSessionManager.isDecoy
        val effectiveSource = if (cookieSource == CbCookieSource.APP_COOKIES && !allowOutside) {
            CbCookieSource.TAB_COOKIES
        } else {
            cookieSource
        }
        clearDownloadFetchState()
        val requestId = UUID.randomUUID().toString()
        activeFetchRequestId = requestId
        isFetchingMedia = true
        val gen = CbSessionManager.generation()
        downloadFetchJob = lifecycleScope.launch {
            val cookieBundle = if (effectiveSource == CbCookieSource.TAB_COOKIES) {
                geckoController?.getCookiesForUrl(targetUrl = url, topLevelUrl = url)
            } else {
                null
            }
            val result = withContext(Dispatchers.IO) {
                CbKeyBridgeService.clientFetchMediaInfo(
                    remote = remote,
                    url = url,
                    netscapeCookies = cookieBundle?.netscapeCookies,
                    userAgent = cookieBundle?.userAgent,
                    referer = url,
                    cookieSource = effectiveSource,
                    requestId = requestId,
                )
            }
            if (activeFetchRequestId == requestId) {
                activeFetchRequestId = null
            }
            if (downloadSheetRequest?.pageUrl != url) {
                result.thumbnailBytes?.fill(0)
                return@launch
            }
            if (!result.ok || result.jsonMeta.isNullOrBlank()) {
                result.thumbnailBytes?.fill(0)
                isFetchingMedia = false
                mediaFetchError = result.errorMessage ?: "Couldn't fetch formats (using quick mode)"
                return@launch
            }
            val parsed = withContext(Dispatchers.Default) {
                parseFetchedMediaInfo(url, result.jsonMeta, result.thumbnailBytes, gen)
            }
            if (downloadSheetRequest?.pageUrl != url) {
                parsed?.thumbnail?.let { bmp ->
                    CbSessionManager.zeroAndDeferRecycleBitmap(bmp)
                }
                return@launch
            }
            isFetchingMedia = false
            if (parsed != null) {
                fetchedMediaInfo = parsed
                mediaFetchError = null
            } else {
                mediaFetchError = "Couldn't read fetched formats (using quick mode)"
            }
        }
    }

    private fun parseFetchedMediaInfo(
        url: String,
        jsonMeta: String,
        thumbBytes: ByteArray?,
        sessionGen: Long,
    ): CbFetchedMediaInfo? = runCatching {
        val obj = JsonParser.parseString(jsonMeta).asJsonObject
        val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val uploader = obj.get("uploader")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val durationSec = obj.get("durationSec")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
        val formats = buildList {
            obj.getAsJsonArray("formats")?.forEach { el ->
                val f = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val fid = f.get("formatId")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                if (fid.isBlank()) return@forEach
                add(
                    CbFetchedFormat(
                        formatId = fid,
                        label = f.get("label")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        height = f.get("height")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                        fps = f.get("fps")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                        codecLabel = f.get("codecLabel")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        ext = f.get("ext")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        filesizeBytes = f.get("filesizeBytes")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                        isAudioOnly = f.get("isAudioOnly")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                        hasAudio = f.get("hasAudio")?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                        tbrKbps = f.get("tbrKbps")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                        protocolLabel = f.get("protocolLabel")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                    )
                )
            }
        }
        val registeredThumb = decodeRegisteredRamThumbnail(thumbBytes, sessionGen)
        CbFetchedMediaInfo(
            url = url,
            title = title,
            uploader = uploader,
            durationSec = durationSec,
            formats = formats,
            thumbnail = registeredThumb,
        )
    }.getOrNull()

    private fun decodeRegisteredRamThumbnail(bytes: ByteArray?, sessionGen: Long): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            // ASTRA-2: Check encoded dimensions BEFORE allocating pixels so a small compressed
            // image with huge declared dimensions cannot OOM `:cb`.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0 || srcW > MAX_THUMB_DIMENSION || srcH > MAX_THUMB_DIMENSION) {
                return null
            }
            if (srcW.toLong() * srcH.toLong() > MAX_THUMB_PIXELS) {
                return null
            }
            val targetW = 320
            var sampleSize = 1
            while (srcW / (sampleSize * 2) >= targetW && srcH / (sampleSize * 2) >= targetW) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
                inMutable = true
            }
            val decoded = runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }.getOrNull() ?: return null
            val mutableScaled = runCatching {
                val scale = (targetW.toFloat() / decoded.width.coerceAtLeast(1).toFloat()).coerceAtMost(1f)
                val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                val scaled = if (scale < 0.98f) Bitmap.createScaledBitmap(decoded, w, h, true) else decoded
                if (scaled !== decoded && !decoded.isRecycled) {
                    if (decoded.isMutable) decoded.eraseColor(0)
                    decoded.recycle()
                }
                if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.RGB_565, true).also {
                    if (!scaled.isRecycled) scaled.recycle()
                }
            }.getOrNull() ?: run {
                runCatching {
                    if (!decoded.isRecycled && decoded.isMutable) decoded.eraseColor(0)
                    if (!decoded.isRecycled) decoded.recycle()
                }
                return null
            }
            if (CbSessionManager.registerBitmap(mutableScaled, sessionGen)) {
                mutableScaled
            } else {
                CbSessionManager.zeroAndDeferRecycleBitmap(mutableScaled)
                null
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun handleDownloadSubmission(submission: CbDownloadSubmission) {
        if (publicMeta.vpnKillSwitchEnabled && !vpnGuard.status.value.isVpnActive) {
            Toast.makeText(this, "VPN Kill-Switch blocked download — reconnect VPN first", Toast.LENGTH_SHORT).show()
            stage = Stage.VPN_GATE
            return
        }
        val remote = bridgeBinder
        if (remote == null) {
            Toast.makeText(this, "Download bridge unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        val allowOutside = !CbSessionManager.isDecoy
        val effectiveSource = if (submission.cookieSource == CbCookieSource.APP_COOKIES && !allowOutside) {
            CbCookieSource.TAB_COOKIES
        } else {
            submission.cookieSource
        }
        geckoController?.pauseAllMedia()
        lifecycleScope.launch {
            val cookieBundle = if (effectiveSource == CbCookieSource.TAB_COOKIES) {
                geckoController?.getCookiesForUrl(
                    targetUrl = submission.targetUrl,
                    topLevelUrl = submission.pageUrl,
                )
            } else null

            val dispatchResult = withContext(Dispatchers.IO) {
                CbKeyBridgeService.clientEnqueueDownload(
                    remote = remote,
                    url = submission.pageUrl,
                    title = submission.title,
                    toVault = submission.destination == CbDownloadDestination.PRIVATE_VAULT,
                    quality = submission.quality,
                    audioOnly = submission.audioOnly,
                    netscapeCookies = cookieBundle?.netscapeCookies,
                    userAgent = cookieBundle?.userAgent,
                    referer = submission.pageUrl,
                    directStreamUrl = if (submission.isDirectStream) submission.targetUrl else null,
                    container = submission.container,
                    openFullDownloader = submission.openFullDownloader,
                    selectedFormatId = submission.selectedFormatId,
                    selectedAudioFormatId = submission.selectedAudioFormatId,
                    cookieSource = effectiveSource,
                )
            }
            val msg = when {
                !dispatchResult.accepted -> dispatchResult.errorMessage ?: "Could not queue download"
                submission.destination == CbDownloadDestination.PRIVATE_VAULT ->
                    "Streaming encrypted to Private Vault"
                else -> "Sent to YTDLnis Downloader"
            }
            Toast.makeText(
                this@ConfidentialBrowserActivity,
                msg,
                if (dispatchResult.accepted) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun executeFireBurn(syncCookiesFirst: Boolean, animate: Boolean = true) {
        if (closingInFlight) return
        closingInFlight = true
        dismissPendingExtensionPromptAsDenied()
        dismissPendingWebPrompts()
        clearDownloadFetchState()
        cancelActiveManifestProbes()
        idmDownloadSheetVisible = false
        probedManifestBodies = emptyMap()
        probedRemoteConfigMedia = emptyList()
        probedRemoteConfigUrls = emptySet()
        hasLazyRescannedOnSheetOpen = false
        domAssistResult = null
        theftDetector.stop()
        geckoController?.pauseAllMedia()
        clearBrowserClipboardIfNeeded()
        if (publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
            bridgeBinder?.let { CbKeyBridgeService.clientLockLinkedVault(it) }
        }

        val syncController = geckoController?.takeIf {
            syncCookiesFirst &&
                CbSessionManager.settings.storageMode == CbStorageMode.ENCRYPTED_SESSION &&
                CbSessionManager.persistedState.fireproofDomains.isNotEmpty()
        }

        if (!animate) {
            if (syncController != null) {
                lifecycleScope.launch {
                    runCatching { persistCurrentSessionSnapshot(syncController) }
                    finishAndRemoveTask()
                    CbSessionManager.burnAndKillProcess(applicationContext, terminateProcess = true)
                }
            } else {
                finishAndRemoveTask()
                CbSessionManager.burnAndKillProcess(applicationContext, terminateProcess = true)
            }
            return
        }

        // Play GPU Flame Sweep overlay while scrubbing RAM & Fireproof cookies in parallel.
        // HIGH-12b: Security teardown NEVER waits indefinitely on Compose animation — a hard
        // watchdog and screen-off / onPause hooks force Gecko shutdown and process termination.
        fireBurnWorkReady = false
        fireBurnAnimDone = false
        showFireBurnOverlay = true
        val forceKill = Runnable { forceFinishFireBurnNow() }
        fireBurnForceKillRunnable = forceKill
        mainHandler.postDelayed(forceKill, FIRE_BURN_FORCE_KILL_TIMEOUT_MS)
        lifecycleScope.launch {
            if (syncController != null) {
                runCatching { persistCurrentSessionSnapshot(syncController) }
            }
            withContext(Dispatchers.IO) {
                CbSessionManager.burnAndKillProcess(
                    context = applicationContext,
                    terminateProcess = false,
                    shutdownGecko = false,
                )
            }
            fireBurnWorkReady = true
            finishFireBurnIfReady()
        }
    }

    private fun finishFireBurnIfReady() {
        if (!fireBurnWorkReady || !fireBurnAnimDone) return
        forceFinishFireBurnNow()
    }

    private fun forceFinishFireBurnNow() {
        fireBurnForceKillRunnable?.let { mainHandler.removeCallbacks(it) }
        fireBurnForceKillRunnable = null
        // Idempotent: guarantees RAM keys, session state, and GeckoRuntime are torn down even if
        // screen-off or backgrounding interrupted the Fire animation mid-sweep.
        runCatching {
            CbSessionManager.burnAndKillProcess(
                context = applicationContext,
                terminateProcess = false,
                shutdownGecko = true,
            )
        }
        runCatching { geckoController?.shutdown(terminateRuntime = true) }
        finishAndRemoveTask()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun lockAndClose(fastKill: Boolean, forceLockLinkedVault: Boolean = false) {
        if (closingInFlight) return
        closingInFlight = true
        dismissPendingExtensionPromptAsDenied()
        dismissPendingWebPrompts()
        clearDownloadFetchState()
        cancelActiveManifestProbes()
        idmDownloadSheetVisible = false
        probedManifestBodies = emptyMap()
        probedRemoteConfigMedia = emptyList()
        probedRemoteConfigUrls = emptySet()
        hasLazyRescannedOnSheetOpen = false
        domAssistResult = null
        theftDetector.stop()
        geckoController?.pauseAllMedia()
        clearBrowserClipboardIfNeeded()
        if ((lockVaultOnClose || forceLockLinkedVault) && publicMeta.authMode == CbAuthMode.LINKED_TO_VAULT) {
            bridgeBinder?.let { CbKeyBridgeService.clientLockLinkedVault(it) }
        }

        val controller = geckoController
        if (!fastKill && controller != null && CbSessionManager.settings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
            lifecycleScope.launch {
                runCatching { persistCurrentSessionSnapshot(controller) }
                CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = true)
                runCatching { controller.shutdown(terminateRuntime = true) }
                finishAndRemoveTask()
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        } else {
            CbSessionManager.lockAndZeroize(applicationContext, persistCurrentState = true)
            runCatching { controller?.shutdown(terminateRuntime = true) }
            finishAndRemoveTask()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun copySensitiveToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        lastCopiedBrowserText = text
    }

    private fun clearBrowserClipboardIfNeeded() {
        val expected = lastCopiedBrowserText ?: return
        lastCopiedBrowserText = null
        if (!CbSessionManager.settings.clipboardAutoClear) return
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val current = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (current == expected) {
                VaultRuntimeGuard.scrubClipboard(this)
            }
        }
    }

    private fun refreshStandaloneLockout() {
        val env = CbStorage.loadStandaloneEnvelope(applicationContext) ?: return
        val rem = env.remainingLockoutMs(
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = currentBootCount(),
        )
        if (rem > 0L) startLockoutCountdown(rem)
    }

    private fun startLockoutCountdown(initialMs: Long) {
        lockoutRemainingMs = initialMs
        lifecycleScope.launch {
            while (lockoutRemainingMs > 0L) {
                delay(1_000L)
                lockoutRemainingMs = (lockoutRemainingMs - 1_000L).coerceAtLeast(0L)
            }
        }
    }

    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    @Composable
    private fun BrowserScreenRouter(
        stage: Stage,
        overlay: BrowserOverlay,
        activeSettingsSection: CbSettingsSection?,
        publicMeta: CbPublicMeta,
        settings: CbEncryptedSettings,
        persistedState: CbPersistedState,
        vaultInitialized: Boolean,
        vpnStatus: com.deniscerri.ytdl.cb.CbVpnStatus,
        tabs: List<CbTabUiModel>,
        activeTab: CbTabUiModel,
        activeTabIdmState: CbTabIdmState,
        installedExtensions: List<CbInstalledExtension>,
        installingExtensionUrls: Set<String>,
        showFireBurnOverlay: Boolean,
        isFullscreen: Boolean,
        isBusy: Boolean,
        errorText: String?,
        lockoutRemainingMs: Long,
        showConfirmFireDialog: Boolean,
        pendingExternalUri: String?,
        pendingExtensionPrompt: CbExtensionPromptRequest?,
        pendingWebPrompt: CbWebPromptRequest?,
        downloadSheetRequest: DownloadSheetRequest?,
        idmDownloadSheetVisible: Boolean,
        isProbingManifests: Boolean,
        isRescanningDom: Boolean,
        isRefreshLinkMode: Boolean,
        onDismissRefreshBanner: () -> Unit,
        isFetchingMedia: Boolean,
        fetchedMediaInfo: CbFetchedMediaInfo?,
        mediaFetchError: String?,
        geckoController: CbGeckoController?,
        onDismissConfirmFire: () -> Unit,
        onConfirmFire: () -> Unit,
        onFireBurnAnimationDone: () -> Unit,
        onDismissExternalUri: () -> Unit,
        onConfirmExternalUri: (String) -> Unit,
        onResolveExtensionPrompt: (Boolean) -> Unit,
        onDismissDownloadSheet: () -> Unit,
        onDismissIdmDownloadSheet: () -> Unit,
        onRescanIdmPage: () -> Unit,
        onSwitchIdmToYtDlp: () -> Unit,
        onSubmitVortexDownload: (CbVortexSubmission) -> Unit,
        onRequestMediaFetch: (CbCookieSource) -> Unit,
        onSkipMediaFetch: () -> Unit,
        onSubmitDownload: (CbDownloadSubmission) -> Unit,
        onCompleteSetup: (CbSetupSubmission) -> Unit,
        onUnlockStandalone: (CharArray) -> Unit,
        onRecoverStandalone: (CharArray, CharArray) -> Unit,
        onUnlockWithVault: () -> Unit,
        onResetBrowserData: () -> Unit,
        onOpenVpnApp: (com.deniscerri.ytdl.cb.CbInstalledVpnApp) -> Unit,
        onRefreshVpn: () -> Unit,
        onVpnGateContinue: (Boolean) -> Unit,
        onSubmitUrl: (String) -> Unit,
        onNavigateUrl: (String) -> Unit,
        onDownloadTap: () -> Unit,
        onFireTap: () -> Unit,
        onTabsTap: () -> Unit,
        onSelectTab: (String) -> Unit,
        onCloseTab: (String) -> Unit,
        onNewTab: () -> Unit,
        onBackPage: () -> Unit,
        onForwardPage: () -> Unit,
        onReloadOrStop: () -> Unit,
        onPullToRefresh: () -> Unit,
        onToggleDesktopSite: () -> Unit,
        onToggleFireproof: () -> Unit,
        onToggleBookmark: () -> Unit,
        onAddPinnedSite: (String, String) -> Unit,
        onRemoveBookmark: (String) -> Unit,
        onCopyUrl: () -> Unit,
        onOpenVpnGate: () -> Unit,
        onOpenSettings: () -> Unit,
        onOpenStorageSettings: () -> Unit,
        onOpenExtensions: () -> Unit,
        onSelectSettingsSection: (CbSettingsSection?) -> Unit,
        onInstallExtension: (String) -> Unit,
        onToggleExtension: (String, Boolean) -> Unit,
        onUninstallExtension: (String) -> Unit,
        onOpenExtensionOptions: (String) -> Unit,
        onSecureDialogVisibilityChange: (Boolean) -> Unit,
        onCloseOverlay: () -> Unit,
        onUpdatePublicMeta: (CbPublicMeta) -> Unit,
        onUpdateSettings: (CbEncryptedSettings) -> Unit,
        onRemoveFireproofDomain: (String) -> Unit,
        onLockAndExit: () -> Unit,
        onExitBeforeUnlock: () -> Unit,
    ) {
        when (stage) {
            Stage.LOADING -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            Stage.SETUP -> {
                CbSetupContent(
                    privateVaultInitialized = vaultInitialized,
                    isBusy = isBusy,
                    errorText = errorText,
                    onCompleteSetup = onCompleteSetup,
                    onBack = onExitBeforeUnlock,
                )
            }
            Stage.UNLOCK -> {
                CbUnlockContent(
                    authMode = publicMeta.authMode,
                    isBusy = isBusy,
                    errorText = errorText,
                    lockoutRemainingMs = lockoutRemainingMs,
                    onUnlockStandalone = onUnlockStandalone,
                    onRecoverStandalone = onRecoverStandalone,
                    onUnlockWithPrivateVault = onUnlockWithVault,
                    onResetBrowserData = onResetBrowserData,
                    onBack = onExitBeforeUnlock,
                )
            }
            Stage.VPN_GATE -> {
                CbVpnGateContent(
                    vpnStatus = vpnStatus,
                    killSwitchEnabled = publicMeta.vpnKillSwitchEnabled,
                    onOpenVpnApp = onOpenVpnApp,
                    onRefreshVpn = onRefreshVpn,
                    onContinue = onVpnGateContinue,
                    onExit = onLockAndExit,
                )
            }
            Stage.BROWSER -> {
                val isCurrentFireproof = CbDomainMatcher.isFireproof(activeTab.url, persistedState.fireproofDomains)
                val isCurrentBookmarked = !activeTab.isBlank && persistedState.bookmarks.any { it.url == activeTab.url }
                val isTopDock = publicMeta.dockPosition == CbDockPosition.TOP

                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .then(
                                if (isFullscreen) Modifier
                                else Modifier.statusBarsPadding().navigationBarsPadding()
                            ),
                    ) {
                        if (!isFullscreen && isTopDock) {
                            CbDockBar(
                                activeTab = activeTab,
                                tabCount = tabs.size.coerceAtLeast(1),
                                vpnActive = vpnStatus.isVpnActive,
                                isCurrentSiteFireproof = isCurrentFireproof,
                                isCurrentSiteBookmarked = isCurrentBookmarked,
                                isTopDock = true,
                                onSubmitUrl = onSubmitUrl,
                                onDownloadClick = onDownloadTap,
                                onFireClick = onFireTap,
                                onTabsClick = onTabsTap,
                                onBackClick = onBackPage,
                                onForwardClick = onForwardPage,
                                onReloadOrStopClick = onReloadOrStop,
                                onToggleDesktopSite = onToggleDesktopSite,
                                onToggleFireproof = onToggleFireproof,
                                onToggleBookmark = onToggleBookmark,
                                onCopyUrl = onCopyUrl,
                                onOpenVpnGate = onOpenVpnGate,
                                onOpenSettings = onOpenSettings,
                                onLockClick = onLockAndExit,
                                downloadableCount = activeTabIdmState.downloadableCount,
                                topQualityBadge = activeTabIdmState.topQualityBadge,
                                hasDrmOnly = activeTabIdmState.hasDrmOnly,
                                isRefreshMode = isRefreshLinkMode,
                            )
                        }

                        // Live GeckoView viewport + Private New Tab overlay when blank
                        if (!isFullscreen && isRefreshLinkMode) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_refresh_rounded),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Play video to refresh expired download link, then tap the glowing refresh button",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = onDismissRefreshBanner) {
                                        Text("Cancel", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            if (geckoController != null) {
                                val cs = MaterialTheme.colorScheme
                                val spinnerFg = cs.primary.toArgb()
                                val spinnerBg = cs.surfaceContainerHigh.toArgb()
                                val latestPullRefresh = androidx.compose.runtime.rememberUpdatedState(onPullToRefresh)
                                val latestCanRefresh = androidx.compose.runtime.rememberUpdatedState(
                                    !activeTab.isBlank && !isFullscreen
                                )
                                var mountedView: GeckoView? = null
                                AndroidView(
                                    factory = { ctx ->
                                        val gv = GeckoView(ctx).apply {
                                            layoutParams = ViewGroup.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                            )
                                            setAutofillEnabled(false)
                                            mountedView = this
                                            geckoController.attachGeckoView(this)
                                        }
                                        SwipeRefreshLayout(ctx).apply {
                                            layoutParams = ViewGroup.LayoutParams(
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                                ViewGroup.LayoutParams.MATCH_PARENT,
                                            )
                                            setColorSchemeColors(spinnerFg)
                                            setProgressBackgroundColorSchemeColor(spinnerBg)
                                            isEnabled = latestCanRefresh.value
                                            setOnChildScrollUpCallback { _, _ ->
                                                !latestCanRefresh.value ||
                                                    geckoController.canActiveTabScrollUp() ||
                                                    gv.canScrollVertically(-1)
                                            }
                                            setOnRefreshListener {
                                                latestPullRefresh.value()
                                                postDelayed({ isRefreshing = false }, 700L)
                                            }
                                            addView(gv)
                                        }
                                    },
                                    update = { swipe ->
                                        val gv = swipe.getChildAt(0) as? GeckoView
                                        if (gv != null) {
                                            geckoController.attachGeckoView(gv)
                                        }
                                        swipe.setColorSchemeColors(spinnerFg)
                                        swipe.setProgressBackgroundColorSchemeColor(spinnerBg)
                                        swipe.isEnabled = !activeTab.isBlank && !isFullscreen
                                        if (!activeTab.isLoading && swipe.isRefreshing) {
                                            swipe.isRefreshing = false
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                                DisposableEffect(geckoController) {
                                    onDispose {
                                        mountedView?.let { geckoController.detachGeckoView(it) }
                                    }
                                }
                            }

                            if (activeTab.isBlank) {
                                CbNewTabHome(
                                    vpnActive = vpnStatus.isVpnActive,
                                    storageMode = settings.storageMode,
                                    searchEngine = settings.searchEngine,
                                    bookmarks = persistedState.bookmarks,
                                    fireproofDomains = persistedState.fireproofDomains,
                                    enabledExtensionCount = installedExtensions.count { it.enabled },
                                    onNavigateUrl = onNavigateUrl,
                                    onOpenVpnGate = onOpenVpnGate,
                                    onOpenStorageSettings = onOpenStorageSettings,
                                    onOpenExtensions = onOpenExtensions,
                                    onAddPinnedSite = onAddPinnedSite,
                                    onRemoveBookmark = onRemoveBookmark,
                                )
                            } else if (activeTab.loadError != null) {
                                CbLoadErrorOverlay(
                                    error = activeTab.loadError,
                                    canGoBack = activeTab.canGoBack,
                                    onRetry = onReloadOrStop,
                                    onBack = onBackPage,
                                )
                            }
                        }

                        if (!isFullscreen && !isTopDock) {
                            CbDockBar(
                                activeTab = activeTab,
                                tabCount = tabs.size.coerceAtLeast(1),
                                vpnActive = vpnStatus.isVpnActive,
                                isCurrentSiteFireproof = isCurrentFireproof,
                                isCurrentSiteBookmarked = isCurrentBookmarked,
                                isTopDock = false,
                                onSubmitUrl = onSubmitUrl,
                                onDownloadClick = onDownloadTap,
                                onFireClick = onFireTap,
                                onTabsClick = onTabsTap,
                                onBackClick = onBackPage,
                                onForwardClick = onForwardPage,
                                onReloadOrStopClick = onReloadOrStop,
                                onToggleDesktopSite = onToggleDesktopSite,
                                onToggleFireproof = onToggleFireproof,
                                onToggleBookmark = onToggleBookmark,
                                onCopyUrl = onCopyUrl,
                                onOpenVpnGate = onOpenVpnGate,
                                onOpenSettings = onOpenSettings,
                                onLockClick = onLockAndExit,
                                downloadableCount = activeTabIdmState.downloadableCount,
                                topQualityBadge = activeTabIdmState.topQualityBadge,
                                hasDrmOnly = activeTabIdmState.hasDrmOnly,
                                isRefreshMode = isRefreshLinkMode,
                            )
                        }
                    }

                    // Full-screen M3 Expressive overlays (keep GeckoView mounted underneath so state stays hot)
                    when (overlay) {
                        BrowserOverlay.TABS -> {
                            CbTabSwitcherSheet(
                                tabs = tabs,
                                activeTabId = activeTab.id,
                                tabViewStyle = settings.tabViewStyle,
                                fireproofDomains = persistedState.fireproofDomains,
                                onSelectTab = onSelectTab,
                                onCloseTab = onCloseTab,
                                onNewTab = onNewTab,
                                onBurnAll = onFireTap,
                                onDismiss = onCloseOverlay,
                            )
                        }
                        BrowserOverlay.SETTINGS -> {
                            CbSettingsSheet(
                                publicMeta = publicMeta,
                                settings = settings,
                                fireproofDomains = persistedState.fireproofDomains,
                                installedExtensions = installedExtensions,
                                installingExtensionUrls = installingExtensionUrls,
                                privateVaultInitialized = vaultInitialized,
                                activeSection = activeSettingsSection,
                                onSelectSection = onSelectSettingsSection,
                                onUpdatePublicMeta = onUpdatePublicMeta,
                                onUpdateSettings = onUpdateSettings,
                                onRemoveFireproofDomain = onRemoveFireproofDomain,
                                onInstallExtension = onInstallExtension,
                                onToggleExtension = onToggleExtension,
                                onUninstallExtension = onUninstallExtension,
                                onOpenExtensionOptions = onOpenExtensionOptions,
                                onWipeBrowser = onResetBrowserData,
                                onSecureDialogVisibilityChange = onSecureDialogVisibilityChange,
                                onBack = onCloseOverlay,
                            )
                        }
                        BrowserOverlay.NONE -> Unit
                    }

                    if (showFireBurnOverlay) {
                        val fpCount = if (settings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                            persistedState.fireproofDomains.size
                        } else 0
                        CbFireBurnOverlay(
                            fireproofCount = fpCount,
                            onAnimationComplete = onFireBurnAnimationDone,
                        )
                    }
                }
            }
        }

        if (idmDownloadSheetVisible && !activeTab.isBlank) {
            CbIdmDownloadSheet(
                pageUrl = activeTab.url,
                pageTitle = activeTab.title,
                idmState = activeTabIdmState,
                settings = settings,
                privateVaultInitialized = vaultInitialized,
                allowOutsideAppCookies = !CbSessionManager.isDecoy,
                isProbingManifests = isProbingManifests,
                isRescanningDom = isRescanningDom,
                onRescanPage = onRescanIdmPage,
                onSwitchToYtDlp = onSwitchIdmToYtDlp,
                onSubmit = onSubmitVortexDownload,
                onDismiss = onDismissIdmDownloadSheet,
            )
        }

        if (downloadSheetRequest != null) {
            CbDownloadSheet(
                pageUrl = downloadSheetRequest.pageUrl,
                pageTitle = downloadSheetRequest.pageTitle,
                settings = settings,
                privateVaultInitialized = vaultInitialized,
                allowOutsideAppCookies = !CbSessionManager.isDecoy,
                isFetchingMetadata = isFetchingMedia,
                fetchedInfo = fetchedMediaInfo,
                fetchError = mediaFetchError,
                onRequestFetch = onRequestMediaFetch,
                onSkipFetch = onSkipMediaFetch,
                onSubmit = onSubmitDownload,
                onDismiss = onDismissDownloadSheet,
            )
        }

        if (showConfirmFireDialog) {
            AlertDialog(
                onDismissRequest = onDismissConfirmFire,
                title = { Text("Burn Session & Close?") },
                text = {
                    val fpCount = persistedState.fireproofDomains.size
                    Text(
                        if (fpCount > 0 && settings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                            "Immediately wipes all non-Fireproof tabs, cookies, and RAM memory (keeping your $fpCount Fireproof site(s)) and terminates the browser process."
                        } else {
                            "Immediately wipes all tabs, cookies, and RAM memory and terminates the browser process."
                        }
                    )
                },
                confirmButton = {
                    TextButton(onClick = onConfirmFire) {
                        Text("Burn Now", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissConfirmFire) { Text("Cancel") }
                },
            )
        }

        if (pendingExternalUri != null) {
            AlertDialog(
                onDismissRequest = onDismissExternalUri,
                title = { Text("Open in External App?") },
                text = { Text("This link leaves Confidential Browser's private sandbox:\n$pendingExternalUri") },
                confirmButton = {
                    TextButton(onClick = { onConfirmExternalUri(pendingExternalUri) }) {
                        Text("Open Externally")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissExternalUri) { Text("Keep Blocked") }
                },
            )
        }

        if (pendingExtensionPrompt != null) {
            AlertDialog(
                onDismissRequest = { onResolveExtensionPrompt(false) },
                title = {
                    Text(
                        if (pendingExtensionPrompt.isUpdate) {
                            "Approve Extension Update?"
                        } else {
                            "Install ${pendingExtensionPrompt.extensionName}?"
                        }
                    )
                },
                text = {
                    val perms = pendingExtensionPrompt.permissions.take(8)
                    val hosts = pendingExtensionPrompt.origins.take(6)
                    val details = buildString {
                        append("Extension: ${pendingExtensionPrompt.extensionName}\n")
                        if (perms.isNotEmpty()) {
                            append("\nPermissions:\n")
                            perms.forEach { append("• $it\n") }
                            if (pendingExtensionPrompt.permissions.size > perms.size) {
                                append("• +${pendingExtensionPrompt.permissions.size - perms.size} more\n")
                            }
                        }
                        if (hosts.isNotEmpty()) {
                            append("\nSite access:\n")
                            hosts.forEach { append("• $it\n") }
                            if (pendingExtensionPrompt.origins.size > hosts.size) {
                                append("• +${pendingExtensionPrompt.origins.size - hosts.size} more\n")
                            }
                        }
                        append("\nTelemetry / data collection: Denied automatically.")
                    }
                    Text(details)
                },
                confirmButton = {
                    TextButton(onClick = { onResolveExtensionPrompt(true) }) {
                        Text(if (pendingExtensionPrompt.isUpdate) "Approve Update" else "Install")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onResolveExtensionPrompt(false) }) {
                        Text("Deny")
                    }
                },
            )
        }

        CbWebPromptHost(prompt = pendingWebPrompt)
    }

    companion object {
        private const val EXTRA_HANDOFF_TOKEN = "cb_handoff_token"
        private const val EXTRA_LOCK_VAULT_ON_CLOSE = "cb_lock_vault_on_close"
        private const val EXTRA_REFRESH_JOB_ID = "cb_refresh_job_id"
        private const val EXTRA_REFRESH_ORIGIN_URL = "cb_refresh_origin_url"
        private const val FIRE_BURN_FORCE_KILL_TIMEOUT_MS = 1_200L
        private const val MAX_THUMB_DIMENSION = 8_192
        private const val MAX_THUMB_PIXELS = 36_000_000L

        fun createIntent(
            context: Context,
            handoffToken: String?,
            lockVaultOnClose: Boolean = false,
        ): Intent {
            return Intent(context, ConfidentialBrowserActivity::class.java).apply {
                if (!handoffToken.isNullOrBlank()) {
                    putExtra(EXTRA_HANDOFF_TOKEN, handoffToken)
                }
                if (lockVaultOnClose) {
                    putExtra(EXTRA_LOCK_VAULT_ON_CLOSE, true)
                }
            }
        }

        fun createRefreshLinkIntent(
            context: Context,
            downloadItemId: Long,
            originPageUrl: String,
            handoffToken: String? = null,
        ): Intent {
            return createIntent(context, handoffToken = handoffToken, lockVaultOnClose = false).apply {
                putExtra(EXTRA_REFRESH_JOB_ID, downloadItemId)
                putExtra(EXTRA_REFRESH_ORIGIN_URL, originPageUrl)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

@Composable
private fun CbLoadErrorOverlay(
    error: CbLoadError,
    canGoBack: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val host = CbDomainMatcher.extractHostFromUrl(error.url).ifBlank { error.url }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(cs.errorContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_error_24),
                        contentDescription = null,
                        tint = cs.onErrorContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = error.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                if (host.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = cs.surfaceContainerHigh,
                    ) {
                        Text(
                            text = host,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = error.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (canGoBack) {
                        OutlinedButton(
                            onClick = onBack,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Text("Go Back", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text("Try Again", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
