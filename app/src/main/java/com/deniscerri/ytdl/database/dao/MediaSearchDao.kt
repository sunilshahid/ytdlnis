package com.deniscerri.ytdl.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.deniscerri.ytdl.database.models.MediaSearchIndex
import com.deniscerri.ytdl.database.models.MediaSearchMetaRow

@Dao
interface MediaSearchDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaSearchIndex): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaSearchIndex>)

    @Query("SELECT * FROM media_search_index WHERE mediaKey = :mediaKey LIMIT 1")
    suspend fun getByMediaKey(mediaKey: String): MediaSearchIndex?

    @Query("SELECT * FROM media_search_index WHERE mediaId = :mediaId")
    suspend fun getByMediaId(mediaId: String): List<MediaSearchIndex>

    @Query("SELECT * FROM media_search_index WHERE filePath = :filePath")
    suspend fun getByFilePath(filePath: String): List<MediaSearchIndex>

    @Query("SELECT COUNT(*) FROM media_search_index WHERE sourceType = :sourceType")
    suspend fun countBySourceType(sourceType: String): Int

    @Query(
        """
        SELECT mediaKey, sourceType, historyId, mediaId, filePath,
               title, artist, album, folder, searchTags, embedding, contentHash
        FROM media_search_index
        WHERE sourceType = :sourceType
        """
    )
    suspend fun getMetaBySourceType(sourceType: String): List<MediaSearchMetaRow>

    @Query(
        """
        SELECT m.*
        FROM media_search_index m
        JOIN media_search_fts f ON m.rowid = f.rowid
        WHERE m.sourceType = :sourceType AND media_search_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchFtsBySource(
        sourceType: String,
        ftsQuery: String,
        limit: Int = 250,
    ): List<MediaSearchIndex>

    @Query(
        """
        SELECT m.*
        FROM media_search_index m
        JOIN media_search_fts f ON m.rowid = f.rowid
        WHERE media_search_fts MATCH :ftsQuery
        LIMIT :limit
        """
    )
    suspend fun searchFtsAll(
        ftsQuery: String,
        limit: Int = 350,
    ): List<MediaSearchIndex>

    @Query(
        """
        UPDATE media_search_index
        SET lyricsPlain = :lyricsPlain, lyricsRomanized = :lyricsRomanized, updatedAt = :updatedAt
        WHERE mediaId = :mediaId OR (:filePath != '' AND LOWER(filePath) = LOWER(:filePath))
        """
    )
    suspend fun updateLyricsForMedia(
        mediaId: String,
        filePath: String,
        lyricsPlain: String,
        lyricsRomanized: String,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        """
        UPDATE media_search_index
        SET lyricsPlain = :lyricsPlain, lyricsRomanized = :lyricsRomanized, updatedAt = :updatedAt
        WHERE mediaId IN (:mediaIds)
           OR (:historyId > 0 AND historyId = :historyId)
           OR (:filePath != '' AND LOWER(filePath) = LOWER(:filePath))
        """
    )
    suspend fun updateLyricsForTargets(
        mediaIds: List<String>,
        historyId: Long,
        filePath: String,
        lyricsPlain: String,
        lyricsRomanized: String,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        """
        UPDATE media_search_index
        SET lyricsPlain = '', lyricsRomanized = '', updatedAt = :updatedAt
        WHERE mediaId IN (:mediaIds) OR (:historyId > 0 AND historyId = :historyId)
        """
    )
    suspend fun clearLyricsForTargets(
        mediaIds: List<String>,
        historyId: Long,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query("DELETE FROM media_search_index WHERE historyId = :historyId")
    suspend fun deleteByHistoryId(historyId: Long)

    @Query("DELETE FROM media_search_index WHERE historyId IN (:historyIds)")
    suspend fun deleteByHistoryIds(historyIds: List<Long>)

    @Query("DELETE FROM media_search_index WHERE sourceType = :sourceType")
    suspend fun deleteBySourceType(sourceType: String)

    @Query("DELETE FROM media_search_index WHERE mediaKey = :mediaKey")
    suspend fun deleteByMediaKey(mediaKey: String)

    @Query(
        """
        DELETE FROM media_search_index
        WHERE mediaId IN (:mediaIds)
           OR (:filePath != '' AND LOWER(filePath) = LOWER(:filePath))
        """
    )
    suspend fun deleteByMediaIdsOrPath(mediaIds: List<String>, filePath: String)
}
