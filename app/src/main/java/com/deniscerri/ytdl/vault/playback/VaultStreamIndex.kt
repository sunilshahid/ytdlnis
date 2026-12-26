package com.deniscerri.ytdl.vault.playback

import java.io.IOException

/**
 * Reconstruct the missing seek table of FFmpeg's non-seekable stdout muxes.
 * Read headers only, skipping mdat and cluster payloads by their declared sizes.
 * The callback must supply authenticated bytes. No keys or media survive the scan.
 */
internal class VaultStreamIndex(
    private val length: Long,
    private val read: (Long, ByteArray, Int) -> Int,
) {
    data class Table(val positions: LongArray, val timesUs: LongArray)
    private data class Box(val id: Long, val start: Long, val data: Long, val end: Long)
    private class BudgetReachedException : Exception()

    private val scratch = ByteArray(8)
    private val positions = ArrayList<Long>()
    private val times = ArrayList<Long>()
    private var baseTimeUs = -1L
    private var stride = 1
    private var seenEntries = 0
    private var budget = 250_000

    fun scan(): Table? = try {
        try {
            when (number(0, 4)) {
                0x1a45dfa3L -> matroska()
                else -> if (number(4, 4) == 0x66747970L) mp4()
            }
        } catch (_: BudgetReachedException) {
            // VA-H12: Preserve collected seek entries instead of discarding the entire table on budget cap.
        }
        if (times.isEmpty()) null else Table(positions.toLongArray(), times.toLongArray())
    } catch (_: IOException) {
        if (times.size >= 2) Table(positions.toLongArray(), times.toLongArray()) else null
    } finally {
        scratch.fill(0)
    }

    private fun checkBounds(ok: Boolean) {
        if (!ok) throw IOException("Unsupported stream structure")
    }

    private fun number(at: Long, size: Int, end: Long = length): Long {
        if (--budget < 0) throw BudgetReachedException()
        checkBounds(size in 1..8 && at >= 0 && at <= end - size &&
            !Thread.currentThread().isInterrupted && read(at, scratch, size) == size)
        var n = 0L
        for (i in 0 until size) n = (n shl 8) or (scratch[i].toLong() and 255)
        return n
    }

    private fun add(position: Long, rawTimeUs: Long) {
        checkBounds(rawTimeUs >= 0L)
        if (baseTimeUs < 0L) {
            baseTimeUs = rawTimeUs
        }
        val normalizedUs = (rawTimeUs - baseTimeUs).coerceAtLeast(0L)
        if (times.isNotEmpty() && normalizedUs <= times.last()) return
        val idx = seenEntries++
        if (stride > 1 && idx % stride != 0) return
        if (times.size >= MAX_ENTRIES) {
            // VA-H12: Decimate 2x to keep long multi-hour videos seekable within bounded RAM.
            decimateHalf()
            stride *= 2
            if (idx % stride != 0) return
        }
        positions.add(position)
        times.add(if (times.isEmpty()) 0L else normalizedUs)
    }

    private fun decimateHalf() {
        var write = 0
        for (readIdx in 0 until positions.size step 2) {
            positions[write] = positions[readIdx]
            times[write] = times[readIdx]
            write++
        }
        while (positions.size > write) {
            positions.removeAt(positions.lastIndex)
            times.removeAt(times.lastIndex)
        }
    }

    private fun atoms(start: Long, end: Long) = sequence {
        var pos = start
        while (pos < end) {
            val size = number(pos, 4, end)
            val type = number(pos + 4, 4, end)
            val header = if (size == 1L) 16 else 8
            val bytes = when (size) {
                0L -> end - pos
                1L -> number(pos + 8, 8, end)
                else -> size
            }
            checkBounds(bytes >= header && bytes <= end - pos)
            yield(Box(type, pos, pos + header, pos + bytes))
            pos += bytes
        }
    }

    private fun Box.child(id: Long) = atoms(data, end).firstOrNull { it.id == id }
    private fun Box.field(offset: Int, width: Int = 4) = number(data + offset, width, end)
    private fun Box.timeField() = field(if (field(0, 1) == 1L) 20 else 12)

    private fun mp4() {
        var videoId = -1L
        var scale = 0L
        for (atom in atoms(0, length)) {
            when (atom.id) {
                0x6d6f6f76L -> { // moov
                    for (track in atoms(atom.data, atom.end).filter { it.id == 0x7472616bL }) {
                        val media = track.child(0x6d646961) ?: continue
                        if (media.child(0x68646c72)?.field(8) != 0x76696465L) continue
                        videoId = track.child(0x746b6864)?.timeField() ?: continue
                        scale = media.child(0x6d646864)?.timeField() ?: return
                        break
                    }
                }
                0x6d6f6f66L -> { // moof from +frag_keyframe
                    if (videoId < 0 || scale <= 0) return
                    for (traf in atoms(atom.data, atom.end).filter { it.id == 0x74726166L }) {
                        // VA-H12: Single-pass child scan for tfhd + tfdt inside traf.
                        var trackId = -1L
                        var tfdtTicks = -1L
                        for (child in atoms(traf.data, traf.end)) {
                            when (child.id) {
                                0x74666864L -> trackId = child.field(4)
                                0x74666474L -> tfdtTicks = child.field(4, if (child.field(0, 1) == 1L) 8 else 4)
                            }
                            if (trackId >= 0L && trackId != videoId) break
                            if (trackId == videoId && tfdtTicks >= 0L) break
                        }
                        if (trackId == videoId && tfdtTicks >= 0L) {
                            checkBounds(tfdtTicks in 0..Long.MAX_VALUE / 1_000_000)
                            add(atom.start, tfdtTicks * 1_000_000 / scale)
                            break
                        }
                    }
                }
            }
        }
    }

    private fun vintWidth(pos: Long, end: Long): Int {
        val first = number(pos, 1, end).toInt()
        checkBounds(first != 0)
        return Integer.numberOfLeadingZeros(first) - 23
    }

    private fun elements(start: Long, end: Long) = sequence {
        var pos = start
        while (pos < end) {
            val width = vintWidth(pos, end)
            checkBounds(width <= 4)
            val id = number(pos, width, end)
            val sizeWidth = vintWidth(pos + width, end)
            val mask = (1L shl (7 * sizeWidth)) - 1
            val size = number(pos + width, sizeWidth, end) and mask
            val data = pos + width + sizeWidth
            val bytes = if (size == mask && id == 0x18538067L) end - data else size
            checkBounds(bytes <= end - data)
            yield(Box(id, pos, data, data + bytes))
            pos = data + bytes
        }
    }

    /** VA-H12: In EBML/Matroska, a 0-byte unsigned integer encodes the value 0 (e.g. `E7 80`). */
    private fun Box.value(): Long {
        val len = end - data
        checkBounds(len in 0L..8L)
        return if (len == 0L) 0L else number(data, len.toInt(), end)
    }

    private fun matroska() {
        val segment = elements(0, length).firstOrNull { it.id == 0x18538067L } ?: return
        var scale = 1_000_000L
        for (element in elements(segment.data, segment.end)) {
            when (element.id) {
                0x1549a966L -> {
                    scale = elements(element.data, element.end).firstOrNull { it.id == 0x2ad7b1L }?.value() ?: scale
                    checkBounds(scale > 0)
                }
                0x1f43b675L -> {
                    // VA-H12: Cap Cluster child probes before 0xE7 (Timestamp) so malformed clusters
                    // cannot exhaust budget scanning SimpleBlocks.
                    var probes = 0
                    var ticks = -1L
                    for (child in elements(element.data, element.end)) {
                        if (child.id == 0xe7L) {
                            ticks = child.value()
                            break
                        }
                        if (++probes >= MAX_CLUSTER_CHILD_PROBES) break
                    }
                    if (ticks < 0L) continue
                    checkBounds(ticks in 0..Long.MAX_VALUE / scale)
                    add(element.start, ticks * scale / 1000)
                }
            }
        }
    }

    companion object {
        private const val MAX_ENTRIES = 20_000
        private const val MAX_CLUSTER_CHILD_PROBES = 16
    }
}
