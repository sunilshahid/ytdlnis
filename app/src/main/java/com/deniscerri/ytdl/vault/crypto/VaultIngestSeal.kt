package com.deniscerri.ytdl.vault.crypto

import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * Asymmetric public-key sealing for background Flow A vault downloads queued or completed while the
 * vault is locked.
 *
 * The RSA-2048 public key is stored in the vault envelope so background workers can seal a fresh
 * 32-byte per-item secret (`{uuid}.wrap.enc`) without ever touching `vaultDEK` while locked. The
 * matching private key is encrypted under `vaultDEK` and only decrypted after the user unlocks.
 */
object VaultIngestSeal {

    private const val RSA_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
    private const val MIN_RSA_MODULUS_BITS = 2048

    private fun oaepSpec(contextLabel: ByteArray?): OAEPParameterSpec =
        OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            if (contextLabel != null && contextLabel.isNotEmpty()) {
                PSource.PSpecified(contextLabel)
            } else {
                PSource.PSpecified.DEFAULT
            }
        )

    fun contextLabel(purpose: String, uuid: String): ByteArray =
        "ytdlnis-ingest-v2:$purpose:$uuid".toByteArray(StandardCharsets.UTF_8)

    data class KeyPairEncoded(
        val publicKeyDer: ByteArray,
        val privateKeyDer: ByteArray
    )

    fun generateKeyPair(): KeyPairEncoded {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(MIN_RSA_MODULUS_BITS)
        val pair = gen.generateKeyPair()
        return KeyPairEncoded(
            publicKeyDer = pair.public.encoded,
            privateKeyDer = pair.private.encoded
        )
    }

    fun sealSecret(
        publicKeyDer: ByteArray,
        secretBytes: ByteArray,
        contextLabel: ByteArray? = null
    ): ByteArray {
        val pub: PublicKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(publicKeyDer))
        val rsaPub = pub as? RSAPublicKey
            ?: throw SecurityException("Invalid ingest public key type")
        if (rsaPub.modulus.bitLength() < MIN_RSA_MODULUS_BITS) {
            throw SecurityException("Rejected weak ingest RSA modulus: ${rsaPub.modulus.bitLength()} bits")
        }
        val cipher = Cipher.getInstance(RSA_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, pub, oaepSpec(contextLabel))
        return cipher.doFinal(secretBytes)
    }

    fun unsealSecret(
        privateKeyDer: ByteArray,
        sealedBytes: ByteArray,
        contextLabel: ByteArray? = null,
        allowLegacyUnlabeled: Boolean = false,
    ): ByteArray {
        val priv: PrivateKey = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(privateKeyDer))
        val cipher = Cipher.getInstance(RSA_TRANSFORMATION)
        if (contextLabel != null && contextLabel.isNotEmpty()) {
            try {
                cipher.init(Cipher.DECRYPT_MODE, priv, oaepSpec(contextLabel))
                return cipher.doFinal(sealedBytes)
            } catch (t: Throwable) {
                if (!allowLegacyUnlabeled) throw t
                // Backward-compatible fallback strictly for callers that cryptographically bind
                // `uuid` via inner GCM AAD on legacy pre-label `.wrap.enc` / `.fail.enc` files.
            }
        }
        cipher.init(Cipher.DECRYPT_MODE, priv, oaepSpec(null))
        return cipher.doFinal(sealedBytes)
    }

    fun encodeBase64(bytes: ByteArray): String =
        VaultCryptoPrimitives.encodeBase64(bytes)

    fun decodeBase64(str: String): ByteArray =
        VaultCryptoPrimitives.decodeBase64(str)
}
