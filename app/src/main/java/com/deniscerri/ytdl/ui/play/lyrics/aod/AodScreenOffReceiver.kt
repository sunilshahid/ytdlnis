package com.deniscerri.ytdl.ui.play.lyrics.aod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.PlaybackController

/**
 * Listens for [Intent.ACTION_SCREEN_OFF] while registered by PlaybackService.
 * Launches [AodLyricsActivity] automatically when audio is playing and Overlay & AOD is enabled.
 */
class AodScreenOffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_SCREEN_OFF) return
        val cfg = LyricsThemeStore.init(context).value
        if (!cfg.overlayMasterEnabled || !cfg.aodEnabled) return
        if (!PlaybackController.state.value.playing) return

        val aodIntent = Intent(context, AodLyricsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        runCatching { context.startActivity(aodIntent) }
    }
}
