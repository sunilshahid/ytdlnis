package com.deniscerri.ytdl.vault

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import java.nio.charset.StandardCharsets
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed biometric DEK wrapping via AndroidKeyStore + `BiometricPrompt.CryptoObject`.
 *
 * Keys are generated with `setInvalidatedByBiometricEnrollment(true)` and
 * `setUnlockedDeviceRequired(true)` (StrongBox preferred with TEE fallback on API 28+) so adding
 * a new device fingerprint or face invalidates the vault's biometric unlock key and forces Master
 * Password re-verification.
 */
object VaultBiometrics {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "ytdlnis_vault_bio_v1"
    private val BIO_AAD = "ytdlnis-vault-bio-dek-v1".toByteArray(StandardCharsets.UTF_8)

    /**
     * Distinguishes definitive "no biometrics enrolled" (`false`) from enrolled (`true`) vs
     * transient hardware-busy / lockout states (`null`) so temporary sensor hiccups never
     * permanently delete a valid hardware key (VA-H17).
     */
    fun hasEnrolledBiometrics(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return null
            when (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
                BiometricManager.BIOMETRIC_SUCCESS -> true
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> false
                else -> null
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bm = context.getSystemService(BiometricManager::class.java) ?: return null
            @Suppress("DEPRECATION")
            when (bm.canAuthenticate()) {
                BiometricManager.BIOMETRIC_SUCCESS -> true
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> false
                else -> null
            }
        } else {
            runCatching {
                val fm = context.getSystemService("fingerprint") ?: return@runCatching false
                val detected = fm.javaClass.getMethod("isHardwareDetected").invoke(fm) as? Boolean ?: false
                val enrolled = fm.javaClass.getMethod("hasEnrolledFingerprints").invoke(fm) as? Boolean ?: false
                detected && enrolled
            }.getOrNull()
        }
    }

    fun isSupported(context: Context): Boolean = hasEnrolledBiometrics(context) == true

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

    fun deleteKey(@Suppress("UNUSED_PARAMETER") context: Context): Boolean =
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
            !ks.containsAlias(KEY_ALIAS)
        }.getOrDefault(false)

    private fun generateFreshKey(context: Context): SecretKey {
        deleteKey(context)
        val tryStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (tryStrongBox) {
            runCatching { return generateAesBiometricKey(useStrongBox = true) }
        }
        return generateAesBiometricKey(useStrongBox = false)
    }

    private fun generateAesBiometricKey(useStrongBox: Boolean): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
            if (useStrongBox) {
                builder.setIsStrongBoxBacked(true)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(
                0, // require biometric auth on every single use
                KeyProperties.AUTH_BIOMETRIC_STRONG
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        gen.init(builder.build())
        return gen.generateKey()
    }

    fun createEnrollCipher(context: Context = AppHolder): Cipher? = runCatching {
        val key = generateFreshKey(context)
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
    }.getOrNull()

    fun createUnlockCipher(iv: ByteArray): UnlockCipherResult {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val key = ks.getKey(KEY_ALIAS, null) as? SecretKey ?: return UnlockCipherResult.Invalidated
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            UnlockCipherResult.Ready(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            UnlockCipherResult.Invalidated
        } catch (_: UserNotAuthenticatedException) {
            // VA-H17: UserNotAuthenticatedException extends InvalidKeyException; treat as transient,
            // never permanently invalidating a valid biometric key.
            UnlockCipherResult.Error("Biometric authentication required")
        } catch (_: UnrecoverableKeyException) {
            UnlockCipherResult.Invalidated
        } catch (_: InvalidKeyException) {
            UnlockCipherResult.Invalidated
        } catch (t: Throwable) {
            // Transient KeyStoreException / binder errors must NOT permanently delete a valid key.
            val msg = t.message.orEmpty().lowercase()
            if (msg.contains("invalidat") || msg.contains("permanently")) {
                UnlockCipherResult.Invalidated
            } else {
                UnlockCipherResult.Error(t.message ?: "Biometric key temporarily unavailable")
            }
        }
    }

    /** Synchronously verifies whether the enrolled hardware biometric key is still valid. */
    fun checkEnrolledKeyStillValid(context: Context, ivB64: String?): Boolean {
        val enrolled = hasEnrolledBiometrics(context)
        if (enrolled == false) return false
        val iv = ivB64?.let { runCatching { VaultCryptoPrimitives.decodeBase64(it) }.getOrNull() }
            ?: return false
        return when (createUnlockCipher(iv)) {
            is UnlockCipherResult.Ready -> true
            is UnlockCipherResult.Invalidated -> {
                deleteKey(context)
                false
            }
            is UnlockCipherResult.Error -> true
        }
    }

    sealed class UnlockCipherResult {
        data class Ready(val cipher: Cipher) : UnlockCipherResult()
        data object Invalidated : UnlockCipherResult()
        data class Error(val message: String) : UnlockCipherResult()
    }

    /**
     * Authenticate with hardware CryptoObject to wrap a fresh biometric copy of the active DEK.
     * [dekProvider] is invoked ONLY after hardware biometric authentication succeeds and the
     * returned copy is wiped deterministically in `finally`, preventing a live DEK from remaining
     * captured across panic locks or cancelled prompts.
     */
    fun enrollBiometricDek(
        context: Context,
        title: String,
        subtitle: String,
        cancelText: String,
        dekProvider: () -> ByteArray?,
        onResult: (Result<Pair<String, String>>) -> Unit
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onResult(Result.failure(UnsupportedOperationException("Requires Android 9+")))
            return null
        }
        val cipher = createEnrollCipher(context)
        if (cipher == null) {
            onResult(Result.failure(IllegalStateException("Could not initialize hardware key")))
            return null
        }

        val cancelSignal = CancellationSignal()
        val completed = AtomicBoolean(false)
        fun deliverOnce(res: Result<Pair<String, String>>) {
            if (!completed.compareAndSet(false, true)) return
            if (res.isFailure) deleteKey(context)
            onResult(res)
        }
        val builder = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButton(cancelText, context.mainExecutor) { _, _ ->
                cancelSignal.cancel()
                deliverOnce(Result.failure(SecurityException("Canceled")))
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        }
        val prompt = builder.build()

        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            cancelSignal,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authedCipher = result.cryptoObject?.cipher
                    if (authedCipher == null) {
                        deliverOnce(Result.failure(SecurityException("Missing CryptoObject cipher")))
                        return
                    }
                    val dek = dekProvider()
                    if (dek == null || dek.size != VaultCryptoPrimitives.AES_KEY_BYTES) {
                        dek?.fill(0)
                        deliverOnce(Result.failure(SecurityException("Vault locked before biometric wrap")))
                        return
                    }
                    val wrapped = try {
                        authedCipher.updateAAD(BIO_AAD)
                        val iv = authedCipher.iv
                        val ct = authedCipher.doFinal(dek)
                        Result.success(
                            Pair(
                                VaultCryptoPrimitives.encodeBase64(iv),
                                VaultCryptoPrimitives.encodeBase64(ct)
                            )
                        )
                    } catch (t: Throwable) {
                        Result.failure(t)
                    } finally {
                        dek.fill(0)
                    }
                    deliverOnce(wrapped)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    deliverOnce(Result.failure(SecurityException(errString?.toString() ?: "Biometric error")))
                }
            }
        )
        return cancelSignal
    }

    /** Authenticate with hardware CryptoObject to unwrap the vault DEK into volatile RAM. */
    fun unlockWithBiometrics(
        context: Context,
        title: String,
        subtitle: String,
        cancelText: String,
        ivB64: String,
        ctB64: String,
        onSuccess: (ByteArray) -> Unit,
        onInvalidated: () -> Unit,
        onError: (String) -> Unit
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onError("Biometrics require Android 9+")
            return null
        }
        val iv = runCatching { VaultCryptoPrimitives.decodeBase64(ivB64) }.getOrNull()
        val ct = runCatching { VaultCryptoPrimitives.decodeBase64(ctB64) }.getOrNull()
        if (iv == null || ct == null) {
            onInvalidated()
            return null
        }

        when (val res = createUnlockCipher(iv)) {
            is UnlockCipherResult.Invalidated -> {
                deleteKey(context)
                onInvalidated()
                return null
            }
            is UnlockCipherResult.Error -> {
                onError(res.message)
                return null
            }
            is UnlockCipherResult.Ready -> {
                val cancelSignal = CancellationSignal()
                val completed = AtomicBoolean(false)
                val builder = BiometricPrompt.Builder(context)
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setNegativeButton(cancelText, context.mainExecutor) { _, _ ->
                        cancelSignal.cancel()
                        if (completed.compareAndSet(false, true)) {
                            onError("Canceled")
                        }
                    }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                }
                val prompt = builder.build()

                prompt.authenticate(
                    BiometricPrompt.CryptoObject(res.cipher),
                    cancelSignal,
                    context.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (!completed.compareAndSet(false, true)) return
                            val authedCipher = result.cryptoObject?.cipher
                            if (authedCipher == null) {
                                onError("Missing CryptoObject cipher")
                                return
                            }
                            val dek = try {
                                authedCipher.updateAAD(BIO_AAD)
                                authedCipher.doFinal(ct)
                            } catch (_: Throwable) {
                                deleteKey(context)
                                onInvalidated()
                                return
                            }
                            if (dek.size != VaultCryptoPrimitives.AES_KEY_BYTES) {
                                dek.fill(0)
                                deleteKey(context)
                                onInvalidated()
                                return
                            }
                            // Invoke caller OUTSIDE the decryption try/catch so UI exceptions never delete a valid key.
                            try {
                                onSuccess(dek)
                            } catch (t: Throwable) {
                                dek.fill(0)
                                onError(t.message ?: "Biometric unlock callback failed")
                            }
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (!completed.compareAndSet(false, true)) return
                            // VA-H17: BIOMETRIC_ERROR_HW_UNAVAILABLE is transient (sensor busy / thermal);
                            // only BIOMETRIC_ERROR_NO_BIOMETRICS permanently invalidates enrollment.
                            if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS) {
                                deleteKey(context)
                                onInvalidated()
                            } else {
                                onError(errString?.toString() ?: "Biometric authentication failed")
                            }
                        }
                    }
                )
                return cancelSignal
            }
        }
    }

    /** True when the device has a lock screen (PIN, pattern, password, or biometrics) configured. */
    fun isDeviceSecure(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isDeviceSecure
    }

    /**
     * Builds the system device-credential confirmation intent for API 24–29 (Android 7–10).
     * Returns null on API 30+ (use [authenticateDeviceOwnerApi30Plus]) or if no device lock is set.
     */
    @Suppress("DEPRECATION")
    fun createLegacyDeviceCredentialIntent(
        context: Context,
        title: String,
        description: String
    ): Intent? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return null
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        if (!km.isDeviceSecure) return null
        return runCatching { km.createConfirmDeviceCredentialIntent(title, description) }.getOrNull()
    }

    /**
     * Prompts for device owner verification (Strong Biometrics or Device PIN/Pattern/Password)
     * on Android 11+ (API 30+). Used to gate destructive outside-vault resets against unauthorized tampering.
     */
    fun authenticateDeviceOwnerApi30Plus(
        context: Context,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onFailure("Use legacy device credential intent below API 30")
            return null
        }
        val cancelSignal = CancellationSignal()
        val prompt = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()

        prompt.authenticate(
            cancelSignal,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onFailure(errString?.toString() ?: "Verification cancelled")
                }
            }
        )
        return cancelSignal
    }

    // Internal dummy context placeholder because deleteEntry doesn't actually need a Context.
    private val AppHolder: Context get() = com.deniscerri.ytdl.App.instance
}
