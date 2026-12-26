package com.deniscerri.ytdl.vault.playback

import android.media.MediaDataSource
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Strictly RAM-only Android [MediaDataSource] for feeding [android.media.MediaMetadataRetriever]
 * directly from an encrypted Vault `.video.enc` container with O(1) authenticated random-access
 * decryption.
 *
 * Security invariants:
 * - Zero plaintext bytes are ever written to disk (`cacheDir`, temp files, or MediaStore).
 * - Registered with [VaultSessionManager] so emergency lock synchronously closes and zeroes
 *   keys & chunk buffers from any thread.
 * - Immediately refuses reads, zeroes partial caller buffers, and wipes key/plaintext buffers if
 *   [VaultSessionManager] locks.
 */
class VaultMediaDataSource private constructor(
    private val uuid: String,
    private val header: VaultHeader,
    private val itemKey: ByteArray,
    private val raf: RandomAccessFile,
) : MediaDataSource() {

    private var closed = false

    // GCM chunk cache (single 64 KiB chunk max, zeroized on close) + reusable keySpec/ciphertext buffer (VA-L05)
    private var gcmCipher: Cipher? = Cipher.getInstance("AES/GCM/NoPadding")
    private var itemKeySpec: SecretKeySpec? = SecretKeySpec(itemKey, "AES")
    private var cachedChunkIndex: Long = -1L
    private var cachedChunkPlain: ByteArray? = ByteArray(header.chunkSize)
    private var cachedChunkEnc: ByteArray? = ByteArray(header.chunkSize + VaultCryptoPrimitives.GCM_TAG_BYTES)
    private var cachedChunkValidLen: Int = 0

    @Synchronized
    @Throws(IOException::class)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || !VaultSessionManager.isUnlocked.value) {
            closeLocked()
            throw IOException("Vault locked or source closed")
        }
        if (offset < 0 || size < 0 || offset > buffer.size || size > buffer.size - offset) {
            throw IOException("Invalid readAt bounds")
        }
        if (size == 0) return 0
        if (position < 0L || position >= header.payloadLength) return -1

        val clampedSize = minOf(size.toLong(), header.payloadLength - position).toInt()
        if (clampedSize <= 0) return -1

        return readGcmAt(position, buffer, offset, clampedSize)
    }

    @Synchronized
    override fun getSize(): Long {
        if (closed || !VaultSessionManager.isUnlocked.value) {
            closeLocked()
            return -1L
        }
        return header.payloadLength
    }

    override fun close() {
        synchronized(this) {
            closeLocked()
        }
        VaultSessionManager.unregisterActiveResource(this)
    }

    private fun closeLocked() {
        if (closed) return
        closed = true
        itemKey.fill(0)
        itemKeySpec = null
        cachedChunkPlain?.fill(0)
        cachedChunkPlain = null
        cachedChunkEnc?.fill(0)
        cachedChunkEnc = null
        cachedChunkIndex = -1L
        cachedChunkValidLen = 0
        gcmCipher = null
        runCatching { raf.close() }
    }

    @Throws(IOException::class)
    private fun readGcmAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val chunkSize = header.chunkSize.toLong()
        var remaining = length
        var curPos = position
        var dstOffset = offset
        var totalCopied = 0

        try {
            while (remaining > 0) {
                if (closed || !VaultSessionManager.isUnlocked.value) {
                    closeLocked()
                    throw IOException("Vault locked")
                }
                val chunkIndex = curPos / chunkSize
                val offsetInChunk = (curPos % chunkSize).toInt()
                if (cachedChunkIndex != chunkIndex) {
                    loadAndVerifyChunk(chunkIndex)
                }
                val plain = cachedChunkPlain ?: throw IOException("Chunk buffer cleared")
                val available = cachedChunkValidLen - offsetInChunk
                if (available <= 0) break

                val toCopy = minOf(remaining, available)
                System.arraycopy(plain, offsetInChunk, buffer, dstOffset, toCopy)
                curPos += toCopy
                dstOffset += toCopy
                remaining -= toCopy
                totalCopied += toCopy
            }
        } catch (t: Throwable) {
            if (totalCopied > 0) {
                buffer.fill(0, offset, offset + totalCopied)
            }
            if (t is IOException) throw t
            throw IOException("Failed to read vault chunk", t)
        }

        return if (totalCopied > 0) totalCopied else -1
    }

    @Throws(IOException::class)
    private fun loadAndVerifyChunk(chunkIndex: Long) {
        val cipher = gcmCipher ?: throw IOException("Cipher uninitialized")
        val keySpec = itemKeySpec ?: throw IOException("Key zeroized")
        val chunkSizeLong = header.chunkSize.toLong()
        val chunkStartPlain = chunkIndex * chunkSizeLong
        val expectedPlainLenLong = minOf(chunkSizeLong, header.payloadLength - chunkStartPlain)
        if (expectedPlainLenLong <= 0L || expectedPlainLenLong > header.chunkSize.toLong()) {
            throw IOException("Invalid chunk length at chunk $chunkIndex")
        }
        val expectedPlainLen = expectedPlainLenLong.toInt()
        val encLen = expectedPlainLen + VaultCryptoPrimitives.GCM_TAG_BYTES
        val encChunkStride = chunkSizeLong + VaultCryptoPrimitives.GCM_TAG_BYTES.toLong()
        val fileOffset = VaultHeader.HEADER_SIZE.toLong() + (chunkIndex * encChunkStride)

        val encBuf = cachedChunkEnc?.takeIf { it.size >= encLen }
            ?: ByteArray(header.chunkSize + VaultCryptoPrimitives.GCM_TAG_BYTES).also { cachedChunkEnc = it }
        try {
            raf.seek(fileOffset)
            raf.readFully(encBuf, 0, encLen)

            val nonce = VaultCryptoPrimitives.gcmChunkNonce(header.baseNonce, chunkIndex)
            val aad = VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex)
            cipher.init(
                Cipher.DECRYPT_MODE,
                keySpec,
                GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, nonce)
            )
            cipher.updateAAD(aad)
            val plainOut = cachedChunkPlain ?: ByteArray(header.chunkSize).also { cachedChunkPlain = it }
            val decryptedLen = cipher.doFinal(encBuf, 0, encLen, plainOut, 0)
            if (decryptedLen != expectedPlainLen) {
                plainOut.fill(0)
                cachedChunkIndex = -1L
                cachedChunkValidLen = 0
                throw IOException("Decrypted chunk length mismatch at chunk $chunkIndex")
            }
            cachedChunkIndex = chunkIndex
            cachedChunkValidLen = decryptedLen
        } catch (t: Throwable) {
            cachedChunkPlain?.fill(0)
            cachedChunkIndex = -1L
            cachedChunkValidLen = 0
            if (t is IOException) throw t
            throw IOException("Failed to decrypt vault chunk $chunkIndex", t)
        } finally {
            encBuf.fill(0, 0, encLen)
        }
    }

    companion object {
        fun openOrNull(
            itemsDir: File,
            uuid: String,
            vaultKeyProvider: () -> ByteArray?,
        ): VaultMediaDataSource? {
            val openingGeneration = VaultSessionManager.generation()
            if (!VaultSessionManager.isUnlocked.value) return null
            if (!VaultStorage.isValidUuid(uuid)) return null
            val vaultKey = vaultKeyProvider() ?: return null
            val itemRootKey = try {
                VaultRepository.resolveItemRootKey(itemsDir, uuid, vaultKey)
            } catch (_: Throwable) {
                return null
            } finally {
                vaultKey.fill(0)
            }

            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            if (!videoFile.isFile) {
                itemRootKey.fill(0)
                return null
            }

            var derivedKey: ByteArray? = null
            var raf: RandomAccessFile? = null
            return try {
                val verifiedHeader = VaultHeader.readAndVerify(videoFile, itemRootKey)
                if (verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS &&
                    verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS_PADDED &&
                    verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5
                ) {
                    return null
                }
                derivedKey = verifiedHeader.deriveItemKey(itemRootKey, uuid)
                raf = RandomAccessFile(videoFile, "r")
                val ds = VaultMediaDataSource(uuid, verifiedHeader, derivedKey, raf)
                if (!VaultSessionManager.registerActiveResource(ds, openingGeneration)) {
                    null
                } else {
                    ds
                }
            } catch (_: Throwable) {
                derivedKey?.fill(0)
                runCatching { raf?.close() }
                null
            } finally {
                itemRootKey.fill(0)
            }
        }
    }
}
