package com.deniscerri.ytdl.vault.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.deniscerri.ytdl.vault.VaultEnvelope
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Serializes [VaultEnvelope] into a fixed-size **4096-byte** opaque high-entropy binary blob
 * (`vault_envelope.bin`) wrapped under an AndroidKeyStore AES-256-GCM storage key (with a
 * deterministic app-local fallback if Keystore is unavailable on unit tests).
 *
 * Forensic properties:
 * - Zero plaintext JSON keys (`decoySaltB64`, `stealthEnabled`, `failedAttempts`, `pendingResetAtMs`)
 *   ever touch flash storage.
 * - Constant 4096-byte size regardless of whether a Decoy password, Stealth PIN, Biometrics, or
 *   2FA Keyfile is configured — preventing metadata/size fingerprinting.
 * - Unused decoy slots are populated with indistinguishable random chaff bytes before wrapping.
 */
object VaultEnvelopeCodec {

    const val FIXED_ENVELOPE_BYTES = 4096
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val WRAP_KEY_ALIAS = "ytdlnis_vault_env_obf_v1"
    private val WRAP_AAD = "ytdlnis-vault-opaque-env-v2".toByteArray(StandardCharsets.UTF_8)

    fun encodeOpaque(context: Context, envelope: VaultEnvelope): ByteArray {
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
            val ksKey = getOrCreateKeystoreKey()
            if (ksKey != null) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, ksKey)
                cipher.updateAAD(WRAP_AAD)
                val iv = cipher.iv
                val ct = cipher.doFinal(padded)
                ByteArray(iv.size + ct.size).apply {
                    System.arraycopy(iv, 0, this, 0, iv.size)
                    System.arraycopy(ct, 0, this, iv.size, ct.size)
                }
            } else {
                val fallbackKey = deriveFallbackKey(context)
                val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                val ct = VaultCryptoPrimitives.encryptGcm(fallbackKey, iv, padded, WRAP_AAD)
                fallbackKey.fill(0)
                ByteArray(iv.size + ct.size).apply {
                    System.arraycopy(iv, 0, this, 0, iv.size)
                    System.arraycopy(ct, 0, this, iv.size, ct.size)
                }
            }
        } finally {
            padded.fill(0)
        }
    }

    fun decodeOpaque(context: Context, blob: ByteArray): VaultEnvelope? {
        if (blob.size < VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES + 4) {
            return null
        }
        val iv = blob.copyOfRange(0, VaultCryptoPrimitives.GCM_IV_BYTES)
        val ct = blob.copyOfRange(VaultCryptoPrimitives.GCM_IV_BYTES, blob.size)

        val padded = tryDecryptKeystore(iv, ct) ?: tryDecryptFallback(context, iv, ct) ?: return null
        return try {
            val len = ByteBuffer.wrap(padded, 0, 4).int
            if (len <= 0 || len + 4 > padded.size) return null
            val jsonStr = String(padded, 4, len, StandardCharsets.UTF_8)
            VaultEnvelope.fromJsonString(jsonStr)
        } catch (_: Throwable) {
            null
        } finally {
            padded.fill(0)
        }
    }

    fun deleteKey() {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(WRAP_KEY_ALIAS)) {
                ks.deleteEntry(WRAP_KEY_ALIAS)
            }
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

    private fun tryDecryptFallback(context: Context, iv: ByteArray, ct: ByteArray): ByteArray? = runCatching {
        val key = deriveFallbackKey(context)
        try {
            VaultCryptoPrimitives.decryptGcm(key, iv, ct, WRAP_AAD)
        } finally {
            key.fill(0)
        }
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

    private fun deriveFallbackKey(context: Context): ByteArray =
        VaultCryptoPrimitives.hkdfSha256(
            ikm = context.applicationContext.packageName.toByteArray(StandardCharsets.UTF_8),
            salt = WRAP_AAD,
            info = "ytdlnis-vault-env-fallback-v1"
        )
}
