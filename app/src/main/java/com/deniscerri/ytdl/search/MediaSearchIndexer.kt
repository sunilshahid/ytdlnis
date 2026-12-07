package com.deniscerri.ytdl.search

import android.content.Context
import android.net.Uri
import android.util.Log
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.MediaSearchIndex
import com.deniscerri.ytdl.database.models.MediaSearchScope
import com.deniscerri.ytdl.lyrics.LyricsTagReader
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Background incremental indexer for [MediaSearchIndex] + [com.deniscerri.ytdl.database.models.MediaSearchFts].
 *
 * - Runs exclusively on [Dispatchers.IO] with zero Main-thread blocking.
 * - Uses `contentHash` diffing so unchanged files/history rows are never re-embedded.
 * - Strictly excludes Incognito & Private Vault items so vault media never touches search tables.
 */
object MediaSearchIndexer {

    private const val TAG = "MediaSearchIndexer"
    private const val EMBEDDED_LYRICS_BATCH_SIZE = 20
    private const val EMBEDDED_LYRICS_BATCH_PAUSE_MS = 35L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val historyBackfillStarted = AtomicBoolean(false)

    private fun isVaultPath(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val vaultDir = File(context.applicationContext.filesDir, "private_vault").absolutePath
        return path.startsWith(vaultDir) ||
            path.contains("/private_vault/", ignoreCase = true) ||
            path.contains(".ytdlvault", ignoreCase = true)
    }

    fun buildSemanticText(
        title: String,
        artist: String,
        album: String,
        folder: String,
        searchTags: String,
    ): String = listOf(title, artist, album, folder, searchTags)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .take(512)

    private fun prepareLyricsPair(rawLyrics: String): Pair<String, String> {
        val plain = LyricsTextCleaner.toPlainSearchableLines(rawLyrics)
        if (plain.isBlank()) return "" to ""
        val romanized = if (Romanizer.canRomanize(plain)) {
            runCatching { Romanizer.romanize(plain) }.getOrDefault("")
        } else {
            ""
        }
        return plain to romanized
    }

    /** Schedules asynchronous indexing of a newly completed [HistoryItem]. */
    fun indexHistoryItemAsync(
        context: Context,
        historyItem: HistoryItem,
        isIncognitoOrVault: Boolean = false,
    ) {
        if (isIncognitoOrVault || historyItem.id <= 0L) return
        val appCtx = context.applicationContext
        if (historyItem.downloadPath.any { isVaultPath(appCtx, it) }) return

        scope.launch {
            runCatching {
                indexHistoryItemNow(appCtx, historyItem)
            }.onFailure {
                Log.w(TAG, "Failed indexing history ${historyItem.id}: ${it.message}")
            }
        }
    }

    suspend fun indexHistoryItemNow(appContext: Context, item: HistoryItem) {
        if (item.id <= 0L) return
        if (item.downloadPath.any { isVaultPath(appContext, it) }) return
        val db = DBManager.getInstance(appContext)
        val dao = db.mediaSearchDao
        val key = "history:${item.id}"
        val primaryPath = item.downloadPath.firstOrNull { it.isNotBlank() }.orEmpty()
        val folder = primaryPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).parentFile?.name.orEmpty() }.getOrDefault("") }.orEmpty()
        val contentHash = "${item.title}|${item.author}|${item.searchTags}|$primaryPath"

        val existing = dao.getByMediaKey(key)
        if (existing != null && existing.contentHash == contentHash && existing.embedding != null) {
            return
        }

        SemanticSearchEngine.ensureLoaded(appContext)
        val semanticText = buildSemanticText(item.title, item.author, "", folder, item.searchTags)
        val embedding = SemanticSearchEngine.encodeToInt8(semanticText)

        var plainLyrics = existing?.lyricsPlain.orEmpty()
        var romanizedLyrics = existing?.lyricsRomanized.orEmpty()

        // Pull cached or embedded lyrics if available
        if (plainLyrics.isBlank()) {
            val cached = db.lyricsCacheDao.getByMediaId("history:${item.id}")
                ?: db.lyricsCacheDao.getByMediaId(item.url)
            if (cached != null && cached.rawLyrics.isNotBlank()) {
                val pair = prepareLyricsPair(cached.rawLyrics)
                plainLyrics = pair.first
                romanizedLyrics = pair.second
            } else if (primaryPath.isNotBlank()) {
                val file = File(primaryPath)
                if (file.exists() && file.isFile) {
                    val embedded = runCatching {
                        LyricsTagReader.read(appContext, Uri.fromFile(file).toString())
                    }.getOrNull()
                    if (embedded != null && embedded.raw.isNotBlank()) {
                        val pair = prepareLyricsPair(embedded.raw)
                        plainLyrics = pair.first
                        romanizedLyrics = pair.second
                    }
                }
            }
        }

        dao.upsert(
            MediaSearchIndex(
                rowid = existing?.rowid ?: 0L,
                mediaKey = key,
                sourceType = MediaSearchScope.HISTORY,
                historyId = item.id,
                mediaId = "history:${item.id}",
                filePath = primaryPath,
                title = item.title,
                artist = item.author,
                album = "",
                folder = folder,
                searchTags = item.searchTags,
                lyricsPlain = plainLyrics,
                lyricsRomanized = romanizedLyrics,
                embedding = embedding,
                contentHash = contentHash,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    /**
     * One-time incremental backfill per app process for existing `history` rows so songs/videos
     * downloaded before DB v32 are immediately searchable by FTS, mood, lyrics, and Model2Vec.
     */
    fun ensureHistoryBackfilledAsync(context: Context) {
        if (!historyBackfillStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val db = DBManager.getInstance(appCtx)
                val allHistory = db.historyDao.getAllHistoryList()
                if (allHistory.isEmpty()) return@launch
                val existingMeta = db.mediaSearchDao.getMetaBySourceType(MediaSearchScope.HISTORY)
                    .associateBy { it.mediaKey }
                val historyKeys = HashSet<String>(allHistory.size * 2)

                SemanticSearchEngine.ensureLoaded(appCtx)
                for (item in allHistory) {
                    if (item.id <= 0L) continue
                    val key = "history:${item.id}"
                    historyKeys.add(key)
                    val prev = existingMeta[key]
                    if (prev == null || prev.embedding == null) {
                        indexHistoryItemNow(appCtx, item)
                    }
                }
                // Prune orphaned history index rows
                for (prevKey in existingMeta.keys) {
                    if (prevKey !in historyKeys) {
                        db.mediaSearchDao.deleteByMediaKey(prevKey)
                    }
                }

                // Backfill existing lyrics_cache entries (songs with previously cached/online lyrics)
                val cachedLyrics = db.lyricsCacheDao.getAll()
                for (entry in cachedLyrics) {
                    if (entry.rawLyrics.isBlank() || entry.mediaId.isBlank()) continue
                    val (plain, romanized) = prepareLyricsPair(entry.rawLyrics)
                    if (plain.isBlank()) continue
                    db.mediaSearchDao.updateLyricsForMedia(
                        mediaId = entry.mediaId,
                        filePath = "",
                        lyricsPlain = plain,
                        lyricsRomanized = romanized,
                    )
                    val playKey = "play:${entry.mediaId}"
                    val existingPlay = db.mediaSearchDao.getByMediaKey(playKey)
                    if (existingPlay == null || existingPlay.lyricsPlain.isBlank()) {
                        val emb = existingPlay?.embedding ?: SemanticSearchEngine.encodeToInt8(
                            buildSemanticText(entry.title, entry.artist.orEmpty(), entry.album.orEmpty(), "", "")
                        )
                        db.mediaSearchDao.upsert(
                            MediaSearchIndex(
                                rowid = existingPlay?.rowid ?: 0L,
                                mediaKey = playKey,
                                sourceType = MediaSearchScope.PLAY,
                                historyId = 0L,
                                mediaId = entry.mediaId,
                                filePath = existingPlay?.filePath.orEmpty(),
                                title = entry.title,
                                artist = entry.artist.orEmpty(),
                                album = entry.album.orEmpty(),
                                folder = existingPlay?.folder.orEmpty(),
                                searchTags = existingPlay?.searchTags.orEmpty(),
                                lyricsPlain = plain,
                                lyricsRomanized = romanized,
                                embedding = emb,
                                contentHash = "${entry.title}|${entry.artist.orEmpty()}|${plain.hashCode()}",
                                updatedAt = System.currentTimeMillis(),
                            )
                        )
                    }
                }
            }.onFailure {
                historyBackfillStarted.set(false)
                Log.w(TAG, "History search backfill error: ${it.message}")
            }
        }
    }

    /**
     * Called when [com.deniscerri.ytdl.lyrics.LyricsRepository] caches embedded, sidecar, or
     * online lyrics for a [PlaybackItem]. Updates all matching index rows + upserts a PLAY entry.
     */
    fun indexLyricsAsync(
        context: Context,
        item: PlaybackItem,
        rawLyrics: String,
    ) {
        if (item.isVault || rawLyrics.isBlank()) return
        val appCtx = context.applicationContext
        if (isVaultPath(appCtx, item.localUri)) return

        scope.launch {
            runCatching {
                val (plain, romanized) = prepareLyricsPair(rawLyrics)
                if (plain.isBlank()) return@launch

                val db = DBManager.getInstance(appCtx)
                val dao = db.mediaSearchDao
                val filePath = resolveFilePath(item.localUri)

                // Update any existing HISTORY or DEVICE rows that share this mediaId or filePath
                dao.updateLyricsForMedia(
                    mediaId = item.mediaId,
                    filePath = filePath,
                    lyricsPlain = plain,
                    lyricsRomanized = romanized,
                )

                // Also ensure a dedicated PLAY index row exists for Recent / Liked / Audio / Video tabs
                val playKey = "play:${item.mediaId}"
                val existing = dao.getByMediaKey(playKey)
                val folder = item.folderName.orEmpty()
                val hash = "${item.title}|${item.artist.orEmpty()}|${item.album.orEmpty()}|${plain.hashCode()}"
                if (existing != null && existing.contentHash == hash && existing.embedding != null) {
                    return@launch
                }

                SemanticSearchEngine.ensureLoaded(appCtx)
                val embedding = existing?.embedding ?: SemanticSearchEngine.encodeToInt8(
                    buildSemanticText(item.title, item.artist.orEmpty(), item.album.orEmpty(), folder, "")
                )

                dao.upsert(
                    MediaSearchIndex(
                        rowid = existing?.rowid ?: 0L,
                        mediaKey = playKey,
                        sourceType = MediaSearchScope.PLAY,
                        historyId = 0L,
                        mediaId = item.mediaId,
                        filePath = filePath,
                        title = item.title,
                        artist = item.artist.orEmpty(),
                        album = item.album.orEmpty(),
                        folder = folder,
                        searchTags = existing?.searchTags.orEmpty(),
                        lyricsPlain = plain,
                        lyricsRomanized = romanized,
                        embedding = embedding,
                        contentHash = hash,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }.onFailure {
                Log.w(TAG, "Failed indexing lyrics for ${item.mediaId}: ${it.message}")
            }
        }
    }

    /**
     * Incrementally indexes scanned Android [DeviceMedia] files in the background.
     * Diffs by `contentHash` so subsequent scans are near-instant, prunes deleted files,
     * and reads embedded lyrics in gentle throttled batches.
     */
    fun indexDeviceMediaAsync(context: Context, items: List<DeviceMedia>) {
        if (items.isEmpty()) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val db = DBManager.getInstance(appCtx)
                val dao = db.mediaSearchDao
                val existingMeta = dao.getMetaBySourceType(MediaSearchScope.DEVICE)
                    .associateBy { it.mediaKey }
                val liveKeys = HashSet<String>(items.size * 2)
                var lyricsBatchCount = 0

                SemanticSearchEngine.ensureLoaded(appCtx)

                for (media in items) {
                    val filePath = media.filePath.orEmpty()
                    if (isVaultPath(appCtx, filePath)) continue
                    val key = "device:${media.mediaId}"
                    liveKeys.add(key)

                    val folderName = media.folderPath.trim('/').substringAfterLast('/')
                    val probeSuffix = if (media.type == PlaybackType.AUDIO) "|lyr" else ""
                    val contentHash = "${media.title}|${media.artist.orEmpty()}|${media.album.orEmpty()}|${media.sizeBytes}|${media.dateAddedMs}$probeSuffix"
                    val prev = existingMeta[key]
                    if (prev != null && prev.contentHash == contentHash && prev.embedding != null) {
                        continue
                    }

                    val existingFull = dao.getByMediaKey(key)
                    var plainLyrics = existingFull?.lyricsPlain.orEmpty()
                    var romanizedLyrics = existingFull?.lyricsRomanized.orEmpty()

                    if (plainLyrics.isBlank() && media.type == PlaybackType.AUDIO) {
                        val cached = db.lyricsCacheDao.getByMediaId(media.mediaId)
                        if (cached != null && cached.rawLyrics.isNotBlank()) {
                            val pair = prepareLyricsPair(cached.rawLyrics)
                            plainLyrics = pair.first
                            romanizedLyrics = pair.second
                        } else {
                            val uriStr = media.filePath?.takeIf { it.isNotBlank() }?.let {
                                Uri.fromFile(File(it)).toString()
                            } ?: media.contentUri.toString()
                            val embedded = runCatching {
                                LyricsTagReader.read(appCtx, uriStr)
                            }.getOrNull()
                            lyricsBatchCount++
                            if (embedded != null && embedded.raw.isNotBlank()) {
                                val pair = prepareLyricsPair(embedded.raw)
                                plainLyrics = pair.first
                                romanizedLyrics = pair.second
                            }
                            if (lyricsBatchCount % EMBEDDED_LYRICS_BATCH_SIZE == 0) {
                                delay(EMBEDDED_LYRICS_BATCH_PAUSE_MS)
                            }
                        }
                    }

                    val semanticText = buildSemanticText(
                        title = media.title,
                        artist = media.artist.orEmpty(),
                        album = media.album.orEmpty(),
                        folder = folderName,
                        searchTags = existingFull?.searchTags.orEmpty(),
                    )
                    val embedding = SemanticSearchEngine.encodeToInt8(semanticText)

                    dao.upsert(
                        MediaSearchIndex(
                            rowid = existingFull?.rowid ?: 0L,
                            mediaKey = key,
                            sourceType = MediaSearchScope.DEVICE,
                            historyId = 0L,
                            mediaId = media.mediaId,
                            filePath = filePath,
                            title = media.title,
                            artist = media.artist.orEmpty(),
                            album = media.album.orEmpty(),
                            folder = folderName,
                            searchTags = existingFull?.searchTags.orEmpty(),
                            lyricsPlain = plainLyrics,
                            lyricsRomanized = romanizedLyrics,
                            embedding = embedding,
                            contentHash = contentHash,
                            updatedAt = System.currentTimeMillis(),
                        )
                    )
                }

                // Remove deleted files only on full-device scans (avoid pruning during single-folder refresh)
                if (items.size >= 5) {
                    for (oldKey in existingMeta.keys) {
                        if (oldKey !in liveKeys) {
                            dao.deleteByMediaKey(oldKey)
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "Device media indexing failed: ${it.message}")
            }
        }
    }

    fun deleteHistoryEntryAsync(context: Context, historyId: Long) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                DBManager.getInstance(appCtx).mediaSearchDao.deleteByHistoryId(historyId)
            }
        }
    }

    fun deleteHistoryEntriesAsync(context: Context, historyIds: List<Long>) {
        if (historyIds.isEmpty()) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                DBManager.getInstance(appCtx).mediaSearchDao.deleteByHistoryIds(historyIds)
            }
        }
    }

    fun clearHistoryIndexAsync(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                DBManager.getInstance(appCtx).mediaSearchDao.deleteBySourceType(MediaSearchScope.HISTORY)
            }
        }
    }

    private fun resolveFilePath(localUri: String?): String {
        if (localUri.isNullOrBlank()) return ""
        return if (localUri.startsWith("file://")) {
            runCatching { Uri.parse(localUri).path.orEmpty() }.getOrDefault("")
        } else if (localUri.startsWith("/")) {
            localUri
        } else {
            ""
        }
    }
}
