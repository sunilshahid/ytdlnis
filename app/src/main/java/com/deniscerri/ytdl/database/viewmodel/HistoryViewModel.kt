package com.deniscerri.ytdl.database.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.DBManager.SORTING
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.repository.HistoryRepository
import com.deniscerri.ytdl.database.repository.HistoryRepository.HistorySortType
import com.deniscerri.ytdl.search.HybridSearchCoordinator
import com.deniscerri.ytdl.search.MediaSearchIndexer
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.SortCategory
import com.deniscerri.ytdl.util.SortOrderLabels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(application: Application) : AndroidViewModel(application) {
    private val repository : HistoryRepository
    val sortOrder = MutableStateFlow(SORTING.DESC)
    val sortType = MutableStateFlow(HistorySortType.DATE)
    val websiteFilter = MutableStateFlow("")
    val statusFilter = MutableStateFlow(HistoryStatus.ALL)
    private val queryFilter = MutableStateFlow("")
    val typeFilter = MutableStateFlow("")

    var filterCount : StateFlow<Int> = combine(
        websiteFilter,
        statusFilter
    ) { website, status ->
        val activeFilters = listOf(
            website.isNotEmpty(),
            status != HistoryStatus.ALL
        )
        activeFilters.count { it }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = 0
    )

    enum class HistoryStatus {
        DELETED, NOT_DELETED, ALL
    }

    var paginatedItems : Flow<PagingData<HistoryItem>>
    var websites : Flow<List<String>>
    var totalCount = MutableStateFlow(0)

    data class HistoryFilters(
        var type: String = "",
        var sortType: HistorySortType = HistorySortType.DATE,
        var sortOrder: SORTING = SORTING.DESC,
        var query: String = "",
        var status: HistoryStatus = HistoryStatus.ALL,
        var website: String = ""
    )

    init {
        val dao = DBManager.getInstance(application).historyDao
        repository = HistoryRepository(dao)
        websites = repository.websites
        MediaSearchIndexer.ensureHistoryBackfilledAsync(application)

        val filtersFlow = combine(
            combine(sortOrder, sortType, websiteFilter, ::Triple),
            combine(statusFilter, queryFilter, typeFilter, ::Triple)
        ) { (order, sort, site), (status, query, type) ->
            HistoryFilters(
                sortOrder = order,
                sortType = sort,
                website = site,
                status = status,
                query = query,
                type = type
            )
        }

        // Compute totalCount concurrently off-thread so it NEVER blocks Pager from emitting page 1
        viewModelScope.launch(Dispatchers.IO) {
            filtersFlow.collectLatest { f ->
                if (f.query.isBlank()) {
                    totalCount.value = repository.getFilteredIDs(
                        f.query, f.type, f.website, f.sortType, f.sortOrder, f.status
                    ).size
                } else {
                    delay(90L)
                    totalCount.value = resolveHybridHistoryItems(application, f).size
                }
            }
        }

        // Cache paged stream in viewModelScope so revisiting History renders cards on frame 0
        paginatedItems = filtersFlow.flatMapLatest { f ->
            if (f.query.isBlank()) {
                Pager(
                    config = PagingConfig(
                        pageSize = 30,
                        initialLoadSize = 30,
                        prefetchDistance = 10,
                        enablePlaceholders = false,
                    ),
                    pagingSourceFactory = {
                        repository.getPaginatedSource(f.query, f.type, f.website, f.sortType, f.sortOrder)
                    }
                ).flow.map { pagingData ->
                    when (f.status) {
                        HistoryStatus.DELETED -> pagingData.filter { item ->
                            item.downloadPath.any { !FileUtil.exists(it) }
                        }
                        HistoryStatus.NOT_DELETED -> pagingData.filter { item ->
                            item.downloadPath.any { FileUtil.exists(it) }
                        }
                        else -> pagingData
                    }
                }
            } else {
                // Strictly History-scoped Hybrid FTS4 + Mood + yt-dlp Tags + Lyrics + Model2Vec search
                flow {
                    delay(90L)
                    val matched = resolveHybridHistoryItems(application, f)
                    emit(PagingData.from(matched))
                }.flowOn(Dispatchers.IO)
            }
        }.cachedIn(viewModelScope)
    }

    private suspend fun resolveHybridHistoryItems(
        application: Application,
        f: HistoryFilters,
    ): List<HistoryItem> {
        val rankedIds = HybridSearchCoordinator.searchHistoryIds(application, f.query)
        if (rankedIds.isEmpty()) return emptyList()
        val fetched = repository.getAllByIDs(rankedIds).associateBy { it.id }
        val ordered = rankedIds.mapNotNull { fetched[it] }
        return ordered.filter { item ->
            val typeOk = f.type.isBlank() || item.type.toString().contains(f.type, ignoreCase = true)
            val siteOk = f.website.isBlank() || item.website.contains(f.website, ignoreCase = true)
            val statusOk = when (f.status) {
                HistoryStatus.DELETED -> item.downloadPath.any { !FileUtil.exists(it) }
                HistoryStatus.NOT_DELETED -> item.downloadPath.any { FileUtil.exists(it) }
                HistoryStatus.ALL -> true
            }
            typeOk && siteOk && statusOk
        }
    }

    fun setSorting(sort: HistorySortType) {
        if (sortType.value != sort) {
            val category = when (sort) {
                HistorySortType.DATE -> SortCategory.DATE_TIME
                HistorySortType.TITLE, HistorySortType.AUTHOR -> SortCategory.ALPHABETICAL
                HistorySortType.FILESIZE -> SortCategory.SIZE
            }
            sortOrder.value = if (SortOrderLabels.defaultDescending(category)) SORTING.DESC else SORTING.ASC
        } else {
            sortOrder.value = if (sortOrder.value == SORTING.DESC) {
                SORTING.ASC
            } else SORTING.DESC
        }
        sortType.value = sort
    }

    fun setWebsiteFilter(filter : String){
        websiteFilter.value = filter
    }

    fun setQueryFilter(filter: String){
        queryFilter.value = filter
    }

    fun setTypeFilter(filter: String){
        typeFilter.value = filter
    }

    fun setStatusFilter(status: HistoryStatus) {
        statusFilter.value = status
    }

    fun getIDsBetweenTwoItems(firstID: Long, secondID: Long): List<Long> {
        val ids = repository.getFilteredIDs(queryFilter.value, typeFilter.value, websiteFilter.value, sortType.value, sortOrder.value, statusFilter.value)
        val firstIndex = ids.indexOf(firstID)
        val secondIndex = ids.indexOf(secondID)
        return if (firstIndex > secondIndex) {
            ids.filterIndexed {index, _ -> index < firstIndex && index > secondIndex }
        }else {
            ids.filterIndexed {index, _ -> index > firstIndex && index < secondIndex }
        }
    }

    fun getItemIDsNotPresentIn(not: List<Long>) : List<Long> {
        val ids = repository.getFilteredIDs(queryFilter.value, typeFilter.value, websiteFilter.value, sortType.value, sortOrder.value, statusFilter.value)
        return ids.filter { !not.contains(it) }
    }

    fun getAll() : List<HistoryItem> {
        return repository.getAll()
    }

    fun getByID(id: Long) : HistoryItem? {
        return repository.getItem(id)
    }

    fun getAllByIDs(ids: List<Long>) : List<HistoryItem> {
        return repository.getAllByIDs(ids)
    }

    fun insert(item: HistoryItem) = viewModelScope.launch(Dispatchers.IO){
        repository.insert(item)
    }

    fun delete(item: HistoryItem, deleteFile: Boolean) = viewModelScope.launch(Dispatchers.IO){
        repository.delete(item, deleteFile)
        MediaSearchIndexer.deleteHistoryEntryAsync(getApplication(), item.id)
    }

    fun deleteAllWithIDs(ids: List<Long>, deleteFile: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteAllWithIDs(ids, deleteFile)
        MediaSearchIndexer.deleteHistoryEntriesAsync(getApplication(), ids)
    }

    fun deleteAllWithIDsCheckFiles(ids: List<Long>) = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteAllWithIDsCheckFiles(ids)
        MediaSearchIndexer.deleteHistoryEntriesAsync(getApplication(), ids)
    }

    fun getDownloadPathsFromIDs(ids: List<Long>) : List<List<String>> {
        return repository.getDownloadPathsFromIDs(ids)
    }

    fun getURLsFromIDs(ids: List<Long>) : List<String> {
        return repository.getURLsFromIDs(ids)
    }

    fun getURLS() : List<String> {
        val ids = getItemIDsNotPresentIn(listOf())
        return getURLsFromIDs(ids)
    }

    fun deleteAll(deleteFile: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteAll(deleteFile)
        MediaSearchIndexer.clearHistoryIndexAsync(getApplication())
    }

    fun deleteDuplicates() = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteDuplicates()
    }

    fun update(item: HistoryItem) = viewModelScope.launch(Dispatchers.IO){
        repository.update(item)
    }

    fun clearDeleted() = viewModelScope.launch(Dispatchers.IO) {
        repository.clearDeletedHistory()
    }

}