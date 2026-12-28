package com.deniscerri.ytdl.core

import android.content.Context
import android.os.Build
import android.os.Environment
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.models.ExecuteException
import com.deniscerri.ytdl.core.models.ExecuteResponse
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.core.packages.Aria2c
import com.deniscerri.ytdl.core.packages.Deno
import com.deniscerri.ytdl.core.packages.FFmpeg
import com.deniscerri.ytdl.core.packages.NodeJS
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.core.packages.Python
import com.deniscerri.ytdl.core.packages.QuickJS
import com.deniscerri.ytdl.core.stream.StreamGobbler
import com.deniscerri.ytdl.core.stream.StreamProcessExtractor
import com.deniscerri.ytdl.database.models.PackageItem
import com.deniscerri.ytdl.util.FileUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.io.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.collections.set
import kotlin.concurrent.Volatile

object RuntimeManager {
    val idProcessMap = Collections.synchronizedMap(HashMap<String, Process>())
    lateinit var pythonLocation: PackageBase.PackageLocation
    lateinit var ffmpegLocation: PackageBase.PackageLocation
    lateinit var aria2Location: PackageBase.PackageLocation
    lateinit var nodeLocation : PackageBase.PackageLocation
    lateinit var denoLocation : PackageBase.PackageLocation
    lateinit var quickJsLocation : PackageBase.PackageLocation
    var ytdlpPath: File? = null

    @Volatile
    var initialized = false
        private set

    private var initLatch = CountDownLatch(1)
    private val initLock = Any()

    private var updateLatch = CountDownLatch(1)
    private val updateLock = Any()

    const val BASENAME = "ytdlnis"
    const val ytdlpDirName = "yt-dlp"
    const val ytdlpBin = "yt-dlp"

    private var ENV_LD_LIBRARY_PATH: String? = null
    private var PATH: String? = null
    private var ENV_SSL_CERT_FILE: String? = null
    private var OPEN_SSL_CONF: String? = null
    private var ENV_FONTCONFIG_PATH: String? = null
    private var ENV_PYTHONHOME: String? = null
    private var TMPDIR: String = ""

    private var NPM_CONFIG_PREFIX: String = ""
    private var NPM_CONFIG_CACHE: String = ""
    private var NPM_CLI_PATH: String = ""
    private var NODE_OPTIONS: String = ""

    val packages: List<PackageItem> = listOf(
        PackageItem("Python", Python),
        PackageItem("FFmpeg", FFmpeg),
        PackageItem("NodeJS", NodeJS),
        PackageItem("Deno", Deno),
        PackageItem("Aria2c", Aria2c)
    )

    fun init(appContext: Context) {
        if (initialized) return

        synchronized(initLock) {
            if (initialized) return

            runBlocking(Dispatchers.IO) {
                try {
                    val baseDir = File(appContext.noBackupFilesDir, BASENAME).apply { if (!exists()) mkdir() }

                    val python = Python.getInstance()
                    val ffmpeg = FFmpeg.getInstance()
                    val aria2c = Aria2c.getInstance()
                    val nodeJS = NodeJS.getInstance()
                    val quickJS = QuickJS.getInstance()
                    val deno = Deno.getInstance()

                    coroutineScope {
                        val packages = listOf(python, ffmpeg, aria2c, nodeJS, quickJS, deno)
                        packages.map { pkg ->
                            async {
                                pkg.init(appContext)
                            }
                        }.awaitAll()
                    }

                    //find location of libraries either from bundled or downloaded paths
                    pythonLocation = python.location
                    ffmpegLocation = ffmpeg.location
                    aria2Location = aria2c.location
                    nodeLocation = nodeJS.location
                    denoLocation = deno.location
                    quickJsLocation = quickJS.location

                    val ytdlpDir = File(baseDir, ytdlpDirName)
                    ytdlpPath = File(ytdlpDir, ytdlpBin)
                    initYTDLP(appContext, ytdlpDir)

                    val locations = listOf(
                        pythonLocation,
                        ffmpegLocation,
                        aria2Location,
                        nodeLocation,
                        quickJsLocation,
                        denoLocation,
                    )

                    val ldPaths = locations.filter { it.isDownloaded && it.binDir.exists() }
                        .map { it.binDir.absolutePath }.toMutableList()
                    locations.forEach {
                        val usrLib = File(it.ldDir, "usr/lib")
                        if (usrLib.exists()) {
                            ldPaths.add(usrLib.absolutePath)
                        } else if (it.ldDir.exists()) {
                            ldPaths.add(it.ldDir.absolutePath)
                        }
                    }
                    ldPaths.add(appContext.applicationInfo.nativeLibraryDir)
                    ENV_LD_LIBRARY_PATH = ldPaths.distinct().joinToString(":")

                    val binPaths = locations.filter { it.binDir.exists() }.map { it.binDir.absolutePath }.toMutableList()
                    binPaths.add(System.getenv("PATH") ?: "/system/bin")
                    PATH = binPaths.distinct().joinToString(":")

                    ENV_SSL_CERT_FILE = resolveSslCertFile(
                        baseDir = baseDir,
                        ldDirs = listOf(pythonLocation.ldDir, ffmpegLocation.ldDir, nodeLocation.ldDir)
                    )

                    OPEN_SSL_CONF = resolveOpenSslConf(
                        ldDirs = listOf(nodeLocation.ldDir, pythonLocation.ldDir, ffmpegLocation.ldDir)
                    )

                    ENV_FONTCONFIG_PATH = File(ffmpegLocation.ldDir, "usr/etc/fonts")
                        .takeIf { it.isDirectory }?.absolutePath

                    ENV_PYTHONHOME = if (pythonLocation.isDownloaded) {
                        pythonLocation.ldDir.absolutePath + "/usr"
                    } else {
                        pythonLocation.ldDir.absolutePath + "/usr"
                    }
                    TMPDIR = appContext.cacheDir.absolutePath

                    NPM_CONFIG_PREFIX = File(appContext.filesDir, ".npm-global").absolutePath
                    NPM_CONFIG_CACHE = File(appContext.filesDir, ".npm-cache").absolutePath
                    //TODO
//            if (nodeLocation.executable.exists()) {
//                NPM_CLI_PATH = File(nodeLocation.ldDir.absolutePath, "usr/lib/node_modules/npm/bin/npm-cli.js").absolutePath
//
//                val optionsFile = File(appContext.filesDir, "node_dns_setup.js")
//                optionsFile.writeText(NodeJS.getDNSSetup())
//                NODE_OPTIONS = "--require ${optionsFile.absolutePath}"
//            }

                    val ytdlpPluginsFolder = File(FileUtil.getBundledYTDLPPluginsPath(appContext))
                    copyAssetFolder(appContext, "yt_dlp_plugins", ytdlpPluginsFolder)

                    initialized = true
                } catch (e: Exception) {
                    e.printStackTrace()
                    initialized = false
                } finally {
                    initLatch.countDown()
                    updateLatch.countDown()
                }
            }
        }
    }

    fun copyAssetFolder(context: Context, assetFolderPath: String, targetFolder: File) {
        val assetManager = context.assets
        val files = assetManager.list(assetFolderPath) ?: return

        if (!targetFolder.exists()) {
            targetFolder.mkdirs()
        }

        for (file in files) {
            val assetPath = if (assetFolderPath.isEmpty()) file else "$assetFolderPath/$file"
            val subFiles = assetManager.list(assetPath)

            if (!subFiles.isNullOrEmpty()) {
                // It's a directory -> recursively copy it
                copyAssetFolder(context, assetPath, File(targetFolder, file))
            } else {
                // It's a file -> write to internal storage
                copyAssetFileIfNeeded(context, assetPath, File(targetFolder, file))
            }
        }
    }

    private fun copyAssetFileIfNeeded(context: Context, assetPath: String, outFile: File) {
        if (!outFile.exists()) {
            copyAssetFile(context, assetPath, outFile)
            return
        }

        // Compare hashes of asset vs local file
        val assetHash = context.assets.open(assetPath).use { calculateHash(it) }
        val fileHash = outFile.inputStream().use { calculateHash(it) }

        if (assetHash != fileHash) {
            copyAssetFile(context, assetPath, outFile)
        }
    }

    private fun calculateHash(inputStream: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var bytesRead: Int
        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            digest.update(buffer, 0, bytesRead)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyAssetFile(context: Context, assetPath: String, outFile: File) {
        context.assets.open(assetPath).use { input ->
            FileOutputStream(outFile).use { output ->
                input.copyTo(output)
            }
        }
    }

    fun reInit(context: Context) {
        synchronized(initLock) {
            initialized = false
            initLatch = CountDownLatch(1)
            init(context)
        }

    }

    fun assertInit() {
        val success = initLatch.await(30, TimeUnit.SECONDS)
        if (!success || !initialized) {
            throw IllegalStateException("Instance not initialized")
        }
    }

    fun assertNoUpdate() {
        val completed = updateLatch.await(2, TimeUnit.MINUTES)
        if (!completed) {
            throw IllegalStateException("Update timed out or failed to complete")
        }
    }

    @Throws(ExecuteException::class)
    fun initYTDLP(appContext: Context, ytdlpDir: File) {
        if (!ytdlpDir.exists()) ytdlpDir.mkdirs()
        val ytdlpBinary = File(ytdlpDir, ytdlpBin)
        if (!ytdlpBinary.exists()) {
            try {
                val inputStream = appContext.resources.openRawResource(R.raw.ytdlp)
                FileUtils.copyInputStreamToFile(inputStream, ytdlpBinary)
            } catch (e: Exception) {
                FileUtils.deleteQuietly(ytdlpDir)
                throw ExecuteException("failed to initialize", e)
            }
        }
    }

    fun destroyProcessById(id: String): Boolean {
        if (idProcessMap.containsKey(id)) {
            val p = idProcessMap[id]
            var alive = true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                alive = p!!.isAlive
            }
            if (alive) {
                // remove first so the executing thread treats the exit as a cancellation and not as a failure
                idProcessMap.remove(id)
                p?.let { destroyProcessTree(it) }
                return true
            }
        }
        return false
    }

    /**
     * Kills the process together with everything it spawned (ffmpeg, aria2c, js runtimes used by yt-dlp etc.).
     * Escalates SIGTERM -> SIGKILL (`destroyForcibly`) and re-scans `/proc` descendants so children
     * spawned during shutdown cannot orphan (VA-M09).
     */
    private fun destroyProcessTree(process: Process) {
        val pid = process.pidOrNull()
        val firstPass = if (pid != null) descendantPids(pid) else emptyList()
        runCatching { process.destroy() }
        firstPass.forEach { child ->
            runCatching { android.os.Process.killProcess(child) }
        }
        val exited = runCatching { process.waitFor(200, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
        }
        if (pid != null) {
            descendantPids(pid).forEach { child ->
                runCatching { android.os.Process.killProcess(child) }
            }
        }
    }

    private fun Process.pidOrNull() : Int? = runCatching {
        val field = javaClass.getDeclaredField("pid")
        field.isAccessible = true
        field.getInt(this)
    }.getOrNull() ?: runCatching {
        // android's process implementation prints itself as "Process[pid=123, hasExited=false]"
        Regex("""pid=(\d+)""").find(toString())?.groupValues?.get(1)?.toInt()
    }.getOrNull()

    private fun descendantPids(rootPid: Int) : List<Int> {
        val childrenByParent = mutableMapOf<Int, MutableList<Int>>()
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            // format is "pid (comm) state ppid ...", comm can contain spaces so read after the last ')'
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@forEach
            val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull() ?: return@forEach
            childrenByParent.getOrPut(ppid) { mutableListOf() }.add(pid)
        }

        val result = mutableListOf<Int>()
        val queue = ArrayDeque(listOf(rootPid))
        while (queue.isNotEmpty()) {
            childrenByParent[queue.removeFirst()]?.forEach {
                result.add(it)
                queue.add(it)
            }
        }
        return result
    }

    /**
     * Process ids that got cancelled before their process was registered
     */
    private val cancelledProcessIds = Collections.synchronizedSet(HashSet<String>())

    private fun registerProcess(processId: String?, process: Process) {
        if (processId == null) return
        idProcessMap[processId] = process
        if (cancelledProcessIds.contains(processId)) {
            idProcessMap.remove(processId)
            destroyProcessTree(process)
            throw CanceledException()
        }
    }

    /**
     * Runs a blocking call (like [execute] or [executeStreaming]) so that cancelling the calling coroutine
     * also kills the process it started. The block has to pass the given processId to the execute call.
     * Without this, cancelling only stops the coroutine while yt-dlp keeps running in the background
     */
    suspend fun <T> runKillable(block: (processId: String) -> T): T {
        val processId = "killable_${UUID.randomUUID()}"
        return coroutineScope {
            val work = async(Dispatchers.IO) {
                try {
                    block(processId)
                } finally {
                    cancelledProcessIds.remove(processId)
                }
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                if (!work.isCompleted) cancelledProcessIds.add(processId)
                destroyProcessById(processId)
                throw e
            }
        }
    }

    class CanceledException : Exception()

    private fun buildYTDLCommand(
        request: YTDLRequest,
        usingCacheDir: Boolean
    ): List<String> {
        assertInit()
        assertNoUpdate()

        if (ffmpegLocation.isAvailable) {
            request.addOption("--ffmpeg-location", ffmpegLocation.executable.absolutePath)
        }

        if (nodeLocation.isAvailable) {
            request.addOption("--js-runtimes", "node:${nodeLocation.executable.absolutePath}")
        }

        if (denoLocation.isAvailable) {
            request.addOption("--js-runtimes", "deno:${denoLocation.executable.absolutePath}")
        }

        if (quickJsLocation.isAvailable) {
            request.addOption("--js-runtimes", "quickjs:${quickJsLocation.executable.absolutePath}")
        }

        if (request.buildCommand().contains("libaria2c.so") && !ENV_SSL_CERT_FILE.isNullOrBlank()) {
            request.addOption(
                "--external-downloader-args",
                "aria2c:--ca-certificate=$ENV_SSL_CERT_FILE"
            )
        }

        if (!usingCacheDir) {
            request.addOption("--no-cache-dir")
        }

        return mutableListOf(pythonLocation.executable.absolutePath, ytdlpPath!!.absolutePath) + request.buildCommand()
    }

    fun execute(
        request: YTDLRequest,
        processId: String? = null,
        redirectErrorStream: Boolean = false,
        usingCacheDir: Boolean = false,
        envOverrides: Map<String, String> = emptyMap(),
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {
        val fullCommand = buildYTDLCommand(request, usingCacheDir)
        return executeImpl(fullCommand, processId, redirectErrorStream, envOverrides = envOverrides, callback = callback)
    }

    fun executePython(
        command: String,
        processId: String? = null,
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {
        assertInit()

        val fullCommand = mutableListOf<String>(pythonLocation.executable.absolutePath)
        fullCommand.addAll(command.split(" "))
        return executeImpl(fullCommand, processId, true, callback = callback)
    }

    fun executeNode(
        command: String,
        processId: String? = null,
        executeDirectory: File? = null,
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {
        assertInit()

        val fullCommand = mutableListOf<String>(nodeLocation.executable.absolutePath)
        fullCommand.addAll(command.split(" "))
        return executeImpl(fullCommand, processId, true, executeDirectory = executeDirectory, callback = callback)
    }

    fun executeNpm(
        command: String,
        processId: String? = null,
        executeDirectory: File? = null,
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {
        assertInit()

        val fullCommand = mutableListOf<String>(nodeLocation.executable.absolutePath, NPM_CLI_PATH)
        fullCommand.addAll(command.split(" "))
        return executeImpl(fullCommand, processId, true, executeDirectory = executeDirectory, callback = callback)
    }


    fun executeDeno(
        command: String,
        processId: String? = null,
        executeDirectory: File? = null,
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {
        assertInit()

        val fullCommand = mutableListOf<String>(denoLocation.executable.absolutePath)
        fullCommand.addAll(command.split(" "))
        return executeImpl(fullCommand, processId, true, executeDirectory = executeDirectory, callback = callback)
    }

    /**
     * Starts [processBuilder] while temporarily lowering this thread's kernel scheduling priority
     * to [android.os.Process.THREAD_PRIORITY_BACKGROUND] (nice +10). Linux child processes
     * (`python` -> `yt-dlp` -> `ffmpeg`) inherit that nice value automatically, keeping the
     * Android UI thread and compositor responsive during heavy merges/post-processing.
     */
    private fun startProcessWithBackgroundPriority(processBuilder: ProcessBuilder): Process {
        val prevPriority = runCatching {
            android.os.Process.getThreadPriority(android.os.Process.myTid())
        }.getOrNull()
        runCatching {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        }
        return try {
            processBuilder.start()
        } finally {
            if (prevPriority != null) {
                runCatching { android.os.Process.setThreadPriority(prevPriority) }
            }
        }
    }

    fun executeImpl(
        fullCommand: List<String>,
        processId: String? = null,
        redirectErrorStream: Boolean = false,
        executeDirectory: File? = null,
        envOverrides: Map<String, String> = emptyMap(),
        callback: ((Float, Long, String) -> Unit)? = null
    ) : ExecuteResponse {

        if (processId != null && idProcessMap.containsKey(processId)) {
            throw ExecuteException("Process ID already exists")
        }

        val startTime = System.currentTimeMillis()
        val processBuilder = ProcessBuilder(fullCommand).redirectErrorStream(redirectErrorStream)

        processBuilder.environment().putAll(getEnvironment())
        if (envOverrides.isNotEmpty()) {
            processBuilder.environment().putAll(envOverrides)
        }

        val outBuffer = StringBuffer()
        val errBuffer = StringBuffer()

        if (executeDirectory != null) {
            processBuilder.directory(executeDirectory)
        }

        val process = try {
            startProcessWithBackgroundPriority(processBuilder)
        } catch (e: IOException) {
            throw ExecuteException(e)
        }
        registerProcess(processId, process)

        return try {
            val stdOutProcessor = StreamProcessExtractor(outBuffer, process.inputStream, callback)
            val stdErrProcessor = StreamGobbler(errBuffer, process.errorStream)

            stdOutProcessor.join()
            stdErrProcessor.join()

            val exitCode = process.waitFor()
            val out = outBuffer.toString()
            val err = errBuffer.toString()

            val successCodes = listOf(
                0, //Everything is successful
            )

            if (!successCodes.contains(exitCode)) {
                // Check if process was manually killed (removed from map)
                if (processId != null && !idProcessMap.containsKey(processId)) throw CanceledException()
                throw ExecuteException(err)
            }

            ExecuteResponse(fullCommand, exitCode, System.currentTimeMillis() - startTime, out, err)
        } catch (e: InterruptedException) {
            process.destroy()
            throw e
        } finally {
            if (processId != null) idProcessMap.remove(processId)
        }
    }

    private fun startProcess(
        fullCommand: List<String>,
        processId: String?,
        executeDirectory: File?,
        environment: Map<String, String> = emptyMap()
    ): Process {
        if (processId != null && idProcessMap.containsKey(processId)) {
            throw ExecuteException("Process ID already exists")
        }

        val processBuilder = ProcessBuilder(fullCommand)
        processBuilder.environment().putAll(getEnvironment())
        processBuilder.environment().putAll(environment)
        if (executeDirectory != null) {
            processBuilder.directory(executeDirectory)
        }

        val process = try {
            startProcessWithBackgroundPriority(processBuilder)
        } catch (e: IOException) {
            throw ExecuteException(e)
        }
        registerProcess(processId, process)
        return process
    }

    internal class VaultStreamStartException(message: String) : IOException(message)

    internal fun resolveSslCertFile(baseDir: File, ldDirs: List<File>): String? {
        val candidates = buildList {
            ldDirs.forEach { add(File(it, "usr/etc/tls/cert.pem")) }
            add(File(baseDir, "packages/python/usr/etc/tls/cert.pem"))
            ldDirs.forEach { dir ->
                File(dir, "usr/lib").listFiles()?.forEach { child ->
                    if (child.isDirectory && child.name.startsWith("python")) {
                        add(File(child, "site-packages/certifi/cacert.pem"))
                    }
                }
            }
        }
        return candidates.firstOrNull { it.isFile }?.absolutePath
    }

    internal fun resolveOpenSslConf(ldDirs: List<File>): String {
        return ldDirs
            .map { File(it, "usr/etc/tls/openssl.cnf") }
            .firstOrNull { it.isFile }
            ?.absolutePath
            .orEmpty()
    }

    internal fun sslCertFilePath(): String? =
        ENV_SSL_CERT_FILE?.takeIf { it.isNotBlank() && File(it).isFile }

    /**
     * Maps known FFmpeg/TLS/HTTP stderr signatures to static, privacy-safe categories.
     * Never returns or retains raw stderr text, URLs, headers, cookies, or IP addresses.
     */
    internal fun classifyVaultStderrLine(rawLine: String): Pair<Int, String>? {
        val lower = rawLine.lowercase(java.util.Locale.ROOT)
        return when {
            lower.contains("certificate verify failed") ||
                lower.contains("ssl routines") ||
                lower.contains("unable to get local issuer certificate") ||
                lower.contains("tls handshake") ||
                lower.contains("x509") ->
                1 to "TLS certificate verification failed while opening stream"

            lower.contains("403 forbidden") || lower.contains("server returned 403") ->
                2 to "Stream rejected by server (HTTP 403)"

            lower.contains("429 too many requests") || lower.contains("server returned 429") ->
                2 to "Rate limited by server (HTTP 429)"

            lower.contains("404 not found") || lower.contains("server returned 404") ||
                lower.contains("410 gone") || lower.contains("server returned 410") ->
                2 to "Stream URL expired or unavailable"

            lower.contains("401 unauthorized") || lower.contains("server returned 401") ->
                2 to "Authentication required for media stream (HTTP 401)"

            lower.contains("could not find tag for codec") ||
                lower.contains("codec not currently supported in container") ||
                lower.contains("error parsing aac extradata") ||
                lower.contains("malformed aac bitstream") ||
                lower.contains("not supported by the bitstream filter") ->
                3 to "Selected codecs are incompatible with the output container"

            lower.contains("failed to resolve hostname") ||
                lower.contains("name or service not known") ||
                lower.contains("temporary failure in name resolution") ||
                lower.contains("network is unreachable") ||
                lower.contains("no route to host") ||
                lower.contains("connection refused") ||
                lower.contains("connection timed out") ||
                lower.contains("connection reset") ->
                4 to "Network error while connecting to media stream"

            lower.contains("could not write header") ->
                5 to "FFmpeg could not initialize the output container"

            else -> null
        }
    }

    /** Vault-only binary channel. Never route URLs, cookies or extractor arguments through argv or logs. */
    internal fun <T> streamVault(
        request: YTDLRequest,
        processId: String,
        directory: File,
        script: String,
        cookies: String,
        cancelled: () -> Boolean,
        extraPayload: Map<String, Any?> = emptyMap(),
        extraEnv: Map<String, String> = emptyMap(),
        consume: (InputStream) -> T
    ): T {
        val command = buildYTDLCommand(request, usingCacheDir = false)
        val env = HashMap<String, String>(4 + extraEnv.size).apply {
            put("TMPDIR", directory.absolutePath)
            put("HOME", directory.absolutePath)
            put("XDG_CACHE_HOME", directory.absolutePath)
            putAll(extraEnv)
        }
        val process = startProcess(
            listOf(command[0], "-B", "-c", script, command[1]), processId, directory, env
        )
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val bestErrorPriority = java.util.concurrent.atomic.AtomicInteger(Int.MAX_VALUE)
        val classifiedError = java.util.concurrent.atomic.AtomicReference<String?>(null)
        // A blocked stdout read must also be interrupted when WorkManager cancels the job.
        val watcher = kotlin.concurrent.thread(isDaemon = true, name = "Vault cancellation") {
            while (!done.get()) {
                if (cancelled()) {
                    runCatching { destroyProcessTree(process) }
                    break
                }
                try { Thread.sleep(250) } catch (_: InterruptedException) { break }
            }
        }
        val drain = kotlin.concurrent.thread(isDaemon = true, name = "Vault diagnostics") {
            val bytes = ByteArray(4096)
            val lineBuf = CharArray(512)
            var lineLen = 0
            fun flushLine() {
                if (lineLen <= 0) return
                val match = classifyVaultStderrLine(String(lineBuf, 0, lineLen))
                lineBuf.fill('\u0000', 0, lineLen)
                lineLen = 0
                if (match != null) {
                    val (priority, message) = match
                    while (true) {
                        val current = bestErrorPriority.get()
                        if (priority >= current) break
                        if (bestErrorPriority.compareAndSet(current, priority)) {
                            classifiedError.set(message)
                            break
                        }
                    }
                }
            }
            try {
                runCatching {
                    process.errorStream.use { err ->
                        while (true) {
                            val read = err.read(bytes)
                            if (read < 0) break
                            for (i in 0 until read) {
                                val ch = (bytes[i].toInt() and 0xFF).toChar()
                                if (ch == '\n' || ch == '\r') {
                                    flushLine()
                                } else if (lineLen < lineBuf.size) {
                                    lineBuf[lineLen++] = ch
                                }
                            }
                        }
                        flushLine()
                    }
                }
            } finally {
                bytes.fill(0)
                lineBuf.fill('\u0000')
            }
        }
        try {
            val payloadObj = org.json.JSONObject()
                .put("args", org.json.JSONArray(command.drop(2)))
                .put("cookies", cookies)
            extraPayload.forEach { (k, v) ->
                when (v) {
                    null -> Unit
                    is Map<*, *> -> payloadObj.put(k, org.json.JSONObject(v))
                    is Collection<*> -> payloadObj.put(k, org.json.JSONArray(v))
                    else -> payloadObj.put(k, v)
                }
            }
            val input = payloadObj.toString().toByteArray()
            try {
                try {
                    process.outputStream.use { it.write(input) }
                } catch (stdinErr: IOException) {
                    runCatching { process.waitFor(2, TimeUnit.SECONDS) }
                    runCatching { drain.join(500) }
                    throw IOException(
                        if (cancelled()) "Cancelled download"
                        else classifiedError.get() ?: stdinErr.message ?: "Vault stream pipe closed"
                    )
                }
            } finally {
                input.fill(0)
            }
            val result = try {
                process.inputStream.use(consume)
            } catch (startErr: VaultStreamStartException) {
                runCatching { process.waitFor(2, TimeUnit.SECONDS) }
                runCatching { drain.join(500) }
                throw IOException(classifiedError.get() ?: startErr.message)
            }
            if (process.waitFor() != 0 || cancelled() || idProcessMap[processId] !== process) {
                runCatching { drain.join(500) }
                throw IOException(
                    if (cancelled()) "Cancelled download"
                    else classifiedError.get() ?: "Vault media stream did not complete"
                )
            }
            return result
        } finally {
            done.set(true)
            watcher.interrupt()
            runCatching { destroyProcessTree(process) }
            runCatching { process.errorStream.close() }
            runCatching { drain.join(1000) }
            synchronized(idProcessMap) {
                if (idProcessMap[processId] === process) idProcessMap.remove(processId)
            }
        }
    }

    fun <T> executeStreaming(
        request: YTDLRequest,
        processId: String? = null,
        usingCacheDir: Boolean = false,
        executeDirectory: File? = null,
        envOverrides: Map<String, String> = emptyMap(),
        outputHandler: (InputStream) -> T
    ): T {
        val fullCommand = buildYTDLCommand(request, usingCacheDir)
        return executeStreamingImpl(
            fullCommand = fullCommand,
            processId = processId,
            executeDirectory = executeDirectory,
            envOverrides = envOverrides,
            outputHandler = outputHandler,
        )
    }

    fun <T> executeStreamingImpl(
        fullCommand: List<String>,
        processId: String? = null,
        executeDirectory: File? = null,
        envOverrides: Map<String, String> = emptyMap(),
        outputHandler: (InputStream) -> T
    ): T {
        val process = startProcess(
            fullCommand = fullCommand,
            processId = processId,
            executeDirectory = executeDirectory,
            environment = envOverrides,
        )
        val errBuffer = StringBuffer()

        return try {
            val stdErrProcessor = StreamGobbler(errBuffer, process.errorStream)

            // Consume + fully drain stdout via the caller's handler BEFORE waitFor(),
            // to avoid deadlocking on a full stdout pipe while the process still runs.
            val result = process.inputStream.use { outputHandler(it) }

            stdErrProcessor.join()
            val exitCode = process.waitFor()
            val err = errBuffer.toString()

            if (exitCode != 0) {
                if (processId != null && !idProcessMap.containsKey(processId)) throw CanceledException()
                throw ExecuteException(err)
            }

            result
        } catch (e: InterruptedException) {
            process.destroy()
            throw e
        } finally {
            if (processId != null) idProcessMap.remove(processId)
        }
    }

    fun getEnvironment() : Map<String, String?> {
        val env = mutableMapOf<String, String?>()

        env["LD_LIBRARY_PATH"] = ENV_LD_LIBRARY_PATH
        if (!OPEN_SSL_CONF.isNullOrBlank()) {
            env["OPENSSL_CONF"] = OPEN_SSL_CONF
        }
        if (!ENV_SSL_CERT_FILE.isNullOrBlank()) {
            env["SSL_CERT_FILE"] = ENV_SSL_CERT_FILE
        }
        ENV_FONTCONFIG_PATH?.let { env["FONTCONFIG_PATH"] = it }
        env["PATH"] = PATH
        env["PYTHONHOME"] = ENV_PYTHONHOME
        env["HOME"] = ENV_PYTHONHOME
        env["TMPDIR"] = TMPDIR
        env["NPM_CONFIG_PREFIX"] = NPM_CONFIG_PREFIX
        env["NPM_CONFIG_CACHE"] = NPM_CONFIG_CACHE
        env["NPM_CLI_PATH"] = NPM_CLI_PATH
        //TODO
        //env["NODE_OPTIONS"] = NODE_OPTIONS
        env["TERM"] = "xterm-256color"

        return env
    }

    fun getEnvironmentForTerminal(): MutableMap<String, String?> {
        val env = getEnvironment().toMutableMap()
        val homePath = FileUtil.getDefaultTerminalPath()
        File(homePath).mkdirs()
        env["HOME"] = homePath
        return env
    }

    @Synchronized
    @Throws(ExecuteException::class)
    fun updateYTDL(
        appContext: Context,
        updateChannel: UpdateChannel = UpdateChannel.STABLE
    ): UpdateStatus? {
        assertInit()

        synchronized(updateLock) {
            if (updateLatch.count >= 0) {
                updateLatch = CountDownLatch(1)
            }
        }

        return try {
            YTDLUpdater.update(appContext, updateChannel)
        } catch (e: IOException) {
            throw ExecuteException("failed to update youtube-dl", e)
        } finally {
            synchronized(updateLock) {
                updateLatch.countDown()
            }
        }
    }

    fun version(appContext: Context?): String? {
        return YTDLUpdater.version(appContext)
    }

    fun versionName(appContext: Context?): String? {
        return YTDLUpdater.versionName(appContext)
    }

    enum class UpdateStatus {
        DONE, ALREADY_UP_TO_DATE
    }

    open class UpdateChannel(val apiUrl: String) {
        object STABLE : UpdateChannel("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
        object NIGHTLY :
            UpdateChannel("https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest")
        object MASTER :
            UpdateChannel("https://api.github.com/repos/yt-dlp/yt-dlp-master-builds/releases/latest")

        companion object {
            @JvmField
            val _STABLE: STABLE = STABLE

            @JvmField
            val _NIGHTLY: NIGHTLY = NIGHTLY

            @JvmField
            val _MASTER: MASTER = MASTER
        }
    }

    @JvmStatic
    fun getInstance() = this
}