package com.deniscerri.ytdl.idm.youtube

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Pure-Kotlin implementation of YouTube's UMP (Universal Media Protocol) binary frame codec.
 *
 * Google's UMP prefix varint encoding (1 to 5 bytes, little-endian continuation):
 * - `0xxxxxxx` -> 1 byte: `b0`
 * - `10xxxxxx` + 1 byte -> 2 bytes: `(b0 & 0x3F) | (b1 << 6)`
 * - `110xxxxx` + 2 bytes -> 3 bytes: `(b0 & 0x1F) | (b1 << 5) | (b2 << 13)`
 * - `1110xxxx` + 3 bytes -> 4 bytes: `(b0 & 0x0F) | (b1 << 4) | (b2 << 12) | (b3 << 20)`
 * - `11110xxx` + 4 bytes -> 5 bytes: little-endian 32-bit unsigned value in bytes 1..4
 */
object UmpCodec {

    const val PART_ONESIE_HEADER = 10
    const val PART_ONESIE_DATA = 11
    const val PART_MEDIA_HEADER = 20
    const val PART_MEDIA = 21
    const val PART_MEDIA_END = 22
    const val PART_NEXT_REQUEST_POLICY = 35
    const val PART_FORMAT_INITIALIZATION_METADATA = 42
    const val PART_SABR_REDIRECT = 43
    const val PART_SABR_ERROR = 44
    const val PART_RELOAD_PLAYER_RESPONSE = 46
    const val PART_SABR_CONTEXT_UPDATE = 57
    const val PART_STREAM_PROTECTION_STATUS = 58
    const val PART_SABR_CONTEXT_SENDING_POLICY = 59

    private const val MAX_PART_SIZE_BYTES = 16 * 1024 * 1024

    data class UmpPart(
        val type: Int,
        val payload: ByteArray,
    )

    fun readVarIntOrNull(input: InputStream): Int? {
        val b0 = input.read()
        if (b0 < 0) return null
        return decodeVarIntFromFirstByte(b0, input)
    }

    fun readVarInt(input: InputStream): Int {
        val b0 = input.read()
        if (b0 < 0) throw EOFException("Unexpected EOF reading UMP varint")
        return decodeVarIntFromFirstByte(b0, input)
    }

    private fun decodeVarIntFromFirstByte(b0: Int, input: InputStream): Int {
        return when {
            (b0 and 0x80) == 0 -> b0
            (b0 and 0xC0) == 0x80 -> {
                val b1 = readByteStrict(input)
                (b0 and 0x3F) or (b1 shl 6)
            }
            (b0 and 0xE0) == 0xC0 -> {
                val b1 = readByteStrict(input)
                val b2 = readByteStrict(input)
                (b0 and 0x1F) or (b1 shl 5) or (b2 shl 13)
            }
            (b0 and 0xF0) == 0xE0 -> {
                val b1 = readByteStrict(input)
                val b2 = readByteStrict(input)
                val b3 = readByteStrict(input)
                (b0 and 0x0F) or (b1 shl 4) or (b2 shl 12) or (b3 shl 20)
            }
            else -> {
                val b1 = readByteStrict(input)
                val b2 = readByteStrict(input)
                val b3 = readByteStrict(input)
                val b4 = readByteStrict(input)
                b1 or (b2 shl 8) or (b3 shl 16) or (b4 shl 24)
            }
        }
    }

    fun writeVarInt(output: OutputStream, value: Int) {
        require(value >= 0) { "UMP varint must be non-negative: $value" }
        when {
            value < 0x80 -> {
                output.write(value)
            }
            value < 0x4000 -> {
                output.write(0x80 or (value and 0x3F))
                output.write((value ushr 6) and 0xFF)
            }
            value < 0x200000 -> {
                output.write(0xC0 or (value and 0x1F))
                output.write((value ushr 5) and 0xFF)
                output.write((value ushr 13) and 0xFF)
            }
            value < 0x10000000 -> {
                output.write(0xE0 or (value and 0x0F))
                output.write((value ushr 4) and 0xFF)
                output.write((value ushr 12) and 0xFF)
                output.write((value ushr 20) and 0xFF)
            }
            else -> {
                output.write(0xF0)
                output.write(value and 0xFF)
                output.write((value ushr 8) and 0xFF)
                output.write((value ushr 16) and 0xFF)
                output.write((value ushr 24) and 0xFF)
            }
        }
    }

    fun encodePart(type: Int, payload: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(payload.size + 10)
        writeVarInt(baos, type)
        writeVarInt(baos, payload.size)
        baos.write(payload)
        return baos.toByteArray()
    }

    /**
     * Streaming UMP reader tolerant of arbitrary TCP chunk splits (including 1-byte reads).
     */
    class UmpReader(private val input: InputStream) {
        fun nextPart(): UmpPart? {
            val type = readVarIntOrNull(input) ?: return null
            val size = readVarInt(input)
            if (size < 0 || size > MAX_PART_SIZE_BYTES) {
                throw IOException("Invalid UMP part size: $size (type=$type)")
            }
            val payload = ByteArray(size)
            var offset = 0
            while (offset < size) {
                val n = input.read(payload, offset, size - offset)
                if (n < 0) {
                    payload.fill(0)
                    throw EOFException("Truncated UMP part payload (type=$type, got $offset/$size)")
                }
                offset += n
            }
            return UmpPart(type = type, payload = payload)
        }
    }

    private fun readByteStrict(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException("Truncated UMP varint")
        return b
    }
}
