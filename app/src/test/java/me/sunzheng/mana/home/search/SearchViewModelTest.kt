package me.sunzheng.mana.home.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.SearchResultActivity
import me.sunzheng.mana.home.search.data.BangumiSearchRepository
import me.sunzheng.mana.home.search.data.SearchHistoryStore
import me.sunzheng.mana.home.search.domain.DEFAULT_SEARCH_LIMIT
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchMatchField
import me.sunzheng.mana.home.search.domain.SearchMatchInfo
import me.sunzheng.mana.home.search.domain.SearchMatchTier
import me.sunzheng.mana.home.search.domain.SearchOrderBy
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchSortOrder
import me.sunzheng.mana.home.search.domain.SearchSubTypes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Pure JVM unit tests for [SearchViewModel] state machine (no `Dispatchers.Main` dependency).
 */
class SearchViewModelTest {

    private val testExecutor = Executors.newSingleThreadExecutor()
    private val testDispatcher = testExecutor.asCoroutineDispatcher()
    private val testScope = CoroutineScope(SupervisorJob() + testDispatcher)

    @After
    fun tearDown() {
        testScope.cancel()
        testExecutor.shutdownNow()
    }

    private fun awaitVmIdle() {
        runBlocking(testDispatcher) { }
    }

    private fun rankedItem(
        id: UUID = UUID.randomUUID(),
        name: String = "Show",
        tier: SearchMatchTier = SearchMatchTier.TITLE_CONTAINS,
    ): SearchRankedItem = SearchRankedItem(
        item = SearchBangumiItem(
            id = id,
            name = name,
            nameCn = name,
            type = SearchItemType.ANIME,
        ),
        matchInfo = SearchMatchInfo(
            tier = tier,
            score = tier.baseWeight,
            matchedFields = setOf(
                if (tier == SearchMatchTier.SUMMARY_ONLY) {
                    SearchMatchField.SUMMARY
                } else {
                    SearchMatchField.NAME_CN
                },
            ),
        ),
    )

    private fun createViewModel(
        repo: FakeBangumiSearchRepository = FakeBangumiSearchRepository(),
        history: FakeSearchHistoryStore = FakeSearchHistoryStore(),
        debounceMillis: Long = 0L,
    ): SearchViewModel = SearchViewModel(
        bangumiSearchRepository = repo,
        historyStore = history,
        legacyRepository = null,
        suggestDebounceMillis = debounceMillis,
        testScope = testScope,
    )

    @Test
    fun `init warms up local index and loads initial history`() {
        val repo = FakeBangumiSearchRepository()
        val history = FakeSearchHistoryStore(initial = listOf("Frieren", "Conan"))

        val vm = createViewModel(repo = repo, history = history)
        awaitVmIdle()

        assertEquals(1, repo.warmupCalls)
        assertEquals(listOf("Frieren", "Conan"), vm.uiState.value.history)
    }

    @Test
    fun `blank query without active filters is ignored`() {
        val repo = FakeBangumiSearchRepository()
        val vm = createViewModel(repo = repo)
        awaitVmIdle()

        vm.submitQuery("   ")
        awaitVmIdle()

        assertTrue(repo.recordedCalls.isEmpty())
        assertFalse(vm.uiState.value.hasActiveSearch)
        assertEquals(SearchUiState(), vm.uiState.value)
    }

    @Test
    fun `submitQuery uses limit 15 airDate desc and advances remoteOffset by outcome`() {
        val repo = FakeBangumiSearchRepository()
        val first = rankedItem(name = "Frieren")
        val second = rankedItem(name = "Frieren Movie")
        val supplement = rankedItem(name = "Cameo", tier = SearchMatchTier.SUMMARY_ONLY)
        repo.nextPageHandler = { params, offset, _, _ ->
            if (offset == 0) {
                SearchPageOutcome.Success(
                    primaryItems = listOf(first),
                    localSummarySupplement = listOf(supplement),
                    totalRemote = 30,
                    nextRemoteOffset = 15,
                    hasMoreRemote = true,
                    usedLegacyFallback = false,
                )
            } else {
                SearchPageOutcome.Success(
                    primaryItems = listOf(second),
                    localSummarySupplement = emptyList(),
                    totalRemote = 30,
                    nextRemoteOffset = 20,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        }
        val history = FakeSearchHistoryStore()
        val vm = createViewModel(repo = repo, history = history)
        awaitVmIdle()

        vm.submitQuery("  Frieren  ")
        awaitVmIdle()

        val afterFirst = vm.uiState.value
        assertEquals("Frieren", afterFirst.query)
        assertEquals("Frieren", afterFirst.inputQuery)
        assertTrue(afterFirst.hasActiveSearch)
        assertEquals(15, afterFirst.remoteOffset)
        assertTrue(afterFirst.hasMoreRemote)
        assertTrue(afterFirst.isFirstPageBatch)
        assertEquals(listOf(first.item.id), afterFirst.primaryItems.map { it.item.id })
        assertEquals(listOf(supplement.item.id), afterFirst.localSummarySupplement.map { it.item.id })
        assertEquals(listOf("Frieren"), afterFirst.history)

        val firstCall = repo.recordedCalls.first()
        assertEquals(DEFAULT_SEARCH_LIMIT, firstCall.params.limit)
        assertEquals(SearchOrderBy.AIR_DATE, firstCall.params.orderBy)
        assertEquals(SearchSortOrder.DESC, firstCall.params.sort)
        assertEquals(0, firstCall.remoteOffset)

        vm.loadNextPage()
        awaitVmIdle()

        val afterSecond = vm.uiState.value
        assertEquals(2, repo.recordedCalls.size)
        assertEquals(15, repo.recordedCalls[1].remoteOffset)
        assertEquals(setOf(first.item.id), repo.recordedCalls[1].seenIds)
        assertEquals(20, afterSecond.remoteOffset)
        assertFalse(afterSecond.hasMoreRemote)
        assertFalse(afterSecond.isFirstPageBatch)
        assertEquals(listOf(first.item.id, second.item.id), afterSecond.primaryItems.map { it.item.id })
        assertTrue(afterSecond.localSummarySupplement.isEmpty())
    }

    @Test
    fun `page 2 error preserves existing results and remoteOffset and retryLoadMore resumes`() {
        val first = rankedItem(name = "Page1")
        val second = rankedItem(name = "Page2")
        val repo = FakeBangumiSearchRepository()
        var failSecond = true
        repo.nextPageHandler = { _, offset, _, _ ->
            if (offset == 0) {
                SearchPageOutcome.Success(
                    primaryItems = listOf(first),
                    localSummarySupplement = emptyList(),
                    totalRemote = 30,
                    nextRemoteOffset = 15,
                    hasMoreRemote = true,
                    usedLegacyFallback = false,
                )
            } else if (failSecond) {
                SearchPageOutcome.Error(SearchError.Network("timeout"))
            } else {
                SearchPageOutcome.Success(
                    primaryItems = listOf(second),
                    localSummarySupplement = emptyList(),
                    totalRemote = 30,
                    nextRemoteOffset = 30,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        }
        val vm = createViewModel(repo = repo)
        awaitVmIdle()

        vm.submitQuery("mana")
        awaitVmIdle()

        vm.loadNextPage()
        awaitVmIdle()

        val failedState = vm.uiState.value
        assertEquals(15, failedState.remoteOffset)
        assertEquals(listOf(first.item.id), failedState.primaryItems.map { it.item.id })
        assertEquals("timeout", failedState.loadMoreError)
        assertFalse(failedState.isLoadingMore)
        assertFalse(failedState.canLoadMore)

        // Scroll-triggered loadNextPage is blocked while loadMoreError is shown
        vm.loadNextPage()
        awaitVmIdle()
        assertEquals(2, repo.recordedCalls.size)

        failSecond = false
        vm.retryLoadMore()
        awaitVmIdle()

        val recovered = vm.uiState.value
        assertEquals(3, repo.recordedCalls.size)
        assertEquals(15, repo.recordedCalls[2].remoteOffset)
        assertNull(recovered.loadMoreError)
        assertEquals(30, recovered.remoteOffset)
        assertEquals(listOf(first.item.id, second.item.id), recovered.primaryItems.map { it.item.id })
    }

    @Test
    fun `filter and sort changes cancel in-flight search and reset remoteOffset`() {
        val staleGate = CompletableDeferred<SearchPageOutcome>()
        val staleItem = rankedItem(name = "Stale")
        val freshItem = rankedItem(name = "Fresh")
        val repo = FakeBangumiSearchRepository()
        repo.suspendingHandler = { params, _ ->
            if (params.type == null) {
                staleGate.await()
            } else {
                SearchPageOutcome.Success(
                    primaryItems = listOf(freshItem),
                    localSummarySupplement = emptyList(),
                    totalRemote = 1,
                    nextRemoteOffset = 1,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        }
        val vm = createViewModel(repo = repo)
        awaitVmIdle()

        vm.submitQuery("test")
        awaitVmIdle()
        assertTrue(vm.uiState.value.isLoading)

        vm.selectType(SearchItemType.ANIME)
        awaitVmIdle()

        assertEquals(SearchItemType.ANIME, vm.uiState.value.selectedType)
        assertEquals(listOf(freshItem.item.id), vm.uiState.value.primaryItems.map { it.item.id })

        // Even if the stale search somehow completes late, it must not overwrite fresh results
        staleGate.complete(
            SearchPageOutcome.Success(
                primaryItems = listOf(staleItem),
                localSummarySupplement = emptyList(),
                totalRemote = 1,
                nextRemoteOffset = 1,
                hasMoreRemote = false,
                usedLegacyFallback = false,
            ),
        )
        awaitVmIdle()
        assertEquals(listOf(freshItem.item.id), vm.uiState.value.primaryItems.map { it.item.id })

        vm.toggleSortOrder()
        awaitVmIdle()
        assertEquals(SearchSortOrder.ASC, vm.uiState.value.sortOrder)
        assertEquals(0, repo.recordedCalls.last().remoteOffset)
        assertEquals(SearchSortOrder.ASC, repo.recordedCalls.last().params.sort)

        vm.applyAdvancedFilters(subType = SearchSubTypes.TV, eps = 12)
        awaitVmIdle()
        assertEquals(SearchSubTypes.TV, vm.uiState.value.selectedSubType)
        assertEquals(12, vm.uiState.value.selectedEps)

        vm.clearAllFiltersAndRetry()
        awaitVmIdle()
        assertFalse(vm.uiState.value.hasFilters)
        assertNull(repo.recordedCalls.last().params.type)
        assertNull(repo.recordedCalls.last().params.subType)
        assertNull(repo.recordedCalls.last().params.eps)
    }

    @Test
    fun `quick category launches filtered search even with blank keyword`() {
        val repo = FakeBangumiSearchRepository()
        val vm = createViewModel(repo = repo)
        awaitVmIdle()

        vm.selectQuickCategory(SearchItemType.ANIME, SearchSubTypes.MOVIE)
        awaitVmIdle()

        assertTrue(vm.uiState.value.hasActiveSearch)
        assertEquals("", vm.uiState.value.query)
        assertEquals(SearchItemType.ANIME, repo.recordedCalls.last().params.type)
        assertEquals(SearchSubTypes.MOVIE, repo.recordedCalls.last().params.subType)
    }

    @Test
    fun `debounced query change loads local suggestions and clearQuery resets results`() {
        val repo = FakeBangumiSearchRepository()
        val suggestion = SearchBangumiItem(id = UUID.randomUUID(), name = "Frieren", nameCn = "芙莉莲")
        repo.suggestResults = listOf(suggestion)
        val history = FakeSearchHistoryStore(initial = listOf("OldQuery"))
        val vm = createViewModel(repo = repo, history = history, debounceMillis = 50L)
        awaitVmIdle()

        vm.onQueryChange("Fri")
        Thread.sleep(20L)
        vm.onQueryChange("Frie")
        awaitVmIdle()
        Thread.sleep(100L)
        awaitVmIdle()

        assertEquals(listOf("Frie"), repo.suggestQueries)
        assertEquals(listOf(suggestion), vm.uiState.value.localSuggestions)

        vm.clearQuery()
        awaitVmIdle()

        assertEquals("", vm.uiState.value.inputQuery)
        assertFalse(vm.uiState.value.hasActiveSearch)
        assertTrue(vm.uiState.value.localSuggestions.isEmpty())
        assertEquals(listOf("OldQuery"), vm.uiState.value.history)
    }

    @Test
    fun `history delete and clearAll update state`() {
        val history = FakeSearchHistoryStore(initial = listOf("A", "B", "C"))
        val vm = createViewModel(history = history)
        awaitVmIdle()

        vm.deleteHistory("B")
        awaitVmIdle()
        assertEquals(listOf("A", "C"), vm.uiState.value.history)

        vm.clearHistory()
        awaitVmIdle()
        assertTrue(vm.uiState.value.history.isEmpty())
    }

    @Test
    fun `legacy fallback banner and offline fallback states are exposed cleanly`() {
        val offlineItem = rankedItem(name = "Cached")
        val repo = FakeBangumiSearchRepository()
        repo.nextPageHandler = { _, _, _, _ ->
            SearchPageOutcome.Success(
                primaryItems = listOf(offlineItem),
                localSummarySupplement = emptyList(),
                totalRemote = 0,
                nextRemoteOffset = 0,
                hasMoreRemote = false,
                usedLegacyFallback = true,
                isOfflineFallback = true,
                offlineError = SearchError.Network("offline"),
            )
        }
        val vm = createViewModel(repo = repo)
        awaitVmIdle()

        vm.submitQuery("Cached")
        awaitVmIdle()

        assertTrue(vm.uiState.value.usedLegacyFallback)
        assertTrue(vm.uiState.value.showLegacyBanner)
        assertTrue(vm.uiState.value.isOfflineFallback)

        vm.dismissLegacyBanner()
        assertFalse(vm.uiState.value.showLegacyBanner)
    }

    @Test
    fun `search repository db read remains pinned to io dispatcher`() {
        assertEquals(Dispatchers.IO, SearchRepository().loadFromDbDispatcher)
    }

    @Test
    fun `SearchResultActivity resolves dynamic authority for debug and release packages`() {
        assertEquals(
            "me.sunzheng.mana.debug.historysugestionprovider",
            SearchResultActivity.resolveSuggestionAuthority("me.sunzheng.mana.debug"),
        )
        assertEquals(
            "me.sunzheng.mana.historysugestionprovider",
            SearchResultActivity.resolveSuggestionAuthority("me.sunzheng.mana"),
        )
    }

    private data class RecordedSearchCall(
        val params: SearchQueryParams,
        val remoteOffset: Int,
        val seenIds: Set<UUID>,
    )

    private class FakeBangumiSearchRepository : BangumiSearchRepository {
        var warmupCalls = 0
        val recordedCalls = mutableListOf<RecordedSearchCall>()
        val suggestQueries = mutableListOf<String>()
        var suggestResults: List<SearchBangumiItem> = emptyList()
        var nextPageHandler: (SearchQueryParams, Int, Set<UUID>, List<SearchRankedItem>) -> SearchPageOutcome =
            { _, _, _, _ ->
                SearchPageOutcome.Success(
                    primaryItems = emptyList(),
                    localSummarySupplement = emptyList(),
                    totalRemote = 0,
                    nextRemoteOffset = 0,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        var suspendingHandler: (suspend (SearchQueryParams, Int) -> SearchPageOutcome)? = null

        override suspend fun searchPage(
            params: SearchQueryParams,
            remoteOffset: Int,
            seenIds: Set<UUID>,
            existingSupplement: List<SearchRankedItem>,
        ): SearchPageOutcome {
            recordedCalls.add(RecordedSearchCall(params, remoteOffset, seenIds))
            val custom = suspendingHandler
            if (custom != null) {
                return custom(params, remoteOffset)
            }
            return nextPageHandler(params, remoteOffset, seenIds, existingSupplement)
        }

        override suspend fun suggestLocal(query: String, limit: Int): List<SearchBangumiItem> {
            suggestQueries.add(query)
            return suggestResults.take(limit)
        }

        override fun warmupLocalIndex() {
            warmupCalls += 1
        }
    }

    private class FakeSearchHistoryStore(
        initial: List<String> = emptyList(),
    ) : SearchHistoryStore {
        private val entries = initial.toMutableList()

        override suspend fun getRecentQueries(limit: Int): List<String> =
            entries.take(limit)

        override suspend fun saveQuery(query: String) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return
            entries.removeAll { it == trimmed }
            entries.add(0, trimmed)
        }

        override suspend fun deleteQuery(query: String) {
            entries.removeAll { it == query }
        }

        override suspend fun clearAll() {
            entries.clear()
        }
    }
}
