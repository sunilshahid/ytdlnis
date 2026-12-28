package com.deniscerri.ytdl.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.LogItem
import com.deniscerri.ytdl.playback.PlaybackController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Robust crash & non-fatal bug logging engine:
 * - Installed once in [com.deniscerri.ytdl.App.onCreate] with applicationContext (no Activity leak,
 *   no handler stacking).
 * - Synchronously writes complete diagnostics (exception class, full nested cause chain, thread,
 *   device/OS/app build, heap stats, playback state, breadcrumbs, and bounded logcat tail) to
 *   `filesDir/crash_logs/<file>.log` with `fd.sync()` BEFORE chaining to Android's kill handler so fatal
 *   crashes are never lost to async coroutine races or SQLite locks/OOM.
 * - Imports pending crash files and API 30+ [ApplicationExitInfo] records (native SIGABRT/SIGSEGV,
 *   ANRs, OOM kills) into the Room `logs` table on next launch so they appear in Download/Bug Logs.
 */
class CrashListener(context: Context) : Thread.UncaughtExceptionHandler {
    private val appContext: Context = context.applicationContext
    private val defaultHandler: Thread.UncaughtExceptionHandler? =
        Thread.getDefaultUncaughtExceptionHandler()

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (!handlingCrash.compareAndSet(false, true)) {
            defaultHandler?.uncaughtException(thread, throwable)
            return
        }

        // Always lock & zeroize Vault first, guarded so nothing blocks crash persistence
        runCatching { com.deniscerri.ytdl.vault.VaultSessionManager.lockAndZeroize() }
        runCatching { com.deniscerri.ytdl.vault.download.VaultDownloadQueue.clearInMemoryState() }
        runCatching { com.deniscerri.ytdl.vault.ingest.VaultPendingDownloadStore.clearAll() }

        val fullTrace = runCatching { throwable.stackTraceToString() }
            .getOrElse { "${throwable.javaClass.name}: ${throwable.message.orEmpty()}" }
        val currentProc = currentProcessName()
        val isSensitive = isSensitiveProcessName(currentProc) || isVaultSensitiveText(fullTrace)

        if (!isSensitive) {
            runCatching {
                Log.e(TAG, "FATAL EXCEPTION in thread ${thread.name}", throwable)
                val report = buildReport(
                    kind = "FATAL CRASH",
                    tag = thread.name,
                    throwable = throwable,
                    fullTrace = fullTrace,
                    includeLogcat = true,
                )
                writeCrashFileSync(appContext, "fatal", throwable.javaClass.simpleName, report)
            }
        }

        try {
            defaultHandler?.uncaughtException(thread, throwable)
                ?: android.os.Process.killProcess(android.os.Process.myPid())
        } finally {
            handlingCrash.set(false)
        }
    }

    fun registerExceptionHandler() {
        install(appContext)
    }

    companion object {
        private const val TAG = "CrashListener"
        private const val CRASH_DIR = "crash_logs"
        private const val PREF_LAST_EXIT_TS = "crash_reporter_last_exit_info_ts"
        private const val MAX_BREADCRUMBS = 40
        private const val MAX_STORED_FILES = 25

        private val installed = AtomicBoolean(false)
        private val handlingCrash = AtomicBoolean(false)
        private val breadcrumbLock = Any()
        private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)
        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
            recordNonFatal("CoroutineUncaught", throwable)
        }

        @Volatile
        private var cachedAppContext: Context? = null

        fun install(context: Context) {
            val app = context.applicationContext
            cachedAppContext = app
            if (!installed.compareAndSet(false, true)) return
            val existing = Thread.getDefaultUncaughtExceptionHandler()
            if (existing is CrashListener) return
            Thread.setDefaultUncaughtExceptionHandler(CrashListener(app))
            breadcrumb("CrashListener installed (v${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE})")
        }

        fun breadcrumb(event: String) {
            val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            val entry = "$ts  $event"
            synchronized(breadcrumbLock) {
                if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                    breadcrumbs.removeFirst()
                }
                breadcrumbs.addLast(entry)
            }
        }

        fun clearBreadcrumbs() {
            synchronized(breadcrumbLock) {
                breadcrumbs.clear()
            }
        }

        fun recordNonFatal(tag: String, throwable: Throwable, extra: String? = null) {
            if (isSensitiveProcessName(currentProcessName())) return
            val app = cachedAppContext ?: return
            val fullTrace = runCatching { throwable.stackTraceToString() }
                .getOrElse { "${throwable.javaClass.name}: ${throwable.message.orEmpty()}" }
            if (isVaultSensitiveText(fullTrace) || isVaultSensitiveText(tag) || isVaultSensitiveText(extra.orEmpty())) {
                return
            }
            Log.e(TAG, "Non-fatal [$tag]: ${throwable.message}", throwable)
            breadcrumb("NON_FATAL [$tag]: ${throwable.javaClass.simpleName}: ${throwable.message.orEmpty().take(120)}")
            ioScope.launch {
                runCatching {
                    val report = buildReport(
                        kind = "NON-FATAL ERROR",
                        tag = tag,
                        throwable = throwable,
                        fullTrace = fullTrace,
                        includeLogcat = false,
                        extra = extra,
                    )
                    insertLogItem(
                        app,
                        title = "APP ERROR — $tag (${throwable.javaClass.simpleName})",
                        content = report,
                    )
                }
            }
        }

        /**
         * Imports synchronously persisted fatal crash files and API 30+ [ApplicationExitInfo]
         * native crash / ANR records into the Room `logs` table so users can view/export them.
         */
        fun importPendingCrashLogs(context: Context) {
            val app = context.applicationContext
            cachedAppContext = app
            ioScope.launch {
                runCatching { importCrashFiles(app) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching { importHistoricalExitReasons(app) }
                }
            }
        }

        private suspend fun importCrashFiles(app: Context) {
            val dir = File(app.filesDir, CRASH_DIR)
            if (!dir.isDirectory) return
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }
                ?.sortedBy { it.lastModified() }
                .orEmpty()
            for (file in files) {
                val content = runCatching { file.readText() }.getOrNull().orEmpty()
                if (content.isBlank() || isVaultSensitiveText(content)) {
                    runCatching { com.deniscerri.ytdl.vault.VaultStorage.overwriteAndDelete(file) }
                    continue
                }
                val firstHeader = content.lineSequence()
                    .firstOrNull { it.startsWith("Exception:") }
                    ?.removePrefix("Exception:")
                    ?.trim()
                    ?.take(60)
                    ?: "Crash"
                val inserted = insertLogItem(
                    app,
                    title = "APP CRASH — $firstHeader",
                    content = content,
                    timestamp = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
                if (inserted) {
                    file.delete()
                }
            }
        }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
        private suspend fun importHistoricalExitReasons(app: Context) {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val prefs = PreferenceManager.getDefaultSharedPreferences(app)
            val lastTs = prefs.getLong(PREF_LAST_EXIT_TS, 0L)
            val reasons = runCatching { am.getHistoricalProcessExitReasons(app.packageName, 0, 10) }
                .getOrNull().orEmpty()
            var maxSeen = lastTs
            val relevant = reasons
                .filter { it.timestamp > lastTs }
                .filter {
                    it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        it.reason == ApplicationExitInfo.REASON_ANR ||
                        it.reason == ApplicationExitInfo.REASON_LOW_MEMORY
                }
                .sortedBy { it.timestamp }

            for (info in relevant) {
                if (info.timestamp > maxSeen) maxSeen = info.timestamp
                // HIGH-09: Entry-point process classification — never import crashes/ANRs/LMKs from
                // Confidential Browser (`:cb`), GeckoView child processes (`:tab*`, `:gpu`, etc.),
                // or `:incognito_process` into the public Room `logs` table.
                if (isSensitiveProcessName(info.processName)) {
                    continue
                }
                val reasonLabel = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY KILL"
                    else -> "EXIT ${info.reason}"
                }
                val traceSnippet = runCatching {
                    info.traceInputStream?.bufferedReader()?.use { reader ->
                        val buf = CharArray(16_384)
                        val n = reader.read(buf)
                        if (n > 0) String(buf, 0, n) else ""
                    }.orEmpty()
                }.getOrDefault("")
                if (isVaultSensitiveText(traceSnippet) || isVaultSensitiveText(info.description.orEmpty())) {
                    continue
                }
                val content = buildString {
                    appendLine("=== YTDLnis Extended $reasonLabel ===")
                    appendLine("Time: ${formatTimestamp(info.timestamp)}")
                    appendLine("Process: ${info.processName} (pid=${info.pid})")
                    appendLine("Status: ${info.status}  Importance: ${info.importance}")
                    appendLine("PSS: ${info.pss / 1024} MB  RSS: ${info.rss / 1024} MB")
                    appendLine("Description: ${info.description.orEmpty()}")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})")
                    if (traceSnippet.isNotBlank()) {
                        appendLine()
                        appendLine("--- Trace Snapshot ---")
                        appendLine(traceSnippet)
                    }
                }
                insertLogItem(
                    app,
                    title = "APP CRASH — $reasonLabel",
                    content = content,
                    timestamp = info.timestamp,
                )
            }
            if (maxSeen > lastTs) {
                prefs.edit().putLong(PREF_LAST_EXIT_TS, maxSeen).apply()
            }
        }

        private suspend fun insertLogItem(
            app: Context,
            title: String,
            content: String,
            timestamp: Long = System.currentTimeMillis(),
        ): Boolean = runCatching {
            val db = DBManager.getInstance(app)
            db.logDao.insert(
                LogItem(
                    id = 0L,
                    title = title,
                    content = content,
                    format = Format("", "", "", "", "", 0, "", "", "", "", "", ""),
                    downloadType = DownloadType.command,
                    downloadTime = timestamp,
                )
            )
            true
        }.getOrDefault(false)

        private fun writeCrashFileSync(app: Context, prefix: String, exName: String, content: String) {
            val dir = File(app.filesDir, CRASH_DIR)
            if (!dir.exists()) dir.mkdirs()
            val safeName = exName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "Exception" }
            val file = File(dir, "${prefix}_${System.currentTimeMillis()}_${safeName}.log")
            FileOutputStream(file).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            // Keep directory bounded
            val existing = dir.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
            if (existing.size > MAX_STORED_FILES) {
                existing.drop(MAX_STORED_FILES).forEach { runCatching { it.delete() } }
            }
        }

        private fun buildReport(
            kind: String,
            tag: String,
            throwable: Throwable,
            fullTrace: String,
            includeLogcat: Boolean,
            extra: String? = null,
        ): String {
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
            val maxMb = rt.maxMemory() / (1024 * 1024)
            val crumbs = synchronized(breadcrumbLock) { breadcrumbs.toList() }
            val isIncognito = cachedAppContext?.let {
                runCatching { PreferenceManager.getDefaultSharedPreferences(it).getBoolean("incognito", false) }
                    .getOrDefault(false)
            } ?: false

            val pbSummary = runCatching {
                val st = PlaybackController.state.value
                val item = st.currentItem
                if (item == null) {
                    "idle"
                } else {
                    val label = if (isIncognito) "<redacted-incognito>" else item.type.name
                    "playing=${st.playing}, type=$label, pos=${st.positionMs}/${st.durationMs}ms, queue=${st.queue.size}"
                }
            }.getOrDefault("unavailable")

            return buildString {
                appendLine("=== YTDLnis Extended $kind ===")
                appendLine("Time: ${formatTimestamp(System.currentTimeMillis())}")
                appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}/${BuildConfig.FLAVOR}]")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})")
                appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
                appendLine("Thread/Tag: $tag")
                appendLine("Heap: ${usedMb}MB / ${maxMb}MB")
                appendLine("Playback: $pbSummary")
                appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
                if (!extra.isNullOrBlank()) {
                    appendLine("Context: $extra")
                }
                appendLine()
                appendLine("--- Stack Trace (full cause chain) ---")
                appendLine(fullTrace)
                if (crumbs.isNotEmpty()) {
                    appendLine()
                    appendLine("--- Recent Breadcrumbs ---")
                    crumbs.forEach { appendLine(it) }
                }
                if (includeLogcat) {
                    val tail = captureLogcatTail()
                    if (tail.isNotBlank()) {
                        appendLine()
                        appendLine("--- Recent Logcat Tail ---")
                        appendLine(tail)
                    }
                }
            }
        }

        private val urlRedactionRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        private val storagePathRedactionRegex = Regex("""/(?:storage|data)/\S+""")

        internal fun isSensitiveProcessName(processName: String?): Boolean {
            val proc = processName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (proc.isEmpty()) return false
            val suffix = proc.substringAfter(':', "")
            if (suffix.isEmpty()) return false
            return suffix == "cb" ||
                suffix == "incognito_process" ||
                suffix.startsWith("tab") ||
                suffix.startsWith("isolatedtab") ||
                suffix.startsWith("gpu") ||
                suffix.startsWith("socket") ||
                suffix.startsWith("media") ||
                suffix.contains("gecko") ||
                suffix.contains("mozilla")
        }

        private fun currentProcessName(): String? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { android.app.Application.getProcessName() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
            return runCatching {
                File("/proc/self/cmdline").readText(Charsets.UTF_8).trim('\u0000', ' ', '\n', '\r')
            }.getOrNull()
        }

        internal fun isVaultSensitiveText(text: String): Boolean {
            if (text.isEmpty()) return false
            return text.contains(".vault.", ignoreCase = true) ||
                text.contains(".cb.", ignoreCase = true) ||
                text.contains(":cb", ignoreCase = true) ||
                text.contains("vault://", ignoreCase = true) ||
                text.contains("vault_tmp", ignoreCase = true) ||
                text.contains("no_backup/vault", ignoreCase = true) ||
                text.contains("no_backup/cb", ignoreCase = true) ||
                text.contains("cb_vault", ignoreCase = true) ||
                text.contains("cb_gecko", ignoreCase = true) ||
                text.contains("cbmeta_", ignoreCase = true) ||
                text.contains("VaultDownload", ignoreCase = true) ||
                text.contains("VaultActivity", ignoreCase = true) ||
                text.contains("VaultVideoPlayer", ignoreCase = true) ||
                text.contains("VaultImport", ignoreCase = true) ||
                text.contains("VaultCooldownCheckpointWorker", ignoreCase = true) ||
                text.contains("app_state_checkpoint", ignoreCase = true) ||
                text.contains("ConfidentialBrowser", ignoreCase = true) ||
                text.contains("CbDownload", ignoreCase = true) ||
                text.contains("CbKeyBridge", ignoreCase = true) ||
                text.contains("CbStorage", ignoreCase = true) ||
                text.contains("CbSession", ignoreCase = true) ||
                text.contains("CbGecko", ignoreCase = true) ||
                text.contains("geckoview", ignoreCase = true) ||
                text.contains("streamVault", ignoreCase = true) ||
                text.contains("VaultResolver", ignoreCase = true) ||
                text.contains("prepareVaultExtractor", ignoreCase = true) ||
                text.contains("media_sync", ignoreCase = true) ||
                text.contains("AppStartupVault", ignoreCase = true) ||
                text.contains("observe_default_vault_target", ignoreCase = true) ||
                text.contains("VST2") ||
                text.contains("VERR") ||
                text.contains("CBM1") ||
                text.contains("CBME")
        }

        private fun captureLogcatTail(): String = runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "80")
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.destroy()
            out.lineSequence()
                .filterNot { line ->
                    line.contains("vault", ignoreCase = true) ||
                        line.contains("media_sync", ignoreCase = true) ||
                        line.contains("observe", ignoreCase = true) ||
                        line.contains("PoToken", ignoreCase = true) ||
                        line.contains("SessionOrchestrator", ignoreCase = true) ||
                        line.contains("Gecko", ignoreCase = true) ||
                        line.contains("ConfidentialBrowser", ignoreCase = true) ||
                        line.contains("CbKeyBridge", ignoreCase = true) ||
                        line.contains("CbDownload", ignoreCase = true) ||
                        line.contains("cb_extension", ignoreCase = true)
                }
                .map { line ->
                    line.replace(urlRedactionRegex, "<redacted-url>")
                        .replace(storagePathRedactionRegex, "<redacted-path>")
                }
                .take(80)
                .joinToString("\n")
        }.getOrDefault("")

        private fun formatTimestamp(ms: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(ms))
    }
}
