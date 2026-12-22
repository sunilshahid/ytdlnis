package com.deniscerri.ytdl.vault.crypto

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * Hardware-backed Android Keystore (StrongBox preferred on API 28+, TEE fallback) non-exportable
 * HMAC-SHA256 pepper mixed into the Vault KDF master secret when Device-Bound Mode is enabled.
 *
 * Binds decryption cryptographically to this physical device's Secure Element so an offline
 * filesystem image copied to another machine cannot be brute-forced or decrypted.
 */
object VaultDevicePepper {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "ytdlnis_vault_hw_pepper_v1"
    private val DOMAIN_PREFIX = "ytdlnis-device-pepper-v1:".toByteArray(StandardCharsets.UTF_8)

    fun isStrongBoxSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    fun isAvailable(): Boolean = runCatching {
        KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        true
    }.getOrDefault(false)

    fun hasKey(): Boolean = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        ks.containsAlias(KEY_ALIAS)
    }.getOrDefault(false)

    fun isHardwareBacked(): Boolean = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = ks.getKey(KEY_ALIAS, null) as? SecretKey ?: return false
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
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
            !ks.containsAlias(KEY_ALIAS)
        }.getOrDefault(false)

    /**
     * Derives a 32-byte hardware-bound pepper for [salt]. Creates the non-exportable Keystore
     * key if [createIfMissing] is true. Returns `null` if unavailable or missing.
     */
    fun computePepper(
        context: Context,
        salt: ByteArray,
        createIfMissing: Boolean = false,
    ): ByteArray? = runCatching {
        val key = getOrCreateKey(context, createIfMissing) ?: return null
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        mac.update(DOMAIN_PREFIX)
        mac.update(salt)
        mac.doFinal()
    }.getOrNull()

    private fun getOrCreateKey(context: Context, createIfMissing: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        if (!createIfMissing) return null

        val tryStrongBox = isStrongBoxSupported(context)
        if (tryStrongBox) {
            runCatching { return generateHmacKey(useStrongBox = true) }
        }
        return generateHmacKey(useStrongBox = false)
    }

    private fun generateHmacKey(useStrongBox: Boolean): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setKeySize(256)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
            if (useStrongBox) {
                builder.setIsStrongBoxBacked(true)
            }
        }
        gen.init(builder.build())
        return gen.generateKey()
    }
}
