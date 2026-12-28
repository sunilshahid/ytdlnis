package com.deniscerri.ytdl.cb

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Volatile in-memory session state living strictly inside the isolated `:cb` browser process.
 *
 * Holds only the derived 32-byte Browser Data Key (BDK) — never the Private Vault master DEK.
 * Serializes encrypted disk persistence with `(generation, profileSlot)` admission checks so a
 * delayed settings or checkpoint write can never overwrite a subsequent Fire Burn, wipe, or
 * replacement session (ASTRA-1 / HIGH-12).
 */
object CbSessionManager {

    private val lock = Any()
    private val persistenceLock = Any()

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

    private fun isAdmittedLocked(expectedGen: Long, expectedSlot: CbProfileSlot): Boolean =
        _isUnlocked.value && generation == expectedGen && profileSlot == expectedSlot

    /**
     * Unlocks `:cb` with a derived 32-byte BDK (takes ownership and ALWAYS wipes caller's array,
     * even if encrypted settings/state fail AEAD verification).
     */
    fun unlockWithBdk(
        context: Context,
        bdk: ByteArray,
        slot: CbProfileSlot,
        decoy: Boolean,
        ingestPublicKeyB64: String? = null,
    ) = unlockWithBdkInDir(CbStorage.rootDir(context), bdk, slot, decoy, ingestPublicKeyB64)

    internal fun unlockWithBdkInDir(
        rootDir: File,
        bdk: ByteArray,
        slot: CbProfileSlot,
        decoy: Boolean,
        ingestPublicKeyB64: String? = null,
    ) {
        try {
            val loadedSettings: CbEncryptedSettings
            val loadedState: CbPersistedState
            synchronized(persistenceLock) {
                loadedSettings = CbStorage.loadEncryptedSettingsInDir(rootDir, bdk, slot)
                loadedState = if (loadedSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                    CbStorage.loadPersistedStateInDir(rootDir, bdk, slot)
                } else {
                    CbPersistedState()
                }
            }
            synchronized(lock) {
                generation++
                bdkBytes?.fill(0)
                bdkBytes = bdk.copyOf()
                profileSlot = slot
                isDecoy = decoy
                vaultIngestPublicKeyB64 = ingestPublicKeyB64
                settings = loadedSettings
                persistedState = loadedState
                _isUnlocked.value = true
            }
        } finally {
            bdk.fill(0)
        }
    }

    /**
     * Persists updated browser settings strictly if the captured `(generation, profileSlot)` is
     * still active at both persistence and in-memory publication boundaries (ASTRA-1).
     * Returns `true` if committed, `false` if superseded by lock, burn, reset, or a new session.
     */
    fun updateSettings(
        context: Context,
        updated: CbEncryptedSettings,
        beforeDiskWriteForTest: (() -> Unit)? = null,
    ): Boolean = updateSettingsInDir(CbStorage.rootDir(context), updated, beforeDiskWriteForTest)

    internal fun updateSettingsInDir(
        rootDir: File,
        updated: CbEncryptedSettings,
        beforeDiskWriteForTest: (() -> Unit)? = null,
    ): Boolean {
        val keyCopy: ByteArray
        val capturedSlot: CbProfileSlot
        val capturedGen: Long
        synchronized(lock) {
            val active = bdkBytes ?: throw SecurityException("Confidential Browser is locked")
            keyCopy = active.copyOf()
            capturedSlot = profileSlot
            capturedGen = generation
        }
        try {
            beforeDiskWriteForTest?.invoke()
            return synchronized(persistenceLock) {
                val stillValidBeforeDisk = synchronized(lock) { isAdmittedLocked(capturedGen, capturedSlot) }
                if (!stillValidBeforeDisk) return@synchronized false

                CbStorage.saveEncryptedSettingsInDir(rootDir, keyCopy, capturedSlot, updated)
                if (updated.storageMode == CbStorageMode.EPHEMERAL) {
                    CbStorage.shredSessionStateInDir(rootDir, capturedSlot)
                }
                synchronized(lock) {
                    if (!isAdmittedLocked(capturedGen, capturedSlot)) {
                        return@synchronized false
                    }
                    settings = updated
                    if (updated.storageMode == CbStorageMode.EPHEMERAL) {
                        persistedState = CbPersistedState()
                    }
                    true
                }
            }
        } finally {
            keyCopy.fill(0)
        }
    }

    /**
     * Persists updated browser state strictly if the captured `(generation, profileSlot)` is still
     * active at both persistence and in-memory publication boundaries. Prevents a delayed
     * checkpoint from resurrecting cookies/tabs after a Fire Burn or lock.
     */
    fun updateAndPersistState(
        context: Context,
        updated: CbPersistedState,
        beforeDiskWriteForTest: (() -> Unit)? = null,
    ): Boolean = updateAndPersistStateInDir(CbStorage.rootDir(context), updated, beforeDiskWriteForTest)

    internal fun updateAndPersistStateInDir(
        rootDir: File,
        updated: CbPersistedState,
        beforeDiskWriteForTest: (() -> Unit)? = null,
    ): Boolean {
        val keyCopy: ByteArray?
        val capturedSlot: CbProfileSlot
        val capturedGen: Long
        val shouldPersist: Boolean
        synchronized(lock) {
            if (!_isUnlocked.value) return false
            capturedSlot = profileSlot
            capturedGen = generation
            shouldPersist = settings.storageMode == CbStorageMode.ENCRYPTED_SESSION
            keyCopy = if (shouldPersist) bdkBytes?.copyOf() else null
            if (!shouldPersist) {
                persistedState = updated
                return true
            }
        }
        if (keyCopy == null) return false
        try {
            beforeDiskWriteForTest?.invoke()
            return synchronized(persistenceLock) {
                val stillValid = synchronized(lock) {
                    isAdmittedLocked(capturedGen, capturedSlot) &&
                        settings.storageMode == CbStorageMode.ENCRYPTED_SESSION
                }
                if (!stillValid) return@synchronized false

                CbStorage.savePersistedStateInDir(rootDir, keyCopy, capturedSlot, updated)
                synchronized(lock) {
                    if (!isAdmittedLocked(capturedGen, capturedSlot)) return@synchronized false
                    persistedState = updated
                    true
                }
            }
        } finally {
            keyCopy.fill(0)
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
                trackedBitmaps.removeAll { it.get() == null }
                trackedBitmaps.add(WeakReference(bitmap))
                true
            }
        }
        if (!accepted) {
            zeroAndDeferRecycleBitmap(bitmap)
        }
        return accepted
    }

    /**
     * Immediately zeroes mutable pixel bytes (0ms plaintext retention) and defers `Bitmap.recycle()`
     * across two Main-thread Choreographer frames so HWUI/Compose RenderThread never crashes
     * drawing a recycled bitmap mid-frame.
     */
    fun zeroAndDeferRecycleBitmap(bmp: Bitmap) {
        dispatchRecycleBitmaps(listOf(bmp))
    }

    /**
     * Normal Lock: preserves Encrypted Session Vault on disk (if enabled), wipes all RAM keys,
     * zeroes/recycles RAM bitmaps safely, and invalidates generation immediately.
     */
    fun lockAndZeroize(context: Context? = null, persistCurrentState: Boolean = true) {
        var keyToFlush: ByteArray? = null
        var slotToFlush = CbProfileSlot.PRIMARY
        var stateToFlush: CbPersistedState? = null
        val bitmapsToWipe: List<Bitmap>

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
            profileSlot = CbProfileSlot.PRIMARY
            isDecoy = false
            vaultIngestPublicKeyB64 = null
            settings = CbEncryptedSettings()
            persistedState = CbPersistedState()
            _isUnlocked.value = false
            bitmapsToWipe = trackedBitmaps.mapNotNull { it.get() }
            trackedBitmaps.clear()
        }

        val flushKey = keyToFlush
        val flushState = stateToFlush
        if (context != null && flushKey != null && flushState != null) {
            try {
                synchronized(persistenceLock) {
                    runCatching {
                        CbStorage.savePersistedState(context, flushKey, slotToFlush, flushState)
                    }
                }
            } finally {
                flushKey.fill(0)
            }
        }

        if (bitmapsToWipe.isNotEmpty()) {
            dispatchRecycleBitmaps(bitmapsToWipe)
        }
        lockListeners.forEach { listener -> runCatching { listener() } }
    }

    /**
     * 🔥 Fire Burn: immediately invalidates session generation (blocking any concurrent settings
     * or checkpoint writes from landing after burn), strips non-Fireproof cookies/tabs/bookmarks
     * from Encrypted Session Vault under [persistenceLock] (or shreds state completely in Ephemeral
     * mode), wipes RAM state, shuts down GeckoRuntime, scrubs ephemeral Gecko temp files, and
     * terminates `:cb` when requested.
     */
    fun burnAndKillProcess(
        context: Context,
        terminateProcess: Boolean = true,
        shutdownGecko: Boolean = true,
    ) {
        val activeSlot = synchronized(lock) { profileSlot }
        burnSessionInDir(CbStorage.rootDir(context), shutdownGecko = shutdownGecko)
        runCatching {
            CbStorage.scrubEphemeralGeckoDir(
                context = context,
                scrubSlotProfile = if (activeSlot == CbProfileSlot.DECOY) CbProfileSlot.DECOY else null,
            )
        }
        if (terminateProcess) {
            Process.killProcess(Process.myPid())
        }
    }

    internal fun burnSessionInDir(
        rootDir: File,
        shutdownGecko: Boolean = true,
    ) {
        var keyCopy: ByteArray? = null
        var slot = CbProfileSlot.PRIMARY
        var currentSettings = CbEncryptedSettings()
        var currentState = CbPersistedState()
        var wasUnlocked = false
        val bitmapsToWipe: List<Bitmap>

        // Invalidate generation & wipe RAM keys atomically BEFORE releasing lock so no racing
        // `updateSettings` / `updateAndPersistState` can be admitted afterward.
        synchronized(lock) {
            wasUnlocked = _isUnlocked.value
            if (wasUnlocked) {
                keyCopy = bdkBytes?.copyOf()
                slot = profileSlot
                currentSettings = settings
                currentState = persistedState
            }
            generation++
            bdkBytes?.fill(0)
            bdkBytes = null
            profileSlot = CbProfileSlot.PRIMARY
            isDecoy = false
            vaultIngestPublicKeyB64 = null
            settings = CbEncryptedSettings()
            persistedState = CbPersistedState()
            _isUnlocked.value = false
            bitmapsToWipe = trackedBitmaps.mapNotNull { it.get() }
            trackedBitmaps.clear()
        }

        val burnKey = keyCopy
        synchronized(persistenceLock) {
            if (wasUnlocked && burnKey != null) {
                try {
                    if (currentSettings.storageMode == CbStorageMode.ENCRYPTED_SESSION) {
                        val burned = CbCryptoEngine.burnNonFireproofState(
                            state = currentState,
                            keepBookmarksOnFire = currentSettings.keepBookmarksOnFire,
                        )
                        if (burned.cookies.isEmpty() && burned.bookmarks.isEmpty() && burned.fireproofDomains.isEmpty()) {
                            CbStorage.shredSessionStateInDir(rootDir, slot)
                        } else {
                            CbStorage.savePersistedStateInDir(rootDir, burnKey, slot, burned)
                        }
                    } else {
                        CbStorage.shredSessionStateInDir(rootDir, slot)
                    }
                } catch (_: Throwable) {
                    runCatching { CbStorage.shredSessionStateInDir(rootDir, slot) }
                } finally {
                    burnKey.fill(0)
                }
            }
        }

        if (bitmapsToWipe.isNotEmpty()) {
            dispatchRecycleBitmaps(bitmapsToWipe)
        }
        lockListeners.forEach { listener -> runCatching { listener() } }

        if (shutdownGecko) {
            runCatching { geckoShutdownHook?.invoke() }
            geckoShutdownHook = null
        }
    }

    private fun dispatchRecycleBitmaps(bitmaps: List<Bitmap>) {
        for (bmp in bitmaps) {
            runCatching {
                if (!bmp.isRecycled && bmp.isMutable) {
                    bmp.eraseColor(0)
                }
            }
        }
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null) {
            for (bmp in bitmaps) {
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
            return
        }
        val recycleAll = {
            for (bmp in bitmaps) {
                runCatching { if (!bmp.isRecycled) bmp.recycle() }
            }
        }
        val scheduleOnMain = {
            val scheduled = runCatching {
                val choreographer = android.view.Choreographer.getInstance()
                choreographer.postFrameCallback {
                    choreographer.postFrameCallback { recycleAll() }
                }
                true
            }.getOrDefault(false)
            if (!scheduled) recycleAll()
        }
        if (Looper.myLooper() == mainLooper) {
            scheduleOnMain()
        } else {
            val posted = runCatching { Handler(mainLooper).post(scheduleOnMain) }.getOrDefault(false)
            if (!posted) recycleAll()
        }
    }
}
