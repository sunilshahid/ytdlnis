package com.deniscerri.ytdl.ui.play.lyrics.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController

/**
 * Listens for [Intent.ACTION_SCREEN_OFF] while registered by PlaybackService.
 * Waits briefly for Android's sleep transition to complete, then acquires a short
 * screen-dim wakeup lock and launches [AodLyricsActivity] automatically so AOD opens
 * immediately on screen-off instead of waiting passively on the lock screen.
 */
class AodScreenOffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_SCREEN_OFF) return
        val appContext = context.applicationContext
        val cfg = LyricsThemeStore.init(appContext).value
        if (!cfg.overlayMasterEnabled || !cfg.aodEnabled) return
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (cfg.batterySaverAware && pm.isPowerSaveMode) return
        val currentState = PlaybackController.state.value
        val playing = currentState.playing || servicePlayingHint
        if (!playing) return
        if (currentState.currentItem?.type == com.deniscerri.ytdl.playback.model.PlaybackType.VIDEO) return
        if (AodLyricsActivity.isActive) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchElapsedMs < 2000L) return
        lastLaunchElapsedMs = now

        // Keep CPU awake across the short handoff while PowerManagerService finishes going to sleep
        val cpuLock = runCatching {
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytdlnis:aod_handoff").apply {
                acquire(2500L)
            }
        }.getOrNull()

        mainHandler.postDelayed({
            try {
                val stillPlaying = PlaybackController.state.value.playing || servicePlayingHint
                if (!stillPlaying || AodLyricsActivity.isActive || pm.isInteractive) return@postDelayed

                // Wake OLED display cleanly so AodLyricsActivity renders immediately as AOD
                @Suppress("DEPRECATION")
                val screenWake = runCatching {
                    pm.newWakeLock(
                        PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "ytdlnis:aod_wake"
                    ).apply {
                        acquire(2500L)
                    }
                }.getOrNull()

                val aodIntent = Intent(appContext, AodLyricsActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    putExtra(AodLyricsActivity.EXTRA_AUTO_LAUNCHED, true)
                }
                runCatching { appContext.startActivity(aodIntent) }
                if (screenWake != null) {
                    mainHandler.postDelayed({
                        runCatching { if (screenWake.isHeld) screenWake.release() }
                    }, 1800L)
                }
            } finally {
                runCatching { if (cpuLock?.isHeld == true) cpuLock.release() }
            }
        }, 480L)
    }

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        var servicePlayingHint: Boolean = false

        @Volatile
        private var lastLaunchElapsedMs: Long = 0L
    }
}
