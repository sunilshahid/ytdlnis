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
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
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
import com.deniscerri.ytdl.vault.crypto.VaultHeader
import com.deniscerri.ytdl.vault.crypto.VaultIngestSeal
import com.deniscerri.ytdl.vault.crypto.VaultKeyfile
import com.deniscerri.ytdl.vault.crypto.VaultSidecarCrypto
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
            VaultRepository.saveEnvelope(
                context,
                env.copy(
                    pendingResetAtMs = targetMs,
                    pendingResetScheduledAtMs = nowMs,
                    pendingResetUntilElapsedMs = elapsedNow + RESET_COOLDOWN_MS,
                    pendingResetBootCount = bootCount,
                    pendingResetAccumulatedUptimeMs = 0L,
                )
            )
            com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.schedule(context)
            targetMs
        }

    fun cancelPendingReset(context: Context) {
        synchronized(envelopeLock) {
            val env = (loadEnvelopeState(context) as? VaultEnvelopeLoadState.Loaded)?.envelope ?: return
            if (env.pendingResetAtMs != 0L || env.pendingResetUntilElapsedMs != 0L) {
                val cleared = env.clearPendingReset()
                saveEnvelope(context, cleared)
                if (!cleared.hasPendingAutoWipe()) {
                    com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.cancel(context)
                }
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
     * Device-owner-authenticated destructive recovery path strictly for corrupted/unreadable
     * envelopes (VA-H22). Requires OS screen lock and refuses to bypass cooldown on healthy vaults.
     */
    suspend fun forceResetCorruptedVault(context: Context): VaultWipeResult = withContext(Dispatchers.IO) {
        synchronized(envelopeLock) {
            if (!VaultBiometrics.isDeviceSecure(context)) {
                throw SecurityException("A device screen lock is required before resetting a corrupted Vault")
            }
            when (loadEnvelopeState(context)) {
                is VaultEnvelopeLoadState.Corrupted -> VaultStorage.wipeEntireVault(context)
                is VaultEnvelopeLoadState.Loaded ->
                    throw SecurityException("Vault envelope is readable; use the protected reset flow")
                is VaultEnvelopeLoadState.Missing -> VaultStorage.wipeEntireVault(context)
            }
        }
    }

    /**
     * Authenticated in-vault delete:
     * - When unlocked in **Primary** mode: wipes the entire Vault.
     * - When unlocked in **Decoy** mode: wipes **only** the Decoy vault's items, settings slot,
     *   and key slot (replacing them with random chaff), leaving the Primary Vault untouched.
     */
    /**
     * Deletes the active unlocked Vault session and returns a structured [VaultWipeResult] so UI
     * callers can distinguish full internal cryptographic erasure from unverified external cleanup
     * (MED-06).
     */
    suspend fun deleteActiveVaultSessionResult(context: Context): VaultWipeResult = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull()
            ?: return@withContext VaultWipeResult(allClean = false, errors = listOf("Vault locked"))
        snap.use { session ->
            if (!session.isDecoy) {
                synchronized(envelopeLock) {
                    if (!session.isActive()) {
                        return@withContext VaultWipeResult(allClean = false, errors = listOf("Vault locked"))
                    }
                    VaultStorage.wipeEntireVault(context)
                }
            } else {
                val ok = runCatching {
                    session.withActiveLease { dek ->
                        wipeDecoySessionInternal(context, dek, session.slotIndex)
                    }
                    true
                }.getOrDefault(false)
                VaultWipeResult(allClean = ok, externalCleanupVerified = ok)
            }
        }
    }

    suspend fun deleteActiveVaultSession(context: Context): Boolean =
        deleteActiveVaultSessionResult(context).allClean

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
            if (next.pendingResetAtMs > 0L || next.hasPendingAutoWipe()) {
                com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.schedule(context)
            } else {
                com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.cancel(context)
            }
        }
    }

    enum class StealthCheckResult { MATCHED, THROTTLED, NOT_MATCHED }

    internal fun looksLikeStealthPin(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("*") || trimmed.startsWith("#")) return true
        return trimmed.all { it.isDigit() || it == '*' || it == '#' }
    }

    /**
     * Evaluates a Home search query against the Stealth PIN without burning failure attempts on
     * normal URLs, multi-word searches, or non-PIN queries (VA-H05). Single-token legacy
     * alphanumeric PINs are still matched when not throttled.
     */
    fun checkStealthTrigger(context: Context, query: String): StealthCheckResult = synchronized(envelopeLock) {
        val trimmed = query.trim()
        if (trimmed.length !in 4..32 ||
            trimmed.any { it.isWhitespace() } ||
            trimmed.contains("://") ||
            trimmed.contains("/") ||
            trimmed.startsWith("www.", ignoreCase = true)
        ) {
            return StealthCheckResult.NOT_MATCHED
        }
        val env = loadEnvelopeOrNull(context) ?: return StealthCheckResult.NOT_MATCHED
        if (!env.stealthEnabled || !env.hasStealthPin()) return StealthCheckResult.NOT_MATCHED
        val pinShaped = looksLikeStealthPin(trimmed)
        // MED-03: Modern v2/v3 Stealth PINs are strictly numeric/`*`/`#`. Skip slow Argon2id/PBKDF2
        // on normal single-word search queries (eliminating search-bar KDF DoS), while throttling
        // EVERY attempt (including legacy v1 alphanumeric inputs) that reaches KDF verification.
        if (!pinShaped && env.stealthPinVersion != VaultEnvelope.STEALTH_PIN_V1_HMAC) {
            return StealthCheckResult.NOT_MATCHED
        }
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = currentBootCount(context)
        val delay = if (env.stealthFailures < 5) 0L else (2000L shl (env.stealthFailures - 5).coerceAtMost(6)).coerceAtMost(120000L)
        if (delay > 0 && VaultEnvelope.computeMonotonicRemainingMs(
                env.stealthDelayStart + delay, env.stealthDelayStart, env.stealthDelayElapsed + delay,
                env.stealthDelayBoot, wall, elapsed, boot
            ) > 0
        ) {
            return StealthCheckResult.THROTTLED
        }
        val chars = trimmed.toCharArray()
        try {
            val matched = VaultEnvelopeEngine.matchesStealthPinChars(env, chars)
            if (matched) {
                val upgraded = if (env.stealthPinVersion == VaultEnvelope.STEALTH_PIN_V1_HMAC) {
                    VaultEnvelopeEngine.withStealthTrigger(env, enabled = true, pinChars = chars)
                } else {
                    env
                }
                if (upgraded !== env || env.stealthFailures != 0 || env.stealthDelayStart != 0L) {
                    saveEnvelope(
                        context,
                        upgraded.copy(
                            stealthFailures = 0,
                            stealthDelayStart = 0L,
                            stealthDelayElapsed = 0L,
                            stealthDelayBoot = -1,
                        )
                    )
                }
                return StealthCheckResult.MATCHED
            }
            saveEnvelope(
                context,
                env.copy(
                    stealthFailures = (env.stealthFailures + 1).coerceAtMost(11),
                    stealthDelayStart = wall,
                    stealthDelayElapsed = elapsed,
                    stealthDelayBoot = boot,
                )
            )
            StealthCheckResult.NOT_MATCHED
        } catch (_: Exception) {
            StealthCheckResult.NOT_MATCHED
        } finally {
            chars.fill('\u0000')
        }
    }

    fun matchesStealthTrigger(context: Context, query: String): Boolean =
        checkStealthTrigger(context, query) == StealthCheckResult.MATCHED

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
                if (envelope.pendingResetAtMs > 0L || envelope.hasPendingAutoWipe()) {
                    com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.schedule(context)
                } else {
                    com.deniscerri.ytdl.work.VaultCooldownCheckpointWorker.cancel(context)
                }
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
                            try {
                                val rescuePepper: ((ByteArray) -> ByteArray?)? =
                                    if (!freshEnv.deviceBoundEnabled && VaultDevicePepper.hasKey()) {
                                        { salt -> VaultDevicePepper.computePepper(context, salt, createIfMissing = false) }
                                    } else null
                                // VA-H19: Reject recovery password if it collides with the existing Decoy slot.
                                if (VaultEnvelopeEngine.matchesOppositeSlotReadOnly(
                                        envelope = freshEnv,
                                        candidatePasswordChars = newPasswordChars,
                                        expectedOtherIsDecoy = true,
                                        legacyRescuePepperForSalt = rescuePepper,
                                    )
                                ) {
                                    throw IllegalArgumentException("New master password cannot match your decoy password")
                                }
                                val primarySlot = detectSettingsSlotForDek(context, dek, freshEnv)
                                    ?: throw SecurityException("Unable to verify primary slot")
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
                                    newPepper?.fill(0)
                                }
                            } finally {
                                dek.fill(0)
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
                val legacyPepperRes = if (envelope.deviceBoundEnabled && envelope.vaultSaltB64.isNotBlank()) {
                    val primarySalt = VaultCryptoPrimitives.decodeBase64(envelope.vaultSaltB64)
                    VaultDevicePepper.computePepperResult(context, primarySalt, createIfMissing = false)
                } else null
                val legacyPepper = (legacyPepperRes as? VaultDevicePepper.PepperResult.Available)?.bytes
                val rescuePepperForSalt: ((ByteArray) -> ByteArray?)? =
                    if (!envelope.deviceBoundEnabled && VaultDevicePepper.hasKey()) {
                        { slotSalt -> VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false) }
                    } else null
                try {
                    val outcome = VaultEnvelopeEngine.unlockWithPassword(
                        envelope = envelope,
                        passwordChars = passwordChars,
                        nowMs = System.currentTimeMillis(),
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        bootCount = currentBootCount(context),
                        devicePepper = legacyPepper,
                        devicePepperResultForSalt = if (envelope.deviceBoundEnabled) {
                            { slotSalt -> VaultDevicePepper.computePepperResult(context, slotSalt, createIfMissing = false) }
                        } else null,
                        legacyRescuePepperForSalt = rescuePepperForSalt,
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
            VaultSessionManager.snapshotOrNull()?.use { snap ->
                if (!snap.isDecoy && snap.isActive()) {
                    runCatching {
                        snap.withActiveLease { dek ->
                            val settings = loadSettingsSync(context, dek, decoy = false, slotIndex = snap.slotIndex)
                                .copy(biometricsEnabled = false)
                            saveSettingsForSlot(context, settings, dek, snap.slotIndex)
                        }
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
                        val settings = loadSettingsSync(context, dek, decoy = false, slotIndex = session.slotIndex)
                            .copy(biometricsEnabled = true)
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
                val resolvedSlot = detectSettingsSlotForDek(context, dek, env) ?: return@withContext false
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
                    val rescuePepperForSalt: ((ByteArray) -> ByteArray?)? =
                        if (!env.deviceBoundEnabled && VaultDevicePepper.hasKey()) {
                            { slotSalt -> VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false) }
                        } else null
                    try {
                        val verify = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env,
                            passwordChars = currentPasswordChars,
                            nowMs = System.currentTimeMillis(),
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            bootCount = currentBootCount(context),
                            devicePepper = legacyPepper,
                            devicePepperResultForSalt = if (env.deviceBoundEnabled) {
                                { slotSalt -> VaultDevicePepper.computePepperResult(context, slotSalt, createIfMissing = false) }
                            } else null,
                            legacyRescuePepperForSalt = rescuePepperForSalt,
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
                                    // VA-H19: Reject new password if it collides with the opposite slot.
                                    if (VaultEnvelopeEngine.matchesOppositeSlotReadOnly(
                                            envelope = env,
                                            candidatePasswordChars = newPasswordChars,
                                            expectedOtherIsDecoy = !session.isDecoy,
                                            devicePepper = legacyPepper,
                                            devicePepperForSalt = if (env.deviceBoundEnabled) {
                                                { slotSalt -> VaultDevicePepper.computePepper(context, slotSalt, createIfMissing = false) }
                                            } else null,
                                            legacyRescuePepperForSalt = rescuePepperForSalt,
                                            keyfileBytes = currentKeyfileBytes,
                                        )
                                    ) {
                                        return@withContext false
                                    }
                                    val newSalt = VaultCryptoPrimitives.randomBytes(16)
                                    // VA-H13: Only Primary uses Device-Bound pepper; Decoy never peppers.
                                    val newPepper = if (!session.isDecoy && env.deviceBoundEnabled) {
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
                                                devicePepper = null,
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
     * Verifies the Primary Master Password (and optional current keyfile) before launching a
     * `.ytdlkey` creation picker so wrong passwords never write an orphaned keyfile (VA-M21).
     * Enforces identical lockout/auto-wipe rules as [updateKeyProtection].
     */
    suspend fun verifyPrimaryPasswordForKeyProtection(
        context: Context,
        currentPasswordChars: CharArray,
        currentKeyfileBytes: ByteArray? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
            snap.use { session ->
                if (session.isDecoy || !session.isActive()) return@withContext false
                synchronized(envelopeLock) {
                    val env = loadEnvelopeOrNull(context) ?: return@withContext false
                    val nowWall = System.currentTimeMillis()
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val bootCount = currentBootCount(context)
                    val oldLegacyPepper = if (env.deviceBoundEnabled && env.vaultSaltB64.isNotBlank()) {
                        VaultDevicePepper.computePepper(
                            context,
                            VaultCryptoPrimitives.decodeBase64(env.vaultSaltB64),
                            createIfMissing = false,
                        )
                    } else null
                    try {
                        val outcome = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env,
                            passwordChars = currentPasswordChars,
                            nowMs = nowWall,
                            nowElapsedMs = nowElapsed,
                            bootCount = bootCount,
                            devicePepper = oldLegacyPepper,
                            devicePepperResultForSalt = if (env.deviceBoundEnabled) {
                                { salt -> VaultDevicePepper.computePepperResult(context, salt, createIfMissing = false) }
                            } else null,
                            keyfileBytes = currentKeyfileBytes,
                        )
                        when (outcome) {
                            is VaultEnvelopeEngine.UnlockOutcome.LockedOut -> false
                            is VaultEnvelopeEngine.UnlockOutcome.WrongPassword -> {
                                if (outcome.autoWiped) {
                                    check(VaultStorage.wipeEntireVault(context).allClean)
                                } else {
                                    saveEnvelope(context, outcome.updatedEnvelope)
                                    // MED-02: Enforce parity with updateKeyProtection on pending auto-wipe.
                                    if (outcome.pendingAutoWipeScheduled) {
                                        VaultSessionManager.lockAndZeroize()
                                    }
                                }
                                false
                            }
                            is VaultEnvelopeEngine.UnlockOutcome.Success -> {
                                try {
                                    if (outcome.isDecoy) {
                                        false
                                    } else {
                                        if (outcome.updatedEnvelope != env) {
                                            saveEnvelope(context, outcome.updatedEnvelope)
                                        }
                                        true
                                    }
                                } finally {
                                    outcome.dek.fill(0)
                                }
                            }
                        }
                    } finally {
                        oldLegacyPepper?.fill(0)
                    }
                }
            }
        } finally {
            currentPasswordChars.fill('\u0000')
            currentKeyfileBytes?.fill(0)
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
                            devicePepperResultForSalt = if (env.deviceBoundEnabled) {
                                { slotSalt -> VaultDevicePepper.computePepperResult(context, slotSalt, createIfMissing = false) }
                            } else null,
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
                                        val curSettings = loadSettingsSync(context, dek, decoy = false, slotIndex = primarySlot)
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
     * When [forceResetChaffedDecoy] is true (Primary-authenticated recovery after a Decoy self-delete
     * chaffed the secondary slot, VA-H25 / VA-M14), creates a fresh Decoy slot without needing the old decoy password.
     */
    suspend fun setDecoyPassword(
        context: Context,
        decoyPasswordChars: CharArray,
        current: CharArray?,
        keyfile: ByteArray?,
        master: CharArray?,
        forceResetChaffedDecoy: Boolean = false,
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                if (!VaultPasswordPolicy.accepts(decoyPasswordChars)) return@withContext false
                val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
                snap.use { session ->
                    if (session.isDecoy || !session.isActive()) return@withContext false
                    synchronized(envelopeLock) {
                        val env = loadEnvelopeOrNull(context) ?: return@withContext false
                        val primarySlot = session.slotIndex
                        val isV3 = env.version >= VaultEnvelope.CURRENT_VERSION
                        if ((isV3 && env.slots.size != 2) || (env.keyfileEnabled && keyfile == null)) return@withContext false
                        val cur = session.withActiveLease { dek ->
                            val loaded = loadSettingsSync(context, dek, decoy = false, slotIndex = primarySlot)
                            val decoyExists = loaded.decoyConfigured || env.hasLegacyDecoy()
                            if (!forceResetChaffedDecoy && decoyExists != (current != null)) return@withContext false
                            if (isV3) {
                                // Missing settings must not turn a rotation into a destructive replacement.
                                val settings = VaultSidecarCrypto.readEncryptedFile(
                                    VaultStorage.settingsSlotFile(context, primarySlot), dek,
                                    SETTINGS_ITEM_ID, VaultSidecarCrypto.PURPOSE_SETTINGS
                                )
                                settings.fill(0)
                            }
                            loaded
                        }
                        val rescuePepperForSalt: ((ByteArray) -> ByteArray?)? =
                            if (!env.deviceBoundEnabled && VaultDevicePepper.hasKey()) {
                                { salt -> VaultDevicePepper.computePepper(context, salt, createIfMissing = false) }
                            } else null
                        val legacyPepper = if (env.deviceBoundEnabled && env.vaultSaltB64.isNotBlank()) {
                            VaultDevicePepper.computePepper(
                                context,
                                VaultCryptoPrimitives.decodeBase64(env.vaultSaltB64),
                                createIfMissing = false,
                            )
                        } else null
                        fun verify(chars: CharArray) = VaultEnvelopeEngine.unlockWithPassword(
                            envelope = env,
                            passwordChars = chars,
                            nowMs = System.currentTimeMillis(),
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            bootCount = currentBootCount(context),
                            devicePepper = legacyPepper,
                            devicePepperResultForSalt = if (env.deviceBoundEnabled) {
                                { salt -> VaultDevicePepper.computePepperResult(context, salt, createIfMissing = false) }
                            } else null,
                            legacyRescuePepperForSalt = rescuePepperForSalt,
                            keyfileBytes = keyfile
                        )
                        try {
                            if (env.keyfileEnabled || forceResetChaffedDecoy) {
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
                            // VA-H13: Never pepper Decoy slots.
                            val updated = if (current == null || forceResetChaffedDecoy) {
                                VaultEnvelopeEngine.setDecoyPassword(env, decoyPasswordChars, primarySlot, decoySalt, devicePepper = null)
                            } else {
                                val old = verify(current) as? VaultEnvelopeEngine.UnlockOutcome.Success
                                    ?: return@withContext false
                                try {
                                    val expectedDecoySlot = if (isV3) 1 - primarySlot else 1
                                    if (!old.isDecoy || old.matchedSlotIndex != expectedDecoySlot) return@withContext false
                                    VaultEnvelopeEngine.rewrapDecoyPassword(
                                        env, old.dek, decoyPasswordChars,
                                        old.matchedSlotIndex, decoySalt, devicePepper = null
                                    )
                                } finally { old.dek.fill(0) }
                            }
                            // VA-M13: Persist authoritative envelope FIRST, then primary settings slot.
                            session.withActiveLease { dek ->
                                check(session.isActive())
                                saveEnvelope(context, updated)
                                if (current == null || forceResetChaffedDecoy || !cur.decoyConfigured) {
                                    saveSettingsForSlot(context, cur.copy(decoyConfigured = true), dek, primarySlot)
                                }
                            }
                            true
                        } finally {
                            legacyPepper?.fill(0)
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
            val startWipeGen = VaultStorage.wipeGeneration.get()
            runCatching {
                synchronized(envelopeLock) {
                    if (!session.isActive() || VaultStorage.hasPendingCleanup(context)) return
                    val env = loadEnvelopeOrNull(context) ?: return
                    session.withActiveLease { dek ->
                        saveEnvelope(context, VaultEnvelopeEngine.clearDecoyWithChaff(env, primarySlotIndex = primarySlot))
                        val cur = loadSettingsSync(context, dek, decoy = false, slotIndex = primarySlot)
                        saveSettingsForSlot(context, cur.copy(decoyConfigured = false), dek, primarySlot)
                    }
                }
            }.onFailure { return }
            runCatching {
                VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                    val vDir = VaultStorage.vaultDir(context, createIfMissing = false)
                    if (!vDir.exists()) return@withVaultWriteAdmission
                    val decoySlotFile = VaultStorage.settingsSlotFile(context, 1 - primarySlot, createIfMissing = false)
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
                val loaded = session.withActiveLease { dek ->
                    loadSettingsSync(context, dek, decoy = session.isDecoy, slotIndex = session.slotIndex)
                }
                if (session.isDecoy) {
                    loaded
                } else {
                    val env = loadEnvelopeOrNull(context)
                    if (env != null) reconcileSettingsWithEnvelope(loaded, env) else loaded
                }
            }.getOrDefault(VaultSettings())
        }
    }

    /**
     * Treats `vault_envelope.bin` as the authoritative source of truth for primary security and
     * download-concurrency policy fields so UI settings and enforced policy can never diverge (M-01).
     * Never called for decoy sessions, keeping decoy settings isolated.
     */
    internal fun reconcileSettingsWithEnvelope(
        settings: VaultSettings,
        envelope: VaultEnvelope,
    ): VaultSettings = settings.copy(
        autoWipeThreshold = envelope.autoWipeThreshold,
        stealthMode = envelope.stealthEnabled,
        biometricsEnabled = envelope.biometricEnabled,
        passwordManagerEnabled = envelope.passwordManagerEnabled,
        resetCooldownEnabled = envelope.resetCooldownEnabled,
        screenshotProtectionEnabled = envelope.screenshotProtectionEnabled,
        deviceBoundEnabled = envelope.deviceBoundEnabled,
        keyfileEnabled = envelope.keyfileEnabled,
        concurrentDownloads = envelope.vaultConcurrentDownloads.coerceIn(
            VaultSettings.MIN_CONCURRENT_DOWNLOADS,
            VaultSettings.MAX_CONCURRENT_DOWNLOADS,
        ),
        concurrentFragments = envelope.vaultConcurrentFragments.coerceIn(
            VaultSettings.MIN_CONCURRENT_FRAGMENTS,
            VaultSettings.MAX_CONCURRENT_FRAGMENTS,
        ),
    )

    /** Atomically updates Vault player/UI preferences inside encrypted `VaultSettings` (`cfg_*.bin`). */
    fun updateEncryptedPlaybackPrefs(context: Context, transform: (VaultSettings) -> VaultSettings) {
        val startWipeGen = VaultStorage.wipeGeneration.get()
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            runCatching {
                synchronized(envelopeLock) {
                    if (!session.isActive() || VaultStorage.hasPendingCleanup(context) ||
                        VaultStorage.wipeGeneration.get() != startWipeGen
                    ) return@synchronized
                    session.withActiveLease { dek ->
                        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            if (!session.isActive()) return@withVaultWriteAdmission
                            val current = loadSettingsSync(context, dek, decoy = session.isDecoy, slotIndex = session.slotIndex)
                            saveSettingsForSlot(context, transform(current), dek, session.slotIndex)
                        }
                    }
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

    private fun detectSettingsSlotForDek(
        context: Context,
        dek: ByteArray,
        envelope: VaultEnvelope? = null,
    ): Int? {
        val binding = File(VaultStorage.vaultDir(context), "cfg_index.bin")
        if (binding.exists()) {
            val bound = runCatching {
                val bytes = VaultSidecarCrypto.readEncryptedFile(binding, dek, SETTINGS_ITEM_ID, "primary-slot-v1")
                try { bytes.single().toInt().takeIf { it in 0..1 } } finally { bytes.fill(0) }
            }.getOrNull()
            if (bound != null) return bound
            // VA-M12: Damaged/truncated cfg_index.bin must fall through to authenticated slot probing.
        }
        // Probe authenticated opaque settings slots `cfg_0.bin` / `cfg_1.bin`.
        val matches = mutableListOf<Int>()
        for (slot in 0..1) {
            val file = VaultStorage.settingsSlotFile(context, slot, createIfMissing = false)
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
        matches.singleOrNull()?.let { slot ->
            runCatching { bindPrimarySlot(context, dek, slot) }
            return slot
        }
        // VA-M12: Fallback for unmigrated legacy v1/v2 vaults using `vault_settings.enc` (primary slot 0).
        val env = envelope ?: loadEnvelopeOrNull(context)
        if (env != null && env.version < VaultEnvelope.CURRENT_VERSION) {
            return 0
        }
        val legacySettings = VaultStorage.legacySettingsFile(context, decoy = false)
        if (legacySettings.exists()) {
            val ok = runCatching {
                val plain = VaultSidecarCrypto.readEncryptedFile(
                    sourceFile = legacySettings,
                    rootKey = dek,
                    itemId = SETTINGS_ITEM_ID,
                    purpose = VaultSidecarCrypto.PURPOSE_SETTINGS,
                )
                plain.fill(0)
                true
            }.getOrDefault(false)
            if (ok) return 0
        }
        return null
    }

    private fun loadSettingsSync(
        context: Context,
        dek: ByteArray,
        decoy: Boolean,
        slotIndex: Int,
    ): VaultSettings {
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
                val targetSlot = slotIndex.coerceIn(0, 1)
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
            val startWipeGen = VaultStorage.wipeGeneration.get()
            val snap = VaultSessionManager.snapshotOrNull()
                ?: throw SecurityException("Private Vault is locked")
            snap.use { session ->
                if (!session.isActive()) throw SecurityException("Private Vault is locked")
                if (session.isDecoy) {
                    // In decoy mode, save realistic decoy settings locally without touching the real envelope!
                    synchronized(envelopeLock) {
                        if (!session.isActive() || VaultStorage.hasPendingCleanup(context) ||
                            VaultStorage.wipeGeneration.get() != startWipeGen
                        ) throw SecurityException("Vault wiped or locked")
                        session.withActiveLease { dek ->
                            VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                                saveSettingsForSlot(context, newSettings, dek, session.slotIndex)
                            }
                        }
                    }
                    return
                }
                val committedEnv = commitPrimarySettingsPair(
                    session = session,
                    startWipeGen = startWipeGen,
                    hasPendingCleanup = { VaultStorage.hasPendingCleanup(context) },
                    loadEnvelope = { loadEnvelopeOrNull(context) },
                    transformEnvelope = { env ->
                        var updated = env.copy(
                            autoWipeThreshold = newSettings.autoWipeThreshold,
                            passwordManagerEnabled = newSettings.passwordManagerEnabled,
                            resetCooldownEnabled = newSettings.resetCooldownEnabled,
                            screenshotProtectionEnabled = newSettings.screenshotProtectionEnabled,
                            vaultConcurrentDownloads = newSettings.concurrentDownloads.coerceIn(
                                VaultSettings.MIN_CONCURRENT_DOWNLOADS,
                                VaultSettings.MAX_CONCURRENT_DOWNLOADS
                            ),
                            vaultConcurrentFragments = newSettings.concurrentFragments.coerceIn(
                                VaultSettings.MIN_CONCURRENT_FRAGMENTS,
                                VaultSettings.MAX_CONCURRENT_FRAGMENTS
                            ),
                        )
                        if (!newSettings.stealthMode) {
                            updated = VaultEnvelopeEngine.withStealthTrigger(updated, enabled = false, pinChars = null)
                        } else if (newStealthPinChars != null && newStealthPinChars.isNotEmpty()) {
                            updated = VaultEnvelopeEngine.withStealthTrigger(updated, enabled = true, pinChars = newStealthPinChars)
                        }
                        updated
                    },
                    writeEnvelope = { updated -> saveEnvelope(context, updated) },
                    writeSettings = { aligned, dek, slot -> saveSettingsForSlot(context, aligned, dek, slot) },
                    newSettings = newSettings,
                )
                if (committedEnv?.stealthEnabled == true) {
                    // VA-M07: Purge cached semantic settings vectors containing vault keys when Stealth activates.
                    runCatching { com.deniscerri.ytdl.search.SemanticSearchEngine.invalidateSettingsCache(context) }
                }
            }
        } finally {
            newStealthPinChars?.fill('\u0000')
        }
    }

    /**
     * Commits authoritative `vault_envelope.bin` FIRST and reconciled `cfg_*.bin` SECOND under
     * [envelopeLock], guarded by [startWipeGen] and `!hasPendingCleanup` so wipe/replacement-vault
     * races are rejected without blocking `VaultSessionManager.lock` on flash I/O (M-01).
     */
    internal fun commitPrimarySettingsPair(
        session: VaultSessionManager.SessionSnapshot,
        startWipeGen: Long,
        hasPendingCleanup: () -> Boolean,
        loadEnvelope: () -> VaultEnvelope?,
        transformEnvelope: (VaultEnvelope) -> VaultEnvelope,
        writeEnvelope: (VaultEnvelope) -> Unit,
        writeSettings: (VaultSettings, ByteArray, Int) -> Unit,
        newSettings: VaultSettings,
    ): VaultEnvelope? {
        synchronized(envelopeLock) {
            if (hasPendingCleanup() || VaultStorage.wipeGeneration.get() != startWipeGen) {
                throw SecurityException("Vault wiped or pending cleanup")
            }
            if (!session.isActive()) throw SecurityException("Private Vault is locked")
            val env = loadEnvelope() ?: return null
            val updated = transformEnvelope(env)
            if (hasPendingCleanup() || VaultStorage.wipeGeneration.get() != startWipeGen) {
                throw SecurityException("Vault wiped or pending cleanup")
            }
            if (!session.isActive()) throw SecurityException("Private Vault is locked")
            val alignedSettings = reconcileSettingsWithEnvelope(newSettings, updated)
            session.withActiveLease { dek ->
                // Publish authoritative envelope FIRST, then synced settings sidecar without
                // aborting mid-pair; loadSettings() reconciles primary policy from the envelope.
                writeEnvelope(updated)
                writeSettings(alignedSettings, dek, session.slotIndex)
            }
            return updated
        }
    }

    fun updateViewSettings(context: Context, newSettings: VaultSettings) {
        val startWipeGen = VaultStorage.wipeGeneration.get()
        val snap = VaultSessionManager.snapshotOrNull() ?: return
        snap.use { session ->
            runCatching {
                synchronized(envelopeLock) {
                    if (!session.isActive() || VaultStorage.hasPendingCleanup(context) ||
                        VaultStorage.wipeGeneration.get() != startWipeGen
                    ) return@synchronized
                    session.withActiveLease { dek ->
                        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            if (!session.isActive()) return@withVaultWriteAdmission
                            saveSettingsForSlot(context, newSettings, dek, session.slotIndex)
                        }
                    }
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
        val startWipeGen = VaultStorage.wipeGeneration.get()
        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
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
    }

    /**
     * Converts any Flow A items sealed with the public key while the vault was locked
     * (`{uuid}.wrap.enc`) into `{uuid}.itemkey.enc` wrapped under `vaultDEK`. Runs in < 5ms per item
     * without touching the multi-gigabyte video payload.
     *
     * Security invariants (VA-H18, VA-C02):
     * - Validates UUID format and 32-byte unwrapped seed length.
     * - Never overwrites an already-valid `{uuid}.itemkey.enc`.
     * - Verifies `{uuid}.meta.enc` (and chunk 0 of `{uuid}.video.enc` if present) decrypts under
     *   `(itemSeed, uuid)` before promoting, cryptographically binding `uuid` via GCM AAD.
     * - Commits under [VaultStorage.withVaultWriteAdmission] so wipe cannot race with promotion.
     */
    fun reconcilePendingSealedItems(context: Context, envelope: VaultEnvelope, primaryDek: ByteArray) {
        val startWipeGen = VaultStorage.wipeGeneration.get()
        val itemsDir = VaultStorage.itemsDir(context, decoy = false, createIfMissing = false)
        if (!itemsDir.exists()) return
        val wrapFiles = itemsDir.listFiles { _, name -> name.endsWith(".wrap.enc") } ?: return
        if (wrapFiles.isEmpty()) return

        val privateKeyDer = runCatching {
            VaultEnvelopeEngine.decryptIngestPrivateKey(envelope, primaryDek)
        }.getOrNull() ?: return

        try {
            for (wrapFile in wrapFiles) {
                val uuid = wrapFile.name.removeSuffix(".wrap.enc")
                if (!VaultStorage.isValidUuid(uuid)) continue
                if (VaultStorage.isIngestActive(uuid)) continue
                if (VaultStorage.wipeGeneration.get() != startWipeGen || VaultStorage.hasPendingCleanup(context)) return
                runCatching {
                    val itemKeyFile = VaultStorage.itemKeyFile(itemsDir, uuid)
                    val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                    val videoFile = VaultStorage.videoFile(itemsDir, uuid)

                    // VA-H18: Never overwrite an existing valid `.itemkey.enc`.
                    if (itemKeyFile.exists()) {
                        val existingSeed = runCatching {
                            VaultSidecarCrypto.readEncryptedFile(
                                itemKeyFile, primaryDek, uuid, VaultSidecarCrypto.PURPOSE_ITEM_KEY
                            )
                        }.getOrNull()
                        if (existingSeed != null) {
                            val validExisting = try {
                                if (metaFile.exists()) {
                                    val m = VaultSidecarCrypto.readEncryptedFile(
                                        metaFile, existingSeed, uuid, VaultSidecarCrypto.PURPOSE_META
                                    )
                                    m.fill(0)
                                    true
                                } else {
                                    false
                                }
                            } catch (_: Throwable) {
                                false
                            } finally {
                                existingSeed.fill(0)
                            }
                            if (validExisting) {
                                VaultStorage.overwriteAndDelete(wrapFile)
                                return@runCatching
                            }
                        }
                    }

                    val sealedBytes = wrapFile.readBytes()
                    val itemSeed = VaultIngestSeal.unsealSecret(
                        privateKeyDer = privateKeyDer,
                        sealedBytes = sealedBytes,
                        contextLabel = VaultIngestSeal.contextLabel("wrap", uuid),
                        allowLegacyUnlabeled = true,
                    )
                    try {
                        if (itemSeed.size != VaultCryptoPrimitives.AES_KEY_BYTES) return@runCatching
                        // Cryptographically bind `uuid` via GCM AAD on meta + video header before promoting.
                        if (!metaFile.exists()) return@runCatching
                        val verifiedMeta = VaultSidecarCrypto.readEncryptedFile(
                            sourceFile = metaFile,
                            rootKey = itemSeed,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_META,
                        )
                        verifiedMeta.fill(0)
                        if (videoFile.exists()) {
                            VaultFileCipher.verifyFirstChunkAndHeader(videoFile, itemSeed, uuid)
                        }
                        val committed = VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            if (!itemsDir.exists()) return@withVaultWriteAdmission false
                            VaultSidecarCrypto.writeEncryptedFile(
                                targetFile = itemKeyFile,
                                rootKey = primaryDek,
                                itemId = uuid,
                                purpose = VaultSidecarCrypto.PURPOSE_ITEM_KEY,
                                plaintext = itemSeed
                            )
                            VaultStorage.overwriteAndDelete(wrapFile)
                            true
                        } ?: false
                        if (!committed) return@runCatching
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

    data class UnreadableVaultItem(
        val uuid: String,
        val reason: String,
        val hasVideoFile: Boolean,
        val hasMetaFile: Boolean,
        val canSafelyRemove: Boolean,
    )

    data class VaultGalleryLoadResult(
        val items: List<VaultUiItem>,
        val unreadableItems: List<UnreadableVaultItem> = emptyList(),
    )

    /**
     * Pure metadata/integrity scanner decoupled from thumbnail bitmap decoding so unlocking large
     * vaults stays fast and genuinely unreadable entries are reported without breaking Decoy
     * plausible deniability (shared `items/` pool).
     */
    internal fun scanGalleryMetadataInDir(
        itemsDir: File,
        dek: ByteArray,
        isDecoy: Boolean,
        decoyConfigured: Boolean,
        isActive: () -> Boolean = { true },
        isIngestActive: (String) -> Boolean = { VaultStorage.isIngestActive(it) },
        cachedThumbnailProvider: (String) -> android.graphics.Bitmap? = { null },
    ): VaultGalleryLoadResult {
        if (!itemsDir.exists() || !itemsDir.isDirectory) return VaultGalleryLoadResult(emptyList())
        val allFiles = itemsDir.listFiles().orEmpty()
        val candidateUuids = LinkedHashSet<String>()
        for (f in allFiles) {
            val name = f.name
            val uuid = when {
                name.endsWith(".meta.enc") -> name.removeSuffix(".meta.enc")
                name.endsWith(".video.enc") -> name.removeSuffix(".video.enc")
                else -> null
            }
            if (uuid != null && VaultStorage.isValidUuid(uuid)) {
                candidateUuids.add(uuid)
            }
        }

        val items = mutableListOf<VaultUiItem>()
        val unreadable = mutableListOf<UnreadableVaultItem>()
        for (uuid in candidateUuids) {
            if (!isActive()) return VaultGalleryLoadResult(emptyList())
            if (isIngestActive(uuid)) continue
            val metaFile = VaultStorage.metaFile(itemsDir, uuid)
            val videoFile = VaultStorage.videoFile(itemsDir, uuid)
            val wrapFile = VaultStorage.wrappedKeyFile(itemsDir, uuid)
            val itemKeyFile = VaultStorage.itemKeyFile(itemsDir, uuid)

            // Pending Flow-A download whose `.wrap.enc` is awaiting promotion to `.itemkey.enc`
            // uses a random per-item seed (not the vault DEK); never fall back to decrypting its
            // metadata with `dek` and falsely reporting it as unreadable/corrupted.
            if (!itemKeyFile.exists() && wrapFile.exists()) {
                continue
            }

            val itemRoot = runCatching { resolveItemRootKey(itemsDir, uuid, dek) }.getOrNull()
            if (itemRoot == null) {
                // In shared items/, an undecryptable key normally belongs to the other slot
                // (Primary vs Decoy). NEVER expose unreadable counts in Decoy mode, and in
                // Primary mode ONLY report key failures when no Decoy vault exists.
                if (!isDecoy && !decoyConfigured && !wrapFile.exists()) {
                    unreadable.add(
                        UnreadableVaultItem(
                            uuid = uuid,
                            reason = "Item key missing or damaged",
                            hasVideoFile = videoFile.exists(),
                            hasMetaFile = metaFile.exists(),
                            canSafelyRemove = true,
                        )
                    )
                }
                continue
            }

            try {
                if (!videoFile.exists()) {
                    if (!isDecoy) {
                        unreadable.add(
                            UnreadableVaultItem(
                                uuid = uuid,
                                reason = "Encrypted video file is missing",
                                hasVideoFile = false,
                                hasMetaFile = metaFile.exists(),
                                canSafelyRemove = true,
                            )
                        )
                    }
                    continue
                }
                if (!metaFile.exists()) {
                    if (!isDecoy) {
                        unreadable.add(
                            UnreadableVaultItem(
                                uuid = uuid,
                                reason = "Encrypted metadata file is missing",
                                hasVideoFile = true,
                                hasMetaFile = false,
                                canSafelyRemove = true,
                            )
                        )
                    }
                    continue
                }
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
                items.add(VaultUiItem(meta = meta, thumbnail = cachedThumbnailProvider(uuid)))
            } catch (_: Throwable) {
                if (!isDecoy) {
                    unreadable.add(
                        UnreadableVaultItem(
                            uuid = uuid,
                            reason = "Metadata could not be decrypted or read",
                            hasVideoFile = videoFile.exists(),
                            hasMetaFile = metaFile.exists(),
                            canSafelyRemove = true,
                        )
                    )
                }
            } finally {
                itemRoot.fill(0)
            }
        }
        if (!isActive()) return VaultGalleryLoadResult(emptyList())
        return VaultGalleryLoadResult(
            items = items.sortedByDescending { it.meta.dateAddedMs },
            unreadableItems = unreadable,
        )
    }

    /**
     * Loads gallery metadata lazily (WITHOUT eagerly decoding bitmaps for the whole library) and
     * reports genuinely unreadable Primary entries for recovery/cleanup.
     */
    suspend fun listItemsWithDiagnostics(
        context: Context,
        decoyConfigured: Boolean = true,
    ): VaultGalleryLoadResult = withContext(Dispatchers.IO) {
        VaultStorage.awaitStartupRecovery(context)
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext VaultGalleryLoadResult(emptyList())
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
            if (!session.isActive()) return@withContext VaultGalleryLoadResult(emptyList())
            val effectiveDecoyConfigured = if (decoy) true else decoyConfigured
            var scan = session.withActiveLease { dek ->
                scanGalleryMetadataInDir(
                    itemsDir = itemsDir,
                    dek = dek,
                    isDecoy = decoy,
                    decoyConfigured = effectiveDecoyConfigured,
                    isActive = { session.isActive() },
                    cachedThumbnailProvider = { uuid ->
                        VaultThumbnailCache.getCached(uuid, session.generation)
                    },
                )
            }
            // If a Flow-A download finished sealing `.wrap.enc` concurrently after the initial
            // reconcile pass, reconcile once more so the new item appears immediately.
            if (!decoy && session.isActive()) {
                val hasPendingWrap = itemsDir.listFiles { _, name -> name.endsWith(".wrap.enc") }
                    ?.any { wf ->
                        val uid = wf.name.removeSuffix(".wrap.enc")
                        VaultStorage.isValidUuid(uid) && !VaultStorage.isIngestActive(uid)
                    } == true
                if (hasPendingWrap) {
                    loadEnvelopeOrNull(context)?.let { env ->
                        runCatching {
                            session.withActiveLease { dek ->
                                reconcilePendingSealedItems(context, env, dek)
                            }
                        }
                    }
                    if (session.isActive()) {
                        scan = session.withActiveLease { dek ->
                            scanGalleryMetadataInDir(
                                itemsDir = itemsDir,
                                dek = dek,
                                isDecoy = false,
                                decoyConfigured = effectiveDecoyConfigured,
                                isActive = { session.isActive() },
                                cachedThumbnailProvider = { uuid ->
                                    VaultThumbnailCache.getCached(uuid, session.generation)
                                },
                            )
                        }
                    }
                }
            }
            scan
        }
    }

    /** Loads gallery items (metadata + any warm cached thumbnails; visible thumbnails load lazily). */
    suspend fun listItems(context: Context): List<VaultUiItem> =
        listItemsWithDiagnostics(context, decoyConfigured = true).items

    /**
     * Lazily decrypts and decodes a single item's encrypted thumbnail (falling back to encrypted
     * video preview extraction & sidecar backfill only when scrolled into view).
     */
    suspend fun loadItemThumbnail(context: Context, uuid: String): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            if (!VaultStorage.isValidUuid(uuid)) return@withContext null
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext null
            snap.use { session ->
                if (!session.isActive()) return@withContext null
                val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
                if (!itemsDir.exists()) return@withContext null
                val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                val videoFile = VaultStorage.videoFile(itemsDir, uuid)
                if (!videoFile.exists()) return@withContext null
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull() ?: return@withContext null
                try {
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
                                val opts = BitmapFactory.Options().apply {
                                    inMutable = true
                                    inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                                }
                                BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.size, opts)?.let { decoded ->
                                    val mutableBmp = if (decoded.isMutable) {
                                        decoded
                                    } else {
                                        val copy = runCatching { decoded.copy(android.graphics.Bitmap.Config.RGB_565, true) }.getOrNull()
                                        if (copy != null) {
                                            runCatching { decoded.recycle() }
                                            copy
                                        } else {
                                            decoded
                                        }
                                    }
                                    mutableBmp.takeIf { VaultSessionManager.registerBitmap(it, session.generation) }
                                }
                            } finally {
                                thumbBytes.fill(0)
                            }
                        }.getOrNull()
                    } else {
                        null
                    }
                    if (bitmap != null) return@withContext bitmap

                    if (!session.isActive()) return@withContext null
                    runCatching {
                        fun openSource() = com.deniscerri.ytdl.vault.playback.VaultMediaDataSource.openOrNull(itemsDir, uuid) {
                            runCatching { session.withActiveLease { it.copyOf() } }.getOrNull()
                        }
                        val rawFrame = runCatching {
                            openSource()?.use {
                                com.deniscerri.ytdl.vault.ingest.VaultMediaExtractor.readEncryptedPreview(it)
                            }
                        }.getOrNull() ?: openSource()?.use {
                            com.deniscerri.ytdl.vault.ingest.VaultMediaExtractor.readPipedPreview(it, session.generation)
                        } ?: return@runCatching null
                        val frame = if (rawFrame.isMutable) {
                            rawFrame
                        } else {
                            val copy = runCatching { rawFrame.copy(android.graphics.Bitmap.Config.RGB_565, true) }.getOrNull()
                            if (copy != null) {
                                runCatching { rawFrame.recycle() }
                                copy
                            } else {
                                rawFrame
                            }
                        }
                        // VA-M16: Encode thumbnail WebP BEFORE registering `frame` with VaultSessionManager.
                        val encoded = encodeThumbnailWebp(frame)
                        if (!session.isActive() || !VaultSessionManager.registerBitmap(frame, session.generation)) {
                            encoded.fill(0)
                            runCatching { if (!frame.isRecycled) frame.recycle() }
                            return@runCatching null
                        }
                        try {
                            VaultStorage.withVaultWriteAdmission(context, VaultStorage.wipeGeneration.get()) {
                                if (session.isActive() && metaFile.exists()) {
                                    VaultSidecarCrypto.writeEncryptedFile(
                                        thumbFile, itemRoot, uuid, VaultSidecarCrypto.PURPOSE_THUMB, encoded
                                    )
                                }
                            }
                        } finally { encoded.fill(0) }
                        frame
                    }.getOrNull()
                } finally {
                    itemRoot.fill(0)
                }
            }
        }

    /**
     * Explicitly removes damaged/unreadable entries reported by [listItemsWithDiagnostics] in the
     * unlocked Primary Vault (refuses to run in Decoy mode, and when [decoyConfigured] is true
     * requires the entry's item key to unwrap under the Primary DEK so Decoy items can never be touched).
     */
    suspend fun removeUnreadableItems(
        context: Context,
        uuids: Collection<String>,
        decoyConfigured: Boolean,
    ): VaultDeleteResult = withContext(Dispatchers.IO) {
        VaultStorage.awaitStartupRecovery(context)
        val snap = VaultSessionManager.snapshotOrNull()
            ?: return@withContext VaultDeleteResult(emptyList(), uuids.toList())
        val deleted = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val partial = mutableListOf<String>()
        val startWipeGen = VaultStorage.wipeGeneration.get()
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) {
                return@withContext VaultDeleteResult(emptyList(), uuids.toList())
            }
            val itemsDir = VaultStorage.itemsDir(context, decoy = false, createIfMissing = false)
            if (!itemsDir.exists()) return@withContext VaultDeleteResult(emptyList(), uuids.toList())
            val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = true)
            for (uuid in uuids) {
                if (!session.isActive() || !VaultStorage.isValidUuid(uuid)) {
                    failed.add(uuid)
                    continue
                }
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull()
                val allowed = if (itemRoot != null) {
                    itemRoot.fill(0)
                    true
                } else {
                    !decoyConfigured && !VaultStorage.wrappedKeyFile(itemsDir, uuid).exists()
                }
                if (!allowed) {
                    failed.add(uuid)
                    continue
                }
                VaultThumbnailCache.invalidate(uuid)
                when (deleteItemFilesInDir(itemsDir, uuid, cleanupDir, context, startWipeGen)) {
                    ItemDeleteOutcome.DELETED -> deleted.add(uuid)
                    ItemDeleteOutcome.PARTIAL_SIDECAR_CLEANUP -> partial.add(uuid)
                    ItemDeleteOutcome.VIDEO_DELETE_FAILED -> failed.add(uuid)
                }
            }
            VaultStorage.normalizeTimestamp(itemsDir)
        }
        VaultDeleteResult(deleted, failed, partial)
    }

    suspend fun renameItem(context: Context, uuid: String, newTitle: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanTitle = newTitle.trim()
            if (cleanTitle.isEmpty() || !VaultStorage.isValidUuid(uuid)) return@withContext false
            val startWipeGen = VaultStorage.wipeGeneration.get()
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
            snap.use { session ->
                val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
                if (!itemsDir.exists()) return@withContext false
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
                            VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                                if (!session.isActive() || !metaFile.exists()) return@withVaultWriteAdmission false
                                VaultSidecarCrypto.writeEncryptedFile(
                                    targetFile = metaFile,
                                    rootKey = itemRoot,
                                    itemId = uuid,
                                    purpose = VaultSidecarCrypto.PURPOSE_META,
                                    plaintext = newBytes
                                )
                                true
                            } ?: false
                        }
                    } finally {
                        newBytes.fill(0)
                    }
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
        val startWipeGen = VaultStorage.wipeGeneration.get()
        val snap = VaultSessionManager.snapshotOrNull() ?: return false
        return snap.use { session ->
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
            if (!itemsDir.exists()) return false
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
                        VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                            if (!session.isActive() || !metaFile.exists()) return@withVaultWriteAdmission false
                            VaultSidecarCrypto.writeEncryptedFile(
                                targetFile = metaFile,
                                rootKey = itemRoot,
                                itemId = uuid,
                                purpose = VaultSidecarCrypto.PURPOSE_META,
                                plaintext = newBytes
                            )
                            true
                        } ?: false
                    }
                } finally {
                    newBytes.fill(0)
                }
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

    data class VaultDeleteResult(
        val deletedUuids: List<String>,
        val failedUuids: List<String>,
        val partialCleanupUuids: List<String> = emptyList(),
    ) {
        val allSucceeded: Boolean get() = failedUuids.isEmpty() && partialCleanupUuids.isEmpty()
    }

    internal enum class ItemDeleteOutcome {
        DELETED,
        VIDEO_DELETE_FAILED,
        PARTIAL_SIDECAR_CLEANUP,
    }

    private const val PENDING_DELETE_PURPOSE = "pending_delete"
    private const val PENDING_DELETE_SUFFIX = ".del.enc"

    internal fun persistPendingItemDelete(
        cleanupDir: File,
        uuid: String,
        context: Context? = null,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): File = synchronized(VaultStorage.journalWriteLock) {
        VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
        cleanupDir.mkdirs()
        val target = File(cleanupDir, "$uuid$PENDING_DELETE_SUFFIX")
        val tmp = File(cleanupDir, "$uuid$PENDING_DELETE_SUFFIX.${System.nanoTime()}.writing")
        val json = JsonObject().apply { addProperty("uuid", uuid) }.toString()
        val jsonBytes = json.toByteArray(StandardCharsets.UTF_8)
        val encrypted = try {
            VaultEnvelopeCodec.encryptAuxBlob(jsonBytes, PENDING_DELETE_PURPOSE)
        } finally {
            jsonBytes.fill(0)
        }
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(encrypted)
                fos.flush()
                fos.fd.sync()
            }
            VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
            if (!VaultStorage.atomicReplaceFile(tmp, target)) {
                tmp.delete()
                throw IOException("Failed to persist pending delete cleanup record")
            }
            VaultStorage.syncParentDirectoryBestEffort(cleanupDir)
            VaultStorage.normalizeTimestamp(target)
            target
        } catch (t: Throwable) {
            VaultStorage.overwriteAndDelete(tmp, renameAfterZero = false)
            throw t
        } finally {
            encrypted.fill(0)
        }
    }

    internal fun deleteItemFilesInDir(
        itemsDir: File,
        uuid: String,
        cleanupDir: File? = null,
        context: Context? = null,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
        deleteVideo: (File) -> Boolean = { f -> !f.exists() || (VaultStorage.shredHeadAndDelete(f) && !f.exists()) },
        deleteSidecar: (File) -> Boolean = { f -> !f.exists() || (VaultStorage.overwriteAndDelete(f) && !f.exists()) },
    ): ItemDeleteOutcome {
        val videoFile = VaultStorage.videoFile(itemsDir, uuid)
        // Delete encrypted payload FIRST so a failure leaves metadata & key intact (item remains
        // visible and retryable instead of becoming an invisible multi-GB orphan on disk).
        val videoGone = deleteVideo(videoFile) && !videoFile.exists()
        if (!videoGone) {
            return ItemDeleteOutcome.VIDEO_DELETE_FAILED
        }
        val sidecars = listOf(
            VaultStorage.thumbFile(itemsDir, uuid),
            VaultStorage.metaFile(itemsDir, uuid),
            VaultStorage.wrappedKeyFile(itemsDir, uuid),
            VaultStorage.itemKeyFile(itemsDir, uuid),
        )
        var allSidecarsGone = true
        for (sf in sidecars) {
            if (!deleteSidecar(sf) || sf.exists()) {
                allSidecarsGone = false
            }
        }
        return if (allSidecarsGone) {
            ItemDeleteOutcome.DELETED
        } else {
            if (cleanupDir != null) {
                runCatching { persistPendingItemDelete(cleanupDir, uuid, context, expectedWipeGen) }
            }
            ItemDeleteOutcome.PARTIAL_SIDECAR_CLEANUP
        }
    }

    internal fun cleanupPendingItemDeletesInDir(
        cleanupDir: File,
        itemsDir: File,
        deleteVideo: (File) -> Boolean = { f -> !f.exists() || (VaultStorage.shredHeadAndDelete(f) && !f.exists()) },
        deleteSidecar: (File) -> Boolean = { f -> !f.exists() || (VaultStorage.overwriteAndDelete(f) && !f.exists()) },
    ): Int {
        if (!cleanupDir.exists() || !cleanupDir.isDirectory) return 0
        cleanupDir.listFiles { _, name -> name.endsWith(".writing") && name.contains(PENDING_DELETE_SUFFIX) }
            ?.forEach { VaultStorage.overwriteAndDelete(it, renameAfterZero = false) }
        val files = cleanupDir.listFiles { _, name -> name.endsWith(PENDING_DELETE_SUFFIX) } ?: return 0
        var remaining = 0
        for (file in files) {
            val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
            val plain = when (val dec = VaultEnvelopeCodec.decryptAuxBlobResult(raw, PENDING_DELETE_PURPOSE)) {
                is VaultEnvelopeCodec.AuxDecryptResult.Plaintext -> dec.bytes
                is VaultEnvelopeCodec.AuxDecryptResult.TransientError -> {
                    remaining++
                    continue
                }
                is VaultEnvelopeCodec.AuxDecryptResult.InvalidOrCorrupted -> {
                    VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                    continue
                }
            }
            val uuid = try {
                runCatching {
                    JsonParser.parseString(String(plain, StandardCharsets.UTF_8))
                        .asJsonObject.get("uuid")?.asString.orEmpty()
                }.getOrDefault("")
            } finally {
                plain.fill(0)
            }
            if (!VaultStorage.isValidUuid(uuid)) {
                VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                continue
            }
            val outcome = deleteItemFilesInDir(
                itemsDir = itemsDir,
                uuid = uuid,
                cleanupDir = null,
                deleteVideo = deleteVideo,
                deleteSidecar = deleteSidecar,
            )
            if (outcome == ItemDeleteOutcome.DELETED) {
                if (!VaultStorage.overwriteAndDelete(file, renameAfterZero = false)) remaining++
            } else {
                remaining++
            }
        }
        return remaining
    }

    internal fun cleanupPendingItemDeletes(context: Context): Int {
        val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
        return cleanupPendingItemDeletesInDir(cleanupDir, itemsDir)
    }

    suspend fun deleteItems(context: Context, uuids: Collection<String>): VaultDeleteResult = withContext(Dispatchers.IO) {
        VaultStorage.awaitStartupRecovery(context)
        val snap = VaultSessionManager.snapshotOrNull()
            ?: return@withContext VaultDeleteResult(emptyList(), uuids.toList())
        val deleted = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val partial = mutableListOf<String>()
        val startWipeGen = VaultStorage.wipeGeneration.get()
        snap.use { session ->
            val itemsDir = VaultStorage.itemsDir(context, decoy = session.isDecoy, createIfMissing = false)
            if (!itemsDir.exists()) return@withContext VaultDeleteResult(emptyList(), uuids.toList())
            val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = true)
            for (uuid in uuids) {
                if (!session.isActive()) {
                    failed.add(uuid)
                    continue
                }
                if (!VaultStorage.isValidUuid(uuid)) {
                    failed.add(uuid)
                    continue
                }
                // VA-M17: Always prove session ownership unconditionally before deleting so a decoy
                // session can never delete an unverified or partially-corrupt Primary entry by UUID.
                val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                val videoFile = VaultStorage.videoFile(itemsDir, uuid)
                val itemRoot = runCatching {
                    session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                }.getOrNull()
                if (itemRoot == null) {
                    failed.add(uuid)
                    continue
                }
                val owned = try {
                    if (metaFile.exists()) {
                        val plain = VaultSidecarCrypto.readEncryptedFile(
                            sourceFile = metaFile,
                            rootKey = itemRoot,
                            itemId = uuid,
                            purpose = VaultSidecarCrypto.PURPOSE_META
                        )
                        plain.fill(0)
                        true
                    } else if (videoFile.exists()) {
                        VaultFileCipher.verifyFirstChunkAndHeader(videoFile, itemRoot, uuid)
                        true
                    } else {
                        false
                    }
                } catch (_: Throwable) {
                    false
                } finally {
                    itemRoot.fill(0)
                }
                if (!owned || !session.isActive()) {
                    failed.add(uuid)
                    continue
                }
                VaultThumbnailCache.invalidate(uuid)
                when (deleteItemFilesInDir(itemsDir, uuid, cleanupDir, context, startWipeGen)) {
                    ItemDeleteOutcome.DELETED -> deleted.add(uuid)
                    ItemDeleteOutcome.PARTIAL_SIDECAR_CLEANUP -> partial.add(uuid)
                    ItemDeleteOutcome.VIDEO_DELETE_FAILED -> failed.add(uuid)
                }
            }
            VaultStorage.normalizeTimestamp(itemsDir)
        }
        VaultDeleteResult(
            deletedUuids = deleted,
            failedUuids = failed,
            partialCleanupUuids = partial,
        )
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
            val startWipeGen = VaultStorage.wipeGeneration.get()
            if (VaultStorage.hasPendingCleanup(context)) return
            val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
            if (!itemsDir.exists()) return
            writeSealedNoticeFile(context, VaultStorage.failedNoticeFile(itemsDir, notice.id), notice, startWipeGen)
        }
    }

    /** Writes a sealed in-flight recovery stub so OS process-kill never loses a queued vault download silently. */
    fun sealInFlightDownloadStub(
        context: Context,
        stub: VaultFailedDownload,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): Boolean =
        runCatching {
            if (VaultStorage.wipeGeneration.get() != expectedWipeGen || VaultStorage.hasPendingCleanup(context)) {
                return@runCatching false
            }
            val itemsDir = VaultStorage.itemsDir(context, createIfMissing = false)
            if (!itemsDir.exists()) return@runCatching false
            writeSealedNoticeFile(context, VaultStorage.inFlightStubFile(itemsDir, stub.id), stub, expectedWipeGen)
        }.getOrDefault(false)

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

    private fun writeSealedNoticeFile(
        context: Context,
        targetFile: File,
        notice: VaultFailedDownload,
        startWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): Boolean {
        val env = loadEnvelopeOrNull(context) ?: return false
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
                return VaultStorage.withVaultWriteAdmission(context, startWipeGen) {
                    val parent = targetFile.parentFile ?: return@withVaultWriteAdmission false
                    if (!parent.exists()) return@withVaultWriteAdmission false
                    val tmp = File(parent, "${targetFile.name}.${System.nanoTime()}.tmp")
                    VaultStorage.markSidecarTempActive(tmp.name)
                    try {
                        FileOutputStream(tmp).use { fos ->
                            fos.write(framed)
                            fos.flush()
                            fos.fd.sync()
                        }
                        if (!tmp.renameTo(targetFile)) {
                            VaultStorage.overwriteAndDelete(tmp)
                            return@withVaultWriteAdmission false
                        }
                        VaultStorage.normalizeTimestamp(targetFile)
                        VaultStorage.normalizeTimestamp(parent)
                        true
                    } catch (_: Throwable) {
                        VaultStorage.overwriteAndDelete(tmp)
                        false
                    } finally {
                        VaultStorage.markSidecarTempInactive(tmp.name)
                    }
                } ?: false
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
            allowLegacyUnlabeled = true,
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
        val restoredToDownloadsHistory: Boolean,
        val vaultDeleteIncomplete: Boolean = false,
    )

    data class FailedVaultExportItem(
        val uuid: String,
        val title: String,
        val reason: String,
    )

    data class VaultBatchExportResult(
        val exported: List<RestoredVaultItem>,
        val failed: List<FailedVaultExportItem>,
        val unattemptedCount: Int,
        val stoppedByLock: Boolean = false,
    ) {
        val allSucceeded: Boolean get() = failed.isEmpty() && unattemptedCount == 0 && !stoppedByLock
    }

    /**
     * Decrypts one or more vault videos back to their original folder (or YTDLnis default video
     * downloads directory when provenance is unavailable), returning a structured batch summary
     * so partial success is never hidden when a later item fails or the Vault locks.
     */
    suspend fun restoreVaultItemsDetailed(
        context: Context,
        uuids: List<String>,
        deleteFromVaultAfter: Boolean,
        onProgress: ((itemIndex: Int, itemCount: Int, written: Long, total: Long) -> Unit)? = null
    ): VaultBatchExportResult = withContext(Dispatchers.IO) {
        if (uuids.isEmpty()) {
            return@withContext VaultBatchExportResult(emptyList(), emptyList(), 0, stoppedByLock = false)
        }
        VaultStorage.awaitStartupRecovery(context)
        val snap = VaultSessionManager.snapshotOrNull()
            ?: return@withContext VaultBatchExportResult(emptyList(), emptyList(), uuids.size, stoppedByLock = true)
        val results = mutableListOf<RestoredVaultItem>()
        val failures = mutableListOf<FailedVaultExportItem>()
        var unattemptedCount = 0
        var stoppedByLock = false
        val cleanupDir = VaultStorage.pendingCleanupDir(context, createIfMissing = true)

        snap.use { session ->
            session.cancelOnLock()
            val decoy = session.isDecoy
            val itemsDir = VaultStorage.itemsDir(context, decoy = decoy)
            for (index in uuids.indices) {
                val uuid = uuids[index]
                if (!session.isActive()) {
                    stoppedByLock = true
                    unattemptedCount = uuids.size - index
                    break
                }
                if (!VaultStorage.isValidUuid(uuid)) {
                    failures += FailedVaultExportItem(uuid, uuid, "Invalid item identifier")
                    continue
                }
                var itemTitle = uuid
                var itemRoot: ByteArray? = null
                try {
                    val resolvedRoot = session.withActiveLease { dek -> resolveItemRootKey(itemsDir, uuid, dek) }
                    itemRoot = resolvedRoot
                    val metaFile = VaultStorage.metaFile(itemsDir, uuid)
                    val metaBytes = VaultSidecarCrypto.readEncryptedFile(
                        sourceFile = metaFile,
                        rootKey = resolvedRoot,
                        itemId = uuid,
                        purpose = VaultSidecarCrypto.PURPOSE_META
                    )
                    val meta = try {
                        VaultItemMeta.fromJsonString(String(metaBytes, StandardCharsets.UTF_8))
                    } finally {
                        metaBytes.fill(0)
                    }
                    itemTitle = meta.title.ifBlank { uuid }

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
                            val expectedBytes = VaultHeader.readAndVerify(videoFile, resolvedRoot).payloadLength
                            val uniqueDocName = uniqueDocumentName(treeDoc, targetName)
                            val created = treeDoc.createFile(concreteMime, uniqueDocName)
                                ?: throw IOException("Could not create restored file in original folder")
                            val startWipeGen = VaultStorage.wipeGeneration.get()
                            executeUriExport(
                                cleanupDir = cleanupDir,
                                contentUri = created.uri.toString(),
                                expectedBytes = expectedBytes,
                                isCancelled = { !session.isActive() },
                                writePayload = {
                                    decryptToContentUriWithSync(
                                        context = context,
                                        uri = created.uri,
                                        videoFile = videoFile,
                                        itemRoot = resolvedRoot,
                                        uuid = uuid,
                                        onProgress = progressBridge,
                                        isCancelled = { !session.isActive() },
                                    )
                                },
                                publishUri = {},
                                deleteUri = {
                                    runCatching {
                                        DocumentsContract.deleteDocument(context.contentResolver, created.uri)
                                    }.recoverCatching {
                                        created.delete()
                                    }.getOrDefault(false)
                                },
                                persistRecordImpl = { dir, rec ->
                                    persistExportTempRecord(dir, rec, context = context, expectedWipeGen = startWipeGen)
                                },
                            )
                            restoredFilePath = created.uri.toString()
                            destinationLabel = treeDoc.name ?: FileUtil.formatPath(meta.originalDir)
                        } else {
                            val written = writeToFilesystemOrMediaStore(
                                session = session,
                                context = context,
                                videoFile = videoFile,
                                itemRoot = resolvedRoot,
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
                            itemRoot = resolvedRoot,
                            uuid = uuid,
                            dir = File(preferredDirPath),
                            preferredName = targetName,
                            mimeType = concreteMime,
                            onProgress = progressBridge
                        )
                        restoredFilePath = written.first
                        destinationLabel = written.second
                    }

                    // DURABLE EXPORT COMMIT BOUNDARY (M-04, L-01):
                    // Plaintext export is now durably published at [restoredFilePath]. Run essential
                    // post-publication Play Home history bookkeeping under NonCancellable, skip vault
                    // deletion if the session locked right after publication, and stop further items.
                    val stillActiveAfterCommit = session.isActive()
                    var restoredHistory = false
                    if (!decoy && shouldRestoreToDownloadHistory(meta, restoredFilePath)) {
                        restoredHistory = runCatching {
                            withContext(NonCancellable + Dispatchers.IO) {
                                reinsertDownloadHistory(context, meta, restoredFilePath)
                            }
                        }.getOrDefault(false)
                    }

                    var deleteIncomplete = false
                    if (deleteFromVaultAfter && stillActiveAfterCommit) {
                        val delRes = runCatching { deleteItems(context, listOf(uuid)) }.getOrNull()
                        if (delRes == null || !delRes.allSucceeded) {
                            deleteIncomplete = true
                        }
                    }

                    results += RestoredVaultItem(
                        uuid = uuid,
                        title = meta.title,
                        destinationLabel = destinationLabel,
                        restoredToDownloadsHistory = restoredHistory,
                        vaultDeleteIncomplete = deleteIncomplete,
                    )

                    if (!stillActiveAfterCommit) {
                        stoppedByLock = true
                        unattemptedCount = uuids.size - (index + 1)
                        break
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    if (!session.isActive()) {
                        stoppedByLock = true
                        failures += FailedVaultExportItem(uuid, itemTitle, "Vault locked before export completed")
                        unattemptedCount = uuids.size - (index + 1)
                        break
                    }
                    throw ce
                } catch (t: Throwable) {
                    if (!session.isActive()) {
                        stoppedByLock = true
                        failures += FailedVaultExportItem(uuid, itemTitle, "Vault locked before export completed")
                        unattemptedCount = uuids.size - (index + 1)
                        break
                    }
                    failures += FailedVaultExportItem(
                        uuid = uuid,
                        title = itemTitle,
                        reason = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
                    )
                } finally {
                    itemRoot?.fill(0)
                }
            }
        }
        VaultBatchExportResult(
            exported = results,
            failed = failures,
            unattemptedCount = unattemptedCount,
            stoppedByLock = stoppedByLock,
        )
    }

    suspend fun restoreVaultItems(
        context: Context,
        uuids: List<String>,
        deleteFromVaultAfter: Boolean,
        onProgress: ((itemIndex: Int, itemCount: Int, written: Long, total: Long) -> Unit)? = null
    ): List<RestoredVaultItem> {
        val batch = restoreVaultItemsDetailed(context, uuids, deleteFromVaultAfter, onProgress)
        if (batch.exported.isEmpty() && batch.failed.isNotEmpty()) {
            throw IOException(batch.failed.first().reason)
        }
        if (batch.exported.isEmpty() && batch.stoppedByLock) {
            throw IOException("Vault locked during restore")
        }
        return batch.exported
    }

    internal class ExportJournalException(message: String, cause: Throwable? = null) : IOException(message, cause)

    internal enum class UriCleanupOutcome {
        DELETED_OR_ABSENT,
        ALREADY_PUBLISHED,
        PERMANENTLY_UNAVAILABLE,
        RETRY_LATER,
    }

    data class UnresolvedExportCleanupItem(
        val txId: String,
        val targetLabel: String,
        val reason: String,
        val createdAtMs: Long,
    )

    internal data class ExportCleanupSummary(
        val cleaned: Int = 0,
        val preservedPublished: Int = 0,
        val preservedLegacy: Int = 0,
        val pendingRetry: Int = 0,
        val needsUserAttention: Int = 0,
        val abandonedByTtl: Int = 0,
    ) {
        val resolvedRecords: Int get() = cleaned + preservedPublished + preservedLegacy
    }

    internal data class ExportTempRecord(
        val txId: String,
        val tmpPath: String = "",
        val reservedDestPath: String = "",
        val contentUri: String = "",
        val phase: String = EXPORT_PHASE_WRITING,
        val expectedBytes: Long = 0L,
        val retryCount: Int = 0,
        val schemaVersion: Int = CURRENT_EXPORT_RECORD_SCHEMA,
        val createdAtMs: Long = System.currentTimeMillis(),
        val attentionReason: String = "",
    ) {
        fun toJsonString(): String = JsonObject().apply {
            addProperty("schemaVersion", schemaVersion)
            addProperty("txId", txId)
            addProperty("tmpPath", tmpPath)
            addProperty("reservedDestPath", reservedDestPath)
            addProperty("contentUri", contentUri)
            addProperty("phase", phase)
            addProperty("expectedBytes", expectedBytes)
            addProperty("retryCount", retryCount)
            addProperty("createdAtMs", createdAtMs)
            if (attentionReason.isNotBlank()) addProperty("attentionReason", attentionReason)
        }.toString()

        companion object {
            const val CURRENT_EXPORT_RECORD_SCHEMA = 2

            /**
             * Explicit version-aware JSON parsing (avoids Gson UnsafeAllocator null-bypass of
             * Kotlin non-null default values when deserializing legacy v1 export records, R-01).
             */
            fun fromJsonString(raw: String): ExportTempRecord? = runCatching {
                val obj = JsonParser.parseString(raw).asJsonObject
                fun optStr(key: String, def: String = ""): String =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asString ?: def
                fun optLong(key: String, def: Long = 0L): Long =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asLong ?: def
                fun optInt(key: String, def: Int = 0): Int =
                    obj.get(key)?.takeIf { !it.isJsonNull }?.asInt ?: def

                val txId = optStr("txId")
                if (txId.isBlank()) return@runCatching null
                val hasSchema = obj.has("schemaVersion") && !obj.get("schemaVersion").isJsonNull
                val hasPhase = obj.has("phase") && !obj.get("phase").isJsonNull
                val version = if (hasSchema) {
                    optInt("schemaVersion", 1)
                } else if (hasPhase) {
                    CURRENT_EXPORT_RECORD_SCHEMA
                } else {
                    1
                }
                ExportTempRecord(
                    txId = txId,
                    tmpPath = optStr("tmpPath", ""),
                    reservedDestPath = optStr("reservedDestPath", ""),
                    contentUri = optStr("contentUri", ""),
                    phase = optStr("phase", EXPORT_PHASE_WRITING).ifBlank { EXPORT_PHASE_WRITING },
                    expectedBytes = optLong("expectedBytes", 0L),
                    retryCount = optInt("retryCount", 0),
                    schemaVersion = version,
                    createdAtMs = optLong("createdAtMs", 0L),
                    attentionReason = optStr("attentionReason", ""),
                )
            }.getOrNull()
        }
    }

    internal const val EXPORT_PHASE_WRITING = "WRITING"
    internal const val EXPORT_PHASE_PUBLISHED = "PUBLISHED"
    internal const val EXPORT_PHASE_ABORTING = "ABORTING"
    internal const val EXPORT_PHASE_NEEDS_ATTENTION = "NEEDS_ATTENTION"
    private const val EXPORT_TEMP_PURPOSE = "export_temp"
    private const val EXPORT_TEMP_SUFFIX = ".export.enc"
    internal const val MAX_URI_CLEANUP_RETRIES = 20
    internal const val MAX_URI_CLEANUP_AGE_MS = 30L * 24L * 60L * 60L * 1000L

    internal val activeExportTxIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Atomically encrypts and persists an [ExportTempRecord] while holding [VaultStorage.journalWriteLock]
     * and validating [expectedWipeGen] + `!hasPendingCleanup` so a stale operation can never recreate
     * the Keystore key or a journal file after [VaultStorage.wipeEntireVault] (R-06).
     */
    internal fun persistExportTempRecord(
        cleanupDir: File,
        record: ExportTempRecord,
        context: Context? = null,
        expectedWipeGen: Long = VaultStorage.wipeGeneration.get(),
    ): File = synchronized(VaultStorage.journalWriteLock) {
        VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
        cleanupDir.mkdirs()
        val target = File(cleanupDir, "${record.txId}$EXPORT_TEMP_SUFFIX")
        val tmp = File(cleanupDir, "${record.txId}$EXPORT_TEMP_SUFFIX.${System.nanoTime()}.writing")
        val jsonBytes = record.toJsonString().toByteArray(StandardCharsets.UTF_8)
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
            VaultStorage.assertJournalWriteAllowed(context, expectedWipeGen)
            if (!VaultStorage.atomicReplaceFile(tmp, target)) {
                tmp.delete()
                throw IOException("Failed to persist encrypted export temp record")
            }
            VaultStorage.syncParentDirectoryBestEffort(cleanupDir)
            VaultStorage.normalizeTimestamp(target)
            VaultStorage.normalizeTimestamp(cleanupDir)
            target
        } catch (t: Throwable) {
            VaultStorage.overwriteAndDelete(tmp, renameAfterZero = false)
            throw t
        } finally {
            encrypted.fill(0)
        }
    }

    /** Removes the export journal and returns `true` iff the journal file is confirmed absent (R-03). */
    internal fun clearExportTempRecord(cleanupDir: File, txId: String): Boolean {
        val target = File(cleanupDir, "$txId$EXPORT_TEMP_SUFFIX")
        if (!target.exists()) return true
        return VaultStorage.overwriteAndDelete(target, renameAfterZero = false) && !target.exists()
    }

    /**
     * Startup cleanup for any interrupted plaintext exports (local `.tmp_*.part` + exclusively
     * reserved placeholders, plus SAF/MediaStore pending URIs) left behind by a mid-restore crash.
     *
     * Rules (R-01, R-03, R-04, M-06, M-07):
     * - Skips any `txId` currently running in-process ([activeTxIds]).
     * - `ABORTING`: unconditionally deletes `destFile` FIRST, then `tmpFile`.
     * - `PUBLISHED`: NEVER deletes `destFile` or URI; deletes only any leftover `tmpFile`.
     * - `WRITING` (v2): if `tmpFile` exists, deletes `destFile` FIRST, then `tmpFile`. Only if
     *   `tmpFile` is absent AND `destFile.length() == expectedBytes > 0` is `destFile` preserved.
     * - `WRITING` (legacy v1 without `expectedBytes`/`phase`): if `tmpFile` is absent and
     *   `destFile` is non-empty, preserves `destFile` conservatively (reported in `preservedLegacy`).
     */
    fun cleanupInterruptedExportTemps(context: Context): Int =
        cleanupInterruptedExportTempsDetailed(context).resolvedRecords

    internal fun cleanupInterruptedExportTempsDetailed(
        context: Context,
        persistRetryUpdates: Boolean = true,
    ): ExportCleanupSummary {
        val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
        val startWipeGen = VaultStorage.wipeGeneration.get()
        return cleanupInterruptedExportTempsInDirDetailed(
            cleanupDir = dir,
            activeTxIds = activeExportTxIds,
            deleteUri = { uriStr, expectedBytes -> cleanupPendingExportUri(context, uriStr, expectedBytes) },
            persistRetryUpdates = persistRetryUpdates,
            persistUpdate = { d, r ->
                persistExportTempRecord(d, r, context = context, expectedWipeGen = startWipeGen)
            },
        )
    }

    /**
     * Queries the provider explicitly rather than trusting `DocumentFile.exists()` or
     * `openFileDescriptor`'s `FileNotFoundException`/null descriptor (R-04), checks MediaStore
     * `IS_PENDING == 0` (R-03), and conservatively preserves SAF documents whose reported size
     * already matches verified `expectedBytes` (HIGH-03).
     */
    private fun cleanupPendingExportUri(
        context: Context,
        uriString: String,
        expectedBytes: Long = 0L,
    ): UriCleanupOutcome {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            ?: return UriCleanupOutcome.PERMANENTLY_UNAVAILABLE
        return try {
            val isMediaStore = uri.authority == MediaStore.AUTHORITY
            val projection = if (isMediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING)
            } else {
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            }
            val cursor = context.contentResolver.query(uri, projection, null, null, null)
                ?: return UriCleanupOutcome.RETRY_LATER

            val rowState = cursor.use { c ->
                if (!c.moveToFirst()) {
                    return UriCleanupOutcome.DELETED_OR_ABSENT
                }
                if (isMediaStore && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val idx = c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                    if (idx >= 0 && !c.isNull(idx) && c.getInt(idx) == 0) {
                        return UriCleanupOutcome.ALREADY_PUBLISHED
                    }
                } else if (!isMediaStore && expectedBytes > 0L) {
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx) && c.getLong(sizeIdx) == expectedBytes) {
                        return UriCleanupOutcome.ALREADY_PUBLISHED
                    }
                }
                true
            }
            if (!rowState) return UriCleanupOutcome.DELETED_OR_ABSENT

            // Confirmed unpublished row exists — attempt provider deletion.
            val deleted = if (!isMediaStore && DocumentsContract.isDocumentUri(context, uri)) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
            if (deleted) return UriCleanupOutcome.DELETED_OR_ABSENT

            // Re-query to distinguish confirmed absence from rejection/unavailability.
            val verifyCursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?: return UriCleanupOutcome.RETRY_LATER
            verifyCursor.use { c ->
                if (!c.moveToFirst()) UriCleanupOutcome.DELETED_OR_ABSENT else UriCleanupOutcome.RETRY_LATER
            }
        } catch (_: SecurityException) {
            UriCleanupOutcome.PERMANENTLY_UNAVAILABLE
        } catch (_: IllegalArgumentException) {
            UriCleanupOutcome.PERMANENTLY_UNAVAILABLE
        } catch (_: Throwable) {
            UriCleanupOutcome.RETRY_LATER
        }
    }

    internal fun cleanupInterruptedExportTempsInDir(
        cleanupDir: File,
        activeTxIds: Set<String> = activeExportTxIds,
        deleteUri: (String) -> UriCleanupOutcome = { UriCleanupOutcome.DELETED_OR_ABSENT },
    ): Int = cleanupInterruptedExportTempsInDirDetailed(
        cleanupDir = cleanupDir,
        activeTxIds = activeTxIds,
        deleteUri = { uri, _ -> deleteUri(uri) },
    ).resolvedRecords

    internal fun cleanupInterruptedExportTempsInDirDetailed(
        cleanupDir: File,
        activeTxIds: Set<String> = activeExportTxIds,
        deleteUri: (String) -> UriCleanupOutcome,
        nowMs: () -> Long = { System.currentTimeMillis() },
        persistRetryUpdates: Boolean = true,
        persistUpdate: (File, ExportTempRecord) -> File = { d, r -> persistExportTempRecord(d, r) },
    ): ExportCleanupSummary = cleanupInterruptedExportTempsInDirDetailed(
        cleanupDir = cleanupDir,
        activeTxIds = activeTxIds,
        deleteUri = { uri, _ -> deleteUri(uri) },
        nowMs = nowMs,
        persistRetryUpdates = persistRetryUpdates,
        persistUpdate = persistUpdate,
    )

    internal fun cleanupInterruptedExportTempsInDirDetailed(
        cleanupDir: File,
        activeTxIds: Set<String> = activeExportTxIds,
        deleteUri: (String, Long) -> UriCleanupOutcome = { _, _ -> UriCleanupOutcome.DELETED_OR_ABSENT },
        nowMs: () -> Long = { System.currentTimeMillis() },
        persistRetryUpdates: Boolean = true,
        persistUpdate: (File, ExportTempRecord) -> File = { d, r -> persistExportTempRecord(d, r) },
    ): ExportCleanupSummary {
        if (!cleanupDir.exists() || !cleanupDir.isDirectory) return ExportCleanupSummary()
        cleanupDir.listFiles { _, name -> name.endsWith(".writing") && name.contains(EXPORT_TEMP_SUFFIX) }
            ?.forEach { temp ->
                val txId = temp.name.substringBefore(EXPORT_TEMP_SUFFIX)
                if (txId in activeTxIds) return@forEach
                VaultStorage.overwriteAndDelete(temp, renameAfterZero = false)
            }
        val files = cleanupDir.listFiles { _, name -> name.endsWith(EXPORT_TEMP_SUFFIX) }
            ?: return ExportCleanupSummary()
        var cleaned = 0
        var preservedPublished = 0
        var preservedLegacy = 0
        var pendingRetry = 0
        var needsUserAttention = 0
        var abandonedByTtl = 0
        for (file in files) {
            val fileTxId = file.name.removeSuffix(EXPORT_TEMP_SUFFIX)
            if (fileTxId in activeTxIds) continue
            val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
            val plain = when (val dec = VaultEnvelopeCodec.decryptAuxBlobResult(raw, EXPORT_TEMP_PURPOSE)) {
                is VaultEnvelopeCodec.AuxDecryptResult.Plaintext -> dec.bytes
                is VaultEnvelopeCodec.AuxDecryptResult.TransientError -> {
                    // VA-L07: Transient Keystore hiccup — retain journal for next retry.
                    pendingRetry++
                    continue
                }
                is VaultEnvelopeCodec.AuxDecryptResult.InvalidOrCorrupted -> {
                    VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                    continue
                }
            }
            val record = try {
                ExportTempRecord.fromJsonString(String(plain, StandardCharsets.UTF_8))
            } finally {
                plain.fill(0)
            }
            if (record == null) {
                VaultStorage.overwriteAndDelete(file, renameAfterZero = false)
                continue
            }
            if (record.txId in activeTxIds) continue

            val phase = record.phase.ifBlank { EXPORT_PHASE_WRITING }

            // 1) SAF / MediaStore URI export record
            if (record.contentUri.isNotBlank()) {
                if (phase == EXPORT_PHASE_PUBLISHED) {
                    if (VaultStorage.overwriteAndDelete(file, renameAfterZero = false)) {
                        preservedPublished++
                    } else {
                        pendingRetry++
                    }
                    continue
                }
                when (deleteUri(record.contentUri, record.expectedBytes)) {
                    UriCleanupOutcome.DELETED_OR_ABSENT -> {
                        if (VaultStorage.overwriteAndDelete(file, renameAfterZero = false)) {
                            cleaned++
                        } else {
                            pendingRetry++
                        }
                    }
                    UriCleanupOutcome.ALREADY_PUBLISHED -> {
                        if (VaultStorage.overwriteAndDelete(file, renameAfterZero = false)) {
                            preservedPublished++
                        } else {
                            pendingRetry++
                        }
                    }
                    UriCleanupOutcome.PERMANENTLY_UNAVAILABLE -> {
                        // Retain an unresolved-cleanup record so partial plaintext exports never
                        // vanish silently when storage permission is revoked; surface in Vault UI.
                        val anchorCreated = if (record.createdAtMs > 0L) record.createdAtMs else nowMs()
                        if (persistRetryUpdates &&
                            (phase != EXPORT_PHASE_NEEDS_ATTENTION || record.attentionReason != "permission_revoked")
                        ) {
                            runCatching {
                                persistUpdate(
                                    cleanupDir,
                                    record.copy(
                                        phase = EXPORT_PHASE_NEEDS_ATTENTION,
                                        createdAtMs = anchorCreated,
                                        attentionReason = "permission_revoked",
                                    ),
                                )
                            }
                        }
                        needsUserAttention++
                    }
                    UriCleanupOutcome.RETRY_LATER -> {
                        val nextRetries = record.retryCount + 1
                        val anchorCreated = if (record.createdAtMs > 0L) record.createdAtMs else nowMs()
                        val ageMs = (nowMs() - anchorCreated).coerceAtLeast(0L)
                        if (phase == EXPORT_PHASE_NEEDS_ATTENTION ||
                            (nextRetries >= MAX_URI_CLEANUP_RETRIES && ageMs >= MAX_URI_CLEANUP_AGE_MS)
                        ) {
                            // Promote to NEEDS_ATTENTION rather than silently shredding the record
                            // so the user still has an actionable cleanup warning & retry path.
                            if (persistRetryUpdates) {
                                runCatching {
                                    persistUpdate(
                                        cleanupDir,
                                        record.copy(
                                            phase = EXPORT_PHASE_NEEDS_ATTENTION,
                                            retryCount = nextRetries,
                                            createdAtMs = anchorCreated,
                                            attentionReason = record.attentionReason.ifBlank { "retry_limit_exceeded" },
                                        ),
                                    )
                                }
                            }
                            needsUserAttention++
                            abandonedByTtl++
                        } else {
                            if (persistRetryUpdates) {
                                runCatching {
                                    persistUpdate(
                                        cleanupDir,
                                        record.copy(retryCount = nextRetries, createdAtMs = anchorCreated),
                                    )
                                }
                            }
                            pendingRetry++
                        }
                    }
                }
                continue
            }

            // 2) Direct filesystem export record
            val tmpFile = record.tmpPath.takeIf { it.isNotBlank() }?.let { File(it) }
            val destFile = record.reservedDestPath.takeIf { it.isNotBlank() }?.let { File(it) }
            var outcomeType = 0 // 0=cleaned, 1=preservedPublished, 2=preservedLegacy
            val done = when (phase) {
                EXPORT_PHASE_PUBLISHED -> {
                    outcomeType = 1
                    tmpFile == null || !tmpFile.exists() ||
                        VaultStorage.overwriteAndDelete(tmpFile, renameAfterZero = false)
                }
                EXPORT_PHASE_ABORTING, EXPORT_PHASE_NEEDS_ATTENTION -> {
                    val destClean = destFile == null || !destFile.exists() ||
                        VaultStorage.overwriteAndDelete(destFile)
                    val tmpClean = if (destClean) {
                        tmpFile == null || !tmpFile.exists() ||
                            VaultStorage.overwriteAndDelete(tmpFile, renameAfterZero = false)
                    } else {
                        false
                    }
                    destClean && tmpClean
                }
                else -> { // EXPORT_PHASE_WRITING
                    val tmpExists = tmpFile != null && tmpFile.exists()
                    if (tmpExists) {
                        val destClean = destFile == null || !destFile.exists() ||
                            VaultStorage.overwriteAndDelete(destFile)
                        val tmpClean = if (destClean) {
                            VaultStorage.overwriteAndDelete(tmpFile, renameAfterZero = false)
                        } else {
                            false
                        }
                        destClean && tmpClean
                    } else if (record.schemaVersion < ExportTempRecord.CURRENT_EXPORT_RECORD_SCHEMA) {
                        // R-01: Legacy v1 journal has no expectedBytes/phase to prove completion.
                        // If tmpFile is absent and destFile is non-empty, preserve conservatively.
                        if (destFile != null && destFile.exists() && destFile.length() > 0L) {
                            outcomeType = 2
                            true
                        } else {
                            destFile == null || !destFile.exists() || VaultStorage.overwriteAndDelete(destFile)
                        }
                    } else if (
                        destFile != null &&
                        destFile.exists() &&
                        record.expectedBytes > 0L &&
                        destFile.length() == record.expectedBytes
                    ) {
                        // Crash occurred right after atomic renameTo(tmpFile, destFile) before
                        // clearing the journal: destFile matches exact verified plaintext size.
                        outcomeType = 1
                        true
                    } else {
                        // 0-byte reserved placeholder or truncated/mismatched file — remove it.
                        destFile == null || !destFile.exists() || VaultStorage.overwriteAndDelete(destFile)
                    }
                }
            }
            if (done) {
                if (VaultStorage.overwriteAndDelete(file, renameAfterZero = false)) {
                    when (outcomeType) {
                        1 -> preservedPublished++
                        2 -> preservedLegacy++
                        else -> cleaned++
                    }
                } else {
                    pendingRetry++
                }
            } else {
                val nextRetries = record.retryCount + 1
                val anchorCreated = if (record.createdAtMs > 0L) record.createdAtMs else nowMs()
                if (phase == EXPORT_PHASE_NEEDS_ATTENTION || nextRetries >= MAX_URI_CLEANUP_RETRIES) {
                    if (persistRetryUpdates) {
                        runCatching {
                            persistUpdate(
                                cleanupDir,
                                record.copy(
                                    phase = EXPORT_PHASE_NEEDS_ATTENTION,
                                    retryCount = nextRetries,
                                    createdAtMs = anchorCreated,
                                    attentionReason = record.attentionReason.ifBlank { "file_inaccessible" },
                                ),
                            )
                        }
                    }
                    needsUserAttention++
                } else {
                    if (persistRetryUpdates) {
                        runCatching {
                            persistUpdate(
                                cleanupDir,
                                record.copy(retryCount = nextRetries, createdAtMs = anchorCreated),
                            )
                        }
                    }
                    pendingRetry++
                }
            }
        }
        return ExportCleanupSummary(
            cleaned = cleaned,
            preservedPublished = preservedPublished,
            preservedLegacy = preservedLegacy,
            pendingRetry = pendingRetry,
            needsUserAttention = needsUserAttention,
            abandonedByTtl = abandonedByTtl,
        )
    }

    internal fun listUnresolvedExportCleanupsInDir(
        cleanupDir: File,
        activeTxIds: Set<String> = activeExportTxIds,
    ): List<UnresolvedExportCleanupItem> {
        if (!cleanupDir.exists() || !cleanupDir.isDirectory) return emptyList()
        val files = cleanupDir.listFiles { _, name -> name.endsWith(EXPORT_TEMP_SUFFIX) }
            ?: return emptyList()
        val items = mutableListOf<UnresolvedExportCleanupItem>()
        for (file in files) {
            val fileTxId = file.name.removeSuffix(EXPORT_TEMP_SUFFIX)
            if (fileTxId in activeTxIds) continue
            val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
            val dec = VaultEnvelopeCodec.decryptAuxBlobResult(raw, EXPORT_TEMP_PURPOSE)
            val plain = (dec as? VaultEnvelopeCodec.AuxDecryptResult.Plaintext)?.bytes ?: continue
            val record = try {
                ExportTempRecord.fromJsonString(String(plain, StandardCharsets.UTF_8))
            } finally {
                plain.fill(0)
            } ?: continue
            if (record.txId in activeTxIds) continue
            if (record.phase == EXPORT_PHASE_PUBLISHED) continue
            val targetLabel = when {
                record.reservedDestPath.isNotBlank() -> File(record.reservedDestPath).name.ifBlank { record.reservedDestPath }
                record.tmpPath.isNotBlank() -> File(record.tmpPath).name.ifBlank { record.tmpPath }
                record.contentUri.isNotBlank() -> record.contentUri.substringAfterLast('/').substringAfterLast("%2F").ifBlank { "External folder file" }
                else -> "Interrupted export"
            }
            val reasonText = when (record.attentionReason) {
                "permission_revoked" -> "Storage permission revoked — re-grant folder access or remove manually"
                "retry_limit_exceeded" -> "Could not remove partial export after repeated retries"
                "file_inaccessible" -> "External file is currently inaccessible"
                else -> "Pending automatic cleanup of interrupted export"
            }
            items.add(
                UnresolvedExportCleanupItem(
                    txId = record.txId,
                    targetLabel = targetLabel,
                    reason = reasonText,
                    createdAtMs = record.createdAtMs,
                )
            )
        }
        return items.sortedByDescending { it.createdAtMs }
    }

    suspend fun listUnresolvedExportCleanups(context: Context): List<UnresolvedExportCleanupItem> =
        withContext(Dispatchers.IO) {
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext emptyList()
            snap.use { session ->
                if (session.isDecoy || !session.isActive()) return@withContext emptyList()
                val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
                listUnresolvedExportCleanupsInDir(dir)
            }
        }

    suspend fun retryUnresolvedExportCleanups(context: Context): Int = withContext(Dispatchers.IO) {
        val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext 0
        snap.use { session ->
            if (session.isDecoy || !session.isActive()) return@withContext 0
            cleanupInterruptedExportTempsDetailed(context, persistRetryUpdates = true).cleaned
        }
    }

    suspend fun dismissUnresolvedExportCleanup(context: Context, txId: String): Boolean =
        withContext(Dispatchers.IO) {
            val snap = VaultSessionManager.snapshotOrNull() ?: return@withContext false
            snap.use { session ->
                if (session.isDecoy || !session.isActive()) return@withContext false
                val dir = VaultStorage.pendingCleanupDir(context, createIfMissing = false)
                clearExportTempRecord(dir, txId)
            }
        }

    /**
     * Unified SAF / MediaStore URI export state machine (R-03, R-06):
     * 1. Persists `WRITING` journal before writing any plaintext.
     * 2. Decrypts & syncs payload, verifies active session, invokes provider publication ([publishUri]).
     * 3. Durably persists `PUBLISHED` BEFORE returning (preventing subsequent recovery from ever
     *    deleting a completed export even if journal removal fails!).
     * 4. Attempts verified journal removal via [clearRecordImpl].
     */
    internal fun executeUriExport(
        cleanupDir: File,
        contentUri: String,
        expectedBytes: Long,
        isCancelled: () -> Boolean,
        writePayload: () -> Unit,
        publishUri: () -> Unit,
        deleteUri: () -> Boolean,
        persistRecordImpl: (File, ExportTempRecord) -> File = { d, r -> persistExportTempRecord(d, r) },
        clearRecordImpl: (File, String) -> Boolean = ::clearExportTempRecord,
    ): String {
        val txId = UUID.randomUUID().toString()
        activeExportTxIds.add(txId)
        // HIGH-03: Track publication separately from durable journal recording so a failure while
        // writing PUBLISHED NEVER invokes `deleteUri()` on an already-published user file, while
        // still throwing so the caller keeps the encrypted Vault copy intact.
        var uriPublished = false
        try {
            val writingRecord = ExportTempRecord(
                txId = txId,
                contentUri = contentUri,
                phase = EXPORT_PHASE_WRITING,
                expectedBytes = expectedBytes,
            )
            try {
                persistRecordImpl(cleanupDir, writingRecord)
            } catch (t: Throwable) {
                runCatching { deleteUri() }
                throw ExportJournalException("Failed to persist URI export recovery journal", t)
            }

            writePayload()
            if (isCancelled()) throw IOException("Vault locked before export commit")
            publishUri()
            uriPublished = true

            // R-03: Persist PUBLISHED BEFORE returning so failed journal deletion or a crash right
            // before deletion can never cause startup recovery to delete the user's completed export.
            try {
                persistRecordImpl(cleanupDir, writingRecord.copy(phase = EXPORT_PHASE_PUBLISHED))
            } catch (t: Throwable) {
                throw ExportJournalException("Export published, but failed to record durable journal state", t)
            }
            runCatching { clearRecordImpl(cleanupDir, txId) }
            return txId
        } catch (t: Throwable) {
            if (!uriPublished && t !is ExportJournalException) {
                runCatching {
                    persistRecordImpl(
                        cleanupDir,
                        ExportTempRecord(
                            txId = txId,
                            contentUri = contentUri,
                            phase = EXPORT_PHASE_ABORTING,
                            expectedBytes = expectedBytes,
                        )
                    )
                }
                val deleted = runCatching { deleteUri() }.getOrDefault(false)
                if (deleted) clearRecordImpl(cleanupDir, txId)
            }
            throw t
        } finally {
            activeExportTxIds.remove(txId)
        }
    }

    private fun copyFileWithSync(
        src: File,
        dst: File,
        isCancelled: () -> Boolean = { false },
    ) {
        if (isCancelled()) throw IOException("Vault locked during export copy")
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { fos ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) throw IOException("Vault locked during export copy")
                    val n = input.read(buf)
                    if (n <= 0) break
                    if (isCancelled()) throw IOException("Vault locked during export copy")
                    fos.write(buf, 0, n)
                }
                fos.flush()
                VaultStorage.syncFileDescriptor(fos.fd, allowUnsupported = false)
            }
        }
    }

    private fun decryptToContentUriWithSync(
        context: Context,
        uri: Uri,
        videoFile: File,
        itemRoot: ByteArray,
        uuid: String,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "w") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { fos ->
                    val bos = BufferedOutputStream(fos, 64 * 1024)
                    VaultFileCipher.decryptToStream(
                        file = videoFile,
                        rootKey = itemRoot,
                        uuid = uuid,
                        output = bos,
                        onProgress = onProgress,
                        isCancelled = isCancelled,
                    )
                    bos.flush()
                    VaultStorage.syncFileDescriptor(descriptor.fileDescriptor, allowUnsupported = true)
                }
            }
        } else {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                val bos = BufferedOutputStream(out, 64 * 1024)
                VaultFileCipher.decryptToStream(
                    file = videoFile,
                    rootKey = itemRoot,
                    uuid = uuid,
                    output = bos,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                )
                bos.flush()
                if (out is FileOutputStream) {
                    VaultStorage.syncFileDescriptor(out.fd, allowUnsupported = true)
                }
            } ?: throw IOException("Could not open destination document stream")
        }
    }

    /**
     * Exclusively reserves a destination file via atomic `File.createNewFile()` (`O_CREAT | O_EXCL`),
     * mandates an encrypted recovery journal before decrypting plaintext (M-05), flushes and fsyncs
     * the output (H-02), and transitions deterministically across `WRITING` → `PUBLISHED`/`ABORTING`
     * while tracking [activeExportTxIds] against startup recovery overlap (M-06, M-07).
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
        renameImpl: (File, File) -> Boolean = { src, dst -> VaultStorage.atomicReplaceFile(src, dst) },
        copyFallbackImpl: (File, File) -> Unit = { src, dst -> copyFileWithSync(src, dst, isCancelled) },
        persistRecordImpl: (File, ExportTempRecord) -> File = { d, r -> persistExportTempRecord(d, r) },
        syncTmpFdImpl: (FileDescriptor) -> Unit = { fd ->
            VaultStorage.syncFileDescriptor(fd, allowUnsupported = false)
        },
        afterPublishBeforeJournalClear: () -> Unit = {},
        afterDestDeletedInCatch: () -> Unit = {},
        onPublished: (File) -> Unit = {},
    ): File {
        val expectedBytes = VaultHeader.readAndVerify(videoFile, itemRoot).payloadLength
        val txId = UUID.randomUUID().toString()
        activeExportTxIds.add(txId)
        var destFile: File? = null
        var tmpFile: File? = null
        var published = false
        try {
            val reserved = reserveUniqueFile(candidateDir, preferredName)
            destFile = reserved
            val opaqueTag = VaultCryptoPrimitives.randomBytes(6).joinToString("") { "%02x".format(it) }
            val tmp = File(candidateDir, ".tmp_${opaqueTag}.part")
            tmpFile = tmp

            val writingRecord = ExportTempRecord(
                txId = txId,
                tmpPath = tmp.absolutePath,
                reservedDestPath = reserved.absolutePath,
                phase = EXPORT_PHASE_WRITING,
                expectedBytes = expectedBytes,
            )
            // M-05: Journal persistence is mandatory before writing any plaintext.
            try {
                persistRecordImpl(cleanupDir, writingRecord)
            } catch (t: Throwable) {
                runCatching { reserved.delete() }
                throw ExportJournalException("Failed to persist export recovery journal", t)
            }

            FileOutputStream(tmp).use { fos ->
                val bos = BufferedOutputStream(fos, 64 * 1024)
                VaultFileCipher.decryptToStream(
                    file = videoFile,
                    rootKey = itemRoot,
                    uuid = uuid,
                    output = bos,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                )
                bos.flush()
                syncTmpFdImpl(fos.fd)
            }
            if (isCancelled()) {
                throw IOException("Vault locked before export publication")
            }

            val renamedAtomically = renameImpl(tmp, reserved)
            if (renamedAtomically) {
                VaultStorage.syncParentDirectoryBestEffort(candidateDir)
                if (!reserved.exists() || reserved.length() != expectedBytes || (expectedBytes > 0L && reserved.length() <= 0L)) {
                    throw IOException("Restored file verification failed")
                }
                published = true
                afterPublishBeforeJournalClear()
                if (!clearExportTempRecord(cleanupDir, txId)) {
                    runCatching {
                        persistRecordImpl(cleanupDir, writingRecord.copy(phase = EXPORT_PHASE_PUBLISHED))
                    }
                }
            } else {
                copyFallbackImpl(tmp, reserved)
                if (isCancelled()) {
                    throw IOException("Vault locked before export publication")
                }
                VaultStorage.syncParentDirectoryBestEffort(candidateDir)
                if (!reserved.exists() || reserved.length() != expectedBytes || (expectedBytes > 0L && reserved.length() <= 0L)) {
                    throw IOException("Restored file verification failed")
                }
                if (isCancelled()) {
                    throw IOException("Vault locked before export publication")
                }
                // M-06: Persist PUBLISHED before deleting tmpFile so a crash between publication
                // and tmpFile cleanup preserves destFile and sweeps only tmpFile on next startup.
                persistRecordImpl(cleanupDir, writingRecord.copy(phase = EXPORT_PHASE_PUBLISHED))
                published = true
                afterPublishBeforeJournalClear()
                val tmpClean = VaultStorage.overwriteAndDelete(tmp, renameAfterZero = false)
                if (tmpClean) {
                    clearExportTempRecord(cleanupDir, txId)
                }
            }
            runCatching { onPublished(reserved) }
            return reserved
        } catch (t: Throwable) {
            if (!published) {
                val d = destFile
                val tmp = tmpFile
                if (d != null && tmp != null && t !is ExportJournalException) {
                    runCatching {
                        persistRecordImpl(
                            cleanupDir,
                            ExportTempRecord(
                                txId = txId,
                                tmpPath = tmp.absolutePath,
                                reservedDestPath = d.absolutePath,
                                phase = EXPORT_PHASE_ABORTING,
                                expectedBytes = expectedBytes,
                            )
                        )
                    }
                    // M-06 / VA-M17: Always delete partial destFile FIRST (bounded head+tail shred
                    // for multi-GB media) and only delete tmpFile once destFile is confirmed gone.
                    val destClean = VaultStorage.shredMediaHeadAndTailAndDelete(d)
                    afterDestDeletedInCatch()
                    val tmpClean = if (destClean) {
                        VaultStorage.shredMediaHeadAndTailAndDelete(tmp, renameAfterZero = false)
                    } else {
                        false
                    }
                    if (destClean && tmpClean) {
                        clearExportTempRecord(cleanupDir, txId)
                    }
                }
            }
            throw t
        } finally {
            activeExportTxIds.remove(txId)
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
        var lastError: Throwable? = null

        for (candidateDir in candidates) {
            val startWipeGen = VaultStorage.wipeGeneration.get()
            val result = runCatching {
                executeDirectExportToDir(
                    candidateDir = candidateDir,
                    cleanupDir = cleanupDir,
                    videoFile = videoFile,
                    itemRoot = itemRoot,
                    uuid = uuid,
                    preferredName = preferredName,
                    isCancelled = { !session.isActive() },
                    onProgress = onProgress,
                    persistRecordImpl = { d, r ->
                        persistExportTempRecord(d, r, context = context, expectedWipeGen = startWipeGen)
                    },
                    onPublished = { publishedFile ->
                        FileUtil.scanMedia(listOf(publishedFile.absolutePath), context)
                    },
                )
            }
            val exported = result.getOrNull()
            if (exported != null) {
                return exported.absolutePath to candidateDir.absolutePath
            }
            val err = result.exceptionOrNull()
            if (err is ExportJournalException) throw err
            if (err != null) lastError = err
            if (!session.isActive()) {
                throw IOException("Vault locked during restore")
            }
        }

        // Scoped storage fallback (Android 10+ when direct File API fails on external dirs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val expectedBytes = VaultHeader.readAndVerify(videoFile, itemRoot).payloadLength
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
            val startWipeGen = VaultStorage.wipeGeneration.get()
            executeUriExport(
                cleanupDir = cleanupDir,
                contentUri = itemUri.toString(),
                expectedBytes = expectedBytes,
                isCancelled = { !session.isActive() },
                writePayload = {
                    decryptToContentUriWithSync(
                        context = context,
                        uri = itemUri,
                        videoFile = videoFile,
                        itemRoot = itemRoot,
                        uuid = uuid,
                        onProgress = onProgress,
                        isCancelled = { !session.isActive() },
                    )
                },
                publishUri = {
                    val publish = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    val updated = context.contentResolver.update(itemUri, publish, null, null)
                    if (updated <= 0) {
                        throw IOException("MediaStore failed to publish restored video (updated=$updated)")
                    }
                },
                deleteUri = {
                    context.contentResolver.delete(itemUri, null, null) > 0
                },
                persistRecordImpl = { d, r ->
                    persistExportTempRecord(d, r, context = context, expectedWipeGen = startWipeGen)
                },
            )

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
        }

        throw IOException(
            lastError?.message ?: "Storage permission denied when restoring to ${dir.absolutePath}",
            lastError,
        )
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
        return VaultStorage.sanitizeExportFileName(
            rawName = raw,
            fallbackTitle = meta.title,
            mimeType = meta.mimeType,
        )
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
     * with strict filename sanitization and canonical parent confinement (VA-H11, M-04) so traversal
     * segments or SAF document prefixes can never escape [dir].
     */
    internal fun reserveUniqueFile(dir: File, preferredName: String): File {
        dir.mkdirs()
        if (!dir.exists() || !dir.isDirectory) {
            throw IOException("Directory unavailable: ${dir.absolutePath}")
        }
        val canonicalDir = dir.canonicalFile
        val safeName = VaultStorage.sanitizeExportFileName(preferredName, fallbackTitle = "Private Video", mimeType = "video/mp4")
        fun tryReserve(name: String): File? {
            val candidate = File(canonicalDir, name)
            if (candidate.canonicalFile.parentFile != canonicalDir) {
                throw SecurityException("Rejected path traversal export target")
            }
            return if (runCatching { candidate.createNewFile() }.getOrDefault(false)) candidate else null
        }
        tryReserve(safeName)?.let { return it }
        val dot = safeName.lastIndexOf('.')
        val base = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            tryReserve("$base ($counter)$ext")?.let { return it }
            counter++
        }
        val fallback = "${base}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}$ext"
        tryReserve(fallback)?.let { return it }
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

    /**
     * HIGH-10: Only re-registers a restored video into public Room `history` when it explicitly
     * originated from public Downloads History (`fromDownloadHistory == true`, Flow B). Direct-to-
     * Vault, Confidential Browser, and Observe downloads must NEVER write private `sourceUrl` or
     * `thumbUrl` into public Room `history` on export.
     */
    internal fun shouldRestoreToDownloadHistory(meta: VaultItemMeta, @Suppress("UNUSED_PARAMETER") restoredPath: String): Boolean =
        meta.fromDownloadHistory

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
