package com.deniscerri.ytdl.idm.youtube

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Zero-dependency manual Protobuf LEB128 wire encoder & decoder for YouTube's SABR protocol
 * (`VideoPlaybackAbrRequest`, `ClientAbrState`, `BufferedRange`, `FormatId`, `StreamerContext`,
 * `MediaHeader`, `FormatInitializationMetadata`, `NextRequestPolicy`, `SabrRedirect`,
 * `SabrError`, `StreamProtectionStatus`, `SabrContextUpdate`, `SabrContextSendingPolicy`).
 */
object SabrProtoWire {

    private const val WIRE_VARINT = 0
    private const val WIRE_FIXED64 = 1
    private const val WIRE_LEN = 2
    private const val WIRE_FIXED32 = 5

    // ── Low-level Protobuf Wire Writer & Reader ─────────────────────────────

    class WireWriter {
        private val out = ByteArrayOutputStream(128)

        fun writeVarintField(fieldNumber: Int, value: Long) {
            if (value == 0L) return
            writeTag(fieldNumber, WIRE_VARINT)
            writeRawVarint64(value)
        }

        fun writeVarintFieldAlways(fieldNumber: Int, value: Long) {
            writeTag(fieldNumber, WIRE_VARINT)
            writeRawVarint64(value)
        }

        fun writeBoolField(fieldNumber: Int, value: Boolean) {
            if (!value) return
            writeTag(fieldNumber, WIRE_VARINT)
            out.write(1)
        }

        fun writeBytesField(fieldNumber: Int, bytes: ByteArray?) {
            if (bytes == null || bytes.isEmpty()) return
            writeTag(fieldNumber, WIRE_LEN)
            writeRawVarint64(bytes.size.toLong())
            out.write(bytes)
        }

        fun writeStringField(fieldNumber: Int, text: String?) {
            if (text.isNullOrEmpty()) return
            writeBytesField(fieldNumber, text.toByteArray(StandardCharsets.UTF_8))
        }

        fun writeMessageField(fieldNumber: Int, build: WireWriter.() -> Unit) {
            val nested = WireWriter().apply(build).toByteArray()
            if (nested.isNotEmpty()) {
                writeBytesField(fieldNumber, nested)
            }
        }

        private fun writeTag(fieldNumber: Int, wireType: Int) {
            writeRawVarint64(((fieldNumber shl 3) or wireType).toLong())
        }

        private fun writeRawVarint64(value: Long) {
            var v = value
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v.toInt() and 0x7F) or 0x80))
                v = v ushr 7
            }
            out.write(v.toInt() and 0x7F)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    class WireReader(private val data: ByteArray, start: Int = 0, private val end: Int = data.size) {
        private var pos: Int = start

        fun hasRemaining(): Boolean = pos < end

        fun readTag(): Pair<Int, Int>? {
            if (pos >= end) return null
            val raw = readVarint64()
            val fieldNum = (raw ushr 3).toInt()
            val wireType = (raw and 7L).toInt()
            if (fieldNum <= 0) throw IOException("Invalid protobuf field number: $fieldNum")
            return fieldNum to wireType
        }

        fun readVarint64(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                if (pos >= end) throw EOFException("Truncated protobuf varint")
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IOException("Malformed protobuf varint (>10 bytes)")
        }

        fun readBytes(): ByteArray {
            val len = readVarint64().toInt()
            if (len < 0 || pos + len > end) throw EOFException("Truncated protobuf length-delimited field")
            val slice = data.copyOfRange(pos, pos + len)
            pos += len
            return slice
        }

        fun readString(): String = String(readBytes(), StandardCharsets.UTF_8)

        fun skipField(wireType: Int) {
            when (wireType) {
                WIRE_VARINT -> readVarint64()
                WIRE_FIXED64 -> {
                    if (pos + 8 > end) throw EOFException("Truncated fixed64")
                    pos += 8
                }
                WIRE_LEN -> {
                    val len = readVarint64().toInt()
                    if (len < 0 || pos + len > end) throw EOFException("Truncated len field")
                    pos += len
                }
                WIRE_FIXED32 -> {
                    if (pos + 4 > end) throw EOFException("Truncated fixed32")
                    pos += 4
                }
                else -> throw IOException("Unsupported protobuf wire type: $wireType")
            }
        }
    }

    // ── SABR Request Models & Encoders ──────────────────────────────────────

    data class FormatId(
        val itag: Int,
        val lastModifiedUs: Long = 0L,
        val xtags: String = "",
    ) {
        val formatKey: String get() = "$itag:$xtags"
    }

    data class TimeRange(
        val startTicks: Long,
        val durationTicks: Long,
        val timescale: Int = 1000,
    )

    data class BufferedRange(
        val formatId: FormatId,
        val startTimeMs: Long,
        val durationMs: Long,
        val startSegmentIndex: Int,
        val endSegmentIndex: Int,
        val timeRange: TimeRange? = null,
    )

    data class SabrContextEntry(
        val type: Int,
        val value: ByteArray,
    )

    data class AbrRequestPayload(
        val playerTimeMs: Long,
        val enabledTrackTypesBitfield: Int, // 0 = Video+Audio, 1 = Audio only, 2 = Video only
        /** Field 2 (`initialization_format_ids`): formats whose init segment the client ALREADY received. */
        val initializedFormats: List<FormatId>,
        /** Field 17 (`selected_video_format_ids` / `pvi`). */
        val preferredVideoFormats: List<FormatId>,
        /** Field 16 (`selected_audio_format_ids` / `pai`). */
        val preferredAudioFormats: List<FormatId>,
        val bufferedRanges: List<BufferedRange>,
        val ustreamerConfig: ByteArray,
        val clientInfoRaw: ByteArray,
        val poTokenRaw: ByteArray?,
        val playbackCookieRaw: ByteArray?,
        val sabrContexts: List<SabrContextEntry>,
        val unsentSabrContexts: List<Int> = emptyList(),
        val bandwidthEstimateBps: Long = 20_000_000L,
        val targetHeight: Int = 0,
        val preferVp9: Boolean = false,
        val preferAv1: Boolean = false,
        val drcEnabled: Boolean = false,
        val voiceBoostEnabled: Boolean = false,
        val audioTrackId: String = "",
    )

    fun encodeAbrRequest(req: AbrRequestPayload): ByteArray = WireWriter().apply {
        // Field 1: ClientAbrState
        writeMessageField(1) {
            if (req.targetHeight > 0) {
                writeVarintField(16, req.targetHeight.toLong()) // last_manual_selected_resolution
                writeVarintField(21, req.targetHeight.toLong()) // sticky_resolution
            }
            writeVarintField(23, req.bandwidthEstimateBps)        // bandwidth_estimate_bytes_per_sec
            writeVarintFieldAlways(28, req.playerTimeMs.coerceAtLeast(0L))
            writeVarintFieldAlways(40, req.enabledTrackTypesBitfield.toLong())
            if (req.drcEnabled) writeBoolField(46, true)
            if (req.preferVp9) writeBoolField(58, true)
            if (req.preferAv1) {
                writeVarintField(59, maxOf(2160, req.targetHeight).toLong()) // av1_quality_threshold
            }
            if (req.audioTrackId.isNotBlank()) {
                writeStringField(69, req.audioTrackId) // audio_track_id
            }
            if (req.voiceBoostEnabled) writeBoolField(76, true) // enable_voice_boost
        }
        // Field 2: initialization_format_ids (ONLY formats already initialized; empty on Round 1!)
        for (fmt in req.initializedFormats) {
            writeFormatIdField(2, fmt)
        }
        // Field 3: buffered_ranges (repeated BufferedRange)
        for (br in req.bufferedRanges) {
            writeMessageField(3) {
                writeFormatIdField(1, br.formatId)
                writeVarintFieldAlways(2, br.startTimeMs)
                writeVarintFieldAlways(3, br.durationMs)
                writeVarintFieldAlways(4, br.startSegmentIndex.toLong())
                writeVarintFieldAlways(5, br.endSegmentIndex.toLong())
                br.timeRange?.let { tr ->
                    writeMessageField(6) {
                        writeVarintFieldAlways(1, tr.startTicks)
                        writeVarintFieldAlways(2, tr.durationTicks)
                        writeVarintFieldAlways(3, tr.timescale.toLong())
                    }
                }
            }
        }
        // Field 5: video_playback_ustreamer_config
        writeBytesField(5, req.ustreamerConfig)
        // Field 16: selected_audio_format_ids
        for (af in req.preferredAudioFormats) {
            writeFormatIdField(16, af)
        }
        // Field 17: selected_video_format_ids
        for (vf in req.preferredVideoFormats) {
            writeFormatIdField(17, vf)
        }
        // Field 19: StreamerContext
        writeMessageField(19) {
            writeBytesField(1, req.clientInfoRaw)
            writeBytesField(2, req.poTokenRaw)
            writeBytesField(3, req.playbackCookieRaw)
            for (ctx in req.sabrContexts) {
                writeMessageField(5) {
                    writeVarintFieldAlways(1, ctx.type.toLong())
                    writeBytesField(2, ctx.value)
                }
            }
            for (unsentType in req.unsentSabrContexts) {
                writeVarintField(6, unsentType.toLong())
            }
        }
    }.toByteArray()

    private fun WireWriter.writeFormatIdField(fieldNumber: Int, fmt: FormatId) {
        writeMessageField(fieldNumber) {
            writeVarintField(1, fmt.itag.toLong())
            writeVarintField(2, fmt.lastModifiedUs)
            writeStringField(3, fmt.xtags)
        }
    }

    // ── SABR Response Part Models & Decoders ────────────────────────────────

    data class MediaHeader(
        val headerId: Int = 0,
        val videoId: String = "",
        val itag: Int = 0,
        val lastModifiedUs: Long = 0L,
        val xtags: String = "",
        val startRange: Long = 0L,
        val compressionType: Int = 0,
        val isInitSeg: Boolean = false,
        val sequenceNumber: Int = 0,
        val startMs: Long = 0L,
        val durationMs: Long = 0L,
        val contentLength: Long = -1L,
        val formatId: FormatId? = null,
    ) {
        val effectiveFormatId: FormatId
            get() = formatId ?: FormatId(itag, lastModifiedUs, xtags)
    }

    data class FormatInitializationMetadata(
        val videoId: String = "",
        val formatId: FormatId? = null,
        val endTimeMs: Long = 0L,
        val endSegmentNumber: Int = 0,
        val mimeType: String = "",
    )

    data class NextRequestPolicy(
        val targetAudioReadaheadMs: Int = 0,
        val targetVideoReadaheadMs: Int = 0,
        val backoffTimeMs: Int = 0,
        val playbackCookieRaw: ByteArray? = null,
    )

    data class SabrRedirect(val url: String = "")

    data class SabrError(val type: String = "", val code: Int = 0)

    data class StreamProtectionStatus(val status: Int = 1)

    data class SabrContextUpdate(
        val type: Int = 0,
        val scope: Int = 0,
        val valueRaw: ByteArray = ByteArray(0),
        val sendByDefault: Boolean = false,
        val writePolicy: Int = 0,
    )

    data class SabrContextSendingPolicy(
        val startPolicy: List<Int> = emptyList(),
        val stopPolicy: List<Int> = emptyList(),
        val discardPolicy: List<Int> = emptyList(),
    )

    fun decodeFormatId(bytes: ByteArray): FormatId {
        val r = WireReader(bytes)
        var itag = 0
        var lmt = 0L
        var xtags = ""
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> itag = r.readVarint64().toInt()
                fn == 2 && wt == WIRE_VARINT -> lmt = r.readVarint64()
                fn == 3 && wt == WIRE_LEN -> xtags = r.readString()
                else -> r.skipField(wt)
            }
        }
        return FormatId(itag, lmt, xtags)
    }

    fun decodeTimeRange(bytes: ByteArray): TimeRange {
        val r = WireReader(bytes)
        var startTicks = 0L
        var durTicks = 0L
        var timescale = 1000
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> startTicks = r.readVarint64()
                fn == 2 && wt == WIRE_VARINT -> durTicks = r.readVarint64()
                fn == 3 && wt == WIRE_VARINT -> timescale = r.readVarint64().toInt().coerceAtLeast(1)
                else -> r.skipField(wt)
            }
        }
        return TimeRange(startTicks = startTicks, durationTicks = durTicks, timescale = timescale)
    }

    fun decodeMediaHeader(bytes: ByteArray): MediaHeader {
        val r = WireReader(bytes)
        var headerId = 0
        var videoId = ""
        var itag = 0
        var lmt = 0L
        var xtags = ""
        var startRange = 0L
        var compressionType = 0
        var isInitSeg = false
        var seqNum = 0
        var startMs = 0L
        var durMs = 0L
        var contentLen = -1L
        var fmtId: FormatId? = null
        var timeRange: TimeRange? = null
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> headerId = r.readVarint64().toInt()
                fn == 2 && wt == WIRE_LEN -> videoId = r.readString()
                fn == 3 && wt == WIRE_VARINT -> itag = r.readVarint64().toInt()
                fn == 4 && wt == WIRE_VARINT -> lmt = r.readVarint64()
                fn == 5 && wt == WIRE_LEN -> xtags = r.readString()
                fn == 6 && wt == WIRE_VARINT -> startRange = r.readVarint64()
                fn == 7 && wt == WIRE_VARINT -> compressionType = r.readVarint64().toInt()
                fn == 8 && wt == WIRE_VARINT -> isInitSeg = r.readVarint64() != 0L
                fn == 9 && wt == WIRE_VARINT -> seqNum = r.readVarint64().toInt()
                fn == 11 && wt == WIRE_VARINT -> startMs = r.readVarint64()
                fn == 12 && wt == WIRE_VARINT -> durMs = r.readVarint64()
                fn == 13 && wt == WIRE_LEN -> fmtId = decodeFormatId(r.readBytes())
                fn == 14 && wt == WIRE_VARINT -> contentLen = r.readVarint64()
                fn == 15 && wt == WIRE_LEN -> timeRange = decodeTimeRange(r.readBytes())
                else -> r.skipField(wt)
            }
        }
        if (timeRange != null && timeRange.timescale > 0) {
            if (startMs <= 0L && timeRange.startTicks > 0L) {
                startMs = (timeRange.startTicks * 1000L) / timeRange.timescale
            }
            if (durMs <= 0L && timeRange.durationTicks > 0L) {
                durMs = (timeRange.durationTicks * 1000L) / timeRange.timescale
            }
        }
        return MediaHeader(
            headerId = headerId,
            videoId = videoId,
            itag = itag,
            lastModifiedUs = lmt,
            xtags = xtags,
            startRange = startRange,
            compressionType = compressionType,
            isInitSeg = isInitSeg,
            sequenceNumber = seqNum,
            startMs = startMs,
            durationMs = durMs,
            contentLength = contentLen,
            formatId = fmtId,
        )
    }

    fun decodeFormatInitMetadata(bytes: ByteArray): FormatInitializationMetadata {
        val r = WireReader(bytes)
        var videoId = ""
        var fmtId: FormatId? = null
        var endTimeMs = 0L
        var endSegNum = 0
        var mimeType = ""
        var endTimeTicks = 0L
        var endTimeTimescale = 0L
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_LEN -> videoId = r.readString()
                fn == 2 && wt == WIRE_LEN -> fmtId = decodeFormatId(r.readBytes())
                fn == 3 && wt == WIRE_VARINT -> endTimeMs = r.readVarint64()
                fn == 4 && wt == WIRE_VARINT -> endSegNum = r.readVarint64().toInt()
                fn == 5 && wt == WIRE_LEN -> mimeType = r.readString()
                fn == 9 && wt == WIRE_VARINT -> endTimeTicks = r.readVarint64()
                fn == 10 && wt == WIRE_VARINT -> endTimeTimescale = r.readVarint64()
                else -> r.skipField(wt)
            }
        }
        if (endTimeMs <= 0L && endTimeTicks > 0L && endTimeTimescale > 0L) {
            endTimeMs = (endTimeTicks * 1000L + endTimeTimescale - 1L) / endTimeTimescale
        }
        return FormatInitializationMetadata(videoId, fmtId, endTimeMs, endSegNum, mimeType)
    }

    fun decodeNextRequestPolicy(bytes: ByteArray): NextRequestPolicy {
        val r = WireReader(bytes)
        var audioAhead = 0
        var videoAhead = 0
        var backoff = 0
        var cookie: ByteArray? = null
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> audioAhead = r.readVarint64().toInt()
                fn == 2 && wt == WIRE_VARINT -> videoAhead = r.readVarint64().toInt()
                fn == 4 && wt == WIRE_VARINT -> backoff = r.readVarint64().toInt()
                fn == 7 && wt == WIRE_LEN -> cookie = r.readBytes()
                else -> r.skipField(wt)
            }
        }
        return NextRequestPolicy(audioAhead, videoAhead, backoff, cookie)
    }

    fun decodeSabrRedirect(bytes: ByteArray): SabrRedirect {
        val r = WireReader(bytes)
        var url = ""
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            if (fn == 1 && wt == WIRE_LEN) url = r.readString() else r.skipField(wt)
        }
        return SabrRedirect(url)
    }

    fun decodeSabrError(bytes: ByteArray): SabrError {
        val r = WireReader(bytes)
        var type = ""
        var code = 0
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_LEN -> type = r.readString()
                fn == 2 && wt == WIRE_VARINT -> code = r.readVarint64().toInt()
                else -> r.skipField(wt)
            }
        }
        return SabrError(type, code)
    }

    fun decodeStreamProtectionStatus(bytes: ByteArray): StreamProtectionStatus {
        val r = WireReader(bytes)
        var status = 1
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            if (fn == 1 && wt == WIRE_VARINT) status = r.readVarint64().toInt() else r.skipField(wt)
        }
        return StreamProtectionStatus(status)
    }

    fun decodeSabrContextUpdate(bytes: ByteArray): SabrContextUpdate {
        val r = WireReader(bytes)
        var type = 0
        var scope = 0
        var value = ByteArray(0)
        var sendByDefault = false
        var writePolicy = 0
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> type = r.readVarint64().toInt()
                fn == 2 && wt == WIRE_VARINT -> scope = r.readVarint64().toInt()
                fn == 3 && wt == WIRE_LEN -> value = r.readBytes()
                fn == 4 && wt == WIRE_VARINT -> sendByDefault = r.readVarint64() != 0L
                fn == 5 && wt == WIRE_VARINT -> writePolicy = r.readVarint64().toInt()
                else -> r.skipField(wt)
            }
        }
        return SabrContextUpdate(type, scope, value, sendByDefault, writePolicy)
    }

    fun decodeSabrContextSendingPolicy(bytes: ByteArray): SabrContextSendingPolicy {
        val r = WireReader(bytes)
        val start = mutableListOf<Int>()
        val stop = mutableListOf<Int>()
        val discard = mutableListOf<Int>()
        while (r.hasRemaining()) {
            val (fn, wt) = r.readTag() ?: break
            when {
                fn == 1 && wt == WIRE_VARINT -> start.add(r.readVarint64().toInt())
                fn == 2 && wt == WIRE_VARINT -> stop.add(r.readVarint64().toInt())
                fn == 3 && wt == WIRE_VARINT -> discard.add(r.readVarint64().toInt())
                fn in 1..3 && wt == WIRE_LEN -> {
                    val packed = WireReader(r.readBytes())
                    while (packed.hasRemaining()) {
                        val v = packed.readVarint64().toInt()
                        when (fn) {
                            1 -> start.add(v)
                            2 -> stop.add(v)
                            3 -> discard.add(v)
                        }
                    }
                }
                else -> r.skipField(wt)
            }
        }
        return SabrContextSendingPolicy(start, stop, discard)
    }

    // ── Format XTags Parser ─────────────────────────────────────────────────

    data class ParsedXTags(
        val audioContent: String = "",
        val language: String = "",
        val isDrc: Boolean = false,
        val isVoiceBoost: Boolean = false,
        val isDubbed: Boolean = false,
    )

    fun parseXTags(rawXtags: String?): ParsedXTags {
        if (rawXtags.isNullOrBlank()) return ParsedXTags()
        val pairs = LinkedHashMap<String, String>()
        for (part in rawXtags.split(':')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                pairs[part.substring(0, eq).lowercase(Locale.ROOT)] = part.substring(eq + 1)
            }
        }
        val acont = pairs["acont"].orEmpty().lowercase(Locale.ROOT)
        val lang = pairs["lang"].orEmpty()
        val drc = pairs["drc"] == "1" || acont.contains("drc")
        val voiceBoost = pairs["vb"] == "1" || acont.contains("voice")
        val dubbed = acont == "dubbed" || acont == "dubbed-auto"
        return ParsedXTags(
            audioContent = acont,
            language = lang,
            isDrc = drc,
            isVoiceBoost = voiceBoost,
            isDubbed = dubbed,
        )
    }
}
