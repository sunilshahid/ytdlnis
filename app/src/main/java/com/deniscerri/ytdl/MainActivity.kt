package com.deniscerri.ytdl

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.IntentCompat
import androidx.core.view.doOnAttach
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.FloatingWindow
import androidx.navigation.NavController
import androidx.navigation.Navigation
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.PreferenceManager
import com.anggrayudi.storage.file.getAbsolutePath
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.viewmodel.CookieViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.PlaybackLauncher
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.ui.compose.shell.MainNavDockController
import com.deniscerri.ytdl.ui.compose.shell.MainShellScreen
import com.deniscerri.ytdl.ui.compose.shell.ShellNavTab
import com.deniscerri.ytdl.ui.compose.shell.rememberMainNavDockController
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.downloads.DownloadQueueMainFragment
import com.deniscerri.ytdl.ui.downloads.HistoryFragment
import com.deniscerri.ytdl.ui.home.HomeFragment
import com.deniscerri.ytdl.ui.more.MoreFragment
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.ui.more.terminal.TerminalActivity
import com.deniscerri.ytdl.ui.play.PlayFragment
import com.deniscerri.ytdl.ui.welcome.WelcomeActivity
import com.deniscerri.ytdl.util.ApkInstallUtil
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.CrashListener
import com.deniscerri.ytdl.util.IncognitoSessionManager
import com.deniscerri.ytdl.util.NavbarUtil
import com.deniscerri.ytdl.util.ThemeUtil
import com.deniscerri.ytdl.util.UpdateUtil
import com.google.android.material.elevation.SurfaceColors
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class MainActivity : BaseActivity() {

    lateinit var context: Context
    private lateinit var preferences: SharedPreferences
    private val resultViewModelLazy = lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ResultViewModel::class.java]
    }
    private val resultViewModel: ResultViewModel by resultViewModelLazy
    private val cookieViewModel: CookieViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[CookieViewModel::class.java]
    }
    private val downloadViewModel: DownloadViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[DownloadViewModel::class.java]
    }
    private val settingsViewModel: SettingsViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[SettingsViewModel::class.java]
    }
    private val downloadCardViewModel: DownloadCardViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[DownloadCardViewModel::class.java]
    }
    private lateinit var navHostFragment: NavHostFragment
    private lateinit var navController: NavController
    private lateinit var rootFragmentHost: FrameLayout
    private lateinit var tabContainerView: FragmentContainerView
    private lateinit var navContainerView: FragmentContainerView
    private var initialSavedStateForNav: Bundle? = null
    private var navHostInitializing = false
    private var initialShellTabSynced = false
    private var pendingTabAddTag: String? = null

    private var miniPlayerAllowed by mutableStateOf(true)
    var showBottomBar by mutableStateOf(true)
    private var isIncognito by mutableStateOf(false)
    private var currentDestinationId by mutableStateOf(0)
    private var isAudioPlayerExpanded by mutableStateOf(false)
    private var isLyricsSheetOpen by mutableStateOf(false)
    private var isLyricsSettingsOpen by mutableStateOf(false)
    private var inSubScreen = false

    private val lyricsOverlayCallbacks = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentStarted(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is com.deniscerri.ytdl.ui.play.lyrics.LyricsSettingsDialogFragment) isLyricsSettingsOpen = true
        }

        override fun onFragmentStopped(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is com.deniscerri.ytdl.ui.play.lyrics.LyricsSettingsDialogFragment) isLyricsSettingsOpen = false
        }

        override fun onFragmentDestroyed(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
            if (f is com.deniscerri.ytdl.ui.play.lyrics.LyricsSettingsDialogFragment) isLyricsSettingsOpen = false
        }
    }

    fun openInAppAudioPlayer() {
        com.deniscerri.ytdl.playback.LikedStore.init(this)
        isAudioPlayerExpanded = true
    }

    fun closeInAppAudioPlayer() {
        isLyricsSheetOpen = false
        isAudioPlayerExpanded = false
    }

    private fun openInAppLyricsSheet() {
        PlaybackController.state.value.currentItem ?: return
        isLyricsSheetOpen = true
    }

    private fun closeInAppLyricsSheet() {
        isLyricsSheetOpen = false
    }

    private fun openInAppLyricsSettings(renderedDocument: com.deniscerri.ytdl.lyrics.LyricsDocument?) {
        if (com.deniscerri.ytdl.ui.play.lyrics.LyricsSettingsDialogFragment.showSafely(
                fragmentManager = supportFragmentManager,
                tag = "lyricsSettings",
                renderedDocument = renderedDocument,
            )
        ) {
            isLyricsSettingsOpen = true
        }
    }
    private var activeDownloadCount = 0
    private var shellNavTabs by mutableStateOf<List<ShellNavTab>>(emptyList())
    private var pendingIntent: Intent? = null
    private var dockController: MainNavDockController? = null
    var shellDockScrollConnection: NestedScrollConnection? = null
        private set

    private val backToStartCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val startId = resolvedStartTabId()
            if (currentDestinationId != startId) {
                onSelectTab(startId)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    fun findShellNavController(allowInit: Boolean = true): NavController? {
        if (allowInit && !::navController.isInitialized) {
            ensureNavHostInitialized(initialSavedStateForNav)
        }
        return if (::navController.isInitialized) navController else null
    }

    fun selectShellTab(tabId: Int) = onSelectTab(tabId)

    lateinit var installLauncher: ActivityResultLauncher<Intent>
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // first run: the welcome flow asks for permissions and update preferences, then reopens this
        if (WelcomeActivity.isNeeded(PreferenceManager.getDefaultSharedPreferences(this))) {
            startActivity(Intent(this, WelcomeActivity::class.java).putExtra(WelcomeActivity.EXTRA_NEXT_INTENT, intent))
            finish()
            return
        }
        CrashListener.install(applicationContext)
        ThemeUtil.updateTheme(this)
        @Suppress("DEPRECATION")
        window.navigationBarColor = SurfaceColors.SURFACE_2.getColor(this)
        context = baseContext
        preferences = PreferenceManager.getDefaultSharedPreferences(context)
        initialSavedStateForNav = savedInstanceState
        if (intent?.getBooleanExtra(EXTRA_OPEN_AUDIO_PLAYER, false) == true) {
            PlaybackController.init(this)
        }

        isIncognito = preferences.getBoolean("incognito", false)

        lifecycleScope.launch(Dispatchers.IO) {
            if (preferences.getBoolean("incognito", false)) {
                DBManager.getInstance(applicationContext).resultDao.deleteAll()
            } else {
                IncognitoSessionManager.purgeIncognitoSession(this@MainActivity)
            }
        }

        // new users already went through the permissions page, so only the required ones are re-checked
        askPermissions(includeOptional = !preferences.getBoolean(WelcomeActivity.PREF_COMPLETED, false))

        NavbarUtil.init(this)
        lifecycleScope.launch(Dispatchers.IO) {
            com.deniscerri.ytdl.playback.LikedStore.init(this@MainActivity)
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(lyricsOverlayCallbacks, false)
        currentDestinationId = savedInstanceState?.getInt("shell_tab_id")?.takeIf { it != 0 }
            ?: resolvedStartTabId()
        updateShellTabs()
        onBackPressedDispatcher.addCallback(this, backToStartCallback)

        // Own a single persistent Fragment host directly on MainActivity so Compose recomposition
        // or portrait <-> landscape layout switches (crossing 600dp) can NEVER orphan active tab
        // fragments inside a discarded FragmentContainerView.
        rootFragmentHost = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            val tabContainer = FragmentContainerView(this@MainActivity).apply {
                id = R.id.tab_container
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            tabContainerView = tabContainer
            addView(tabContainer)

            val subNavContainer = FragmentContainerView(this@MainActivity).apply {
                id = R.id.frame_layout
                visibility = View.GONE
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            navContainerView = subNavContainer
            addView(subNavContainer)

            tabContainer.doOnAttach {
                if (isDestroyed || isFinishing) return@doOnAttach
                if (!initialShellTabSynced) {
                    initialShellTabSynced = true
                    syncRestoredShellTabs(savedInstanceState)
                } else {
                    tabContainer.post { ensureActiveShellTabVisible() }
                }
            }

            subNavContainer.doOnAttach {
                subNavContainer.post {
                    if (isDestroyed || isFinishing) return@post
                    ensureNavHostInitialized(savedInstanceState)
                }
            }
        }

        setContent {
            YtdlnisTheme {
                val controller = rememberMainNavDockController()
                dockController = controller
                shellDockScrollConnection = controller.nestedScrollConnection

                MainShellScreen(
                    tabs = shellNavTabs,
                    selectedTabId = currentDestinationId,
                    onSelectTab = { id -> onSelectTab(id) },
                    onReselectTab = { id -> onReselectTab(id) },
                    isIncognito = isIncognito,
                    showBottomBar = showBottomBar,
                    miniPlayerAllowed = miniPlayerAllowed,
                    onIncognitoDisabled = {
                        handleIncognitoExited()
                        Snackbar.make(window.decorView, R.string.incognito_session_cleared, Snackbar.LENGTH_SHORT).show()
                    },
                    onOpenPlayer = { openInAppAudioPlayer() },
                    isPlayerExpanded = isAudioPlayerExpanded,
                    onClosePlayer = { closeInAppAudioPlayer() },
                    onOpenLyrics = { openInAppLyricsSheet() },
                    isLyricsOpen = isLyricsSheetOpen,
                    onCloseLyrics = { closeInAppLyricsSheet() },
                    onOpenLyricsSettings = { doc -> openInAppLyricsSettings(doc) },
                    playerAnimationsActive = !isLyricsSheetOpen,
                    lyricsAnimationsActive = !isLyricsSettingsOpen,
                    dockController = controller,
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = {
                            (rootFragmentHost.parent as? ViewGroup)?.removeView(rootFragmentHost)
                            rootFragmentHost
                        },
                    )
                }
            }
        }

        installLauncher = ApkInstallUtil.registerInstallLauncher(this)

        // Defer non-critical startup work (PlaybackService/ExoPlayer bind, badge observer,
        // cookies file refresh, update checks, and PoToken server) until after Frame 1 paints.
        window.decorView.post {
            if (isDestroyed || isFinishing) return@post
            PlaybackController.init(this)
            lifecycleScope.launch {
                downloadViewModel.activePausedDownloadsCount.collectLatest { count ->
                    activeDownloadCount = count
                    updateShellTabs()
                }
            }
            cookieViewModel.updateCookiesFile()
            lifecycleScope.launch(Dispatchers.IO) {
                val useBgUtilPoTokenServer = preferences.getBoolean("use_bgutils_potoken_generator", false)
                val bgUtilsMethod = preferences.getString("bgutils_potoken_method", "server")
                val requiresServer = useBgUtilPoTokenServer && bgUtilsMethod == "server"
                if (requiresServer) {
                    BgUtilsPoTokenGeneratorUtil.acquireServer(this@MainActivity)
                }
            }
            callAutoUpdates(firstRun = intent.getBooleanExtra(WelcomeActivity.EXTRA_FROM_WELCOME, false))
        }

        handleIntents(intent)
    }

    private fun ensureNavHostInitialized(savedInstanceState: Bundle?) {
        if (isDestroyed || isFinishing || navHostInitializing) return
        if (::navController.isInitialized && runCatching { navController.graph }.getOrNull() != null) return
        if (!::navContainerView.isInitialized || !navContainerView.isAttachedToWindow) return
        navHostInitializing = true
        try {
            val existing = (supportFragmentManager.findFragmentById(R.id.frame_layout) as? NavHostFragment)
                ?.takeIf { it.view?.parent === navContainerView }
            val host = existing ?: try {
                NavHostFragment.create(0).also { fragment ->
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.frame_layout, fragment)
                        .setPrimaryNavigationFragment(fragment)
                        .commitNowAllowingStateLoss()
                }
            } catch (_: IllegalStateException) {
                // FragmentManager is mid-transaction; retry cleanly on the next looper tick.
                navContainerView.post {
                    if (!isDestroyed && !isFinishing) {
                        ensureNavHostInitialized(savedInstanceState)
                    }
                }
                return
            }
            navHostFragment = host
            navController = host.navController
            if (runCatching { navController.graph }.getOrNull() == null) {
                initNavController(savedInstanceState)
            }
        } finally {
            navHostInitializing = false
        }
    }

    private fun resolvedStartTabId(): Int {
        val id = NavbarUtil.getStartFragmentId(this)
        return if (id == R.id.terminalActivity) R.id.homeFragment else id
    }

    private fun createShellTabFragment(tabId: Int, args: Bundle? = null): Fragment? {
        val fragment: Fragment = when (tabId) {
            R.id.homeFragment -> HomeFragment()
            R.id.historyFragment -> HistoryFragment()
            R.id.downloadQueueMainFragment -> DownloadQueueMainFragment()
            R.id.playFragment -> PlayFragment()
            R.id.moreFragment -> MoreFragment()
            else -> return null
        }
        if (args != null) {
            fragment.arguments = args
        }
        return fragment
    }

    private fun initNavController(savedInstanceState: Bundle?) {
        if (runCatching { navController.graph }.getOrNull() == null) {
            val graph = navController.navInflater.inflate(R.navigation.nav_graph)
            graph.setStartDestination(R.id.shellTabPlaceholderFragment)
            navController.graph = graph
        }

        if (::tabContainerView.isInitialized) {
            Navigation.setViewNavController(tabContainerView, navController)
            supportFragmentManager.fragments
                .filter { it.tag?.startsWith("tab_") == true }
                .forEach { frag -> frag.view?.let { Navigation.setViewNavController(it, navController) } }
        }
        if (!initialShellTabSynced) {
            initialShellTabSynced = true
            syncRestoredShellTabs(savedInstanceState)
        }

        navController.addOnDestinationChangedListener { _, destination, _ ->
            Handler(Looper.getMainLooper()).post {
                if (isDestroyed || isFinishing) return@post
                if (destination is FloatingWindow) return@post
                val current = navController.currentDestination ?: destination
                if (current is FloatingWindow) return@post
                val subScreenActive = current.id != R.id.shellTabPlaceholderFragment &&
                    current.id != navController.graph.id
                inSubScreen = subScreenActive
                if (::navContainerView.isInitialized && ::tabContainerView.isInitialized) {
                    navContainerView.visibility = if (subScreenActive) View.VISIBLE else View.GONE
                    tabContainerView.visibility = if (subScreenActive) View.GONE else View.VISIBLE
                }
                miniPlayerAllowed = !subScreenActive
                if (subScreenActive) {
                    hideBottomNavigation()
                } else {
                    showBottomNavigation()
                    ensureActiveShellTabVisible()
                }
                updateBackToStartEnabled()
            }
        }

        pendingIntent?.let {
            val pending = it
            pendingIntent = null
            handleIntents(pending)
        }
    }

    private fun isFragmentHealthyInTabContainer(frag: Fragment?): Boolean {
        if (frag == null || !frag.isAdded || frag.isDetached || frag.isRemoving) return false
        val v = frag.view ?: return false
        return ::tabContainerView.isInitialized && v.parent === tabContainerView
    }

    private fun resetTabViewVisuals(frag: Fragment?) {
        frag?.view?.let { v ->
            v.clearAnimation()
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationX = 0f
            v.translationY = 0f
            v.visibility = View.VISIBLE
        }
    }

    private fun ensureActiveShellTabVisible() {
        if (isDestroyed || isFinishing || inSubScreen || !::tabContainerView.isInitialized) return
        if (!tabContainerView.isAttachedToWindow) return
        tabContainerView.visibility = View.VISIBLE
        if (::navContainerView.isInitialized) {
            navContainerView.visibility = View.GONE
        }
        val activeId = currentDestinationId.takeIf { it != 0 } ?: resolvedStartTabId()
        val activeTag = "tab_$activeId"
        if (pendingTabAddTag == activeTag) return
        val activeFrag = supportFragmentManager.findFragmentByTag(activeTag)
        if (!isFragmentHealthyInTabContainer(activeFrag) || activeFrag?.isHidden == true) {
            openShellTabWithArgs(activeId, args = null)
        } else {
            resetTabViewVisuals(activeFrag)
        }
    }

    private fun syncRestoredShellTabs(savedInstanceState: Bundle?) {
        val targetTabId = savedInstanceState?.getInt("shell_tab_id")?.takeIf { it != 0 }
            ?: currentDestinationId.takeIf { it != 0 }
            ?: resolvedStartTabId()
        currentDestinationId = targetTabId

        if (::tabContainerView.isInitialized && !inSubScreen) {
            tabContainerView.visibility = View.VISIBLE
        }
        if (::navContainerView.isInitialized && !inSubScreen) {
            navContainerView.visibility = View.GONE
        }

        val existingTabs = supportFragmentManager.fragments.filter { it.tag?.startsWith("tab_") == true }
        val activeTag = "tab_$targetTabId"
        pendingTabAddTag = activeTag
        supportFragmentManager.commit(allowStateLoss = true) {
            setReorderingAllowed(true)
            var foundHealthyTarget = false
            existingTabs.forEach { frag ->
                val healthy = isFragmentHealthyInTabContainer(frag)
                if (!healthy) {
                    // Restored fragment was orphaned from a destroyed/pre-layout container — drop it cleanly.
                    remove(frag)
                } else {
                    if (::navController.isInitialized) {
                        frag.view?.let { Navigation.setViewNavController(it, navController) }
                    }
                    if (frag.tag == activeTag) {
                        show(frag)
                        setMaxLifecycle(frag, Lifecycle.State.RESUMED)
                        foundHealthyTarget = true
                    } else {
                        hide(frag)
                        setMaxLifecycle(frag, Lifecycle.State.STARTED)
                    }
                }
            }
            if (!foundHealthyTarget) {
                createShellTabFragment(targetTabId)?.let { fresh ->
                    add(R.id.tab_container, fresh, activeTag)
                    setMaxLifecycle(fresh, Lifecycle.State.RESUMED)
                }
            }
            runOnCommit {
                if (pendingTabAddTag == activeTag) pendingTabAddTag = null
                resetTabViewVisuals(supportFragmentManager.findFragmentByTag(activeTag))
            }
        }
        updateBackToStartEnabled()
    }

    private fun updateBackToStartEnabled() {
        backToStartCallback.isEnabled = !inSubScreen && currentDestinationId != resolvedStartTabId()
    }

    private fun updateShellTabs() {
        val baseTabs = NavbarUtil.getShellNavTabs(this)
        val showingDownloadQueue = baseTabs.any { it.id == R.id.downloadQueueMainFragment }
        val badgeTargetId = if (showingDownloadQueue) R.id.downloadQueueMainFragment else R.id.historyFragment
        shellNavTabs = baseTabs.map { tab ->
            if (tab.id == badgeTargetId) {
                tab.copy(badgeCount = activeDownloadCount)
            } else {
                tab
            }
        }
    }

    private fun onSelectTab(tabId: Int) {
        openShellTabWithArgs(tabId, args = null)
    }

    private fun openShellTabWithArgs(tabId: Int, args: Bundle?) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        try {
            if (tabId == R.id.terminalActivity) {
                startActivity(Intent(this, TerminalActivity::class.java))
                return
            }
            dockController?.showImmediately()
            inSubScreen = false
            if (::navContainerView.isInitialized && ::tabContainerView.isInitialized) {
                navContainerView.visibility = View.GONE
                tabContainerView.visibility = View.VISIBLE
            }
            miniPlayerAllowed = true
            showBottomBar = true

            if (::navController.isInitialized &&
                navController.currentDestination?.id != R.id.shellTabPlaceholderFragment
            ) {
                navController.popBackStack(R.id.shellTabPlaceholderFragment, false)
            }
            val oldId = currentDestinationId
            val targetTag = "tab_$tabId"
            val existingTarget = supportFragmentManager.findFragmentByTag(targetTag)
            val targetHealthy = args == null && isFragmentHealthyInTabContainer(existingTarget)

            if (oldId == tabId && targetHealthy && existingTarget?.isHidden == false) {
                resetTabViewVisuals(existingTarget)
                updateBackToStartEnabled()
                return
            }

            pendingTabAddTag = targetTag
            val allTabFragments = supportFragmentManager.fragments.filter { it.tag?.startsWith("tab_") == true }
            supportFragmentManager.commit(allowStateLoss = true) {
                setReorderingAllowed(true)
                // Hide every other live tab fragment (and remove any orphaned ones) so no stale
                // tab view can block touches or remain half-faded after rapid switches.
                allTabFragments.forEach { frag ->
                    if (frag.tag == targetTag) return@forEach
                    if (!isFragmentHealthyInTabContainer(frag)) {
                        remove(frag)
                    } else {
                        hide(frag)
                        setMaxLifecycle(frag, Lifecycle.State.STARTED)
                    }
                }
                if (targetHealthy && existingTarget != null) {
                    show(existingTarget)
                    setMaxLifecycle(existingTarget, Lifecycle.State.RESUMED)
                } else {
                    if (existingTarget != null) {
                        remove(existingTarget)
                    }
                    createShellTabFragment(tabId, args)?.let { fresh ->
                        add(R.id.tab_container, fresh, targetTag)
                        setMaxLifecycle(fresh, Lifecycle.State.RESUMED)
                    }
                }
                runOnCommit {
                    if (pendingTabAddTag == targetTag) pendingTabAddTag = null
                    val live = supportFragmentManager.findFragmentByTag(targetTag)
                    if (::navController.isInitialized) {
                        live?.view?.let { Navigation.setViewNavController(it, navController) }
                    }
                    resetTabViewVisuals(live)
                }
            }
            currentDestinationId = tabId
            if (tabId == R.id.historyFragment) {
                com.deniscerri.ytdl.ui.compose.downloads.invalidateHistoryFilePresenceCache()
            }
            updateBackToStartEnabled()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch tab $tabId", e)
        }
    }

    private fun onReselectTab(tabId: Int) {
        ensureActiveShellTabVisible()
        if (!::navController.isInitialized) return
        dockController?.showImmediately()
        val tabFrag = supportFragmentManager.findFragmentByTag("tab_$tabId")
        when (tabId) {
            R.id.homeFragment -> {
                kotlin.runCatching {
                    (tabFrag as? HomeFragment)?.scrollToTop()
                }
            }
            R.id.historyFragment -> {
                val showingDownloadQueue = shellNavTabs.any { it.id == R.id.downloadQueueMainFragment }
                if (!showingDownloadQueue) {
                    findShellNavController()?.navigate(R.id.downloadQueueMainFragment)
                } else {
                    kotlin.runCatching {
                        (tabFrag as? HistoryFragment)?.openSearchView()
                    }
                }
            }
            R.id.downloadQueueMainFragment -> {
                kotlin.runCatching {
                    (tabFrag as? DownloadQueueMainFragment)?.scrollToActive()
                }
            }
            R.id.moreFragment -> {
                val intent = Intent(context, SettingsActivity::class.java)
                startActivity(intent)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("shell_tab_id", currentDestinationId)
        if (::navController.isInitialized) {
            outState.putBundle("nav_state", navController.saveState())
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        val restoredTab = savedInstanceState.getInt("shell_tab_id", 0)
        if (restoredTab != 0) {
            currentDestinationId = restoredTab
        }
        if (::navController.isInitialized) {
            navController.restoreState(savedInstanceState.getBundle("nav_state"))
        }
    }

    fun hideBottomNavigation() {
        showBottomBar = false
    }

    fun showBottomNavigation() {
        showBottomBar = true
        dockController?.showImmediately()
    }

    fun showBottomBarDock() {
        showBottomBar = true
        dockController?.showImmediately()
    }

    private fun handleIncognitoExited() {
        isIncognito = false
        applyIncognitoWindowSecurity()
        com.deniscerri.ytdl.playback.PlaybackController.clearForIncognitoExit()
        com.deniscerri.ytdl.ui.compose.components.DownloadPreviewMemoryCache.clear()
        if (resultViewModelLazy.isInitialized()) {
            resultViewModel.purgeForIncognitoExit()
        }
        (supportFragmentManager.findFragmentByTag("tab_${R.id.homeFragment}") as? HomeFragment)
            ?.clearForIncognitoExit()
        lifecycleScope.launch(Dispatchers.IO) {
            com.deniscerri.ytdl.util.IncognitoSessionManager.purgeIncognitoSession(applicationContext)
        }
    }

    fun disableBottomNavigation() {}

    fun enableBottomNavigation() {}

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) {
            com.deniscerri.ytdl.core.SessionOrchestrator.runStartupCookieCheck(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        val wasIncognito = isIncognito
        val nowIncognito = preferences.getBoolean("incognito", false)
        if (wasIncognito && !nowIncognito) {
            handleIncognitoExited()
        } else {
            isIncognito = nowIncognito
        }
        updateShellTabs()
        if (!inSubScreen) {
            showBottomNavigation()
            miniPlayerAllowed = true
            if (::tabContainerView.isInitialized) {
                tabContainerView.visibility = View.VISIBLE
                if (::navContainerView.isInitialized) {
                    navContainerView.visibility = View.GONE
                }
                tabContainerView.post { ensureActiveShellTabVisible() }
            }
        }
        updateBackToStartEnabled()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntents(intent)
    }

    private fun handleIntents(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(EXTRA_OPEN_AUDIO_PLAYER, false)) {
            intent.removeExtra(EXTRA_OPEN_AUDIO_PLAYER)
            openInAppAudioPlayer()
            return
        }
        if (!::navController.isInitialized) {
            pendingIntent = intent
            return
        }
        val action = intent.action
        val type = intent.type
        if (Intent.ACTION_SEND == action && type != null) {
            Log.e(TAG, action)
            try {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)

                var downloadType = DownloadType.valueOf(preferences.getString("preferred_download_type", "video")!!)
                if (preferences.getBoolean("quick_download", false) || downloadType == DownloadType.command) {
                    val docFile = DocumentFile.fromSingleUri(this, uri!!)
                    if (docFile?.exists() == true){
                        val bundle = Bundle()
                        val path = docFile.getAbsolutePath(this)
                        if (downloadType == DownloadType.auto) {
                            downloadType = downloadViewModel.getDownloadType(null, path)
                        }

                        downloadCardViewModel.setResultItem(downloadViewModel.createEmptyResultItem(path))
                        downloadCardViewModel.setDownloadItem(null)
                        bundle.putSerializable("type", downloadType)
                        navController.navigate(R.id.downloadBottomSheetDialog, bundle)
                        return
                    }
                }

                val `is` = contentResolver.openInputStream(uri!!)
                val textBuilder = StringBuilder()
                val reader: Reader = BufferedReader(
                    InputStreamReader(
                        `is`, Charset.forName(
                            StandardCharsets.UTF_8.name()
                        )
                    )
                )
                var c: Int
                while (reader.read().also { c = it } != -1) {
                    textBuilder.append(c.toChar())
                }
                val bundle = Bundle()
                bundle.putString("url", textBuilder.toString())
                openShellTabWithArgs(R.id.homeFragment, bundle)
            } catch (e: Exception) {
                Toast.makeText(context, "Couldn't read file", Toast.LENGTH_LONG).show()
                e.printStackTrace()
            }
        } else if (action == Intent.ACTION_VIEW) {
            when (intent.getStringExtra("destination")) {
                "Downloads" -> {
                    if (NavbarUtil.isNavItemVisible(this, R.id.historyFragment)) {
                        openShellTabWithArgs(R.id.historyFragment, null)
                    } else {
                        navController.navigate(R.id.historyFragment)
                    }
                }
                "Queue" -> {
                    val bundle = Bundle()
                    intent.getStringExtra("tab")?.apply {
                        bundle.putString("tab", this)
                    }
                    intent.getLongExtra("reconfigure", 0L).apply {
                        if (this != 0L) {
                            bundle.putLong("reconfigure", this)
                        }
                    }
                    if (NavbarUtil.isNavItemVisible(this, R.id.downloadQueueMainFragment)) {
                        openShellTabWithArgs(R.id.downloadQueueMainFragment, bundle)
                    } else {
                        navController.navigate(R.id.downloadQueueMainFragment, bundle)
                    }
                }
                "Search" -> {
                    val bundle = Bundle()
                    bundle.putBoolean("search", true)
                    openShellTabWithArgs(R.id.homeFragment, bundle)
                }
            }
        }
    }

    private fun callAutoUpdates(firstRun: Boolean = false) {
        resultViewModel.checkForUpdates { //on app update found
            if (preferences.getBoolean("automatic_backup", false)) {
                settingsViewModel.backup()
            }
        }
        if (preferences.getBoolean("auto_update_ytdlp", false)) {
            CoroutineScope(SupervisorJob()).launch {
                try {
                    val hasActiveQueuedDownloads = DBManager.getInstance(this@MainActivity).downloadDao.getDownloadsCountByStatus(listOf("Active", "Queued")) > 0
                    if (hasActiveQueuedDownloads) return@launch

                    if (firstRun) {
                        Snackbar.make(window.decorView, context.getString(R.string.ytdl_updating_started), Snackbar.LENGTH_LONG).show()
                    }

                    val updateRes = withContext(Dispatchers.IO) {
                        UpdateUtil(this@MainActivity).updateYTDL()
                    }

                    if (updateRes.status == UpdateUtil.YTDLPUpdateStatus.DONE) {
                        val version = RuntimeManager.getInstance().version(context)
                        val message = this@MainActivity.getString(R.string.ytld_update_success) + " [${version}]"
                        Snackbar.make(window.decorView, message, Snackbar.LENGTH_LONG).show()
                    }
                } catch (err: Exception) {}
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        const val EXTRA_OPEN_AUDIO_PLAYER = "open_audio_player"
    }
}
