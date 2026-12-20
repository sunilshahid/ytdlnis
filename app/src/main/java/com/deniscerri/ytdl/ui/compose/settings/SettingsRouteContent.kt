package com.deniscerri.ytdl.ui.compose.settings

import android.annotation.SuppressLint
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.core.text.TextUtilsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.preference.PreferenceManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.auth.YouTubeSessionEngine
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.database.models.GithubRelease
import com.deniscerri.ytdl.database.models.PackageItem
import com.deniscerri.ytdl.database.models.YoutubeGeneratePoTokenItem
import com.deniscerri.ytdl.database.models.YoutubePlayerClientItem
import com.deniscerri.ytdl.database.models.YoutubePoTokenItem
import com.deniscerri.ytdl.database.viewmodel.DownloadViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.database.viewmodel.SettingsViewModel
import com.deniscerri.ytdl.database.viewmodel.YTDLPViewModel
import com.deniscerri.ytdl.ui.compose.potoken.BgUtilsSectionState
import com.deniscerri.ytdl.ui.compose.potoken.GeneratePoTokenUrlSheet
import com.deniscerri.ytdl.ui.compose.potoken.GenerateYoutubePoTokensScreen
import com.deniscerri.ytdl.ui.compose.potoken.ManualSectionState
import com.deniscerri.ytdl.ui.compose.potoken.PolicySectionState
import com.deniscerri.ytdl.ui.compose.theme.ThemeConfig
import com.deniscerri.ytdl.ui.compose.theme.ThemeController
import com.deniscerri.ytdl.ui.compose.updating.ChangelogScreen
import com.deniscerri.ytdl.ui.compose.updating.PackageReleaseSheetState
import com.deniscerri.ytdl.ui.compose.updating.PackageReleasesSheet
import com.deniscerri.ytdl.ui.compose.updating.PackageRowState
import com.deniscerri.ytdl.ui.compose.updating.PackagesScreen
import com.deniscerri.ytdl.ui.compose.youtubeclients.YoutubePlayerClientSheet
import com.deniscerri.ytdl.ui.compose.youtubeclients.YoutubePlayerClientsScreen
import com.deniscerri.ytdl.ui.more.settings.TranslatorsDialog
import com.deniscerri.ytdl.ui.more.settings.advanced.generateyoutubepotokens.webview.PoTokenWebViewLoginActivity
import com.deniscerri.ytdl.ui.play.device.DeviceFilesPrefs
import com.deniscerri.ytdl.util.AlarmScheduler
import com.deniscerri.ytdl.util.BackupSettingsUtil
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.DefaultPreferences
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.TemporaryFilesUtil
import com.deniscerri.ytdl.util.TemporaryFilesUtil.Category
import com.deniscerri.ytdl.util.ThemeUtil
import com.deniscerri.ytdl.util.UiUtil
import com.deniscerri.ytdl.util.UpdateUtil
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenCoordinator
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenFormatting
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenPolicy
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenSource
import com.deniscerri.ytdl.work.MoveCacheFilesWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Pure-Compose Settings router with [SharedTransitionLayout] so tapping any Bento card
 * smoothly expands and morphs it into its full category screen and shrinks back on back navigation.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SettingsRouteContent(
    currentRoute: SettingsRoute,
    installLauncher: ActivityResultLauncher<Intent>,
    onNavigate: (SettingsRoute) -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val config by ThemeController.config.collectAsStateWithLifecycle()

    SharedTransitionLayout(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = currentRoute,
            transitionSpec = {
                if (config.reduceMotion) {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                } else if (targetState.bentoId != null || initialState.bentoId != null) {
                    fadeIn(tween(240)) togetherWith fadeOut(tween(180))
                } else {
                    (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 6 }) togetherWith
                        (fadeOut(tween(180)) + slideOutHorizontally(tween(200)) { -it / 6 })
                }
            },
            label = "SettingsRouteTransition",
        ) { route ->
            CompositionLocalProvider(
                LocalSettingsSharedTransitionScope provides this@SharedTransitionLayout,
                LocalSettingsAnimatedVisibilityScope provides this@AnimatedContent,
            ) {
                val bentoModifier = if (route.bentoId != null) {
                    Modifier.sharedBounds(
                        sharedContentState = rememberSharedContentState(key = "bento_${route.bentoId}"),
                        animatedVisibilityScope = this@AnimatedContent,
                        resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(
                            contentScale = ContentScale.FillWidth,
                            alignment = Alignment.TopCenter,
                        ),
                    )
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(bentoModifier)
                ) {
                    when (route) {
                        SettingsRoute.MAIN -> MainSettingsRoute(
                            onNavigate = onNavigate,
                            onOpenSearch = onOpenSearch,
                        )
                        SettingsRoute.APPEARANCE -> AppearanceSettingsRoute()
                        SettingsRoute.GENERAL -> GeneralSettingsRoute()
                        SettingsRoute.PLAYER -> PlayerSettingsRoute()
                        SettingsRoute.FOLDERS -> FolderSettingsRoute(
                            onNavigateTemporaryFiles = { onNavigate(SettingsRoute.TEMPORARY_FILES) },
                        )
                        SettingsRoute.TEMPORARY_FILES -> TemporaryFilesRoute()
                        SettingsRoute.DOWNLOADS -> DownloadSettingsRoute(
                            onNavigateObserveSettings = { onNavigate(SettingsRoute.OBSERVE_SOURCES) },
                        )
                        SettingsRoute.OBSERVE_SOURCES -> ObserveSourcesSettingsRoute()
                        SettingsRoute.PROCESSING -> ProcessingSettingsRoute()
                        SettingsRoute.UPDATING -> UpdateSettingsRoute(
                            onNavigate = onNavigate,
                        )
                        SettingsRoute.APP_UPDATE -> AppUpdateRoute(
                            installLauncher = installLauncher,
                            onNavigateChangelog = { onNavigate(SettingsRoute.CHANGELOG) },
                        )
                        SettingsRoute.CHANGELOG -> ChangelogRoute()
                        SettingsRoute.YTDLP_UPDATE -> YtdlpUpdateRoute()
                        SettingsRoute.PACKAGES -> PackagesRoute(
                            installLauncher = installLauncher,
                        )
                        SettingsRoute.ADVANCED -> AdvancedSettingsRoute(
                            onNavigate = onNavigate,
                        )
                        SettingsRoute.PLAYER_CLIENTS -> YoutubePlayerClientsRoute()
                        SettingsRoute.GENERATE_PO_TOKENS -> GeneratePoTokensRoute()
                        SettingsRoute.BACKUP_RESTORE -> BackupSettingsRoute()
                        SettingsRoute.ABOUT -> AboutSettingsRoute()
                    }
                }
            }
        }
    }
}

@Composable
private fun MainSettingsRoute(
    onNavigate: (SettingsRoute) -> Unit,
    onOpenSearch: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    val state = remember(prefs) {
        val isRtl = TextUtilsCompat.getLayoutDirectionFromLocale(LocaleUtil.currentLocale()) == View.LAYOUT_DIRECTION_RTL
        val sep = if (isRtl) "،" else ","
        MainSettingsUiState(
            appearanceSummary = "${context.getString(R.string.Theme)}$sep ${context.getString(R.string.accents)}$sep ${context.getString(R.string.app_icon)}",
            generalSummary = "${if (Build.VERSION.SDK_INT < 33) context.getString(R.string.language) + "$sep " else ""}${context.getString(R.string.preferred_search_engine)}$sep ${context.getString(R.string.preferred_home_screen)}",
            playerSummary = "${context.getString(R.string.device_files_title)}$sep ${context.getString(R.string.lyrics)}",
            foldersSummary = "${context.getString(R.string.music_directory)}$sep ${context.getString(R.string.video_directory)}$sep ${context.getString(R.string.command_directory)}",
            downloadingSummary = "${context.getString(R.string.quick_download)}$sep ${context.getString(R.string.concurrent_downloads)}$sep ${context.getString(R.string.limit_rate)}",
            processingSummary = "${context.getString(R.string.sponsorblock)}$sep ${context.getString(R.string.embed_subtitles)}$sep ${context.getString(R.string.add_chapters)}",
            updatingSummary = "${context.getString(R.string.update_ytdl)}$sep ${context.getString(R.string.update_app)}",
            advancedSummary = "PO Token$sep ${context.getString(R.string.other_youtube_extractor_args)}",
            automaticBackup = prefs.getBoolean("automatic_backup", true),
            backupPath = FileUtil.formatPath(FileUtil.getBackupPath(context)),
            packageName = BuildConfig.APPLICATION_ID,
        )
    }
    MainSettingsScreen(
        state = state,
        onAppearanceClick = { onNavigate(SettingsRoute.APPEARANCE) },
        onGeneralClick = { onNavigate(SettingsRoute.GENERAL) },
        onPlayerClick = { onNavigate(SettingsRoute.PLAYER) },
        onFoldersClick = { onNavigate(SettingsRoute.FOLDERS) },
        onDownloadingClick = { onNavigate(SettingsRoute.DOWNLOADS) },
        onProcessingClick = { onNavigate(SettingsRoute.PROCESSING) },
        onUpdatingClick = { onNavigate(SettingsRoute.UPDATING) },
        onAdvancedClick = { onNavigate(SettingsRoute.ADVANCED) },
        onBackupRestoreClick = { onNavigate(SettingsRoute.BACKUP_RESTORE) },
        onAboutClick = { onNavigate(SettingsRoute.ABOUT) },
        onSearchClick = onOpenSearch,
    )
}

@Composable
private fun AppearanceSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    AppearanceSettingsScreen(
        onOpenIconPicker = null,
        onReset = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit {
                listOf(
                    "app_language", "ytdlnis_theme", "ytdlnis_icon", "theme_accent",
                    "custom_palette_seed", "custom_palettes", "material_you", "app_font",
                    "high_contrast", "haptics_enabled", "smooth_motion", "reduce_motion",
                    "glass_dock", "fullscreen_mode", "compact_mode", "hide_thumbnails",
                    "modify_download_card", "display_over_apps",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetAppearance(activity)
            ThemeController.update { ThemeConfig() }
            ThemeUtil.updateThemes()
            activity.recreate()
        },
    )
}

@Composable
private fun GeneralSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val scope = rememberCoroutineScope()
    val resultViewModel = remember(activity) {
        ViewModelProvider(activity)[ResultViewModel::class.java]
    }
    GeneralSettingsScreen(
        onOpenNavBarOptions = null,
        onReset = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit {
                listOf(
                    "history_quick_action", "locale", "navigation_bar", "label_visibility",
                    "search_engine", "check_clipboard_home", "search_suggestions", "swipe_gesture",
                    "swipe_gestures_download_card", "show_terminal", "show_quick_download_share",
                    "show_count_downloads", "write_ytdlp_terminal", "recommendations_home",
                    "custom_home_recommendation_url", "api_key", "youtube_data_fetching_extractor",
                    "formats_source", "use_itemurl_instead_playlisturl",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetGeneral(activity)
            scope.launch {
                withContext(Dispatchers.IO) {
                    resultViewModel.deleteAll()
                }
                activity.recreate()
            }
        },
    )
}

@Composable
private fun PlayerSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.recoverCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val path = DeviceFilesPrefs.relativePathFromTreeUri(uri)
            val name = DeviceFilesPrefs.folderNameForPath(activity, path)
            DeviceFilesPrefs.setFolder(activity, uri, path, name)
            activity.recreate()
        }
    }

    PlayerSettingsScreen(
        onSelectDeviceFolder = {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            folderPickerLauncher.launch(intent)
        },
        onReset = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit {
                listOf(
                    "resume_video_playback", "resume_banner_duration_sec", "video_player_saved_brightness",
                    "scrub_preview_mini", "show_device_files", "lyrics_text_color",
                    "lyrics_prefer_word_sync", "lyrics_provider_betterlyrics",
                    "lyrics_provider_lyricsplus", "lyrics_provider_lrclib",
                    "lyrics_provider_youtube_subs",
                ).forEach { remove(it) }
            }
            DeviceFilesPrefs.clearFolder(activity)
            DefaultPreferences.resetPlayer(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun FolderSettingsRoute(
    onNavigateTemporaryFiles: () -> Unit,
) {
    val activity = LocalContext.current as AppCompatActivity
    var temporaryFilesSize by remember { mutableStateOf("") }
    var pendingFolderKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val total = withContext(Dispatchers.IO) {
            Category.entries.sumOf { TemporaryFilesUtil.getSize(activity, it) }
        }
        temporaryFilesSize = TemporaryFilesUtil.formatSize(total)
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val key = pendingFolderKey ?: return@rememberLauncherForActivityResult
        pendingFolderKey = null
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit { putString(key, uri.toString()) }
            activity.recreate()
        }
    }

    fun pickDirectory(key: String) {
        pendingFolderKey = key
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        folderPickerLauncher.launch(intent)
    }

    FolderSettingsScreen(
        onSelectMusicPath = { pickDirectory("music_path") },
        onSelectVideoPath = { pickDirectory("video_path") },
        onSelectCommandPath = { pickDirectory("command_path") },
        onSelectCachePath = {
            UiUtil.showGenericConfirmDialog(
                activity,
                activity.getString(R.string.cache_directory),
                activity.getString(R.string.cache_directory_warning),
            ) {
                pickDirectory("cache_path")
            }
        },
        onEditFilenameTemplateVideo = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            val current = prefs.getString("file_name_template", "%(uploader).30B - %(title).170B").orEmpty()
            UiUtil.showFilenameTemplateDialog(
                activity,
                current,
                "${activity.getString(R.string.file_name_template)} [${activity.getString(R.string.video)}]",
            ) { newTemplate ->
                prefs.edit { putString("file_name_template", newTemplate) }
                activity.recreate()
            }
        },
        onEditFilenameTemplateAudio = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            val current = prefs.getString("file_name_template_audio", "%(uploader).30B - %(title).170B").orEmpty()
            UiUtil.showFilenameTemplateDialog(
                activity,
                current,
                "${activity.getString(R.string.file_name_template)} [${activity.getString(R.string.audio)}]",
            ) { newTemplate ->
                prefs.edit { putString("file_name_template_audio", newTemplate) }
                activity.recreate()
            }
        },
        onNavigateTemporaryFiles = onNavigateTemporaryFiles,
        temporaryFilesSizeText = temporaryFilesSize,
        onReset = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit {
                listOf(
                    "music_path", "video_path", "command_path", "cache_path",
                    "check_available_storage", "cache_downloads", "no_part", "keep_cache",
                    "file_name_template", "file_name_template_audio", "save_subdirectory",
                    "trim_filenames", "restrict_filenames",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetFolders(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun TemporaryFilesRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var totalSize by remember { mutableStateOf("") }
    var categorySizes by remember { mutableStateOf<Map<Category, String>>(emptyMap()) }
    var hasFilesToClear by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTrigger) {
        val sizes = withContext(Dispatchers.IO) {
            Category.entries.associateWith { TemporaryFilesUtil.getSize(activity, it) }
        }
        val total = sizes.values.sum()
        totalSize = TemporaryFilesUtil.formatSize(total)
        categorySizes = sizes.mapValues { TemporaryFilesUtil.formatSize(it.value) }
        hasFilesToClear = total > 0L
    }

    fun executeClear(categories: List<Category>) {
        scope.launch {
            withContext(Dispatchers.IO) {
                categories.forEach { TemporaryFilesUtil.clear(activity, it) }
            }
            refreshTrigger++
        }
    }

    fun clearCategories(categories: List<Category>, title: String) {
        scope.launch {
            val size = withContext(Dispatchers.IO) {
                categories.sumOf { TemporaryFilesUtil.getSize(activity, it) }
            }
            UiUtil.showGenericConfirmDialog(
                activity,
                title,
                activity.getString(R.string.clear_temporary_files_confirm, TemporaryFilesUtil.formatSize(size)),
            ) {
                scope.launch {
                    if (categories.any { it.needsIdleDownloads }) {
                        val downloadViewModel = ViewModelProvider(activity)[DownloadViewModel::class.java]
                        val activeCount = withContext(Dispatchers.IO) {
                            downloadViewModel.getActiveDownloads().size
                        }
                        if (activeCount > 0) {
                            UiUtil.showGenericConfirmDialog(
                                activity,
                                activity.getString(R.string.active_downloads_warning_title),
                                activity.getString(R.string.active_downloads_warning),
                            ) {
                                executeClear(categories)
                            }
                            return@launch
                        }
                    }
                    executeClear(categories)
                }
            }
        }
    }

    TemporaryFilesSettingsScreen(
        totalSize = totalSize,
        categorySizes = categorySizes,
        onClearCategory = { category -> clearCategories(listOf(category), activity.getString(category.title)) },
        onMoveCache = {
            val workRequest = OneTimeWorkRequestBuilder<MoveCacheFilesWorker>()
                .addTag("cacheFiles")
                .build()
            WorkManager.getInstance(activity).beginUniqueWork(
                System.currentTimeMillis().toString(),
                ExistingWorkPolicy.KEEP,
                workRequest,
            ).enqueue()
            WorkManager.getInstance(activity)
                .getWorkInfosByTagLiveData("cacheFiles")
                .observe(lifecycleOwner) { list ->
                    if (!list.isNullOrEmpty() && list.first().state == WorkInfo.State.SUCCEEDED) {
                        refreshTrigger++
                    }
                }
        },
        onClearAll = { clearCategories(Category.entries, activity.getString(R.string.clear_everything)) },
        hasFilesToClear = hasFilesToClear,
    )
}

@Composable
private fun DownloadSettingsRoute(
    onNavigateObserveSettings: () -> Unit,
) {
    val activity = LocalContext.current as AppCompatActivity
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    fun readDelayText(): String {
        val parts = prefs.getString("download_delay", "0-0")?.split("-")?.mapNotNull { it.toFloatOrNull() }
            ?: listOf(0f, 0f)
        val first = parts.getOrElse(0) { 0f }
        val second = parts.getOrElse(1) { 0f }
        return if (first == 0f && second == 0f) activity.getString(R.string.no_delay) else "${first}s - ${second}s"
    }

    var downloadDelayText by remember { mutableStateOf(readDelayText()) }

    val archivePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            prefs.edit { putString("download_archive_path", uri.toString()) }
            activity.recreate()
        }
    }

    DownloadSettingsScreen(
        onSelectDownloadDelay = {
            UiUtil.showDownloadDelayDialog(
                activity,
                prefs,
                rangeSelected = { res ->
                    prefs.edit { putString("download_delay", "${res.first}-${res.second}") }
                    downloadDelayText = readDelayText()
                },
                resetSelected = {
                    prefs.edit { putString("download_delay", "0-0") }
                    downloadDelayText = readDelayText()
                },
            )
        },
        downloadDelayText = downloadDelayText,
        onSelectArchivePath = {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            archivePickerLauncher.launch(intent)
        },
        onSelectScheduleStart = {
            val scheduler = AlarmScheduler(activity)
            UiUtil.showTimePicker(activity.supportFragmentManager, prefs) { cal ->
                val formatted = String.format(
                    Locale.US,
                    "%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                )
                prefs.edit { putString("schedule_start", formatted) }
                scheduler.schedule()
                activity.recreate()
            }
        },
        onSelectScheduleEnd = {
            val scheduler = AlarmScheduler(activity)
            UiUtil.showTimePicker(activity.supportFragmentManager, prefs) { cal ->
                val formatted = String.format(
                    Locale.US,
                    "%02d:%02d",
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                )
                prefs.edit { putString("schedule_end", formatted) }
                scheduler.schedule()
                activity.recreate()
            }
        },
        onOpenObserveSettings = onNavigateObserveSettings,
        onReset = {
            prefs.edit {
                listOf(
                    "incognito", "download_card", "quick_download", "prevent_duplicate_downloads",
                    "download_delay", "download_archive_path", "metered_networks", "force_ipv4",
                    "use_cookies", "proxy", "preferred_download_type", "remember_download_type",
                    "concurrent_fragments", "concurrent_downloads", "limit_rate", "buffer_size",
                    "socket_timeout", "aria2", "log_downloads", "cleanup_leftover_downloads",
                    "retries", "fragment_retries", "use_alarm_for_scheduling", "use_scheduler",
                    "schedule_start", "schedule_end",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetDownloading(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun ObserveSourcesSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    ObserveSourcesSettingsScreen(
        onReset = {
            com.deniscerri.ytdl.util.ObserveNetworkGuard.resetObserveSettings(activity)
            Toast.makeText(activity, activity.getString(R.string.reset), Toast.LENGTH_SHORT).show()
        },
    )
}

@Composable
private fun ProcessingSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    fun readBitrateSummary(): String {
        val currentBitrate = prefs.getString("audio_bitrate", "").orEmpty()
        val entries = activity.resources.getStringArray(R.array.audio_bitrate)
        val entryValues = activity.resources.getStringArray(R.array.audio_bitrate_values)
        val idx = entryValues.indexOf(currentBitrate)
        return if (idx >= 0) entries[idx] else activity.getString(R.string.defaultValue)
    }

    var audioBitrateSummary by remember { mutableStateOf(readBitrateSummary()) }
    var subsLangSummary by remember { mutableStateOf(prefs.getString("subs_lang", ".*-orig").orEmpty()) }

    ProcessingSettingsScreen(
        onSelectAudioBitrate = {
            val current = prefs.getString("audio_bitrate", "").orEmpty()
            UiUtil.showAudioBitrateDialog(activity, current) { selected ->
                prefs.edit { putString("audio_bitrate", selected) }
                audioBitrateSummary = readBitrateSummary()
            }
        },
        audioBitrateSummary = audioBitrateSummary,
        onSelectSubtitleLanguages = {
            val current = prefs.getString("subs_lang", ".*-orig").orEmpty()
            UiUtil.showSubtitleLanguagesDialog(activity, listOf(), current) { selected ->
                prefs.edit { putString("subs_lang", selected) }
                subsLangSummary = prefs.getString("subs_lang", ".*-orig").orEmpty()
            }
        },
        subtitleLanguagesSummary = subsLangSummary,
        onReset = {
            prefs.edit {
                listOf(
                    "use_sponsorblock", "sponsorblock_filters", "sponsorblock_url", "mtime",
                    "write_description", "use_extra_commands", "force_keyframes", "embed_metadata",
                    "audio_bitrate", "embed_thumbnail", "crop_thumbnail", "embed_lyrics",
                    "auto_embed_lyrics", "save_lrc", "embed_ttml", "playlist_as_album",
                    "audio_language", "audio_codec", "prefer_container_over_codec_audio",
                    "audio_format", "format_id_audio", "prefer_drc_audio", "embed_subtitles",
                    "write_subtitles", "write_auto_subtitles", "no_keep_subs", "subs_lang",
                    "sub_format", "sleep_subtitles", "write_thumbnail", "video_embed_thumbnail", "thumbnail_format",
                    "add_chapters", "video_format", "recode_video", "compatible_video",
                    "video_codec", "video_quality", "format_id", "internal_plugin_ffmpeg_preset",
                    "remove_audio", "also_download_audio", "preferred_format_size",
                    "preferred_format_size_audio",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetProcessing(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun UpdateSettingsRoute(onNavigate: (SettingsRoute) -> Unit) {
    val activity = LocalContext.current as AppCompatActivity
    UpdateSettingsScreen(
        onNavigateYtdlpUpdate = { onNavigate(SettingsRoute.YTDLP_UPDATE) },
        onNavigateAppUpdate = { onNavigate(SettingsRoute.APP_UPDATE) },
        onNavigatePackages = { onNavigate(SettingsRoute.PACKAGES) },
        onSelectExternalInstaller = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            UiUtil.showChooseInstallerAppDialog(activity) { selected ->
                prefs.edit { putString("apk_install_external_apk_id", selected) }
                activity.recreate()
            }
        },
        onReset = {
            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit {
                listOf(
                    "apk_install_method", "apk_install_external_apk_id",
                    "format_order", "format_filter", "update_formats",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetUpdating(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun AppUpdateRoute(
    installLauncher: ActivityResultLauncher<Intent>,
    onNavigateChangelog: () -> Unit,
) {
    val activity = LocalContext.current as AppCompatActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    fun readLastCheck(): String {
        val lastCheck = prefs.getLong(UpdateUtil.APP_LAST_CHECK_KEY, 0L)
        return UpdateStatusCardUtil.buildDetail(activity, lastCheck).orEmpty()
    }

    var lastCheckText by remember { mutableStateOf(readLastCheck()) }
    var isCheckingUpdate by remember { mutableStateOf(false) }

    AppUpdateSettingsScreen(
        lastCheckText = lastCheckText,
        isCheckingUpdate = isCheckingUpdate,
        onCheckForUpdates = {
            isCheckingUpdate = true
            val updateUtil = UpdateUtil(activity)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { updateUtil.tryGetNewVersion() }
                }.getOrElse { Result.failure(it) }
                isCheckingUpdate = false
                lastCheckText = readLastCheck()
                result.onSuccess { release ->
                    UiUtil.showNewAppUpdateDialog(
                        release,
                        activity,
                        updateUtil,
                        lifecycleOwner,
                        prefs,
                        installLauncher,
                    )
                }.onFailure { e ->
                    Snackbar.make(
                        activity.findViewById(android.R.id.content),
                        e.message ?: activity.getString(R.string.no_updates),
                        Snackbar.LENGTH_SHORT,
                    ).show()
                }
            }
        },
        onNavigateChangelog = onNavigateChangelog,
        onReset = {
            prefs.edit {
                listOf("update_beta", "update_app", "skip_updates").forEach { remove(it) }
            }
            DefaultPreferences.resetAppUpdate(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun ChangelogRoute() {
    val context = LocalContext.current
    var releases by remember { mutableStateOf<List<GithubRelease>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        val updateUtil = UpdateUtil(context)
        releases = withContext(Dispatchers.IO) {
            updateUtil.getGithubReleases()
        }
        isLoading = false
    }

    ChangelogScreen(releases = releases, isLoading = isLoading)
}

@Composable
private fun YtdlpUpdateRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }
    val ytdlpViewModel = remember(activity) { ViewModelProvider(activity)[YTDLPViewModel::class.java] }

    var versionText by remember { mutableStateOf("") }
    var channelName by remember { mutableStateOf("") }
    var lastCheckText by remember { mutableStateOf("") }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTrigger) {
        val source = prefs.getString("ytdlp_source", "stable").orEmpty()
        val values = activity.resources.getStringArray(R.array.ytdlp_source_values)
        val titles = activity.resources.getStringArray(R.array.ytdlp_source)
        val idx = values.indexOf(source)
        channelName = if (idx >= 0) titles[idx] else prefs.getString("ytdlp_source_label", "").orEmpty().ifBlank { source }

        val lastCheck = prefs.getLong(UpdateUtil.YTDLP_LAST_CHECK_KEY, 0L)
        lastCheckText = UpdateStatusCardUtil.buildDetail(activity, lastCheck).orEmpty()

        val v = withContext(Dispatchers.IO) {
            runCatching { ytdlpViewModel.getVersion(source) }.getOrDefault("")
        }
        versionText = v.orEmpty()
    }

    YtdlpUpdateSettingsScreen(
        versionText = versionText,
        channelName = channelName,
        lastCheckText = lastCheckText,
        isCheckingUpdate = isCheckingUpdate,
        onCheckForUpdates = {
            isCheckingUpdate = true
            val updateUtil = UpdateUtil(activity)
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { updateUtil.updateYTDL() }.getOrElse {
                        UpdateUtil.YTDLPUpdateResponse(UpdateUtil.YTDLPUpdateStatus.ERROR, it.message.orEmpty())
                    }
                }
                isCheckingUpdate = false
                refreshTrigger++
                val msg = when (result.status) {
                    UpdateUtil.YTDLPUpdateStatus.DONE -> result.message.ifBlank { activity.getString(R.string.no_updates) }
                    UpdateUtil.YTDLPUpdateStatus.ALREADY_UP_TO_DATE -> activity.getString(R.string.no_updates)
                    UpdateUtil.YTDLPUpdateStatus.ERROR -> result.message.ifBlank { activity.getString(R.string.errored) }
                    UpdateUtil.YTDLPUpdateStatus.PROCESSING -> activity.getString(R.string.please_wait)
                }
                Snackbar.make(activity.findViewById(android.R.id.content), msg, Snackbar.LENGTH_LONG).show()
            }
        },
        onOpenCustomSource = {
            UiUtil.showYTDLCustomSourceBottomSheet(activity, prefs) { title, source ->
                prefs.edit {
                    putString("ytdlp_source", source)
                    putString("ytdlp_source_label", title)
                }
                refreshTrigger++
            }
        },
        onReset = {
            prefs.edit {
                listOf("ytdlp_source", "ytdlp_source_label", "auto_update_ytdlp").forEach { remove(it) }
            }
            DefaultPreferences.resetYtdlpUpdate(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun PackagesRoute(installLauncher: ActivityResultLauncher<Intent>) {
    val activity = LocalContext.current as AppCompatActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var packages by remember { mutableStateOf<List<PackageRowState>>(emptyList()) }
    var releaseSheet by remember { mutableStateOf<PackageReleaseSheetState?>(null) }
    var tmpItem by remember { mutableStateOf<PackageItem?>(null) }
    var tmpInstance by remember { mutableStateOf<PackageBase?>(null) }

    fun refreshPackages() {
        packages = RuntimeManager.packages.map { item ->
            val instance = item.getInstance()
            val location = instance.location
            val version = if (location.isAvailable) {
                if (location.isDownloaded) instance.downloadedVersion else instance.bundledVersion
            } else {
                activity.getString(R.string.not_installed)
            }
            PackageRowState(
                item = item,
                location = location,
                version = version,
                isDownloaded = location.isDownloaded,
                isBundled = location.isBundled,
            )
        }
    }

    LaunchedEffect(Unit) {
        RuntimeManager.getInstance().assertInit()
        refreshPackages()
    }

    val uninstallLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (tmpInstance?.isPackageAppInstalled(activity) == false) {
            val resp = tmpInstance?.uninstallDownloadedRuntimeDir(activity)
            resp?.onFailure {
                Snackbar.make(
                    activity.findViewById(android.R.id.content),
                    it.message ?: activity.getString(R.string.errored),
                    Snackbar.LENGTH_LONG,
                ).show()
            }
            resp?.onSuccess {
                releaseSheet = null
                RuntimeManager.reInit(activity)
                refreshPackages()
            }
        }
    }

    fun deleteDownloadedVersion(item: PackageItem, version: String?) {
        UiUtil.showGenericDeleteDialog(activity, "${item.title} ($version)") {
            val instance = item.getInstance()
            tmpInstance = instance
            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${instance.apkPackage}")
            }
            uninstallLauncher.launch(intent)
        }
    }

    PackagesScreen(
        packages = packages,
        onPackageClick = { row ->
            tmpItem = row.item
            releaseSheet = PackageReleaseSheetState(title = row.item.title)
            scope.launch {
                val result = row.item.getInstance().getReleases()
                result.onFailure { failure ->
                    Toast.makeText(
                        activity,
                        failure.message ?: activity.getString(R.string.errored),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                releaseSheet = releaseSheet?.copy(isLoading = false, releases = result.getOrElse { listOf() })
            }
        },
        onPackageLongClick = { row ->
            if (row.location.isAvailable && row.isDownloaded) {
                deleteDownloadedVersion(row.item, row.version)
            }
        },
    )

    val sheet = releaseSheet
    if (sheet != null) {
        PackageReleasesSheet(
            state = sheet,
            onDismissRequest = { releaseSheet = null },
            onDownloadRelease = { release ->
                releaseSheet = null
                val packageItem = tmpItem ?: return@PackageReleasesSheet
                val rootView: View = activity.findViewById(android.R.id.content)
                UiUtil.showNewReleaseUpdateDialog(
                    release,
                    packageItem,
                    activity,
                    lifecycleOwner,
                    rootView,
                    null,
                    installLauncher,
                ) { result ->
                    result.onSuccess {
                        RuntimeManager.reInit(activity)
                        refreshPackages()
                    }.onFailure { f ->
                        Snackbar.make(rootView, f.message.orEmpty(), Snackbar.LENGTH_LONG).show()
                    }
                }
            },
            onDeleteRelease = { release ->
                val packageItem = tmpItem ?: return@PackageReleasesSheet
                deleteDownloadedVersion(packageItem, release.version)
            },
        )
    }
}

@Composable
private fun AdvancedSettingsRoute(onNavigate: (SettingsRoute) -> Unit) {
    val activity = LocalContext.current as AppCompatActivity
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    val videoSummary = remember(prefs) {
        val videoItems = activity.resources.getStringArray(R.array.format_importance_video)
        val videoValues = activity.resources.getStringArray(R.array.format_importance_video_values).toSet()
        val prefVideo = prefs.getString("format_importance_video", videoValues.joinToString(",")).orEmpty()
        prefVideo.split(",")
            .mapIndexedNotNull { index, s ->
                val idx = videoValues.indexOf(s)
                if (idx >= 0) "${index + 1}. ${videoItems[idx]}" else null
            }.joinToString("\n")
    }
    val audioSummary = remember(prefs) {
        val audioItems = activity.resources.getStringArray(R.array.format_importance_audio)
        val audioValues = activity.resources.getStringArray(R.array.format_importance_audio_values).toSet()
        val prefAudio = prefs.getString("format_importance_audio", audioValues.joinToString(",")).orEmpty()
        prefAudio.split(",")
            .mapIndexedNotNull { index, s ->
                val idx = audioValues.indexOf(s)
                if (idx >= 0) "${index + 1}. ${audioItems[idx]}" else null
            }.joinToString("\n")
    }

    AdvancedSettingsScreen(
        onNavigatePlayerClients = { onNavigate(SettingsRoute.PLAYER_CLIENTS) },
        onNavigatePoTokens = { onNavigate(SettingsRoute.GENERATE_PO_TOKENS) },
        onSelectFormatImportanceVideo = null,
        formatImportanceVideoSummary = videoSummary,
        onSelectFormatImportanceAudio = null,
        formatImportanceAudioSummary = audioSummary,
        onReset = {
            prefs.edit {
                listOf(
                    "use_app_language_for_metadata", "youtube_other_extractor_args",
                    "enable_data_fetching_extra_commands", "use_format_sorting",
                    "format_importance_video", "format_importance_audio",
                    "disable_write_info_json", "no_check_certificates", "use_header",
                    "no_flat_playlist", "use_original_url_playlist",
                ).forEach { remove(it) }
            }
            DefaultPreferences.resetAdvanced(activity)
            activity.recreate()
        },
    )
}

@Composable
private fun YoutubePlayerClientsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    fun readClients(): List<YoutubePlayerClientItem> {
        val raw = prefs.getString("youtube_player_clients", "[]")?.ifEmpty { "[]" } ?: "[]"
        return runCatching {
            Gson().fromJson(raw, Array<YoutubePlayerClientItem>::class.java).toMutableList()
        }.getOrElse { mutableListOf() }
    }

    var items by remember { mutableStateOf(readClients()) }
    var showDragHandles by remember { mutableStateOf(false) }
    var sheetVisible by remember { mutableStateOf(false) }
    var sheetItem by remember { mutableStateOf<YoutubePlayerClientItem?>(null) }

    fun persist(next: List<YoutubePlayerClientItem>) {
        items = next
        prefs.edit { putString("youtube_player_clients", Gson().toJson(next)) }
    }

    fun confirmDelete(item: YoutubePlayerClientItem) {
        UiUtil.showGenericDeleteDialog(activity, item.playerClient) {
            persist(items.filterNot { it == item })
        }
    }

    YoutubePlayerClientsScreen(
        items = items,
        showDragHandles = showDragHandles,
        onAddClick = {
            sheetItem = null
            sheetVisible = true
        },
        onToggleDragHandles = { showDragHandles = !showDragHandles },
        onItemClick = { item ->
            sheetItem = item
            sheetVisible = true
        },
        onItemLongClick = { item -> confirmDelete(item) },
        onStatusToggle = { item, enabled ->
            val idx = items.indexOf(item)
            if (idx >= 0) {
                val updated = items.toMutableList()
                updated[idx] = updated[idx].copy(enabled = enabled)
                persist(updated)
            }
        },
        onMove = { from, to ->
            if (from != to && from in items.indices && to in items.indices) {
                val updated = items.toMutableList()
                val moved = updated.removeAt(from)
                updated.add(to, moved)
                persist(updated)
            }
        },
    )

    if (sheetVisible) {
        YoutubePlayerClientSheet(
            currentValue = sheetItem,
            existingConfigs = items,
            onDismiss = { sheetVisible = false },
            onConfirm = { newItem ->
                val editing = sheetItem
                val updated = items.toMutableList()
                if (editing == null) {
                    updated.add(newItem)
                } else {
                    val idx = updated.indexOf(editing)
                    if (idx >= 0) updated.removeAt(idx)
                    updated.add(newItem)
                }
                persist(updated)
                sheetVisible = false
            },
            onDelete = {
                val editing = sheetItem
                sheetVisible = false
                if (editing != null) confirmDelete(editing)
            },
        )
    }
}

private const val PO_TOKEN_SAMPLE_VIDEO_URL = "https://youtu.be/aqz-KE-bpKQ"

@Composable
private fun GeneratePoTokensRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }

    val configuration = remember {
        runCatching {
            Gson().fromJson(
                prefs.getString("youtube_generated_po_tokens", "[]")?.ifEmpty { "[]" } ?: "[]",
                Array<YoutubeGeneratePoTokenItem>::class.java,
            ).toMutableList()
        }.getOrDefault(mutableListOf())
    }

    var regenerating by remember { mutableStateOf(false) }
    var policy by remember { mutableStateOf(PoTokenPolicy.AUTO) }
    var statusText by remember { mutableStateOf("") }
    var warningText by remember { mutableStateOf<String?>(null) }

    var bgUtilsEnabled by remember { mutableStateOf(prefs.getBoolean("use_bgutils_potoken_generator", false)) }
    var bgUtilsMethod by remember { mutableStateOf(prefs.getString("bgutils_potoken_method", "server") ?: "server") }
    var denoInstalled by remember { mutableStateOf(false) }
    var nodeInstalled by remember { mutableStateOf(false) }

    var manualEnabled by remember { mutableStateOf(false) }
    var webGvs by remember { mutableStateOf("") }
    var webPlayer by remember { mutableStateOf("") }
    var webSubs by remember { mutableStateOf("") }
    var webVisitorData by remember { mutableStateOf("") }
    var webPlayerClients by remember { mutableStateOf("") }
    var useVisitorData by remember { mutableStateOf(true) }
    var showUrlSheet by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf(PO_TOKEN_SAMPLE_VIDEO_URL) }

    val webConf = remember {
        configuration.find { it.clients.any { c -> c.contains("web") } }
            ?: YoutubeGeneratePoTokenItem(false, mutableListOf("mweb"), mutableListOf(), "", false)
    }

    fun setValues(conf: YoutubeGeneratePoTokenItem) {
        webGvs = conf.poTokens.find { it.context == "gvs" }?.token ?: ""
        webPlayer = conf.poTokens.find { it.context == "player" }?.token ?: ""
        webSubs = conf.poTokens.find { it.context == "subs" }?.token ?: ""
        webVisitorData = conf.visitorData
        webPlayerClients = conf.clients.joinToString(", ")
    }

    fun renderStatus() {
        val snapshot = PoTokenCoordinator.getStatusSnapshot(activity)
        policy = snapshot.policy
        val sourceLabel = when (snapshot.activeSource) {
            PoTokenSource.SESSION_WEBVIEW -> activity.getString(R.string.po_token_source_session)
            PoTokenSource.ANONYMOUS_WEBVIEW -> activity.getString(R.string.po_token_source_anonymous)
            else -> activity.getString(R.string.po_token_source_manual)
        }
        val sessionLabel = if (snapshot.signedIn) {
            activity.getString(R.string.po_token_session_signed_in)
        } else {
            activity.getString(R.string.po_token_session_signed_out)
        }
        val visitorMasked = snapshot.maskedVisitorData
            ?: PoTokenFormatting.maskTokenTail(YouTubeSessionEngine.getCachedSessionVisitorData(activity))
        val baseStatus = activity.getString(
            R.string.po_token_status_format,
            sourceLabel,
            visitorMasked,
            sessionLabel,
        )
        val expirySuffix = snapshot.expiresAtMs?.let { expiresAt ->
            val remainingMin = ((expiresAt - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
            "\n" + activity.getString(R.string.po_token_expires_at, remainingMin)
        } ?: ""
        statusText = baseStatus + expirySuffix
        warningText = when {
            snapshot.policy == PoTokenPolicy.SESSION_ONLY && !snapshot.signedIn ->
                activity.getString(R.string.po_token_signed_out_warning)
            !snapshot.message.isNullOrBlank() -> snapshot.message
            else -> null
        }
    }

    LaunchedEffect(Unit) {
        RuntimeManager.getInstance().assertInit()
        denoInstalled = RuntimeManager.getInstance().denoLocation.isAvailable
        nodeInstalled = RuntimeManager.getInstance().nodeLocation.isAvailable
        manualEnabled = webConf.enabled
        useVisitorData = webConf.useVisitorData
        setValues(webConf)
        renderStatus()
    }

    val webPoTokenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@rememberLauncherForActivityResult
            configuration.remove(webConf)
            webConf.poTokens.clear()
            webConf.poTokens.add(YoutubePoTokenItem("gvs", data.getStringExtra("streaming_potoken") ?: ""))
            webConf.poTokens.add(YoutubePoTokenItem("player", data.getStringExtra("player_potoken") ?: ""))
            webConf.poTokens.add(YoutubePoTokenItem("subs", data.getStringExtra("subs_potoken") ?: ""))
            webConf.visitorData = data.getStringExtra("visitor_data") ?: ""
            configuration.add(webConf)
            setValues(webConf)
            prefs.edit(commit = true) {
                putString("youtube_generated_po_tokens", Gson().toJson(configuration))
            }
        }
    }

    fun snack(message: CharSequence) {
        Snackbar.make(activity.findViewById(android.R.id.content), message, Snackbar.LENGTH_SHORT).show()
    }

    fun launchWebPoToken(noAuth: Boolean) {
        val intent = Intent(activity, PoTokenWebViewLoginActivity::class.java).apply {
            if (noAuth) {
                putExtra("url", "https://www.youtube.com")
                putExtra("redirect_url", "https://www.youtube.com/watch?v=${urlInput.getIDFromYoutubeURL()}")
            } else {
                putExtra("url", "https://youtube.com/signin")
            }
            putExtra("no_auth", noAuth)
        }
        webPoTokenLauncher.launch(intent)
    }

    fun showGenerateDialog() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.generate_potokens))
            .setMessage(activity.getString(R.string.potoken_guide))
            .setNegativeButton(activity.getString(R.string.no_auth)) { _, _ ->
                urlInput = PO_TOKEN_SAMPLE_VIDEO_URL
                showUrlSheet = true
            }
            .setPositiveButton(activity.getString(R.string.auth)) { _, _ ->
                launchWebPoToken(noAuth = false)
            }
            .setNeutralButton(activity.getString(R.string.cancel)) { di, _ -> di.dismiss() }
            .show()
    }

    GenerateYoutubePoTokensScreen(
        policy = PolicySectionState(
            statusText = if (regenerating) stringResource(R.string.po_token_regenerating) else statusText,
            warningText = warningText,
            policy = policy,
            regenerating = regenerating,
        ),
        bgUtils = BgUtilsSectionState(
            enabled = bgUtilsEnabled,
            method = bgUtilsMethod,
            scriptAvailable = nodeInstalled,
        ),
        manual = ManualSectionState(
            enabled = manualEnabled,
            gvs = webGvs,
            player = webPlayer,
            subs = webSubs,
            visitorData = webVisitorData,
            playerClients = webPlayerClients,
            useVisitorData = useVisitorData,
        ),
        onPolicyChange = { chosen ->
            PoTokenCoordinator.setPolicy(activity, chosen)
            renderStatus()
        },
        onRegenerate = {
            regenerating = true
            statusText = activity.getString(R.string.po_token_regenerating)
            scope.launch {
                val bundle = withContext(Dispatchers.IO) { PoTokenCoordinator.regenerateNow(activity) }
                regenerating = false
                renderStatus()
                Toast.makeText(
                    activity,
                    if (bundle != null) R.string.po_token_regenerate_success else R.string.po_token_regenerate_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        onBgUtilsToggle = { enabled ->
            if (enabled && !denoInstalled) {
                bgUtilsEnabled = false
                prefs.edit(commit = true) { putBoolean("use_bgutils_potoken_generator", false) }
                snack(activity.getString(R.string.please_install_package, "Deno"))
            } else {
                bgUtilsEnabled = enabled
                prefs.edit(commit = true) { putBoolean("use_bgutils_potoken_generator", enabled) }
                if (!enabled) {
                    BgUtilsPoTokenGeneratorUtil.stopServer(activity)
                } else {
                    MaterialAlertDialogBuilder(activity)
                        .setTitle("BgUtils POT Provider")
                        .setMessage(activity.getString(R.string.bgutils_pot_generation_script_info))
                        .setPositiveButton(R.string.ok) { di, _ ->
                            di.dismiss()
                            val progressDialog = MaterialAlertDialogBuilder(activity)
                                .setTitle("BgUtils POT Provider")
                                .setMessage(activity.getString(R.string.please_wait))
                                .setCancelable(false)
                                .create()
                            progressDialog.show()
                            scope.launch {
                                val resp = withContext(Dispatchers.IO) {
                                    BgUtilsPoTokenGeneratorUtil.runServer(activity) { progress ->
                                        scope.launch(Dispatchers.Main) { progressDialog.setMessage(progress) }
                                    }
                                }
                                progressDialog.dismiss()
                                resp.onFailure { err ->
                                    Snackbar.make(activity.findViewById(android.R.id.content), err.message.orEmpty(), Snackbar.LENGTH_LONG).show()
                                }
                            }
                        }
                        .setCancelable(false)
                        .setNegativeButton(activity.getString(R.string.cancel)) { di, _ ->
                            bgUtilsEnabled = false
                            prefs.edit(commit = true) { putBoolean("use_bgutils_potoken_generator", false) }
                            di.cancel()
                        }
                        .show()
                }
            }
        },
        onBgUtilsMethodChange = { method ->
            if (method == "generation_script") {
                if (!nodeInstalled) {
                    snack(activity.getString(R.string.please_install_package, "NodeJS"))
                    bgUtilsMethod = "server"
                    prefs.edit(commit = true) { putString("bgutils_potoken_method", "server") }
                } else {
                    bgUtilsMethod = "generation_script"
                    prefs.edit(commit = true) { putString("bgutils_potoken_method", "generation_script") }
                    BgUtilsPoTokenGeneratorUtil.stopServer(activity)
                }
            } else {
                bgUtilsMethod = "server"
                prefs.edit(commit = true) { putString("bgutils_potoken_method", "server") }
                scope.launch {
                    withContext(Dispatchers.IO) { BgUtilsPoTokenGeneratorUtil.runServer(activity) {} }
                }
            }
        },
        onRedownloadBgUtils = {
            val progressDialog = MaterialAlertDialogBuilder(activity)
                .setTitle("BgUtils POT Provider")
                .setMessage(activity.getString(R.string.downloading_update))
                .setCancelable(false)
                .create()
            progressDialog.show()
            scope.launch {
                val resp = withContext(Dispatchers.IO) {
                    BgUtilsPoTokenGeneratorUtil.downloadFiles(
                        activity,
                        runServerAfterwards = bgUtilsMethod == "server",
                    ) { progress ->
                        scope.launch(Dispatchers.Main) { progressDialog.setMessage(progress) }
                    }
                }
                progressDialog.dismiss()
                resp.onFailure { err ->
                    Snackbar.make(activity.findViewById(android.R.id.content), err.message.orEmpty(), Snackbar.LENGTH_LONG).show()
                }
            }
        },
        onManualToggle = { enabled ->
            manualEnabled = enabled
            configuration.remove(webConf)
            webConf.enabled = enabled
            configuration.add(webConf)
            prefs.edit(commit = true) { putString("youtube_generated_po_tokens", Gson().toJson(configuration)) }
            if (enabled && webConf.poTokens.isEmpty()) showGenerateDialog()
        },
        onCopy = { text -> UiUtil.copyToClipboard(text, activity) },
        onPlayerClientsClick = {
            val webClients = activity.resources.getStringArray(R.array.web_player_clients)
            val selectedItems = webClients.map { webConf.clients.contains(it) }.toBooleanArray()
            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.player_client))
                .setMultiChoiceItems(webClients, selectedItems) { _, which, isChecked ->
                    selectedItems[which] = isChecked
                }
                .setPositiveButton(R.string.ok) { _, _ ->
                    val newValues = webClients.filterIndexed { index, _ -> selectedItems[index] }.toMutableSet()
                    if (newValues.isNotEmpty()) {
                        configuration.remove(webConf)
                        webConf.clients.clear()
                        webConf.clients.addAll(newValues)
                        configuration.add(webConf)
                        prefs.edit { putString("youtube_generated_po_tokens", Gson().toJson(configuration)) }
                        setValues(webConf)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        },
        onRegenerateWeb = { showGenerateDialog() },
        onUseVisitorDataChange = { checked ->
            useVisitorData = checked
            configuration.remove(webConf)
            webConf.useVisitorData = checked
            configuration.add(webConf)
            prefs.edit { putString("youtube_generated_po_tokens", Gson().toJson(configuration)) }
        },
    )

    if (showUrlSheet) {
        GeneratePoTokenUrlSheet(
            url = urlInput,
            onUrlChange = { urlInput = it },
            onRegenerate = {
                showUrlSheet = false
                launchWebPoToken(noAuth = true)
            },
            onDismiss = { showUrlSheet = false },
        )
    }
}

@SuppressLint("RestrictedApi")
@Composable
private fun BackupSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    val scope = rememberCoroutineScope()
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(activity) }
    val settingsViewModel = remember(activity) { ViewModelProvider(activity)[SettingsViewModel::class.java] }

    var backupPath by remember { mutableStateOf(FileUtil.formatPath(FileUtil.getBackupPath(activity))) }
    var automaticBackup by remember { mutableStateOf(prefs.getBoolean("automatic_backup", true)) }

    val backupPathLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                activity.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val path = result.data?.data?.toString().orEmpty()
            backupPath = FileUtil.formatPath(path)
            prefs.edit { putString("backup_path", path) }
        }
    }

    fun showRestoreFinishedDialog(message: String) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.restore))
            .setMessage("${activity.getString(R.string.restore_complete)}\n\n$message")
            .setCancelable(false)
            .setPositiveButton(activity.getString(R.string.ok)) { _, _ ->
                ThemeUtil.recreateAllActivities()
            }
            .create()
            .show()
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            activity.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            scope.launch {
                runCatching {
                    val (restoreData, summary) = BackupSettingsUtil.parse(activity, uri)
                    val dialog = MaterialAlertDialogBuilder(activity)
                        .setTitle(activity.getString(R.string.restore))
                        .setMessage(activity.getString(R.string.restore_info))
                        .setNegativeButton(activity.getString(R.string.cancel)) { d, _ -> d.dismiss() }
                        .setPositiveButton(activity.getString(R.string.restore)) { d, _ ->
                            d.dismiss()
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    settingsViewModel.restoreData(restoreData, activity)
                                }
                                if (res) showRestoreFinishedDialog(summary) else throw Error()
                            }
                        }
                        .setNeutralButton(activity.getString(R.string.reset)) { d, _ ->
                            d.dismiss()
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    settingsViewModel.restoreData(restoreData, activity, true)
                                }
                                if (res) showRestoreFinishedDialog(summary) else throw Error()
                            }
                        }
                        .create()
                    dialog.show()
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.gravity = Gravity.START
                }.onFailure {
                    it.printStackTrace()
                    Snackbar.make(
                        activity.findViewById(android.R.id.content),
                        it.message.toString(),
                        Snackbar.LENGTH_INDEFINITE,
                    ).show()
                }
            }
        }
    }

    BackupSettingsScreen(
        backupPath = backupPath,
        automaticBackup = automaticBackup,
        onBackupClick = {
            val values = activity.resources.getStringArray(R.array.backup_category_values)
            val entries = activity.resources.getStringArray(R.array.backup_category_entries)
            val checkedItems = BooleanArray(values.size) { true }

            MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.select_backup_categories))
                .setMultiChoiceItems(entries, checkedItems) { _, which, isChecked ->
                    checkedItems[which] = isChecked
                }
                .setPositiveButton(activity.getString(R.string.ok)) { _: DialogInterface?, _: Int ->
                    scope.launch {
                        val rootView: View = activity.findViewById(android.R.id.content)
                        if (checkedItems.none { it }) {
                            Snackbar.make(rootView, R.string.select_backup_categories, Snackbar.LENGTH_SHORT).show()
                            return@launch
                        }
                        val selectedItems = values.filterIndexed { index, _ -> checkedItems[index] }
                        val pathResult = withContext(Dispatchers.IO) { settingsViewModel.backup(selectedItems) }
                        if (pathResult.isFailure) {
                            val errorMessage = pathResult.exceptionOrNull()?.message ?: activity.getString(R.string.errored)
                            val snack = Snackbar.make(rootView, errorMessage, Snackbar.LENGTH_LONG)
                            snack.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 9999999
                            snack.setAction(android.R.string.copy) {
                                UiUtil.copyToClipboard(errorMessage, activity)
                            }
                            snack.show()
                        } else {
                            Snackbar.make(rootView, activity.getString(R.string.backup_created_successfully), Snackbar.LENGTH_LONG)
                                .setAction(R.string.Open_File) {
                                    pathResult.getOrNull()?.let { FileUtil.openFileIntent(activity, it) }
                                }
                                .show()
                        }
                    }
                }
                .setNegativeButton(activity.getString(R.string.cancel), null)
                .create()
                .show()
        },
        onRestoreClick = {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            restoreLauncher.launch(intent)
        },
        onAutomaticBackupToggle = { enabled ->
            prefs.edit { putBoolean("automatic_backup", enabled) }
            automaticBackup = enabled
        },
        onBackupPathClick = {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
            backupPathLauncher.launch(intent)
        },
    )
}

@Composable
private fun AboutSettingsRoute() {
    val activity = LocalContext.current as AppCompatActivity
    AboutSettingsScreen(
        packageName = "${BuildConfig.APPLICATION_ID} v${BuildConfig.VERSION_NAME} (${BuildConfig.FLAVOR})",
        onPackageNameClick = { UiUtil.copyToClipboard(BuildConfig.APPLICATION_ID, activity) },
        onSourceCodeClick = {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateUtil.APP_REPO_URL)))
            }
        },
        onDiscordClick = {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://discord.gg/WW3KYWxAPm")))
            }
        },
        onTelegramClick = {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/ytdlnis")))
            }
        },
        onTranslatorsClick = { TranslatorsDialog.show(activity) },
    )
}
