package com.deniscerri.ytdl.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.work.background.ObserveSourceWorker

class ObserveSourceAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context?, intent: Intent?) {
        val ctx = ctx ?: return
        val id = intent?.getLongExtra("id", 0L) ?: 0L
        if (id == 0L) return

        val work = OneTimeWorkRequestBuilder<ObserveSourceWorker>()
            .addTag("observeSources")
            .addTag(id.toString())
            .setConstraints(ObserveNetworkGuard.buildWorkConstraints(ctx, id))
            .setInputData(Data.Builder().putLong("id", id).build())
            .build()
        WorkManager.getInstance(ctx)
            .enqueueUniqueWork("OBSERVE$id", ExistingWorkPolicy.REPLACE, work)
    }
}