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

/**
 * Coordinates envelope persistence, key derivation/rotation, settings, `.wrap.enc` reconciliation,
 * item listing, renaming, deletion, and explicit SAF export.
 */
object VaultRepository {

    private const val SETTINGS_ITEM_ID = "vault_settings"
    private val SEALED_NOTICE_AAD = "ytdlnis-vault-sealed-notice-v1".toByteArray(StandardCharsets.UTF_8)
    const val RESET_COOLDOWN_MS = 24L * 60L * 60L * 1000L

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

    fun scheduleResetCooldown(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val env = loadEnvelopeOrNull(context) ?: return null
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
        return targetMs
    }

    fun cancelPendingReset(context: Context) {
        val env = loadEnvelopeOrNull(context) ?: return
        if (env.pendingResetAtMs != 0L || env.pendingResetUntilElapsedMs != 0L) {
            saveEnvelope(
                context,
                env.copy(
                    pendingResetAtMs = 0L,
                    pendingResetScheduledAtMs = 0L,
                    pendingResetUntilElapsedMs = 0L,
                    pendingResetBootCount = -1,
                )
            )
        }
    }

    suspend fun resetAndWipeForNewVault(context: Context) = withContext(Dispatchers.IO) {
        VaultStorage.wipeEntireVault(context)
    }

    fun loadEnvelopeOrNull(context: Context): VaultEnvelope? {
        val opaqueFile = VaultStorage.envelopeFile(context)
        if (opaqueFile.exists()) {
            val decoded = runCatching {
                VaultEnvelopeCodec.decodeOpaque(context, opaqueFile.readBytes())
            }.getOrNull()
            if (decoded != null) return decoded
        }
        // Seamless one-time migration from legacy plaintext vault_envelope.json -> opaque vault_envelope.bin
        val legacyFile = VaultStorage.legacyEnvelopeFile(context)
        if (!legacyFile.exists()) return null
        val legacy = runCatching {
            VaultEnvelope.fromJsonString(legacyFile.readText(StandardCharsets.UTF_8))
        }.getOrNull() ?: return null
        val hardened = if (!legacy.decoyConfigured && legacy.decoySaltB64.isNullOrBlank()) {
            VaultEnvelopeEngine.clearDecoyWithChaff(legacy)
        } else {
            legacy
        }
        runCatching {
            saveEnvelope(context, hardened)
            VaultStorage.overwriteAndDelete(legacyFile)
        }
        return hardened
    }

    fun isStealthEnabled(context: Context): Boolean =
        loadEnvelopeOrNull(context)?.stealthEnabled == true

    fun matchesStealthTrigger(context: Context, query: String): Boolean {
        val envelope = loadEnvelopeOrNull(context) ?: return false
        return VaultEnvelopeEngine.matchesStealthPin(envelope, query)
    }

    private fun saveEnvelope(context: Context, envelope: VaultEnvelope) {
        val file = VaultStorage.envelopeFile(context)
        file.parentFile?.let { VaultStorage.ensureNoMedia(it) }
        val opaqueBytes = VaultEnvelopeCodec.encodeOpaque(context, envelope)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(opaqueBytes)
        opaqueBytes.fill(0)
        if (file.exists()) VaultStorage.overwriteAndDelete(file)
        tmp.renameTo(file)
        VaultStorage.normalizeTimestamp(file)
        file.parentFile?.let { VaultStorage.normalizeTimestamp(it) }
    }

    suspend fun createVault(
        context: Context,
        passwordChars: CharArray,
        enableDeviceBound: Boolean = false,
        keyfileBytes: ByteArray? = null,
        recoverySecretBytes: ByteArray? = null,
    ): VaultEnvelope = withContext(Dispatchers.IO) {
        val preSalt = VaultCryptoPrimitives.randomBytes(16)
        val devicePepper = if (enableDeviceBound && VaultDevicePepper.isAvailable()) {
            VaultDevicePepper.computePepper(context, preSalt, createIfMissing = true)
        } else null

        val created = VaultEnvelopeEngine.createNew(
            passwordChars = passwordChars,
            useArgon2id = VaultArgon2.isAvailable,
            devicePepper = devicePepper,
            keyfileBytes = keyfileBytes,
            primarySaltOverride = preSalt,
            recoverySecretBytes = recoverySecretBytes,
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
                    deviceBoundEnabled = created.envelope.deviceBoundEnabled,
                    keyfileEnabled = created.envelope.keyfileEnabled,
                    screenshotProtectionEnabled = true,
                ),
                dek = dek,
                slotIndex = created.primarySlotIndex,
            )
            VaultSessionManager.unlockWithKey(dek, decoy = false, slotIndex = created.primarySlotIndex)
            created.envelope
        } finally {
            dek.fill(0)
            devicePepper?.fill(0)
            keyfileBytes?.fill(0)
            recoverySecretBytes?.fill(0)
            passwordChars.fill('\u0000')
        }
    }

    sealed class PhraseRecoveryResult {
        data object Success : PhraseRecoveryResult()
        data class LockedOut(val remainingMs: Long) : PhraseRecoveryResult()
        data class InvalidPhrase(
            val remainingBeforeWipe: Int?,
            val backoffMs: Long,
            val autoWiped: Boolean,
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
    ): PhraseRecoveryResult = withContext(Dispatchers.IO) {
        try {
            if (newPasswordChars.size < 4) {
                return@withContext PhraseRecoveryResult.PasswordTooShort
            }
            val env = loadEnvelopeOrNull(context)
                ?: return@withContext PhraseRecoveryResult.InvalidPhrase(null, 0L, false)

            val parsed = VaultKeyfile.recoverMasterKeyFromPhraseChars(recoveryPhraseChars)
            try {
                val outcome = VaultEnvelopeEngine.recoverPrimaryDekWithSecret(
                    envelope = env,
                    recoverySecretBytes = parsed?.recoverySecretBytes,
                    nowMs = System.currentTimeMillis(),
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    bootCount = currentBootCount(context),
                )
                when (outcome) {
                    is VaultEnvelopeEngine.RecoveryOutcome.LockedOut ->
                        PhraseRecoveryResult.LockedOut(outcome.remainingMs)

                    is VaultEnvelopeEngine.RecoveryOutcome.InvalidPhrase -> {
                        if (outcome.autoWiped) {
                            VaultStorage.wipeEntireVault(context)
                        } else {
                            saveEnvelope(context, outcome.updatedEnvelope)
                        }
                        PhraseRecoveryResult.InvalidPhrase(
                            remainingBeforeWipe = outcome.remainingBeforeWipe,
                            backoffMs = outcome.backoffMs,
                            autoWiped = outcome.autoWiped,
                        )
                    }

                    is VaultEnvelopeEngine.RecoveryOutcome.Success -> {
                        val dek = outcome.dek
                        val primarySlot = detectSettingsSlotForDek(context, dek)
                        val newSalt = VaultCryptoPrimitives.randomBytes(16)
                        val newPepper = if (env.deviceBoundEnabled && VaultDevicePepper.isAvailable()) {
                            VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
                        } else null
                        try {
                            var updated = VaultEnvelopeEngine.rewrapPrimaryPassword(
                                envelope = outcome.updatedEnvelope,
                                currentDek = dek,
                                newPasswordChars = newPasswordChars,
                                primarySlotIndex = primarySlot,
                                newSaltOverride = newSalt,
                                devicePepper = newPepper,
                                keyfileBytes = if (env.keyfileEnabled) parsed?.keyfileBytes else null,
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
                            saveEnvelope(context, updated)
                            VaultStorage.migrateLegacyDecoyDirIfPresent(context)
                            VaultStorage.ensureBothSettingsSlotsExist(context)
                            reconcilePendingSealedItems(context, updated, dek)
                            VaultSessionManager.unlockWithKey(dek, decoy = false, slotIndex = primarySlot)
                            PhraseRecoveryResult.Success
                        } finally {
                            dek.fill(0)
                            newPepper?.fill(0)
                        }
                    }
                }
            } finally {
                parsed?.wipe()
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
    ): VaultEnvelopeEngine.UnlockOutcome = withContext(Dispatchers.IO) {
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
                    val baseEnv = if (!outcome.isDecoy && outcome.updatedEnvelope.biometricInvalidated) {
                        outcome.updatedEnvelope.copy(biometricInvalidated = false)
                    } else {
                        outcome.updatedEnvelope
                    }
                    val cleanEnvelope = if (!outcome.isDecoy && (baseEnv.pendingResetAtMs != 0L || baseEnv.pendingResetUntilElapsedMs != 0L)) {
                        baseEnv.copy(
                            pendingResetAtMs = 0L,
                            pendingResetScheduledAtMs = 0L,
                            pendingResetUntilElapsedMs = 0L,
                            pendingResetBootCount = -1,
                        )
                    } else {
                        baseEnv
                    }
                    saveEnvelope(context, cleanEnvelope)
                    VaultStorage.migrateLegacyDecoyDirIfPresent(context)
                    VaultStorage.ensureBothSettingsSlotsExist(context)
                    if (!outcome.isDecoy) {
                        reconcilePendingSealedItems(context, cleanEnvelope, outcome.dek)
                    }
                    VaultSessionManager.unlockWithKey(
                        dek = outcome.dek,
                        decoy = outcome.isDecoy,
                        slotIndex = outcome.matchedSlotIndex,
                    )
                    outcome
                }
                is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                    if (outcome.autoWiped) {
                        VaultStorage.wipeEntireVault(context)
                    } else {
                        saveEnvelope(context, outcome.updatedEnvelope)
                    }
                    outcome
                }
                is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> outcome
            }
        } finally {
            legacyPepper?.fill(0)
            keyfileBytes?.fill(0)
            passwordChars.fill('\u0000')
        }
    }

    fun clearBiometricEnrollment(context: Context, dueToChange: Boolean = false) {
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
        VaultSessionManager.getKeyCopyOrNull()?.let { dek ->
            try {
                if (!VaultSessionManager.isDecoySession) {
                    val settings = loadSettingsSync(context, dek).copy(biometricsEnabled = false)
                    saveSettings(context, settings, dek)
                }
            } finally {
                dek.fill(0)
            }
        }
    }

    fun finishBiometricEnrollment(context: Context, ivB64: String, ctB64: String) {
        val env = loadEnvelopeOrNull(context) ?: return
        saveEnvelope(
            context,
            env.copy(
                biometricEnabled = true,
                biometricInvalidated = false,
                biometricWrappedDekIvB64 = ivB64,
                biometricWrappedDekCtB64 = ctB64
            )
        )
        VaultSessionManager.getKeyCopyOrNull()?.let { dek ->
            try {
                if (!VaultSessionManager.isDecoySession) {
                    val settings = loadSettingsSync(context, dek).copy(biometricsEnabled = true)
                    saveSettings(context, settings, dek)
                }
            } finally {
                dek.fill(0)
            }
        }
    }

    suspend fun finishBiometricUnlock(context: Context, dek: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val env = loadEnvelopeOrNull(context) ?: run {
            dek.fill(0)
            return@withContext false
        }
        try {
            // V-08 defense-in-depth: never permit biometric bypass when 2FA keyfile is active or locked out.
            if (env.keyfileEnabled || getRemainingLockoutMs(context, env) > 0L) {
                return@withContext false
            }
            val resetEnv = env.copy(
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
            saveEnvelope(context, resetEnv)
            VaultStorage.migrateLegacyDecoyDirIfPresent(context)
            VaultStorage.ensureBothSettingsSlotsExist(context)
            val resolvedSlot = detectSettingsSlotForDek(context, dek)
            reconcilePendingSealedItems(context, resetEnv, dek)
            VaultSessionManager.unlockWithKey(dek, decoy = false, slotIndex = resolvedSlot)
            true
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
        val env = loadEnvelopeOrNull(context) ?: return@withContext false
        val legacyPepper = if (env.deviceBoundEnabled && env.vaultSaltB64.isNotBlank()) {
            val primarySalt = VaultCryptoPrimitives.decodeBase64(env.vaultSaltB64)
            VaultDevicePepper.computePepper(context, primarySalt, createIfMissing = false)
        } else null
        try {
            if (VaultSessionManager.isDecoySession) return@withContext false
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
            if (verify !is VaultEnvelopeEngine.UnlockOutcome.Success || verify.isDecoy) {
                return@withContext false
            }
            val dek = verify.dek
            val primarySlot = verify.matchedSlotIndex
            val newSalt = VaultCryptoPrimitives.randomBytes(16)
            val newPepper = if (env.deviceBoundEnabled) {
                VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
            } else null
            try {
                val updated = VaultEnvelopeEngine.rewrapPrimaryPassword(
                    envelope = env,
                    currentDek = dek,
                    newPasswordChars = newPasswordChars,
                    primarySlotIndex = primarySlot,
                    newSaltOverride = newSalt,
                    devicePepper = newPepper,
                    keyfileBytes = currentKeyfileBytes,
                    upgradeToArgon2 = VaultArgon2.isAvailable,
                )
                saveEnvelope(context, updated)
                true
            } finally {
                dek.fill(0)
                newPepper?.fill(0)
            }
        } finally {
            legacyPepper?.fill(0)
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
        val env = loadEnvelopeOrNull(context) ?: return@withContext false
        if (VaultSessionManager.isDecoySession) return@withContext false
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
            if (verify !is VaultEnvelopeEngine.UnlockOutcome.Success || verify.isDecoy) {
                return@withContext false
            }
            val dek = verify.dek
            val primarySlot = verify.matchedSlotIndex
            val newSalt = VaultCryptoPrimitives.randomBytes(16)
            val newPepper = if (enableDeviceBound && VaultDevicePepper.isAvailable()) {
                VaultDevicePepper.computePepper(context, newSalt, createIfMissing = true)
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
                // V-08: When 2FA Keyfile is active, disable & purge Biometric Quick Unlock so
                // forced biometrics cannot bypass the external keyfile.
                if (updated.keyfileEnabled && updated.biometricEnabled) {
                    VaultBiometrics.deleteKey(context)
                    updated = updated.copy(
                        biometricEnabled = false,
                        biometricInvalidated = false,
                        biometricWrappedDekIvB64 = null,
                        biometricWrappedDekCtB64 = null,
                    )
                }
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
                dek.fill(0)
                newPepper?.fill(0)
            }
        } finally {
            oldLegacyPepper?.fill(0)
            currentKeyfileBytes?.fill(0)
            newKeyfileBytes?.fill(0)
            newRecoverySecretBytes?.fill(0)
            currentPasswordChars.fill('\u0000')
        }
    }

    suspend fun setDecoyPassword(context: Context, decoyPasswordChars: CharArray) =
        withContext(Dispatchers.IO) {
            if (VaultSessionManager.isDecoySession) {
                decoyPasswordChars.fill('\u0000')
                return@withContext
            }
            val env = loadEnvelopeOrNull(context) ?: return@withContext
            val primarySlot = VaultSessionManager.activeSlotIndex
            val dek = VaultSessionManager.getKeyCopyOrNull()
            try {
                val updated = VaultEnvelopeEngine.setDecoyPassword(env, decoyPasswordChars, primarySlotIndex = primarySlot)
                saveEnvelope(context, updated)
                if (dek != null) {
                    val cur = loadSettingsSync(context, dek, decoy = false)
                    saveSettingsForSlot(context, cur.copy(decoyConfigured = true), dek, primarySlot)
                }
            } finally {
                dek?.fill(0)
                decoyPasswordChars.fill('\u0000')
            }
        }

    fun clearDecoyPassword(context: Context) {
        if (VaultSessionManager.isDecoySession) return
        val env = loadEnvelopeOrNull(context) ?: return
        val primarySlot = VaultSessionManager.activeSlotIndex
        saveEnvelope(context, VaultEnvelopeEngine.clearDecoyWithChaff(env, primarySlotIndex = primarySlot))
        VaultSessionManager.getKeyCopyOrNull()?.let { dek ->
            try {
                val cur = loadSettingsSync(context, dek, decoy = false)
                saveSettingsForSlot(context, cur.copy(decoyConfigured = false), dek, primarySlot)
            } finally {
                dek.fill(0)
            }
        }
        // Overwrite the secondary settings slot with fresh random 4096-byte chaff (preserves deniability)
        val decoySlotFile = VaultStorage.settingsSlotFile(context, 1 - primarySlot)
        runCatching {
            val chaff = VaultCryptoPrimitives.randomBytes(VaultSidecarCrypto.TARGET_SETTINGS_BYTES)
            decoySlotFile.writeBytes(chaff)
            chaff.fill(0)
            VaultStorage.normalizeTimestamp(decoySlotFile)
        }
        // Shred any pre-upgrade legacy decoy files
        runCatching {
            val legacyDir = VaultStorage.legacyDecoyItemsDir(context)
            if (legacyDir.exists()) {
                legacyDir.listFiles()?.forEach { VaultStorage.overwriteAndDelete(it) }
                legacyDir.delete()
            }
        }
        runCatching { VaultStorage.overwriteAndDelete(VaultStorage.legacySettingsFile(context, decoy = true)) }
    }

    fun loadSettings(context: Context): VaultSettings {
        val decoy = VaultSessionManager.isDecoySession
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return VaultSettings()
        return try {
            loadSettingsSync(context, dek, decoy = decoy)
        } finally {
            dek.fill(0)
        }
    }

    private fun detectSettingsSlotForDek(context: Context, dek: ByteArray): Int {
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
            if (ok) return slot
        }
        return VaultSessionManager.activeSlotIndex.coerceIn(0, 1)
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
        val decoy = VaultSessionManager.isDecoySession
        val slotIndex = VaultSessionManager.activeSlotIndex.coerceIn(0, 1)
        val dek = VaultSessionManager.requireKeyCopy()
        try {
            saveSettingsForSlot(context, newSettings, dek, slotIndex)
            // In decoy mode, save realistic decoy settings locally without touching the real envelope!
            if (decoy) return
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
            saveEnvelope(context, updated)
        } finally {
            dek.fill(0)
            newStealthPinChars?.fill('\u0000')
        }
    }

    fun updateViewSettings(context: Context, newSettings: VaultSettings) {
        val slotIndex = VaultSessionManager.activeSlotIndex.coerceIn(0, 1)
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return
        try {
            saveSettingsForSlot(context, newSettings, dek, slotIndex)
        } finally {
            dek.fill(0)
        }
    }

    private fun saveSettings(
        context: Context,
        settings: VaultSettings,
        dek: ByteArray,
        @Suppress("UNUSED_PARAMETER") decoy: Boolean = false,
    ) {
        saveSettingsForSlot(context, settings, dek, VaultSessionManager.activeSlotIndex.coerceIn(0, 1))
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
                targetFile = VaultStorage.settingsSlotFile(context, slotIndex),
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
                runCatching {
                    val sealedBytes = wrapFile.readBytes()
                    val itemSeed = VaultIngestSeal.unsealSecret(privateKeyDer, sealedBytes)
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
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) return
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return
        try {
            val env = loadEnvelopeOrNull(context) ?: return
            reconcilePendingSealedItems(context, env, dek)
        } finally {
            dek.fill(0)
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
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return@withContext emptyList()
        val decoy = VaultSessionManager.isDecoySession
        val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
        try {
            if (!decoy) {
                loadEnvelopeOrNull(context)?.let { env ->
                    reconcilePendingSealedItems(context, env, dek)
                }
            }
            val metaFiles = itemsDir.listFiles { _, name -> name.endsWith(".meta.enc") }
                ?: return@withContext emptyList()

            val items = mutableListOf<VaultUiItem>()
            for (metaFile in metaFiles) {
                val uuid = metaFile.name.removeSuffix(".meta.enc")
                if (!VaultStorage.videoFile(itemsDir, uuid).exists()) continue
                val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, dek) }.getOrNull() ?: continue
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
                                BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.size)?.also {
                                    VaultSessionManager.registerBitmap(it)
                                }
                            } finally {
                                thumbBytes.fill(0)
                            }
                        }.getOrNull()
                    } else {
                        null
                    }
                    items.add(VaultUiItem(meta = meta, thumbnail = bitmap))
                } catch (_: Throwable) {
                    // Skip unreadable / tampered entry cleanly rather than crashing listing.
                } finally {
                    itemRoot.fill(0)
                }
            }
            items.sortedByDescending { it.meta.dateAddedMs }
        } finally {
            dek.fill(0)
        }
    }

    suspend fun renameItem(context: Context, uuid: String, newTitle: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanTitle = newTitle.trim()
            if (cleanTitle.isEmpty()) return@withContext false
            val dek = VaultSessionManager.getKeyCopyOrNull() ?: return@withContext false
            val itemsDir = VaultStorage.itemsDir(context, decoy = VaultSessionManager.isDecoySession)
            val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, dek) }.getOrNull()
            try {
                if (itemRoot == null) return@withContext false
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
                    VaultSidecarCrypto.writeEncryptedFile(
                        targetFile = metaFile,
                        rootKey = itemRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META,
                        plaintext = newBytes
                    )
                } finally {
                    newBytes.fill(0)
                }
                true
            } catch (_: Throwable) {
                false
            } finally {
                itemRoot?.fill(0)
                dek.fill(0)
            }
        }

    suspend fun loadItemMeta(context: Context, uuid: String): VaultItemMeta? =
        withContext(Dispatchers.IO) {
            val dek = VaultSessionManager.getKeyCopyOrNull() ?: return@withContext null
            val itemsDir = VaultStorage.itemsDir(context, decoy = VaultSessionManager.isDecoySession)
            val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, dek) }.getOrNull()
            try {
                if (itemRoot == null) return@withContext null
                val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                if (!metaFile.exists()) return@withContext null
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
                dek.fill(0)
            }
        }

    /**
     * Persists a Vault item's playback position inside its encrypted `{uuid}.meta.enc` sidecar.
     * Never writes any Vault path, title, or timestamp to plaintext Room or SharedPreferences.
     */
    fun updateItemPositionSync(context: Context, uuid: String, positionMs: Long, durationMs: Long): Boolean {
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return false
        val itemsDir = VaultStorage.itemsDir(context, decoy = VaultSessionManager.isDecoySession)
        val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, dek) }.getOrNull()
        return try {
            if (itemRoot == null) return false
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
                VaultSidecarCrypto.writeEncryptedFile(
                    targetFile = metaFile,
                    rootKey = itemRoot,
                    itemId = uuid,
                    purpose = VaultSidecarCrypto.PURPOSE_META,
                    plaintext = newBytes
                )
            } finally {
                newBytes.fill(0)
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            itemRoot?.fill(0)
            dek.fill(0)
        }
    }

    suspend fun updateItemPosition(context: Context, uuid: String, positionMs: Long, durationMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            updateItemPositionSync(context, uuid, positionMs, durationMs)
        }

    suspend fun deleteItems(context: Context, uuids: Collection<String>) = withContext(Dispatchers.IO) {
        val itemsDir = VaultStorage.itemsDir(context, decoy = VaultSessionManager.isDecoySession)
        for (uuid in uuids) {
            // Cryptographically shred key sidecars & video header/chunk 0 in <1ms before deleting.
            VaultStorage.overwriteAndDelete(VaultStorage.itemKeyFile(itemsDir, uuid))
            VaultStorage.overwriteAndDelete(VaultStorage.wrappedKeyFile(itemsDir, uuid))
            VaultStorage.overwriteAndDelete(VaultStorage.metaFile(itemsDir, uuid))
            VaultStorage.overwriteAndDelete(VaultStorage.thumbFile(itemsDir, uuid))
            VaultStorage.shredHeadAndDelete(VaultStorage.videoFile(itemsDir, uuid))
        }
        VaultStorage.normalizeTimestamp(itemsDir)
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
            val itemsDir = VaultStorage.itemsDir(context)
            VaultStorage.overwriteAndDelete(VaultStorage.inFlightStubFile(itemsDir, jobUuid))
        }
    }

    fun dismissSealedFailedDownload(context: Context, id: String) {
        runCatching {
            val itemsDir = VaultStorage.itemsDir(context)
            VaultStorage.overwriteAndDelete(VaultStorage.failedNoticeFile(itemsDir, id))
            VaultStorage.overwriteAndDelete(VaultStorage.inFlightStubFile(itemsDir, id))
        }
    }

    suspend fun listSealedFailedDownloads(
        context: Context,
        activeJobUuids: Set<String> = emptySet(),
    ): List<VaultFailedDownload> = withContext(Dispatchers.IO) {
        if (!VaultSessionManager.isUnlocked.value || VaultSessionManager.isDecoySession) {
            return@withContext emptyList()
        }
        val dek = VaultSessionManager.getKeyCopyOrNull() ?: return@withContext emptyList()
        val env = loadEnvelopeOrNull(context) ?: run {
            dek.fill(0)
            return@withContext emptyList()
        }
        val itemsDir = VaultStorage.itemsDir(context)
        val privKeyDer = runCatching {
            VaultEnvelopeEngine.decryptIngestPrivateKey(env, dek)
        }.getOrNull() ?: run {
            dek.fill(0)
            return@withContext emptyList()
        }
        try {
            val result = mutableListOf<VaultFailedDownload>()
            val failFiles = itemsDir.listFiles { _, name ->
                name.endsWith(".fail.enc") || name.endsWith(".inflight.enc")
            }.orEmpty()
            for (f in failFiles) {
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
            dek.fill(0)
        }
    }

    private fun writeSealedNoticeFile(context: Context, targetFile: File, notice: VaultFailedDownload) {
        val env = loadEnvelopeOrNull(context) ?: return
        val pubKeyDer = VaultCryptoPrimitives.decodeBase64(env.ingestPublicKeyB64)
        val symKey = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.AES_KEY_BYTES)
        val iv = VaultCryptoPrimitives.randomBytes(VaultCryptoPrimitives.GCM_IV_BYTES)
        val plain = notice.toJsonString().toByteArray(StandardCharsets.UTF_8)
        try {
            val sealedKey = VaultIngestSeal.sealSecret(pubKeyDer, symKey)
            val ct = VaultCryptoPrimitives.encryptGcm(symKey, iv, plain, SEALED_NOTICE_AAD)
            val framed = ByteBuffer.allocate(4 + sealedKey.size + iv.size + ct.size).apply {
                putInt(sealedKey.size)
                put(sealedKey)
                put(iv)
                put(ct)
            }.array()
            val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
            tmp.writeBytes(framed)
            if (targetFile.exists()) VaultStorage.overwriteAndDelete(targetFile)
            tmp.renameTo(targetFile)
            VaultStorage.normalizeTimestamp(targetFile)
            targetFile.parentFile?.let { VaultStorage.normalizeTimestamp(it) }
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
        val symKey = VaultIngestSeal.unsealSecret(privateKeyDer, sealedKey)
        val plain = try {
            VaultCryptoPrimitives.decryptGcm(symKey, iv, ct, SEALED_NOTICE_AAD)
        } finally {
            symKey.fill(0)
        }
        return try {
            VaultFailedDownload.fromJsonString(String(plain, StandardCharsets.UTF_8))
        } finally {
            plain.fill(0)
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
        val dek = VaultSessionManager.requireKeyCopy()
        val itemsDir = VaultStorage.itemsDir(context, decoy = VaultSessionManager.isDecoySession)
        val itemRoot = resolveItemRootKey(itemsDir, uuid, dek)
        try {
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                VaultFileCipher.decryptToStream(
                    file = videoFile,
                    rootKey = itemRoot,
                    uuid = uuid,
                    output = out,
                    onProgress = onProgress
                )
            } ?: throw IllegalStateException("Could not open export destination")
        } finally {
            itemRoot.fill(0)
            dek.fill(0)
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
        val dek = VaultSessionManager.requireKeyCopy()
        val decoy = VaultSessionManager.isDecoySession
        val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
        val results = mutableListOf<RestoredVaultItem>()

        try {
            uuids.forEachIndexed { index, uuid ->
                val itemRoot = resolveItemRootKey(itemsDir, uuid, dek)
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
                            context.contentResolver.openOutputStream(created.uri)?.use { out ->
                                VaultFileCipher.decryptToStream(
                                    file = videoFile,
                                    rootKey = itemRoot,
                                    uuid = uuid,
                                    output = BufferedOutputStream(out, 64 * 1024),
                                    onProgress = progressBridge
                                )
                            } ?: throw IOException("Could not open restored document stream")
                            restoredFilePath = created.uri.toString()
                            destinationLabel = treeDoc.name ?: FileUtil.formatPath(meta.originalDir)
                        } else {
                            val written = writeToFilesystemOrMediaStore(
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

                    var restoredHistory = false
                    if (!decoy && shouldRestoreToDownloadHistory(meta, restoredFilePath)) {
                        restoredHistory = reinsertDownloadHistory(context, meta, restoredFilePath)
                    }

                    if (deleteFromVaultAfter) {
                        deleteItems(context, listOf(uuid))
                    }

                    results += RestoredVaultItem(
                        uuid = uuid,
                        title = meta.title,
                        destinationLabel = destinationLabel,
                        restoredToDownloadsHistory = restoredHistory
                    )
                } finally {
                    itemRoot.fill(0)
                }
            }
            results
        } finally {
            dek.fill(0)
        }
    }

    private fun writeToFilesystemOrMediaStore(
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

        for (candidateDir in candidates) {
            val destFile = pickUniqueFile(candidateDir, preferredName)
            val tmpFile = File(candidateDir, ".vault_restore_${uuid}.tmp")
            val directOk = runCatching {
                candidateDir.mkdirs()
                if (!candidateDir.exists() || !candidateDir.isDirectory) {
                    throw IOException("Directory unavailable: ${candidateDir.absolutePath}")
                }
                BufferedOutputStream(FileOutputStream(tmpFile), 64 * 1024).use { out ->
                    VaultFileCipher.decryptToStream(
                        file = videoFile,
                        rootKey = itemRoot,
                        uuid = uuid,
                        output = out,
                        onProgress = onProgress
                    )
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                if (!destFile.exists() || destFile.length() <= 0L) {
                    throw IOException("Restored file verification failed")
                }
                FileUtil.scanMedia(listOf(destFile.absolutePath), context)
            }.isSuccess

            if (directOk) {
                return destFile.absolutePath to candidateDir.absolutePath
            } else {
                tmpFile.delete()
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
                        onProgress = onProgress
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

    private fun pickUniqueFile(dir: File, preferredName: String): File {
        val candidate = File(dir, preferredName)
        if (!candidate.exists()) return candidate
        val dot = preferredName.lastIndexOf('.')
        val base = if (dot > 0) preferredName.substring(0, dot) else preferredName
        val ext = if (dot > 0) preferredName.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            val next = File(dir, "$base ($counter)$ext")
            if (!next.exists()) return next
            counter++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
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

        val itemUrl = meta.sourceUrl.ifBlank { "vault-restored://$restoredPath" }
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
