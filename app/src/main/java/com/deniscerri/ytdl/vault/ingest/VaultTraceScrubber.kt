package com.deniscerri.ytdl.vault.ingest

import android.content.Context
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.VaultStorage
import com.squareup.picasso.Picasso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.CRC32

/**
 * Scrubs pre-download and post-move plaintext traces whenever items are routed into the Private
 * Vault (V-02):
 * - Deletes matching URLs from Room `results`, `searchHistory` (exact + video-ID substring match),
 *   and `Processing` download rows.
 * - Overwrites and deletes matching CRC32-prefixed `info.json` files from `cacheDir/infojsons`.
 * - Evicts cached thumbnails from Picasso memory/HTTP disk cache and [PlaybackArtworkLoader].
 * - Truncates SQLite WAL (`PRAGMA wal_checkpoint(TRUNCATE)`) so zeroed pages from
 *   `PRAGMA secure_delete = FAST` are flushed out of the WAL file immediately.
 */
object VaultTraceScrubber {

    suspend fun scrubPreDownloadTraces(context: Context, rawItems: List<DownloadItem>) =
        withContext(Dispatchers.IO) {
            if (rawItems.isEmpty()) return@withContext
            val appCtx = context.applicationContext
            val db = DBManager.getInstance(appCtx)

            val urlsToScrub = LinkedHashSet<String>()
            val queriesToScrub = LinkedHashSet<String>()
            val videoIdsToScrub = LinkedHashSet<String>()
            val thumbsToEvict = LinkedHashSet<String>()
            val processingIdsToDelete = LinkedHashSet<Long>()

            for (item in rawItems) {
                val url = item.url.trim()
                if (url.isNotEmpty() && !url.startsWith("vault://")) {
                    urlsToScrub.add(url)
                    queriesToScrub.add(url)
                    if (url.isYoutubeURL()) {
                        url.getIDFromYoutubeURL()?.takeIf { it.length >= 6 }?.let { videoIdsToScrub.add(it) }
                    }
                }
                val plUrl = item.playlistURL?.trim().orEmpty()
                if (plUrl.isNotEmpty()) {
                    urlsToScrub.add(plUrl)
                    queriesToScrub.add(plUrl)
                }
                val title = item.title.trim()
                if (title.isNotEmpty()) {
                    queriesToScrub.add(title)
                }
                val thumb = item.thumb.trim()
                if (thumb.isNotEmpty()) {
                    thumbsToEvict.add(thumb)
                }
                if (item.id > 0L) {
                    processingIdsToDelete.add(item.id)
                }
            }

            // 1. Purge Room tables (`results`, `searchHistory`, `Processing` downloads)
            for (url in urlsToScrub) {
                runCatching { db.resultDao.deleteByUrl(url) }
                runCatching { db.downloadDao.deleteProcessingByUrl(url) }
            }
            for (q in queriesToScrub) {
                runCatching { db.searchHistoryDao.delete(q) }
            }
            for (vid in videoIdsToScrub) {
                runCatching { db.searchHistoryDao.deleteMatchingSubstring(vid) }
            }
            for (id in processingIdsToDelete) {
                runCatching { db.downloadDao.deleteSingleProcessing(id) }
            }

            // 2. Shred matching cached info.json files (matches YTDLPUtil CRC32 prefix convention)
            shredMatchingInfoJsons(appCtx, urlsToScrub)

            // 3. Evict thumbnails from Picasso memory/HTTP cache + PlaybackArtworkLoader + RAM preview cache (VA-M05)
            for (thumbUrl in thumbsToEvict) {
                runCatching { Picasso.get().invalidate(thumbUrl) }
                runCatching { PlaybackArtworkLoader.evict(appCtx, thumbUrl) }
                runCatching { com.deniscerri.ytdl.ui.compose.components.DownloadPreviewMemoryCache.evict(thumbUrl) }
            }
            if (thumbsToEvict.isNotEmpty()) {
                scrubPicassoDiskCache(appCtx, thumbsToEvict)
            }

            // 4. Flush zeroed SQLite pages & truncate WAL
            runCatching {
                db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close()
            }
        }

    /**
     * Scrubs Room/cache traces for a previously downloaded History item moved into the Vault.
     * Returns `true` only when every targeted database/cache artifact was verified absent or removed (M-08).
     */
    suspend fun scrubForHistoryItem(
        context: Context,
        url: String?,
        thumbUrl: String?,
        title: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val db = DBManager.getInstance(appCtx)
        var allOk = true

        val urlsToScrub = LinkedHashSet<String>()
        val cleanUrl = url?.trim().orEmpty()
        if (cleanUrl.isNotEmpty() && !cleanUrl.startsWith("vault://")) {
            urlsToScrub.add(cleanUrl)
            runCatching { db.resultDao.deleteByUrl(cleanUrl) }.onFailure { allOk = false }
            runCatching { db.searchHistoryDao.delete(cleanUrl) }.onFailure { allOk = false }
            if (cleanUrl.isYoutubeURL()) {
                cleanUrl.getIDFromYoutubeURL()?.takeIf { it.length >= 6 }?.let { vid ->
                    runCatching { db.searchHistoryDao.deleteMatchingSubstring(vid) }.onFailure { allOk = false }
                }
            }
        }
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isNotEmpty()) {
            runCatching { db.searchHistoryDao.delete(cleanTitle) }.onFailure { allOk = false }
        }
        if (urlsToScrub.isNotEmpty()) {
            if (!shredMatchingInfoJsons(appCtx, urlsToScrub)) {
                allOk = false
            }
        }
        val cleanThumb = thumbUrl?.trim().orEmpty()
        if (cleanThumb.isNotEmpty()) {
            runCatching { Picasso.get().invalidate(cleanThumb) }
            runCatching { PlaybackArtworkLoader.evict(appCtx, cleanThumb) }
            runCatching { com.deniscerri.ytdl.ui.compose.components.DownloadPreviewMemoryCache.evict(cleanThumb) }
            if (!scrubPicassoDiskCache(appCtx, setOf(cleanThumb))) {
                allOk = false
            }
        }
        allOk
    }

    private fun shredMatchingInfoJsons(context: Context, urls: Set<String>): Boolean =
        shredMatchingInfoJsonsInDir(File(FileUtil.getInfoJsonPath(context)), urls)

    internal fun shredMatchingInfoJsonsInDir(
        infoJsonDir: File,
        urls: Set<String>,
        deleteFileImpl: (File) -> Boolean = { VaultStorage.overwriteAndDelete(it) },
    ): Boolean = runCatching {
        if (!infoJsonDir.exists()) return@runCatching true
        if (!infoJsonDir.isDirectory) return@runCatching false
        val prefixes = HashSet<String>()
        for (url in urls) {
            prefixes.add(crc32Hex(url))
            if (url.isYoutubeURL()) {
                url.getIDFromYoutubeURL()?.let { prefixes.add(crc32Hex(it)) }
            }
        }
        if (prefixes.isEmpty()) return@runCatching true
        val files = infoJsonDir.listFiles() ?: return@runCatching false
        var allRemoved = true
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".info.json")) continue
            if (prefixes.any { prefix -> file.name.startsWith(prefix) }) {
                if (!deleteFileImpl(file) || file.exists()) {
                    allRemoved = false
                }
            }
        }
        allRemoved
    }.getOrDefault(false)

    private fun crc32Hex(text: String): String {
        val crc = CRC32()
        crc.update(text.toByteArray(Charsets.UTF_8))
        return crc.value.toString(16)
    }

    /**
     * Scans `cacheDir/picasso-cache` (OkHttp DiskLruCache) and shreds entries whose metadata header
     * matches any vaulted thumbnail URL, returning `true` iff every matched cache entry is verified gone.
     */
    private fun scrubPicassoDiskCache(context: Context, thumbUrls: Set<String>): Boolean =
        scrubPicassoDiskCacheInDir(File(context.cacheDir, "picasso-cache"), thumbUrls)

    internal fun scrubPicassoDiskCacheInDir(
        cacheDir: File,
        thumbUrls: Set<String>,
        deleteFileImpl: (File) -> Boolean = { VaultStorage.overwriteAndDelete(it) },
    ): Boolean = runCatching {
        if (!cacheDir.exists()) return@runCatching true
        if (!cacheDir.isDirectory) return@runCatching false
        val files = cacheDir.listFiles() ?: return@runCatching false
        val matchedKeys = HashSet<String>()
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".0")) continue
            val firstLine = runCatching {
                f.bufferedReader(Charsets.UTF_8).use { it.readLine() }
            }.getOrNull() ?: continue
            if (firstLine in thumbUrls) {
                matchedKeys.add(f.name.removeSuffix(".0"))
            }
        }
        var allRemoved = true
        for (key in matchedKeys) {
            val meta = File(cacheDir, "$key.0")
            val body = File(cacheDir, "$key.1")
            if (meta.exists() && (!deleteFileImpl(meta) || meta.exists())) allRemoved = false
            if (body.exists() && (!deleteFileImpl(body) || body.exists())) allRemoved = false
        }
        allRemoved
    }.getOrDefault(false)
}
