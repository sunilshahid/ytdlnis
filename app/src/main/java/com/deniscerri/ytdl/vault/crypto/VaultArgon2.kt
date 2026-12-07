package com.deniscerri.ytdl.vault.crypto

/**
 * JNI bridge to `libvault_argon2.so` (standalone RFC 9106 Argon2id v1.3).
 * Uses 64 MiB RAM, 3 iterations, 4 parallel lanes by default — GPU/ASIC-resistant
 * while unlocking in ~0.4–0.6s on mobile hardware.
 */
object VaultArgon2 {

    const val DEFAULT_ITERATIONS = 3
    const val DEFAULT_MEMORY_KIB = 65_536 // 64 MiB
    const val DEFAULT_PARALLELISM = 4

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var loadAttempted = false

    val isAvailable: Boolean
        get() {
            if (!loadAttempted) {
                synchronized(this) {
                    if (!loadAttempted) {
                        libraryLoaded = runCatching {
                            System.loadLibrary("vault_argon2")
                            true
                        }.getOrDefault(false)
                        loadAttempted = true
                    }
                }
            }
            return libraryLoaded
        }

    fun deriveKey(
        passwordChars: CharArray,
        salt: ByteArray,
        secret: ByteArray? = null,
        iterations: Int = DEFAULT_ITERATIONS,
        memoryKiB: Int = DEFAULT_MEMORY_KIB,
        parallelism: Int = DEFAULT_PARALLELISM,
        outputBytes: Int = VaultCryptoPrimitives.AES_KEY_BYTES,
    ): ByteArray {
        check(isAvailable) { "Native Argon2id library unavailable" }
        val pwdBytes = VaultCryptoPrimitives.charsToUtf8Bytes(passwordChars)
        return try {
            nativeArgon2id(
                password = pwdBytes,
                salt = salt,
                secret = secret,
                iterations = iterations,
                memoryKiB = memoryKiB,
                parallelism = parallelism,
                outputBytes = outputBytes,
            ) ?: throw IllegalStateException("Argon2id key derivation failed")
        } finally {
            pwdBytes.fill(0)
        }
    }

    @JvmStatic
    private external fun nativeArgon2id(
        password: ByteArray,
        salt: ByteArray,
        secret: ByteArray?,
        iterations: Int,
        memoryKiB: Int,
        parallelism: Int,
        outputBytes: Int,
    ): ByteArray?
}
