package com.deniscerri.ytdl.database.models

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Scope constants for [MediaSearchIndex.sourceType]. Every search UI strictly filters by its
 * own scope so Settings, History, Device Files, Recent, Liked, and Audio/Video never bleed together.
 */
object MediaSearchScope {
    const val HISTORY = "HISTORY"
    const val DEVICE = "DEVICE"
    const val PLAY = "PLAY"
}

/**
 * Backing content table for [MediaSearchFts] plus compact 128-dim int8 semantic embeddings.
 * Heavy lyrics text lives exclusively here (never loaded by normal History/Play list queries).
 * Incognito and Private Vault items are strictly excluded from indexing.
 */
@Entity(
    tableName = "media_search_index",
    indices = [
        Index(value = ["mediaKey"], unique = true),
        Index(value = ["sourceType"]),
        Index(value = ["historyId"]),
        Index(value = ["mediaId"]),
    ]
)
data class MediaSearchIndex(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "rowid")
    val rowid: Long = 0,
    val mediaKey: String,
    val sourceType: String,
    val historyId: Long = 0L,
    val mediaId: String = "",
    val filePath: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val folder: String = "",
    val searchTags: String = "",
    val lyricsPlain: String = "",
    val lyricsRomanized: String = "",
    val embedding: ByteArray? = null,
    val contentHash: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaSearchIndex) return false
        return rowid == other.rowid &&
            mediaKey == other.mediaKey &&
            sourceType == other.sourceType &&
            historyId == other.historyId &&
            mediaId == other.mediaId &&
            filePath == other.filePath &&
            title == other.title &&
            artist == other.artist &&
            album == other.album &&
            folder == other.folder &&
            searchTags == other.searchTags &&
            lyricsPlain == other.lyricsPlain &&
            lyricsRomanized == other.lyricsRomanized &&
            embedding.contentEquals(other.embedding) &&
            contentHash == other.contentHash &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = rowid.hashCode()
        result = 31 * result + mediaKey.hashCode()
        result = 31 * result + sourceType.hashCode()
        result = 31 * result + historyId.hashCode()
        result = 31 * result + mediaId.hashCode()
        result = 31 * result + contentHash.hashCode()
        result = 31 * result + (embedding?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * External-content SQLite FTS4 virtual table kept automatically in sync with [MediaSearchIndex]
 * via Room-generated SQLite triggers. Supports sub-2ms unicode prefix & phrase matching.
 */
@Fts4(
    contentEntity = MediaSearchIndex::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "media_search_fts")
data class MediaSearchFts(
    val title: String,
    val artist: String,
    val album: String,
    val folder: String,
    val searchTags: String,
    val lyricsPlain: String,
    val lyricsRomanized: String,
)

/**
 * Lightweight projection without full lyrics strings for fast semantic vector & tag scoring.
 */
data class MediaSearchMetaRow(
    val mediaKey: String,
    val sourceType: String,
    val historyId: Long,
    val mediaId: String,
    val filePath: String,
    val title: String,
    val artist: String,
    val album: String,
    val folder: String,
    val searchTags: String,
    val embedding: ByteArray?,
    val contentHash: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaSearchMetaRow) return false
        return mediaKey == other.mediaKey && contentHash == other.contentHash
    }

    override fun hashCode(): Int = 31 * mediaKey.hashCode() + contentHash.hashCode()
}
