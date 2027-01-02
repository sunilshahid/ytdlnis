package com.deniscerri.ytdl.idm.engine

import com.deniscerri.ytdl.cb.CbCookieSource
import com.deniscerri.ytdl.idm.VortexJobSpec
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-local RAM-only store holding ephemeral credentials (`Cookie`, `Authorization`,
 * `User-Agent`, `Referer`, SABR `poToken` / `ustreamerConfig`) for active/paused Normal Vortex
 * [com.deniscerri.ytdl.database.models.DownloadItem] jobs AND regular `yt-dlp` CB downloads.
 *
 * Security invariants:
 * - Secrets NEVER touch Room DB, SharedPreferences, `.vortex.meta`, or log files.
 * - Cleared immediately on completion, cancellation, or error cleanup.
 */
object VortexSecretStore {

    data class SecretBundle(
        val spec: VortexJobSpec,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    data class EphemeralYtDlpAuth(
        val netscapeCookies: String,
        val userAgent: String,
        val referer: String,
        val cookieSource: CbCookieSource,
    )

    private val vortexBundles = ConcurrentHashMap<Long, SecretBundle>()
    private val ytdlpAuthByItemId = ConcurrentHashMap<Long, EphemeralYtDlpAuth>()

    fun putVortexSpec(downloadItemId: Long, spec: VortexJobSpec) {
        if (downloadItemId <= 0L) return
        vortexBundles[downloadItemId] = SecretBundle(spec = spec)
    }

    fun getVortexSpec(downloadItemId: Long): VortexJobSpec? =
        vortexBundles[downloadItemId]?.spec

    fun removeVortexSpec(downloadItemId: Long) {
        vortexBundles.remove(downloadItemId)
    }

    fun putYtDlpAuth(downloadItemId: Long, auth: EphemeralYtDlpAuth) {
        if (downloadItemId <= 0L) return
        ytdlpAuthByItemId[downloadItemId] = auth
    }

    fun consumeYtDlpAuth(downloadItemId: Long): EphemeralYtDlpAuth? =
        ytdlpAuthByItemId.remove(downloadItemId)

    fun peekYtDlpAuth(downloadItemId: Long): EphemeralYtDlpAuth? =
        ytdlpAuthByItemId[downloadItemId]

    fun clearAll() {
        vortexBundles.clear()
        ytdlpAuthByItemId.clear()
    }
}
