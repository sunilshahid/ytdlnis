package com.deniscerri.ytdl.ui.play.lyrics.overlay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.preference.PreferenceManager
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsRepository
import com.deniscerri.ytdl.lyrics.theme.FloatingTapAction
import com.deniscerri.ytdl.lyrics.theme.LyricsAlignment
import com.deniscerri.ytdl.lyrics.theme.LyricsFontManager
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeConfig
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.ui.compose.play.lyrics.LyricsVisualizerCanvas
import com.deniscerri.ytdl.ui.compose.play.lyrics.NoLyricsStage
import com.deniscerri.ytdl.ui.compose.play.lyrics.WordSyncedActiveLine
import com.deniscerri.ytdl.ui.compose.play.lyrics.rememberSmoothPlaybackPositionMs
import com.deniscerri.ytdl.ui.compose.play.lyrics.resolveAdjacentDisplayLines
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating Lyrics Overlay (`SYSTEM_ALERT_WINDOW`).
 * Renders a draggable floating bubble or expanded resizable lyrics card with full Studio parity,
 * persisted position, pass-through touch toggle, and clean no-lyrics empty state.
 */
class FloatingLyricsService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var lyricsRepository: LyricsRepository

    private var overlayView: ComposeView? = null
    private var dismissTargetView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var mainParams: WindowManager.LayoutParams? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var screenReceiver: BroadcastReceiver? = null

    private val currentDocument = MutableStateFlow<LyricsDocument?>(null)
    private val currentArtColors = MutableStateFlow<List<Int>?>(null)
    private val lookupCompleted = MutableStateFlow(false)
    private val isBubbleExpanded = MutableStateFlow(false)
    private val isDraggingBubble = MutableStateFlow(false)
    private val isNearDismissTarget = MutableStateFlow(false)

    private var docLoadJob: Job? = null
    private var loadedMediaId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        lyricsRepository = LyricsRepository(applicationContext)
        LyricsThemeStore.init(this)
        PlaybackController.init(this)

        startForegroundCompat()
        registerScreenStateReceiver()

        scope.launch {
            PlaybackController.state
                .map { it.currentItem to it.durationMs }
                .distinctUntilChanged { a, b -> a.first?.mediaId == b.first?.mediaId }
                .collectLatest { (item, durationMs) ->
                    if (item == null) {
                        loadedMediaId = null
                        currentDocument.value = null
                        currentArtColors.value = null
                        lookupCompleted.value = true
                        return@collectLatest
                    }
                    if (item.mediaId != loadedMediaId) {
                        loadedMediaId = item.mediaId
                        lookupCompleted.value = false
                        docLoadJob?.cancel()
                        docLoadJob = scope.launch {
                            val doc = lyricsRepository.load(
                                item = item,
                                durationMs = durationMs,
                                forceRefresh = false,
                                allowNetwork = false
                            )
                            currentDocument.value = doc
                            lookupCompleted.value = true
                            val art = PlaybackColors.lyricsArtPalette(this@FloatingLyricsService, item)
                            currentArtColors.value = art?.gradientStops()
                        }
                    }
                }
        }

        scope.launch {
            LyricsRepository.updates.collect { event ->
                val activeId = loadedMediaId ?: PlaybackController.state.value.currentItem?.mediaId
                if (activeId != null && event.mediaId == activeId) {
                    when {
                        event.cleared -> currentDocument.value = null
                        event.document != null -> {
                            currentDocument.value = event.document
                            lookupCompleted.value = true
                        }
                        event.offsetMs != null -> {
                            currentDocument.value = currentDocument.value?.withOffset(event.offsetMs)
                        }
                    }
                }
            }
        }

        scope.launch {
            LyricsThemeStore.config.collectLatest { cfg ->
                if (!shouldRun(this@FloatingLyricsService, cfg)) {
                    stopSelf()
                } else {
                    isBubbleExpanded.value = !cfg.floatingBubbleMode
                    syncWindowLayout(cfg)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE_OVERLAY) {
            LyricsThemeStore.update(this) { it.copy(floatingEnabled = false) }
            stopSelf()
            return START_NOT_STICKY
        }
        val cfg = LyricsThemeStore.config.value
        if (!shouldRun(this, cfg)) {
            stopSelf()
            return START_NOT_STICKY
        }
        isBubbleExpanded.value = !cfg.floatingBubbleMode
        if (overlayView == null) {
            attachOverlayWindow(cfg)
        } else {
            syncWindowLayout(cfg)
        }
        return START_STICKY
    }

    private fun registerScreenStateReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> overlayView?.visibility = View.GONE
                    Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_ON -> overlayView?.visibility = View.VISIBLE
                }
            }
        }
        screenReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                nm?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Floating Lyrics Overlay", NotificationManager.IMPORTANCE_MIN)
                )
            }
        }
        val hideIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, FloatingLyricsService::class.java).setAction(ACTION_HIDE_OVERLAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_lyrics)
            .setContentTitle("Floating lyrics active")
            .setContentText("Tap to hide overlay")
            .setContentIntent(hideIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(FOREGROUND_ID, notification)
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun savePosition(x: Int, y: Int) {
        PreferenceManager.getDefaultSharedPreferences(this).edit()
            .putInt(PREF_FLOATING_X, x)
            .putInt(PREF_FLOATING_Y, y)
            .apply()
    }

    private fun attachOverlayWindow(cfg: LyricsThemeConfig) {
        val owner = OverlayLifecycleOwner().also {
            it.onCreate()
            it.onResume()
            lifecycleOwner = it
        }

        val density = resources.displayMetrics.density
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val initialX = prefs.getInt(PREF_FLOATING_X, (24 * density).roundToInt())
        val initialY = prefs.getInt(PREF_FLOATING_Y, (140 * density).roundToInt())

        val initialWidth = if (cfg.floatingBubbleMode) (60 * density).roundToInt()
        else (cfg.floatingCardWidthDp * density).roundToInt()
        val initialHeight = if (cfg.floatingBubbleMode) (60 * density).roundToInt()
        else (cfg.floatingCardHeightDp * density).roundToInt()

        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val passThrough = !cfg.floatingBubbleMode && cfg.floatingTapAction == FloatingTapAction.PASS_THROUGH

        val params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            overlayWindowType(),
            if (passThrough) baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else baseFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cfg.floatingOpenFullScreen) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        mainParams = params

        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                YtdlnisTheme {
                    FloatingOverlayRoot()
                }
            }
        }
        overlayView = composeView
        runCatching { windowManager.addView(composeView, params) }

        val dParams = WindowManager.LayoutParams(
            (72 * density).roundToInt(),
            (72 * density).roundToInt(),
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (48 * density).roundToInt()
        }
        dismissParams = dParams

        val dismissView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val dragging by isDraggingBubble.collectAsStateWithLifecycle()
                val nearTarget by isNearDismissTarget.collectAsStateWithLifecycle()
                if (dragging) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(if (nearTarget) Color(0xFFE53935) else Color(0xCC1B1D24)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.baseline_close_24),
                            contentDescription = "Hide floating lyrics",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }
        }
        dismissTargetView = dismissView
        runCatching { windowManager.addView(dismissView, dParams) }
    }

    private fun syncWindowLayout(cfg: LyricsThemeConfig) {
        val view = overlayView ?: return
        val params = mainParams ?: return
        val dm = resources.displayMetrics
        val density = dm.density
        val expanded = isBubbleExpanded.value

        if (!expanded) {
            params.width = (58 * density).roundToInt()
            params.height = (58 * density).roundToInt()
        } else if (cfg.floatingOpenFullScreen) {
            params.width = (dm.widthPixels * 0.94f).roundToInt()
            params.height = (dm.heightPixels * 0.72f).roundToInt()
        } else {
            params.width = (cfg.floatingCardWidthDp * density).roundToInt().coerceAtMost(dm.widthPixels - 24)
            params.height = (cfg.floatingCardHeightDp * density).roundToInt().coerceAtMost(dm.heightPixels - 120)
        }

        val passThrough = expanded && cfg.floatingTapAction == FloatingTapAction.PASS_THROUGH
        params.flags = if (passThrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode = if (expanded && cfg.floatingOpenFullScreen) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    @Composable
    private fun FloatingOverlayRoot() {
        val ctx = LocalContext.current
        val config by LyricsThemeStore.config.collectAsStateWithLifecycle()
        val pb by PlaybackController.state.collectAsStateWithLifecycle()
        val audioSessionId by PlaybackController.audioSessionId.collectAsStateWithLifecycle()
        val doc by currentDocument.collectAsStateWithLifecycle()
        val artColors by currentArtColors.collectAsStateWithLifecycle()
        val lookupDone by lookupCompleted.collectAsStateWithLifecycle()
        val expanded by isBubbleExpanded.collectAsStateWithLifecycle()
        val fontRev by LyricsFontManager.revision.collectAsStateWithLifecycle()

        val smoothPosMs by rememberSmoothPlaybackPositionMs(
            mediaId = pb.currentItem?.mediaId,
            positionMs = pb.positionMs,
            isPlaying = pb.playing && expanded,
            playbackSpeed = pb.playbackSpeed
        )

        val activeColors = remember(config, artColors) {
            config.resolvedGradientColors(artColors).map { Color(it) }
        }
        val accent = activeColors.firstOrNull() ?: Color(0xFFFF7A6B)
        val activeFontFamily = remember(config.fontId, config.activeFontWeight, fontRev) {
            LyricsFontManager.resolveComposeFontFamily(ctx, config.fontId, config.activeFontWeight)
        }
        val inactiveFontFamily = remember(config.fontId, config.inactiveFontWeight, fontRev) {
            LyricsFontManager.resolveComposeFontFamily(ctx, config.fontId, config.inactiveFontWeight)
        }

        if (!expanded) {
            // Draggable Floating Bubble
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { isDraggingBubble.value = true },
                            onDragEnd = {
                                val dismiss = isNearDismissTarget.value
                                isDraggingBubble.value = false
                                isNearDismissTarget.value = false
                                if (dismiss) {
                                    LyricsThemeStore.update(ctx) { it.copy(floatingEnabled = false) }
                                    stopSelf()
                                } else {
                                    mainParams?.let { savePosition(it.x, it.y) }
                                }
                            },
                            onDragCancel = {
                                isDraggingBubble.value = false
                                isNearDismissTarget.value = false
                            }
                        ) { change, drag ->
                            change.consume()
                            val p = mainParams ?: return@detectDragGestures
                            val dm = resources.displayMetrics
                            p.x = (p.x + drag.x.roundToInt()).coerceIn(0, (dm.widthPixels - p.width).coerceAtLeast(0))
                            p.y = (p.y + drag.y.roundToInt()).coerceIn(0, (dm.heightPixels - p.height).coerceAtLeast(0))
                            runCatching { overlayView?.let { windowManager.updateViewLayout(it, p) } }
                            val centerX = p.x + p.width / 2
                            val centerY = p.y + p.height / 2
                            val targetX = dm.widthPixels / 2
                            val targetY = dm.heightPixels - (84 * dm.density).roundToInt()
                            isNearDismissTarget.value = abs(centerX - targetX) < (58 * dm.density) &&
                                abs(centerY - targetY) < (64 * dm.density)
                        }
                    }
                    .clickable {
                        when (config.floatingTapAction) {
                            FloatingTapAction.OPEN_LYRICS, FloatingTapAction.PASS_THROUGH -> {
                                isBubbleExpanded.value = true
                                syncWindowLayout(config)
                            }
                            FloatingTapAction.OPEN_PLAYER -> {
                                startActivity(
                                    Intent(ctx, com.deniscerri.ytdl.MainActivity::class.java)
                                        .putExtra(com.deniscerri.ytdl.MainActivity.EXTRA_OPEN_AUDIO_PLAYER, true)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                )
                            }
                            FloatingTapAction.TOGGLE_PLAY_PAUSE -> PlaybackController.togglePlayPause()
                            FloatingTapAction.HIDE -> {
                                LyricsThemeStore.update(ctx) { it.copy(floatingEnabled = false) }
                                stopSelf()
                            }
                        }
                    },
                shape = CircleShape,
                color = Color(0xFF141720).copy(alpha = config.floatingBgOpacity.coerceIn(0.25f, 1f)),
                border = BorderStroke(
                    2.dp,
                    Brush.sweepGradient(if (activeColors.size >= 2) activeColors else listOf(accent, accent))
                ),
                shadowElevation = 8.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_lyrics),
                        contentDescription = "Open floating lyrics",
                        tint = accent,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            return
        }

        // Expanded Floating Lyrics Card
        val align = when (config.alignment) {
            LyricsAlignment.LEFT -> TextAlign.Start
            LyricsAlignment.CENTER -> TextAlign.Center
            LyricsAlignment.RIGHT -> TextAlign.End
        }
        val currentDoc = doc
        val lineIdx by remember(currentDoc) { derivedStateOf { currentDoc?.activeLineIndex(smoothPosMs) ?: -1 } }
        val cardBgAlpha = config.floatingBgOpacity.coerceIn(0f, 1f)
        val textAlpha = config.floatingTextOpacity.coerceIn(0.3f, 1f)

        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF0B0E16).copy(alpha = cardBgAlpha),
            border = BorderStroke(1.dp, accent.copy(alpha = (0.45f * cardBgAlpha).coerceAtLeast(0.12f))),
            shadowElevation = if (cardBgAlpha > 0.1f) 12.dp else 0.dp
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (config.visualizerEnabled && (currentDoc != null || config.visualizerShowNoLyricsAnim)) {
                    LyricsVisualizerCanvas(
                        style = config.visualizerStyle,
                        colors = config.resolvedGradientColors(artColors),
                        isPlaying = pb.playing,
                        enabled = true,
                        accurateMode = config.visualizerAccurate,
                        batterySaverAware = config.batterySaverAware,
                        activeLineIndex = lineIdx,
                        playbackSpeed = pb.playbackSpeed,
                        audioSessionId = audioSessionId,
                        alphaScale = config.visualizerBrightness * textAlpha,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height((config.visualizerHeightDp * 0.9f).dp)
                            .align(Alignment.BottomCenter)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp)
                        .graphicsLayer { alpha = textAlpha }
                ) {
                    // Draggable Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = {
                                        mainParams?.let { savePosition(it.x, it.y) }
                                    }
                                ) { change, drag ->
                                    change.consume()
                                    val p = mainParams ?: return@detectDragGestures
                                    val dm = resources.displayMetrics
                                    p.x = (p.x + drag.x.roundToInt()).coerceIn(0, (dm.widthPixels - p.width).coerceAtLeast(0))
                                    p.y = (p.y + drag.y.roundToInt()).coerceIn(0, (dm.heightPixels - p.height).coerceAtLeast(0))
                                    runCatching { overlayView?.let { windowManager.updateViewLayout(it, p) } }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_drag_handle),
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = pb.currentItem?.title.orEmpty(),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { PlaybackController.togglePlayPause() },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                painterResource(if (pb.playing) R.drawable.ic_pause_rounded else R.drawable.ic_play_rounded),
                                null,
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (config.floatingBubbleMode) {
                            IconButton(
                                onClick = {
                                    isBubbleExpanded.value = false
                                    syncWindowLayout(config)
                                },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(painterResource(R.drawable.ic_pip), null, tint = Color.White.copy(0.75f), modifier = Modifier.size(16.dp))
                            }
                        }
                        IconButton(
                            onClick = {
                                LyricsThemeStore.update(ctx) { it.copy(floatingEnabled = false) }
                                stopSelf()
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(painterResource(R.drawable.baseline_close_24), null, tint = Color.White.copy(0.75f), modifier = Modifier.size(16.dp))
                        }
                    }

                    // Synced Lyric Lines or Clean Empty State
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (currentDoc != null) {
                            val (prevText, currText, nextText) = remember(currentDoc, lineIdx, pb.currentItem?.title) {
                                resolveAdjacentDisplayLines(currentDoc, lineIdx, pb.currentItem?.title)
                            }
                            val activeLineObj = currentDoc.lines.getOrNull(lineIdx)
                            val floatingGap = (config.interLineSpacingDp * 0.42f).coerceIn(4f, 20f).dp
                            val floatingInactiveAlpha = config.inactiveContrast.neighborAlpha.coerceIn(0.28f, 0.74f)
                            if (prevText.isNotBlank()) {
                                Text(
                                    text = prevText,
                                    color = Color(config.inactiveColorArgb).copy(alpha = floatingInactiveAlpha),
                                    fontFamily = inactiveFontFamily,
                                    fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                                    fontSize = (config.inactiveSizeSp * 0.82f).sp,
                                    letterSpacing = config.letterSpacingSp.sp,
                                    textAlign = align,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(floatingGap))
                            }
                            WordSyncedActiveLine(
                                line = activeLineObj,
                                lineIndex = lineIdx,
                                doc = currentDoc,
                                fallbackText = currText,
                                positionMs = { smoothPosMs },
                                isPlaying = pb.playing,
                                config = config,
                                activeColors = activeColors,
                                fontFamily = activeFontFamily,
                                fontSizeSp = (config.activeSizeSp * 0.84f).coerceIn(16f, 30f),
                                applyLineEntrance = true,
                                entranceKey = lineIdx,
                                modifier = Modifier.fillMaxWidth()
                            )
                            val activeSubLine = remember(activeLineObj, config.aodShowRomanization) {
                                if (!config.aodShowRomanization || activeLineObj == null) null
                                else activeLineObj.romanization?.takeIf { it.isNotBlank() }
                                    ?: activeLineObj.translation?.takeIf { it.isNotBlank() }
                                    ?: if (com.deniscerri.ytdl.lyrics.romanize.Romanizer.canRomanize(activeLineObj.text)) {
                                        com.deniscerri.ytdl.lyrics.romanize.Romanizer.romanize(activeLineObj.text)
                                            .takeIf { it.isNotBlank() && it != activeLineObj.text }
                                    } else null
                            }
                            if (!activeSubLine.isNullOrBlank()) {
                                Spacer(Modifier.height(config.bilingualSubLineGapDp.coerceIn(2, 10).dp))
                                Text(
                                    text = activeSubLine,
                                    color = accent.copy(alpha = 0.86f),
                                    fontFamily = inactiveFontFamily,
                                    fontSize = (config.inactiveSizeSp * 0.72f).coerceIn(10f, 16f).sp,
                                    textAlign = align,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (nextText.isNotBlank()) {
                                Spacer(Modifier.height(floatingGap))
                                Text(
                                    text = nextText,
                                    color = Color(config.inactiveColorArgb).copy(alpha = floatingInactiveAlpha),
                                    fontFamily = inactiveFontFamily,
                                    fontWeight = FontWeight(config.inactiveFontWeight.coerceIn(100, 900)),
                                    fontSize = (config.inactiveSizeSp * 0.82f).sp,
                                    letterSpacing = config.letterSpacingSp.sp,
                                    textAlign = align,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else {
                            NoLyricsStage(
                                title = pb.currentItem?.title.orEmpty(),
                                artist = pb.currentItem?.artist.orEmpty(),
                                isLoading = !lookupDone && pb.currentItem != null,
                                isNothingPlaying = pb.currentItem == null,
                                showAmbientAnimation = config.visualizerShowNoLyricsAnim,
                                isPlaying = pb.playing,
                                config = config,
                                artColors = artColors,
                                fontFamily = activeFontFamily,
                                compact = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // Corner resize handle (hidden if floatingHideResizeHandles is set)
                if (!config.floatingHideResizeHandles && !config.floatingOpenFullScreen) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(24.dp)
                            .padding(5.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.7f))
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = {
                                        val p = mainParams ?: return@detectDragGestures
                                        val d = resources.displayMetrics.density
                                        LyricsThemeStore.update(ctx) {
                                            it.copy(
                                                floatingCardWidthDp = (p.width / d).roundToInt(),
                                                floatingCardHeightDp = (p.height / d).roundToInt()
                                            )
                                        }
                                    }
                                ) { change, drag ->
                                    change.consume()
                                    val p = mainParams ?: return@detectDragGestures
                                    val dm = resources.displayMetrics
                                    val minW = (210 * dm.density).roundToInt()
                                    val minH = (140 * dm.density).roundToInt()
                                    p.width = (p.width + drag.x.roundToInt()).coerceIn(minW, dm.widthPixels - 16)
                                    p.height = (p.height + drag.y.roundToInt()).coerceIn(minH, dm.heightPixels - 80)
                                    runCatching { overlayView?.let { windowManager.updateViewLayout(it, p) } }
                                }
                            }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        lifecycleOwner?.onDestroy()
        runCatching { overlayView?.let { windowManager.removeView(it) } }
        runCatching { dismissTargetView?.let { windowManager.removeView(it) } }
        overlayView = null
        dismissTargetView = null
        scope.cancel()
        super.onDestroy()
    }

    private class OverlayLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val store = ViewModelStore()
        private val savedStateController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val viewModelStore: ViewModelStore get() = store
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

        fun onCreate() {
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun onResume() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    companion object {
        private const val CHANNEL_ID = "ytdlnis_floating_lyrics"
        private const val FOREGROUND_ID = 49103
        private const val ACTION_HIDE_OVERLAY = "com.deniscerri.ytdl.HIDE_FLOATING_LYRICS"
        private const val PREF_FLOATING_X = "lyrics_floating_pos_x"
        private const val PREF_FLOATING_Y = "lyrics_floating_pos_y"

        private fun isPowerSave(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            return pm?.isPowerSaveMode == true
        }

        private fun shouldRun(context: Context, cfg: LyricsThemeConfig): Boolean {
            val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
            return cfg.overlayMasterEnabled && cfg.floatingEnabled && canOverlay &&
                !(cfg.batterySaverAware && isPowerSave(context))
        }

        fun syncState(context: Context) {
            val cfg = LyricsThemeStore.init(context).value
            val intent = Intent(context, FloatingLyricsService::class.java)
            if (shouldRun(context, cfg)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { context.startForegroundService(intent) }
                } else {
                    runCatching { context.startService(intent) }
                }
            } else {
                runCatching { context.stopService(intent) }
            }
        }
    }
}
