package com.deniscerri.ytdl.ui.more.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.deniscerri.ytdl.database.models.SearchSettingsItem
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.search.HybridSearchCoordinator
import com.deniscerri.ytdl.search.SemanticSearchEngine
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.ui.compose.settings.SettingsHostScreen
import com.deniscerri.ytdl.ui.compose.settings.SettingsRoute
import com.deniscerri.ytdl.ui.compose.settings.SettingsRouteContent
import com.deniscerri.ytdl.ui.compose.theme.ThemeRevealHost
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.ApkInstallUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SettingsActivity : BaseActivity() {
    var context: Context? = null
    private lateinit var settingViewModel: SettingsViewModel
    private lateinit var installLauncher: ActivityResultLauncher<Intent>

    private val routeStack = mutableStateListOf(SettingsRoute.MAIN)

    var topBarTitle by mutableStateOf("")
    var isSearchAllowed by mutableStateOf(true)
    var isSearchActive by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var searchResults by mutableStateOf<List<SearchSettingsItem>>(emptyList())

    fun refreshUI() {
        settingViewModel.indexSearchSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        context = baseContext
        settingViewModel = ViewModelProvider(this)[SettingsViewModel::class.java]
        installLauncher = ApkInstallUtil.registerInstallLauncher(this)

        val restored = savedInstanceState?.getStringArrayList(KEY_ROUTE_STACK)
            ?.mapNotNull { name -> runCatching { SettingsRoute.valueOf(name) }.getOrNull() }
        if (!restored.isNullOrEmpty()) {
            routeStack.clear()
            routeStack.addAll(restored)
        } else {
            val initialRouteName = intent.getStringExtra(EXTRA_INITIAL_ROUTE)
            val initialRoute = initialRouteName?.let { name ->
                runCatching { SettingsRoute.valueOf(name) }.getOrNull()
            }
            if (initialRoute != null && initialRoute != SettingsRoute.MAIN) {
                routeStack.clear()
                routeStack.add(initialRoute)
                intent.removeExtra(EXTRA_INITIAL_ROUTE)
            }
        }

        onBackPressedDispatcher.addCallback(this) {
            when {
                isSearchActive -> closeSearchView()
                routeStack.size > 1 -> routeStack.removeAt(routeStack.lastIndex)
                else -> finishAndRemoveTask()
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            SemanticSearchEngine.ensureLoaded(applicationContext)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingViewModel.settingsFlow.collectLatest { res ->
                    val items = res.first
                    val query = res.second
                    if (query.isBlank()) {
                        searchResults = emptyList()
                        return@collectLatest
                    }
                    delay(100L)
                    // Strictly scoped to SettingsIndex items only
                    searchResults = HybridSearchCoordinator.searchSettings(
                        context = this@SettingsActivity,
                        allItems = items,
                        rawQuery = query,
                    )
                }
            }
        }

        val savedSearch = intent.getStringExtra("search_query")
        if (!savedSearch.isNullOrBlank()) {
            isSearchActive = true
            searchQuery = savedSearch
            intent.removeExtra("search_query")
            settingViewModel.setSearchQuery(savedSearch)
        }

        ApkInstallUtil.registerShizukuPermissionListener()

        setContent {
            YtdlnisTheme {
                ThemeRevealHost {
                    val currentRoute = routeStack.lastOrNull() ?: SettingsRoute.MAIN
                    SettingsHostScreen(
                        title = getString(currentRoute.titleRes),
                        isSearchAllowed = isSearchAllowed,
                        isSearchActive = isSearchActive,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        onSearchActiveChange = { active ->
                            isSearchActive = active
                            if (!active) {
                                searchQuery = ""
                                settingViewModel.setSearchQuery("")
                            }
                        },
                        onSearchQueryChange = { query ->
                            searchQuery = query
                            settingViewModel.setSearchQuery(query)
                        },
                        onSearchResultClick = { item ->
                            val target = SettingsRoute.fromDestinationId(item.destinationId)
                            closeSearchView()
                            navigateTo(target)
                        },
                        onBackClick = {
                            onBackPressedDispatcher.onBackPressed()
                        },
                    ) {
                        SettingsRouteContent(
                            currentRoute = currentRoute,
                            installLauncher = installLauncher,
                            onNavigate = { target -> navigateTo(target) },
                            onOpenSearch = { openSearch() },
                        )
                    }
                }
            }
        }
    }

    private fun navigateTo(target: SettingsRoute) {
        if (target == SettingsRoute.MAIN) {
            if (routeStack.size > 1) {
                routeStack.removeRange(1, routeStack.size)
            }
            return
        }
        if (routeStack.lastOrNull() != target) {
            routeStack.add(target)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(KEY_ROUTE_STACK, ArrayList(routeStack.map { it.name }))
    }

    override fun onDestroy() {
        super.onDestroy()
        ApkInstallUtil.unregisterShizukuPermissionListener()
    }

    override fun onResume() {
        refreshUI()
        super.onResume()
    }

    fun openSearch() {
        isSearchActive = true
    }

    fun closeSearchView() {
        isSearchActive = false
        searchQuery = ""
        settingViewModel.setSearchQuery("")
    }

    fun changeTopAppbarTitle(text: String, hideSearch: Boolean = false) {
        topBarTitle = text
        isSearchAllowed = !hideSearch
    }

    companion object {
        private const val KEY_ROUTE_STACK = "settings_route_stack"
        const val EXTRA_INITIAL_ROUTE = "initial_route"
    }
}
