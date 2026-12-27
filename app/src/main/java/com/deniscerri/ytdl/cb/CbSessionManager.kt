package com.deniscerri.ytdl.cb

import android.content.Context
import android.graphics.Bitmap
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Volatile in-memory session state living strictly inside the isolated `:cb` browser process.
 *
 * Holds only the derived 32-byte Browser Data Key (BDK) — never the Private Vault master DEK.
 * Zeroes all key bytes, clears encrypted settings/state from RAM, erases RAM-only bitmaps,
 * shuts down GeckoRuntime, and kills `:cb` on burn.
 */
object CbSessionManager {

    private val lock = Any()

    @Volatile
    private var bdkBytes: ByteArray? = null

    @Volatile
    var profileSlot: CbProfileSlot = CbProfileSlot.PRIMARY
        private set

    @Volatile
    var isDecoy: Boolean = false
        private set

    @Volatile
    var vaultIngestPublicKeyB64: String? = null
        private set

    @Volatile
    var settings: CbEncryptedSettings = CbEncryptedSettings()
        private set

    @Volatile
    var persistedState: CbPersistedState = CbPersistedState()
        private set

    @Volatile
    private var geckoShutdownHook: (() -> Unit)? = null

    private var generation = 0L
    private val trackedBitmaps = mutableListOf<WeakReference<Bitmap>>()
    private val lockListeners = CopyOnWriteArrayList<() -> Unit>()

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    fun generation(): Long = synchronized(lock) { generation }

    fun registerGeckoShutdownHook(hook: (() -> Unit)?) {
        geckoShutdownHook = hook
    }

    fun registerOnLockListener(listener: () -> Unit) {
        lockListeners.addIfAbsent(listener)
    }

    fun unregisterOnLockListener(listener: () -> Unit) {
        lockListeners.remove(listener)
    }

    /**
     * Unlocks `:cb` with a derived 32-byte BDK (takes ownership and wipes caller's array).
     */
    fun unlockWithBdk(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
        decoy: Boolean,
        ingestPublicKeyB64: String? = null,
    ) {
        val loadedSettings = CbStorage.loadEncryptedSettings(context, bdk, slot)
        val loadedState = if (loadedSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
            CbStorage.loadPersistedState(context, bdk, slot)
        } else {
            CbPersistedState()
        }
        synchronized(lock) {
            generation++
            bdkBytes?.fill(0)
            bdkBytes = bdk.copyOf()
            bdk.fill(0)
            profileSlot = slot
            isDecoy = decoy
            vaultIngestPublicKeyB64 = ingestPublicKeyB64
            settings = loadedSettings
            persistedState = loadedState
            _isUnlocked.value = true
        }
    }

    fun updateSettings(context: Context, updated: CbEncryptedSettings) {
        val keyCopy: ByteArray
        val slot: CbProfileSlot
        synchronized(lock) {
            val active = bdkBytes ?: throw SecurityException("Confidential Browser is locked")
            keyCopy = active.copyOf()
            slot = profileSlot
        }
        try {
            CbStorage.saveEncryptedSettings(context, keyCopy, slot, updated)
            if (updated.storageMode == CbStorageMode.EPHEMERAL) {
                CbStorage.shredSessionState(context, slot)
            }
            synchronized(lock) {
                if (_isUnlocked.value) {
                    settings = updated
                    if (updated.storageMode == CbStorageMode.EPHEMERAL) {
                        persistedState = CbPersistedState()
                    }
                }
            }
        } finally {
            keyCopy.fill(0)
        }
    }

    fun updateAndPersistState(context: Context, updated: CbPersistedState) {
        val keyCopy: ByteArray?
        val slot: CbProfileSlot
        val shouldPersist: Boolean
        synchronized(lock) {
            if (!_isUnlocked.value) return
            persistedState = updated
            shouldPersist = settings.storageMode == CbStorageMode.ENCRYPTED_SESSION
            keyCopy = if (shouldPersist) bdkBytes?.copyOf() else null
            slot = profileSlot
        }
        if (shouldPersist && keyCopy != null) {
            try {
                CbStorage.savePersistedState(context, keyCopy, slot, updated)
            } finally {
                keyCopy.fill(0)
            }
        }
    }

    fun toggleFireproofDomain(context: Context, rawHostOrUrl: String): Boolean {
        val normalized = CbDomainMatcher.normalizeDomain(rawHostOrUrl)
        if (normalized.isEmpty()) return false
        val current = persistedState
        val nextSet = current.fireproofDomains.toMutableSet()
        val nowFireproof = if (nextSet.contains(normalized)) {
            nextSet.remove(normalized)
            false
        } else {
            nextSet.add(normalized)
            true
        }
        updateAndPersistState(
            context,
            current.copy(
                fireproofDomains = nextSet,
                updatedAtMs = System.currentTimeMillis(),
            )
        )
        return nowFireproof
    }

    fun registerBitmap(bitmap: Bitmap, expectedGeneration: Long): Boolean {
        val accepted = synchronized(lock) {
            if (!_isUnlocked.value || generation != expectedGeneration) {
                false
            } else {
                trackedBitmaps.add(WeakReference(bitmap))
                true
            }
        }
        if (!accepted) {
            eraseAndRecycleBitmap(bitmap)
        }
        return accepted
    }

    /**
     * Normal Lock: preserves Encrypted Session Vault on disk (if enabled), wipes all RAM keys,
     * RAM bitmaps, and shuts down GeckoRuntime.
     */
    fun lockAndZeroize(context: Context? = null, persistCurrentState: Boolean = true) {
        var keyToFlush: ByteArray? = null
        var slotToFlush = CbProfileSlot.PRIMARY
        var stateToFlush: CbPersistedState? = null
        val bitmapsToWipe: List<WeakReference<Bitmap>>

        synchronized(lock) {
            if (persistCurrentState &&
                context != null &&
                _isUnlocked.value &&
                settings.storageMode == CbStorageMode.ENCRYPTED_SESSION
            ) {
                keyToFlush = bdkBytes?.copyOf()
                slotToFlush = profileSlot
                stateToFlush = persistedState
            }
            generation++
            bdkBytes?.fill(0)
            bdkBytes = null
            vaultIngestPublicKeyB64 = null
            settings = CbEncryptedSettings()
            persistedState = CbPersistedState()
            _isUnlocked.value = false
            bitmapsToWipe = trackedBitmaps.toList()
            trackedBitmaps.clear()
        }

        val flushKey = keyToFlush
        val flushState = stateToFlush
        if (context != null && flushKey != null && flushState != null) {
            try {
                runCatching {
                    CbStorage.savePersistedState(context, flushKey, slotToFlush, flushState)
                }
            } finally {
                flushKey.fill(0)
            }
        }

        bitmapsToWipe.forEach { ref ->
            ref.get()?.let { eraseAndRecycleBitmap(it) }
        }
        lockListeners.forEach { listener -> runCatching { listener() } }
    }

    /**
     * 🔥 Fire Burn: strips non-Fireproof cookies/tabs/bookmarks from Encrypted Session Vault
     * (or shreds state completely in Ephemeral mode), wipes all RAM state, shuts down GeckoRuntime,
     * scrubs ephemeral Gecko temp files, and terminates the `:cb` Linux process to immediately
     * reclaim 100% of native memory.
     */
    fun burnAndKillProcess(
        context: Context,
        terminateProcess: Boolean = true,
        shutdownGecko: Boolean = true,
    ) {
        var keyCopy: ByteArray? = null
        var slot = CbProfileSlot.PRIMARY
        var currentSettings = CbEncryptedSettings()
        var currentState = CbPersistedState()
        var wasUnlocked = false

        synchronized(lock) {
            wasUnlocked = _isUnlocked.value
            if (wasUnlocked) {
                keyCopy = bdkBytes?.copyOf()
                slot = profileSlot
                currentSettings = settings
                currentState = persistedState
            }
        }

        val burnKey = keyCopy
        if (wasUnlocked && burnKey != null) {
            try {
                if (currentSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                    val burned = CbCryptoEngine.burnNonFireproofState(
                        state = currentState,
                        keepBookmarksOnFire = currentSettings.keepBookmarksOnFire,
                    )
                    if (burned.cookies.isEmpty() && burned.bookmarks.isEmpty() && burned.fireproofDomains.isEmpty()) {
                        CbStorage.shredSessionState(context, slot)
                    } else {
                        CbStorage.savePersistedState(context, burnKey, slot, burned)
                    }
                } else {
                    CbStorage.shredSessionState(context, slot)
                }
            } catch (_: Throwable) {
                runCatching { CbStorage.shredSessionState(context, slot) }
            } finally {
                burnKey.fill(0)
            }
        }

        lockAndZeroize(context = null, persistCurrentState = false)
        if (shutdownGecko) {
            runCatching { geckoShutdownHook?.invoke() }
            geckoShutdownHook = null
        }
        runCatching { CbStorage.scrubEphemeralGeckoDir(context) }

        if (terminateProcess) {
            Process.killProcess(Process.myPid())
        }
    }

    private fun eraseAndRecycleBitmap(bmp: Bitmap) {
        runCatching {
            if (!bmp.isRecycled && bmp.isMutable) {
                bmp.eraseColor(0)
            }
        }
        runCatching {
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
        }
    }
}
