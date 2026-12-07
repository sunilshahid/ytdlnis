package com.deniscerri.ytdl.search

import android.content.Context
import android.net.Uri
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.MediaSearchIndex
import com.deniscerri.ytdl.database.models.MediaSearchScope
import com.deniscerri.ytdl.database.models.SearchSettingsItem
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.ui.play.device.DeviceMedia
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Unified, strictly scope-isolated Hybrid Search Coordinator combining:
 * 1. Exact / prefix title, artist, album, folder & setting matching
 * 2. Room SQLite FTS4 (`media_search_fts`) across yt-dlp `searchTags`, plain lyrics & Romanized lyrics
 * 3. Offline English + Romanized Hindi/Urdu/Punjabi [MoodExpander]
 * 4. Shared int8 Model2Vec (`potion-base-4M`) [SemanticSearchEngine]
 *
 * Every entry point ONLY ranks & returns candidates belonging to its own screen/tab scope.
 */
object HybridSearchCoordinator {

    data class ScopedPlaySearchResult(
        val items: List<PlaybackItem>,
        /** Maps `PlaybackItem.mediaId` -> formatted matched lyric snippet (`♪ "…"`) */
        val lyricSnippets: Map<String, String>,
    )

    data class ScopedDeviceSearchResult(
        val items: List<DeviceMedia>,
        /** Maps `DeviceMedia.mediaId` -> formatted matched lyric snippet (`♪ "…"`) */
        val lyricSnippets: Map<String, String>,
    )

    // -------------------------------------------------------------------------
    // 1. SETTINGS SEARCH (Strictly SettingsIndex only)
    // -------------------------------------------------------------------------

    suspend fun searchSettings(
        context: Context,
        allItems: List<SearchSettingsItem>,
        rawQuery: String,
    ): List<SearchSettingsItem> = withContext(Dispatchers.Default) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return@withContext allItems

        val qLower = query.lowercase(Locale.ROOT)
        val tokens = MoodExpander.tokenize(qLower)
        val expandedTerms = LinkedHashSet<String>()
        for (tok in tokens) {
            MoodExpander.SETTINGS_SYNONYMS[tok]?.let { expandedTerms.addAll(it) }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val settingVectors = if (queryVec != null) {
            val pairs = allItems.map { item ->
                val idKey = "${item.destinationId}|${item.key}|${item.title}"
                val text = buildString {
                    append(item.title)
                    if (!item.summary.isNullOrBlank()) {
                        append(' ')
                        append(item.summary)
                    }
                    if (!item.groupTitle.isNullOrBlank()) {
                        append(' ')
                        append(item.groupTitle)
                    }
                }
                idKey to text
            }
            SemanticSearchEngine.getOrBuildSettingsVectors(context, pairs)
        } else {
            emptyMap()
        }

        val scored = ArrayList<Pair<SearchSettingsItem, Float>>(allItems.size)
        for (item in allItems) {
            val titleL = item.title.lowercase(Locale.ROOT)
            val summaryL = item.summary.orEmpty().lowercase(Locale.ROOT)
            val groupL = item.groupTitle.orEmpty().lowercase(Locale.ROOT)
            val keyL = item.key.lowercase(Locale.ROOT)
            val combined = "$titleL $summaryL $groupL $keyL"

            var score = 0f

            // Exact substring hits (highest priority, preserving intuitive prefix behavior)
            if (titleL == qLower) {
                score += 180f
            } else if (titleL.startsWith(qLower)) {
                score += 140f
            } else if (titleL.contains(qLower)) {
                score += 110f
            }
            if (summaryL.contains(qLower)) score += 62f
            if (groupL.contains(qLower)) score += 45f

            // Multi-word token matching
            var matchedTokens = 0
            for (tok in tokens) {
                if (tok.length < 2) continue
                when {
                    titleL.contains(tok) -> {
                        score += 36f
                        matchedTokens++
                    }
                    summaryL.contains(tok) -> {
                        score += 20f
                        matchedTokens++
                    }
                    groupL.contains(tok) || keyL.contains(tok) -> {
                        score += 14f
                        matchedTokens++
                    }
                }
            }
            if (tokens.size >= 2 && matchedTokens == tokens.size) {
                score += 32f
            }

            // Curated Settings synonym expansion
            var synonymHits = 0
            for (syn in expandedTerms) {
                if (combined.contains(syn)) {
                    score += if (titleL.contains(syn)) 26f else 15f
                    synonymHits++
                    if (synonymHits >= 3) break
                }
            }

            // Model2Vec semantic cosine boost (handles natural phrases like "save space", "lock screen")
            if (queryVec != null) {
                val idKey = "${item.destinationId}|${item.key}|${item.title}"
                val itemVec = settingVectors[idKey]
                if (itemVec != null) {
                    val sim = SemanticSearchEngine.cosineSimilarity(queryVec, itemVec)
                    if (sim >= 0.36f) {
                        score += (sim - 0.30f) * 115f
                    }
                }
            }

            if (score >= 16f) {
                scored.add(item to score)
            }
        }

        scored.sortByDescending { it.second }
        scored.map { it.first }
    }

    // -------------------------------------------------------------------------
    // 2. HISTORY SEARCH (Strictly HistoryItem IDs only)
    // -------------------------------------------------------------------------

    suspend fun searchHistoryIds(
        context: Context,
        rawQuery: String,
    ): List<Long> = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return@withContext emptyList()

        val db = DBManager.getInstance(context.applicationContext)
        val dao = db.mediaSearchDao
        val parsed = MoodExpander.parse(query)
        val ftsQuery = buildSafeFtsQuery(parsed)

        val ftsHitsByKey = HashMap<String, MediaSearchIndex>()
        if (ftsQuery.isNotBlank()) {
            runCatching {
                dao.searchFtsBySource(MediaSearchScope.HISTORY, ftsQuery, limit = 300)
            }.getOrDefault(emptyList()).forEach { row ->
                ftsHitsByKey[row.mediaKey] = row
            }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val allHistoryMeta = dao.getMetaBySourceType(MediaSearchScope.HISTORY)
        val scored = ArrayList<Pair<Long, Float>>(64)
        val seenHistoryIds = HashSet<Long>()

        for (meta in allHistoryMeta) {
            if (meta.historyId <= 0L) continue
            val fullRow = ftsHitsByKey[meta.mediaKey]
            val score = scoreMediaCandidate(
                parsed = parsed,
                title = meta.title,
                artist = meta.artist,
                album = meta.album,
                folder = meta.folder,
                searchTags = meta.searchTags,
                lyricsPlain = fullRow?.lyricsPlain.orEmpty(),
                lyricsRomanized = fullRow?.lyricsRomanized.orEmpty(),
                embedding = meta.embedding,
                queryVec = queryVec,
                inFtsHits = fullRow != null,
            )
            if (score >= MIN_MEDIA_SCORE) {
                seenHistoryIds.add(meta.historyId)
                scored.add(meta.historyId to score)
            }
        }

        // Also include any un-backfilled History rows by direct substring match so newly created
        // downloads are never missed even before background indexing finishes.
        val qLower = query.lowercase(Locale.ROOT)
        val fallbackRows = db.historyDao.getAllHistoryList()
        for (h in fallbackRows) {
            if (h.id in seenHistoryIds) continue
            val score = scoreMediaCandidate(
                parsed = parsed,
                title = h.title,
                artist = h.author,
                album = "",
                folder = "",
                searchTags = h.searchTags,
                lyricsPlain = "",
                lyricsRomanized = "",
                embedding = null,
                queryVec = null,
                inFtsHits = false,
            )
            val directHit = h.title.lowercase(Locale.ROOT).contains(qLower) ||
                h.author.lowercase(Locale.ROOT).contains(qLower) ||
                h.searchTags.lowercase(Locale.ROOT).contains(qLower)
            if (directHit || score >= MIN_MEDIA_SCORE) {
                scored.add(h.id to maxOf(score, if (directHit) 50f else 0f))
            }
        }

        scored.sortByDescending { it.second }
        scored.map { it.first }
    }

    // -------------------------------------------------------------------------
    // 3. PLAY TAB SEARCH (Strictly scoped to passed AUDIO / VIDEO / RECENT / LIKED list)
    // -------------------------------------------------------------------------

    suspend fun searchScopedPlayItems(
        context: Context,
        scopedItems: List<PlaybackItem>,
        rawQuery: String,
    ): ScopedPlaySearchResult = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isEmpty() || scopedItems.isEmpty()) {
            return@withContext ScopedPlaySearchResult(scopedItems, emptyMap())
        }

        val db = DBManager.getInstance(context.applicationContext)
        val dao = db.mediaSearchDao
        val parsed = MoodExpander.parse(query)
        val ftsQuery = buildSafeFtsQuery(parsed)

        // Lookup FTS hits indexed across PLAY / HISTORY / DEVICE, then strictly join onto scopedItems
        val ftsHits = if (ftsQuery.isNotBlank()) {
            runCatching { dao.searchFtsAll(ftsQuery, limit = 350) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val hitsByMediaId = HashMap<String, MediaSearchIndex>(ftsHits.size * 2)
        val hitsByPath = HashMap<String, MediaSearchIndex>(ftsHits.size * 2)
        for (hit in ftsHits) {
            if (hit.mediaId.isNotBlank()) {
                val prev = hitsByMediaId[hit.mediaId]
                if (prev == null || hit.lyricsPlain.length > prev.lyricsPlain.length || hit.searchTags.length > prev.searchTags.length) {
                    hitsByMediaId[hit.mediaId] = hit
                }
            }
            if (hit.filePath.isNotBlank()) {
                val prev = hitsByPath[hit.filePath]
                if (prev == null || hit.lyricsPlain.length > prev.lyricsPlain.length || hit.searchTags.length > prev.searchTags.length) {
                    hitsByPath[hit.filePath] = hit
                }
            }
        }

        // Load lightweight metadata/embeddings map for semantic fallback
        val metaByMediaId = HashMap<String, com.deniscerri.ytdl.database.models.MediaSearchMetaRow>()
        val metaByPath = HashMap<String, com.deniscerri.ytdl.database.models.MediaSearchMetaRow>()
        for (src in listOf(MediaSearchScope.HISTORY, MediaSearchScope.PLAY, MediaSearchScope.DEVICE)) {
            dao.getMetaBySourceType(src).forEach { row ->
                if (row.mediaId.isNotBlank()) metaByMediaId.putIfAbsent(row.mediaId, row)
                if (row.filePath.isNotBlank()) metaByPath.putIfAbsent(row.filePath, row)
            }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val scored = ArrayList<Pair<PlaybackItem, Float>>(scopedItems.size)
        val snippets = HashMap<String, String>()

        for (item in scopedItems) {
            val path = normalizeLocalPath(item.localUri)
            val hit = hitsByMediaId[item.mediaId] ?: path.takeIf { it.isNotBlank() }?.let { hitsByPath[it] }
            val meta = metaByMediaId[item.mediaId] ?: path.takeIf { it.isNotBlank() }?.let { metaByPath[it] }

            val tags = hit?.searchTags?.ifBlank { meta?.searchTags.orEmpty() } ?: meta?.searchTags.orEmpty()
            val lyricsPlain = hit?.lyricsPlain.orEmpty()
            val lyricsRom = hit?.lyricsRomanized.orEmpty()
            val embedding = hit?.embedding ?: meta?.embedding ?: if (queryVec != null) {
                SemanticSearchEngine.encodeToInt8(
                    MediaSearchIndexer.buildSemanticText(
                        item.title,
                        item.artist.orEmpty(),
                        item.album.orEmpty(),
                        item.folderName.orEmpty(),
                        tags,
                    )
                )
            } else null

            val score = scoreMediaCandidate(
                parsed = parsed,
                title = item.title,
                artist = item.artist.orEmpty(),
                album = item.album.orEmpty(),
                folder = item.folderName.orEmpty(),
                searchTags = tags,
                lyricsPlain = lyricsPlain,
                lyricsRomanized = lyricsRom,
                embedding = embedding,
                queryVec = queryVec,
                inFtsHits = hit != null,
            )

            if (score >= MIN_MEDIA_SCORE) {
                scored.add(item to score)
                if (lyricsPlain.isNotBlank() || lyricsRom.isNotBlank()) {
                    val snippetTerms = buildList {
                        addAll(parsed.strictTokens)
                        addAll(parsed.moodTriggerTerms)
                    }
                    LyricsTextCleaner.extractMatchedSnippet(
                        lyricsPlain = lyricsPlain,
                        lyricsRomanized = lyricsRom,
                        queryTerms = snippetTerms,
                        rawPhrase = parsed.rawQuery,
                    )?.let { snippets[item.mediaId] = it }
                }
            }
        }

        scored.sortByDescending { it.second }
        ScopedPlaySearchResult(
            items = scored.map { it.first },
            lyricSnippets = snippets,
        )
    }

    // -------------------------------------------------------------------------
    // 4. DEVICE FILES SEARCH (Strictly scoped to passed DeviceMedia list / active folder)
    // -------------------------------------------------------------------------

    suspend fun searchScopedDeviceMedia(
        context: Context,
        scopedMedia: List<DeviceMedia>,
        rawQuery: String,
    ): ScopedDeviceSearchResult = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isEmpty() || scopedMedia.isEmpty()) {
            return@withContext ScopedDeviceSearchResult(scopedMedia, emptyMap())
        }

        val db = DBManager.getInstance(context.applicationContext)
        val dao = db.mediaSearchDao
        val parsed = MoodExpander.parse(query)
        val ftsQuery = buildSafeFtsQuery(parsed)

        val ftsHits = if (ftsQuery.isNotBlank()) {
            runCatching { dao.searchFtsAll(ftsQuery, limit = 350) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val hitsByMediaId = HashMap<String, MediaSearchIndex>(ftsHits.size * 2)
        val hitsByPath = HashMap<String, MediaSearchIndex>(ftsHits.size * 2)
        for (hit in ftsHits) {
            if (hit.mediaId.isNotBlank()) {
                val prev = hitsByMediaId[hit.mediaId]
                if (prev == null || hit.lyricsPlain.length > prev.lyricsPlain.length || hit.searchTags.length > prev.searchTags.length) {
                    hitsByMediaId[hit.mediaId] = hit
                }
            }
            if (hit.filePath.isNotBlank()) {
                val prev = hitsByPath[hit.filePath]
                if (prev == null || hit.lyricsPlain.length > prev.lyricsPlain.length || hit.searchTags.length > prev.searchTags.length) {
                    hitsByPath[hit.filePath] = hit
                }
            }
        }

        val deviceMetaById = dao.getMetaBySourceType(MediaSearchScope.DEVICE).associateBy { it.mediaId }
        val historyMetaByPath = dao.getMetaBySourceType(MediaSearchScope.HISTORY)
            .filter { it.filePath.isNotBlank() }
            .associateBy { it.filePath }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val scored = ArrayList<Pair<DeviceMedia, Float>>(scopedMedia.size)
        val snippets = HashMap<String, String>()

        for (media in scopedMedia) {
            val id = media.mediaId
            val path = media.filePath.orEmpty()
            val hit = hitsByMediaId[id] ?: path.takeIf { it.isNotBlank() }?.let { hitsByPath[it] }
            val meta = deviceMetaById[id]
            val histMeta = path.takeIf { it.isNotBlank() }?.let { historyMetaByPath[it] }

            val tags = hit?.searchTags?.ifBlank { histMeta?.searchTags.orEmpty() }
                ?: histMeta?.searchTags?.ifBlank { meta?.searchTags.orEmpty() }
                ?: meta?.searchTags.orEmpty()
            val folderName = media.folderPath.trim('/').substringAfterLast('/')
            val lyricsPlain = hit?.lyricsPlain.orEmpty()
            val lyricsRom = hit?.lyricsRomanized.orEmpty()
            val embedding = meta?.embedding ?: histMeta?.embedding ?: hit?.embedding

            val score = scoreMediaCandidate(
                parsed = parsed,
                title = media.title,
                artist = media.artist.orEmpty(),
                album = media.album.orEmpty(),
                folder = "$folderName ${media.displayName}",
                searchTags = tags,
                lyricsPlain = lyricsPlain,
                lyricsRomanized = lyricsRom,
                embedding = embedding,
                queryVec = queryVec,
                inFtsHits = hit != null,
            )

            if (score >= MIN_MEDIA_SCORE) {
                scored.add(media to score)
                if (lyricsPlain.isNotBlank() || lyricsRom.isNotBlank()) {
                    val snippetTerms = buildList {
                        addAll(parsed.strictTokens)
                        addAll(parsed.moodTriggerTerms)
                    }
                    LyricsTextCleaner.extractMatchedSnippet(
                        lyricsPlain = lyricsPlain,
                        lyricsRomanized = lyricsRom,
                        queryTerms = snippetTerms,
                        rawPhrase = parsed.rawQuery,
                    )?.let { snippets[id] = it }
                }
            }
        }

        scored.sortByDescending { it.second }
        ScopedDeviceSearchResult(
            items = scored.map { it.first },
            lyricSnippets = snippets,
        )
    }

    // -------------------------------------------------------------------------
    // Shared Hybrid Scoring & Safe FTS4 Query Builder
    // -------------------------------------------------------------------------

    private const val MIN_MEDIA_SCORE = 18f

    private fun scoreMediaCandidate(
        parsed: MoodExpander.ParsedQuery,
        title: String,
        artist: String,
        album: String,
        folder: String,
        searchTags: String,
        lyricsPlain: String,
        lyricsRomanized: String,
        embedding: ByteArray?,
        queryVec: FloatArray?,
        inFtsHits: Boolean,
    ): Float {
        val rawLower = parsed.rawQuery.lowercase(Locale.ROOT)
        val titleL = title.lowercase(Locale.ROOT)
        val artistL = artist.lowercase(Locale.ROOT)
        val albumL = album.lowercase(Locale.ROOT)
        val folderL = folder.lowercase(Locale.ROOT)
        val tagsL = searchTags.lowercase(Locale.ROOT)
        val lyricsL = lyricsPlain.lowercase(Locale.ROOT)
        val romL = lyricsRomanized.lowercase(Locale.ROOT)

        var score = 0f

        // 1. Exact phrase match
        if (rawLower.length >= 2) {
            if (titleL == rawLower) score += 170f
            else if (titleL.startsWith(rawLower)) score += 135f
            else if (titleL.contains(rawLower)) score += 110f

            if (artistL.contains(rawLower)) score += 95f
            if (albumL.contains(rawLower) || folderL.contains(rawLower)) score += 45f
            if (tagsL.contains(rawLower)) score += 68f
            if (lyricsL.contains(rawLower) || romL.contains(rawLower)) score += 75f
        }

        // 2. Strict entity / keyword token matching (artist, song words, video topic)
        var strictMetaHits = 0
        var strictLyricsHits = 0
        for (tok in parsed.strictTokens) {
            var hitMeta = false
            if (titleL.contains(tok)) {
                score += 46f
                hitMeta = true
            }
            if (artistL.contains(tok)) {
                score += 44f
                hitMeta = true
            }
            if (tagsL.contains(tok)) {
                score += 34f
                hitMeta = true
            }
            if (albumL.contains(tok) || folderL.contains(tok)) {
                score += 20f
                hitMeta = true
            }
            if (hitMeta) {
                strictMetaHits++
            } else if (lyricsL.contains(tok) || romL.contains(tok)) {
                score += 28f
                strictLyricsHits++
            }
        }
        val totalStrictMatched = strictMetaHits + strictLyricsHits
        if (parsed.strictTokens.size >= 2 && totalStrictMatched == parsed.strictTokens.size) {
            score += 38f
        }

        // 3. Mood / Vibe expansion hits across yt-dlp tags, title, and plain/romanized lyrics
        var moodHits = 0
        if (parsed.moodTriggerTerms.isNotEmpty()) {
            for (trigger in parsed.moodTriggerTerms) {
                when {
                    tagsL.contains(trigger) -> {
                        score += 28f
                        moodHits++
                    }
                    titleL.contains(trigger) -> {
                        score += 24f
                        moodHits++
                    }
                    romL.contains(trigger) || lyricsL.contains(trigger) -> {
                        score += 20f
                        moodHits++
                    }
                }
                if (moodHits >= 4) break
            }
        }

        // Synergy boost / guard for combined entity + mood queries (e.g., "Arijit romantic song")
        if (parsed.strictTokens.isNotEmpty() && parsed.detectedMoods.isNotEmpty()) {
            if (totalStrictMatched > 0 && moodHits > 0) {
                score += 60f
            } else if (totalStrictMatched == 0 && moodHits > 0) {
                // Didn't match the requested artist/entity — suppress mood-only noise
                score *= 0.25f
            }
        }

        // 4. Model2Vec semantic cosine similarity (boosts English natural phrases like "MKBHD secret video")
        if (queryVec != null && embedding != null) {
            val sim = SemanticSearchEngine.cosineSimilarity(queryVec, embedding)
            if (sim >= 0.39f) {
                // Avoid pure semantic false positives overriding an explicit unmatched strict artist
                val semWeight = if (parsed.strictTokens.isNotEmpty() && totalStrictMatched == 0 && !inFtsHits) 62f else 92f
                score += (sim - 0.34f) * semWeight
            }
        }

        return score
    }

    /**
     * Builds a crash-proof SQLite FTS4 MATCH expression using OR-joined prefix tokens so
     * punctuation, quotes, hyphens, and SQLite reserved words never cause syntax errors.
     */
    private fun buildSafeFtsQuery(parsed: MoodExpander.ParsedQuery): String {
        val reserved = setOf("and", "or", "not", "near")
        val terms = LinkedHashSet<String>()

        for (tok in parsed.strictTokens) {
            sanitizeFtsToken(tok)?.takeIf { it !in reserved }?.let { terms.add("$it*") }
        }
        // Include up to 14 mood triggers in the FTS recall query
        var moodCount = 0
        for (trigger in parsed.moodTriggerTerms) {
            if (moodCount >= 14) break
            val firstWord = trigger.substringBefore(' ')
            sanitizeFtsToken(firstWord)?.takeIf { it.length >= 3 && it !in reserved }?.let {
                terms.add("$it*")
                moodCount++
            }
        }
        return terms.take(24).joinToString(" OR ")
    }

    private fun sanitizeFtsToken(raw: String): String? {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
            }
        }
        return cleaned.takeIf { it.length >= 2 }
    }

    private fun normalizeLocalPath(localUri: String?): String {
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
