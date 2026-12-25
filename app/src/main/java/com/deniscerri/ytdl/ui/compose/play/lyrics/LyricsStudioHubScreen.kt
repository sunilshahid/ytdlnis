package com.deniscerri.ytdl.ui.compose.play.lyrics

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsProvider
import com.deniscerri.ytdl.lyrics.theme.FloatingTapAction
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeCatalog
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.ui.compose.components.SettingsStyleTopBar
import com.deniscerri.ytdl.ui.compose.components.YtdlSwitch
import com.deniscerri.ytdl.ui.compose.components.rememberGradientHeaderTopPadding
import com.deniscerri.ytdl.util.HapticUtil
import kotlin.math.roundToInt

enum class LyricsStudioRoute {
    HUB,
    SETTINGS,
    THEMING,
    PERMISSIONS,
    LAYOUT_EDITOR
}

/**
 * Unified Lyrics Studio & Overlay host matching the Dev_images architecture and YTDLnis M3E rules:
 * Hub -> Settings (Playback, Language, Local Folder, Visualizer, Notification, Floating Overlay, AOD)
 *     -> Theming (Sticky live preview, Colours/Gradients, Placement/Fonts/Weights/Sizes, Animations)
 *     -> Layout Editor (Drag-and-drop & resizable AOD canvas)
 *     -> Permissions (Overlay, Notifications, Audio Visualizer, Battery)
 */
@Composable
fun LyricsStudioHostScreen(
    artPaletteColors: List<Int>?,
    currentAnchor: Float,
    currentScale: Float,
    providers: List<LyricsProvider>,
    providerEnabledMap: Map<String, Boolean>,
    onAnchorChange: (Float) -> Unit,
    onScaleChange: (Float) -> Unit,
    onProviderToggle: (LyricsProvider, Boolean) -> Unit,
    onMoveProvider: (Int, Int) -> Unit,
    onLaunchAodPreview: () -> Unit,
    onSyncOverlayService: () -> Unit,
    onDismiss: () -> Unit,
    initialRoute: LyricsStudioRoute = LyricsStudioRoute.HUB,
) {
    val backStack = remember { mutableStateListOf(initialRoute) }
    val currentRoute = backStack.lastOrNull() ?: LyricsStudioRoute.HUB
    var navigatingForward by remember { mutableStateOf(true) }

    fun pushRoute(target: LyricsStudioRoute) {
        if (backStack.lastOrNull() != target) {
            navigatingForward = true
            backStack.add(target)
        }
    }

    fun popRoute() {
        if (backStack.size > 1) {
            navigatingForward = false
            backStack.removeAt(backStack.lastIndex)
        } else {
            onDismiss()
        }
    }

    BackHandler(enabled = backStack.size > 1) {
        popRoute()
    }

    AnimatedContent(
        targetState = currentRoute,
        transitionSpec = {
            if (navigatingForward) {
                (slideInHorizontally(tween(240)) { it / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(220)) { -it / 6 } + fadeOut(tween(160)))
            } else {
                (slideInHorizontally(tween(240)) { -it / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(220)) { it / 4 } + fadeOut(tween(160)))
            }
        },
        label = "lyricsStudioRouteTransition",
    ) { route ->
        when (route) {
            LyricsStudioRoute.HUB -> LyricsStudioHubScreen(
                artPaletteColors = artPaletteColors,
                onNavigate = { pushRoute(it) },
                onLaunchAodPreview = onLaunchAodPreview,
                onSyncOverlayService = onSyncOverlayService,
                onBackClick = onDismiss
            )
            LyricsStudioRoute.THEMING -> LyricsThemingScreen(
                artPaletteColors = artPaletteColors,
                currentAnchor = currentAnchor,
                onAnchorChange = onAnchorChange,
                onBackClick = { popRoute() }
            )
            LyricsStudioRoute.SETTINGS -> LyricsStudioSettingsScreen(
                artPaletteColors = artPaletteColors,
                currentAnchor = currentAnchor,
                currentScale = currentScale,
                providers = providers,
                providerEnabledMap = providerEnabledMap,
                onAnchorChange = onAnchorChange,
                onScaleChange = onScaleChange,
                onProviderToggle = onProviderToggle,
                onMoveProvider = onMoveProvider,
                onOpenLayoutEditor = { pushRoute(LyricsStudioRoute.LAYOUT_EDITOR) },
                onOpenPermissions = { pushRoute(LyricsStudioRoute.PERMISSIONS) },
                onSyncOverlayService = onSyncOverlayService,
                onBackClick = { popRoute() }
            )
            LyricsStudioRoute.PERMISSIONS -> LyricsPermissionsScreen(
                artPaletteColors = artPaletteColors,
                onBackClick = { popRoute() }
            )
            LyricsStudioRoute.LAYOUT_EDITOR -> AodLayoutEditorScreen(
                artPaletteColors = artPaletteColors,
                onBackClick = { popRoute() },
                onPreviewAodClick = onLaunchAodPreview
            )
        }
    }
}

@Composable
private fun LyricsStudioHubScreen(
    artPaletteColors: List<Int>?,
    onNavigate: (LyricsStudioRoute) -> Unit,
    onLaunchAodPreview: () -> Unit,
    onSyncOverlayService: () -> Unit,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val accent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }
    val topPadding = rememberGradientHeaderTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Hero card
            item(key = "hub_hero", contentType = "hero") {
                val activeStops = config.resolvedGradientColors(artPaletteColors).map { Color(it) }
                val heroBrush = Brush.horizontalGradient(
                    if (activeStops.size >= 2) activeStops else listOf(accent, accent.copy(alpha = 0.7f))
                )
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(heroBrush.copyOrSelf())
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                "LYRICS STUDIO",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.Black
                            )
                        }
                        Text(
                            "Lyrics, Visualizers & AOD",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Style your full-screen lyrics, launch a floating lyric card over any app, or turn on OLED lockscreen lyrics.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onLaunchAodPreview()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text(
                                    text = "Preview AOD",
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onNavigate(LyricsStudioRoute.THEMING)
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text(
                                    text = "Theming",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Segmented Group: Master toggle
            item(key = "hub_master_toggle", contentType = "toggle") {
                LyricsSegmentedGroupCard(index = 0, count = 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Enable Overlay & AOD", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (config.overlayMasterEnabled) "Active when audio is playing" else "Paused — turn on to enable AOD & Floating Overlay",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        YtdlSwitch(
                            checked = config.overlayMasterEnabled,
                            onCheckedChange = { checked ->
                                LyricsThemeStore.update(context) { cur ->
                                    if (checked && !cur.aodEnabled && !cur.floatingEnabled) {
                                        cur.copy(overlayMasterEnabled = true, aodEnabled = true)
                                    } else {
                                        cur.copy(overlayMasterEnabled = checked)
                                    }
                                }
                                onSyncOverlayService()
                            }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            // Segmented Navigation Cards
            item(key = "hub_nav_settings", contentType = "nav") {
                HubNavCard(
                    index = 0,
                    count = 4,
                    title = "Settings",
                    subtitle = "Sync, visualizer styles, floating bubble, local lyric folder & language",
                    iconRes = R.drawable.ic_tune,
                    accent = accent,
                    onClick = { onNavigate(LyricsStudioRoute.SETTINGS) }
                )
            }
            item(key = "hub_nav_theming", contentType = "nav") {
                HubNavCard(
                    index = 1,
                    count = 4,
                    title = "Theming",
                    subtitle = "Colours, 21 gradients, 5-stop builder, spacing, fonts & word effects",
                    iconRes = R.drawable.baseline_color_lens_24,
                    accent = accent,
                    onClick = { onNavigate(LyricsStudioRoute.THEMING) }
                )
            }
            item(key = "hub_nav_layout", contentType = "nav") {
                HubNavCard(
                    index = 2,
                    count = 4,
                    title = "AOD layout editor",
                    subtitle = "Drag & resize Clock, Weather, Photos, Art, Lyrics, Visualizer and Controls",
                    iconRes = R.drawable.ic_clock,
                    accent = accent,
                    onClick = { onNavigate(LyricsStudioRoute.LAYOUT_EDITOR) }
                )
            }
            item(key = "hub_nav_permissions", contentType = "nav") {
                HubNavCard(
                    index = 3,
                    count = 4,
                    title = "Permissions",
                    subtitle = "Display over other apps, notifications, visualizer audio & battery",
                    iconRes = R.drawable.ic_lock,
                    accent = accent,
                    onClick = { onNavigate(LyricsStudioRoute.PERMISSIONS) }
                )
                Spacer(Modifier.height(10.dp))
            }

            // Battery Saver awareness card
            item(key = "hub_battery", contentType = "toggle") {
                LyricsSegmentedGroupCard(index = 0, count = 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Battery saver mode awareness", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Pause visualizers and lockscreen overlay when Android Battery Saver is active",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        YtdlSwitch(
                            checked = config.batterySaverAware,
                            onCheckedChange = { checked ->
                                LyricsThemeStore.update(context) { it.copy(batterySaverAware = checked) }
                            }
                        )
                    }
                }
            }
        }

        SettingsStyleTopBar(
            title = stringResource(R.string.lyrics_settings),
            onBack = onBackClick,
        )
    }
}

private fun Brush.copyOrSelf(): Brush = this

@Composable
private fun HubNavCard(
    index: Int,
    count: Int,
    title: String,
    subtitle: String,
    iconRes: Int,
    accent: Color,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    LyricsSegmentedGroupCard(
        index = index,
        count = count,
        onClick = {
            HapticUtil.performTabSelect(context, view)
            onClick()
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(iconRes), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LyricsStudioSettingsScreen(
    artPaletteColors: List<Int>?,
    currentAnchor: Float,
    currentScale: Float,
    providers: List<LyricsProvider>,
    providerEnabledMap: Map<String, Boolean>,
    onAnchorChange: (Float) -> Unit,
    onScaleChange: (Float) -> Unit,
    onProviderToggle: (LyricsProvider, Boolean) -> Unit,
    onMoveProvider: (Int, Int) -> Unit,
    onOpenLayoutEditor: () -> Unit,
    onOpenPermissions: () -> Unit,
    onSyncOverlayService: () -> Unit,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val accent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }
    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showLanguageMenu by remember { mutableStateOf(false) }
    var showTapActionMenu by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val folderName = DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment ?: "Selected folder"
            LyricsThemeStore.update(context) {
                it.copy(localLyricsFolderUri = uri.toString(), localLyricsFolderName = folderName)
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        LyricsThemeStore.update(context) { it.copy(visualizerAccurate = granted) }
    }

    val matchesFilter: (String) -> Boolean = { keywords ->
        searchQuery.isBlank() || keywords.contains(searchQuery.trim(), ignoreCase = true)
    }

    val topPadding = rememberGradientHeaderTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Card 1: Customise Layout & Always-On Display (AOD)
            if (matchesFilter("customise layout aod lockscreen brightness blur dismiss screen off romanisation romanization translation hindi language")) {
                item(key = "settings_aod", contentType = "card") {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = accent.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(painterResource(R.drawable.ic_clock), null, tint = accent, modifier = Modifier.size(20.dp))
                                Text("Always-On Display & Layout", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                "Drag and resize Clocks, Weather, Photos, Album Art, Lyrics, Visualizer and Controls on OLED lockscreen.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FloatingToggleRow(
                                label = "Wake on Screen Off",
                                checked = config.aodEnabled,
                                accent = accent,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { cur ->
                                        cur.copy(
                                            aodEnabled = checked,
                                            overlayMasterEnabled = if (checked) true else cur.overlayMasterEnabled
                                        )
                                    }
                                    onSyncOverlayService()
                                }
                            )
                            FloatingToggleRow(
                                label = "Adaptive Glow",
                                checked = config.aodAutoBrightness,
                                accent = accent,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { it.copy(aodAutoBrightness = checked) }
                                }
                            )
                            if (!config.aodAutoBrightness) {
                                Text(
                                    "Glow brightness: ${(config.aodBrightness * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                DynamicAccentSlider(
                                    value = config.aodBrightness,
                                    onValueChange = { v ->
                                        LyricsThemeStore.updateDebounced(context) { it.copy(aodBrightness = v.coerceIn(0.05f, 1.0f)) }
                                    },
                                    valueRange = 0.05f..1.0f,
                                    accentColor = accent
                                )
                            }
                            FloatingToggleRow(
                                label = "Art Backdrop Blur",
                                checked = config.aodBlurredArtBg,
                                accent = accent,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { it.copy(aodBlurredArtBg = checked) }
                                }
                            )
                            if (config.aodBlurredArtBg) {
                                Text(
                                    "Blur strength: ${(config.aodBlurStrength * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.labelLarge
                                )
                                DynamicAccentSlider(
                                    value = config.aodBlurStrength,
                                    onValueChange = { v ->
                                        LyricsThemeStore.updateDebounced(context) { it.copy(aodBlurStrength = v.coerceIn(0f, 1f)) }
                                    },
                                    valueRange = 0f..1f,
                                    accentColor = accent
                                )
                            }
                            FloatingToggleRow(
                                label = "Romanisation & translations on AOD",
                                checked = config.aodShowRomanization,
                                accent = accent,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { it.copy(aodShowRomanization = checked) }
                                }
                            )
                            Text(
                                "Automatically romanises Hindi, Punjabi, Japanese, Korean & Cyrillic lyrics and shows translations below each line on the lock screen.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FloatingToggleRow(
                                label = "Auto-Hide if Empty",
                                checked = config.autoDismissNoLyrics,
                                accent = accent,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { it.copy(autoDismissNoLyrics = checked) }
                                }
                            )
                            Button(
                                onClick = {
                                    HapticUtil.performTabSelect(context, view)
                                    onOpenLayoutEditor()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text("Customize Layout", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Card 2: Lyrics Language
            if (matchesFilter("lyrics language script english romanised hindi punjabi")) {
                item(key = "settings_language", contentType = "card") {
                    LyricsSegmentedGroupCard(index = 0, count = 2) {
                        Text("Lyrics language", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Pick the language or script you prefer when multiple lyric uploads exist.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val langLabel = LyricsThemeCatalog.LANGUAGE_OPTIONS
                            .firstOrNull { it.first == config.lyricsLanguage }?.second ?: "Default (original script)"
                        Box {
                            OutlinedButton(
                                onClick = { showLanguageMenu = true },
                                shape = RoundedCornerShape(50)
                            ) {
                                Text("Language: $langLabel", color = accent)
                            }
                            DropdownMenu(expanded = showLanguageMenu, onDismissRequest = { showLanguageMenu = false }) {
                                LyricsThemeCatalog.LANGUAGE_OPTIONS.forEach { (code, name) ->
                                    DropdownMenuItem(
                                        text = { Text(name) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            LyricsThemeStore.update(context) { it.copy(lyricsLanguage = code) }
                                            showLanguageMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Card 3: Local lyric files
            if (matchesFilter("local lyric files folder lrc elrc srt txt")) {
                item(key = "settings_local_folder", contentType = "card") {
                    LyricsSegmentedGroupCard(index = 1, count = 2) {
                        Text("Local lyric files", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Pick a folder of your own lyric files (.lrc, word-timed .elrc, .ttml, .srt or .txt) matched by song title and artist before fetching online.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = config.localLyricsFolderName?.let { "Selected folder: $it" } ?: "No folder selected",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (config.localLyricsFolderName != null) accent else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { folderPicker.launch(null) },
                                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                                shape = RoundedCornerShape(50)
                            ) {
                                Text("Choose folder", fontWeight = FontWeight.SemiBold)
                            }
                            if (config.localLyricsFolderUri != null) {
                                OutlinedButton(
                                    onClick = {
                                        LyricsThemeStore.update(context) {
                                            it.copy(localLyricsFolderUri = null, localLyricsFolderName = null)
                                        }
                                    },
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text("Clear")
                                }
                            }
                        }
                    }
                }
            }

            // Card 4: Visualizer (beta)
            if (matchesFilter("visualizer bars mirror wave dots radial spectrum aurora starlight liquid beads tide pearls nebula mist vinyl arcs fireflies dna helix concert beams horizon dunes silk height brightness opacity accurate microphone")) {
                item(key = "settings_visualizer", contentType = "card") {
                    VisualizerSettingsCard(
                        config = config,
                        accent = accent,
                        onRequestMic = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                    )
                }
            }

            // Card 5: Show lyric notification
            if (matchesFilter("show lyric notification status bar")) {
                item(key = "settings_notification", contentType = "card") {
                    LyricsSegmentedGroupCard {
                        Text("Show lyric notification", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Posts a live media-style notification displaying the current lyric line while music plays. Tap it to open the full-screen AOD view.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Enabled", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            DynamicAccentSwitch(
                                checked = config.showLyricNotification,
                                onCheckedChange = { checked ->
                                    LyricsThemeStore.update(context) { it.copy(showLyricNotification = checked) }
                                    onSyncOverlayService()
                                },
                                accentColor = accent
                            )
                        }
                    }
                }
            }

            // Card 6: Floating lyrics (screen on)
            if (matchesFilter("floating lyrics bubble resize handles tap screen on overlay opacity")) {
                item(key = "settings_floating", contentType = "card") {
                    LyricsSegmentedGroupCard {
                        Text("Floating lyrics (screen on)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Read synced lyrics over any app. A draggable bubble floats on screen; tap it for a popup card or drag onto X at the bottom to dismiss.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FloatingToggleRow(
                            label = "Enabled",
                            checked = config.floatingEnabled,
                            accent = accent,
                            onCheckedChange = { checked ->
                                if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                                    LyricsThemeStore.update(context) {
                                        it.copy(floatingEnabled = true, overlayMasterEnabled = true)
                                    }
                                    onOpenPermissions()
                                } else {
                                    LyricsThemeStore.update(context) { cur ->
                                        cur.copy(
                                            floatingEnabled = checked,
                                            overlayMasterEnabled = if (checked) true else cur.overlayMasterEnabled
                                        )
                                    }
                                    onSyncOverlayService()
                                }
                            }
                        )
                        FloatingToggleRow(
                            label = "Floating Bubble",
                            checked = config.floatingBubbleMode,
                            accent = accent,
                            onCheckedChange = { checked ->
                                LyricsThemeStore.update(context) { it.copy(floatingBubbleMode = checked) }
                                onSyncOverlayService()
                            }
                        )
                        FloatingToggleRow(
                            label = "Expand on Tap",
                            checked = config.floatingOpenFullScreen,
                            accent = accent,
                            onCheckedChange = { checked ->
                                LyricsThemeStore.update(context) { it.copy(floatingOpenFullScreen = checked) }
                                onSyncOverlayService()
                            }
                        )
                        FloatingToggleRow(
                            label = "Clean Frame",
                            checked = config.floatingHideResizeHandles,
                            accent = accent,
                            onCheckedChange = { checked ->
                                LyricsThemeStore.update(context) { it.copy(floatingHideResizeHandles = checked) }
                                onSyncOverlayService()
                            }
                        )

                        Text(
                            "Card background opacity: ${(config.floatingBgOpacity * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge
                        )
                        DynamicAccentSlider(
                            value = config.floatingBgOpacity,
                            onValueChange = { v ->
                                LyricsThemeStore.update(context) { it.copy(floatingBgOpacity = v.coerceIn(0f, 1f)) }
                            },
                            valueRange = 0f..1f,
                            accentColor = accent
                        )
                        Text(
                            "Text opacity: ${(config.floatingTextOpacity * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge
                        )
                        DynamicAccentSlider(
                            value = config.floatingTextOpacity,
                            onValueChange = { v ->
                                LyricsThemeStore.update(context) { it.copy(floatingTextOpacity = v.coerceIn(0.3f, 1f)) }
                            },
                            valueRange = 0.3f..1f,
                            accentColor = accent
                        )

                        Text("When you tap the floating lyrics", style = MaterialTheme.typography.labelLarge)
                        Box {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { showTapActionMenu = true },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(config.floatingTapAction.label, style = MaterialTheme.typography.bodyLarge, color = accent)
                                    Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), null)
                                }
                            }
                            DropdownMenu(expanded = showTapActionMenu, onDismissRequest = { showTapActionMenu = false }) {
                                FloatingTapAction.entries.forEach { act ->
                                    DropdownMenuItem(
                                        text = { Text(act.label) },
                                        onClick = {
                                            HapticUtil.performTabSelect(context, view)
                                            LyricsThemeStore.update(context) { it.copy(floatingTapAction = act) }
                                            showTapActionMenu = false
                                        }
                                    )
                                }
                            }
                        }
                        Text(
                            config.floatingTapAction.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Card 7: Scroll position, text scale & Providers
            if (matchesFilter("scroll position scale providers betterlyrics lyricsplus lrclib youtube")) {
                item(key = "settings_playback_providers", contentType = "card") {
                    LyricsSegmentedGroupCard {
                        Text("Sheet playback & Providers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Scroll anchor: ${(currentAnchor * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge
                        )
                        DynamicAccentSlider(
                            value = currentAnchor.coerceIn(0.20f, 0.72f),
                            onValueChange = { onAnchorChange(it.coerceIn(0.20f, 0.72f)) },
                            valueRange = 0.20f..0.72f,
                            accentColor = accent
                        )
                        Text(
                            "Sheet text scale: ${String.format(java.util.Locale.US, "%.2fx", currentScale)}",
                            style = MaterialTheme.typography.labelLarge
                        )
                        DynamicAccentSlider(
                            value = currentScale,
                            onValueChange = onScaleChange,
                            valueRange = 0.8f..1.4f,
                            accentColor = accent
                        )

                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.lyrics_providers), style = MaterialTheme.typography.labelLarge)
                        providers.forEachIndexed { idx, provider ->
                            val enabled = providerEnabledMap[provider.id] ?: true
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(provider.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                }
                                IconButton(
                                    onClick = { onMoveProvider(idx, -1) },
                                    enabled = idx > 0
                                ) {
                                    Icon(painterResource(R.drawable.baseline_arrow_upward_24), stringResource(R.string.lyrics_move_up))
                                }
                                IconButton(
                                    onClick = { onMoveProvider(idx, 1) },
                                    enabled = idx < providers.lastIndex
                                ) {
                                    Icon(painterResource(R.drawable.ic_arrow_outward), stringResource(R.string.lyrics_move_down))
                                }
                                DynamicAccentSwitch(
                                    checked = enabled,
                                    onCheckedChange = { onProviderToggle(provider, it) },
                                    accentColor = accent
                                )
                            }
                        }
                    }
                }
            }
        }

        SettingsStyleTopBar(
            title = "Settings",
            onBack = onBackClick,
            isSearchAllowed = true,
            isSearchActive = searchActive,
            searchQuery = searchQuery,
            searchHint = "Search settings",
            onSearchActiveChange = {
                searchActive = it
                if (!it) searchQuery = ""
            },
            onSearchQueryChange = { searchQuery = it }
        )
    }
}

@Composable
private fun VisualizerSettingsCard(
    config: LyricsThemeConfig,
    accent: Color,
    onRequestMic: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    LyricsSegmentedGroupCard {
        Text("Visualizer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "An ambient, audio-style background animating behind lyrics on the sheet, AOD, and floating window. Hidden in battery-saver mode.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Enabled", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            DynamicAccentSwitch(
                checked = config.visualizerEnabled,
                onCheckedChange = { checked ->
                    LyricsThemeStore.update(context) { it.copy(visualizerEnabled = checked) }
                },
                accentColor = accent
            )
        }

        Text("Style", style = MaterialTheme.typography.labelLarge)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(
                items = com.deniscerri.ytdl.lyrics.theme.VisualizerStyle.entries,
                key = { it.name }
            ) { st ->
                val selected = config.visualizerStyle == st
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.clickable {
                        HapticUtil.performTabSelect(context, view)
                        LyricsThemeStore.update(context) { it.copy(visualizerStyle = st, visualizerEnabled = true) }
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 104.dp, height = 64.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) accent else Color.White.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .padding(8.dp)
                    ) {
                        VisualizerStylePreviewCanvas(
                            style = st,
                            accentColor = accent,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Text(
                        st.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        Text("Height: ${config.visualizerHeightDp}", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.visualizerHeightDp.toFloat(),
            onValueChange = { v ->
                LyricsThemeStore.updateDebounced(context) { it.copy(visualizerHeightDp = v.roundToInt()) }
            },
            valueRange = 32f..140f,
            accentColor = accent
        )

        val visBrightnessPct = (config.visualizerBrightness * 100f).roundToInt().coerceIn(15, 100)
        Text("Brightness: $visBrightnessPct%", style = MaterialTheme.typography.labelLarge)
        DynamicAccentSlider(
            value = config.visualizerBrightness,
            onValueChange = { v ->
                val snapped = ((v * 20f).roundToInt() / 20f).coerceIn(0.15f, 1.0f)
                LyricsThemeStore.updateDebounced(context) { it.copy(visualizerBrightness = snapped) }
            },
            valueRange = 0.15f..1.0f,
            accentColor = accent
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Accurate (uses audio session)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    "Reads real playback FFT spectrum when microphone permission is granted; falls back cleanly to ambient when muted or ungranted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DynamicAccentSwitch(
                checked = config.visualizerAccurate,
                onCheckedChange = { checked ->
                    if (checked && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        onRequestMic()
                    } else {
                        LyricsThemeStore.update(context) { it.copy(visualizerAccurate = checked) }
                    }
                },
                accentColor = accent
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Show no-lyrics animations", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    "Keep subtle loading/empty animations visible even when the visualizer is on.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            DynamicAccentSwitch(
                checked = config.visualizerShowNoLyricsAnim,
                onCheckedChange = { checked ->
                    LyricsThemeStore.update(context) { it.copy(visualizerShowNoLyricsAnim = checked) }
                },
                accentColor = accent
            )
        }
    }
}

@Composable
private fun FloatingToggleRow(
    label: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        DynamicAccentSwitch(checked = checked, onCheckedChange = onCheckedChange, accentColor = accent)
    }
}

@Composable
private fun LyricsPermissionsScreen(
    artPaletteColors: List<Int>?,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
    val accent = remember(config, artPaletteColors) {
        config.dynamicAccentColor(artPaletteColors?.firstOrNull())
    }
    var refreshKey by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshKey++
                com.deniscerri.ytdl.ui.play.lyrics.overlay.FloatingLyricsService.syncState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshKey++
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshKey++
    }

    @Suppress("UNUSED_EXPRESSION")
    refreshKey
    val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true
    val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true
    val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isIgnoringBatteryOptimizations(context.packageName) == true
    } else true

    val topPadding = rememberGradientHeaderTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = "perm_overlay", contentType = "perm") {
                PermissionCardItem(
                    index = 0,
                    count = 4,
                    title = "Display over other apps",
                    description = "Required for Floating Lyrics bubbles and full-screen lockscreen AOD waking over other apps.",
                    granted = hasOverlay,
                    accent = accent,
                    optional = false,
                    onGrantClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                )
            }
            item {
                PermissionCardItem(
                    index = 1,
                    count = 4,
                    title = "Post notifications",
                    description = "Shows the live Lyric notification while audio plays.",
                    granted = hasNotifications,
                    accent = accent,
                    optional = false,
                    onGrantClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
            }
            item {
                PermissionCardItem(
                    index = 2,
                    count = 4,
                    title = "Accurate visualizer (audio FFT)",
                    description = "Reads playback audio session spectrum levels; decline anytime to keep using ambient animations.",
                    granted = hasMic,
                    accent = accent,
                    optional = true,
                    onGrantClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
            }
            item {
                PermissionCardItem(
                    index = 3,
                    count = 4,
                    title = "Background activity",
                    description = "Optional — prevents the OS from killing floating lyrics or lockscreen triggers in the background.",
                    granted = ignoringBattery,
                    accent = accent,
                    optional = true,
                    onGrantClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                )
            }
        }

        SettingsStyleTopBar(
            title = "Permissions",
            onBack = onBackClick
        )
    }
}

@Composable
private fun PermissionCardItem(
    index: Int,
    count: Int,
    title: String,
    description: String,
    granted: Boolean,
    accent: Color,
    optional: Boolean,
    onGrantClick: () -> Unit,
) {
    LyricsSegmentedGroupCard(index = index, count = count) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (optional && !granted) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest
                ) {
                    Text(
                        "Optional",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            } else if (granted) {
                Text("Granted", style = MaterialTheme.typography.labelLarge, color = accent, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!granted) {
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                shape = RoundedCornerShape(50)
            ) {
                Text("Grant", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
