package com.deniscerri.ytdl.search

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.LyricsCacheItem
import com.deniscerri.ytdl.database.models.MediaSearchIndex
import com.deniscerri.ytdl.database.models.MediaSearchScope
import com.deniscerri.ytdl.lyrics.LyricsSidecarReader
import com.deniscerri.ytdl.lyrics.LyricsTagReader
import com.deniscerri.ytdl.lyrics.romanize.Romanizer
import com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.playback.model.PlaybackType
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Background incremental indexer for [MediaSearchIndex] + [com.deniscerri.ytdl.database.models.MediaSearchFts].
 *
 * - Runs exclusively on [Dispatchers.IO] with zero Main-thread blocking.
 * - Uses `contentHash` diffing so unchanged files/history rows are never re-embedded.
 * - Indexes embedded tags, `.lrc`/`.elrc`/`.ttml` sidecars, and already-cached online lyrics
 *   (`lyrics_cache`) across HISTORY, PLAY, and DEVICE rows using unified IDs & resolved paths.
 * - Strictly excludes Incognito & Private Vault items so vault media never touches search tables.
 */
object MediaSearchIndexer {

    private const val TAG = "MediaSearchIndexer"
    private const val EMBEDDED_LYRICS_BATCH_SIZE = 20
    private const val EMBEDDED_LYRICS_BATCH_PAUSE_MS = 35L
    private const val HISTORY_INDEX_VERSION = "v2"
    private const val DEVICE_AUDIO_PROBE_SUFFIX = "|lyr2"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val historyBackfillStarted = AtomicBoolean(false)
    private val _indexRevision = MutableStateFlow(0)

    /** Increments whenever background indexing or lyrics updates write to `media_search_index`. */
    val indexRevision: StateFlow<Int> = _indexRevision.asStateFlow()

    private fun bumpIndexRevision() {
        _indexRevision.update { it + 1 }
    }

    private fun isVaultPath(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val appCtx = context.applicationContext
        val legacyVaultDir = File(appCtx.filesDir, "private_vault").absolutePath
        val noBackupVaultDir = File(appCtx.noBackupFilesDir, "vault").absolutePath
        return path.startsWith("vault://", ignoreCase = true) ||
            path.startsWith(legacyVaultDir) ||
            path.startsWith(noBackupVaultDir) ||
            path.contains("/private_vault/", ignoreCase = true) ||
            path.contains("/no_backup/vault/", ignoreCase = true) ||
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

    private fun localLyricsFolderUri(context: Context): String? = runCatching {
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            .getString(LyricsThemeStore.KEY_LOCAL_FOLDER_URI, null)
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun deriveHistoryId(mediaId: String): Long = when {
        mediaId.startsWith("dl:") -> mediaId.removePrefix("dl:").toLongOrNull() ?: 0L
        mediaId.startsWith("history:") -> mediaId.removePrefix("history:").toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun buildTargetMediaIds(
        primaryMediaId: String,
        historyId: Long,
        extraMediaId: String? = null,
    ): List<String> = buildList {
        if (primaryMediaId.isNotBlank()) add(primaryMediaId)
        if (!extraMediaId.isNullOrBlank()) add(extraMediaId)
        if (historyId > 0L) {
            add("dl:$historyId")
            add("history:$historyId")
        }
    }.distinct()

    private fun normalizeTitleArtistKey(title: String?, artist: String?): String? {
        val t = title?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 2 } ?: return null
        val a = artist?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 2 } ?: return null
        return "$t||$a"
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

    suspend fun indexHistoryItemNow(
        appContext: Context,
        item: HistoryItem,
        localFolderUri: String? = localLyricsFolderUri(appContext),
    ) {
        if (item.id <= 0L) return
        if (item.downloadPath.any { isVaultPath(appContext, it) }) return
        val db = DBManager.getInstance(appContext)
        val dao = db.mediaSearchDao
        val key = "history:${item.id}"
        val canonicalMediaId = "dl:${item.id}"
        val primaryPath = item.downloadPath.firstOrNull { it.isNotBlank() }.orEmpty()
        val folder = primaryPath.takeIf { it.isNotBlank() }
            ?.let { runCatching { File(it).parentFile?.name.orEmpty() }.getOrDefault("") }
            .orEmpty()
        val contentHash = "${item.title}|${item.author}|${item.searchTags}|$primaryPath|$HISTORY_INDEX_VERSION"

        val existing = dao.getByMediaKey(key)
        if (existing != null &&
            existing.contentHash == contentHash &&
            existing.mediaId == canonicalMediaId &&
            existing.embedding != null &&
            existing.lyricsPlain.isNotBlank()
        ) {
            return
        }

        SemanticSearchEngine.ensureLoaded(appContext)
        val semanticText = buildSemanticText(item.title, item.author, "", folder, item.searchTags)
        val embedding = existing?.embedding?.takeIf { existing.contentHash == contentHash }
            ?: SemanticSearchEngine.encodeToInt8(semanticText)

        var plainLyrics = existing?.lyricsPlain.orEmpty()
        var romanizedLyrics = existing?.lyricsRomanized.orEmpty()

        // Pull cached online/user lyrics, embedded tags, or .lrc/.ttml sidecars if available
        if (plainLyrics.isBlank()) {
            val videoId = runCatching { item.url.getIDFromYoutubeURL() }.getOrNull()?.takeIf { it.isNotBlank() }
            val cached = db.lyricsCacheDao.getByMediaId(canonicalMediaId)
                ?: db.lyricsCacheDao.getByMediaId(key)
                ?: db.lyricsCacheDao.getByMediaId(item.url)
                ?: videoId?.let { db.lyricsCacheDao.getByMediaId(it) }

            if (cached != null && cached.rawLyrics.isNotBlank()) {
                val pair = prepareLyricsPair(cached.rawLyrics)
                plainLyrics = pair.first
                romanizedLyrics = pair.second
            } else if (primaryPath.isNotBlank()) {
                val file = File(primaryPath)
                if (file.exists() && file.isFile) {
                    val uriStr = Uri.fromFile(file).toString()
                    val embedded = runCatching {
                        LyricsTagReader.read(appContext, uriStr)
                    }.getOrNull()
                    val rawFound = embedded?.raw?.takeIf { it.isNotBlank() }
                        ?: runCatching {
                            LyricsSidecarReader.find(appContext, uriStr, item.title)?.raw
                        }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: localFolderUri?.let { folderUri ->
                            runCatching {
                                LyricsSidecarReader.findInLocalFolder(
                                    context = appContext,
                                    folderUriString = folderUri,
                                    title = item.title,
                                    artist = item.author.takeIf { it.isNotBlank() },
                                    mediaUriString = uriStr,
                                )?.raw
                            }.getOrNull()?.takeIf { it.isNotBlank() }
                        }
                    if (!rawFound.isNullOrBlank()) {
                        val pair = prepareLyricsPair(rawFound)
                        plainLyrics = pair.first
                        romanizedLyrics = pair.second
                    }
                }
            }
        }

        if (existing != null &&
            existing.contentHash == contentHash &&
            existing.mediaId == canonicalMediaId &&
            existing.embedding != null &&
            existing.lyricsPlain == plainLyrics
        ) {
            return
        }

        dao.upsert(
            MediaSearchIndex(
                rowid = existing?.rowid ?: 0L,
                mediaKey = key,
                sourceType = MediaSearchScope.HISTORY,
                historyId = item.id,
                mediaId = canonicalMediaId,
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
     * One-time incremental backfill per app process for existing `history` rows and all cached
     * online/embedded/sidecar lyrics in `lyrics_cache` so songs already on the device or
     * downloaded earlier are immediately searchable by FTS, mood, lyrics, and Model2Vec.
     */
    fun ensureHistoryBackfilledAsync(context: Context) {
        if (!historyBackfillStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val db = DBManager.getInstance(appCtx)
                val allHistory = db.historyDao.getAllHistoryList()
                val existingMeta = db.mediaSearchDao.getMetaBySourceType(MediaSearchScope.HISTORY)
                    .associateBy { it.mediaKey }
                val historyKeys = HashSet<String>(allHistory.size * 2)
                val localFolder = localLyricsFolderUri(appCtx)

                SemanticSearchEngine.ensureLoaded(appCtx)
                for (item in allHistory) {
                    if (item.id <= 0L) continue
                    val key = "history:${item.id}"
                    historyKeys.add(key)
                    val primaryPath = item.downloadPath.firstOrNull { it.isNotBlank() }.orEmpty()
                    val expectedHash = "${item.title}|${item.author}|${item.searchTags}|$primaryPath|$HISTORY_INDEX_VERSION"
                    val prev = existingMeta[key]
                    if (prev == null ||
                        prev.embedding == null ||
                        prev.mediaId != "dl:${item.id}" ||
                        prev.contentHash != expectedHash
                    ) {
                        indexHistoryItemNow(appCtx, item, localFolder)
                    }
                }
                // Prune orphaned history index rows
                for (prevKey in existingMeta.keys) {
                    if (prevKey !in historyKeys) {
                        db.mediaSearchDao.deleteByMediaKey(prevKey)
                    }
                }

                // Backfill ALL existing lyrics_cache entries (including already-fetched online lyrics)
                syncAllCachedLyricsNow(appCtx, db, allHistory)
                bumpIndexRevision()
            }.onFailure {
                historyBackfillStarted.set(false)
                Log.w(TAG, "History search backfill error: ${it.message}")
            }
        }
    }

    private suspend fun syncAllCachedLyricsNow(
        appCtx: Context,
        db: DBManager,
        allHistory: List<HistoryItem>,
    ) {
        val cachedLyrics = db.lyricsCacheDao.getAll()
        if (cachedLyrics.isEmpty()) return

        val dao = db.mediaSearchDao
        val historyById = allHistory.associateBy { it.id }

        for (entry in cachedLyrics) {
            if (entry.rawLyrics.isBlank() || entry.mediaId.isBlank()) continue
            val (plain, romanized) = prepareLyricsPair(entry.rawLyrics)
            if (plain.isBlank()) continue

            val historyId = deriveHistoryId(entry.mediaId)
            val targetIds = buildTargetMediaIds(entry.mediaId, historyId)
            val resolvedPath = resolveCachedEntryFilePath(entry, historyId, historyById, dao)
            if (isVaultPath(appCtx, resolvedPath)) continue

            // Propagate cached/online lyrics to all matching HISTORY, DEVICE, and PLAY rows
            dao.updateLyricsForTargets(
                mediaIds = targetIds,
                historyId = historyId,
                filePath = resolvedPath,
                lyricsPlain = plain,
                lyricsRomanized = romanized,
            )

            val playKey = "play:${entry.mediaId}"
            val existingPlay = dao.getByMediaKey(playKey)
            val hash = "${entry.title}|${entry.artist.orEmpty()}|${entry.album.orEmpty()}|${plain.hashCode()}"
            val needsUpsert = existingPlay == null ||
                existingPlay.lyricsPlain != plain ||
                (resolvedPath.isNotBlank() && existingPlay.filePath.isBlank()) ||
                existingPlay.embedding == null
            if (needsUpsert) {
                val emb = existingPlay?.embedding ?: SemanticSearchEngine.encodeToInt8(
                    buildSemanticText(entry.title, entry.artist.orEmpty(), entry.album.orEmpty(), "", "")
                )
                val finalPath = resolvedPath.ifBlank { existingPlay?.filePath.orEmpty() }
                val folder = finalPath.takeIf { it.isNotBlank() }
                    ?.let { runCatching { File(it).parentFile?.name.orEmpty() }.getOrDefault("") }
                    ?: existingPlay?.folder.orEmpty()
                dao.upsert(
                    MediaSearchIndex(
                        rowid = existingPlay?.rowid ?: 0L,
                        mediaKey = playKey,
                        sourceType = MediaSearchScope.PLAY,
                        historyId = historyId,
                        mediaId = entry.mediaId,
                        filePath = finalPath,
                        title = entry.title,
                        artist = entry.artist.orEmpty(),
                        album = entry.album.orEmpty(),
                        folder = folder,
                        searchTags = existingPlay?.searchTags.orEmpty(),
                        lyricsPlain = plain,
                        lyricsRomanized = romanized,
                        embedding = emb,
                        contentHash = hash,
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
        }
    }

    private suspend fun resolveCachedEntryFilePath(
        entry: LyricsCacheItem,
        historyId: Long,
        historyById: Map<Long, HistoryItem>,
        dao: com.deniscerri.ytdl.database.dao.MediaSearchDao,
    ): String {
        if (historyId > 0L) {
            historyById[historyId]?.downloadPath?.firstOrNull { it.isNotBlank() }?.let { return it }
        }
        val marker = ":file:"
        val idx = entry.mediaId.indexOf(marker)
        if (idx >= 0) {
            val pathPart = entry.mediaId.substring(idx + marker.length)
            if (pathPart.startsWith("/")) return pathPart
        }
        val existingById = dao.getByMediaId(entry.mediaId).firstOrNull { it.filePath.isNotBlank() }
        if (existingById != null) return existingById.filePath
        return ""
    }

    /**
     * Called when [com.deniscerri.ytdl.lyrics.LyricsRepository] caches embedded, sidecar, or
     * online lyrics for a [PlaybackItem]. Updates all matching HISTORY/DEVICE/PLAY rows + upserts PLAY.
     */
    fun indexLyricsAsync(
        context: Context,
        item: PlaybackItem,
        rawLyrics: String,
    ) {
        if (item.isVault || rawLyrics.isBlank()) return
        val appCtx = context.applicationContext
        if (isVaultPath(appCtx, item.localUri) || isVaultPath(appCtx, item.extras[DeviceMedia.KEY_FILE_PATH])) return

        scope.launch {
            runCatching {
                val (plain, romanized) = prepareLyricsPair(rawLyrics)
                if (plain.isBlank()) return@launch

                val db = DBManager.getInstance(appCtx)
                val dao = db.mediaSearchDao
                val historyId = deriveHistoryId(item.mediaId)
                val extraDeviceId = item.extras[DeviceMedia.KEY_DEVICE_MEDIA_ID]
                val targetIds = buildTargetMediaIds(item.mediaId, historyId, extraDeviceId)

                var filePath = resolveFilePath(appCtx, item.localUri, item.extras)
                if (filePath.isBlank() && historyId > 0L) {
                    filePath = db.historyDao.getHistoryItem(historyId)
                        ?.downloadPath
                        ?.firstOrNull { it.isNotBlank() }
                        .orEmpty()
                }
                if (isVaultPath(appCtx, filePath)) return@launch

                // Update ALL matching HISTORY, DEVICE, and PLAY rows across canonical & alias IDs + path
                dao.updateLyricsForTargets(
                    mediaIds = targetIds,
                    historyId = historyId,
                    filePath = filePath,
                    lyricsPlain = plain,
                    lyricsRomanized = romanized,
                )

                // Also ensure a dedicated PLAY index row exists for Recent / Liked / Audio / Video tabs
                val playKey = "play:${item.mediaId}"
                val existing = dao.getByMediaKey(playKey)
                val folder = item.folderName.orEmpty().ifBlank {
                    filePath.takeIf { it.isNotBlank() }
                        ?.let { runCatching { File(it).parentFile?.name.orEmpty() }.getOrDefault("") }
                        .orEmpty()
                }
                val hash = "${item.title}|${item.artist.orEmpty()}|${item.album.orEmpty()}|${plain.hashCode()}"
                if (existing != null &&
                    existing.contentHash == hash &&
                    existing.lyricsPlain == plain &&
                    (filePath.isBlank() || existing.filePath.equals(filePath, ignoreCase = true)) &&
                    existing.embedding != null
                ) {
                    bumpIndexRevision()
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
                        historyId = historyId,
                        mediaId = item.mediaId,
                        filePath = filePath.ifBlank { existing?.filePath.orEmpty() },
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
                bumpIndexRevision()
            }.onFailure {
                Log.w(TAG, "Failed indexing lyrics for ${item.mediaId}: ${it.message}")
            }
        }
    }

    /** Clears indexed lyrics when the user explicitly clears cached lyrics for [mediaId]. */
    fun clearLyricsAsync(context: Context, mediaId: String) {
        if (mediaId.isBlank()) return
        val appCtx = context.applicationContext
        scope.launch {
            runCatching {
                val historyId = deriveHistoryId(mediaId)
                val targetIds = buildTargetMediaIds(mediaId, historyId)
                DBManager.getInstance(appCtx).mediaSearchDao.clearLyricsForTargets(
                    mediaIds = targetIds,
                    historyId = historyId,
                )
                bumpIndexRevision()
            }
        }
    }

    /**
     * Incrementally indexes scanned Android [DeviceMedia] files in the background.
     * Diffs by `contentHash` so subsequent scans are near-instant, prunes deleted files,
     * syncs any already-cached online lyrics (`lyrics_cache`), and reads embedded tags + `.lrc`
     * sidecar files in gentle throttled batches.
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

                // Preload cached online/user lyrics and history path map so Device songs whose
                // online lyrics were fetched under "dl:<id>" or "device:..." are matched cleanly.
                val cachedList = db.lyricsCacheDao.getAll()
                val cachedByMediaId = HashMap<String, LyricsCacheItem>(cachedList.size * 2)
                val cachedByTitleArtist = HashMap<String, LyricsCacheItem>(cachedList.size * 2)
                for (c in cachedList) {
                    if (c.rawLyrics.isBlank()) continue
                    if (c.mediaId.isNotBlank()) cachedByMediaId[c.mediaId] = c
                    normalizeTitleArtistKey(c.title, c.artist)?.let { k ->
                        cachedByTitleArtist.putIfAbsent(k, c)
                    }
                }

                val historyIdByLowerPath = HashMap<String, Long>()
                val historyTagsByLowerPath = HashMap<String, String>()
                for (h in db.historyDao.getAllHistoryList()) {
                    for (p in h.downloadPath) {
                        if (p.isBlank()) continue
                        val rawLower = p.lowercase(Locale.ROOT)
                        val absLower = runCatching { File(p).absolutePath.lowercase(Locale.ROOT) }
                            .getOrDefault(rawLower)
                        historyIdByLowerPath[rawLower] = h.id
                        historyIdByLowerPath[absLower] = h.id
                        if (h.searchTags.isNotBlank()) {
                            historyTagsByLowerPath[rawLower] = h.searchTags
                            historyTagsByLowerPath[absLower] = h.searchTags
                        }
                    }
                }

                val localFolderUri = localLyricsFolderUri(appCtx)
                SemanticSearchEngine.ensureLoaded(appCtx)

                for (media in items) {
                    val filePath = media.filePath?.takeIf { it.isNotBlank() }
                        ?: resolveFilePath(appCtx, media.contentUri.toString())
                    if (isVaultPath(appCtx, filePath)) continue
                    val key = "device:${media.mediaId}"
                    liveKeys.add(key)

                    val lowerPath = filePath.lowercase(Locale.ROOT)
                    val mappedHistoryId = lowerPath.takeIf { it.isNotBlank() }?.let { historyIdByLowerPath[it] } ?: 0L
                    val inheritedTags = lowerPath.takeIf { it.isNotBlank() }?.let { historyTagsByLowerPath[it] }.orEmpty()

                    val cachedMatch = if (media.type == PlaybackType.AUDIO) {
                        cachedByMediaId[media.mediaId]
                            ?: mappedHistoryId.takeIf { it > 0L }?.let {
                                cachedByMediaId["dl:$it"] ?: cachedByMediaId["history:$it"]
                            }
                            ?: normalizeTitleArtistKey(media.title, media.artist)?.let { cachedByTitleArtist[it] }
                    } else null

                    val folderName = media.folderPath.trim('/').substringAfterLast('/')
                    val probeSuffix = if (media.type == PlaybackType.AUDIO) DEVICE_AUDIO_PROBE_SUFFIX else ""
                    val contentHash = "${media.title}|${media.artist.orEmpty()}|${media.album.orEmpty()}|${media.sizeBytes}|${media.dateAddedMs}$probeSuffix"
                    val prev = existingMeta[key]

                    // Fast path: unchanged file with embedding and no new cached online lyrics or tags
                    if (prev != null &&
                        prev.contentHash == contentHash &&
                        prev.embedding != null &&
                        cachedMatch == null &&
                        (inheritedTags.isBlank() || prev.searchTags == inheritedTags) &&
                        (filePath.isBlank() || prev.filePath.equals(filePath, ignoreCase = true))
                    ) {
                        continue
                    }

                    val existingFull = dao.getByMediaKey(key)
                    var plainLyrics = existingFull?.lyricsPlain.orEmpty()
                    var romanizedLyrics = existingFull?.lyricsRomanized.orEmpty()

                    // Always prefer newly available cached/online lyrics over empty lyrics
                    if (cachedMatch != null && cachedMatch.rawLyrics.isNotBlank()) {
                        val pair = prepareLyricsPair(cachedMatch.rawLyrics)
                        if (pair.first.isNotBlank()) {
                            plainLyrics = pair.first
                            romanizedLyrics = pair.second
                        }
                    }

                    // If unchanged except checking cachedMatch and lyrics/path/tags already match, skip write
                    val finalTags = inheritedTags.ifBlank { existingFull?.searchTags.orEmpty() }
                    if (existingFull != null &&
                        existingFull.contentHash == contentHash &&
                        existingFull.embedding != null &&
                        existingFull.lyricsPlain == plainLyrics &&
                        existingFull.searchTags == finalTags &&
                        (filePath.isBlank() || existingFull.filePath.equals(filePath, ignoreCase = true))
                    ) {
                        continue
                    }

                    if (plainLyrics.isBlank() && media.type == PlaybackType.AUDIO) {
                        val uriStr = filePath.takeIf { it.isNotBlank() }?.let {
                            Uri.fromFile(File(it)).toString()
                        } ?: media.contentUri.toString()

                        val embeddedRaw = runCatching {
                            LyricsTagReader.read(appCtx, uriStr)?.raw
                        }.getOrNull()?.takeIf { it.isNotBlank() }

                        val sidecarRaw = if (embeddedRaw == null) {
                            runCatching {
                                LyricsSidecarReader.find(appCtx, uriStr, media.title)?.raw
                            }.getOrNull()?.takeIf { it.isNotBlank() }
                                ?: localFolderUri?.let { folderUri ->
                                    runCatching {
                                        LyricsSidecarReader.findInLocalFolder(
                                            context = appCtx,
                                            folderUriString = folderUri,
                                            title = media.title,
                                            artist = media.artist,
                                            mediaUriString = uriStr,
                                        )?.raw
                                    }.getOrNull()?.takeIf { it.isNotBlank() }
                                }
                        } else null

                        val rawFound = embeddedRaw ?: sidecarRaw
                        lyricsBatchCount++
                        if (!rawFound.isNullOrBlank()) {
                            val pair = prepareLyricsPair(rawFound)
                            plainLyrics = pair.first
                            romanizedLyrics = pair.second
                        }
                        if (lyricsBatchCount % EMBEDDED_LYRICS_BATCH_SIZE == 0) {
                            delay(EMBEDDED_LYRICS_BATCH_PAUSE_MS)
                        }
                    }

                    val semanticText = buildSemanticText(
                        title = media.title,
                        artist = media.artist.orEmpty(),
                        album = media.album.orEmpty(),
                        folder = folderName,
                        searchTags = finalTags,
                    )
                    val embedding = existingFull?.embedding?.takeIf {
                        existingFull.contentHash == contentHash && existingFull.searchTags == finalTags
                    } ?: SemanticSearchEngine.encodeToInt8(semanticText)

                    dao.upsert(
                        MediaSearchIndex(
                            rowid = existingFull?.rowid ?: 0L,
                            mediaKey = key,
                            sourceType = MediaSearchScope.DEVICE,
                            historyId = mappedHistoryId,
                            mediaId = media.mediaId,
                            filePath = filePath,
                            title = media.title,
                            artist = media.artist.orEmpty(),
                            album = media.album.orEmpty(),
                            folder = folderName,
                            searchTags = finalTags,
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
                bumpIndexRevision()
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

    /**
     * Resolves a filesystem path from [PlaybackItem.extras], a `file://` URI, a raw path, or a
     * MediaStore `content://` URI so HISTORY, PLAY, and DEVICE rows always join cleanly.
     */
    internal fun resolveFilePath(
        context: Context,
        localUri: String?,
        extras: Map<String, String> = emptyMap(),
    ): String {
        extras[DeviceMedia.KEY_FILE_PATH]?.takeIf { it.isNotBlank() }?.let { return it }
        if (localUri.isNullOrBlank()) return ""
        return when {
            localUri.startsWith("file://") -> {
                runCatching { Uri.parse(localUri).path.orEmpty() }.getOrDefault("")
            }
            localUri.startsWith("/") -> localUri
            localUri.startsWith("content://") -> {
                runCatching {
                    val uri = Uri.parse(localUri)
                    @Suppress("DEPRECATION")
                    val projection = arrayOf(MediaStore.MediaColumns.DATA)
                    context.applicationContext.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                        val col = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                        if (col >= 0 && c.moveToFirst()) c.getString(col).orEmpty() else ""
                    }.orEmpty()
                }.getOrDefault("")
            }
            else -> ""
        }
    }
}
