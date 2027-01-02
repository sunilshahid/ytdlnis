package com.deniscerri.ytdl.idm.youtube

import com.deniscerri.ytdl.idm.VortexJobSpec
import com.deniscerri.ytdl.idm.VortexSabrFormatSpec
import com.deniscerri.ytdl.idm.engine.SabrFallbackToYtDlp
import com.deniscerri.ytdl.idm.engine.VortexCancelledException
import com.deniscerri.ytdl.idm.engine.VortexProgressSnapshot
import com.deniscerri.ytdl.idm.engine.VortexRemuxer
import com.deniscerri.ytdl.idm.engine.VortexTransferManager
import com.deniscerri.ytdl.idm.network.VortexHeaderSanitizer
import com.deniscerri.ytdl.idm.network.VortexHttpClientFactory
import com.deniscerri.ytdl.work.VaultDownloadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

/**
 * Native YouTube SABR/UMP downloader for Vortex Engine (Phase 7):
 * - Drives YouTube's Server-Side ABR binary protocol (`VideoPlaybackAbrRequest` over UMP)
 *   using fresh browser-captured `ustreamerConfig`, `clientInfo`, `poToken`, and `sabrContexts`.
 * - Tracks composite format keys (`"$itag:$xtags"`), unfinished-track `player_time_ms`
 *   advancement, `segment_length_bytes` truncation guards, server-returned `playbackCookie`
 *   (NEVER browser `19.3`), and strict HTTPS `.googlevideo.com` SSRF redirect validation.
 * - Normal mode: writes video & audio fMP4 boxes to `tempDir` and remuxes via [VortexRemuxer].
 * - Private Vault mode: **decoupled dual queues (`videoPipeQueue` + `audioPipeQueue`) + two
 *   dedicated pipe-writer coroutines** feeding [VortexRemuxer.streamDualToVault] with
 *   [VAULT_RAM_SKEW_GUARD] (prevents both >128 KiB single-track burst deadlocks AND unbounded
 *   RAM growth on 4 GB devices).
 * - On attestation/bot-check/error/missing context, throws typed [SabrFallbackToYtDlp] so
 *   Normal downloads seamlessly fall back on the same Room row and Vault falls back in-place.
 */
object VortexYoutubeSabrDownloader {

    private val PROTOBUF_MEDIA_TYPE = "application/x-protobuf".toMediaType()
    private const val MAX_SABR_ROUNDS = 2_000
    private const val MAX_CONSECUTIVE_EMPTY_ROUNDS = 3
    private const val MAX_CONSECUTIVE_IO_RETRIES = 6
    private const val DEFAULT_VAULT_SKEW_GUARD_BYTES = 16 * 1024 * 1024L

    fun register() {
        VortexTransferManager.sabrNormalExecutor = { context, spec, tempDir, processId, isCancelled, isVpnBlocked, onProgress ->
            downloadNormalToDisk(
                client = VortexHttpClientFactory.createAdaptiveClient(context),
                spec = spec,
                tempDir = tempDir,
                processId = processId,
                isCancelled = isCancelled,
                isVpnBlocked = isVpnBlocked,
                onProgress = onProgress,
            )
        }
        VaultDownloadWorker.sabrVaultExecutor = { context, spec, workDir, processId, maxRamBytes, isCancelled, isVpnBlocked, onProgress, consumeOutput ->
            streamToVault(
                client = VortexHttpClientFactory.createAdaptiveClient(context),
                spec = spec,
                workDir = workDir,
                processId = processId,
                maxRamBytes = maxRamBytes,
                isCancelled = isCancelled,
                isVpnBlocked = isVpnBlocked,
                onProgress = onProgress,
                consumeOutput = consumeOutput,
            )
        }
    }

    /**
     * Strict SSRF host guard for SABR requests & `SABR_REDIRECT` parts:
     * MUST be HTTPS and end with `.googlevideo.com` (or local loopback in unit tests when [allowLoopbackForTest] is true).
     */
    internal fun isAllowedSabrUrl(url: HttpUrl, allowLoopbackForTest: Boolean = false): Boolean {
        val host = url.host.lowercase(Locale.ROOT)
        if (allowLoopbackForTest && (host == "127.0.0.1" || host == "localhost")) {
            return true
        }
        if (!url.isHttps) return false
        return host == "googlevideo.com" || host.endsWith(".googlevideo.com")
    }

    private data class TrackState(
        val formatId: SabrProtoWire.FormatId,
        val isVideo: Boolean,
        var initReceived: Boolean = false,
        var lastSegmentIndex: Int = 0,
        var bufferedStartMs: Long = 0L,
        var bufferedDurationMs: Long = 0L,
        var endSegmentNumber: Int = 0,
        var endTimeMs: Long = 0L,
        var completed: Boolean = false,
        var bytesWritten: Long = 0L,
        val pendingBeforeInit: TreeMap<Int, ByteArray> = TreeMap(),
        var pendingBeforeInitBytes: Long = 0L,
    ) {
        fun clearPendingBeforeInit() {
            pendingBeforeInit.values.forEach { it.fill(0) }
            pendingBeforeInit.clear()
            pendingBeforeInitBytes = 0L
        }
    }

    private data class ActiveSegmentBuffer(
        val header: SabrProtoWire.MediaHeader,
        val trackKey: String,
        val buffer: ByteArrayOutputStream = ByteArrayOutputStream(32 * 1024),
    )

    /**
     * Core SABR loop pumping verified fMP4 init + media segments to [onVideoChunk] and [onAudioChunk].
     * Pure JVM testable against a local mock UMP HTTP server via [allowLoopbackForTest].
     */
    internal suspend fun runSabrSession(
        client: OkHttpClient,
        spec: VortexJobSpec,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
        onVideoChunk: (ByteArray) -> Unit,
        onAudioChunk: (ByteArray) -> Unit,
        allowLoopbackForTest: Boolean = false,
    ): Long {
        val sabr = spec.sabrContext
            ?: throw SabrFallbackToYtDlp("Missing captured SABR session context")
        if (sabr.streamingUrl.isBlank() || sabr.ustreamerConfigB64.isBlank()) {
            throw SabrFallbackToYtDlp("Incomplete SABR streaming URL or ustreamer config")
        }

        val ustreamerConfig = decodeB64(sabr.ustreamerConfigB64)
            ?: throw SabrFallbackToYtDlp("Invalid ustreamerConfig base64")
        val clientInfoRaw = decodeB64(sabr.clientInfoB64) ?: ByteArray(0)
        val poTokenRaw = decodeB64(sabr.poTokenB64)?.takeIf { it.isNotEmpty() }

        val videoFmt = if (!spec.audioOnly) sabr.selectedVideoFormat?.toWireFormatId() else null
        val audioFmt = sabr.selectedAudioFormat?.toWireFormatId()
        if (videoFmt == null && audioFmt == null) {
            throw SabrFallbackToYtDlp("No target SABR video or audio format selected")
        }

        val tracks = LinkedHashMap<String, TrackState>()
        videoFmt?.let { tracks[it.formatKey] = TrackState(it, isVideo = true) }
        audioFmt?.let { tracks[it.formatKey] = TrackState(it, isVideo = false) }

        val sabrContextsMap = LinkedHashMap<Int, ByteArray>()
        val activeContextTypes = LinkedHashSet<Int>()
        for (c in sabr.sabrContexts) {
            decodeB64(c.valueB64)?.let { bytes ->
                sabrContextsMap[c.type] = bytes
                activeContextTypes.add(c.type)
            }
        }

        var activeStreamingUrl = stripRnParam(sabr.streamingUrl)
        var playbackCookieRaw: ByteArray? = null // Always sourced ONLY from server NEXT_REQUEST_POLICY!
        var requestSeq = 1
        var consecutiveEmptyRounds = 0
        var consecutiveIoErrors = 0
        var totalBytesWritten = 0L
        val startMs = System.nanoTime() / 1_000_000L
        var lastProgressEmitMs = 0L
        val safeHeaders = VortexHeaderSanitizer.sanitizeHeaders(spec.headers)

        val expectedDurationMs = sabr.durationMs.takeIf { it > 0L } ?: spec.durationMs
        val knownTotalBytes = spec.totalBytes.takeIf { it > 0L } ?: -1L
        val targetHeight = sabr.selectedVideoFormat?.height?.takeIf { it > 0 } ?: spec.targetHeight
        val preferVp9 = spec.videoCodecHint.equals("VP9", ignoreCase = true) ||
            (sabr.selectedVideoFormat?.mimeType?.contains("vp9", ignoreCase = true) == true)
        val preferAv1 = spec.videoCodecHint.equals("AV1", ignoreCase = true) ||
            (sabr.selectedVideoFormat?.mimeType?.contains("av01", ignoreCase = true) == true)
        val drcEnabled = sabr.selectedAudioFormat?.isDrc == true
        val voiceBoostEnabled = sabr.selectedAudioFormat?.isVoiceBoost == true
        val audioTrackId = sabr.selectedAudioFormat?.audioTrackId.orEmpty()

        fun buildPhaseLabel(): String {
            val videoTrack = tracks.values.firstOrNull { it.isVideo }
            val audioTrack = tracks.values.firstOrNull { !it.isVideo }
            fun trackPct(t: TrackState): Int {
                if (t.completed) return 100
                val target = t.endTimeMs.takeIf { it > 0L } ?: expectedDurationMs
                return if (target > 0L) ((t.bufferedDurationMs * 100L) / target).toInt().coerceIn(0, 99) else 0
            }
            return buildList {
                videoTrack?.let { add("Video ${trackPct(it)}%") }
                audioTrack?.let { add("Audio ${trackPct(it)}%") }
            }.joinToString(" · ")
        }

        fun emitLiveProgress(force: Boolean, statusOverride: String = "") {
            val nowMs = System.nanoTime() / 1_000_000L
            if (!force && statusOverride.isBlank() && nowMs - lastProgressEmitMs < 350L) return
            lastProgressEmitMs = nowMs
            val elapsedSec = ((nowMs - startMs).coerceAtLeast(1L)) / 1000.0
            val speed = (totalBytesWritten.toDouble() / elapsedSec).toLong().coerceAtLeast(0L)
            val minProgressFrac = tracks.values.minOfOrNull { t ->
                val target = t.endTimeMs.takeIf { it > 0L } ?: expectedDurationMs
                if (t.completed) 1f else if (target > 0L) (t.bufferedDurationMs.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f
            } ?: 0f
            val estTotal = when {
                knownTotalBytes > 0L -> maxOf(knownTotalBytes, totalBytesWritten)
                minProgressFrac > 0.02f -> (totalBytesWritten.toDouble() / minProgressFrac.toDouble()).toLong()
                else -> -1L
            }
            val eta = if (estTotal > totalBytesWritten && speed > 0L) (estTotal - totalBytesWritten) / speed else -1L
            onProgress(
                VortexProgressSnapshot(
                    downloadedBytes = totalBytesWritten,
                    totalBytes = estTotal,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    activeWorkers = tracks.size,
                    segmentFills = tracks.values.map { t ->
                        val target = t.endTimeMs.takeIf { it > 0L } ?: expectedDurationMs
                        if (t.completed) 1f else if (target > 0L) (t.bufferedDurationMs.toFloat() / target.toFloat()).coerceIn(0f, 1f) else 0f
                    },
                    statusText = statusOverride,
                    phase = buildPhaseLabel(),
                )
            )
        }

        try {
            for (round in 1..MAX_SABR_ROUNDS) {
                if (isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
                if (isCancelled()) throw VortexCancelledException()

                val unfinished = tracks.values.filterNot { it.completed }
                if (unfinished.isEmpty()) break

                // Advance playerTimeMs to minimum buffered timestamp across UNFINISHED tracks only
                val playerTimeMs = unfinished.minOf { it.bufferedStartMs + it.bufferedDurationMs }

                val bufferedRanges = tracks.values
                    .filter { it.lastSegmentIndex > 0 || it.bufferedDurationMs > 0L }
                    .map { t ->
                        SabrProtoWire.BufferedRange(
                            formatId = t.formatId,
                            startTimeMs = t.bufferedStartMs,
                            durationMs = t.bufferedDurationMs,
                            startSegmentIndex = 1,
                            endSegmentIndex = t.lastSegmentIndex.coerceAtLeast(1),
                            timeRange = SabrProtoWire.TimeRange(
                                startTicks = t.bufferedStartMs,
                                durationTicks = t.bufferedDurationMs,
                                timescale = 1000,
                            ),
                        )
                    }

                // Field 2 (`initialization_format_ids`): ONLY advertise formats whose init segment
                // we have ALREADY received & written (empty on Round 1 so YouTube sends EBML / ftyp+moov init!).
                val initializedForRound = tracks.values.filter { it.initReceived }.map { it.formatId }
                val unfinishedVideo = unfinished.firstOrNull { it.isVideo }?.formatId
                val unfinishedAudio = unfinished.firstOrNull { !it.isVideo }?.formatId
                val roundEnabledTrackTypes = when {
                    unfinishedVideo != null && unfinishedAudio != null -> 0 // Video + Audio
                    unfinishedAudio != null -> 1                            // Audio only
                    else -> 2                                               // Video only
                }
                val activeContexts = activeContextTypes.mapNotNull { type ->
                    sabrContextsMap[type]?.let { SabrProtoWire.SabrContextEntry(type, it) }
                }
                val unsentContexts = sabrContextsMap.keys.filter { it !in activeContextTypes }

                val reqBodyBytes = SabrProtoWire.encodeAbrRequest(
                    SabrProtoWire.AbrRequestPayload(
                        playerTimeMs = playerTimeMs,
                        enabledTrackTypesBitfield = roundEnabledTrackTypes,
                        initializedFormats = initializedForRound,
                        preferredVideoFormats = listOfNotNull(unfinishedVideo ?: videoFmt),
                        preferredAudioFormats = listOfNotNull(unfinishedAudio ?: audioFmt),
                        bufferedRanges = bufferedRanges,
                        ustreamerConfig = ustreamerConfig,
                        clientInfoRaw = clientInfoRaw,
                        poTokenRaw = poTokenRaw,
                        playbackCookieRaw = playbackCookieRaw,
                        sabrContexts = activeContexts,
                        unsentSabrContexts = unsentContexts,
                        targetHeight = targetHeight,
                        preferVp9 = preferVp9,
                        preferAv1 = preferAv1,
                        drcEnabled = drcEnabled,
                        voiceBoostEnabled = voiceBoostEnabled,
                        audioTrackId = audioTrackId,
                    )
                )

                val roundUrl = appendRnParam(activeStreamingUrl, requestSeq++)
                val parsedUrl = VortexHeaderSanitizer.parseAllowedHttpUrl(roundUrl)
                    ?: throw SabrFallbackToYtDlp("Invalid SABR URL")
                if (!isAllowedSabrUrl(parsedUrl, allowLoopbackForTest)) {
                    throw SabrFallbackToYtDlp("Blocked disallowed SABR host: ${parsedUrl.host}")
                }

                val reqBuilder = Request.Builder()
                    .url(parsedUrl)
                    .post(reqBodyBytes.toRequestBody(PROTOBUF_MEDIA_TYPE))
                for ((k, v) in safeHeaders) {
                    if (!k.equals("Content-Type", ignoreCase = true)) {
                        reqBuilder.header(k, v)
                    }
                }
                val cookieHdr = VortexHeaderSanitizer.resolveCookieHeaderForUrl(
                    targetUrl = parsedUrl.toString(),
                    originalUrl = parsedUrl.toString(),
                    explicitCookieHeader = spec.cookieHeader,
                    netscapeCookies = spec.netscapeCookies,
                )
                if (cookieHdr.isNotEmpty()) {
                    reqBuilder.header("Cookie", cookieHdr)
                }

                var receivedMediaBytesThisRound = 0L
                var redirectApplied = false
                var backoffMs = 0L

                val roundIoError: IOException? = try {
                    val resp = VortexHeaderSanitizer.executeWithSafeRedirects(
                        client = client,
                        initialRequest = reqBuilder.build(),
                        isVpnBlocked = { isCancelled() || isVpnBlocked() },
                        netscapeCookies = spec.netscapeCookies,
                        allowedHostPredicate = { u -> isAllowedSabrUrl(u, allowLoopbackForTest) },
                    )

                    resp.use { r ->
                        if (r.code == 403 || r.code == 401 || r.code == 410) {
                            throw SabrFallbackToYtDlp("SABR server returned HTTP ${r.code}")
                        }
                        if (!r.isSuccessful) {
                            if (r.code >= 500 || r.code == 429) {
                                if (++consecutiveEmptyRounds > MAX_CONSECUTIVE_EMPTY_ROUNDS) {
                                    throw SabrFallbackToYtDlp("SABR transient HTTP ${r.code}")
                                }
                                delay(500L * consecutiveEmptyRounds)
                                return@use
                            }
                            throw SabrFallbackToYtDlp("SABR HTTP ${r.code}")
                        }

                        val reader = UmpCodec.UmpReader(r.body.byteStream())
                        val activeHeaders = HashMap<Int, ActiveSegmentBuffer>()

                        while (true) {
                            if (isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
                            if (isCancelled()) throw VortexCancelledException()
                            val part = reader.nextPart() ?: break
                            try {
                                when (part.type) {
                                    UmpCodec.PART_MEDIA_HEADER -> {
                                        val mh = SabrProtoWire.decodeMediaHeader(part.payload)
                                        val matchedTrack = findMatchingTrack(tracks, mh.effectiveFormatId)
                                        if (matchedTrack != null) {
                                            activeHeaders[mh.headerId] = ActiveSegmentBuffer(
                                                header = mh,
                                                trackKey = matchedTrack.formatId.formatKey,
                                            )
                                        }
                                    }

                                    UmpCodec.PART_MEDIA -> {
                                        if (part.payload.isNotEmpty()) {
                                            val headerId = part.payload[0].toInt() and 0xFF
                                            val segBuf = activeHeaders[headerId]
                                            if (segBuf != null && part.payload.size > 1) {
                                                segBuf.buffer.write(part.payload, 1, part.payload.size - 1)
                                            }
                                        }
                                    }

                                    UmpCodec.PART_MEDIA_END -> {
                                        if (part.payload.isNotEmpty()) {
                                            val headerId = part.payload[0].toInt() and 0xFF
                                            val segBuf = activeHeaders.remove(headerId)
                                            if (segBuf != null) {
                                                val rawData = segBuf.buffer.toByteArray()
                                                val expectedLen = segBuf.header.contentLength
                                                // `segment_length_bytes` truncation guard: skip corrupted short segment so next round re-requests it
                                                val lengthValid = expectedLen <= 0L || rawData.size.toLong() == expectedLen
                                                val track = tracks[segBuf.trackKey]
                                                if (track != null && lengthValid && rawData.isNotEmpty()) {
                                                    val data = if (segBuf.header.compressionType == 1) {
                                                        val unzipped = decompressGzip(rawData)
                                                        rawData.fill(0)
                                                        unzipped
                                                    } else {
                                                        rawData
                                                    }
                                                    val isDupInit = segBuf.header.isInitSeg && track.initReceived
                                                    val isOldSeg = !segBuf.header.isInitSeg &&
                                                        segBuf.header.sequenceNumber > 0 &&
                                                        segBuf.header.sequenceNumber <= track.lastSegmentIndex
                                                    if (!isDupInit && !isOldSeg) {
                                                        val sink: (ByteArray) -> Unit = if (track.isVideo) onVideoChunk else onAudioChunk
                                                        if (segBuf.header.isInitSeg) {
                                                            sink(data)
                                                            receivedMediaBytesThisRound += data.size.toLong()
                                                            totalBytesWritten += data.size.toLong()
                                                            track.bytesWritten += data.size.toLong()
                                                            track.initReceived = true
                                                            // Flush any media segments that arrived earlier in the same round
                                                            if (track.pendingBeforeInit.isNotEmpty()) {
                                                                for ((_, pendingBytes) in track.pendingBeforeInit) {
                                                                    sink(pendingBytes)
                                                                    receivedMediaBytesThisRound += pendingBytes.size.toLong()
                                                                    totalBytesWritten += pendingBytes.size.toLong()
                                                                    track.bytesWritten += pendingBytes.size.toLong()
                                                                }
                                                                track.pendingBeforeInit.clear()
                                                                track.pendingBeforeInitBytes = 0L
                                                            }
                                                        } else if (!track.initReceived) {
                                                            // Hold media segments until container init header (EBML / ftyp+moov) is written first!
                                                            if (track.pendingBeforeInit.size < 8 &&
                                                                track.pendingBeforeInitBytes + data.size.toLong() <= 8L * 1024L * 1024L
                                                            ) {
                                                                val seqKey = segBuf.header.sequenceNumber.takeIf { it > 0 }
                                                                    ?: (track.pendingBeforeInit.size + 1)
                                                                track.pendingBeforeInit[seqKey] = data
                                                                track.pendingBeforeInitBytes += data.size.toLong()
                                                            } else {
                                                                data.fill(0)
                                                            }
                                                        } else {
                                                            sink(data)
                                                            receivedMediaBytesThisRound += data.size.toLong()
                                                            totalBytesWritten += data.size.toLong()
                                                            track.bytesWritten += data.size.toLong()
                                                        }

                                                        if (!segBuf.header.isInitSeg) {
                                                            if (segBuf.header.sequenceNumber > track.lastSegmentIndex) {
                                                                track.lastSegmentIndex = segBuf.header.sequenceNumber
                                                            }
                                                            val segEndMs = segBuf.header.startMs + segBuf.header.durationMs
                                                            if (segEndMs > track.bufferedStartMs + track.bufferedDurationMs) {
                                                                track.bufferedDurationMs = (segEndMs - track.bufferedStartMs).coerceAtLeast(0L)
                                                            } else if (segBuf.header.durationMs > 0L) {
                                                                track.bufferedDurationMs += segBuf.header.durationMs
                                                            }
                                                            if (track.endSegmentNumber > 0 && track.lastSegmentIndex >= track.endSegmentNumber) {
                                                                track.completed = true
                                                            } else if (track.endTimeMs > 0L && (track.bufferedStartMs + track.bufferedDurationMs) >= track.endTimeMs) {
                                                                track.completed = true
                                                            }
                                                        }
                                                        emitLiveProgress(force = false)
                                                    } else {
                                                        data.fill(0)
                                                    }
                                                } else {
                                                    rawData.fill(0)
                                                }
                                            }
                                        }
                                    }

                                    UmpCodec.PART_FORMAT_INITIALIZATION_METADATA -> {
                                        val meta = SabrProtoWire.decodeFormatInitMetadata(part.payload)
                                        val fid = meta.formatId
                                        val track = if (fid != null) findMatchingTrack(tracks, fid) else null
                                        if (track != null) {
                                            if (meta.endSegmentNumber > 0) track.endSegmentNumber = meta.endSegmentNumber
                                            if (meta.endTimeMs > 0L) track.endTimeMs = meta.endTimeMs
                                            if (track.endSegmentNumber > 0 && track.lastSegmentIndex >= track.endSegmentNumber) {
                                                track.completed = true
                                            }
                                        }
                                    }

                                    UmpCodec.PART_NEXT_REQUEST_POLICY -> {
                                        val policy = SabrProtoWire.decodeNextRequestPolicy(part.payload)
                                        if (policy.playbackCookieRaw != null && policy.playbackCookieRaw.isNotEmpty()) {
                                            playbackCookieRaw = policy.playbackCookieRaw
                                        }
                                        if (policy.backoffTimeMs > 0) {
                                            backoffMs = policy.backoffTimeMs.toLong().coerceAtMost(5_000L)
                                        }
                                    }

                                    UmpCodec.PART_SABR_REDIRECT -> {
                                        val redir = SabrProtoWire.decodeSabrRedirect(part.payload)
                                        val redirUrl = VortexHeaderSanitizer.parseAllowedHttpUrl(redir.url)
                                        if (redirUrl != null && isAllowedSabrUrl(redirUrl, allowLoopbackForTest)) {
                                            activeStreamingUrl = stripRnParam(redirUrl.toString())
                                            redirectApplied = true
                                        } else {
                                            throw SabrFallbackToYtDlp("Disallowed SABR redirect host")
                                        }
                                    }

                                    UmpCodec.PART_SABR_ERROR -> {
                                        val err = SabrProtoWire.decodeSabrError(part.payload)
                                        throw SabrFallbackToYtDlp("SABR_ERROR(${err.type}, ${err.code})")
                                    }

                                    UmpCodec.PART_RELOAD_PLAYER_RESPONSE -> {
                                        throw SabrFallbackToYtDlp("Server requested player response reload")
                                    }

                                    UmpCodec.PART_STREAM_PROTECTION_STATUS -> {
                                        val sps = SabrProtoWire.decodeStreamProtectionStatus(part.payload)
                                        if (sps.status == 3) {
                                            throw SabrFallbackToYtDlp("Stream requires BotGuard attestation")
                                        }
                                    }

                                    UmpCodec.PART_SABR_CONTEXT_UPDATE -> {
                                        val upd = SabrProtoWire.decodeSabrContextUpdate(part.payload)
                                        if (upd.type != 0 && upd.valueRaw.isNotEmpty()) {
                                            sabrContextsMap[upd.type] = upd.valueRaw
                                            if (upd.sendByDefault) activeContextTypes.add(upd.type)
                                        }
                                    }

                                    UmpCodec.PART_SABR_CONTEXT_SENDING_POLICY -> {
                                        val pol = SabrProtoWire.decodeSabrContextSendingPolicy(part.payload)
                                        pol.startPolicy.forEach { activeContextTypes.add(it) }
                                        pol.stopPolicy.forEach { activeContextTypes.remove(it) }
                                        pol.discardPolicy.forEach {
                                            activeContextTypes.remove(it)
                                            sabrContextsMap.remove(it)
                                        }
                                    }
                                }
                            } finally {
                                part.payload.fill(0)
                            }
                        }
                    }
                    null
                } catch (e: VortexCancelledException) {
                    throw e
                } catch (e: VortexHeaderSanitizer.VpnBlockedException) {
                    throw e
                } catch (e: SabrFallbackToYtDlp) {
                    throw e
                } catch (ioe: IOException) {
                    ioe
                }

                if (roundIoError != null) {
                    if (isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
                    if (isCancelled()) throw VortexCancelledException()
                    if (receivedMediaBytesThisRound > 0L) {
                        consecutiveIoErrors = 0
                    }
                    if (++consecutiveIoErrors > MAX_CONSECUTIVE_IO_RETRIES) {
                        throw roundIoError
                    }
                    val phase = buildPhaseLabel().ifBlank { "stream" }
                    emitLiveProgress(
                        force = true,
                        statusOverride = "[SABR] Connection interrupted — retrying from $phase ($consecutiveIoErrors/$MAX_CONSECUTIVE_IO_RETRIES)…",
                    )
                    val retryDelayMs = (500L * (1L shl (consecutiveIoErrors - 1).coerceAtMost(3))).coerceAtMost(5_000L)
                    var waited = 0L
                    while (waited < retryDelayMs) {
                        if (isVpnBlocked()) throw VortexHeaderSanitizer.VpnBlockedException()
                        if (isCancelled()) throw VortexCancelledException()
                        val step = (retryDelayMs - waited).coerceAtMost(250L)
                        delay(step)
                        waited += step
                    }
                    continue
                }

                if (receivedMediaBytesThisRound > 0L || redirectApplied) {
                    consecutiveEmptyRounds = 0
                    consecutiveIoErrors = 0
                } else {
                    consecutiveEmptyRounds++
                    if (consecutiveEmptyRounds >= MAX_CONSECUTIVE_EMPTY_ROUNDS) {
                        val allHaveData = tracks.values.all { it.bytesWritten > 0L }
                        if (allHaveData) {
                            tracks.values.forEach { it.completed = true }
                            break
                        }
                        throw SabrFallbackToYtDlp("SABR returned no media after $consecutiveEmptyRounds rounds")
                    }
                }

                emitLiveProgress(force = true)

                if (backoffMs > 0L) {
                    val effectiveDelay = if (receivedMediaBytesThisRound > 0L) {
                        backoffMs.coerceAtMost(150L)
                    } else {
                        backoffMs.coerceAtMost(2_500L)
                    }
                    delay(effectiveDelay)
                }
            }

            if (totalBytesWritten <= 0L) {
                throw SabrFallbackToYtDlp("SABR session produced zero bytes")
            }
            val missingInitTrack = tracks.values.firstOrNull { !it.initReceived }
            if (missingInitTrack != null) {
                throw SabrFallbackToYtDlp("Missing SABR init segment for itag ${missingInitTrack.formatId.itag}")
            }
            return totalBytesWritten
        } finally {
            tracks.values.forEach { it.clearPendingBeforeInit() }
            ustreamerConfig.fill(0)
            clientInfoRaw.fill(0)
            poTokenRaw?.fill(0)
            playbackCookieRaw?.fill(0)
            sabrContextsMap.values.forEach { it.fill(0) }
            sabrContextsMap.clear()
        }
    }

    /**
     * Normal disk mode: writes SABR video & audio WebM/fMP4 tracks into `tempDir` and remuxes via FFmpeg.
     */
    suspend fun downloadNormalToDisk(
        client: OkHttpClient,
        spec: VortexJobSpec,
        tempDir: File,
        processId: String,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
    ): File {
        if (!tempDir.exists()) tempDir.mkdirs()
        val videoIsWebm = spec.sabrContext?.selectedVideoFormat?.mimeType?.contains("webm", ignoreCase = true) == true ||
            spec.videoCodecHint.equals("VP9", ignoreCase = true) ||
            spec.videoCodecHint.equals("VP8", ignoreCase = true)
        val audioIsWebm = spec.sabrContext?.selectedAudioFormat?.mimeType?.contains("webm", ignoreCase = true) == true ||
            spec.audioCodecHint.equals("OPUS", ignoreCase = true) ||
            spec.audioCodecHint.equals("VORBIS", ignoreCase = true)
        val videoFile = File(tempDir, if (videoIsWebm) "sabr_video.webm" else "sabr_video.m4s")
        val audioFile = File(tempDir, if (audioIsWebm) "sabr_audio.webm" else "sabr_audio.m4s")
        var hasVideo = false
        var hasAudio = false

        FileOutputStream(videoFile).use { vOut ->
            FileOutputStream(audioFile).use { aOut ->
                runSabrSession(
                    client = client,
                    spec = spec,
                    isCancelled = isCancelled,
                    isVpnBlocked = isVpnBlocked,
                    onProgress = onProgress,
                    onVideoChunk = { bytes ->
                        vOut.write(bytes)
                        hasVideo = true
                        bytes.fill(0)
                    },
                    onAudioChunk = { bytes ->
                        aOut.write(bytes)
                        hasAudio = true
                        bytes.fill(0)
                    },
                )
                vOut.flush()
                aOut.flush()
            }
        }

        val outExt = VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
            audioOnly = spec.audioOnly || !hasVideo,
        )
        val outDir = File(tempDir, "out").apply { mkdirs() }
        val stem = spec.filename.substringBeforeLast('.').ifBlank { "youtube_video" }
        val outFile = File(outDir, "$stem.$outExt")

        val mergeMsg = if (hasVideo && hasAudio) {
            "[Merger] Merging video + audio into ${outExt.uppercase()}…"
        } else {
            "[Merger] Remuxing into ${outExt.uppercase()}…"
        }
        onProgress(VortexProgressSnapshot(statusText = mergeMsg))
        try {
            VortexRemuxer.remuxDiskFiles(
                processId = processId,
                workDir = tempDir,
                videoInput = if (hasVideo) videoFile else audioFile,
                audioInput = if (hasVideo && hasAudio) audioFile else null,
                outputFile = outFile,
                outputExt = outExt,
                isMpegTsHls = false,
                audioCodecHint = spec.audioCodecHint,
                audioOnly = spec.audioOnly || !hasVideo,
                cancelled = isCancelled,
            )
        } catch (c: VortexCancelledException) {
            throw c
        } catch (ioe: IOException) {
            throw SabrFallbackToYtDlp("SABR remux failed: ${ioe.message?.take(80) ?: "unknown"}")
        }
        return outFile
    }

    /**
     * Decoupled dual-queue Vault RAM skew coordinator:
     * Holds independent bounded [videoQueue] and [audioQueue] drained asynchronously by two
     * dedicated writers so single-track bursts (>128 KiB) can NEVER deadlock waiting on the
     * peer track's OS pipe buffer, while [maxQueuedBytes] (`VAULT_RAM_SKEW_GUARD`) guarantees
     * OOM protection by aborting cleanly with [SabrFallbackToYtDlp] if total skew exceeds cap.
     */
    internal class VaultDualQueueCoordinator(
        private val maxQueuedBytes: Long = DEFAULT_VAULT_SKEW_GUARD_BYTES,
    ) {
        private val videoQueue = LinkedBlockingQueue<ByteArray>()
        private val audioQueue = LinkedBlockingQueue<ByteArray>()
        private val queuedBytes = AtomicLong(0L)
        private val closed = AtomicBoolean(false)
        private val aborted = AtomicBoolean(false)
        private val sentinel = ByteArray(0)

        fun enqueueVideo(chunk: ByteArray) = enqueue(videoQueue, chunk)
        fun enqueueAudio(chunk: ByteArray) = enqueue(audioQueue, chunk)

        private fun enqueue(queue: LinkedBlockingQueue<ByteArray>, chunk: ByteArray) {
            if (aborted.get()) {
                chunk.fill(0)
                throw VortexCancelledException()
            }
            val nextTotal = queuedBytes.addAndGet(chunk.size.toLong())
            if (nextTotal > maxQueuedBytes) {
                queuedBytes.addAndGet(-chunk.size.toLong())
                chunk.fill(0)
                abortAndZero()
                throw SabrFallbackToYtDlp("VAULT_RAM_SKEW_GUARD exceeded ($nextTotal > $maxQueuedBytes)")
            }
            queue.put(chunk)
        }

        fun finishProducers() {
            if (closed.compareAndSet(false, true)) {
                videoQueue.put(sentinel)
                audioQueue.put(sentinel)
            }
        }

        fun abortAndZero() {
            aborted.set(true)
            closed.set(true)
            drainAndZero(videoQueue)
            drainAndZero(audioQueue)
            videoQueue.offer(sentinel)
            audioQueue.offer(sentinel)
        }

        fun drainVideoLoop(isCancelled: () -> Boolean, write: (ByteArray) -> Unit) =
            drainLoop(videoQueue, isCancelled, write)

        fun drainAudioLoop(isCancelled: () -> Boolean, write: (ByteArray) -> Unit) =
            drainLoop(audioQueue, isCancelled, write)

        private fun drainLoop(
            queue: LinkedBlockingQueue<ByteArray>,
            isCancelled: () -> Boolean,
            write: (ByteArray) -> Unit,
        ) {
            while (!aborted.get() && !isCancelled()) {
                val item = queue.poll(200L, TimeUnit.MILLISECONDS) ?: continue
                if (item === sentinel) break
                queuedBytes.addAndGet(-item.size.toLong())
                try {
                    write(item)
                } finally {
                    item.fill(0)
                }
            }
        }

        private fun drainAndZero(queue: LinkedBlockingQueue<ByteArray>) {
            while (true) {
                val item = queue.poll() ?: break
                if (item !== sentinel) {
                    queuedBytes.addAndGet(-item.size.toLong())
                    item.fill(0)
                }
            }
        }
    }

    /**
     * Zero-disk Private Vault SABR streaming path using decoupled dual queues + zero-NDK
     * [VortexRemuxer.streamDualToVault] straight into `VaultImporter.ingestStream`.
     */
    fun streamToVault(
        client: OkHttpClient,
        spec: VortexJobSpec,
        workDir: File,
        processId: String,
        maxRamBytes: Int,
        isCancelled: () -> Boolean,
        isVpnBlocked: () -> Boolean,
        onProgress: (VortexProgressSnapshot) -> Unit,
        consumeOutput: (InputStream) -> Unit,
    ): Pair<String, Long> {
        val sabrCtx = spec.sabrContext
        val videoFmt = sabrCtx?.selectedVideoFormat
        val isAudioOnly = spec.audioOnly || videoFmt == null
        val outputExt = VortexRemuxer.resolveOutputContainer(
            requestedContainer = spec.container,
            videoCodecHint = spec.videoCodecHint,
            audioCodecHint = spec.audioCodecHint,
            audioOnly = isAudioOnly,
        )
        val audioIsWebm = sabrCtx?.selectedAudioFormat?.mimeType?.contains("webm", ignoreCase = true) == true ||
            spec.audioCodecHint.equals("OPUS", ignoreCase = true) ||
            spec.audioCodecHint.equals("VORBIS", ignoreCase = true)
        val audioPipeFmt = if (audioIsWebm) "matroska" else "mp4"

        if (isAudioOnly) {
            val sessionErr = AtomicReference<Throwable?>(null)
            val vaultAudioExt = if (outputExt == "mp4" || outputExt == "m4a") outputExt else "mkv"
            VortexRemuxer.streamSingleToVault(
                processId = processId,
                workDir = workDir,
                outputExt = vaultAudioExt,
                isMpegTsHls = false,
                audioCodecHint = spec.audioCodecHint,
                audioOnly = true,
                inputFormatHint = audioPipeFmt,
                cancelled = { isCancelled() || isVpnBlocked() },
                feedInput = { pipeOut ->
                    runBlocking(Dispatchers.IO) {
                        try {
                            runSabrSession(
                                client = client,
                                spec = spec.copy(audioOnly = true),
                                isCancelled = isCancelled,
                                isVpnBlocked = isVpnBlocked,
                                onProgress = onProgress,
                                onVideoChunk = { chunk -> chunk.fill(0) },
                                onAudioChunk = { chunk ->
                                    try {
                                        pipeOut.write(chunk)
                                    } finally {
                                        chunk.fill(0)
                                    }
                                },
                            )
                        } catch (t: Throwable) {
                            sessionErr.compareAndSet(null, t)
                            throw t
                        }
                    }
                },
                consumeOutput = consumeOutput,
            )
            sessionErr.get()?.let { throw it }
            return vaultAudioExt to (sabrCtx?.durationMs ?: spec.durationMs)
        }

        val skewGuard = maxRamBytes.toLong().coerceAtLeast(8L * 1024L * 1024L)
        val coordinator = VaultDualQueueCoordinator(maxQueuedBytes = skewGuard)
        val sessionErr = AtomicReference<Throwable?>(null)

        val videoIsWebm = videoFmt.mimeType.contains("webm", ignoreCase = true) ||
            spec.videoCodecHint.equals("VP9", ignoreCase = true) ||
            spec.videoCodecHint.equals("VP8", ignoreCase = true)
        val videoPipeFmt = if (videoIsWebm) "matroska" else "mp4"

        VortexRemuxer.streamDualToVault(
            processId = processId,
            workDir = workDir,
            outputExt = outputExt,
            isMpegTsHls = false,
            audioCodecHint = spec.audioCodecHint,
            cancelled = { isCancelled() || isVpnBlocked() },
            videoInputFormat = videoPipeFmt,
            audioInputFormat = audioPipeFmt,
            feedTracks = { feeder ->
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val vWriter = scope.async {
                        coordinator.drainVideoLoop(isCancelled) { chunk -> feeder.writeVideo(chunk) }
                        feeder.finishVideo()
                    }
                    val aWriter = scope.async {
                        coordinator.drainAudioLoop(isCancelled) { chunk -> feeder.writeAudio(chunk) }
                        feeder.finishAudio()
                    }
                    runBlocking(Dispatchers.IO) {
                        try {
                            runSabrSession(
                                client = client,
                                spec = spec,
                                isCancelled = isCancelled,
                                isVpnBlocked = isVpnBlocked,
                                onProgress = onProgress,
                                onVideoChunk = { coordinator.enqueueVideo(it) },
                                onAudioChunk = { coordinator.enqueueAudio(it) },
                            )
                            coordinator.finishProducers()
                            vWriter.await()
                            aWriter.await()
                        } catch (t: Throwable) {
                            sessionErr.compareAndSet(null, t)
                            coordinator.abortAndZero()
                            feeder.abort()
                            throw t
                        }
                    }
                } finally {
                    coordinator.abortAndZero()
                    scope.cancel()
                }
            },
            consumeOutput = consumeOutput,
        )

        sessionErr.get()?.let { throw it }
        return outputExt to sabrCtx.durationMs
    }

    private fun findMatchingTrack(
        tracks: Map<String, TrackState>,
        fid: SabrProtoWire.FormatId,
    ): TrackState? {
        tracks[fid.formatKey]?.let { return it }
        // Fallback match by itag when server omits xtags in response header
        return tracks.values.firstOrNull { it.formatId.itag == fid.itag }
    }

    private fun VortexSabrFormatSpec.toWireFormatId(): SabrProtoWire.FormatId =
        SabrProtoWire.FormatId(itag = itag, lastModifiedUs = lastModifiedUs, xtags = xtags)

    private fun decompressGzip(compressed: ByteArray): ByteArray {
        return GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
    }

    private fun decodeB64(raw: String): ByteArray? {
        if (raw.isBlank()) return null
        return runCatching {
            val cleaned = raw.trim().replace('-', '+').replace('_', '/')
            val pad = (4 - (cleaned.length % 4)) % 4
            Base64.getDecoder().decode(cleaned + "=".repeat(pad))
        }.getOrNull()
    }

    internal fun stripRnParam(url: String): String {
        val noLead = url.replace(Regex("([?&])rn=[^&]*&"), "$1")
        return noLead.replace(Regex("[?&]rn=[^&]*$"), "")
    }

    private fun appendRnParam(url: String, rn: Int): String {
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}rn=$rn"
    }
}
