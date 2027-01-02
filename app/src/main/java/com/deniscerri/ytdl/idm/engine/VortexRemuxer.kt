package com.deniscerri.ytdl.idm.engine

import com.deniscerri.ytdl.core.RuntimeManager
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-Kotlin FFmpeg remuxer for Vortex Engine (Normal disk remux + 100% Zero-NDK Vault RAM pipe).
 *
 * Critical media-engineering & security invariants:
 * - Always passes `-map 0:V:0 -map 0:a:0?` (single input) or `-map 0:V:0 -map 1:a:0` (dual input)
 *   plus `-sn -dn -c copy -max_muxing_queue_size 1024 -avoid_negative_ts make_zero`.
 * - **Strictly gates `-bsf:a aac_adtstoasc`** to MP4 output + MPEG-TS HLS AAC/unknown-HLS audio ONLY
 *   (NEVER enabled for MKV, MP3, Opus, Vorbis, AC-3, E-AC-3, FLAC, or fMP4/CMAF AAC!).
 * - Zero-NDK Vault dual-stream remux uses a compact Python `pass_fds` shim (`RuntimeManager`)
 *   feeding two anonymous kernel `os.pipe()` FDs into FFmpeg (`pipe:1` -> `VaultImporter.ingestStream`),
 *   avoiding raw `fork()` in ART, disk temp files, and loopback sockets while enforcing strict
 *   anti-truncation (`abort` frame kills FFmpeg immediately).
 */
object VortexRemuxer {

    private const val FRAME_VIDEO_DATA: Int = 0
    private const val FRAME_AUDIO_DATA: Int = 1
    private const val FRAME_VIDEO_EOF: Int = 2
    private const val FRAME_AUDIO_EOF: Int = 3
    private const val FRAME_ABORT: Int = 4

    /**
     * Resolves safe output container extension based on user preference and codecs so FFmpeg
     * never fails muxing WebM/VP9/Opus/Vorbis/FLAC into MP4.
     */
    fun resolveOutputContainer(
        requestedContainer: String?,
        videoCodecHint: String,
        audioCodecHint: String,
        audioOnly: Boolean,
    ): String {
        val req = requestedContainer?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val v = videoCodecHint.trim().uppercase(Locale.ROOT)
        val a = audioCodecHint.trim().uppercase(Locale.ROOT)

        if (audioOnly) {
            return when {
                req in setOf("m4a", "opus", "mp3", "ogg", "flac", "webm") -> req
                a == "OPUS" -> "opus"
                a == "MP3" -> "mp3"
                a == "VORBIS" -> "ogg"
                a == "FLAC" -> "flac"
                else -> "m4a"
            }
        }

        val mp4Incompatible = v in setOf("VP9", "VP8") || a in setOf("OPUS", "VORBIS", "FLAC")
        return when {
            req == "mkv" -> "mkv"
            req == "mp4" && !mp4Incompatible -> "mp4"
            mp4Incompatible -> "mkv"
            else -> "mp4"
        }
    }

    /**
     * Strictly gates `-bsf:a aac_adtstoasc` to MP4 container + MPEG-TS HLS input with AAC
     * (or unspecified HLS audio codec). Never applies to MKV, fMP4/CMAF, MP3, Opus, Vorbis,
     * AC-3, E-AC-3, or FLAC.
     */
    fun shouldUseAacAdtsToAsc(
        outputExt: String,
        isMpegTsHls: Boolean,
        audioCodecHint: String,
    ): Boolean {
        if (!outputExt.equals("mp4", ignoreCase = true) && !outputExt.equals("m4a", ignoreCase = true)) {
            return false
        }
        if (!isMpegTsHls) return false
        val a = audioCodecHint.trim().uppercase(Locale.ROOT)
        if (a.isEmpty()) return true // Unspecified MPEG-TS HLS defaults to ADTS AAC
        return a == "AAC" || a.startsWith("MP4A")
    }

    /**
     * Builds deterministic FFmpeg CLI arguments for both disk and Vault pipe remuxing.
     */
    fun buildFfmpegArgs(
        ffmpegExe: String,
        videoInput: String,
        audioInput: String?,
        outputTarget: String,
        outputExt: String,
        isMpegTsHls: Boolean,
        audioCodecHint: String,
        audioOnly: Boolean,
        isVaultPipeOutput: Boolean,
        threads: Int = 2,
        videoInputFormat: String? = null,
        audioInputFormat: String? = null,
        useConcatDemuxerForVideo: Boolean = false,
        useConcatDemuxerForAudio: Boolean = false,
    ): List<String> = buildList {
        add(ffmpegExe)
        add("-hide_banner")
        add("-loglevel")
        add("error")
        add("-nostdin")
        if (!isVaultPipeOutput) {
            add("-y")
        }
        add("-threads")
        add(threads.coerceIn(1, 4).toString())

        if (useConcatDemuxerForVideo) {
            add("-f")
            add("concat")
            add("-safe")
            add("0")
        } else if (!videoInputFormat.isNullOrBlank()) {
            add("-f")
            add(videoInputFormat)
        }
        add("-i")
        add(videoInput)

        if (!audioInput.isNullOrBlank()) {
            if (useConcatDemuxerForAudio) {
                add("-f")
                add("concat")
                add("-safe")
                add("0")
            } else if (!audioInputFormat.isNullOrBlank()) {
                add("-f")
                add(audioInputFormat)
            }
            add("-i")
            add(audioInput)
        }

        if (audioOnly) {
            add("-vn")
            add("-map")
            add("0:a:0")
        } else if (!audioInput.isNullOrBlank()) {
            add("-map")
            add("0:V:0")
            add("-map")
            add("1:a:0")
        } else {
            add("-map")
            add("0:V:0?")
            add("-map")
            add("0:a:0?")
        }
        add("-sn")
        add("-dn")
        add("-c")
        add("copy")

        if (shouldUseAacAdtsToAsc(outputExt, isMpegTsHls, audioCodecHint)) {
            add("-bsf:a")
            add("aac_adtstoasc")
        }

        add("-max_muxing_queue_size")
        add("1024")
        add("-avoid_negative_ts")
        add("make_zero")

        val ext = outputExt.lowercase(Locale.ROOT)
        if (isVaultPipeOutput) {
            if (ext == "mp4" || ext == "m4a") {
                add("-f")
                add("mp4")
                add("-movflags")
                add("+empty_moov+delay_moov+frag_keyframe+default_base_moof")
            } else {
                add("-f")
                add("matroska")
            }
        } else {
            when (ext) {
                "mp4", "m4a" -> {
                    add("-movflags")
                    add("+faststart")
                }
                "mkv" -> {
                    add("-f")
                    add("matroska")
                }
            }
        }
        add(outputTarget)
    }

    private fun applyRuntimeEnv(pb: ProcessBuilder, workDir: File, overrideHome: Boolean = false) {
        val target = pb.environment()
        for ((k, v) in RuntimeManager.getEnvironment()) {
            if (v != null) target[k] = v
        }
        target["TMPDIR"] = workDir.absolutePath
        if (overrideHome) {
            target["HOME"] = workDir.absolutePath
        }
    }

    private fun sanitizeStderrTail(raw: String): String {
        val cleaned = raw
            .replace(Regex("""https?://\S+"""), "<url>")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeLast(3)
            .joinToString(" | ")
        return cleaned.take(240)
    }

    /**
     * Remuxes on-disk inputs (single file, concat list, or separate video + audio) into
     * [outputFile] for Normal downloads.
     */
    fun remuxDiskFiles(
        processId: String,
        workDir: File,
        videoInput: File,
        audioInput: File?,
        outputFile: File,
        outputExt: String,
        isMpegTsHls: Boolean,
        audioCodecHint: String,
        audioOnly: Boolean,
        useConcatForVideo: Boolean = false,
        useConcatForAudio: Boolean = false,
        cancelled: () -> Boolean = { false },
    ) {
        RuntimeManager.assertInit()
        val ffmpegExe = RuntimeManager.ffmpegLocation.executable.absolutePath
        outputFile.parentFile?.mkdirs()

        val args = buildFfmpegArgs(
            ffmpegExe = ffmpegExe,
            videoInput = videoInput.absolutePath,
            audioInput = audioInput?.absolutePath,
            outputTarget = outputFile.absolutePath,
            outputExt = outputExt,
            isMpegTsHls = isMpegTsHls,
            audioCodecHint = audioCodecHint,
            audioOnly = audioOnly,
            isVaultPipeOutput = false,
            useConcatDemuxerForVideo = useConcatForVideo,
            useConcatDemuxerForAudio = useConcatForAudio,
        )

        val pb = ProcessBuilder(args).directory(workDir)
        applyRuntimeEnv(pb, workDir, overrideHome = false)
        val proc = pb.start()
        RuntimeManager.idProcessMap[processId] = proc
        val done = AtomicBoolean(false)
        val errText = StringBuilder()

        val errThread = kotlin.concurrent.thread(isDaemon = true, name = "vortex-ffmpeg-err") {
            runCatching {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.take(30).forEach { errText.appendLine(it) }
                }
            }
        }
        val cancelWatcher = kotlin.concurrent.thread(isDaemon = true, name = "vortex-ffmpeg-watch") {
            while (!done.get()) {
                if (cancelled()) {
                    runCatching { RuntimeManager.destroyProcessById(processId) }
                    runCatching { proc.destroyForcibly() }
                    break
                }
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        try {
            val exitCode = proc.waitFor()
            done.set(true)
            cancelWatcher.interrupt()
            errThread.join(1000L)
            if (cancelled()) {
                runCatching { outputFile.delete() }
                throw VortexCancelledException()
            }
            if (exitCode != 0 || !outputFile.isFile || outputFile.length() == 0L) {
                runCatching { outputFile.delete() }
                val detail = errText.toString().trim().take(220)
                throw IOException("FFmpeg remux failed (exit $exitCode)${if (detail.isNotEmpty()) ": $detail" else ""}")
            }
        } finally {
            done.set(true)
            cancelWatcher.interrupt()
            if (RuntimeManager.idProcessMap[processId] === proc) {
                RuntimeManager.idProcessMap.remove(processId)
            }
            runCatching { proc.destroyForcibly() }
        }
    }

    /**
     * Zero-disk single-stream Vault pipe remuxer: feeds raw stream into FFmpeg's `pipe:0` and
     * streams fragmented MP4 / Matroska from FFmpeg's `pipe:1` straight into [consumeOutput].
     * Kills FFmpeg immediately if [feedInput] throws so FFmpeg can NEVER emit a truncated exit-0 output.
     */
    fun streamSingleToVault(
        processId: String,
        workDir: File,
        outputExt: String,
        isMpegTsHls: Boolean,
        audioCodecHint: String,
        audioOnly: Boolean = false,
        inputFormatHint: String? = null,
        cancelled: () -> Boolean,
        feedInput: (OutputStream) -> Unit,
        consumeOutput: (InputStream) -> Unit,
    ) {
        RuntimeManager.assertInit()
        val ffmpegExe = RuntimeManager.ffmpegLocation.executable.absolutePath
        val args = buildFfmpegArgs(
            ffmpegExe = ffmpegExe,
            videoInput = "pipe:0",
            audioInput = null,
            outputTarget = "pipe:1",
            outputExt = outputExt,
            isMpegTsHls = isMpegTsHls,
            audioCodecHint = audioCodecHint,
            audioOnly = audioOnly,
            isVaultPipeOutput = true,
            videoInputFormat = inputFormatHint,
        )

        val pb = ProcessBuilder(args).directory(workDir)
        applyRuntimeEnv(pb, workDir, overrideHome = true)

        val proc = pb.start()
        RuntimeManager.idProcessMap[processId] = proc
        val done = AtomicBoolean(false)
        val feederError = AtomicReference<Throwable?>(null)
        val errText = StringBuilder()

        val stderrDrain = kotlin.concurrent.thread(isDaemon = true, name = "vortex-vault-err") {
            try {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.take(30).forEach { line ->
                        if (errText.length < 2048) errText.appendLine(line)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val cancelWatcher = kotlin.concurrent.thread(isDaemon = true, name = "vortex-vault-watch") {
            while (!done.get()) {
                if (cancelled()) {
                    runCatching { RuntimeManager.destroyProcessById(processId) }
                    runCatching { proc.destroyForcibly() }
                    break
                }
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        val feeder = kotlin.concurrent.thread(isDaemon = true, name = "vortex-vault-feed") {
            try {
                proc.outputStream.use { stdin ->
                    feedInput(stdin)
                    stdin.flush()
                }
            } catch (t: Throwable) {
                feederError.compareAndSet(null, t)
                // Anti-truncation: kill FFmpeg immediately so consumer sees an abrupt failure
                runCatching { proc.destroyForcibly() }
            }
        }

        try {
            var consumeErr: Throwable? = null
            try {
                proc.inputStream.use { stdout ->
                    consumeOutput(stdout)
                }
            } catch (t: Throwable) {
                consumeErr = t
            }
            feeder.join(4_000L)
            val exitCode = if (proc.waitFor(5L, TimeUnit.SECONDS)) proc.exitValue() else -1
            runCatching { stderrDrain.join(1_000L) }
            feederError.get()?.let { throw it }
            if (cancelled()) throw VortexCancelledException()
            val detail = sanitizeStderrTail(errText.toString())
            if (consumeErr != null) {
                if (exitCode != 0 && detail.isNotEmpty()) {
                    throw IOException("Vault remux failed (exit $exitCode): $detail", consumeErr)
                }
                throw consumeErr
            }
            if (exitCode != 0) {
                throw IOException(
                    "Vault remux terminated with code $exitCode${if (detail.isNotEmpty()) ": $detail" else ""}"
                )
            }
        } finally {
            done.set(true)
            cancelWatcher.interrupt()
            runCatching { proc.destroyForcibly() }
            runCatching { stderrDrain.join(1000L) }
            if (RuntimeManager.idProcessMap[processId] === proc) {
                RuntimeManager.idProcessMap.remove(processId)
            }
        }
    }

    /**
     * Thread-safe binary frame writer feeding the Zero-NDK Python `pass_fds` dual-pipe Vault shim.
     */
    class DualPipeFeeder(rawOut: OutputStream) {
        private val out = DataOutputStream(rawOut)
        private val lock = Any()
        private val aborted = AtomicBoolean(false)

        fun writeVideo(bytes: ByteArray, length: Int = bytes.size) = writeFrame(FRAME_VIDEO_DATA, bytes, length)
        fun writeAudio(bytes: ByteArray, length: Int = bytes.size) = writeFrame(FRAME_AUDIO_DATA, bytes, length)
        fun finishVideo() = writeControl(FRAME_VIDEO_EOF)
        fun finishAudio() = writeControl(FRAME_AUDIO_EOF)

        fun abort() {
            if (aborted.compareAndSet(false, true)) {
                runCatching { writeControl(FRAME_ABORT) }
            }
        }

        private fun writeFrame(type: Int, bytes: ByteArray, length: Int) {
            if (length <= 0) return
            synchronized(lock) {
                if (aborted.get()) throw VortexCancelledException()
                out.writeByte(type)
                out.writeInt(length)
                out.write(bytes, 0, length)
                out.flush()
            }
        }

        private fun writeControl(type: Int) {
            synchronized(lock) {
                out.writeByte(type)
                out.writeInt(0)
                out.flush()
            }
        }
    }

    /**
     * Zero-NDK Dual-Stream Private Vault pipe remuxer:
     * Spawns bundled Python with a compact `pass_fds` shim that opens two anonymous kernel
     * `os.pipe()` descriptors and launches FFmpeg (`-i pipe:<vfd> -i pipe:<afd> ... pipe:1`),
     * streaming muxed fragmented MP4/MKV directly into [consumeOutput] with zero disk writes,
     * zero loopback sockets, and strict anti-truncation.
     */
    fun streamDualToVault(
        processId: String,
        workDir: File,
        outputExt: String,
        isMpegTsHls: Boolean,
        audioCodecHint: String,
        cancelled: () -> Boolean,
        feedTracks: (DualPipeFeeder) -> Unit,
        consumeOutput: (InputStream) -> Unit,
        videoInputFormat: String? = null,
        audioInputFormat: String? = null,
    ) {
        RuntimeManager.assertInit()
        val pythonExe = RuntimeManager.pythonLocation.executable.absolutePath
        val ffmpegExe = RuntimeManager.ffmpegLocation.executable.absolutePath
        val useAdtsFilter = if (shouldUseAacAdtsToAsc(outputExt, isMpegTsHls, audioCodecHint)) "1" else "0"
        val cleanExt = if (outputExt.equals("mp4", ignoreCase = true)) "mp4" else "mkv"

        val pb = ProcessBuilder(
            pythonExe,
            "-B",
            "-c",
            DUAL_PIPE_SHIM,
            ffmpegExe,
            cleanExt,
            useAdtsFilter,
            videoInputFormat?.trim().orEmpty(),
            audioInputFormat?.trim().orEmpty(),
        ).directory(workDir)
        applyRuntimeEnv(pb, workDir, overrideHome = true)

        val proc = pb.start()
        RuntimeManager.idProcessMap[processId] = proc
        val done = AtomicBoolean(false)
        val feederError = AtomicReference<Throwable?>(null)
        val errText = StringBuilder()

        val stderrDrain = kotlin.concurrent.thread(isDaemon = true, name = "vortex-dual-err") {
            try {
                proc.errorStream.bufferedReader().useLines { lines ->
                    lines.take(30).forEach { line ->
                        if (errText.length < 2048) errText.appendLine(line)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val cancelWatcher = kotlin.concurrent.thread(isDaemon = true, name = "vortex-dual-watch") {
            while (!done.get()) {
                if (cancelled()) {
                    runCatching { RuntimeManager.destroyProcessById(processId) }
                    runCatching { proc.destroyForcibly() }
                    break
                }
                try {
                    Thread.sleep(200L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        val feederThread = kotlin.concurrent.thread(isDaemon = true, name = "vortex-dual-feed") {
            val feeder = DualPipeFeeder(proc.outputStream)
            try {
                proc.outputStream.use {
                    feedTracks(feeder)
                }
            } catch (t: Throwable) {
                feederError.compareAndSet(null, t)
                feeder.abort()
                runCatching { RuntimeManager.destroyProcessById(processId) }
                runCatching { proc.destroyForcibly() }
            }
        }

        try {
            var consumeErr: Throwable? = null
            try {
                proc.inputStream.use { stdout ->
                    consumeOutput(stdout)
                }
            } catch (t: Throwable) {
                consumeErr = t
            }
            feederThread.join(5_000L)
            val exitCode = if (proc.waitFor(5L, TimeUnit.SECONDS)) proc.exitValue() else -1
            runCatching { stderrDrain.join(1_000L) }
            // Always surface producer error (e.g. SabrFallbackToYtDlp / network error) ahead of
            // VaultImporter's generic "Empty media stream" so fallback triggers cleanly!
            feederError.get()?.let { throw it }
            if (cancelled()) throw VortexCancelledException()
            val detail = sanitizeStderrTail(errText.toString())
            if (consumeErr != null) {
                if (exitCode != 0 && detail.isNotEmpty()) {
                    throw IOException("Vault dual-stream remux failed (exit $exitCode): $detail", consumeErr)
                }
                throw consumeErr
            }
            if (exitCode != 0) {
                throw IOException(
                    "Vault dual-stream remux failed (exit $exitCode)${if (detail.isNotEmpty()) ": $detail" else ""}"
                )
            }
        } finally {
            done.set(true)
            cancelWatcher.interrupt()
            runCatching { RuntimeManager.destroyProcessById(processId) }
            runCatching { proc.destroyForcibly() }
            runCatching { stderrDrain.join(1000L) }
            if (RuntimeManager.idProcessMap[processId] === proc) {
                RuntimeManager.idProcessMap.remove(processId)
            }
        }
    }

    /**
     * Compact Python 3 `pass_fds` dual-pipe bridge for zero-disk, zero-NDK Vault muxing.
     * Frame protocol on stdin: `[type: 1B][len: 4B BE][payload: len B]`
     * Types: `0=video`, `1=audio`, `2=video_eof`, `3=audio_eof`, `4=abort`.
     */
    internal val DUAL_PIPE_SHIM = """
        import os, queue, struct, subprocess, sys, threading

        ffmpeg_exe, out_ext, use_adts = sys.argv[1], sys.argv[2], sys.argv[3] == '1'
        v_fmt = sys.argv[4] if len(sys.argv) > 4 else ''
        a_fmt = sys.argv[5] if len(sys.argv) > 5 else ''
        v_r, v_w = os.pipe()
        a_r, a_w = os.pipe()

        cmd = [ffmpeg_exe, '-hide_banner', '-loglevel', 'error', '-nostdin', '-threads', '2']
        if v_fmt:
            cmd += ['-f', v_fmt]
        cmd += ['-i', f'pipe:{v_r}']
        if a_fmt:
            cmd += ['-f', a_fmt]
        cmd += [
            '-i', f'pipe:{a_r}',
            '-map', '0:V:0', '-map', '1:a:0', '-sn', '-dn', '-c', 'copy',
        ]
        if use_adts:
            cmd += ['-bsf:a', 'aac_adtstoasc']
        cmd += ['-max_muxing_queue_size', '1024', '-avoid_negative_ts', 'make_zero']
        if out_ext == 'mp4':
            cmd += ['-f', 'mp4', '-movflags', '+empty_moov+delay_moov+frag_keyframe+default_base_moof', 'pipe:1']
        else:
            cmd += ['-f', 'matroska', 'pipe:1']

        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=1, stderr=2, pass_fds=(v_r, a_r))
        os.close(v_r)
        os.close(a_r)

        vq = queue.Queue(maxsize=48)
        aq = queue.Queue(maxsize=48)
        aborted = threading.Event()
        _ZERO_64K = b'\x00' * 65536

        def zero_buf(buf):
            if not buf:
                return
            mv = memoryview(buf)
            try:
                n = len(mv)
                pos = 0
                while pos < n:
                    step = 65536 if (n - pos) > 65536 else (n - pos)
                    mv[pos:pos + step] = _ZERO_64K[:step]
                    pos += step
            finally:
                mv.release()

        def safe_put(q, item):
            while not aborted.is_set():
                try:
                    q.put(item, timeout=0.2)
                    return True
                except queue.Full:
                    continue
            return False

        def pump(fd, q):
            try:
                while True:
                    chunk = q.get()
                    if chunk is None:
                        break
                    try:
                        mv = memoryview(chunk)
                        try:
                            pos = 0
                            while pos < len(mv):
                                if aborted.is_set():
                                    return
                                pos += os.write(fd, mv[pos:])
                        finally:
                            mv.release()
                    finally:
                        zero_buf(chunk)
            except Exception:
                aborted.set()
            finally:
                try:
                    os.close(fd)
                except OSError:
                    pass

        tv = threading.Thread(target=pump, args=(v_w, vq), daemon=True)
        ta = threading.Thread(target=pump, args=(a_w, aq), daemon=True)
        tv.start()
        ta.start()

        stdin = sys.stdin.buffer
        v_eof = False
        a_eof = False
        try:
            while not aborted.is_set():
                hdr = stdin.read(5)
                if not hdr or len(hdr) < 5:
                    break
                ftype, flen = struct.unpack('>BI', hdr)
                if ftype == 4:
                    aborted.set()
                    proc.kill()
                    raise SystemExit(2)
                if ftype == 2:
                    v_eof = True
                    safe_put(vq, None)
                    continue
                if ftype == 3:
                    a_eof = True
                    safe_put(aq, None)
                    continue
                data = bytearray(flen)
                mv = memoryview(data)
                got = 0
                try:
                    while got < flen:
                        n = stdin.readinto(mv[got:])
                        if not n:
                            aborted.set()
                            proc.kill()
                            raise SystemExit(3)
                        got += n
                finally:
                    mv.release()
                if ftype == 0:
                    if not safe_put(vq, data):
                        zero_buf(data)
                        break
                elif ftype == 1:
                    if not safe_put(aq, data):
                        zero_buf(data)
                        break
                else:
                    zero_buf(data)
            if not (v_eof and a_eof) or aborted.is_set():
                aborted.set()
                proc.kill()
                raise SystemExit(4)
            tv.join()
            ta.join()
            rc = proc.wait()
            raise SystemExit(rc if not aborted.is_set() else 5)
        finally:
            if aborted.is_set():
                try:
                    proc.kill()
                except Exception:
                    pass
    """.trimIndent()
}
