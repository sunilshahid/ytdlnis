package com.deniscerri.ytdl.ui.play

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import androidx.activity.OnBackPressedCallback
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.TimeBar
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.PlaybackController
import com.deniscerri.ytdl.playback.PlaybackService
import com.deniscerri.ytdl.playback.chapters.ChapterRepository
import com.deniscerri.ytdl.playback.chapters.SponsorBlockActionMode
import com.deniscerri.ytdl.playback.chapters.SponsorBlockCategory
import com.deniscerri.ytdl.playback.chapters.SponsorBlockPrefs
import com.deniscerri.ytdl.playback.chapters.SponsorSegment
import com.deniscerri.ytdl.playback.model.PlaybackChapter
import com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec
import com.deniscerri.ytdl.playback.model.PlaybackSubtitle
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.BaseActivity
import com.deniscerri.ytdl.ui.compose.play.video.VideoPlayerScreen
import com.deniscerri.ytdl.ui.compose.play.video.VideoPlayerUiState
import com.deniscerri.ytdl.ui.compose.play.video.formatCompactBoostSpeed
import com.deniscerri.ytdl.ui.compose.theme.YtdlnisTheme
import com.deniscerri.ytdl.util.Extensions.toStringTimeStamp
import com.deniscerri.ytdl.util.HapticUtil
import com.deniscerri.ytdl.util.VideoPlayerUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fullscreen video player with MX Player-style ergonomics:
 * - Top bar with Back button, Marquee Video Title, and Quick Speed pill
 * - Level indicator bar (Volume & Brightness) near the top right (never blocking center screen)
 * - Tap-and-hold 2x speed boost with horizontal sliding speed selector
 * - Pinch-to-zoom (Fit <-> Zoomed to fill <-> Stretch to fill)
 * - Bottom controls with elapsed time, seekbar, remaining time, Lock, Prev, Play/Pause, Next, Aspect ratio, and PiP
 */
@UnstableApi
class VideoPlayerActivity : BaseActivity() {

    private lateinit var playerView: PlayerView
    private var centeredSubtitleView: SubtitleView? = null
    private var uiState by mutableStateOf(VideoPlayerUiState())
    private var surfaceEpoch by mutableIntStateOf(0)
    private var playbackObserved = false
    private var surfaceUsedSoftwareAv1 = false
    private var pendingSurfaceResetAction: SurfaceResetAction? = null

    private enum class SurfaceResetAction {
        RECOVER_PIPELINE,
        RETRY_CURRENT,
        NEXT,
        PREVIOUS,
    }

    private val surfaceRecoveryHandler: (String?) -> Boolean = handler@{
        if (isFinishing || isDestroyed || isInPictureInPictureMode) return@handler false
        requestFreshVideoSurface(SurfaceResetAction.RECOVER_PIPELINE)
        true
    }

    private fun requestFreshVideoSurface(action: SurfaceResetAction) {
        cancelAllSurfaceWatchdogs()
        pendingSurfaceResetAction = action
        surfaceUsedSoftwareAv1 = false
        renderedFirstFrame = false
        renderedFrameOnCurrentSurface = false
        needsSurfaceRebind = true
        needsPostStopFrameCheck = true
        pipelineRecoveryCountForCycle = 0
        pipelineRecoveryInFlight = false
        if (::playerView.isInitialized) {
            playerView.onPause()
            playerView.player = null
        }
        (attachedPlayer ?: resolveActivePlayer())?.clearVideoSurface()
        surfaceEpoch++
    }

    private fun runPendingSurfaceResetActionIfNeeded() {
        val action = pendingSurfaceResetAction ?: return
        pendingSurfaceResetAction = null
        when (action) {
            SurfaceResetAction.RECOVER_PIPELINE -> {
                PlaybackController.recoverVideoPipelineAtCurrentPosition(forcePlayWhenReady = true)
            }
            SurfaceResetAction.RETRY_CURRENT -> {
                PlaybackController.retryCurrent()
            }
            SurfaceResetAction.NEXT -> {
                PlaybackController.next()
            }
            SurfaceResetAction.PREVIOUS -> {
                PlaybackController.previous()
            }
        }
    }

    private var attachedPlayer: Player? = null
    private var locked = false
    private var backgroundPlayEnabled = false
    private var isScaling = false
    private var multiTouchSession = false
    private var ignoreGestureFromEdge = false
    private var edgeSwipeMoved = false
    private var showRemainingTime = false
    private var lastPanX = 0f
    private var lastPanY = 0f
    private var lastHandledResumeSeq = 0L
    private var pendingResumePositionMs = 0L
    private var needsSurfaceRebind = false
    private var wasStoppedSinceLastSurfaceBind = false
    private var needsPostStopFrameCheck = false
    private var renderedFrameOnCurrentSurface = false
    private var surfaceTimestampAtBind = 0L
    private var pipelineRecoveryCountForCycle = 0
    private var pipelineRecoveryInFlight = false
    private var postPlayFrameCheckPending = false
    private var frameCheckStartTs = 0L
    private var frameCheckStartPosMs = 0L
    private var frameCheckWaitTicks = 0
    private var exitedViaHandleExit = false
    private var ownedSessionEpoch = 0L
    private var hasScrubThumbForCurrentVideo = false

    private val keyguardManager by lazy {
        getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    }

    private fun isKeyguardLocked(): Boolean =
        keyguardManager?.isKeyguardLocked == true

    private fun canBindSurfaceNow(): Boolean =
        ::playerView.isInitialized &&
            playerView.isAttachedToWindow &&
            !isInPictureInPictureMode &&
            (!isKeyguardLocked() || hasWindowFocus())

    private fun resolveActivePlayer(): Player? =
        PlaybackService.activeExoPlayer.value ?: PlaybackController.videoPlayer()

    private fun cancelAllSurfaceWatchdogs() {
        postPlayFrameCheckPending = false
        if (!::playerView.isInitialized) return
        playerView.removeCallbacks(surfaceRefreshRunnable)
        playerView.removeCallbacks(deferredSurfaceReattachRunnable)
        playerView.removeCallbacks(pausedFrameNudgeRunnable)
        playerView.removeCallbacks(pausedPipelineRecoverRunnable)
        playerView.removeCallbacks(postPlayFrameCheckRunnable)
    }

    private val surfaceRefreshRunnable = Runnable {
        if (!canBindSurfaceNow()) {
            needsSurfaceRebind = true
            return@Runnable
        }
        refreshVideoSurfaceAfterResume(forceRebind = false)
    }

    private val deferredSurfaceReattachRunnable = Runnable {
        if (!::playerView.isInitialized || isInPictureInPictureMode) return@Runnable
        val player = attachedPlayer ?: resolveActivePlayer() ?: return@Runnable
        if (!canBindSurfaceNow()) {
            needsSurfaceRebind = true
            return@Runnable
        }
        surfaceTimestampAtBind = currentTextureTimestamp()
        playerView.player = player
        needsSurfaceRebind = false
        wasStoppedSinceLastSurfaceBind = false
        playerView.onResume()
        playerView.resizeMode = effectiveResizeMode()
        zoomController.syncAspectRatio(player.videoSize)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        if (!player.isPlaying && player.playbackState == Player.STATE_READY) {
            schedulePausedFrameNudge()
        } else if (player.isPlaying && player.playbackState == Player.STATE_READY) {
            schedulePostPlayFrameCheck()
        }
    }

    private val pausedFrameNudgeRunnable = Runnable {
        if (!canBindSurfaceNow()) return@Runnable
        val player = attachedPlayer ?: return@Runnable
        if (!player.isPlaying &&
            !player.playWhenReady &&
            player.playbackState == Player.STATE_READY &&
            !hasRenderedNewFrameOnTextureView()
        ) {
            player.seekTo(player.currentPosition.coerceAtLeast(0L))
            if (needsPostStopFrameCheck && pipelineRecoveryCountForCycle < MAX_PIPELINE_RECOVERIES) {
                playerView.removeCallbacks(pausedPipelineRecoverRunnable)
                playerView.postDelayed(pausedPipelineRecoverRunnable, PAUSED_RECOVER_DELAY_MS)
            }
        }
    }

    private val pausedPipelineRecoverRunnable = Runnable {
        if (!canBindSurfaceNow()) return@Runnable
        val player = attachedPlayer ?: return@Runnable
        if (!player.isPlaying &&
            !player.playWhenReady &&
            player.playbackState == Player.STATE_READY &&
            !hasRenderedNewFrameOnTextureView() &&
            !pipelineRecoveryInFlight &&
            pipelineRecoveryCountForCycle < MAX_PIPELINE_RECOVERIES
        ) {
            pipelineRecoveryCountForCycle++
            pipelineRecoveryInFlight = true
            surfaceTimestampAtBind = currentTextureTimestamp()
            PlaybackController.recoverVideoPipelineAtCurrentPosition()
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        }
    }

    /**
     * Single, strictly bounded post-stop/post-screen-off frame-advance watchdog.
     *
     * Runs at most [MAX_PIPELINE_RECOVERIES] (1) pipeline reset per stop/screen-off cycle,
     * and NEVER resets [pipelineRecoveryCountForCycle] inside playback-state callbacks — so
     * `exo.stop() -> exo.prepare()` can never re-trigger itself into a play/pause loop.
     */
    private val postPlayFrameCheckRunnable = object : Runnable {
        override fun run() {
            postPlayFrameCheckPending = false
            if (!canBindSurfaceNow()) return
            val player = attachedPlayer ?: resolveActivePlayer() ?: return
            if (!player.isPlaying || player.playbackState != Player.STATE_READY) return

            if (renderedFrameOnCurrentSurface) {
                needsPostStopFrameCheck = false
                return
            }

            val nowTs = currentTextureTimestamp()
            if (nowTs != 0L && nowTs != frameCheckStartTs) {
                needsPostStopFrameCheck = false
                renderedFrameOnCurrentSurface = true
                return
            }

            val nowPos = player.currentPosition.coerceAtLeast(0L)
            if (nowPos < frameCheckStartPosMs + FRAME_ADVANCE_MIN_POS_DELTA_MS) {
                if (frameCheckWaitTicks < MAX_FRAME_CHECK_WAIT_TICKS) {
                    frameCheckWaitTicks++
                    postPlayFrameCheckPending = true
                    playerView.postDelayed(this, FRAME_ADVANCE_WAIT_DELAY_MS)
                }
                return
            }

            if (pipelineRecoveryInFlight || pipelineRecoveryCountForCycle >= MAX_PIPELINE_RECOVERIES) {
                return
            }
            pipelineRecoveryCountForCycle++
            pipelineRecoveryInFlight = true
            renderedFrameOnCurrentSurface = false
            surfaceTimestampAtBind = nowTs
            PlaybackController.recoverVideoPipelineAtCurrentPosition()
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        }
    }

    private fun schedulePostPlayFrameCheck() {
        if (!canBindSurfaceNow()) return
        if (postPlayFrameCheckPending || pipelineRecoveryInFlight) return
        if (pipelineRecoveryCountForCycle >= MAX_PIPELINE_RECOVERIES) return
        if (hasRenderedNewFrameOnTextureView() && !needsPostStopFrameCheck) return
        val player = attachedPlayer ?: return
        if (!player.isPlaying || player.playbackState != Player.STATE_READY) return

        playerView.removeCallbacks(pausedFrameNudgeRunnable)
        playerView.removeCallbacks(pausedPipelineRecoverRunnable)
        frameCheckStartTs = currentTextureTimestamp()
        frameCheckStartPosMs = player.currentPosition.coerceAtLeast(0L)
        frameCheckWaitTicks = 0
        postPlayFrameCheckPending = true
        playerView.postDelayed(postPlayFrameCheckRunnable, FRAME_ADVANCE_CHECK_DELAY_MS)
    }

    private fun currentTextureTimestamp(): Long {
        if (!::playerView.isInitialized) return 0L
        return (playerView.videoSurfaceView as? TextureView)?.surfaceTexture?.timestamp ?: 0L
    }

    private fun hasRenderedNewFrameOnTextureView(): Boolean {
        if (renderedFrameOnCurrentSurface) return true
        val nowTs = currentTextureTimestamp()
        return nowTs != 0L && nowTs != surfaceTimestampAtBind
    }

    private fun ensureControllerBarsVisibleInsideRoot() {
        if (!::playerView.isInitialized) return
        playerView.findViewById<View>(R.id.video_top_bar)?.visibility = View.VISIBLE
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.visibility = View.VISIBLE
    }

    private val zoomController by lazy {
        VideoZoomController { scale, _ ->
            uiState = uiState.copy(zoomScale = scale)
        }
    }

    private val hideZoomPillRunnable = Runnable {
        uiState = uiState.copy(zoomPillVisible = false)
    }

    private val hideResumeBannerRunnable = Runnable {
        pendingResumePositionMs = 0L
        uiState = uiState.copy(resumeBannerText = null)
        PlaybackController.clearVideoResumeEvent()
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                needsSurfaceRebind = true
                wasStoppedSinceLastSurfaceBind = true
                needsPostStopFrameCheck = true
                renderedFrameOnCurrentSurface = false
                pipelineRecoveryCountForCycle = 0
                pipelineRecoveryInFlight = false
                cancelAllSurfaceWatchdogs()
                if (!backgroundPlayEnabled) {
                    PlaybackController.saveProgressNow()
                    attachedPlayer?.pause()
                }
            }
        }
    }

    private fun showZoomPillTemporarily(autoHide: Boolean = true) {
        uiHandler.removeCallbacks(hideZoomPillRunnable)
        uiState = uiState.copy(zoomPillVisible = true)
        if (autoHide) {
            uiHandler.postDelayed(hideZoomPillRunnable, ZOOM_PILL_TIMEOUT_MS)
        }
    }

    private fun hideZoomPillImmediately() {
        uiHandler.removeCallbacks(hideZoomPillRunnable)
        uiState = uiState.copy(zoomPillVisible = false)
    }

    private fun handleExit() {
        exitedViaHandleExit = true
        cancelAllSurfaceWatchdogs()
        PlaybackController.saveProgressNow()
        if (!backgroundPlayEnabled && !isInPictureInPictureMode) {
            if (::playerView.isInitialized) {
                playerView.player = null
            }
            PlaybackController.stopVideoAndResetPipeline()
        } else if (backgroundPlayEnabled && !isInPictureInPictureMode) {
            PlaybackController.setVideoPlayerForeground(
                inForeground = false,
                backgroundPlayEnabled = true
            )
        }
        finish()
    }

    // Speed boost state
    private var isSpeedBoostActive = false
    private var speedBoostStartX = 0f
    private var speedBoostStartIndex = 4 // Index of 2.0x in boostSpeeds
    private var currentBoostIndex = 4
    private var originalPlaybackSpeed = 1.0f
    private val boostSpeeds = floatArrayOf(0.25f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f)

    private val speedBoostRunnable = Runnable {
        startSpeedBoost()
    }

    private val collapseSpeedBarRunnable = Runnable {
        uiState = uiState.copy(showBoostTicks = false)
    }

    private val hideLevelIndicatorRunnable = Runnable {
        uiState = uiState.copy(levelVisible = false)
    }

    private val hideHints = Runnable {
        uiState = uiState.copy(seekPreviewText = null)
    }

    private val hideScrubPreviewRunnable = Runnable {
        if (!isScrubbingSeekBar) hideScrubPreview()
    }

    private val liveSeekRunnable = Runnable {
        if (isScrubbingSeekBar && (!miniScrubPreview || !hasScrubThumbForCurrentVideo)) {
            lastLiveSeekElapsedMs = SystemClock.elapsedRealtime()
            attachedPlayer?.seekTo(pendingLiveSeekPosMs.coerceAtLeast(0L))
        }
    }

    private val sponsorSkipRunnable = object : Runnable {
        override fun run() {
            maybeSkipSponsorSegment()
            uiHandler.postDelayed(this, SPONSOR_CHECK_INTERVAL_MS)
        }
    }

    private var highlightAutoFadeArmedForId: Int? = null

    private val highlightAutoFadeRunnable = Runnable {
        val fadedId = highlightAutoFadeArmedForId ?: return@Runnable
        skippedSegmentIds.add(fadedId)
        if (activeManualSegment?.id == fadedId) {
            activeManualSegment = null
            uiState = uiState.copy(
                skipSponsorLabel = null,
                skipSponsorColorArgb = null,
            )
        }
    }

    private val clearSponsorUndoRunnable = Runnable {
        lastAutoSkippedSegment = null
        uiState = uiState.copy(sponsorUndoMessage = null)
    }

    private val scaleGestureDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                multiTouchSession = true
                cancelActiveSingleFingerGesture()
                uiHandler.removeCallbacks(hideHints)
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
                scheduleHideHints()
            }
        }).apply {
            // Keep scaling strictly 2-finger pinch so single-finger double-tap never triggers scale
            isQuickScaleEnabled = false
        }
    }

    private var portraitResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var landscapeResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT

    private fun isPortraitOrientation(config: Configuration = resources.configuration): Boolean =
        config.orientation == Configuration.ORIENTATION_PORTRAIT

    private fun canUseZoomOrFill(config: Configuration = resources.configuration): Boolean {
        val size = (attachedPlayer ?: resolveActivePlayer())?.videoSize
        return VideoPlayerUtil.canUseZoomOrFillInOrientation(
            isPortrait = isPortraitOrientation(config),
            videoWidth = size?.width ?: 0,
            videoHeight = size?.height ?: 0,
        )
    }

    private fun effectiveResizeMode(config: Configuration = resources.configuration): Int {
        val isPortrait = isPortraitOrientation(config)
        val requested = if (isPortrait) portraitResizeMode else landscapeResizeMode
        val size = (attachedPlayer ?: resolveActivePlayer())?.videoSize
        return VideoPlayerUtil.resolveEffectiveResizeMode(
            requestedMode = requested,
            isPortrait = isPortrait,
            videoWidth = size?.width ?: 0,
            videoHeight = size?.height ?: 0,
        )
    }

    private var gestureMode = GestureMode.NONE
    private var renderedFirstFrame = false
    private var posterMediaId: String? = null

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

    private val uiHandler = Handler(Looper.getMainLooper())

    private val audioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    private val touchSlop by lazy {
        ViewConfiguration.get(this).scaledTouchSlop
    }

    private var appliedSubPrefsForMediaId: String? = null

    // Seek-preview stack (frame card + timestamp + chapter) and chapter segmentation
    private lateinit var scrubPreview: View
    private lateinit var scrubPreviewThumb: ImageView
    private lateinit var scrubPreviewThumbCard: View
    private lateinit var scrubPreviewTime: TextView
    private lateinit var scrubPreviewChapter: TextView
    private lateinit var scrubPreviewFull: ImageView
    private lateinit var chapterTimeBar: ChapterTimeBar
    private lateinit var scrubFrameLoader: ScrubFrameLoader
    private var isScrubbingSeekBar = false
    private var controllerVisible = false
    private var pendingPreviewFraction = 0.5f
    private var lastScrubPositionMs = 0L
    private var lastLiveSeekElapsedMs = 0L
    private var pendingLiveSeekPosMs = 0L
    private var lastControllerPingElapsedMs = 0L
    private var scrubMediaId: String? = null
    // Chapter the seekbar drag currently sits in, so crossing a boundary ticks only once.
    private var scrubbedBoundaryKey: String? = null
    private var scrubOriginPositionMs = 0L
    // False (default): MX Player-style live video scrubbing on main surface; True: Mini Preview Card.
    private var miniScrubPreview = false
    private var resumeAfterScrub = false

    // SponsorBlock segments parsed from `[SponsorBlock]:` chapters
    private var sponsorSegments: List<SponsorSegment> = emptyList()
    private var regularChaptersOverride: List<PlaybackChapter>? = null
    private var sponsorSegmentsMediaId: String? = null
    private var lastSponsorSkipAt = 0L
    private val skippedSegmentIds = mutableSetOf<Int>()
    private var lastAutoSkippedSegment: SponsorSegment? = null
    private var activeManualSegment: SponsorSegment? = null

    private val importSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleImportSubtitle(uri)
        }
    }

    private fun handleImportSubtitle(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fileName = DocumentFile.fromSingleUri(this@VideoPlayerActivity, uri)?.name
                    ?: uri.lastPathSegment
                    ?: "custom.srt"
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes == null || bytes.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@VideoPlayerActivity, R.string.subtitles_import_failed, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                // Auto-detect charset
                val text = when {
                    bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> {
                        String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
                    }
                    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> {
                        String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                    }
                    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> {
                        String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
                    }
                    else -> {
                        try {
                            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                        } catch (e: Exception) {
                            try {
                                String(bytes, Charset.forName("windows-1252"))
                            } catch (e2: Exception) {
                                String(bytes, Charsets.ISO_8859_1)
                            }
                        }
                    }
                }

                val lower = fileName.lowercase(Locale.ROOT)
                val normalizedText = if (lower.endsWith(".vtt") && !text.trimStart().startsWith("WEBVTT", ignoreCase = true)) {
                    "WEBVTT\n\n$text"
                } else {
                    text
                }

                val subDir = File(cacheDir, "subtitles").apply { mkdirs() }
                val currentMediaId = PlaybackController.state.value.currentItem?.mediaId ?: "media"
                val safeMediaId = currentMediaId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                val safeFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val cachedFile = File(subDir, "${safeMediaId}_${safeFileName}")
                cachedFile.writeText(normalizedText, Charsets.UTF_8)

                val mimeType = PlaybackExtrasCodec.inferSubtitleMimeType(fileName)
                val playbackSub = PlaybackSubtitle(
                    uri = Uri.fromFile(cachedFile).toString(),
                    mimeType = mimeType,
                    language = null,
                    label = fileName,
                    isAutoGenerated = false,
                    isLocal = true
                )

                withContext(Dispatchers.Main) {
                    PlaybackController.addCustomSubtitle(playbackSub, autoSelect = true)
                    updateSubtitleButtonTint()
                    Toast.makeText(
                        this@VideoPlayerActivity,
                        getString(R.string.subtitles_imported_success, fileName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                Log.e("VideoPlayerActivity", "Failed to import subtitle", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@VideoPlayerActivity, R.string.subtitles_import_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun currentPlaybackPositionMs(): Long {
        return attachedPlayer?.currentPosition?.takeIf { it >= 0L }
            ?: PlaybackController.state.value.positionMs
    }

    private fun updateSubtitleButtonTint() {
        if (!::playerView.isInitialized) return
        val btn = playerView.findViewById<ImageButton>(R.id.video_subtitles) ?: return
        val active = VideoPlayerOverlays.isSubtitleActive(attachedPlayer ?: resolveActivePlayer())
        val available = VideoPlayerOverlays.hasTextTracks(attachedPlayer ?: resolveActivePlayer())
        btn.setColorFilter(
            when {
                active -> Color.parseColor("#64B5F6")
                available -> Color.WHITE
                else -> Color.argb(150, 255, 255, 255)
            }
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onCues(cueGroup: CueGroup) {
            centeredSubtitleView?.setCues(VideoPlayerOverlays.centerSubtitleCues(cueGroup.cues))
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            if (VideoPlayerUtil.isUsingSoftwareAv1(tracks)) {
                surfaceUsedSoftwareAv1 = true
            }
            val currentId = attachedPlayer?.currentMediaItem?.mediaId
            if (currentId != null && currentId != appliedSubPrefsForMediaId) {
                appliedSubPrefsForMediaId = currentId
                VideoPlayerOverlays.applyPreferredSubtitleSelection(attachedPlayer, this@VideoPlayerActivity)
            } else if (attachedPlayer != null) {
                VideoPlayerOverlays.applyPreferredSubtitleSelection(attachedPlayer, this@VideoPlayerActivity)
            }
            updateSubtitleButtonTint()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The preview pauses playback on purpose; do not flip the button or drop the
            // screen-on flag while the user is still dragging.
            val heldForPreview = isScrubbingSeekBar && resumeAfterScrub
            if (::chapterTimeBar.isInitialized) {
                chapterTimeBar.setPlaybackActive(isPlaying && !heldForPreview)
            }
            if (::playerView.isInitialized) {
                playerView.keepScreenOn = isPlaying || heldForPreview
                if (!heldForPreview) {
                    playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause)?.setImageResource(
                        if (isPlaying) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
                    )
                }
            }
            if (isPlaying) {
                renderedFirstFrame = true
                if (::playerView.isInitialized) {
                    playerView.removeCallbacks(pausedFrameNudgeRunnable)
                    playerView.removeCallbacks(pausedPipelineRecoverRunnable)
                }
                renderState(PlaybackController.state.value)
                if (needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView()) {
                    schedulePostPlayFrameCheck()
                }
            } else if (::playerView.isInitialized) {
                postPlayFrameCheckPending = false
                playerView.removeCallbacks(postPlayFrameCheckRunnable)
            }
            updatePipParams()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                renderedFirstFrame = true
                if (::playerView.isInitialized) {
                    playerView.resizeMode = effectiveResizeMode()
                    zoomController.syncAspectRatio(videoSize)
                    playerView.post { zoomController.reclamp() }
                }
                renderState(PlaybackController.state.value)
            }
            updatePipParams()
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            pipelineRecoveryCountForCycle = 0
            pipelineRecoveryInFlight = false
            postPlayFrameCheckPending = false
            if (::playerView.isInitialized) {
                zoomController.reset()
                hideZoomPillImmediately()
                playerView.resizeMode = effectiveResizeMode()
                playerView.post { updateDurationDisplay() }
            }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (::playerView.isInitialized) {
                playerView.post { updateDurationDisplay() }
            }
        }

        override fun onRenderedFirstFrame() {
            renderedFirstFrame = true
            renderedFrameOnCurrentSurface = true
            needsPostStopFrameCheck = false
            pipelineRecoveryInFlight = false
            if (::playerView.isInitialized) {
                cancelAllSurfaceWatchdogs()
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
            }
            renderState(PlaybackController.state.value)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                renderedFirstFrame = true
                pipelineRecoveryInFlight = false
                if (::playerView.isInitialized) {
                    playerView.resizeMode = effectiveResizeMode()
                    zoomController.syncAspectRatio(attachedPlayer?.videoSize)
                    playerView.post { updateDurationDisplay() }
                    if (attachedPlayer?.isPlaying == true &&
                        (needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView())
                    ) {
                        schedulePostPlayFrameCheck()
                    }
                }
                renderState(PlaybackController.state.value)
                updatePipParams()
                if (prefs().getBoolean(PREF_SCRUB_PREVIEW_MINI, false)) {
                    val uri = PlaybackController.state.value.currentItem?.localUri
                    val durationMs = currentDuration()
                    if (!uri.isNullOrBlank() && durationMs > 0L) {
                        scrubFrameLoader.prewarm(uri, durationMs)
                    }
                }
            } else if (playbackState == Player.STATE_BUFFERING) {
                renderState(PlaybackController.state.value)
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        restoreSavedBrightness()

        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                YtdlnisTheme {
                    VideoPlayerScreen(
                        state = uiState,
                        player = attachedPlayer ?: resolveActivePlayer(),
                        surfaceEpoch = surfaceEpoch,
                        onPlayerReady = { pv ->
                            if (!::playerView.isInitialized || playerView !== pv) {
                                initPlayerView(pv)
                            }
                        },
                        onPlayerRelease = { oldPv ->
                            oldPv.removeCallbacks(surfaceRefreshRunnable)
                            oldPv.removeCallbacks(deferredSurfaceReattachRunnable)
                            oldPv.removeCallbacks(pausedFrameNudgeRunnable)
                            oldPv.removeCallbacks(pausedPipelineRecoverRunnable)
                            oldPv.removeCallbacks(postPlayFrameCheckRunnable)
                        },
                        onRetryClick = { retryPlayback() },
                        onUnlockClick = { setLocked(false) },
                        onSkipSponsorClick = { skipCurrentSponsorSegment() },
                        onUndoSponsorSkipClick = { undoLastSponsorSkip() },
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
                        onResumeSavedClick = { resumeSavedVideoPosition() },
                    )
                }
            }
        }
        setContentView(composeView)
        PlaybackController.init(this)
        PlaybackController.setVideoSurfaceRecoveryHandler(surfaceRecoveryHandler)
        exitedViaHandleExit = false
        ownedSessionEpoch = PlaybackController.currentSessionEpoch()
        backgroundPlayEnabled = PlaybackController.isVideoBackgroundPlayEnabled()
        val fromBackground = intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false) || backgroundPlayEnabled
        if (fromBackground) {
            needsSurfaceRebind = true
            wasStoppedSinceLastSurfaceBind = true
            needsPostStopFrameCheck = true
            renderedFrameOnCurrentSurface = false
            pipelineRecoveryCountForCycle = 0
            pipelineRecoveryInFlight = false
        }
        PlaybackController.setVideoPlayerForeground(
            inForeground = true,
            backgroundPlayEnabled = backgroundPlayEnabled
        )
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleExit()
            }
        })

        com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.init(this)
        com.deniscerri.ytdl.ui.compose.theme.ThemeController.init(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.videoStyle.collect { style ->
                        if (::chapterTimeBar.isInitialized) {
                            chapterTimeBar.setSeekbarStyle(style)
                            refreshVideoSeekbarColor(style, PlaybackController.state.value.currentItem)
                        }
                    }
                }
                launch {
                    com.deniscerri.ytdl.ui.compose.theme.ThemeController.config.collect {
                        if (::chapterTimeBar.isInitialized) {
                            refreshVideoSeekbarColor(
                                com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.videoStyle.value,
                                PlaybackController.state.value.currentItem,
                            )
                        }
                    }
                }
            }
        }
    }

    private var seekbarColorJob: kotlinx.coroutines.Job? = null
    private var lastSeekbarColorMediaId: String? = null

    private fun resolveAppThemeVideoSeekbarColor(): Int {
        val scheme = com.deniscerri.ytdl.ui.compose.theme.resolveScheme(
            this,
            com.deniscerri.ytdl.ui.compose.theme.ThemeController.config.value,
            dark = true,
        )
        return android.graphics.Color.argb(
            255,
            (scheme.primary.red * 255f).toInt().coerceIn(0, 255),
            (scheme.primary.green * 255f).toInt().coerceIn(0, 255),
            (scheme.primary.blue * 255f).toInt().coerceIn(0, 255),
        )
    }

    private fun applySeekbarColor(colorArgb: Int) {
        if (!::chapterTimeBar.isInitialized) return
        chapterTimeBar.setPlayedColor(colorArgb)
        chapterTimeBar.setScrubberColor(colorArgb)
    }

    private fun refreshVideoSeekbarColor(
        style: com.deniscerri.ytdl.playback.seekbar.SeekbarStyleConfig,
        item: com.deniscerri.ytdl.playback.model.PlaybackItem?,
    ) {
        if (!::chapterTimeBar.isInitialized) return
        seekbarColorJob?.cancel()
        val themeFallback = resolveAppThemeVideoSeekbarColor()
        when (style.colorMode) {
            com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode.APP_THEME -> {
                applySeekbarColor(themeFallback)
            }
            com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode.CUSTOM -> {
                applySeekbarColor(style.customColorArgb)
            }
            com.deniscerri.ytdl.playback.seekbar.SeekbarColorMode.AUTO_THUMBNAIL -> {
                applySeekbarColor(themeFallback)
                if (item != null) {
                    seekbarColorJob = lifecycleScope.launch {
                        val artColor = runCatching {
                            com.deniscerri.ytdl.util.PlaybackColors.artworkGlowColor(this@VideoPlayerActivity, item)
                        }.getOrNull()
                        if (artColor != null) {
                            applySeekbarColor(artColor)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        exitedViaHandleExit = false
        needsSurfaceRebind = true
        wasStoppedSinceLastSurfaceBind = true
        needsPostStopFrameCheck = true
        renderedFrameOnCurrentSurface = false
        pipelineRecoveryCountForCycle = 0
        pipelineRecoveryInFlight = false
        ownedSessionEpoch = PlaybackController.currentSessionEpoch()
        backgroundPlayEnabled = PlaybackController.isVideoBackgroundPlayEnabled()
        PlaybackController.setVideoPlayerForeground(
            inForeground = true,
            backgroundPlayEnabled = backgroundPlayEnabled
        )
        if (::playerView.isInitialized && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && canBindSurfaceNow()) {
            playerView.removeCallbacks(surfaceRefreshRunnable)
            playerView.post { refreshVideoSurfaceAfterResume(forceRebind = true) }
        }
    }

    private fun initPlayerView(pv: PlayerView) {
        playerView = pv
        showRemainingTime = prefs().getBoolean(PREF_SHOW_REMAINING_TIME, false)
        zoomController.attach(pv)
        pv.resizeMode = effectiveResizeMode()

        // Mount a viewport-bounded, centered SubtitleView directly on PlayerView (outside AspectRatioFrameLayout)
        // so RESIZE_MODE_ZOOM never pushes subtitles off-screen or inflates their size, and YouTube VTT
        // `align:start position:0%` cues stay centered cleanly.
        centeredSubtitleView = VideoPlayerOverlays.mountViewportSubtitleView(pv, this)

        // Seek-preview stack lives inside the player's control overlay so it fades with the HUD
        scrubPreview = playerView.findViewById(R.id.video_scrub_preview)
        scrubPreviewThumb = playerView.findViewById(R.id.video_scrub_thumb)
        scrubPreviewThumbCard = playerView.findViewById(R.id.video_scrub_thumb_card)
        scrubPreviewTime = playerView.findViewById(R.id.video_scrub_time)
        scrubPreviewChapter = playerView.findViewById(R.id.video_scrub_chapter)
        scrubPreviewFull = playerView.findViewById(R.id.video_scrub_full)
        chapterTimeBar = playerView.findViewById(R.id.exo_progress)
        com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.init(this)
        val currentVideoStyle = com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.videoStyle.value
        chapterTimeBar.setSeekbarStyle(currentVideoStyle)
        refreshVideoSeekbarColor(currentVideoStyle, PlaybackController.state.value.currentItem)
        chapterTimeBar.setPlaybackActive(attachedPlayer?.isPlaying == true)
        if (!::scrubFrameLoader.isInitialized) {
            scrubFrameLoader = ScrubFrameLoader(this)
        }
        // The stack changes height between mini card and pill-only modes; re-place it once the
        // new size is known so the pills stay glued to the seekbar.
        scrubPreview.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (isScrubbingSeekBar) positionScrubPreview(pendingPreviewFraction)
        }
        bindSeekPreview()

        playerView.setShutterBackgroundColor(Color.TRANSPARENT)
        playerView.setControllerShowTimeoutMs(3500)

        // Bind custom control buttons in exo_player_control_view
        bindCustomControls()

        // Synchronize HUD state with PlayerControlView; keep video_top_bar and exo_bottom_bar
        // VISIBLE inside exo_controller_root so Media3 owns showing/hiding the root cleanly and
        // returning from PiP can never leave them stuck GONE.
        ensureControllerBarsVisibleInsideRoot()
        controllerVisible = playerView.isControllerFullyVisible
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            val isVisible = visibility == View.VISIBLE
            controllerVisible = isVisible
            uiState = uiState.copy(controlsVisible = isVisible && !locked)
            if (isVisible) {
                ensureControllerBarsVisibleInsideRoot()
                updateDurationDisplay()
                if (zoomController.isZoomed) {
                    showZoomPillTemporarily(autoHide = true)
                }
            }
            refreshChapterBarVisibility()
        })

        playerView.setOnTouchListener { _, event -> handleTouch(event) }
        renderedFrameOnCurrentSurface = false
        playerView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (v !== playerView) return
                val activePlayer = attachedPlayer ?: resolveActivePlayer() ?: return
                if (!canBindSurfaceNow()) {
                    needsSurfaceRebind = true
                    return
                }
                if (needsSurfaceRebind || playerView.player !== activePlayer) {
                    refreshVideoSurfaceAfterResume(forceRebind = false)
                } else if (activePlayer.isPlaying &&
                    (needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView())
                ) {
                    schedulePostPlayFrameCheck()
                }
                if (pendingSurfaceResetAction != null) {
                    playerView.post {
                        if (::playerView.isInitialized && playerView === v) {
                            runPendingSurfaceResetActionIfNeeded()
                        }
                    }
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (v === playerView) {
                    cancelAllSurfaceWatchdogs()
                }
            }
        })
        setupImmersiveMode()
        if (!playbackObserved) {
            playbackObserved = true
            observePlayback()
        }
        val initialPlayer = attachedPlayer ?: resolveActivePlayer()
        if (initialPlayer != null) {
            attachPlayer(initialPlayer, bindSurfaceNow = canBindSurfaceNow())
            if (!canBindSurfaceNow()) {
                needsSurfaceRebind = true
                playerView.post {
                    if (canBindSurfaceNow() && (needsSurfaceRebind || playerView.player !== initialPlayer)) {
                        refreshVideoSurfaceAfterResume(forceRebind = true)
                    }
                    runPendingSurfaceResetActionIfNeeded()
                }
            } else if (pendingSurfaceResetAction != null) {
                playerView.post { runPendingSurfaceResetActionIfNeeded() }
            }
        }
    }

    private fun bindCustomControls() {
        // Back button: exits video and stops playback unless background play is enabled
        playerView.findViewById<View>(R.id.video_back)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            handleExit()
        }

        // Lock button
        playerView.findViewById<ImageButton>(R.id.video_lock)?.setOnClickListener {
            HapticUtil.performToggle(this, playerView)
            setLocked(!locked)
        }

        // Resize button (left of PiP)
        playerView.findViewById<ImageButton>(R.id.video_resize)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            cycleResizeMode()
        }

        // PiP button
        playerView.findViewById<ImageButton>(R.id.video_pip)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            enterPip()
        }

        // Subtitles selector & style
        VideoPlayerOverlays.applySubtitleStyle(playerView, this, centeredSubtitleView)
        playerView.findViewById<ImageButton>(R.id.video_subtitles)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            val isIncognito = prefs().getBoolean("incognito", false)
            VideoPlayerOverlays.showSubtitlesSheet(
                context = this,
                player = attachedPlayer ?: resolveActivePlayer(),
                playerView = playerView,
                subtitleViewOverride = centeredSubtitleView,
                onImportSubtitle = {
                    importSubtitleLauncher.launch(
                        arrayOf(
                            "text/*",
                            "application/x-subrip",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                },
                secureWindow = isIncognito,
            ) {
                updateSubtitleButtonTint()
            }
        }

        // Unified Player Settings sheet (Speed, Screen Fit, Audio Track, Subtitles, Background Play, SponsorBlock)
        playerView.findViewById<ImageButton>(R.id.video_settings)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            val player = attachedPlayer ?: resolveActivePlayer()
            val isIncognito = prefs().getBoolean("incognito", false)
            VideoPlayerOverlays.showPlayerSettingsSheet(
                context = this,
                player = player,
                playerView = playerView,
                subtitleViewOverride = centeredSubtitleView,
                currentResizeMode = effectiveResizeMode(),
                allowZoomFill = canUseZoomOrFill(),
                backgroundPlayEnabled = backgroundPlayEnabled,
                onSpeedSelected = { spd ->
                    player?.playbackParameters = PlaybackParameters(spd, 1.0f)
                },
                onResizeModeSelected = { mode ->
                    setVideoResizeMode(mode)
                },
                onBackgroundPlayToggled = { enabled ->
                    backgroundPlayEnabled = enabled
                    PlaybackController.setVideoPlayerForeground(
                        inForeground = true,
                        backgroundPlayEnabled = enabled
                    )
                    showUnifiedFeedback(
                        iconRes = R.drawable.ic_headphones,
                        text = if (enabled) getString(R.string.bg_play_enabled) else getString(R.string.bg_play_disabled)
                    )
                },
                onOpenSponsorBlock = {
                    openSponsorBlockSettings()
                },
                onImportSubtitle = {
                    importSubtitleLauncher.launch(
                        arrayOf(
                            "text/*",
                            "application/x-subrip",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                },
                onOpenEqualizer = {
                    com.deniscerri.ytdl.ui.compose.play.showEqualizerBottomSheetDialog(
                        context = this,
                        isVaultSession = false,
                        scope = com.deniscerri.ytdl.playback.audio.EqualizerScope.VIDEO,
                        secureWindow = isIncognito,
                    )
                },
                equalizerSummary = run {
                    com.deniscerri.ytdl.playback.audio.EqualizerStore.init(this)
                    val eq = com.deniscerri.ytdl.playback.audio.EqualizerStore.videoState.value
                    eq.summaryLabel(activeForCurrentPlayer = eq.enabled)
                },
                onOpenInfo = {
                    val item = PlaybackController.state.value.currentItem
                    if (item != null) {
                        com.deniscerri.ytdl.ui.compose.play.showMediaInfoBottomSheetDialog(
                            context = this,
                            titleHint = item.title,
                            isVideoHint = true,
                            isVault = item.isVault,
                            secureWindow = isIncognito || item.isVault,
                            loadDetails = {
                                com.deniscerri.ytdl.ui.compose.play.MediaInfoInspector.inspectPlaybackItem(
                                    context = this,
                                    item = item,
                                    player = player,
                                )
                            },
                        )
                    }
                },
                onSubtitlesOrAudioChanged = {
                    updateSubtitleButtonTint()
                },
                secureWindow = isIncognito,
            )
        }
        val openChapters = {
            HapticUtil.performTabSelect(this, playerView)
            val currentPos = currentPlaybackPositionMs()
            VideoPlayerOverlays.showChaptersSheet(
                context = this,
                chapters = effectiveChapters(),
                currentPositionMs = currentPos,
                sponsorSegments = visibleSponsorSegments(),
                onSegmentSelected = { segment ->
                    HapticUtil.performTabSelect(this, playerView)
                    skippedSegmentIds.add(segment.id)
                    PlaybackController.seekTo(segment.startTimeMs)
                    updateSponsorSkipPill(segment.startTimeMs)
                },
                onOpenSponsorSettings = { openSponsorBlockSettings() }
            ) { chapter ->
                HapticUtil.performTabSelect(this, playerView)
                markSponsorSegmentReentered(chapter.startMs, currentPos)
                PlaybackController.seekTo(chapter.startMs)
            }
        }
        playerView.findViewById<View>(R.id.video_chapter_bar)?.setOnClickListener { openChapters() }

        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_prev)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            val currentPos = attachedPlayer?.currentPosition ?: 0L
            if (surfaceUsedSoftwareAv1 && currentPos <= 3_000L) {
                requestFreshVideoSurface(SurfaceResetAction.PREVIOUS)
            } else {
                PlaybackController.previous()
            }
        }
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_next)?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            if (surfaceUsedSoftwareAv1) {
                requestFreshVideoSurface(SurfaceResetAction.NEXT)
            } else {
                PlaybackController.next()
            }
        }

        // Single Play/Pause Button
        val playPauseBtn = playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause)
        playPauseBtn?.setOnClickListener {
            HapticUtil.performToggle(this, playerView)
            PlaybackController.togglePlayPause()
        }
        val isCurrentPlaying = attachedPlayer?.isPlaying == true
        playPauseBtn?.setImageResource(if (isCurrentPlaying) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play)

        // Duration view (right time): click to toggle remaining vs total duration, persisted across videos
        val durationView = playerView.findViewById<TextView>(androidx.media3.ui.R.id.exo_duration)
        durationView?.isClickable = true
        durationView?.isFocusable = true
        durationView?.setOnClickListener {
            HapticUtil.performTabSelect(this, playerView)
            showRemainingTime = !showRemainingTime
            prefs().edit().putBoolean(PREF_SHOW_REMAINING_TIME, showRemainingTime).apply()
            updateDurationDisplay()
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
            updateSponsorSkipPill(position)
        }
        updateDurationDisplay()
    }

    private fun updateDurationDisplay() {
        if (!::playerView.isInitialized) return
        val durationView = playerView.findViewById<TextView>(androidx.media3.ui.R.id.exo_duration) ?: return
        val duration = currentDuration()
        if (showRemainingTime) {
            val position = currentPlaybackPositionMs()
            val remaining = (duration - position).coerceAtLeast(0L)
            durationView.text = "-${remaining.toStringTimeStamp()}"
        } else {
            durationView.text = duration.toStringTimeStamp()
        }
    }

    // --- Seekbar scrubbing preview -----------------------------------------------------------

    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(this)

    private fun bindSeekPreview() {
        chapterTimeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                isScrubbingSeekBar = true
                lastScrubPositionMs = position
                scrubOriginPositionMs = currentPlaybackPositionMs()
                uiHandler.removeCallbacks(hideScrubPreviewRunnable)
                uiHandler.removeCallbacks(liveSeekRunnable)
                // Seed the boundary we start in so the first tick only fires on a real crossing.
                scrubbedBoundaryKey = scrubBoundaryKeyFor(position)
                miniScrubPreview = prefs().getBoolean(PREF_SCRUB_PREVIEW_MINI, false)
                scrubFrameLoader.setUserScrubbing(true)

                val state = PlaybackController.state.value
                val item = state.currentItem
                if (item?.mediaId != scrubMediaId) {
                    scrubMediaId = item?.mediaId
                    hasScrubThumbForCurrentVideo = false
                    scrubPreviewThumb.setImageDrawable(null)
                }

                if (miniScrubPreview) {
                    if (!hasScrubThumbForCurrentVideo && scrubFrameLoader.hasCachedFrames(item?.localUri)) {
                        hasScrubThumbForCurrentVideo = true
                    }
                    val durationMs = currentDuration()
                    if (!item?.localUri.isNullOrBlank() && durationMs > 0L) {
                        triggerExternalScrubPrewarm(item.mediaId, item.localUri, durationMs)
                    }
                    if (!hasScrubThumbForCurrentVideo) {
                        // Until the first mini-card bitmap lands (e.g. first drag on AV1 while ffmpeg
                        // prepares seed batch), live-seek the video surface so dragging stays responsive.
                        holdPlaybackForPreview()
                        PlaybackController.setScrubSeekMode(closestSync = true)
                        lastLiveSeekElapsedMs = SystemClock.elapsedRealtime()
                        pendingLiveSeekPosMs = position
                        attachedPlayer?.seekTo(position.coerceAtLeast(0L))
                    }
                } else {
                    // Full-screen live video scrubbing: hide bitmap overlay & seek ExoPlayer keyframes live.
                    scrubPreviewFull.visibility = View.GONE
                    holdPlaybackForPreview()
                    PlaybackController.setScrubSeekMode(closestSync = true)
                    lastLiveSeekElapsedMs = SystemClock.elapsedRealtime()
                    pendingLiveSeekPosMs = position
                    attachedPlayer?.seekTo(position.coerceAtLeast(0L))
                }
                chapterTimeBar.setScrubState(true, position, currentDuration())
                showScrubPreview(position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                if (!isScrubbingSeekBar) return
                lastScrubPositionMs = position
                val now = SystemClock.elapsedRealtime()
                if (now - lastControllerPingElapsedMs >= 300L) {
                    lastControllerPingElapsedMs = now
                    playerView.showController()
                }
                chapterTimeBar.setScrubState(true, position, currentDuration())
                showScrubPreview(position)
                if (!miniScrubPreview || !hasScrubThumbForCurrentVideo) {
                    scheduleLiveSeek(position, now)
                }
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                isScrubbingSeekBar = false
                scrubbedBoundaryKey = null
                chapterTimeBar.setScrubState(false, position, currentDuration())
                scrubFrameLoader.setUserScrubbing(false)
                uiHandler.removeCallbacks(liveSeekRunnable)
                PlaybackController.setScrubSeekMode(closestSync = false)
                if (!canceled) {
                    markSponsorSegmentReentered(position, scrubOriginPositionMs)
                    attachedPlayer?.seekTo(position.coerceAtLeast(0L))
                }
                releasePlaybackAfterPreview()
                uiHandler.removeCallbacks(hideScrubPreviewRunnable)
                uiHandler.postDelayed(hideScrubPreviewRunnable, 140L)
            }
        })
    }

    private fun triggerExternalScrubPrewarm(mediaId: String?, localUri: String, durationMs: Long) {
        scrubFrameLoader.prewarm(localUri, durationMs) {
            if (isFinishing || isDestroyed) return@prewarm
            val currentId = PlaybackController.state.value.currentItem?.mediaId
            if (mediaId != null && currentId != mediaId) return@prewarm
            hasScrubThumbForCurrentVideo = true
            if (isScrubbingSeekBar && miniScrubPreview) {
                showScrubPreview(lastScrubPositionMs)
            }
        }
    }

    private fun scheduleLiveSeek(positionMs: Long, nowMs: Long) {
        pendingLiveSeekPosMs = positionMs
        val elapsed = nowMs - lastLiveSeekElapsedMs
        if (elapsed >= LIVE_SEEK_THROTTLE_MS) {
            uiHandler.removeCallbacks(liveSeekRunnable)
            lastLiveSeekElapsedMs = nowMs
            attachedPlayer?.seekTo(positionMs.coerceAtLeast(0L))
        } else {
            uiHandler.removeCallbacks(liveSeekRunnable)
            uiHandler.postDelayed(liveSeekRunnable, LIVE_SEEK_THROTTLE_MS - elapsed)
        }
    }

    /**
     * Full-player preview: pause so the frame under the overlay is the seeked still, and so the
     * read-ahead does not compete with dragging. Playback resumes on release.
     */
    private fun holdPlaybackForPreview() {
        val player = attachedPlayer ?: return
        resumeAfterScrub = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        if (resumeAfterScrub) player.pause()
    }

    private fun releasePlaybackAfterPreview() {
        if (!resumeAfterScrub) return
        resumeAfterScrub = false
        attachedPlayer?.play()
    }

    /**
     * One short tick each time the drag enters a different chapter, the way YouTube signals a
     * chapter snap. Fires from the same place that updates the preview's chapter label, so the
     * tick always lines up with the title changing.
     */
    private fun tickChapterBoundary() {
        HapticUtil.performStepTick(this, chapterTimeBar)
    }

    private fun scrubBoundaryKeyFor(positionMs: Long): String? {
        activeScrubSponsorSegment(positionMs)?.let { return "s:${it.id}" }
        val activeIndex = PlaybackExtrasCodec.findActiveChapterIndex(effectiveChapters(), positionMs)
        return if (activeIndex >= 0) "c:$activeIndex" else null
    }

    private fun showScrubPreview(positionMs: Long) {
        val duration = currentDuration()
        if (duration <= 0L) return
        val fraction = (positionMs.toFloat() / duration).coerceIn(0f, 1f)

        scrubPreview.visibility = View.VISIBLE
        // Mini mode floats the thumbnail card once a decoded frame is available (never shows a blank black box).
        scrubPreviewThumbCard.isVisible = miniScrubPreview && hasScrubThumbForCurrentVideo
        scrubPreviewFull.visibility = View.GONE
        scrubPreviewTime.text = PlaybackExtrasCodec.formatTimestampMs(positionMs)

        val state = PlaybackController.state.value
        val sponsorAtScrub = activeScrubSponsorSegment(positionMs)
        val chapters = effectiveChapters(state)
        val activeIndex = PlaybackExtrasCodec.findActiveChapterIndex(chapters, positionMs)

        val boundaryKey = when {
            sponsorAtScrub != null -> "s:${sponsorAtScrub.id}"
            activeIndex in chapters.indices -> "c:$activeIndex"
            else -> null
        }
        if (boundaryKey != scrubbedBoundaryKey) {
            scrubbedBoundaryKey = boundaryKey
            if (boundaryKey != null) tickChapterBoundary()
        }

        val labelText = when {
            sponsorAtScrub != null -> sponsorAtScrub.category.displayName
            activeIndex in chapters.indices -> SponsorBlockCategory.cleanChapterTitle(chapters[activeIndex].title)
            else -> null
        }
        if (!labelText.isNullOrBlank()) {
            scrubPreviewChapter.text = labelText
            scrubPreviewChapter.visibility = View.VISIBLE
        } else {
            scrubPreviewChapter.visibility = View.GONE
        }

        // Synchronous X/Y tracking on every touch/drag event (zero async delay).
        pendingPreviewFraction = fraction
        positionScrubPreview(fraction)

        if (miniScrubPreview) {
            scrubFrameLoader.request(
                localUri = state.currentItem?.localUri,
                positionMs = positionMs,
                durationMs = duration
            ) { bitmap ->
                // Retain the last decoded Bitmap until a newer frame arrives (never flash empty/black).
                if (isScrubbingSeekBar && miniScrubPreview && bitmap != null && !bitmap.isRecycled) {
                    hasScrubThumbForCurrentVideo = true
                    scrubPreviewThumb.setImageBitmap(bitmap)
                    if (!scrubPreviewThumbCard.isVisible) {
                        scrubPreviewThumbCard.isVisible = true
                    }
                }
            }
        }
    }

    private fun positionScrubPreview(fraction: Float) {
        val parent = scrubPreview.parent as? View ?: return
        if (parent.width <= 0 || scrubPreview.width <= 0) return

        val bar = chapterTimeBar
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
        val maxX = (parent.width - scrubPreview.width - margin).coerceAtLeast(margin)
        scrubPreview.x = (x - scrubPreview.width / 2f).coerceIn(margin, maxX)

        val gap = 12f * resources.displayMetrics.density
        scrubPreview.y = (y - gap - scrubPreview.height).coerceAtLeast(margin)
    }

    private fun hideScrubPreview() {
        val wasScrubbing = isScrubbingSeekBar
        isScrubbingSeekBar = false
        if (::chapterTimeBar.isInitialized) {
            chapterTimeBar.setScrubState(false, 0L, currentDuration())
        }
        scrubFrameLoader.setUserScrubbing(false)
        uiHandler.removeCallbacks(hideScrubPreviewRunnable)
        uiHandler.removeCallbacks(liveSeekRunnable)
        if (wasScrubbing && !miniScrubPreview) {
            PlaybackController.setScrubSeekMode(closestSync = false)
        }
        if (::scrubPreview.isInitialized) scrubPreview.visibility = View.INVISIBLE
        if (::scrubPreviewFull.isInitialized) {
            scrubPreviewFull.visibility = View.GONE
            scrubPreviewFull.setImageDrawable(null)
        }
    }

    /** Keeps the chapter pill in lock-step with the rest of the HUD and the lock state. */
    private fun refreshChapterBarVisibility() {
        if (!::playerView.isInitialized) return
        val bar = playerView.findViewById<View>(R.id.video_chapter_bar) ?: return
        val hasChapters = effectiveChapters().isNotEmpty()
        val visible = hasChapters && controllerVisible && !locked
        bar.visibility = if (visible) View.VISIBLE else View.GONE
        if (uiState.chapterBarVisible != visible) {
            uiState = uiState.copy(chapterBarVisible = visible)
        }
    }

    // --- SponsorBlock auto-skip, Undo pill, & manual re-entry pill ---------------------------

    private fun effectiveChapters(
        state: PlaybackController.UiState = PlaybackController.state.value
    ): List<PlaybackChapter> = regularChaptersOverride ?: state.chapters

    private fun visibleSponsorSegments(): List<SponsorSegment> =
        sponsorSegments.filter { SponsorBlockPrefs.getAction(this, it.category) != SponsorBlockActionMode.OFF }

    private fun openSponsorBlockSettings() {
        val isIncognito = prefs().getBoolean("incognito", false)
        VideoPlayerOverlays.showSponsorBlockSettingsSheet(this, secureWindow = isIncognito) {
            refreshSponsorBlockUi()
        }
    }

    private fun refreshSponsorBlockUi() {
        uiHandler.removeCallbacks(highlightAutoFadeRunnable)
        highlightAutoFadeArmedForId = null
        sponsorSegments
            .filter { it.category.isJumpOnly }
            .forEach { skippedSegmentIds.remove(it.id) }
        if (::chapterTimeBar.isInitialized) {
            chapterTimeBar.setSponsorSegments(visibleSponsorSegments(), currentDuration())
        }
        updateSponsorSkipPill(currentPlaybackPositionMs())
    }

    private fun activeSkipSegment(positionMs: Long): SponsorSegment? =
        visibleSponsorSegments().firstOrNull { seg ->
            !seg.category.isJumpOnly &&
                positionMs >= seg.startTimeMs &&
                positionMs < seg.endTimeMs - SPONSOR_SKIP_TAIL_MS
        }

    private fun activeScrubSponsorSegment(positionMs: Long): SponsorSegment? =
        visibleSponsorSegments().firstOrNull { seg ->
            if (seg.category.isJumpOnly) {
                kotlin.math.abs(positionMs - seg.startTimeMs) <= 1_500L
            } else {
                positionMs >= seg.startTimeMs && positionMs < seg.endTimeMs
            }
        }

    private fun nextHighlightSegment(positionMs: Long): SponsorSegment? =
        visibleSponsorSegments().firstOrNull { seg ->
            val mode = SponsorBlockPrefs.getAction(this, seg.category)
            seg.category == SponsorBlockCategory.POI_HIGHLIGHT &&
                (mode == SponsorBlockActionMode.SHOW_SKIP_BUTTON || mode == SponsorBlockActionMode.AUTO_FADE_10S) &&
                seg.id !in skippedSegmentIds &&
                positionMs < seg.startTimeMs - 500L
        }

    private fun markSponsorSegmentReentered(targetPosMs: Long, previousPosMs: Long) {
        if (targetPosMs < previousPosMs) {
            activeSkipSegment(targetPosMs)?.let { reentered ->
                skippedSegmentIds.add(reentered.id)
            }
        }
        updateSponsorSkipPill(targetPosMs)
    }

    private fun updateSponsorSkipPill(positionMs: Long) {
        val activeSkip = activeSkipSegment(positionMs)?.takeIf { seg ->
            val mode = SponsorBlockPrefs.getAction(this, seg.category)
            mode == SponsorBlockActionMode.SHOW_SKIP_BUTTON || seg.id in skippedSegmentIds
        }
        val targetSeg = activeSkip ?: nextHighlightSegment(positionMs)
        activeManualSegment = targetSeg

        if (targetSeg != null &&
            targetSeg.category.isJumpOnly &&
            SponsorBlockPrefs.getAction(this, targetSeg.category) == SponsorBlockActionMode.AUTO_FADE_10S
        ) {
            if (highlightAutoFadeArmedForId != targetSeg.id) {
                highlightAutoFadeArmedForId = targetSeg.id
                uiHandler.removeCallbacks(highlightAutoFadeRunnable)
                uiHandler.postDelayed(highlightAutoFadeRunnable, HIGHLIGHT_AUTO_FADE_MS)
            }
        }

        val label = targetSeg?.category?.buttonLabel
        val colorArgb = targetSeg?.category?.colorArgb
        if (uiState.skipSponsorLabel != label ||
            uiState.skipSponsorColorArgb != colorArgb
        ) {
            uiState = uiState.copy(
                skipSponsorLabel = label,
                skipSponsorColorArgb = colorArgb,
            )
        }
    }

    private fun skipCurrentSponsorSegment() {
        val player = attachedPlayer ?: return
        val segment = activeManualSegment
            ?: activeSkipSegment(player.currentPosition)
            ?: nextHighlightSegment(player.currentPosition)
            ?: return
        skippedSegmentIds.add(segment.id)
        if (segment.category.isJumpOnly) {
            uiHandler.removeCallbacks(highlightAutoFadeRunnable)
        }
        lastSponsorSkipAt = SystemClock.elapsedRealtime()
        val seekTarget = if (segment.category.isJumpOnly) segment.startTimeMs else segment.endTimeMs
        player.seekTo(seekTarget)
        activeManualSegment = null
        uiState = uiState.copy(
            skipSponsorLabel = null,
            skipSponsorColorArgb = null,
        )
        HapticUtil.performTabSelect(this, playerView)
    }

    private fun undoLastSponsorSkip() {
        uiHandler.removeCallbacks(clearSponsorUndoRunnable)
        val seg = lastAutoSkippedSegment
        lastAutoSkippedSegment = null
        uiState = uiState.copy(sponsorUndoMessage = null)
        if (seg != null) {
            skippedSegmentIds.add(seg.id)
            attachedPlayer?.seekTo(seg.startTimeMs)
            updateSponsorSkipPill(seg.startTimeMs)
            HapticUtil.performTabSelect(this, playerView)
        }
    }

    private fun trackSponsorSegments(state: PlaybackController.UiState) {
        val item = state.currentItem
        if (item == null) {
            sponsorSegments = emptyList()
            regularChaptersOverride = null
            sponsorSegmentsMediaId = null
            skippedSegmentIds.clear()
            lastAutoSkippedSegment = null
            activeManualSegment = null
            uiHandler.removeCallbacks(clearSponsorUndoRunnable)
            uiHandler.removeCallbacks(highlightAutoFadeRunnable)
            highlightAutoFadeArmedForId = null
            uiState = uiState.copy(
                skipSponsorLabel = null,
                skipSponsorColorArgb = null,
                sponsorUndoMessage = null,
                chapterBarVisible = false,
            )
            if (::chapterTimeBar.isInitialized) {
                chapterTimeBar.setSponsorSegments(emptyList(), 0L)
            }
            return
        }
        if (item.mediaId == sponsorSegmentsMediaId) {
            // Re-split incoming state chapters if none were extracted yet from local metadata
            if (sponsorSegments.isEmpty() && state.chapters.any { SponsorBlockCategory.fromChapterTitle(it.title) != null }) {
                val (cleanChapters, extracted) = ChapterRepository.splitChaptersAndSponsors(state.chapters)
                regularChaptersOverride = cleanChapters
                sponsorSegments = extracted
            }
            if (::chapterTimeBar.isInitialized) {
                chapterTimeBar.setSponsorSegments(visibleSponsorSegments(), currentDuration())
            }
            return
        }
        sponsorSegmentsMediaId = item.mediaId
        skippedSegmentIds.clear()
        lastAutoSkippedSegment = null
        activeManualSegment = null
        uiHandler.removeCallbacks(clearSponsorUndoRunnable)
        uiHandler.removeCallbacks(highlightAutoFadeRunnable)
        highlightAutoFadeArmedForId = null
        uiState = uiState.copy(
            skipSponsorLabel = null,
            skipSponsorColorArgb = null,
            sponsorUndoMessage = null,
        )

        val (cleanFromState, extractedFromState) = ChapterRepository.splitChaptersAndSponsors(state.chapters)
        regularChaptersOverride = if (extractedFromState.isNotEmpty()) cleanFromState else null
        val cachedLocal = ChapterRepository.cachedSegments(item.localUri)
        sponsorSegments = if (cachedLocal.isNotEmpty()) cachedLocal else extractedFromState
        if (::chapterTimeBar.isInitialized) {
            chapterTimeBar.setSponsorSegments(visibleSponsorSegments(), currentDuration())
        }
        hasScrubThumbForCurrentVideo = false
        scrubPreviewThumb.setImageDrawable(null)
        if (prefs().getBoolean(PREF_SCRUB_PREVIEW_MINI, false)) {
            val duration = currentDuration()
            val uri = item.localUri
            if (!uri.isNullOrBlank() && duration > 0L) {
                triggerExternalScrubPrewarm(item.mediaId, uri, duration)
            }
        }

        val localUri = item.localUri
        if (localUri.isNullOrBlank()) return
        lifecycleScope.launch {
            val loadedData = ChapterRepository.load(this@VideoPlayerActivity, localUri)
            if (PlaybackController.state.value.currentItem?.mediaId == item.mediaId) {
                val localChapters = ChapterRepository.toPlaybackChapters(loadedData)
                if (localChapters.isNotEmpty() || loadedData.sponsorSegments.isNotEmpty()) {
                    regularChaptersOverride = localChapters
                    sponsorSegments = loadedData.sponsorSegments
                }
                val dur = currentDuration()
                if (::chapterTimeBar.isInitialized) {
                    chapterTimeBar.setChapterStarts(effectiveChapters().map { it.startMs }, dur)
                    chapterTimeBar.setSponsorSegments(visibleSponsorSegments(), dur)
                }
                VideoPlayerOverlays.updateChapterUi(
                    playerView = playerView,
                    chapters = effectiveChapters(),
                    positionMs = currentPlaybackPositionMs(),
                    durationMs = dur,
                    controlsVisible = controllerVisible && !locked
                )
                refreshChapterBarVisibility()
                updateSponsorSkipPill(currentPlaybackPositionMs())
            }
        }
    }

    private fun maybeSkipSponsorSegment() {
        val player = attachedPlayer ?: return
        val position = player.currentPosition
        val segment = activeSkipSegment(position)
        if (segment == null) {
            updateSponsorSkipPill(position)
            return
        }

        val mode = SponsorBlockPrefs.getAction(this, segment.category)
        if (!player.isPlaying || isScrubbingSeekBar || mode != SponsorBlockActionMode.AUTO_SKIP || segment.id in skippedSegmentIds) {
            updateSponsorSkipPill(position)
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastSponsorSkipAt < SPONSOR_SKIP_GUARD_MS) return
        lastSponsorSkipAt = now
        skippedSegmentIds.add(segment.id)
        lastAutoSkippedSegment = segment
        activeManualSegment = null
        player.seekTo(segment.endTimeMs)

        uiHandler.removeCallbacks(clearSponsorUndoRunnable)
        uiState = uiState.copy(
            skipSponsorLabel = null,
            skipSponsorColorArgb = null,
            sponsorUndoMessage = "Skipped ${segment.category.displayName}"
        )
        uiHandler.postDelayed(clearSponsorUndoRunnable, SPONSOR_UNDO_TIMEOUT_MS)
        HapticUtil.performTabSelect(this, playerView)
    }

    private fun observePlayback() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    PlaybackService.activeExoPlayer.collect { exo ->
                        if (exo != null && exo !== attachedPlayer) {
                            attachPlayer(exo, bindSurfaceNow = !needsSurfaceRebind && canBindSurfaceNow())
                        } else if (exo == null && attachedPlayer != null && attachedPlayer !== PlaybackController.player()) {
                            cancelAllSurfaceWatchdogs()
                            attachedPlayer?.removeListener(playerListener)
                            if (::playerView.isInitialized && playerView.player === attachedPlayer) {
                                playerView.player = null
                            }
                            attachedPlayer = null
                        }
                    }
                }
                launch {
                    PlaybackController.state.collect { state ->
                        val active = resolveActivePlayer()
                        if (active != null && active !== attachedPlayer) {
                            attachPlayer(active, bindSurfaceNow = !needsSurfaceRebind && canBindSurfaceNow())
                        }
                        val item = state.currentItem
                        if (item != null && item.type != PlaybackType.VIDEO) {
                            // The session moved on to an audio item; this surface no longer applies.
                            finish()
                        }
                        if (item?.mediaId != lastSeekbarColorMediaId) {
                            lastSeekbarColorMediaId = item?.mediaId
                            if (::chapterTimeBar.isInitialized) {
                                refreshVideoSeekbarColor(
                                    com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.videoStyle.value,
                                    item,
                                )
                            }
                        }
                        renderState(state)
                    }
                }
                launch {
                    PlaybackController.videoResumeEvent.collect { event ->
                        if (event != null && event.seq != lastHandledResumeSeq) {
                            lastHandledResumeSeq = event.seq
                            showResumeBanner(event.positionMs)
                        }
                    }
                }
            }
        }
    }

    private fun resumeBannerTimeoutMs(): Long {
        val secs = prefs()
            .getString(PREF_RESUME_BANNER_DURATION_SEC, DEFAULT_RESUME_BANNER_DURATION_SEC.toString())
            ?.toLongOrNull()
            ?: DEFAULT_RESUME_BANNER_DURATION_SEC
        return secs.coerceIn(2L, 15L) * 1_000L
    }

    private fun showResumeBanner(savedPositionMs: Long) {
        if (savedPositionMs < 5_000L || isInPictureInPictureMode) return
        pendingResumePositionMs = savedPositionMs
        uiHandler.removeCallbacks(hideResumeBannerRunnable)
        uiState = uiState.copy(resumeBannerText = savedPositionMs.toStringTimeStamp())
        uiHandler.postDelayed(hideResumeBannerRunnable, resumeBannerTimeoutMs())
    }

    private fun resumeSavedVideoPosition() {
        val target = pendingResumePositionMs
        pendingResumePositionMs = 0L
        uiHandler.removeCallbacks(hideResumeBannerRunnable)
        uiState = uiState.copy(resumeBannerText = null)
        PlaybackController.clearVideoResumeEvent()
        if (target >= 5_000L) {
            PlaybackController.seekTo(target)
            updateDurationDisplay()
        }
    }

    private fun renderState(state: PlaybackController.UiState) {
        val item = state.currentItem
        val player = attachedPlayer
        val isReadyOrPlaying = player != null && (
            player.playbackState == Player.STATE_READY ||
            player.isPlaying ||
            player.currentPosition > 0L ||
            (player.videoSize.width > 0 && player.videoSize.height > 0)
        )

        if (item != null && item.mediaId != posterMediaId) {
            posterMediaId = item.mediaId
            renderedFirstFrame = isReadyOrPlaying
        } else if (isReadyOrPlaying) {
            renderedFirstFrame = true
        }

        val isBuffering = player != null && player.playbackState == Player.STATE_BUFFERING && player.playWhenReady
        val loading = state.error == null && (!renderedFirstFrame || isBuffering)
        uiState = uiState.copy(
            artworkUri = item?.artworkUri,
            showPoster = !renderedFirstFrame && !item?.artworkUri.isNullOrBlank(),
            isLoading = loading,
            showLoadingText = !renderedFirstFrame,
            errorMessage = state.error
        )

        if (!::playerView.isInitialized) return

        val durationMs = state.durationMs.takeIf { it > 0L } ?: currentDuration()
        trackSponsorSegments(state)
        VideoPlayerOverlays.updateChapterUi(
            playerView = playerView,
            chapters = effectiveChapters(state),
            positionMs = currentPlaybackPositionMs(),
            durationMs = durationMs,
            controlsVisible = controllerVisible && !locked
        )
        updateSubtitleButtonTint()
        updateDurationDisplay()
        if (item == null) return

        // Set video title
        playerView.findViewById<TextView>(R.id.video_title)?.text = item.title

        // Update single Play/Pause button icon
        val isPlayingNow = player != null && player.isPlaying
        playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause)?.setImageResource(
            if (isPlayingNow) R.drawable.ic_lyrics_pause else R.drawable.ic_lyrics_play
        )

        if (renderedFirstFrame) {
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        }
    }

    private fun retryPlayback() {
        uiState = uiState.copy(
            errorMessage = null,
            isLoading = true,
            showPoster = !PlaybackController.state.value.currentItem?.artworkUri.isNullOrBlank()
        )
        // Always allocate a virgin TextureView on manual retry so any CPU-locked / wedged
        // SurfaceTexture from an earlier software AV1 item cannot fail MediaCodec again.
        requestFreshVideoSurface(SurfaceResetAction.RETRY_CURRENT)
    }

    private fun schedulePausedFrameNudge() {
        if (!canBindSurfaceNow()) return
        playerView.removeCallbacks(pausedFrameNudgeRunnable)
        playerView.removeCallbacks(pausedPipelineRecoverRunnable)
        val player = attachedPlayer ?: return
        if (!player.isPlaying && !player.playWhenReady && player.playbackState == Player.STATE_READY) {
            playerView.postDelayed(pausedFrameNudgeRunnable, PAUSED_NUDGE_DELAY_MS)
        }
    }

    private fun attachPlayer(player: Player, bindSurfaceNow: Boolean = true) {
        ownedSessionEpoch = PlaybackController.currentSessionEpoch()
        attachedPlayer?.removeListener(playerListener)
        attachedPlayer = player
        player.addListener(playerListener)
        if (::playerView.isInitialized) {
            cancelAllSurfaceWatchdogs()
            VideoPlayerOverlays.applySubtitleStyle(playerView, this, centeredSubtitleView)
            VideoPlayerOverlays.applyPreferredSubtitleSelection(player, this)
            centeredSubtitleView?.setCues(VideoPlayerOverlays.centerSubtitleCues(player.currentCues.cues))
            updateSubtitleButtonTint()
            if (bindSurfaceNow && canBindSurfaceNow()) {
                val rebindingSurface = needsSurfaceRebind || playerView.player !== player
                if (rebindingSurface) {
                    renderedFrameOnCurrentSurface = false
                }
                if (needsSurfaceRebind && playerView.player === player) {
                    // Use an async detach -> delay -> reattach gap so ExoPlayer finishes
                    // releasing its previous ownedSurface before reconnecting.
                    playerView.player = null
                    playerView.postDelayed(deferredSurfaceReattachRunnable, ASYNC_REATTACH_GAP_MS)
                } else {
                    if (playerView.player !== player) {
                        surfaceTimestampAtBind = currentTextureTimestamp()
                        playerView.player = player
                    }
                    needsSurfaceRebind = false
                    wasStoppedSinceLastSurfaceBind = false
                    playerView.onResume()
                    playerView.resizeMode = effectiveResizeMode()
                    zoomController.attach(playerView)
                    zoomController.syncAspectRatio(player.videoSize)
                    playerView.setShutterBackgroundColor(Color.TRANSPARENT)
                    playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
                    if (!player.isPlaying && player.playbackState == Player.STATE_READY) {
                        schedulePausedFrameNudge()
                    } else if (rebindingSurface && player.isPlaying && player.playbackState == Player.STATE_READY) {
                        schedulePostPlayFrameCheck()
                    }
                }
            } else {
                needsSurfaceRebind = true
            }
            playerView.keepScreenOn = player.isPlaying
        }
        renderedFirstFrame = player.playbackState == Player.STATE_READY ||
            player.isPlaying ||
            player.currentPosition > 0L ||
            (player.videoSize.width > 0 && player.videoSize.height > 0)
        updatePipParams()
        renderState(PlaybackController.state.value)
    }

    private fun refreshVideoSurfaceAfterResume(forceRebind: Boolean = false) {
        if (!::playerView.isInitialized) return
        cancelAllSurfaceWatchdogs()
        val player = attachedPlayer ?: resolveActivePlayer()
        if (player != null) {
            if (!canBindSurfaceNow()) {
                needsSurfaceRebind = true
                return
            }
            if (attachedPlayer !== player) {
                needsSurfaceRebind = needsSurfaceRebind || forceRebind
                attachPlayer(player, bindSurfaceNow = true)
                return
            }
            val needsFreshAttach = playerView.player !== player
            val shouldAsyncRebind = forceRebind && !needsFreshAttach
            if (needsFreshAttach || shouldAsyncRebind) {
                renderedFrameOnCurrentSurface = false
            }
            if (shouldAsyncRebind) {
                // Async two-phase detach -> reattach so the same TextureView SurfaceTexture is
                // never detached and reconnected in the same frame.
                playerView.player = null
                playerView.postDelayed(deferredSurfaceReattachRunnable, ASYNC_REATTACH_GAP_MS)
                return
            }
            if (needsFreshAttach) {
                surfaceTimestampAtBind = currentTextureTimestamp()
                playerView.player = player
            }
            needsSurfaceRebind = false
            wasStoppedSinceLastSurfaceBind = false
            playerView.onResume()
            playerView.resizeMode = effectiveResizeMode()
            zoomController.syncAspectRatio(player.videoSize)
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
            if (!player.isPlaying && player.playbackState == Player.STATE_READY) {
                schedulePausedFrameNudge()
            } else if (player.isPlaying && player.playbackState == Player.STATE_READY &&
                (needsFreshAttach || needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView())
            ) {
                schedulePostPlayFrameCheck()
            }
            playerView.post {
                zoomController.reclamp()
                updateDurationDisplay()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::playerView.isInitialized) {
            val mode = effectiveResizeMode(newConfig)
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = mode
            zoomController.syncAspectRatio(attachedPlayer?.videoSize)
            playerView.post {
                playerView.resizeMode = effectiveResizeMode()
                zoomController.syncAspectRatio(attachedPlayer?.videoSize)
                zoomController.reclamp()
                updateDurationDisplay()
            }
        }
        if (!isInPictureInPictureMode) {
            setupImmersiveMode()
        }
    }

    private fun setupImmersiveMode() {
        val targetView = if (::playerView.isInitialized) playerView else window.decorView
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, targetView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isInPictureInPictureMode && ::playerView.isInitialized) {
            setupImmersiveMode()
            val activePlayer = attachedPlayer ?: resolveActivePlayer()
            if (needsSurfaceRebind || (activePlayer != null && playerView.player !== activePlayer)) {
                playerView.removeCallbacks(surfaceRefreshRunnable)
                playerView.postDelayed(surfaceRefreshRunnable, 40L)
            } else if (activePlayer?.playbackState == Player.STATE_READY &&
                activePlayer.isPlaying &&
                (needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView())
            ) {
                schedulePostPlayFrameCheck()
            }
        } else if (hasFocus && !isInPictureInPictureMode) {
            setupImmersiveMode()
        }
    }

    private fun cycleResizeMode() {
        if (!canUseZoomOrFill()) {
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            showUnifiedFeedback(
                iconRes = R.drawable.ic_aspect_ratio,
                text = "Zoom & Fill available in landscape",
                progress = null,
                timeoutMs = 1500L
            )
            return
        }
        val next = when (effectiveResizeMode()) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        setVideoResizeMode(next)
    }

    private fun setVideoResizeMode(mode: Int) {
        if (mode != AspectRatioFrameLayout.RESIZE_MODE_FIT && !canUseZoomOrFill()) {
            zoomController.reset()
            hideZoomPillImmediately()
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            showUnifiedFeedback(
                iconRes = R.drawable.ic_aspect_ratio,
                text = "Zoom & Fill available in landscape",
                progress = null,
                timeoutMs = 1500L
            )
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
        zoomController.syncAspectRatio(attachedPlayer?.videoSize)
        val label = when (mode) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> R.string.resize_zoom
            AspectRatioFrameLayout.RESIZE_MODE_FILL -> R.string.resize_fill
            else -> R.string.resize_fit
        }
        showUnifiedFeedback(
            iconRes = R.drawable.ic_aspect_ratio,
            text = getString(label),
            progress = null,
            timeoutMs = 1500L
        )
        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun setLocked(locked: Boolean) {
        this.locked = locked
        playerView.useController = !locked
        uiState = uiState.copy(isLocked = locked, controlsVisible = controllerVisible && !locked)
        playerView.findViewById<ImageButton>(R.id.video_lock)?.setImageResource(
            if (locked) R.drawable.ic_lock else R.drawable.ic_unlock
        )
        if (locked) {
            playerView.hideController()
            hideScrubPreview()
        } else {
            playerView.showController()
        }
        refreshChapterBarVisibility()
        showUnifiedFeedback(
            iconRes = if (locked) R.drawable.ic_lock else R.drawable.ic_unlock,
            text = getString(if (locked) R.string.lock_controls else R.string.unlock_controls),
            progress = null,
            timeoutMs = 1500L
        )
        updatePipParams()
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, R.string.picture_in_picture, Toast.LENGTH_SHORT).show()
            return
        }
        enterPipInternal()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun enterPipInternal() {
        val params = buildPipParams() ?: return
        runCatching { enterPictureInPictureMode(params) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(): PictureInPictureParams? {
        if (isFinishing) return null
        val size = attachedPlayer?.videoSize
        val width = size?.width?.takeIf { it > 0 } ?: 16
        val height = size?.height?.takeIf { it > 0 } ?: 9
        var ratio = Rational(width, height)
        if (ratio.toFloat() > 2.39f) ratio = Rational(239, 100)
        if (ratio.toFloat() < 0.4184f) ratio = Rational(4184, 10000)

        val builder = PictureInPictureParams.Builder().setAspectRatio(ratio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(canEnterPip())
        }
        return builder.build()
    }

    private fun canEnterPip(): Boolean =
        attachedPlayer?.isPlaying == true && !locked && !isFinishing

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || isFinishing) return
        runCatching { setPictureInPictureParams(buildPipParams() ?: return) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            canEnterPip()
        ) {
            enterPipInternal()
        } else if (backgroundPlayEnabled && !isInPictureInPictureMode) {
            // Promote background video notification before leaving foreground so Android 12+ allows FGS start.
            PlaybackController.setVideoPlayerForeground(
                inForeground = false,
                backgroundPlayEnabled = true
            )
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!::playerView.isInitialized) return
        if (isInPictureInPictureMode) {
            cancelAllSurfaceWatchdogs()
            zoomController.reset()
            uiHandler.removeCallbacks(hideZoomPillRunnable)
            uiState = uiState.copy(
                levelVisible = false,
                speedBoostVisible = false,
                seekPreviewText = null,
                zoomPillVisible = false,
                resumeBannerText = null,
            )
            hideScrubPreview()
            playerView.hideController()
            playerView.useController = false
        } else {
            // Re-enable controller and keep child bars visible inside PlayerControlView.
            playerView.useController = !locked
            ensureControllerBarsVisibleInsideRoot()
            setupImmersiveMode()

            val activePlayer = attachedPlayer ?: resolveActivePlayer()
            val surfaceAlreadyLive = !wasStoppedSinceLastSurfaceBind &&
                activePlayer != null &&
                playerView.player === activePlayer

            if (surfaceAlreadyLive) {
                // Video was already rendering live in PiP — DO NOT detach/reattach playerView.player
                // mid-resize (doing player = null; player = player stalls Android 9 MediaCodec & hides bars).
                needsSurfaceRebind = false
                playerView.onResume()
                playerView.resizeMode = effectiveResizeMode()
                zoomController.syncAspectRatio(activePlayer.videoSize)
                playerView.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
                playerView.requestLayout()
                playerView.postDelayed({
                    if (!::playerView.isInitialized || this.isInPictureInPictureMode) return@postDelayed
                    ensureControllerBarsVisibleInsideRoot()
                    playerView.resizeMode = effectiveResizeMode()
                    zoomController.syncAspectRatio(attachedPlayer?.videoSize)
                    zoomController.reclamp()
                    updateDurationDisplay()
                    renderState(PlaybackController.state.value)
                    if (!locked) {
                        playerView.showController()
                    }
                    if (attachedPlayer?.isPlaying == false &&
                        attachedPlayer?.playbackState == Player.STATE_READY
                    ) {
                        schedulePausedFrameNudge()
                    }
                }, PIP_EXIT_LAYOUT_SETTLE_MS)
            } else {
                // Activity was stopped/detached while in PiP — bind once cleanly after resize settles.
                needsSurfaceRebind = true
                needsPostStopFrameCheck = true
                renderedFrameOnCurrentSurface = false
                pipelineRecoveryCountForCycle = 0
                pipelineRecoveryInFlight = false
                playerView.removeCallbacks(surfaceRefreshRunnable)
                playerView.postDelayed({
                    if (!::playerView.isInitialized || this.isInPictureInPictureMode) return@postDelayed
                    refreshVideoSurfaceAfterResume(forceRebind = false)
                    ensureControllerBarsVisibleInsideRoot()
                    if (!locked) {
                        playerView.showController()
                    }
                }, PIP_EXIT_LAYOUT_SETTLE_MS)
            }
        }
    }

    // --- Tap-and-Hold 2X Speed Boost ---
    private fun startSpeedBoost() {
        val player = attachedPlayer ?: return
        isSpeedBoostActive = true
        uiState = uiState.copy(levelVisible = false)
        originalPlaybackSpeed = player.playbackParameters.speed.takeIf { it > 0f } ?: 1.0f

        currentBoostIndex = 4 // Default to 2.0x
        speedBoostStartIndex = 4
        val speed = boostSpeeds[currentBoostIndex]
        player.playbackParameters = PlaybackParameters(speed, 1.0f)

        uiState = uiState.copy(
            speedBoostVisible = true,
            showBoostTicks = true,
            currentBoostIndex = currentBoostIndex,
            speedBoostLabel = formatCompactBoostSpeed(speed)
        )

        uiHandler.removeCallbacks(collapseSpeedBarRunnable)
        uiHandler.postDelayed(collapseSpeedBarRunnable, 1500) // Collapses in 1.5s per user request

        runCatching {
            playerView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun updateSpeedBoostUI(speed: Float) {
        uiState = uiState.copy(
            speedBoostVisible = true,
            currentBoostIndex = currentBoostIndex,
            speedBoostLabel = formatCompactBoostSpeed(speed)
        )
    }

    // --- Unified Top-Center Feedback Pill (Volume, Brightness, Seek, Double-tap, etc.) ---
    private fun showUnifiedFeedback(
        iconRes: Int?,
        text: String,
        progress: Int? = null,
        maxProgress: Int = 100,
        timeoutMs: Long = 1500L
    ) {
        if (isSpeedBoostActive) return
        uiState = uiState.copy(
            levelVisible = true,
            levelIconRes = iconRes,
            levelText = text,
            levelProgress = progress,
            levelMaxProgress = maxProgress
        )

        uiHandler.removeCallbacks(hideLevelIndicatorRunnable)
        uiHandler.postDelayed(hideLevelIndicatorRunnable, timeoutMs)
    }

    // --- Volume & Brightness Indicator Bar at top-center ---
    private fun showLevelIndicator(isVolume: Boolean, level: Int, maxLevel: Int) {
        val safeMax = maxLevel.coerceAtLeast(1)
        val percent = ((level.toFloat() / safeMax) * 100f).roundToInt().coerceIn(0, 100)
        if (isVolume) {
            val clampedLevel = level.coerceIn(0, safeMax)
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
                maxProgress = safeMax,
                timeoutMs = 1500L
            )
        } else {
            showBrightnessFeedback(percent)
        }
    }

    private fun showBrightnessFeedback(percent: Int) {
        if (isSpeedBoostActive) return
        val iconRes = when {
            percent <= 25 -> R.drawable.ic_brightness_low
            percent <= 50 -> R.drawable.ic_brightness_half
            percent <= 75 -> R.drawable.ic_brightness_high
            else -> R.drawable.ic_brightness_full
        }
        showUnifiedFeedback(
            iconRes = iconRes,
            text = "$percent%",
            progress = percent,
            maxProgress = 100,
            timeoutMs = 1500L
        )
    }

    private fun endSpeedBoost(withHaptic: Boolean = false) {
        if (!isSpeedBoostActive) return
        isSpeedBoostActive = false
        uiHandler.removeCallbacks(collapseSpeedBarRunnable)
        attachedPlayer?.playbackParameters = PlaybackParameters(originalPlaybackSpeed, 1.0f)
        uiState = uiState.copy(speedBoostVisible = false)
        if (withHaptic) {
            runCatching {
                playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
    }

    private fun cancelActiveSingleFingerGesture() {
        val prevMode = gestureMode
        gestureMode = GestureMode.NONE
        doubleTapPending = false
        lastTapUpTime = 0L
        uiHandler.removeCallbacks(speedBoostRunnable)
        if (isSpeedBoostActive) {
            endSpeedBoost(withHaptic = false)
        }
        when (prevMode) {
            GestureMode.SEEK -> {
                uiState = uiState.copy(seekPreviewText = null)
            }
            GestureMode.PAN -> Unit
            GestureMode.BRIGHTNESS -> {
                setScreenBrightness(gestureStartRawBrightness)
                uiHandler.removeCallbacks(hideLevelIndicatorRunnable)
                uiState = uiState.copy(levelVisible = false)
            }
            GestureMode.VOLUME -> {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, gestureStartVolume, 0)
                uiHandler.removeCallbacks(hideLevelIndicatorRunnable)
                uiState = uiState.copy(levelVisible = false)
            }
            GestureMode.NONE -> {
                if (uiState.seekPreviewText != null) {
                    uiState = uiState.copy(seekPreviewText = null)
                }
            }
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
        if (locked) return true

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
                uiHandler.removeCallbacks(speedBoostRunnable)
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
                    uiHandler.removeCallbacks(speedBoostRunnable)
                    return true
                }
                gestureMode = GestureMode.NONE
                gestureStartPosition = attachedPlayer?.currentPosition ?: 0L
                gestureStartRawBrightness = window.attributes.screenBrightness
                val currentBrightness = gestureStartRawBrightness
                    .takeIf { it >= 0f } ?: 0.5f
                gestureStartBrightnessPercent = currentBrightness * 100f

                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                gestureStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                gestureStartVolumePercent = (gestureStartVolume.toFloat() / maxVolume) * 100f

                // Schedule speed boost if tap and hold on the right side (when not zoomed)
                if (!zoomController.isZoomed && downX >= playerView.width * 0.40f) {
                    uiHandler.removeCallbacks(speedBoostRunnable)
                    uiHandler.postDelayed(speedBoostRunnable, 400)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (doubleTapPending) return true

                val dx = event.x - downX
                val dy = event.y - downY

                // If speed boost active: slide horizontally to change speed
                if (isSpeedBoostActive) {
                    val deltaX = event.x - speedBoostStartX
                    val stepPx = 45f * resources.displayMetrics.density
                    val stepOffset = (deltaX / stepPx).toInt()
                    val targetIndex = (speedBoostStartIndex + stepOffset).coerceIn(0, boostSpeeds.lastIndex)
                    if (targetIndex != currentBoostIndex) {
                        currentBoostIndex = targetIndex
                        val newSpeed = boostSpeeds[currentBoostIndex]
                        attachedPlayer?.playbackParameters = PlaybackParameters(newSpeed, 1.0f)
                        updateSpeedBoostUI(newSpeed)

                        uiState = uiState.copy(showBoostTicks = true)
                        uiHandler.removeCallbacks(collapseSpeedBarRunnable)
                        uiHandler.postDelayed(collapseSpeedBarRunnable, 1500)

                        runCatching {
                            playerView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                    }
                    return true
                }

                // If moving beyond slop: cancel speed boost long-press timer
                if (max(abs(dx), abs(dy)) > touchSlop) {
                    uiHandler.removeCallbacks(speedBoostRunnable)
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
                        setScreenBrightness(targetPercent / 100f)
                        showLevelIndicator(
                            isVolume = false,
                            level = targetPercent,
                            maxLevel = 100
                        )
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
                        showLevelIndicator(
                            isVolume = true,
                            level = streamVal,
                            maxLevel = maxVolume
                        )
                        return true
                    }

                    GestureMode.NONE -> return false
                }
            }

            MotionEvent.ACTION_UP -> {
                uiHandler.removeCallbacks(speedBoostRunnable)

                // If releasing speed boost: restore speed and hide bar
                if (isSpeedBoostActive) {
                    endSpeedBoost(withHaptic = true)
                    return true
                }

                val handled = doubleTapPending || gestureMode != GestureMode.NONE
                if (doubleTapPending) {
                    handleDoubleTap(event.x)
                    doubleTapPending = false
                } else if (gestureMode == GestureMode.SEEK) {
                    val prevPos = currentPlaybackPositionMs()
                    markSponsorSegmentReentered(pendingSeekMs, prevPos)
                    attachedPlayer?.seekTo(pendingSeekMs)
                    updateDurationDisplay()
                    scheduleHideHints()
                } else if (gestureMode == GestureMode.BRIGHTNESS) {
                    persistCurrentBrightness()
                    scheduleHideHints()
                } else if (gestureMode != GestureMode.NONE) {
                    scheduleHideHints()
                }
                gestureMode = GestureMode.NONE
                lastTapUpTime = SystemClock.uptimeMillis()
                lastTapX = event.x
                return handled
            }

            MotionEvent.ACTION_CANCEL -> {
                uiHandler.removeCallbacks(speedBoostRunnable)
                if (isSpeedBoostActive) {
                    endSpeedBoost(withHaptic = false)
                }
                multiTouchSession = false
                isScaling = false
                ignoreGestureFromEdge = false
                edgeSwipeMoved = false
                doubleTapPending = false
                gestureMode = GestureMode.NONE
                scheduleHideHints()
                return false
            }
        }
        return false
    }

    private fun handleDoubleTap(x: Float) {
        val player = attachedPlayer ?: return
        val width = playerView.width.coerceAtLeast(1)
        val duration = currentDuration().coerceAtLeast(1L)
        when {
            x < width * 0.35f -> {
                val prevPos = player.currentPosition
                val newPos = (prevPos - SEEK_STEP_MS).coerceAtLeast(0L)
                markSponsorSegmentReentered(newPos, prevPos)
                player.seekTo(newPos)
                val progressPercent = ((newPos.toFloat() / duration) * 100).roundToInt().coerceIn(0, 100)
                showUnifiedFeedback(
                    iconRes = R.drawable.ic_lyrics_rewind,
                    text = "-10s",
                    progress = progressPercent,
                    timeoutMs = 1500L
                )
                HapticUtil.performStepTick(this, playerView)
            }
            x > width * 0.65f -> {
                val prevPos = player.currentPosition
                val newPos = (prevPos + SEEK_STEP_MS).coerceAtMost(duration)
                updateSponsorSkipPill(newPos)
                player.seekTo(newPos)
                val progressPercent = ((newPos.toFloat() / duration) * 100).roundToInt().coerceIn(0, 100)
                showUnifiedFeedback(
                    iconRes = R.drawable.ic_lyrics_forward,
                    text = "+10s",
                    progress = progressPercent,
                    timeoutMs = 1500L
                )
                HapticUtil.performStepTick(this, playerView)
            }
            else -> {
                HapticUtil.performToggle(this, playerView)
                PlaybackController.togglePlayPause()
            }
        }
    }

    private fun showSeekPreview() {
        val duration = currentDuration().coerceAtLeast(1L)
        val progressPercent = ((pendingSeekMs.toFloat() / duration) * 100).roundToInt().coerceIn(0, 100)
        val iconRes = if (pendingSeekMs >= gestureStartPosition) R.drawable.ic_lyrics_forward else R.drawable.ic_lyrics_rewind
        showUnifiedFeedback(
            iconRes = iconRes,
            text = "${pendingSeekMs.toStringTimeStamp()} / ${duration.toStringTimeStamp()}",
            progress = progressPercent,
            timeoutMs = 1500L
        )
    }

    private fun scheduleHideHints() {
        uiHandler.removeCallbacks(hideHints)
        uiHandler.postDelayed(hideHints, 1500)
    }

    private fun setScreenBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    private fun restoreSavedBrightness() {
        val saved = prefs().getFloat(PREF_SAVED_BRIGHTNESS, -1f)
        if (saved in 0.01f..1.0f) {
            setScreenBrightness(saved)
        }
    }

    private fun persistCurrentBrightness() {
        val current = window.attributes.screenBrightness
        if (current in 0.01f..1.0f) {
            prefs().edit().putFloat(PREF_SAVED_BRIGHTNESS, current).apply()
        }
    }

    private fun currentDuration(): Long {
        val player = attachedPlayer
        val duration = player?.duration ?: 0L
        if (duration > 0L) return duration
        return PlaybackController.state.value.currentItem?.durationMs ?: 0L
    }

    override fun onStart() {
        super.onStart()
        PlaybackController.setVideoPlayerForeground(
            inForeground = true,
            backgroundPlayEnabled = backgroundPlayEnabled
        )
        val activePlayer = resolveActivePlayer()
        if (activePlayer != null) {
            // Defer surface binding to onResume()/window focus when returning from background/
            // notification/screen-off so TextureView binds once the window is resumed and unlocked.
            attachPlayer(activePlayer, bindSurfaceNow = !needsSurfaceRebind && canBindSurfaceNow())
        }
        uiHandler.removeCallbacks(sponsorSkipRunnable)
        uiHandler.postDelayed(sponsorSkipRunnable, SPONSOR_CHECK_INTERVAL_MS)
    }

    override fun onResume() {
        super.onResume()
        if (!canBindSurfaceNow()) {
            // Behind Keyguard PIN lockscreen on wake: defer surface bind until unlocked/focused.
            needsSurfaceRebind = true
        } else if (attachedPlayer == null || needsSurfaceRebind || (::playerView.isInitialized && playerView.player !== attachedPlayer)) {
            // Only force an async detach+reattach if the surface stayed bound across a screen-off;
            // returning from onStop() already detached playerView.player = null so a single bind suffices.
            val forceAsyncRebind = needsSurfaceRebind &&
                ::playerView.isInitialized &&
                attachedPlayer != null &&
                playerView.player === attachedPlayer
            refreshVideoSurfaceAfterResume(forceRebind = forceAsyncRebind)
        } else if (attachedPlayer?.playbackState == Player.STATE_READY &&
            attachedPlayer?.isPlaying == true &&
            (needsPostStopFrameCheck || !hasRenderedNewFrameOnTextureView())
        ) {
            schedulePostPlayFrameCheck()
        }
        if (!isInPictureInPictureMode) {
            restoreSavedBrightness()
            setupImmersiveMode()
        }
    }

    override fun onPause() {
        if (gestureMode == GestureMode.BRIGHTNESS) {
            persistCurrentBrightness()
        }
        PlaybackController.saveProgressNow()
        if (::playerView.isInitialized && !isInPictureInPictureMode) {
            cancelAllSurfaceWatchdogs()
            playerView.onPause()
        }
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        needsSurfaceRebind = true
        wasStoppedSinceLastSurfaceBind = true
        needsPostStopFrameCheck = true
        renderedFrameOnCurrentSurface = false
        pipelineRecoveryCountForCycle = 0
        pipelineRecoveryInFlight = false
        PlaybackController.saveProgressNow()
        if (!backgroundPlayEnabled && !isInPictureInPictureMode && !isChangingConfigurations) {
            attachedPlayer?.pause()
        }
        if (!isChangingConfigurations) {
            PlaybackController.setVideoPlayerForeground(
                inForeground = isInPictureInPictureMode,
                backgroundPlayEnabled = backgroundPlayEnabled
            )
        }
        uiHandler.removeCallbacks(sponsorSkipRunnable)
        releasePlaybackAfterPreview()
        hideScrubPreview()
        attachedPlayer?.removeListener(playerListener)
        if (::playerView.isInitialized) {
            cancelAllSurfaceWatchdogs()
            playerView.onPause()
            playerView.player = null
        }
        attachedPlayer = null
    }

    override fun onDestroy() {
        super.onDestroy()
        PlaybackController.clearVideoSurfaceRecoveryHandler(surfaceRecoveryHandler)
        runCatching { unregisterReceiver(screenOffReceiver) }
        PlaybackController.saveProgressNow()
        uiHandler.removeCallbacks(sponsorSkipRunnable)
        cancelAllSurfaceWatchdogs()
        if (::scrubFrameLoader.isInitialized) {
            scrubFrameLoader.release()
        }
        if (!exitedViaHandleExit &&
            !backgroundPlayEnabled &&
            !isInPictureInPictureMode &&
            !isChangingConfigurations &&
            PlaybackController.currentSessionEpoch() == ownedSessionEpoch
        ) {
            PlaybackController.stopVideoAndResetPipeline()
        }
        uiHandler.removeCallbacksAndMessages(null)
    }

    companion object {
        const val EXTRA_FROM_NOTIFICATION = "com.deniscerri.ytdl.EXTRA_FROM_NOTIFICATION"
        private const val SEEK_WINDOW_MS = 60_000L
        private const val SEEK_STEP_MS = 10_000L
        private const val DOUBLE_TAP_TIMEOUT_MS = 300L
        private const val ASYNC_REATTACH_GAP_MS = 60L
        private const val PAUSED_NUDGE_DELAY_MS = 120L
        private const val PAUSED_RECOVER_DELAY_MS = 320L
        private const val FRAME_ADVANCE_CHECK_DELAY_MS = 550L
        private const val FRAME_ADVANCE_WAIT_DELAY_MS = 450L
        private const val FRAME_ADVANCE_MIN_POS_DELTA_MS = 250L
        private const val PIP_EXIT_LAYOUT_SETTLE_MS = 80L
        private const val MAX_PIPELINE_RECOVERIES = 1
        private const val MAX_FRAME_CHECK_WAIT_TICKS = 2
        /** Off = MX Player-style live video scrubbing, on = floating mini preview card. */
        private const val PREF_SCRUB_PREVIEW_MINI = "scrub_preview_mini"
        private const val PREF_SHOW_REMAINING_TIME = "video_show_remaining_time"
        private const val PREF_SAVED_BRIGHTNESS = "video_player_saved_brightness"
        private const val PREF_RESUME_BANNER_DURATION_SEC = "resume_banner_duration_sec"
        private const val DEFAULT_RESUME_BANNER_DURATION_SEC = 5L
        private const val ZOOM_PILL_TIMEOUT_MS = 1_800L
        /** Throttle interval for live ExoPlayer.seekTo() during full-screen scrubbing. */
        private const val LIVE_SEEK_THROTTLE_MS = 95L
        /** Leave a tail so the segment's last frame is not swallowed by the seek. */
        private const val SPONSOR_SKIP_TAIL_MS = 350L
        /** Debounce so a slow seek cannot retrigger inside the same segment. */
        private const val SPONSOR_SKIP_GUARD_MS = 1_200L
        private const val SPONSOR_CHECK_INTERVAL_MS = 250L
        private const val SPONSOR_UNDO_TIMEOUT_MS = 3_000L
        private const val HIGHLIGHT_AUTO_FADE_MS = 10_000L
    }

    private enum class GestureMode {
        NONE, SEEK, BRIGHTNESS, VOLUME, PAN
    }
}
