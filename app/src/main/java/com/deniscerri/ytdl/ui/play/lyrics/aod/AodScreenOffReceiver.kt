package com.deniscerri.ytdl.ui.play.lyrics.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController

/**
 * Listens for [Intent.ACTION_SCREEN_OFF] while registered by PlaybackService.
 * Launches [AodLyricsActivity] automatically when audio is playing and AOD is enabled.
 */
class AodScreenOffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_SCREEN_OFF) return
        val cfg = LyricsThemeStore.init(context).value
        if (!cfg.overlayMasterEnabled || !cfg.aodEnabled) return
        if (cfg.batterySaverAware) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm?.isPowerSaveMode == true) return
        }
        val playing = PlaybackController.state.value.playing || servicePlayingHint
        if (!playing) return
        if (AodLyricsActivity.isActive) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchElapsedMs < 1500L) return
        lastLaunchElapsedMs = now

        val aodIntent = Intent(context, AodLyricsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        runCatching { context.startActivity(aodIntent) }
    }

    companion object {
        @Volatile
        var servicePlayingHint: Boolean = false

        @Volatile
        private var lastLaunchElapsedMs: Long = 0L
    }
}
