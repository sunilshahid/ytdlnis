package com.deniscerri.ytdl.ui.more

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.asFlow
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ObserveSourcesViewModel
import com.deniscerri.ytdl.ui.compose.components.ConfirmDialog
import com.deniscerri.ytdl.ui.compose.host.ComposeFragment
import com.deniscerri.ytdl.ui.compose.observesources.ObserveLinksDialog
import com.deniscerri.ytdl.ui.compose.observesources.ObserveSourceDetailsSheet
import com.deniscerri.ytdl.ui.compose.observesources.ObserveSourceSettingsSheet
import com.deniscerri.ytdl.ui.compose.observesources.ObserveSourcesScreen
import com.deniscerri.ytdl.ui.compose.settings.SettingsRoute
import com.deniscerri.ytdl.ui.more.settings.SettingsActivity
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Observe sources screen (Phase 3).
 *
 * Hosts [ObserveSourcesScreen], [ObserveSourceDetailsSheet], [ObserveSourceSettingsSheet]
 * and [ObserveLinksDialog] inside [ComposeFragment].
 *
 * Replaces `fragment_observe_sources.xml` and `ObserveSourcesAdapter`.
 */
class ObserveSourcesFragment : ComposeFragment() {

    private lateinit var mainActivity: MainActivity
    private lateinit var observeSourcesViewModel: ObserveSourcesViewModel
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var preferences: SharedPreferences

    private var selectedDetailsItem by mutableStateOf<ObserveSourcesItem?>(null)
    private var settingsItem by mutableStateOf<ObserveSourcesItem?>(null)
    private var linkDialogData by mutableStateOf<Pair<String, List<String>>?>(null)
    private var showDeleteAllConfirm by mutableStateOf(false)
    private var itemToDelete by mutableStateOf<ObserveSourcesItem?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        observeSourcesViewModel = ViewModelProvider(this)[ObserveSourcesViewModel::class.java]
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        mainActivity = activity as MainActivity
    }

    @Composable
    override fun Content() {
        val itemsFlow = remember { observeSourcesViewModel.items.asFlow() }
        val items by itemsFlow.collectAsState(initial = emptyList())

        var runningIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
        var enqueuedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
        val networkTick by ObserveNetworkGuard.networkChangeTicks.collectAsState()
        var refreshTick by remember { mutableStateOf(0L) }
        val effectiveTick = networkTick + refreshTick
        val vaultStealthEnabled = remember(effectiveTick) {
            runCatching {
                com.deniscerri.ytdl.vault.VaultRepository.isStealthEnabled(requireContext())
            }.getOrDefault(false)
        }
        val visibleItems = remember(items, vaultStealthEnabled) {
            if (vaultStealthEnabled) items.filterNot { it.downloadItemTemplate.vaultMode } else items
        }
        val settingsSummary = remember(effectiveTick) {
            ObserveNetworkGuard.buildSettingsSummary(requireContext())
        }
        val (isWaitingForNetwork, networkStatusText) = remember(effectiveTick) {
            ObserveNetworkGuard.buildLiveBannerStatus(requireContext())
        }

        DisposableEffect(viewLifecycleOwner) {
            ObserveNetworkGuard.registerWifiReconnectMonitor(requireContext())
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    ObserveNetworkGuard.notifyNetworkStateRefresh(requireContext())
                    ObserveNetworkGuard.dispatchPendingWifiChecksIfAllowed(requireContext())
                    refreshTick++
                }
            }
            viewLifecycleOwner.lifecycle.addObserver(lifecycleObserver)
            onDispose { viewLifecycleOwner.lifecycle.removeObserver(lifecycleObserver) }
        }

        DisposableEffect(viewLifecycleOwner) {
            var previousRunning = emptySet<Long>()
            val liveData = WorkManager.getInstance(requireContext())
                .getWorkInfosByTagLiveData("observeSources")
            val observer = Observer<List<WorkInfo>> { infos ->
                val running = infos
                    .filter { it.state == WorkInfo.State.RUNNING }
                    .flatMap { it.tags }
                    .mapNotNull { it.toLongOrNull() }
                    .toSet()
                val enqueued = infos
                    .filter { it.state == WorkInfo.State.ENQUEUED }
                    .flatMap { it.tags }
                    .mapNotNull { it.toLongOrNull() }
                    .toSet()

                if ((previousRunning - running).isNotEmpty()) {
                    refreshTick++
                    (previousRunning - running).forEach { _ ->
                        view?.let { v ->
                            Snackbar.make(v, getString(R.string.check_complete), Snackbar.LENGTH_SHORT).show()
                        }
                    }
                }
                previousRunning = running
                runningIds = running
                enqueuedIds = enqueued
            }
            liveData.observe(viewLifecycleOwner, observer)
            onDispose {
                liveData.removeObserver(observer)
            }
        }

        ObserveSourcesScreen(
            items = visibleItems,
            runningIds = runningIds,
            enqueuedIds = enqueuedIds,
            networkTick = effectiveTick,
            networkPolicySummary = settingsSummary,
            isWaitingForNetwork = isWaitingForNetwork,
            networkStatusText = networkStatusText,
            onBack = {
                mainActivity.onBackPressedDispatcher.onBackPressed()
            },
            onNewSource = {
                showDialog(null)
            },
            onWatchLaterQuickAdd = {
                showDialog(null, presetWatchLater = true)
            },
            onOpenObserveSettings = {
                val intent = Intent(requireContext(), SettingsActivity::class.java).apply {
                    putExtra(SettingsActivity.EXTRA_INITIAL_ROUTE, SettingsRoute.OBSERVE_SOURCES.name)
                }
                startActivity(intent)
            },
            onDeleteAll = {
                showDeleteAllConfirm = true
            },
            onItemClick = { item ->
                selectedDetailsItem = item
            },
            onItemLongClick = { item ->
                itemToDelete = item
            },
        )

        selectedDetailsItem?.let { item ->
            // Keep the item in details sync with the latest DB state (and hide if Stealth engaged)
            val latestItem = visibleItems.find { it.id == item.id }
            if (latestItem == null) {
                selectedDetailsItem = null
                return@let
            }
            ObserveSourceDetailsSheet(
                item = latestItem,
                isRunning = runningIds.contains(latestItem.id),
                isQueued = enqueuedIds.contains(latestItem.id),
                networkTick = effectiveTick,
                onDismiss = { selectedDetailsItem = null },
                onOpenSettings = {
                    settingsItem = latestItem
                },
                onCheckNow = {
                    onItemSearch(latestItem)
                },
                onPauseResume = {
                    onPauseResume(latestItem)
                },
                onEdit = {
                    selectedDetailsItem = null
                    showDialog(latestItem.url)
                },
                onDelete = {
                    selectedDetailsItem = null
                    itemToDelete = latestItem
                },
                onOpenLink = { url ->
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                },
                onCopyLink = { url ->
                    UiUtil.copyToClipboard(url, requireActivity())
                },
                onShowLinkList = { title, links ->
                    linkDialogData = title to links
                },
            )
        }

        settingsItem?.let { item ->
            ObserveSourceSettingsSheet(
                item = item,
                onDismiss = { settingsItem = null },
                onReScanFromScratch = {
                    lifecycleScope.launch(Dispatchers.IO) {
                        observeSourcesViewModel.resetProcessedLinks(item)
                    }
                    settingsItem = null
                },
                onSkipBacklog = {
                    view?.let { v ->
                        Snackbar.make(v, getString(R.string.observe_updating), Snackbar.LENGTH_SHORT).show()
                    }
                    lifecycleScope.launch(Dispatchers.IO) {
                        observeSourcesViewModel.markCurrentAsProcessed(item)
                    }
                    settingsItem = null
                },
                onUnskipIgnored = {
                    lifecycleScope.launch(Dispatchers.IO) {
                        observeSourcesViewModel.clearIgnoredLinks(item)
                    }
                    settingsItem = null
                },
            )
        }

        linkDialogData?.let { (title, links) ->
            ObserveLinksDialog(
                title = title,
                links = links,
                onCopy = { joined ->
                    UiUtil.copyToClipboard(joined, requireActivity())
                },
                onDismiss = { linkDialogData = null },
            )
        }

        if (showDeleteAllConfirm) {
            ConfirmDialog(
                title = stringResource(R.string.confirm_delete_history),
                message = stringResource(R.string.confirm_delete_sources_desc),
                onConfirm = {
                    if (vaultStealthEnabled) {
                        visibleItems.forEach { observeSourcesViewModel.delete(it) }
                    } else {
                        observeSourcesViewModel.deleteAll()
                    }
                    showDeleteAllConfirm = false
                },
                onDismiss = { showDeleteAllConfirm = false },
            )
        }

        itemToDelete?.let { item ->
            ConfirmDialog(
                title = stringResource(R.string.confirm_delete_history),
                message = item.name,
                onConfirm = {
                    observeSourcesViewModel.delete(item)
                    itemToDelete = null
                },
                onDismiss = { itemToDelete = null },
            )
        }
    }

    private fun showDialog(url: String?, presetWatchLater: Boolean = false) {
        lifecycleScope.launch {
            val bundle = Bundle()
            val defaultType = if (presetWatchLater) {
                ObserveNetworkGuard.getDefaultDownloadType(requireContext())
            } else {
                val prefType = runCatching {
                    DownloadType.valueOf(preferences.getString("download_type", "auto")!!)
                }.getOrDefault(DownloadType.auto)
                val resolved = downloadViewModel.getDownloadType(prefType, "")
                if (resolved == DownloadType.auto) ObserveNetworkGuard.getDefaultDownloadType(requireContext()) else resolved
            }
            bundle.putSerializable("type", defaultType)
            bundle.putBoolean("preset_watch_later", presetWatchLater)

            if (url != null) {
                val item = withContext(Dispatchers.IO) {
                    observeSourcesViewModel.getByURL(url)
                }
                bundle.putParcelable("item", item)
            }

            findNavController().navigate(R.id.observeSourcesBottomSheetDialog, bundle)
        }
    }

    private fun onItemSearch(item: ObserveSourcesItem) {
        runCatching {
            val ctx = requireContext()
            // Check network & Trusted Home Wi-Fi policy FIRST before running immediately;
            // if off-network, mark pending and enqueue a Wi-Fi-constrained check so it fires automatically on connect.
            val gate = ObserveNetworkGuard.evaluateNetworkForRun(ctx, item.id)
            if (!gate.allowed) {
                ObserveNetworkGuard.markPendingWifiCheck(ctx, item.id, gate.reason)
                ObserveNetworkGuard.enqueueObserveWork(ctx, item.id, initialDelayMs = 800L, replaceExisting = true)
                ObserveNetworkGuard.notifyNetworkStateRefresh(ctx)
                view?.let { v ->
                    Snackbar.make(
                        v,
                        "${gate.reason ?: "Waiting for Wi-Fi"} — will check when connected",
                        Snackbar.LENGTH_LONG
                    ).show()
                }
                return
            }

            ObserveNetworkGuard.clearPendingWifiCheck(ctx, item.id)
            ObserveNetworkGuard.enqueueObserveWork(ctx, item.id, initialDelayMs = 500L, replaceExisting = true)
        }.onFailure {
            view?.let { v ->
                Snackbar.make(v, it.message.toString(), Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private fun onPauseResume(item: ObserveSourcesItem) {
        lifecycleScope.launch(Dispatchers.IO) {
            if (item.status == ObserveSourcesRepository.SourceStatus.ACTIVE) {
                observeSourcesViewModel.stopObserving(item)
            } else {
                item.status = ObserveSourcesRepository.SourceStatus.ACTIVE
                item.runCount = 0
                observeSourcesViewModel.insertUpdate(item)
            }
        }
    }
}
