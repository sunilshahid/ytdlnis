package com.deniscerri.ytdl.idm.engine

import java.io.IOException
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin RFC 8216 HLS `AES-128` (`AES/CBC/PKCS5Padding`) segment decryptor.
 *
 * - Supports explicit 128-bit `IV=0x...` hex attributes AND implicit IVs derived from the
 *   64-bit big-endian HLS media sequence number (left-padded with 8 zero bytes).
 * - Always clears intermediate IV/buffer scratch bytes in `finally`.
 */
object VortexAesDecryptor {

    fun decrypt(
        ciphertext: ByteArray,
        keyBytes: ByteArray,
        ivHex: String?,
        mediaSequence: Long,
    ): ByteArray {
        if (keyBytes.size != 16) {
            throw IOException("Invalid HLS AES-128 key length: ${keyBytes.size}")
        }
        val iv = resolveIv(ivHex, mediaSequence)
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
            cipher.doFinal(ciphertext)
        } catch (t: Throwable) {
            throw IOException("HLS AES-128 decryption failed: ${t.message}", t)
        } finally {
            iv.fill(0)
        }
    }

    internal fun resolveIv(ivHex: String?, mediaSequence: Long): ByteArray {
        val cleaned = ivHex?.trim()
            ?.removePrefix("0x")
            ?.removePrefix("0X")
            ?.takeIf { it.isNotEmpty() }
        if (cleaned != null) {
            val padded = cleaned.padStart(32, '0').takeLast(32)
            val out = ByteArray(16)
            for (i in 0 until 16) {
                val hi = Character.digit(padded[i * 2], 16)
                val lo = Character.digit(padded[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) {
                    throw IOException("Malformed HLS AES-128 IV hex")
                }
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
        // RFC 8216 §5.2: 128-bit unsigned big-endian representation of media sequence number
        val out = ByteArray(16)
        ByteBuffer.wrap(out, 8, 8).putLong(mediaSequence)
        return out
    }
}
