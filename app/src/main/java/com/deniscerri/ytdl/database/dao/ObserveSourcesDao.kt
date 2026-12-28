package com.deniscerri.ytdl.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.deniscerri.ytdl.database.models.observeSources.ObserveSourcesItem
import com.deniscerri.ytdl.database.repository.ObserveSourcesRepository
import kotlinx.coroutines.flow.Flow

@Dao
interface ObserveSourcesDao {
    @Query("SELECT * FROM sources ORDER BY id DESC")
    fun getAllSources() : List<ObserveSourcesItem>

    @Query("SELECT * FROM sources WHERE url = :url LIMIT 1")
    fun getByURL(url: String) : ObserveSourcesItem

    @Query("SELECT * FROM sources WHERE id = :id LIMIT 1")
    fun getByID(id: Long) : ObserveSourcesItem

    @Query("SELECT * FROM sources WHERE id = :id LIMIT 1")
    fun getByIDOrNull(id: Long) : ObserveSourcesItem?

    @Query("SELECT * FROM sources ORDER BY id DESC")
    fun getAllSourcesFlow() : Flow<List<ObserveSourcesItem>>

    @Query("SELECT EXISTS(SELECT * FROM sources WHERE url=:url LIMIT 1)")
    fun checkIfExistsWithSameURL(url: String) : Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: ObserveSourcesItem) : Long

    @Query("DELETE FROM sources")
    suspend fun deleteAll()

    @Query("DELETE FROM sources WHERE id=:itemId")
    suspend fun delete(itemId: Long)

    @Update(onConflict = OnConflictStrategy.REPLACE)
    suspend fun update(item: ObserveSourcesItem)

    /**
     * HIGH-11: Atomically appends a Vault Observe dedup token to the latest row so concurrent
     * `ObserveSourceWorker` runs and `VaultDownloadQueue.completeJob` calls never clobber updates.
     */
    @Transaction
    suspend fun appendProcessedLinkIfVault(sourceId: Long, dedupToken: String): Boolean {
        val fresh = getByIDOrNull(sourceId) ?: return false
        if (!fresh.downloadItemTemplate.vaultMode) return false
        if (!fresh.alreadyProcessedLinks.contains(dedupToken)) {
            fresh.alreadyProcessedLinks.add(dedupToken)
            update(fresh)
        }
        return true
    }

    /**
     * HIGH-11: Atomically merges an Observe scan's newly-ignored links, confirmed processed links,
     * runCount increment, and optional terminal status onto the freshest database row.
     */
    @Transaction
    suspend fun recordObserveRunCompletion(
        sourceId: Long,
        addProcessedLinks: List<String>,
        addIgnoredLinks: List<String>,
        incrementRunCount: Boolean,
        newStatus: ObserveSourcesRepository.SourceStatus?,
    ): ObserveSourcesItem? {
        val fresh = getByIDOrNull(sourceId) ?: return null
        var changed = false
        for (link in addProcessedLinks) {
            if (link.isNotBlank() && !fresh.alreadyProcessedLinks.contains(link)) {
                fresh.alreadyProcessedLinks.add(link)
                changed = true
            }
        }
        for (link in addIgnoredLinks) {
            if (link.isNotBlank() && !fresh.ignoredLinks.contains(link)) {
                fresh.ignoredLinks.add(link)
                changed = true
            }
        }
        if (incrementRunCount) {
            fresh.runCount += 1
            changed = true
        }
        if (newStatus != null && fresh.status != newStatus) {
            fresh.status = newStatus
            changed = true
        }
        if (changed) {
            update(fresh)
        }
        return fresh
    }
}