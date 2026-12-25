package com.deniscerri.ytdl.lyrics

import android.content.Context
import android.util.Log
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.models.LyricsCacheItem
import com.deniscerri.ytdl.lyrics.model.LyricsCandidate
import com.deniscerri.ytdl.lyrics.model.LyricsQuery
import com.deniscerri.ytdl.lyrics.model.ProviderLyrics
import com.deniscerri.ytdl.lyrics.parse.LyricsParserRegistry
import com.deniscerri.ytdl.playback.model.PlaybackItem
import com.deniscerri.ytdl.util.extractors.LrcLibUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Provider chain for lyrics: embedded tags -> sidecar -> cache -> providers.
 *
 * Synced sources win over plain text: an unsynchronized embedded tag is only used when no
 * timed lyrics are available. Network access is explicit and can be disabled, so plain local
 * playback never blocks on it.
 */
class LyricsRepository(private val context: Context) {

    private val dao = DBManager.getInstance(context.applicationContext).lyricsCacheDao

    suspend fun load(
        item: PlaybackItem,
        durationMs: Long = item.durationMs ?: 0L,
        forceRefresh: Boolean = false,
        allowNetwork: Boolean = true
    ): LyricsDocument? = withContext(Dispatchers.IO) {
        val title = item.title.ifBlank { return@withContext null }
        val artist = item.artist
        val album = item.album
        // An unsynchronized tag is a last resort, not a replacement for timed lyrics: keep it
        // aside so it cannot hide a synced sidecar/cache/provider result, and fall back to it
        // only when nothing timed exists (e.g. offline playback).
        var unsyncedEmbedded: LyricsDocument? = null

        if (!forceRefresh) {
            // Explicit user searches/imports (ONLINE/USER) always take priority over embedded tags;
            // other synced cached sources also win over plain embedded text.
            dao.getByMediaId(item.mediaId)?.let { cached ->
                val cachedSource = runCatching { LyricsSource.valueOf(cached.source) }.getOrNull()
                val isUserSelected = cachedSource == LyricsSource.ONLINE || cachedSource == LyricsSource.USER
                if (cachedSource != null && (isUserSelected || (cachedSource != LyricsSource.EMBEDDED && cached.isSynced))) {
                    val document = LyricsParserRegistry.parse(
                        raw = cached.rawLyrics,
                        formatHint = runCatching { LyricsFormat.valueOf(cached.format) }.getOrNull(),
                        mediaId = item.mediaId,
                        title = title,
                        artist = artist,
                        album = album,
                        source = cachedSource,
                        providerId = cached.providerId,
                        providerName = LyricsProviderRegistry.getProvider(cached.providerId)?.displayName,
                        offsetMs = cached.offsetMs
                    )
                    if (document.lines.isNotEmpty()) return@withContext document
                }
            }

            LyricsTagReader.read(context, item.localUri)?.let { embedded ->
                val document = LyricsParserRegistry.parse(
                    raw = embedded.raw,
                    formatHint = embedded.format,
                    mediaId = item.mediaId,
                    title = title,
                    artist = artist,
                    album = album,
                    source = LyricsSource.EMBEDDED
                )
                if (document.lines.isNotEmpty()) {
                    if (document.isSynced) {
                        cache(item, document, durationMs)
                        return@withContext document
                    }
                    // Not cached yet: caching here would make the cache tier below return the
                    // plain text before a provider ever gets a chance to supply timed lyrics.
                    unsyncedEmbedded = document
                }
            }

            val localFolderUri = androidx.preference.PreferenceManager
                .getDefaultSharedPreferences(context)
                .getString(com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore.KEY_LOCAL_FOLDER_URI, null)
            LyricsSidecarReader.findInLocalFolder(context, localFolderUri, title, artist, item.localUri)?.let { localDoc ->
                val document = LyricsParserRegistry.parse(
                    raw = localDoc.raw,
                    formatHint = localDoc.format,
                    mediaId = item.mediaId,
                    title = title,
                    artist = artist,
                    album = album,
                    source = LyricsSource.SIDECAR
                )
                if (document.lines.isNotEmpty()) {
                    cache(item, document, durationMs)
                    return@withContext document
                }
            }

            LyricsSidecarReader.find(context, item.localUri, title)?.let { sidecar ->
                val document = LyricsParserRegistry.parse(
                    raw = sidecar.raw,
                    formatHint = sidecar.format,
                    mediaId = item.mediaId,
                    title = title,
                    artist = artist,
                    album = album,
                    source = LyricsSource.SIDECAR
                )
                if (document.lines.isNotEmpty()) {
                    cache(item, document, durationMs)
                    return@withContext document
                }
            }

            dao.getByMediaId(item.mediaId)?.let { cached ->
                val document = LyricsParserRegistry.parse(
                    raw = cached.rawLyrics,
                    formatHint = runCatching { LyricsFormat.valueOf(cached.format) }.getOrNull(),
                    mediaId = item.mediaId,
                    title = title,
                    artist = artist,
                    album = album,
                    source = LyricsSource.CACHE,
                    providerId = cached.providerId,
                    providerName = LyricsProviderRegistry.getProvider(cached.providerId)?.displayName,
                    offsetMs = cached.offsetMs
                )
                if (document.lines.isNotEmpty()) return@withContext document
            }
        }

        if (!allowNetwork || (title.isBlank() && artist.isNullOrBlank())) {
            return@withContext unsyncedEmbedded
                ?: loadCacheIgnoreOffset(item, title, artist, album)
        }

        val enabled = LyricsProviderRegistry.ordered(context).filter { it.isEnabled(context) }
        if (enabled.isNotEmpty()) {
            val query = LyricsQuery(
                mediaId = item.mediaId,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                localUri = item.localUri
            )

            val remoteLyrics = coroutineScope {
                val resultsChannel = Channel<Pair<Int, ProviderLyrics?>>(
                    capacity = enabled.size
                )
                val jobs = enabled.mapIndexed { idx, provider ->
                    launch {
                        val res = withTimeoutOrNull(8_000L) {
                            runCatching { provider.fetch(query) }.getOrNull()
                        }
                        resultsChannel.trySend(idx to res)
                    }
                }

                try {
                    val received = arrayOfNulls<ProviderLyrics?>(enabled.size)
                    val done = BooleanArray(enabled.size)
                    var completedCount = 0
                    var bestValidIdx = Int.MAX_VALUE
                    var priorityGraceDeadlineMs = Long.MAX_VALUE
                    val hardDeadlineMs = android.os.SystemClock.elapsedRealtime() + 18_000L

                    while (completedCount < enabled.size) {
                        if (bestValidIdx < enabled.size) {
                            var higherStillPending = false
                            for (i in 0 until bestValidIdx) {
                                if (!done[i]) {
                                    higherStillPending = true
                                    break
                                }
                            }
                            if (!higherStillPending) break
                        }

                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        val remainingMs = minOf(hardDeadlineMs - nowMs, priorityGraceDeadlineMs - nowMs)
                        if (remainingMs <= 0L) break

                        val next = withTimeoutOrNull(remainingMs) {
                            resultsChannel.receiveCatching().getOrNull()
                        } ?: break

                        val (idx, res) = next
                        done[idx] = true
                        completedCount++
                        if (res != null && res.raw.isNotBlank()) {
                            received[idx] = res
                            if (idx < bestValidIdx) {
                                bestValidIdx = idx
                                if (bestValidIdx > 0 && priorityGraceDeadlineMs == Long.MAX_VALUE) {
                                    priorityGraceDeadlineMs = android.os.SystemClock.elapsedRealtime() + 1_500L
                                }
                            }
                        }
                    }

                    if (bestValidIdx < enabled.size) received[bestValidIdx] else null
                } finally {
                    jobs.forEach { it.cancel() }
                    resultsChannel.close()
                }
            }

            if (remoteLyrics != null) {
                val document = LyricsParserRegistry.parse(
                    raw = remoteLyrics.raw,
                    formatHint = remoteLyrics.format,
                    mediaId = item.mediaId,
                    title = title,
                    artist = artist,
                    album = album,
                    source = LyricsSource.ONLINE,
                    providerId = remoteLyrics.providerId,
                    providerName = remoteLyrics.providerName
                )
                if (document.lines.isNotEmpty()) {
                    cache(item, document, durationMs)
                    return@withContext document
                }
            }
        }

        val fallback = unsyncedEmbedded ?: loadCacheIgnoreOffset(item, title, artist, album)
        if (fallback != null && fallback === unsyncedEmbedded) {
            cache(item, fallback, durationMs)
        }
        return@withContext fallback
    }

    private suspend fun loadCacheIgnoreOffset(
        item: PlaybackItem,
        title: String,
        artist: String?,
        album: String?
    ): LyricsDocument? {
        val cached = dao.getByMediaId(item.mediaId) ?: return null
        val document = LyricsParserRegistry.parse(
            raw = cached.rawLyrics,
            formatHint = runCatching { LyricsFormat.valueOf(cached.format) }.getOrNull(),
            mediaId = item.mediaId,
            title = title,
            artist = artist,
            album = album,
            source = LyricsSource.CACHE,
            providerId = cached.providerId,
            providerName = LyricsProviderRegistry.getProvider(cached.providerId)?.displayName,
            offsetMs = cached.offsetMs
        )
        return document.takeIf { it.lines.isNotEmpty() }
    }

    suspend fun searchCandidates(query: LyricsQuery): List<LyricsCandidate> = withContext(Dispatchers.IO) {
        val enabled = LyricsProviderRegistry.ordered(context).filter { it.isEnabled(context) }
        if (enabled.isEmpty()) return@withContext emptyList()

        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        val preferWordSync = prefs.getBoolean("lyrics_prefer_word_sync", true)
        val preferredLanguage = prefs.getString(
            com.deniscerri.ytdl.lyrics.theme.LyricsThemeStore.KEY_LANGUAGE,
            "default"
        ) ?: "default"

        val allCandidates = supervisorScope {
            val deferred = enabled.map { provider ->
                async {
                    withTimeoutOrNull(8_000L) {
                        runCatching { provider.search(query) }.getOrNull()
                    } ?: emptyList()
                }
            }
            deferred.awaitAll().flatten()
        }

        val targetDurationSec = (query.durationMs / 1000L).toInt()
        val providerRank = enabled.mapIndexed { idx, p -> p.id to idx }.toMap()

        // Dedupe identical raw lyrics across providers too, so the search dialog doesn't show
        // the same LRCLIB/LyricsPlus result twice.
        allCandidates.distinctBy { it.raw }
            .sortedWith(
                compareBy<LyricsCandidate> {
                    if (preferredLanguage == "default") 0 else scriptPreferenceRank(it.preview, preferredLanguage)
                }.thenBy {
                    if (preferWordSync) (if (it.hasWordTimings) 0 else if (it.isSynced) 1 else 2)
                    else (if (it.isSynced) 0 else 1)
                }.thenBy {
                    if (targetDurationSec > 0 && it.durationSec > 0) {
                        kotlin.math.abs(it.durationSec - targetDurationSec)
                    } else {
                        1000
                    }
                }.thenBy {
                    providerRank[it.providerId] ?: 99
                }
            )
    }

    private fun scriptPreferenceRank(sample: String, preferredLanguage: String): Int {
        if (sample.isBlank()) return 1
        var latin = 0
        var devanagari = 0
        var gurmukhi = 0
        var japanese = 0
        var korean = 0
        var arabic = 0
        for (ch in sample) {
            when (ch.code) {
                in 0x0041..0x024F -> latin++
                in 0x0900..0x097F -> devanagari++
                in 0x0A00..0x0A7F -> gurmukhi++
                in 0x3040..0x30FF -> japanese++
                in 0xAC00..0xD7AF, in 0x1100..0x11FF -> korean++
                in 0x0600..0x06FF -> arabic++
            }
        }
        val matches = when (preferredLanguage) {
            "en", "es" -> latin > (devanagari + gurmukhi + japanese + korean + arabic)
            "hi" -> devanagari > 0
            "pa" -> gurmukhi > 0
            "ja" -> japanese > 0
            "ko" -> korean > 0
            "ar" -> arabic > 0
            else -> true
        }
        return if (matches) 0 else 1
    }

    suspend fun applyCandidate(
        item: PlaybackItem,
        candidate: LyricsCandidate,
        durationMs: Long
    ): LyricsDocument? = withContext(Dispatchers.IO) {
        val document = LyricsParserRegistry.parse(
            raw = candidate.raw,
            formatHint = candidate.format,
            mediaId = item.mediaId,
            title = candidate.trackName.ifBlank { item.title },
            artist = candidate.artistName ?: item.artist,
            album = candidate.albumName ?: item.album,
            source = LyricsSource.ONLINE,
            providerId = candidate.providerId,
            providerName = candidate.providerName
        )
        if (document.lines.isNotEmpty()) {
            cache(item, document, durationMs)
            return@withContext document
        }
        null
    }

    suspend fun saveUserLyrics(item: PlaybackItem, raw: String, durationMs: Long = 0L): LyricsDocument? {
        val document = LyricsParserRegistry.parse(
            raw = raw,
            mediaId = item.mediaId,
            title = item.title,
            artist = item.artist,
            album = item.album,
            source = LyricsSource.USER
        )
        if (document.lines.isEmpty()) return null
        cache(item, document, durationMs)
        return document
    }

    suspend fun updateOffset(mediaId: String, offsetMs: Long) {
        dao.updateOffset(mediaId, offsetMs)
        _updates.tryEmit(LyricsChangeEvent(mediaId = mediaId, offsetMs = offsetMs))
    }

    suspend fun clear(mediaId: String) {
        dao.delete(mediaId)
        _updates.tryEmit(LyricsChangeEvent(mediaId = mediaId, cleared = true))
        com.deniscerri.ytdl.search.MediaSearchIndexer.clearLyricsAsync(context, mediaId)
    }

    private suspend fun cache(item: PlaybackItem, document: LyricsDocument, durationMs: Long) {
        runCatching {
            val raw = if (document.raw.isNotBlank()) document.raw else serialize(document)
            dao.upsert(
                LyricsCacheItem(
                    mediaId = item.mediaId,
                    videoId = item.videoId,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationMs = durationMs.takeIf { it > 0 } ?: 0L,
                    rawLyrics = raw,
                    format = document.format.name,
                    source = document.source.name,
                    providerId = document.providerId,
                    offsetMs = document.offsetMs,
                    isSynced = document.isSynced
                )
            )
            _updates.tryEmit(LyricsChangeEvent(mediaId = item.mediaId, document = document))
            com.deniscerri.ytdl.search.MediaSearchIndexer.indexLyricsAsync(context, item, raw)
        }.onFailure { Log.w(TAG, "Could not cache lyrics for ${item.mediaId}", it) }
    }

    private fun serialize(document: LyricsDocument): String {
        if (!document.isSynced) return document.lines.joinToString("\n") { it.text }
        val hasWords = document.hasWordTimings
        return document.lines.joinToString("\n") { line ->
            val start = line.startMs ?: 0L
            val stamp = formatLrcStamp(start)
            val body = buildString {
                if (hasWords && line.words.isNotEmpty()) {
                    line.words.forEachIndexed { wIdx, word ->
                        append(formatLrcWordStamp(word.startMs ?: start))
                        append(word.text)
                        if (word.hasTrailingSpace && wIdx < line.words.lastIndex) {
                            append(' ')
                        }
                    }
                } else {
                    append(line.text)
                }
            }.trimEnd()
            // A translation round-trips as a second line sharing the timestamp; parseLrc
            // recognises the duplicated stamp and pairs it back into LyricsLine.translation.
            if (line.translation.isNullOrBlank()) {
                "$stamp$body"
            } else {
                "$stamp$body\n$stamp${line.translation}"
            }
        }
    }

    private fun formatLrcStamp(ms: Long): String = String.format(
        java.util.Locale.US, "[%02d:%02d.%02d]", ms / 60_000, (ms % 60_000) / 1000, (ms % 1000) / 10
    )

    private fun formatLrcWordStamp(ms: Long): String = String.format(
        java.util.Locale.US, "<%02d:%02d.%02d>", ms / 60_000, (ms % 60_000) / 1000, (ms % 1000) / 10
    )

    data class LyricsChangeEvent(
        val mediaId: String,
        val document: LyricsDocument? = null,
        val offsetMs: Long? = null,
        val cleared: Boolean = false
    )

    companion object {
        private const val TAG = "LyricsRepository"
        private val _updates = MutableSharedFlow<LyricsChangeEvent>(extraBufferCapacity = 16)
        val updates: SharedFlow<LyricsChangeEvent> = _updates.asSharedFlow()
    }
}
