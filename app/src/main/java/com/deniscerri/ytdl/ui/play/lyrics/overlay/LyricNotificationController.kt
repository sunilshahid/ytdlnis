package com.deniscerri.ytdl.ui.play.lyrics.overlay

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.lyrics.LyricsDocument
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.play.lyrics.aod.AodLyricsActivity

/**
 * Posts and updates a lightweight live Lyric Notification while playback is active.
 * Tapping opens [AodLyricsActivity].
 */
object LyricNotificationController {
    private const val CHANNEL_ID = "ytdlnis_live_lyrics"
    const val NOTIFICATION_ID = 49102
    @Volatile
    private var lastNotifiedKey: String? = null
    @Volatile
    private var isShowing: Boolean = false

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Live Lyrics Notification",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                )
            }
        }
    }

    fun update(
        context: Context,
        enabled: Boolean,
        item: PlaybackItem?,
        isPlaying: Boolean,
        positionMs: Long,
        document: LyricsDocument?
    ) {
        if (!enabled || item == null || item.type != PlaybackType.AUDIO || !isPlaying) {
            cancel(context)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)
        val lineIndex = document?.activeLineIndex(positionMs) ?: -1
        val activeLine = document?.lines?.getOrNull(lineIndex)?.text?.takeIf { it.isNotBlank() }
        val docSig = "${document?.source?.name.orEmpty()}:${document?.offsetMs ?: 0L}:${document?.lines?.size ?: 0}"
        val key = "${item.mediaId}|$docSig|$lineIndex|$isPlaying|${activeLine.orEmpty()}"
        if (key == lastNotifiedKey) return
        lastNotifiedKey = key
        val contentTitle = activeLine ?: item.title.ifBlank { "Now Playing" }
        val contentSub = if (activeLine != null) {
            listOfNotNull(item.title.takeIf { it.isNotBlank() }, item.artist?.takeIf { it.isNotBlank() })
                .joinToString(" — ")
        } else {
            item.artist?.takeIf { it.isNotBlank() } ?: "Tap for full-screen AOD lyrics"
        }

        val intent = Intent(context, AodLyricsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_lyrics)
            .setContentTitle(contentTitle)
            .setContentText(contentSub)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            isShowing = true
        }
    }

    fun cancel(context: Context) {
        if (!isShowing && lastNotifiedKey == null) return
        lastNotifiedKey = null
        isShowing = false
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }
}
