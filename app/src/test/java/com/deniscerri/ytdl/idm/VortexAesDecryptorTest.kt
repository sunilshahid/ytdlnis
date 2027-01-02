package com.deniscerri.ytdl.idm

import com.deniscerri.ytdl.idm.engine.VortexAesDecryptor
import com.deniscerri.ytdl.idm.engine.VortexRemuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class VortexAesDecryptorTest {

    private fun encryptAes128Cbc(plaintext: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plaintext)
    }

    @Test
    fun decrypt_supportsExplicitHexIvAndImplicitSequenceIv() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val plain = "Hello Vortex HLS AES-128 segment payload!".toByteArray()

        // Explicit IV
        val explicitIv = ByteArray(16) { (0xA0 + it).toByte() }
        val explicitIvHex = "0x" + explicitIv.joinToString("") { "%02x".format(it) }
        val cipher1 = encryptAes128Cbc(plain, key, explicitIv)
        assertArrayEquals(plain, VortexAesDecryptor.decrypt(cipher1, key, explicitIvHex, 999L))

        // Implicit RFC 8216 sequence-number IV
        val seq = 42L
        val seqIv = ByteArray(16)
        ByteBuffer.wrap(seqIv, 8, 8).putLong(seq)
        val cipher2 = encryptAes128Cbc(plain, key, seqIv)
        assertArrayEquals(plain, VortexAesDecryptor.decrypt(cipher2, key, null, seq))
    }

    @Test
    fun remuxer_strictlyGatesAacAdtsToAscAndSelectsSafeContainers() {
        // TRUE only for MP4/M4A + MPEG-TS HLS + AAC/unknown
        assertTrue(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = "AAC"))
        assertTrue(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = ""))
        assertTrue(VortexRemuxer.shouldUseAacAdtsToAsc("m4a", isMpegTsHls = true, audioCodecHint = "mp4a.40.2"))

        // FALSE for MKV, fMP4/CMAF HLS, DASH, MP3, Opus, Vorbis, AC-3, E-AC-3, FLAC
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mkv", isMpegTsHls = true, audioCodecHint = "AAC"))
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = false, audioCodecHint = "AAC"))
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = "OPUS"))
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = "MP3"))
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = "EAC3"))
        assertFalse(VortexRemuxer.shouldUseAacAdtsToAsc("mp4", isMpegTsHls = true, audioCodecHint = "FLAC"))

        // Container selection auto-picks MKV for VP9/Opus, MP4 for H.264+AAC
        assertEquals("mkv", VortexRemuxer.resolveOutputContainer("Default", "VP9", "OPUS", audioOnly = false))
        assertEquals("mkv", VortexRemuxer.resolveOutputContainer("mp4", "VP9", "AAC", audioOnly = false))
        assertEquals("mp4", VortexRemuxer.resolveOutputContainer("Default", "H.264", "AAC", audioOnly = false))
        assertEquals("opus", VortexRemuxer.resolveOutputContainer("Default", "", "OPUS", audioOnly = true))
    }
}
