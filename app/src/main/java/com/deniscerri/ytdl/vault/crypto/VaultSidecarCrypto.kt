package com.deniscerri.ytdl.vault.crypto

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.AEADBadTagException

/**
 * Encrypts and decrypts authenticated vault sidecars (`{uuid}.meta.enc`, `{uuid}.thumb.enc`,
 * `{uuid}.itemkey.enc`, `cfg_a.bin` / `cfg_b.bin`).
 *
 * **v2 Padded Binary Layout (default):**
 * `[16B salt][12B IV][AES-256-GCM(v2Key, IV, [4B realLen][plaintext][random pad], AAD) + 16B tag]`
 * Quantized to fixed/aligned file sizes (`4 KiB` meta/settings, `64 KiB` thumb, `128 B` itemkey)
 * so real, decoy, and chaff sidecars are indistinguishable by size on flash storage.
 *
 * Legacy v1 unpadded sidecars remain transparently readable on [decryptFromBytes].
 */
object VaultSidecarCrypto {

    private const val SALT_BYTES = 16
    private const val IV_BYTES = VaultCryptoPrimitives.GCM_IV_BYTES
    private const val ENVELOPE_OVERHEAD = SALT_BYTES + IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES
    private const val MIN_BYTES = ENVELOPE_OVERHEAD

    const val PURPOSE_META = "meta"
    const val PURPOSE_THUMB = "thumb"
    const val PURPOSE_ITEM_KEY = "itemkey"
    const val PURPOSE_SETTINGS = "settings"

    const val TARGET_META_BYTES = 4_096
    const val TARGET_THUMB_BYTES = 65_536
    const val TARGET_ITEM_KEY_BYTES = 128
    const val TARGET_SETTINGS_BYTES = 4_096

    fun defaultTargetSizeForPurpose(purpose: String): Int = when (purpose) {
        PURPOSE_META -> TARGET_META_BYTES
        PURPOSE_THUMB -> TARGET_THUMB_BYTES
        PURPOSE_ITEM_KEY -> TARGET_ITEM_KEY_BYTES
        PURPOSE_SETTINGS -> TARGET_SETTINGS_BYTES
        else -> 0
    }

    fun encryptToBytes(
        rootKey: ByteArray,
        itemId: String,
        purpose: String,
        plaintext: ByteArray,
        targetFileSizeBytes: Int = defaultTargetSizeForPurpose(purpose)
    ): ByteArray {
        val salt = VaultCryptoPrimitives.randomBytes(SALT_BYTES)
        val iv = VaultCryptoPrimitives.randomBytes(IV_BYTES)
        val aad = "$itemId|$purpose".toByteArray(StandardCharsets.UTF_8)

        if (targetFileSizeBytes > 0) {
            val minTotal = ENVELOPE_OVERHEAD + 4 + plaintext.size
            val finalFileSize = if (minTotal <= targetFileSizeBytes) {
                targetFileSizeBytes
            } else {
                val rem = minTotal % targetFileSizeBytes
                if (rem == 0) minTotal else minTotal + (targetFileSizeBytes - rem)
            }
            val innerSize = finalFileSize - ENVELOPE_OVERHEAD
            val padded = VaultCryptoPrimitives.randomBytes(innerSize)
            ByteBuffer.wrap(padded, 0, 4).putInt(plaintext.size)
            System.arraycopy(plaintext, 0, padded, 4, plaintext.size)

            val sidecarKey = VaultCryptoPrimitives.hkdfSha256(
                ikm = rootKey,
                salt = salt,
                info = "ytdlnis-vault-sidecar-v2:$purpose"
            )
            return try {
                val cipherBytes = VaultCryptoPrimitives.encryptGcm(sidecarKey, iv, padded, aad)
                ByteArray(SALT_BYTES + IV_BYTES + cipherBytes.size).apply {
                    System.arraycopy(salt, 0, this, 0, SALT_BYTES)
                    System.arraycopy(iv, 0, this, SALT_BYTES, IV_BYTES)
                    System.arraycopy(cipherBytes, 0, this, SALT_BYTES + IV_BYTES, cipherBytes.size)
                }
            } finally {
                padded.fill(0)
                sidecarKey.fill(0)
            }
        }

        val sidecarKey = VaultCryptoPrimitives.hkdfSha256(
            ikm = rootKey,
            salt = salt,
            info = "ytdlnis-vault-sidecar-v1:$purpose"
        )
        return try {
            val cipherBytes = VaultCryptoPrimitives.encryptGcm(sidecarKey, iv, plaintext, aad)
            ByteArray(SALT_BYTES + IV_BYTES + cipherBytes.size).apply {
                System.arraycopy(salt, 0, this, 0, SALT_BYTES)
                System.arraycopy(iv, 0, this, SALT_BYTES, IV_BYTES)
                System.arraycopy(cipherBytes, 0, this, SALT_BYTES + IV_BYTES, cipherBytes.size)
            }
        } finally {
            sidecarKey.fill(0)
        }
    }

    fun decryptFromBytes(
        rootKey: ByteArray,
        itemId: String,
        purpose: String,
        blob: ByteArray
    ): ByteArray {
        if (blob.size < MIN_BYTES) {
            throw SecurityException("Corrupt vault sidecar ($purpose for $itemId)")
        }
        val salt = blob.copyOfRange(0, SALT_BYTES)
        val iv = blob.copyOfRange(SALT_BYTES, SALT_BYTES + IV_BYTES)
        val cipherBytes = blob.copyOfRange(SALT_BYTES + IV_BYTES, blob.size)
        val aad = "$itemId|$purpose".toByteArray(StandardCharsets.UTF_8)

        // Try v2 padded format first
        val v2Key = VaultCryptoPrimitives.hkdfSha256(
            ikm = rootKey,
            salt = salt,
            info = "ytdlnis-vault-sidecar-v2:$purpose"
        )
        try {
            val padded = VaultCryptoPrimitives.decryptGcm(v2Key, iv, cipherBytes, aad)
            return try {
                if (padded.size < 4) {
                    throw SecurityException("Corrupt v2 vault sidecar ($purpose for $itemId)")
                }
                val realLen = ByteBuffer.wrap(padded, 0, 4).int
                if (realLen < 0 || realLen > padded.size - 4) {
                    throw SecurityException("Corrupt v2 vault sidecar length ($purpose for $itemId)")
                }
                padded.copyOfRange(4, 4 + realLen)
            } finally {
                padded.fill(0)
            }
        } catch (_: AEADBadTagException) {
            // Fall through to legacy v1 unpadded sidecar
        } finally {
            v2Key.fill(0)
        }

        val v1Key = VaultCryptoPrimitives.hkdfSha256(
            ikm = rootKey,
            salt = salt,
            info = "ytdlnis-vault-sidecar-v1:$purpose"
        )
        return try {
            VaultCryptoPrimitives.decryptGcm(v1Key, iv, cipherBytes, aad)
        } finally {
            v1Key.fill(0)
        }
    }

    fun writeEncryptedFile(
        targetFile: File,
        rootKey: ByteArray,
        itemId: String,
        purpose: String,
        plaintext: ByteArray,
        targetFileSizeBytes: Int = defaultTargetSizeForPurpose(purpose)
    ) {
        targetFile.parentFile?.mkdirs()
        val blob = encryptToBytes(rootKey, itemId, purpose, plaintext, targetFileSizeBytes)
        val temp = File(targetFile.parentFile, "${targetFile.name}.${System.nanoTime()}.tmp")
        com.deniscerri.ytdl.vault.VaultStorage.markSidecarTempActive(temp.name)
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(blob)
                fos.flush()
                fos.fd.sync()
            }
            // Atomic POSIX rename replaces any existing sidecar without a delete-before-rename crash window.
            if (!temp.renameTo(targetFile)) {
                temp.delete()
                throw IOException("Failed to finalize vault sidecar: ${targetFile.name}")
            }
            runCatching { targetFile.setLastModified(0L) }
            targetFile.parentFile?.let { runCatching { it.setLastModified(0L) } }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        } finally {
            com.deniscerri.ytdl.vault.VaultStorage.markSidecarTempInactive(temp.name)
            blob.fill(0)
        }
    }

    fun readEncryptedFile(
        sourceFile: File,
        rootKey: ByteArray,
        itemId: String,
        purpose: String
    ): ByteArray {
        if (!sourceFile.exists()) throw IOException("Missing vault sidecar: ${sourceFile.name}")
        return decryptFromBytes(rootKey, itemId, purpose, sourceFile.readBytes())
    }
}
