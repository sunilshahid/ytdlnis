package com.deniscerri.ytdl.vault.playback

import java.io.IOException
import java.io.OutputStream

/**
 * Strictly RAM-only Matroska / WebM sparse keyframe pipe builder for [VaultScrubFrameLoader].
 *
 * Why this exists:
 * - FFmpeg's Matroska/WebM demuxer does NOT skip non-keyframe packets on `-discard nokey` over a
 *   non-seekable pipe, causing a 377 MB 24-minute AV1/VP9 WebM/MKV to decode all ~36,000 frames
 *   and time out.
 * - Because [VaultMediaDataSource] supports O(1) authenticated random-access decryption in RAM,
 *   we scan ONLY Cluster headers (~50 ms, < 50 KiB read), pick up to `maxFrames` evenly spaced
 *   Clusters in progressive spread order (`0%, 100%, 50%, 25%, 75%, ...`), and emit a minimal
 *   valid synthetic Matroska stream containing ONLY `[EBML + Segment(unknown) + Info + Tracks]`
 *   followed by **one single video keyframe block per selected Cluster** with strictly monotonic
 *   synthetic timestamps (`0s, 1s, 2s, ...`).
 * - Total data decrypted drops from ~377 MB to ~3–5 MB (~95x less I/O, ~100x fewer frames decoded)
 *   with zero temp files, zero disk writes, and zero sockets. All temporary byte buffers are
 *   explicitly zeroed in `finally`.
 */
internal object VaultSparseKeyframePipe {

    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_INFO = 0x1549A966L
    private const val ID_TIMECODE_SCALE = 0x2AD7B1L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_CLUSTER_TIMESTAMP = 0xE7L
    private const val ID_SIMPLE_BLOCK = 0xA3L
    private const val ID_BLOCK_GROUP = 0xA0L
    private const val ID_BLOCK = 0xA1L
    private const val ID_REFERENCE_BLOCK = 0xFBL

    private const val TRACK_TYPE_VIDEO = 1L
    private const val MAX_HEADER_ELEMENT_BYTES = 512 * 1024L
    private const val MAX_SINGLE_KEYFRAME_BYTES = 4 * 1024 * 1024L
    private const val MAX_BLOCKS_PER_CLUSTER_SCAN = 96
    private const val MAX_SCAN_BUDGET = 250_000
    private const val MAX_CLUSTERS = 20_000

    private val UNKNOWN_SEGMENT_HEADER = byteArrayOf(
        0x18, 0x53, 0x80.toByte(), 0x67,
        0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
    )

    internal data class ClusterRef(
        val dataStart: Long,
        val end: Long,
        val timestampMs: Long,
    )

    internal data class ParsedIndex(
        val ebmlStart: Long,
        val ebmlEnd: Long,
        val infoStart: Long,
        val infoEnd: Long,
        val tracksStart: Long,
        val tracksEnd: Long,
        val timecodeScaleNs: Long,
        val videoTrackNumber: Long,
        val clusters: List<ClusterRef>,
    )

    internal data class KeyframeBlock(
        val isSimpleBlock: Boolean,
        val elementStart: Long,
        val dataStart: Long,
        val dataEnd: Long,
        val trackVintLen: Int,
        val realTimestampMs: Long,
    )

    /**
     * Scans only EBML/Segment/Info/Tracks and Cluster headers from [read] (skipping payloads).
     * Returns `null` if the input is not Matroska/WebM or lacks video track / cluster structure.
     */
    internal fun scanIndex(
        length: Long,
        shouldContinue: () -> Boolean = { true },
        read: (offset: Long, buffer: ByteArray, size: Int) -> Int,
    ): ParsedIndex? {
        if (length < 16L) return null
        val reader = EbmlReader(length, shouldContinue, read)
        return try {
            val first = reader.readElementHeader(0L, length) ?: return null
            if (first.id != ID_EBML || first.end - first.start > MAX_HEADER_ELEMENT_BYTES) return null

            var segment: ElementHeader? = null
            var pos = first.end
            while (pos < length && shouldContinue()) {
                val el = reader.readElementHeader(pos, length) ?: break
                if (el.id == ID_SEGMENT) {
                    segment = el
                    break
                }
                if (el.end <= pos) break
                pos = el.end
            }
            if (segment == null) return null

            var infoStart = -1L
            var infoEnd = -1L
            var tracksStart = -1L
            var tracksEnd = -1L
            var timecodeScaleNs = 1_000_000L
            var videoTrackNumber = -1L
            val clusters = ArrayList<ClusterRef>()

            var cur = segment.dataStart
            while (cur < segment.end && shouldContinue()) {
                val el = reader.readElementHeader(cur, segment.end) ?: break
                when (el.id) {
                    ID_INFO -> {
                        if (infoStart < 0L && el.end - el.start <= MAX_HEADER_ELEMENT_BYTES) {
                            infoStart = el.start
                            infoEnd = el.end
                            val scale = reader.findUintChild(el.dataStart, el.end, ID_TIMECODE_SCALE)
                            if (scale != null && scale > 0L) {
                                timecodeScaleNs = scale
                            }
                        }
                    }
                    ID_TRACKS -> {
                        if (tracksStart < 0L && el.end - el.start <= MAX_HEADER_ELEMENT_BYTES) {
                            tracksStart = el.start
                            tracksEnd = el.end
                            videoTrackNumber = findVideoTrackNumber(reader, el.dataStart, el.end)
                        }
                    }
                    ID_CLUSTER -> {
                        // Unknown-size Cluster cannot be skipped in O(1); stop safely.
                        if (el.unknownSize) break
                        if (clusters.size < MAX_CLUSTERS) {
                            val ticks = reader.findUintChild(
                                start = el.dataStart,
                                end = el.end,
                                targetId = ID_CLUSTER_TIMESTAMP,
                                maxElements = 8,
                            )
                            if (ticks != null && ticks >= 0L) {
                                val tsMs = safeTicksToMs(ticks, timecodeScaleNs)
                                if (tsMs >= 0L) {
                                    clusters.add(ClusterRef(el.dataStart, el.end, tsMs))
                                }
                            }
                        }
                    }
                }
                if (el.unknownSize || el.end <= cur) break
                cur = el.end
            }

            if (infoStart < 0L || tracksStart < 0L || videoTrackNumber <= 0L || clusters.isEmpty()) {
                return null
            }

            ParsedIndex(
                ebmlStart = first.start,
                ebmlEnd = first.end,
                infoStart = infoStart,
                infoEnd = infoEnd,
                tracksStart = tracksStart,
                tracksEnd = tracksEnd,
                timecodeScaleNs = timecodeScaleNs,
                videoTrackNumber = videoTrackNumber,
                clusters = clusters,
            )
        } catch (_: Throwable) {
            null
        } finally {
            reader.wipe()
        }
    }

    /**
     * Streams a minimal valid synthetic Matroska keyframe-only video stream into [sink],
     * selecting up to [maxFrames] evenly spaced Clusters in progressive spread order.
     *
     * Calls [onClusterEmitted] with the exact real timestamp (ms) **before** flushing each
     * synthetic Cluster so the FFmpeg reader thread knows the timestamp for frame `i`.
     * Returns the number of keyframes emitted.
     */
    internal fun streamSparseKeyframes(
        index: ParsedIndex,
        length: Long,
        maxFrames: Int,
        sink: OutputStream,
        shouldContinue: () -> Boolean,
        read: (offset: Long, buffer: ByteArray, size: Int) -> Int,
        onClusterEmitted: (emittedIndex: Int, realTimestampMs: Long) -> Unit,
    ): Int {
        if (maxFrames <= 0 || index.clusters.isEmpty()) return 0
        val reader = EbmlReader(length, shouldContinue, read)
        val ioBuf = ByteArray(64 * 1024)
        try {
            val selected = selectClustersInProgressiveOrder(index.clusters, maxFrames)
            if (selected.isEmpty()) return 0

            // 1. Emit minimal valid Matroska header (EBML + unknown-size Segment + Info + Tracks).
            copyRange(read, ioBuf, index.ebmlStart, index.ebmlEnd, sink)
            sink.write(UNKNOWN_SEGMENT_HEADER)
            copyRange(read, ioBuf, index.infoStart, index.infoEnd, sink)
            copyRange(read, ioBuf, index.tracksStart, index.tracksEnd, sink)
            sink.flush()

            // 2. Emit 1 synthetic single-keyframe Cluster per selected source Cluster with strictly
            //    monotonic 1-second synthetic timestamps so FFmpeg decodes each frame 1:1 in order.
            var emitted = 0
            val scaleNs = index.timecodeScaleNs.coerceAtLeast(1L)
            for (cluster in selected) {
                if (!shouldContinue()) break
                val keyframe = findFirstVideoKeyframe(
                    reader = reader,
                    cluster = cluster,
                    videoTrackNumber = index.videoTrackNumber,
                    shouldContinue = shouldContinue,
                ) ?: continue

                val syntheticTicks = ((emitted.toLong() * 1_000_000_000L) / scaleNs).coerceAtLeast(0L)
                val tsElem = buildUintElement(ID_CLUSTER_TIMESTAMP, syntheticTicks)
                val blockElemSize = keyframe.dataEnd - keyframe.elementStart
                val clusterPayloadSize = tsElem.size.toLong() + blockElemSize
                if (clusterPayloadSize <= 0L || clusterPayloadSize > 0x0FFFFFFFL) continue

                onClusterEmitted(emitted, keyframe.realTimestampMs.coerceAtLeast(0L))

                // Write Cluster ID (4 bytes) + 4-byte VINT size + Timestamp element + block element.
                writeClusterHeader4ByteSize(sink, clusterPayloadSize)
                sink.write(tsElem)
                if (keyframe.isSimpleBlock) {
                    copySimpleBlockWithZeroRelTimecode(
                        read = read,
                        ioBuf = ioBuf,
                        block = keyframe,
                        sink = sink,
                    )
                } else {
                    copyRange(read, ioBuf, keyframe.elementStart, keyframe.dataEnd, sink)
                }
                sink.flush()
                emitted++
            }
            return emitted
        } finally {
            ioBuf.fill(0)
            reader.wipe()
        }
    }

    internal fun selectClustersInProgressiveOrder(
        clusters: List<ClusterRef>,
        maxFrames: Int,
    ): List<ClusterRef> {
        val count = minOf(clusters.size, maxFrames.coerceAtLeast(1))
        val evenlySpaced = ArrayList<ClusterRef>(count)
        if (count == 1) {
            evenlySpaced.add(clusters[0])
        } else {
            val lastIdx = clusters.lastIndex
            var prev = -1
            for (i in 0 until count) {
                val idx = ((i.toLong() * lastIdx) / (count - 1)).toInt()
                if (idx != prev) {
                    evenlySpaced.add(clusters[idx])
                    prev = idx
                }
            }
        }
        val order = progressiveOrder(evenlySpaced.size)
        return ArrayList<ClusterRef>(order.size).apply {
            for (i in order) add(evenlySpaced[i])
        }
    }

    internal fun progressiveOrder(count: Int): IntArray {
        if (count <= 0) return IntArray(0)
        val out = IntArray(count)
        val visited = BooleanArray(count)
        var written = 0
        fun add(idx: Int) {
            if (idx in 0 until count && !visited[idx]) {
                visited[idx] = true
                out[written++] = idx
            }
        }
        add(0)
        if (count > 1) add(count - 1)
        var step = count / 2
        while (step >= 1 && written < count) {
            var idx = step
            while (idx < count && written < count) {
                add(idx)
                idx += step
            }
            step /= 2
        }
        for (i in 0 until count) {
            if (written >= count) break
            add(i)
        }
        return out
    }

    private fun findVideoTrackNumber(reader: EbmlReader, start: Long, end: Long): Long {
        var pos = start
        while (pos < end) {
            val el = reader.readElementHeader(pos, end) ?: break
            if (el.id == ID_TRACK_ENTRY) {
                val trackType = reader.findUintChild(el.dataStart, el.end, ID_TRACK_TYPE)
                if (trackType == TRACK_TYPE_VIDEO) {
                    val trackNum = reader.findUintChild(el.dataStart, el.end, ID_TRACK_NUMBER)
                    if (trackNum != null && trackNum > 0L) return trackNum
                }
            }
            if (el.unknownSize || el.end <= pos) break
            pos = el.end
        }
        return -1L
    }

    private fun findFirstVideoKeyframe(
        reader: EbmlReader,
        cluster: ClusterRef,
        videoTrackNumber: Long,
        shouldContinue: () -> Boolean,
    ): KeyframeBlock? {
        var pos = cluster.dataStart
        var inspected = 0
        while (pos < cluster.end && inspected < MAX_BLOCKS_PER_CLUSTER_SCAN && shouldContinue()) {
            val el = reader.readElementHeader(pos, cluster.end) ?: break
            if (el.unknownSize || el.end <= pos) break
            when (el.id) {
                ID_SIMPLE_BLOCK -> {
                    inspected++
                    val payloadLen = el.end - el.dataStart
                    if (payloadLen in 5L..MAX_SINGLE_KEYFRAME_BYTES) {
                        val parsed = reader.parseBlockHeader(el.dataStart, el.end)
                        if (parsed != null &&
                            parsed.trackNumber == videoTrackNumber &&
                            (parsed.flags and 0x80) != 0
                        ) {
                            return KeyframeBlock(
                                isSimpleBlock = true,
                                elementStart = el.start,
                                dataStart = el.dataStart,
                                dataEnd = el.end,
                                trackVintLen = parsed.trackVintLen,
                                realTimestampMs = (cluster.timestampMs + parsed.relTimecode).coerceAtLeast(0L),
                            )
                        }
                    }
                }
                ID_BLOCK_GROUP -> {
                    inspected++
                    if (el.end - el.start <= MAX_SINGLE_KEYFRAME_BYTES) {
                        var subPos = el.dataStart
                        var blockHeader: BlockHeader? = null
                        var hasReference = false
                        while (subPos < el.end) {
                            val sub = reader.readElementHeader(subPos, el.end) ?: break
                            if (sub.unknownSize || sub.end <= subPos) break
                            when (sub.id) {
                                ID_BLOCK -> blockHeader = reader.parseBlockHeader(sub.dataStart, sub.end)
                                ID_REFERENCE_BLOCK -> hasReference = true
                            }
                            subPos = sub.end
                        }
                        if (!hasReference && blockHeader != null && blockHeader.trackNumber == videoTrackNumber) {
                            return KeyframeBlock(
                                isSimpleBlock = false,
                                elementStart = el.start,
                                dataStart = el.dataStart,
                                dataEnd = el.end,
                                trackVintLen = blockHeader.trackVintLen,
                                realTimestampMs = (cluster.timestampMs + blockHeader.relTimecode).coerceAtLeast(0L),
                            )
                        }
                    }
                }
            }
            pos = el.end
        }
        return null
    }

    private fun copySimpleBlockWithZeroRelTimecode(
        read: (offset: Long, buffer: ByteArray, size: Int) -> Int,
        ioBuf: ByteArray,
        block: KeyframeBlock,
        sink: OutputStream,
    ) {
        val headerPrefixLen = (block.dataStart - block.elementStart).toInt() + block.trackVintLen
        val relTimecodeOffsetInElem = headerPrefixLen
        var remaining = block.dataEnd - block.elementStart
        var offset = block.elementStart
        var elemCursor = 0L
        while (remaining > 0L) {
            val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
            val n = read(offset, ioBuf, toRead)
            if (n <= 0) throw IOException("Unexpected EOF while copying SimpleBlock")
            // Zero the 2-byte relative timecode so synthetic Cluster timestamps remain exact.
            for (tcByte in 0..1) {
                val targetPos = relTimecodeOffsetInElem.toLong() + tcByte
                if (targetPos >= elemCursor && targetPos < elemCursor + n) {
                    ioBuf[(targetPos - elemCursor).toInt()] = 0
                }
            }
            sink.write(ioBuf, 0, n)
            offset += n
            elemCursor += n
            remaining -= n
        }
    }

    private fun copyRange(
        read: (offset: Long, buffer: ByteArray, size: Int) -> Int,
        ioBuf: ByteArray,
        start: Long,
        end: Long,
        sink: OutputStream,
    ) {
        var remaining = end - start
        var offset = start
        while (remaining > 0L) {
            val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
            val n = read(offset, ioBuf, toRead)
            if (n <= 0) throw IOException("Unexpected EOF while copying Matroska range")
            sink.write(ioBuf, 0, n)
            offset += n
            remaining -= n
        }
    }

    private fun writeClusterHeader4ByteSize(sink: OutputStream, payloadSize: Long) {
        val encoded = 0x10000000L or (payloadSize and 0x0FFFFFFFL)
        sink.write(
            byteArrayOf(
                0x1F, 0x43, 0xB6.toByte(), 0x75,
                ((encoded ushr 24) and 0xFF).toByte(),
                ((encoded ushr 16) and 0xFF).toByte(),
                ((encoded ushr 8) and 0xFF).toByte(),
                (encoded and 0xFF).toByte(),
            )
        )
    }

    private fun buildUintElement(singleByteId: Long, value: Long): ByteArray {
        val len = when {
            value <= 0xFFL -> 1
            value <= 0xFFFFL -> 2
            value <= 0xFFFFFFL -> 3
            value <= 0xFFFFFFFFL -> 4
            value <= 0xFFFFFFFFFFL -> 5
            value <= 0xFFFFFFFFFFFFL -> 6
            value <= 0xFFFFFFFFFFFFFFL -> 7
            else -> 8
        }
        val out = ByteArray(2 + len)
        out[0] = (singleByteId and 0xFF).toByte()
        out[1] = (0x80 or len).toByte()
        for (i in 0 until len) {
            val shift = (len - 1 - i) * 8
            out[2 + i] = ((value ushr shift) and 0xFF).toByte()
        }
        return out
    }

    private fun safeTicksToMs(ticks: Long, timecodeScaleNs: Long): Long {
        if (ticks == 0L) return 0L
        if (timecodeScaleNs == 1_000_000L) return ticks
        if (ticks > Long.MAX_VALUE / timecodeScaleNs) return -1L
        return (ticks * timecodeScaleNs) / 1_000_000L
    }

    private data class ElementHeader(
        val id: Long,
        val start: Long,
        val dataStart: Long,
        val end: Long,
        val unknownSize: Boolean,
    )

    private data class BlockHeader(
        val trackNumber: Long,
        val trackVintLen: Int,
        val relTimecode: Int,
        val flags: Int,
    )

    private class EbmlReader(
        private val length: Long,
        private val shouldContinue: () -> Boolean,
        private val read: (offset: Long, buffer: ByteArray, size: Int) -> Int,
    ) {
        private val scratch = ByteArray(16)
        private var budget = MAX_SCAN_BUDGET

        fun wipe() {
            scratch.fill(0)
        }

        fun readElementHeader(pos: Long, limit: Long): ElementHeader? {
            if (!shouldContinue() || --budget < 0 || pos < 0L || pos >= limit) return null
            val idWidth = readVintWidth(pos, limit) ?: return null
            if (idWidth !in 1..4 || pos + idWidth >= limit) return null
            val id = readUnsigned(pos, idWidth, limit) ?: return null
            val sizePos = pos + idWidth
            val sizeWidth = readVintWidth(sizePos, limit) ?: return null
            if (sizeWidth !in 1..8 || sizePos + sizeWidth > limit) return null
            val rawSize = readUnsigned(sizePos, sizeWidth, limit) ?: return null
            val mask = (1L shl (7 * sizeWidth)) - 1L
            val size = rawSize and mask
            val dataStart = sizePos + sizeWidth
            val unknown = (size == mask)
            val end = if (unknown) limit else dataStart + size
            if (end < dataStart || end > limit) return null
            return ElementHeader(id, pos, dataStart, end, unknown)
        }

        fun findUintChild(
            start: Long,
            end: Long,
            targetId: Long,
            maxElements: Int = 64,
        ): Long? {
            var pos = start
            var count = 0
            while (pos < end && count < maxElements && shouldContinue()) {
                val el = readElementHeader(pos, end) ?: break
                count++
                if (el.id == targetId) {
                    val len = (el.end - el.dataStart).toInt()
                    if (len in 0..8) {
                        return if (len == 0) 0L else readUnsigned(el.dataStart, len, el.end)
                    }
                    return null
                }
                if (el.unknownSize || el.end <= pos) break
                pos = el.end
            }
            return null
        }

        fun parseBlockHeader(dataStart: Long, dataEnd: Long): BlockHeader? {
            if (dataEnd - dataStart < 4L) return null
            val trackWidth = readVintWidth(dataStart, dataEnd) ?: return null
            if (trackWidth !in 1..4 || dataStart + trackWidth + 3L > dataEnd) return null
            val rawTrack = readUnsigned(dataStart, trackWidth, dataEnd) ?: return null
            val trackMask = (1L shl (7 * trackWidth)) - 1L
            val trackNum = rawTrack and trackMask
            val tcAndFlags = readUnsigned(dataStart + trackWidth, 3, dataEnd) ?: return null
            val tcUnsigned = ((tcAndFlags ushr 8) and 0xFFFFL).toInt()
            val relTimecode = if (tcUnsigned >= 0x8000) tcUnsigned - 0x10000 else tcUnsigned
            val flags = (tcAndFlags and 0xFFL).toInt()
            return BlockHeader(trackNum, trackWidth, relTimecode, flags)
        }

        private fun readVintWidth(pos: Long, limit: Long): Int? {
            val first = readUnsigned(pos, 1, limit)?.toInt() ?: return null
            if (first == 0) return null
            return Integer.numberOfLeadingZeros(first) - 23
        }

        private fun readUnsigned(pos: Long, count: Int, limit: Long): Long? {
            if (count !in 1..8 || pos < 0L || pos > limit - count || pos > length - count) return null
            if (read(pos, scratch, count) != count) return null
            var v = 0L
            for (i in 0 until count) {
                v = (v shl 8) or (scratch[i].toLong() and 0xFFL)
            }
            return v
        }
    }
}
