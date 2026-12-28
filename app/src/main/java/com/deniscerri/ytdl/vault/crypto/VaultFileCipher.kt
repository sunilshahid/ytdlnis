package com.deniscerri.ytdl.vault.crypto

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streams large video files into and out of `YTVLT2` containers using constant (< 192 KiB) RAM.
 *
 * Writes atomically via a `.tmp` staging file in the same vault directory and verifies chunk 0 +
 * header MAC before callers delete the plaintext source.
 */
object VaultFileCipher {
    const val UNKNOWN_LENGTH = -1L

    @Throws(IOException::class)
    fun encryptStream(
        input: InputStream,
        plaintextLength: Long,
        outputFile: File,
        rootKey: ByteArray,
        uuid: String,
        cipherVersion: Int = VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
        prepareParent: ((parentDir: File) -> Boolean)? = null,
        commitFile: ((tempFile: File, outputFile: File) -> Boolean)? = null,
    ): VaultHeader {
        require(VaultHeader.isAuthenticatedGcmVersion(cipherVersion))
        val streaming = plaintextLength == UNKNOWN_LENGTH
        require(streaming || plaintextLength in 1L..VaultHeader.MAX_PAYLOAD_BYTES)
        require(!streaming || cipherVersion == VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5)
        val parent = outputFile.parentFile
        if (parent != null) {
            if (prepareParent != null) {
                if (!prepareParent(parent)) {
                    throw IOException("Vault write admission denied")
                }
            } else {
                parent.mkdirs()
            }
        }

        val tempFile = File(outputFile.parentFile, "${outputFile.name}.${System.nanoTime()}.writing")
        tempFile.delete()

        val fileSalt = VaultCryptoPrimitives.randomBytes(16)
        val baseNonce = VaultCryptoPrimitives.randomBytes(16)
        val chunkSize = VaultHeader.DEFAULT_CHUNK_SIZE
        // Reserve space only. The authenticated header is emitted once, after EOF.
        val template = VaultHeader(cipherVersion, fileSalt, baseNonce, chunkSize, 0, ByteArray(0))
        val itemKey = template.deriveItemKey(rootKey, uuid)
        val keySpec = SecretKeySpec(itemKey, "AES")

        val plainBuf = ByteArray(chunkSize)
        var totalWritten = 0L

        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, chunkSize * 2).use { out ->
                    out.write(ByteArray(VaultHeader.HEADER_SIZE))
                    when (cipherVersion) {
                        VaultHeader.VERSION_GCM_CHUNKS,
                        VaultHeader.VERSION_GCM_CHUNKS_PADDED,
                        VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> {
                            val gcmCipher = Cipher.getInstance("AES/GCM/NoPadding")
                            var chunkIndex = 0L
                            var rawBytesWritten = VaultHeader.HEADER_SIZE.toLong()
                            while (streaming || totalWritten < plaintextLength) {
                                if (isCancelled?.invoke() == true) {
                                    throw IOException("Vault encryption aborted")
                                }
                                val toRead = if (streaming) chunkSize else minOf(chunkSize.toLong(), plaintextLength - totalWritten).toInt()
                                val filled = readFullyUpTo(input, plainBuf, toRead)
                                if (streaming && filled == 0) break
                                if (totalWritten + filled > VaultHeader.MAX_PAYLOAD_BYTES) throw IOException("Media too large")
                                if (!streaming && filled != toRead) {
                                    throw IOException("Unexpected EOF while encrypting video: expected $plaintextLength, read ${totalWritten + filled}")
                                }
                                val nonce = VaultCryptoPrimitives.gcmChunkNonce(baseNonce, chunkIndex)
                                val aad = VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex)
                                gcmCipher.init(
                                    Cipher.ENCRYPT_MODE,
                                    keySpec,
                                    GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, nonce)
                                )
                                gcmCipher.updateAAD(aad)
                                val cipherChunk = gcmCipher.doFinal(plainBuf, 0, filled)
                                out.write(cipherChunk)
                                rawBytesWritten += cipherChunk.size
                                totalWritten += filled
                                chunkIndex++
                                onProgress?.invoke(totalWritten, plaintextLength)
                            }

                            // Pad tail to a 1 MiB boundary with random noise so exact original file
                            // sizes / video durations cannot be fingerprinted from disk storage.
                            if (VaultHeader.isPaddedGcmVersion(cipherVersion)) {
                                val rem = rawBytesWritten % VaultHeader.PADDING_BOUNDARY_BYTES
                                if (rem != 0L) {
                                    var padRemaining = VaultHeader.PADDING_BOUNDARY_BYTES - rem
                                    while (padRemaining > 0L) {
                                        if (isCancelled?.invoke() == true) {
                                            throw IOException("Vault encryption aborted")
                                        }
                                        val blockLen = minOf(padRemaining, chunkSize.toLong()).toInt()
                                        val padBytes = VaultCryptoPrimitives.randomBytes(blockLen)
                                        out.write(padBytes)
                                        padRemaining -= blockLen
                                    }
                                }
                            }
                        }

                        else -> throw IllegalArgumentException("Unsupported cipher version: $cipherVersion")
                    }
                    out.flush()
                    if (streaming && totalWritten == 0L) throw IOException("Empty media stream")
                    val headerBytes = VaultHeader.serializeWithMac(rootKey, cipherVersion, fileSalt, baseNonce, chunkSize, totalWritten)
                    fos.channel.position(0)
                    fos.write(headerBytes)
                    fos.fd.sync()
                }
            }

            if (isCancelled?.invoke() == true) {
                throw IOException("Vault encryption aborted")
            }
            val header = VaultHeader.readAndVerify(tempFile, rootKey)
            // Atomic POSIX rename replaces any existing destination without a delete-before-rename window.
            // Callers can supply [commitFile] to coordinate finalization under `vaultFilesLock.read`
            // so a stale ingest can never resurrect `.video.enc` after `wipeEntireVault` (HIGH-02).
            val committedOk = if (commitFile != null) {
                commitFile(tempFile, outputFile)
            } else {
                tempFile.renameTo(outputFile)
            }
            if (!committedOk) {
                throw IOException("Failed to finalize vault file: ${outputFile.name}")
            }
            // Normalize filesystem mtime to epoch 0 to defeat forensic timeline correlation
            runCatching { outputFile.setLastModified(0L) }
            outputFile.parentFile?.let { runCatching { it.setLastModified(0L) } }
            return header
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            plainBuf.fill(0)
            itemKey.fill(0)
        }
    }

    /**
     * Verifies header MAC, container size, and test-decrypts chunk 0 (if non-empty) so the caller
     * knows the written vault file is readable before deleting the unencrypted source.
     */
    @Throws(IOException::class, SecurityException::class)
    fun verifyFirstChunkAndHeader(file: File, rootKey: ByteArray, uuid: String) {
        val header = VaultHeader.readAndVerify(file, rootKey)
        if (header.payloadLength == 0L) return
        val itemKey = header.deriveItemKey(rootKey, uuid)
        val keySpec = SecretKeySpec(itemKey, "AES")
        val firstChunkPlainLen = minOf(header.chunkSize.toLong(), header.payloadLength).toInt()
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(VaultHeader.HEADER_SIZE.toLong())
                when (header.version) {
                    VaultHeader.VERSION_GCM_CHUNKS,
                    VaultHeader.VERSION_GCM_CHUNKS_PADDED,
                    VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> {
                        val enc = ByteArray(firstChunkPlainLen + VaultCryptoPrimitives.GCM_TAG_BYTES)
                        raf.readFully(enc)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(
                            Cipher.DECRYPT_MODE,
                            keySpec,
                            GCMParameterSpec(
                                VaultCryptoPrimitives.GCM_TAG_BITS,
                                VaultCryptoPrimitives.gcmChunkNonce(header.baseNonce, 0L)
                            )
                        )
                        cipher.updateAAD(VaultCryptoPrimitives.gcmChunkAad(uuid, 0L))
                        val plain = cipher.doFinal(enc)
                        plain.fill(0)
                    }
                    else -> throw SecurityException("Unsupported vault container version: ${header.version}")
                }
            }
        } finally {
            itemKey.fill(0)
        }
    }

    /**
     * Streams decrypted plaintext chunks out of a vault video container (used only on explicit user
     * "Export / Restore to Public Storage").
     */
    @Throws(IOException::class, SecurityException::class)
    fun decryptToStream(
        file: File,
        rootKey: ByteArray,
        uuid: String,
        output: OutputStream,
        onProgress: ((writtenBytes: Long, totalBytes: Long) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null
    ) {
        val header = VaultHeader.readAndVerify(file, rootKey)
        if (header.payloadLength == 0L) return
        val itemKey = header.deriveItemKey(rootKey, uuid)
        val keySpec = SecretKeySpec(itemKey, "AES")
        var totalRead = 0L

        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(VaultHeader.HEADER_SIZE.toLong())
                when (header.version) {
                    VaultHeader.VERSION_GCM_CHUNKS,
                    VaultHeader.VERSION_GCM_CHUNKS_PADDED,
                    VaultHeader.VERSION_GCM_CHUNKS_OPAQUE_V5 -> {
                        val gcmCipher = Cipher.getInstance("AES/GCM/NoPadding")
                        var chunkIndex = 0L
                        while (totalRead < header.payloadLength) {
                            if (isCancelled?.invoke() == true) {
                                throw IOException("Vault decryption aborted (session locked)")
                            }
                            val plainLen = minOf(header.chunkSize.toLong(), header.payloadLength - totalRead).toInt()
                            val enc = ByteArray(plainLen + VaultCryptoPrimitives.GCM_TAG_BYTES)
                            raf.readFully(enc)
                            gcmCipher.init(
                                Cipher.DECRYPT_MODE,
                                keySpec,
                                GCMParameterSpec(
                                    VaultCryptoPrimitives.GCM_TAG_BITS,
                                    VaultCryptoPrimitives.gcmChunkNonce(header.baseNonce, chunkIndex)
                                )
                            )
                            gcmCipher.updateAAD(VaultCryptoPrimitives.gcmChunkAad(uuid, chunkIndex))
                            val plain = try {
                                gcmCipher.doFinal(enc)
                            } finally {
                                enc.fill(0)
                            }
                            try {
                                output.write(plain)
                            } finally {
                                plain.fill(0)
                            }
                            totalRead += plainLen
                            chunkIndex++
                            onProgress?.invoke(totalRead, header.payloadLength)
                        }
                    }
                    else -> throw SecurityException("Unsupported vault container version: ${header.version}")
                }
            }
            output.flush()
        } finally {
            itemKey.fill(0)
        }
    }

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray, targetBytes: Int): Int {
        var total = 0
        while (total < targetBytes) {
            val r = input.read(buffer, total, targetBytes - total)
            if (r < 0) break
            if (r == 0) throw IOException("Input made no progress")
            total += r
        }
        return total
    }
}
