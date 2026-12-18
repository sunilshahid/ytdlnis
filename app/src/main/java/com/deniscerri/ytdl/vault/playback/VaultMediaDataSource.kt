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
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Strictly RAM-only Android [MediaDataSource] for feeding [android.media.MediaMetadataRetriever]
 * directly from an encrypted Vault `.video.enc` container with O(1) random-access decryption.
 *
 * Security invariants:
 * - Zero plaintext bytes are ever written to disk (`cacheDir`, temp files, or MediaStore).
 * - Immediately refuses reads and zeroes key/plaintext buffers if [VaultSessionManager] locks.
 * - [close] wipes the derived item key and reusable 64 KiB plaintext chunk buffer in place.
 */
class VaultMediaDataSource private constructor(
    private val uuid: String,
    private val header: VaultHeader,
    private val itemKey: ByteArray,
    private val raf: RandomAccessFile,
) : MediaDataSource() {

    private var closed = false

    // GCM chunk cache (single 64 KiB chunk max, zeroized on close)
    private var gcmCipher: Cipher? = when (header.version) {
        VaultHeader.VERSION_GCM_CHUNKS,
        VaultHeader.VERSION_GCM_CHUNKS_PADDED,
        VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> Cipher.getInstance("AES/GCM/NoPadding")
        else -> null
    }
    private var cachedChunkIndex: Long = -1L
    private var cachedChunkPlain: ByteArray? = when (header.version) {
        VaultHeader.VERSION_GCM_CHUNKS,
        VaultHeader.VERSION_GCM_CHUNKS_PADDED,
        VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> ByteArray(header.chunkSize)
        else -> null
    }
    private var cachedChunkValidLen: Int = 0

    // Legacy CTR scratch (zeroized on close)
    private var ctrReadScratch: ByteArray? = null

    @Synchronized
    @Throws(IOException::class)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || !VaultSessionManager.isUnlocked.value) {
            close()
            throw IOException("Vault locked or source closed")
        }
        if (size <= 0) return 0
        if (position < 0L || position >= header.payloadLength) return -1

        val clampedSize = minOf(size.toLong(), header.payloadLength - position).toInt()
        if (clampedSize <= 0) return -1

        return when (header.version) {
            VaultHeader.VERSION_GCM_CHUNKS,
            VaultHeader.VERSION_GCM_CHUNKS_PADDED,
            VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> readGcmAt(position, buffer, offset, clampedSize)
            @Suppress("DEPRECATION")
            VaultHeader.VERSION_CTR -> readCtrAt(position, buffer, offset, clampedSize)
            else -> throw IOException("Unsupported vault format version: ${header.version}")
        }
    }

    @Synchronized
    override fun getSize(): Long = if (closed) -1L else header.payloadLength

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        itemKey.fill(0)
        cachedChunkPlain?.fill(0)
        cachedChunkPlain = null
        cachedChunkIndex = -1L
        cachedChunkValidLen = 0
        ctrReadScratch?.fill(0)
        ctrReadScratch = null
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

        while (remaining > 0) {
            if (closed || !VaultSessionManager.isUnlocked.value) {
                close()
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

        return if (totalCopied > 0) totalCopied else -1
    }

    @Throws(IOException::class)
    private fun loadAndVerifyChunk(chunkIndex: Long) {
        val cipher = gcmCipher ?: throw IOException("Cipher uninitialized")
        val chunkSizeLong = header.chunkSize.toLong()
        val chunkStartPlain = chunkIndex * chunkSizeLong
        val expectedPlainLen = minOf(chunkSizeLong, header.payloadLength - chunkStartPlain).toInt()
        val encChunkStride = chunkSizeLong + VaultCryptoPrimitives.GCM_TAG_BYTES.toLong()
        val fileOffset = VaultHeader.HEADER_SIZE.toLong() + (chunkIndex * encChunkStride)

        val encBuf = ByteArray(expectedPlainLen + VaultCryptoPrimitives.GCM_TAG_BYTES)
        try {
            raf.seek(fileOffset)
            raf.readFully(encBuf)

            val nonce = VaultCryptoPrimitives.gcmChunkNonce(header.baseNonce, chunkIndex)
            val aad = VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(itemKey, "AES"),
                GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, nonce)
            )
            cipher.updateAAD(aad)
            val plainOut = cachedChunkPlain ?: ByteArray(header.chunkSize).also { cachedChunkPlain = it }
            val decryptedLen = cipher.doFinal(encBuf, 0, encBuf.size, plainOut, 0)
            if (decryptedLen != expectedPlainLen) {
                plainOut.fill(0)
                throw IOException("Decrypted chunk length mismatch at chunk $chunkIndex")
            }
            cachedChunkIndex = chunkIndex
            cachedChunkValidLen = decryptedLen
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Failed to decrypt vault chunk $chunkIndex", e)
        } finally {
            encBuf.fill(0)
        }
    }

    @Throws(IOException::class)
    private fun readCtrAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val scratch = ctrReadScratch?.takeIf { it.size >= length }
            ?: ByteArray(maxOf(length, 8192)).also { ctrReadScratch = it }
        try {
            raf.seek(VaultHeader.HEADER_SIZE.toLong() + position)
            val readCount = raf.read(scratch, 0, length)
            if (readCount <= 0) return -1

            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(itemKey, "AES"),
                IvParameterSpec(VaultCryptoPrimitives.counterBlockAt(header.baseNonce, position))
            )
            val skipBytes = (position % 16L).toInt()
            if (skipBytes > 0) {
                cipher.update(ByteArray(skipBytes))
            }
            return cipher.update(scratch, 0, readCount, buffer, offset)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Failed to decrypt vault CTR range", e)
        } finally {
            scratch.fill(0, 0, minOf(length, scratch.size))
        }
    }

    companion object {
        fun openOrNull(
            itemsDir: File,
            uuid: String,
            vaultKeyProvider: () -> ByteArray?,
        ): VaultMediaDataSource? {
            if (!VaultSessionManager.isUnlocked.value) return null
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
                derivedKey = verifiedHeader.deriveItemKey(itemRootKey, uuid)
                raf = RandomAccessFile(videoFile, "r")
                VaultMediaDataSource(uuid, verifiedHeader, derivedKey, raf)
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
