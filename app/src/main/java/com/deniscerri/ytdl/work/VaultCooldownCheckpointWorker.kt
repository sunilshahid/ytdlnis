package com.deniscerri.ytdl.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.vault.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Lightweight periodic monotonic uptime checkpoint active ONLY while a 24-hour Vault reset or
 * pending auto-wipe cooldown is scheduled (VA-H16). Ensures normal device reboots preserve
 * accumulated uptime without weakening clock-jump protection. Uses a neutral work name so
 * WorkManager metadata never leaks Vault state.
 */
class VaultCooldownCheckpointWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching {
            val env = VaultRepository.loadEnvelopeOrNull(applicationContext)
            if (env == null || (env.pendingResetAtMs <= 0L && !env.hasPendingAutoWipe())) {
                cancel(applicationContext)
                return@withContext Result.success()
            }
            VaultRepository.checkpointWipes(applicationContext)
        }
        Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "app_state_checkpoint"
        const val WORK_TAG = "app_state_checkpoint"

        fun schedule(context: Context) {
            runCatching {
                val req = PeriodicWorkRequestBuilder<VaultCooldownCheckpointWorker>(
                    15L, TimeUnit.MINUTES
                )
                    .addTag(WORK_TAG)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req,
                )
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            }
        }
    }
}
