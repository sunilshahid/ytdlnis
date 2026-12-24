package com.deniscerri.ytdl.ui.downloadcard

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ObserveSourcesViewModel
import com.deniscerri.ytdl.ui.compose.host.ComposeSheetFragment
import com.deniscerri.ytdl.ui.compose.observesources.ObserveSourceConfigContent
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Observe sources bottom sheet dialog.
 * Replaces `observe_sources_bottom_sheet.xml`.
 */
class ObserveSourcesBottomSheetDialog : ComposeSheetFragment() {

    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var observeSourcesViewModel: ObserveSourcesViewModel
    private var currentItem: ObserveSourcesItem? = null
    private var initialType: DownloadType = DownloadType.video
    private var presetWatchLater: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        observeSourcesViewModel = ViewModelProvider(requireActivity())[ObserveSourcesViewModel::class.java]

        currentItem = if (Build.VERSION.SDK_INT >= 33) {
            arguments?.getParcelable("item", ObserveSourcesItem::class.java)
        } else {
            @Suppress("DEPRECATION")
            arguments?.getParcelable("item")
        }

        presetWatchLater = arguments?.getBoolean("preset_watch_later", false) ?: false

        @Suppress("DEPRECATION")
        initialType = currentItem?.downloadItemTemplate?.type
            ?: (arguments?.getSerializable("type") as? DownloadType)?.takeIf { it != DownloadType.auto }
            ?: ObserveNetworkGuard.getDefaultDownloadType(requireContext())
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    @Composable
    override fun Content() {
        ObserveSourceConfigContent(
            currentItem = currentItem,
            initialType = initialType,
            downloadViewModel = downloadViewModel,
            fragmentManager = parentFragmentManager,
            presetWatchLater = presetWatchLater,
            onDismiss = { dismiss() },
            onSave = { finalItem ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        observeSourcesViewModel.insertUpdate(finalItem)
                    }
                    dismiss()
                }
            },
            onSavePayload = { payload ->
                lifecycleScope.launch {
                    val ctx = requireContext().applicationContext
                    val savedId = withContext(Dispatchers.IO) {
                        val id = observeSourcesViewModel.insertUpdate(payload.item)
                        if (id > 0L) {
                            ObserveNetworkGuard.setSourceNetworkModeOverride(ctx, id, payload.networkModeOverride)
                            ObserveNetworkGuard.setSourceUseCookies(ctx, id, payload.useCookiesOverride)
                        }
                        id
                    }
                    if (payload.runImmediately && savedId > 0L) {
                        val gate = ObserveNetworkGuard.evaluateNetworkForRun(ctx, savedId)
                        if (!gate.allowed) {
                            ObserveNetworkGuard.markPendingWifiCheck(ctx, savedId, gate.reason)
                            ObserveNetworkGuard.enqueueObserveWork(ctx, savedId, initialDelayMs = 800L, replaceExisting = true)
                            Toast.makeText(
                                requireContext(),
                                "${gate.reason ?: "Waiting for Wi-Fi"} — will check when connected",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            ObserveNetworkGuard.clearPendingWifiCheck(ctx, savedId)
                            ObserveNetworkGuard.enqueueObserveWork(ctx, savedId, initialDelayMs = 800L, replaceExisting = true)
                        }
                    }
                    dismiss()
                }
            },
        )
    }
}
