package com.deniscerri.ytdl.ui.common

import android.content.DialogInterface
import android.os.Bundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.setFragmentResult
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.host.ComposeSheetFragment
import com.deniscerri.ytdl.ui.play.PlayField
import com.deniscerri.ytdl.ui.play.PlaySort
import com.deniscerri.ytdl.ui.play.PlayViewPrefs
import com.deniscerri.ytdl.ui.play.device.DeviceField
import com.deniscerri.ytdl.ui.play.device.DeviceFilesPrefs
import com.deniscerri.ytdl.ui.play.device.DeviceLayoutMode
import com.deniscerri.ytdl.ui.play.device.DeviceShowMode
import com.deniscerri.ytdl.ui.play.device.DeviceSort
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.SortCategory
import com.deniscerri.ytdl.util.SortOrderLabels
import com.deniscerri.ytdl.vault.VaultField
import com.deniscerri.ytdl.vault.VaultLayoutMode
import com.deniscerri.ytdl.vault.VaultPickerField
import com.deniscerri.ytdl.vault.VaultPickerSortBy
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultSettings
import com.deniscerri.ytdl.vault.VaultSortBy

/**
 * Shared bottom sheet for configuring Layout, Sort, Order (with labels adapted to the
 * active sort field), and visible metadata fields across Device Files, Play, and Private Vault.
 *
 * Migrated to Jetpack Compose (replaces dialog_media_view_options.xml).
 */
class MediaViewOptionsSheet : ComposeSheetFragment() {

    enum class Mode {
        DEVICE,
        PLAY,
        VAULT,
        VAULT_PICKER
    }

    private var changed = false

    // Transient working state for Mode.VAULT & Mode.VAULT_PICKER (persisted by VaultActivity on result).
    private var vaultLayout by mutableStateOf(VaultLayoutMode.GRID)
    private var vaultSort by mutableStateOf(VaultSortBy.DATE)
    private var vaultDescending by mutableStateOf(true)
    private var vaultFields by mutableStateOf(VaultSettings.DEFAULT_VISIBLE_FIELDS.toSet())

    private var pickerLayout by mutableStateOf(VaultLayoutMode.GRID)
    private var pickerSort by mutableStateOf(VaultPickerSortBy.DATE)
    private var pickerDescending by mutableStateOf(true)
    private var pickerFields by mutableStateOf(VaultSettings.DEFAULT_PICKER_VISIBLE_FIELDS.toSet())

    private val mode: Mode by lazy {
        val raw = arguments?.getString(ARG_MODE).orEmpty()
        runCatching { Mode.valueOf(raw) }.getOrDefault(Mode.DEVICE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (mode == Mode.VAULT) {
            val source = savedInstanceState ?: arguments
            vaultLayout = runCatching {
                VaultLayoutMode.valueOf(source?.getString(RESULT_VAULT_LAYOUT).orEmpty())
            }.getOrDefault(VaultLayoutMode.GRID)
            vaultSort = runCatching {
                VaultSortBy.valueOf(source?.getString(RESULT_VAULT_SORT).orEmpty())
            }.getOrDefault(VaultSortBy.DATE)
            vaultDescending = source?.getBoolean(RESULT_VAULT_DESCENDING, true) ?: true
            val rawFields = source?.getStringArrayList(RESULT_VAULT_FIELDS)
            if (rawFields != null) {
                vaultFields = rawFields.mapNotNull { name ->
                    runCatching { VaultField.valueOf(name) }.getOrNull()
                }.toSet()
            }
        } else if (mode == Mode.VAULT_PICKER) {
            val source = savedInstanceState ?: arguments
            pickerLayout = runCatching {
                VaultLayoutMode.valueOf(source?.getString(RESULT_PICKER_LAYOUT).orEmpty())
            }.getOrDefault(VaultLayoutMode.GRID)
            pickerSort = runCatching {
                VaultPickerSortBy.valueOf(source?.getString(RESULT_PICKER_SORT).orEmpty())
            }.getOrDefault(VaultPickerSortBy.DATE)
            pickerDescending = source?.getBoolean(RESULT_PICKER_DESCENDING, true) ?: true
            val rawFields = source?.getStringArrayList(RESULT_PICKER_FIELDS)
            if (rawFields != null) {
                pickerFields = rawFields.mapNotNull { name ->
                    runCatching { VaultPickerField.valueOf(name) }.getOrNull()
                }.toSet()
            }
        }
    }

    private fun shouldProtectVaultSheet(): Boolean {
        val ctx = context ?: return true
        val globalIncognito = runCatching {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("incognito", false)
        }.getOrDefault(false)
        return globalIncognito || VaultRepository.isScreenshotProtectionEnabled(ctx)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        if (mode == Mode.VAULT || mode == Mode.VAULT_PICKER) {
            VaultRuntimeGuard.hardenWindow(
                window = dialog.window,
                protectScreenshots = shouldProtectVaultSheet(),
            )
        }
        return dialog
    }

    override fun onStart() {
        super.onStart()
        if (mode == Mode.VAULT || mode == Mode.VAULT_PICKER) {
            VaultRuntimeGuard.hardenWindow(
                window = dialog?.window,
                protectScreenshots = shouldProtectVaultSheet(),
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        when (mode) {
            Mode.VAULT -> fillVaultResultBundle(outState)
            Mode.VAULT_PICKER -> fillPickerResultBundle(outState)
            else -> Unit
        }
    }

    @Composable
    override fun Content() {
        val context = requireContext()
        var prefsRevision by remember { mutableIntStateOf(0) }
        MediaViewOptionsContent(
            mode = mode,
            prefsRevision = prefsRevision,
            vaultLayout = vaultLayout,
            vaultSort = vaultSort,
            vaultDescending = vaultDescending,
            vaultFields = vaultFields,
            pickerLayout = pickerLayout,
            pickerSort = pickerSort,
            pickerDescending = pickerDescending,
            pickerFields = pickerFields,
            onDeviceShowModeChanged = { newMode ->
                if (DeviceFilesPrefs.showMode(context) != newMode) {
                    DeviceFilesPrefs.setShowMode(context, newMode)
                    changed = true
                    prefsRevision++
                }
            },
            onDeviceCarouselChanged = { isChecked ->
                DeviceFilesPrefs.setShowCarousel(context, isChecked)
                changed = true
                prefsRevision++
            },
            onLayoutChanged = { isGrid ->
                when (mode) {
                    Mode.DEVICE -> {
                        val target = if (isGrid) DeviceLayoutMode.GRID else DeviceLayoutMode.LIST
                        if (DeviceFilesPrefs.layout(context) != target) {
                            DeviceFilesPrefs.setLayout(context, target)
                            changed = true
                            prefsRevision++
                        }
                    }
                    Mode.PLAY -> {
                        val target = if (isGrid) DeviceLayoutMode.GRID else DeviceLayoutMode.LIST
                        if (PlayViewPrefs.layout(context) != target) {
                            PlayViewPrefs.setLayout(context, target)
                            changed = true
                            prefsRevision++
                        }
                    }
                    Mode.VAULT -> {
                        val target = if (isGrid) VaultLayoutMode.GRID else VaultLayoutMode.LIST
                        if (vaultLayout != target) {
                            vaultLayout = target
                            changed = true
                        }
                    }
                    Mode.VAULT_PICKER -> {
                        val target = if (isGrid) VaultLayoutMode.GRID else VaultLayoutMode.LIST
                        if (pickerLayout != target) {
                            pickerLayout = target
                            changed = true
                        }
                    }
                }
            },
            onSortChanged = { position ->
                when (mode) {
                    Mode.DEVICE -> {
                        DeviceSort.entries.getOrNull(position)?.let { sort ->
                            if (DeviceFilesPrefs.sort(context) != sort) {
                                DeviceFilesPrefs.setSort(context, sort)
                                DeviceFilesPrefs.setNewestFirst(
                                    context,
                                    SortOrderLabels.defaultDescending(sort.category)
                                )
                                changed = true
                                prefsRevision++
                            }
                        }
                    }
                    Mode.PLAY -> {
                        PlaySort.entries.getOrNull(position)?.let { sort ->
                            if (PlayViewPrefs.sort(context) != sort) {
                                PlayViewPrefs.setSort(context, sort)
                                PlayViewPrefs.setDescending(
                                    context,
                                    SortOrderLabels.defaultDescending(sort.category)
                                )
                                changed = true
                                prefsRevision++
                            }
                        }
                    }
                    Mode.VAULT -> {
                        VaultSortBy.entries.getOrNull(position)?.let { sort ->
                            if (vaultSort != sort) {
                                vaultSort = sort
                                vaultDescending = SortOrderLabels.defaultDescending(sort.category)
                                changed = true
                            }
                        }
                    }
                    Mode.VAULT_PICKER -> {
                        VaultPickerSortBy.entries.getOrNull(position)?.let { sort ->
                            if (pickerSort != sort) {
                                pickerSort = sort
                                pickerDescending = SortOrderLabels.defaultDescending(sort.category)
                                changed = true
                            }
                        }
                    }
                }
            },
            onDescendingChanged = { descending ->
                when (mode) {
                    Mode.DEVICE -> {
                        if (DeviceFilesPrefs.newestFirst(context) != descending) {
                            DeviceFilesPrefs.setNewestFirst(context, descending)
                            changed = true
                            prefsRevision++
                        }
                    }
                    Mode.PLAY -> {
                        if (PlayViewPrefs.descending(context) != descending) {
                            PlayViewPrefs.setDescending(context, descending)
                            changed = true
                            prefsRevision++
                        }
                    }
                    Mode.VAULT -> {
                        if (vaultDescending != descending) {
                            vaultDescending = descending
                            changed = true
                        }
                    }
                    Mode.VAULT_PICKER -> {
                        if (pickerDescending != descending) {
                            pickerDescending = descending
                            changed = true
                        }
                    }
                }
            },
            onFieldToggled = { fieldName, isChecked ->
                changed = true
                when (mode) {
                    Mode.DEVICE -> {
                        val field = runCatching { DeviceField.valueOf(fieldName) }.getOrNull() ?: return@MediaViewOptionsContent
                        val current = DeviceFilesPrefs.fields(context).toMutableSet()
                        if (isChecked) current.add(field) else current.remove(field)
                        DeviceFilesPrefs.setFields(context, current)
                        prefsRevision++
                    }
                    Mode.PLAY -> {
                        val field = runCatching { PlayField.valueOf(fieldName) }.getOrNull() ?: return@MediaViewOptionsContent
                        val current = PlayViewPrefs.fields(context).toMutableSet()
                        if (isChecked) current.add(field) else current.remove(field)
                        PlayViewPrefs.setFields(context, current)
                        prefsRevision++
                    }
                    Mode.VAULT -> {
                        val field = runCatching { VaultField.valueOf(fieldName) }.getOrNull() ?: return@MediaViewOptionsContent
                        val current = vaultFields.toMutableSet()
                        if (isChecked) current.add(field) else current.remove(field)
                        vaultFields = current
                    }
                    Mode.VAULT_PICKER -> {
                        val field = runCatching { VaultPickerField.valueOf(fieldName) }.getOrNull() ?: return@MediaViewOptionsContent
                        val current = pickerFields.toMutableSet()
                        if (isChecked) current.add(field) else current.remove(field)
                        pickerFields = current
                    }
                }
            },
            onReset = {
                when (mode) {
                    Mode.DEVICE -> DeviceFilesPrefs.reset(context)
                    Mode.PLAY -> PlayViewPrefs.reset(context)
                    Mode.VAULT -> {
                        vaultLayout = VaultLayoutMode.GRID
                        vaultSort = VaultSortBy.DATE
                        vaultDescending = true
                        vaultFields = VaultSettings.DEFAULT_VISIBLE_FIELDS.toSet()
                    }
                    Mode.VAULT_PICKER -> {
                        pickerLayout = VaultLayoutMode.GRID
                        pickerSort = VaultPickerSortBy.DATE
                        pickerDescending = true
                        pickerFields = VaultSettings.DEFAULT_PICKER_VISIBLE_FIELDS.toSet()
                    }
                }
                changed = true
                prefsRevision++
            },
            onDone = {
                dismiss()
            },
            onCanScrollBackwardChanged = { canScrollUp ->
                (dialog as? com.google.android.material.bottomsheet.BottomSheetDialog)
                    ?.behavior?.isDraggable = !canScrollUp
            }
        )
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (changed) {
            val requestKey = when (mode) {
                Mode.DEVICE -> REQUEST_DEVICE
                Mode.PLAY -> REQUEST_PLAY
                Mode.VAULT -> REQUEST_VAULT
                Mode.VAULT_PICKER -> REQUEST_VAULT_PICKER
            }
            val result = Bundle().apply {
                when (mode) {
                    Mode.VAULT -> fillVaultResultBundle(this)
                    Mode.VAULT_PICKER -> fillPickerResultBundle(this)
                    else -> Unit
                }
            }
            setFragmentResult(requestKey, result)
        }
        super.onDismiss(dialog)
    }

    private fun fillVaultResultBundle(bundle: Bundle) {
        bundle.putString(RESULT_VAULT_LAYOUT, vaultLayout.name)
        bundle.putString(RESULT_VAULT_SORT, vaultSort.name)
        bundle.putBoolean(RESULT_VAULT_DESCENDING, vaultDescending)
        bundle.putStringArrayList(
            RESULT_VAULT_FIELDS,
            ArrayList(vaultFields.map { it.name })
        )
    }

    private fun fillPickerResultBundle(bundle: Bundle) {
        bundle.putString(RESULT_PICKER_LAYOUT, pickerLayout.name)
        bundle.putString(RESULT_PICKER_SORT, pickerSort.name)
        bundle.putBoolean(RESULT_PICKER_DESCENDING, pickerDescending)
        bundle.putStringArrayList(
            RESULT_PICKER_FIELDS,
            ArrayList(pickerFields.map { it.name })
        )
    }

    companion object {
        const val TAG = "MediaViewOptionsSheet"
        const val REQUEST_DEVICE = "device_view_options_changed"
        const val REQUEST_PLAY = "play_view_options_changed"
        const val REQUEST_VAULT = "vault_view_options_changed"
        const val REQUEST_VAULT_PICKER = "vault_picker_view_options_changed"

        const val RESULT_VAULT_LAYOUT = "vault_layout"
        const val RESULT_VAULT_SORT = "vault_sort"
        const val RESULT_VAULT_DESCENDING = "vault_descending"
        const val RESULT_VAULT_FIELDS = "vault_fields"

        const val RESULT_PICKER_LAYOUT = "picker_layout"
        const val RESULT_PICKER_SORT = "picker_sort"
        const val RESULT_PICKER_DESCENDING = "picker_descending"
        const val RESULT_PICKER_FIELDS = "picker_fields"

        private const val ARG_MODE = "mode"

        fun newInstance(mode: Mode): MediaViewOptionsSheet = MediaViewOptionsSheet().apply {
            arguments = Bundle().apply {
                putString(ARG_MODE, mode.name)
            }
        }

        fun newVaultInstance(settings: VaultSettings): MediaViewOptionsSheet =
            MediaViewOptionsSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, Mode.VAULT.name)
                    putString(RESULT_VAULT_LAYOUT, settings.layoutMode.name)
                    putString(RESULT_VAULT_SORT, settings.sortBy.name)
                    putBoolean(RESULT_VAULT_DESCENDING, settings.sortDescending)
                    putStringArrayList(
                        RESULT_VAULT_FIELDS,
                        ArrayList(settings.visibleFields.map { it.name })
                    )
                }
            }

        fun newVaultPickerInstance(settings: VaultSettings): MediaViewOptionsSheet =
            MediaViewOptionsSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_MODE, Mode.VAULT_PICKER.name)
                    putString(RESULT_PICKER_LAYOUT, settings.pickerLayoutMode.name)
                    putString(RESULT_PICKER_SORT, settings.pickerSortBy.name)
                    putBoolean(RESULT_PICKER_DESCENDING, settings.pickerSortDescending)
                    putStringArrayList(
                        RESULT_PICKER_FIELDS,
                        ArrayList(settings.pickerVisibleFields.map { it.name })
                    )
                }
            }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MediaViewOptionsContent(
    mode: MediaViewOptionsSheet.Mode,
    prefsRevision: Int,
    vaultLayout: VaultLayoutMode,
    vaultSort: VaultSortBy,
    vaultDescending: Boolean,
    vaultFields: Set<VaultField>,
    pickerLayout: VaultLayoutMode,
    pickerSort: VaultPickerSortBy,
    pickerDescending: Boolean,
    pickerFields: Set<VaultPickerField>,
    onDeviceShowModeChanged: (DeviceShowMode) -> Unit,
    onDeviceCarouselChanged: (Boolean) -> Unit,
    onLayoutChanged: (isGrid: Boolean) -> Unit,
    onSortChanged: (position: Int) -> Unit,
    onDescendingChanged: (Boolean) -> Unit,
    onFieldToggled: (fieldName: String, isChecked: Boolean) -> Unit,
    onReset: () -> Unit,
    onDone: () -> Unit,
    onCanScrollBackwardChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme

    val titleRes = when (mode) {
        MediaViewOptionsSheet.Mode.DEVICE -> R.string.device_view_options
        MediaViewOptionsSheet.Mode.PLAY -> R.string.play_view_options
        MediaViewOptionsSheet.Mode.VAULT, MediaViewOptionsSheet.Mode.VAULT_PICKER -> R.string.vault_view_options
    }

    val summaryRes = when (mode) {
        MediaViewOptionsSheet.Mode.DEVICE -> R.string.device_view_options_summary
        MediaViewOptionsSheet.Mode.PLAY -> R.string.play_view_options_summary
        MediaViewOptionsSheet.Mode.VAULT -> R.string.vault_view_options_summary
        MediaViewOptionsSheet.Mode.VAULT_PICKER -> R.string.vault_picker_view_options_summary
    }

    val fieldsSummaryRes = when (mode) {
        MediaViewOptionsSheet.Mode.VAULT -> R.string.vault_fields_summary
        MediaViewOptionsSheet.Mode.VAULT_PICKER -> R.string.vault_picker_fields_summary
        else -> R.string.device_fields_summary
    }

    val isGrid = remember(prefsRevision, mode, vaultLayout, pickerLayout) {
        when (mode) {
            MediaViewOptionsSheet.Mode.DEVICE -> DeviceFilesPrefs.layout(context) == DeviceLayoutMode.GRID
            MediaViewOptionsSheet.Mode.PLAY -> PlayViewPrefs.layout(context) == DeviceLayoutMode.GRID
            MediaViewOptionsSheet.Mode.VAULT -> vaultLayout == VaultLayoutMode.GRID
            MediaViewOptionsSheet.Mode.VAULT_PICKER -> pickerLayout == VaultLayoutMode.GRID
        }
    }

    val sortCategory: SortCategory = remember(prefsRevision, mode, vaultSort, pickerSort) {
        when (mode) {
            MediaViewOptionsSheet.Mode.DEVICE -> DeviceFilesPrefs.sort(context).category
            MediaViewOptionsSheet.Mode.PLAY -> PlayViewPrefs.sort(context).category
            MediaViewOptionsSheet.Mode.VAULT -> vaultSort.category
            MediaViewOptionsSheet.Mode.VAULT_PICKER -> pickerSort.category
        }
    }

    val isDescending = remember(prefsRevision, mode, vaultDescending, pickerDescending) {
        when (mode) {
            MediaViewOptionsSheet.Mode.DEVICE -> DeviceFilesPrefs.newestFirst(context)
            MediaViewOptionsSheet.Mode.PLAY -> PlayViewPrefs.descending(context)
            MediaViewOptionsSheet.Mode.VAULT -> vaultDescending
            MediaViewOptionsSheet.Mode.VAULT_PICKER -> pickerDescending
        }
    }

    val sortLabels = when (mode) {
        MediaViewOptionsSheet.Mode.DEVICE -> DeviceSort.entries.map { stringResource(it.labelRes) }
        MediaViewOptionsSheet.Mode.PLAY -> PlaySort.entries.map { stringResource(it.labelRes) }
        MediaViewOptionsSheet.Mode.VAULT -> VaultSortBy.entries.map { stringResource(it.labelRes) }
        MediaViewOptionsSheet.Mode.VAULT_PICKER -> VaultPickerSortBy.entries.map { stringResource(it.labelRes) }
    }

    val currentSortIndex = remember(prefsRevision, mode, vaultSort, pickerSort) {
        when (mode) {
            MediaViewOptionsSheet.Mode.DEVICE -> DeviceSort.entries.indexOf(DeviceFilesPrefs.sort(context)).coerceAtLeast(0)
            MediaViewOptionsSheet.Mode.PLAY -> PlaySort.entries.indexOf(PlayViewPrefs.sort(context)).coerceAtLeast(0)
            MediaViewOptionsSheet.Mode.VAULT -> VaultSortBy.entries.indexOf(vaultSort).coerceAtLeast(0)
            MediaViewOptionsSheet.Mode.VAULT_PICKER -> VaultPickerSortBy.entries.indexOf(pickerSort).coerceAtLeast(0)
        }
    }

    val (orderPrimaryRes, orderSecondaryRes) = SortOrderLabels.orderLabelRes(sortCategory)
    val isPrimary = SortOrderLabels.isPrimarySelected(sortCategory, isDescending)

    val scrollState = rememberScrollState()
    val nestedScrollInterop = rememberNestedScrollInteropConnection()
    LaunchedEffect(scrollState.canScrollBackward) {
        onCanScrollBackwardChanged(scrollState.canScrollBackward)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .nestedScroll(nestedScrollInterop)
            .verticalScroll(scrollState)
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // Drag handle bar (matches DownloadConfigSheet)
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(cs.primary.copy(alpha = 0.45f))
        )
        Spacer(modifier = Modifier.height(14.dp))

        // Header & Summary
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = cs.onSurface,
        )
        Text(
            text = stringResource(summaryRes),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )

        // Show Section (Mode.DEVICE only) — M3E Connected ButtonGroup
        if (mode == MediaViewOptionsSheet.Mode.DEVICE) {
            Spacer(modifier = Modifier.height(16.dp))
            ViewOptionsSectionLabel(stringResource(R.string.device_show_label))
            Spacer(modifier = Modifier.height(8.dp))

            val currentShowMode = remember(prefsRevision) { DeviceFilesPrefs.showMode(context) }
            val showModes = listOf(
                DeviceShowMode.ALL_FOLDERS to R.string.device_show_all_folders,
                DeviceShowMode.FILES to R.string.device_show_files,
                DeviceShowMode.FOLDERS to R.string.device_show_folders,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            ) {
                showModes.forEachIndexed { index, (showOption, labelRes) ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        showModes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = currentShowMode == showOption,
                        onCheckedChange = {
                            HapticUtil.performTabSelect(context, view)
                            onDeviceShowModeChanged(showOption)
                        },
                        modifier = Modifier.weight(1f),
                        shapes = shapes,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = cs.surfaceContainerHigh,
                            contentColor = cs.onSurfaceVariant,
                            checkedContainerColor = cs.primaryContainer,
                            checkedContentColor = cs.onPrimaryContainer,
                        ),
                    ) {
                        Text(
                            text = stringResource(labelRes),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            val showCarousel = remember(prefsRevision) { DeviceFilesPrefs.showCarousel(context) }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = cs.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            HapticUtil.performToggle(context, view)
                            onDeviceCarouselChanged(!showCarousel)
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.device_show_carousel),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface
                    )
                    YtdlSwitch(
                        checked = showCarousel,
                        onCheckedChange = onDeviceCarouselChanged
                    )
                }
            }
        }

        // Layout Section — M3E Connected ButtonGroup
        Spacer(modifier = Modifier.height(16.dp))
        ViewOptionsSectionLabel(stringResource(R.string.device_layout_label))
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            val layouts = listOf(
                Triple(false, R.string.list, R.drawable.ic_chapter_list),
                Triple(true, R.string.grid, R.drawable.ic_view_grid),
            )
            layouts.forEachIndexed { index, (gridOption, labelRes, iconRes) ->
                val shapes = if (index == 0) {
                    ButtonGroupDefaults.connectedLeadingButtonShapes()
                } else {
                    ButtonGroupDefaults.connectedTrailingButtonShapes()
                }
                ToggleButton(
                    checked = isGrid == gridOption,
                    onCheckedChange = {
                        HapticUtil.performTabSelect(context, view)
                        onLayoutChanged(gridOption)
                    },
                    modifier = Modifier.weight(1f),
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(
                        containerColor = cs.surfaceContainerHigh,
                        contentColor = cs.onSurfaceVariant,
                        checkedContainerColor = cs.primaryContainer,
                        checkedContentColor = cs.onPrimaryContainer,
                    ),
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = stringResource(labelRes), maxLines = 1)
                }
            }
        }

        // Sort Section — DownloadConfig-style selectable pills
        Spacer(modifier = Modifier.height(16.dp))
        ViewOptionsSectionLabel(stringResource(R.string.device_sort_label))
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            sortLabels.forEachIndexed { index, label ->
                SelectableOptionPill(
                    label = label,
                    selected = currentSortIndex == index,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onSortChanged(index)
                    }
                )
            }
        }

        // Context-aware Order Section — M3E Connected ButtonGroup
        Spacer(modifier = Modifier.height(16.dp))
        ViewOptionsSectionLabel(stringResource(R.string.device_order_label))
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            val orders = listOf(
                true to orderPrimaryRes,
                false to orderSecondaryRes,
            )
            orders.forEachIndexed { index, (primaryOption, labelRes) ->
                val shapes = if (index == 0) {
                    ButtonGroupDefaults.connectedLeadingButtonShapes()
                } else {
                    ButtonGroupDefaults.connectedTrailingButtonShapes()
                }
                ToggleButton(
                    checked = isPrimary == primaryOption,
                    onCheckedChange = {
                        HapticUtil.performTabSelect(context, view)
                        val desc = SortOrderLabels.descendingForButton(sortCategory, primaryOption)
                        onDescendingChanged(desc)
                    },
                    modifier = Modifier.weight(1f),
                    shapes = shapes,
                    colors = ToggleButtonDefaults.colors(
                        containerColor = cs.surfaceContainerHigh,
                        contentColor = cs.onSurfaceVariant,
                        checkedContainerColor = cs.primaryContainer,
                        checkedContentColor = cs.onPrimaryContainer,
                    ),
                ) {
                    Text(
                        text = stringResource(labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Fields Section — DownloadConfig-style pill toggles
        Spacer(modifier = Modifier.height(16.dp))
        ViewOptionsSectionLabel(stringResource(R.string.device_fields_label))
        Text(
            text = stringResource(fieldsSummaryRes),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
        )

        val currentDeviceFields = remember(prefsRevision) { DeviceFilesPrefs.fields(context) }
        val currentPlayFields = remember(prefsRevision) { PlayViewPrefs.fields(context) }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            when (mode) {
                MediaViewOptionsSheet.Mode.DEVICE -> {
                    DeviceField.entries.forEach { field ->
                        val isChecked = field in currentDeviceFields
                        SelectableOptionPill(
                            label = stringResource(field.labelRes),
                            selected = isChecked,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                onFieldToggled(field.name, !isChecked)
                            }
                        )
                    }
                }
                MediaViewOptionsSheet.Mode.PLAY -> {
                    PlayField.entries.forEach { field ->
                        val isChecked = field in currentPlayFields
                        SelectableOptionPill(
                            label = stringResource(field.labelRes),
                            selected = isChecked,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                onFieldToggled(field.name, !isChecked)
                            }
                        )
                    }
                }
                MediaViewOptionsSheet.Mode.VAULT -> {
                    VaultField.entries.forEach { field ->
                        val isChecked = field in vaultFields
                        SelectableOptionPill(
                            label = stringResource(field.labelRes),
                            selected = isChecked,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                onFieldToggled(field.name, !isChecked)
                            }
                        )
                    }
                }
                MediaViewOptionsSheet.Mode.VAULT_PICKER -> {
                    VaultPickerField.entries.forEach { field ->
                        val isChecked = field in pickerFields
                        SelectableOptionPill(
                            label = stringResource(field.labelRes),
                            selected = isChecked,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                onFieldToggled(field.name, !isChecked)
                            }
                        )
                    }
                }
            }
        }

        // Action Buttons: Reset & Done
        Spacer(modifier = Modifier.height(22.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    HapticUtil.performToggle(context, view)
                    onReset()
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
            ) {
                Text(stringResource(R.string.reset))
            }
            Button(
                onClick = {
                    HapticUtil.performTabSelect(context, view)
                    onDone()
                },
                modifier = Modifier.weight(1.4f),
                shape = RoundedCornerShape(20.dp),
            ) {
                Text(stringResource(R.string.done))
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun ViewOptionsSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SelectableOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) cs.primary.copy(alpha = 0.45f) else cs.outlineVariant.copy(alpha = 0.4f)
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selected) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = cs.onPrimaryContainer,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
