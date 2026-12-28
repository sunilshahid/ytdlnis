package com.deniscerri.ytdl.util

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.auth.YouTubeSessionEngine
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.hasReachedEnd
import com.deniscerri.ytdl.work.background.ObserveSourceWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ObserveNetworkMode(val prefValue: String, val label: String) {
    ANY("any", "Any network"),
    UNMETERED_WIFI("unmetered_wifi", "Any unmetered Wi-Fi"),
    HOME_WIFI("home_wifi", "Specific Home Wi-Fi");

    companion object {
        fun fromPref(value: String?): ObserveNetworkMode =
            entries.firstOrNull { it.prefValue.equals(value, ignoreCase = true) } ?: UNMETERED_WIFI
    }
}

data class ObserveWifiSnapshot(
    val hasInternet: Boolean,
    val isWifiConnected: Boolean,
    val isUnmetered: Boolean,
    val ssid: String?,
    val bssid: String?,
    val locationPermissionGranted: Boolean,
    val locationEnabled: Boolean,
    val backgroundLocationGranted: Boolean,
)

data class ObserveNetworkGateResult(
    val allowed: Boolean,
    val reason: String? = null,
)

/**
 * Central policy & state manager for Observe Sources:
 * - Default & per-source network constraints (Any / Any Unmetered Wi-Fi / Specific Home Wi-Fi)
 * - Android 9+ Trusted Home Wi-Fi SSID + BSSID capture & verification with Location diagnostics
 * - Lightweight Watch Later detection, cookie readiness checks, and canonical Video ID deduplication
 *   so deleted/watched videos are never re-downloaded.
 */
object ObserveNetworkGuard {

    const val WATCH_LATER_URL = "https://www.youtube.com/playlist?list=WL"
    const val WATCH_LATER_DEFAULT_TITLE = "YouTube Watch Later"

    const val KEY_NETWORK_MODE = "observe_network_mode"
    const val KEY_HOME_WIFI_SSID = "observe_home_wifi_ssid"
    const val KEY_HOME_WIFI_BSSID = "observe_home_wifi_bssid"
    const val KEY_FALLBACK_ANY_UNMETERED = "observe_wifi_fallback_any_unmetered"
    const val KEY_REQUIRES_BATTERY_NOT_LOW = "observe_requires_battery_not_low"
    const val KEY_DEFAULT_INTERVAL_HOURS = "observe_default_interval_hours"
    const val KEY_DEFAULT_DOWNLOAD_TYPE = "observe_default_download_type"
    const val KEY_DEFAULT_VAULT_TARGET = "observe_default_vault_target"
    const val KEY_USE_COOKIES = "observe_use_cookies"
    const val KEY_FLAT_PLAYLIST = "observe_flat_playlist"
    const val KEY_DEFAULT_ONLY_NEW = "observe_default_only_new"

    private const val PREFS_SOURCE_META = "observe_source_meta"
    private const val PREFS_SYNCED_IDS = "observe_synced_ids"
    private const val KEY_WATCH_LATER_IDS = "synced_watch_later_ids"
    private const val INVALID_BSSID_ZERO = "00:00:00:00:00:00"
    private const val INVALID_BSSID_PLACEHOLDER = "02:00:00:00:00:00"
    private const val OBSERVE_NOTIFICATION_ID_BASE = 410_000
    private const val DISPATCH_DEBOUNCE_MS = 10_000L
    private val reconcileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wifiMonitorRegistered = AtomicBoolean(false)
    private val lastAutoDispatchMs = ConcurrentHashMap<Long, Long>()

    private val _networkChangeTicks = MutableStateFlow(0L)
    val networkChangeTicks: StateFlow<Long> = _networkChangeTicks.asStateFlow()

    @Volatile
    private var lastWifiSignature: String? = null

    /** Deterministic notification ID per Observe source so notifications never orphan across runs. */
    fun notificationIdForSource(sourceId: Long): Int =
        OBSERVE_NOTIFICATION_ID_BASE + (sourceId.toInt() and 0x7FFF)

    /**
     * Registers a single app-wide [ConnectivityManager.NetworkCallback] that:
     * 1. Emits [networkChangeTicks] whenever internet/Wi-Fi/SSID state changes so Observe UI updates live.
     * 2. Automatically dispatches pending/overdue Observe checks the moment an allowed Wi-Fi connects
     *    (including switching from another Wi-Fi onto the saved Home Wi-Fi).
     */
    fun registerWifiReconnectMonitor(context: Context) {
        if (!wifiMonitorRegistered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: run {
            wifiMonitorRegistered.set(false)
            return
        }

        fun onNetworkStateChanged(checkDispatch: Boolean) {
            val snap = readCurrentWifi(appCtx)
            val sig = "${snap.hasInternet}|${snap.isWifiConnected}|${snap.isUnmetered}|${snap.ssid}|${snap.bssid}|${snap.locationEnabled}"
            val changed = sig != lastWifiSignature
            if (changed) {
                lastWifiSignature = sig
                _networkChangeTicks.value = _networkChangeTicks.value + 1L
            }
            if (checkDispatch && snap.hasInternet && snap.isWifiConnected) {
                dispatchPendingWifiChecksIfAllowed(appCtx)
            }
        }

        val defaultCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetworkStateChanged(checkDispatch = true)
            override fun onLost(network: Network) = onNetworkStateChanged(checkDispatch = false)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                onNetworkStateChanged(checkDispatch = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        }

        val wifiCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onNetworkStateChanged(checkDispatch = true)
            override fun onLost(network: Network) = onNetworkStateChanged(checkDispatch = false)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                onNetworkStateChanged(checkDispatch = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        }

        val defaultRegistered = runCatching {
            cm.registerDefaultNetworkCallback(defaultCallback)
            true
        }.getOrDefault(false)

        val wifiRegistered = runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, wifiCallback)
            true
        }.getOrDefault(false)

        if (!defaultRegistered && !wifiRegistered) {
            wifiMonitorRegistered.set(false)
        }
    }

    /** Manually bumps [networkChangeTicks] (e.g. after Location or Observe settings change). */
    fun notifyNetworkStateRefresh(context: Context) {
        val snap = readCurrentWifi(context.applicationContext)
        lastWifiSignature =
            "${snap.hasInternet}|${snap.isWifiConnected}|${snap.isUnmetered}|${snap.ssid}|${snap.bssid}|${snap.locationEnabled}"
        _networkChangeTicks.value = _networkChangeTicks.value + 1L
    }

    fun enqueueObserveWork(
        context: Context,
        sourceId: Long,
        initialDelayMs: Long = 800L,
        replaceExisting: Boolean = false,
    ) {
        val appCtx = context.applicationContext
        val builder = OneTimeWorkRequestBuilder<ObserveSourceWorker>()
            .addTag("observeSources")
            .addTag(sourceId.toString())
            .setConstraints(buildWorkConstraints(appCtx, sourceId))
            .setInputData(Data.Builder().putLong("id", sourceId).build())
        if (initialDelayMs > 0L) {
            builder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
        }
        WorkManager.getInstance(appCtx).enqueueUniqueWork(
            "OBSERVE$sourceId",
            if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            builder.build(),
        )
    }

    /**
     * Checks all active Observe sources and immediately enqueues any that were waiting for Wi-Fi
     * (or became overdue while off-network) if the current network satisfies their policy.
     */
    fun dispatchPendingWifiChecksIfAllowed(context: Context) {
        val appCtx = context.applicationContext
        reconcileScope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                val sources = DBManager.getInstance(appCtx).observeSourcesDao.getAllSources()
                for (src in sources) {
                    if (src.status != ObserveSourcesRepository.SourceStatus.ACTIVE || src.hasReachedEnd(now)) {
                        continue
                    }
                    if (!isSourcePendingOrOverdue(appCtx, src, now)) continue
                    val gate = evaluateNetworkForRun(appCtx, src.id)
                    if (!gate.allowed) continue
                    val prevDispatch = lastAutoDispatchMs[src.id] ?: 0L
                    if (now - prevDispatch < DISPATCH_DEBOUNCE_MS) continue
                    lastAutoDispatchMs[src.id] = now
                    enqueueObserveWork(appCtx, src.id, initialDelayMs = 500L, replaceExisting = false)
                }
                // CRIT-07: Wake any parked Vault Observe downloads now that Wi-Fi is back.
                com.deniscerri.ytdl.vault.download.VaultDownloadQueue.resumeWaitingForWifiJobs(appCtx)
            }
        }
    }

    fun isSourcePendingOrOverdue(
        context: Context,
        item: ObserveSourcesItem,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (isPendingWifiCheck(context, item.id)) return true
        val lastCheck = getLastCheckTimeMs(context, item.id)
        if (lastCheck > 0L) {
            val intervalMs = estimateIntervalMillis(item)
            if (nowMs - lastCheck >= intervalMs) return true
        } else if (item.runCount == 0 && item.startsTime in 1L..nowMs) {
            return true
        }
        return false
    }

    private fun estimateIntervalMillis(item: ObserveSourcesItem): Long {
        val n = item.everyNr.coerceAtLeast(1).toLong()
        return when (item.everyCategory) {
            ObserveSourcesRepository.EveryCategory.MINUTE -> n * TimeUnit.MINUTES.toMillis(1)
            ObserveSourcesRepository.EveryCategory.HOUR -> n * TimeUnit.HOURS.toMillis(1)
            ObserveSourcesRepository.EveryCategory.DAY -> n * TimeUnit.DAYS.toMillis(1)
            ObserveSourcesRepository.EveryCategory.WEEK -> n * TimeUnit.DAYS.toMillis(7)
            ObserveSourcesRepository.EveryCategory.MONTH -> n * TimeUnit.DAYS.toMillis(30)
        }
    }

    /**
     * Cancels any queued Observe WorkManager jobs holding stale network constraints and
     * re-arms alarms for active sources so policy changes take effect immediately.
     */
    fun reconcilePendingObserveWork(context: Context) {
        val appCtx = context.applicationContext
        reconcileScope.launch {
            runCatching {
                val wm = WorkManager.getInstance(appCtx)
                val scheduler = ObserveAlarmScheduler(appCtx)
                val nm = NotificationManagerCompat.from(appCtx)
                val sources = DBManager.getInstance(appCtx).observeSourcesDao.getAllSources()
                sources.forEach { src ->
                    wm.cancelUniqueWork("OBSERVE${src.id}")
                    runCatching { nm.cancel(notificationIdForSource(src.id)) }
                    if (src.status == ObserveSourcesRepository.SourceStatus.ACTIVE && !src.hasReachedEnd()) {
                        scheduler.schedule(src)
                    }
                }
                notifyNetworkStateRefresh(appCtx)
                dispatchPendingWifiChecksIfAllowed(appCtx)
            }
        }
    }

    private fun defaultPrefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    private fun metaPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_SOURCE_META, Context.MODE_PRIVATE)

    private fun syncedIdsPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_SYNCED_IDS, Context.MODE_PRIVATE)

    // -------------------------------------------------------------------------
    // Watch Later & Canonical ID Helpers
    // -------------------------------------------------------------------------

    fun isWatchLaterUrl(url: String?): Boolean {
        val raw = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (raw.isBlank()) return false
        if (raw == ":ytwatchlater" || raw == "wl") return true
        return raw.contains("youtube.com") &&
            (raw.contains("list=wl") && (raw.endsWith("list=wl") || raw.contains("list=wl&") || raw.contains("list=wl#")))
    }

    fun canonicalVideoKey(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return ""
        val ytId = runCatching { trimmed.getIDFromYoutubeURL() }.getOrNull()?.takeIf { it.isNotBlank() }
        if (ytId != null) return "yt:$ytId"
        return runCatching {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.removePrefix("m.") ?: ""
            val path = uri.path.orEmpty().trimEnd('/')
            val v = uri.getQueryParameter("v")
            if (!v.isNullOrBlank()) "yt:$v"
            else "$host$path"
        }.getOrDefault(trimmed.lowercase(Locale.ROOT))
    }

    fun isAlreadySynced(
        context: Context,
        sourceId: Long,
        url: String,
        isWatchLater: Boolean,
    ): Boolean {
        val key = canonicalVideoKey(url)
        if (key.isBlank()) return false
        val prefs = syncedIdsPrefs(context)
        val sourceSet = prefs.getStringSet("src_$sourceId", emptySet()).orEmpty()
        if (key in sourceSet) return true
        if (isWatchLater) {
            val wlSet = prefs.getStringSet(KEY_WATCH_LATER_IDS, emptySet()).orEmpty()
            if (key in wlSet) return true
        }
        return false
    }

    fun markSynced(
        context: Context,
        sourceId: Long,
        urls: Collection<String>,
        isWatchLater: Boolean,
    ) {
        if (urls.isEmpty()) return
        val keys = urls.mapNotNull { canonicalVideoKey(it).takeIf(String::isNotBlank) }
        if (keys.isEmpty()) return
        val prefs = syncedIdsPrefs(context)
        val updatedSource = HashSet(prefs.getStringSet("src_$sourceId", emptySet()).orEmpty())
        updatedSource.addAll(keys)
        prefs.edit {
            putStringSet("src_$sourceId", updatedSource)
            if (isWatchLater) {
                val updatedWl = HashSet(prefs.getStringSet(KEY_WATCH_LATER_IDS, emptySet()).orEmpty())
                updatedWl.addAll(keys)
                putStringSet(KEY_WATCH_LATER_IDS, updatedWl)
            }
        }
    }

    fun clearSyncedForSource(context: Context, sourceId: Long, isWatchLater: Boolean) {
        val prefs = syncedIdsPrefs(context)
        val sourceKeys = prefs.getStringSet("src_$sourceId", emptySet()).orEmpty()
        prefs.edit {
            remove("src_$sourceId")
            if (isWatchLater && sourceKeys.isNotEmpty()) {
                val updatedWl = HashSet(prefs.getStringSet(KEY_WATCH_LATER_IDS, emptySet()).orEmpty())
                updatedWl.removeAll(sourceKeys)
                putStringSet(KEY_WATCH_LATER_IDS, updatedWl)
            }
        }
    }

    fun getWatchLaterSyncedCount(context: Context): Int =
        syncedIdsPrefs(context).getStringSet(KEY_WATCH_LATER_IDS, emptySet())?.size ?: 0

    fun clearWatchLaterSyncedIds(context: Context) {
        syncedIdsPrefs(context).edit { remove(KEY_WATCH_LATER_IDS) }
    }

    // -------------------------------------------------------------------------
    // Global Observe Defaults & Per-Source Overrides
    // -------------------------------------------------------------------------

    fun getDefaultNetworkMode(context: Context): ObserveNetworkMode {
        val prefs = defaultPrefs(context)
        val saved = prefs.getString(KEY_NETWORK_MODE, null)
        if (!saved.isNullOrBlank()) return ObserveNetworkMode.fromPref(saved)
        return ObserveNetworkMode.UNMETERED_WIFI
    }

    fun getHomeWifiSsid(context: Context): String =
        defaultPrefs(context).getString(KEY_HOME_WIFI_SSID, "").orEmpty().trim()

    fun getHomeWifiBssid(context: Context): String =
        defaultPrefs(context).getString(KEY_HOME_WIFI_BSSID, "").orEmpty().trim()

    fun clearSavedHomeWifi(context: Context) {
        defaultPrefs(context).edit {
            remove(KEY_HOME_WIFI_SSID)
            remove(KEY_HOME_WIFI_BSSID)
        }
    }

    fun isFallbackAnyUnmeteredEnabled(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_FALLBACK_ANY_UNMETERED, false)

    fun isBatteryNotLowRequired(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_REQUIRES_BATTERY_NOT_LOW, true)

    fun isFlatPlaylistEnabled(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_FLAT_PLAYLIST, true)

    fun isDefaultCookiesEnabled(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_USE_COOKIES, true)

    fun isDefaultOnlyNewUploads(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_DEFAULT_ONLY_NEW, true)

    fun isDefaultVaultTarget(context: Context): Boolean =
        defaultPrefs(context).getBoolean(KEY_DEFAULT_VAULT_TARGET, false)

    fun getDefaultInterval(context: Context): Pair<Int, ObserveSourcesRepository.EveryCategory> {
        val hours = defaultPrefs(context).getString(KEY_DEFAULT_INTERVAL_HOURS, "2")?.toIntOrNull() ?: 2
        return if (hours >= 24) {
            1 to ObserveSourcesRepository.EveryCategory.DAY
        } else {
            hours.coerceIn(1, 23) to ObserveSourcesRepository.EveryCategory.HOUR
        }
    }

    fun getDefaultDownloadType(context: Context): DownloadType {
        return when (defaultPrefs(context).getString(KEY_DEFAULT_DOWNLOAD_TYPE, "video")) {
            "audio" -> DownloadType.audio
            "command" -> DownloadType.command
            else -> DownloadType.video
        }
    }

    fun getSourceNetworkModeOverride(context: Context, sourceId: Long): ObserveNetworkMode? {
        if (sourceId <= 0L) return null
        val raw = metaPrefs(context).getString("net_mode_$sourceId", null)
        return raw?.takeIf { it.isNotBlank() }?.let { ObserveNetworkMode.fromPref(it) }
    }

    fun setSourceNetworkModeOverride(context: Context, sourceId: Long, mode: ObserveNetworkMode?) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            if (mode == null) remove("net_mode_$sourceId")
            else putString("net_mode_$sourceId", mode.prefValue)
        }
    }

    fun getEffectiveNetworkMode(context: Context, sourceId: Long): ObserveNetworkMode =
        getSourceNetworkModeOverride(context, sourceId) ?: getDefaultNetworkMode(context)

    fun getSourceUseCookies(context: Context, sourceId: Long, url: String): Boolean {
        if (isWatchLaterUrl(url)) return true
        if (sourceId > 0L && metaPrefs(context).contains("use_cookies_$sourceId")) {
            return metaPrefs(context).getBoolean("use_cookies_$sourceId", isDefaultCookiesEnabled(context))
        }
        return isDefaultCookiesEnabled(context)
    }

    fun setSourceUseCookies(context: Context, sourceId: Long, enabled: Boolean?) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            if (enabled == null) remove("use_cookies_$sourceId")
            else putBoolean("use_cookies_$sourceId", enabled)
        }
    }

    fun getLastSkipReason(context: Context, sourceId: Long): String? {
        if (sourceId <= 0L) return null
        return metaPrefs(context).getString("last_skip_$sourceId", null)?.takeIf { it.isNotBlank() }
    }

    fun setLastSkipReason(context: Context, sourceId: Long, reason: String?) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            if (reason.isNullOrBlank()) remove("last_skip_$sourceId")
            else putString("last_skip_$sourceId", reason)
        }
    }

    fun isPendingWifiCheck(context: Context, sourceId: Long): Boolean {
        if (sourceId <= 0L) return false
        return metaPrefs(context).getBoolean("pending_wifi_$sourceId", false)
    }

    fun markPendingWifiCheck(context: Context, sourceId: Long, reason: String? = null) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            putBoolean("pending_wifi_$sourceId", true)
            if (!reason.isNullOrBlank()) {
                putString("last_skip_$sourceId", reason)
            }
        }
    }

    fun clearPendingWifiCheck(context: Context, sourceId: Long) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            remove("pending_wifi_$sourceId")
        }
    }

    fun getLastCheckTimeMs(context: Context, sourceId: Long): Long {
        if (sourceId <= 0L) return 0L
        return metaPrefs(context).getLong("last_check_ms_$sourceId", 0L)
    }

    fun markCheckedNow(context: Context, sourceId: Long, nowMs: Long = System.currentTimeMillis()) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            putLong("last_check_ms_$sourceId", nowMs)
            remove("pending_wifi_$sourceId")
            remove("last_skip_$sourceId")
        }
    }

    fun clearSourceMeta(context: Context, sourceId: Long) {
        if (sourceId <= 0L) return
        metaPrefs(context).edit {
            remove("net_mode_$sourceId")
            remove("use_cookies_$sourceId")
            remove("last_skip_$sourceId")
            remove("pending_wifi_$sourceId")
            remove("last_check_ms_$sourceId")
        }
        syncedIdsPrefs(context).edit { remove("src_$sourceId") }
    }

    fun clearAllSourceMeta(context: Context) {
        metaPrefs(context).edit { clear() }
    }

    fun resetObserveSettings(context: Context) {
        defaultPrefs(context).edit {
            remove(KEY_NETWORK_MODE)
            remove(KEY_HOME_WIFI_SSID)
            remove(KEY_HOME_WIFI_BSSID)
            remove(KEY_FALLBACK_ANY_UNMETERED)
            remove(KEY_REQUIRES_BATTERY_NOT_LOW)
            remove(KEY_DEFAULT_INTERVAL_HOURS)
            remove(KEY_DEFAULT_DOWNLOAD_TYPE)
            remove(KEY_DEFAULT_VAULT_TARGET)
            remove(KEY_USE_COOKIES)
            remove(KEY_FLAT_PLAYLIST)
            remove(KEY_DEFAULT_ONLY_NEW)
        }
    }

    fun buildSettingsSummary(context: Context): String {
        val mode = getDefaultNetworkMode(context)
        val netLabel = when (mode) {
            ObserveNetworkMode.HOME_WIFI -> {
                val ssid = getHomeWifiSsid(context)
                if (ssid.isNotBlank()) "Home Wi-Fi ($ssid)" else "Home Wi-Fi"
            }
            ObserveNetworkMode.UNMETERED_WIFI -> "Unmetered Wi-Fi"
            ObserveNetworkMode.ANY -> "Any network"
        }
        val hours = defaultPrefs(context).getString(KEY_DEFAULT_INTERVAL_HOURS, "2")?.toIntOrNull() ?: 2
        val intervalLabel = if (hours >= 24) "Daily" else "Every ${hours}h"
        val stealth = runCatching {
            com.deniscerri.ytdl.vault.VaultRepository.isStealthEnabled(context)
        }.getOrDefault(false)
        val targetLabel = if (isDefaultVaultTarget(context) && !stealth) " · Private Vault" else ""
        return "$netLabel · $intervalLabel$targetLabel"
    }

    /**
     * Live connection status for the top "Observe Network & Defaults" banner.
     * Returns `(isWaiting, statusText)`.
     */
    fun buildLiveBannerStatus(context: Context): Pair<Boolean, String> {
        val gate = evaluateNetworkForRun(context, sourceId = 0L)
        if (!gate.allowed) {
            val mode = getDefaultNetworkMode(context)
            val snap = readCurrentWifi(context)
            val waitText = when {
                mode == ObserveNetworkMode.HOME_WIFI && (!snap.isWifiConnected || !snap.isUnmetered) -> {
                    val ssid = getHomeWifiSsid(context)
                    if (ssid.isNotBlank()) "Waiting for Wi-Fi ($ssid) · checks on connect"
                    else "Waiting for Home Wi-Fi · checks on connect"
                }
                mode == ObserveNetworkMode.UNMETERED_WIFI && (!snap.isWifiConnected || !snap.isUnmetered) ->
                    "Waiting for Wi-Fi · checks on connect"
                else -> gate.reason ?: "Waiting for Wi-Fi"
            }
            return true to waitText
        }
        val mode = getDefaultNetworkMode(context)
        val readyText = when (mode) {
            ObserveNetworkMode.HOME_WIFI -> {
                val ssid = getHomeWifiSsid(context)
                if (ssid.isNotBlank()) "Connected to $ssid · ready to check" else "Connected to Wi-Fi · ready to check"
            }
            ObserveNetworkMode.UNMETERED_WIFI -> "Connected to Wi-Fi · ready to check"
            ObserveNetworkMode.ANY -> "Connected · ready to check"
        }
        return false to readyText
    }

    /**
     * Short live waiting label for an individual Observe source card when the current network does
     * not satisfy that source's Wi-Fi/network policy, or `null` when allowed to check right now.
     */
    fun buildCardWaitLabel(context: Context, sourceId: Long): String? {
        val gate = evaluateNetworkForRun(context, sourceId)
        if (gate.allowed) return null
        val mode = getEffectiveNetworkMode(context, sourceId)
        val snap = readCurrentWifi(context)
        return when (mode) {
            ObserveNetworkMode.HOME_WIFI -> {
                if (!snap.isWifiConnected || !snap.isUnmetered) {
                    val ssid = getHomeWifiSsid(context)
                    if (ssid.isNotBlank()) "Waiting for Wi-Fi ($ssid)" else "Waiting for Home Wi-Fi"
                } else {
                    gate.reason ?: "Waiting for Home Wi-Fi"
                }
            }
            ObserveNetworkMode.UNMETERED_WIFI -> "Waiting for Wi-Fi"
            ObserveNetworkMode.ANY -> "Waiting for internet"
        }
    }

    // -------------------------------------------------------------------------
    // Cookie Readiness Probe
    // -------------------------------------------------------------------------

    fun hasCookiesConfigured(context: Context): Boolean {
        val appCtx = context.applicationContext
        val prefs = defaultPrefs(appCtx)
        if (prefs.getBoolean(YouTubeSessionEngine.PREF_YOUTUBE_ACCOUNT_COOKIES, false) &&
            YouTubeSessionEngine.hasValidSession()
        ) {
            return true
        }
        val master = File(appCtx.cacheDir, "cookies.txt")
        if (master.exists() && master.length() > 32L) return true
        return runCatching {
            DBManager.getInstance(appCtx).cookieDao.getAllEnabledCookies().any { it.content.isNotBlank() }
        }.getOrDefault(false)
    }

    // -------------------------------------------------------------------------
    // Android 9+ Wi-Fi, Location Permission & WorkManager Constraints
    // -------------------------------------------------------------------------

    fun isLocationPermissionGranted(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (fine) return true
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    fun isBackgroundLocationGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    fun readCurrentWifi(context: Context): ObserveWifiSnapshot {
        val appCtx = context.applicationContext
        val locPerm = isLocationPermissionGranted(appCtx)
        val locOn = isLocationEnabled(appCtx)
        val bgLoc = isBackgroundLocationGranted(appCtx)

        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isUnmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true ||
            (cm != null && !cm.isActiveNetworkMetered && isWifi)

        var ssid: String? = null
        var bssid: String? = null
        if (isWifi) {
            runCatching {
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val info = wm?.connectionInfo
                if (info != null) {
                    val rawSsid = info.ssid?.trim()?.removePrefix("\"")?.removeSuffix("\"")
                    if (!rawSsid.isNullOrBlank() &&
                        !rawSsid.equals("<unknown ssid>", ignoreCase = true) &&
                        rawSsid != "0x"
                    ) {
                        ssid = rawSsid
                    }
                    val rawBssid = info.bssid?.trim()?.lowercase(Locale.ROOT)
                    if (!rawBssid.isNullOrBlank() &&
                        rawBssid != INVALID_BSSID_ZERO &&
                        rawBssid != INVALID_BSSID_PLACEHOLDER
                    ) {
                        bssid = rawBssid
                    }
                }
            }
        }

        return ObserveWifiSnapshot(
            hasInternet = hasInternet,
            isWifiConnected = isWifi,
            isUnmetered = isUnmetered,
            ssid = ssid,
            bssid = bssid,
            locationPermissionGranted = locPerm,
            locationEnabled = locOn,
            backgroundLocationGranted = bgLoc,
        )
    }

    fun saveCurrentHomeWifi(context: Context): Result<Pair<String, String>> {
        val snap = readCurrentWifi(context)
        if (!snap.isWifiConnected) {
            return Result.failure(IllegalStateException("Connect to your Home Wi-Fi first"))
        }
        if (!snap.locationPermissionGranted) {
            return Result.failure(IllegalStateException("Location permission is required to read Wi-Fi name"))
        }
        if (!snap.locationEnabled) {
            return Result.failure(IllegalStateException("Turn ON device Location to read Wi-Fi SSID on Android 9+"))
        }
        val ssid = snap.ssid
        if (ssid.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Could not read Wi-Fi SSID (ensure Location is ON)"))
        }
        val bssid = snap.bssid.orEmpty()
        defaultPrefs(context).edit {
            putString(KEY_HOME_WIFI_SSID, ssid)
            putString(KEY_HOME_WIFI_BSSID, bssid)
            putString(KEY_NETWORK_MODE, ObserveNetworkMode.HOME_WIFI.prefValue)
        }
        return Result.success(ssid to bssid)
    }

    /**
     * WorkManager constraints applied to Observe source runs.
     * Enforces [NetworkType.UNMETERED] for Wi-Fi modes so walking out of the house immediately halts
     * the worker without burning mobile data.
     */
    fun buildWorkConstraints(context: Context, sourceId: Long): Constraints {
        val mode = getEffectiveNetworkMode(context, sourceId)
        val networkType = when (mode) {
            ObserveNetworkMode.UNMETERED_WIFI,
            ObserveNetworkMode.HOME_WIFI -> NetworkType.UNMETERED
            ObserveNetworkMode.ANY -> NetworkType.CONNECTED
        }
        return Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresBatteryNotLow(isBatteryNotLowRequired(context))
            .build()
    }

    /**
     * Runs BEFORE any yt-dlp / network fetch in [com.deniscerri.ytdl.work.background.ObserveSourceWorker].
     * Guarantees zero traffic unless the active network satisfies the user's policy (including
     * exact Home Wi-Fi BSSID / SSID verification).
     */
    fun evaluateNetworkForRun(context: Context, sourceId: Long): ObserveNetworkGateResult {
        val snap = readCurrentWifi(context)
        if (!snap.hasInternet) {
            return ObserveNetworkGateResult(false, "Skipped · No internet connection")
        }

        val mode = getEffectiveNetworkMode(context, sourceId)
        return when (mode) {
            ObserveNetworkMode.ANY -> ObserveNetworkGateResult(true)

            ObserveNetworkMode.UNMETERED_WIFI -> {
                if (snap.isWifiConnected && snap.isUnmetered) {
                    ObserveNetworkGateResult(true)
                } else {
                    ObserveNetworkGateResult(false, "Waiting for unmetered Wi-Fi")
                }
            }

            ObserveNetworkMode.HOME_WIFI -> {
                val savedSsid = getHomeWifiSsid(context)
                val savedBssid = getHomeWifiBssid(context)
                val fallbackAny = isFallbackAnyUnmeteredEnabled(context)

                if (!snap.isWifiConnected || !snap.isUnmetered) {
                    val label = savedSsid.ifBlank { "Home Wi-Fi" }
                    return ObserveNetworkGateResult(false, "Waiting for $label")
                }

                if (savedSsid.isBlank() && savedBssid.isBlank()) {
                    return if (fallbackAny) {
                        ObserveNetworkGateResult(true)
                    } else {
                        ObserveNetworkGateResult(false, "Home Wi-Fi not configured")
                    }
                }

                val canReadWifiId = snap.locationPermissionGranted &&
                    snap.locationEnabled &&
                    (!snap.ssid.isNullOrBlank() || !snap.bssid.isNullOrBlank())

                if (!canReadWifiId) {
                    return if (fallbackAny) {
                        ObserveNetworkGateResult(true)
                    } else {
                        ObserveNetworkGateResult(false, "Enable Location to verify Home Wi-Fi")
                    }
                }

                val bssidMatched = savedBssid.isNotBlank() &&
                    !snap.bssid.isNullOrBlank() &&
                    savedBssid.equals(snap.bssid, ignoreCase = true)
                val ssidMatched = savedSsid.isNotBlank() &&
                    !snap.ssid.isNullOrBlank() &&
                    savedSsid == snap.ssid

                val matched = if (savedBssid.isNotBlank() && !snap.bssid.isNullOrBlank()) {
                    bssidMatched
                } else {
                    ssidMatched
                }

                if (matched) {
                    ObserveNetworkGateResult(true)
                } else {
                    val cur = snap.ssid ?: "other Wi-Fi"
                    val target = savedSsid.ifBlank { savedBssid }
                    ObserveNetworkGateResult(false, "On '$cur' · waiting for '$target'")
                }
            }
        }
    }
}
