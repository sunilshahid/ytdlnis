package com.deniscerri.ytdl.cb

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.deniscerri.ytdl.vault.VaultRepository
import com.deniscerri.ytdl.vault.VaultSessionManager
import com.deniscerri.ytdl.vault.VaultTheftSensitivity
import com.deniscerri.ytdl.vault.crypto.VaultCryptoPrimitives
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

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
                    val cookiesPfd = readPipeFromParcel(data)
                    val netscapeCookies = readUtf8FromPipe(cookiesPfd, MAX_COOKIES_PIPE_BYTES)
                    val userAgent = data.readString()
                    val referer = data.readString()
                    val directStreamUrl = data.readString()
                    val container = data.readString()
                    val openFullDownloader = data.readInt() == 1
                    val selectedFormatId = data.readString()
                    val selectedAudioFormatId = data.readString()
                    val cookieSourceOrd = data.readInt()
                    val cookieSource = CbCookieSource.entries.getOrNull(cookieSourceOrd)
                        ?: CbCookieSource.TAB_COOKIES
                    val result = downloadDispatchHandler?.invoke(
                        CbDownloadDispatchRequest(
                            context = applicationContext,
                            pageUrl = url,
                            title = title,
                            destinationVault = toVault,
                            quality = quality,
                            audioOnly = audioOnly,
                            netscapeCookies = netscapeCookies,
                            userAgent = userAgent,
                            referer = referer,
                            directStreamUrl = directStreamUrl,
                            container = container,
                            openFullDownloader = openFullDownloader,
                            selectedFormatId = selectedFormatId,
                            selectedAudioFormatId = selectedAudioFormatId,
                            cookieSource = cookieSource,
                        )
                    ) ?: CbDownloadDispatchResult(accepted = false, errorMessage = "Download handler unavailable")
                    reply?.writeNoException()
                    reply?.writeInt(if (result.accepted) 1 else 0)
                    reply?.writeString(result.errorMessage)
                    true
                }

                TRANSACT_LOCK_LINKED_VAULT -> {
                    data.enforceInterface(DESCRIPTOR)
                    VaultSessionManager.lockAndZeroize()
                    reply?.writeNoException()
                    true
                }

                TRANSACT_FETCH_MEDIA_INFO_ASYNC -> {
                    data.enforceInterface(DESCRIPTOR)
                    val requestId = data.readString().orEmpty()
                    val url = data.readString().orEmpty()
                    val cookiesPfd = readPipeFromParcel(data)
                    val userAgent = data.readString()
                    val referer = data.readString()
                    val cookieSourceOrd = data.readInt()
                    val cookieSource = CbCookieSource.entries.getOrNull(cookieSourceOrd)
                        ?: CbCookieSource.TAB_COOKIES
                    val resultCallback = data.readStrongBinder()
                    if (requestId.isBlank() || resultCallback == null) {
                        runCatching { cookiesPfd?.close() }
                        return true
                    }
                    // HIGH-06: Link death so if `:cb` dies/burns mid-fetch, main process immediately
                    // cancels and kills the yt-dlp extraction subprocess.
                    val deathRecipient = IBinder.DeathRecipient {
                        mediaFetchCancelHandler?.invoke(requestId)
                    }
                    val linked = runCatching {
                        resultCallback.linkToDeath(deathRecipient, 0)
                        true
                    }.getOrDefault(false)
                    if (!linked) {
                        runCatching { cookiesPfd?.close() }
                        return true
                    }
                    bridgeIoScope.launch {
                        val netscapeCookies = readUtf8FromPipe(cookiesPfd, MAX_COOKIES_PIPE_BYTES)
                        val result = try {
                            mediaFetchHandler?.invoke(
                                CbMediaFetchRequest(
                                    context = applicationContext,
                                    requestId = requestId,
                                    url = url,
                                    netscapeCookies = netscapeCookies,
                                    userAgent = userAgent,
                                    referer = referer,
                                    cookieSource = cookieSource,
                                )
                            ) ?: CbMediaFetchResult(ok = false, errorMessage = "Media fetch handler unavailable")
                        } catch (t: Throwable) {
                            CbMediaFetchResult(ok = false, errorMessage = t.message ?: "Metadata fetch failed")
                        } finally {
                            runCatching { resultCallback.unlinkToDeath(deathRecipient, 0) }
                        }
                        deliverMediaFetchResult(resultCallback, requestId, result)
                    }
                    true
                }

                TRANSACT_CANCEL_MEDIA_FETCH -> {
                    data.enforceInterface(DESCRIPTOR)
                    val requestId = data.readString().orEmpty()
                    if (requestId.isNotBlank()) {
                        mediaFetchCancelHandler?.invoke(requestId)
                    }
                    true
                }

                TRANSACT_PROBE_MANIFEST_ASYNC -> {
                    data.enforceInterface(DESCRIPTOR)
                    val requestId = data.readString().orEmpty()
                    val url = data.readString().orEmpty()
                    val headersJson = data.readString().orEmpty()
                    val cookiesPfd = readPipeFromParcel(data)
                    val cookieHeaderPfd = readPipeFromParcel(data)
                    val cookieSourceOrd = data.readInt()
                    val cookieSource = CbCookieSource.entries.getOrNull(cookieSourceOrd)
                        ?: CbCookieSource.TAB_COOKIES
                    val resultCallback = data.readStrongBinder()
                    if (requestId.isBlank() || resultCallback == null) {
                        runCatching { cookiesPfd?.close() }
                        runCatching { cookieHeaderPfd?.close() }
                        return true
                    }
                    val deathRecipient = IBinder.DeathRecipient {
                        manifestProbeCancelHandler?.invoke(requestId)
                    }
                    val linked = runCatching {
                        resultCallback.linkToDeath(deathRecipient, 0)
                        true
                    }.getOrDefault(false)
                    if (!linked) {
                        runCatching { cookiesPfd?.close() }
                        runCatching { cookieHeaderPfd?.close() }
                        return true
                    }
                    bridgeIoScope.launch {
                        val netscapeCookies = readUtf8FromPipe(cookiesPfd, MAX_COOKIES_PIPE_BYTES)
                        val cookieHeader = readUtf8FromPipe(cookieHeaderPfd, MAX_COOKIE_HEADER_PIPE_BYTES)
                        val result = try {
                            manifestProbeHandler?.invoke(
                                CbManifestProbeRequest(
                                    context = applicationContext,
                                    requestId = requestId,
                                    url = url,
                                    headersJson = headersJson,
                                    netscapeCookies = netscapeCookies,
                                    cookieHeader = cookieHeader,
                                    cookieSource = cookieSource,
                                )
                            ) ?: CbManifestProbeResult(ok = false, errorMessage = "Manifest probe handler unavailable")
                        } catch (t: Throwable) {
                            CbManifestProbeResult(ok = false, errorMessage = t.message ?: "Manifest probe failed")
                        } finally {
                            runCatching { resultCallback.unlinkToDeath(deathRecipient, 0) }
                        }
                        deliverManifestProbeResult(resultCallback, requestId, result)
                    }
                    true
                }

                TRANSACT_CANCEL_MANIFEST_PROBE -> {
                    data.enforceInterface(DESCRIPTOR)
                    val requestId = data.readString().orEmpty()
                    if (requestId.isNotBlank()) {
                        manifestProbeCancelHandler?.invoke(requestId)
                    }
                    true
                }

                TRANSACT_ENQUEUE_VORTEX_JOB -> {
                    data.enforceInterface(DESCRIPTOR)
                    val specPfd = readPipeFromParcel(data)
                    val cookiesPfd = readPipeFromParcel(data)
                    val cookieHeaderPfd = readPipeFromParcel(data)
                    val specJson = readUtf8FromPipe(specPfd, MAX_VORTEX_SPEC_PIPE_BYTES).orEmpty()
                    val netscapeCookies = readUtf8FromPipe(cookiesPfd, MAX_COOKIES_PIPE_BYTES).orEmpty()
                    val cookieHeader = readUtf8FromPipe(cookieHeaderPfd, MAX_COOKIE_HEADER_PIPE_BYTES).orEmpty()
                    val result = vortexEnqueueHandler?.invoke(
                        CbVortexEnqueueRequest(
                            context = applicationContext,
                            specJson = specJson,
                            netscapeCookies = netscapeCookies,
                            cookieHeader = cookieHeader,
                        )
                    ) ?: CbDownloadDispatchResult(accepted = false, errorMessage = "Vortex handler unavailable")
                    reply?.writeNoException()
                    reply?.writeInt(if (result.accepted) 1 else 0)
                    reply?.writeString(result.errorMessage)
                    true
                }

                TRANSACT_REFRESH_VORTEX_LINK -> {
                    data.enforceInterface(DESCRIPTOR)
                    val downloadItemId = data.readLong()
                    val specPfd = readPipeFromParcel(data)
                    val cookiesPfd = readPipeFromParcel(data)
                    val cookieHeaderPfd = readPipeFromParcel(data)
                    val specJson = readUtf8FromPipe(specPfd, MAX_VORTEX_SPEC_PIPE_BYTES).orEmpty()
                    val netscapeCookies = readUtf8FromPipe(cookiesPfd, MAX_COOKIES_PIPE_BYTES).orEmpty()
                    val cookieHeader = readUtf8FromPipe(cookieHeaderPfd, MAX_COOKIE_HEADER_PIPE_BYTES).orEmpty()
                    val result = vortexRefreshHandler?.invoke(
                        CbVortexRefreshRequest(
                            context = applicationContext,
                            downloadItemId = downloadItemId,
                            specJson = specJson,
                            netscapeCookies = netscapeCookies,
                            cookieHeader = cookieHeader,
                        )
                    ) ?: CbDownloadDispatchResult(accepted = false, errorMessage = "Vortex refresh handler unavailable")
                    reply?.writeNoException()
                    reply?.writeInt(if (result.accepted) 1 else 0)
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
        val netscapeCookies: String?,
        val userAgent: String?,
        val referer: String?,
        val directStreamUrl: String?,
        val container: String?,
        val openFullDownloader: Boolean = false,
        val selectedFormatId: String? = null,
        val selectedAudioFormatId: String? = null,
        val cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
    )

    data class CbDownloadDispatchResult(
        val accepted: Boolean,
        val errorMessage: String? = null,
    )

    data class CbMediaFetchRequest(
        val context: Context,
        val requestId: String,
        val url: String,
        val netscapeCookies: String?,
        val userAgent: String?,
        val referer: String?,
        val cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
    )

    data class CbMediaFetchResult(
        val ok: Boolean,
        val jsonMeta: String? = null,
        val thumbnailBytes: ByteArray? = null,
        val errorMessage: String? = null,
    )

    data class CbManifestProbeRequest(
        val context: Context,
        val requestId: String,
        val url: String,
        val headersJson: String,
        val netscapeCookies: String?,
        val cookieHeader: String?,
        val cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
    )

    data class CbManifestProbeResult(
        val ok: Boolean,
        val body: String? = null,
        val finalUrl: String? = null,
        val contentType: String? = null,
        val errorMessage: String? = null,
    )

    data class CbVortexEnqueueRequest(
        val context: Context,
        val specJson: String,
        val netscapeCookies: String,
        val cookieHeader: String,
    )

    data class CbVortexRefreshRequest(
        val context: Context,
        val downloadItemId: Long,
        val specJson: String,
        val netscapeCookies: String,
        val cookieHeader: String,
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
        const val MEDIA_FETCH_CALLBACK_DESCRIPTOR = "com.deniscerri.ytdl.cb.ICbMediaFetchCallback"
        const val MANIFEST_PROBE_CALLBACK_DESCRIPTOR = "com.deniscerri.ytdl.cb.ICbManifestProbeCallback"
        const val TRANSACT_CLAIM_LINKED_SESSION = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TRANSACT_QUERY_VAULT_STATUS = IBinder.FIRST_CALL_TRANSACTION + 2
        const val TRANSACT_REGISTER_LOCK_CALLBACK = IBinder.FIRST_CALL_TRANSACTION + 3
        const val TRANSACT_UNREGISTER_LOCK_CALLBACK = IBinder.FIRST_CALL_TRANSACTION + 4
        const val TRANSACT_ENQUEUE_DOWNLOAD = IBinder.FIRST_CALL_TRANSACTION + 5
        const val TRANSACT_STAGE_SETUP_SETTINGS = IBinder.FIRST_CALL_TRANSACTION + 6
        const val TRANSACT_CLAIM_SETUP_SETTINGS = IBinder.FIRST_CALL_TRANSACTION + 7
        const val TRANSACT_LOCK_LINKED_VAULT = IBinder.FIRST_CALL_TRANSACTION + 8
        const val TRANSACT_FETCH_MEDIA_INFO_ASYNC = IBinder.FIRST_CALL_TRANSACTION + 9
        const val TRANSACT_CANCEL_MEDIA_FETCH = IBinder.FIRST_CALL_TRANSACTION + 10
        const val TRANSACT_PROBE_MANIFEST_ASYNC = IBinder.FIRST_CALL_TRANSACTION + 11
        const val TRANSACT_CANCEL_MANIFEST_PROBE = IBinder.FIRST_CALL_TRANSACTION + 12
        const val TRANSACT_ENQUEUE_VORTEX_JOB = IBinder.FIRST_CALL_TRANSACTION + 13
        const val TRANSACT_REFRESH_VORTEX_LINK = IBinder.FIRST_CALL_TRANSACTION + 14
        const val CALLBACK_ON_VAULT_LOCKED = IBinder.FIRST_CALL_TRANSACTION + 1
        const val CALLBACK_ON_MEDIA_FETCH_RESULT = IBinder.FIRST_CALL_TRANSACTION + 1
        const val CALLBACK_ON_MANIFEST_PROBE_RESULT = IBinder.FIRST_CALL_TRANSACTION + 1

        private const val HANDOFF_TTL_MS = 10_000L
        private const val HANDOFF_WATCHDOG_MS = 12_000L
        private const val MAX_COOKIES_PIPE_BYTES = 512 * 1024
        private const val MAX_COOKIE_HEADER_PIPE_BYTES = 64 * 1024
        private const val MAX_JSON_PIPE_BYTES = 512 * 1024
        private const val MAX_THUMB_PIPE_BYTES = 512 * 1024
        private const val MAX_MANIFEST_PIPE_BYTES = 2 * 1024 * 1024
        private const val MAX_VORTEX_SPEC_PIPE_BYTES = 2 * 1024 * 1024

        private val bridgeIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        var downloadDispatchHandler: ((CbDownloadDispatchRequest) -> CbDownloadDispatchResult)? = null

        @Volatile
        var mediaFetchHandler: ((CbMediaFetchRequest) -> CbMediaFetchResult)? = null

        @Volatile
        var mediaFetchCancelHandler: ((String) -> Unit)? = null

        @Volatile
        var manifestProbeHandler: ((CbManifestProbeRequest) -> CbManifestProbeResult)? = null

        @Volatile
        var manifestProbeCancelHandler: ((String) -> Unit)? = null

        @Volatile
        var vortexEnqueueHandler: ((CbVortexEnqueueRequest) -> CbDownloadDispatchResult)? = null

        @Volatile
        var vortexRefreshHandler: ((CbVortexRefreshRequest) -> CbDownloadDispatchResult)? = null

        // --- Pipe helpers (HIGH-06: bypass 1 MiB Binder transaction buffer without disk writes) ---

        private fun writeBytesToPipe(
            bytes: ByteArray?,
            wipeAfterWrite: Boolean = false,
        ): ParcelFileDescriptor? {
            if (bytes == null || bytes.isEmpty()) return null
            val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: run {
                if (wipeAfterWrite) bytes.fill(0)
                return null
            }
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            bridgeIoScope.launch {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: Throwable) {
                    runCatching { writeEnd.close() }
                } finally {
                    if (wipeAfterWrite) bytes.fill(0)
                }
            }
            return readEnd
        }

        private fun writeUtf8ToPipe(text: String?): ParcelFileDescriptor? {
            if (text.isNullOrEmpty()) return null
            return writeBytesToPipe(text.toByteArray(StandardCharsets.UTF_8), wipeAfterWrite = true)
        }

        private fun writePipeToParcel(parcel: Parcel, readEnd: ParcelFileDescriptor?) {
            if (readEnd != null) {
                parcel.writeInt(1)
                readEnd.writeToParcel(parcel, 0)
            } else {
                parcel.writeInt(0)
            }
        }

        private fun readPipeFromParcel(parcel: Parcel): ParcelFileDescriptor? {
            return if (parcel.readInt() == 1) {
                ParcelFileDescriptor.CREATOR.createFromParcel(parcel)
            } else {
                null
            }
        }

        private fun readBytesFromPipe(pfd: ParcelFileDescriptor?, maxBytes: Int): ByteArray? {
            if (pfd == null) return null
            val buf = ByteArray(8192)
            return try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    val baos = ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (total + n > maxBytes) {
                            return null
                        }
                        baos.write(buf, 0, n)
                        total += n
                    }
                    baos.toByteArray()
                }
            } catch (_: Throwable) {
                runCatching { pfd.close() }
                null
            } finally {
                buf.fill(0)
            }
        }

        private fun readUtf8FromPipe(pfd: ParcelFileDescriptor?, maxBytes: Int): String? {
            val bytes = readBytesFromPipe(pfd, maxBytes) ?: return null
            return try {
                String(bytes, StandardCharsets.UTF_8)
            } finally {
                bytes.fill(0)
            }
        }

        private fun deliverMediaFetchResult(
            callback: IBinder,
            requestId: String,
            result: CbMediaFetchResult,
        ) {
            val jsonPfd = writeUtf8ToPipe(result.jsonMeta)
            val thumbPfd = writeBytesToPipe(result.thumbnailBytes, wipeAfterWrite = true)
            val payload = Parcel.obtain()
            try {
                payload.writeInterfaceToken(MEDIA_FETCH_CALLBACK_DESCRIPTOR)
                payload.writeString(requestId)
                payload.writeInt(if (result.ok) 1 else 0)
                writePipeToParcel(payload, jsonPfd)
                writePipeToParcel(payload, thumbPfd)
                payload.writeString(result.errorMessage)
                callback.transact(CALLBACK_ON_MEDIA_FETCH_RESULT, payload, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
                // Caller died or disappeared; closing read ends unblocks pipe writers cleanly.
            } finally {
                runCatching { jsonPfd?.close() }
                runCatching { thumbPfd?.close() }
                payload.recycle()
            }
        }

        private fun deliverManifestProbeResult(
            callback: IBinder,
            requestId: String,
            result: CbManifestProbeResult,
        ) {
            val bodyPfd = writeUtf8ToPipe(result.body)
            val payload = Parcel.obtain()
            try {
                payload.writeInterfaceToken(MANIFEST_PROBE_CALLBACK_DESCRIPTOR)
                payload.writeString(requestId)
                payload.writeInt(if (result.ok) 1 else 0)
                writePipeToParcel(payload, bodyPfd)
                payload.writeString(result.finalUrl)
                payload.writeString(result.contentType)
                payload.writeString(result.errorMessage)
                callback.transact(CALLBACK_ON_MANIFEST_PROBE_RESULT, payload, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
            } finally {
                runCatching { bodyPfd?.close() }
                payload.recycle()
            }
        }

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
            netscapeCookies: String?,
            userAgent: String?,
            referer: String?,
            directStreamUrl: String?,
            container: String?,
            openFullDownloader: Boolean = false,
            selectedFormatId: String? = null,
            selectedAudioFormatId: String? = null,
            cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
        ): CbDownloadDispatchResult {
            val cookiesPfd = writeUtf8ToPipe(netscapeCookies)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(url)
                data.writeString(title)
                data.writeInt(if (toVault) 1 else 0)
                data.writeInt(quality)
                data.writeInt(if (audioOnly) 1 else 0)
                writePipeToParcel(data, cookiesPfd)
                data.writeString(userAgent)
                data.writeString(referer)
                data.writeString(directStreamUrl)
                data.writeString(container)
                data.writeInt(if (openFullDownloader) 1 else 0)
                data.writeString(selectedFormatId)
                data.writeString(selectedAudioFormatId)
                data.writeInt(cookieSource.ordinal)
                remote.transact(TRANSACT_ENQUEUE_DOWNLOAD, data, reply, 0)
                reply.readException()
                CbDownloadDispatchResult(
                    accepted = reply.readInt() == 1,
                    errorMessage = reply.readString(),
                )
            } catch (_: Throwable) {
                CbDownloadDispatchResult(accepted = false, errorMessage = "Download bridge failed")
            } finally {
                runCatching { cookiesPfd?.close() }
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

        fun clientCancelMediaFetch(remote: IBinder, requestId: String) {
            if (requestId.isBlank()) return
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(requestId)
                remote.transact(TRANSACT_CANCEL_MEDIA_FETCH, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
            } finally {
                data.recycle()
            }
        }

        /**
         * Non-blocking, pipe-backed, cancellable metadata fetch over [CbKeyBridgeService] (HIGH-06).
         * Cancelling the calling coroutine immediately sends [TRANSACT_CANCEL_MEDIA_FETCH] so the
         * main process tears down the active yt-dlp subprocess.
         */
        suspend fun clientFetchMediaInfo(
            remote: IBinder,
            url: String,
            netscapeCookies: String?,
            userAgent: String?,
            referer: String?,
            cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
            requestId: String = UUID.randomUUID().toString(),
        ): CbMediaFetchResult = suspendCancellableCoroutine { cont ->
            val completed = AtomicBoolean(false)
            val remoteDeath = IBinder.DeathRecipient {
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbMediaFetchResult(ok = false, errorMessage = "Download bridge disconnected"))
                }
            }
            val callbackBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (getCallingUid() != Process.myUid()) {
                        throw SecurityException("Cross-UID media fetch callback denied")
                    }
                    if (code == CALLBACK_ON_MEDIA_FETCH_RESULT) {
                        data.enforceInterface(MEDIA_FETCH_CALLBACK_DESCRIPTOR)
                        val respId = data.readString().orEmpty()
                        val ok = data.readInt() == 1
                        val jsonPfd = readPipeFromParcel(data)
                        val thumbPfd = readPipeFromParcel(data)
                        val errMsg = data.readString()
                        if (respId != requestId) {
                            runCatching { jsonPfd?.close() }
                            runCatching { thumbPfd?.close() }
                            return true
                        }
                        bridgeIoScope.launch {
                            val jsonMeta = readUtf8FromPipe(jsonPfd, MAX_JSON_PIPE_BYTES)
                            val thumbBytes = readBytesFromPipe(thumbPfd, MAX_THUMB_PIPE_BYTES)
                            runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                            if (completed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(
                                    CbMediaFetchResult(
                                        ok = ok,
                                        jsonMeta = jsonMeta,
                                        thumbnailBytes = thumbBytes,
                                        errorMessage = errMsg,
                                    )
                                )
                            } else {
                                thumbBytes?.fill(0)
                            }
                        }
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }

            cont.invokeOnCancellation {
                completed.set(true)
                runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                clientCancelMediaFetch(remote, requestId)
            }

            val linked = runCatching {
                remote.linkToDeath(remoteDeath, 0)
                true
            }.getOrDefault(false)
            if (!linked) {
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbMediaFetchResult(ok = false, errorMessage = "Download bridge disconnected"))
                }
                return@suspendCancellableCoroutine
            }

            val cookiesPfd = writeUtf8ToPipe(netscapeCookies)
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(requestId)
                data.writeString(url)
                writePipeToParcel(data, cookiesPfd)
                data.writeString(userAgent)
                data.writeString(referer)
                data.writeInt(cookieSource.ordinal)
                data.writeStrongBinder(callbackBinder)
                remote.transact(TRANSACT_FETCH_MEDIA_INFO_ASYNC, data, null, IBinder.FLAG_ONEWAY)
            } catch (t: Throwable) {
                runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbMediaFetchResult(ok = false, errorMessage = t.message ?: "Metadata fetch failed"))
                }
            } finally {
                runCatching { cookiesPfd?.close() }
                data.recycle()
            }
        }

        fun clientCancelManifestProbe(remote: IBinder, requestId: String) {
            if (requestId.isBlank()) return
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(requestId)
                remote.transact(TRANSACT_CANCEL_MANIFEST_PROBE, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Throwable) {
            } finally {
                data.recycle()
            }
        }

        /**
         * Non-blocking, pipe-backed, cancellable manifest probe over [CbKeyBridgeService]
         * (`<= 2 MiB`, `.cache(null)`, VPN Kill-Switch enforced in main process).
         */
        suspend fun clientProbeManifest(
            remote: IBinder,
            url: String,
            headersJson: String = "{}",
            netscapeCookies: String? = null,
            cookieHeader: String? = null,
            cookieSource: CbCookieSource = CbCookieSource.TAB_COOKIES,
            requestId: String = UUID.randomUUID().toString(),
        ): CbManifestProbeResult = suspendCancellableCoroutine { cont ->
            val completed = AtomicBoolean(false)
            val remoteDeath = IBinder.DeathRecipient {
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbManifestProbeResult(ok = false, errorMessage = "Download bridge disconnected"))
                }
            }
            val callbackBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (getCallingUid() != Process.myUid()) {
                        throw SecurityException("Cross-UID manifest probe callback denied")
                    }
                    if (code == CALLBACK_ON_MANIFEST_PROBE_RESULT) {
                        data.enforceInterface(MANIFEST_PROBE_CALLBACK_DESCRIPTOR)
                        val respId = data.readString().orEmpty()
                        val ok = data.readInt() == 1
                        val bodyPfd = readPipeFromParcel(data)
                        val finalUrl = data.readString()
                        val contentType = data.readString()
                        val errMsg = data.readString()
                        if (respId != requestId) {
                            runCatching { bodyPfd?.close() }
                            return true
                        }
                        bridgeIoScope.launch {
                            val body = readUtf8FromPipe(bodyPfd, MAX_MANIFEST_PIPE_BYTES)
                            runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                            if (completed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(
                                    CbManifestProbeResult(
                                        ok = ok,
                                        body = body,
                                        finalUrl = finalUrl,
                                        contentType = contentType,
                                        errorMessage = errMsg,
                                    )
                                )
                            }
                        }
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }

            cont.invokeOnCancellation {
                completed.set(true)
                runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                clientCancelManifestProbe(remote, requestId)
            }

            val linked = runCatching {
                remote.linkToDeath(remoteDeath, 0)
                true
            }.getOrDefault(false)
            if (!linked) {
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbManifestProbeResult(ok = false, errorMessage = "Download bridge disconnected"))
                }
                return@suspendCancellableCoroutine
            }

            val cookiesPfd = writeUtf8ToPipe(netscapeCookies)
            val cookieHeaderPfd = writeUtf8ToPipe(cookieHeader)
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(requestId)
                data.writeString(url)
                data.writeString(headersJson)
                writePipeToParcel(data, cookiesPfd)
                writePipeToParcel(data, cookieHeaderPfd)
                data.writeInt(cookieSource.ordinal)
                data.writeStrongBinder(callbackBinder)
                remote.transact(TRANSACT_PROBE_MANIFEST_ASYNC, data, null, IBinder.FLAG_ONEWAY)
            } catch (t: Throwable) {
                runCatching { remote.unlinkToDeath(remoteDeath, 0) }
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(CbManifestProbeResult(ok = false, errorMessage = t.message ?: "Manifest probe failed"))
                }
            } finally {
                runCatching { cookiesPfd?.close() }
                runCatching { cookieHeaderPfd?.close() }
                data.recycle()
            }
        }

        fun clientEnqueueVortexJob(
            remote: IBinder,
            specJson: String,
            netscapeCookies: String?,
            cookieHeader: String?,
        ): CbDownloadDispatchResult {
            val specPfd = writeUtf8ToPipe(specJson)
            val cookiesPfd = writeUtf8ToPipe(netscapeCookies)
            val cookieHeaderPfd = writeUtf8ToPipe(cookieHeader)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                writePipeToParcel(data, specPfd)
                writePipeToParcel(data, cookiesPfd)
                writePipeToParcel(data, cookieHeaderPfd)
                remote.transact(TRANSACT_ENQUEUE_VORTEX_JOB, data, reply, 0)
                reply.readException()
                CbDownloadDispatchResult(
                    accepted = reply.readInt() == 1,
                    errorMessage = reply.readString(),
                )
            } catch (_: Throwable) {
                CbDownloadDispatchResult(accepted = false, errorMessage = "Vortex bridge failed")
            } finally {
                runCatching { specPfd?.close() }
                runCatching { cookiesPfd?.close() }
                runCatching { cookieHeaderPfd?.close() }
                data.recycle()
                reply.recycle()
            }
        }

        fun clientRefreshVortexLink(
            remote: IBinder,
            downloadItemId: Long,
            specJson: String,
            netscapeCookies: String?,
            cookieHeader: String?,
        ): CbDownloadDispatchResult {
            val specPfd = writeUtf8ToPipe(specJson)
            val cookiesPfd = writeUtf8ToPipe(netscapeCookies)
            val cookieHeaderPfd = writeUtf8ToPipe(cookieHeader)
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeLong(downloadItemId)
                writePipeToParcel(data, specPfd)
                writePipeToParcel(data, cookiesPfd)
                writePipeToParcel(data, cookieHeaderPfd)
                remote.transact(TRANSACT_REFRESH_VORTEX_LINK, data, reply, 0)
                reply.readException()
                CbDownloadDispatchResult(
                    accepted = reply.readInt() == 1,
                    errorMessage = reply.readString(),
                )
            } catch (_: Throwable) {
                CbDownloadDispatchResult(accepted = false, errorMessage = "Vortex refresh bridge failed")
            } finally {
                runCatching { specPfd?.close() }
                runCatching { cookiesPfd?.close() }
                runCatching { cookieHeaderPfd?.close() }
                data.recycle()
                reply.recycle()
            }
        }
    }
}
