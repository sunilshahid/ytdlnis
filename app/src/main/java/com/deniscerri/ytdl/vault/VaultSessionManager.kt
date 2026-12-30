package com.deniscerri.ytdl.vault

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.PoTokenCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.lang.ref.WeakReference
import java.util.UUID

/**
 * Volatile in-memory session state for the unlocked Private Vault.
 *
 * Key material never touches Disk, SharedPreferences, Room, or String pools, and is
 * synchronously zeroed with `fill(0)` on every exit trigger (`Back`, `Home`, `Recents`,
 * `Power/Screen-Off`, `onPause()`, `onTrimMemory`, and `CrashListener`).
 */
object VaultSessionManager {

    /**
     * Atomic snapshot of the active session captured under [lock] with coordinated lease lifetime.
     *
     * On [lockAndZeroize]:
     * - Idle snapshots (`inUseCount == 0`) have [dek] wiped synchronously under [lock].
     * - Snapshots currently inside [withActiveLease] are marked revoked so no further leases can
     *   be acquired, and [dek] is wiped synchronously the instant the active lease exits — avoiding
     *   both lingering key copies and unsafe concurrent zeroing during an active encryption write.
     */
    class SessionSnapshot internal constructor(
        @PublishedApi internal val dekBytes: ByteArray,
        val isDecoy: Boolean,
        val generation: Long,
        val slotIndex: Int,
    ) : Closeable {
        private var cancellation: Closeable? = null
        internal var inUseCount: Int = 0
        internal var revoked: Boolean = false
        internal var wiped: Boolean = false

        /** Single-use lease token preventing accidental double-release corruption (VA-M13). */
        inner class LeaseToken internal constructor() : Closeable {
            private val released = java.util.concurrent.atomic.AtomicBoolean(false)
            override fun close() {
                if (released.compareAndSet(false, true)) {
                    releaseLease()
                }
            }
        }

        @androidx.annotation.VisibleForTesting
        internal fun peekDekForTest(): ByteArray = dekBytes

        suspend fun cancelOnLock() {
            val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job] ?: return
            val hook = Closeable { job.cancel() }
            val oldHook: Closeable?
            val registered = synchronized(lock) {
                if (revoked || wiped || !_isUnlocked.value || VaultSessionManager.generation != generation) {
                    oldHook = null
                    false
                } else {
                    oldHook = cancellation
                    cancellation = hook
                    activeResources.add(hook)
                    true
                }
            }
            oldHook?.let { unregisterActiveResource(it) }
            if (!registered) {
                close()
                throw java.util.concurrent.CancellationException("Vault locked")
            }
        }

        fun isActive(): Boolean = synchronized(lock) {
            !revoked && !wiped && _isUnlocked.value && VaultSessionManager.generation == generation
        }

        /**
         * Acquires a short-lived crypto/mutation lease under [VaultSessionManager.lock].
         * Returns `false` if the session has locked or been revoked.
         */
        fun tryAcquireLease(): Boolean = synchronized(lock) {
            if (revoked || wiped || !_isUnlocked.value || VaultSessionManager.generation != generation) {
                false
            } else {
                inUseCount++
                true
            }
        }

        /** Acquires a single-use [LeaseToken], or returns `null` if locked/revoked. */
        fun acquireLeaseToken(): LeaseToken? = if (tryAcquireLease()) LeaseToken() else null

        /** Releases a lease acquired via [tryAcquireLease] and immediately wipes [dekBytes] if revoked. */
        fun releaseLease() {
            synchronized(lock) {
                if (inUseCount > 0) inUseCount--
                if (inUseCount == 0 && revoked && !wiped) {
                    dekBytes.fill(0)
                    wiped = true
                    activeSnapshots.remove(this)
                }
            }
        }

        /** Runs [block] while holding a single-use lease on [dekBytes]; throws [SecurityException] if locked. */
        inline fun <T> withActiveLease(block: (dek: ByteArray) -> T): T {
            val token = acquireLeaseToken() ?: throw SecurityException("Private Vault is locked")
            return token.use { block(dekBytes) }
        }

        internal fun revokeUnderLock() {
            revoked = true
            if (inUseCount == 0 && !wiped) {
                dekBytes.fill(0)
                wiped = true
            }
        }

        override fun close() {
            val hookToRemove: Closeable?
            synchronized(lock) {
                hookToRemove = cancellation
                cancellation = null
                revoked = true
                if (inUseCount == 0) {
                    if (!wiped) {
                        dekBytes.fill(0)
                        wiped = true
                    }
                    activeSnapshots.remove(this)
                }
            }
            hookToRemove?.let { unregisterActiveResource(it) }
        }
    }

    /** In-process volatile playback handoff (avoids sending plaintext Vault titles over Binder Intent). */
    data class PlaybackHandoff(
        val uuid: String,
        val title: String,
        val playlistUuids: List<String>,
        val playlistTitles: List<String>,
        val startIndex: Int,
    )

    /** In-process volatile import handoff (avoids retaining source file paths/titles in ActivityRecord). */
    data class ImportHandoffEntry(
        val title: String,
        val filePath: String?,
        val contentUri: String?,
        val fileName: String?,
        val historyId: Long?,
        val playbackMediaId: String?,
        val mimeType: String? = null,
        val durationMs: Long = 0L,
        val sizeBytes: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
    )

    private interface TrackedGraphic {
        fun zeroPixelsIfLive()
        fun recycleIfLive()
    }

    private class TrackedBitmap(private val ref: WeakReference<Bitmap>) : TrackedGraphic {
        override fun zeroPixelsIfLive() {
            ref.get()?.let { bmp ->
                runCatching {
                    if (!bmp.isRecycled && bmp.isMutable) bmp.eraseColor(0)
                }
            }
        }

        override fun recycleIfLive() {
            ref.get()?.let { bmp ->
                runCatching {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    private class TrackedRecycleCallback(private val onRecycle: () -> Unit) : TrackedGraphic {
        override fun zeroPixelsIfLive() = Unit
        override fun recycleIfLive() {
            runCatching { onRecycle() }
        }
    }

    private val lock = Any()

    @Volatile
    private var vaultKeyBytes: ByteArray? = null

    @Volatile
    var isDecoySession: Boolean = false
        private set

    @Volatile
    var activeSlotIndex: Int = 0
        private set

    @Volatile
    private var activePlayer: ExoPlayer? = null

    /** Guarded exclusively by [lock] so registration and lock-time draining are strictly atomic (M-02). */
    private val decryptedGraphics = mutableListOf<TrackedGraphic>()

    /** Guarded exclusively by [lock] for coordinated snapshot key revocation (M-01). */
    private val activeSnapshots = LinkedHashSet<SessionSnapshot>()

    private val activeResources = LinkedHashSet<Closeable>()
    private val playbackHandoffs = LinkedHashMap<String, PlaybackHandoff>()
    private val importHandoffs = LinkedHashMap<String, List<ImportHandoffEntry>>()
    private val onLockListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    // Bounded external-overlay lease (e.g. SAF document picker, 2FA keyfile Save, Android 10+ OS
    // delete prompt) so `App.onTrimMemory(TRIM_MEMORY_UI_HIDDEN)` does not prematurely wipe the
    // session while a user-initiated system picker briefly covers the main process (CRIT-01).
    private var externalOverlayLeaseSeq = 0L
    private val externalOverlayLeases = LinkedHashMap<Long, Long>() // token -> expiresAtElapsedMs

    @Volatile
    private var linkedCbSessionPredicate: (() -> Boolean)? = null

    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var elapsedRealtimeProvider: () -> Long = {
        runCatching { android.os.SystemClock.elapsedRealtime() }
            .getOrElse { System.nanoTime() / 1_000_000L }
    }

    /**
     * Registers a main-process predicate indicating whether a linked `:cb` handoff or live
     * death-linked `:cb` session is currently active (CRIT-01).
     */
    fun setLinkedCbSessionPredicate(predicate: (() -> Boolean)?) {
        linkedCbSessionPredicate = predicate
    }

    /**
     * Acquires a strictly time-bounded lease deferring `TRIM_MEMORY_UI_HIDDEN` auto-lock while an
     * approved system picker / OS confirmation overlay covers Vault UI. Never defers explicit lock,
     * screen-off, snatch lock, or inactivity timeout.
     */
    fun acquireExternalOverlayLease(durationMs: Long = 90_000L): Long {
        val clamped = durationMs.coerceIn(1_000L, 120_000L)
        val now = elapsedRealtimeProvider()
        return synchronized(lock) {
            pruneExpiredOverlayLeasesLocked(now)
            val token = ++externalOverlayLeaseSeq
            externalOverlayLeases[token] = now + clamped
            token
        }
    }

    fun releaseExternalOverlayLease(token: Long) {
        if (token <= 0L) return
        synchronized(lock) {
            externalOverlayLeases.remove(token)
        }
    }

    /**
     * Returns true ONLY when the Vault is unlocked AND either a valid unexpired external-overlay
     * lease is held OR a live linked Confidential Browser handoff/session is active.
     */
    fun shouldDeferTrimMemoryLock(): Boolean {
        val now = elapsedRealtimeProvider()
        val hasOverlayLease = synchronized(lock) {
            if (!_isUnlocked.value) return false
            pruneExpiredOverlayLeasesLocked(now)
            externalOverlayLeases.isNotEmpty()
        }
        if (hasOverlayLease) return true
        return runCatching { linkedCbSessionPredicate?.invoke() == true }.getOrDefault(false)
    }

    private fun pruneExpiredOverlayLeasesLocked(nowElapsedMs: Long) {
        val it = externalOverlayLeases.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= nowElapsedMs) {
                it.remove()
            }
        }
    }

    /**
     * Registers a lightweight cleanup callback invoked synchronously on every [lockAndZeroize]
     * (e.g., wiping bounded RAM-only download preview bitmaps without coupling UI classes here).
     */
    fun registerOnLockListener(listener: () -> Unit) {
        onLockListeners.addIfAbsent(listener)
    }

    internal fun unregisterOnLockListener(listener: () -> Unit) {
        onLockListeners.remove(listener)
    }

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private var generation = 0L
    fun generation(): Long = synchronized(lock) { generation }
    fun isGenerationActive(expected: Long) = synchronized(lock) {
        _isUnlocked.value && generation == expected
    }

    fun unlockWithKey(dek: ByteArray, expectedGeneration: Long, decoy: Boolean = false, slotIndex: Int = 0) {
        synchronized(lock) {
            if (generation != expectedGeneration) {
                dek.fill(0)
                throw java.util.concurrent.CancellationException("Vault authentication expired")
            }
            generation++
            vaultKeyBytes?.fill(0)
            vaultKeyBytes = dek.copyOf()
            dek.fill(0)
            isDecoySession = decoy
            activeSlotIndex = slotIndex.coerceIn(0, 1)
            _isUnlocked.value = true
        }
    }

    /** Atomically captures and registers a coordinated [SessionSnapshot] under [lock], or returns `null` if locked. */
    fun snapshotOrNull(): SessionSnapshot? {
        synchronized(lock) {
            val k = vaultKeyBytes ?: return null
            if (!_isUnlocked.value) return null
            val snapshot = SessionSnapshot(
                generation = generation,
                dekBytes = k.copyOf(),
                isDecoy = isDecoySession,
                slotIndex = activeSlotIndex.coerceIn(0, 1),
            )
            activeSnapshots.add(snapshot)
            return snapshot
        }
    }

    fun getKeyCopyOrNull(): ByteArray? {
        synchronized(lock) {
            val k = vaultKeyBytes ?: return null
            if (!_isUnlocked.value) return null
            return k.copyOf()
        }
    }

    fun requireKeyCopy(): ByteArray =
        getKeyCopyOrNull() ?: throw SecurityException("Private Vault is locked")

    /**
     * Generation-aware atomic bitmap registration (M-02).
     * Registers [bitmap] under [lock] only when [expectedGeneration] is still the active unlocked
     * session; otherwise immediately recycles [bitmap] and returns `false`.
     */
    fun registerBitmap(bitmap: Bitmap?, expectedGeneration: Long = generation()): Boolean {
        if (bitmap == null) return false
        return registerTrackedGraphic(TrackedBitmap(WeakReference(bitmap)), expectedGeneration)
    }

    /** Test seam exercising the exact same single-monitor atomic graphic registration & lock-drain path. */
    internal fun registerBitmapHandleForTest(expectedGeneration: Long, onRecycle: () -> Unit): Boolean =
        registerTrackedGraphic(TrackedRecycleCallback(onRecycle), expectedGeneration)

    private fun registerTrackedGraphic(graphic: TrackedGraphic, expectedGeneration: Long): Boolean {
        val accepted = synchronized(lock) {
            if (_isUnlocked.value && generation == expectedGeneration) {
                decryptedGraphics.add(graphic)
                true
            } else {
                false
            }
        }
        if (!accepted) {
            dispatchRecycle(listOf(graphic))
        }
        return accepted
    }

    /**
     * Registers an active decrypting resource (`VaultDataSource`, `VaultMediaDataSource`)
     * so [lockAndZeroize] synchronously closes & wipes its keys/buffers
     * from any thread. Returns `false` (and closes [resource] immediately) if already locked.
     */
    fun registerActiveResource(resource: Closeable, expected: Long = generation()): Boolean {
        val allowed = synchronized(lock) {
            if (_isUnlocked.value && generation == expected) {
                activeResources.add(resource)
                true
            } else {
                false
            }
        }
        if (!allowed) {
            runCatching { resource.close() }
        }
        return allowed
    }

    fun unregisterActiveResource(resource: Closeable) {
        synchronized(lock) {
            activeResources.remove(resource)
        }
    }

    fun registerPlayer(player: ExoPlayer?, expectedGeneration: Long = generation()) {
        val toRelease: ExoPlayer? = synchronized(lock) {
            if (player == null) {
                activePlayer = null
                null
            } else if (!_isUnlocked.value || generation != expectedGeneration) {
                player
            } else {
                val previous = activePlayer?.takeIf { it !== player }
                activePlayer = player
                previous
            }
        }
        if (toRelease != null) {
            runOnMainOrImmediate { releasePlayer(toRelease) }
        }
    }

    fun stagePlaybackHandoff(handoff: PlaybackHandoff): String {
        val token = UUID.randomUUID().toString()
        synchronized(lock) {
            playbackHandoffs.clear()
            playbackHandoffs[token] = handoff
        }
        return token
    }

    fun consumePlaybackHandoff(token: String?): PlaybackHandoff? {
        if (token.isNullOrBlank()) return null
        return synchronized(lock) {
            playbackHandoffs.remove(token)
        }
    }

    fun stageImportHandoff(entries: List<ImportHandoffEntry>): String {
        val token = UUID.randomUUID().toString()
        synchronized(lock) {
            importHandoffs[token] = entries.toList()
        }
        return token
    }

    fun consumeImportHandoff(token: String?): List<ImportHandoffEntry>? {
        if (token.isNullOrBlank()) return null
        return synchronized(lock) {
            importHandoffs.remove(token)
        }
    }

    /**
     * Synchronously revokes all active session snapshots (immediately wiping idle key copies and
     * flagging in-flight leases for wipe-on-release), closes all active decrypting resources, stops
     * any vault player, atomically drains and recycles all decrypted bitmaps, zeroes all master
     * key bytes, clears handoffs, and marks the vault locked.
     * Safe to call from any thread, crash handler, or pure JVM test.
     */
    fun lockAndZeroize() {
        val playerToRelease: ExoPlayer?
        val resourcesToClose: List<Closeable>
        val graphicsToRecycle: List<TrackedGraphic>

        synchronized(lock) {
            generation++
            _isUnlocked.value = false
            isDecoySession = false
            activeSlotIndex = 0
            vaultKeyBytes?.fill(0)
            vaultKeyBytes = null

            val iterator = activeSnapshots.iterator()
            while (iterator.hasNext()) {
                val snap = iterator.next()
                snap.revokeUnderLock()
                if (snap.wiped) {
                    iterator.remove()
                }
            }

            playerToRelease = activePlayer
            activePlayer = null
            resourcesToClose = activeResources.toList()
            activeResources.clear()
            graphicsToRecycle = decryptedGraphics.toList()
            decryptedGraphics.clear()
            playbackHandoffs.clear()
            importHandoffs.clear()
            externalOverlayLeases.clear()
        }

        // Synchronously close & wipe all active DataSources / MediaDataSources / ScrubFrameLoaders
        // from ANY thread so no background loader can decrypt another chunk after lock.
        for (res in resourcesToClose) {
            runCatching { res.close() }
        }

        runCatching { PoTokenCoordinator.clearPlayerTokenCache() }
        runCatching { com.deniscerri.ytdl.util.CrashListener.clearBreadcrumbs() }
        runCatching { com.deniscerri.ytdl.playback.audio.EqualizerStore.clearVaultSessionState() }
        runCatching { com.deniscerri.ytdl.playback.seekbar.SeekbarStyleStore.clearVaultStyle() }
        for (listener in onLockListeners) {
            runCatching { listener() }
        }

        if (playerToRelease != null) {
            runOnMainOrImmediate { releasePlayer(playerToRelease) }
        }

        if (graphicsToRecycle.isNotEmpty()) {
            dispatchRecycle(graphicsToRecycle)
        }
    }

    private fun dispatchRecycle(graphics: List<TrackedGraphic>) {
        // VA-H24: Synchronously zero mutable pixel buffers immediately (0ms plaintext exposure),
        // then defer Bitmap.recycle() across two Choreographer frame ticks on Main so Compose's
        // RenderThread never crashes trying to draw a recycled bitmap mid-frame.
        for (g in graphics) {
            g.zeroPixelsIfLive()
        }
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null) {
            for (g in graphics) {
                g.recycleIfLive()
            }
            return
        }
        runOnMainOrImmediate {
            val scheduled = runCatching {
                val choreographer = android.view.Choreographer.getInstance()
                choreographer.postFrameCallback {
                    choreographer.postFrameCallback {
                        for (g in graphics) {
                            g.recycleIfLive()
                        }
                    }
                }
                true
            }.getOrDefault(false)
            if (!scheduled) {
                for (g in graphics) {
                    g.recycleIfLive()
                }
            }
        }
    }

    private fun runOnMainOrImmediate(action: () -> Unit) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        val myLooper = runCatching { Looper.myLooper() }.getOrNull()
        if (mainLooper == null || myLooper == mainLooper) {
            action()
        } else {
            val posted = runCatching { Handler(mainLooper).post(action) }.getOrDefault(false)
            if (!posted) action()
        }
    }

    private fun releasePlayer(player: ExoPlayer) {
        runCatching {
            player.playWhenReady = false
            player.volume = 0f
            player.stop()
            player.clearMediaItems()
            player.release()
        }
    }
}
