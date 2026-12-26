package com.deniscerri.ytdl.ui.downloadcard

import android.app.Activity
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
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
import kotlinx.coroutines.withContext

/**
 * ConfigureDownloadBottomSheetDialog migrated to Jetpack Compose (eleXML §5 A2).
 * Replaces configure_download_bottom_sheet.xml.
 */
class ConfigureDownloadBottomSheetDialog(
    private var currentDownloadItem: DownloadItem? = null,
    private var listener: OnDownloadItemUpdateListener? = null
) : BottomSheetDialogFragment() {

    interface OnDownloadItemUpdateListener {
        fun onDownloadItemUpdated(downloadItem: DownloadItem)
    }

    private lateinit var downloadViewModel: DownloadViewModel
    private lateinit var ytdlpViewModel: YTDLPViewModel
    private lateinit var sharedPreferences: SharedPreferences
    private var vaultMode: Boolean = false
    private var incognito: Boolean = false
    private var pendingVaultToggleApply: (() -> Unit)? = null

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
        downloadViewModel = ViewModelProvider(this)[DownloadViewModel::class.java]
        ytdlpViewModel = ViewModelProvider(requireActivity())[YTDLPViewModel::class.java]
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        if (currentDownloadItem == null || listener == null) {
            // Process/config-change recreation without live listener cannot safely deliver edits;
            // dismiss cleanly instead of crashing with Fragment$InstantiationException (VA-H06).
            dismissAllowingStateLoss()
            return
        }
        vaultMode = savedInstanceState?.getBoolean("cfg_vault_mode") ?: (currentDownloadItem?.vaultMode == true)
        incognito = (savedInstanceState?.getBoolean("cfg_incognito") ?: (currentDownloadItem?.incognito == true)) || vaultMode
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("cfg_vault_mode", vaultMode)
        outState.putBoolean("cfg_incognito", incognito)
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
        val currentDownloadItem = this.currentDownloadItem ?: return View(requireContext())
        val listener = this.listener ?: return View(requireContext())
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    val formatUtil = remember { FormatUtil(requireContext()) }
                    val genericAudioFormats = remember { formatUtil.getGenericAudioFormats(resources) }
                    val initialBestAudio = remember(currentDownloadItem) {
                        if (currentDownloadItem.allFormats.isNotEmpty()) {
                            downloadViewModel.getFormat(currentDownloadItem.allFormats, DownloadType.audio, forVideoDownload = true)
                        } else null
                    }
                    val defaultVideoFmt = remember(currentDownloadItem) {
                        if (currentDownloadItem.type == DownloadType.video) currentDownloadItem.format
                        else downloadViewModel.getFormat(currentDownloadItem.allFormats, DownloadType.video, currentDownloadItem.url)
                    }
                    val defaultAudioFmt = remember(currentDownloadItem) {
                        if (currentDownloadItem.type == DownloadType.audio) currentDownloadItem.format
                        else downloadViewModel.getFormat(currentDownloadItem.allFormats, DownloadType.audio, currentDownloadItem.url)
                    }
                    val defaultCmdFmt = remember(currentDownloadItem) {
                        if (currentDownloadItem.type == DownloadType.command) currentDownloadItem.format else null
                    }
                    val prefVideoCont = remember {
                        sharedPreferences.getString("video_format", "mp4").orEmpty().lowercase()
                    }
                    val prefAudioCont = remember {
                        sharedPreferences.getString("audio_format", "mp3").orEmpty().lowercase()
                    }
                    var state by remember {
                        mutableStateOf(
                            DownloadConfigState.fromDownloadItem(
                                item = currentDownloadItem,
                                genericAudioFormats = genericAudioFormats,
                                bestFetchedAudio = initialBestAudio,
                                defaultVideoFormat = defaultVideoFmt,
                                defaultAudioFormat = defaultAudioFmt,
                                defaultCommandFormat = defaultCmdFmt,
                                defaultVideoContainer = prefVideoCont,
                                defaultAudioContainer = prefAudioCont,
                            )
                        )
                    }

                    LaunchedEffect(currentDownloadItem.url) {
                        val cmdFmt = withContext(Dispatchers.IO) {
                            downloadViewModel.getFormat(currentDownloadItem.allFormats, DownloadType.command, currentDownloadItem.url)
                        }
                        state = state.reduce(DownloadConfigEvent.SetCommandFormat(cmdFmt))
                    }
                    var activeIncognito by remember { mutableStateOf(incognito) }
                    var activeVaultMode by remember { mutableStateOf(vaultMode) }
                    var formatPickerTarget by remember { mutableStateOf(FormatPickerTarget.NONE) }
                    var formatPillBounds by remember { mutableStateOf<Rect?>(null) }
                    var audioPillBounds by remember { mutableStateOf<Rect?>(null) }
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

                    DownloadConfigSheet(
                        state = state,
                        incognito = activeIncognito,
                        vaultMode = activeVaultMode,
                        scrollState = sheetScrollState,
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
                                    activeIncognito = true
                                    incognito = true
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
                                _item = state.applyToDownloadItem(currentDownloadItem.copy()),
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
                                _item = state.applyToDownloadItem(currentDownloadItem.copy()),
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
                                item = state.applyToDownloadItem(currentDownloadItem.copy()),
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
                                val updated = state.applyToDownloadItem(currentDownloadItem.copy())
                                updated.status = com.deniscerri.ytdl.database.repository.DownloadRepository.Status.Scheduled.toString()
                                updated.downloadStartTime = calendar.timeInMillis
                                listener.onDownloadItemUpdated(updated)
                                dismiss()
                            }
                        },
                        onDownloadClick = {
                            val updated = state.applyToDownloadItem(currentDownloadItem.copy())
                            listener.onDownloadItemUpdated(updated)
                            dismiss()
                        },
                        onDismiss = { dismiss() },
                        onOpenUrlClick = {
                            if (state.url.isNotBlank()) {
                                UiUtil.openLinkIntent(requireContext(), state.url)
                            }
                        }
                    )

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

                    if (showSubtitlePicker) {
                        val isUnfetchedSubtitles = currentDownloadItem.availableSubtitles.isEmpty() &&
                            state.availableFormats.isEmpty() &&
                            currentDownloadItem.title.isBlank()
                        SubtitleLanguageDialog(
                            currentValue = state.subtitleLanguages,
                            availableSubtitles = currentDownloadItem.availableSubtitles,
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

                    if (showLyricsPicker) {
                        val lyricsItem = remember(state) { state.applyToDownloadItem(currentDownloadItem.copy()) }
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

                    if (showFilenameDialog) {
                        val itemForPreview = remember(state) { state.applyToDownloadItem(currentDownloadItem.copy()) }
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
}
