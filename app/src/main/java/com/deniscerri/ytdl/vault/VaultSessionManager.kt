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
import java.util.Collections
import java.util.UUID

/**
 * Volatile in-memory session state for the unlocked Private Vault.
 *
 * Key material never touches Disk, SharedPreferences, Room, or String pools, and is
 * synchronously zeroed with `fill(0)` on every exit trigger (`Back`, `Home`, `Recents`,
 * `Power/Screen-Off`, `onPause()`, `onTrimMemory`, and `CrashListener`).
 */
object VaultSessionManager {

    /** Atomic snapshot of the active session captured under [lock]. Always close/wipe [dek] in `use`. */
    class SessionSnapshot(
        val dek: ByteArray,
        val isDecoy: Boolean,
        val generation: Long,
        val slotIndex: Int,
    ) : Closeable {
        private var cancellation: Closeable? = null
        suspend fun cancelOnLock() {
            val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job] ?: return
            val hook = Closeable { job.cancel() }
            cancellation = hook
            if (!registerActiveResource(hook, generation)) {
                close()
                throw java.util.concurrent.CancellationException("Vault locked")
            }
        }
        fun isActive() = isGenerationActive(generation)
        override fun close() {
            cancellation?.let { unregisterActiveResource(it) }
            dek.fill(0)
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

    private val decryptedBitmaps =
        Collections.synchronizedList(mutableListOf<WeakReference<Bitmap>>())

    private val activeResources = LinkedHashSet<Closeable>()
    private val playbackHandoffs = LinkedHashMap<String, PlaybackHandoff>()
    private val importHandoffs = LinkedHashMap<String, List<ImportHandoffEntry>>()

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

    /** Atomically captures `(dekCopy, isDecoy, slotIndex)` under [lock], or returns `null` if locked. */
    fun snapshotOrNull(): SessionSnapshot? {
        synchronized(lock) {
            val k = vaultKeyBytes ?: return null
            if (!_isUnlocked.value) return null
            return SessionSnapshot(
                generation = generation,
                dek = k.copyOf(),
                isDecoy = isDecoySession,
                slotIndex = activeSlotIndex.coerceIn(0, 1),
            )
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

    fun registerBitmap(bitmap: Bitmap?) {
        if (bitmap == null) return
        decryptedBitmaps.add(WeakReference(bitmap))
    }

    /**
     * Registers an active decrypting resource (`VaultDataSource`, `VaultMediaDataSource`,
     * `VaultScrubFrameLoader`) so [lockAndZeroize] synchronously closes & wipes its keys/buffers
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

    fun registerPlayer(player: ExoPlayer?) {
        val releaseImmediately = synchronized(lock) {
            if (player != null && !_isUnlocked.value) {
                true
            } else {
                activePlayer = player
                false
            }
        }
        if (releaseImmediately && player != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                releasePlayer(player)
            } else {
                Handler(Looper.getMainLooper()).post { releasePlayer(player) }
            }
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
     * Synchronously closes all active decrypting resources, stops any vault player, recycles
     * decrypted bitmaps, zeroes all key bytes, clears handoffs, and marks the vault locked.
     * Safe to call from any thread or crash handler.
     */
    fun lockAndZeroize() {
        val playerToRelease: ExoPlayer?
        val resourcesToClose: List<Closeable>
        val isOnMainThread = Looper.myLooper() == Looper.getMainLooper()
        synchronized(lock) {
            generation++
            _isUnlocked.value = false
            isDecoySession = false
            activeSlotIndex = 0
            vaultKeyBytes?.fill(0)
            vaultKeyBytes = null
            playerToRelease = activePlayer
            activePlayer = null
            resourcesToClose = activeResources.toList()
            activeResources.clear()
            playbackHandoffs.clear()
            importHandoffs.clear()
        }

        // Synchronously close & wipe all active DataSources / MediaDataSources / ScrubFrameLoaders
        // from ANY thread so no background loader can decrypt another chunk after lock.
        for (res in resourcesToClose) {
            runCatching { res.close() }
        }

        runCatching { PoTokenCoordinator.clearPlayerTokenCache() }

        if (playerToRelease != null) {
            val player = playerToRelease
            if (isOnMainThread) {
                releasePlayer(player)
            } else {
                Handler(Looper.getMainLooper()).post {
                    releasePlayer(player)
                }
            }
        }

        val bitmapsToRecycle = mutableListOf<Bitmap>()
        synchronized(decryptedBitmaps) {
            for (ref in decryptedBitmaps) {
                ref.get()?.let { bmp ->
                    if (!bmp.isRecycled) bitmapsToRecycle.add(bmp)
                }
            }
            decryptedBitmaps.clear()
        }
        if (bitmapsToRecycle.isNotEmpty()) {
            val recycleAction = Runnable {
                for (bmp in bitmapsToRecycle) {
                    runCatching {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
            if (isOnMainThread) {
                recycleAction.run()
            } else {
                Handler(Looper.getMainLooper()).post(recycleAction)
            }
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
