package com.deniscerri.ytdl.vault.ingest

import android.content.Context
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.ui.play.PlaybackArtworkLoader
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.vault.VaultStorage
import com.squareup.picasso.Picasso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Scrubs pre-download plaintext traces whenever one or more items are routed into the Private
 * Vault (V-02):
 * - Deletes matching URLs from Room `results`, `searchHistory`, and `Processing` download rows.
 * - Overwrites and deletes matching MD5 `info.json` files from `cacheDir/infojsons`.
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
            val thumbsToEvict = LinkedHashSet<String>()
            val processingIdsToDelete = LinkedHashSet<Long>()

            for (item in rawItems) {
                val url = item.url.trim()
                if (url.isNotEmpty() && !url.startsWith("vault://")) {
                    urlsToScrub.add(url)
                    queriesToScrub.add(url)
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
            for (id in processingIdsToDelete) {
                runCatching { db.downloadDao.deleteSingleProcessing(id) }
            }

            // 2. Shred matching cached info.json files
            val infoJsonDir = File(FileUtil.getInfoJsonPath(appCtx))
            if (infoJsonDir.exists()) {
                val md5 = MessageDigest.getInstance("MD5")
                for (url in urlsToScrub) {
                    runCatching {
                        val hex = md5.digest(url.toByteArray(Charsets.UTF_8))
                            .joinToString("") { "%02x".format(it) }
                        val infoFile = File(infoJsonDir, "$hex.info.json")
                        if (infoFile.exists()) {
                            VaultStorage.overwriteAndDelete(infoFile)
                        }
                    }
                }
            }

            // 3. Evict thumbnails from Picasso memory/HTTP cache + PlaybackArtworkLoader
            for (thumbUrl in thumbsToEvict) {
                runCatching { Picasso.get().invalidate(thumbUrl) }
                runCatching { PlaybackArtworkLoader.evict(appCtx, thumbUrl) }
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
     * Scans `cacheDir/picasso-cache` (OkHttp DiskLruCache) and shreds entries whose metadata header
     * matches any vaulted thumbnail URL, avoiding a full cache wipe unless direct match fails.
     */
    private fun scrubPicassoDiskCache(context: Context, thumbUrls: Set<String>) {
        runCatching {
            val cacheDir = File(context.cacheDir, "picasso-cache")
            if (!cacheDir.exists() || !cacheDir.isDirectory) return
            val files = cacheDir.listFiles() ?: return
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
            for (key in matchedKeys) {
                VaultStorage.overwriteAndDelete(File(cacheDir, "$key.0"))
                VaultStorage.overwriteAndDelete(File(cacheDir, "$key.1"))
            }
        }
    }
}
