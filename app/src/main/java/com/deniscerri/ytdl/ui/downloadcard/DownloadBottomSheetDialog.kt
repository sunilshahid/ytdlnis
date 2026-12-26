package com.deniscerri.ytdl.ui.downloadcard

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.CommandTemplateViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadCardViewModel
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
import com.deniscerri.ytdl.receiver.ShareActivity
import com.deniscerri.ytdl.ui.compose.dialogs.FilenameTemplateDialog
import com.deniscerri.ytdl.ui.compose.downloadcard.DownloadConfigEvent
import com.deniscerri.ytdl.ui.compose.downloadcard.DownloadConfigSheet
import com.deniscerri.ytdl.ui.compose.downloadcard.DownloadConfigState
import com.deniscerri.ytdl.ui.compose.downloadcard.FormatPickerTarget
import com.deniscerri.ytdl.ui.compose.downloadcard.FormatSelectionDialogOverlay
import com.deniscerri.ytdl.ui.compose.downloadcard.SponsorBlockCategoriesDialog
import com.deniscerri.ytdl.ui.compose.downloadcard.SubtitleLanguageDialog
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.UiUtil
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DownloadBottomSheetDialog migrated to Jetpack Compose (eleXML §5 A1).
 * Replaces download_bottom_sheet.xml.
 */
class DownloadBottomSheetDialog : BottomSheetDialogFragment() {
    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var resultViewModel: ResultViewModel
    private lateinit var downloadCardViewModel: DownloadCardViewModel
    private lateinit var commandTemplateViewModel: CommandTemplateViewModel
    private lateinit var ytdlpViewModel: YTDLPViewModel
    private lateinit var sharedPreferences: SharedPreferences

    private var resultItem: ResultItem? = null
    private var currentDownloadItem: DownloadItem? = null
    private var downloadType: DownloadType = DownloadType.video
    private var ignoreDuplicates: Boolean = false
    private var disableUpdateData: Boolean = false

    private var incognito: Boolean = false
    private var vaultMode: Boolean = false
    private var pendingVaultToggleApply: (() -> Unit)? = null
    private var isSubmitting by mutableStateOf(false)

    private val vaultSetupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            vaultMode = true
            pendingVaultToggleApply?.invoke()
        }
        pendingVaultToggleApply = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloadViewModel = ViewModelProvider(requireActivity())[DownloadViewModel::class.java]
        resultViewModel = ViewModelProvider(requireActivity())[ResultViewModel::class.java]
        commandTemplateViewModel = ViewModelProvider(requireActivity())[CommandTemplateViewModel::class.java]
        downloadCardViewModel = ViewModelProvider(requireActivity())[DownloadCardViewModel::class.java]
        ytdlpViewModel = ViewModelProvider(requireActivity())[YTDLPViewModel::class.java]
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())

        resultItem = downloadCardViewModel.resultItem
        currentDownloadItem = downloadCardViewModel.downloadItem

        downloadType = arguments?.let {
            BundleCompat.getSerializable(it, "type", DownloadType::class.java)
        } ?: DownloadType.video
        disableUpdateData = arguments?.getBoolean("disableUpdateData") == true
        ignoreDuplicates = arguments?.getBoolean("ignore_duplicates") == true

        if (resultItem == null && currentDownloadItem == null) {
            dismiss()
            return
        }

        vaultMode = savedInstanceState?.getBoolean("state_vault_mode")
            ?: (currentDownloadItem?.vaultMode == true)
        incognito = (savedInstanceState?.getBoolean("state_incognito")
            ?: (currentDownloadItem?.incognito ?: sharedPreferences.getBoolean("incognito", false))) || vaultMode
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("state_vault_mode", vaultMode)
        outState.putBoolean("state_incognito", incognito)
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val initialGivenType = if (currentDownloadItem == null && downloadType == DownloadType.command) {
            DownloadType.video
        } else {
            downloadType
        }
        val baseItem = currentDownloadItem ?: downloadViewModel.createDownloadItemFromResult(
            result = resultItem,
            url = resultItem?.url ?: "",
            givenType = initialGivenType
        )

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    val formatUtil = remember { FormatUtil(requireContext()) }
                    val genericAudioFormats = remember { formatUtil.getGenericAudioFormats(resources) }
                    val initialBestAudio = remember(baseItem) {
                        if (baseItem.allFormats.isNotEmpty()) {
                            downloadViewModel.getFormat(baseItem.allFormats, DownloadType.audio, forVideoDownload = true)
                        } else null
                    }
                    val defaultVideoFmt = remember(baseItem) {
                        if (baseItem.type == DownloadType.video) baseItem.format
                        else downloadViewModel.getFormat(baseItem.allFormats, DownloadType.video, baseItem.url)
                    }
                    val defaultAudioFmt = remember(baseItem) {
                        if (baseItem.type == DownloadType.audio) baseItem.format
                        else downloadViewModel.getFormat(baseItem.allFormats, DownloadType.audio, baseItem.url)
                    }
                    val defaultCmdFmt = remember(baseItem) {
                        if (baseItem.type == DownloadType.command) baseItem.format else null
                    }
                    val prefVideoCont = remember {
                        sharedPreferences.getString("video_format", "mp4").orEmpty().lowercase()
                    }
                    val prefAudioCont = remember {
                        sharedPreferences.getString("audio_format", "mp3").orEmpty().lowercase()
                    }
                    var state by remember {
                        val initial = DownloadConfigState.fromDownloadItem(
                            item = baseItem,
                            genericAudioFormats = genericAudioFormats,
                            bestFetchedAudio = initialBestAudio,
                            defaultVideoFormat = defaultVideoFmt,
                            defaultAudioFormat = defaultAudioFmt,
                            defaultCommandFormat = defaultCmdFmt,
                            defaultVideoContainer = prefVideoCont,
                            defaultAudioContainer = prefAudioCont,
                        )
                        mutableStateOf(
                            if (vaultMode && initial.downloadType == DownloadType.video) {
                                initial.reduce(DownloadConfigEvent.ToggleVaultMode(true))
                            } else if (incognito && !initial.incognito) {
                                initial.reduce(DownloadConfigEvent.ToggleIncognito(true))
                            } else {
                                initial
                            }
                        )
                    }

                    LaunchedEffect(baseItem.url) {
                        val cmdFmt = withContext(Dispatchers.IO) {
                            downloadViewModel.getFormat(baseItem.allFormats, DownloadType.command, baseItem.url)
                        }
                        state = state.reduce(DownloadConfigEvent.SetCommandFormat(cmdFmt))
                        if (currentDownloadItem == null && downloadType == DownloadType.command) {
                            state = state.reduce(DownloadConfigEvent.SelectDownloadType(DownloadType.command))
                        }
                    }
                    var activeIncognito by remember { mutableStateOf(incognito) }
                    var activeVaultMode by remember { mutableStateOf(vaultMode) }
                    var formatPickerTarget by remember { mutableStateOf(FormatPickerTarget.NONE) }
                    var formatPillBounds by remember { mutableStateOf<Rect?>(null) }
                    var audioPillBounds by remember { mutableStateOf<Rect?>(null) }
                    var fetchRequested by remember { mutableStateOf(false) }
                    var showSubtitlePicker by remember { mutableStateOf(false) }
                    var showSponsorBlockPicker by remember { mutableStateOf(false) }
                    var showLyricsPicker by remember { mutableStateOf(false) }
                    var showFilenameDialog by remember { mutableStateOf(false) }
                    val sheetScrollState = rememberScrollState()

                    LaunchedEffect(sheetScrollState) {
                        snapshotFlow { sheetScrollState.value == 0 }.collect { isAtTop ->
                            (dialog as? BottomSheetDialog)?.behavior?.isDraggable = isAtTop
                        }
                    }

                    val isFormatsUpdating by resultViewModel.updatingFormats.collectAsState()

                    LaunchedEffect(resultViewModel) {
                        resultViewModel.updateFormatsResultData.collectLatest { fetched ->
                            if (!fetched.isNullOrEmpty()) {
                                val prefVideo = downloadViewModel.getFormat(
                                    fetched,
                                    DownloadType.video,
                                    state.url,
                                    downloadItemContext = baseItem,
                                )
                                val prefAudio = downloadViewModel.getFormat(
                                    fetched,
                                    DownloadType.audio,
                                    forVideoDownload = true,
                                )
                                state = state.reduce(
                                    DownloadConfigEvent.UpdateAvailableFormats(
                                        formats = fetched,
                                        preferredVideoFormat = prefVideo,
                                        preferredAudioFormat = prefAudio,
                                        genericAudioFormats = genericAudioFormats,
                                    )
                                )
                                fetchRequested = false
                            }
                        }
                    }

                    LaunchedEffect(isFormatsUpdating) {
                        if (!isFormatsUpdating && fetchRequested) {
                            fetchRequested = false
                            if (state.availableFormats.isEmpty()) {
                                Toast.makeText(requireContext(), R.string.no_results, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    DownloadConfigSheet(
                        state = state,
                        incognito = activeIncognito,
                        vaultMode = activeVaultMode,
                        scrollState = sheetScrollState,
                        isSubmitting = isSubmitting,
                        onFormatPillBoundsChanged = { formatPillBounds = it },
                        onAudioPillBoundsChanged = { audioPillBounds = it },
                        onEvent = { event -> state = state.reduce(event) },
                        onDownloadTypeChange = { newType ->
                            state = state.reduce(DownloadConfigEvent.SelectDownloadType(newType))
                            activeVaultMode = state.vaultMode
                            vaultMode = state.vaultMode
                        },
                        onToggleIncognito = {
                            if (activeVaultMode) {
                                Toast.makeText(requireContext(), R.string.vault_save_enabled, Toast.LENGTH_SHORT).show()
                            } else {
                                activeIncognito = !activeIncognito
                                incognito = activeIncognito
                                state = state.reduce(DownloadConfigEvent.ToggleIncognito(activeIncognito))
                            }
                        },
                        onToggleVault = {
                            if (state.downloadType != DownloadType.video) {
                                Toast.makeText(requireContext(), R.string.vault_video_only_notice, Toast.LENGTH_SHORT).show()
                            } else if (!activeVaultMode && !com.deniscerri.ytdl.vault.VaultRepository.isInitialized(requireContext())) {
                                pendingVaultToggleApply = {
                                    activeVaultMode = true
                                    vaultMode = true
                                    incognito = true
                                    activeIncognito = true
                                    state = state.reduce(DownloadConfigEvent.ToggleVaultMode(true))
                                }
                                Toast.makeText(requireContext(), R.string.vault_setup_required_prompt, Toast.LENGTH_SHORT).show()
                                vaultSetupLauncher.launch(
                                    com.deniscerri.ytdl.vault.ui.VaultActivity.createSetupIntent(requireContext())
                                )
                            } else {
                                activeVaultMode = !activeVaultMode
                                vaultMode = activeVaultMode
                                if (activeVaultMode) {
                                    activeIncognito = true
                                    incognito = true
                                }
                                state = state.reduce(DownloadConfigEvent.ToggleVaultMode(activeVaultMode))
                            }
                        },
                        onPickFormat = { formatPickerTarget = FormatPickerTarget.VIDEO },
                        onPickAudioFormat = { formatPickerTarget = FormatPickerTarget.AUDIO },
                        onPickCut = {
                            val cutDialog = CutVideoBottomSheetDialog(
                                _item = state.applyToDownloadItem(baseItem.copy()),
                                _listener = object : CutVideoBottomSheetDialog.VideoCutListener {
                                    override fun onSaveCut(cutStart: String, cutEnd: String, mergeCuts: Boolean) {
                                        state = state.reduce(DownloadConfigEvent.SetCutRange(cutStart, cutEnd))
                                            .reduce(DownloadConfigEvent.ToggleMergeCuts(mergeCuts))
                                    }
                                    override fun onSaveSections(sections: String, mergeCuts: Boolean) {
                                        state = state.reduce(DownloadConfigEvent.SetCutSections(sections))
                                            .reduce(DownloadConfigEvent.ToggleMergeCuts(mergeCuts))
                                    }
                                    override fun onClearCut() {
                                        state = state.reduce(DownloadConfigEvent.SetCutSections(""))
                                    }
                                }
                            )
                            cutDialog.show(parentFragmentManager, "cutVideoSheet")
                        },
                        onPickCrop = {
                            val cropDialog = com.deniscerri.ytdl.ui.downloadcard.crop.CropVideoBottomSheetDialog(
                                _item = state.applyToDownloadItem(baseItem.copy()),
                                _listener = object : com.deniscerri.ytdl.ui.downloadcard.crop.VideoCropListener {
                                    override fun onChangeCrop(x: Int, y: Int, w: Int, h: Int, refW: Int, refH: Int) {
                                        state = state.reduce(DownloadConfigEvent.SetCropValues("$x:$y:$w:$h:$refW:$refH"))
                                    }
                                    override fun onClearCrop() {
                                        state = state.reduce(DownloadConfigEvent.SetCropValues(""))
                                    }
                                }
                            )
                            cropDialog.show(parentFragmentManager, "cropVideoSheet")
                        },
                        onPickExtraCommands = {
                            val extraDialog = AddExtraCommandsDialog(
                                item = state.applyToDownloadItem(baseItem.copy()),
                                callback = object : AddExtraCommandsDialog.ExtraCommandsListener {
                                    override fun onSave(commands: String) {
                                        state = state.reduce(DownloadConfigEvent.SetExtraCommands(commands))
                                    }
                                }
                            )
                            extraDialog.show(parentFragmentManager, "addExtraCommands")
                        },
                        onPickSubtitles = { showSubtitlePicker = true },
                        onPickSponsorBlock = { showSponsorBlockPicker = true },
                        onPickLyrics = { showLyricsPicker = true },
                        onPickFilenameTemplate = { showFilenameDialog = true },
                        onScheduleClick = {
                            UiUtil.showDatePicker(parentFragmentManager, sharedPreferences) { calendar ->
                                val itemToQueue = state.applyToDownloadItem(baseItem.copy())
                                itemToQueue.status = com.deniscerri.ytdl.database.repository.DownloadRepository.Status.Scheduled.toString()
                                itemToQueue.downloadStartTime = calendar.timeInMillis
                                queueAndDismiss(listOf(itemToQueue))
                            }
                        },
                        onDownloadClick = {
                            val itemToQueue = state.applyToDownloadItem(baseItem.copy())
                            val items = mutableListOf(itemToQueue)
                            if (!itemToQueue.vaultMode && itemToQueue.videoPreferences.alsoDownloadAsAudio) {
                                val audioItem = itemToQueue.copy(type = DownloadType.audio, id = 0)
                                items.add(audioItem)
                            }
                            queueAndDismiss(items)
                        },
                        onSaveForLaterClick = {
                            if (activeVaultMode) {
                                Toast.makeText(requireContext(), R.string.vault_save_enabled, Toast.LENGTH_SHORT).show()
                            } else {
                                val item = state.applyToDownloadItem(baseItem.copy())
                                lifecycleScope.launch(Dispatchers.IO) {
                                    downloadViewModel.putToSaved(item)
                                    withContext(Dispatchers.Main) { dismiss() }
                                }
                            }
                        },
                        onDismiss = { dismiss() },
                        onOpenUrlClick = {
                            if (state.url.isNotBlank()) {
                                UiUtil.openLinkIntent(requireContext(), state.url)
                            }
                        }
                    )

                    // Full-screen animated Format Selection Overlay (expands from / collapses to resolution or audio pill)
                    if (formatPickerTarget != FormatPickerTarget.NONE) {
                        val isPickingAudioTrack = formatPickerTarget == FormatPickerTarget.AUDIO
                        FormatSelectionDialogOverlay(
                            formats = state.availableFormats,
                            selectedFormat = if (isPickingAudioTrack) state.selectedAudioFormat else state.selectedFormat,
                            initialCategory = when {
                                isPickingAudioTrack -> "AUDIO"
                                state.downloadType == DownloadType.video -> "VIDEO"
                                state.downloadType == DownloadType.audio -> "AUDIO"
                                else -> "ALL"
                            },
                            isLoading = isFormatsUpdating,
                            onFetchFormats = if (state.url.isNotBlank()) {
                                {
                                    fetchRequested = true
                                    val targetResult = resultItem ?: downloadViewModel.createResultItemFromDownload(
                                        state.applyToDownloadItem(baseItem.copy())
                                    )
                                    lifecycleScope.launch {
                                        resultViewModel.updateFormatItemData(targetResult, vaultSafe = activeVaultMode)
                                    }
                                }
                            } else null,
                            sourceBoundsInScreen = if (isPickingAudioTrack) audioPillBounds else formatPillBounds,
                            onFormatSelected = { format ->
                                state = if (isPickingAudioTrack) {
                                    state.reduce(DownloadConfigEvent.SelectAudioFormat(format))
                                } else {
                                    state.reduce(DownloadConfigEvent.SelectFormat(format))
                                }
                            },
                            onDismissFinished = { formatPickerTarget = FormatPickerTarget.NONE }
                        )
                    }

                    // Subtitle Picker Overlay
                    if (showSubtitlePicker) {
                        val isUnfetchedSubtitles = baseItem.availableSubtitles.isEmpty() && (
                            disableUpdateData ||
                                (sharedPreferences.getBoolean("quick_download", false) &&
                                    baseItem.title.isBlank() &&
                                    state.availableFormats.isEmpty())
                            )
                        SubtitleLanguageDialog(
                            currentValue = state.subtitleLanguages,
                            availableSubtitles = baseItem.availableSubtitles,
                            isUnfetched = isUnfetchedSubtitles,
                            onAutoSubtitleSelected = {
                                state = state.reduce(DownloadConfigEvent.ToggleWriteAutoSubtitles(true))
                            },
                            onConfirm = { langs ->
                                state = state.reduce(DownloadConfigEvent.SetSubtitleLanguages(langs))
                                showSubtitlePicker = false
                            },
                            onDismiss = { showSubtitlePicker = false }
                        )
                    }

                    // SponsorBlock Categories Sheet
                    if (showSponsorBlockPicker) {
                        SponsorBlockCategoriesDialog(
                            selectedFilters = state.sponsorBlockFilters,
                            onConfirm = { filters ->
                                state = state.reduce(DownloadConfigEvent.SetSponsorBlockFilters(filters))
                                showSponsorBlockPicker = false
                            },
                            onDismiss = { showSponsorBlockPicker = false }
                        )
                    }

                    // Audio Lyrics & Search Sheet (BetterLyrics / LyricsPlus / LRCLIB)
                    if (showLyricsPicker) {
                        val lyricsItem = remember(state) { state.applyToDownloadItem(baseItem.copy()) }
                        val syncLyricsToState = {
                            val prefs = lyricsItem.audioPreferences
                            state = state.reduce(
                                DownloadConfigEvent.SetLyricsConfig(
                                    embedLyrics = prefs.embedLyrics,
                                    embedTtml = prefs.embedTtml,
                                    saveLrc = prefs.saveLrc,
                                    lyricsOffset = prefs.lyricsOffset,
                                    lyricsId = prefs.lyricsId,
                                    customLyricsFile = prefs.customLyricsFile,
                                )
                            )
                        }
                        LyricsConfigSheet(
                            item = lyricsItem,
                            onChanged = syncLyricsToState,
                            onDismiss = {
                                syncLyricsToState()
                                showLyricsPicker = false
                            },
                        )
                    }

                    // Filename Template Dialog
                    if (showFilenameDialog) {
                        val itemForPreview = remember(state) { state.applyToDownloadItem(baseItem.copy()) }
                        FilenameTemplateDialog(
                            initialFilename = state.customFileNameTemplate,
                            itemContext = itemForPreview,
                            ytdlpViewModel = ytdlpViewModel,
                            onConfirm = { tpl ->
                                state = state.reduce(DownloadConfigEvent.SetCustomFileNameTemplate(tpl))
                                showFilenameDialog = false
                            },
                            onDismiss = { showFilenameDialog = false },
                        )
                    }
                }
            }
        }
    }

    private fun queueAndDismiss(items: List<DownloadItem>) {
        if (isSubmitting) return
        isSubmitting = true
        lifecycleScope.launch {
            try {
                resultViewModel.cancelUpdateItemData()
                resultViewModel.cancelUpdateFormatsItemData()
                val result = withContext(Dispatchers.IO) {
                    downloadViewModel.queueDownloads(items, ignoreDuplicates)
                }
                if (result.message.isNotBlank() && isAdded) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(requireContext(), result.message, Toast.LENGTH_LONG).show()
                    }
                }
                withContext(Dispatchers.Main) {
                    if (!isAdded) return@withContext
                    if (activity is ShareActivity && result.duplicateDownloadIDs.isNotEmpty()) {
                        val bundle = bundleOf(
                            Pair("duplicates", ArrayList(result.duplicateDownloadIDs))
                        )
                        runCatching {
                            findNavController().navigate(
                                R.id.action_downloadBottomSheetDialog_to_downloadsAlreadyExistDialog2,
                                bundle
                            )
                        }.onFailure {
                            val dupDialog = DownloadsAlreadyExistDialog().apply {
                                arguments = bundle
                            }
                            dupDialog.show(parentFragmentManager, "downloadsAlreadyExist")
                            dismissAllowingStateLoss()
                        }
                    } else {
                        dismissAllowingStateLoss()
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                isSubmitting = false
                throw ce
            } catch (t: Throwable) {
                isSubmitting = false
                if (isAdded) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            requireContext(),
                            t.message ?: "Failed to start download",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        lifecycleScope.launch {
            resultViewModel.cancelUpdateItemData()
            resultViewModel.cancelUpdateFormatsItemData()
            super.onDismiss(dialog)
        }
    }
}
