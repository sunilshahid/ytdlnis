package com.deniscerri.ytdl.vault

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Bounded, session-scoped RAM-only LRU thumbnail cache for the Private Vault gallery.
 *
 * - Keeps Vault unlock fast by decoding thumbnails lazily only for visible gallery rows/cards.
 * - Caps decoded bitmap RAM (~8–24 MiB based on VM heap) so large libraries do not trigger OOM
 *   pressure on 4 GB devices such as the LG V30.
 * - Limits concurrent decode/FFmpeg preview extractions via a bounded semaphore.
 * - Automatically wipes and clears all cached bitmaps on every [VaultSessionManager.lockAndZeroize]
 *   or session generation change.
 */
object VaultThumbnailCache {

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decodeSemaphore = Semaphore(permits = 3)

    @Volatile
    private var cacheGeneration: Long = -1L

    @Volatile
    private var hookRegistered: Boolean = false

    private val maxCacheKiB: Int = run {
        val heapKiB = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(32 * 1024)
        (heapKiB / 12).coerceIn(8 * 1024, 24 * 1024)
    }

    private val cache = object : LruCache<String, Bitmap>(maxCacheKiB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return if (value.isRecycled) 1 else (value.allocationByteCount / 1024).coerceAtLeast(1)
        }

        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (oldValue !== newValue && !oldValue.isRecycled) {
                // Defer pixel zero & recycle to main looper so an in-progress Compose draw frame
                // never dereferences a synchronously recycled bitmap on eviction.
                mainHandler.post {
                    runCatching {
                        if (!oldValue.isRecycled && oldValue.isMutable) oldValue.eraseColor(0)
                        if (!oldValue.isRecycled) oldValue.recycle()
                    }
                }
            }
        }
    }

    private fun ensureLockHook() {
        if (hookRegistered) return
        synchronized(lock) {
            if (hookRegistered) return
            hookRegistered = true
            VaultSessionManager.registerOnLockListener {
                clearAll()
            }
        }
    }

    fun getCached(uuid: String, generation: Long = VaultSessionManager.generation()): Bitmap? {
        ensureLockHook()
        if (!VaultSessionManager.isGenerationActive(generation)) return null
        return synchronized(lock) {
            if (cacheGeneration != generation) {
                cache.evictAll()
                cacheGeneration = generation
                return@synchronized null
            }
            cache.get(uuid)?.takeIf { !it.isRecycled }
        }
    }

    fun putIfActive(uuid: String, bitmap: Bitmap, generation: Long) {
        ensureLockHook()
        if (!VaultSessionManager.isGenerationActive(generation)) {
            mainHandler.post {
                runCatching {
                    if (!bitmap.isRecycled && bitmap.isMutable) bitmap.eraseColor(0)
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            return
        }
        synchronized(lock) {
            if (!VaultSessionManager.isGenerationActive(generation)) return
            if (cacheGeneration != generation) {
                cache.evictAll()
                cacheGeneration = generation
            }
            cache.put(uuid, bitmap)
        }
    }

    fun invalidate(uuid: String) {
        synchronized(lock) {
            cache.remove(uuid)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            cacheGeneration = -1L
            cache.evictAll()
        }
    }

    suspend fun loadThumbnail(context: Context, uuid: String): Bitmap? {
        ensureLockHook()
        val gen = VaultSessionManager.generation()
        if (!VaultSessionManager.isGenerationActive(gen)) return null
        getCached(uuid, gen)?.let { return it }

        return decodeSemaphore.withPermit {
            if (!VaultSessionManager.isGenerationActive(gen)) return@withPermit null
            getCached(uuid, gen)?.let { return@withPermit it }
            val bmp = VaultRepository.loadItemThumbnail(context, uuid) ?: return@withPermit null
            if (!VaultSessionManager.isGenerationActive(gen) || bmp.isRecycled) {
                return@withPermit null
            }
            putIfActive(uuid, bmp, gen)
            bmp.takeIf { !it.isRecycled }
        }
    }
}
