package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.youtube.UmpCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

class UmpCodecTest {

    private class OneByteStream(private val data: ByteArray) : InputStream() {
        private var idx = 0
        override fun read(): Int = if (idx < data.size) data[idx++].toInt() and 0xFF else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (idx >= data.size) return -1
            if (len <= 0) return 0
            b[off] = data[idx++]
            return 1
        }
    }

    @Test
    fun varInt_roundTripsAcrossAllFivePrefixByteBoundaries() {
        val cases = listOf(
            0 to 1,
            1 to 1,
            127 to 1,
            128 to 2,
            16_383 to 2,
            16_384 to 3,
            2_097_151 to 3,
            2_097_152 to 4,
            268_435_455 to 4,
            268_435_456 to 5,
            0x7FFFFFFF to 5,
        )
        for ((value, expectedBytes) in cases) {
            val out = ByteArrayOutputStream()
            UmpCodec.writeVarInt(out, value)
            val encoded = out.toByteArray()
            assertEquals("Encoded length mismatch for $value", expectedBytes, encoded.size)
            val decoded = UmpCodec.readVarInt(ByteArrayInputStream(encoded))
            assertEquals("Decoded value mismatch for $value", value, decoded)
        }
    }

    @Test
    fun umpReader_handlesOneByteTcpSplitsAcrossMultipleParts() {
        val p1 = "MEDIA_HEADER_PAYLOAD".toByteArray()
        val p2 = ByteArray(1024) { (it * 31).toByte() }
        val p3 = byteArrayOf(7)

        val streamBytes = UmpCodec.encodePart(UmpCodec.PART_MEDIA_HEADER, p1) +
            UmpCodec.encodePart(UmpCodec.PART_MEDIA, p2) +
            UmpCodec.encodePart(UmpCodec.PART_MEDIA_END, p3)

        val reader = UmpCodec.UmpReader(OneByteStream(streamBytes))
        val r1 = reader.nextPart()
        assertNotNull(r1)
        assertEquals(UmpCodec.PART_MEDIA_HEADER, r1!!.type)
        assertArrayEquals(p1, r1.payload)

        val r2 = reader.nextPart()
        assertNotNull(r2)
        assertEquals(UmpCodec.PART_MEDIA, r2!!.type)
        assertArrayEquals(p2, r2.payload)

        val r3 = reader.nextPart()
        assertNotNull(r3)
        assertEquals(UmpCodec.PART_MEDIA_END, r3!!.type)
        assertArrayEquals(p3, r3.payload)

        assertNull(reader.nextPart())
    }
}
