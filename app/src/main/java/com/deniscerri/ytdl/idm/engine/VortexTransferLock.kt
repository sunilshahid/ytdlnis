package com.deniscerri.ytdl.idm.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Scoped `PARTIAL_WAKE_LOCK` + `WifiLock` holder for active Vortex downloads so Android 9+
 * does not drop long 4K/8K TLS sockets when the display turns off. Always release in `finally`.
 */
class VortexTransferLock private constructor(
    private val wakeLock: PowerManager.WakeLock?,
    private val wifiLock: WifiManager.WifiLock?,
) : AutoCloseable {

    private val released = AtomicBoolean(false)

    override fun close() {
        if (!released.compareAndSet(false, true)) return
        runCatching {
            if (wifiLock != null && wifiLock.isHeld) {
                wifiLock.release()
            }
        }
        runCatching {
            if (wakeLock != null && wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    companion object {
        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L

        // Stable Android SDK integer value for WifiManager.WIFI_MODE_FULL_HIGH_PERF (pre-API 29).
        private const val LEGACY_WIFI_MODE_FULL_HIGH_PERF = 3

        fun acquire(context: Context, tag: String): VortexTransferLock {
            val appCtx = context.applicationContext
            val wakeLock = runCatching {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytdlnis:$tag")?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
            }.getOrNull()

            val wifiLock = runCatching {
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    LEGACY_WIFI_MODE_FULL_HIGH_PERF
                }
                wm?.createWifiLock(mode, "ytdlnis:$tag")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()

            return VortexTransferLock(wakeLock, wifiLock)
        }
    }
}
