package com.deniscerri.ytdl.vault.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultStorage
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Media3 [DataSource.Factory] serving `vault://{uuid}` URIs directly from encrypted `.video.enc`
 * containers via chunk-level random access decryption (< 128 KiB RAM).
 */
@UnstableApi
class VaultDataSourceFactory(
    private val itemsDir: File,
    private val vaultKeyProvider: () -> ByteArray?
) : DataSource.Factory {

    override fun createDataSource(): DataSource = VaultDataSource(itemsDir, vaultKeyProvider)
}

/**
 * Pull-based Media3 [DataSource] implementing O(1) authenticated random-access decryption over
 * AES-256-GCM chunked Vault containers (caches at most 1 chunk = 64 KiB in volatile RAM).
 *
 * Security invariants:
 * - Synchronizes all state access and registers with [VaultSessionManager] so emergency lock
 *   synchronously closes and zeroizes derived keys & chunk plaintext buffers from any thread.
 * - Rejects unauthenticated legacy CTR streams and out-of-bounds read requests.
 */
@UnstableApi
class VaultDataSource(
    private val itemsDir: File,
    private val vaultKeyProvider: () -> ByteArray?
) : BaseDataSource(/* isNetwork = */ false), Closeable {

    private val stateLock = Any()

    private var activeUri: Uri? = null
    private var activeUuid: String? = null
    private var header: VaultHeader? = null
    private var itemKey: ByteArray? = null
    private var itemKeySpec: SecretKeySpec? = null
    private var raf: RandomAccessFile? = null

    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened = false
    private var transferStartedFlag = false

    // GCM chunk cache (single chunk max = 64 KiB) + reusable ciphertext read buffer (VA-L05)
    private var gcmCipher: Cipher? = null
    private var cachedChunkIndex: Long = -1L
    private var cachedChunkPlain: ByteArray? = null
    private var cachedChunkEnc: ByteArray? = null
    private var cachedChunkValidLen: Int = 0

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        close()
        val openingGeneration = VaultSessionManager.generation()
        if (!VaultSessionManager.isUnlocked.value) {
            throw IOException("Vault is locked")
        }
        val uri = dataSpec.uri
        if (!"vault".equals(uri.scheme, ignoreCase = true)) {
            throw IOException("Unsupported URI scheme for VaultDataSource: ${uri.scheme}")
        }
        val uuid = uri.host?.takeIf { it.isNotBlank() }
            ?: uri.path?.trim('/')?.takeIf { it.isNotBlank() }
            ?: throw IOException("Missing vault item UUID in URI")
        if (!VaultStorage.isValidUuid(uuid)) {
            throw IOException("Invalid vault item UUID")
        }
        if (dataSpec.length != C.LENGTH_UNSET.toLong() && dataSpec.length < 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        val vaultKey = vaultKeyProvider()
            ?: throw IOException("Vault is locked")

        val itemRootKey = try {
            VaultRepository.resolveItemRootKey(itemsDir, uuid, vaultKey)
        } finally {
            vaultKey.fill(0)
        }

        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        val verifiedHeader: VaultHeader
        val derivedKey: ByteArray
        try {
            verifiedHeader = VaultHeader.readAndVerify(videoFile, itemRootKey)
            derivedKey = verifiedHeader.deriveItemKey(itemRootKey, uuid)
        } finally {
            itemRootKey.fill(0)
        }

        if (verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS &&
            verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS_PADDED &&
            verifiedHeader.version != VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5
        ) {
            derivedKey.fill(0)
            throw IOException("Unsupported or unauthenticated vault format version: ${verifiedHeader.version}")
        }

        if (dataSpec.position < 0L || dataSpec.position > verifiedHeader.payloadLength) {
            derivedKey.fill(0)
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        var randomAccess: RandomAccessFile? = null
        try {
            transferInitializing(dataSpec)
            randomAccess = RandomAccessFile(videoFile, "r")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val available = verifiedHeader.payloadLength - dataSpec.position
            val remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                available
            } else {
                minOf(dataSpec.length, available)
            }

            synchronized(stateLock) {
                activeUri = uri
                activeUuid = uuid
                header = verifiedHeader
                itemKey = derivedKey
                itemKeySpec = SecretKeySpec(derivedKey, "AES")
                currentPosition = dataSpec.position
                bytesRemaining = remaining
                raf = randomAccess
                cachedChunkIndex = -1L
                cachedChunkValidLen = 0
                gcmCipher = cipher
                val cache = cachedChunkPlain
                if (cache == null || cache.size != verifiedHeader.chunkSize) {
                    cachedChunkPlain?.fill(0)
                    cachedChunkPlain = ByteArray(verifiedHeader.chunkSize)
                }
                val encSize = verifiedHeader.chunkSize + VaultCryptoPrimitives.GCM_TAG_BYTES
                if (cachedChunkEnc == null || cachedChunkEnc!!.size != encSize) {
                    cachedChunkEnc?.fill(0)
                    cachedChunkEnc = ByteArray(encSize)
                }
                opened = true
                transferStartedFlag = false
            }

            if (!VaultSessionManager.registerActiveResource(this, openingGeneration)) {
                close()
                throw IOException("Vault is locked")
            }

            // VA-M16: Only invoke transferStarted() when still opened under stateLock so an
            // asynchronous lock-time close() can never trigger an unmatched transferEnded().
            val shouldStartTransfer = synchronized(stateLock) {
                if (opened) {
                    transferStartedFlag = true
                    true
                } else {
                    false
                }
            }
            if (!shouldStartTransfer) {
                throw IOException("Vault is locked")
            }
            transferStarted(dataSpec)
            return remaining
        } catch (t: Throwable) {
            runCatching { randomAccess?.close() }
            derivedKey.fill(0)
            close()
            if (t is IOException) throw t
            throw IOException("Failed to open vault stream", t)
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size || length > buffer.size - offset) {
            throw IndexOutOfBoundsException("Invalid read bounds")
        }
        if (length == 0) return 0

        val transferred = synchronized(stateLock) {
            if (!opened || !VaultSessionManager.isUnlocked.value) {
                closeLocked()
                throw IOException("Vault locked or stream closed")
            }
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
            val hdr = header ?: throw IOException("VaultDataSource not opened")
            readGcmLocked(hdr, buffer, offset, length)
        }

        if (transferred > 0) {
            bytesTransferred(transferred)
        }
        return transferred
    }

    private fun readGcmLocked(hdr: VaultHeader, buffer: ByteArray, offset: Int, length: Int): Int {
        val chunkSize = hdr.chunkSize.toLong()
        val chunkIndex = currentPosition / chunkSize
        val offsetInChunk = (currentPosition % chunkSize).toInt()

        if (cachedChunkIndex != chunkIndex) {
            loadAndVerifyChunkLocked(hdr, chunkIndex)
        }

        val plainChunk = cachedChunkPlain ?: throw IOException("Chunk buffer cleared")
        val availableInChunk = cachedChunkValidLen - offsetInChunk
        if (availableInChunk <= 0) return C.RESULT_END_OF_INPUT

        val toCopy = minOf(length.toLong(), bytesRemaining, availableInChunk.toLong()).toInt()
        System.arraycopy(plainChunk, offsetInChunk, buffer, offset, toCopy)
        currentPosition += toCopy
        bytesRemaining -= toCopy
        return toCopy
    }

    private fun loadAndVerifyChunkLocked(hdr: VaultHeader, chunkIndex: Long) {
        if (!VaultSessionManager.isUnlocked.value) {
            closeLocked()
            throw IOException("Vault locked")
        }
        val randomAccess = raf ?: throw IOException("Stream closed")
        val keySpec = itemKeySpec ?: itemKey?.let { SecretKeySpec(it, "AES") } ?: throw IOException("Key zeroized")
        val uuid = activeUuid ?: throw IOException("Missing UUID")
        val cipher = gcmCipher ?: throw IOException("Cipher uninitialized")

        val chunkSizeLong = hdr.chunkSize.toLong()
        val chunkStartPlain = chunkIndex * chunkSizeLong
        val expectedPlainLenLong = minOf(chunkSizeLong, hdr.payloadLength - chunkStartPlain)
        if (expectedPlainLenLong <= 0L || expectedPlainLenLong > hdr.chunkSize.toLong()) {
            throw IOException("Invalid chunk length at chunk $chunkIndex")
        }
        val expectedPlainLen = expectedPlainLenLong.toInt()
        val encLen = expectedPlainLen + VaultCryptoPrimitives.GCM_TAG_BYTES
        val encChunkStride = chunkSizeLong + VaultCryptoPrimitives.GCM_TAG_BYTES.toLong()
        val fileOffset = VaultHeader.HEADER_SIZE.toLong() + (chunkIndex * encChunkStride)

        val encBuf = cachedChunkEnc?.takeIf { it.size >= encLen }
            ?: ByteArray(hdr.chunkSize + VaultCryptoPrimitives.GCM_TAG_BYTES).also { cachedChunkEnc = it }
        try {
            randomAccess.seek(fileOffset)
            randomAccess.readFully(encBuf, 0, encLen)

            val nonce = VaultCryptoPrimitives.gcmChunkNonce(hdr.baseNonce, chunkIndex)
            val aad = VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex)
            cipher.init(
                Cipher.DECRYPT_MODE,
                keySpec,
                GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, nonce)
            )
            cipher.updateAAD(aad)
            val plainOut = cachedChunkPlain ?: ByteArray(hdr.chunkSize).also { cachedChunkPlain = it }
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
            if (t is javax.crypto.AEADBadTagException || t is java.security.GeneralSecurityException) {
                throw IOException("Vault chunk authentication failed at chunk $chunkIndex", t)
            }
            throw IOException("Failed to read vault chunk $chunkIndex", t)
        } finally {
            encBuf.fill(0, 0, encLen)
        }
    }

    override fun getUri(): Uri? = synchronized(stateLock) { activeUri }

    override fun close() {
        val shouldEndTransfer = synchronized(stateLock) {
            closeLocked()
        }
        VaultSessionManager.unregisterActiveResource(this)
        if (shouldEndTransfer) {
            transferEnded()
        }
    }

    private fun closeLocked(): Boolean {
        val wasStarted = transferStartedFlag
        opened = false
        transferStartedFlag = false
        activeUri = null
        activeUuid = null
        header = null
        gcmCipher = null
        cachedChunkIndex = -1L
        cachedChunkValidLen = 0
        bytesRemaining = 0L
        currentPosition = 0L
        itemKey?.fill(0)
        itemKey = null
        itemKeySpec = null
        cachedChunkPlain?.fill(0)
        cachedChunkPlain = null
        cachedChunkEnc?.fill(0)
        cachedChunkEnc = null
        runCatching { raf?.close() }
        raf = null
        return wasStarted
    }
}
