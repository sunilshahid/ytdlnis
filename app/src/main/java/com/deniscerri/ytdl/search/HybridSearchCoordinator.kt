package com.deniscerri.ytdl.search

import android.content.Context
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.MediaSearchIndex
import com.deniscerri.ytdl.database.models.MediaSearchMetaRow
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

    private const val MAX_SETTINGS_RESULTS = 18
    private const val MIN_SETTINGS_SCORE = 22f

    suspend fun searchSettings(
        context: Context,
        allItems: List<SearchSettingsItem>,
        rawQuery: String,
    ): List<SearchSettingsItem> = withContext(Dispatchers.Default) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return@withContext allItems

        val qLower = query.lowercase(Locale.ROOT)
        val rawTokens = splitWords(qLower)
        val contentTokens = rawTokens
            .filter { it.length >= 2 && it !in MoodExpander.SETTINGS_STOPWORDS }
            .ifEmpty { rawTokens.filter { it.length >= 2 } }
            .distinct()

        // Match multi-word intent phrases at word boundaries first, then single-word synonyms
        val phraseExpandedTerms = LinkedHashSet<String>()
        for ((phrase, targets) in MoodExpander.SETTINGS_PHRASE_SYNONYMS) {
            val phraseWords = splitWords(phrase)
            if (containsWordSequence(rawTokens, phraseWords)) {
                phraseExpandedTerms.addAll(targets)
            }
        }
        val wordExpandedTerms = LinkedHashSet<String>()
        for (tok in contentTokens) {
            MoodExpander.SETTINGS_SYNONYMS[tok]?.let { syns ->
                for (syn in syns) {
                    if (syn !in phraseExpandedTerms) wordExpandedTerms.add(syn)
                }
            }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val semanticQuery = contentTokens.joinToString(" ").ifBlank { qLower }
        val queryVec = if (engineReady && semanticQuery.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(semanticQuery)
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
                    if (item.keywords.isNotBlank()) {
                        append(' ')
                        append(item.keywords)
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

        val queryWords = rawTokens.filter { it.isNotEmpty() }
        val scored = ArrayList<Pair<SearchSettingsItem, Float>>(allItems.size)
        for (item in allItems) {
            val titleL = item.title.lowercase(Locale.ROOT)
            val summaryL = item.summary.orEmpty().lowercase(Locale.ROOT)
            val groupL = item.groupTitle.orEmpty().lowercase(Locale.ROOT)
            val keyL = item.key.lowercase(Locale.ROOT)
            val keywordsL = item.keywords.lowercase(Locale.ROOT)

            val titleWords = splitWords(titleL)
            val summaryWords = splitWords(summaryL)
            val groupWords = splitWords(groupL)
            val keyWords = splitWords(keyL)
            val keywordWords = splitWords(keywordsL)
            val allFieldWords = ArrayList<String>(
                titleWords.size + keywordWords.size + summaryWords.size + groupWords.size + keyWords.size
            ).apply {
                addAll(titleWords)
                addAll(keywordWords)
                addAll(summaryWords)
                addAll(groupWords)
                addAll(keyWords)
            }

            var lexicalScore = 0f
            var directPhraseHit = false

            // 1. Exact / word-boundary full-query phrase matching
            if (qLower.length >= 2) {
                when {
                    titleL == qLower -> {
                        lexicalScore += 200f
                        directPhraseHit = true
                    }
                    titleL.startsWith(qLower) -> {
                        lexicalScore += 150f
                        directPhraseHit = true
                    }
                    matchesQueryPhrase(titleWords, queryWords, qLower) -> {
                        lexicalScore += 120f
                        directPhraseHit = true
                    }
                }
                if (matchesQueryPhrase(keywordWords, queryWords, qLower)) {
                    lexicalScore += 95f
                    directPhraseHit = true
                }
                if (matchesQueryPhrase(summaryWords, queryWords, qLower)) {
                    lexicalScore += 65f
                    directPhraseHit = true
                }
                if (matchesQueryPhrase(groupWords, queryWords, qLower)) {
                    lexicalScore += 45f
                    directPhraseHit = true
                }
            }

            // 2. Word-boundary & word-prefix matching for meaningful (non-stopword) query tokens
            var matchedTokens = 0
            for (tok in contentTokens) {
                val tHit = matchWordLevel(titleWords, tok)
                val kwHit = matchWordLevel(keywordWords, tok)
                val sHit = matchWordLevel(summaryWords, tok)
                val gHit = maxOf(matchWordLevel(groupWords, tok), matchWordLevel(keyWords, tok))

                val best = maxOf(tHit, kwHit, sHit, gHit)
                if (best > 0) {
                    matchedTokens++
                    lexicalScore += when {
                        tHit == 2 -> 44f
                        tHit == 1 -> 34f
                        kwHit == 2 -> 30f
                        kwHit == 1 -> 22f
                        sHit == 2 -> 22f
                        sHit == 1 -> 15f
                        gHit == 2 -> 16f
                        else -> 11f
                    }
                }
            }
            if (contentTokens.size >= 2 && matchedTokens == contentTokens.size) {
                lexicalScore += 45f
            }

            // 3. Curated multi-word phrase & single-word synonym expansion (strictly word-boundary)
            var phraseSynHits = 0
            for (syn in phraseExpandedTerms) {
                val synWords = splitWords(syn)
                val inTitleOrKw = matchesWordTerm(titleWords, synWords) || matchesWordTerm(keywordWords, synWords)
                val inOther = !inTitleOrKw && (matchesWordTerm(summaryWords, synWords) || matchesWordTerm(groupWords, synWords))
                if (inTitleOrKw || inOther) {
                    lexicalScore += if (inTitleOrKw) 36f else 20f
                    phraseSynHits++
                    if (phraseSynHits >= 3) break
                }
            }

            var wordSynHits = 0
            for (syn in wordExpandedTerms) {
                val synWords = splitWords(syn)
                val inTitleOrKw = matchesWordTerm(titleWords, synWords) || matchesWordTerm(keywordWords, synWords)
                val inOther = !inTitleOrKw && matchesWordTerm(allFieldWords, synWords)
                if (inTitleOrKw || inOther) {
                    lexicalScore += if (inTitleOrKw) 22f else 12f
                    wordSynHits++
                    if (wordSynHits >= 3) break
                }
            }

            // Dampen single-word accidental overlaps on multi-word queries (e.g. "mode" in "Compact mode"
            // for "dark mode", or "save" in "Save thumbnail" for "save space")
            if (contentTokens.size >= 2 && matchedTokens == 1 && !directPhraseHit && phraseSynHits == 0) {
                lexicalScore *= if (wordSynHits == 0) 0.55f else 0.78f
            }

            // 4. Model2Vec semantic cosine boost (uses title + summary + keywords + group vectors)
            var score = lexicalScore
            if (queryVec != null) {
                val idKey = "${item.destinationId}|${item.key}|${item.title}"
                val itemVec = settingVectors[idKey]
                if (itemVec != null) {
                    val sim = SemanticSearchEngine.cosineSimilarity(queryVec, itemVec)
                    val simFloor = if (lexicalScore > 0f) 0.40f else 0.52f
                    if (sim >= simFloor) {
                        score += (sim - 0.36f) * 90f
                    }
                }
            }

            if (score >= MIN_SETTINGS_SCORE) {
                scored.add(item to score)
            }
        }

        scored.sortByDescending { it.second }
        if (scored.isEmpty()) return@withContext emptyList()

        val topScore = scored[0].second
        val dynamicFloor = if (topScore >= 90f) maxOf(MIN_SETTINGS_SCORE, topScore * 0.22f) else MIN_SETTINGS_SCORE
        scored
            .filter { it.second >= dynamicFloor }
            .take(MAX_SETTINGS_RESULTS)
            .map { it.first }
    }

    private fun splitWords(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<String>(12)
        val sb = StringBuilder(16)
        for (ch in text) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
            } else if (sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    /** Returns 2 for exact word match, 1 for word-prefix match (term len >= 3), 0 otherwise. */
    private fun matchWordLevel(words: List<String>, term: String): Int {
        if (words.isEmpty() || term.isEmpty()) return 0
        var prefix = false
        for (w in words) {
            if (w == term) return 2
            if (!prefix && term.length >= 3 && w.startsWith(term)) {
                prefix = true
            }
        }
        return if (prefix) 1 else 0
    }

    private fun containsWordSequence(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val limit = haystack.size - needle.size
        outer@ for (i in 0..limit) {
            for (j in needle.indices) {
                val h = haystack[i + j]
                val n = needle[j]
                val ok = if (j == needle.lastIndex && n.length >= 3) {
                    h == n || h.startsWith(n)
                } else {
                    h == n
                }
                if (!ok) continue@outer
            }
            return true
        }
        return false
    }

    private fun matchesWordTerm(fieldWords: List<String>, termWords: List<String>): Boolean {
        if (termWords.isEmpty()) return false
        return if (termWords.size == 1) {
            matchWordLevel(fieldWords, termWords[0]) > 0
        } else {
            containsWordSequence(fieldWords, termWords)
        }
    }

    private fun matchesQueryPhrase(fieldWords: List<String>, queryWords: List<String>, rawLower: String): Boolean {
        if (queryWords.isEmpty()) return false
        if (queryWords.size == 1) {
            val tok = queryWords[0]
            return if (tok.length <= 2) {
                fieldWords.any { it == tok }
            } else {
                fieldWords.any { it == tok || it.startsWith(tok) }
            }
        }
        return containsWordSequence(fieldWords, queryWords)
    }

    // -------------------------------------------------------------------------
    // 2. HISTORY SEARCH (Strictly HistoryItem IDs only)
    // -------------------------------------------------------------------------

    private data class MergedMediaSignal(
        val searchTags: String,
        val lyricsPlain: String,
        val lyricsRomanized: String,
        val embedding: ByteArray?,
        val inFtsHits: Boolean,
    )

    private class FtsLookup(hits: List<MediaSearchIndex>) {
        private val byMediaKey = HashMap<String, MediaSearchIndex>(hits.size * 2)
        private val byMediaId = HashMap<String, MutableList<MediaSearchIndex>>(hits.size * 2)
        private val byHistoryId = HashMap<Long, MutableList<MediaSearchIndex>>(hits.size * 2)
        private val byLowerPath = HashMap<String, MutableList<MediaSearchIndex>>(hits.size * 2)
        private val byTitleArtist = HashMap<String, MutableList<MediaSearchIndex>>(hits.size * 2)

        init {
            for (hit in hits) {
                if (hit.mediaKey.isNotBlank()) byMediaKey[hit.mediaKey] = hit
                if (hit.mediaId.isNotBlank()) {
                    byMediaId.getOrPut(hit.mediaId) { ArrayList(2) }.add(hit)
                }
                if (hit.historyId > 0L) {
                    byHistoryId.getOrPut(hit.historyId) { ArrayList(2) }.add(hit)
                }
                if (hit.filePath.isNotBlank()) {
                    byLowerPath.getOrPut(hit.filePath.lowercase(Locale.ROOT)) { ArrayList(2) }.add(hit)
                }
                titleArtistKey(hit.title, hit.artist)?.let { k ->
                    byTitleArtist.getOrPut(k) { ArrayList(2) }.add(hit)
                }
            }
        }

        fun collect(
            mediaKey: String? = null,
            mediaIds: List<String> = emptyList(),
            historyId: Long = 0L,
            filePath: String = "",
            title: String = "",
            artist: String = "",
        ): List<MediaSearchIndex> {
            val out = ArrayList<MediaSearchIndex>(4)
            val seen = HashSet<String>(4)
            fun addAllUnique(list: List<MediaSearchIndex>?) {
                if (list.isNullOrEmpty()) return
                for (row in list) {
                    if (seen.add(row.mediaKey)) out.add(row)
                }
            }
            if (!mediaKey.isNullOrBlank()) {
                byMediaKey[mediaKey]?.let { if (seen.add(it.mediaKey)) out.add(it) }
            }
            for (id in mediaIds) {
                if (id.isNotBlank()) addAllUnique(byMediaId[id])
            }
            if (historyId > 0L) addAllUnique(byHistoryId[historyId])
            if (filePath.isNotBlank()) addAllUnique(byLowerPath[filePath.lowercase(Locale.ROOT)])
            titleArtistKey(title, artist)?.let { addAllUnique(byTitleArtist[it]) }
            return out
        }
    }

    private fun mergeSignals(
        ftsRows: List<MediaSearchIndex>,
        metaRows: List<MediaSearchMetaRow>,
    ): MergedMediaSignal {
        var bestTags = ""
        var bestPlain = ""
        var bestRom = ""
        var bestEmb: ByteArray? = null

        for (row in ftsRows) {
            if (row.searchTags.length > bestTags.length) bestTags = row.searchTags
            if (row.lyricsPlain.length > bestPlain.length) {
                bestPlain = row.lyricsPlain
                bestRom = row.lyricsRomanized
            } else if (row.lyricsRomanized.length > bestRom.length) {
                bestRom = row.lyricsRomanized
            }
            if (bestEmb == null && row.embedding != null) bestEmb = row.embedding
        }
        for (meta in metaRows) {
            if (meta.searchTags.length > bestTags.length) bestTags = meta.searchTags
            if (bestEmb == null && meta.embedding != null) bestEmb = meta.embedding
        }
        return MergedMediaSignal(
            searchTags = bestTags,
            lyricsPlain = bestPlain,
            lyricsRomanized = bestRom,
            embedding = bestEmb,
            inFtsHits = ftsRows.isNotEmpty(),
        )
    }

    private fun titleArtistKey(title: String?, artist: String?): String? {
        val t = title?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 2 } ?: return null
        val a = artist?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 2 } ?: return null
        return "$t||$a"
    }

    private fun candidateMediaIds(
        mediaId: String,
        extraDeviceId: String? = null,
    ): Pair<List<String>, Long> {
        val historyId = when {
            mediaId.startsWith("dl:") -> mediaId.removePrefix("dl:").toLongOrNull() ?: 0L
            mediaId.startsWith("history:") -> mediaId.removePrefix("history:").toLongOrNull() ?: 0L
            else -> 0L
        }
        val ids = buildList {
            if (mediaId.isNotBlank()) add(mediaId)
            if (!extraDeviceId.isNullOrBlank()) add(extraDeviceId)
            if (historyId > 0L) {
                add("dl:$historyId")
                add("history:$historyId")
            }
        }.distinct()
        return ids to historyId
    }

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

        // Search across HISTORY + PLAY + DEVICE so online/cached lyrics saved under "dl:<id>"
        // or a matching file path always surface the corresponding History item.
        val ftsHits = if (ftsQuery.isNotBlank()) {
            runCatching { dao.searchFtsAll(ftsQuery, limit = 450) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val ftsLookup = FtsLookup(ftsHits)

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val allHistoryMeta = dao.getMetaBySourceType(MediaSearchScope.HISTORY)
        val scored = ArrayList<Pair<Long, Float>>(64)
        val seenHistoryIds = HashSet<Long>()

        for (meta in allHistoryMeta) {
            if (meta.historyId <= 0L) continue
            val matchedRows = ftsLookup.collect(
                mediaKey = meta.mediaKey,
                mediaIds = listOf(meta.mediaId, "dl:${meta.historyId}", "history:${meta.historyId}"),
                historyId = meta.historyId,
                filePath = meta.filePath,
                title = meta.title,
                artist = meta.artist,
            )
            val merged = mergeSignals(matchedRows, listOf(meta))
            val score = scoreMediaCandidate(
                parsed = parsed,
                title = meta.title,
                artist = meta.artist,
                album = meta.album,
                folder = meta.folder,
                searchTags = merged.searchTags,
                lyricsPlain = merged.lyricsPlain,
                lyricsRomanized = merged.lyricsRomanized,
                embedding = merged.embedding,
                queryVec = queryVec,
                inFtsHits = merged.inFtsHits,
            )
            if (score >= MIN_MEDIA_SCORE) {
                seenHistoryIds.add(meta.historyId)
                scored.add(meta.historyId to score)
            }
        }

        // Also include any un-backfilled History rows (and join any PLAY/DEVICE FTS lyrics by dl:<id> or path)
        val qLower = query.lowercase(Locale.ROOT)
        val fallbackRows = db.historyDao.getAllHistoryList()
        for (h in fallbackRows) {
            if (h.id in seenHistoryIds) continue
            val primaryPath = h.downloadPath.firstOrNull { it.isNotBlank() }.orEmpty()
            val matchedRows = ftsLookup.collect(
                mediaKey = "history:${h.id}",
                mediaIds = listOf("dl:${h.id}", "history:${h.id}"),
                historyId = h.id,
                filePath = primaryPath,
                title = h.title,
                artist = h.author,
            )
            val merged = mergeSignals(matchedRows, emptyList())
            val score = scoreMediaCandidate(
                parsed = parsed,
                title = h.title,
                artist = h.author,
                album = "",
                folder = "",
                searchTags = merged.searchTags.ifBlank { h.searchTags },
                lyricsPlain = merged.lyricsPlain,
                lyricsRomanized = merged.lyricsRomanized,
                embedding = merged.embedding,
                queryVec = queryVec,
                inFtsHits = merged.inFtsHits,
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

        // Lookup FTS hits across PLAY / HISTORY / DEVICE, then strictly merge & join onto scopedItems
        val ftsHits = if (ftsQuery.isNotBlank()) {
            runCatching { dao.searchFtsAll(ftsQuery, limit = 500) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val ftsLookup = FtsLookup(ftsHits)

        // Load lightweight metadata/embeddings across all scopes for tag & embedding merge
        val metaByMediaId = HashMap<String, MutableList<MediaSearchMetaRow>>()
        val metaByLowerPath = HashMap<String, MutableList<MediaSearchMetaRow>>()
        for (src in listOf(MediaSearchScope.HISTORY, MediaSearchScope.PLAY, MediaSearchScope.DEVICE)) {
            dao.getMetaBySourceType(src).forEach { row ->
                if (row.mediaId.isNotBlank()) {
                    metaByMediaId.getOrPut(row.mediaId) { ArrayList(2) }.add(row)
                }
                if (row.filePath.isNotBlank()) {
                    metaByLowerPath.getOrPut(row.filePath.lowercase(Locale.ROOT)) { ArrayList(2) }.add(row)
                }
            }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val scored = ArrayList<Pair<PlaybackItem, Float>>(scopedItems.size)
        val snippets = HashMap<String, String>()
        val snippetTerms = buildList {
            addAll(parsed.strictTokens)
            addAll(parsed.moodTriggerTerms)
            if (isEmpty()) addAll(parsed.normalizedTokens)
        }

        for (item in scopedItems) {
            val (ids, historyId) = candidateMediaIds(
                mediaId = item.mediaId,
                extraDeviceId = item.extras[DeviceMedia.KEY_DEVICE_MEDIA_ID],
            )
            val path = MediaSearchIndexer.resolveFilePath(context, item.localUri, item.extras)
            val ftsRows = ftsLookup.collect(
                mediaIds = ids,
                historyId = historyId,
                filePath = path,
                title = item.title,
                artist = item.artist.orEmpty(),
            )
            val metas = buildList {
                for (id in ids) metaByMediaId[id]?.let { addAll(it) }
                if (path.isNotBlank()) metaByLowerPath[path.lowercase(Locale.ROOT)]?.let { addAll(it) }
            }
            val merged = mergeSignals(ftsRows, metas)

            val tags = merged.searchTags
            val lyricsPlain = merged.lyricsPlain
            val lyricsRom = merged.lyricsRomanized
            val embedding = merged.embedding ?: if (queryVec != null) {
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
                inFtsHits = merged.inFtsHits,
            )

            if (score >= MIN_MEDIA_SCORE) {
                scored.add(item to score)
                if (lyricsPlain.isNotBlank() || lyricsRom.isNotBlank()) {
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
            runCatching { dao.searchFtsAll(ftsQuery, limit = 500) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val ftsLookup = FtsLookup(ftsHits)

        val deviceMetaById = dao.getMetaBySourceType(MediaSearchScope.DEVICE).associateBy { it.mediaId }
        val metaByLowerPath = HashMap<String, MutableList<MediaSearchMetaRow>>()
        for (src in listOf(MediaSearchScope.HISTORY, MediaSearchScope.PLAY, MediaSearchScope.DEVICE)) {
            dao.getMetaBySourceType(src).forEach { row ->
                if (row.filePath.isNotBlank()) {
                    metaByLowerPath.getOrPut(row.filePath.lowercase(Locale.ROOT)) { ArrayList(2) }.add(row)
                }
            }
        }

        val engineReady = SemanticSearchEngine.ensureLoaded(context)
        val queryVec = if (engineReady && query.length >= 2) {
            SemanticSearchEngine.encodeToUnitFloat(query)
        } else null

        val scored = ArrayList<Pair<DeviceMedia, Float>>(scopedMedia.size)
        val snippets = HashMap<String, String>()
        val snippetTerms = buildList {
            addAll(parsed.strictTokens)
            addAll(parsed.moodTriggerTerms)
            if (isEmpty()) addAll(parsed.normalizedTokens)
        }

        for (media in scopedMedia) {
            val id = media.mediaId
            val path = media.filePath?.takeIf { it.isNotBlank() }
                ?: deviceMetaById[id]?.filePath.orEmpty()
            val metas = buildList {
                deviceMetaById[id]?.let { add(it) }
                if (path.isNotBlank()) metaByLowerPath[path.lowercase(Locale.ROOT)]?.let { addAll(it) }
            }
            val mappedHistoryId = metas.firstOrNull { it.historyId > 0L }?.historyId ?: 0L
            val ids = buildList {
                add(id)
                if (mappedHistoryId > 0L) {
                    add("dl:$mappedHistoryId")
                    add("history:$mappedHistoryId")
                }
            }
            val ftsRows = ftsLookup.collect(
                mediaIds = ids,
                historyId = mappedHistoryId,
                filePath = path,
                title = media.title,
                artist = media.artist.orEmpty(),
            )
            val merged = mergeSignals(ftsRows, metas)

            val tags = merged.searchTags
            val folderName = media.folderPath.trim('/').substringAfterLast('/')
            val lyricsPlain = merged.lyricsPlain
            val lyricsRom = merged.lyricsRomanized
            val embedding = merged.embedding ?: if (queryVec != null) {
                SemanticSearchEngine.encodeToInt8(
                    MediaSearchIndexer.buildSemanticText(
                        media.title,
                        media.artist.orEmpty(),
                        media.album.orEmpty(),
                        folderName,
                        tags,
                    )
                )
            } else null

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
                inFtsHits = merged.inFtsHits,
            )

            if (score >= MIN_MEDIA_SCORE) {
                scored.add(media to score)
                if (lyricsPlain.isNotBlank() || lyricsRom.isNotBlank()) {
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
}
