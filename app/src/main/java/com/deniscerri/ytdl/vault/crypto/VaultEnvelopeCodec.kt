package com.deniscerri.ytdl.vault.crypto

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import com.deniscerri.ytdl.vault.VaultEnvelope
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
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
 * Forensic properties:
 * - Zero plaintext JSON keys (`decoySaltB64`, `stealthEnabled`, `failedAttempts`, `pendingResetAtMs`)
 *   ever touch flash storage.
 * - Constant 8192-byte size regardless of whether a Decoy password, Stealth PIN, Biometrics, or
 *   2FA Keyfile is configured — preventing metadata/size fingerprinting.
 * - Unused decoy slots are populated with indistinguishable random chaff bytes before wrapping.
 */
object VaultEnvelopeCodec {

    // Older 4096-byte envelopes carry the same authenticated inner length. Read
    // either size, and leave headroom for simultaneous reset and lockout state.
    const val FIXED_ENVELOPE_BYTES = 8192
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val WRAP_KEY_ALIAS = "ytdlnis_vault_env_obf_v1"
    private val WRAP_AAD = "ytdlnis-vault-opaque-env-v2".toByteArray(StandardCharsets.UTF_8)

    /** Test-only key provider seam for local JVM unit tests where AndroidKeyStore is absent. */
    @VisibleForTesting
    @Volatile
    internal var testWrapKeyProvider: (() -> ByteArray)? = null

    fun encodeOpaque(@Suppress("UNUSED_PARAMETER") context: Context?, envelope: VaultEnvelope): ByteArray {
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
                val ksKey = getOrCreateKeystoreKey()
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

    fun isHardwareBacked(): Boolean = runCatching {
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

    fun deleteKey(): Boolean =
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(WRAP_KEY_ALIAS)) {
                ks.deleteEntry(WRAP_KEY_ALIAS)
            }
            !ks.containsAlias(WRAP_KEY_ALIAS)
        }.getOrDefault(false)

    /**
     * Encrypts an auxiliary durable Vault record (such as pending trace cleanup or export-temp
     * recovery metadata) under the non-exportable AndroidKeyStore AES-256-GCM key with strict
     * domain-separated AAD (`ytdlnis-vault-aux-v1:<purpose>`) so zero plaintext paths or titles
     * ever touch flash storage.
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
            val ksKey = getOrCreateKeystoreKey()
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

    /** Decrypts a blob produced by [encryptAuxBlob] with matching [purpose], or returns `null`. */
    fun decryptAuxBlob(blob: ByteArray, purpose: String): ByteArray? {
        if (blob.size < VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES) {
            return null
        }
        val aad = "ytdlnis-vault-aux-v1:$purpose".toByteArray(StandardCharsets.UTF_8)
        val iv = blob.copyOfRange(0, VaultCryptoPrimitives.GCM_IV_BYTES)
        val ct = blob.copyOfRange(VaultCryptoPrimitives.GCM_IV_BYTES, blob.size)
        val testProvider = testWrapKeyProvider
        return if (testProvider != null) {
            runCatching {
                val key = testProvider()
                try {
                    VaultCryptoPrimitives.decryptGcm(key, iv, ct, aad)
                } finally {
                    key.fill(0)
                }
            }.getOrNull()
        } else {
            runCatching {
                val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                val key = ks.getKey(WRAP_KEY_ALIAS, null) as? SecretKey ?: return null
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, iv))
                cipher.updateAAD(aad)
                cipher.doFinal(ct)
            }.getOrNull()
        }
    }

    private fun tryDecryptKeystore(iv: ByteArray, ct: ByteArray): ByteArray? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = ks.getKey(WRAP_KEY_ALIAS, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(VaultCryptoPrimitives.GCM_TAG_BITS, iv))
        cipher.updateAAD(WRAP_AAD)
        cipher.doFinal(ct)
    }.getOrNull()

    private fun getOrCreateKeystoreKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(WRAP_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            WRAP_KEY_ALIAS,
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
