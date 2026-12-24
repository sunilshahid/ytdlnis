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
    private val scratch = ByteArray(8)
    private val positions = ArrayList<Long>()
    private val times = ArrayList<Long>()
    private var budget = 250_000

    fun scan(): Table? = try {
        when (number(0, 4)) {
            0x1a45dfa3L -> matroska()
            else -> if (number(4, 4) == 0x66747970L) mp4()
        }
        if (times.isEmpty()) null else Table(positions.toLongArray(), times.toLongArray())
    } catch (_: IOException) {
        null
    } finally {
        scratch.fill(0)
    }

    private fun checkBounds(ok: Boolean) {
        if (!ok) throw IOException("Unsupported stream structure")
    }

    private fun number(at: Long, size: Int, end: Long = length): Long {
        checkBounds(--budget >= 0 && size in 1..8 && at >= 0 && at <= end - size &&
            !Thread.currentThread().isInterrupted && read(at, scratch, size) == size)
        var n = 0L
        for (i in 0 until size) n = (n shl 8) or (scratch[i].toLong() and 255)
        return n
    }

    private fun add(position: Long, time: Long) {
        checkBounds(time >= 0 && times.size < 20_000)
        if (times.isNotEmpty() && time <= times.last()) return
        positions.add(position)
        times.add(if (times.isEmpty()) 0L else time)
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
                        if (traf.child(0x74666864)?.field(4) != videoId) continue
                        val tfdt = traf.child(0x74666474) ?: continue
                        val ticks = tfdt.field(4, if (tfdt.field(0, 1) == 1L) 8 else 4)
                        checkBounds(ticks in 0..Long.MAX_VALUE / 1_000_000)
                        add(atom.start, ticks * 1_000_000 / scale)
                        break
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

    private fun Box.value() = number(data, (end - data).toInt(), end)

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
                    val ticks = elements(element.data, element.end).firstOrNull { it.id == 0xe7L }?.value() ?: continue
                    checkBounds(ticks in 0..Long.MAX_VALUE / scale)
                    add(element.start, ticks * scale / 1000)
                }
            }
        }
    }
}
