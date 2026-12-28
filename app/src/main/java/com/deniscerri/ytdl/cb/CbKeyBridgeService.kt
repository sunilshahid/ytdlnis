package com.deniscerri.ytdl.cb

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Non-exported Main-Process Binder service providing zero-disk, RAM-only cross-process handoff
 * between YTDLnis's main process and the isolated `:cb` Confidential Browser process.
 *
 * Security invariants:
 * - `android:exported="false"` AND every transaction enforces `Binder.getCallingUid() == Process.myUid()`.
 * - Raw Vault DEK NEVER leaves the main process — only an HKDF-derived 32-byte Browser Data Key
 *   (BDK) is handed over via a single-use, 10-second expiring token.
 * - `Intent` extras NEVER carry raw key bytes, cookies, or URLs.
 * - Locking or wiping Private Vault immediately wipes all pending tokens and pushes a `oneway`
 *   lock notification to `:cb` so the browser burns/locks immediately.
 */
class CbKeyBridgeService : Service() {

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (getCallingUid() != Process.myUid()) {
                throw SecurityException("Cross-UID access to CbKeyBridgeService denied")
            }
            return when (code) {
                TRANSACT_CLAIM_LINKED_SESSION -> {
                    data.enforceInterface(DESCRIPTOR)
                    val token = data.readString().orEmpty()
                    val claimed = consumeLinkedHandoff(token)
                    reply?.writeNoException()
                    if (claimed == null) {
                        reply?.writeInt(0)
                    } else {
                        try {
                            reply?.writeInt(1)
                            reply?.writeByteArray(claimed.bdk)
                            reply?.writeInt(if (claimed.isDecoy) 1 else 0)
                            reply?.writeString(claimed.ingestPublicKeyB64)
                            reply?.writeInt(claimed.theftSensitivity.ordinal)
                        } finally {
                            claimed.bdk.fill(0)
                        }
                    }
                    true
                }

                TRANSACT_QUERY_VAULT_STATUS -> {
                    data.enforceInterface(DESCRIPTOR)
                    val initialized = VaultRepository.isInitialized(applicationContext)
                    val unlocked = VaultSessionManager.isUnlocked.value
                    val stealth = VaultRepository.isStealthEnabled(applicationContext)
                    val ingestPubKey = VaultRepository.loadEnvelopeOrNull(applicationContext)?.ingestPublicKeyB64
                    reply?.writeNoException()
                    reply?.writeInt(if (initialized) 1 else 0)
                    reply?.writeInt(if (unlocked) 1 else 0)
                    reply?.writeInt(if (stealth) 1 else 0)
                    reply?.writeString(ingestPubKey)
                    true
                }

                TRANSACT_REGISTER_LOCK_CALLBACK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val callbackBinder = data.readStrongBinder()
                    val lockVaultOnDeath = data.readInt() == 1
                    if (callbackBinder != null) {
                        registerRemoteLockCallback(callbackBinder, lockVaultOnDeath)
                    }
                    reply?.writeNoException()
                    true
                }

                TRANSACT_UNREGISTER_LOCK_CALLBACK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val callbackBinder = data.readStrongBinder()
                    if (callbackBinder != null) {
                        unregisterRemoteLockCallback(callbackBinder)
                    }
                    reply?.writeNoException()
                    true
                }

                TRANSACT_STAGE_SETUP_SETTINGS -> {
                    data.enforceInterface(DESCRIPTOR)
                    val json = data.readString()
                    synchronized(handoffLock) {
                        stagedSetupSettingsJson = json?.takeIf { it.isNotBlank() }
                    }
                    reply?.writeNoException()
                    true
                }

                TRANSACT_CLAIM_SETUP_SETTINGS -> {
                    data.enforceInterface(DESCRIPTOR)
                    val claimedJson = synchronized(handoffLock) {
                        val v = stagedSetupSettingsJson
                        stagedSetupSettingsJson = null
                        v
                    }
                    reply?.writeNoException()
                    reply?.writeString(claimedJson)
                    true
                }

                TRANSACT_ENQUEUE_DOWNLOAD -> {
                    data.enforceInterface(DESCRIPTOR)
                    val url = data.readString().orEmpty()
                    val title = data.readString().orEmpty()
                    val toVault = data.readInt() == 1
                    val quality = data.readInt()
                    val audioOnly = data.readInt() == 1
                    val cookieHeader = data.readString()
                    val netscapeCookies = data.readString()
                    val userAgent = data.readString()
                    val referer = data.readString()
                    val directStreamUrl = data.readString()
                    val container = data.readString()
                    val openFullDownloader = data.readInt() == 1
                    val selectedFormatId = data.readString()
                    val selectedAudioFormatId = data.readString()
                    val accepted = downloadDispatchHandler?.invoke(
                        CbDownloadDispatchRequest(
                            context = applicationContext,
                            pageUrl = url,
                            title = title,
                            destinationVault = toVault,
                            quality = quality,
                            audioOnly = audioOnly,
                            cookieHeader = cookieHeader,
                            netscapeCookies = netscapeCookies,
                            userAgent = userAgent,
                            referer = referer,
                            directStreamUrl = directStreamUrl,
                            container = container,
                            openFullDownloader = openFullDownloader,
                            selectedFormatId = selectedFormatId,
                            selectedAudioFormatId = selectedAudioFormatId,
                        )
                    ) ?: false
                    reply?.writeNoException()
                    reply?.writeInt(if (accepted) 1 else 0)
                    true
                }

                TRANSACT_LOCK_LINKED_VAULT -> {
                    data.enforceInterface(DESCRIPTOR)
                    VaultSessionManager.lockAndZeroize()
                    reply?.writeNoException()
                    true
                }

                TRANSACT_FETCH_MEDIA_INFO -> {
                    data.enforceInterface(DESCRIPTOR)
                    val url = data.readString().orEmpty()
                    val netscapeCookies = data.readString()
                    val userAgent = data.readString()
                    val referer = data.readString()
                    val result = mediaFetchHandler?.invoke(
                        CbMediaFetchRequest(
                            context = applicationContext,
                            url = url,
                            netscapeCookies = netscapeCookies,
                            userAgent = userAgent,
                            referer = referer,
                        )
                    ) ?: CbMediaFetchResult(ok = false, errorMessage = "Media fetch handler unavailable")
                    reply?.writeNoException()
                    reply?.writeInt(if (result.ok) 1 else 0)
                    reply?.writeString(result.jsonMeta)
                    reply?.writeByteArray(result.thumbnailBytes)
                    reply?.writeString(result.errorMessage)
                    true
                }

                else -> super.onTransact(code, data, reply, flags)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    data class CbDownloadDispatchRequest(
        val context: Context,
        val pageUrl: String,
        val title: String,
        val destinationVault: Boolean,
        val quality: Int,
        val audioOnly: Boolean,
        val cookieHeader: String?,
        val netscapeCookies: String?,
        val userAgent: String?,
        val referer: String?,
        val directStreamUrl: String?,
        val container: String?,
        val openFullDownloader: Boolean = false,
        val selectedFormatId: String? = null,
        val selectedAudioFormatId: String? = null,
    )

    data class CbMediaFetchRequest(
        val context: Context,
        val url: String,
        val netscapeCookies: String?,
        val userAgent: String?,
        val referer: String?,
    )

    data class CbMediaFetchResult(
        val ok: Boolean,
        val jsonMeta: String? = null,
        val thumbnailBytes: ByteArray? = null,
        val errorMessage: String? = null,
    )

    data class ClaimedLinkedSession(
        val bdk: ByteArray,
        val isDecoy: Boolean,
        val ingestPublicKeyB64: String?,
        val theftSensitivity: VaultTheftSensitivity,
    )

    data class VaultBridgeStatus(
        val initialized: Boolean,
        val unlocked: Boolean,
        val stealthEnabled: Boolean,
        val ingestPublicKeyB64: String?,
    )

    private class PendingHandoff(
        val bdk: ByteArray,
        val isDecoy: Boolean,
        val ingestPublicKeyB64: String?,
        val theftSensitivity: VaultTheftSensitivity,
        val expiresAtElapsedMs: Long,
    )

    companion object {
        const val DESCRIPTOR = "com.deniscerri.ytdl.cb.ICbKeyBridge"
        const val CALLBACK_DESCRIPTOR = "com.deniscerri.ytdl.cb.ICbLockCallback"
        const val TRANSACT_CLAIM_LINKED_SESSION = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TRANSACT_QUERY_VAULT_STATUS = IBinder.FIRST_CALL_TRANSACTION + 2
        const val TRANSACT_REGISTER_LOCK_CALLBACK = IBinder.FIRST_CALL_TRANSACTION + 3
        const val TRANSACT_UNREGISTER_LOCK_CALLBACK = IBinder.FIRST_CALL_TRANSACTION + 4
        const val TRANSACT_ENQUEUE_DOWNLOAD = IBinder.FIRST_CALL_TRANSACTION + 5
        const val TRANSACT_STAGE_SETUP_SETTINGS = IBinder.FIRST_CALL_TRANSACTION + 6
        const val TRANSACT_CLAIM_SETUP_SETTINGS = IBinder.FIRST_CALL_TRANSACTION + 7
        const val TRANSACT_LOCK_LINKED_VAULT = IBinder.FIRST_CALL_TRANSACTION + 8
        const val TRANSACT_FETCH_MEDIA_INFO = IBinder.FIRST_CALL_TRANSACTION + 9
        const val CALLBACK_ON_VAULT_LOCKED = IBinder.FIRST_CALL_TRANSACTION + 1

        private const val HANDOFF_TTL_MS = 10_000L
        private const val HANDOFF_WATCHDOG_MS = 12_000L

        private class RegisteredLockCallback(
            @Volatile var lockVaultOnDeath: Boolean,
            val deathRecipient: IBinder.DeathRecipient,
        )

        private val handoffLock = Any()
        private val pendingHandoffs = LinkedHashMap<String, PendingHandoff>()
        private val remoteLockCallbacks = ConcurrentHashMap<IBinder, RegisteredLockCallback>()
        private var stagedSetupSettingsJson: String? = null
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
        private var handoffWatchdogRunnable: Runnable? = null

        @Volatile
        private var vaultLockHookRegistered = false

        @Volatile
        var downloadDispatchHandler: ((CbDownloadDispatchRequest) -> Boolean)? = null

        @Volatile
        var mediaFetchHandler: ((CbMediaFetchRequest) -> CbMediaFetchResult)? = null

        private fun ensureVaultLockHookRegistered() {
            if (vaultLockHookRegistered) return
            synchronized(handoffLock) {
                if (vaultLockHookRegistered) return
                vaultLockHookRegistered = true
                VaultSessionManager.setLinkedCbSessionPredicate {
                    hasActiveLinkedSessionOrPendingHandoff()
                }
                VaultSessionManager.registerOnLockListener {
                    purgeAllPendingHandoffs()
                    notifyRemoteLockCallbacks()
                }
            }
        }

        /**
         * Returns true iff a fresh unexpired linked handoff token is waiting for `:cb` to bind OR
         * at least one live death-linked `:cb` session callback is currently registered.
         */
        fun hasActiveLinkedSessionOrPendingHandoff(): Boolean {
            if (remoteLockCallbacks.isNotEmpty()) return true
            val nowElapsed = SystemClock.elapsedRealtime()
            synchronized(handoffLock) {
                pruneExpiredLocked(nowElapsed)
                return pendingHandoffs.isNotEmpty()
            }
        }

        /**
         * Derives a scoped Browser Data Key (BDK) from the active Vault session in the main
         * process and registers a single-use 10-second RAM token for `:cb` to claim over Binder.
         * Returns `null` if Private Vault is currently locked.
         *
         * When [lockVaultOnExpire] is true (e.g. Vault unlocked strictly to launch Private Browser),
         * arms a bounded watchdog so if `:cb` fails to bind and register its death-linked callback
         * before expiry, the main-process Vault locks automatically instead of remaining unlocked.
         */
        fun issueLinkedHandoffToken(
            context: Context,
            lockVaultOnExpire: Boolean = false,
        ): String? {
            ensureVaultLockHookRegistered()
            val snapshot = VaultSessionManager.snapshotOrNull() ?: return null
            val bdk = try {
                snapshot.withActiveLease { dek ->
                    CbCryptoEngine.deriveLinkedBdk(dek, snapshot.isDecoy)
                }
            } catch (_: Throwable) {
                return null
            } finally {
                snapshot.close()
            }

            val env = VaultRepository.loadEnvelopeOrNull(context)
            val tokenBytes = VaultCryptoPrimitives.randomBytes(32)
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
            tokenBytes.fill(0)

            val nowElapsed = SystemClock.elapsedRealtime()
            synchronized(handoffLock) {
                pruneExpiredLocked(nowElapsed)
                // Re-check Vault is still unlocked before storing handoff
                if (!VaultSessionManager.isUnlocked.value) {
                    bdk.fill(0)
                    return null
                }
                pendingHandoffs[token] = PendingHandoff(
                    bdk = bdk,
                    isDecoy = snapshot.isDecoy,
                    ingestPublicKeyB64 = env?.ingestPublicKeyB64,
                    theftSensitivity = CbStorage.loadPublicMeta(context).theftSensitivity,
                    expiresAtElapsedMs = nowElapsed + HANDOFF_TTL_MS,
                )
                if (lockVaultOnExpire) {
                    handoffWatchdogRunnable?.let { runCatching { mainHandler.removeCallbacks(it) } }
                    val watchdog = Runnable {
                        val shouldLock = synchronized(handoffLock) {
                            pruneExpiredLocked(SystemClock.elapsedRealtime())
                            pendingHandoffs.isEmpty() && remoteLockCallbacks.isEmpty()
                        }
                        if (shouldLock && VaultSessionManager.isUnlocked.value) {
                            VaultSessionManager.lockAndZeroize()
                        }
                    }
                    handoffWatchdogRunnable = watchdog
                    runCatching { mainHandler.postDelayed(watchdog, HANDOFF_WATCHDOG_MS) }
                }
            }
            return token
        }

        private fun consumeLinkedHandoff(token: String): ClaimedLinkedSession? {
            if (token.isBlank()) return null
            val nowElapsed = SystemClock.elapsedRealtime()
            synchronized(handoffLock) {
                pruneExpiredLocked(nowElapsed)
                val entry = pendingHandoffs.remove(token) ?: return null
                if (!VaultSessionManager.isUnlocked.value) {
                    entry.bdk.fill(0)
                    return null
                }
                return ClaimedLinkedSession(
                    bdk = entry.bdk,
                    isDecoy = entry.isDecoy,
                    ingestPublicKeyB64 = entry.ingestPublicKeyB64,
                    theftSensitivity = entry.theftSensitivity,
                )
            }
        }

        private fun pruneExpiredLocked(nowElapsed: Long) {
            val it = pendingHandoffs.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowElapsed > entry.value.expiresAtElapsedMs) {
                    entry.value.bdk.fill(0)
                    it.remove()
                }
            }
        }

        fun purgeAllPendingHandoffs() {
            synchronized(handoffLock) {
                handoffWatchdogRunnable?.let { runCatching { mainHandler.removeCallbacks(it) } }
                handoffWatchdogRunnable = null
                pendingHandoffs.values.forEach { it.bdk.fill(0) }
                pendingHandoffs.clear()
                stagedSetupSettingsJson = null
            }
        }

        private fun registerRemoteLockCallback(callback: IBinder, lockVaultOnDeath: Boolean) {
            ensureVaultLockHookRegistered()
            synchronized(handoffLock) {
                handoffWatchdogRunnable?.let { runCatching { mainHandler.removeCallbacks(it) } }
                handoffWatchdogRunnable = null
            }
            val existing = remoteLockCallbacks[callback]
            if (existing != null) {
                existing.lockVaultOnDeath = lockVaultOnDeath
                return
            }
            val recipient = IBinder.DeathRecipient {
                val removed = remoteLockCallbacks.remove(callback)
                // If `:cb` crashes or is killed by the OS while owning a linked unlock
                // session, immediately lock and zeroize the main-process Vault so it
                // can never remain silently unlocked.
                if (removed?.lockVaultOnDeath == true) {
                    VaultSessionManager.lockAndZeroize()
                }
            }
            val record = RegisteredLockCallback(
                lockVaultOnDeath = lockVaultOnDeath,
                deathRecipient = recipient,
            )
            if (remoteLockCallbacks.putIfAbsent(callback, record) != null) {
                remoteLockCallbacks[callback]?.let { it.lockVaultOnDeath = lockVaultOnDeath }
                return
            }
            try {
                callback.linkToDeath(recipient, 0)
            } catch (_: Throwable) {
                // `:cb` died before death-link completed — clean up and lock Vault immediately.
                val removed = remoteLockCallbacks.remove(callback)
                if (removed?.lockVaultOnDeath == true || lockVaultOnDeath) {
                    VaultSessionManager.lockAndZeroize()
                }
            }
        }

        private fun unregisterRemoteLockCallback(callback: IBinder) {
            val removed = remoteLockCallbacks.remove(callback)
            if (removed != null) {
                runCatching { callback.unlinkToDeath(removed.deathRecipient, 0) }
            }
        }

        private fun notifyRemoteLockCallbacks() {
            for (cb in remoteLockCallbacks.keys) {
                val data = Parcel.obtain()
                try {
                    data.writeInterfaceToken(CALLBACK_DESCRIPTOR)
                    cb.transact(CALLBACK_ON_VAULT_LOCKED, data, null, IBinder.FLAG_ONEWAY)
                } catch (_: Throwable) {
                    remoteLockCallbacks.remove(cb)
                } finally {
                    data.recycle()
                }
            }
        }

        // --- Client helpers invoked from `:cb` process ---

        fun clientClaimLinkedSession(remote: IBinder, token: String): ClaimedLinkedSession? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(token)
                remote.transact(TRANSACT_CLAIM_LINKED_SESSION, data, reply, 0)
                reply.readException()
                if (reply.readInt() == 0) {
                    null
                } else {
                    val bdk = reply.createByteArray() ?: return null
                    val isDecoy = reply.readInt() == 1
                    val ingestPubKey = reply.readString()
                    val sensOrd = reply.readInt()
                    val sens = VaultTheftSensitivity.entries.getOrNull(sensOrd)
                        ?: VaultTheftSensitivity.BALANCED
                    ClaimedLinkedSession(bdk, isDecoy, ingestPubKey, sens)
                }
            } catch (_: Throwable) {
                null
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientQueryVaultStatus(remote: IBinder): VaultBridgeStatus? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                remote.transact(TRANSACT_QUERY_VAULT_STATUS, data, reply, 0)
                reply.readException()
                VaultBridgeStatus(
                    initialized = reply.readInt() == 1,
                    unlocked = reply.readInt() == 1,
                    stealthEnabled = reply.readInt() == 1,
                    ingestPublicKeyB64 = reply.readString(),
                )
            } catch (_: Throwable) {
                null
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientRegisterLockCallback(
            remote: IBinder,
            localCallback: IBinder,
            lockVaultOnDeath: Boolean = false,
        ) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeStrongBinder(localCallback)
                data.writeInt(if (lockVaultOnDeath) 1 else 0)
                remote.transact(TRANSACT_REGISTER_LOCK_CALLBACK, data, reply, 0)
                reply.readException()
            } catch (_: Throwable) {
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientUnregisterLockCallback(remote: IBinder, localCallback: IBinder) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeStrongBinder(localCallback)
                remote.transact(TRANSACT_UNREGISTER_LOCK_CALLBACK, data, reply, 0)
                reply.readException()
            } catch (_: Throwable) {
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientStageSetupSettings(remote: IBinder, settingsJson: String) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(settingsJson)
                remote.transact(TRANSACT_STAGE_SETUP_SETTINGS, data, reply, 0)
                reply.readException()
            } catch (_: Throwable) {
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientClaimSetupSettings(remote: IBinder): String? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                remote.transact(TRANSACT_CLAIM_SETUP_SETTINGS, data, reply, 0)
                reply.readException()
                reply.readString()
            } catch (_: Throwable) {
                null
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientEnqueueDownload(
            remote: IBinder,
            url: String,
            title: String,
            toVault: Boolean,
            quality: Int,
            audioOnly: Boolean,
            cookieHeader: String?,
            netscapeCookies: String?,
            userAgent: String?,
            referer: String?,
            directStreamUrl: String?,
            container: String?,
            openFullDownloader: Boolean = false,
            selectedFormatId: String? = null,
            selectedAudioFormatId: String? = null,
        ): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(url)
                data.writeString(title)
                data.writeInt(if (toVault) 1 else 0)
                data.writeInt(quality)
                data.writeInt(if (audioOnly) 1 else 0)
                data.writeString(cookieHeader)
                data.writeString(netscapeCookies)
                data.writeString(userAgent)
                data.writeString(referer)
                data.writeString(directStreamUrl)
                data.writeString(container)
                data.writeInt(if (openFullDownloader) 1 else 0)
                data.writeString(selectedFormatId)
                data.writeString(selectedAudioFormatId)
                remote.transact(TRANSACT_ENQUEUE_DOWNLOAD, data, reply, 0)
                reply.readException()
                reply.readInt() == 1
            } catch (_: Throwable) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }

        fun clientLockLinkedVault(remote: IBinder) {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                remote.transact(TRANSACT_LOCK_LINKED_VAULT, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
            } finally {
                data.recycle()
            }
        }

        fun clientFetchMediaInfo(
            remote: IBinder,
            url: String,
            netscapeCookies: String?,
            userAgent: String?,
            referer: String?,
        ): CbMediaFetchResult {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(url)
                data.writeString(netscapeCookies)
                data.writeString(userAgent)
                data.writeString(referer)
                remote.transact(TRANSACT_FETCH_MEDIA_INFO, data, reply, 0)
                reply.readException()
                val ok = reply.readInt() == 1
                val jsonMeta = reply.readString()
                val thumbBytes = reply.createByteArray()
                val errMsg = reply.readString()
                CbMediaFetchResult(
                    ok = ok,
                    jsonMeta = jsonMeta,
                    thumbnailBytes = thumbBytes,
                    errorMessage = errMsg,
                )
            } catch (t: Throwable) {
                CbMediaFetchResult(ok = false, errorMessage = t.message ?: "Metadata fetch failed")
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
