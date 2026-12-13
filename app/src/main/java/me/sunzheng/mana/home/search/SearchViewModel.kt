package me.sunzheng.mana.home.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.NetworkBoundResource
import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.FavirouteDao
import me.sunzheng.mana.core.net.v2.database.FavriouteEntity
import me.sunzheng.mana.home.search.data.BangumiSearchRepository
import me.sunzheng.mana.home.search.data.SearchHistoryStore
import me.sunzheng.mana.home.search.domain.DEFAULT_SEARCH_LIMIT
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchOrderBy
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchSortOrder
import javax.inject.Inject

/** Default debounce delay (ms) for live local suggestions while typing. */
internal const val DEFAULT_SUGGEST_DEBOUNCE_MILLIS = 200L

/**
 * Immutable Compose UI state for SearchScreen (architecture v2.1 §2.2 / §3.2.2).
 * Placed in `home.search` so `home.search.domain` remains 100% pure Kotlin.
 */
@Immutable
data class SearchUiState(
    val inputQuery: String = "",
    val query: String = "",
    val hasActiveSearch: Boolean = false,
    val selectedType: SearchItemType? = null,
    val selectedSubType: String? = null,
    val selectedEps: Int? = null,
    val sortOrder: SearchSortOrder = SearchSortOrder.DESC,
    val primaryItems: List<SearchRankedItem> = emptyList(),
    val localSummarySupplement: List<SearchRankedItem> = emptyList(),
    val totalRemote: Int = 0,
    val remoteOffset: Int = 0,
    val hasMoreRemote: Boolean = false,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isFirstPageBatch: Boolean = true,
    val usedLegacyFallback: Boolean = false,
    val legacyBannerDismissed: Boolean = false,
    val isOfflineFallback: Boolean = false,
    val errorMessage: String? = null,
    val refreshErrorMessage: String? = null,
    val loadMoreError: String? = null,
    val history: List<String> = emptyList(),
    val localSuggestions: List<SearchBangumiItem> = emptyList(),
) {
    val hasFilters: Boolean
        get() = selectedType != null ||
            !selectedSubType.isNullOrBlank() ||
            (selectedEps != null && selectedEps >= 1)

    val hasResults: Boolean
        get() = primaryItems.isNotEmpty() || localSummarySupplement.isNotEmpty()

    val displayedCount: Int
        get() = primaryItems.size + localSummarySupplement.size

    val isEmpty: Boolean
        get() = hasActiveSearch &&
            !hasResults &&
            !isLoading &&
            !isRefreshing &&
            !isLoadingMore &&
            errorMessage == null

    val canLoadMore: Boolean
        get() = hasActiveSearch &&
            hasMoreRemote &&
            !isLoading &&
            !isRefreshing &&
            !isLoadingMore &&
            errorMessage == null &&
            loadMoreError == null

    val showLegacyBanner: Boolean
        get() = usedLegacyFallback && !legacyBannerDismissed
}

/**
 * Search ViewModel (T4): orchestrates `GET /api/v2/bangumi` + C1-b fallback, local FTS4/LIKE
 * secondary matching, `limit=15` cursor pagination, filter/sort cancellation & reset,
 * 200ms debounced local suggestions, and history persistence.
 *
 * Legacy `query(word)` / `loadMore()` are retained solely for `SearchResultActivity`.
 */
@HiltViewModel
class SearchViewModel internal constructor(
    private val bangumiSearchRepository: BangumiSearchRepository,
    private val historyStore: SearchHistoryStore,
    private val legacyRepository: SearchRepository?,
    private val suggestDebounceMillis: Long,
    private val testScope: CoroutineScope?,
) : ViewModel() {

    @Inject
    constructor(
        bangumiSearchRepository: BangumiSearchRepository,
        historyStore: SearchHistoryStore,
        legacyRepository: SearchRepository,
    ) : this(
        bangumiSearchRepository = bangumiSearchRepository,
        historyStore = historyStore,
        legacyRepository = legacyRepository,
        suggestDebounceMillis = DEFAULT_SUGGEST_DEBOUNCE_MILLIS,
        testScope = null,
    )

    /** Legacy `SearchResultActivity` fields. */
    var count = -1
    var page = 1
    lateinit var key: String

    private val vmScope: CoroutineScope
        get() = testScope ?: viewModelScope

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null
    private var suggestJob: Job? = null
    private var historyJob: Job? = null

    private var searchGeneration: Long = 0L
    private var loadMoreGeneration: Long = 0L

    init {
        bangumiSearchRepository.warmupLocalIndex()
        refreshHistory()
    }

    fun onQueryChange(rawValue: String) {
        val current = _uiState.value
        if (rawValue == current.inputQuery) return
        if (rawValue.isBlank()) {
            clearQuery()
            return
        }

        val trimmed = rawValue.trim()
        val stayInResults = current.hasActiveSearch && trimmed == current.query
        if (stayInResults) {
            _uiState.value = current.copy(inputQuery = rawValue)
            return
        }

        cancelSearchRequests()
        suggestJob?.cancel()
        _uiState.value = current.copy(
            inputQuery = rawValue,
            hasActiveSearch = false,
            primaryItems = emptyList(),
            localSummarySupplement = emptyList(),
            totalRemote = 0,
            remoteOffset = 0,
            hasMoreRemote = false,
            isLoading = false,
            isRefreshing = false,
            isLoadingMore = false,
            isFirstPageBatch = true,
            isOfflineFallback = false,
            errorMessage = null,
            refreshErrorMessage = null,
            loadMoreError = null,
        )

        suggestJob = vmScope.launch {
            if (suggestDebounceMillis > 0L) {
                delay(suggestDebounceMillis)
            }
            val suggestions = bangumiSearchRepository.suggestLocal(trimmed)
            val latest = _uiState.value
            if (latest.inputQuery == rawValue && !latest.hasActiveSearch) {
                _uiState.value = latest.copy(localSuggestions = suggestions)
            }
        }
    }

    fun submitQuery(rawWord: String = _uiState.value.inputQuery) {
        val trimmed = rawWord.trim()
        val current = _uiState.value
        if (trimmed.isEmpty() && !current.hasFilters) return

        suggestJob?.cancel()
        if (trimmed.isNotEmpty()) {
            recordHistory(trimmed)
        }
        val nextState = current.copy(
            inputQuery = trimmed,
            query = trimmed,
            hasActiveSearch = true,
            localSuggestions = emptyList(),
        )
        launchFirstPageSearch(baseState = nextState, keepExistingOnLoad = false)
    }

    fun selectQuickCategory(type: SearchItemType, subType: String? = null) {
        suggestJob?.cancel()
        val normalizedSubType = subType?.trim()?.takeIf { it.isNotEmpty() }
        val nextState = _uiState.value.copy(
            inputQuery = "",
            query = "",
            hasActiveSearch = true,
            selectedType = type,
            selectedSubType = normalizedSubType,
            selectedEps = null,
            localSuggestions = emptyList(),
        )
        launchFirstPageSearch(baseState = nextState, keepExistingOnLoad = false)
    }

    fun selectType(type: SearchItemType?) {
        val current = _uiState.value
        if (current.selectedType == type) return
        val nextState = current.copy(selectedType = type)
        if (!nextState.hasActiveSearch) {
            _uiState.value = nextState
            return
        }
        launchFirstPageSearch(baseState = nextState, keepExistingOnLoad = false)
    }

    fun toggleSortOrder() {
        val current = _uiState.value
        val nextSort = if (current.sortOrder == SearchSortOrder.DESC) {
            SearchSortOrder.ASC
        } else {
            SearchSortOrder.DESC
        }
        val nextState = current.copy(sortOrder = nextSort)
        if (!nextState.hasActiveSearch) {
            _uiState.value = nextState
            return
        }
        launchFirstPageSearch(baseState = nextState, keepExistingOnLoad = false)
    }

    fun applyAdvancedFilters(subType: String?, eps: Int?) {
        val normalizedSubType = subType?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedEps = eps?.takeIf { it >= 1 }
        val current = _uiState.value
        if (current.selectedSubType == normalizedSubType && current.selectedEps == normalizedEps) {
            return
        }
        val nextState = current.copy(
            selectedSubType = normalizedSubType,
            selectedEps = normalizedEps,
        )
        if (!nextState.hasActiveSearch) {
            _uiState.value = nextState
            return
        }
        launchFirstPageSearch(baseState = nextState, keepExistingOnLoad = false)
    }

    fun resetAdvancedFilters() {
        applyAdvancedFilters(subType = null, eps = null)
    }

    fun clearAllFiltersAndRetry() {
        val current = _uiState.value
        val cleared = current.copy(
            selectedType = null,
            selectedSubType = null,
            selectedEps = null,
        )
        if (cleared.query.isBlank()) {
            cancelSearchRequests()
            suggestJob?.cancel()
            _uiState.value = SearchUiState(
                history = cleared.history,
                legacyBannerDismissed = cleared.legacyBannerDismissed,
            )
            return
        }
        launchFirstPageSearch(baseState = cleared, keepExistingOnLoad = false)
    }

    fun refresh() {
        val current = _uiState.value
        if (!current.hasActiveSearch) return
        launchFirstPageSearch(baseState = current, keepExistingOnLoad = current.hasResults)
    }

    fun retry() {
        val current = _uiState.value
        if (!current.hasActiveSearch) return
        launchFirstPageSearch(baseState = current, keepExistingOnLoad = current.hasResults)
    }

    fun loadNextPage() {
        val current = _uiState.value
        if (!current.canLoadMore) return
        launchNextPage(current)
    }

    fun retryLoadMore() {
        val current = _uiState.value
        if (!current.hasActiveSearch ||
            !current.hasMoreRemote ||
            current.isLoading ||
            current.isRefreshing ||
            current.isLoadingMore
        ) {
            return
        }
        launchNextPage(current)
    }

    fun clearQuery() {
        cancelSearchRequests()
        suggestJob?.cancel()
        val current = _uiState.value
        _uiState.value = SearchUiState(
            history = current.history,
            legacyBannerDismissed = current.legacyBannerDismissed,
        )
    }

    fun dismissLegacyBanner() {
        _uiState.value = _uiState.value.copy(legacyBannerDismissed = true)
    }

    fun consumeRefreshError() {
        if (_uiState.value.refreshErrorMessage != null) {
            _uiState.value = _uiState.value.copy(refreshErrorMessage = null)
        }
    }

    fun refreshHistory() {
        historyJob?.cancel()
        historyJob = vmScope.launch {
            val recent = safeLoadHistory()
            _uiState.value = _uiState.value.copy(history = recent)
        }
    }

    fun deleteHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        historyJob?.cancel()
        historyJob = vmScope.launch {
            runCatching { historyStore.deleteQuery(trimmed) }
            val recent = safeLoadHistory()
            _uiState.value = _uiState.value.copy(history = recent)
        }
    }

    fun clearHistory() {
        historyJob?.cancel()
        historyJob = vmScope.launch {
            runCatching { historyStore.clearAll() }
            _uiState.value = _uiState.value.copy(history = emptyList())
        }
    }

    private fun recordHistory(query: String) {
        historyJob?.cancel()
        historyJob = vmScope.launch {
            runCatching { historyStore.saveQuery(query) }
            val recent = safeLoadHistory()
            _uiState.value = _uiState.value.copy(history = recent)
        }
    }

    private suspend fun safeLoadHistory(): List<String> =
        try {
            historyStore.getRecentQueries()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _uiState.value.history
        }

    private fun launchFirstPageSearch(
        baseState: SearchUiState,
        keepExistingOnLoad: Boolean,
    ) {
        cancelSearchRequests()
        val expectedGen = searchGeneration
        val params = buildQueryParams(baseState)
        _uiState.value = if (keepExistingOnLoad) {
            baseState.copy(
                isLoading = false,
                isRefreshing = true,
                isLoadingMore = false,
                errorMessage = null,
                refreshErrorMessage = null,
                loadMoreError = null,
            )
        } else {
            baseState.copy(
                primaryItems = emptyList(),
                localSummarySupplement = emptyList(),
                totalRemote = 0,
                remoteOffset = 0,
                hasMoreRemote = false,
                isLoading = true,
                isRefreshing = false,
                isLoadingMore = false,
                isFirstPageBatch = true,
                usedLegacyFallback = false,
                isOfflineFallback = false,
                errorMessage = null,
                refreshErrorMessage = null,
                loadMoreError = null,
            )
        }

        searchJob = vmScope.launch {
            val outcome = bangumiSearchRepository.searchPage(
                params = params,
                remoteOffset = 0,
                seenIds = emptySet(),
                existingSupplement = emptyList(),
            )
            if (expectedGen != searchGeneration) return@launch
            val latest = _uiState.value
            when (outcome) {
                is SearchPageOutcome.Success -> {
                    val dedupPrimary = outcome.primaryItems.distinctBy { it.item.id }
                    val primaryIds = dedupPrimary.mapTo(HashSet(dedupPrimary.size)) { it.item.id }
                    val dedupSupplement = outcome.localSummarySupplement
                        .filter { it.item.id !in primaryIds }
                        .distinctBy { it.item.id }
                    _uiState.value = latest.copy(
                        primaryItems = dedupPrimary,
                        localSummarySupplement = dedupSupplement,
                        totalRemote = outcome.totalRemote,
                        remoteOffset = outcome.nextRemoteOffset,
                        hasMoreRemote = outcome.hasMoreRemote,
                        isLoading = false,
                        isRefreshing = false,
                        isLoadingMore = false,
                        isFirstPageBatch = true,
                        usedLegacyFallback = outcome.usedLegacyFallback,
                        isOfflineFallback = outcome.isOfflineFallback,
                        errorMessage = null,
                        refreshErrorMessage = null,
                        loadMoreError = null,
                    )
                }

                is SearchPageOutcome.Error -> {
                    val message = formatErrorMessage(outcome.error)
                    if (latest.hasResults) {
                        _uiState.value = latest.copy(
                            isLoading = false,
                            isRefreshing = false,
                            refreshErrorMessage = message,
                        )
                    } else {
                        _uiState.value = latest.copy(
                            isLoading = false,
                            isRefreshing = false,
                            isOfflineFallback = false,
                            errorMessage = message,
                        )
                    }
                }
            }
        }
    }

    private fun launchNextPage(snapshot: SearchUiState) {
        loadMoreGeneration += 1
        val expectedSearchGen = searchGeneration
        val expectedLoadMoreGen = loadMoreGeneration
        val params = buildQueryParams(snapshot)
        val seenIds = snapshot.primaryItems.mapTo(HashSet(snapshot.primaryItems.size)) { it.item.id }
        _uiState.value = snapshot.copy(
            isLoadingMore = true,
            loadMoreError = null,
        )

        loadMoreJob = vmScope.launch {
            val outcome = bangumiSearchRepository.searchPage(
                params = params,
                remoteOffset = snapshot.remoteOffset,
                seenIds = seenIds,
                existingSupplement = snapshot.localSummarySupplement,
            )
            if (expectedSearchGen != searchGeneration || expectedLoadMoreGen != loadMoreGeneration) {
                return@launch
            }
            val latest = _uiState.value
            when (outcome) {
                is SearchPageOutcome.Success -> {
                    val mergedPrimary = (latest.primaryItems + outcome.primaryItems)
                        .distinctBy { it.item.id }
                    val primaryIds = mergedPrimary.mapTo(HashSet(mergedPrimary.size)) { it.item.id }
                    val cleanSupplement = outcome.localSummarySupplement
                        .filter { it.item.id !in primaryIds }
                        .distinctBy { it.item.id }
                    _uiState.value = latest.copy(
                        primaryItems = mergedPrimary,
                        localSummarySupplement = cleanSupplement,
                        totalRemote = outcome.totalRemote,
                        remoteOffset = outcome.nextRemoteOffset,
                        hasMoreRemote = outcome.hasMoreRemote,
                        isLoadingMore = false,
                        isFirstPageBatch = false,
                        usedLegacyFallback = latest.usedLegacyFallback || outcome.usedLegacyFallback,
                        loadMoreError = null,
                    )
                }

                is SearchPageOutcome.Error -> {
                    _uiState.value = latest.copy(
                        isLoadingMore = false,
                        loadMoreError = formatErrorMessage(outcome.error),
                    )
                }
            }
        }
    }

    private fun cancelSearchRequests() {
        searchGeneration += 1
        loadMoreGeneration += 1
        searchJob?.cancel()
        loadMoreJob?.cancel()
    }

    private fun buildQueryParams(state: SearchUiState): SearchQueryParams =
        SearchQueryParams(
            keyword = state.query,
            type = state.selectedType,
            subType = state.selectedSubType,
            eps = state.selectedEps,
            limit = DEFAULT_SEARCH_LIMIT,
            orderBy = SearchOrderBy.AIR_DATE,
            sort = state.sortOrder,
        )

    private fun formatErrorMessage(error: SearchError): String = when (error) {
        is SearchError.Http -> {
            val detail = error.message?.takeIf { it.isNotBlank() }
            if (detail != null) "HTTP ${error.code}: $detail" else "HTTP ${error.code}"
        }
        is SearchError.Network -> error.message?.takeIf { it.isNotBlank() } ?: "Network error"
        is SearchError.InvalidHost -> error.message?.takeIf { it.isNotBlank() } ?: "Invalid host configuration"
        is SearchError.Unknown -> error.message?.takeIf { it.isNotBlank() } ?: "Unknown error"
    }

    // ------------------------------------------------------------ Legacy activity support

    fun query(word: String) = liveData<Resource<List<BangumiEntity>>> {
        val repo = checkNotNull(legacyRepository) { "Legacy SearchRepository is unavailable" }
        key = word
        page = 1
        count = 30
        emitSource(repo.query(key, count, page))
    }

    fun loadMore(): LiveData<Resource<List<BangumiEntity>>> {
        val repo = checkNotNull(legacyRepository) { "Legacy SearchRepository is unavailable" }
        return repo.query(key, count, 1 + page++)
    }
}

class SearchRepository {
    lateinit var apiService: ApiService
    lateinit var bangumiDao: BangumiDao
    lateinit var favriouteDao: FavirouteDao
    lateinit var userName: String

    internal var loadFromDbDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun query(word: String, count: Int = -1, page: Int) =
        object : NetworkBoundResource<List<BangumiEntity>, SearchResult>() {

            override fun saveCallResult(item: SearchResult) {
                val total = item.total
                val bangumiList =
                    item.data.map { Gson().fromJson(Gson().toJson(it), BangumiEntity::class.java) }
                if (total >= 0) {
                    val data = bangumiList.toTypedArray()
                    bangumiDao.insert(*data)

                    item.data.forEach {
                        val source =
                            favriouteDao.queryByBangumiId(it.id, userName)?.let { dateView ->
                                dateView.state.status = it.favoriteStatus
                                dateView.state.unwatched_count = it.unwatched_count
                                dateView.state
                            }
                        val favriouteEntity = FavriouteEntity(
                            bangumiId = it.id,
                            status = it.favoriteStatus,
                            userName = userName,
                            unwatched_count = it.unwatched_count
                        )
                        favriouteDao.insert(source ?: favriouteEntity)
                    }
                }
            }

            override fun shouldFetch(data: List<BangumiEntity>?) = true

            override fun loadFromDb(): LiveData<List<BangumiEntity>> =
                liveData(loadFromDbDispatcher) {
                    val _count = if (count == -1) 30 else count
                    val _page = if (page <= 1) 0 else page - 1
                    emit(bangumiDao.query(word = word, maxLimit = _count, offset = _page * _count))
                }

            override fun createCall() =
                apiService.listAll(page, count = count, order = "air_date", name = word)
        }.asLiveData()
}
