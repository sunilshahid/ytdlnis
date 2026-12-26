package com.deniscerri.ytdl.work

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

abstract class YTDLPCoroutineWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    /**
     * Optional pre-flight check invoked BEFORE any auxiliary service (such as the BgUtils PO token
     * server) is started. Return false to exit early with [Result.success] and zero notifications.
     */
    open suspend fun shouldRunBeforeServerSetup(): Boolean = true

    /**
     * When true, any BgUtils PO token server acquired for this worker is released once the worker
     * finishes or cancels so its foreground notification does not linger after background checks.
     */
    open fun shouldReleaseServerOnFinish(): Boolean = false

    /**
     * Override to `false` for privacy-sensitive workers (e.g. Private Vault) so starting a
     * background job never posts the public non-secret BgUtils server foreground notification (VA-M06).
     */
    open suspend fun shouldUseBgUtilsServer(): Boolean = true

    abstract suspend fun runWork(): Result

    override suspend fun doWork(): Result {
        if (!shouldRunBeforeServerSetup()) {
            return Result.success()
        }

        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val useBgUtilPoTokenServer = sharedPreferences.getBoolean("use_bgutils_potoken_generator", false)
        val bgUtilsMethod = sharedPreferences.getString("bgutils_potoken_method", "server")

        val requiresServer = useBgUtilPoTokenServer && bgUtilsMethod == "server" && shouldUseBgUtilsServer()
        var serverAcquired = false

        return try {
            if (requiresServer) {
                // Increment job count & start server if count was 0
                BgUtilsPoTokenGeneratorUtil.acquireServer(context)
                serverAcquired = true

                if (!waitForServerReady(timeoutMs = 10000)) {
                    return Result.retry()
                }
            }
            runWork()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure()
        } finally {
            if (serverAcquired && shouldReleaseServerOnFinish()) {
                BgUtilsPoTokenGeneratorUtil.releaseServer(context)
            }
        }
    }

    private suspend fun isBgUtilsServerAlive(): Boolean = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            // Using 127.0.0.1 directly bypasses IPv6/localhost resolution bottlenecks
            val url = URL("http://127.0.0.1:4416/ping")
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1000
                readTimeout = 1000
                useCaches = false
            }
            connection.responseCode == 200
        } catch (e: Exception) {
            android.util.Log.d("YTDLWorker", "Ping failed: ${e.message}")
            false
        } finally {
            connection?.disconnect()
        }
    }

    private suspend fun waitForServerReady(timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (isBgUtilsServerAlive()) return true
            delay(500)
        }
        return false
    }
}