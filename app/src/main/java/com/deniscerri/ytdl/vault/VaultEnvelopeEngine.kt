package com.deniscerri.ytdl.vault

import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultDevicePepper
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
    private const val STEALTH_PBKDF2_ITER = VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS

    const val AUTO_WIPE_COOLDOWN_MS = 24L * 60L * 60L * 1000L

    /** Thrown when an envelope mandates Argon2id but `libvault_argon2.so` is unavailable (fail closed). */
    class KdfUnavailableException(message: String) : IllegalStateException(message)

    /**
     * Thrown when Device-Bound Mode is enabled and AndroidKeyStore hardware pepper is missing or
     * temporarily unavailable, preventing hardware hiccups from burning unlock attempts (VA-H14).
     */
    class DevicePepperUnavailableException(message: String, cause: Throwable? = null) :
        IllegalStateException(message, cause)

    private fun backoffMsForAttempts(attempts: Int): Long = when {
        attempts < 3 -> 0L
        attempts == 3 -> 5_000L
        attempts == 4 -> 15_000L
        attempts == 5 -> 60_000L
        attempts == 6 -> 300_000L
        attempts == 7 -> 900_000L
        else -> 3_600_000L // 1 hour ceiling
    }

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
            val remainingBeforeWipe: Int?,
            val pendingAutoWipeScheduled: Boolean = false,
            val pendingAutoWipeRemainingMs: Long = 0L,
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
            val pendingAutoWipeScheduled: Boolean = false,
            val pendingAutoWipeRemainingMs: Long = 0L,
        ) : RecoveryOutcome()
    }

    private data class FailurePolicyOutcome(
        val updatedEnvelope: VaultEnvelope,
        val autoWiped: Boolean,
        val backoffMs: Long,
        val remainingBeforeWipe: Int?,
        val pendingAutoWipeScheduled: Boolean,
        val pendingAutoWipeRemainingMs: Long,
    )

    /**
     * Centralized destructive failure policy (C-01):
     * - When `resetCooldownEnabled` is true, hitting `autoWipeThreshold` NEVER wipes immediately;
     *   it transitions into the distinct 24-hour `pendingAutoWipe*` state so the Primary owner
     *   can cancel it by unlocking normally or via their 12-word recovery phrase.
     * - When `resetCooldownEnabled` is false, hitting `autoWipeThreshold` triggers immediate wipe.
     * - While a `pendingAutoWipe*` countdown is already active, additional wrong attempts stay
     *   in pending-wipe + exponential backoff without accelerating destruction; once elapsed,
     *   auto-wipe executes.
     */
    private fun evaluateFailedAttemptPolicy(
        envelope: VaultEnvelope,
        nowMs: Long,
        nowElapsedMs: Long,
        bootCount: Int,
    ): FailurePolicyOutcome {
        val attempts = envelope.failedAttempts + 1
        val wipeThreshold = envelope.autoWipeThreshold

        if (envelope.hasPendingAutoWipe()) {
            val remPending = envelope.remainingAutoWipeCooldownMs(nowMs, nowElapsedMs, bootCount)
            if (remPending == 0L) {
                return FailurePolicyOutcome(
                    updatedEnvelope = envelope.copy(failedAttempts = attempts),
                    autoWiped = true,
                    backoffMs = 0L,
                    remainingBeforeWipe = 0,
                    pendingAutoWipeScheduled = false,
                    pendingAutoWipeRemainingMs = 0L,
                )
            }
            val backoffMs = backoffMsForAttempts(attempts)
            val updated = envelope.copy(
                failedAttempts = attempts,
                lockoutUntilMs = if (backoffMs > 0L) nowMs + backoffMs else 0L,
                lockoutScheduledAtMs = if (backoffMs > 0L) nowMs else 0L,
                lockoutUntilElapsedMs = if (backoffMs > 0L && nowElapsedMs >= 0L) nowElapsedMs + backoffMs else 0L,
                lockoutBootCount = if (backoffMs > 0L) bootCount else -1,
            )
            return FailurePolicyOutcome(
                updatedEnvelope = updated,
                autoWiped = false,
                backoffMs = backoffMs,
                remainingBeforeWipe = 0,
                pendingAutoWipeScheduled = true,
                pendingAutoWipeRemainingMs = remPending,
            )
        }

        if (wipeThreshold > 0 && attempts >= wipeThreshold) {
            if (!envelope.resetCooldownEnabled) {
                return FailurePolicyOutcome(
                    updatedEnvelope = envelope.copy(failedAttempts = attempts),
                    autoWiped = true,
                    backoffMs = 0L,
                    remainingBeforeWipe = 0,
                    pendingAutoWipeScheduled = false,
                    pendingAutoWipeRemainingMs = 0L,
                )
            }
            val backoffMs = backoffMsForAttempts(attempts)
            val targetMs = nowMs + AUTO_WIPE_COOLDOWN_MS
            val updated = envelope.copy(
                failedAttempts = attempts,
                lockoutUntilMs = if (backoffMs > 0L) nowMs + backoffMs else 0L,
                lockoutScheduledAtMs = if (backoffMs > 0L) nowMs else 0L,
                lockoutUntilElapsedMs = if (backoffMs > 0L && nowElapsedMs >= 0L) nowElapsedMs + backoffMs else 0L,
                lockoutBootCount = if (backoffMs > 0L) bootCount else -1,
                pendingAutoWipeAtMs = targetMs,
                pendingAutoWipeScheduledAtMs = nowMs,
                pendingAutoWipeUntilElapsedMs = if (nowElapsedMs >= 0L) nowElapsedMs + AUTO_WIPE_COOLDOWN_MS else 0L,
                pendingAutoWipeBootCount = bootCount,
            )
            return FailurePolicyOutcome(
                updatedEnvelope = updated,
                autoWiped = false,
                backoffMs = backoffMs,
                remainingBeforeWipe = 0,
                pendingAutoWipeScheduled = true,
                pendingAutoWipeRemainingMs = AUTO_WIPE_COOLDOWN_MS,
            )
        }

        val backoffMs = backoffMsForAttempts(attempts)
        val updated = envelope.copy(
            failedAttempts = attempts,
            lockoutUntilMs = if (backoffMs > 0L) nowMs + backoffMs else 0L,
            lockoutScheduledAtMs = if (backoffMs > 0L) nowMs else 0L,
            lockoutUntilElapsedMs = if (backoffMs > 0L && nowElapsedMs >= 0L) nowElapsedMs + backoffMs else 0L,
            lockoutBootCount = if (backoffMs > 0L) bootCount else -1,
        )
        val remaining = if (wipeThreshold > 0) (wipeThreshold - attempts).coerceAtLeast(0) else null
        return FailurePolicyOutcome(
            updatedEnvelope = updated,
            autoWiped = false,
            backoffMs = backoffMs,
            remainingBeforeWipe = remaining,
            pendingAutoWipeScheduled = false,
            pendingAutoWipeRemainingMs = 0L,
        )
    }

    fun createNew(
        passwordChars: CharArray,
        iterations: Int = VaultCryptoPrimitives.PBKDF2_DEFAULT_ITERATIONS,
        useArgon2id: Boolean = VaultArgon2.isAvailable,
        devicePepper: ByteArray? = null,
        keyfileBytes: ByteArray? = null,
        primarySaltOverride: ByteArray? = null,
        recoverySecretBytes: ByteArray? = null,
        autoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD,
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
            kdfAlgorithm = kdfAlgo,
            kdfIterations = iterations,
            argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
            argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
            argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
        )
        val chaffSlot = VaultKeySlot.randomChaff(
            kdfAlgorithm = kdfAlgo,
            kdfIterations = iterations,
            argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
            argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
            argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
        )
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
            autoWipeThreshold = autoWipeThreshold.coerceAtLeast(0),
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
        devicePepperResultForSalt: ((ByteArray) -> VaultDevicePepper.PepperResult)? = null,
        legacyRescuePepperForSalt: ((ByteArray) -> ByteArray?)? = null,
        keyfileBytes: ByteArray? = null,
    ): UnlockOutcome {
        if (envelope.isPendingAutoWipeElapsed(nowMs, nowElapsedMs, bootCount)) {
            return UnlockOutcome.WrongPassword(
                updatedEnvelope = envelope,
                autoWiped = true,
                backoffMs = 0L,
                remainingBeforeWipe = 0,
                pendingAutoWipeScheduled = false,
                pendingAutoWipeRemainingMs = 0L,
            )
        }
        val remLockout = envelope.remainingLockoutMs(nowMs, nowElapsedMs, bootCount)
        if (remLockout > 0L) {
            return UnlockOutcome.LockedOut(remLockout)
        }

        var pepperUnavailableCause: Throwable? = null
        var pepperUnavailable = false

        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.isNotEmpty()) {
            val v3Match = tryUnlockSymmetricSlots(
                envelope = envelope,
                passwordChars = passwordChars,
                devicePepper = devicePepper,
                devicePepperForSalt = devicePepperForSalt,
                devicePepperResultForSalt = devicePepperResultForSalt,
                legacyRescuePepperForSalt = legacyRescuePepperForSalt,
                keyfileBytes = keyfileBytes,
                onPepperUnavailable = { cause ->
                    pepperUnavailable = true
                    if (pepperUnavailableCause == null) pepperUnavailableCause = cause
                },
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
            if (envelope.deviceBoundEnabled && devicePepper == null && devicePepperResultForSalt != null) {
                pepperUnavailable = true
            }
        }

        // VA-H14: If Device-Bound hardware pepper failed/was missing and no unpeppered slot matched,
        // throw BEFORE incrementing failedAttempts or triggering Auto-Wipe.
        if (envelope.deviceBoundEnabled && pepperUnavailable) {
            throw DevicePepperUnavailableException(
                "Device-Bound hardware key is temporarily unavailable. Unlock your device screen lock and try again.",
                pepperUnavailableCause,
            )
        }

        // Mismatch: centralized backoff + auto-wipe / 24h pending auto-wipe policy (C-01)
        val policy = evaluateFailedAttemptPolicy(envelope, nowMs, nowElapsedMs, bootCount)
        return UnlockOutcome.WrongPassword(
            updatedEnvelope = policy.updatedEnvelope,
            autoWiped = policy.autoWiped,
            backoffMs = policy.backoffMs,
            remainingBeforeWipe = policy.remainingBeforeWipe,
            pendingAutoWipeScheduled = policy.pendingAutoWipeScheduled,
            pendingAutoWipeRemainingMs = policy.pendingAutoWipeRemainingMs,
        )
    }

    /**
     * Read-only slot match probe (never mutates failedAttempts/lockout) used to reject
     * Primary/Decoy password collisions during rotation or recovery (VA-H19).
     */
    fun matchesOppositeSlotReadOnly(
        envelope: VaultEnvelope,
        candidatePasswordChars: CharArray,
        expectedOtherIsDecoy: Boolean,
        devicePepper: ByteArray? = null,
        devicePepperForSalt: ((ByteArray) -> ByteArray?)? = null,
        legacyRescuePepperForSalt: ((ByteArray) -> ByteArray?)? = null,
        keyfileBytes: ByteArray? = null,
    ): Boolean {
        val match = if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.isNotEmpty()) {
            tryUnlockSymmetricSlots(
                envelope = envelope,
                passwordChars = candidatePasswordChars,
                devicePepper = devicePepper,
                devicePepperForSalt = devicePepperForSalt,
                devicePepperResultForSalt = null,
                legacyRescuePepperForSalt = legacyRescuePepperForSalt,
                keyfileBytes = keyfileBytes,
                onPepperUnavailable = {},
            )
        } else {
            tryUnlockLegacyV1V2(
                envelope = envelope,
                passwordChars = candidatePasswordChars,
                devicePepper = devicePepper,
                keyfileBytes = keyfileBytes,
            )
        } ?: return false
        return try {
            match.isDecoy == expectedOtherIsDecoy
        } finally {
            match.dek.fill(0)
        }
    }

    private fun tryUnlockSymmetricSlots(
        envelope: VaultEnvelope,
        passwordChars: CharArray,
        devicePepper: ByteArray?,
        devicePepperForSalt: ((ByteArray) -> ByteArray?)?,
        devicePepperResultForSalt: ((ByteArray) -> VaultDevicePepper.PepperResult)?,
        legacyRescuePepperForSalt: ((ByteArray) -> ByteArray?)?,
        keyfileBytes: ByteArray?,
        onPepperUnavailable: (Throwable?) -> Unit,
    ): UnlockOutcome.Success? {
        var matchedOutcome: UnlockOutcome.Success? = null

        // Evaluate EVERY slot without early exit to eliminate slot-position timing side-channels.
        for (idx in envelope.slots.indices) {
            val slot = envelope.slots[idx]
            val salt = runCatching { VaultCryptoPrimitives.decodeBase64(slot.saltB64) }.getOrNull() ?: continue
            val iv = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekIvB64) }.getOrNull() ?: continue
            val ct = runCatching { VaultCryptoPrimitives.decodeBase64(slot.wrappedDekCtB64) }.getOrNull() ?: continue

            val slotKdfAlgo = slot.kdfAlgorithm ?: envelope.kdfAlgorithm
            val slotPbkdf2Iter = slot.kdfIterations ?: envelope.kdfIterations
            val slotA2Mem = slot.argon2MemoryKiB ?: envelope.argon2MemoryKiB
            val slotA2Iter = slot.argon2Iterations ?: envelope.argon2Iterations
            val slotA2Par = slot.argon2Parallelism ?: envelope.argon2Parallelism
            val slotAad = if (slot.legacyHkdfDecoy) DECOY_WRAP_AAD else SLOT_WRAP_AAD_V3

            var slotPepper: ByteArray? = null
            if (envelope.deviceBoundEnabled && !slot.legacyHkdfDecoy) {
                if (devicePepperResultForSalt != null) {
                    when (val res = devicePepperResultForSalt(salt)) {
                        is VaultDevicePepper.PepperResult.Available -> slotPepper = res.bytes
                        is VaultDevicePepper.PepperResult.MissingKey -> onPepperUnavailable(null)
                        is VaultDevicePepper.PepperResult.TransientError -> onPepperUnavailable(res.cause)
                    }
                } else {
                    slotPepper = devicePepperForSalt?.invoke(salt) ?: devicePepper
                }
            }
            // VA-H13: When Device-Bound was previously turned off, try the retained hardware key
            // as a backward-compatible rescue candidate so pre-update peppered Decoys still open.
            val rescuePepper = if (!envelope.deviceBoundEnabled && !slot.legacyHkdfDecoy) {
                legacyRescuePepperForSalt?.invoke(salt)
            } else {
                null
            }
            val slotKeyfile = if (envelope.keyfileEnabled && !slot.legacyHkdfDecoy) keyfileBytes else null
            val primaryExtra = combineOptionalSecrets(slotPepper, slotKeyfile)
            val pepperOnlyExtra = if (slotPepper != null && slotKeyfile != null) {
                combineOptionalSecrets(slotPepper, null)
            } else {
                null
            }
            val rescueExtra = if (rescuePepper != null) combineOptionalSecrets(rescuePepper, null) else null

            val candidates = ArrayList<ByteArray?>(4)
            if (primaryExtra != null) candidates.add(primaryExtra)
            if (pepperOnlyExtra != null) candidates.add(pepperOnlyExtra)
            candidates.add(null)
            if (rescueExtra != null) candidates.add(rescueExtra)

            try {
                for (extra in candidates) {
                    val kek = deriveKek(
                        passwordChars = passwordChars,
                        salt = salt,
                        kdfAlgorithm = slotKdfAlgo,
                        pbkdf2Iterations = slotPbkdf2Iter,
                        argon2MemoryKiB = slotA2Mem,
                        argon2Iterations = slotA2Iter,
                        argon2Parallelism = slotA2Par,
                        extraSecret = extra,
                    )
                    val dek = try {
                        VaultCryptoPrimitives.decryptGcm(kek, iv, ct, slotAad)
                    } catch (_: Throwable) {
                        null
                    } finally {
                        kek.fill(0)
                    }
                    if (dek != null) {
                        val isPrimary = !slot.legacyHkdfDecoy && canDecryptIngestPrivateKey(envelope, dek)
                        val isDecoy = !isPrimary
                        if (matchedOutcome == null) {
                            val updatedEnv = if (!isDecoy) {
                                envelope.copy(
                                    failedAttempts = 0,
                                    lockoutUntilMs = 0L,
                                    lockoutScheduledAtMs = 0L,
                                    lockoutUntilElapsedMs = 0L,
                                    lockoutBootCount = -1,
                                ).clearPendingAutoWipe()
                            } else {
                                envelope
                            }
                            matchedOutcome = UnlockOutcome.Success(
                                dek = dek,
                                isDecoy = isDecoy,
                                updatedEnvelope = updatedEnv,
                                matchedSlotIndex = idx,
                            )
                        } else if (!isDecoy && matchedOutcome.isDecoy) {
                            matchedOutcome.dek.fill(0)
                            val reset = envelope.copy(
                                failedAttempts = 0,
                                lockoutUntilMs = 0L,
                                lockoutScheduledAtMs = 0L,
                                lockoutUntilElapsedMs = 0L,
                                lockoutBootCount = -1,
                            ).clearPendingAutoWipe()
                            matchedOutcome = UnlockOutcome.Success(
                                dek = dek,
                                isDecoy = false,
                                updatedEnvelope = reset,
                                matchedSlotIndex = idx,
                            )
                        } else {
                            dek.fill(0)
                        }
                    }
                }
            } finally {
                slotPepper?.let { if (it !== devicePepper) it.fill(0) }
                rescuePepper?.fill(0)
                primaryExtra?.fill(0)
                pepperOnlyExtra?.fill(0)
                rescueExtra?.fill(0)
            }
        }
        return matchedOutcome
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
                        ).clearPendingAutoWipe()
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
                        // Decoy unlock must preserve Primary security state (failedAttempts / pendingAutoWipe / pendingReset).
                        UnlockOutcome.Success(dek = decoyDek, isDecoy = true, updatedEnvelope = envelope, matchedSlotIndex = 1)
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

    internal fun canDecryptIngestPrivateKey(envelope: VaultEnvelope, candidateDek: ByteArray): Boolean {
        val priv = runCatching { decryptIngestPrivateKey(envelope, candidateDek) }.getOrNull() ?: return false
        priv.fill(0)
        return true
    }

    /**
     * Master password / KDF / Device-Bound / 2FA-Keyfile rotation without touching video payloads.
     * Transparently upgrades legacy v1/v2 envelopes into v3 symmetric slots, stamps per-slot KDF
     * parameters on the untouched secondary slot so Decoy vaults are never broken by KDF upgrades,
     * and preserves (or rotates) the Master Recovery slot.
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
                kdfAlgorithm = kdfAlgo,
                kdfIterations = envelope.kdfIterations,
                argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
                argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
                argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
            )
            val safePrimaryIdx = primarySlotIndex.coerceIn(0, 1)
            val otherIdx = 1 - safePrimaryIdx
            val preservedOtherSlot = if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
                val existingOther = envelope.slots[otherIdx]
                if (existingOther.kdfAlgorithm != null) {
                    existingOther
                } else {
                    existingOther.copy(
                        kdfAlgorithm = envelope.kdfAlgorithm,
                        kdfIterations = envelope.kdfIterations,
                        argon2MemoryKiB = envelope.argon2MemoryKiB,
                        argon2Iterations = envelope.argon2Iterations,
                        argon2Parallelism = envelope.argon2Parallelism,
                    )
                }
            } else if (envelope.hasLegacyDecoy()) {
                // VA-H15: Preserve legacy v1/v2 Decoy ciphertext verbatim with `legacyHkdfDecoy = true`
                // so upgrading Primary to v3 never silently destroys an existing Decoy vault.
                VaultKeySlot(
                    saltB64 = envelope.decoySaltB64!!,
                    wrappedDekIvB64 = envelope.decoyWrappedDekIvB64!!,
                    wrappedDekCtB64 = envelope.decoyWrappedDekCtB64!!,
                    kdfAlgorithm = envelope.kdfAlgorithm,
                    kdfIterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    legacyHkdfDecoy = true,
                )
            } else {
                VaultKeySlot.randomChaff(
                    kdfAlgorithm = kdfAlgo,
                    kdfIterations = envelope.kdfIterations,
                    argon2MemoryKiB = VaultArgon2.DEFAULT_MEMORY_KIB,
                    argon2Iterations = VaultArgon2.DEFAULT_ITERATIONS,
                    argon2Parallelism = VaultArgon2.DEFAULT_PARALLELISM,
                )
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

    /** Rewraps an active Decoy slot's DEK under a new password (eliminating the Decoy Change-Password oracle). */
    fun rewrapDecoyPassword(
        envelope: VaultEnvelope,
        currentDecoyDek: ByteArray,
        newPasswordChars: CharArray,
        decoySlotIndex: Int,
        newSaltOverride: ByteArray? = null,
        @Suppress("UNUSED_PARAMETER") devicePepper: ByteArray? = null,
    ): VaultEnvelope {
        val newSalt = newSaltOverride?.copyOf() ?: VaultCryptoPrimitives.randomBytes(16)
        val kdfAlgo = if (envelope.kdfAlgorithm == VaultEnvelope.KDF_ARGON2ID && VaultArgon2.isAvailable) {
            VaultEnvelope.KDF_ARGON2ID
        } else {
            envelope.kdfAlgorithm
        }
        // VA-H13: Decoy slots intentionally omit devicePepper so toggling Device-Bound on Primary
        // never strands the Decoy slot.
        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
            val newKek = deriveKek(
                passwordChars = newPasswordChars,
                salt = newSalt,
                kdfAlgorithm = kdfAlgo,
                pbkdf2Iterations = envelope.kdfIterations,
                argon2MemoryKiB = envelope.argon2MemoryKiB,
                argon2Iterations = envelope.argon2Iterations,
                argon2Parallelism = envelope.argon2Parallelism,
                extraSecret = null,
            )
            return try {
                val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
                val ct = VaultCryptoPrimitives.encryptGcm(newKek, iv, currentDecoyDek, SLOT_WRAP_AAD_V3)
                val newDecoySlot = VaultKeySlot(
                    saltB64 = VaultCryptoPrimitives.encodeBase64(newSalt),
                    wrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                    wrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct),
                    kdfAlgorithm = kdfAlgo,
                    kdfIterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    legacyHkdfDecoy = false,
                )
                val safeIdx = decoySlotIndex.coerceIn(0, 1)
                val updatedSlots = envelope.slots.toMutableList()
                updatedSlots[safeIdx] = newDecoySlot
                envelope.copy(slots = updatedSlots)
            } finally {
                newKek.fill(0)
            }
        }
        // VA-H15: Support rotating legacy v1/v2 Decoy passwords cleanly without silently no-oping.
        val (decoyAuth, legacyKek) = deriveAuthAndKek(
            passwordChars = newPasswordChars,
            salt = newSalt,
            kdfAlgorithm = kdfAlgo,
            pbkdf2Iterations = envelope.kdfIterations,
            argon2MemoryKiB = envelope.argon2MemoryKiB,
            argon2Iterations = envelope.argon2Iterations,
            argon2Parallelism = envelope.argon2Parallelism,
            extraSecret = null,
        )
        return try {
            val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
            val ct = VaultCryptoPrimitives.encryptGcm(legacyKek, iv, currentDecoyDek, DECOY_WRAP_AAD)
            envelope.copy(
                decoyConfigured = true,
                decoySaltB64 = VaultCryptoPrimitives.encodeBase64(newSalt),
                decoyPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(decoyAuth),
                decoyWrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(iv),
                decoyWrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(ct),
            )
        } finally {
            decoyAuth.fill(0)
            legacyKek.fill(0)
        }
    }

    fun setDecoyPassword(
        envelope: VaultEnvelope,
        decoyPasswordChars: CharArray,
        primarySlotIndex: Int = 0,
        decoySaltOverride: ByteArray? = null,
        @Suppress("UNUSED_PARAMETER") devicePepper: ByteArray? = null,
    ): VaultEnvelope {
        val decoyDek = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val decoySalt = decoySaltOverride?.copyOf() ?: VaultCryptoPrimitives.randomBytes(16)
        // VA-H13: Never pepper new Decoy slots so toggling Device-Bound never strands Decoy.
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
                    kdfAlgorithm = envelope.kdfAlgorithm,
                    kdfIterations = envelope.kdfIterations,
                    argon2MemoryKiB = envelope.argon2MemoryKiB,
                    argon2Iterations = envelope.argon2Iterations,
                    argon2Parallelism = envelope.argon2Parallelism,
                    legacyHkdfDecoy = false,
                )
                val safePrimaryIdx = primarySlotIndex.coerceIn(0, 1)
                val updatedSlots = envelope.slots.toMutableList()
                updatedSlots[1 - safePrimaryIdx] = decoySlot
                envelope.copy(slots = updatedSlots)
            } else {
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

    /** Replaces the secondary slot (opposite [primarySlotIndex]) with indistinguishable random chaff bytes. */
    fun clearDecoyWithChaff(envelope: VaultEnvelope, primarySlotIndex: Int = 0): VaultEnvelope {
        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
            return clearSpecificSlotWithChaff(envelope, 1 - primarySlotIndex.coerceIn(0, 1))
        }
        return envelope.copy(
            decoyConfigured = false,
            decoySaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
            decoyPasswordHashB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)),
            decoyWrappedDekIvB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)),
            decoyWrappedDekCtB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES)),
        )
    }

    /** Replaces the exact [slotIndexToClear] with indistinguishable random chaff bytes (used when deleting Decoy only). */
    fun clearSpecificSlotWithChaff(envelope: VaultEnvelope, slotIndexToClear: Int): VaultEnvelope {
        if (envelope.version >= VaultEnvelope.CURRENT_VERSION && envelope.slots.size >= 2) {
            val safeIdx = slotIndexToClear.coerceIn(0, 1)
            val updatedSlots = envelope.slots.toMutableList()
            updatedSlots[safeIdx] = VaultKeySlot.randomChaff(
                kdfAlgorithm = envelope.kdfAlgorithm,
                kdfIterations = envelope.kdfIterations,
                argon2MemoryKiB = envelope.argon2MemoryKiB,
                argon2Iterations = envelope.argon2Iterations,
                argon2Parallelism = envelope.argon2Parallelism,
            )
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
            // Populate indistinguishable chaff bytes even when Stealth Mode is off,
            // and reset accumulated stealth throttle counters cleanly.
            return envelope.copy(
                stealthEnabled = false,
                stealthPinVersion = VaultEnvelope.STEALTH_PIN_V2_ARGON2,
                stealthPinSaltB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(16)),
                stealthPinHmacB64 = VaultCryptoPrimitives.encodeBase64(VaultCryptoPrimitives.randomBytes(32)),
                stealthFailures = 0,
                stealthDelayStart = 0L,
                stealthDelayElapsed = 0L,
                stealthDelayBoot = -1,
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
                stealthPinHmacB64 = VaultCryptoPrimitives.encodeBase64(verifier),
                stealthFailures = 0,
                stealthDelayStart = 0L,
                stealthDelayElapsed = 0L,
                stealthDelayBoot = -1,
            )
        } finally {
            verifier.fill(0)
        }
    }

    fun matchesStealthPin(envelope: VaultEnvelope, candidate: String): Boolean {
        val trimmed = candidate.trim()
        if (trimmed.isEmpty()) return false
        val chars = trimmed.toCharArray()
        return try {
            matchesStealthPinChars(envelope, chars)
        } finally {
            chars.fill('\u0000')
        }
    }

    fun matchesStealthPinChars(envelope: VaultEnvelope, candidateChars: CharArray): Boolean {
        if (!envelope.stealthEnabled || !envelope.hasStealthPin()) return false
        if (candidateChars.isEmpty()) return false
        val salt = runCatching { VaultCryptoPrimitives.decodeBase64(envelope.stealthPinSaltB64!!) }.getOrNull() ?: return false
        val expected = runCatching { VaultCryptoPrimitives.decodeBase64(envelope.stealthPinHmacB64!!) }.getOrNull() ?: return false
        return when (envelope.stealthPinVersion) {
            VaultEnvelope.STEALTH_PIN_V2_ARGON2 -> {
                if (!VaultArgon2.isAvailable) return false
                val derived = VaultArgon2.deriveKey(
                    passwordChars = candidateChars,
                    salt = salt,
                    secret = null,
                    iterations = STEALTH_ARGON2_ITER,
                    memoryKiB = STEALTH_ARGON2_MEM_KIB,
                    parallelism = STEALTH_ARGON2_PAR,
                )
                try {
                    VaultCryptoPrimitives.constantTimeEquals(expected, derived)
                } finally {
                    derived.fill(0)
                }
            }
            VaultEnvelope.STEALTH_PIN_V2_PBKDF2 -> {
                val derived = VaultCryptoPrimitives.pbkdf2HmacSha256(candidateChars, salt, STEALTH_PBKDF2_ITER)
                try {
                    if (VaultCryptoPrimitives.constantTimeEquals(expected, derived)) {
                        true
                    } else {
                        val legacyDerived = VaultCryptoPrimitives.pbkdf2HmacSha256(candidateChars, salt, 100_000)
                        try {
                            VaultCryptoPrimitives.constantTimeEquals(expected, legacyDerived)
                        } finally {
                            legacyDerived.fill(0)
                        }
                    }
                } finally {
                    derived.fill(0)
                }
            }
            else -> {
                val candBytes = VaultCryptoPrimitives.charsToUtf8Bytes(candidateChars)
                val mac = try {
                    VaultCryptoPrimitives.hmacSha256(salt, candBytes)
                } finally {
                    candBytes.fill(0)
                }
                try {
                    VaultCryptoPrimitives.constantTimeEquals(expected, mac)
                } finally {
                    mac.fill(0)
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
        if (envelope.isPendingAutoWipeElapsed(nowMs, nowElapsedMs, bootCount)) {
            return RecoveryOutcome.InvalidPhrase(
                updatedEnvelope = envelope,
                autoWiped = true,
                backoffMs = 0L,
                remainingBeforeWipe = 0,
                pendingAutoWipeScheduled = false,
                pendingAutoWipeRemainingMs = 0L,
            )
        }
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
                        ).clearPendingReset().clearPendingAutoWipe()
                        return RecoveryOutcome.Success(dek = unwrappedDek, updatedEnvelope = cleanEnv)
                    } else {
                        unwrappedDek.fill(0)
                    }
                }
            }
        }

        val policy = evaluateFailedAttemptPolicy(envelope, nowMs, nowElapsedMs, bootCount)
        return RecoveryOutcome.InvalidPhrase(
            updatedEnvelope = policy.updatedEnvelope,
            autoWiped = policy.autoWiped,
            backoffMs = policy.backoffMs,
            remainingBeforeWipe = policy.remainingBeforeWipe,
            pendingAutoWipeScheduled = policy.pendingAutoWipeScheduled,
            pendingAutoWipeRemainingMs = policy.pendingAutoWipeRemainingMs,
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
        val rawMaster = when (kdfAlgorithm) {
            VaultEnvelope.KDF_ARGON2ID -> {
                if (!VaultArgon2.isAvailable) {
                    throw KdfUnavailableException("Native Argon2id KDF library is unavailable")
                }
                VaultArgon2.deriveKey(
                    passwordChars = passwordChars,
                    salt = salt,
                    secret = extraSecret,
                    iterations = argon2Iterations,
                    memoryKiB = argon2MemoryKiB,
                    parallelism = argon2Parallelism,
                )
            }
            VaultEnvelope.KDF_PBKDF2 -> {
                val pbkdf = VaultCryptoPrimitives.pbkdf2HmacSha256(passwordChars, salt, pbkdf2Iterations)
                if (extraSecret != null) {
                    val ikm = ByteArray(pbkdf.size + extraSecret.size)
                    try {
                        System.arraycopy(pbkdf, 0, ikm, 0, pbkdf.size)
                        System.arraycopy(extraSecret, 0, ikm, pbkdf.size, extraSecret.size)
                        VaultCryptoPrimitives.hkdfSha256(
                            ikm = ikm,
                            salt = salt,
                            info = "ytdlnis-vault-extra-secret-v1"
                        )
                    } finally {
                        pbkdf.fill(0)
                        ikm.fill(0)
                    }
                } else {
                    pbkdf
                }
            }
            else -> throw IllegalArgumentException("Unsupported Vault KDF algorithm: $kdfAlgorithm")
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
