package com.deniscerri.ytdl

import android.app.Application
import android.os.Build
import android.webkit.WebView
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.ExecuteException
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import com.deniscerri.ytdl.util.CrashListener
import com.deniscerri.ytdl.util.EphemeralCookieExporter
import com.deniscerri.ytdl.util.Extensions.hasReachedEnd
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.ObserveAlarmScheduler
import com.deniscerri.ytdl.util.ObserveNetworkGuard
import com.deniscerri.ytdl.util.ThemeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch


class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this

        // Guard isolated child processes (:cb, :incognito_process, and GeckoView content/GPU/socket
        // child processes) BEFORE initializing Room, WorkManager, RuntimeManager, or crash-log DB.
        val processName = getProcessNameImpl()
        if (processName != packageName) {
            if (processName.endsWith(":incognito_process") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WebView.setDataDirectorySuffix("incognito_store")
                ThemeUtil.init(this)
                com.deniscerri.ytdl.ui.compose.theme.ThemeController.init(this)
                return
            }
            if (processName.endsWith(":cb")) {
                ThemeUtil.init(this)
                com.deniscerri.ytdl.ui.compose.theme.ThemeController.init(this)
                runCatching { com.deniscerri.ytdl.cb.CbStorage.scrubEphemeralGeckoDir(this) }
                return
            }
            // GeckoView helper child processes (:tab*, :gpu, :socket, :media, etc.) need zero app init.
            return
        }

        CrashListener.install(this)
        CrashListener.importPendingCrashLogs(this)

        val sharedPreferences =  PreferenceManager.getDefaultSharedPreferences(this@App)
        setDefaultValues()
        ThemeUtil.init(this)
        com.deniscerri.ytdl.ui.compose.theme.ThemeController.init(this)

        applicationScope = CoroutineScope(SupervisorJob() + CrashListener.coroutineExceptionHandler)

        // 1. Vault, Confidential Browser & ephemeral cookie startup recovery (preserves M-07/R-05 barrier for vault ops).
        com.deniscerri.ytdl.cb.CbDownloadDispatcher.register()
        applicationScope.launch(Dispatchers.IO) {
            try {
                EphemeralCookieExporter.cleanOrphanedEphemeralFiles(this@App)
                com.deniscerri.ytdl.cb.CbStorage.scrubEphemeralGeckoDir(this@App)
                com.deniscerri.ytdl.vault.VaultStorage.runStartupRecoveryOnce(this@App)
                com.deniscerri.ytdl.vault.VaultRepository.checkpointWipes(this@App)
                DBManager.getInstance(this@App).downloadDao.deleteAllVaultDownloads()
            } catch (e: Exception) {
                CrashListener.recordNonFatal("AppStartupVault", e)
            }
        }

        // 2. Notification channels, version stamp & runtime initialization (independent of vault recovery).
        applicationScope.launch(Dispatchers.IO) {
            try {
                createNotificationChannels()
                initLibraries()

                val appVer = sharedPreferences.getString("version", "")!!
                if (appVer.isEmpty() || appVer != BuildConfig.VERSION_NAME) {
                    sharedPreferences.edit(commit = true) {
                        putString("version", BuildConfig.VERSION_NAME)
                    }
                }
            } catch (e: Exception) {
                CrashListener.recordNonFatal("AppStartupRuntime", e)
            }
        }

        // 3. Observe alarms, Wi-Fi reconnect guard & throttled YouTube session check (independent).
        applicationScope.launch(Dispatchers.IO) {
            try {
                val db = DBManager.getInstance(this@App)
                val scheduler = ObserveAlarmScheduler(this@App)
                db.observeSourcesDao.getAllSources()
                    .filter { it.status == ObserveSourcesRepository.SourceStatus.ACTIVE && !it.hasReachedEnd() }
                    .forEach { scheduler.schedule(it) }         // idempotent: FLAG_UPDATE_CURRENT updates in place
                ObserveNetworkGuard.registerWifiReconnectMonitor(this@App)
                ObserveNetworkGuard.dispatchPendingWifiChecksIfAllowed(this@App)

                // Quietly verify or rotate the persistent YouTube session if the user enabled it.
                // The orchestrator performs the cookie check, status bookkeeping and throttling;
                // this never blocks the UI or clears a healthy session.
                com.deniscerri.ytdl.core.SessionOrchestrator.runStartupCookieCheck(this@App)
            } catch (e: Exception) {
                CrashListener.recordNonFatal("AppStartupObserve", e)
            }
        }
    }
    @Throws(ExecuteException::class)
    private fun initLibraries() {
        RuntimeManager.getInstance().init(this)
    }

    private fun setDefaultValues(){
        val SPL = 1
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        if (sp.getInt("spl", 0) != SPL) {
            com.deniscerri.ytdl.util.DefaultPreferences.apply(this, force = false)
            sp.edit().putInt("spl", SPL).apply()
        }
    }

    private fun createNotificationChannels() {
        val notificationUtil = NotificationUtil(this)
        notificationUtil.createNotificationChannel()
    }

    private fun getProcessNameImpl() : String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return getProcessName()
        }
        return runCatching {
            java.io.File("/proc/self/cmdline")
                .readText(Charsets.UTF_8)
                .trim('\u0000', ' ', '\n', '\r')
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (!com.deniscerri.ytdl.vault.VaultSessionManager.shouldDeferTrimMemoryLock()) {
                com.deniscerri.ytdl.vault.VaultSessionManager.lockAndZeroize()
            }
            com.deniscerri.ytdl.ui.compose.components.DownloadPreviewMemoryCache.clear()
        }
    }

    companion object {
        private const val TAG = "App"
        private lateinit var applicationScope: CoroutineScope
        lateinit var instance: App
    }
}