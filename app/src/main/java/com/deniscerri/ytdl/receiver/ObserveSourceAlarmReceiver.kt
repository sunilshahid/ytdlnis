package com.deniscerri.ytdl.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.deniscerri.ytdl.util.ObserveNetworkGuard

class ObserveSourceAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context?, intent: Intent?) {
        val ctx = ctx ?: return
        val id = intent?.getLongExtra("id", 0L) ?: 0L
        if (id == 0L) return

        val gate = ObserveNetworkGuard.evaluateNetworkForRun(ctx, id)
        if (!gate.allowed) {
            ObserveNetworkGuard.markPendingWifiCheck(ctx, id, gate.reason)
        }
        ObserveNetworkGuard.enqueueObserveWork(
            context = ctx,
            sourceId = id,
            initialDelayMs = 0L,
            replaceExisting = true,
        )
    }
}