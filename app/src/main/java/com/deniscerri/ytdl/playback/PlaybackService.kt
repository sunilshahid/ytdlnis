package com.deniscerri.ytdl.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.lyrics.LyricsRepository
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodScreenOffReceiver
import com.deniscerri.ytdl.ui.play.lyrics.overlay.FloatingLyricsService
import com.deniscerri.ytdl.ui.play.lyrics.overlay.LyricNotificationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.play.VideoPlayerActivity
import com.deniscerri.ytdl.util.VideoPlayerUtil
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Owns the single ExoPlayer + MediaSession for the whole app. Every surface (miniplayer, full
 * audio player, video activity, notification, Bluetooth) attaches to this one session.
 */
@UnstableApi
class PlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    /** True once a dav1d failure forced us onto MediaCodec-only renderers. */
    private var extensionsDisabled = false

    /** Shared by every player build so cached connections and headers stay identical. */
    private lateinit var dataSourceFactory: DefaultDataSource.Factory

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var aodScreenOffReceiver: AodScreenOffReceiver? = null
    private lateinit var lyricsRepository: LyricsRepository
    private var cachedLyricDoc: LyricsDocument? = null
    private var cachedLyricMediaId: String? = null
    private var lyricNotifJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        LyricsThemeStore.init(this)
        lyricsRepository = LyricsRepository(applicationContext)

        aodScreenOffReceiver = AodScreenOffReceiver()
        ContextCompat.registerReceiver(
            this,
            aodScreenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        FloatingLyricsService.syncState(this)
        serviceScope.launch {
            LyricsThemeStore.config
                .map { Triple(it.overlayMasterEnabled, it.floatingEnabled, it.batterySaverAware) }
                .distinctUntilChanged()
                .collect {
                    FloatingLyricsService.syncState(this@PlaybackService)
                }
        }
        serviceScope.launch {
            LyricsRepository.updates.collect { event ->
                val currentItem = PlaybackController.state.value.currentItem
                val targetId = currentItem?.mediaId ?: cachedLyricMediaId
                if (targetId != null && event.mediaId == targetId) {
                    when {
                        event.cleared -> {
                            cachedLyricDoc = null
                            cachedLyricMediaId = null
                        }
                        event.document != null -> {
                            cachedLyricMediaId = event.mediaId
                            cachedLyricDoc = event.document
                        }
                        event.offsetMs != null -> {
                            cachedLyricDoc = cachedLyricDoc?.withOffset(event.offsetMs)
                        }
                    }
                    val exo = player
                    val cfg = LyricsThemeStore.config.value
                    if (cfg.showLyricNotification &&
                        currentItem != null &&
                        currentItem.type == PlaybackType.AUDIO &&
                        exo?.isPlaying == true
                    ) {
                        LyricNotificationController.update(
                            context = this@PlaybackService,
                            enabled = true,
                            item = currentItem,
                            isPlaying = true,
                            positionMs = exo.currentPosition,
                            document = cachedLyricDoc
                        )
                    }
                }
            }
        }
        startLyricNotificationLoop()

        setMediaNotificationProvider(AppMediaNotificationProvider(this))

        dataSourceFactory = DefaultDataSource.Factory(this)
        // MediaSession needs its own bitmap loader to resolve MediaMetadata.artworkUri for the
        // notification and lock screen. Without this the artwork URI is ignored.
        val artworkBitmapLoader = DataSourceBitmapLoader.Builder(this)
            .setDataSourceFactory(dataSourceFactory)
            .build()
        val exoPlayer = createPlayer(useExtensions = !extensionsDisabled)

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, com.deniscerri.ytdl.MainActivity::class.java)
                .putExtra(com.deniscerri.ytdl.MainActivity.EXTRA_OPEN_AUDIO_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopCommand = SessionCommand(ACTION_STOP_PLAYER, Bundle.EMPTY)
        @Suppress("DEPRECATION")
        val stopButton = CommandButton.Builder()
            .setSessionCommand(stopCommand)
            .setIconResId(R.drawable.baseline_close_24)
            .setDisplayName(getString(R.string.close))
            .build()

        player = exoPlayer
        _activeExoPlayer.value = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setCallback(SessionCallback())
            .setCustomLayout(ImmutableList.of(stopButton))
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(artworkBitmapLoader)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // The vendored dav1d software decoder fails on some devices ("Playback error
                // Libdav1dVideoRenderer"). Rebuild the player once with extension renderers
                // off so MediaCodec (hardware or its own software fallback) takes over, then
                // resume the exact queue/position/playback state.
                if (extensionsDisabled) return
                val isDav1dRendererError = error is ExoPlaybackException &&
                        error.type == ExoPlaybackException.TYPE_RENDERER &&
                        error.rendererName?.contains("dav1d", ignoreCase = true) == true
                if (isDav1dRendererError) {
                    Log.w(TAG, "dav1d renderer failed — rebuilding player without extensions")
                    rebuildPlayerWithoutExtensions()
                }
            }
        })
    }

    private fun createPlayer(useExtensions: Boolean): ExoPlayer =
        VideoPlayerUtil.buildPlayer(
            this,
            PlaybackMediaSourceFactory(this, dataSourceFactory),
            extensionsEnabled = useExtensions,
            isVaultPlayer = false,
            isVideoPlayback = {
                PlaybackController.state.value.currentItem?.type == PlaybackType.VIDEO
            },
        ).apply {
            setWakeMode(C.WAKE_MODE_NETWORK)
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            com.deniscerri.ytdl.playback.PlaybackController.publishAudioSessionId(audioSessionId)
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    updateSessionActivity(mediaItem)
                }

                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    com.deniscerri.ytdl.playback.PlaybackController.publishAudioSessionId(audioSessionId)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    AodScreenOffReceiver.servicePlayingHint = isPlaying
                }
            })
        }

    /**
     * Swaps in a player built without the compiled-in extension renderers, carrying over the
     * full playback state so the user sees a seamless retry instead of a dead error screen.
     */
    private fun rebuildPlayerWithoutExtensions() {
        val old = player ?: return
        val oldSession = mediaSession ?: return
        extensionsDisabled = true
        val newItemIndex = old.currentMediaItemIndex
        val positionMs = old.currentPosition
        val playWhenReady = old.playWhenReady
        val repeatMode = old.repeatMode
        val shuffle = old.shuffleModeEnabled
        val mediaItems = (0 until old.mediaItemCount).map { old.getMediaItemAt(it) }
        try {
            val newPlayer = createPlayer(useExtensions = false)
            newPlayer.repeatMode = repeatMode
            newPlayer.shuffleModeEnabled = shuffle
            if (mediaItems.isNotEmpty()) {
                newPlayer.setMediaItems(mediaItems, newItemIndex, positionMs)
            }
            newPlayer.playWhenReady = playWhenReady
            old.clearVideoSurface()
            oldSession.player = newPlayer
            player = newPlayer
            _activeExoPlayer.value = newPlayer
            newPlayer.prepare()
            old.release()
            Log.i(TAG, "Player rebuilt without extension renderers; playback resumed")
        } catch (e: Exception) {
            Log.e(TAG, "Player rebuild failed", e)
        }
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val connectionResult = super.onConnect(session, controller)
            val availableSessionCommands = connectionResult.availableSessionCommands.buildUpon()
                .add(SessionCommand(ACTION_STOP_PLAYER, Bundle.EMPTY))
                .add(SessionCommand(ACTION_SET_SEEK_PARAMETERS, Bundle.EMPTY))
                .add(SessionCommand(ACTION_SYNC_VIDEO_NOTIFICATION, Bundle.EMPTY))
                .add(SessionCommand(ACTION_RELEASE_IDLE_VIDEO, Bundle.EMPTY))
                .add(SessionCommand(ACTION_RECOVER_VIDEO_PIPELINE, Bundle.EMPTY))
                .build()
            val allCommands = Player.Commands.Builder().addAllCommands().build()
            val availablePlayerCommands = connectionResult.availablePlayerCommands.buildUpon()
                .addAll(allCommands)
                .build()
            return MediaSession.ConnectionResult.accept(
                availableSessionCommands,
                availablePlayerCommands
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_STOP_PLAYER) {
                // This is the notification's close action — the only true "dismissed" stop.
                // Disconnect the bound MediaController so stopSelf() tears down ExoPlayer cleanly.
                PlaybackController.stop(dismissed = true, disconnectController = true)
                session.player.stop()
                session.player.clearMediaItems()
                dismissMediaNotification()
                stopSelf()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == ACTION_SYNC_VIDEO_NOTIFICATION) {
                if (!shouldShowMediaNotification(session)) {
                    dismissMediaNotification()
                } else {
                    updateSessionActivity(session.player.currentMediaItem)
                    triggerNotificationUpdate()
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == ACTION_RELEASE_IDLE_VIDEO) {
                val expectedEpoch = args.getLong(EXTRA_STOP_EPOCH, -1L)
                if (expectedEpoch < 0L || PlaybackController.currentSessionEpoch() == expectedEpoch) {
                    player?.setSeekParameters(SeekParameters.EXACT)
                    session.player.stop()
                    session.player.clearMediaItems()
                    dismissMediaNotification()
                    if (expectedEpoch >= 0L) {
                        PlaybackController.disconnectIfIdle(expectedEpoch)
                    }
                    stopSelf()
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == ACTION_SET_SEEK_PARAMETERS) {
                val closestSync = args.getBoolean(EXTRA_CLOSEST_SYNC, false)
                player?.setSeekParameters(
                    if (closestSync) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT
                )
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == ACTION_RECOVER_VIDEO_PIPELINE) {
                val exo = player
                if (exo != null && exo.mediaItemCount > 0) {
                    val idx = exo.currentMediaItemIndex
                    val pos = exo.currentPosition.coerceAtLeast(0L)
                    val shouldPlay = exo.playWhenReady
                    exo.stop()
                    exo.seekTo(idx, pos)
                    exo.prepare()
                    exo.playWhenReady = shouldPlay
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        @Deprecated("Deprecated in Media3")
        @Suppress("DEPRECATION")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int
        ): Int {
            if (playerCommand == Player.COMMAND_SEEK_TO_NEXT) {
                if (!session.player.hasNextMediaItem()) {
                    PlaybackController.next()
                    return SessionResult.RESULT_SUCCESS
                }
            } else if (playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS) {
                if (!session.player.hasPreviousMediaItem()) {
                    PlaybackController.previous()
                    return SessionResult.RESULT_SUCCESS
                }
            }
            return super.onPlayerCommandRequest(session, controller, playerCommand)
        }
    }

    private class AppMediaNotificationProvider(
        private val context: Context
    ) : DefaultMediaNotificationProvider(context) {

        @Suppress("DEPRECATION")
        override fun getMediaButtons(
            session: MediaSession,
            playerCommands: Player.Commands,
            customLayout: ImmutableList<CommandButton>,
            showWhenCompact: Boolean
        ): ImmutableList<CommandButton> {
            val list = ImmutableList.builder<CommandButton>()

            // 1. Previous
            list.add(
                CommandButton.Builder()
                    .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .setIconResId(androidx.media3.session.R.drawable.media3_icon_previous)
                    .setDisplayName(context.getString(R.string.previous))
                    .build()
            )

            // 2. Play / Pause
            val isPlaying = session.player.isPlaying
            val playPauseIcon = if (isPlaying) {
                androidx.media3.session.R.drawable.media3_icon_pause
            } else {
                androidx.media3.session.R.drawable.media3_icon_play
            }
            list.add(
                CommandButton.Builder()
                    .setPlayerCommand(Player.COMMAND_PLAY_PAUSE)
                    .setIconResId(playPauseIcon)
                    .setDisplayName(context.getString(if (isPlaying) R.string.pause else R.string.play))
                    .build()
            )

            // 3. Next
            list.add(
                CommandButton.Builder()
                    .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT)
                    .setIconResId(androidx.media3.session.R.drawable.media3_icon_next)
                    .setDisplayName(context.getString(R.string.next))
                    .build()
            )

            // 4. Close (✕)
            list.add(
                CommandButton.Builder()
                    .setSessionCommand(SessionCommand(ACTION_STOP_PLAYER, Bundle.EMPTY))
                    .setIconResId(R.drawable.baseline_close_24)
                    .setDisplayName(context.getString(R.string.close))
                    .build()
            )

            return list.build()
        }

        override fun addNotificationActions(
            mediaSession: MediaSession,
            mediaButtons: ImmutableList<CommandButton>,
            builder: NotificationCompat.Builder,
            actionFactory: MediaNotification.ActionFactory
        ): IntArray {
            super.addNotificationActions(mediaSession, mediaButtons, builder, actionFactory)
            return intArrayOf(0, 1, 2)
        }
    }

    /** Opens the matching full player (audio or video) from the notification/lockscreen. */
    private fun updateSessionActivity(mediaItem: MediaItem?) {
        val type = mediaItem?.let { PlaybackItem.fromMediaItem(it)?.type }
            ?: PlaybackController.state.value.currentItem?.type
        val intent = if (type == PlaybackType.VIDEO) {
            Intent(this, VideoPlayerActivity::class.java)
                .putExtra(VideoPlayerActivity.EXTRA_FROM_NOTIFICATION, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } else {
            Intent(this, com.deniscerri.ytdl.MainActivity::class.java)
                .putExtra(com.deniscerri.ytdl.MainActivity.EXTRA_OPEN_AUDIO_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession?.setSessionActivity(pending)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (!shouldShowMediaNotification(session)) {
            dismissMediaNotification()
            return
        }
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    private fun shouldShowMediaNotification(session: MediaSession): Boolean {
        val currentType = session.player.currentMediaItem?.let { PlaybackItem.fromMediaItem(it)?.type }
            ?: PlaybackController.state.value.currentItem?.type
        if (currentType == PlaybackType.VIDEO) {
            return PlaybackController.shouldShowVideoNotification()
        }
        return true
    }

    private fun dismissMediaNotification() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            NotificationManagerCompat.from(this)
                .cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val exoPlayer = player
        if (exoPlayer == null || !exoPlayer.playWhenReady || exoPlayer.mediaItemCount == 0) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        AodScreenOffReceiver.servicePlayingHint = false
        lyricNotifJob?.cancel()
        LyricNotificationController.cancel(this)
        aodScreenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        aodScreenOffReceiver = null
        serviceScope.cancel()
        _activeExoPlayer.value = null
        mediaSession?.release()
        mediaSession = null
        player?.clearVideoSurface()
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun startLyricNotificationLoop() {
        lyricNotifJob?.cancel()
        lyricNotifJob = serviceScope.launch {
            LyricsThemeStore.config
                .map { it.showLyricNotification }
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    if (!enabled) {
                        LyricNotificationController.cancel(this@PlaybackService)
                        return@collectLatest
                    }
                    while (isActive) {
                        val exo = player
                        val currentItem = PlaybackController.state.value.currentItem
                        val playing = exo?.isPlaying == true
                        if (currentItem != null && currentItem.type == PlaybackType.AUDIO && playing) {
                            if (cachedLyricMediaId != currentItem.mediaId) {
                                cachedLyricMediaId = currentItem.mediaId
                                cachedLyricDoc = lyricsRepository.load(
                                    item = currentItem,
                                    durationMs = exo.duration.coerceAtLeast(0L),
                                    forceRefresh = false,
                                    allowNetwork = false
                                )
                            }
                            LyricNotificationController.update(
                                context = this@PlaybackService,
                                enabled = true,
                                item = currentItem,
                                isPlaying = true,
                                positionMs = exo.currentPosition,
                                document = cachedLyricDoc
                            )
                        } else {
                            LyricNotificationController.cancel(this@PlaybackService)
                        }
                        delay(750L)
                    }
                }
        }
    }

    companion object {
        private val _activeExoPlayer = MutableStateFlow<ExoPlayer?>(null)
        val activeExoPlayer: StateFlow<ExoPlayer?> = _activeExoPlayer.asStateFlow()

        const val ACTION_STOP_PLAYER = "com.deniscerri.ytdl.playback.ACTION_STOP_PLAYER"
        const val ACTION_SET_SEEK_PARAMETERS = "com.deniscerri.ytdl.playback.ACTION_SET_SEEK_PARAMETERS"
        const val ACTION_SYNC_VIDEO_NOTIFICATION = "com.deniscerri.ytdl.playback.ACTION_SYNC_VIDEO_NOTIFICATION"
        const val ACTION_RELEASE_IDLE_VIDEO = "com.deniscerri.ytdl.playback.ACTION_RELEASE_IDLE_VIDEO"
        const val ACTION_RECOVER_VIDEO_PIPELINE = "com.deniscerri.ytdl.playback.ACTION_RECOVER_VIDEO_PIPELINE"
        const val EXTRA_CLOSEST_SYNC = "closest_sync"
        const val EXTRA_STOP_EPOCH = "stop_epoch"
        private const val TAG = "PlaybackService"
    }
}
