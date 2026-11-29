package com.deniscerri.ytdl.ui.play.lyrics.overlay

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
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
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.play.AudioPlayerActivity
import com.deniscerri.ytdl.util.PlaybackColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating Lyrics Overlay (`SYSTEM_ALERT_WINDOW`).
 * Renders a draggable floating bubble (with bottom `✕` dismiss target while dragging) or an
 * expanded resizable lyrics card with live 60fps karaoke highlight and optional visualizer.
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

    private val currentDocument = MutableStateFlow<LyricsDocument?>(null)
    private val currentArtColors = MutableStateFlow<List<Int>?>(null)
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

        scope.launch {
            PlaybackController.state.collectLatest { pb ->
                val item = pb.currentItem
                if (item == null) {
                    loadedMediaId = null
                    currentDocument.value = null
                    currentArtColors.value = null
                    return@collectLatest
                }
                if (item.mediaId != loadedMediaId) {
                    loadedMediaId = item.mediaId
                    docLoadJob?.cancel()
                    docLoadJob = launch {
                        val doc = lyricsRepository.load(
                            item = item,
                            durationMs = pb.durationMs,
                            forceRefresh = false,
                            allowNetwork = false
                        )
                        currentDocument.value = doc
                        val art = PlaybackColors.lyricsArtPalette(this@FloatingLyricsService, item)
                        currentArtColors.value = art?.gradientStops()
                    }
                }
            }
        }

        scope.launch {
            LyricsThemeStore.config.collectLatest { cfg ->
                if (!cfg.floatingEnabled ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@FloatingLyricsService))
                ) {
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
        if (!cfg.floatingEnabled ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this))
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (overlayView == null) {
            attachOverlayWindow(cfg)
        }
        return START_STICKY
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

    private fun attachOverlayWindow(cfg: LyricsThemeConfig) {
        val owner = OverlayLifecycleOwner().also {
            it.onCreate()
            it.onResume()
            lifecycleOwner = it
        }

        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.getMetrics(dm)
        val density = resources.displayMetrics.density

        val initialWidth = if (cfg.floatingBubbleMode) (60 * density).roundToInt()
        else (cfg.floatingCardWidthDp * density).roundToInt()
        val initialHeight = if (cfg.floatingBubbleMode) (60 * density).roundToInt()
        else (cfg.floatingCardHeightDp * density).roundToInt()

        val params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).roundToInt()
            y = (140 * density).roundToInt()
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
        val density = resources.displayMetrics.density
        val dm = resources.displayMetrics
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
        val expanded by isBubbleExpanded.collectAsStateWithLifecycle()

        // Smooth 60 FPS interpolated clock inside overlay
        var smoothPosMs by remember { mutableLongStateOf(pb.positionMs) }
        LaunchedEffect(pb.positionMs, pb.playing, pb.playbackSpeed) {
            var anchorMs = pb.positionMs
            var anchorElapsed = SystemClock.elapsedRealtime()
            smoothPosMs = anchorMs
            if (!pb.playing) return@LaunchedEffect
            while (true) {
                withFrameNanos {
                    val est = anchorMs + ((SystemClock.elapsedRealtime() - anchorElapsed) * pb.playbackSpeed).toLong()
                    if (abs(pb.positionMs - est) > 80L) {
                        anchorMs = pb.positionMs
                        anchorElapsed = SystemClock.elapsedRealtime()
                        smoothPosMs = pb.positionMs
                    } else {
                        smoothPosMs = est
                    }
                }
            }
        }

        val activeColors = config.resolvedGradientColors(artColors).map { Color(it) }
        val accent = activeColors.firstOrNull() ?: Color(0xFFFF7A6B)
        val fontFamily = LyricsFontManager.resolveComposeFontFamily(ctx, config.fontId, config.activeFontWeight)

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
                            p.x = (p.x + drag.x.roundToInt()).coerceIn(0, dm.widthPixels - p.width)
                            p.y = (p.y + drag.y.roundToInt()).coerceIn(0, dm.heightPixels - p.height)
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
                            FloatingTapAction.OPEN_LYRICS -> {
                                isBubbleExpanded.value = true
                                syncWindowLayout(config)
                            }
                            FloatingTapAction.OPEN_PLAYER -> {
                                startActivity(
                                    Intent(ctx, AudioPlayerActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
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
                color = Color(0xE6141720),
                border = BorderStroke(2.dp, Brush.sweepGradient(if (activeColors.size >= 2) activeColors else listOf(accent, accent))),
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
        val lineIdx = doc?.activeLineIndex(smoothPosMs) ?: -1
        val prevText = doc?.lines?.getOrNull(lineIdx - 1)?.text.orEmpty()
        val currText = doc?.lines?.getOrNull(lineIdx)?.text ?: pb.currentItem?.title ?: "No lyrics"
        val nextText = doc?.lines?.getOrNull(lineIdx + 1)?.text.orEmpty()

        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xE60B0E16),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
            shadowElevation = 12.dp
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (config.visualizerEnabled && (doc != null || config.visualizerShowNoLyricsAnim)) {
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
                        alphaScale = 0.42f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height((config.visualizerHeightDp * 0.9f).dp)
                            .align(Alignment.BottomCenter)
                    )
                }

                Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                    // Draggable Header Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectDragGestures { change, drag ->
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

                    // Synced Lyric Lines
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (prevText.isNotBlank()) {
                            Text(
                                text = prevText,
                                color = Color(config.inactiveColorArgb).copy(alpha = 0.55f),
                                fontSize = (config.inactiveSizeSp * 0.82f).sp,
                                textAlign = align,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(6.dp))
                        }
                        val activeBrush = Brush.horizontalGradient(
                            if (activeColors.size >= 2) activeColors else listOf(accent, accent)
                        )
                        Text(
                            text = currText,
                            style = TextStyle(
                                fontFamily = fontFamily,
                                fontWeight = FontWeight(config.activeFontWeight),
                                fontSize = (config.activeSizeSp * 0.84f).coerceIn(16f, 28f).sp,
                                lineHeight = (config.activeSizeSp * 0.84f * config.lineHeightFactor).sp,
                                brush = activeBrush
                            ),
                            textAlign = align,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (nextText.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = nextText,
                                color = Color(config.inactiveColorArgb).copy(alpha = 0.55f),
                                fontSize = (config.inactiveSizeSp * 0.82f).sp,
                                textAlign = align,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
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

        fun syncState(context: Context) {
            val cfg = LyricsThemeStore.init(context).value
            val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
            val intent = Intent(context, FloatingLyricsService::class.java)
            if (cfg.floatingEnabled && canOverlay) {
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
