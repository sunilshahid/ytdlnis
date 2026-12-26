package com.deniscerri.ytdl.vault.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import com.deniscerri.ytdl.vault.VaultEnvelope
import com.deniscerri.ytdl.vault.VaultStorage
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Serializes [VaultEnvelope] into a fixed-size **8192-byte** opaque high-entropy binary blob
 * (`vault_envelope.bin`) wrapped exclusively under a non-exportable AndroidKeyStore AES-256-GCM
 * storage key (fail-closed in production — never falls back to a public/static key).
 *
 * Auxiliary recovery journals (`.export.enc` / `.trace.enc`) use a separate AndroidKeyStore alias
 * ([AUX_KEY_ALIAS]) with transparent decrypt fallback to [WRAP_KEY_ALIAS] for pre-upgrade blobs so
 * auxiliary records can never auto-recreate or race with the envelope wrap key (VA-M11, VA-L07).
 */
object VaultEnvelopeCodec {

    // Older 4096-byte envelopes carry the same authenticated inner length. Read
    // either size, and leave headroom for simultaneous reset and lockout state.
    const val FIXED_ENVELOPE_BYTES = 8192
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val WRAP_KEY_ALIAS = "ytdlnis_vault_env_obf_v1"
    private const val AUX_KEY_ALIAS = "ytdlnis_vault_aux_v1"
    private val WRAP_AAD = "ytdlnis-vault-opaque-env-v2".toByteArray(StandardCharsets.UTF_8)
    private val keystoreLock = Any()

    /** Classifies auxiliary journal decryption so transient Keystore errors don't shred journals (VA-L07). */
    sealed class AuxDecryptResult {
        class Plaintext(val bytes: ByteArray) : AuxDecryptResult()
        data object InvalidOrCorrupted : AuxDecryptResult()
        data class TransientError(val cause: Throwable) : AuxDecryptResult()
    }

    /** Test-only key provider seam for local JVM unit tests where AndroidKeyStore is absent. */
    @VisibleForTesting
    @Volatile
    internal var testWrapKeyProvider: (() -> ByteArray)? = null

    fun encodeOpaque(context: Context?, envelope: VaultEnvelope): ByteArray {
        val jsonBytes = envelope.toJsonString().toByteArray(StandardCharsets.UTF_8)
        // Frame: [4-byte payload length] [jsonBytes] [random padding to fill inner fixed size]
        val innerPlainSize = FIXED_ENVELOPE_BYTES - VaultCryptoPrimitives.GCM_IV_BYTES - VaultCryptoPrimitives.GCM_TAG_BYTES
        require(jsonBytes.size + 4 <= innerPlainSize) {
            "Envelope payload exceeds fixed opaque container (${jsonBytes.size} bytes)"
        }
        val padded = VaultCryptoPrimitives.randomBytes(innerPlainSize)
        ByteBuffer.wrap(padded).putInt(jsonBytes.size)
        System.arraycopy(jsonBytes, 0, padded, 4, jsonBytes.size)
        jsonBytes.fill(0)

        return try {
            val testProvider = testWrapKeyProvider
            if (testProvider != null) {
                val testKey = testProvider()
                try {
                    val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                    val ct = VaultCryptoPrimitives.encryptGcm(testKey, iv, padded, WRAP_AAD)
                    ByteArray(iv.size + ct.size).apply {
                        System.arraycopy(iv, 0, this, 0, iv.size)
                        System.arraycopy(ct, 0, this, iv.size, ct.size)
                    }
                } finally {
                    testKey.fill(0)
                }
            } else {
                synchronized(keystoreLock) {
                    val allowCreate = context == null || !VaultStorage.envelopeFile(context, createIfMissing = false).exists()
                    val ksKey = getOrCreateKeystoreKeyLocked(WRAP_KEY_ALIAS, allowCreate = allowCreate)
                        ?: throw IllegalStateException("AndroidKeyStore envelope wrap key unavailable")
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, ksKey)
                    cipher.updateAAD(WRAP_AAD)
                    val iv = cipher.iv
                    val ct = cipher.doFinal(padded)
                    ByteArray(iv.size + ct.size).apply {
                        System.arraycopy(iv, 0, this, 0, iv.size)
                        System.arraycopy(ct, 0, this, iv.size, ct.size)
                    }
                }
            }
        } finally {
            padded.fill(0)
        }
    }

    fun decodeOpaque(@Suppress("UNUSED_PARAMETER") context: Context?, blob: ByteArray): VaultEnvelope? {
        if (blob.size < VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES + 4) {
            return null
        }
        val iv = blob.copyOfRange(0, VaultCryptoPrimitives.GCM_IV_BYTES)
        val ct = blob.copyOfRange(VaultCryptoPrimitives.GCM_IV_BYTES, blob.size)

        val testProvider = testWrapKeyProvider
        val padded = if (testProvider != null) {
            runCatching {
                val key = testProvider()
                try {
                    VaultCryptoPrimitives.decryptGcm(key, iv, ct, WRAP_AAD)
                } finally {
                    key.fill(0)
                }
            }.getOrNull()
        } else {
            tryDecryptKeystore(iv, ct)
        } ?: return null

        return try {
            val len = ByteBuffer.wrap(padded, 0, 4).int
            if (len <= 0 || len > padded.size - 4) return null
            val jsonStr = String(padded, 4, len, StandardCharsets.UTF_8)
            VaultEnvelope.fromJsonString(jsonStr)
        } catch (_: Throwable) {
            null
        } finally {
            padded.fill(0)
        }
    }

    fun isHardwareBacked(): Boolean = synchronized(keystoreLock) {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val key = ks.getKey(WRAP_KEY_ALIAS, null) as? SecretKey ?: return false
            val factory = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                info.isInsideSecureHardware
            }
        }.getOrDefault(false)
    }

    fun deleteKey(): Boolean = synchronized(keystoreLock) {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(WRAP_KEY_ALIAS)) {
                ks.deleteEntry(WRAP_KEY_ALIAS)
            }
            if (ks.containsAlias(AUX_KEY_ALIAS)) {
                ks.deleteEntry(AUX_KEY_ALIAS)
            }
            !ks.containsAlias(WRAP_KEY_ALIAS) && !ks.containsAlias(AUX_KEY_ALIAS)
        }.getOrDefault(false)
    }

    /**
     * Encrypts an auxiliary durable Vault record (such as pending trace cleanup or export-temp
     * recovery metadata) under a dedicated non-exportable AndroidKeyStore AES-256-GCM key
     * ([AUX_KEY_ALIAS]) with strict domain-separated AAD (`ytdlnis-vault-aux-v1:<purpose>`).
     */
    fun encryptAuxBlob(plaintext: ByteArray, purpose: String): ByteArray {
        val aad = "ytdlnis-vault-aux-v1:$purpose".toByteArray(StandardCharsets.UTF_8)
        val testProvider = testWrapKeyProvider
        return if (testProvider != null) {
            val testKey = testProvider()
            try {
                val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                val ct = VaultCryptoPrimitives.encryptGcm(testKey, iv, plaintext, aad)
                ByteArray(iv.size + ct.size).apply {
                    System.arraycopy(iv, 0, this, 0, iv.size)
                    System.arraycopy(ct, 0, this, iv.size, ct.size)
                }
            } finally {
                testKey.fill(0)
            }
        } else {
            synchronized(keystoreLock) {
                val ksKey = getOrCreateKeystoreKeyLocked(AUX_KEY_ALIAS, allowCreate = true)
                    ?: throw IllegalStateException("AndroidKeyStore aux wrap key unavailable")
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, ksKey)
                cipher.updateAAD(aad)
                val iv = cipher.iv
                val ct = cipher.doFinal(plaintext)
                ByteArray(iv.size + ct.size).apply {
                    System.arraycopy(iv, 0, this, 0, iv.size)
                    System.arraycopy(ct, 0, this, iv.size, ct.size)
                }
            }
        }
    }

    /**
     * Decrypts a blob produced by [encryptAuxBlob] with matching [purpose], classifying
     * cryptographic corruption vs transient Keystore errors explicitly (VA-L07).
     */
    fun decryptAuxBlobResult(blob: ByteArray, purpose: String): AuxDecryptResult {
        if (blob.size < VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES) {
            return AuxDecryptResult.InvalidOrCorrupted
        }
        val aad = "ytdlnis-vault-aux-v1:$purpose".toByteArray(StandardCharsets.UTF_8)
        val iv = blob.copyOfRange(0, VaultCryptoPrimitives.GCM_IV_BYTES)
        val ct = blob.copyOfRange(VaultCryptoPrimitives.GCM_IV_BYTES, blob.size)
        val testProvider = testWrapKeyProvider
        if (testProvider != null) {
            return try {
                val key = testProvider()
                try {
                    AuxDecryptResult.Plaintext(VaultCryptoPrimitives.decryptGcm(key, iv, ct, aad))
                } finally {
                    key.fill(0)
                }
            } catch (_: AEADBadTagException) {
                AuxDecryptResult.InvalidOrCorrupted
            } catch (t: Throwable) {
                if (t is IllegalArgumentException) AuxDecryptResult.InvalidOrCorrupted
                else AuxDecryptResult.TransientError(t)
            }
        }
        return synchronized(keystoreLock) {
            val ks = try {
                KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            } catch (t: Throwable) {
                return@synchronized AuxDecryptResult.TransientError(t)
            }
            var hadBadTag = false
            var lastTransient: Throwable? = null
            // Try dedicated AUX_KEY_ALIAS first, falling back transparently to legacy WRAP_KEY_ALIAS.
            for (alias in arrayOf(AUX_KEY_ALIAS, WRAP_KEY_ALIAS)) {
                val key = try {
                    ks.getKey(alias, null) as? SecretKey
                } catch (t: Throwable) {
                    lastTransient = t
                    null
                } ?: continue
                try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, iv))
                    cipher.updateAAD(aad)
                    return@synchronized AuxDecryptResult.Plaintext(cipher.doFinal(ct))
                } catch (_: AEADBadTagException) {
                    hadBadTag = true
                } catch (t: Throwable) {
                    lastTransient = t
                }
            }
            if (lastTransient != null && !hadBadTag) {
                AuxDecryptResult.TransientError(lastTransient)
            } else {
                AuxDecryptResult.InvalidOrCorrupted
            }
        }
    }

    /** Decrypts a blob produced by [encryptAuxBlob] with matching [purpose], or returns `null`. */
    fun decryptAuxBlob(blob: ByteArray, purpose: String): ByteArray? =
        (decryptAuxBlobResult(blob, purpose) as? AuxDecryptResult.Plaintext)?.bytes

    private fun tryDecryptKeystore(iv: ByteArray, ct: ByteArray): ByteArray? = synchronized(keystoreLock) {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val key = ks.getKey(WRAP_KEY_ALIAS, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, iv))
            cipher.updateAAD(WRAP_AAD)
            cipher.doFinal(ct)
        }.getOrNull()
    }

    private fun getOrCreateKeystoreKeyLocked(alias: String, allowCreate: Boolean): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        if (!allowCreate) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        gen.generateKey()
    }.getOrNull()
}
