package com.deniscerri.ytdl.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.PlaybackQueueState
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackSource
import com.deniscerri.ytdl.playback.model.PlaybackSubtitle
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.ui.play.VideoPlayerOverlays
import com.deniscerri.ytdl.playback.resolve.PlaybackStreamResolver
import com.deniscerri.ytdl.playback.resolve.ResolvedStream
import com.deniscerri.ytdl.playback.resolve.ResolveOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

internal object PlaybackQueueRemovalHelper {
    data class QueueRemovalPlan(
        val remaining: List<PlaybackItem>,
        val removedIds: Set<String>,
        val removedCurrent: Boolean,
        val newCurrentIndex: Int,
    )

    fun buildNormalizedRemovalPaths(pathsOrUris: Set<String>): Set<String> {
        if (pathsOrUris.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>(pathsOrUris.size * 2)
        for (raw in pathsOrUris) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            out.add(trimmed)
            if (trimmed.startsWith("file://")) {
                val stripped = trimmed.removePrefix("file://")
                if (stripped.isNotEmpty()) out.add(stripped)
                runCatching { android.net.Uri.parse(trimmed).path }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { out.add(it) }
            } else if (!trimmed.contains("://")) {
                out.add("file://$trimmed")
                runCatching { android.net.Uri.fromFile(java.io.File(trimmed)).toString() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { out.add(it) }
            }
        }
        return out
    }

    fun matchesRemovedTarget(
        mediaId: String,
        localUri: String?,
        extraFilePath: String?,
        mediaIds: Set<String>,
        normalizedPaths: Set<String>,
    ): Boolean {
        if (mediaId in mediaIds) return true
        if (normalizedPaths.isEmpty()) return false
        val uri = localUri?.trim()
        if (!uri.isNullOrEmpty()) {
            if (uri in normalizedPaths) return true
            if (uri.startsWith("file://") && uri.removePrefix("file://") in normalizedPaths) return true
        }
        val extra = extraFilePath?.trim()
        if (!extra.isNullOrEmpty() && extra in normalizedPaths) return true
        return false
    }

    fun computeQueueRemoval(
        queue: List<PlaybackItem>,
        currentIndex: Int,
        mediaIds: Set<String>,
        pathsOrUris: Set<String>,
    ): QueueRemovalPlan {
        if (queue.isEmpty() || (mediaIds.isEmpty() && pathsOrUris.isEmpty())) {
            return QueueRemovalPlan(queue, emptySet(), removedCurrent = false, newCurrentIndex = currentIndex)
        }
        val normalizedPaths = buildNormalizedRemovalPaths(pathsOrUris)
        val remaining = ArrayList<PlaybackItem>(queue.size)
        val removedIds = LinkedHashSet<String>()
        var removedCurrent = false
        var removedBeforeCurrent = 0

        queue.forEachIndexed { idx, item ->
            val extraPath = item.extras["filePath"]
            val matched = matchesRemovedTarget(item.mediaId, item.localUri, extraPath, mediaIds, normalizedPaths)
            if (matched) {
                removedIds.add(item.mediaId)
                if (idx == currentIndex) {
                    removedCurrent = true
                } else if (idx < currentIndex) {
                    removedBeforeCurrent++
                }
            } else {
                remaining.add(item)
            }
        }

        val newIdx = when {
            remaining.isEmpty() -> -1
            currentIndex < 0 -> -1
            else -> (currentIndex - removedBeforeCurrent).coerceIn(remaining.indices)
        }
        return QueueRemovalPlan(
            remaining = remaining,
            removedIds = removedIds,
            removedCurrent = removedCurrent,
            newCurrentIndex = newIdx,
        )
    }
}

/**
 * App-wide playback façade over a [MediaController].
 *
 * The app queue is the source of truth. Only resolved items are ever handed to the player, so a
 * YouTube item is never placed in the playlist as a web page URL. The next item is resolved
 * proactively and appended, which keeps the notification/Bluetooth "next" action working without
 * pre-resolving an entire queue.
 */
object PlaybackController {
    private const val TAG = "PlaybackController"
    private const val TICK_MS = 500L
    private const val PERSIST_INTERVAL_MS = 15_000L

    data class UiState(
        val queue: List<PlaybackItem> = emptyList(),
        val currentIndex: Int = -1,
        val connected: Boolean = false,
        val playing: Boolean = false,
        val buffering: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val bufferedMs: Long = 0L,
        val repeatMode: Int = Player.REPEAT_MODE_OFF,
        val shuffle: Boolean = false,
        val chapters: List<com.deniscerri.ytdl.playback.model.PlaybackChapter> = emptyList(),
        val subtitles: List<com.deniscerri.ytdl.playback.model.PlaybackSubtitle> = emptyList(),
        val audioTracks: List<com.deniscerri.ytdl.playback.model.PlaybackAudioTrack> = emptyList(),
        val activeAudioTrackId: String? = null,
        val playbackSpeed: Float = 1f,
        val error: String? = null
    ) {
        val currentItem: PlaybackItem? get() = queue.getOrNull(currentIndex)
        val hasNext: Boolean get() = queue.isNotEmpty() && (shuffle || currentIndex < queue.lastIndex)
        val hasPrevious: Boolean get() = queue.isNotEmpty() && (shuffle || currentIndex > 0)
    }

    data class VideoResumeEvent(
        val mediaId: String,
        val positionMs: Long,
        val seq: Long,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _videoResumeEvent = MutableStateFlow<VideoResumeEvent?>(null)
    val videoResumeEvent: StateFlow<VideoResumeEvent?> = _videoResumeEvent.asStateFlow()
    private var videoResumeSeq = 0L

    fun clearVideoResumeEvent() {
        _videoResumeEvent.value = null
    }

    /** Immediately saves the active track's playback position to `playback_history`. */
    fun saveProgressNow(overridePositionMs: Long? = null) {
        persistProgress(overridePositionMs)
    }

    private val _audioSessionId = MutableStateFlow(androidx.media3.common.C.AUDIO_SESSION_ID_UNSET)
    val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

    fun publishAudioSessionId(sessionId: Int) {
        _audioSessionId.value = sessionId
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var resolver: PlaybackStreamResolver? = null
    private var initialized = false
    private var restoring = false
    @Volatile
    private var sessionEpoch = 0L
    @Volatile
    private var videoPlayerInForeground = false
    @Volatile
    private var videoBackgroundPlayEnabled = false

    fun currentSessionEpoch(): Long = sessionEpoch

    fun isVideoBackgroundPlayEnabled(): Boolean = videoBackgroundPlayEnabled

    /**
     * Video playback only shows a media notification once the user turns Background Play ON
     * AND leaves the foreground video player screen.
     */
    fun shouldShowVideoNotification(): Boolean =
        videoBackgroundPlayEnabled && !videoPlayerInForeground

    fun setVideoPlayerForeground(inForeground: Boolean, backgroundPlayEnabled: Boolean) {
        val changed = videoPlayerInForeground != inForeground ||
            videoBackgroundPlayEnabled != backgroundPlayEnabled
        videoPlayerInForeground = inForeground
        videoBackgroundPlayEnabled = backgroundPlayEnabled
        if (changed) {
            syncVideoNotificationWithService()
        }
    }

    private fun syncVideoNotificationWithService() {
        val mediaController = controller ?: return
        if (!mediaController.isConnected) return
        runCatching {
            mediaController.sendCustomCommand(
                SessionCommand(PlaybackService.ACTION_SYNC_VIDEO_NOTIFICATION, Bundle.EMPTY),
                Bundle.EMPTY
            )
        }
    }

    private var restoreJob: Job? = null
    private var nextResolveJob: Job? = null
    private var currentResolveJob: Job? = null
    private var lastPersistAt = 0L
    private var pendingStart: PendingStart? = null
    private var retriedMediaId: String? = null
    private var surfaceRecoveredMediaId: String? = null
    private var videoSurfaceRecoveryHandler: ((mediaId: String?) -> Boolean)? = null
    private var lastResolveError: String? = null

    fun setVideoSurfaceRecoveryHandler(handler: ((mediaId: String?) -> Boolean)?) {
        videoSurfaceRecoveryHandler = handler
    }

    fun clearVideoSurfaceRecoveryHandler(handler: (mediaId: String?) -> Boolean) {
        if (videoSurfaceRecoveryHandler === handler) {
            videoSurfaceRecoveryHandler = null
        }
    }
    private var cachedExtrasMediaId: String? = null
    private var cachedChapters: List<com.deniscerri.ytdl.playback.model.PlaybackChapter> = emptyList()
    private var cachedSubtitles: List<com.deniscerri.ytdl.playback.model.PlaybackSubtitle> = emptyList()
    private var cachedAudioTracks: List<com.deniscerri.ytdl.playback.model.PlaybackAudioTrack> = emptyList()
    private var cachedActiveAudioTrackId: String? = null

    private data class PendingStart(
        val index: Int,
        val autoPlay: Boolean,
        val positionMs: Long
    )

    private fun isIncognitoActive(): Boolean {
        val ctx = appContext ?: return false
        return PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("incognito", false)
    }

    /**
     * Clears any remote streaming queue/cache that played during an Incognito session when
     * leaving Incognito mode so zero remote traces linger in memory.
     */
    fun clearForIncognitoExit() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { clearForIncognitoExit() }
            return
        }
        val hasRemote = _state.value.queue.any { PlaybackStreamResolver.isNetworkItem(it) }
        if (hasRemote) {
            stop(dismissed = true)
        } else {
            resolvedItems.clear()
        }
    }

    private val resolvedItems = mutableMapOf<String, CachedMediaItem>()
    private val playerMediaIds = mutableListOf<String>()

    private data class CachedMediaItem(val item: MediaItem, val expiresAtMs: Long?)

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = controller ?: return
            if (mediaItem == null) return
            val index = _state.value.queue.indexOfFirst { it.mediaId == mediaItem.mediaId }
            if (index >= 0 && index != _state.value.currentIndex) {
                retriedMediaId = null
                surfaceRecoveredMediaId = null
                cachedExtrasMediaId = null
                _state.update { it.copy(currentIndex = index, positionMs = 0L, error = null) }
                onTrackChanged(index, player.currentPosition)
            }
            preResolveNext()
            publishPlayerState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishPlayerState()
            if (!isPlaying) persistProgress()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            publishPlayerState()
            if (playbackState == Player.STATE_ENDED) {
                val state = _state.value
                val atEnd = state.currentIndex >= state.queue.lastIndex
                if (state.repeatMode == Player.REPEAT_MODE_ALL || !atEnd) {
                    nextOrWrap()
                } else {
                    persistProgress()
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Log.w(TAG, "Playback error for ${_state.value.currentItem?.mediaId}", error)
            // A failed dav1d renderer is recovered inside PlaybackService (player is rebuilt
            // without extensions and playback resumes). Don't surface it or retry from here —
            // that would race the service's rebuild.
            val isDav1dRendererError = (
                    error is androidx.media3.exoplayer.ExoPlaybackException &&
                            error.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER &&
                            error.rendererName?.contains("dav1d", ignoreCase = true) == true
                    ) || error.message?.contains("dav1d", ignoreCase = true) == true
            if (isDav1dRendererError) return

            // Switching from software dav1d AV1 (ANativeWindow_lock / NATIVE_WINDOW_API_CPU)
            // to hardware MediaCodecVideoRenderer on the same TextureView SurfaceTexture fails
            // on Android 9 with a renderer error. Let the foreground VideoPlayerActivity allocate
            // a clean TextureView once before surfacing any error to the user.
            val currentMediaId = _state.value.currentItem?.mediaId
            if (com.deniscerri.ytdl.util.VideoPlayerUtil.isMediaCodecVideoRendererError(error) &&
                currentMediaId != null &&
                surfaceRecoveredMediaId != currentMediaId
            ) {
                val recoveryHandler = videoSurfaceRecoveryHandler
                if (recoveryHandler != null && recoveryHandler.invoke(currentMediaId)) {
                    surfaceRecoveredMediaId = currentMediaId
                    _state.update { it.copy(error = null, buffering = true) }
                    return
                }
            }

            _state.update {
                it.copy(
                    error = com.deniscerri.ytdl.util.VideoPlayerUtil.formatPlaybackErrorMessage(error),
                    buffering = false
                )
            }
            retryCurrentOnce()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _state.update { it.copy(repeatMode = repeatMode) }
            persistStateSoon()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _state.update { it.copy(shuffle = shuffleModeEnabled) }
            persistStateSoon()
        }
    }

    /**
     * Note: this media3 version cannot register a [MediaController.Listener] through
     * [MediaController.addListener] (it only accepts [Player.Listener]). Disconnect is instead
     * detected by the staleness check in [ensureConnected] and the ticker's liveness probe,
     * both of which consult [MediaController.isConnected].
     */

    private val ticker = object : Runnable {
        override fun run() {
            // Liveness check: if the service died (notification swipe-away), drop `connected`
            // so the UI and ensureConnected() know the stale controller is unusable.
            val current = controller
            if (_state.value.connected && current != null && !current.isConnected) {
                Log.w(TAG, "MediaController no longer connected to PlaybackService")
                handler.removeCallbacks(this)
                _state.update {
                    it.copy(connected = false, playing = false, buffering = false)
                }
                return
            }
            val shouldPublish = current != null && (
                current.isPlaying ||
                    current.playbackState == Player.STATE_BUFFERING ||
                    _state.value.playing != current.isPlaying ||
                    _state.value.buffering != (current.playbackState == Player.STATE_BUFFERING)
                )
            if (shouldPublish) {
                publishPlayerState()
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        resolver = PlaybackStreamResolver(context.applicationContext)

        val token = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java)
        )
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener({
            try {
                val mediaController = future.get()
                controller = mediaController
                mediaController.addListener(playerListener)
                _state.update {
                    it.copy(
                        connected = true,
                        repeatMode = mediaController.repeatMode,
                        shuffle = mediaController.shuffleModeEnabled
                    )
                }
                publishPlayerState()
                handler.post(ticker)
                val pending = pendingStart
                if (pending != null) {
                    pendingStart = null
                    startAt(pending.index, pending.autoPlay, pending.positionMs)
                } else {
                    tryRestoreQueue()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not connect to PlaybackService", e)
                _state.update { it.copy(connected = false, error = e.message) }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        handler.removeCallbacks(ticker)
        restoreJob?.cancel()
        nextResolveJob?.cancel()
        currentResolveJob?.cancel()
        pendingStart = null
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        initialized = false
        _state.value = UiState()
    }

    /** Exposes the player to a PlayerView. Only call on the main thread. */
    fun player(): Player? = controller

    /**
     * Returns the in-process [androidx.media3.exoplayer.ExoPlayer] owned by [PlaybackService]
     * when alive, falling back to [MediaController]. Video surfaces must prefer the direct
     * ExoPlayer so Media3 uses `ExoPlayerImpl.setVideoTextureView` (which synchronously detaches
     * renderers and calls `ownedSurface.release()`) instead of `MediaControllerImplBase` (which
     * passes surfaces over async Binder IPC and leaks `Surface(SurfaceTexture)` across `onStop()`).
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun videoPlayer(): Player? = PlaybackService.activeExoPlayer.value ?: controller

    /**
     * Makes sure a live MediaController exists before any playback command. If the session
     * died (notification swipe-away, background kill) the stale controller silently swallows
     * every command — detect that and rebuild the connection. The persisted queue is restored
     * by [tryRestoreQueue] when the fresh connection completes.
     */
    private fun ensureConnected() {
        val current = controller
        if (initialized && (current == null || !current.isConnected)) {
            Log.w(TAG, "Dead MediaController detected — reconnecting")
            runCatching { current?.removeListener(playerListener) }
            controllerFuture?.let { future -> runCatching { MediaController.releaseFuture(future) } }
            controllerFuture = null
            controller = null
            initialized = false
            _state.update { it.copy(connected = false) }
        }
        if (!initialized && appContext != null) {
            init(appContext!!)
        }
    }

    /** Replaces the queue and starts at [startIndex]. Network items resolve asynchronously. */
    fun playNow(items: List<PlaybackItem>, startIndex: Int = 0, autoPlay: Boolean = true) {
        val safeItems = items.filterNot { it.isVault || it.localUri?.startsWith("vault://", ignoreCase = true) == true }
        if (safeItems.isEmpty()) return
        persistProgress()
        ensureConnected()
        nextResolveJob?.cancel()
        retriedMediaId = null
        surfaceRecoveredMediaId = null
        lastResolveError = null
        val index = startIndex.coerceIn(safeItems.indices)
        sessionEpoch++
        videoBackgroundPlayEnabled = false
        if (safeItems[index].type != com.deniscerri.ytdl.playback.model.PlaybackType.VIDEO) {
            videoPlayerInForeground = false
        }
        _state.update {
            it.copy(
                queue = safeItems,
                currentIndex = index,
                positionMs = 0L,
                durationMs = safeItems[index].durationMs ?: 0L,
                error = null
            )
        }
        resolvedItems.clear()
        persistQueueItems()
        startAt(index, autoPlay, resumePositionMs = 0L)
    }

    /** Starts a specific index of the current queue. */
    fun playAt(index: Int, autoPlay: Boolean = true) {
        ensureConnected()
        if (index !in _state.value.queue.indices) return
        sessionEpoch++
        retriedMediaId = null
        surfaceRecoveredMediaId = null
        lastResolveError = null
        startAt(index, autoPlay, resumePositionMs = 0L)
    }

    /** Continues the restored/current queue, or starts from the beginning. */
    fun resume(autoPlay: Boolean = true) {
        ensureConnected()
        sessionEpoch++
        val state = _state.value
        if (state.queue.isEmpty()) {
            // Nothing in memory (e.g. playback was stopped earlier): replay the persisted queue
            // and actually start it — the previous behavior only repopulated the state and left
            // the play tap a silent no-op.
            tryRestoreQueue(autoPlay = autoPlay)
            return
        }
        retriedMediaId = null
        val index = state.currentIndex.takeIf { it in state.queue.indices } ?: 0
        startAt(index, autoPlay, resumePositionMs = state.positionMs)
    }

    fun playNext(item: PlaybackItem) {
        if (item.isVault || item.localUri?.startsWith("vault://", ignoreCase = true) == true) return
        val state = _state.value
        val mutable = state.queue.toMutableList()
        val insertAt = if (state.currentIndex < 0) mutable.size
        else (state.currentIndex + 1).coerceAtMost(mutable.size)
        mutable.add(insertAt, item)
        _state.update { it.copy(queue = mutable) }
        persistQueueItems()
        if (insertAt == state.currentIndex + 1) {
            trimLookahead()
            preResolveNext()
        }
    }

    fun addToQueue(item: PlaybackItem) {
        if (item.isVault || item.localUri?.startsWith("vault://", ignoreCase = true) == true) return
        val mutable = _state.value.queue.toMutableList()
        if (mutable.isEmpty()) {
            playNow(listOf(item))
        } else {
            mutable.add(item)
            _state.update { it.copy(queue = mutable) }
            persistQueueItems()
        }
    }

    /**
     * Injects an external or imported subtitle into the currently playing media item dynamically.
     */
    fun addCustomSubtitle(subtitle: PlaybackSubtitle, autoSelect: Boolean = true) {
        val player = controller ?: return
        val currentItem = _state.value.currentItem ?: return

        val updatedSubtitles = _state.value.subtitles.filter { it.uri != subtitle.uri } + subtitle
        _state.update { it.copy(subtitles = updatedSubtitles) }

        val currentMediaItem = player.currentMediaItem ?: return
        val existingConfigs = currentMediaItem.localConfiguration?.subtitleConfigurations.orEmpty()
            .filter { it.id != subtitle.uri && it.uri.toString() != subtitle.uri }

        val newConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.uri))
            .setId(subtitle.uri)
            .setMimeType(subtitle.mimeType)
            .setLanguage(subtitle.language)
            .setLabel(subtitle.label)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()

        val updatedConfigs = existingConfigs + newConfig
        val currentPos = player.currentPosition
        val isPlaying = player.isPlaying

        val updatedMediaItem = currentMediaItem.buildUpon()
            .setSubtitleConfigurations(updatedConfigs)
            .build()

        resolvedItems[currentItem.mediaId]?.let { cached ->
            resolvedItems[currentItem.mediaId] = CachedMediaItem(updatedMediaItem, cached.expiresAtMs)
        }

        if (autoSelect) {
            val ctx = appContext
            if (ctx != null) {
                PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                    .putBoolean(VideoPlayerOverlays.PREF_SUB_ENABLED, true)
                    .putString(VideoPlayerOverlays.PREF_SUB_CUSTOM_URI, subtitle.uri)
                    .apply()
            }
        }

        player.setMediaItem(updatedMediaItem, currentPos)
        player.prepare()
        player.playWhenReady = isPlaying
    }

    fun removeFromQueue(index: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { removeFromQueue(index) }
            return
        }
        val state = _state.value
        if (index !in state.queue.indices) return
        if (index == state.currentIndex) {
            val removedItem = state.queue[index]
            val mutable = state.queue.toMutableList()
            mutable.removeAt(index)
            if (mutable.isEmpty()) {
                clearQueue()
                return
            }
            val nextIdx = index.coerceAtMost(mutable.lastIndex)
            val wasPlaying = controller?.isPlaying == true || state.playing
            val wasVideo = removedItem.type == com.deniscerri.ytdl.playback.model.PlaybackType.VIDEO
            if (wasPlaying && !wasVideo) {
                _state.update { it.copy(currentIndex = -1) }
                playNow(mutable, nextIdx)
            } else {
                stopActiveItemAndUpdateQueue(mutable, nextIdx, setOf(removedItem.mediaId))
            }
            return
        }
        val mutable = state.queue.toMutableList()
        val removed = mutable.removeAt(index)
        resolvedItems.remove(removed.mediaId)
        val newCurrent = if (index < state.currentIndex) state.currentIndex - 1 else state.currentIndex
        _state.update { it.copy(queue = mutable, currentIndex = newCurrent) }
        persistQueueItems()
        trimLookahead()
        preResolveNext()
    }

    private fun stopActiveItemAndUpdateQueue(
        remaining: List<PlaybackItem>,
        newCurrentIndex: Int,
        removedIds: Set<String>,
    ) {
        sessionEpoch++
        videoBackgroundPlayEnabled = false
        currentResolveJob?.cancel()
        nextResolveJob?.cancel()
        pendingStart = null
        retriedMediaId = null
        _videoResumeEvent.value = null
        controller?.stop()
        controller?.clearMediaItems()
        playerMediaIds.clear()
        removedIds.forEach { resolvedItems.remove(it) }
        _state.update {
            it.copy(
                queue = remaining,
                currentIndex = newCurrentIndex,
                playing = false,
                buffering = false,
                positionMs = 0L,
                durationMs = 0L,
                error = null,
            )
        }
        persistQueueItems()
        persistStateSnapshot(positionMs = 0L)
    }

    fun removeByMediaIdsOrPaths(mediaIds: Set<String>, pathsOrUris: Set<String>) {
        if (mediaIds.isEmpty() && pathsOrUris.isEmpty()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val idsCopy = mediaIds.toSet()
            val pathsCopy = pathsOrUris.toSet()
            handler.post { removeByMediaIdsOrPaths(idsCopy, pathsCopy) }
            return
        }
        val state = _state.value
        val currentQueue = state.queue
        if (currentQueue.isNotEmpty()) {
            val plan = PlaybackQueueRemovalHelper.computeQueueRemoval(currentQueue, state.currentIndex, mediaIds, pathsOrUris)
            if (plan.removedIds.isEmpty()) return
            if (plan.remaining.isEmpty()) {
                clearQueue()
                return
            }
            if (plan.removedCurrent) {
                // Never auto-start another video/track when the active file is deleted from disk.
                stopActiveItemAndUpdateQueue(plan.remaining, plan.newCurrentIndex, plan.removedIds)
            } else {
                plan.removedIds.forEach { resolvedItems.remove(it) }
                _state.update { it.copy(queue = plan.remaining, currentIndex = plan.newCurrentIndex) }
                persistQueueItems()
                trimLookahead()
                preResolveNext()
            }
            return
        }
        val ctx = appContext ?: return
        val normalizedPaths = PlaybackQueueRemovalHelper.buildNormalizedRemovalPaths(pathsOrUris)
        scope.launch(Dispatchers.IO) {
            val db = DBManager.getInstance(ctx)
            val savedItems = db.playbackQueueDao.getItems()
            val oldState = db.playbackQueueDao.getState()
            val oldIdx = oldState?.currentIndex ?: 0
            var removedCurrent = false
            var removedBeforeCurrent = 0
            val remaining = ArrayList<com.deniscerri.ytdl.database.models.PlaybackQueueItem>(savedItems.size)
            savedItems.forEachIndexed { idx, item ->
                val matched = PlaybackQueueRemovalHelper.matchesRemovedTarget(item.mediaId, item.localUri, null, mediaIds, normalizedPaths)
                if (matched) {
                    if (idx == oldIdx) removedCurrent = true
                    else if (idx < oldIdx) removedBeforeCurrent++
                } else {
                    remaining.add(item)
                }
            }
            if (remaining.size != savedItems.size) {
                if (remaining.isEmpty()) {
                    db.playbackQueueDao.clear()
                } else {
                    val reindexed = remaining.mapIndexed { idx, item -> item.copy(position = idx) }
                    val safeIndex = (oldIdx - removedBeforeCurrent).coerceIn(reindexed.indices)
                    db.playbackQueueDao.replaceQueue(
                        com.deniscerri.ytdl.database.models.PlaybackQueueState(
                            currentIndex = safeIndex,
                            currentPositionMs = if (removedCurrent) 0L else (oldState?.currentPositionMs ?: 0L),
                            repeatMode = oldState?.repeatMode ?: Player.REPEAT_MODE_OFF,
                            shuffleMode = oldState?.shuffleMode ?: 0
                        ),
                        reindexed
                    )
                }
            }
        }
    }

    fun moveInQueue(from: Int, to: Int) {
        val state = _state.value
        if (from !in state.queue.indices || to !in state.queue.indices || from == to) return
        val mutable = state.queue.toMutableList()
        val moved = mutable.removeAt(from)
        mutable.add(to, moved)
        var current = state.currentIndex
        current = when {
            current == from -> to
            from < current && to >= current -> current - 1
            from > current && to <= current -> current + 1
            else -> current
        }
        _state.update { it.copy(queue = mutable, currentIndex = current) }
        persistQueueItems()
        trimLookahead()
        preResolveNext()
    }

    fun togglePlayPause() {
        ensureConnected()
        val player = controller ?: return
        if (player.mediaItemCount == 0) {
            resume()
            return
        }
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }

    fun pause() {
        controller?.pause()
    }

    /**
     * Hot-swaps the active YouTube audio dub track without opening simultaneous HTTP streams for
     * every language. Preserves exact playback position, play state, subtitles, and chapters.
     */
    fun switchAudioTrack(track: com.deniscerri.ytdl.playback.model.PlaybackAudioTrack) {
        val player = controller ?: return
        val currentMedia = player.currentMediaItem ?: return
        val currentIdx = player.currentMediaItemIndex
        if (currentIdx < 0 || currentIdx >= player.mediaItemCount) return
        cachedExtrasMediaId = null
        val oldExtras = currentMedia.mediaMetadata.extras
        val updatedExtras = Bundle().apply {
            if (oldExtras != null) putAll(oldExtras)
            putString(PlaybackItem.KEY_AUDIO_URI, track.uri)
            putString(PlaybackItem.KEY_ACTIVE_AUDIO_TRACK_ID, track.formatId)
        }
        val updatedMetadata = currentMedia.mediaMetadata.buildUpon()
            .setExtras(updatedExtras)
            .build()
        val updatedMedia = currentMedia.buildUpon()
            .setMediaMetadata(updatedMetadata)
            .build()

        val resumePos = player.currentPosition.coerceAtLeast(0L)
        val wasPlaying = player.isPlaying
        resolvedItems[currentMedia.mediaId]?.let { cached ->
            resolvedItems[currentMedia.mediaId] = cached.copy(item = updatedMedia)
        }
        player.replaceMediaItem(currentIdx, updatedMedia)
        player.seekTo(currentIdx, resumePos)
        player.prepare()
        if (wasPlaying) player.play()
        _state.update { it.copy(activeAudioTrackId = track.formatId) }
        publishPlayerState()
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs) }
        persistProgress()
    }

    /** Switches ExoPlayer between keyframe-sync seeking (scrubbing) and exact seeking. */
    fun setScrubSeekMode(closestSync: Boolean) {
        val mediaController = controller ?: return
        val args = Bundle().apply {
            putBoolean(PlaybackService.EXTRA_CLOSEST_SYNC, closestSync)
        }
        mediaController.sendCustomCommand(
            SessionCommand(PlaybackService.ACTION_SET_SEEK_PARAMETERS, Bundle.EMPTY),
            args
        )
    }

    /**
     * Last-resort recovery for a wedged video codec/surface (e.g., Qualcomm MediaCodec on
     * Android 9 after returning from Recents or background play): stops and re-prepares the
     * active ExoPlayer at the exact current index/position/playWhenReady without leaving the player.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun recoverVideoPipelineAtCurrentPosition(forcePlayWhenReady: Boolean = false) {
        val localExo = PlaybackService.activeExoPlayer.value
        if (localExo != null && Looper.myLooper() == Looper.getMainLooper() && localExo.mediaItemCount > 0) {
            val idx = localExo.currentMediaItemIndex
            val pos = localExo.currentPosition.coerceAtLeast(0L)
            val shouldPlay = forcePlayWhenReady || localExo.playWhenReady
            localExo.stop()
            localExo.seekTo(idx, pos)
            localExo.prepare()
            localExo.playWhenReady = shouldPlay
            return
        }
        val mediaController = controller?.takeIf { it.isConnected } ?: return
        runCatching {
            mediaController.sendCustomCommand(
                SessionCommand(PlaybackService.ACTION_RECOVER_VIDEO_PIPELINE, Bundle.EMPTY),
                Bundle.EMPTY
            )
        }
    }

    fun skipBy(deltaMs: Long) {
        val player = controller ?: return
        seekTo((player.currentPosition + deltaMs).coerceAtLeast(0L))
    }

    fun next() {
        ensureConnected()
        val state = _state.value
        if (state.queue.isEmpty()) return
        val nextIndex = nextIndexFor(state)
        if (nextIndex == null) {
            persistProgress()
            return
        }
        val nextItem = state.queue[nextIndex]
        val player = controller
        val playerNextIndex = player?.currentMediaItemIndex?.plus(1)
        val playerNextMatches = player != null &&
            player.hasNextMediaItem() &&
            playerNextIndex != null &&
            playerNextIndex in 0 until player.mediaItemCount &&
            player.getMediaItemAt(playerNextIndex).mediaId == nextItem.mediaId

        if (!state.shuffle && playerNextMatches) {
            player.seekToNextMediaItem()
        } else {
            startAt(nextIndex, autoPlay = true, resumePositionMs = 0L)
        }
    }

    fun previous() {
        ensureConnected()
        val player = controller ?: return
        val state = _state.value
        if (state.queue.isEmpty()) return
        if (player.currentPosition > 3_000L) {
            seekTo(0L)
            return
        }
        val audioOnly = state.currentItem?.type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO
        val candidates = if (audioOnly) {
            state.queue.indices.filter { state.queue[it].type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO }
        } else {
            state.queue.indices.toList()
        }
        if (candidates.isEmpty()) return

        val previous = when {
            state.shuffle -> randomIndexFrom(candidates, state.currentIndex)
            else -> candidates.lastOrNull { it < state.currentIndex }
                ?: if (state.repeatMode == Player.REPEAT_MODE_ALL) candidates.lastOrNull() else null
        } ?: return
        startAt(previous, autoPlay = true, resumePositionMs = 0L)
    }

    /**
     * Artwork-swipe navigation: audio only. Skips video entries in the queue, wraps around, and
     * restarts from the beginning when the queue holds a single audio item.
     */
    fun skipToNextAudio() {
        val target = stepAudio(1) ?: return
        // target == currentIndex happens when the queue holds a single audio item: restart it.
        startAt(target, autoPlay = true, resumePositionMs = 0L)
    }

    fun skipToPreviousAudio() {
        val target = stepAudio(-1) ?: return
        startAt(target, autoPlay = true, resumePositionMs = 0L)
    }

    private fun stepAudio(direction: Int): Int? {
        val state = _state.value
        val audioIndices = state.queue
            .withIndex()
            .filter { it.value.type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO }
            .map { it.index }
        if (audioIndices.isEmpty()) return null
        if (audioIndices.size == 1) return audioIndices[0] // single audio item: restart
        val currentPos = audioIndices.indexOf(state.currentIndex)
        return if (currentPos >= 0) {
            val nextPos = (currentPos + direction).mod(audioIndices.size)
            audioIndices[nextPos]
        } else {
            // The current item is a video (or unset): walk to the nearest audio in [direction].
            when (direction) {
                1 -> audioIndices.firstOrNull { it > state.currentIndex }
                    ?: audioIndices.first()
                else -> audioIndices.lastOrNull { it < state.currentIndex }
                    ?: audioIndices.last()
            }
        }
    }

    fun setShuffle(enabled: Boolean) {
        controller?.shuffleModeEnabled = false // shuffling is app-owned; keep player order stable
        _state.update { it.copy(shuffle = enabled) }
        persistStateSoon()
        preResolveNext()
    }

    fun toggleShuffle() = setShuffle(!_state.value.shuffle)

    fun setRepeatMode(mode: Int) {
        val normalized = mode.coerceIn(
            Player.REPEAT_MODE_OFF,
            Player.REPEAT_MODE_ALL
        )
        controller?.repeatMode = normalized
        _state.update { it.copy(repeatMode = normalized) }
        persistStateSoon()
        preResolveNext()
    }

    fun cycleRepeatMode() {
        setRepeatMode(
            when (_state.value.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        )
    }

    fun setPlaybackSpeed(speed: Float) {
        controller?.setPlaybackSpeed(speed.coerceIn(0.25f, 4f))
    }

    /**
     * User-initiated retry from an error surface. Drops the cached stream URL so an expired
     * YouTube signature is resolved again, then resumes at the last known position.
     */
    fun retryCurrent() {
        val state = _state.value
        val item = state.currentItem ?: return
        resolvedItems.remove(item.mediaId)
        retriedMediaId = null
        surfaceRecoveredMediaId = null
        lastResolveError = null
        startAt(state.currentIndex, autoPlay = true, resumePositionMs = state.positionMs)
    }

    /**
     * Stops playback. [dismissed] must only be true when the user closed playback from the
     * notification's dismiss action — every other stop (miniplayer close, video player swap)
     * must keep the persisted queue eligible for auto-restore on the next app open.
     *
     * Pass [disconnectController] = true when `PlaybackService` is stopping itself so the old
     * bound [MediaController] is released and the next playback creates a fresh service/ExoPlayer.
     */
    fun stop(dismissed: Boolean = false, disconnectController: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { stop(dismissed = dismissed, disconnectController = disconnectController) }
            return
        }
        persistProgress()
        sessionEpoch++
        videoBackgroundPlayEnabled = false
        currentResolveJob?.cancel()
        nextResolveJob?.cancel()
        pendingStart = null
        retriedMediaId = null
        _videoResumeEvent.value = null
        controller?.stop()
        controller?.clearMediaItems()
        playerMediaIds.clear()
        resolvedItems.clear()
        // Remember WHERE we stopped before wiping the in-memory state: the wipe resets
        // currentIndex to 0, and persisting after it made resume() replay the first song
        // instead of the one the user was listening to.
        persistStateSnapshot(positionMs = 0L)
        appContext?.let {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(it)
                .edit().putBoolean("playback_dismissed", dismissed).apply()
        }
        if (disconnectController) {
            disconnectControllerInternal()
        }
        // Keep the persisted queue intact: the next play/resume tap replays it through
        // tryRestoreQueue(). Wiping it here made the play button dead after the notification
        // close button (PlaybackService.onCustomCommand -> stop()).
        _state.update {
            UiState(
                connected = controller?.isConnected == true,
                repeatMode = it.repeatMode,
                shuffle = it.shuffle
            )
        }
    }

    /**
     * Exits foreground-only video playback cleanly: stops playback immediately, suppresses
     * notifications, and asks [PlaybackService] to release the idle video ExoPlayer/MediaCodec
     * pipeline so a fresh decoder is created on the next video (preventing stale black surfaces).
     */
    fun stopVideoAndResetPipeline() {
        val activeController = controller?.takeIf { it.isConnected }
        videoPlayerInForeground = false
        videoBackgroundPlayEnabled = false
        stop(dismissed = false, disconnectController = activeController == null)
        if (activeController != null) {
            val epochAtStop = sessionEpoch
            val args = Bundle().apply {
                putLong(PlaybackService.EXTRA_STOP_EPOCH, epochAtStop)
            }
            runCatching {
                activeController.sendCustomCommand(
                    SessionCommand(PlaybackService.ACTION_RELEASE_IDLE_VIDEO, Bundle.EMPTY),
                    args
                )
            }.onFailure {
                disconnectIfIdle(epochAtStop)
            }
        }
    }

    /**
     * Releases the bound [MediaController] only if no newer playback session started since
     * [expectedEpoch], allowing [PlaybackService.stopSelf] to destroy cleanly.
     */
    fun disconnectIfIdle(expectedEpoch: Long) {
        if (sessionEpoch != expectedEpoch) return
        if (_state.value.queue.isNotEmpty() || pendingStart != null) return
        disconnectControllerInternal()
        _state.update { it.copy(connected = false, playing = false, buffering = false) }
    }

    private fun disconnectControllerInternal() {
        handler.removeCallbacks(ticker)
        runCatching { controller?.removeListener(playerListener) }
        controllerFuture?.let { future -> runCatching { MediaController.releaseFuture(future) } }
        controllerFuture = null
        controller = null
        initialized = false
    }

    /** Stops playback and also forgets the persisted queue so resume() can't replay it. */
    fun clearQueue() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { clearQueue() }
            return
        }
        stop()
        persistQueueItems()
    }

    private fun startAt(index: Int, autoPlay: Boolean, resumePositionMs: Long = 0L) {
        appContext?.let {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(it)
                .edit().putBoolean("playback_dismissed", false).apply()
        }
        val state = _state.value
        val item = state.queue.getOrNull(index) ?: return
        // The one-retry guard only applies to the item that failed; a new target starts fresh.
        if (retriedMediaId != null && retriedMediaId != item.mediaId) {
            retriedMediaId = null
        }
        currentResolveJob?.cancel()
        currentResolveJob = scope.launch {
            var resumePromptPositionMs = 0L
            if (resumePositionMs == 0L &&
                item.type == com.deniscerri.ytdl.playback.model.PlaybackType.VIDEO &&
                !item.isVault &&
                item.localUri?.startsWith("vault://", ignoreCase = true) != true
            ) {
                val ctx = appContext
                if (ctx != null &&
                    androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
                        .getBoolean("resume_video_playback", true)
                ) {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            DBManager.getInstance(ctx).playbackHistoryDao.getByMediaId(item.mediaId)
                        }.getOrNull()
                    }
                    val savedPos = saved?.positionMs ?: 0L
                    val savedDur = (saved?.durationMs ?: 0L).takeIf { it > 0L } ?: (item.durationMs ?: 0L)
                    if (savedPos >= 5_000L &&
                        (savedDur <= 0L || (savedPos < (savedDur * 0.96).toLong() && savedDur - savedPos > 5_000L))
                    ) {
                        // Start playing from 0:00 and offer a 2-second "Resume" banner to jump to savedPos.
                        resumePromptPositionMs = savedPos
                    }
                }
            }
            _state.update {
                it.copy(
                    currentIndex = index,
                    buffering = true,
                    error = null,
                    positionMs = resumePositionMs,
                    durationMs = item.durationMs ?: 0L
                )
            }
            val mediaItem = resolveItem(item)
            if (mediaItem == null) {
                _state.update {
                    it.copy(
                        buffering = false,
                        error = lastResolveError ?: "Could not resolve this item"
                    )
                }
                return@launch
            }
            val player = controller
            if (player == null) {
                // The MediaController connection is still in flight. Replay this request when
                // PlaybackController.init() finishes connecting.
                pendingStart = PendingStart(index, autoPlay, resumePositionMs)
                _state.update { it.copy(buffering = false) }
                return@launch
            }
            resolvedItems[item.mediaId] = mediaItem
            player.setMediaItem(mediaItem.item)
            playerMediaIds.clear()
            playerMediaIds.add(item.mediaId)
            player.prepare()
            if (resumePositionMs > 0L) player.seekTo(resumePositionMs)
            player.playWhenReady = autoPlay
            syncVideoNotificationWithService()
            _state.update { it.copy(buffering = false) }
            if (resumePromptPositionMs >= 5_000L) {
                _videoResumeEvent.value = VideoResumeEvent(item.mediaId, resumePromptPositionMs, ++videoResumeSeq)
            } else {
                _videoResumeEvent.value = null
            }
            onTrackChanged(
                index = index,
                startPositionMs = resumePositionMs,
                preserveHistoryPositionMs = resumePromptPositionMs,
            )
            publishPlayerState()
            preResolveNext()
        }
    }

    /**
     * Local items frequently have no usable `artworkUri` (AV1 webm videos, opus files without
     * MediaStore album art). Swap in the ffmpeg-cached frame when one exists so the media
     * notification and lock screen show real artwork; when the cache is cold, request a
     * background extraction so the next attempt is instant.
     */
    private suspend fun withLocalArtwork(item: PlaybackItem): PlaybackItem {
        val context = appContext ?: return item
        if (item.source != PlaybackSource.LOCAL) return item
        return withContext(Dispatchers.IO) {
            val boosted = PlaybackArtworkLoader.cachedArtworkUri(context, item)
            if (boosted != null) {
                item.copy(artworkUri = boosted)
            } else {
                PlaybackArtworkLoader.warmup(context, item)
                item
            }
        }
    }

    private suspend fun resolveItem(item: PlaybackItem): CachedMediaItem? {        resolvedItems[item.mediaId]?.let { cached ->
            if (cached.expiresAtMs == null || cached.expiresAtMs > System.currentTimeMillis()) {
                return cached
            }
        }
        val appResolver = resolver ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val resolved: ResolvedStream = appResolver.resolve(
                    item,
                    ResolveOptions(
                        audioOnly = item.type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO
                    )
                )
                if (resolved.isEmpty) {
                    lastResolveError = "No playable stream found"
                    return@withContext null
                }
                val single = resolved.singleUri
                val audio = resolved.audioUri ?: single
                val video = resolved.videoUri
                // Local files often have no usable MediaMetadata.artworkUri (AV1 webm, opus).
                // Seed it from the ffmpeg artwork cache so the notification/lock screen get
                // real art, and kick off extraction in the background when not cached yet.
                val forMetadata = withLocalArtwork(item)
                val chapters = resolved.playbackChapters.ifEmpty {
                    com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec.chaptersFromChapterItems(resolved.chapters)
                }
                val mediaItem = forMetadata.toMediaItem(
                    audioUri = audio,
                    videoUri = video,
                    mimeType = if (video.isNullOrBlank()) resolved.mimeType else null,
                    subtitles = resolved.subtitles,
                    chapters = chapters,
                    audioTracks = resolved.audioTracks,
                    activeAudioTrackId = resolved.activeAudioTrackId,
                )
                lastResolveError = null
                CachedMediaItem(mediaItem, resolved.expiresAtMs)
            } catch (e: Exception) {
                Log.e(TAG, "Resolve failed for ${item.mediaId}", e)
                lastResolveError = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not resolve this item"
                null
            }
        }
    }

    /**
     * Drops the pre-resolved item(s) after the current one. Called when the app queue changes so
     * the player cannot auto-advance into an item that is no longer next.
     */
    private fun trimLookahead() {
        nextResolveJob?.cancel()
        val player = controller ?: return
        val current = player.currentMediaItem?.mediaId ?: return
        val currentIndex = player.currentMediaItemIndex
        while (player.mediaItemCount > currentIndex + 1) {
            player.removeMediaItem(player.mediaItemCount - 1)
        }
        playerMediaIds.clear()
        playerMediaIds.add(current)
    }

    private fun preResolveNext() {
        val state = _state.value
        if (state.queue.isEmpty()) return
        if (state.repeatMode == Player.REPEAT_MODE_ONE) return
        val nextIndex = nextIndexFor(state) ?: return
        val nextItem = state.queue.getOrNull(nextIndex) ?: return
        if (resolvedItems.containsKey(nextItem.mediaId)) {
            val player = controller ?: return
            if (!playerHasMediaId(nextItem.mediaId)) {
                player.addMediaItem(resolvedItems.getValue(nextItem.mediaId).item)
                playerMediaIds.add(nextItem.mediaId)
            }
            return
        }
        nextResolveJob?.cancel()
        nextResolveJob = scope.launch {
            val mediaItem = resolveItem(nextItem) ?: return@launch
            resolvedItems[nextItem.mediaId] = mediaItem
            val player = controller ?: return@launch
            if (!playerHasMediaId(nextItem.mediaId)) {
                player.addMediaItem(mediaItem.item)
                playerMediaIds.add(nextItem.mediaId)
            }
        }
    }

    private fun playerHasMediaId(mediaId: String): Boolean {
        val player = controller ?: return false
        for (i in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId == mediaId) return true
        }
        return false
    }

    private fun retryCurrentOnce() {
        val state = _state.value
        val item = state.currentItem ?: return
        if (retriedMediaId == item.mediaId) {
            // Second failure for the same item: surface the error instead of looping.
            return
        }
        retriedMediaId = item.mediaId
        // Drop the cached URL; a 403 is almost always an expired stream URL.
        resolvedItems.remove(item.mediaId)
        scope.launch {
            delay(500L)
            val position = state.positionMs
            startAt(state.currentIndex, autoPlay = true, resumePositionMs = position)
        }
    }

    private fun nextIndexFor(state: UiState): Int? {
        if (state.queue.isEmpty()) return null
        val audioOnly = state.currentItem?.type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO
        val candidates = if (audioOnly) {
            state.queue.indices.filter { state.queue[it].type == com.deniscerri.ytdl.playback.model.PlaybackType.AUDIO }
        } else {
            state.queue.indices.toList()
        }
        if (candidates.isEmpty()) return null
        if (state.shuffle) return randomIndexFrom(candidates, state.currentIndex)
        return candidates.firstOrNull { it > state.currentIndex }
            ?: if (state.repeatMode == Player.REPEAT_MODE_ALL) candidates.firstOrNull() else null
    }

    private fun randomIndexFrom(candidates: List<Int>, currentIndex: Int): Int? {
        val others = candidates.filter { it != currentIndex }
        if (others.isEmpty()) return null
        return others[Random.nextInt(others.size)]
    }

    private fun nextOrWrap() {
        val state = _state.value
        val next = nextIndexFor(state) ?: return
        startAt(next, autoPlay = state.playing || state.repeatMode != Player.REPEAT_MODE_OFF)
    }

    private fun onTrackChanged(
        index: Int,
        startPositionMs: Long,
        preserveHistoryPositionMs: Long = 0L,
    ) {
        val item = _state.value.queue.getOrNull(index) ?: return
        if (item.isVault || item.localUri?.startsWith("vault://", ignoreCase = true) == true) return
        if (isIncognitoActive()) return
        persistStateSnapshot(startPositionMs)
        val appContext = appContext ?: return
        val historyPos = if (preserveHistoryPositionMs > 0L) preserveHistoryPositionMs else startPositionMs
        scope.launch(Dispatchers.IO) {
            runCatching {
                val dao = DBManager.getInstance(appContext).playbackHistoryDao
                dao.record(item.toHistory())
                dao.updateProgress(
                    item.mediaId,
                    historyPos,
                    _state.value.durationMs,
                    System.currentTimeMillis()
                )
            }
        }
    }

    private fun publishPlayerState() {
        val player = controller ?: return
        val currentState = _state.value
        val queue = currentState.queue
        val currentMediaItem = player.currentMediaItem
        val mediaId = currentMediaItem?.mediaId
        val index = if (mediaId != null && queue.getOrNull(currentState.currentIndex)?.mediaId == mediaId) {
            currentState.currentIndex
        } else {
            queue.indexOfFirst { it.mediaId == mediaId }
        }
        if (mediaId != cachedExtrasMediaId) {
            cachedExtrasMediaId = mediaId
            val extras = currentMediaItem?.mediaMetadata?.extras
            cachedChapters = com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec.chaptersFromJson(
                extras?.getString(PlaybackItem.KEY_CHAPTERS_JSON)
            )
            cachedSubtitles = com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec.subtitlesFromJson(
                extras?.getString(PlaybackItem.KEY_SUBTITLES_JSON)
            )
            cachedAudioTracks = com.deniscerri.ytdl.playback.model.PlaybackExtrasCodec.audioTracksFromJson(
                extras?.getString(PlaybackItem.KEY_AUDIO_TRACKS_JSON)
            )
            cachedActiveAudioTrackId = extras?.getString(PlaybackItem.KEY_ACTIVE_AUDIO_TRACK_ID)
        }
        _state.update {
            it.copy(
                connected = true,
                currentIndex = if (index >= 0) index else it.currentIndex,
                playing = player.isPlaying,
                buffering = player.playbackState == Player.STATE_BUFFERING,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                durationMs = player.duration.takeIf { d -> d > 0 && d != androidx.media3.common.C.TIME_UNSET }
                    ?: it.durationMs,
                bufferedMs = player.bufferedPosition.coerceAtLeast(0L),
                repeatMode = player.repeatMode,
                chapters = cachedChapters,
                subtitles = cachedSubtitles,
                audioTracks = cachedAudioTracks,
                activeAudioTrackId = cachedActiveAudioTrackId,
                playbackSpeed = player.playbackParameters.speed,
                shuffle = it.shuffle
            )
        }
        persistProgressThrottled()
    }

    private fun persistProgressThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastPersistAt < PERSIST_INTERVAL_MS) return
        lastPersistAt = now
        persistProgress()
    }

    private fun persistProgress(overridePositionMs: Long? = null) {
        val state = _state.value
        val item = state.currentItem ?: return
        if (item.isVault || item.localUri?.startsWith("vault://", ignoreCase = true) == true) return
        if (isIncognitoActive()) return
        val appContext = appContext ?: return
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        val livePos = overridePositionMs
            ?: (if (isMainThread) controller?.currentPosition?.takeIf { it >= 0L } else null)
            ?: state.positionMs
        val liveDur = (if (isMainThread) controller?.duration?.takeIf { it > 0L } else null)
            ?: state.durationMs
        val posToSave = when {
            livePos < 0L -> 0L
            liveDur > 0L && (livePos >= (liveDur * 0.96).toLong() || liveDur - livePos <= 5_000L) -> 0L
            else -> livePos
        }
        persistStateSnapshot(posToSave)
        scope.launch(Dispatchers.IO) {
            runCatching {
                DBManager.getInstance(appContext).playbackHistoryDao.updatePositionOnly(
                    item.mediaId,
                    posToSave,
                    liveDur
                )
            }
        }
    }

    private fun persistQueueItems() {
        val state = _state.value
        val appContext = appContext ?: return
        if (isIncognitoActive()) return
        val safeQueue = state.queue.filterNot { it.isVault || it.localUri?.startsWith("vault://", ignoreCase = true) == true }
        val items = safeQueue.mapIndexed { index, item -> item.toQueueItem(index) }
        scope.launch(Dispatchers.IO) {
            runCatching {
                DBManager.getInstance(appContext).playbackQueueDao.replaceQueue(
                    PlaybackQueueState(
                        currentIndex = if (safeQueue.isEmpty()) -1 else state.currentIndex.coerceIn(safeQueue.indices),
                        currentPositionMs = state.positionMs,
                        shuffleMode = if (state.shuffle) 1 else 0,
                        repeatMode = state.repeatMode
                    ),
                    items
                )
            }
        }
    }

    private fun persistStateSoon() {
        persistStateSnapshot(_state.value.positionMs)
    }

    private fun persistStateSnapshot(positionMs: Long) {
        val state = _state.value
        if (state.currentItem?.isVault == true) return
        if (isIncognitoActive()) return
        val appContext = appContext ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                DBManager.getInstance(appContext).playbackQueueDao.saveState(
                    PlaybackQueueState(
                        currentIndex = state.currentIndex,
                        currentPositionMs = positionMs,
                        shuffleMode = if (state.shuffle) 1 else 0,
                        repeatMode = state.repeatMode
                    )
                )
            }
        }
    }

    private fun tryRestoreQueue(autoPlay: Boolean = false) {
        if (restoring || _state.value.queue.isNotEmpty()) return
        val appContext = appContext ?: return

        val isDismissed = androidx.preference.PreferenceManager.getDefaultSharedPreferences(appContext)
            .getBoolean("playback_dismissed", false)
        val player = controller
        val isCurrentlyPlaying = player?.isPlaying == true || (player?.mediaItemCount ?: 0) > 0
        if (!autoPlay && isDismissed && !isCurrentlyPlaying) {
            return
        }

        restoring = true
        restoreJob?.cancel()
        restoreJob = scope.launch {
            val restored = withContext(Dispatchers.IO) {
                val db = DBManager.getInstance(appContext)
                val queueState = db.playbackQueueDao.getState()
                val items = db.playbackQueueDao.getItems()
                if (items.isEmpty()) null else queueState to items
            }
            restoring = false
            if (restored == null) return@launch
            val (queueState, items) = restored
            val queue = items.map { PlaybackItem.fromQueueItem(it) }
            val index = (queueState?.currentIndex ?: 0).coerceIn(queue.indices)
            val savedPosition = queueState?.currentPositionMs ?: 0L
            _state.update {
                it.copy(
                    queue = queue,
                    currentIndex = index,
                    positionMs = savedPosition,
                    durationMs = queue.getOrNull(index)?.durationMs ?: 0L,
                    shuffle = (queueState?.shuffleMode ?: 0) == 1,
                    repeatMode = queueState?.repeatMode ?: Player.REPEAT_MODE_OFF
                )
            }
            // If the service is already playing (activity recreation), reconcile with it.
            val player = controller
            if (player != null && player.mediaItemCount > 0) {
                val playingId = player.currentMediaItem?.mediaId
                val playingIndex = queue.indexOfFirst { it.mediaId == playingId }
                if (playingIndex >= 0) {
                    _state.update { it.copy(currentIndex = playingIndex) }
                    publishPlayerState()
                    return@launch
                }
            } else if (autoPlay) {
                // Explicit resume tap with an empty player (e.g. after a notification dismiss):
                // replay the restored queue from its saved position instead of staying silent.
                startAt(index, autoPlay = true, resumePositionMs = savedPosition)
            }
        }
    }
}
