package com.deniscerri.ytdl.vault

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import androidx.documentfile.provider.DocumentFile
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.crypto.VaultArgon2
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import com.deniscerri.ytdl.vault.crypto.VaultDevicePepper
import com.deniscerri.ytdl.vault.crypto.VaultEnvelopeCodec
import com.deniscerri.ytdl.vault.crypto.VaultFileCipher
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Coordinates envelope persistence, key derivation/rotation, settings, `.wrap.enc` reconciliation,
 * item listing, renaming, deletion, and explicit SAF export.
 */
object VaultRepository {

    private const val SETTINGS_ITEM_ID = "vault_settings"
    private val SEALED_NOTICE_AAD = "ytdlnis-vault-sealed-notice-v1".toByteArray(StandardCharsets.UTF_8)
    private const val TARGET_SEALED_NOTICE_BYTES = 4_096
    const val RESET_COOLDOWN_MS = 24L * 60L * 60L * 1000L

    /** Serializes all envelope read-modify-write cycles to prevent lost updates or race corruption. */
    internal val envelopeLock = Any()

    fun currentBootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    fun getRemainingLockoutMs(context: Context, envelope: VaultEnvelope): Long =
        envelope.remainingLockoutMs(
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = currentBootCount(context),
        )

    fun getRemainingResetCooldownMs(context: Context, envelope: VaultEnvelope): Long =
        envelope.remainingResetCooldownMs(
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = currentBootCount(context),
        )

    fun getRemainingAutoWipeCooldownMs(context: Context, envelope: VaultEnvelope): Long =
        envelope.remainingAutoWipeCooldownMs(
            nowWallMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentBootCount = currentBootCount(context),
        )

    /**
     * Checks whether a scheduled 24-hour pending auto-wipe has elapsed without Primary unlock
     * cancelling it; if so, executes the wipe atomically under [envelopeLock] and returns `true`.
     */
    private fun executePendingAutoWipeIfElapsed(context: Context): Boolean =
        synchronized(envelopeLock) {
            val state = loadEnvelopeState(context)
            val env = (state as? VaultEnvelopeLoadState.Loaded)?.envelope ?: return false
            if (env.isPendingAutoWipeElapsed(
                    nowWallMs = System.currentTimeMillis(),
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    currentBootCount = currentBootCount(context),
                )
            ) {
                check(VaultStorage.wipeEntireVault(context).allClean)
                true
            } else {
                false
            }
        }

    suspend fun prepareEntry(context: Context): Boolean = withContext(Dispatchers.IO) {
        synchronized(envelopeLock) {
            val retry = VaultStorage.retryPendingCleanupIfNeeded(context)
            check(retry?.allClean != false)
            val wiped = retry != null || executePendingAutoWipeIfElapsed(context)
            if (!wiped) checkpointWipes(context)
            wiped
        }
    }

    fun getVaultDownloadTuning(context: Context): VaultDownloadTuning {
        val env = loadEnvelopeOrNull(context) ?: return VaultDownloadTuning()
        return VaultDownloadTuning(
            concurrentDownloads = env.vaultConcurrentDownloads.coerceIn(1, VaultSettings.MAX_CONCURRENT_DOWNLOADS),
            concurrentFragments = env.vaultConcurrentFragments.coerceIn(1, VaultSettings.MAX_CONCURRENT_FRAGMENTS),
        )
    }

    fun isInitialized(context: Context): Boolean =
        VaultStorage.envelopeFile(context).exists() || VaultStorage.legacyEnvelopeFile(context).exists()

    fun isScreenshotProtectionEnabled(context: Context): Boolean =
        loadEnvelopeOrNull(context)?.screenshotProtectionEnabled ?: true

    fun scheduleResetCooldown(context: Context, nowMs: Long = System.currentTimeMillis()): Long? =
        synchronized(envelopeLock) {
            if (!VaultBiometrics.isDeviceSecure(context)) return null
            val env = (loadEnvelopeState(context) as? VaultEnvelopeLoadState.Loaded)?.envelope ?: return null
            val targetMs = nowMs + RESET_COOLDOWN_MS
            val elapsedNow = SystemClock.elapsedRealtime()
            val bootCount = currentBootCount(context)
            saveEnvelope(
                context,
                env.copy(
                    pendingResetAtMs = targetMs,
                    pendingResetScheduledAtMs = nowMs,
                    pendingResetUntilElapsedMs = elapsedNow + RESET_COOLDOWN_MS,
                    pendingResetBootCount = bootCount,
                )
            )
            targetMs
        }

    fun cancelPendingReset(context: Context) {
        synchronized(envelopeLock) {
            val env = (loadEnvelopeState(context) as? VaultEnvelopeLoadState.Loaded)?.envelope ?: return
            if (env.pendingResetAtMs != 0L || env.pendingResetUntilElapsedMs != 0L) {
                saveEnvelope(context, env.clearPendingReset())
            }
        }
    }

    /**
     * Outside-vault destructive reset. Enforces device-owner screen lock (M-03), fails closed on
     * corrupted/unreadable envelopes (M-04), and enforces the 24-hour anti-sabotage reset cooldown
     * at the repository layer so UI bypasses cannot wipe the vault prematurely.
     */
    suspend fun resetAndWipeForNewVault(context: Context): VaultWipeResult = withContext(Dispatchers.IO) {
        synchronized(envelopeLock) {
            when (val state = loadEnvelopeState(context)) {
                is VaultEnvelopeLoadState.Corrupted ->
                    throw SecurityException("Vault envelope is unreadable (${state.reason}); refusing unverified reset")
                is VaultEnvelopeLoadState.Missing -> error("No verified vault to reset")
                is VaultEnvelopeLoadState.Loaded -> {
                    val env = state.envelope
                    if (!VaultBiometrics.isDeviceSecure(context)) {
                        throw SecurityException("A device screen lock is required before resetting the Private Vault")
                    }
                    if (env.resetCooldownEnabled) {
                        if (env.pendingResetAtMs <= 0L || getRemainingResetCooldownMs(context, env) > 0L) {
                            throw SecurityException("Reset cooldown has not elapsed")
                        }
                    }
                    VaultStorage.wipeEntireVault(context)
                }
            }
        }
    }

    /**
     * Authenticated in-vault delete:
     * - When unlocked in **Primary** mode: wipes the entire Vault.
     * - When unlocked in **Decoy** mode: wipes **only** the Decoy vault's items, settings slot,
     *   and key slot (replacing them with random chaff), leaving the Primary Vault untouched.
     */
    suspend fun deleteActiveVaultSession(context: Context): Boolean = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
        snap.use { session ->
            if (!session.isDecoy) {
                synchronized(envelopeLock) {
                    if (!session.isActive()) return@withContext false
                    VaultStorage.wipeEntireVault(context).allClean
                }
            } else {
                runCatching {
                    session.withActiveLease { dek ->
                        wipeDecoySessionInternal(context, dek, session.slotIndex)
                    }
                    true
                }.getOrDefault(false)
            }
        }
    }

    private fun wipeDecoySessionInternal(context: Context, decoyDek: ByteArray, decoySlotIndex: Int) {
        synchronized(envelopeLock) {
            val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
            if (itemsDir.exists()) {
                val metaFiles = itemsDir.listFiles { _, name -> name.endsWith(".meta.enc") }.orEmpty()
                for (metaFile in metaFiles) {
                    val uuid = metaFile.name.removeSuffix(".meta.enc")
                    if (!VaultStorage.isValidUuid(uuid)) continue
                    val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, decoyDek) }.getOrNull() ?: continue
                    val belongsToDecoy = try {
                        val plain = VaultSidecarCrypto.readEncryptedFile(
                            sourceFile = metaFile,
                            rootKey = itemRoot,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_META
                        )
                        plain.fill(0)
                        true
                    } catch (_: Throwable) {
                        false
                    } finally {
                        itemRoot.fill(0)
                    }
                    if (belongsToDecoy) {
                        VaultStorage.overwriteAndDelete(VaultStorage.itemKeyFile(itemsDir, uuid))
                        VaultStorage.overwriteAndDelete(VaultStorage.metaFile(itemsDir, uuid))
                        VaultStorage.overwriteAndDelete(VaultStorage.thumbFile(itemsDir, uuid))
                        VaultStorage.shredHeadAndDelete(VaultStorage.videoFile(itemsDir, uuid))
                    }
                }
                VaultStorage.normalizeTimestamp(itemsDir)
            }

            // Overwrite the Decoy settings slot with fresh random 4096-byte chaff
            val decoySettingsFile = VaultStorage.settingsSlotFile(context, decoySlotIndex, createIfMissing = false)
            if (decoySettingsFile.exists()) {
                runCatching {
                    val chaff = VaultCryptoPrimitives.randomBytes(VaultSidecarCrypto.TARGET_SETTINGS_BYTES)
                    try {
                        FileOutputStream(decoySettingsFile).use { fos ->
                            fos.write(chaff)
                            fos.flush()
                            fos.fd.sync()
                        }
                    } finally {
                        chaff.fill(0)
                    }
                    VaultStorage.normalizeTimestamp(decoySettingsFile)
                }
            }

            // Replace ONLY the Decoy key slot in the envelope with random chaff (Primary slot untouched)
            val env = loadEnvelopeOrNull(context)
            if (env != null) {
                val cleared = VaultEnvelopeEngine.clearSpecificSlotWithChaff(env, decoySlotIndex)
                saveEnvelope(context, cleared)
            }
            VaultSessionManager.lockAndZeroize()
        }
    }

    /**
     * Loads the Vault envelope with explicit error classification (M-04) so security-critical paths
     * can distinguish a truly uninitialized Vault ([VaultEnvelopeLoadState.Missing]) from a damaged
     * or temporarily undecryptable envelope ([VaultEnvelopeLoadState.Corrupted]).
     */
    fun loadEnvelopeState(context: Context): VaultEnvelopeLoadState {
        if (VaultStorage.hasPendingCleanup(context)) return VaultEnvelopeLoadState.Corrupted("cleanup_pending")
        val opaqueFile = VaultStorage.envelopeFile(context)
        if (opaqueFile.exists()) {
            val decoded = runCatching {
                VaultEnvelopeCodec.decodeOpaque(context, opaqueFile.readBytes())
            }
            decoded.getOrNull()?.let { return VaultEnvelopeLoadState.Loaded(it) }
            val err = decoded.exceptionOrNull()
            return VaultEnvelopeLoadState.Corrupted(
                err?.message?.takeIf { it.isNotBlank() } ?: err?.javaClass?.simpleName ?: "decode_failed"
            )
        }
        // Seamless one-time migration from legacy plaintext vault_envelope.json -> opaque vault_envelope.bin
        val legacyFile = VaultStorage.legacyEnvelopeFile(context)
        if (!legacyFile.exists()) return VaultEnvelopeLoadState.Missing
        val legacyRes = runCatching {
            VaultEnvelope.fromJsonString(legacyFile.readText(StandardCharsets.UTF_8))
        }
        val legacy = legacyRes.getOrNull() ?: return VaultEnvelopeLoadState.Corrupted(
            legacyRes.exceptionOrNull()?.javaClass?.simpleName ?: "legacy_parse_failed"
        )
        val hardened = if (!legacy.decoyConfigured && legacy.decoySaltB64.isNullOrBlank()) {
            VaultEnvelopeEngine.clearDecoyWithChaff(legacy)
        } else {
            legacy
        }
        runCatching {
            saveEnvelope(context, hardened)
            VaultStorage.overwriteAndDelete(legacyFile)
        }
        return VaultEnvelopeLoadState.Loaded(hardened)
    }

    fun loadEnvelopeOrNull(context: Context): VaultEnvelope? =
        (loadEnvelopeState(context) as? VaultEnvelopeLoadState.Loaded)?.envelope

    fun isStealthEnabled(context: Context): Boolean =
        loadEnvelopeOrNull(context)?.stealthEnabled == true

    fun checkpointWipes(context: Context) {
        synchronized(envelopeLock) {
            if (VaultStorage.hasPendingCleanup(context)) return
            val env = loadEnvelopeOrNull(context) ?: return
            val next = env.checkpointWipes(System.currentTimeMillis(), SystemClock.elapsedRealtime(), currentBootCount(context))
            if (next != env) saveEnvelope(context, next)
        }
    }

    fun matchesStealthTrigger(context: Context, query: String): Boolean = synchronized(envelopeLock) {
        val env = loadEnvelopeOrNull(context) ?: return false
        if (!env.stealthEnabled || !env.hasStealthPin() || query.isBlank()) return false
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = currentBootCount(context)
        val delay = if (env.stealthFailures < 5) 0L else (2000L shl (env.stealthFailures - 5).coerceAtMost(6)).coerceAtMost(120000L)
        if (delay > 0 && VaultEnvelope.computeMonotonicRemainingMs(
                env.stealthDelayStart + delay, env.stealthDelayStart, env.stealthDelayElapsed + delay,
                env.stealthDelayBoot, wall, elapsed, boot) > 0) return false
        val chars = query.trim().toCharArray()
        try {
            val matched = VaultEnvelopeEngine.matchesStealthPinChars(env, chars)
            val next = if (matched && env.stealthPinVersion == VaultEnvelope.STEALTH_PIN_V1_HMAC)
                VaultEnvelopeEngine.withStealthTrigger(env, enabled = true, pinChars = chars) else env
            saveEnvelope(context, next.copy(
                stealthFailures = if (matched) 0 else (env.stealthFailures + 1).coerceAtMost(11),
                stealthDelayStart = if (matched) 0 else wall,
                stealthDelayElapsed = if (matched) 0 else elapsed,
                stealthDelayBoot = if (matched) -1 else boot
            ))
            matched
        } catch (_: Exception) {
            false
        } finally {
            chars.fill('\u0000')
        }
    }

    private fun saveEnvelope(context: Context, envelope: VaultEnvelope) {
        synchronized(envelopeLock) {
            val file = VaultStorage.envelopeFile(context, createIfMissing = true)
            file.parentFile?.let { VaultStorage.ensureNoMedia(it) }
            check(!VaultStorage.hasPendingCleanup(context))
            val opaqueBytes = VaultEnvelopeCodec.encodeOpaque(context, envelope)
            val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmp).use { fos ->
                    fos.write(opaqueBytes)
                    fos.flush()
                    fos.fd.sync()
                }
                // Atomic POSIX rename replaces `file` without a destructive delete-before-rename window.
                if (!tmp.renameTo(file)) {
                    throw IOException("Failed to atomically persist vault envelope")
                }
                VaultStorage.normalizeTimestamp(file)
                file.parentFile?.let { VaultStorage.normalizeTimestamp(it) }
            } catch (t: Throwable) {
                VaultStorage.overwriteAndDelete(tmp)
                throw t
            } finally {
                opaqueBytes.fill(0)
            }
        }
    }

    suspend fun createVault(
        context: Context,
        passwordChars: CharArray,
        enableDeviceBound: Boolean = false,
        keyfileBytes: ByteArray? = null,
        recoverySecretBytes: ByteArray? = null,
        autoWipeThreshold: Int = VaultSettings.DEFAULT_AUTO_WIPE_THRESHOLD,
        authGeneration: Long = VaultSessionManager.generation(),
    ): VaultEnvelope = withContext(Dispatchers.IO) {
        if (!VaultPasswordPolicy.accepts(passwordChars)) {
            passwordChars.fill('\u0000')
            keyfileBytes?.fill(0)
            recoverySecretBytes?.fill(0)
            throw IllegalArgumentException("New password does not meet vault requirements")
        }
        synchronized(envelopeLock) {
            check(authGeneration == VaultSessionManager.generation())
            VaultStorage.beginGeneration(context)
            val preSalt = VaultCryptoPrimitives.randomBytes(16)
            val devicePepper = if (enableDeviceBound) {
                if (!VaultDevicePepper.isAvailable()) {
                    passwordChars.fill('\u0000')
                    keyfileBytes?.fill(0)
                    recoverySecretBytes?.fill(0)
                    throw IllegalStateException("Android Keystore unavailable for Device-Bound Mode")
                }
                VaultDevicePepper.computePepper(context, preSalt, createIfMissing = true)
                    ?: run {
                        passwordChars.fill('\u0000')
                        keyfileBytes?.fill(0)
                        recoverySecretBytes?.fill(0)
                        throw IllegalStateException("Failed to derive Device-Bound hardware pepper")
                    }
            } else null

            val safeAutoWipe = autoWipeThreshold.coerceAtLeast(0)
            val created = VaultEnvelopeEngine.createNew(
                passwordChars = passwordChars,
                useArgon2id = VaultArgon2.isAvailable,
                devicePepper = devicePepper,
                keyfileBytes = keyfileBytes,
                primarySaltOverride = preSalt,
                recoverySecretBytes = recoverySecretBytes,
                autoWipeThreshold = safeAutoWipe,
            )
            val dek = created.dek
            try {
                saveEnvelope(context, created.envelope)
                VaultStorage.itemsDir(context)
                VaultStorage.ensureBothSettingsSlotsExist(context)
                VaultStorage.seedChaffItemsIfNeeded(context)
                saveSettingsForSlot(
                    context = context,
                    settings = VaultSettings(
                        autoWipeThreshold = safeAutoWipe,
                        deviceBoundEnabled = created.envelope.deviceBoundEnabled,
                        keyfileEnabled = created.envelope.keyfileEnabled,
                        screenshotProtectionEnabled = true,
                    ),
                    dek = dek,
                    slotIndex = created.primarySlotIndex,
                )
                bindPrimarySlot(context, dek, created.primarySlotIndex)
                VaultSessionManager.unlockWithKey(dek, authGeneration, decoy = false, slotIndex = created.primarySlotIndex)
                created.envelope
            } finally {
                dek.fill(0)
                devicePepper?.fill(0)
                keyfileBytes?.fill(0)
                recoverySecretBytes?.fill(0)
                passwordChars.fill('\u0000')
            }
        }

    }

    sealed class PhraseRecoveryResult {
        data object Success : PhraseRecoveryResult()
        data class LockedOut(val remainingMs: Long) : PhraseRecoveryResult()
        data class InvalidPhrase(
            val remainingBeforeWipe: Int?,
            val backoffMs: Long,
            val autoWiped: Boolean,
            val pendingAutoWipeScheduled: Boolean = false,
            val pendingAutoWipeRemainingMs: Long = 0L,
        ) : PhraseRecoveryResult()
        data object PasswordTooShort : PhraseRecoveryResult()
    }

    /**
     * Recovers a locked Vault via its 12-word BIP-39 Recovery Phrase and atomically sets a new
     * Master Password without touching any encrypted video containers or decoy slots.
     */
    suspend fun recoverWithPhraseAndSetPassword(
        context: Context,
        recoveryPhraseChars: CharArray,
        newPasswordChars: CharArray,
        authGeneration: Long = VaultSessionManager.generation(),
    ): PhraseRecoveryResult = withContext(Dispatchers.IO) {
        try {
            if (!VaultPasswordPolicy.accepts(newPasswordChars)) {
                return@withContext PhraseRecoveryResult.PasswordTooShort
            }
            val env = loadEnvelopeOrNull(context)
                ?: return@withContext PhraseRecoveryResult.InvalidPhrase(null, 0L, false)

            // Reject syntactically invalid BIP-39 phrases (wrong word count, unknown word, bad
            // checksum) BEFORE burning an Auto-Wipe attempt so typos or 1-char probes cannot
            // fast-trigger destructive auto-wipe without Device Owner Auth.
            val parsed = VaultKeyfile.recoverMasterKeyFromPhraseChars(recoveryPhraseChars)
                ?: return@withContext PhraseRecoveryResult.InvalidPhrase(
                    remainingBeforeWipe = if (env.autoWipeThreshold > 0) {
                        (env.autoWipeThreshold - env.failedAttempts).coerceAtLeast(0)
                    } else null,
                    backoffMs = 0L,
                    autoWiped = false,
                )
            try {
                synchronized(envelopeLock) {
                    val freshEnv = loadEnvelopeOrNull(context)
                        ?: return@withContext PhraseRecoveryResult.InvalidPhrase(null, 0L, false)
                    val outcome = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                        envelope = freshEnv,
                        recoverySecretBytes = parsed.recoverySecretBytes,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = currentBootCount(context),
                    )
                    when (outcome) {
                        is VaultEnvelopeEngine.RecoveryOutcome.LockedOut ->
                            PhraseRecoveryResult.LockedOut(outcome.remainingMs)

                        is VaultEnvelopeEngine.RecoveryOutcome.InvalidPhrase -> {
                            if (outcome.autoWiped) {
                                check(VaultStorage.wipeEntireVault(context).allClean)
                            } else {
                                saveEnvelope(context, outcome.updatedEnvelope)
                            }
                            PhraseRecoveryResult.InvalidPhrase(
                                remainingBeforeWipe = outcome.remainingBeforeWipe,
                                backoffMs = outcome.backoffMs,
                                autoWiped = outcome.autoWiped,
                                pendingAutoWipeScheduled = outcome.pendingAutoWipeScheduled,
                                pendingAutoWipeRemainingMs = outcome.pendingAutoWipeRemainingMs,
                            )
                        }

                        is VaultEnvelopeEngine.RecoveryOutcome.Success -> {
                            val dek = outcome.dek
                            val primarySlot = detectSettingsSlotForDek(context, dek) ?: run {
                                dek.fill(0)
                                throw SecurityException("Unable to verify primary slot")
                            }
                            val newSalt = VaultCryptoPrimitives.randomBytes(16)
                            val newPepper = if (freshEnv.deviceBoundEnabled) {
                                VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
                                    ?: throw IllegalStateException("Device-Bound hardware key unavailable during recovery")
                            } else null
                            try {
                                var updated = VaultEnvelopeEngine.rewrapPrimaryPassword(
                                    envelope = outcome.updatedEnvelope,
                                    currentDek = dek,
                                    newPasswordChars = newPasswordChars,
                                    primarySlotIndex = primarySlot,
                                    newSaltOverride = newSalt,
                                    devicePepper = newPepper,
                                    keyfileBytes = if (freshEnv.keyfileEnabled) parsed.keyfileBytes else null,
                                    upgradeToArgon2 = VaultArgon2.isAvailable,
                                )
                                if (updated.keyfileEnabled && updated.biometricEnabled) {
                                    VaultBiometrics.deleteKey(context)
                                    updated = updated.copy(
                                        biometricEnabled = false,
                                        biometricInvalidated = false,
                                        biometricWrappedDekIvB64 = null,
                                        biometricWrappedDekCtB64 = null,
                                    )
                                }
                                check(authGeneration == VaultSessionManager.generation())
                                saveEnvelope(context, updated)
                                VaultStorage.migrateLegacyDecoyDirIfPresent(context)
                                VaultStorage.ensureBothSettingsSlotsExist(context)
                                reconcilePendingSealedItems(context, updated, dek)
                                VaultSessionManager.unlockWithKey(dek, authGeneration, decoy = false, slotIndex = primarySlot)
                                PhraseRecoveryResult.Success
                            } finally {
                                dek.fill(0)
                                newPepper?.fill(0)
                            }
                        }
                    }
                }
            } finally {
                parsed.wipe()
            }
        } finally {
            recoveryPhraseChars.fill('\u0000')
            newPasswordChars.fill('\u0000')
        }
    }

    suspend fun unlockWithPassword(
        context: Context,
        passwordChars: CharArray,
        keyfileBytes: ByteArray? = null,
        authGeneration: Long = VaultSessionManager.generation(),
    ): VaultEnvelopeEngine.UnlockOutcome = withContext(Dispatchers.IO) {
        try {
            synchronized(envelopeLock) {
                val envelope = loadEnvelopeOrNull(context)
                    ?: throw IllegalStateException("Vault is not initialized")
                val legacyPepper = if (envelope.deviceBoundEnabled && envelope.vaultSaltB64.isNotBlank()) {
                    val primarySalt = VaultCryptoPrimitives.decodeBase64(envelope.vaultSaltB64)
                    VaultDevicePepper.computePepper(context, primarySalt, createIfMissing = false)
                } else null
                try {
                    val outcome = VaultEnvelopeEngine.unlockWithPassword(
                        envelope = envelope,
                        passwordChars = passwordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = currentBootCount(context),
                        devicePepper = legacyPepper,
                        devicePepperForSalt = { slotSalt ->
                            if (envelope.deviceBoundEnabled) {
                                VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false)
                            } else null
                        },
                        keyfileBytes = keyfileBytes,
                    )
                    when (outcome) {
                        is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                            try {
                                val baseEnv = if (!outcome.isDecoy && outcome.updatedEnvelope.biometricInvalidated) {
                                    outcome.updatedEnvelope.copy(biometricInvalidated = false)
                                } else {
                                    outcome.updatedEnvelope
                                }
                                val cleanEnvelope = if (!outcome.isDecoy) {
                                    baseEnv.clearPendingReset().clearPendingAutoWipe()
                                } else {
                                    baseEnv
                                }
                                if (!outcome.isDecoy) {
                                    check(authGeneration == VaultSessionManager.generation())
                                    bindPrimarySlot(context, outcome.dek, outcome.matchedSlotIndex)
                                    saveEnvelope(context, cleanEnvelope)
                                }
                                VaultStorage.migrateLegacyDecoyDirIfPresent(context)
                                VaultStorage.ensureBothSettingsSlotsExist(context)
                                if (!outcome.isDecoy) {
                                    reconcilePendingSealedItems(context, cleanEnvelope, outcome.dek)
                                }
                                VaultSessionManager.unlockWithKey(
                                    expectedGeneration = authGeneration,
                                    dek = outcome.dek,
                                    decoy = outcome.isDecoy,
                                    slotIndex = outcome.matchedSlotIndex,
                                )
                                outcome
                            } catch (t: Throwable) {
                                outcome.dek.fill(0)
                                throw t
                            }
                        }
                        is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                            if (outcome.autoWiped) {
                                check(VaultStorage.wipeEntireVault(context).allClean)
                            } else {
                                saveEnvelope(context, outcome.updatedEnvelope)
                            }
                            outcome
                        }
                        is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> outcome
                    }
                } finally {
                    legacyPepper?.fill(0)
                }
            }
        } finally {
            keyfileBytes?.fill(0)
            passwordChars.fill('\u0000')
        }
    }

    fun clearBiometricEnrollment(context: Context, dueToChange: Boolean = false) {
        synchronized(envelopeLock) {
            VaultBiometrics.deleteKey(context)
            val env = loadEnvelopeOrNull(context) ?: return
            saveEnvelope(
                context,
                env.copy(
                    biometricEnabled = false,
                    biometricInvalidated = dueToChange,
                    biometricWrappedDekIvB64 = null,
                    biometricWrappedDekCtB64 = null
                )
            )
        }
        VaultSessionManager.snapshotOrNull()?.use { snap ->
            if (!snap.isDecoy) {
                runCatching {
                    snap.withActiveLease { dek ->
                        val settings = loadSettingsSync(context, dek).copy(biometricsEnabled = false)
                        saveSettingsForSlot(context, settings, dek, snap.slotIndex)
                    }
                }
            }
        }
    }

    fun finishBiometricEnrollment(context: Context, ivB64: String, ctB64: String) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) return
            runCatching {
                synchronized(envelopeLock) {
                    if (!session.isActive()) return
                    val env = loadEnvelopeOrNull(context) ?: return
                    session.withActiveLease { dek ->
                        saveEnvelope(
                            context,
                            env.copy(
                                biometricEnabled = true,
                                biometricInvalidated = false,
                                biometricWrappedDekIvB64 = ivB64,
                                biometricWrappedDekCtB64 = ctB64
                            )
                        )
                        val settings = loadSettingsSync(context, dek).copy(biometricsEnabled = true)
                        saveSettingsForSlot(context, settings, dek, session.slotIndex)
                    }
                }
            }
        }
    }

    suspend fun finishBiometricUnlock(context: Context, dek: ByteArray, authGeneration: Long): Boolean = withContext(Dispatchers.IO) {
        try {
            if (dek.size != VaultCryptoPrimitives.AES_KEY_BYTES) return@withContext false
            synchronized(envelopeLock) {
                val env = loadEnvelopeOrNull(context) ?: return@withContext false
                if (executePendingAutoWipeIfElapsed(context)) return@withContext false
                // V-08 defense-in-depth: never permit biometric bypass when 2FA keyfile is active or locked out.
                if (env.keyfileEnabled || getRemainingLockoutMs(context, env) > 0L) {
                    return@withContext false
                }
                if (!VaultEnvelopeEngine.canDecryptIngestPrivateKey(env, dek)) {
                    return@withContext false
                }
                val resolvedSlot = detectSettingsSlotForDek(context, dek) ?: return@withContext false
                val resetEnv = env.copy(
                    failedAttempts = 0,
                    lockoutUntilMs = 0L,
                    lockoutScheduledAtMs = 0L,
                    lockoutUntilElapsedMs = 0L,
                    lockoutBootCount = -1,
                ).clearPendingReset().clearPendingAutoWipe()
                check(authGeneration == VaultSessionManager.generation())
                saveEnvelope(context, resetEnv)
                VaultStorage.migrateLegacyDecoyDirIfPresent(context)
                VaultStorage.ensureBothSettingsSlotsExist(context)
                reconcilePendingSealedItems(context, resetEnv, dek)
                VaultSessionManager.unlockWithKey(dek, authGeneration, decoy = false, slotIndex = resolvedSlot)
                true
            }
        } finally {
            dek.fill(0)
        }
    }

    suspend fun changeMasterPassword(
        context: Context,
        currentPasswordChars: CharArray,
        newPasswordChars: CharArray,
        currentKeyfileBytes: ByteArray? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull()
        try {
            if (snap == null) return@withContext false
            snap.use { session ->
                if (!VaultPasswordPolicy.accepts(newPasswordChars)) return@withContext false
                synchronized(envelopeLock) {
                    val env = loadEnvelopeOrNull(context) ?: return@withContext false
                    val legacyPepper = if (env.deviceBoundEnabled && env.vaultSaltB64.isNotBlank()) {
                        val primarySalt = VaultCryptoPrimitives.decodeBase64(env.vaultSaltB64)
                        VaultDevicePepper.computePepper(context, primarySalt, createIfMissing = false)
                    } else null
                    try {
                        val verify = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env,
                            passwordChars = currentPasswordChars,
                            nowMs = System.currentTimeMillis(),
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            bootCount = currentBootCount(context),
                            devicePepper = legacyPepper,
                            devicePepperForSalt = { slotSalt ->
                                if (env.deviceBoundEnabled) {
                                    VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false)
                                } else null
                            },
                            keyfileBytes = currentKeyfileBytes,
                        )
                        when (verify) {
                            is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> return@withContext false
                            is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                                if (!session.isDecoy) {
                                    if (verify.autoWiped) {
                                        check(VaultStorage.wipeEntireVault(context).allClean)
                                    } else {
                                        saveEnvelope(context, verify.updatedEnvelope)
                                        if (verify.pendingAutoWipeScheduled) VaultSessionManager.lockAndZeroize()
                                    }
                                }
                                return@withContext false
                            }
                            is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                                val dek = verify.dek
                                val matchedSlot = verify.matchedSlotIndex
                                try {
                                    // Require matched session type to match active session (Decoy rotates Decoy, Primary rotates Primary).
                                    if (verify.isDecoy != session.isDecoy) {
                                        return@withContext false
                                    }
                                    val newSalt = VaultCryptoPrimitives.randomBytes(16)
                                    val newPepper = if (env.deviceBoundEnabled) {
                                        VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
                                            ?: return@withContext false // Fail closed: never silently strip Device-Bound mode!
                                    } else null
                                    try {
                                        val updated = if (session.isDecoy) {
                                            VaultEnvelopeEngine.rewrapDecoyPassword(
                                                envelope = env,
                                                currentDecoyDek = dek,
                                                newPasswordChars = newPasswordChars,
                                                decoySlotIndex = matchedSlot,
                                                newSaltOverride = newSalt,
                                                devicePepper = newPepper,
                                            )
                                        } else {
                                            VaultEnvelopeEngine.rewrapPrimaryPassword(
                                                envelope = env,
                                                currentDek = dek,
                                                newPasswordChars = newPasswordChars,
                                                primarySlotIndex = matchedSlot,
                                                newSaltOverride = newSalt,
                                                devicePepper = newPepper,
                                                keyfileBytes = currentKeyfileBytes,
                                                upgradeToArgon2 = VaultArgon2.isAvailable,
                                            )
                                        }
                                        check(session.isActive())
                                        saveEnvelope(context, updated)
                                        true
                                    } finally {
                                        newPepper?.fill(0)
                                    }
                                } finally {
                                    dek.fill(0)
                                }
                            }
                        }
                    } finally {
                        legacyPepper?.fill(0)
                    }
                }
            }
        } finally {
            currentKeyfileBytes?.fill(0)
            currentPasswordChars.fill('\u0000')
            newPasswordChars.fill('\u0000')
        }
    }

    /**
     * Rewraps the Vault DEK with updated Device-Bound Keystore pepper and/or optional 2FA Keyfile.
     * Automatically clears Biometric Quick Unlock when 2FA Keyfile is enabled (V-08).
     */
    suspend fun updateKeyProtection(
        context: Context,
        currentPasswordChars: CharArray,
        currentKeyfileBytes: ByteArray? = null,
        enableDeviceBound: Boolean,
        newKeyfileBytes: ByteArray? = null,
        newRecoverySecretBytes: ByteArray? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull()
        try {
            if (snap == null) return@withContext false
            snap.use { session ->
                if (session.isDecoy) return@withContext false
                synchronized(envelopeLock) {
                    val env = loadEnvelopeOrNull(context) ?: return@withContext false
                    val oldLegacyPepper = if (env.deviceBoundEnabled && env.vaultSaltB64.isNotBlank()) {
                        val oldSalt = VaultCryptoPrimitives.decodeBase64(env.vaultSaltB64)
                        VaultDevicePepper.computePepper(context, oldSalt, createIfMissing = false)
                    } else null
                    try {
                        val verify = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env,
                            passwordChars = currentPasswordChars,
                            nowMs = System.currentTimeMillis(),
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            bootCount = currentBootCount(context),
                            devicePepper = oldLegacyPepper,
                            devicePepperForSalt = { slotSalt ->
                                if (env.deviceBoundEnabled) {
                                    VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false)
                                } else null
                            },
                            keyfileBytes = currentKeyfileBytes,
                        )
                        when (verify) {
                            is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> return@withContext false
                            is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                                if (verify.autoWiped) {
                                    check(VaultStorage.wipeEntireVault(context).allClean)
                                } else {
                                    saveEnvelope(context, verify.updatedEnvelope)
                                    if (verify.pendingAutoWipeScheduled) VaultSessionManager.lockAndZeroize()
                                }
                                return@withContext false
                            }
                            is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                                val dek = verify.dek
                                val primarySlot = verify.matchedSlotIndex
                                try {
                                    if (verify.isDecoy) return@withContext false
                                    val newSalt = VaultCryptoPrimitives.randomBytes(16)
                                    val newPepper = if (enableDeviceBound) {
                                        if (!VaultDevicePepper.isAvailable()) return@withContext false
                                        VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
                                            ?: return@withContext false // Fail closed: never silently drop Device-Bound!
                                    } else null
                                    try {
                                        var updated = VaultEnvelopeEngine.rewrapPrimaryPassword(
                                            envelope = env,
                                            currentDek = dek,
                                            newPasswordChars = currentPasswordChars,
                                            primarySlotIndex = primarySlot,
                                            newSaltOverride = newSalt,
                                            devicePepper = newPepper,
                                            keyfileBytes = newKeyfileBytes,
                                            newRecoverySecretBytes = newRecoverySecretBytes,
                                            upgradeToArgon2 = VaultArgon2.isAvailable,
                                        )
                                        if (updated.keyfileEnabled && updated.biometricEnabled) {
                                            VaultBiometrics.deleteKey(context)
                                            updated = updated.copy(
                                                biometricEnabled = false,
                                                biometricInvalidated = false,
                                                biometricWrappedDekIvB64 = null,
                                                biometricWrappedDekCtB64 = null,
                                            )
                                        }
                                        check(session.isActive())
                                        saveEnvelope(context, updated)
                                        val curSettings = loadSettingsSync(context, dek, decoy = false)
                                        saveSettingsForSlot(
                                            context = context,
                                            settings = curSettings.copy(
                                                deviceBoundEnabled = updated.deviceBoundEnabled,
                                                keyfileEnabled = updated.keyfileEnabled,
                                                biometricsEnabled = updated.biometricEnabled,
                                            ),
                                            dek = dek,
                                            slotIndex = primarySlot,
                                        )
                                        true
                                    } finally {
                                        newPepper?.fill(0)
                                    }
                                } finally {
                                    dek.fill(0)
                                }
                            }
                        }
                    } finally {
                        oldLegacyPepper?.fill(0)
                    }
                }
            }
        } finally {
            currentKeyfileBytes?.fill(0)
            newKeyfileBytes?.fill(0)
            newRecoverySecretBytes?.fill(0)
            currentPasswordChars.fill('\u0000')
        }
    }

    /**
     * Sets (or rotates) the Decoy Vault password. Returns `false` if locked, in decoy mode, or if
     * the chosen decoy password matches the active primary password (preventing lockout collisions).
     */
    suspend fun setDecoyPassword(context: Context, decoyPasswordChars: CharArray, current: CharArray?, keyfile: ByteArray?, master: CharArray?): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (!VaultPasswordPolicy.accepts(decoyPasswordChars)) return@withContext false
                val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
                snap.use { session ->
                    if (session.isDecoy || !session.isActive()) return@withContext false
                    synchronized(envelopeLock) {
                        val env = loadEnvelopeOrNull(context) ?: return@withContext false
                        val primarySlot = session.slotIndex
                        if (env.slots.size != 2 || (env.keyfileEnabled && keyfile == null)) return@withContext false
                        val cur = session.withActiveLease { dek ->
                            val loaded = loadSettingsSync(context, dek)
                            if (loaded.decoyConfigured != (current != null)) return@withContext false
                            // Missing settings must not turn a rotation into a destructive replacement.
                            val settings = VaultSidecarCrypto.readEncryptedFile(
                                VaultStorage.settingsSlotFile(context, primarySlot), dek,
                                SETTINGS_ITEM_ID, VaultSidecarCrypto.PURPOSE_SETTINGS
                            )
                            settings.fill(0)
                            loaded
                        }
                        fun verify(chars: CharArray) = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env, passwordChars = chars, nowMs = System.currentTimeMillis(),
                            nowElapsedMs = SystemClock.elapsedRealtime(), bootCount = currentBootCount(context),
                            devicePepperForSalt = { salt ->
                                if (env.deviceBoundEnabled) requireNotNull(VaultDevicePepper.computePepper(context, salt))
                                else null
                            }, keyfileBytes = keyfile
                        )
                        if (env.keyfileEnabled) {
                            val proof = verify(master ?: return@withContext false) as? VaultEnvelopeEngine.UnlockOutcome.Success
                                ?: return@withContext false
                            try {
                                val matchedPrimary = session.withActiveLease { dek ->
                                    !proof.isDecoy && proof.dek.contentEquals(dek)
                                }
                                if (!matchedPrimary) return@withContext false
                            } finally { proof.dek.fill(0) }
                        }
                        when (val match = verify(decoyPasswordChars)) {
                            is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                                match.dek.fill(0)
                                return@withContext false
                            }
                            is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> return@withContext false
                            is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> Unit
                        }
                        val decoySalt = VaultCryptoPrimitives.randomBytes(16)
                        val decoyPepper = if (env.deviceBoundEnabled) {
                            VaultDevicePepper.computePepper(context, decoySalt) ?: return@withContext false
                        } else null
                        try {
                            val updated = if (current == null) {
                                VaultEnvelopeEngine.setDecoyPassword(env, decoyPasswordChars, primarySlot, decoySalt, decoyPepper)
                            } else {
                                val old = verify(current) as? VaultEnvelopeEngine.UnlockOutcome.Success
                                    ?: return@withContext false
                                try {
                                    if (!old.isDecoy || old.matchedSlotIndex != 1 - primarySlot) return@withContext false
                                    VaultEnvelopeEngine.rewrapDecoyPassword(env, old.dek, decoyPasswordChars,
                                        old.matchedSlotIndex, decoySalt, decoyPepper)
                                } finally { old.dek.fill(0) }
                            }
                            session.withActiveLease { dek ->
                                if (current == null) saveSettingsForSlot(context, cur.copy(decoyConfigured = true), dek, primarySlot)
                                check(session.isActive())
                                saveEnvelope(context, updated)
                            }
                            true
                        } finally {
                            decoyPepper?.fill(0)
                        }
                    }
                }
            } catch (_: Exception) {
                false
            } finally {
                keyfile?.fill(0)
                master?.fill('\u0000')
                current?.fill('\u0000')
                decoyPasswordChars.fill('\u0000')
            }
        }

    fun clearDecoyPassword(context: Context) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) return
            val primarySlot = session.slotIndex
            runCatching {
                synchronized(envelopeLock) {
                    if (!session.isActive()) return
                    val env = loadEnvelopeOrNull(context) ?: return
                    session.withActiveLease { dek ->
                        saveEnvelope(context, VaultEnvelopeEngine.clearDecoyWithChaff(env, primarySlotIndex = primarySlot))
                        val cur = loadSettingsSync(context, dek, decoy = false)
                        saveSettingsForSlot(context, cur.copy(decoyConfigured = false), dek, primarySlot)
                    }
                }
            }.onFailure { return }
            val decoySlotFile = VaultStorage.settingsSlotFile(context, 1 - primarySlot, createIfMissing = true)
            runCatching {
                val chaff = VaultCryptoPrimitives.randomBytes(VaultSidecarCrypto.TARGET_SETTINGS_BYTES)
                try {
                    FileOutputStream(decoySlotFile).use { fos ->
                        fos.write(chaff)
                        fos.flush()
                        fos.fd.sync()
                    }
                } finally {
                    chaff.fill(0)
                }
                VaultStorage.normalizeTimestamp(decoySlotFile)
            }
            runCatching {
                val legacyDir = VaultStorage.legacyDecoyItemsDir(context)
                if (legacyDir.exists()) {
                    legacyDir.listFiles()?.forEach { VaultStorage.overwriteAndDelete(it) }
                    legacyDir.delete()
                }
            }
            runCatching { VaultStorage.overwriteAndDelete(VaultStorage.legacySettingsFile(context, decoy = true)) }
        }
    }

    fun loadSettings(context: Context): VaultSettings {
        val snap = VaultSessionManager.snapshotOrNull() ?: return VaultSettings()
        return snap.use { session ->
            runCatching {
                session.withActiveLease { dek ->
                    loadSettingsSync(context, dek, decoy = session.isDecoy)
                }
            }.getOrDefault(VaultSettings())
        }
    }

    /** Atomically updates Vault player/UI preferences inside encrypted `VaultSettings` (`cfg_*.bin`). */
    fun updateEncryptedPlaybackPrefs(context: Context, transform: (VaultSettings) -> VaultSettings) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            runCatching {
                session.withActiveLease { dek ->
                    val current = loadSettingsSync(context, dek, decoy = session.isDecoy)
                    saveSettingsForSlot(context, transform(current), dek, session.slotIndex)
                }
            }
        }
    }

    private fun bindPrimarySlot(context: Context, dek: ByteArray, slot: Int) {
        require(slot in 0..1)
        VaultSidecarCrypto.writeEncryptedFile(
            File(VaultStorage.vaultDir(context), "cfg_index.bin"), dek, SETTINGS_ITEM_ID,
            "primary-slot-v1", byteArrayOf(slot.toByte()), 256
        )
    }

    private fun detectSettingsSlotForDek(context: Context, dek: ByteArray): Int? {
        val binding = File(VaultStorage.vaultDir(context), "cfg_index.bin")
        if (binding.exists()) return runCatching {
            val bytes = VaultSidecarCrypto.readEncryptedFile(binding, dek, SETTINGS_ITEM_ID, "primary-slot-v1")
            try { bytes.single().toInt().takeIf { it in 0..1 } } finally { bytes.fill(0) }
        }.getOrNull()
        // Before migration accept exactly one authenticated settings slot.
        val matches = mutableListOf<Int>()
        for (slot in 0..1) {
            val file = VaultStorage.settingsSlotFile(context, slot)
            if (!file.exists()) continue
            val ok = runCatching {
                val plain = VaultSidecarCrypto.readEncryptedFile(
                    sourceFile = file,
                    rootKey = dek,
                    itemId = SETTINGS_ITEM_ID,
                    purpose = VaultSidecarCrypto.PURPOSE_SETTINGS
                )
                plain.fill(0)
                true
            }.getOrDefault(false)
            if (ok) matches.add(slot)
        }
        return matches.singleOrNull()?.also { bindPrimarySlot(context, dek, it) }
    }

    private fun loadSettingsSync(context: Context, dek: ByteArray, decoy: Boolean = false): VaultSettings {
        // 1. Try current opaque 4096-byte settings slots (cfg_0.bin, cfg_1.bin)
        for (slot in 0..1) {
            val file = VaultStorage.settingsSlotFile(context, slot)
            if (!file.exists()) continue
            val parsed = runCatching {
                val plain = VaultSidecarCrypto.readEncryptedFile(
                    sourceFile = file,
                    rootKey = dek,
                    itemId = SETTINGS_ITEM_ID,
                    purpose = VaultSidecarCrypto.PURPOSE_SETTINGS
                )
                try {
                    VaultSettings.fromJsonString(String(plain, StandardCharsets.UTF_8))
                } finally {
                    plain.fill(0)
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // 2. Seamless one-time migration from legacy vault_settings.enc / decoy_settings.enc
        val legacyFile = VaultStorage.legacySettingsFile(context, decoy = decoy)
        if (legacyFile.exists()) {
            val parsed = runCatching {
                val plain = VaultSidecarCrypto.readEncryptedFile(
                    sourceFile = legacyFile,
                    rootKey = dek,
                    itemId = SETTINGS_ITEM_ID,
                    purpose = VaultSidecarCrypto.PURPOSE_SETTINGS
                )
                try {
                    VaultSettings.fromJsonString(String(plain, StandardCharsets.UTF_8))
                } finally {
                    plain.fill(0)
                }
            }.getOrNull()
            if (parsed != null) {
                val targetSlot = VaultSessionManager.activeSlotIndex.coerceIn(0, 1)
                val env = loadEnvelopeOrNull(context)
                val migrated = if (!decoy && env != null && env.hasLegacyDecoy()) {
                    parsed.copy(decoyConfigured = true)
                } else parsed
                runCatching {
                    VaultStorage.ensureBothSettingsSlotsExist(context)
                    saveSettingsForSlot(context, migrated, dek, targetSlot)
                    VaultStorage.overwriteAndDelete(legacyFile)
                }
                return migrated
            }
        }
        return VaultSettings()
    }

    fun updateSettings(
        context: Context,
        newSettings: VaultSettings,
        newStealthPinChars: CharArray? = null
    ) {
        try {
            val snap = VaultSessionManager.snapshotOrNull()
                ?: throw SecurityException("Private Vault is locked")
            snap.use { session ->
                if (!session.isActive()) throw SecurityException("Private Vault is locked")
                if (session.isDecoy) {
                    // In decoy mode, save realistic decoy settings locally without touching the real envelope!
                    session.withActiveLease { dek ->
                        saveSettingsForSlot(context, newSettings, dek, session.slotIndex)
                    }
                    return
                }
                // Compute stealth KDF before committing under envelopeLock, then re-verify the
                // active session lease right before every disk publication (M-01).
                synchronized(envelopeLock) {
                    if (!session.isActive()) throw SecurityException("Private Vault is locked")
                    val env = loadEnvelopeOrNull(context) ?: return
                    var updated = env.copy(
                        autoWipeThreshold = newSettings.autoWipeThreshold,
                        passwordManagerEnabled = newSettings.passwordManagerEnabled,
                        resetCooldownEnabled = newSettings.resetCooldownEnabled,
                        screenshotProtectionEnabled = newSettings.screenshotProtectionEnabled,
                        vaultConcurrentDownloads = newSettings.concurrentDownloads.coerceIn(1, VaultSettings.MAX_CONCURRENT_DOWNLOADS),
                        vaultConcurrentFragments = newSettings.concurrentFragments.coerceIn(1, VaultSettings.MAX_CONCURRENT_FRAGMENTS),
                    )
                    if (!newSettings.stealthMode) {
                        updated = VaultEnvelopeEngine.withStealthTrigger(updated, enabled = false, pinChars = null)
                    } else if (newStealthPinChars != null && newStealthPinChars.isNotEmpty()) {
                        updated = VaultEnvelopeEngine.withStealthTrigger(updated, enabled = true, pinChars = newStealthPinChars)
                    }
                    session.withActiveLease { dek ->
                        saveSettingsForSlot(context, newSettings, dek, session.slotIndex)
                        if (!session.isActive()) throw SecurityException("Private Vault is locked")
                        saveEnvelope(context, updated)
                    }
                }
            }
        } finally {
            newStealthPinChars?.fill('\u0000')
        }
    }

    fun updateViewSettings(context: Context, newSettings: VaultSettings) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            runCatching {
                session.withActiveLease { dek ->
                    saveSettingsForSlot(context, newSettings, dek, session.slotIndex)
                }
            }
        }
    }

    private fun saveSettingsForSlot(
        context: Context,
        settings: VaultSettings,
        dek: ByteArray,
        slotIndex: Int,
    ) {
        VaultStorage.ensureBothSettingsSlotsExist(context)
        val bytes = settings.toJsonString().toByteArray(StandardCharsets.UTF_8)
        try {
            VaultSidecarCrypto.writeEncryptedFile(
                targetFile = VaultStorage.settingsSlotFile(context, slotIndex, createIfMissing = true),
                rootKey = dek,
                itemId = SETTINGS_ITEM_ID,
                purpose = VaultSidecarCrypto.PURPOSE_SETTINGS,
                plaintext = bytes,
                targetFileSizeBytes = VaultSidecarCrypto.TARGET_SETTINGS_BYTES,
            )
        } finally {
            bytes.fill(0)
        }
    }

    /**
     * Converts any Flow A items sealed with the public key while the vault was locked
     * (`{uuid}.wrap.enc`) into `{uuid}.itemkey.enc` wrapped under `vaultDEK`. Runs in < 5ms per item
     * without touching the multi-gigabyte video payload.
     */
    fun reconcilePendingSealedItems(context: Context, envelope: VaultEnvelope, primaryDek: ByteArray) {
        val itemsDir = VaultStorage.itemsDir(context, decoy = false)
        val wrapFiles = itemsDir.listFiles { _, name -> name.endsWith(".wrap.enc") } ?: return
        if (wrapFiles.isEmpty()) return

        val privateKeyDer = runCatching {
            VaultEnvelopeEngine.decryptIngestPrivateKey(envelope, primaryDek)
        }.getOrNull() ?: return

        try {
            for (wrapFile in wrapFiles) {
                val uuid = wrapFile.name.removeSuffix(".wrap.enc")
                if (VaultStorage.isIngestActive(uuid)) continue
                runCatching {
                    val sealedBytes = wrapFile.readBytes()
                    val itemSeed = VaultIngestSeal.unsealSecret(
                        privateKeyDer = privateKeyDer,
                        sealedBytes = sealedBytes,
                        contextLabel = VaultIngestSeal.contextLabel("wrap", uuid),
                    )
                    try {
                        VaultSidecarCrypto.writeEncryptedFile(
                            targetFile = VaultStorage.itemKeyFile(itemsDir, uuid),
                            rootKey = primaryDek,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_ITEM_KEY,
                            plaintext = itemSeed
                        )
                        VaultStorage.overwriteAndDelete(wrapFile)
                    } finally {
                        itemSeed.fill(0)
                    }
                }
            }
        } finally {
            privateKeyDer.fill(0)
        }
    }

    /** If the real vault is currently unlocked in memory, unwraps any Flow A `.wrap.enc` items now. */
    fun reconcilePendingIfUnlocked(context: Context) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) return
            val env = loadEnvelopeOrNull(context) ?: return
            runCatching {
                session.withActiveLease { dek ->
                    reconcilePendingSealedItems(context, env, dek)
                }
            }
        }
    }

    /**
     * Resolves the root key for a specific item: returns a copy of `itemSeed` from `{uuid}.itemkey.enc`
     * if present (for items downloaded while locked), otherwise a copy of `vaultKey`.
     */
    fun resolveItemRootKey(itemsDir: File, uuid: String, vaultKey: ByteArray): ByteArray {
        val keyFile = VaultStorage.itemKeyFile(itemsDir, uuid)
        if (!keyFile.exists()) return vaultKey.copyOf()
        return VaultSidecarCrypto.readEncryptedFile(
            sourceFile = keyFile,
            rootKey = vaultKey,
            itemId = uuid,
            purpose = VaultSidecarCrypto.PURPOSE_ITEM_KEY
        )
    }

    /**
     * Loads gallery items by decrypting ONLY `.meta.enc` (~1 KB) and `.thumb.enc` (~50 KB).
     * Never opens or decrypts `{uuid}.video.enc`.
     */
    suspend fun listItems(context: Context): List<VaultUiItem> = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext emptyList()
        fun abandonAndRecycle(accumulated: MutableList<VaultUiItem>, extra: android.graphics.Bitmap? = null): List<VaultUiItem> {
            runCatching { if (extra != null && !extra.isRecycled) extra.recycle() }
            for (entry in accumulated) {
                runCatching { entry.thumbnail?.takeIf { !it.isRecycled }?.recycle() }
            }
            accumulated.clear()
            return emptyList()
        }
        snap.use { session ->
            val decoy = session.isDecoy
            val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
            if (!decoy) {
                loadEnvelopeOrNull(context)?.let { env ->
                    runCatching {
                        session.withActiveLease { dek ->
                            reconcilePendingSealedItems(context, env, dek)
                        }
                    }
                }
            }
            val metaFiles = itemsDir.listFiles { _, name -> name.endsWith(".meta.enc") }
                ?: return@withContext emptyList()

            val items = mutableListOf<VaultUiItem>()
            for (metaFile in metaFiles) {
                if (!session.isActive()) return@withContext abandonAndRecycle(items)
                val uuid = metaFile.name.removeSuffix(".meta.enc")
                if (!VaultStorage.isValidUuid(uuid)) continue
                if (!VaultStorage.videoFile(itemsDir, uuid).exists()) continue
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull() ?: continue
                try {
                    val metaBytes = VaultSidecarCrypto.readEncryptedFile(
                        sourceFile = metaFile,
                        rootKey = itemRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META
                    )
                    val meta = try {
                        VaultItemMeta.fromJsonString(String(metaBytes, StandardCharsets.UTF_8))
                    } finally {
                        metaBytes.fill(0)
                    }

                    val thumbFile = VaultStorage.thumbFile(itemsDir, uuid)
                    val bitmap = if (thumbFile.exists()) {
                        runCatching {
                            val thumbBytes = VaultSidecarCrypto.readEncryptedFile(
                                sourceFile = thumbFile,
                                rootKey = itemRoot,
                                itemId = uuid,
                                purpose = VaultSidecarCrypto.PURPOSE_THUMB
                            )
                            try {
                                BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.size)?.takeIf { decoded ->
                                    VaultSessionManager.registerBitmap(decoded, session.generation)
                                }
                            } finally {
                                thumbBytes.fill(0)
                            }
                        }.getOrNull()
                    } else {
                        null
                    }
                    val preview = bitmap ?: runCatching {
                        if (!session.isActive()) return@runCatching null
                        fun openSource() = com.deniscerri.ytdl.vault.playback.VaultMediaDataSource.openOrNull(itemsDir, uuid) {
                            runCatching { session.withActiveLease { it.copyOf() } }.getOrNull()
                        }
                        val frame = runCatching {
                            openSource()?.use {
                                com.deniscerri.ytdl.vault.ingest.VaultMediaExtractor.readEncryptedPreview(it)
                            }
                        }.getOrNull() ?: openSource()?.use {
                            com.deniscerri.ytdl.vault.ingest.VaultMediaExtractor.readPipedPreview(it, session.generation)
                        } ?: return@runCatching null
                        if (!VaultSessionManager.registerBitmap(frame, session.generation)) {
                            return@runCatching null
                        }
                        val encoded = encodeThumbnailWebp(frame)
                        try {
                            synchronized(envelopeLock) {
                                if (session.isActive() && metaFile.exists()) VaultSidecarCrypto.writeEncryptedFile(
                                    thumbFile, itemRoot, uuid, VaultSidecarCrypto.PURPOSE_THUMB, encoded
                                )
                            }
                        } finally { encoded.fill(0) }
                        frame
                    }.getOrNull()
                    if (!session.isActive()) return@withContext abandonAndRecycle(items, preview)
                    items.add(VaultUiItem(meta = meta, thumbnail = preview))
                } catch (_: Throwable) {
                    // Skip unreadable / tampered entry cleanly rather than crashing listing.
                } finally {
                    itemRoot.fill(0)
                }
            }
            if (!session.isActive()) return@withContext abandonAndRecycle(items)
            items.sortedByDescending { it.meta.dateAddedMs }
        }
    }

    suspend fun renameItem(context: Context, uuid: String, newTitle: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanTitle = newTitle.trim()
            if (cleanTitle.isEmpty() || !VaultStorage.isValidUuid(uuid)) return@withContext false
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
            snap.use { session ->
                val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy)
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull()
                try {
                    if (itemRoot == null || !session.isActive()) return@withContext false
                    val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                    val oldBytes = VaultSidecarCrypto.readEncryptedFile(
                        sourceFile = metaFile,
                        rootKey = itemRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META
                    )
                    val updatedMeta = try {
                        VaultItemMeta.fromJsonString(String(oldBytes, StandardCharsets.UTF_8))
                            .copy(title = cleanTitle)
                    } finally {
                        oldBytes.fill(0)
                    }
                    val newBytes = updatedMeta.toJsonString().toByteArray(StandardCharsets.UTF_8)
                    try {
                        session.withActiveLease { _ ->
                            VaultSidecarCrypto.writeEncryptedFile(
                                targetFile = metaFile,
                                rootKey = itemRoot,
                                itemId = uuid,
                                purpose = VaultSidecarCrypto.PURPOSE_META,
                                plaintext = newBytes
                            )
                        }
                    } finally {
                        newBytes.fill(0)
                    }
                    true
                } catch (_: Throwable) {
                    false
                } finally {
                    itemRoot?.fill(0)
                }
            }
        }

    suspend fun loadItemMeta(context: Context, uuid: String): VaultItemMeta? =
        withContext(Dispatchers.IO) { loadItemMetaSync(context, uuid) }

    @androidx.annotation.WorkerThread
    internal fun loadItemMetaSync(context: Context, uuid: String): VaultItemMeta? =
        run {
            if (!VaultStorage.isValidUuid(uuid)) return@run null
            val snap = VaultSessionManager.snapshotOrNull() ?: return@run null
            snap.use { session ->
                val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy)
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull()
                try {
                    if (itemRoot == null) return@run null
                    val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                    if (!metaFile.exists()) return@run null
                    val rawBytes = VaultSidecarCrypto.readEncryptedFile(
                        sourceFile = metaFile,
                        rootKey = itemRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META
                    )
                    try {
                        VaultItemMeta.fromJsonString(String(rawBytes, StandardCharsets.UTF_8))
                    } finally {
                        rawBytes.fill(0)
                    }
                } catch (_: Throwable) {
                    null
                } finally {
                    itemRoot?.fill(0)
                }
            }
        }

    /**
     * Persists a Vault item's playback position inside its encrypted `{uuid}.meta.enc` sidecar.
     * Never writes any Vault path, title, or timestamp to plaintext Room or SharedPreferences.
     */
    fun updateItemPositionSync(context: Context, uuid: String, positionMs: Long, durationMs: Long): Boolean {
        if (!VaultStorage.isValidUuid(uuid)) return false
        val snap = VaultSessionManager.snapshotOrNull() ?: return false
        return snap.use { session ->
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy)
            val itemRoot = runCatching {
                session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
            }.getOrNull()
            try {
                if (itemRoot == null || !session.isActive()) return false
                val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                if (!metaFile.exists()) return false
                val savedPosition = when {
                    positionMs < 5_000L -> 0L
                    durationMs > 0L && (positionMs >= (durationMs * 0.96).toLong() || durationMs - positionMs <= 5_000L) -> 0L
                    else -> positionMs
                }
                val oldBytes = VaultSidecarCrypto.readEncryptedFile(
                    sourceFile = metaFile,
                    rootKey = itemRoot,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_META
                )
                val updatedMeta = try {
                    VaultItemMeta.fromJsonString(String(oldBytes, StandardCharsets.UTF_8))
                        .copy(lastPositionMs = savedPosition)
                } finally {
                    oldBytes.fill(0)
                }
                val newBytes = updatedMeta.toJsonString().toByteArray(StandardCharsets.UTF_8)
                try {
                    session.withActiveLease { _ ->
                        VaultSidecarCrypto.writeEncryptedFile(
                            targetFile = metaFile,
                            rootKey = itemRoot,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_META,
                            plaintext = newBytes
                        )
                    }
                } finally {
                    newBytes.fill(0)
                }
                true
            } catch (_: Throwable) {
                false
            } finally {
                itemRoot?.fill(0)
            }
        }
    }

    suspend fun updateItemPosition(context: Context, uuid: String, positionMs: Long, durationMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            updateItemPositionSync(context, uuid, positionMs, durationMs)
        }

    suspend fun deleteItems(context: Context, uuids: Collection<String>) = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext
        snap.use { session ->
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
            if (!itemsDir.exists()) return@withContext
            for (uuid in uuids) {
                if (!session.isActive()) return@withContext
                if (!VaultStorage.isValidUuid(uuid)) continue
                // Verify the item belongs to the active session before deleting so a decoy session
                // can never delete Primary Vault entries by UUID.
                val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                if (metaFile.exists()) {
                    val itemRoot = runCatching {
                        session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                    }.getOrNull() ?: continue
                    val owned = try {
                        val plain = VaultSidecarCrypto.readEncryptedFile(
                            sourceFile = metaFile,
                            rootKey = itemRoot,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_META
                        )
                        plain.fill(0)
                        true
                    } catch (_: Throwable) {
                        false
                    } finally {
                        itemRoot.fill(0)
                    }
                    if (!owned || !session.isActive()) continue
                }
                VaultStorage.overwriteAndDelete(VaultStorage.itemKeyFile(itemsDir, uuid))
                VaultStorage.overwriteAndDelete(VaultStorage.wrappedKeyFile(itemsDir, uuid))
                VaultStorage.overwriteAndDelete(metaFile)
                VaultStorage.overwriteAndDelete(VaultStorage.thumbFile(itemsDir, uuid))
                VaultStorage.shredHeadAndDelete(VaultStorage.videoFile(itemsDir, uuid))
            }
            VaultStorage.normalizeTimestamp(itemsDir)
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // Sealed Failure / Interrupted Download Notices (V-10: zero plaintext on disk)
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * Encrypts [notice] under a random 32-byte key sealed with `ingestPublicKeyB64` (RSA-OAEP)
     * so failed/interrupted Flow A downloads can be surfaced cleanly inside the unlocked Vault
     * even when the failure occurred while the Vault was locked.
     */
    fun sealFailedDownloadNotice(context: Context, notice: VaultFailedDownload) {
        runCatching {
            val itemsDir = VaultStorage.itemsDir(context)
            writeSealedNoticeFile(context, VaultStorage.failedNoticeFile(itemsDir, notice.id), notice)
        }
    }

    /** Writes a sealed in-flight recovery stub so OS process-kill never loses a queued vault download silently. */
    fun sealInFlightDownloadStub(context: Context, stub: VaultFailedDownload) {
        runCatching {
            val itemsDir = VaultStorage.itemsDir(context)
            writeSealedNoticeFile(context, VaultStorage.inFlightStubFile(itemsDir, stub.id), stub)
        }
    }

    fun removeInFlightDownloadStub(context: Context, jobUuid: String) {
        runCatching {
            val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
            if (!itemsDir.exists()) return
            VaultStorage.overwriteAndDelete(VaultStorage.inFlightStubFile(itemsDir, jobUuid))
            VaultStorage.normalizeTimestamp(itemsDir)
        }
    }

    fun dismissSealedFailedDownload(context: Context, id: String) {
        runCatching {
            val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
            if (!itemsDir.exists()) return
            VaultStorage.overwriteAndDelete(VaultStorage.failedNoticeFile(itemsDir, id))
            VaultStorage.overwriteAndDelete(VaultStorage.inFlightStubFile(itemsDir, id))
            VaultStorage.normalizeTimestamp(itemsDir)
        }
    }

    suspend fun listSealedFailedDownloads(
        context: Context,
        activeJobUuids: Set<String> = emptySet(),
    ): List<VaultFailedDownload> = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext emptyList()
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) return@withContext emptyList()
            val env = loadEnvelopeOrNull(context) ?: return@withContext emptyList()
            val itemsDir = VaultStorage.itemsDir(context)
            val privKeyDer = runCatching {
                session.withActiveLease { dek -> VaultEnvelopeEngine.decryptIngestPrivateKey(env, dek) }
            }.getOrNull() ?: return@withContext emptyList()
            try {
                val result = mutableListOf<VaultFailedDownload>()
                val failFiles = itemsDir.listFiles { _, name ->
                    name.endsWith(".fail.enc") || name.endsWith(".inflight.enc")
                }.orEmpty()
                for (f in failFiles) {
                    if (!session.isActive()) return@withContext emptyList()
                    val isInFlight = f.name.endsWith(".inflight.enc")
                    val uuid = f.name.removeSuffix(".fail.enc").removeSuffix(".inflight.enc")
                    if (isInFlight && uuid in activeJobUuids) continue
                    val decoded = runCatching { readSealedNoticeFile(privKeyDer, f) }.getOrNull()
                    if (decoded != null) {
                        val item = if (isInFlight && decoded.errorReason.isBlank()) {
                            decoded.copy(errorReason = "Interrupted before completion")
                        } else decoded
                        result.add(item)
                    }
                }
                result.sortedByDescending { it.failedAtMs }
            } finally {
                privKeyDer.fill(0)
            }
        }
    }

    private fun writeSealedNoticeFile(context: Context, targetFile: File, notice: VaultFailedDownload) {
        val env = loadEnvelopeOrNull(context) ?: return
        val purpose = if (targetFile.name.endsWith(".inflight.enc")) "inflight" else "fail"
        val pubKeyDer = VaultCryptoPrimitives.decodeBase64(env.ingestPublicKeyB64)
        val symKey = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val plain = notice.toJsonString().toByteArray(StandardCharsets.UTF_8)
        val noticeAad = "ytdlnis-vault-sealed-notice-v2:$purpose:${notice.id}".toByteArray(StandardCharsets.UTF_8)
        try {
            val sealedKey = VaultIngestSeal.sealSecret(
                publicKeyDer = pubKeyDer,
                secretBytes = symKey,
                contextLabel = VaultIngestSeal.contextLabel(purpose, notice.id),
            )
            // Pad inner plaintext to a fixed 4 KiB quantized bucket so notice lengths don't leak URL/error size.
            val overhead = 4 + sealedKey.size + iv.size + VaultCryptoPrimitives.GCM_TAG_BYTES
            val minTotal = overhead + 4 + plain.size
            val finalSize = if (minTotal <= TARGET_SEALED_NOTICE_BYTES) {
                TARGET_SEALED_NOTICE_BYTES
            } else {
                val rem = minTotal % TARGET_SEALED_NOTICE_BYTES
                if (rem == 0) minTotal else minTotal + (TARGET_SEALED_NOTICE_BYTES - rem)
            }
            val innerSize = finalSize - overhead
            val paddedPlain = VaultCryptoPrimitives.randomBytes(innerSize)
            try {
                ByteBuffer.wrap(paddedPlain, 0, 4).putInt(plain.size)
                System.arraycopy(plain, 0, paddedPlain, 4, plain.size)
                val ct = VaultCryptoPrimitives.encryptGcm(symKey, iv, paddedPlain, noticeAad)
                val framed = ByteBuffer.allocate(4 + sealedKey.size + iv.size + ct.size).apply {
                    putInt(sealedKey.size)
                    put(sealedKey)
                    put(iv)
                    put(ct)
                }.array()
                val tmp = File(targetFile.parentFile, "${targetFile.name}.${System.nanoTime()}.tmp")
                try {
                    FileOutputStream(tmp).use { fos ->
                        fos.write(framed)
                        fos.flush()
                        fos.fd.sync()
                    }
                    if (!tmp.renameTo(targetFile)) {
                        VaultStorage.overwriteAndDelete(tmp)
                        return
                    }
                    VaultStorage.normalizeTimestamp(targetFile)
                    targetFile.parentFile?.let { VaultStorage.normalizeTimestamp(it) }
                } catch (_: Throwable) {
                    VaultStorage.overwriteAndDelete(tmp)
                }
            } finally {
                paddedPlain.fill(0)
            }
        } finally {
            symKey.fill(0)
            plain.fill(0)
        }
    }

    private fun readSealedNoticeFile(privateKeyDer: ByteArray, file: File): VaultFailedDownload? {
        val raw = file.readBytes()
        if (raw.size < 4 + VaultCryptoPrimitives.GCM_IV_BYTES + VaultCryptoPrimitives.GCM_TAG_BYTES) return null
        val buf = ByteBuffer.wrap(raw)
        val keyLen = buf.int
        if (keyLen <= 0 || keyLen > 1024 || 4 + keyLen + VaultCryptoPrimitives.GCM_IV_BYTES >= raw.size) return null
        val sealedKey = ByteArray(keyLen).also { buf.get(it) }
        val iv = ByteArray(VaultCryptoPrimitives.GCM_IV_BYTES).also { buf.get(it) }
        val ct = ByteArray(buf.remaining()).also { buf.get(it) }
        val purpose = if (file.name.endsWith(".inflight.enc")) "inflight" else "fail"
        val uuid = file.name.removeSuffix(".fail.enc").removeSuffix(".inflight.enc")
        val symKey = VaultIngestSeal.unsealSecret(
            privateKeyDer = privateKeyDer,
            sealedBytes = sealedKey,
            contextLabel = VaultIngestSeal.contextLabel(purpose, uuid),
        )
        return try {
            val v2Aad = "ytdlnis-vault-sealed-notice-v2:$purpose:$uuid".toByteArray(StandardCharsets.UTF_8)
            val v2Padded = runCatching {
                VaultCryptoPrimitives.decryptGcm(symKey, iv, ct, v2Aad)
            }.getOrNull()
            if (v2Padded != null) {
                try {
                    if (v2Padded.size < 4) return null
                    val realLen = ByteBuffer.wrap(v2Padded, 0, 4).int
                    if (realLen <= 0 || realLen > v2Padded.size - 4) return null
                    VaultFailedDownload.fromJsonString(String(v2Padded, 4, realLen, StandardCharsets.UTF_8))
                } finally {
                    v2Padded.fill(0)
                }
            } else {
                // Legacy v1 unpadded notice fallback
                val plain = VaultCryptoPrimitives.decryptGcm(symKey, iv, ct, SEALED_NOTICE_AAD)
                try {
                    VaultFailedDownload.fromJsonString(String(plain, StandardCharsets.UTF_8))
                } finally {
                    plain.fill(0)
                }
            }
        } finally {
            symKey.fill(0)
        }
    }

    data class RestoredVaultItem(
        val uuid: String,
        val title: String,
        val destinationLabel: String,
        val restoredToDownloadsHistory: Boolean
    )

    suspend fun exportItemToUri(
        context: Context,
        uuid: String,
        destUri: Uri,
        onProgress: ((Long, Long) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        if (!VaultStorage.isValidUuid(uuid)) throw SecurityException("Invalid vault item id")
        val snap = VaultSessionManager.snapshotOrNull()
            ?: throw SecurityException("Private Vault is locked")
        snap.use { session ->
            session.cancelOnLock()
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy)
            val itemRoot = session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
            try {
                val videoFile = VaultStorage.videoFile(itemsDir, uuid)
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    VaultFileCipher.decryptToStream(
                        file = videoFile,
                        rootKey = itemRoot,
                        uuid = uuid,
                        output = out,
                        onProgress = onProgress,
                        isCancelled = { !session.isActive() }
                    )
                } ?: throw IllegalStateException("Could not open export destination")
            } finally {
                itemRoot.fill(0)
            }
        }
    }

    /**
     * Decrypts one or more vault videos back to their original folder (or YTDLnis default video
     * downloads directory when provenance is unavailable), scans into MediaStore, re-registers
     * YTDLnis Download History / Play Home entries when applicable, and optionally deletes the
     * encrypted vault copy ([deleteFromVaultAfter] = true for "Decrypt", false for "Decrypt a Copy").
     */
    suspend fun restoreVaultItems(
        context: Context,
        uuids: List<String>,
        deleteFromVaultAfter: Boolean,
        onProgress: ((itemIndex: Int, itemCount: Int, written: Long, total: Long) -> Unit)? = null
    ): List<RestoredVaultItem> = withContext(Dispatchers.IO) {
        if (uuids.isEmpty()) return@withContext emptyList()
        val snap = VaultSessionManager.snapshotOrNull()
            ?: throw SecurityException("Private Vault is locked")
        val results = mutableListOf<RestoredVaultItem>()

        snap.use { session ->
            session.cancelOnLock()
            val decoy = session.isDecoy
            val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
            for (index in uuids.indices) {
                val uuid = uuids[index]
                if (!session.isActive()) {
                    if (results.isEmpty()) throw IOException("Vault locked during restore")
                    break
                }
                if (!VaultStorage.isValidUuid(uuid)) continue
                val itemRoot = session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                try {
                    val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                    val metaBytes = VaultSidecarCrypto.readEncryptedFile(
                        sourceFile = metaFile,
                        rootKey = itemRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META
                    )
                    val meta = try {
                        VaultItemMeta.fromJsonString(String(metaBytes, StandardCharsets.UTF_8))
                    } finally {
                        metaBytes.fill(0)
                    }

                    val videoFile = VaultStorage.videoFile(itemsDir, uuid)
                    if (!videoFile.exists()) {
                        throw IOException("Encrypted container missing for ${meta.title}")
                    }

                    val targetName = resolveRestoreFileName(meta)
                    val concreteMime = resolveConcreteVideoMime(meta.mimeType, targetName)
                    val preferredDirPath = resolvePreferredDirectoryPath(meta)

                    val restoredFilePath: String
                    val destinationLabel: String

                    val progressBridge: ((Long, Long) -> Unit) = { written, total ->
                        onProgress?.invoke(index, uuids.size, written, total)
                    }

                    // 1) If original location was a SAF tree URI, try writing back into that tree.
                    if (meta.originalDir.startsWith("content://") && meta.originalFilePath.isBlank()) {
                        val treeDoc = runCatching {
                            DocumentFile.fromTreeUri(context, Uri.parse(meta.originalDir))
                        }.getOrNull()
                        if (treeDoc != null && treeDoc.canWrite()) {
                            val uniqueDocName = uniqueDocumentName(treeDoc, targetName)
                            val created = treeDoc.createFile(concreteMime, uniqueDocName)
                                ?: throw IOException("Could not create restored file in original folder")
                            try {
                                context.contentResolver.openOutputStream(created.uri)?.use { out ->
                                    VaultFileCipher.decryptToStream(
                                        file = videoFile,
                                        rootKey = itemRoot,
                                        uuid = uuid,
                                        output = BufferedOutputStream(out, 64 * 1024),
                                        onProgress = progressBridge,
                                        isCancelled = { !session.isActive() }
                                    )
                                } ?: throw IOException("Could not open restored document stream")
                                if (!session.isActive()) throw IOException("Vault locked before export commit")
                            } catch (t: Throwable) {
                                runCatching { created.delete() }
                                throw t
                            }
                            restoredFilePath = created.uri.toString()
                            destinationLabel = treeDoc.name ?: FileUtil.formatPath(meta.originalDir)
                        } else {
                            val written = writeToFilesystemOrMediaStore(
                                session = session,
                                context = context,
                                videoFile = videoFile,
                                itemRoot = itemRoot,
                                uuid = uuid,
                                dir = File(FileUtil.getDefaultVideoPath()),
                                preferredName = targetName,
                                mimeType = concreteMime,
                                onProgress = progressBridge
                            )
                            restoredFilePath = written.first
                            destinationLabel = written.second
                        }
                    } else {
                        val written = writeToFilesystemOrMediaStore(
                            session = session,
                            context = context,
                            videoFile = videoFile,
                            itemRoot = itemRoot,
                            uuid = uuid,
                            dir = File(preferredDirPath),
                            preferredName = targetName,
                            mimeType = concreteMime,
                            onProgress = progressBridge
                        )
                        restoredFilePath = written.first
                        destinationLabel = written.second
                    }

                    // DURABLE EXPORT COMMIT BOUNDARY (M-04):
                    // Plaintext export is now durably published at [restoredFilePath]. Never throw a
                    // misleading failure if the vault locked immediately after publication: report
                    // the completed export, skip vault deletion if locked, and stop processing further items.
                    val stillActiveAfterCommit = session.isActive()
                    var restoredHistory = false
                    if (!decoy && shouldRestoreToDownloadHistory(meta, restoredFilePath)) {
                        restoredHistory = runCatching {
                            reinsertDownloadHistory(context, meta, restoredFilePath)
                        }.getOrDefault(false)
                    }

                    if (deleteFromVaultAfter && stillActiveAfterCommit) {
                        runCatching { deleteItems(context, listOf(uuid)) }
                    }

                    results += RestoredVaultItem(
                        uuid = uuid,
                        title = meta.title,
                        destinationLabel = destinationLabel,
                        restoredToDownloadsHistory = restoredHistory
                    )

                    if (!stillActiveAfterCommit) {
                        break
                    }
                } finally {
                    itemRoot.fill(0)
                }
            }
            results
        }
    }

    internal data class ExportTempRecord(
        val txId: String,
        val tmpPath: String,
        val reservedDestPath: String,
    )

    private const val EXPORT_TEMP_PURPOSE = "export_temp"
    private const val EXPORT_TEMP_SUFFIX = ".export.enc"

    internal fun persistExportTempRecord(cleanupDir: File, record: ExportTempRecord): File {
        cleanupDir.mkdirs()
        val target = File(cleanupDir, "${record.txId}$EXPORT_TEMP_SUFFIX")
        val tmp = File(cleanupDir, "${record.txId}$EXPORT_TEMP_SUFFIX.${System.nanoTime()}.writing")
        val jsonBytes = Gson().toJson(record).toByteArray(StandardCharsets.UTF_8)
        val encrypted = try {
            VaultEnvelopeCodec.encryptAuxBlob(jsonBytes, EXPORT_TEMP_PURPOSE)
        } finally {
            jsonBytes.fill(0)
        }
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(encrypted)
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("Failed to persist encrypted export temp record")
            }
            VaultStorage.normalizeTimestamp(target)
            VaultStorage.normalizeTimestamp(cleanupDir)
            return target
        } catch (t: Throwable) {
            VaultStorage.overwriteAndDelete(tmp)
            throw t
        } finally {
            encrypted.fill(0)
        }
    }

    internal fun clearExportTempRecord(cleanupDir: File, txId: String) {
        val target = File(cleanupDir, "$txId$EXPORT_TEMP_SUFFIX")
        if (target.exists()) {
            VaultStorage.overwriteAndDelete(target)
        }
    }

    /**
     * Startup cleanup for any plaintext export temps (`.tmp_*.part` + exclusively reserved partial
     * or 0-byte placeholders) left behind by a mid-restore crash (M-04).
     * Never deletes a completed export if `.tmp_*.part` is already gone and `destFile` is non-empty.
     */
    fun cleanupInterruptedExportTemps(context: Context): Int {
        val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        return cleanupInterruptedExportTempsInDir(dir)
    }

    internal fun cleanupInterruptedExportTempsInDir(cleanupDir: File): Int {
        if (!cleanupDir.exists() || !cleanupDir.isDirectory) return 0
        cleanupDir.listFiles { _, name -> name.endsWith(".writing") && name.contains(EXPORT_TEMP_SUFFIX) }
            ?.forEach { VaultStorage.overwriteAndDelete(it) }
        val files = cleanupDir.listFiles { _, name -> name.endsWith(EXPORT_TEMP_SUFFIX) } ?: return 0
        var cleaned = 0
        for (file in files) {
            val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
            val plain = VaultEnvelopeCodec.decryptAuxBlob(raw, EXPORT_TEMP_PURPOSE)
            if (plain == null) {
                VaultStorage.overwriteAndDelete(file)
                continue
            }
            val record = try {
                runCatching {
                    Gson().fromJson(String(plain, StandardCharsets.UTF_8), ExportTempRecord::class.java)
                }.getOrNull()
            } finally {
                plain.fill(0)
            }
            if (record == null) {
                VaultStorage.overwriteAndDelete(file)
                continue
            }
            val tmpFile = File(record.tmpPath)
            val destFile = File(record.reservedDestPath)
            val tmpWasPresent = tmpFile.exists()
            var tmpRemoved = true
            var destRemoved = true
            if (tmpWasPresent) {
                tmpRemoved = VaultStorage.overwriteAndDelete(tmpFile)
                // Because tmpFile still existed, publication never committed cleanly: remove the
                // exclusively reserved 0-byte placeholder or partially copied destFile too.
                if (destFile.exists()) {
                    destRemoved = VaultStorage.overwriteAndDelete(destFile)
                }
            } else if (destFile.exists() && destFile.length() == 0L) {
                // Only remove a 0-byte reserved placeholder; NEVER delete a non-empty published export.
                destRemoved = VaultStorage.overwriteAndDelete(destFile)
            }
            if (tmpRemoved && destRemoved) {
                VaultStorage.overwriteAndDelete(file)
                cleaned++
            }
        }
        return cleaned
    }

    /**
     * Exclusively reserves a destination file via atomic `File.createNewFile()` (`O_CREAT | O_EXCL`),
     * decrypts into a sibling opaque `.tmp_*.part`, and publishes atomically while tracking all
     * owned paths in an encrypted cleanup record (M-04).
     */
    internal fun executeDirectExportToDir(
        candidateDir: File,
        cleanupDir: File,
        videoFile: File,
        itemRoot: ByteArray,
        uuid: String,
        preferredName: String,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit,
        renameImpl: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        copyFallbackImpl: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) },
        onPublished: (File) -> Unit = {},
    ): File {
        val destFile = reserveUniqueFile(candidateDir, preferredName)
        val txId = UUID.randomUUID().toString()
        val opaqueTag = VaultCryptoPrimitives.randomBytes(6).joinToString("") { "%02x".format(it) }
        val tmpFile = File(candidateDir, ".tmp_${opaqueTag}.part")
        val recordPersisted = runCatching {
            persistExportTempRecord(
                cleanupDir,
                ExportTempRecord(
                    txId = txId,
                    tmpPath = tmpFile.absolutePath,
                    reservedDestPath = destFile.absolutePath,
                )
            )
            true
        }.getOrDefault(false)

        var published = false
        try {
            BufferedOutputStream(FileOutputStream(tmpFile), 64 * 1024).use { out ->
                VaultFileCipher.decryptToStream(
                    file = videoFile,
                    rootKey = itemRoot,
                    uuid = uuid,
                    output = out,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                )
            }
            if (isCancelled()) {
                throw IOException("Vault locked before export publication")
            }
            if (!renameImpl(tmpFile, destFile)) {
                copyFallbackImpl(tmpFile, destFile)
                VaultStorage.overwriteAndDelete(tmpFile)
            }
            if (!destFile.exists() || destFile.length() <= 0L) {
                throw IOException("Restored file verification failed")
            }
            // Durable publication commit point: clear temp recovery record immediately so
            // startup recovery will never touch this completed user export.
            published = true
            if (recordPersisted) {
                clearExportTempRecord(cleanupDir, txId)
            }
            runCatching { onPublished(destFile) }
            return destFile
        } catch (t: Throwable) {
            if (!published) {
                val tmpClean = VaultStorage.overwriteAndDelete(tmpFile)
                val destClean = VaultStorage.overwriteAndDelete(destFile)
                if (recordPersisted && tmpClean && destClean) {
                    clearExportTempRecord(cleanupDir, txId)
                }
            }
            throw t
        }
    }

    private fun writeToFilesystemOrMediaStore(
        session: VaultSessionManager.SessionSnapshot,
        context: Context,
        videoFile: File,
        itemRoot: ByteArray,
        uuid: String,
        dir: File,
        preferredName: String,
        mimeType: String,
        onProgress: (Long, Long) -> Unit
    ): Pair<String, String> {
        val fallbackDir = File(FileUtil.getDefaultVideoPath())
        val candidates = listOf(dir, fallbackDir).distinctBy { it.absolutePath }
        val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = true)

        for (candidateDir in candidates) {
            val exported = runCatching {
                executeDirectExportToDir(
                    candidateDir = candidateDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = preferredName,
                    isCancelled = { !session.isActive() },
                    onProgress = onProgress,
                    onPublished = { publishedFile ->
                        FileUtil.scanMedia(listOf(publishedFile.absolutePath), context)
                    },
                )
            }.getOrNull()

            if (exported != null) {
                return exported.absolutePath to candidateDir.absolutePath
            }
            if (!session.isActive()) {
                throw IOException("Vault locked during restore")
            }
        }

        // Scoped storage fallback (Android 10+ when direct File API fails on external dirs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = computeMediaStoreRelativePath(dir)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, preferredName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.RELATIVE_PATH, relPath)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val itemUri = context.contentResolver.insert(collection, values)
                ?: throw IOException("Could not create destination file in MediaStore")
            try {
                context.contentResolver.openOutputStream(itemUri)?.use { out ->
                    VaultFileCipher.decryptToStream(
                        file = videoFile,
                        rootKey = itemRoot,
                        uuid = uuid,
                        output = BufferedOutputStream(out, 64 * 1024),
                        onProgress = onProgress,
                        isCancelled = { !session.isActive() }
                    )
                } ?: throw IOException("Could not open MediaStore output stream")

                val publish = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(itemUri, publish, null, null)

                @Suppress("DEPRECATION")
                val resolvedPath = runCatching {
                    context.contentResolver.query(
                        itemUri,
                        arrayOf(MediaStore.Video.Media.DATA),
                        null,
                        null,
                        null
                    )?.use { c ->
                        if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
                    }
                }.getOrNull() ?: itemUri.toString()

                if (!resolvedPath.startsWith("content://")) {
                    runCatching { MediaScannerConnection.scanFile(context, arrayOf(resolvedPath), arrayOf(mimeType), null) }
                }
                return resolvedPath to relPath
            } catch (t: Throwable) {
                runCatching { context.contentResolver.delete(itemUri, null, null) }
                throw t
            }
        }

        throw IOException("Storage permission denied when restoring to ${dir.absolutePath}")
    }

    private fun computeMediaStoreRelativePath(dir: File): String {
        @Suppress("DEPRECATION")
        val extRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val abs = dir.absolutePath
        if (abs.startsWith(extRoot)) {
            val rel = abs.removePrefix(extRoot).trimStart('/')
            val top = rel.substringBefore('/')
            if (top.equals(Environment.DIRECTORY_MOVIES, ignoreCase = true) ||
                top.equals(Environment.DIRECTORY_DCIM, ignoreCase = true) ||
                top.equals(Environment.DIRECTORY_PICTURES, ignoreCase = true)
            ) {
                return rel
            }
        }
        return "${Environment.DIRECTORY_MOVIES}/YTDLnis"
    }

    private fun resolvePreferredDirectoryPath(meta: VaultItemMeta): String {
        val rawFile = meta.originalFilePath.trim()
        if (rawFile.isNotEmpty()) {
            val parent = File(rawFile).parent
            if (!parent.isNullOrBlank()) return parent
        }
        val rawDir = meta.originalDir.trim()
        if (rawDir.isNotEmpty() && !rawDir.startsWith("content://")) {
            return FileUtil.formatPath(rawDir).trimEnd('/')
        }
        if (rawDir.startsWith("content://")) {
            val formatted = FileUtil.formatPath(rawDir).trimEnd('/')
            if (formatted.startsWith("/storage/")) return formatted
        }
        return FileUtil.getDefaultVideoPath()
    }

    private fun resolveRestoreFileName(meta: VaultItemMeta): String {
        val raw = meta.originalFileName.trim().ifEmpty {
            meta.originalFilePath.trim().takeIf { it.isNotEmpty() }?.let { File(it).name } ?: ""
        }
        if (raw.isNotBlank()) return raw
        val safeBase = meta.title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifEmpty { "Private Video" }
        val ext = when (meta.mimeType.lowercase(Locale.ROOT)) {
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            else -> "mp4"
        }
        return "$safeBase.$ext"
    }

    private fun resolveConcreteVideoMime(rawMime: String, fileName: String): String {
        val cleaned = rawMime.trim().lowercase(Locale.ROOT)
        if (cleaned.startsWith("video/") && cleaned != "video/*") {
            return cleaned
        }
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "3gp" -> "video/3gpp"
            else -> "video/mp4"
        }
    }

    /**
     * Atomically reserves a unique destination file using `File.createNewFile()` (`O_CREAT | O_EXCL`)
     * so concurrent operations can never collide and failure cleanup only ever removes files
     * exclusively owned by this export transaction (M-04).
     */
    internal fun reserveUniqueFile(dir: File, preferredName: String): File {
        dir.mkdirs()
        if (!dir.exists() || !dir.isDirectory) {
            throw IOException("Directory unavailable: ${dir.absolutePath}")
        }
        val candidate = File(dir, preferredName)
        if (runCatching { candidate.createNewFile() }.getOrDefault(false)) return candidate
        val dot = preferredName.lastIndexOf('.')
        val base = if (dot > 0) preferredName.substring(0, dot) else preferredName
        val ext = if (dot > 0) preferredName.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            val next = File(dir, "$base ($counter)$ext")
            if (runCatching { next.createNewFile() }.getOrDefault(false)) return next
            counter++
        }
        val fallback = File(dir, "${base}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}$ext")
        if (runCatching { fallback.createNewFile() }.getOrDefault(false)) return fallback
        throw IOException("Could not reserve exclusive export file in ${dir.absolutePath}")
    }

    private fun uniqueDocumentName(dir: DocumentFile, preferredName: String): String {
        if (dir.findFile(preferredName) == null) return preferredName
        val dot = preferredName.lastIndexOf('.')
        val base = if (dot > 0) preferredName.substring(0, dot) else preferredName
        val ext = if (dot > 0) preferredName.substring(dot) else ""
        var counter = 1
        while (counter < 1000) {
            val next = "$base ($counter)$ext"
            if (dir.findFile(next) == null) return next
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun shouldRestoreToDownloadHistory(meta: VaultItemMeta, restoredPath: String): Boolean {
        if (meta.fromDownloadHistory || meta.sourceUrl.isNotBlank()) return true
        // Legacy vault items imported before provenance existed or files inside YTDLnis's Download tree
        val defaultAppRoot = FileUtil.getDefaultApplicationPath().trimEnd('/')
        if (!restoredPath.startsWith("content://") && restoredPath.startsWith(defaultAppRoot, ignoreCase = true)) {
            return true
        }
        return meta.originalFilePath.isBlank() && meta.originalDir.isBlank()
    }

    private suspend fun reinsertDownloadHistory(
        context: Context,
        meta: VaultItemMeta,
        restoredPath: String
    ): Boolean = runCatching {
        val db = DBManager.getInstance(context)
        val restoredFile = if (!restoredPath.startsWith("content://")) File(restoredPath) else null
        val actualSize = restoredFile?.length()?.takeIf { it > 0L } ?: meta.filesizeBytes
        val ext = restoredFile?.extension?.takeIf { it.isNotBlank() } ?: "mp4"
        val parsedFormat = meta.formatJson.takeIf { it.isNotBlank() }?.let { json ->
            runCatching { Gson().fromJson(json, Format::class.java) }.getOrNull()
        } ?: Format(container = ext, filesize = actualSize)

        val itemUrl = meta.sourceUrl.ifBlank { "file://$restoredPath" }
        val existingAll = db.historyDao.getAllHistoryList()
        val alreadyForExactPath = existingAll.any { item ->
            item.downloadPath.any { it.equals(restoredPath, ignoreCase = true) }
        }
        if (alreadyForExactPath) return@runCatching true

        // If Decrypt a Copy restored a second file for an already-present URL, keep a distinct
        // URL key so PlayFragment's `distinctBy { it.url }` displays both without hiding one.
        val finalUrl = if (existingAll.any { it.url == itemUrl && it.type == DownloadType.video }) {
            "$itemUrl#copy=${System.currentTimeMillis()}"
        } else {
            itemUrl
        }

        val historyItem = HistoryItem(
            id = 0,
            url = finalUrl,
            title = meta.title,
            author = meta.author,
            duration = meta.durationText.ifBlank { formatHistoryDuration(meta.durationMs) },
            thumb = meta.thumbUrl,
            type = DownloadType.video,
            time = System.currentTimeMillis() / 1000L,
            downloadPath = listOf(restoredPath),
            website = meta.website,
            format = parsedFormat,
            filesize = actualSize,
            downloadId = meta.downloadId,
            command = ""
        )
        db.historyDao.insert(historyItem)
        true
    }.getOrDefault(false)

    private fun formatHistoryDuration(durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val totalSeconds = durationMs / 1000L
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    /** Encodes a bitmap as WebP (80% quality, max 512x512) completely in memory. */
    fun encodeThumbnailWebp(source: Bitmap): ByteArray {
        val maxDim = 512
        val w = source.width
        val h = source.height
        val scaled = if (w > maxDim || h > maxDim) {
            val scale = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, nw, nh, true)
        } else {
            source
        }
        val baos = ByteArrayOutputStream(48 * 1024)
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        scaled.compress(format, 80, baos)
        if (scaled !== source) scaled.recycle()
        return baos.toByteArray()
    }
}
