package com.deniscerri.ytdl.vault.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocation
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.TimeBar
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec
import com.deniscerri.ytdl.ui.compose.play.video.formatCompactBoostSpeed
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.ui.compose.vault.VaultPlayerScreen
import com.deniscerri.ytdl.ui.compose.vault.VaultPlayerUiState
import com.deniscerri.ytdl.ui.play.VideoPlayerOverlays
import com.deniscerri.ytdl.ui.play.VideoZoomController
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultRuntimeGuard
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.VaultTheftDetector
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.playback.VaultDataSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Strictly foreground-only ExoPlayer for Private Vault items matching the main Play player UX:
 * - Same `PlayerView` controller (`exo_vault_player_control_view`), `DefaultTimeBar`, gestures
 *   (pinch-to-zoom, swipe brightness/volume/seek, double-tap, hold-to-2x `0.25x..4.0x`).
 * - Zero `PlaybackService`, zero `MediaSession`, zero notifications, zero background play, zero PiP.
 * - `FLAG_SECURE` + `setRecentsScreenshotEnabled(false)` + blackout veil on unexpected pause/Home/Power.
 * - Smooth animated close when pressing Back; instant 0ms lock + blackout on Home/Recents/Power.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VaultVideoPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private var centeredSubtitleView: SubtitleView? = null
    private var uiState by mutableStateOf(VaultPlayerUiState())
    private var surfaceEpoch by mutableIntStateOf(0)
    private var surfaceUsedSoftwareAv1 = false
    private var surfaceRecoveredUuid: String? = null
    private var pendingSurfaceMediaItem: MediaItem? = null
    private var pendingSurfaceRecoverPosMs: Long? = null

    private var screenControlsLocked = false
    private var isMuted = false
    private var speedIndex = 1 // 1.0x in speeds
    private var originalPlaybackSpeed = 1.0f
    private var portraitResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var landscapeResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT

    private fun isPortraitOrientation(config: Configuration = resources.configuration): Boolean =
        config.orientation == Configuration.ORIENTATION_PORTRAIT

    private fun canUseZoomOrFill(config: Configuration = resources.configuration): Boolean {
        val size = player?.videoSize
        return VideoPlayerUtil.canUseZoomOrFillInOrientation(
            isPortrait = isPortraitOrientation(config),
            videoWidth = size?.width ?: 0,
            videoHeight = size?.height ?: 0,
        )
    }

    private fun effectiveResizeMode(config: Configuration = resources.configuration): Int {
        val isPortrait = isPortraitOrientation(config)
        val requested = if (isPortrait) portraitResizeMode else landscapeResizeMode
        val size = player?.videoSize
        return VideoPlayerUtil.resolveEffectiveResizeMode(
            requestedMode = requested,
            isPortrait = isPortrait,
            videoWidth = size?.width ?: 0,
            videoHeight = size?.height ?: 0,
        )
    }

    private var renderedFirstFrame = false
    private var showRemainingTime = false
    private var vaultLiveScrubPreview = true
    private var vaultSubtitleEnabled = false
    private var vaultSubtitleLang = ""
    private var vaultVideoEndBehavior = com.deniscerri.ytdl.vault.VaultVideoEndBehavior.EXIT_TO_VAULT
    private var vaultEndCountdownEnabled = true
    private var vaultEqualizerEnabled = false
    private var vaultSeekbarStyle = com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig.DEFAULT_VAULT
    private var pendingEndAction: PendingEndAction? = null
    private var endCountdownRemainingSec = 0
    private var cachedScreenshotProtectionEnabled = true
    private var vaultItemsDir: java.io.File? = null
    private var zeroingAllocator: VaultZeroingAllocator? = null
    private var currentVaultUuid: String? = null
    private var playlistUuids: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var currentPlaylistIndex: Int = 0
    private var lastPanX = 0f
    private var lastPanY = 0f
    private var controllerVisible = false
    private var pendingResumePositionMs = 0L
    private var showedResumeBanner = false
    private var needsSurfaceRebind = false

    // Seekbar scrubbing state (live in-video preview toggleable in Vault Settings)
    private var scrubPreview: View? = null
    private var scrubPreviewTime: TextView? = null
    private var vaultTimeBar: com.deniscerri.ytdl.ui.play.ChapterTimeBar? = null
    private var isScrubbingSeekBar = false
    private var resumeAfterScrub = false
    private var pendingPreviewFraction = 0.5f
    private var lastLiveSeekElapsedMs = 0L
    private var pendingLiveSeekPosMs = 0L
    private var lastControllerPingElapsedMs = 0L

    private val vaultSurfaceRefreshRunnable = Runnable {
        refreshVaultSurfaceAfterResume(forceRebind = false)
    }

    private val vaultDeferredSurfaceReattachRunnable = Runnable {
        if (!::playerView.isInitialized || panicLocked || smoothExitInFlight) return@Runnable
        val p = player ?: return@Runnable
        playerView.player = p
        needsSurfaceRebind = false
        playerView.onResume()
        playerView.resizeMode = effectiveResizeMode()
        zoomController.syncAspectRatio(p.videoSize)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        scheduleVaultPausedFrameNudge()
    }

    private val vaultPausedFrameNudgeRunnable = Runnable {
        if (!::playerView.isInitialized || panicLocked || smoothExitInFlight) return@Runnable
        val p = player ?: return@Runnable
        if (!p.isPlaying && p.playbackState == Player.STATE_READY) {
            p.seekTo(p.currentPosition.coerceAtLeast(0L))
        }
    }

    private val hideScrubPreviewRunnable = Runnable {
        if (!isScrubbingSeekBar) hideScrubPreview()
    }

    private val liveSeekRunnable = Runnable {
        if (isScrubbingSeekBar && vaultLiveScrubPreview) {
            lastLiveSeekElapsedMs = SystemClock.elapsedRealtime()
            player?.seekTo(pendingLiveSeekPosMs.coerceAtLeast(0L))
        }
    }

    private val zoomController by lazy {
        VideoZoomController { scale, _ ->
            uiState = uiState.copy(zoomScale = scale)
        }
    }

    private val hideZoomPillRunnable = Runnable {
        uiState = uiState.copy(zoomPillVisible = false)
    }

    private fun showZoomPillTemporarily(autoHide: Boolean = true) {
        handler.removeCallbacks(hideZoomPillRunnable)
        uiState = uiState.copy(zoomPillVisible = true)
        if (autoHide) {
            handler.postDelayed(hideZoomPillRunnable, ZOOM_PILL_TIMEOUT_MS)
        }
    }

    private fun hideZoomPillImmediately() {
        handler.removeCallbacks(hideZoomPillRunnable)
        uiState = uiState.copy(zoomPillVisible = false)
    }

    private var keepOpenOnBack = false
    private var inactivityLockSeconds = 120
    private var theftSensitivity = VaultTheftSensitivity.BALANCED
    private var activeSessionGeneration: Long = -1L
    private val activeOverlayDialogs = LinkedHashSet<com.google.android.material.bottomsheet.BottomSheetDialog>()
    private var internalOverlayCount = 0
    private var panicLocked = false
    private var exitingToGallery = false
    private var smoothExitInFlight = false

    private lateinit var theftDetector: VaultTheftDetector
    private lateinit var inactivityWatchdog: VaultRuntimeGuard.InactivityWatchdog

    // Gesture & speed boost state
    private var gestureMode = GestureMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var gestureStartPosition = 0L
    private var gestureStartRawBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    private var gestureStartBrightnessPercent = 50f
    private var gestureStartVolume = 0
    private var gestureStartVolumePercent = 50f
    private var pendingSeekMs = 0L
    private var lastTapUpTime = 0L
    private var lastTapX = 0f
    private var doubleTapPending = false
    private var isScaling = false
    private var multiTouchSession = false
    private var ignoreGestureFromEdge = false
    private var edgeSwipeMoved = false

    private var isSpeedBoostActive = false
    private var speedBoostStartX = 0f
    private var currentBoostIndex = 4 // 2.0x in boostSpeeds

    private val handler = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    private val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f)
    private val boostSpeeds = floatArrayOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f)

    private val speedBoostRunnable = Runnable { startSpeedBoost() }
    private val collapseSpeedBarRunnable = Runnable {
        uiState = uiState.copy(showBoostTicks = false)
    }
    private val hideLevelIndicatorRunnable = Runnable {
        uiState = uiState.copy(levelVisible = false)
    }
    private val hideResumeBannerRunnable = Runnable {
        pendingResumePositionMs = 0L
        uiState = uiState.copy(resumeBannerText = null)
    }

    private sealed class PendingEndAction {
        data object ExitToVault : PendingEndAction()
        data class PlayNext(val targetIndex: Int) : PendingEndAction()
        data object ReplayCurrent : PendingEndAction()
    }

    private val endCountdownTickRunnable = object : Runnable {
        override fun run() {
            val action = pendingEndAction ?: return
            if (panicLocked || smoothExitInFlight || !VaultSessionManager.isUnlocked.value) {
                cancelEndCountdown()
                return
            }
            if (endCountdownRemainingSec <= 1) {
                executeEndAction(action)
            } else {
                endCountdownRemainingSec--
                publishEndCountdownUi(action, endCountdownRemainingSec)
                handler.postDelayed(this, 1_000L)
            }
        }
    }
    private val periodicPositionSaveRunnable = object : Runnable {
        override fun run() {
            if (!panicLocked && !smoothExitInFlight && VaultSessionManager.isUnlocked.value) {
                saveVaultPositionAsync()
                handler.postDelayed(this, POSITION_SAVE_INTERVAL_MS)
            }
        }
    }

    private val scaleGestureDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                multiTouchSession = true
                cancelActiveSingleFingerGesture()
                zoomController.onPinchBegin(detector.focusX, detector.focusY)
                showZoomPillTemporarily(autoHide = false)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomController.onPinchScale(detector.scaleFactor, detector.focusX, detector.focusY)
                showZoomPillTemporarily(autoHide = false)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
                zoomController.onPinchEnd()
                if (zoomController.isZoomed) {
                    showZoomPillTemporarily(autoHide = true)
                } else {
                    hideZoomPillImmediately()
                }
            }
        }).apply {
            // Keep scaling strictly 2-finger pinch so single-finger double-tap never triggers scale
            isQuickScaleEnabled = false
        }
    }

    private val securityReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> triggerPanicLockAndExit()
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    player?.pause()
                    isMuted = true
                    player?.volume = 0f
                    updateMuteIcon()
                    updatePlayPauseIcon()
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        // Fail closed before first frame renders; apply user's persisted preference asynchronously.
        VaultRuntimeGuard.applyWindowSecurity(this, protectScreenshots = true)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            triggerPanicLockAndExit()
            return
        }

        val handoffToken = intent.getStringExtra(EXTRA_HANDOFF_TOKEN)
        intent.removeExtra(EXTRA_HANDOFF_TOKEN)
        val handoff = VaultSessionManager.consumePlaybackHandoff(handoffToken)
        val sessionSnapshot = VaultSessionManager.snapshotOrNull()
        val isDecoy = sessionSnapshot?.isDecoy ?: false
        activeSessionGeneration = sessionSnapshot?.generation ?: -1L
        sessionSnapshot?.close()

        if (handoff == null || sessionSnapshot == null || !VaultSessionManager.isUnlocked.value) {
            triggerPanicLockAndExit()
            return
        }
        val uuid = handoff.uuid
        val title = handoff.title.ifBlank { "Private Video" }
        currentVaultUuid = uuid
        vaultItemsDir = VaultStorage.itemsDir(this, isDecoy)
        playlistUuids = handoff.playlistUuids.ifEmpty { listOf(uuid) }
        playlistTitles = handoff.playlistTitles.ifEmpty { listOf(title) }
        currentPlaylistIndex = handoff.startIndex
            .takeIf { it in playlistUuids.indices && playlistUuids[it] == uuid }
            ?: playlistUuids.indexOf(uuid).coerceAtLeast(0)

        // Pause normal app audio silently without registering auto-resume on exit.
        PlaybackController.pause()

        theftDetector = VaultTheftDetector(this) {
            Toast.makeText(this, R.string.vault_locked_toast, Toast.LENGTH_SHORT).show()
            triggerPanicLockAndExit()
        }
        inactivityWatchdog = VaultRuntimeGuard.InactivityWatchdog {
            triggerPanicLockAndExit()
        }

        val composeView = ComposeView(this).apply {
            VaultRuntimeGuard.hardenView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    VaultPlayerScreen(
                        state = uiState,
                        player = player,
                        surfaceEpoch = surfaceEpoch,
                        onPlayerReady = { pv ->
                            if (!::playerView.isInitialized || playerView !== pv) {
                                val currentTitle = playlistTitles.getOrNull(currentPlaylistIndex)
                                    .orEmpty()
                                    .ifBlank { title }
                                initPlayerView(pv, currentTitle)
                            }
                        },
                        onPlayerRelease = { oldPv ->
                            oldPv.removeCallbacks(vaultSurfaceRefreshRunnable)
                            oldPv.removeCallbacks(vaultDeferredSurfaceReattachRunnable)
                            oldPv.removeCallbacks(vaultPausedFrameNudgeRunnable)
                        },
                        onUnlockClick = {
                            setLocked(false)
                        },
                        onZoomOut = {
                            zoomController.zoomByStep(-0.5f)
                            if (zoomController.isZoomed) showZoomPillTemporarily(autoHide = true)
                            else hideZoomPillImmediately()
                        },
                        onZoomIn = {
                            zoomController.zoomByStep(0.5f)
                            showZoomPillTemporarily(autoHide = true)
                        },
                        onCenterZoom = {
                            zoomController.centerZoom()
                            if (zoomController.isZoomed) showZoomPillTemporarily(autoHide = true)
                            else hideZoomPillImmediately()
                        },
                        onResetZoom = {
                            zoomController.reset()
                            hideZoomPillImmediately()
                        },
                        onResumeSavedClick = { resumeVaultVideoPosition() },
                        onEndCountdownConfirm = {
                            val action = pendingEndAction ?: return@VaultPlayerScreen
                            executeEndAction(action)
                        },
                        onEndCountdownCancel = { cancelEndCountdown() },
                    )
                }
            }
        }
        setContentView(composeView)
        setupImmersiveMode()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackAction()
                }
            }
        )

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }
        registerReceiver(securityReceiver, filter)

        lifecycleScope.launch {
            val (secure, vaultSettings) = withContext(Dispatchers.IO) {
                val settings = runCatching {
                    VaultRepository.loadSettings(this@VaultVideoPlayerActivity)
                }.getOrNull()
                // MED-04: Decoy playback must read Decoy's own encrypted screenshot setting,
                // never the Primary Vault envelope's flag.
                val protect = if (isDecoy) {
                    settings?.screenshotProtectionEnabled ?: true
                } else {
                    runCatching {
                        VaultRepository.isScreenshotProtectionEnabled(this@VaultVideoPlayerActivity)
                    }.getOrDefault(true)
                }
                protect to settings
            }
            if (panicLocked || smoothExitInFlight || isFinishing || isDestroyed || !VaultSessionManager.isUnlocked.value) {
                return@launch
            }
            cachedScreenshotProtectionEnabled = secure || isGlobalIncognitoEnabled()
            VaultRuntimeGuard.applyWindowSecurity(this@VaultVideoPlayerActivity, cachedScreenshotProtectionEnabled)
            keepOpenOnBack = vaultSettings?.keepOpenOnPlayerBack ?: false
            inactivityLockSeconds = vaultSettings?.inactivityLockSeconds ?: 120
            theftSensitivity = vaultSettings?.theftLockSensitivity ?: VaultTheftSensitivity.BALANCED
            vaultLiveScrubPreview = vaultSettings?.liveScrubPreview ?: true
            showRemainingTime = vaultSettings?.showRemainingTime ?: false
            vaultSubtitleEnabled = vaultSettings?.subtitleEnabled ?: false
            vaultSubtitleLang = vaultSettings?.subtitleLang.orEmpty()
            vaultVideoEndBehavior = vaultSettings?.videoEndBehavior
                ?: com.deniscerri.ytdl.vault.VaultVideoEndBehavior.EXIT_TO_VAULT
            vaultEndCountdownEnabled = vaultSettings?.endCountdownEnabled ?: true
            val loadedVaultEq = (vaultSettings?.vaultEqualizerState
                ?: com.deniscerri.ytdl.playback.audio.EqualizerState())
                .copy(enabled = vaultSettings?.equalizerEnabled ?: false, applyToVideo = true)
            vaultEqualizerEnabled = loadedVaultEq.enabled
            com.deniscerri.ytdl.playback.audio.EqualizerStore.init(this@VaultVideoPlayerActivity)
            com.deniscerri.ytdl.playback.audio.EqualizerStore.loadVaultState(loadedVaultEq)
            val loadedVaultSeekbarStyle = vaultSettings?.seekbarStyle
                ?: com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig.DEFAULT_VAULT
            vaultSeekbarStyle = loadedVaultSeekbarStyle
            com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.loadVaultStyle(loadedVaultSeekbarStyle)
            vaultTimeBar?.setSeekbarStyle(loadedVaultSeekbarStyle)
            refreshVaultSeekbarColor(loadedVaultSeekbarStyle, uuid)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                theftDetector.start(theftSensitivity)
                // MED-07: Apply loaded inactivityLockSeconds to watchdog immediately when paused.
                if (::inactivityWatchdog.isInitialized && player?.isPlaying != true) {
                    inactivityWatchdog.arm(inactivityLockSeconds)
                }
            }
            initPlayer(uuid)
        }
    }

    private fun initPlayerView(pv: PlayerView, title: String) {
        playerView = pv
        zoomController.attach(pv)
        pv.resizeMode = effectiveResizeMode()
        // Mount a viewport-bounded SubtitleView directly on PlayerView (outside AspectRatioFrameLayout)
        // so pinch-to-zoom never crops subtitles at the bottom or side edges.
        centeredSubtitleView = VideoPlayerOverlays.mountViewportSubtitleView(pv, this, isVaultSession = true)
        // The vault controller is the PlayerView's real controller (player_view_host_vault.xml),
        // so there is exactly one control set and no leftover main-player controls.
        val initialBarColor = resolveVaultSeekbarBaseColor(vaultSeekbarStyle)
        val timeBar = playerView.findViewById<com.deniscerri.ytdl.ui.play.ChapterTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            setPlayedColor(initialBarColor)
            setScrubberColor(initialBarColor)
            setSeekbarStyle(vaultSeekbarStyle)
            setPlaybackActive(player?.isPlaying == true)
        }
        vaultTimeBar = timeBar
        currentVaultUuid?.let { refreshVaultSeekbarColor(vaultSeekbarStyle, it) }
        scrubPreview = playerView.findViewById(R.id.video_scrub_preview)
        scrubPreviewTime = playerView.findViewById(R.id.video_scrub_time)
        scrubPreview?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isScrubbingSeekBar) positionScrubPreview(pendingPreviewFraction)
        }
        bindSeekPreview()

        playerView.setShutterBackgroundColor(Color.TRANSPARENT)
        playerView.setControllerShowTimeoutMs(3500)
        playerView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (v !== playerView || panicLocked || smoothExitInFlight) return
                val p = player ?: return
                if (playerView.player !== p) {
                    playerView.player = p
                }
                playerView.onResume()
                playerView.resizeMode = effectiveResizeMode()
                zoomController.syncAspectRatio(p.videoSize)
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
                if (pendingSurfaceMediaItem != null || pendingSurfaceRecoverPosMs != null) {
                    playerView.post {
                        if (::playerView.isInitialized && playerView === v && !panicLocked && !smoothExitInFlight) {
                            runPendingVaultSurfaceAction()
                        }
                    }
                }
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        player?.let { p ->
            if (playerView.isAttachedToWindow && playerView.player !== p) {
                playerView.player = p
                playerView.onResume()
                playerView.resizeMode = effectiveResizeMode()
                zoomController.syncAspectRatio(p.videoSize)
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
                if (pendingSurfaceMediaItem != null || pendingSurfaceRecoverPosMs != null) {
                    playerView.post { runPendingVaultSurfaceAction() }
                }
            }
        }

        bindCustomControls(title)

        playerView.findViewById<View>(R.id.video_top_bar)?.visibility = View.VISIBLE
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.visibility = View.VISIBLE
        controllerVisible = playerView.isControllerFullyVisible
        uiState = uiState.copy(controlsVisible = controllerVisible && !screenControlsLocked)
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            val visible = visibility == View.VISIBLE
            controllerVisible = visible
            uiState = uiState.copy(controlsVisible = visible && !screenControlsLocked)
            if (visible) {
                playerView.findViewById<View>(R.id.video_top_bar)?.visibility = View.VISIBLE
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.visibility = View.VISIBLE
                updateDurationDisplay()
                if (zoomController.isZoomed) {
                    showZoomPillTemporarily(autoHide = true)
                }
            }
        })

        playerView.setOnTouchListener { _, event -> handleTouch(event) }
    }

    private fun runPendingVaultSurfaceAction() {
        val p = player ?: return
        val nextItem = pendingSurfaceMediaItem
        if (nextItem != null) {
            pendingSurfaceMediaItem = null
            pendingSurfaceRecoverPosMs = null
            p.setMediaItem(nextItem)
            p.prepare()
            p.playWhenReady = true
            return
        }
        val recoverPos = pendingSurfaceRecoverPosMs ?: return
        pendingSurfaceRecoverPosMs = null
        p.stop()
        p.seekTo(recoverPos.coerceAtLeast(0L))
        p.prepare()
        p.playWhenReady = true
    }

    // --- Vault seekbar scrubbing preview (live in-video toggle, zero disk plaintext) ---------

    private fun bindSeekPreview() {
        val bar = vaultTimeBar ?: return
        bar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                if (panicLocked || smoothExitInFlight) return
                isScrubbingSeekBar = true
                handler.removeCallbacks(hideScrubPreviewRunnable)
                handler.removeCallbacks(liveSeekRunnable)

                if (vaultLiveScrubPreview) {
                    holdPlaybackForPreview()
                    player?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                    lastLiveSeekElapsedMs = SystemClock.elapsedRealtime()
                    pendingLiveSeekPosMs = position
                    player?.seekTo(position.coerceAtLeast(0L))
                }
                vaultTimeBar?.setScrubState(true, position, player?.duration?.takeIf { it > 0L } ?: 0L)
                showScrubPreview(position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                if (!isScrubbingSeekBar || panicLocked || smoothExitInFlight) return
                val now = SystemClock.elapsedRealtime()
                if (now - lastControllerPingElapsedMs >= 300L) {
                    lastControllerPingElapsedMs = now
                    playerView.showController()
                }
                vaultTimeBar?.setScrubState(true, position, player?.duration?.takeIf { it > 0L } ?: 0L)
                showScrubPreview(position)
                if (vaultLiveScrubPreview) {
                    scheduleLiveSeek(position, now)
                }
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                isScrubbingSeekBar = false
                vaultTimeBar?.setScrubState(false, position, player?.duration?.takeIf { it > 0L } ?: 0L)
                handler.removeCallbacks(liveSeekRunnable)
                player?.setSeekParameters(SeekParameters.EXACT)
                if (!canceled && !panicLocked && !smoothExitInFlight) {
                    player?.seekTo(position.coerceAtLeast(0L))
                    updateDurationDisplay()
                }
                releasePlaybackAfterPreview()
                handler.removeCallbacks(hideScrubPreviewRunnable)
                handler.postDelayed(hideScrubPreviewRunnable, 140L)
            }
        })
    }

    private fun scheduleLiveSeek(positionMs: Long, nowMs: Long) {
        pendingLiveSeekPosMs = positionMs
        val elapsed = nowMs - lastLiveSeekElapsedMs
        if (elapsed >= LIVE_SEEK_THROTTLE_MS) {
            handler.removeCallbacks(liveSeekRunnable)
            lastLiveSeekElapsedMs = nowMs
            player?.seekTo(positionMs.coerceAtLeast(0L))
        } else {
            handler.removeCallbacks(liveSeekRunnable)
            handler.postDelayed(liveSeekRunnable, LIVE_SEEK_THROTTLE_MS - elapsed)
        }
    }

    private fun holdPlaybackForPreview() {
        cancelEndCountdown()
        val p = player ?: return
        if (!resumeAfterScrub) {
            resumeAfterScrub = p.playWhenReady && p.playbackState != Player.STATE_ENDED
            if (resumeAfterScrub) p.pause()
        }
    }

    private fun releasePlaybackAfterPreview() {
        if (!resumeAfterScrub) return
        resumeAfterScrub = false
        if (!panicLocked && !smoothExitInFlight) {
            player?.play()
        }
    }

    private fun showScrubPreview(positionMs: Long) {
        val duration = currentDuration()
        if (duration <= 0L) return
        val preview = scrubPreview ?: return
        val fraction = (positionMs.toFloat() / duration).coerceIn(0f, 1f)

        preview.visibility = View.VISIBLE
        scrubPreviewTime?.text = PlaybackExtrasCodec.formatTimestampMs(positionMs)

        pendingPreviewFraction = fraction
        positionScrubPreview(fraction)
    }

    private fun positionScrubPreview(fraction: Float) {
        val preview = scrubPreview ?: return
        val bar = vaultTimeBar ?: return
        val parent = preview.parent as? View ?: return
        if (parent.width <= 0 || preview.width <= 0) return

        val usableWidth = (bar.width - bar.paddingLeft - bar.paddingRight).coerceAtLeast(1)
        val thumbX = bar.paddingLeft + fraction.coerceIn(0f, 1f) * usableWidth

        var x = thumbX
        var y = 0f
        var view: View? = bar
        while (view != null && view !== parent) {
            x += view.left + view.translationX
            y += view.top + view.translationY
            view = view.parent as? View
        }

        val margin = 8f * resources.displayMetrics.density
        val maxX = (parent.width - preview.width - margin).coerceAtLeast(margin)
        preview.x = (x - preview.width / 2f).coerceIn(margin, maxX)

        val gap = 12f * resources.displayMetrics.density
        preview.y = (y - gap - preview.height).coerceAtLeast(margin)
    }

    private fun hideScrubPreview() {
        val wasScrubbing = isScrubbingSeekBar
        isScrubbingSeekBar = false
        handler.removeCallbacks(hideScrubPreviewRunnable)
        handler.removeCallbacks(liveSeekRunnable)
        if (wasScrubbing) {
            player?.setSeekParameters(SeekParameters.EXACT)
        }
        scrubPreview?.visibility = View.INVISIBLE
    }

    private fun clearScrubPreview() {
        hideScrubPreview()
        resumeAfterScrub = false
    }

    private fun bindCustomControls(title: String) {
        playerView.findViewById<View>(R.id.vault_player_back)?.setOnClickListener {
            handleBackAction()
        }

        playerView.findViewById<TextView>(R.id.vault_player_title)?.apply {
            text = title
        }

        val speedBtn = playerView.findViewById<TextView>(R.id.vault_player_speed)
        speedBtn?.text = formatPillSpeed(originalPlaybackSpeed)
        speedBtn?.setOnClickListener {
            speedIndex = (speedIndex + 1) % speeds.size
            val spd = speeds[speedIndex]
            originalPlaybackSpeed = spd
            player?.playbackParameters = PlaybackParameters(spd, 1.0f)
            val label = formatPillSpeed(spd)
            speedBtn.text = label
            showUnifiedFeedback(R.drawable.ic_speed_play, "${formatSpeedLabel(spd)} ${getString(R.string.speed)}")
        }

        playerView.findViewById<ImageButton>(R.id.vault_player_settings)?.setOnClickListener {
            val p = player ?: return@setOnClickListener
            val secure = cachedScreenshotProtectionEnabled || isGlobalIncognitoEnabled()
            VideoPlayerOverlays.showPlayerSettingsSheet(
                context = this,
                player = p,
                playerView = playerView,
                subtitleViewOverride = centeredSubtitleView,
                currentResizeMode = effectiveResizeMode(),
                allowZoomFill = canUseZoomOrFill(),
                backgroundPlayEnabled = false,
                onSpeedSelected = { spd ->
                    originalPlaybackSpeed = spd
                    p.playbackParameters = PlaybackParameters(spd, 1.0f)
                    speedBtn?.text = formatPillSpeed(spd)
                    val matchedIdx = speeds.indexOfFirst { abs(it - spd) < 0.04f }
                    if (matchedIdx >= 0) speedIndex = matchedIdx
                },
                onResizeModeSelected = { mode ->
                    setVideoResizeMode(mode)
                },
                onBackgroundPlayToggled = {},
                onOpenSponsorBlock = {},
                onImportSubtitle = null,
                onOpenEqualizer = {
                    com.deniscerri.ytdl.ui.compose.play.showEqualizerBottomSheetDialog(
                        context = this,
                        isVaultSession = true,
                        secureWindow = secure,
                        onVaultStatePersist = { nextEq ->
                            vaultEqualizerEnabled = nextEq.enabled
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching {
                                    VaultRepository.updateEncryptedPlaybackPrefs(this@VaultVideoPlayerActivity) { cur ->
                                        cur.copy(
                                            equalizerEnabled = nextEq.enabled,
                                            vaultEqualizerState = nextEq,
                                        )
                                    }
                                }
                            }
                        },
                        onDialogCreated = { d ->
                            activeOverlayDialogs.add(d)
                        },
                        onUserInteraction = {
                            if (::inactivityWatchdog.isInitialized) inactivityWatchdog.poke()
                        },
                        onDialogVisibilityChange = { visible ->
                            if (!visible) {
                                activeOverlayDialogs.removeAll { !it.isShowing }
                            }
                            onInternalOverlayChanged(visible)
                        },
                    )
                },
                equalizerSummary = run {
                    val eq = com.deniscerri.ytdl.playback.audio.EqualizerStore.vaultState.value
                    eq.summaryLabel(activeForCurrentPlayer = eq.enabled)
                },
                onOpenInfo = {
                    val activeUuid = currentVaultUuid
                    val itemsDir = vaultItemsDir
                        ?: VaultStorage.itemsDir(this, VaultSessionManager.isDecoySession, createIfMissing = false)
                    val fallbackTitle = playlistTitles.getOrNull(currentPlaylistIndex).orEmpty()
                        .ifBlank { "Private Video" }
                    if (!activeUuid.isNullOrBlank() && VaultSessionManager.isUnlocked.value) {
                        val cachedBmp = com.deniscerri.ytdl.vault.VaultThumbnailCache.getCached(
                            activeUuid,
                            VaultSessionManager.generation()
                        )
                        com.deniscerri.ytdl.ui.compose.play.showMediaInfoBottomSheetDialog(
                            context = this,
                            titleHint = fallbackTitle,
                            isVideoHint = true,
                            isVault = true,
                            secureWindow = secure,
                            vaultThumbnail = cachedBmp,
                            loadDetails = {
                                val meta = VaultRepository.loadItemMeta(this, activeUuid)
                                    ?: com.deniscerri.ytdl.vault.VaultItemMeta(
                                        id = activeUuid,
                                        title = fallbackTitle,
                                        originalFileName = "",
                                        durationMs = p.duration.coerceAtLeast(0L),
                                        filesizeBytes = 0L,
                                        width = p.videoSize.width,
                                        height = p.videoSize.height,
                                        mimeType = "video/mp4",
                                        dateAddedMs = 0L,
                                        sourceUrl = "",
                                    )
                                com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.inspectVaultItem(
                                    context = this,
                                    meta = meta,
                                    itemsDir = itemsDir,
                                    player = p,
                                )
                            },
                            onDialogCreated = { d ->
                                activeOverlayDialogs.add(d)
                            },
                            onDialogVisibilityChange = { visible ->
                                if (!visible) {
                                    activeOverlayDialogs.removeAll { !it.isShowing }
                                }
                                onInternalOverlayChanged(visible)
                            },
                        )
                    }
                },
                onSubtitlesOrAudioChanged = {
                    syncVaultSubtitleVisibility()
                },
                showBackgroundPlay = false,
                showSponsorBlock = false,
                useGlobalPlaybackState = false,
                secureWindow = secure,
                isVaultSession = true,
                onSubtitlePreferenceChanged = { enabled, lang ->
                    vaultSubtitleEnabled = enabled
                    vaultSubtitleLang = lang.orEmpty()
                    lifecycleScope.launch(Dispatchers.IO) {
                        runCatching {
                            VaultRepository.updateEncryptedPlaybackPrefs(this@VaultVideoPlayerActivity) { cur ->
                                cur.copy(
                                    subtitleEnabled = enabled,
                                    subtitleLang = lang.orEmpty(),
                                )
                            }
                        }
                    }
                },
                onDialogCreated = { d ->
                    activeOverlayDialogs.add(d)
                },
                onUserInteraction = {
                    if (::inactivityWatchdog.isInitialized) inactivityWatchdog.poke()
                },
                onDialogVisibilityChange = { visible ->
                    if (!visible) {
                        activeOverlayDialogs.removeAll { !it.isShowing }
                    }
                    onInternalOverlayChanged(visible)
                },
            )
        }

        playerView.useController = !screenControlsLocked
        playerView.findViewById<ImageButton>(R.id.vault_player_screen_lock)?.apply {
            setImageResource(if (screenControlsLocked) R.drawable.ic_lock else R.drawable.ic_unlock)
            setOnClickListener {
                setLocked(!screenControlsLocked)
            }
        }

        playerView.findViewById<ImageButton>(R.id.vault_player_prev)?.setOnClickListener {
            runCatching { playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
            playPreviousVaultItem()
        }

        playerView.findViewById<ImageButton>(R.id.vault_player_next)?.setOnClickListener {
            runCatching { playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
            playNextVaultItem()
        }

        playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause)?.setOnClickListener {
            cancelEndCountdown()
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) {
                p.pause()
            } else {
                if (p.playbackState == Player.STATE_ENDED) {
                    p.seekTo(0L)
                }
                p.play()
            }
            updatePlayPauseIcon()
        }

        playerView.findViewById<ImageButton>(R.id.vault_player_mute)?.setOnClickListener {
            isMuted = !isMuted
            player?.volume = if (isMuted) 0f else 1f
            updateMuteIcon()
            showUnifiedFeedback(
                if (isMuted) R.drawable.ic_volume_mute else R.drawable.ic_volume_up,
                getString(if (isMuted) R.string.vault_player_muted else R.string.volume)
            )
        }

        playerView.findViewById<ImageButton>(R.id.vault_player_aspect)?.setOnClickListener {
            cycleResizeMode()
        }

        val durationView = playerView.findViewById<TextView>(androidx.media3.ui.R.id.exo_duration)
        durationView?.isClickable = true
        durationView?.isFocusable = true
        durationView?.setOnClickListener {
            showRemainingTime = !showRemainingTime
            updateDurationDisplay()
            val updatedRemaining = showRemainingTime
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    VaultRepository.updateEncryptedPlaybackPrefs(this@VaultVideoPlayerActivity) { cur ->
                        cur.copy(showRemainingTime = updatedRemaining)
                    }
                }
            }
        }

        val controllerView = playerView.findViewById<androidx.media3.ui.PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
        controllerView?.setProgressUpdateListener { position, _ ->
            val duration = currentDuration()
            if (showRemainingTime) {
                val remaining = (duration - position).coerceAtLeast(0L)
                durationView?.text = "-${remaining.toStringTimeStamp()}"
            } else if (duration > 0L) {
                durationView?.text = duration.toStringTimeStamp()
            }
        }

        VideoPlayerOverlays.applySubtitleStyle(playerView, this, centeredSubtitleView, isVaultSession = true)
        player?.let { p ->
            centeredSubtitleView?.setCues(VideoPlayerOverlays.centerSubtitleCues(p.currentCues.cues))
        }
        syncVaultSubtitleVisibility()
        updateMuteIcon()
        updatePlayPauseIcon()
        updatePrevNextButtons()
        updateDurationDisplay()
    }

    private fun updatePrevNextButtons() {
        if (!::playerView.isInitialized) return
        val hasNext = currentPlaylistIndex < playlistUuids.lastIndex
        playerView.findViewById<ImageButton>(R.id.vault_player_next)?.apply {
            isEnabled = hasNext
            alpha = if (hasNext) 1f else 0.45f
        }
    }

    private fun playPreviousVaultItem() {
        val p = player ?: return
        if (p.currentPosition > 3_000L || currentPlaylistIndex <= 0) {
            p.seekTo(0L)
            updateDurationDisplay()
            return
        }
        switchToVaultItem(currentPlaylistIndex - 1)
    }

    private fun playNextVaultItem() {
        if (currentPlaylistIndex >= playlistUuids.lastIndex) return
        switchToVaultItem(currentPlaylistIndex + 1)
    }

    private fun switchToVaultItem(targetIndex: Int) {
        if (targetIndex !in playlistUuids.indices || panicLocked || smoothExitInFlight) return
        cancelEndCountdown()
        val p = player ?: return
        cancelActiveSingleFingerGesture()
        multiTouchSession = false
        isScaling = false
        ignoreGestureFromEdge = false
        edgeSwipeMoved = false
        saveVaultPositionAsync()

        currentPlaylistIndex = targetIndex
        val nextUuid = playlistUuids[targetIndex]
        val nextTitle = playlistTitles.getOrNull(targetIndex).orEmpty().ifBlank { "Private Video" }
        currentVaultUuid = nextUuid
        refreshVaultSeekbarColor(vaultSeekbarStyle, nextUuid)
        surfaceRecoveredUuid = null
        renderedFirstFrame = false
        pendingResumePositionMs = 0L
        showedResumeBanner = false
        clearScrubPreview()
        p.setSeekParameters(SeekParameters.EXACT)
        handler.removeCallbacks(hideResumeBannerRunnable)
        uiState = uiState.copy(isLoading = true, resumeBannerText = null)

        if (::playerView.isInitialized) {
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = effectiveResizeMode()
            playerView.findViewById<TextView>(R.id.vault_player_title)?.text = nextTitle
            updatePrevNextButtons()
        }

        val mediaItem = MediaItem.Builder()
            .setMediaId("vault:$nextUuid")
            .setUri("vault://$nextUuid")
            .build()
        if (surfaceUsedSoftwareAv1) {
            // Allocate a fresh TextureView before preparing the next item so MediaCodec never
            // inherits a SurfaceTexture left bound to NATIVE_WINDOW_API_CPU by Libdav1dVideoRenderer.
            surfaceUsedSoftwareAv1 = false
            pendingSurfaceMediaItem = mediaItem
            pendingSurfaceRecoverPosMs = null
            if (::playerView.isInitialized) {
                playerView.onPause()
                playerView.player = null
            }
            p.clearVideoSurface()
            surfaceEpoch++
        } else {
            p.setMediaItem(mediaItem)
            p.prepare()
            p.playWhenReady = true
        }
        loadSavedResumePositionAsync(nextUuid)
    }

    private fun loadSavedResumePositionAsync(uuid: String) {
        val resumeEnabled = PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean("resume_video_playback", true)
        if (!resumeEnabled) return
        lifecycleScope.launch {
            val meta = VaultRepository.loadItemMeta(this@VaultVideoPlayerActivity, uuid)
            if (currentVaultUuid != uuid || panicLocked || smoothExitInFlight) return@launch
            val savedPos = meta?.lastPositionMs ?: 0L
            val savedDur = (meta?.durationMs ?: 0L).takeIf { it > 0L } ?: currentDuration()
            if (savedPos >= 5_000L &&
                (savedDur <= 0L || (savedPos < (savedDur * 0.96).toLong() && savedDur - savedPos > 5_000L))
            ) {
                pendingResumePositionMs = savedPos
                maybeApplyPendingVaultResume()
            }
        }
    }

    private fun updateDurationDisplay() {
        if (!::playerView.isInitialized) return
        val durationView = playerView.findViewById<TextView>(androidx.media3.ui.R.id.exo_duration) ?: return
        val duration = currentDuration()
        if (showRemainingTime) {
            val position = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
            val remaining = (duration - position).coerceAtLeast(0L)
            durationView.text = "-${remaining.toStringTimeStamp()}"
        } else if (duration > 0L) {
            durationView.text = duration.toStringTimeStamp()
        }
    }

    private fun isGlobalIncognitoEnabled(): Boolean =
        runCatching { PreferenceManager.getDefaultSharedPreferences(this).getBoolean("incognito", false) }
            .getOrDefault(false)

    private fun dismissAllOverlayDialogs() {
        val copy = activeOverlayDialogs.toList()
        activeOverlayDialogs.clear()
        internalOverlayCount = 0
        for (d in copy) {
            runCatching { if (d.isShowing) d.dismiss() }
        }
    }

    private fun onInternalOverlayChanged(visible: Boolean) {
        internalOverlayCount = (internalOverlayCount + if (visible) 1 else -1).coerceAtLeast(0)
        if (visible && uiState.isBlackout) {
            uiState = uiState.copy(isBlackout = false)
        }
    }

    private fun syncVaultSubtitleVisibility() {
        if (!::playerView.isInitialized) return
        val active = VideoPlayerOverlays.isSubtitleActive(player)
        playerView.subtitleView?.visibility = View.GONE
        centeredSubtitleView?.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            VideoPlayerOverlays.applySubtitleStyle(playerView, this, centeredSubtitleView, isVaultSession = true)
            player?.let { p ->
                centeredSubtitleView?.setCues(VideoPlayerOverlays.centerSubtitleCues(p.currentCues.cues))
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (::inactivityWatchdog.isInitialized) {
            inactivityWatchdog.poke()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun initPlayer(uuid: String) {
        val itemsDir = vaultItemsDir ?: VaultStorage.itemsDir(this, VaultSessionManager.isDecoySession)
        val dataSourceFactory = VaultDataSourceFactory(
            itemsDir = itemsDir,
            vaultKeyProvider = { VaultSessionManager.getKeyCopyOrNull() }
        )
        val rawAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val vaultAllocator = VaultZeroingAllocator(rawAllocator)
        zeroingAllocator = vaultAllocator
        val innerLoadControl = DefaultLoadControl.Builder()
            .setAllocator(rawAllocator)
            .setBackBuffer(0, false)
            .setBufferDurationsMs(2_500, 5_000, 1_500, 2_000)
            .build()
        val vaultLoadControl = VaultZeroingLoadControl(innerLoadControl, vaultAllocator)

        val built = VideoPlayerUtil.buildPlayer(
            context = this,
            mediaSourceFactory = DefaultMediaSourceFactory(
                dataSourceFactory,
                com.deniscerri.ytdl.vault.playback.VaultExtractorsFactory(applicationContext, itemsDir)
            ),
            extensionsEnabled = true,
            loadControlOverride = vaultLoadControl,
            handleAudioFocus = true,
            isVaultPlayer = true,
            isVideoPlayback = { true },
        )
        applyEncryptedVaultSubtitlePreference(built)
        player = built
        VaultSessionManager.registerPlayer(built, expectedGeneration = activeSessionGeneration)

        if (::playerView.isInitialized) {
            playerView.player = built
            playerView.resizeMode = effectiveResizeMode()
            playerView.setShutterBackgroundColor(Color.TRANSPARENT)
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        }

        built.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                centeredSubtitleView?.setCues(VideoPlayerOverlays.centerSubtitleCues(cueGroup.cues))
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (VideoPlayerUtil.isUsingSoftwareAv1(tracks)) {
                    surfaceUsedSoftwareAv1 = true
                }
                if (vaultSubtitleEnabled) {
                    applyEncryptedVaultSubtitlePreference(built)
                }
                syncVaultSubtitleVisibility()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val heldForPreview = isScrubbingSeekBar && resumeAfterScrub
                vaultTimeBar?.setPlaybackActive(isPlaying && !heldForPreview)
                if (::playerView.isInitialized) {
                    playerView.keepScreenOn = isPlaying || heldForPreview
                    if (!heldForPreview) {
                        updatePlayPauseIcon()
                    }
                }
                if (::inactivityWatchdog.isInitialized) {
                    if (isPlaying || heldForPreview) inactivityWatchdog.disarm()
                    else inactivityWatchdog.arm(inactivityLockSeconds)
                }
                if (isPlaying) {
                    cancelEndCountdown()
                    renderedFirstFrame = true
                    uiState = uiState.copy(isLoading = false)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    renderedFirstFrame = true
                    uiState = uiState.copy(isLoading = false)
                    if (::playerView.isInitialized) {
                        playerView.resizeMode = effectiveResizeMode()
                        zoomController.syncAspectRatio(videoSize)
                        playerView.post { zoomController.reclamp() }
                    }
                }
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (::playerView.isInitialized) {
                    playerView.post { updateDurationDisplay() }
                }
            }

            override fun onRenderedFirstFrame() {
                renderedFirstFrame = true
                uiState = uiState.copy(isLoading = false)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    renderedFirstFrame = true
                    uiState = uiState.copy(isLoading = false)
                    maybeApplyPendingVaultResume()
                    if (::playerView.isInitialized) {
                        playerView.resizeMode = effectiveResizeMode()
                        zoomController.syncAspectRatio(built.videoSize)
                        playerView.post { updateDurationDisplay() }
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    saveVaultPositionAsync(overridePositionMs = 0L)
                    onVaultVideoEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val activeUuid = currentVaultUuid
                if (VideoPlayerUtil.isMediaCodecVideoRendererError(error) &&
                    !activeUuid.isNullOrBlank() &&
                    surfaceRecoveredUuid != activeUuid &&
                    !panicLocked &&
                    !smoothExitInFlight
                ) {
                    surfaceRecoveredUuid = activeUuid
                    surfaceUsedSoftwareAv1 = false
                    pendingSurfaceMediaItem = null
                    pendingSurfaceRecoverPosMs = built.currentPosition.coerceAtLeast(0L)
                    uiState = uiState.copy(isLoading = true)
                    if (::playerView.isInitialized) {
                        playerView.onPause()
                        playerView.player = null
                    }
                    built.clearVideoSurface()
                    surfaceEpoch++
                    return
                }
                val toastMsg = classifyVaultPlaybackError(error)
                Toast.makeText(
                    this@VaultVideoPlayerActivity,
                    toastMsg,
                    Toast.LENGTH_LONG
                ).show()
                handleBackAction()
            }
        })

        // Zero MediaMetadata (title, artwork, album, artist) attached to ExoPlayer.
        val mediaItem = MediaItem.Builder()
            .setMediaId("vault:$uuid")
            .setUri("vault://$uuid")
            .build()

        built.setMediaItem(mediaItem)
        built.prepare()
        built.playWhenReady = true

        loadSavedResumePositionAsync(uuid)
        handler.removeCallbacks(periodicPositionSaveRunnable)
        handler.postDelayed(periodicPositionSaveRunnable, POSITION_SAVE_INTERVAL_MS)
    }

    private fun applyEncryptedVaultSubtitlePreference(p: ExoPlayer) {
        val builder = p.trackSelectionParameters.buildUpon()
        if (!vaultSubtitleEnabled) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
            p.trackSelectionParameters = builder.build()
            return
        }
        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        val lang = vaultSubtitleLang.takeIf { it.isNotBlank() }
        if (lang != null) builder.setPreferredTextLanguage(lang)
        val textGroups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        val anySelected = textGroups.any { g -> (0 until g.length).any { g.isTrackSelected(it) } }
        if (!anySelected && textGroups.isNotEmpty()) {
            val targetGroup = textGroups.firstOrNull { g ->
                lang != null && (0 until g.length).any { g.getTrackFormat(it).language == lang }
            } ?: textGroups.first()
            val targetIdx = (0 until targetGroup.length).firstOrNull {
                lang != null && targetGroup.getTrackFormat(it).language == lang
            } ?: 0
            builder.setOverrideForType(TrackSelectionOverride(targetGroup.mediaTrackGroup, targetIdx))
        }
        p.trackSelectionParameters = builder.build()
    }

    private fun maybeApplyPendingVaultResume() {
        if (showedResumeBanner || pendingResumePositionMs < 5_000L || panicLocked || smoothExitInFlight) return
        val p = player ?: return
        if (p.playbackState != Player.STATE_READY) return
        val duration = currentDuration()
        val target = pendingResumePositionMs
        showedResumeBanner = true
        if (duration > 0L && (target >= (duration * 0.96).toLong() || duration - target <= 5_000L)) {
            pendingResumePositionMs = 0L
            return
        }
        // Start from 0:00 and offer a "Resume" banner to jump to the saved timestamp.
        handler.removeCallbacks(hideResumeBannerRunnable)
        uiState = uiState.copy(resumeBannerText = target.toStringTimeStamp())
        handler.postDelayed(hideResumeBannerRunnable, RESUME_BANNER_TIMEOUT_MS)
    }

    private fun resumeVaultVideoPosition() {
        val target = pendingResumePositionMs
        pendingResumePositionMs = 0L
        handler.removeCallbacks(hideResumeBannerRunnable)
        uiState = uiState.copy(resumeBannerText = null)
        if (target >= 5_000L) {
            player?.seekTo(target)
            updateDurationDisplay()
            saveVaultPositionAsync(overridePositionMs = target)
        }
    }

    private fun saveVaultPositionAsync(overridePositionMs: Long? = null) {
        val uuid = currentVaultUuid ?: return
        if (!VaultSessionManager.isUnlocked.value) return
        val pos = overridePositionMs ?: (player?.currentPosition ?: 0L)
        if (overridePositionMs == null && pendingResumePositionMs >= 5_000L && pos < 5_000L) {
            // Don't overwrite the saved resume timestamp before the user decides on the Resume banner
            return
        }
        val dur = currentDuration()
        lifecycleScope.launch {
            VaultRepository.updateItemPosition(this@VaultVideoPlayerActivity, uuid, pos, dur)
        }
    }

    private fun saveVaultPositionSyncBeforeLock() {
        val uuid = currentVaultUuid ?: return
        if (!VaultSessionManager.isUnlocked.value) return
        val pos = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
        if (pendingResumePositionMs >= 5_000L && pos < 5_000L) return
        val dur = currentDuration()
        runCatching {
            VaultRepository.updateItemPositionSync(this, uuid, pos, dur)
        }
    }

    private fun setVideoResizeMode(mode: Int) {
        if (mode != AspectRatioFrameLayout.RESIZE_MODE_FIT && !canUseZoomOrFill()) {
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            showUnifiedFeedback(R.drawable.ic_aspect_ratio, "Zoom & Fill available in landscape")
            return
        }
        val isPortrait = isPortraitOrientation()
        val currentStored = if (isPortrait) portraitResizeMode else landscapeResizeMode
        if (currentStored == mode && playerView.resizeMode == mode && !zoomController.isZoomed) return
        if (isPortrait) {
            portraitResizeMode = mode
        } else {
            landscapeResizeMode = mode
        }
        zoomController.reset()
        hideZoomPillImmediately()
        playerView.resizeMode = mode
        zoomController.syncAspectRatio(player?.videoSize)
        val label = when (mode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> R.string.resize_zoom
            AspectRatioFrameLayout.RESIZE_MODE_FILL -> R.string.resize_fill
            else -> R.string.resize_fit
        }
        showUnifiedFeedback(R.drawable.ic_aspect_ratio, getString(label))
        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun cycleResizeMode() {
        if (!canUseZoomOrFill()) {
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            showUnifiedFeedback(R.drawable.ic_aspect_ratio, "Zoom & Fill available in landscape")
            return
        }
        val next = when (effectiveResizeMode()) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        setVideoResizeMode(next)
    }

    private fun setLocked(locked: Boolean) {
        screenControlsLocked = locked
        if (::playerView.isInitialized) {
            playerView.useController = !locked
            playerView.findViewById<ImageButton>(R.id.vault_player_screen_lock)?.setImageResource(
                if (locked) R.drawable.ic_lock else R.drawable.ic_unlock
            )
            if (locked) {
                playerView.hideController()
                hideScrubPreview()
            } else {
                playerView.showController()
            }
        }
        uiState = uiState.copy(
            isLocked = locked,
            controlsVisible = controllerVisible && !locked,
        )
        showUnifiedFeedback(
            iconRes = if (locked) R.drawable.ic_lock else R.drawable.ic_unlock,
            text = getString(if (locked) R.string.lock_controls else R.string.unlock_controls)
        )
    }

    private fun cancelActiveSingleFingerGesture() {
        val prevMode = gestureMode
        gestureMode = GestureMode.NONE
        doubleTapPending = false
        lastTapUpTime = 0L
        handler.removeCallbacks(speedBoostRunnable)
        if (isSpeedBoostActive) {
            endSpeedBoost()
        }
        when (prevMode) {
            GestureMode.SEEK -> {
                handler.removeCallbacks(hideLevelIndicatorRunnable)
                uiState = uiState.copy(levelVisible = false)
            }
            GestureMode.PAN -> Unit
            GestureMode.BRIGHTNESS -> {
                window.attributes = window.attributes.apply { screenBrightness = gestureStartRawBrightness }
                handler.removeCallbacks(hideLevelIndicatorRunnable)
                uiState = uiState.copy(levelVisible = false)
            }
            GestureMode.VOLUME -> {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, gestureStartVolume, 0)
                handler.removeCallbacks(hideLevelIndicatorRunnable)
                uiState = uiState.copy(levelVisible = false)
            }
            GestureMode.NONE -> Unit
        }
    }

    private fun isInSystemEdgeZone(x: Float, y: Float): Boolean {
        val width = playerView.width
        val height = playerView.height
        if (width <= 0 || height <= 0) return false

        val density = resources.displayMetrics.density
        val rootInsets = ViewCompat.getRootWindowInsets(window.decorView)
        val systemBars = rootInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cutout = rootInsets?.displayCutout

        val topInsetPx = maxOf(
            systemBars?.top ?: 0,
            cutout?.safeInsetTop ?: 0,
        ).toFloat()
        val bottomInsetPx = maxOf(
            systemBars?.bottom ?: 0,
            cutout?.safeInsetBottom ?: 0,
        ).toFloat()

        // Exclude top status-bar pull-down zone, bottom nav-bar swipe-up zone, and side back-gesture edges
        val topMarginPx = maxOf(56f * density, topInsetPx + 20f * density)
        val bottomMarginPx = maxOf(44f * density, bottomInsetPx + 12f * density)
        val sideMarginPx = 20f * density

        return y < topMarginPx ||
            y > height - bottomMarginPx ||
            x < sideMarginPx ||
            x > width - sideMarginPx
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun handleTouch(event: MotionEvent): Boolean {
        if (screenControlsLocked) return true

        val action = event.actionMasked

        // 1. Fresh single-finger touch: reset session latches & check system-bar edge exclusion first
        if (action == MotionEvent.ACTION_DOWN) {
            multiTouchSession = false
            isScaling = false
            gestureMode = GestureMode.NONE
            edgeSwipeMoved = false
            ignoreGestureFromEdge = isInSystemEdgeZone(event.x, event.y)
            if (ignoreGestureFromEdge) {
                downX = event.x
                downY = event.y
                doubleTapPending = false
                handler.removeCallbacks(speedBoostRunnable)
                return false
            }
        }

        // 2. Touches starting in top/bottom/side system edges never alter brightness, volume, or seek
        if (ignoreGestureFromEdge) {
            when (action) {
                MotionEvent.ACTION_MOVE -> {
                    if (max(abs(event.x - downX), abs(event.y - downY)) > touchSlop) {
                        edgeSwipeMoved = true
                    }
                    return edgeSwipeMoved
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val absorbed = edgeSwipeMoved
                    ignoreGestureFromEdge = false
                    edgeSwipeMoved = false
                    gestureMode = GestureMode.NONE
                    return absorbed
                }
                else -> return false
            }
        }

        // 3. Always feed pinch-to-zoom detector; once multi-touch starts, stay latched until ALL fingers lift
        scaleGestureDetector.onTouchEvent(event)
        val isMultiTouchEvent = event.pointerCount >= 2 ||
            action == MotionEvent.ACTION_POINTER_DOWN ||
            action == MotionEvent.ACTION_POINTER_UP ||
            scaleGestureDetector.isInProgress ||
            isScaling

        if (isMultiTouchEvent) {
            multiTouchSession = true
        }

        if (multiTouchSession) {
            cancelActiveSingleFingerGesture()
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                multiTouchSession = false
                isScaling = false
            }
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastPanX = event.x
                lastPanY = event.y
                speedBoostStartX = event.x
                val now = SystemClock.uptimeMillis()
                doubleTapPending = now - lastTapUpTime <= DOUBLE_TAP_TIMEOUT_MS &&
                    abs(event.x - lastTapX) <= touchSlop * 6f
                if (doubleTapPending) {
                    lastTapUpTime = 0L
                    handler.removeCallbacks(speedBoostRunnable)
                    return true
                }
                gestureMode = GestureMode.NONE
                gestureStartPosition = player?.currentPosition ?: 0L
                gestureStartRawBrightness = window.attributes.screenBrightness
                val currentBrightness = gestureStartRawBrightness
                    .takeIf { it >= 0f } ?: 0.5f
                gestureStartBrightnessPercent = currentBrightness * 100f

                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                gestureStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                gestureStartVolumePercent = (gestureStartVolume.toFloat() / maxVolume) * 100f

                if (!zoomController.isZoomed) {
                    handler.removeCallbacks(speedBoostRunnable)
                    handler.postDelayed(speedBoostRunnable, 400L)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (doubleTapPending) return true

                val dx = event.x - downX
                val dy = event.y - downY

                if (isSpeedBoostActive) {
                    val deltaX = event.x - speedBoostStartX
                    val stepPx = 45f * resources.displayMetrics.density
                    val stepOffset = (deltaX / stepPx).toInt()
                    val targetIndex = (4 + stepOffset).coerceIn(0, boostSpeeds.lastIndex)
                    if (targetIndex != currentBoostIndex) {
                        currentBoostIndex = targetIndex
                        val newSpeed = boostSpeeds[currentBoostIndex]
                        player?.playbackParameters = PlaybackParameters(newSpeed, 1.0f)
                        updateSpeedBoostUi(newSpeed)
                        uiState = uiState.copy(showBoostTicks = true)
                        handler.removeCallbacks(collapseSpeedBarRunnable)
                        handler.postDelayed(collapseSpeedBarRunnable, 1500L)
                        runCatching {
                            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                    }
                    return true
                }

                if (max(abs(dx), abs(dy)) > touchSlop) {
                    handler.removeCallbacks(speedBoostRunnable)
                }

                if (gestureMode == GestureMode.NONE && max(abs(dx), abs(dy)) > touchSlop) {
                    gestureMode = when {
                        zoomController.isZoomed -> GestureMode.PAN
                        abs(dx) > abs(dy) -> GestureMode.SEEK
                        downX < playerView.width / 2f -> GestureMode.BRIGHTNESS
                        else -> GestureMode.VOLUME
                    }
                    lastPanX = event.x
                    lastPanY = event.y
                }

                when (gestureMode) {
                    GestureMode.PAN -> {
                        val stepDx = event.x - lastPanX
                        val stepDy = event.y - lastPanY
                        lastPanX = event.x
                        lastPanY = event.y
                        zoomController.panBy(stepDx, stepDy)
                        return true
                    }

                    GestureMode.SEEK -> {
                        val duration = currentDuration()
                        if (duration <= 0L) return true
                        val delta = (dx / playerView.width.coerceAtLeast(1)) * SEEK_WINDOW_MS
                        pendingSeekMs = (gestureStartPosition + delta.toLong()).coerceIn(0L, duration)
                        showSeekPreview()
                        return true
                    }

                    GestureMode.BRIGHTNESS -> {
                        val deltaPercent = (-dy / playerView.height.coerceAtLeast(1)) * 100f
                        val targetPercent = (gestureStartBrightnessPercent + deltaPercent).roundToInt().coerceIn(1, 100)
                        window.attributes = window.attributes.apply { screenBrightness = targetPercent / 100f }
                        showBrightnessFeedback(targetPercent)
                        return true
                    }

                    GestureMode.VOLUME -> {
                        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val deltaPercent = (-dy / playerView.height.coerceAtLeast(1)) * 100f
                        val targetPercent = (gestureStartVolumePercent + deltaPercent).roundToInt().coerceIn(0, 100)
                        val streamVal = ((targetPercent / 100f) * maxVolume).roundToInt().coerceIn(0, maxVolume)
                        if (streamVal != audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, streamVal, 0)
                        }
                        if (isMuted && streamVal > 0) {
                            isMuted = false
                            player?.volume = 1f
                            updateMuteIcon()
                        }
                        showVolumeFeedback(streamVal, maxVolume)
                        return true
                    }

                    GestureMode.NONE -> return false
                }
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(speedBoostRunnable)
                if (isSpeedBoostActive) {
                    endSpeedBoost()
                    return true
                }

                val handled = doubleTapPending || gestureMode != GestureMode.NONE
                if (doubleTapPending) {
                    handleDoubleTap(event.x)
                    doubleTapPending = false
                } else if (gestureMode == GestureMode.SEEK) {
                    player?.seekTo(pendingSeekMs)
                    updateDurationDisplay()
                }
                gestureMode = GestureMode.NONE
                lastTapUpTime = SystemClock.uptimeMillis()
                lastTapX = event.x
                return handled
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(speedBoostRunnable)
                if (isSpeedBoostActive) {
                    endSpeedBoost()
                }
                multiTouchSession = false
                isScaling = false
                ignoreGestureFromEdge = false
                edgeSwipeMoved = false
                doubleTapPending = false
                gestureMode = GestureMode.NONE
                return false
            }
        }
        return false
    }

    private fun handleDoubleTap(x: Float) {
        val p = player ?: return
        val width = playerView.width.coerceAtLeast(1)
        val rawDuration = currentDuration()
        when {
            x < width * 0.35f -> {
                val newPos = (p.currentPosition - SEEK_STEP_MS).coerceAtLeast(0L)
                p.seekTo(newPos)
                val pct = if (rawDuration > 0L) {
                    ((newPos.toFloat() / rawDuration) * 100f).roundToInt().coerceIn(0, 100)
                } else null
                showUnifiedFeedback(R.drawable.ic_lyrics_rewind, "-10s", progress = pct)
            }
            x > width * 0.65f -> {
                val newPos = if (rawDuration > 0L) {
                    (p.currentPosition + SEEK_STEP_MS).coerceAtMost(rawDuration)
                } else {
                    (p.currentPosition + SEEK_STEP_MS).coerceAtLeast(0L)
                }
                p.seekTo(newPos)
                val pct = if (rawDuration > 0L) {
                    ((newPos.toFloat() / rawDuration) * 100f).roundToInt().coerceIn(0, 100)
                } else null
                showUnifiedFeedback(R.drawable.ic_lyrics_forward, "+10s", progress = pct)
            }
            else -> {
                if (p.isPlaying) {
                    p.pause()
                } else {
                    if (p.playbackState == Player.STATE_ENDED) {
                        p.seekTo(0L)
                    }
                    p.play()
                }
                updatePlayPauseIcon()
                showUnifiedFeedback(
                    if (p.isPlaying) R.drawable.ic_lyrics_play else R.drawable.ic_lyrics_pause,
                    getString(if (p.isPlaying) R.string.play else R.string.pause)
                )
            }
        }
        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun showSeekPreview() {
        val duration = currentDuration().coerceAtLeast(1L)
        val pct = ((pendingSeekMs.toFloat() / duration) * 100f).roundToInt().coerceIn(0, 100)
        val iconRes = if (pendingSeekMs >= gestureStartPosition) {
            R.drawable.ic_lyrics_forward
        } else {
            R.drawable.ic_lyrics_rewind
        }
        showUnifiedFeedback(
            iconRes = iconRes,
            text = "${pendingSeekMs.toStringTimeStamp()} / ${duration.toStringTimeStamp()}",
            progress = pct
        )
    }

    private fun showVolumeFeedback(level: Int, maxLevel: Int) {
        val safeMax = maxLevel.coerceAtLeast(1)
        val clampedLevel = level.coerceIn(0, safeMax)
        val percent = ((clampedLevel.toFloat() / safeMax) * 100f).roundToInt().coerceIn(0, 100)
        val iconRes = when {
            clampedLevel <= 0 -> R.drawable.ic_volume_mute
            percent <= 33 -> R.drawable.ic_volume_low
            percent <= 66 -> R.drawable.ic_volume_mid
            else -> R.drawable.ic_volume_high
        }
        showUnifiedFeedback(
            iconRes = iconRes,
            text = "$clampedLevel",
            progress = clampedLevel,
            maxProgress = safeMax
        )
    }

    private fun showBrightnessFeedback(percent: Int) {
        if (isSpeedBoostActive || panicLocked) return
        val iconRes = when {
            percent <= 25 -> R.drawable.ic_brightness_low
            percent <= 50 -> R.drawable.ic_brightness_half
            percent <= 75 -> R.drawable.ic_brightness_high
            else -> R.drawable.ic_brightness_full
        }
        showUnifiedFeedback(iconRes = iconRes, text = "$percent%", progress = percent)
    }

    private fun showUnifiedFeedback(
        iconRes: Int?,
        text: String,
        progress: Int? = null,
        maxProgress: Int = 100,
        timeoutMs: Long = 1500L
    ) {
        if (isSpeedBoostActive || panicLocked) return
        uiState = uiState.copy(
            levelVisible = true,
            levelIconRes = iconRes,
            levelText = text,
            levelProgress = progress,
            levelMaxProgress = maxProgress
        )
        handler.removeCallbacks(hideLevelIndicatorRunnable)
        handler.postDelayed(hideLevelIndicatorRunnable, timeoutMs)
    }

    private fun startSpeedBoost() {
        val p = player ?: return
        if (screenControlsLocked || panicLocked) return
        isSpeedBoostActive = true
        originalPlaybackSpeed = p.playbackParameters.speed.takeIf { it > 0f } ?: speeds[speedIndex]
        currentBoostIndex = 4 // Default 2.0x
        val speed = boostSpeeds[currentBoostIndex]
        p.playbackParameters = PlaybackParameters(speed, 1.0f)

        uiState = uiState.copy(
            speedBoostVisible = true,
            showBoostTicks = true,
            currentBoostIndex = currentBoostIndex,
            speedBoostLabel = formatCompactBoostSpeed(speed),
            levelVisible = false
        )

        handler.removeCallbacks(collapseSpeedBarRunnable)
        handler.postDelayed(collapseSpeedBarRunnable, 1500L)

        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun endSpeedBoost() {
        if (!isSpeedBoostActive) return
        isSpeedBoostActive = false
        handler.removeCallbacks(collapseSpeedBarRunnable)
        player?.playbackParameters = PlaybackParameters(originalPlaybackSpeed, 1.0f)
        playerView.findViewById<TextView>(R.id.vault_player_speed)?.text =
            formatPillSpeed(originalPlaybackSpeed)
        uiState = uiState.copy(speedBoostVisible = false)
        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun updateSpeedBoostUi(speed: Float) {
        uiState = uiState.copy(
            currentBoostIndex = currentBoostIndex,
            speedBoostLabel = formatCompactBoostSpeed(speed)
        )
    }

    private fun formatSpeedLabel(speed: Float): String {
        val rounded = kotlin.math.round(speed * 100f) / 100f
        return when {
            rounded % 1f == 0f -> "${rounded.toInt()}.0x"
            (rounded * 10f) % 1f == 0f -> String.format(Locale.US, "%.1fx", rounded)
            else -> String.format(Locale.US, "%.2fx", rounded)
        }
    }

    private fun formatPillSpeed(speed: Float): String {
        val rounded = kotlin.math.round(speed * 100f) / 100f
        return if (rounded % 1f == 0f) "${rounded.toInt()}X" else "${rounded}X"
    }

    private fun updatePlayPauseIcon() {
        val playing = player?.isPlaying == true
        playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause)?.setImageResource(
            if (playing) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
        )
    }

    private fun updateMuteIcon() {
        playerView.findViewById<ImageButton>(R.id.vault_player_mute)?.setImageResource(
            if (isMuted) R.drawable.ic_volume_mute else R.drawable.ic_volume_up
        )
    }

    private fun classifyVaultPlaybackError(error: PlaybackException): String {
        var cause: Throwable? = error
        var isCryptoOrVaultIo = false
        var isLocked = false
        while (cause != null) {
            if (cause is javax.crypto.AEADBadTagException || cause is SecurityException) {
                isCryptoOrVaultIo = true
                break
            }
            val msg = cause.message.orEmpty()
            if (msg.contains("Vault is locked", ignoreCase = true) ||
                msg.contains("Vault locked", ignoreCase = true)
            ) {
                isLocked = true
            }
            if (msg.contains("Vault chunk authentication failed", ignoreCase = true) ||
                msg.contains("VaultHeader", ignoreCase = true) ||
                msg.contains("Unsupported or unauthenticated vault", ignoreCase = true)
            ) {
                isCryptoOrVaultIo = true
                break
            }
            cause = cause.cause
        }
        val detail = VideoPlayerUtil.extractSanitizedPlaybackErrorDetail(error)
        val suffix = when {
            detail != null -> " ($detail)"
            error.errorCodeName.isNotBlank() -> " (${error.errorCodeName})"
            else -> ""
        }
        return when {
            isLocked -> getString(R.string.vault_locked)
            isCryptoOrVaultIo -> getString(R.string.vault_player_decrypt_error)
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ->
                getString(R.string.vault_player_codec_error) + suffix
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                getString(R.string.vault_player_container_error) + suffix
            else -> getString(R.string.vault_player_error) + suffix
        }
    }

    private var vaultSeekbarColorJob: kotlinx.coroutines.Job? = null

    private fun resolveVaultSeekbarBaseColor(style: com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig): Int {
        if (style.colorMode == com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode.CUSTOM) {
            return style.customColorArgb
        }
        com.deniscerri.ytdl.ui.compose.theme.ThemeController.init(this)
        val scheme = com.deniscerri.ytdl.ui.compose.theme.resolveScheme(
            this,
            com.deniscerri.ytdl.ui.compose.theme.ThemeController.config.value,
            dark = true,
        )
        return Color.argb(
            255,
            (scheme.primary.red * 255f).toInt().coerceIn(0, 255),
            (scheme.primary.green * 255f).toInt().coerceIn(0, 255),
            (scheme.primary.blue * 255f).toInt().coerceIn(0, 255),
        )
    }

    private fun refreshVaultSeekbarColor(
        style: com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig,
        uuid: String,
    ) {
        val bar = vaultTimeBar ?: return
        vaultSeekbarColorJob?.cancel()
        val fallbackColor = resolveVaultSeekbarBaseColor(style)
        bar.setPlayedColor(fallbackColor)
        bar.setScrubberColor(fallbackColor)
        if (style.colorMode != com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode.AUTO_THUMBNAIL) return
        val gen = VaultSessionManager.generation()
        vaultSeekbarColorJob = lifecycleScope.launch(Dispatchers.Default) {
            if (!VaultSessionManager.isGenerationActive(gen)) return@launch
            val bmp = com.deniscerri.ytdl.vault.VaultThumbnailCache.getCached(uuid, gen)
                ?: com.deniscerri.ytdl.vault.VaultThumbnailCache.loadThumbnail(this@VaultVideoPlayerActivity, uuid)
                ?: return@launch
            if (!VaultSessionManager.isGenerationActive(gen) || bmp.isRecycled) return@launch
            // Strictly RAM-only palette extraction (never writes to PlaybackColors public caches).
            val artColor = runCatching {
                com.deniscerri.ytdl.util.PlaybackColors.extractArtPalette(bmp)?.primary
            }.getOrNull() ?: return@launch
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (VaultSessionManager.isGenerationActive(gen) && currentVaultUuid == uuid) {
                    vaultTimeBar?.setPlayedColor(artColor)
                    vaultTimeBar?.setScrubberColor(artColor)
                }
            }
        }
    }

    private fun currentDuration(): Long = (player?.duration ?: 0L).coerceAtLeast(0L)

    private fun applyCloseTransition(enterAnim: Int, exitAnim: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, enterAnim, exitAnim)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(enterAnim, exitAnim)
        }
    }

    private fun onVaultVideoEnded() {
        if (panicLocked || smoothExitInFlight || isScrubbingSeekBar || !VaultSessionManager.isUnlocked.value) return
        val action: PendingEndAction? = when (vaultVideoEndBehavior) {
            com.deniscerri.ytdl.vault.VaultVideoEndBehavior.STAY_PAUSED -> null
            com.deniscerri.ytdl.vault.VaultVideoEndBehavior.EXIT_TO_VAULT -> PendingEndAction.ExitToVault
            com.deniscerri.ytdl.vault.VaultVideoEndBehavior.PLAY_NEXT_THEN_EXIT -> {
                if (currentPlaylistIndex < playlistUuids.lastIndex) {
                    PendingEndAction.PlayNext(currentPlaylistIndex + 1)
                } else {
                    PendingEndAction.ExitToVault
                }
            }
            com.deniscerri.ytdl.vault.VaultVideoEndBehavior.PLAY_NEXT_LOOP -> {
                if (playlistUuids.size > 1) {
                    PendingEndAction.PlayNext((currentPlaylistIndex + 1) % playlistUuids.size)
                } else {
                    PendingEndAction.ReplayCurrent
                }
            }
        }
        if (action == null) return
        if (vaultEndCountdownEnabled) {
            startEndCountdown(action)
        } else {
            executeEndAction(action)
        }
    }

    private fun startEndCountdown(action: PendingEndAction) {
        handler.removeCallbacks(endCountdownTickRunnable)
        pendingEndAction = action
        endCountdownRemainingSec = END_COUNTDOWN_SECONDS
        publishEndCountdownUi(action, endCountdownRemainingSec)
        handler.postDelayed(endCountdownTickRunnable, 1_000L)
    }

    private fun publishEndCountdownUi(action: PendingEndAction, secondsLeft: Int) {
        when (action) {
            PendingEndAction.ExitToVault -> uiState = uiState.copy(
                endCountdownHeadline = "Exiting to Vault in ${secondsLeft}s",
                endCountdownSubtitle = null,
                endCountdownPrimaryLabel = "Exit now",
                endCountdownCancelLabel = "Stay",
            )
            is PendingEndAction.PlayNext -> {
                val nextTitle = playlistTitles.getOrNull(action.targetIndex).orEmpty().ifBlank { "Private Video" }
                uiState = uiState.copy(
                    endCountdownHeadline = "Up next in ${secondsLeft}s",
                    endCountdownSubtitle = nextTitle,
                    endCountdownPrimaryLabel = "Play now",
                    endCountdownCancelLabel = "Cancel",
                )
            }
            PendingEndAction.ReplayCurrent -> uiState = uiState.copy(
                endCountdownHeadline = "Replaying in ${secondsLeft}s",
                endCountdownSubtitle = null,
                endCountdownPrimaryLabel = "Replay",
                endCountdownCancelLabel = "Stay",
            )
        }
    }

    private fun cancelEndCountdown() {
        handler.removeCallbacks(endCountdownTickRunnable)
        pendingEndAction = null
        endCountdownRemainingSec = 0
        if (uiState.endCountdownHeadline != null) {
            uiState = uiState.copy(
                endCountdownHeadline = null,
                endCountdownSubtitle = null,
                endCountdownPrimaryLabel = null,
                endCountdownCancelLabel = null,
            )
        }
    }

    private fun executeEndAction(action: PendingEndAction) {
        cancelEndCountdown()
        if (panicLocked || smoothExitInFlight || !VaultSessionManager.isUnlocked.value) return
        when (action) {
            PendingEndAction.ExitToVault -> exitToOpenVault()
            is PendingEndAction.PlayNext -> switchToVaultItem(action.targetIndex)
            PendingEndAction.ReplayCurrent -> {
                player?.let { p ->
                    p.seekTo(0L)
                    p.play()
                }
            }
        }
    }

    private fun exitToOpenVault() {
        if (smoothExitInFlight || panicLocked) return
        cancelEndCountdown()
        smoothExitInFlight = true
        saveVaultPositionSyncBeforeLock()
        if (VaultSessionManager.isUnlocked.value) {
            exitingToGallery = true
            releasePlayerOnly()
            finish()
            applyCloseTransition(0, 0)
        } else {
            panicLocked = true
            handler.removeCallbacksAndMessages(null)
            releasePlayerOnly()
            VaultSessionManager.lockAndZeroize()
            finishAndRemoveTask()
            applyCloseTransition(0, 0)
        }
    }

    private fun handleBackAction() {
        if (smoothExitInFlight || panicLocked) return
        cancelEndCountdown()
        smoothExitInFlight = true
        saveVaultPositionSyncBeforeLock()
        if (keepOpenOnBack && VaultSessionManager.isUnlocked.value) {
            exitingToGallery = true
            releasePlayerOnly()
            finish()
            applyCloseTransition(0, 0)
        } else {
            panicLocked = true
            handler.removeCallbacksAndMessages(null)
            releasePlayerOnly()
            VaultSessionManager.lockAndZeroize()
            finishAndRemoveTask()
            applyCloseTransition(0, 0)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!exitingToGallery && !smoothExitInFlight) {
            triggerPanicLockAndExit()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::theftDetector.isInitialized) {
            theftDetector.notifyOrientationChanged()
        }
        if (::playerView.isInitialized) {
            val mode = effectiveResizeMode(newConfig)
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = mode
            zoomController.syncAspectRatio(player?.videoSize)
            playerView.post {
                playerView.resizeMode = effectiveResizeMode()
                zoomController.syncAspectRatio(player?.videoSize)
                zoomController.reclamp()
                updateDurationDisplay()
            }
        }
        setupImmersiveMode()
    }

    private fun scheduleVaultPausedFrameNudge() {
        if (!::playerView.isInitialized || panicLocked || smoothExitInFlight) return
        playerView.removeCallbacks(vaultPausedFrameNudgeRunnable)
        val p = player ?: return
        if (!p.isPlaying && p.playbackState == Player.STATE_READY) {
            playerView.postDelayed(vaultPausedFrameNudgeRunnable, PAUSED_NUDGE_DELAY_MS)
        }
    }

    private fun refreshVaultSurfaceAfterResume(forceRebind: Boolean = false) {
        if (!::playerView.isInitialized || panicLocked || smoothExitInFlight) return
        playerView.removeCallbacks(vaultSurfaceRefreshRunnable)
        playerView.removeCallbacks(vaultDeferredSurfaceReattachRunnable)
        playerView.removeCallbacks(vaultPausedFrameNudgeRunnable)
        val p = player ?: return
        if (playerView.player !== p) {
            playerView.player = p
        } else if (forceRebind) {
            playerView.player = null
            playerView.postDelayed(vaultDeferredSurfaceReattachRunnable, ASYNC_REATTACH_GAP_MS)
            return
        }
        needsSurfaceRebind = false
        playerView.onResume()
        playerView.resizeMode = effectiveResizeMode()
        zoomController.syncAspectRatio(p.videoSize)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        scheduleVaultPausedFrameNudge()
        playerView.post {
            zoomController.reclamp()
            updateDurationDisplay()
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (isInMultiWindowMode) {
            triggerPanicLockAndExit()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode) {
            triggerPanicLockAndExit()
            return
        }
        if (!VaultSessionManager.isUnlocked.value && !panicLocked && !smoothExitInFlight) {
            triggerPanicLockAndExit()
            return
        }
        if (!panicLocked && VaultSessionManager.isUnlocked.value) {
            if (needsSurfaceRebind || (::playerView.isInitialized && playerView.player !== player)) {
                val forceAsync = needsSurfaceRebind &&
                    ::playerView.isInitialized &&
                    player != null &&
                    playerView.player === player
                refreshVaultSurfaceAfterResume(forceRebind = forceAsync)
            }
            if (::theftDetector.isInitialized) theftDetector.start(theftSensitivity)
            if (::inactivityWatchdog.isInitialized && player?.isPlaying != true) {
                inactivityWatchdog.arm(inactivityLockSeconds)
            }
        }
    }

    override fun onPause() {
        dismissAllOverlayDialogs()
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        if (!smoothExitInFlight && !exitingToGallery) {
            uiState = uiState.copy(isBlackout = true)
        }
        clearScrubPreview()
        if (::playerView.isInitialized) {
            playerView.removeCallbacks(vaultSurfaceRefreshRunnable)
            playerView.removeCallbacks(vaultDeferredSurfaceReattachRunnable)
            playerView.removeCallbacks(vaultPausedFrameNudgeRunnable)
            if (!smoothExitInFlight) {
                playerView.onPause()
                playerView.player = null
            }
        }
        handler.removeCallbacksAndMessages(null)
        super.onPause()
        if (!exitingToGallery && !smoothExitInFlight && !panicLocked) {
            triggerPanicLockAndExit()
        }
    }

    override fun onDestroy() {
        dismissAllOverlayDialogs()
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        clearScrubPreview()
        if (::playerView.isInitialized) {
            playerView.removeCallbacks(vaultSurfaceRefreshRunnable)
            playerView.removeCallbacks(vaultDeferredSurfaceReattachRunnable)
            playerView.removeCallbacks(vaultPausedFrameNudgeRunnable)
        }
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(securityReceiver) }
        releasePlayerOnly()
        super.onDestroy()
    }

    private fun releasePlayerOnly() {
        vaultSeekbarColorJob?.cancel()
        vaultSeekbarColorJob = null
        currentVaultUuid = null
        pendingSurfaceMediaItem = null
        pendingSurfaceRecoverPosMs = null
        clearScrubPreview()
        if (::playerView.isInitialized) {
            playerView.player = null
        }
        player?.let { p ->
            runCatching {
                p.playWhenReady = false
                p.volume = 0f
                p.stop()
                p.clearMediaItems()
                p.release()
            }
        }
        player = null
        zeroingAllocator?.wipeAllTracked()
        zeroingAllocator = null
        VideoPlayerOverlays.clearVaultSessionCaptionStyle()
        VaultSessionManager.registerPlayer(null)
    }

    private fun triggerPanicLockAndExit() {
        if (panicLocked) return
        panicLocked = true
        dismissAllOverlayDialogs()
        if (::theftDetector.isInitialized) theftDetector.stop()
        if (::inactivityWatchdog.isInitialized) inactivityWatchdog.disarm()
        uiState = uiState.copy(isBlackout = true)
        clearScrubPreview()
        handler.removeCallbacksAndMessages(null)
        releasePlayerOnly()
        VaultSessionManager.lockAndZeroize()
        finishAndRemoveTask()
        applyCloseTransition(0, 0)
    }

    private fun setupImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            if (!panicLocked && !smoothExitInFlight && VaultSessionManager.isUnlocked.value) {
                uiState = uiState.copy(isBlackout = false)
                if (needsSurfaceRebind && ::playerView.isInitialized) {
                    playerView.removeCallbacks(vaultSurfaceRefreshRunnable)
                    playerView.postDelayed(vaultSurfaceRefreshRunnable, 60L)
                }
            }
            setupImmersiveMode()
        } else if (!exitingToGallery && !smoothExitInFlight && !panicLocked && internalOverlayCount == 0) {
            // Notification shade / external overlay popup appeared: immediately pause & veil private video
            needsSurfaceRebind = true
            player?.pause()
            saveVaultPositionAsync()
            uiState = uiState.copy(isBlackout = true)
        }
    }

    companion object {
        private const val EXTRA_HANDOFF_TOKEN = "vault_handoff_token"
        private const val RESUME_BANNER_TIMEOUT_MS = 5_000L
        private const val END_COUNTDOWN_SECONDS = 3
        private const val ZOOM_PILL_TIMEOUT_MS = 1_800L
        private const val POSITION_SAVE_INTERVAL_MS = 10_000L
        private const val SEEK_WINDOW_MS = 60_000L
        private const val SEEK_STEP_MS = 10_000L
        private const val DOUBLE_TAP_TIMEOUT_MS = 300L
        private const val LIVE_SEEK_THROTTLE_MS = 95L
        private const val ASYNC_REATTACH_GAP_MS = 60L
        private const val PAUSED_NUDGE_DELAY_MS = 110L

        fun createIntent(
            context: Context,
            uuid: String,
            title: String,
            playlistUuids: ArrayList<String>? = null,
            playlistTitles: ArrayList<String>? = null,
            startIndex: Int = 0,
        ): Intent {
            val uuids = if (!playlistUuids.isNullOrEmpty() && playlistTitles != null && playlistUuids.size == playlistTitles.size) {
                playlistUuids.toList()
            } else {
                listOf(uuid)
            }
            val titles = if (!playlistUuids.isNullOrEmpty() && playlistTitles != null && playlistUuids.size == playlistTitles.size) {
                playlistTitles.toList()
            } else {
                listOf(title)
            }
            val resolvedIndex = startIndex
                .takeIf { it in uuids.indices && uuids[it] == uuid }
                ?: uuids.indexOf(uuid).coerceAtLeast(0)
            val token = VaultSessionManager.stagePlaybackHandoff(
                VaultSessionManager.PlaybackHandoff(
                    uuid = uuid,
                    title = title,
                    playlistUuids = uuids,
                    playlistTitles = titles,
                    startIndex = resolvedIndex,
                )
            )
            return Intent(context, VaultVideoPlayerActivity::class.java).apply {
                putExtra(EXTRA_HANDOFF_TOKEN, token)
            }
        }
    }

    /**
     * Wraps ExoPlayer's [DefaultAllocator] to zeroize every 64 KiB decrypted media segment
     * when released, trimmed, or torn down on emergency Vault lock.
     */
    private class VaultZeroingAllocator(
        private val delegate: DefaultAllocator,
    ) : Allocator by delegate {
        private val trackedLock = Any()
        private val trackedBuffers = java.util.IdentityHashMap<ByteArray, Boolean>()

        override fun allocate(): Allocation {
            val alloc = delegate.allocate()
            synchronized(trackedLock) {
                trackedBuffers[alloc.data] = java.lang.Boolean.TRUE
            }
            return alloc
        }

        private fun wipeReleased(allocation: Allocation) {
            allocation.data.fill(0)
            synchronized(trackedLock) { trackedBuffers.remove(allocation.data) }
        }

        override fun release(allocation: Allocation) {
            wipeReleased(allocation)
            delegate.release(allocation)
        }

        override fun release(allocationNode: Allocator.AllocationNode) {
            var node: Allocator.AllocationNode? = allocationNode
            while (node != null) {
                wipeReleased(node.allocation)
                node = node.next()
            }
            delegate.release(allocationNode)
        }

        fun wipeAllTracked() {
            val buffers = synchronized(trackedLock) {
                val copy = trackedBuffers.keys.toList()
                trackedBuffers.clear()
                copy
            }
            buffers.forEach { it.fill(0) }
        }
    }

    private class VaultZeroingLoadControl(
        private val inner: DefaultLoadControl,
        private val zeroingAllocator: VaultZeroingAllocator,
    ) : LoadControl {
        // Kotlin delegation skips Java default methods. Media3's defaults can throw.
        override fun onPrepared(playerId: PlayerId) = inner.onPrepared(playerId)
        override fun onTracksSelected(
            parameters: LoadControl.Parameters,
            trackGroups: TrackGroupArray,
            trackSelections: Array<out ExoTrackSelection?>,
        ) = inner.onTracksSelected(parameters, trackGroups, trackSelections)
        override fun onStopped(playerId: PlayerId) = inner.onStopped(playerId)
        override fun getAllocator(playerId: PlayerId): Allocator = zeroingAllocator
        override fun getBackBufferDurationUs(playerId: PlayerId) = inner.getBackBufferDurationUs(playerId)
        override fun retainBackBufferFromKeyframe(playerId: PlayerId) = inner.retainBackBufferFromKeyframe(playerId)
        override fun shouldContinueLoading(parameters: LoadControl.Parameters) = inner.shouldContinueLoading(parameters)
        override fun shouldStartPlayback(parameters: LoadControl.Parameters) = inner.shouldStartPlayback(parameters)
        override fun shouldContinuePreloading(
            playerId: PlayerId,
            timeline: Timeline,
            mediaPeriodId: MediaSource.MediaPeriodId,
            bufferedDurationUs: Long,
        ) = inner.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

        override fun onReleased(playerId: PlayerId) {
            try {
                inner.onReleased(playerId)
            } finally {
                zeroingAllocator.wipeAllTracked()
            }
        }
    }

    private enum class GestureMode {
        NONE, SEEK, BRIGHTNESS, VOLUME, PAN
    }
}
