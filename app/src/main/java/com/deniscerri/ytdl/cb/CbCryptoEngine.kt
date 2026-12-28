package com.deniscerri.ytdl.cb

import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultWordlist
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * Pure JVM-testable cryptographic engine for Confidential Browser.
 *
 * - Derives domain-separated 32-byte Browser Data Keys (BDK) from a Vault DEK when linked to
 *   Private Vault so the raw Vault DEK never crosses into the `:cb` browser process.
 * - Supports Standalone Argon2id password envelopes with 12-word recovery phrases and
 *   exponential backoff lockouts.
 * - Provides versioned AES-256-GCM authenticated blob encryption and Fireproof-aware burn logic.
 */
object CbCryptoEngine {

    private const val BLOB_VERSION: Byte = 0x01
    private val BDK_PRIMARY_INFO = "ytdlnis-cb-bdk-primary-v1".toByteArray(StandardCharsets.UTF_8)
    private val BDK_DECOY_INFO = "ytdlnis-cb-bdk-decoy-v1".toByteArray(StandardCharsets.UTF_8)
    private val BDK_SALT = "ytdlnis-confidential-browser-hkdf-v1".toByteArray(StandardCharsets.UTF_8)
    private val STANDALONE_WRAP_AAD = "ytdlnis-cb-standalone-bdk-v1".toByteArray(StandardCharsets.UTF_8)
    private val STANDALONE_RECOVERY_AAD = "ytdlnis-cb-standalone-recovery-v1".toByteArray(StandardCharsets.UTF_8)

    class KdfUnavailableException(message: String) : IllegalStateException(message)

    data class CreatedStandaloneCb(
        val envelope: CbStandaloneEnvelope,
        val bdk: ByteArray,
    )

    sealed class StandaloneUnlockOutcome {
        data class Success(
            val bdk: ByteArray,
            val updatedEnvelope: CbStandaloneEnvelope,
        ) : StandaloneUnlockOutcome()

        data class LockedOut(val remainingMs: Long) : StandaloneUnlockOutcome()

        data class WrongPassword(
            val updatedEnvelope: CbStandaloneEnvelope,
            val backoffMs: Long,
        ) : StandaloneUnlockOutcome()
    }

    sealed class StandaloneRecoveryOutcome {
        data class Success(
            val bdk: ByteArray,
            val updatedEnvelope: CbStandaloneEnvelope,
        ) : StandaloneRecoveryOutcome()

        data class LockedOut(val remainingMs: Long) : StandaloneRecoveryOutcome()

        data class InvalidPhrase(
            val updatedEnvelope: CbStandaloneEnvelope,
            val backoffMs: Long,
        ) : StandaloneRecoveryOutcome()
    }

    private fun backoffMsForAttempts(attempts: Int): Long = when {
        attempts < 3 -> 0L
        attempts == 3 -> 5_000L
        attempts == 4 -> 15_000L
        attempts == 5 -> 60_000L
        attempts == 6 -> 300_000L
        attempts == 7 -> 900_000L
        else -> 3_600_000L
    }

    /** Generates a standard 12-word BIP-39 recovery phrase (128-bit entropy + 4-bit SHA-256 checksum). */
    fun generateRecoveryPhraseWords(): List<String> {
        val entropy = VaultCryptoPrimitives.randomBytes(16)
        val hash = MessageDigest.getInstance("SHA-256").digest(entropy)
        val checksumBits = (hash[0].toInt() and 0xF0) ushr 4
        val totalBits = BooleanArray(132)
        for (i in 0 until 128) {
            totalBits[i] = ((entropy[i / 8].toInt() ushr (7 - (i % 8))) and 1) == 1
        }
        for (i in 0 until 4) {
            totalBits[128 + i] = ((checksumBits ushr (3 - i)) and 1) == 1
        }
        entropy.fill(0)
        return List(12) { wordIdx ->
            var index = 0
            for (bit in 0 until 11) {
                index = (index shl 1) or if (totalBits[wordIdx * 11 + bit]) 1 else 0
            }
            VaultWordlist.WORDS_2048[index]
        }
    }

    /**
     * Derives a 32-byte Browser Data Key (BDK) from the unlocked Private Vault DEK.
     * Primary and Decoy sessions produce cryptographically independent BDKs so Decoy mode
     * can never decrypt Primary cookies, bookmarks, or settings.
     */
    fun deriveLinkedBdk(vaultDek: ByteArray, isDecoy: Boolean): ByteArray {
        require(vaultDek.size == VaultCryptoPrimitives.AES_KEY_BYTES) { "Expected 32-byte Vault DEK" }
        val info = if (isDecoy) BDK_DECOY_INFO else BDK_PRIMARY_INFO
        return VaultCryptoPrimitives.hkdfSha256(
            ikm = vaultDek,
            salt = BDK_SALT,
            info = info,
            outputBytes = VaultCryptoPrimitives.AES_KEY_BYTES,
        )
    }

    fun createStandaloneEnvelope(
        passwordChars: CharArray,
        recoveryPhraseChars: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        preferArgon2: Boolean = VaultArgon2.isAvailable,
        pbkdf2FallbackIterations: Int = VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS,
    ): CreatedStandaloneCb {
        val useArgon2 = preferArgon2 && VaultArgon2.isAvailable
        val bdk = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val salt = VaultCryptoPrimitives.randomBytes(32)
        val recSalt = VaultCryptoPrimitives.randomBytes(32)
        val wrapIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val recIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)

        val kek = deriveKek(
            secretChars = passwordChars,
            salt = salt,
            kdf = if (useArgon2) CbStandaloneEnvelope.KDF_ARGON2ID else CbStandaloneEnvelope.KDF_PBKDF2,
            iterations = if (useArgon2) VaultArgon2.DEFAULT_ITERATIONS else pbkdf2FallbackIterations,
            memoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
            parallelism = VaultArgon2.DEFAULT_PARALLELISM,
        )
        val recKek = deriveKek(
            secretChars = normalizeRecoveryChars(recoveryPhraseChars),
            salt = recSalt,
            kdf = if (useArgon2) CbStandaloneEnvelope.KDF_ARGON2ID else CbStandaloneEnvelope.KDF_PBKDF2,
            iterations = if (useArgon2) VaultArgon2.DEFAULT_ITERATIONS else pbkdf2FallbackIterations,
            memoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
            parallelism = VaultArgon2.DEFAULT_PARALLELISM,
        )

        try {
            val wrappedCt = VaultCryptoPrimitives.encryptGcm(kek, wrapIv, bdk, STANDALONE_WRAP_AAD)
            val recCt = VaultCryptoPrimitives.encryptGcm(recKek, recIv, bdk, STANDALONE_RECOVERY_AAD)
            val encoder = Base64.getEncoder()
            val envelope = CbStandaloneEnvelope(
                version = 1,
                kdf = if (useArgon2) CbStandaloneEnvelope.KDF_ARGON2ID else CbStandaloneEnvelope.KDF_PBKDF2,
                kdfIterations = if (useArgon2) VaultArgon2.DEFAULT_ITERATIONS else pbkdf2FallbackIterations,
                kdfMemoryKiB = if (useArgon2) VaultArgon2.DEFAULT_MEMORY_KIB else 0,
                kdfParallelism = if (useArgon2) VaultArgon2.DEFAULT_PARALLELISM else 0,
                saltB64 = encoder.encodeToString(salt),
                wrappedBdkIvB64 = encoder.encodeToString(wrapIv),
                wrappedBdkCtB64 = encoder.encodeToString(wrappedCt),
                recoverySaltB64 = encoder.encodeToString(recSalt),
                recoveryWrappedBdkIvB64 = encoder.encodeToString(recIv),
                recoveryWrappedBdkCtB64 = encoder.encodeToString(recCt),
                failedAttempts = 0,
                lockoutUntilMs = 0L,
                lockoutScheduledAtMs = 0L,
                lockoutUntilElapsedMs = 0L,
                lockoutBootCount = -1,
                createdAtMs = nowMs,
            )
            return CreatedStandaloneCb(envelope = envelope, bdk = bdk)
        } catch (t: Throwable) {
            bdk.fill(0)
            throw t
        } finally {
            kek.fill(0)
            recKek.fill(0)
        }
    }

    fun unlockStandalone(
        envelope: CbStandaloneEnvelope,
        passwordChars: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = 0L,
        bootCount: Int = -1,
    ): StandaloneUnlockOutcome {
        val remLock = envelope.remainingLockoutMs(nowMs, nowElapsedMs, bootCount)
        if (remLock > 0L) {
            return StandaloneUnlockOutcome.LockedOut(remLock)
        }

        val decoder = Base64.getDecoder()
        val salt = decoder.decode(envelope.saltB64)
        val iv = decoder.decode(envelope.wrappedBdkIvB64)
        val ct = decoder.decode(envelope.wrappedBdkCtB64)
        val kek = deriveKek(
            secretChars = passwordChars,
            salt = salt,
            kdf = envelope.kdf,
            iterations = envelope.kdfIterations,
            memoryKiB = envelope.kdfMemoryKiB,
            parallelism = envelope.kdfParallelism,
        )
        return try {
            val bdk = VaultCryptoPrimitives.decryptGcm(kek, iv, ct, STANDALONE_WRAP_AAD)
            val resetEnv = envelope.copy(
                failedAttempts = 0,
                lockoutUntilMs = 0L,
                lockoutScheduledAtMs = 0L,
                lockoutUntilElapsedMs = 0L,
                lockoutBootCount = -1,
            )
            StandaloneUnlockOutcome.Success(bdk = bdk, updatedEnvelope = resetEnv)
        } catch (_: Exception) {
            val attempts = envelope.failedAttempts + 1
            val backoff = backoffMsForAttempts(attempts)
            val updated = envelope.copy(
                failedAttempts = attempts,
                lockoutUntilMs = if (backoff > 0L) nowMs + backoff else 0L,
                lockoutScheduledAtMs = if (backoff > 0L) nowMs else 0L,
                lockoutUntilElapsedMs = if (backoff > 0L && nowElapsedMs > 0L) nowElapsedMs + backoff else 0L,
                lockoutBootCount = if (backoff > 0L) bootCount else -1,
            )
            StandaloneUnlockOutcome.WrongPassword(updatedEnvelope = updated, backoffMs = backoff)
        } finally {
            kek.fill(0)
        }
    }

    fun recoverStandalone(
        envelope: CbStandaloneEnvelope,
        recoveryPhraseChars: CharArray,
        newPasswordChars: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = 0L,
        bootCount: Int = -1,
    ): StandaloneRecoveryOutcome {
        val remLock = envelope.remainingLockoutMs(nowMs, nowElapsedMs, bootCount)
        if (remLock > 0L) {
            return StandaloneRecoveryOutcome.LockedOut(remLock)
        }

        val decoder = Base64.getDecoder()
        val recSalt = decoder.decode(envelope.recoverySaltB64)
        val recIv = decoder.decode(envelope.recoveryWrappedBdkIvB64)
        val recCt = decoder.decode(envelope.recoveryWrappedBdkCtB64)

        val normalizedPhrase = normalizeRecoveryChars(recoveryPhraseChars)
        val recKek = try {
            deriveKek(
                secretChars = normalizedPhrase,
                salt = recSalt,
                kdf = envelope.kdf,
                iterations = envelope.kdfIterations,
                memoryKiB = envelope.kdfMemoryKiB,
                parallelism = envelope.kdfParallelism,
            )
        } finally {
            normalizedPhrase.fill('\u0000')
        }

        val bdk = try {
            VaultCryptoPrimitives.decryptGcm(recKek, recIv, recCt, STANDALONE_RECOVERY_AAD)
        } catch (_: Exception) {
            val attempts = envelope.failedAttempts + 1
            val backoff = backoffMsForAttempts(attempts)
            val updated = envelope.copy(
                failedAttempts = attempts,
                lockoutUntilMs = if (backoff > 0L) nowMs + backoff else 0L,
                lockoutScheduledAtMs = if (backoff > 0L) nowMs else 0L,
                lockoutUntilElapsedMs = if (backoff > 0L && nowElapsedMs > 0L) nowElapsedMs + backoff else 0L,
                lockoutBootCount = if (backoff > 0L) bootCount else -1,
            )
            return StandaloneRecoveryOutcome.InvalidPhrase(updatedEnvelope = updated, backoffMs = backoff)
        } finally {
            recKek.fill(0)
        }

        val newSalt = VaultCryptoPrimitives.randomBytes(32)
        val newIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val newKek = deriveKek(
            secretChars = newPasswordChars,
            salt = newSalt,
            kdf = envelope.kdf,
            iterations = envelope.kdfIterations,
            memoryKiB = envelope.kdfMemoryKiB,
            parallelism = envelope.kdfParallelism,
        )
        return try {
            val newCt = VaultCryptoPrimitives.encryptGcm(newKek, newIv, bdk, STANDALONE_WRAP_AAD)
            val encoder = Base64.getEncoder()
            val updated = envelope.copy(
                saltB64 = encoder.encodeToString(newSalt),
                wrappedBdkIvB64 = encoder.encodeToString(newIv),
                wrappedBdkCtB64 = encoder.encodeToString(newCt),
                failedAttempts = 0,
                lockoutUntilMs = 0L,
                lockoutScheduledAtMs = 0L,
                lockoutUntilElapsedMs = 0L,
                lockoutBootCount = -1,
            )
            StandaloneRecoveryOutcome.Success(bdk = bdk, updatedEnvelope = updated)
        } catch (t: Throwable) {
            bdk.fill(0)
            throw t
        } finally {
            newKek.fill(0)
        }
    }

    /** Encrypts arbitrary UTF-8/binary payload with `[0x01][12-byte IV][AES-256-GCM ciphertext+tag]`. */
    fun encryptBlob(bdk: ByteArray, aadLabel: String, plaintext: ByteArray): ByteArray {
        require(bdk.size == VaultCryptoPrimitives.AES_KEY_BYTES) { "Expected 32-byte BDK" }
        val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val aad = aadLabel.toByteArray(StandardCharsets.UTF_8)
        val ct = VaultCryptoPrimitives.encryptGcm(bdk, iv, plaintext, aad)
        val out = ByteArray(1 + iv.size + ct.size)
        out[0] = BLOB_VERSION
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
        return out
    }

    /** Decrypts and authenticates a blob created by [encryptBlob]. Throws on wrong key or tamper. */
    fun decryptBlob(bdk: ByteArray, aadLabel: String, blob: ByteArray): ByteArray {
        require(bdk.size == VaultCryptoPrimitives.AES_KEY_BYTES) { "Expected 32-byte BDK" }
        require(blob.size > 1 + VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES) {
            "Truncated encrypted browser blob"
        }
        require(blob[0] == BLOB_VERSION) { "Unsupported browser blob version: ${blob[0]}" }
        val iv = blob.copyOfRange(1, 1 + VaultCryptoPrimitives.GCM_IV_BYTES)
        val ct = blob.copyOfRange(1 + VaultCryptoPrimitives.GCM_IV_BYTES, blob.size)
        val aad = aadLabel.toByteArray(StandardCharsets.UTF_8)
        return VaultCryptoPrimitives.decryptGcm(bdk, iv, ct, aad)
    }

    /**
     * Pure Fire-burn filter: removes every open tab and every non-Fireproof cookie.
     * Preserves Fireproof domain whitelist, cookies belonging strictly to Fireproof domains,
     * and bookmarks (either all bookmarks when [keepBookmarksOnFire] is true, or only bookmarks
     * pointing to Fireproof domains when false).
     */
    fun burnNonFireproofState(
        state: CbPersistedState,
        keepBookmarksOnFire: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): CbPersistedState {
        val allowed = state.fireproofDomains
            .map { CbDomainMatcher.normalizeDomain(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        val survivingCookies = if (allowed.isEmpty()) {
            emptyList()
        } else {
            state.cookies.filter { cookie ->
                val cookieHost = cookie.domain.ifBlank { cookie.firstPartyDomain }
                val topLevelHost = cookie.partitionTopLevelSite
                // If partitioned (dFPI), require both the cookie host and top-level site (if present) to be allowed,
                // or the top-level site to match a Fireproof domain so embedded logins on a Fireproof site survive
                // without leaking cookies set on non-Fireproof top-level sites.
                if (topLevelHost.isNotBlank()) {
                    CbDomainMatcher.isFireproof(topLevelHost, allowed)
                } else {
                    CbDomainMatcher.isFireproof(cookieHost, allowed)
                }
            }
        }

        val survivingBookmarks = if (keepBookmarksOnFire) {
            state.bookmarks
        } else {
            state.bookmarks.filter { bm ->
                CbDomainMatcher.isFireproof(bm.url, allowed)
            }
        }

        return CbPersistedState(
            schemaVersion = state.schemaVersion,
            cookies = survivingCookies,
            bookmarks = survivingBookmarks,
            fireproofDomains = allowed,
            tabs = emptyList(),
            updatedAtMs = nowMs,
        )
    }

    private fun deriveKek(
        secretChars: CharArray,
        salt: ByteArray,
        kdf: String,
        iterations: Int,
        memoryKiB: Int,
        parallelism: Int,
    ): ByteArray {
        return when (kdf) {
            CbStandaloneEnvelope.KDF_ARGON2ID -> {
                if (!VaultArgon2.isAvailable) {
                    throw KdfUnavailableException("Argon2id native library unavailable")
                }
                VaultArgon2.deriveKey(
                    passwordChars = secretChars,
                    salt = salt,
                    iterations = iterations,
                    memoryKiB = memoryKiB,
                    parallelism = parallelism,
                )
            }
            CbStandaloneEnvelope.KDF_PBKDF2 -> {
                VaultCryptoPrimitives.pbkdf2HmacSha256(
                    passwordChars = secretChars,
                    salt = salt,
                    iterations = iterations,
                )
            }
            else -> throw IllegalArgumentException("Unsupported KDF: $kdf")
        }
    }

    private fun normalizeRecoveryChars(raw: CharArray): CharArray {
        val sb = StringBuilder(raw.size)
        var prevSpace = true
        for (c in raw) {
            if (c.isWhitespace()) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
            } else {
                sb.append(c.lowercaseChar())
                prevSpace = false
            }
        }
        if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
            sb.setLength(sb.length - 1)
        }
        val out = CharArray(sb.length) { i -> sb[i] }
        for (i in 0 until sb.length) sb.setCharAt(i, '\u0000')
        return out
    }
}
