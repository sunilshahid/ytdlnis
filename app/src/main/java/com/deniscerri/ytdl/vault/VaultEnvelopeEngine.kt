package com.deniscerri.ytdl.vault

import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import java.nio.charset.StandardCharsets

/**
 * Pure Bitwarden-style envelope KDF engine (context-free for clean JVM unit testing).
 *
 * **v3 Symmetric Deniability Design:**
 * - Two structurally identical unlabeled [VaultKeySlot]s stored in randomized order.
 * - Zero stored password hashes and zero `decoyConfigured` markers in [VaultEnvelope].
 * - Password authenticity is verified directly via AES-256-GCM tag authentication of the
 *   wrapped DEK; decrypting `ingestPrivateKeyCtB64` distinguishes Primary vs Decoy sessions.
 * - Stealth PIN verifiers use slow KDF (Argon2id 16 MiB t=2 / PBKDF2 100k) and write
 *   indistinguishable chaff when disabled.
 * - Lockouts track both wall-clock and monotonic `(elapsedRealtime, bootCount)` anchors.
 */
object VaultEnvelopeEngine {

    private val PRIMARY_WRAP_AAD = "ytdlnis-vault-dek-v1".toByteArray(StandardCharsets.UTF_8)
    private val DECOY_WRAP_AAD = "ytdlnis-vault-decoy-dek-v1".toByteArray(StandardCharsets.UTF_8)
    private val SLOT_WRAP_AAD_V3 = "ytdlnis-vault-slot-v3".toByteArray(StandardCharsets.UTF_8)
    private val RECOVERY_WRAP_AAD_V1 = "ytdlnis-vault-recovery-v1".toByteArray(StandardCharsets.UTF_8)
    private val INGEST_PRIV_AAD = "ytdlnis-vault-ingest-priv-v1".toByteArray(StandardCharsets.UTF_8)

    private const val STEALTH_ARGON2_MEM_KIB = 16_384 // 16 MiB
    private const val STEALTH_ARGON2_ITER = 2
    private const val STEALTH_ARGON2_PAR = 2
    private const val STEALTH_PBKDF2_ITER = 100_000

    data class CreatedVault(
        val envelope: VaultEnvelope,
        val dek: ByteArray,
        val primarySlotIndex: Int = 0,
    )

    sealed class UnlockOutcome {
        data class Success(
            val dek: ByteArray,
            val isDecoy: Boolean,
            val updatedEnvelope: VaultEnvelope,
            val matchedSlotIndex: Int = 0,
        ) : UnlockOutcome()

        data class LockedOut(val remainingMs: Long) : UnlockOutcome()

        data class WrongPassword(
            val updatedEnvelope: VaultEnvelope,
            val autoWiped: Boolean,
            val backoffMs: Long,
            val remainingBeforeWipe: Int?
        ) : UnlockOutcome()
    }

    sealed class RecoveryOutcome {
        data class Success(
            val dek: ByteArray,
            val updatedEnvelope: VaultEnvelope,
        ) : RecoveryOutcome()

        data class LockedOut(val remainingMs: Long) : RecoveryOutcome()

        data class InvalidPhrase(
            val updatedEnvelope: VaultEnvelope,
            val autoWiped: Boolean,
            val backoffMs: Long,
            val remainingBeforeWipe: Int?,
        ) : RecoveryOutcome()
    }

    fun createNew(
        passwordChars: CharArray,
        iterations: Int = VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS,
        useArgon2id: Boolean = VaultArgon2.isAvailable,
        devicePepper: ByteArray? = null,
        keyfileBytes: ByteArray? = null,
        primarySaltOverride: ByteArray? = null,
        recoverySecretBytes: ByteArray? = null,
    ): CreatedVault {
        val dek = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val salt = primarySaltOverride?.copyOf() ?: VaultCryptoPrimitives.randomBytes(16)
        val kdfAlgo = if (useArgon2id && VaultArgon2.isAvailable) {
            VaultEnvelope.KDF_ARGON2ID
        } else {
            VaultEnvelope.KDF_PBKDF2
        }
        val combinedSecret = combineOptionalSecrets(devicePepper, keyfileBytes)
        val kek = try {
            deriveKek(
                passwordChars = passwordChars,
                salt = salt,
                kdfAlgorithm = kdfAlgo,
                pbkdf2Iterations = iterations,
                argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
                argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
                argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
                extraSecret = combinedSecret,
            )
        } finally {
            combinedSecret?.fill(0)
        }

        val wrapIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val wrappedDekCt = try {
            VaultCryptoPrimitives.encryptGcm(kek, wrapIv, dek, SLOT_WRAP_AAD_V3)
        } finally {
            kek.fill(0)
        }

        val primarySlot = VaultKeySlot(
            saltB64 = VaultCryptoPrimitives.encodeBase64(salt),
            wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(wrapIv),
            wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(wrappedDekCt),
        )
        val chaffSlot = VaultKeySlot.randomChaff()
        val primaryIdx = if ((VaultCryptoPrimitives.randomBytes(1)[0].toInt() and 1) == 0) 0 else 1
        val orderedSlots = if (primaryIdx == 0) listOf(primarySlot, chaffSlot) else listOf(chaffSlot, primarySlot)

        val kp = VaultIngestSeal.generateKeyPair()
        val privSalt = VaultCryptoPrimitives.randomBytes(16)
        val privIv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val privWrapKey = VaultCryptoPrimitives.hkdfSha256(
            ikm = dek,
            salt = privSalt,
            info = "ytdlnis-vault-ingest-key-v1"
        )
        val privCt = try {
            VaultCryptoPrimitives.encryptGcm(privWrapKey, privIv, kp.privateKeyDer, INGEST_PRIV_AAD)
        } finally {
            privWrapKey.fill(0)
            kp.privateKeyDer.fill(0)
        }

        val recoverySlot = if (recoverySecretBytes != null && recoverySecretBytes.isNotEmpty()) {
            wrapRecoverySlot(dek, recoverySecretBytes)
        } else {
            VaultKeySlot.randomChaff()
        }

        val envelope = VaultEnvelope(
            version = VaultEnvelope.CURRENT_VERSION,
            kdfAlgorithm = kdfAlgo,
            kdfIterations = iterations,
            argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
            argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
            argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
            slots = orderedSlots,
            recoverySlot = recoverySlot,
            ingestPublicKeyB64 = VaultCryptoPrimitives.encodeBase64(kp.publicKeyDer),
            ingestPrivateKeySaltB64 = VaultCryptoPrimitives.encodeBase64(privSalt),
            ingestPrivateKeyIvB64 = VaultCryptoPrimitives.encodeBase64(privIv),
            ingestPrivateKeyCtB64 = VaultCryptoPrimitives.encodeBase64(privCt),
            stealthEnabled = false,
            stealthPinVersion = VaultEnvelope.STEALTH_PIN_V2_ARGON2,
            stealthPinSaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
            stealthPinHmacB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)),
            deviceBoundEnabled = devicePepper != null,
            keyfileEnabled = keyfileBytes != null,
            screenshotProtectionEnabled = true,
        )
        return CreatedVault(envelope = envelope, dek = dek, primarySlotIndex = primaryIdx)
    }

    fun unlockWithPassword(
        envelope: VaultEnvelope,
        passwordChars: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        bootCount: Int = -1,
        devicePepper: ByteArray? = null,
        devicePepperForSalt: ((ByteArray) -> ByteArray?)? = null,
        keyfileBytes: ByteArray? = null,
    ): UnlockOutcome {
        val remLockout = envelope.remainingLockoutMs(nowMs, nowElapsedMs, bootCount)
        if (remLockout > 0L) {
            return UnlockOutcome.LockedOut(remLockout)
        }

        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.isNotEmpty()) {
            val v3Match = tryUnlockSymmetricSlots(
                envelope = envelope,
                passwordChars = passwordChars,
                devicePepper = devicePepper,
                devicePepperForSalt = devicePepperForSalt,
                keyfileBytes = keyfileBytes,
            )
            if (v3Match != null) {
                return v3Match
            }
        } else {
            val legacyMatch = tryUnlockLegacyV1V2(
                envelope = envelope,
                passwordChars = passwordChars,
                devicePepper = devicePepper,
                keyfileBytes = keyfileBytes,
            )
            if (legacyMatch != null) {
                return legacyMatch
            }
        }

        // Mismatch: exponential backoff + optional auto-wipe threshold (monotonic clock protected)
        val attempts = envelope.failedAttempts + 1
        val wipeThreshold = envelope.autoWipeThreshold
        if (wipeThreshold > 0 && attempts >= wipeThreshold) {
            return UnlockOutcome.WrongPassword(
                updatedEnvelope = envelope.copy(failedAttempts = attempts),
                autoWiped = true,
                backoffMs = 0L,
                remainingBeforeWipe = 0
            )
        }

        val backoffSec = if (attempts >= 3) {
            val shift = (attempts - 3).coerceAtMost(5)
            (1 shl shift).coerceAtMost(30)
        } else {
            0
        }
        val backoffMs = backoffSec * 1000L
        val updated = envelope.copy(
            failedAttempts = attempts,
            lockoutUntilMs = if (backoffMs > 0L) nowMs + backoffMs else 0L,
            lockoutScheduledAtMs = if (backoffMs > 0L) nowMs else 0L,
            lockoutUntilElapsedMs = if (backoffMs > 0L && nowElapsedMs >= 0L) nowElapsedMs + backoffMs else 0L,
            lockoutBootCount = if (backoffMs > 0L) bootCount else -1,
        )
        val remaining = if (wipeThreshold > 0) (wipeThreshold - attempts).coerceAtLeast(0) else null
        return UnlockOutcome.WrongPassword(
            updatedEnvelope = updated,
            autoWiped = false,
            backoffMs = backoffMs,
            remainingBeforeWipe = remaining
        )
    }

    private fun tryUnlockSymmetricSlots(
        envelope: VaultEnvelope,
        passwordChars: CharArray,
        devicePepper: ByteArray?,
        devicePepperForSalt: ((ByteArray) -> ByteArray?)?,
        keyfileBytes: ByteArray?,
    ): UnlockOutcome.Success? {
        for (idx in envelope.slots.indices) {
            val slot = envelope.slots[idx]
            val salt = runCatching { VaultCryptoPrimitives.decodeBase64(slot.saltB64) }.getOrNull() ?: continue
            val iv = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekIvB64) }.getOrNull() ?: continue
            val ct = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekCtB64) }.getOrNull() ?: continue

            val slotPepper = if (envelope.deviceBoundEnabled) {
                devicePepperForSalt?.invoke(salt) ?: devicePepper
            } else {
                null
            }
            val slotKeyfile = if (envelope.keyfileEnabled) keyfileBytes else null
            val primaryExtra = combineOptionalSecrets(slotPepper, slotKeyfile)

            // Try with primary extra secret (device pepper / 2FA keyfile) if configured,
            // then try bare password (allows decoy slot to unlock without primary 2FA keyfile/pepper).
            val candidates = if (primaryExtra != null) {
                listOf(primaryExtra, null)
            } else if (envelope.deviceBoundEnabled || envelope.keyfileEnabled) {
                // Primary extra secret missing (e.g., user omitted keyfile while entering decoy password)
                listOf(null)
            } else {
                listOf(null)
            }

            try {
                for (extra in candidates) {
                    val kek = deriveKek(
                        passwordChars = passwordChars,
                        salt = salt,
                        kdfAlgorithm = envelope.kdfAlgorithm,
                        pbkdf2Iterations = envelope.kdfIterations,
                        argon2MemoryKiB = envelope.argon2MemoryKiB,
                        argon2Iterations = envelope.argon2Iterations,
                        argon2Parallelism = envelope.argon2Parallelism,
                        extraSecret = extra,
                    )
                    val dek = try {
                        VaultCryptoPrimitives.decryptGcm(kek, iv, ct, SLOT_WRAP_AAD_V3)
                    } catch (_: Throwable) {
                        null
                    } finally {
                        kek.fill(0)
                    }
                    if (dek != null) {
                        val isPrimary = canDecryptIngestPrivateKey(envelope, dek)
                        val isDecoy = !isPrimary
                        val reset = envelope.copy(
                            failedAttempts = 0,
                            lockoutUntilMs = 0L,
                            lockoutScheduledAtMs = 0L,
                            lockoutUntilElapsedMs = 0L,
                            lockoutBootCount = -1,
                        )
                        return UnlockOutcome.Success(
                            dek = dek,
                            isDecoy = isDecoy,
                            updatedEnvelope = reset,
                            matchedSlotIndex = idx,
                        )
                    }
                }
            } finally {
                slotPepper?.let { if (it !== devicePepper) it.fill(0) }
                primaryExtra?.fill(0)
            }
        }
        return null
    }

    private fun tryUnlockLegacyV1V2(
        envelope: VaultEnvelope,
        passwordChars: CharArray,
        devicePepper: ByteArray?,
        keyfileBytes: ByteArray?,
    ): UnlockOutcome.Success? {
        val combinedSecret = combineOptionalSecrets(
            if (envelope.deviceBoundEnabled) devicePepper else null,
            if (envelope.keyfileEnabled) keyfileBytes else null,
        )
        try {
            // 1. Primary vault check
            if (envelope.vaultSaltB64.isNotBlank() && envelope.masterPasswordHashB64.isNotBlank()) {
                val primarySalt = VaultCryptoPrimitives.decodeBase64(envelope.vaultSaltB64)
                val expectedPrimaryAuth = VaultCryptoPrimitives.decodeBase64(envelope.masterPasswordHashB64)
                val (primaryAuth, primaryKek) = deriveAuthAndKek(
                    passwordChars = passwordChars,
                    salt = primarySalt,
                    kdfAlgorithm = envelope.kdfAlgorithm,
                    pbkdf2Iterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    extraSecret = combinedSecret,
                )
                val primaryMatch = VaultCryptoPrimitives.constantTimeEquals(primaryAuth, expectedPrimaryAuth)
                primaryAuth.fill(0)
                if (primaryMatch) {
                    return try {
                        val iv = VaultCryptoPrimitives.decodeBase64(envelope.wrappedDekIvB64)
                        val ct = VaultCryptoPrimitives.decodeBase64(envelope.wrappedDekCtB64)
                        val dek = VaultCryptoPrimitives.decryptGcm(primaryKek, iv, ct, PRIMARY_WRAP_AAD)
                        val reset = envelope.copy(
                            failedAttempts = 0,
                            lockoutUntilMs = 0L,
                            lockoutScheduledAtMs = 0L,
                            lockoutUntilElapsedMs = 0L,
                            lockoutBootCount = -1,
                        )
                        UnlockOutcome.Success(dek = dek, isDecoy = false, updatedEnvelope = reset, matchedSlotIndex = 0)
                    } finally {
                        primaryKek.fill(0)
                    }
                } else {
                    primaryKek.fill(0)
                }
            }

            // 2. Legacy decoy check
            if (envelope.hasLegacyDecoy()) {
                val decoySalt = VaultCryptoPrimitives.decodeBase64(envelope.decoySaltB64!!)
                val expectedDecoyAuth = VaultCryptoPrimitives.decodeBase64(envelope.decoyPasswordHashB64!!)
                val (decoyAuth, decoyKek) = deriveAuthAndKek(
                    passwordChars = passwordChars,
                    salt = decoySalt,
                    kdfAlgorithm = envelope.kdfAlgorithm,
                    pbkdf2Iterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    extraSecret = null,
                )
                val decoyMatch = VaultCryptoPrimitives.constantTimeEquals(decoyAuth, expectedDecoyAuth)
                decoyAuth.fill(0)
                if (decoyMatch) {
                    return try {
                        val iv = VaultCryptoPrimitives.decodeBase64(envelope.decoyWrappedDekIvB64!!)
                        val ct = VaultCryptoPrimitives.decodeBase64(envelope.decoyWrappedDekCtB64!!)
                        val decoyDek = VaultCryptoPrimitives.decryptGcm(decoyKek, iv, ct, DECOY_WRAP_AAD)
                        val reset = envelope.copy(
                            failedAttempts = 0,
                            lockoutUntilMs = 0L,
                            lockoutScheduledAtMs = 0L,
                            lockoutUntilElapsedMs = 0L,
                            lockoutBootCount = -1,
                        )
                        UnlockOutcome.Success(dek = decoyDek, isDecoy = true, updatedEnvelope = reset, matchedSlotIndex = 1)
                    } finally {
                        decoyKek.fill(0)
                    }
                } else {
                    decoyKek.fill(0)
                }
            }
        } finally {
            combinedSecret?.fill(0)
        }
        return null
    }

    private fun canDecryptIngestPrivateKey(envelope: VaultEnvelope, candidateDek: ByteArray): Boolean {
        val priv = runCatching { decryptIngestPrivateKey(envelope, candidateDek) }.getOrNull() ?: return false
        priv.fill(0)
        return true
    }

    /**
     * Master password / KDF / Device-Bound / 2FA-Keyfile rotation without touching video payloads.
     * Transparently upgrades legacy v1/v2 envelopes into v3 symmetric slots and preserves (or rotates)
     * the Master Recovery slot.
     */
    fun rewrapPrimaryPassword(
        envelope: VaultEnvelope,
        currentDek: ByteArray,
        newPasswordChars: CharArray,
        primarySlotIndex: Int = 0,
        newSaltOverride: ByteArray? = null,
        devicePepper: ByteArray? = null,
        keyfileBytes: ByteArray? = null,
        newRecoverySecretBytes: ByteArray? = null,
        upgradeToArgon2: Boolean = VaultArgon2.isAvailable,
    ): VaultEnvelope {
        val newSalt = newSaltOverride?.copyOf() ?: VaultCryptoPrimitives.randomBytes(16)
        val kdfAlgo = if (upgradeToArgon2 && VaultArgon2.isAvailable) {
            VaultEnvelope.KDF_ARGON2ID
        } else {
            envelope.kdfAlgorithm
        }
        val combinedSecret = combineOptionalSecrets(devicePepper, keyfileBytes)
        val newKek = try {
            deriveKek(
                passwordChars = newPasswordChars,
                salt = newSalt,
                kdfAlgorithm = kdfAlgo,
                pbkdf2Iterations = envelope.kdfIterations,
                argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
                argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
                argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
                extraSecret = combinedSecret,
            )
        } finally {
            combinedSecret?.fill(0)
        }
        return try {
            val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
            val ct = VaultCryptoPrimitives.encryptGcm(newKek, iv, currentDek, SLOT_WRAP_AAD_V3)
            val newPrimarySlot = VaultKeySlot(
                saltB64 = VaultCryptoPrimitives.encodeBase64(newSalt),
                wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct),
            )
            val safePrimaryIdx = primarySlotIndex.coerceIn(0, 1)
            val otherIdx = 1 - safePrimaryIdx
            val preservedOtherSlot = if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
                envelope.slots[otherIdx]
            } else {
                VaultKeySlot.randomChaff()
            }
            val updatedSlots = if (safePrimaryIdx == 0) {
                listOf(newPrimarySlot, preservedOtherSlot)
            } else {
                listOf(preservedOtherSlot, newPrimarySlot)
            }
            val updatedRecoverySlot = if (newRecoverySecretBytes != null && newRecoverySecretBytes.isNotEmpty()) {
                wrapRecoverySlot(currentDek, newRecoverySecretBytes)
            } else {
                envelope.recoverySlot
            }
            envelope.copy(
                version = VaultEnvelope.CURRENT_VERSION,
                kdfAlgorithm = kdfAlgo,
                argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
                argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
                argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
                slots = updatedSlots,
                recoverySlot = updatedRecoverySlot,
                vaultSaltB64 = "",
                masterPasswordHashB64 = "",
                wrappedDekIvB64 = "",
                wrappedDekCtB64 = "",
                decoyConfigured = false,
                decoySaltB64 = null,
                decoyPasswordHashB64 = null,
                decoyWrappedDekIvB64 = null,
                decoyWrappedDekCtB64 = null,
                deviceBoundEnabled = devicePepper != null,
                keyfileEnabled = keyfileBytes != null,
                failedAttempts = 0,
                lockoutUntilMs = 0L,
                lockoutScheduledAtMs = 0L,
                lockoutUntilElapsedMs = 0L,
                lockoutBootCount = -1,
            )
        } finally {
            newKek.fill(0)
        }
    }

    fun setDecoyPassword(
        envelope: VaultEnvelope,
        decoyPasswordChars: CharArray,
        primarySlotIndex: Int = 0,
    ): VaultEnvelope {
        val decoyDek = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val decoySalt = VaultCryptoPrimitives.randomBytes(16)
        val decoyKek = deriveKek(
            passwordChars = decoyPasswordChars,
            salt = decoySalt,
            kdfAlgorithm = envelope.kdfAlgorithm,
            pbkdf2Iterations = envelope.kdfIterations,
            argon2MemoryKiB = envelope.argon2MemoryKiB,
            argon2Iterations = envelope.argon2Iterations,
            argon2Parallelism = envelope.argon2Parallelism,
            extraSecret = null,
        )
        return try {
            if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
                val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                val ct = VaultCryptoPrimitives.encryptGcm(decoyKek, iv, decoyDek, SLOT_WRAP_AAD_V3)
                val decoySlot = VaultKeySlot(
                    saltB64 = VaultCryptoPrimitives.encodeBase64(decoySalt),
                    wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                    wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct),
                )
                val safePrimaryIdx = primarySlotIndex.coerceIn(0, 1)
                val updatedSlots = envelope.slots.toMutableList()
                updatedSlots[1 - safePrimaryIdx] = decoySlot
                envelope.copy(slots = updatedSlots)
            } else {
                // Legacy v1/v2 envelope still active until next password rotation
                val (decoyAuth, legacyKek) = deriveAuthAndKek(
                    passwordChars = decoyPasswordChars,
                    salt = decoySalt,
                    kdfAlgorithm = envelope.kdfAlgorithm,
                    pbkdf2Iterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    extraSecret = null,
                )
                try {
                    val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                    val ct = VaultCryptoPrimitives.encryptGcm(legacyKek, iv, decoyDek, DECOY_WRAP_AAD)
                    envelope.copy(
                        decoyConfigured = true,
                        decoySaltB64 = VaultCryptoPrimitives.encodeBase64(decoySalt),
                        decoyPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(decoyAuth),
                        decoyWrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                        decoyWrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct)
                    )
                } finally {
                    decoyAuth.fill(0)
                    legacyKek.fill(0)
                }
            }
        } finally {
            decoyDek.fill(0)
            decoyKek.fill(0)
        }
    }

    /** Replaces the secondary slot with indistinguishable random chaff bytes to preserve plausible deniability. */
    fun clearDecoyWithChaff(envelope: VaultEnvelope, primarySlotIndex: Int = 0): VaultEnvelope {
        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
            val safePrimaryIdx = primarySlotIndex.coerceIn(0, 1)
            val updatedSlots = envelope.slots.toMutableList()
            updatedSlots[1 - safePrimaryIdx] = VaultKeySlot.randomChaff()
            return envelope.copy(slots = updatedSlots)
        }
        return envelope.copy(
            decoyConfigured = false,
            decoySaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
            decoyPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)),
            decoyWrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)),
            decoyWrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES)),
        )
    }

    fun withStealthTrigger(
        envelope: VaultEnvelope,
        enabled: Boolean,
        pinChars: CharArray?
    ): VaultEnvelope {
        if (!enabled || pinChars == null || pinChars.isEmpty()) {
            // Populate indistinguishable chaff bytes even when Stealth Mode is off.
            return envelope.copy(
                stealthEnabled = false,
                stealthPinVersion = VaultEnvelope.STEALTH_PIN_V2_ARGON2,
                stealthPinSaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
                stealthPinHmacB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)),
            )
        }
        val salt = VaultCryptoPrimitives.randomBytes(16)
        val useArgon2 = VaultArgon2.isAvailable
        val verifier = if (useArgon2) {
            VaultArgon2.deriveKey(
                passwordChars = pinChars,
                salt = salt,
                secret = null,
                iterations = STEALTH_ARGON2_ITER,
                memoryKiB = STEALTH_ARGON2_MEM_KIB,
                parallelism = STEALTH_ARGON2_PAR,
            )
        } else {
            VaultCryptoPrimitives.pbkdf2HmacSha256(pinChars, salt, STEALTH_PBKDF2_ITER)
        }
        return try {
            envelope.copy(
                stealthEnabled = true,
                stealthPinVersion = if (useArgon2) {
                    VaultEnvelope.STEALTH_PIN_V2_ARGON2
                } else {
                    VaultEnvelope.STEALTH_PIN_V2_PBKDF2
                },
                stealthPinSaltB64 = VaultCryptoPrimitives.encodeBase64(salt),
                stealthPinHmacB64 = VaultCryptoPrimitives.encodeBase64(verifier)
            )
        } finally {
            verifier.fill(0)
        }
    }

    fun matchesStealthPin(envelope: VaultEnvelope, candidate: String): Boolean {
        if (!envelope.stealthEnabled || !envelope.hasStealthPin()) return false
        val trimmed = candidate.trim()
        if (trimmed.isEmpty()) return false
        val salt = VaultCryptoPrimitives.decodeBase64(envelope.stealthPinSaltB64!!)
        val expected = VaultCryptoPrimitives.decodeBase64(envelope.stealthPinHmacB64!!)
        return when (envelope.stealthPinVersion) {
            VaultEnvelope.STEALTH_PIN_V2_ARGON2 -> {
                if (!VaultArgon2.isAvailable) return false
                val chars = trimmed.toCharArray()
                val derived = try {
                    VaultArgon2.deriveKey(
                        passwordChars = chars,
                        salt = salt,
                        secret = null,
                        iterations = STEALTH_ARGON2_ITER,
                        memoryKiB = STEALTH_ARGON2_MEM_KIB,
                        parallelism = STEALTH_ARGON2_PAR,
                    )
                } finally {
                    chars.fill('\u0000')
                }
                try {
                    VaultCryptoPrimitives.constantTimeEquals(expected, derived)
                } finally {
                    derived.fill(0)
                }
            }
            VaultEnvelope.STEALTH_PIN_V2_PBKDF2 -> {
                val chars = trimmed.toCharArray()
                val derived = try {
                    VaultCryptoPrimitives.pbkdf2HmacSha256(chars, salt, STEALTH_PBKDF2_ITER)
                } finally {
                    chars.fill('\u0000')
                }
                try {
                    VaultCryptoPrimitives.constantTimeEquals(expected, derived)
                } finally {
                    derived.fill(0)
                }
            }
            else -> {
                val candBytes = trimmed.toByteArray(StandardCharsets.UTF_8)
                try {
                    val mac = VaultCryptoPrimitives.hmacSha256(salt, candBytes)
                    VaultCryptoPrimitives.constantTimeEquals(expected, mac)
                } finally {
                    candBytes.fill(0)
                }
            }
        }
    }

    fun wrapRecoverySlot(dek: ByteArray, recoverySecretBytes: ByteArray): VaultKeySlot {
        val salt = VaultCryptoPrimitives.randomBytes(16)
        val recoveryKek = VaultCryptoPrimitives.hkdfSha256(
            ikm = recoverySecretBytes,
            salt = salt,
            info = "ytdlnis-vault-recovery-kek-v1"
        )
        return try {
            val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
            val ct = VaultCryptoPrimitives.encryptGcm(recoveryKek, iv, dek, RECOVERY_WRAP_AAD_V1)
            VaultKeySlot(
                saltB64 = VaultCryptoPrimitives.encodeBase64(salt),
                wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct),
            )
        } finally {
            recoveryKek.fill(0)
        }
    }

    /**
     * Unwraps the Primary Vault DEK using the 32-byte Master Recovery secret derived from the
     * user's 12-word BIP-39 Recovery Phrase, verifying the DEK against `ingestPrivateKey`.
     * Enforces identical monotonic lockout, exponential backoff, and auto-wipe protection.
     */
    fun recoverPrimaryDekWithSecret(
        envelope: VaultEnvelope,
        recoverySecretBytes: ByteArray?,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = -1L,
        bootCount: Int = -1,
    ): RecoveryOutcome {
        val remLockout = envelope.remainingLockoutMs(nowMs, nowElapsedMs, bootCount)
        if (remLockout > 0L) {
            return RecoveryOutcome.LockedOut(remLockout)
        }

        val slot = envelope.recoverySlot
        if (slot != null && recoverySecretBytes != null && recoverySecretBytes.isNotEmpty()) {
            val salt = runCatching { VaultCryptoPrimitives.decodeBase64(slot.saltB64) }.getOrNull()
            val iv = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekIvB64) }.getOrNull()
            val ct = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekCtB64) }.getOrNull()
            if (salt != null && iv != null && ct != null && salt.isNotEmpty() && iv.isNotEmpty() && ct.isNotEmpty()) {
                val recoveryKek = VaultCryptoPrimitives.hkdfSha256(
                    ikm = recoverySecretBytes,
                    salt = salt,
                    info = "ytdlnis-vault-recovery-kek-v1"
                )
                val unwrappedDek = try {
                    runCatching {
                        VaultCryptoPrimitives.decryptGcm(recoveryKek, iv, ct, RECOVERY_WRAP_AAD_V1)
                    }.getOrNull()
                } finally {
                    recoveryKek.fill(0)
                }
                if (unwrappedDek != null) {
                    val isGenuinePrimary = runCatching {
                        val priv = decryptIngestPrivateKey(envelope, unwrappedDek)
                        priv.fill(0)
                        true
                    }.getOrDefault(false)
                    if (isGenuinePrimary) {
                        val cleanEnv = envelope.copy(
                            failedAttempts = 0,
                            lockoutUntilMs = 0L,
                            lockoutScheduledAtMs = 0L,
                            lockoutUntilElapsedMs = 0L,
                            lockoutBootCount = -1,
                            pendingResetAtMs = 0L,
                            pendingResetScheduledAtMs = 0L,
                            pendingResetUntilElapsedMs = 0L,
                            pendingResetBootCount = -1,
                        )
                        return RecoveryOutcome.Success(dek = unwrappedDek, updatedEnvelope = cleanEnv)
                    } else {
                        unwrappedDek.fill(0)
                    }
                }
            }
        }

        val attempts = envelope.failedAttempts + 1
        val wipeThreshold = envelope.autoWipeThreshold
        if (wipeThreshold > 0 && attempts >= wipeThreshold) {
            return RecoveryOutcome.InvalidPhrase(
                updatedEnvelope = envelope.copy(failedAttempts = attempts),
                autoWiped = true,
                backoffMs = 0L,
                remainingBeforeWipe = 0,
            )
        }
        val backoffSec = if (attempts >= 3) {
            val shift = (attempts - 3).coerceAtMost(5)
            (1 shl shift).coerceAtMost(30)
        } else {
            0
        }
        val backoffMs = backoffSec * 1000L
        val updated = envelope.copy(
            failedAttempts = attempts,
            lockoutUntilMs = if (backoffMs > 0L) nowMs + backoffMs else 0L,
            lockoutScheduledAtMs = if (backoffMs > 0L) nowMs else 0L,
            lockoutUntilElapsedMs = if (backoffMs > 0L && nowElapsedMs >= 0L) nowElapsedMs + backoffMs else 0L,
            lockoutBootCount = if (backoffMs > 0L) bootCount else -1,
        )
        val remaining = if (wipeThreshold > 0) (wipeThreshold - attempts).coerceAtLeast(0) else null
        return RecoveryOutcome.InvalidPhrase(
            updatedEnvelope = updated,
            autoWiped = false,
            backoffMs = backoffMs,
            remainingBeforeWipe = remaining,
        )
    }

    fun decryptIngestPrivateKey(envelope: VaultEnvelope, primaryDek: ByteArray): ByteArray {
        val privSalt = VaultCryptoPrimitives.decodeBase64(envelope.ingestPrivateKeySaltB64)
        val privIv = VaultCryptoPrimitives.decodeBase64(envelope.ingestPrivateKeyIvB64)
        val privCt = VaultCryptoPrimitives.decodeBase64(envelope.ingestPrivateKeyCtB64)
        val privWrapKey = VaultCryptoPrimitives.hkdfSha256(
            ikm = primaryDek,
            salt = privSalt,
            info = "ytdlnis-vault-ingest-key-v1"
        )
        return try {
            VaultCryptoPrimitives.decryptGcm(privWrapKey, privIv, privCt, INGEST_PRIV_AAD)
        } finally {
            privWrapKey.fill(0)
        }
    }

    private fun combineOptionalSecrets(devicePepper: ByteArray?, keyfileBytes: ByteArray?): ByteArray? {
        if (devicePepper == null && keyfileBytes == null) return null
        val pLen = devicePepper?.size ?: 0
        val kLen = keyfileBytes?.size ?: 0
        val out = ByteArray(pLen + kLen + 2)
        out[0] = if (devicePepper != null) 1 else 0
        out[1] = if (keyfileBytes != null) 1 else 0
        if (devicePepper != null) System.arraycopy(devicePepper, 0, out, 2, pLen)
        if (keyfileBytes != null) System.arraycopy(keyfileBytes, 0, out, 2 + pLen, kLen)
        return out
    }

    private fun deriveKek(
        passwordChars: CharArray,
        salt: ByteArray,
        kdfAlgorithm: String,
        pbkdf2Iterations: Int,
        argon2MemoryKiB: Int,
        argon2Iterations: Int,
        argon2Parallelism: Int,
        extraSecret: ByteArray?,
    ): ByteArray {
        val (auth, kek) = deriveAuthAndKek(
            passwordChars = passwordChars,
            salt = salt,
            kdfAlgorithm = kdfAlgorithm,
            pbkdf2Iterations = pbkdf2Iterations,
            argon2MemoryKiB = argon2MemoryKiB,
            argon2Iterations = argon2Iterations,
            argon2Parallelism = argon2Parallelism,
            extraSecret = extraSecret,
        )
        auth.fill(0)
        return kek
    }

    private fun deriveAuthAndKek(
        passwordChars: CharArray,
        salt: ByteArray,
        kdfAlgorithm: String,
        pbkdf2Iterations: Int,
        argon2MemoryKiB: Int,
        argon2Iterations: Int,
        argon2Parallelism: Int,
        extraSecret: ByteArray?,
    ): Pair<ByteArray, ByteArray> {
        val rawMaster = if (kdfAlgorithm == VaultEnvelope.KDF_ARGON2ID && VaultArgon2.isAvailable) {
            VaultArgon2.deriveKey(
                passwordChars = passwordChars,
                salt = salt,
                secret = extraSecret,
                iterations = argon2Iterations,
                memoryKiB = argon2MemoryKiB,
                parallelism = argon2Parallelism,
            )
        } else {
            val pbkdf = VaultCryptoPrimitives.pbkdf2HmacSha256(passwordChars, salt, pbkdf2Iterations)
            if (extraSecret != null) {
                try {
                    VaultCryptoPrimitives.hkdfSha256(
                        ikm = pbkdf + extraSecret,
                        salt = salt,
                        info = "ytdlnis-vault-extra-secret-v1"
                    )
                } finally {
                    pbkdf.fill(0)
                }
            } else {
                pbkdf
            }
        }
        return try {
            val authHash = VaultCryptoPrimitives.hkdfSha256(
                ikm = rawMaster,
                salt = salt,
                info = "ytdlnis-vault-auth-v1"
            )
            val kek = VaultCryptoPrimitives.hkdfSha256(
                ikm = rawMaster,
                salt = salt,
                info = "ytdlnis-vault-kek-v1"
            )
            authHash to kek
        } finally {
            rawMaster.fill(0)
        }
    }
}
