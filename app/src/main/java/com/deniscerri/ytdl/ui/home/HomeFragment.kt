package com.deniscerri.ytdl.ui.home

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Context.CLIPBOARD_SERVICE
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Patterns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.SearchSuggestionItem
import com.deniscerri.ytdl.database.models.SearchSuggestionType
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.ui.compose.home.HomeScreen
import com.deniscerri.ytdl.ui.compose.home.HomeUiState
import com.deniscerri.ytdl.ui.compose.home.ProviderOption
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.util.Extensions.isURL
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * HomeFragment hosting the Jetpack Compose [HomeScreen] (Phase 4).
 */
class HomeFragment : ComposeFragment(), UpdatesDialog.Listener {

    private lateinit var mainActivity: MainActivity
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var historyViewModel: HistoryViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel
    private var sharedPreferences: SharedPreferences? = null
    private var notificationUtil: NotificationUtil? = null

    private var uiState by mutableStateOf(HomeUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mainActivity = activity as MainActivity
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        notificationUtil = NotificationUtil(requireContext())

        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        historyViewModel = ViewModelProvider(this)[HistoryViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        resultViewModel = ViewModelProvider(requireActivity())[ResultViewModel::class.java]

        initProviders()
        initObservers()
        handleArguments()
    }

    override fun onResume() {
        super.onResume()
        checkClipboard()
    }

    private fun initProviders() {
        val providers = resources.getStringArray(R.array.search_engines)
        val providersValues = resources.getStringArray(R.array.search_engines_values)
        val providerOptions = providers.indices.map { ProviderOption(providers[it], providersValues[it]) }
        val currentProvider = sharedPreferences?.getString("search_engine", "ytsearch") ?: "ytsearch"
        uiState = uiState.copy(
            providers = providerOptions,
            selectedProvider = currentProvider,
        )
    }

    private fun initObservers() {
        // Collect DB results directly into state
        lifecycleScope.launch {
            resultViewModel.dao.getResultsFlow().collectLatest { results ->
                uiState = uiState.copy(results = results)
            }
        }

        // Collect total count
        lifecycleScope.launch {
            resultViewModel.totalCount.collectLatest { count ->
                val first = resultViewModel.firstResult.value
                val showDownloadAll = count > 1 && !first?.playlistTitle.isNullOrEmpty()
                uiState = uiState.copy(
                    totalCount = count,
                    showDownloadAllFab = showDownloadAll,
                )
            }
        }

        // Collect first result for playlist title
        lifecycleScope.launch {
            resultViewModel.firstResult.collectLatest { first ->
                val count = resultViewModel.totalCount.value
                val showDownloadAll = count > 1 && !first?.playlistTitle.isNullOrEmpty()
                uiState = uiState.copy(showDownloadAllFab = showDownloadAll)
            }
        }

        // Collect playlist categories
        lifecycleScope.launch {
            resultViewModel.playlistResults.collectLatest { playlists ->
                val filtered = playlists.filter { it != "YTDLNIS_SEARCH" }
                uiState = uiState.copy(playlistFilters = filtered)
            }
        }

        // Collect loading / processing state
        lifecycleScope.launch {
            resultViewModel.uiState.collectLatest { resUi ->
                uiState = uiState.copy(isLoading = resUi.processing)
            }
        }

        // Collect failed queries
        lifecycleScope.launch {
            resultViewModel.failedQueries.collectLatest { failed ->
                uiState = uiState.copy(failedQueries = failed)
            }
        }

        // Collect available updates
        lifecycleScope.launch {
            resultViewModel.availableUpdates.collectLatest { updates ->
                uiState = uiState.copy(availableUpdates = updates)
            }
        }
    }

    private fun handleArguments() {
        arguments?.getString("url")?.let { url ->
            arguments?.remove("url")
            val queries = url.split("\n").filter { it.isURL() }.toMutableList()
            if (queries.isNotEmpty()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    resultViewModel.deleteAll()
                    resultViewModel.parseQueries(queries) {}
                }
            }
        }

        if (arguments?.getBoolean("showDownloadsWithUpdatedFormats") == true) {
            notificationUtil?.cancelDownloadNotification(NotificationUtil.FORMAT_UPDATING_FINISHED_NOTIFICATION_ID)
            arguments?.remove("showDownloadsWithUpdatedFormats")
            CoroutineScope(Dispatchers.IO).launch {
                val ids = arguments?.getLongArray("downloadIds") ?: return@launch
                downloadViewModel.turnDownloadItemsToProcessingDownloads(ids.toList(), deleteExisting = true)
                withContext(Dispatchers.Main) {
                    findNavController().navigate(R.id.downloadMultipleBottomSheetDialog2)
                }
            }
        }
    }

    private fun checkClipboard() {
        val clipboard = requireContext().getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip?.getItemAt(0)?.text?.toString()
        if (!clip.isNullOrBlank() && (Patterns.WEB_URL.matcher(clip).matches() || clip.isURL())) {
            uiState = uiState.copy(copiedUrl = clip)
        } else {
            uiState = uiState.copy(copiedUrl = null)
        }
    }

    private fun looksLikeStealthPin(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("*") || trimmed.startsWith("#")) return true
        return trimmed.all { it.isDigit() || it == '*' || it == '#' }
    }

    private fun looksLikeUrlQuery(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        return trimmed.contains("://") ||
            trimmed.isURL() ||
            Patterns.WEB_URL.matcher(trimmed).matches()
    }

    private fun updateSearchSuggestions(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            uiState = uiState.copy(suggestions = emptyList())
            return
        }

        val isIncognito = sharedPreferences?.getBoolean("incognito", false) == true
        val allowNetworkSuggestions =
            sharedPreferences?.getBoolean("search_suggestions", false) == true &&
                !isIncognito &&
                !looksLikeStealthPin(trimmed) &&
                !looksLikeUrlQuery(trimmed)

        lifecycleScope.launch(Dispatchers.IO) {
            val suggestions = mutableListOf<SearchSuggestionItem>()

            // History (never surface history suggestions while typing a Stealth PIN)
            if (!looksLikeStealthPin(trimmed)) {
                val history = resultViewModel.getSearchHistory()
                    .filter { it.query.contains(query, ignoreCase = true) }
                    .map { SearchSuggestionItem(it.query, SearchSuggestionType.HISTORY) }
                suggestions.addAll(history)
            }

            // Network Suggestions (strictly opt-in, never in incognito, never for URLs or Stealth PINs)
            if (allowNetworkSuggestions) {
                val network = resultViewModel.getSearchSuggestions(query)
                    .map { SearchSuggestionItem(it, SearchSuggestionType.SUGGESTION) }
                suggestions.addAll(network)
            }

            withContext(Dispatchers.Main) {
                uiState = uiState.copy(suggestions = suggestions)
            }
        }
    }

    private fun startSearch(query: String) {
        val trimmed = query.trim()
        val pinLike = looksLikeStealthPin(trimmed)
        uiState = uiState.copy(
            searchQuery = if (pinLike) "" else query,
            isSearchActive = false,
            copiedUrl = if (trimmed.isNotEmpty() && trimmed == uiState.copiedUrl?.trim()) null else uiState.copiedUrl,
        )
        if (query.isBlank()) return

        // Stealth Vault Trigger (runs slow Argon2id/PBKDF2 PIN check off the main thread)
        lifecycleScope.launch(Dispatchers.IO) {
            val appCtx = context?.applicationContext ?: return@launch
            val stealthResult = com.deniscerri.ytdl.vault.VaultRepository.checkStealthTrigger(appCtx, query)
            if (stealthResult == com.deniscerri.ytdl.vault.VaultRepository.StealthCheckResult.MATCHED) {
                withContext(Dispatchers.Main) {
                    if (isAdded) {
                        uiState = uiState.copy(searchQuery = "")
                        startActivity(com.deniscerri.ytdl.vault.ui.VaultActivity.createIntent(requireContext()))
                    }
                }
                return@launch
            }
            // Never leak a throttled or mistyped Stealth PIN to YouTube or searchHistory (VA-H05).
            if (stealthResult == com.deniscerri.ytdl.vault.VaultRepository.StealthCheckResult.THROTTLED ||
                (pinLike && com.deniscerri.ytdl.vault.VaultRepository.isStealthEnabled(appCtx))
            ) {
                resultViewModel.deleteAll()
                return@launch
            }

            if (sharedPreferences?.getBoolean("incognito", false) != true && !pinLike) {
                resultViewModel.addSearchQueryToHistory(query)
            }

            resultViewModel.deleteAll()

            val isUrl = Patterns.WEB_URL.matcher(query).matches()
            val quickDownload = sharedPreferences?.getBoolean("quick_download", false) == true
            val prefType = sharedPreferences?.getString("preferred_download_type", "video") ?: "video"

            if (quickDownload || prefType == "command") {
                if (isUrl) {
                    if (sharedPreferences?.getBoolean("download_card", true) == true) {
                        withContext(Dispatchers.Main) {
                            if (isAdded) {
                                showSingleDownloadSheet(
                                    resultItem = downloadViewModel.createEmptyResultItem(query),
                                    type = DownloadType.valueOf(prefType),
                                )
                            }
                        }
                    } else {
                        val downloadItem = downloadViewModel.createDownloadItemFromResult(
                            result = downloadViewModel.createEmptyResultItem(query),
                            givenType = DownloadType.valueOf(prefType),
                        )
                        downloadViewModel.queueDownloads(listOf(downloadItem))
                    }
                } else {
                    resultViewModel.parseQueries(listOf(query)) {}
                }
            } else {
                resultViewModel.parseQueries(listOf(query)) {}
            }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun showSingleDownloadSheet(
        resultItem: ResultItem,
        type: DownloadType,
        disableUpdateData: Boolean = false,
    ) {
        val curDestId = findNavController().currentDestination?.id
        if (findNavController().currentBackStack.value.firstOrNull { it.destination.id == R.id.downloadBottomSheetDialog } == null &&
            (curDestId == R.id.homeFragment || curDestId == R.id.shellTabPlaceholderFragment)
        ) {
            val bundle = Bundle()
            downloadCardViewModel.setResultItem(resultItem)
            downloadCardViewModel.setDownloadItem(null)
            bundle.putSerializable("type", downloadViewModel.getDownloadType(type, resultItem.url))
            if (disableUpdateData) {
                bundle.putBoolean("disableUpdateData", true)
            }
            findNavController().navigate(R.id.downloadBottomSheetDialog, bundle)
        }
    }

    private fun quickDownload(item: ResultItem, type: DownloadType) {
        lifecycleScope.launch(Dispatchers.IO) {
            val downloadItem = downloadViewModel.createDownloadItemFromResult(
                result = item,
                givenType = downloadViewModel.getDownloadType(type, item.url),
            )
            downloadViewModel.queueDownloads(listOf(downloadItem))
        }
    }

    @Composable
    override fun Content() {
        HomeScreen(
            state = uiState,
            onSearchQueryChange = { query ->
                val copied = uiState.copiedUrl?.trim()
                val pasted = !copied.isNullOrBlank() && (query.trim() == copied || query.contains(copied))
                uiState = uiState.copy(
                    searchQuery = query,
                    copiedUrl = if (pasted) null else uiState.copiedUrl,
                )
                updateSearchSuggestions(query)
            },
            onSearch = { query ->
                startSearch(query)
            },
            onSearchActiveChange = { active ->
                uiState = uiState.copy(isSearchActive = active)
                if (active) {
                    updateSearchSuggestions(uiState.searchQuery)
                }
            },
            onProviderSelected = { provider ->
                sharedPreferences?.edit()?.putString("search_engine", provider)?.apply()
                uiState = uiState.copy(selectedProvider = provider)
            },
            onPlaylistFilterSelected = { filter ->
                resultViewModel.setPlaylistFilter(filter)
                uiState = uiState.copy(selectedPlaylistFilter = filter)
            },
            onSuggestionClick = { text ->
                startSearch(text)
            },
            onDeleteHistoryItem = { text ->
                resultViewModel.removeSearchQueryFromHistory(text)
                updateSearchSuggestions(uiState.searchQuery)
            },
            onConfirmDeleteSelected = {
                val selected = uiState.selectedItemIds.toList()
                resultViewModel.deleteSelected(selected)
                uiState = uiState.copy(
                    isSelectionMode = false,
                    selectedItemIds = emptySet(),
                )
            },
            onDeleteAllFailed = {
                resultViewModel.clearFailedQueries()
            },
            onRetryAllFailed = {
                val queries = resultViewModel.failedQueries.value.map { it.query }
                queries.forEach { resultViewModel.removeFailedQuery(it) }
                resultViewModel.retryFailedQueries(queries)
            },
            onRetryFailedItem = { item ->
                resultViewModel.removeFailedQuery(item.query)
                resultViewModel.retryFailedQueries(listOf(item.query))
            },
            onDownloadAnywayFailed = { item ->
                resultViewModel.removeFailedQuery(item.query)
                onDownloadAnyway(item.query)
            },
            onOpenCookies = {
                runCatching { findNavController().navigate(R.id.cookiesFragment) }
            },
            onUpdateSelected = { update ->
                onUpdateSelected(update)
            },
            onDismissUpdate = { update ->
                resultViewModel.dismissUpdate(update)
            },
            onDismissAllUpdates = {
                resultViewModel.dismissAllUpdates()
            },
            onItemClick = { item ->
                if (uiState.isSelectionMode) {
                    val updated = if (uiState.selectedItemIds.contains(item.id)) {
                        uiState.selectedItemIds - item.id
                    } else {
                        uiState.selectedItemIds + item.id
                    }
                    uiState = uiState.copy(
                        selectedItemIds = updated,
                        isSelectionMode = updated.isNotEmpty(),
                    )
                } else {
                    val prefType = sharedPreferences?.getString("preferred_download_type", "video") ?: "video"
                    showSingleDownloadSheet(item, DownloadType.valueOf(prefType))
                }
            },
            onItemLongClick = { item ->
                uiState = uiState.copy(
                    isSelectionMode = true,
                    selectedItemIds = uiState.selectedItemIds + item.id,
                )
            },
            onAudioClick = { item ->
                if (sharedPreferences?.getBoolean("download_card", true) == true) {
                    showSingleDownloadSheet(item, DownloadType.audio)
                } else {
                    quickDownload(item, DownloadType.audio)
                }
            },
            onAudioLongClick = { item ->
                quickDownload(item, DownloadType.audio)
            },
            onVideoClick = { item ->
                if (sharedPreferences?.getBoolean("download_card", true) == true) {
                    showSingleDownloadSheet(item, DownloadType.video)
                } else {
                    quickDownload(item, DownloadType.video)
                }
            },
            onVideoLongClick = { item ->
                quickDownload(item, DownloadType.video)
            },
            onDownloadAllClick = {
                lifecycleScope.launch(Dispatchers.IO) {
                    val allIds = resultViewModel.getAllIds()
                    downloadViewModel.turnDownloadItemsToProcessingDownloads(allIds, deleteExisting = false)
                    withContext(Dispatchers.Main) {
                        findNavController().navigate(R.id.downloadMultipleBottomSheetDialog2)
                    }
                }
            },
            onDownloadSelectedClick = {
                val selected = uiState.selectedItemIds.toList()
                if (selected.isNotEmpty()) {
                    downloadViewModel.turnDownloadItemsToProcessingDownloads(selected, deleteExisting = false)
                    findNavController().navigate(R.id.downloadMultipleBottomSheetDialog2)
                }
            },
            onCopiedUrlClick = { url ->
                uiState = uiState.copy(copiedUrl = null)
                startSearch(url)
            },
            onCloseSelectionMode = {
                uiState = uiState.copy(
                    isSelectionMode = false,
                    selectedItemIds = emptySet(),
                )
            },
            onSelectAllClick = {
                lifecycleScope.launch(Dispatchers.IO) {
                    val allIds = resultViewModel.getAllIds().toSet()
                    withContext(Dispatchers.Main) {
                        uiState = uiState.copy(selectedItemIds = allIds)
                    }
                }
            },
            onInvertSelectionClick = {
                lifecycleScope.launch(Dispatchers.IO) {
                    val allIds = resultViewModel.getAllIds().toSet()
                    val inverted = allIds - uiState.selectedItemIds
                    withContext(Dispatchers.Main) {
                        uiState = uiState.copy(selectedItemIds = inverted)
                    }
                }
            },
            onDeleteSelectedClick = {
                // Handled in Compose HomeScreen dialog
            },
            onClearResults = {
                resultViewModel.clearResults()
                uiState = uiState.copy(
                    searchQuery = "",
                    suggestions = emptyList(),
                    showDownloadAllFab = false,
                    selectedItemIds = emptySet(),
                    isSelectionMode = false,
                )
            },
            onClearSearchHistory = {
                resultViewModel.deleteAllSearchQueryHistory()
                uiState = uiState.copy(suggestions = emptyList())
            },
            onCopyUrls = {
                lifecycleScope.launch {
                    val urls = withContext(Dispatchers.IO) { resultViewModel.getURLs() }
                    UiUtil.copyToClipboard(urls.distinct().joinToString("\n"), requireActivity())
                }
            },
        )
    }

    fun scrollToTop() {
        // Compose scroll-to-top hook
    }

    /**
     * Immediately clears the Home search bar text, suggestions, active search state, failed queries,
     * selection state, and Room search results when Incognito Mode is disabled.
     */
    fun clearForIncognitoExit() {
        uiState = uiState.copy(
            searchQuery = "",
            isSearchActive = false,
            results = emptyList(),
            failedQueries = emptyList(),
            playlistFilters = emptyList(),
            selectedPlaylistFilter = "",
            suggestions = emptyList(),
            selectedItemIds = emptySet(),
            isSelectionMode = false,
            showDownloadAllFab = false,
            copiedUrl = null,
        )
        if (::resultViewModel.isInitialized) {
            resultViewModel.purgeForIncognitoExit()
        }
    }

    fun onDownloadAnyway(url: String) {
        lifecycleScope.launch {
            val type = DownloadType.valueOf(sharedPreferences?.getString("preferred_download_type", "video") ?: "video")
            if (sharedPreferences?.getBoolean("download_card", true) == true) {
                withContext(Dispatchers.Main) {
                    showSingleDownloadSheet(
                        resultItem = downloadViewModel.createEmptyResultItem(url),
                        type = type,
                        disableUpdateData = true,
                    )
                }
            } else {
                val downloadItem = downloadViewModel.createDownloadItemFromResult(
                    result = downloadViewModel.createEmptyResultItem(url),
                    givenType = type,
                )
                downloadViewModel.queueDownloads(listOf(downloadItem))
            }
        }
    }

    override fun onUpdateSelected(update: ResultViewModel.AvailableUpdate) {
        val activity = requireActivity() as MainActivity
        when (update) {
            is ResultViewModel.AvailableUpdate.App -> UiUtil.showNewAppUpdateDialog(
                update.release, activity, update.updateUtil, activity,
                PreferenceManager.getDefaultSharedPreferences(activity), activity.installLauncher,
            )
            is ResultViewModel.AvailableUpdate.Package -> UiUtil.showNewReleaseUpdateDialog(
                update.release, update.item, activity, activity,
                activity.findViewById(R.id.frame_layout),
                activity.window.decorView,
                activity.installLauncher,
            ) { result ->
                result.onSuccess {
                    resultViewModel.dismissUpdate(update)
                    RuntimeManager.reInit(activity)
                }.onFailure { f ->
                    Snackbar.make(
                        activity.findViewById(R.id.frame_layout),
                        f.message ?: "",
                        Snackbar.LENGTH_LONG,
                    ).apply {
                        anchorView = activity.window.decorView
                        show()
                    }
                }
            }
        }
    }
}
