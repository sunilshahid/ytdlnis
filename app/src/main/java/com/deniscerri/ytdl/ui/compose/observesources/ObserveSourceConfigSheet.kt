package com.deniscerri.ytdl.ui.compose.observesources

import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesMonthlyConfig
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesWeeklyConfig
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.ui.compose.components.SingleChoiceDialog
import com.deniscerri.ytdl.ui.compose.components.YtdlBottomSheet
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.bouncyPressScale
import com.deniscerri.ytdl.ui.compose.downloadcard.SponsorBlockCategoriesDialog
import com.deniscerri.ytdl.ui.compose.downloadcard.SubtitleLanguageDialog
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.util.ObserveNetworkMode
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.vault.VaultRepository
import com.google.android.material.bottomsheet.BottomSheetBehavior
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Payload emitted when saving an Observe Source from [ObserveSourceConfigContent].
 */
data class ObserveSavePayload(
    val item: ObserveSourcesItem,
    val networkModeOverride: ObserveNetworkMode?,
    val useCookiesOverride: Boolean?,
    val runImmediately: Boolean,
)

private enum class EndsOption { NEVER, ON_DATE, AFTER_RUNS }

/**
 * Observe source configuration bottom sheet composable.
 * Combines Observe scheduling + YouTube Watch Later cookie preset + generic Download Config
 * (matching `DownloadConfigSheet`'s M3E segmented groups, scoped strictly to generic unfetched options).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObserveSourceConfigSheet(
    currentItem: ObserveSourcesItem?,
    initialType: DownloadType,
    downloadViewModel: DownloadViewModel,
    fragmentManager: FragmentManager,
    onDismiss: () -> Unit,
    onSave: (ObserveSourcesItem) -> Unit,
    modifier: Modifier = Modifier,
    presetWatchLater: Boolean = false,
    onSavePayload: ((ObserveSavePayload) -> Unit)? = null,
) {
    YtdlBottomSheet(onDismissRequest = onDismiss) {
        ObserveSourceConfigContent(
            currentItem = currentItem,
            initialType = initialType,
            downloadViewModel = downloadViewModel,
            fragmentManager = fragmentManager,
            onDismiss = onDismiss,
            onSave = onSave,
            modifier = modifier,
            presetWatchLater = presetWatchLater,
            onSavePayload = onSavePayload,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ObserveSourceConfigContent(
    currentItem: ObserveSourcesItem?,
    initialType: DownloadType,
    downloadViewModel: DownloadViewModel,
    fragmentManager: FragmentManager,
    onDismiss: () -> Unit,
    onSave: (ObserveSourcesItem) -> Unit,
    modifier: Modifier = Modifier,
    presetWatchLater: Boolean = false,
    onSavePayload: ((ObserveSavePayload) -> Unit)? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    val themeConfig by ThemeController.config.collectAsStateWithLifecycle()
    val reduceMotion = themeConfig.reduceMotion
    val sharedPreferences = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    val formatUtil = remember(context) { FormatUtil(context) }
    val scrollState = rememberScrollState()
    val nestedScrollInterop = rememberNestedScrollInteropConnection()

    LaunchedEffect(scrollState.canScrollBackward, view) {
        var parentView = view.parent
        while (parentView is android.view.View) {
            val lp = parentView.layoutParams as? CoordinatorLayout.LayoutParams
            val behavior = lp?.behavior as? BottomSheetBehavior<*>
            if (behavior != null) {
                if (behavior.state != BottomSheetBehavior.STATE_EXPANDED) {
                    behavior.skipCollapsed = true
                    behavior.state = BottomSheetBehavior.STATE_EXPANDED
                }
                behavior.isDraggable = !scrollState.canScrollBackward
                break
            }
            parentView = parentView.parent
        }
    }

    val vaultInitialized = remember(context) {
        runCatching { VaultRepository.isInitialized(context) }.getOrDefault(false)
    }
    val cookiesReady = remember(context) { ObserveNetworkGuard.hasCookiesConfigured(context) }
    val defaultInterval = remember(context) { ObserveNetworkGuard.getDefaultInterval(context) }
    val genericAudioFormats = remember(context) { formatUtil.getGenericAudioFormats(context.resources) }
    val genericVideoFormats = remember(context) { formatUtil.getGenericVideoFormats(context.resources) }

    val initialTemplate = remember(currentItem) {
        currentItem?.downloadItemTemplate ?: downloadViewModel.createDownloadItemFromResult(
            result = null,
            url = if (presetWatchLater) ObserveNetworkGuard.WATCH_LATER_URL else "",
            givenType = if (initialType == DownloadType.auto) {
                ObserveNetworkGuard.getDefaultDownloadType(context)
            } else initialType,
        )
    }

    // Source identity
    var title by remember {
        mutableStateOf(
            currentItem?.name
                ?: if (presetWatchLater) ObserveNetworkGuard.WATCH_LATER_DEFAULT_TITLE else ""
        )
    }
    var url by remember {
        mutableStateOf(
            currentItem?.url
                ?: if (presetWatchLater) ObserveNetworkGuard.WATCH_LATER_URL else ""
        )
    }
    val isWatchLater = ObserveNetworkGuard.isWatchLaterUrl(url)

    // Download type (Audio / Video / CMD only — no Auto)
    val initialResolvedType = remember(currentItem, initialType) {
        val raw = currentItem?.downloadItemTemplate?.type ?: initialType
        if (raw == DownloadType.auto) ObserveNetworkGuard.getDefaultDownloadType(context) else raw
    }
    var selectedType by remember { mutableStateOf(initialResolvedType) }

    // Quick tiles: Incognito & Private Vault
    val vaultStealthEnabled = com.deniscerri.ytdl.ui.compose.vault.rememberVaultStealthEnabled()
    var incognito by remember { mutableStateOf(initialTemplate.incognito) }
    var vaultMode by remember {
        mutableStateOf(
            when {
                currentItem != null -> currentItem.downloadItemTemplate.vaultMode
                vaultInitialized && !vaultStealthEnabled && initialResolvedType == DownloadType.video ->
                    ObserveNetworkGuard.isDefaultVaultTarget(context)
                else -> false
            }
        )
    }
    // Keep Vault restricted to Video downloads
    LaunchedEffect(selectedType) {
        if (selectedType != DownloadType.video && vaultMode) {
            vaultMode = false
        }
    }

    // Generic format selections (separate per Audio / Video so switching tabs preserves choice)
    var selectedAudioFormat by remember {
        mutableStateOf(
            if (initialTemplate.type == DownloadType.audio && initialTemplate.format.format_id.isNotBlank()) {
                genericAudioFormats.firstOrNull { it.format_id == initialTemplate.format.format_id }
                    ?: initialTemplate.format
            } else {
                genericAudioFormats.firstOrNull() ?: initialTemplate.format
            }
        )
    }
    var selectedVideoFormat by remember {
        mutableStateOf(
            if (initialTemplate.type == DownloadType.video && initialTemplate.format.format_id.isNotBlank()) {
                genericVideoFormats.firstOrNull { it.format_id == initialTemplate.format.format_id }
                    ?: initialTemplate.format
            } else {
                genericVideoFormats.firstOrNull() ?: initialTemplate.format
            }
        )
    }

    // Container & Audio bitrate
    var audioContainer by remember {
        mutableStateOf(
            if (initialTemplate.type == DownloadType.audio) {
                initialTemplate.container.takeIf { it.isNotBlank() && !it.equals("Default", true) }?.lowercase() ?: ""
            } else sharedPreferences.getString("audio_format", "").orEmpty().lowercase()
        )
    }
    var videoContainer by remember {
        mutableStateOf(
            if (initialTemplate.type == DownloadType.video) {
                initialTemplate.container.takeIf { it.isNotBlank() && !it.equals("Default", true) }?.lowercase() ?: ""
            } else sharedPreferences.getString("video_format", "").orEmpty().lowercase()
        )
    }
    var audioBitrate by remember {
        mutableStateOf(initialTemplate.audioPreferences.bitrate.removeSuffix("k").removeSuffix("K"))
    }

    // Audio options (STRICTLY basic lyrics toggles + thumbnails + chapters/sponsorblock)
    var embedLyrics by remember { mutableStateOf(initialTemplate.audioPreferences.embedLyrics) }
    var saveLrc by remember { mutableStateOf(initialTemplate.audioPreferences.saveLrc) }
    var audioEmbedThumb by remember { mutableStateOf(initialTemplate.audioPreferences.embedThumb) }
    var cropThumb by remember { mutableStateOf(initialTemplate.audioPreferences.cropThumb ?: false) }
    var audioSplitChapters by remember { mutableStateOf(initialTemplate.audioPreferences.splitByChapters) }

    // Video options (generic only — no cut, no crop, no multi-audio track picker, no live-wait)
    var embedSubs by remember { mutableStateOf(initialTemplate.videoPreferences.embedSubs) }
    var writeSubs by remember { mutableStateOf(initialTemplate.videoPreferences.writeSubs) }
    var writeAutoSubs by remember { mutableStateOf(initialTemplate.videoPreferences.writeAutoSubs) }
    var subsLanguages by remember { mutableStateOf(initialTemplate.videoPreferences.subsLanguages) }
    var videoEmbedThumb by remember { mutableStateOf(initialTemplate.videoPreferences.embedThumbnail) }
    var addChapters by remember { mutableStateOf(initialTemplate.videoPreferences.addChapters) }
    var videoSplitChapters by remember { mutableStateOf(initialTemplate.videoPreferences.splitByChapters) }
    var alsoDownloadAsAudio by remember { mutableStateOf(initialTemplate.videoPreferences.alsoDownloadAsAudio) }
    var removeAudio by remember { mutableStateOf(initialTemplate.videoPreferences.removeAudio) }
    var recodeVideo by remember { mutableStateOf(initialTemplate.videoPreferences.recodeVideo) }
    var compatibilityMode by remember { mutableStateOf(initialTemplate.videoPreferences.compatibilityMode) }

    // Shared DownloadItem output options
    var saveThumb by remember { mutableStateOf(initialTemplate.SaveThumb) }
    var sponsorBlockFilters by remember {
        val raw = if (initialTemplate.type == DownloadType.audio) {
            initialTemplate.audioPreferences.sponsorBlockFilters
        } else {
            initialTemplate.videoPreferences.sponsorBlockFilters
        }
        mutableStateOf(raw.filter { it.isNotBlank() })
    }
    var sponsorBlockEnabled by remember { mutableStateOf(sponsorBlockFilters.isNotEmpty()) }
    var downloadPath by remember { mutableStateOf(initialTemplate.downloadPath) }
    var customFileNameTemplate by remember { mutableStateOf(initialTemplate.customFileNameTemplate) }
    var extraCommands by remember { mutableStateOf(initialTemplate.extraCommands) }
    var customCommand by remember {
        mutableStateOf(
            if (initialTemplate.type == DownloadType.command) initialTemplate.format.format_note else ""
        )
    }

    // Schedule config
    var everyNr by remember {
        mutableStateOf(currentItem?.everyNr?.toString() ?: defaultInterval.first.toString())
    }
    var selectedCategory by remember {
        mutableStateOf(currentItem?.everyCategory ?: defaultInterval.second)
    }
    var everyTime by remember { mutableLongStateOf(currentItem?.everyTime ?: 0L) }
    var selectedDays by remember {
        mutableStateOf(currentItem?.weeklyConfig?.weekDays?.toSet() ?: emptySet())
    }
    var everyMonthDay by remember {
        mutableStateOf(
            currentItem?.monthlyConfig?.everyMonthDay?.toString()
                ?: Calendar.getInstance().get(Calendar.DAY_OF_MONTH).toString()
        )
    }
    var startsMonth by remember {
        mutableIntStateOf(
            currentItem?.monthlyConfig?.startsMonth
                ?: Calendar.getInstance().get(Calendar.MONTH)
        )
    }
    var startsTime by remember {
        mutableLongStateOf(
            if ((currentItem?.startsTime ?: 0L) > 0L) currentItem!!.startsTime
            else Calendar.getInstance().timeInMillis
        )
    }
    var endsOption by remember {
        mutableStateOf(
            when {
                (currentItem?.endsDate ?: 0L) > 0L -> EndsOption.ON_DATE
                (currentItem?.endsAfterCount ?: 0) > 0 -> EndsOption.AFTER_RUNS
                else -> EndsOption.NEVER
            }
        )
    }
    var endsDate by remember {
        mutableLongStateOf(
            if ((currentItem?.endsDate ?: 0L) > 0L) currentItem!!.endsDate
            else Calendar.getInstance().apply { add(Calendar.MONTH, 5) }.timeInMillis
        )
    }
    var endsAfterNr by remember {
        mutableStateOf(
            if ((currentItem?.endsAfterCount ?: 0) > 0) currentItem!!.endsAfterCount.toString()
            else "10"
        )
    }

    // Network override & cookies
    var networkModeOverride by remember {
        mutableStateOf(
            currentItem?.let { ObserveNetworkGuard.getSourceNetworkModeOverride(context, it.id) }
        )
    }
    var useCookiesForSource by remember {
        mutableStateOf(
            when {
                currentItem != null -> ObserveNetworkGuard.getSourceUseCookies(context, currentItem.id, currentItem.url)
                presetWatchLater -> true
                else -> ObserveNetworkGuard.isDefaultCookiesEnabled(context)
            }
        )
    }

    // Existing Observe behavior switches (preserved!)
    var retryMissingDownloads by remember { mutableStateOf(currentItem?.retryMissingDownloads ?: false) }
    var getOnlyNewUploads by remember {
        mutableStateOf(
            currentItem?.getOnlyNewUploads ?: ObserveNetworkGuard.isDefaultOnlyNewUploads(context)
        )
    }
    var syncWithSource by remember { mutableStateOf(currentItem?.syncWithSource ?: false) }

    // Modal sub-pickers
    var showFormatPicker by remember { mutableStateOf(false) }
    var showSponsorBlockDialog by remember { mutableStateOf(false) }
    var showSubtitleLangDialog by remember { mutableStateOf(false) }
    var showNetworkOverrideDialog by remember { mutableStateOf(false) }
    var editingTextField by remember { mutableStateOf<String?>(null) } // "path" | "filename" | "extra"

    // Validation
    val isTitleValid = title.isNotBlank()
    val isUrlValid = url.isNotBlank()
    val isEveryNrValid = (everyNr.toIntOrNull() ?: 0) > 0
    val isEveryTimeValid = when (selectedCategory) {
        ObserveSourcesRepository.EveryCategory.MINUTE, ObserveSourcesRepository.EveryCategory.HOUR -> true
        else -> everyTime > 0L
    }
    val isEndsValid = when (endsOption) {
        EndsOption.NEVER -> true
        EndsOption.ON_DATE -> endsDate > 0L
        EndsOption.AFTER_RUNS -> (endsAfterNr.toIntOrNull() ?: 0) > 0
    }
    val isValid = isTitleValid && isUrlValid && isEveryNrValid && isEveryTimeValid && isEndsValid

    fun buildAndEmitSave(runImmediately: Boolean) {
        val baseTemplate: DownloadItem = downloadViewModel.createDownloadItemFromResult(
            result = null,
            url = url.trim(),
            givenType = selectedType,
        )
        baseTemplate.url = url.trim()
        baseTemplate.type = selectedType
        baseTemplate.incognito = incognito || vaultMode
        baseTemplate.vaultMode = vaultMode && selectedType == DownloadType.video
        baseTemplate.SaveThumb = if (baseTemplate.vaultMode) false else saveThumb
        baseTemplate.customFileNameTemplate = customFileNameTemplate.trim()
        baseTemplate.extraCommands = extraCommands.trim()
        baseTemplate.downloadPath = downloadPath.trim().ifBlank {
            when (selectedType) {
                DownloadType.audio -> FileUtil.getDefaultAudioPath()
                DownloadType.video -> FileUtil.getDefaultVideoPath()
                else -> FileUtil.getDefaultCommandPath()
            }
        }
        val activeSb = if (sponsorBlockEnabled) ArrayList(sponsorBlockFilters) else arrayListOf()

        when (selectedType) {
            DownloadType.audio -> {
                baseTemplate.format = selectedAudioFormat.copy()
                baseTemplate.container = audioContainer.ifBlank { "Default" }
                baseTemplate.audioPreferences.embedLyrics = embedLyrics
                baseTemplate.audioPreferences.saveLrc = saveLrc
                baseTemplate.audioPreferences.embedTtml = true
                baseTemplate.audioPreferences.embedThumb = audioEmbedThumb
                baseTemplate.audioPreferences.cropThumb = cropThumb
                baseTemplate.audioPreferences.splitByChapters = audioSplitChapters
                baseTemplate.audioPreferences.bitrate = audioBitrate.takeIf { it.isNotBlank() }?.let { "${it}k" }.orEmpty()
                baseTemplate.audioPreferences.sponsorBlockFilters = activeSb
            }
            DownloadType.video -> {
                baseTemplate.format = selectedVideoFormat.copy()
                baseTemplate.container = videoContainer.ifBlank { "Default" }
                baseTemplate.videoPreferences.embedSubs = embedSubs
                baseTemplate.videoPreferences.writeSubs = writeSubs
                baseTemplate.videoPreferences.writeAutoSubs = writeAutoSubs
                baseTemplate.videoPreferences.subsLanguages = subsLanguages.ifBlank { ".*-orig" }
                baseTemplate.videoPreferences.embedThumbnail = videoEmbedThumb
                baseTemplate.videoPreferences.addChapters = addChapters
                baseTemplate.videoPreferences.splitByChapters = videoSplitChapters
                baseTemplate.videoPreferences.alsoDownloadAsAudio = alsoDownloadAsAudio && !baseTemplate.vaultMode
                baseTemplate.videoPreferences.removeAudio = removeAudio
                baseTemplate.videoPreferences.recodeVideo = recodeVideo
                baseTemplate.videoPreferences.compatibilityMode = compatibilityMode
                baseTemplate.videoPreferences.sponsorBlockFilters = activeSb
            }
            else -> {
                baseTemplate.format = baseTemplate.format.copy(
                    format_id = "command",
                    format_note = customCommand.trim(),
                )
                baseTemplate.container = ""
            }
        }

        val finalTemplate = if (baseTemplate.vaultMode) {
            com.deniscerri.ytdl.vault.download.VaultDownloadQueue.sanitizeForVaultStreaming(
                raw = baseTemplate,
                jobUuid = "",
            )
        } else {
            baseTemplate
        }

        val finalItem = ObserveSourcesItem(
            id = currentItem?.id ?: 0,
            name = title.trim(),
            url = url.trim(),
            downloadItemTemplate = finalTemplate,
            everyNr = everyNr.toIntOrNull() ?: 1,
            everyCategory = selectedCategory,
            everyTime = everyTime,
            weeklyConfig = if (selectedCategory == ObserveSourcesRepository.EveryCategory.WEEK) {
                ObserveSourcesWeeklyConfig(weekDays = selectedDays.toList())
            } else null,
            monthlyConfig = if (selectedCategory == ObserveSourcesRepository.EveryCategory.MONTH) {
                ObserveSourcesMonthlyConfig(
                    everyMonthDay = everyMonthDay.toIntOrNull() ?: 1,
                    startsMonth = startsMonth
                )
            } else null,
            status = ObserveSourcesRepository.SourceStatus.ACTIVE,
            startsTime = startsTime,
            endsDate = if (endsOption == EndsOption.ON_DATE) endsDate else 0L,
            endsAfterCount = if (endsOption == EndsOption.AFTER_RUNS) endsAfterNr.toIntOrNull() ?: 0 else 0,
            runCount = currentItem?.runCount ?: 0,
            getOnlyNewUploads = getOnlyNewUploads,
            syncWithSource = syncWithSource && !baseTemplate.vaultMode,
            retryMissingDownloads = retryMissingDownloads && !baseTemplate.vaultMode,
            alreadyProcessedLinks = currentItem?.alreadyProcessedLinks ?: mutableListOf(),
            ignoredLinks = if (!getOnlyNewUploads) mutableListOf() else currentItem?.ignoredLinks ?: mutableListOf()
        )

        val effectiveCookieOverride = if (ObserveNetworkGuard.isWatchLaterUrl(finalItem.url)) true else useCookiesForSource
        if (onSavePayload != null) {
            onSavePayload(
                ObserveSavePayload(
                    item = finalItem,
                    networkModeOverride = networkModeOverride,
                    useCookiesOverride = effectiveCookieOverride,
                    runImmediately = runImmediately,
                )
            )
        } else {
            if (finalItem.id > 0L) {
                ObserveNetworkGuard.setSourceNetworkModeOverride(context, finalItem.id, networkModeOverride)
                ObserveNetworkGuard.setSourceUseCookies(context, finalItem.id, effectiveCookieOverride)
            }
            onSave(finalItem)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(cs.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(nestedScrollInterop)
                .verticalScroll(scrollState)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 120.dp)
        ) {
            // Drag handle bar matching DownloadConfigSheet
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(bottom = 12.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(cs.onSurfaceVariant.copy(alpha = 0.32f))
            )

            // Header
            Text(
                text = stringResource(R.string.observe_sources),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = cs.onSurface
            )
            Text(
                text = "Generic template · checked on your network before downloading",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant
            )

            Spacer(Modifier.height(12.dp))

            // Quick YouTube Watch Later Preset / Status Banner
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isWatchLater) {
                    if (cookiesReady) cs.primaryContainer.copy(alpha = 0.72f)
                    else cs.errorContainer.copy(alpha = 0.75f)
                } else {
                    cs.surfaceContainerHigh
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable {
                        HapticUtil.performTabSelect(context, view)
                        if (!isWatchLater) {
                            url = ObserveNetworkGuard.WATCH_LATER_URL
                            if (title.isBlank()) title = ObserveNetworkGuard.WATCH_LATER_DEFAULT_TITLE
                            useCookiesForSource = true
                            Toast.makeText(
                                context,
                                if (cookiesReady) "Watch Later configured (using your cookies)"
                                else "Watch Later filled — add YouTube cookies in More → Cookies",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.baseline_cookie_24),
                        contentDescription = null,
                        tint = if (isWatchLater && !cookiesReady) cs.onErrorContainer else cs.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isWatchLater) "YouTube Watch Later (Cookie Sync)" else "Analyze YouTube Watch Later",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isWatchLater && !cookiesReady) cs.onErrorContainer else cs.onSurface,
                        )
                        Text(
                            text = when {
                                isWatchLater && cookiesReady -> "Cookies ready · uses --flat-playlist & tracks synced video IDs"
                                isWatchLater && !cookiesReady -> "No cookies found · sign in or import cookies in More → Cookies"
                                else -> "Tap to observe your private Watch Later playlist using cookies"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isWatchLater && !cookiesReady) cs.onErrorContainer else cs.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Source Title & URL
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(stringResource(R.string.title)) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = url,
                onValueChange = { newUrl ->
                    url = newUrl
                    if (ObserveNetworkGuard.isWatchLaterUrl(newUrl)) {
                        useCookiesForSource = true
                        if (title.isBlank()) title = ObserveNetworkGuard.WATCH_LATER_DEFAULT_TITLE
                    }
                },
                label = { Text("URL") },
                shape = RoundedCornerShape(16.dp),
                trailingIcon = {
                    if (url.isNotEmpty()) {
                        IconButton(onClick = { url = "" }) {
                            Icon(painter = painterResource(R.drawable.ic_delete_all), contentDescription = stringResource(R.string.clear))
                        }
                    } else {
                        IconButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            url = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        }) {
                            Icon(painter = painterResource(R.drawable.ic_clipboard), contentDescription = stringResource(R.string.paste))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )

            Spacer(Modifier.height(16.dp))

            // Download Type Selector (M3E Connected ButtonGroup matching DownloadConfigSheet — Audio / Video / CMD)
            val types = listOf(DownloadType.audio, DownloadType.video, DownloadType.command)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                types.forEachIndexed { index, type ->
                    val isSelected = selectedType == type
                    val label = when (type) {
                        DownloadType.audio -> stringResource(R.string.audio)
                        DownloadType.video -> stringResource(R.string.video)
                        else -> "CMD"
                    }
                    val iconRes = when (type) {
                        DownloadType.audio -> R.drawable.ic_music_rounded
                        DownloadType.video -> R.drawable.ic_video_rounded
                        else -> R.drawable.ic_terminal_rounded
                    }
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        types.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = isSelected,
                        onCheckedChange = {
                            HapticUtil.performTabSelect(context, view)
                            selectedType = type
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
                        Text(text = label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Quick Tiles matching DownloadConfigSheet: Incognito & Private Vault
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ObserveQuickTile(
                    iconRes = R.drawable.ic_incognito,
                    label = stringResource(R.string.incognito),
                    selected = incognito || vaultMode,
                    reduceMotion = reduceMotion,
                    onClick = {
                        HapticUtil.performToggle(context, view)
                        if (!vaultMode) incognito = !incognito
                    },
                    modifier = Modifier.weight(1f),
                )

                if (selectedType == DownloadType.video && !vaultStealthEnabled) {
                    ObserveQuickTile(
                        iconRes = R.drawable.ic_lock,
                        label = stringResource(R.string.private_vault),
                        selected = vaultMode,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performToggle(context, view)
                            if (!vaultInitialized) {
                                Toast.makeText(context, "Set up Private Vault in More → Vault first", Toast.LENGTH_SHORT).show()
                            } else {
                                vaultMode = !vaultMode
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Generic Download Options (matching DownloadConfigSheet M3E segmented groups, unfetched-safe)
            when (selectedType) {
                DownloadType.audio -> {
                    ObserveSectionHeader(title = "${stringResource(R.string.audio)} (Generic)")

                    ObserveGenericFormatPill(
                        format = selectedAudioFormat,
                        isAudio = true,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            showFormatPicker = true
                        },
                    )
                    Spacer(Modifier.height(10.dp))

                    ObserveSegmentedGroup {
                        ObserveRowSurface(reduceMotion = reduceMotion) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Text(
                                    text = "Container",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                ObserveConnectedOptions(
                                    options = listOf("", "mp3", "m4a", "opus", "flac"),
                                    selected = audioContainer,
                                    labelTransform = { if (it.isBlank()) "Auto" else it.uppercase() },
                                    onSelect = { audioContainer = it },
                                )
                            }
                        }

                        ObserveRowSurface(reduceMotion = reduceMotion) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.bitrate),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                ObserveConnectedOptions(
                                    options = listOf("", "320", "256", "192", "128"),
                                    selected = audioBitrate,
                                    labelTransform = { if (it.isBlank()) "Auto" else "${it}k" },
                                    onSelect = { audioBitrate = it },
                                )
                            }
                        }
                    }

                    // Basic Lyrics & Thumbnails (ONLY basic toggles — no advanced lyrics search/offset)
                    ObserveSectionHeader(title = "Lyrics & Thumbnails")
                    ObserveSegmentedGroup {
                        ObserveSwitchRow(
                            title = stringResource(R.string.embed_lyrics),
                            checked = embedLyrics,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { embedLyrics = it },
                        )
                        ObserveSwitchRow(
                            title = "Save .lrc sidecar",
                            checked = saveLrc,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { saveLrc = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.embed_thumb),
                            checked = audioEmbedThumb,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { audioEmbedThumb = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.save_thumb),
                            checked = saveThumb,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { saveThumb = it },
                        )
                        ObserveSwitchRow(
                            title = "Crop Thumbnail",
                            checked = cropThumb,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { cropThumb = it },
                        )
                    }

                    ObserveSectionHeader(title = "Chapters & SponsorBlock")
                    ObserveSegmentedGroup {
                        ObserveSwitchRow(
                            title = stringResource(R.string.split_by_chapters),
                            checked = audioSplitChapters,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { audioSplitChapters = it },
                        )
                        ObserveSponsorBlockRow(
                            enabled = sponsorBlockEnabled,
                            count = sponsorBlockFilters.size,
                            reduceMotion = reduceMotion,
                            onToggle = { sponsorBlockEnabled = it },
                            onPickCategories = { showSponsorBlockDialog = true },
                        )
                    }

                    ObserveSectionHeader(title = "Output")
                    ObserveSegmentedGroup {
                        ObserveActionRow(
                            title = "Save Folder",
                            summary = downloadPath.takeIf { it.isNotBlank() }?.let { FileUtil.formatPath(it) } ?: "Default Music folder",
                            iconRes = R.drawable.baseline_folder_24,
                            reduceMotion = reduceMotion,
                            onClick = { editingTextField = "path" },
                        )
                        ObserveActionRow(
                            title = stringResource(R.string.file_name_template),
                            summary = customFileNameTemplate.takeIf { it.isNotBlank() },
                            iconRes = R.drawable.ic_edit,
                            reduceMotion = reduceMotion,
                            onClick = { editingTextField = "filename" },
                        )
                        ObserveActionRow(
                            title = stringResource(R.string.extra_commands),
                            summary = extraCommands.takeIf { it.isNotBlank() },
                            iconRes = R.drawable.ic_terminal_rounded,
                            reduceMotion = reduceMotion,
                            onClick = { editingTextField = "extra" },
                        )
                    }
                }

                DownloadType.video -> {
                    ObserveSectionHeader(title = "${stringResource(R.string.video)} (Generic)")

                    ObserveGenericFormatPill(
                        format = selectedVideoFormat,
                        isAudio = false,
                        reduceMotion = reduceMotion,
                        onClick = {
                            HapticUtil.performTabSelect(context, view)
                            showFormatPicker = true
                        },
                    )
                    Spacer(Modifier.height(10.dp))

                    ObserveSegmentedGroup {
                        ObserveRowSurface(reduceMotion = reduceMotion) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Text(
                                    text = "Container",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                ObserveConnectedOptions(
                                    options = listOf("", "mp4", "mkv", "webm"),
                                    selected = videoContainer,
                                    labelTransform = { if (it.isBlank()) "Auto" else it.uppercase() },
                                    onSelect = { videoContainer = it },
                                )
                            }
                        }
                    }

                    val vaultDisabledLabel = if (vaultStealthEnabled) "Unavailable for encrypted target" else "Disabled in Private Vault"

                    ObserveSectionHeader(title = stringResource(R.string.subtitles))
                    ObserveSegmentedGroup {
                        ObserveRowSurface(
                            reduceMotion = reduceMotion,
                            enabled = !vaultMode,
                            onClick = {
                                HapticUtil.performToggle(context, view)
                                embedSubs = !embedSubs
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.embed_subtitles),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    val subSummary = if (vaultMode) {
                                        vaultDisabledLabel
                                    } else if (subsLanguages.isNotBlank()) {
                                        "Lang: $subsLanguages"
                                    } else null
                                    if (!subSummary.isNullOrBlank()) {
                                        Text(
                                            text = subSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        enabled = !vaultMode,
                                        onClick = { showSubtitleLangDialog = true }
                                    ) {
                                        Text("Languages")
                                    }
                                    YtdlSwitch(
                                        checked = embedSubs && !vaultMode,
                                        enabled = !vaultMode,
                                        onCheckedChange = { embedSubs = it }
                                    )
                                }
                            }
                        }
                        ObserveSwitchRow(
                            title = stringResource(R.string.save_subs),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = writeSubs && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { writeSubs = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.save_auto_subs),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = writeAutoSubs && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { writeAutoSubs = it },
                        )
                    }

                    ObserveSectionHeader(title = "Thumbnails & Chapters")
                    ObserveSegmentedGroup {
                        ObserveSwitchRow(
                            title = stringResource(R.string.embed_thumb),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = videoEmbedThumb && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { videoEmbedThumb = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.save_thumb),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = saveThumb && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { saveThumb = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.add_chapters),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = addChapters && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { addChapters = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.split_by_chapters),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = videoSplitChapters && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { videoSplitChapters = it },
                        )
                    }

                    ObserveSectionHeader(title = "SponsorBlock & Playback")
                    ObserveSegmentedGroup {
                        ObserveSponsorBlockRow(
                            enabled = sponsorBlockEnabled && !vaultMode,
                            count = sponsorBlockFilters.size,
                            reduceMotion = reduceMotion,
                            interactive = !vaultMode,
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            onToggle = { sponsorBlockEnabled = it },
                            onPickCategories = { showSponsorBlockDialog = true },
                        )
                        ObserveSwitchRow(
                            title = "Also Download As Audio",
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = alsoDownloadAsAudio && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { alsoDownloadAsAudio = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.remove_audio),
                            checked = removeAudio,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { removeAudio = it },
                        )
                        ObserveSwitchRow(
                            title = stringResource(R.string.recode_video),
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = recodeVideo && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { recodeVideo = it },
                        )
                        ObserveSwitchRow(
                            title = "Compatibility Mode",
                            subtitle = if (vaultMode) vaultDisabledLabel else null,
                            checked = compatibilityMode && !vaultMode,
                            enabled = !vaultMode,
                            reduceMotion = reduceMotion,
                            onCheckedChange = { compatibilityMode = it },
                        )
                    }

                    ObserveSectionHeader(title = "Output")
                    ObserveSegmentedGroup {
                        ObserveActionRow(
                            title = "Download Target",
                            summary = if (vaultMode) {
                                if (vaultStealthEnabled) "Encrypted Queue" else "Private Vault (Encrypted Queue)"
                            } else {
                                downloadPath.takeIf { it.isNotBlank() }?.let { FileUtil.formatPath(it) } ?: "Default Video folder"
                            },
                            iconRes = if (vaultMode && !vaultStealthEnabled) R.drawable.ic_lock else R.drawable.baseline_folder_24,
                            reduceMotion = reduceMotion,
                            enabled = !vaultMode,
                            onClick = { editingTextField = "path" },
                        )
                        ObserveActionRow(
                            title = stringResource(R.string.file_name_template),
                            summary = customFileNameTemplate.takeIf { it.isNotBlank() },
                            iconRes = R.drawable.ic_edit,
                            reduceMotion = reduceMotion,
                            enabled = !vaultMode,
                            onClick = { editingTextField = "filename" },
                        )
                        ObserveActionRow(
                            title = stringResource(R.string.extra_commands),
                            summary = extraCommands.takeIf { it.isNotBlank() },
                            iconRes = R.drawable.ic_terminal_rounded,
                            reduceMotion = reduceMotion,
                            enabled = !vaultMode,
                            onClick = { editingTextField = "extra" },
                        )
                    }
                }

                else -> {
                    ObserveSectionHeader(title = stringResource(R.string.command))
                    ObserveSegmentedGroup {
                        ObserveRowSurface(reduceMotion = reduceMotion) {
                            Box(modifier = Modifier.padding(14.dp)) {
                                OutlinedTextField(
                                    value = customCommand,
                                    onValueChange = { customCommand = it },
                                    label = { Text("Command Template / Options") },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 3,
                                    shape = RoundedCornerShape(16.dp),
                                )
                            }
                        }
                        ObserveActionRow(
                            title = "Save Folder",
                            summary = downloadPath.takeIf { it.isNotBlank() }?.let { FileUtil.formatPath(it) } ?: "Default Command folder",
                            iconRes = R.drawable.baseline_folder_24,
                            reduceMotion = reduceMotion,
                            onClick = { editingTextField = "path" },
                        )
                        ObserveActionRow(
                            title = stringResource(R.string.file_name_template),
                            summary = customFileNameTemplate.takeIf { it.isNotBlank() },
                            iconRes = R.drawable.ic_edit,
                            reduceMotion = reduceMotion,
                            onClick = { editingTextField = "filename" },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Schedule & Network Section
            ObserveSectionHeader(title = "Schedule & Network")

            val defaultNetLabel = remember(context) {
                val m = ObserveNetworkGuard.getDefaultNetworkMode(context)
                if (m == ObserveNetworkMode.HOME_WIFI) {
                    val ssid = ObserveNetworkGuard.getHomeWifiSsid(context)
                    if (ssid.isNotBlank()) "Home Wi-Fi ($ssid)" else m.label
                } else m.label
            }
            val currentNetSummary = networkModeOverride?.label ?: "Follow Observe Settings ($defaultNetLabel)"

            ObserveSegmentedGroup {
                ObserveActionRow(
                    title = "Network check rule",
                    summary = currentNetSummary,
                    iconRes = R.drawable.metered_networks,
                    reduceMotion = reduceMotion,
                    onClick = { showNetworkOverrideDialog = true },
                )

                ObserveRowSurface(reduceMotion = reduceMotion) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = everyNr,
                                onValueChange = { everyNr = it },
                                label = { Text(stringResource(R.string.every)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )

                            var catDropdownExpanded by remember { mutableStateOf(false) }
                            val categories = ObserveSourcesRepository.EveryCategory.entries
                            Box(modifier = Modifier.weight(1.5f)) {
                                val catLabel = stringResource(ObserveSourcesRepository.everyCategoryName[selectedCategory] ?: R.string.hours)
                                OutlinedTextField(
                                    value = catLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    shape = RoundedCornerShape(14.dp),
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = catDropdownExpanded) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .clickable { catDropdownExpanded = !catDropdownExpanded }
                                )
                                DropdownMenu(
                                    expanded = catDropdownExpanded,
                                    onDismissRequest = { catDropdownExpanded = false }
                                ) {
                                    categories.forEach { cat ->
                                        val label = stringResource(ObserveSourcesRepository.everyCategoryName[cat] ?: R.string.hours)
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = {
                                                selectedCategory = cat
                                                catDropdownExpanded = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (selectedCategory != ObserveSourcesRepository.EveryCategory.MINUTE &&
                            selectedCategory != ObserveSourcesRepository.EveryCategory.HOUR
                        ) {
                            Spacer(Modifier.height(10.dp))
                            val timeText = remember(everyTime) {
                                if (everyTime > 0L) {
                                    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "HHmm")
                                    SimpleDateFormat(pattern, Locale.getDefault()).format(everyTime)
                                } else ""
                            }
                            OutlinedButton(
                                onClick = {
                                    UiUtil.showTimePicker(fragmentManager, sharedPreferences) { cal ->
                                        everyTime = cal.timeInMillis
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(painter = painterResource(R.drawable.ic_clock), contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(text = if (timeText.isNotEmpty()) timeText else stringResource(R.string.time))
                            }
                        }

                        if (selectedCategory == ObserveSourcesRepository.EveryCategory.WEEK) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val cal = Calendar.getInstance().apply {
                                    set(Calendar.YEAR, 2024)
                                    set(Calendar.MONTH, Calendar.JANUARY)
                                    set(Calendar.DAY_OF_MONTH, 1)
                                }
                                for (i in 1..7) {
                                    val dayName = cal.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.SHORT, Locale.getDefault()) ?: ""
                                    FilterChip(
                                        selected = i in selectedDays,
                                        onClick = {
                                            selectedDays = if (i in selectedDays) selectedDays - i else selectedDays + i
                                        },
                                        label = { Text(dayName) }
                                    )
                                    cal.add(Calendar.DAY_OF_WEEK, 1)
                                }
                            }
                        }

                        if (selectedCategory == ObserveSourcesRepository.EveryCategory.MONTH) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = everyMonthDay,
                                onValueChange = { everyMonthDay = it },
                                label = { Text(stringResource(R.string.day_of_month)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }

                        Spacer(Modifier.height(10.dp))
                        val startDateText = remember(startsTime) {
                            val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy")
                            SimpleDateFormat(pattern, Locale.getDefault()).format(startsTime)
                        }
                        OutlinedButton(
                            onClick = {
                                UiUtil.showDatePickerOnly(fragmentManager) { cal -> startsTime = cal.timeInMillis }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(painter = painterResource(R.drawable.ic_clock), contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(text = "${stringResource(R.string.start_date)}: $startDateText")
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.ends),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurfaceVariant,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            RadioButton(selected = endsOption == EndsOption.NEVER, onClick = { endsOption = EndsOption.NEVER })
                            Text(stringResource(R.string.never), modifier = Modifier.padding(start = 4.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            RadioButton(selected = endsOption == EndsOption.ON_DATE, onClick = { endsOption = EndsOption.ON_DATE })
                            Text(stringResource(R.string.on), modifier = Modifier.padding(start = 4.dp))
                            if (endsOption == EndsOption.ON_DATE) {
                                Spacer(Modifier.width(8.dp))
                                val endDateText = remember(endsDate) {
                                    val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy")
                                    SimpleDateFormat(pattern, Locale.getDefault()).format(endsDate)
                                }
                                OutlinedButton(onClick = {
                                    UiUtil.showDatePickerOnly(fragmentManager) { cal -> endsDate = cal.timeInMillis }
                                }) { Text(endDateText) }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            RadioButton(selected = endsOption == EndsOption.AFTER_RUNS, onClick = { endsOption = EndsOption.AFTER_RUNS })
                            Text(stringResource(R.string.after), modifier = Modifier.padding(start = 4.dp))
                            if (endsOption == EndsOption.AFTER_RUNS) {
                                Spacer(Modifier.width(8.dp))
                                OutlinedTextField(
                                    value = endsAfterNr,
                                    onValueChange = { endsAfterNr = it },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.width(100.dp),
                                    singleLine = true,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Observe Behavior Toggles (ALL existing toggles preserved + Cookies toggle)
            val ruleVaultDisabled = if (vaultStealthEnabled) "Disabled for encrypted target" else "Disabled in Private Vault"
            ObserveSectionHeader(title = "Observe Rules")
            ObserveSegmentedGroup {
                ObserveSwitchRow(
                    title = stringResource(R.string.retry_missing_downloads),
                    subtitle = if (vaultMode) ruleVaultDisabled else null,
                    checked = retryMissingDownloads && !vaultMode,
                    enabled = !vaultMode,
                    reduceMotion = reduceMotion,
                    onCheckedChange = { retryMissingDownloads = it },
                )
                ObserveSwitchRow(
                    title = stringResource(R.string.get_new_uploads),
                    checked = getOnlyNewUploads,
                    reduceMotion = reduceMotion,
                    onCheckedChange = { getOnlyNewUploads = it },
                )
                ObserveSwitchRow(
                    title = stringResource(R.string.sync_with_source),
                    subtitle = if (vaultMode) ruleVaultDisabled else null,
                    checked = syncWithSource && !vaultMode,
                    enabled = !vaultMode,
                    reduceMotion = reduceMotion,
                    onCheckedChange = { syncWithSource = it },
                )
                ObserveSwitchRow(
                    title = "Use cookies when checking",
                    subtitle = if (isWatchLater) "Always enabled for YouTube Watch Later" else "Required for private playlists & age-restricted sources",
                    checked = useCookiesForSource || isWatchLater,
                    enabled = !isWatchLater,
                    reduceMotion = reduceMotion,
                    onCheckedChange = { useCookiesForSource = it },
                )
            }
        }

        // Sticky Bottom Gradient Bar matching DownloadConfigSheet (Cancel + Save + Save & Check)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0.00f to cs.surface.copy(alpha = 0.00f),
                        0.32f to cs.surface.copy(alpha = 0.94f),
                        1.00f to cs.surface,
                    )
                )
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onDismiss()
                    },
                    shape = CircleShape,
                    modifier = Modifier.weight(0.9f),
                ) {
                    Text(stringResource(R.string.cancel), maxLines = 1)
                }
                FilledTonalButton(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        buildAndEmitSave(runImmediately = false)
                    },
                    enabled = isValid,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (currentItem != null) stringResource(R.string.update) else stringResource(R.string.save),
                        maxLines = 1,
                    )
                }
                Button(
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        buildAndEmitSave(runImmediately = true)
                    },
                    enabled = isValid,
                    shape = CircleShape,
                    modifier = Modifier.weight(1.35f),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_download_rounded),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text("Save & Run", maxLines = 1, softWrap = false)
                }
            }
        }
    }

    // Generic Format Picker Bottom Sheet
    if (showFormatPicker) {
        val isAudio = selectedType == DownloadType.audio
        val formats = if (isAudio) genericAudioFormats else genericVideoFormats
        val activeFmt = if (isAudio) selectedAudioFormat else selectedVideoFormat
        YtdlBottomSheet(onDismissRequest = { showFormatPicker = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 4.dp, bottom = 20.dp)
            ) {
                Text(
                    text = if (isAudio) "Select Generic Audio Quality" else "Select Generic Video Quality",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Applied automatically when new videos are discovered",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .clip(RoundedCornerShape(24.dp)),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    formats.forEach { fmt ->
                        val isSel = fmt.format_id == activeFmt.format_id && fmt.format_note == activeFmt.format_note
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (isSel) cs.primaryContainer else cs.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    HapticUtil.performTabSelect(context, view)
                                    if (isAudio) selectedAudioFormat = fmt else selectedVideoFormat = fmt
                                    showFormatPicker = false
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fmt.format_note.ifBlank { fmt.format_id },
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSel) cs.onPrimaryContainer else cs.onSurface,
                                    )
                                    val detail = listOfNotNull(
                                        fmt.vcodec.takeIf { it.isNotBlank() && it != "none" },
                                        fmt.acodec.takeIf { it.isNotBlank() && it != "none" },
                                        fmt.container.takeIf { it.isNotBlank() }?.uppercase(),
                                    ).joinToString(" · ")
                                    if (detail.isNotBlank()) {
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isSel) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (isSel) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        tint = cs.onPrimaryContainer,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSponsorBlockDialog) {
        SponsorBlockCategoriesDialog(
            selectedFilters = sponsorBlockFilters,
            onConfirm = { picked ->
                sponsorBlockFilters = picked
                sponsorBlockEnabled = picked.isNotEmpty()
                showSponsorBlockDialog = false
            },
            onDismiss = { showSponsorBlockDialog = false },
        )
    }

    if (showSubtitleLangDialog) {
        SubtitleLanguageDialog(
            currentValue = subsLanguages,
            availableSubtitles = emptyList(),
            isUnfetched = true,
            onConfirm = { picked ->
                subsLanguages = picked
                showSubtitleLangDialog = false
            },
            onDismiss = { showSubtitleLangDialog = false },
        )
    }

    if (showNetworkOverrideDialog) {
        val options = listOf("Follow Observe Settings (Default)") + ObserveNetworkMode.entries.map { it.label }
        val selectedIdx = when (networkModeOverride) {
            null -> 0
            else -> ObserveNetworkMode.entries.indexOf(networkModeOverride) + 1
        }
        SingleChoiceDialog(
            title = "Network check rule",
            options = options,
            selectedIndex = selectedIdx,
            onSelect = { idx ->
                networkModeOverride = if (idx == 0) null else ObserveNetworkMode.entries.getOrNull(idx - 1)
                showNetworkOverrideDialog = false
            },
            onDismiss = { showNetworkOverrideDialog = false },
        )
    }

    editingTextField?.let { field ->
        val (dlgTitle, initVal, hint) = when (field) {
            "path" -> Triple("Save Folder", downloadPath, "Leave blank for default folder")
            "filename" -> Triple(stringResource(R.string.file_name_template), customFileNameTemplate, "%(title)s.%(ext)s")
            else -> Triple(stringResource(R.string.extra_commands), extraCommands, "--embed-metadata ...")
        }
        var textVal by remember(field, initVal) { mutableStateOf(initVal) }
        AlertDialog(
            onDismissRequest = { editingTextField = null },
            title = { Text(dlgTitle) },
            text = {
                OutlinedTextField(
                    value = textVal,
                    onValueChange = { textVal = it },
                    placeholder = { Text(hint) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = if (field == "extra") 3 else 1,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (field) {
                            "path" -> downloadPath = textVal.trim()
                            "filename" -> customFileNameTemplate = textVal.trim()
                            "extra" -> extraCommands = textVal.trim()
                        }
                        editingTextField = null
                    }
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { editingTextField = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ObserveQuickTile(
    @DrawableRes iconRes: Int,
    label: String,
    selected: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 28.dp else 14.dp,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "obsQuickTileCorner",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "obsQuickTileBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "obsQuickTileFg",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (!reduceMotion && selected) 1.08f else 1f,
        animationSpec = if (reduceMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "obsQuickTileScale",
    )

    Surface(
        modifier = modifier
            .height(48.dp)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .semantics {
                contentDescription = label
                role = Role.Switch
            },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        border = if (!selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        } else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                tint = contentColor,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ObserveSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 6.dp),
    )
}

@Composable
private fun ObserveSegmentedGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

@Composable
private fun ObserveRowSurface(
    reduceMotion: Boolean,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion, enabled = enabled && onClick != null),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (enabled && onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = ripple(bounded = true),
                            onClick = onClick,
                        )
                    } else Modifier
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun ObserveSwitchRow(
    title: String,
    checked: Boolean,
    reduceMotion: Boolean,
    subtitle: String? = null,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    ObserveRowSurface(
        reduceMotion = reduceMotion,
        enabled = enabled,
        onClick = {
            HapticUtil.performToggle(context, view)
            onCheckedChange(!checked)
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            YtdlSwitch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
private fun ObserveActionRow(
    title: String,
    summary: String?,
    @DrawableRes iconRes: Int,
    reduceMotion: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    ObserveRowSurface(
        reduceMotion = reduceMotion,
        enabled = enabled,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            onClick()
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ObserveSponsorBlockRow(
    enabled: Boolean,
    count: Int,
    reduceMotion: Boolean,
    interactive: Boolean = true,
    subtitle: String? = null,
    onToggle: (Boolean) -> Unit,
    onPickCategories: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    ObserveRowSurface(
        reduceMotion = reduceMotion,
        enabled = interactive,
        onClick = {
            HapticUtil.performToggle(context, view)
            onToggle(!enabled)
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sponsorblock),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                val desc = subtitle ?: if (enabled && count > 0) "$count active" else null
                if (!desc.isNullOrBlank()) {
                    Text(
                        text = desc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = interactive,
                    onClick = {
                        HapticUtil.performTabSelect(context, view)
                        onPickCategories()
                    }
                ) { Text("Categories") }
                YtdlSwitch(checked = enabled, enabled = interactive, onCheckedChange = onToggle)
            }
        }
    }
}

@Composable
private fun ObserveGenericFormatPill(
    format: Format,
    isAudio: Boolean,
    reduceMotion: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .bouncyPressScale(interactionSource, reduceMotion = reduceMotion)
            .clip(RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(if (isAudio) R.drawable.ic_music_rounded else R.drawable.ic_video_rounded),
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = format.format_note.ifBlank { format.format_id.ifBlank { stringResource(R.string.best_quality) } },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = cs.onSurface,
                )
                Text(
                    text = "Generic quality · tap to change",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = cs.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ObserveConnectedOptions(
    options: List<String>,
    selected: String,
    labelTransform: (String) -> String,
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { idx, opt ->
            val isSel = selected.equals(opt, ignoreCase = true)
            val shapes = when (idx) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            ToggleButton(
                checked = isSel,
                onCheckedChange = {
                    HapticUtil.performTabSelect(context, view)
                    onSelect(opt)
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
                    text = labelTransform(opt),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
