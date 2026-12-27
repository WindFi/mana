package me.sunzheng.mana.ui.search

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.sunzheng.mana.R
import me.sunzheng.mana.SearchResultActivity
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.search.HistorySuggestionProvider
import me.sunzheng.mana.home.search.SearchViewModel
import me.sunzheng.mana.home.search.data.BangumiSearchRepository
import me.sunzheng.mana.home.search.data.SearchHistoryStore
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchMatchField
import me.sunzheng.mana.home.search.domain.SearchMatchInfo
import me.sunzheng.mana.home.search.domain.SearchMatchTier
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchSubTypes
import me.sunzheng.mana.home.search.domain.SummarySnippet
import me.sunzheng.mana.ui.components.ManaStateTestTags
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Instrumentation tests for [SearchScreen] (T4):
 * - Entry pill bar, history FlowRow InputChip click/delete/clear-all, quick categories, local suggestions;
 * - Result cards with keyword highlight, summary-only badge/section header, stats row, card click;
 * - FilterChip bar, ModalBottomSheet subType/eps badge & reset, empty-state clear-filters retry;
 * - Legacy fallback & offline banners, paging retry footer, and test-safe skeleton `waitForIdle()`.
 *
 * Run via:
 * `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=me.sunzheng.mana.ui.search.SearchScreenTest`
 */
@RunWith(AndroidJUnit4::class)
class SearchScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        vmScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    private fun createViewModel(
        repo: FakeSearchRepository = FakeSearchRepository(),
        history: FakeHistoryStore = FakeHistoryStore(),
    ): SearchViewModel = SearchViewModel(
        bangumiSearchRepository = repo,
        historyStore = history,
        legacyRepository = null,
        suggestDebounceMillis = 0L,
        testScope = vmScope,
    )

    private fun showScreen(
        viewModel: SearchViewModel,
        initialQuery: String? = null,
        onBack: () -> Unit = {},
        onBangumiClick: (BangumiEntity) -> Unit = {},
    ) {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                SearchScreen(
                    onBack = onBack,
                    onBangumiClick = onBangumiClick,
                    initialQuery = initialQuery,
                    viewModel = viewModel,
                )
            }
        }
    }

    private fun titleRankedItem(
        id: UUID = UUID.randomUUID(),
        nameCn: String = "葬送的芙莉莲",
        summary: String = "勇者一行人的旅途故事",
        type: SearchItemType = SearchItemType.ANIME,
        subType: String? = SearchSubTypes.TV,
    ): SearchRankedItem = SearchRankedItem(
        item = SearchBangumiItem(
            id = id,
            bgmId = 400602,
            name = "Sousou no Frieren",
            nameCn = nameCn,
            summary = summary,
            type = type,
            subType = subType,
            airDate = "2023-09-29",
        ),
        matchInfo = SearchMatchInfo(
            tier = SearchMatchTier.TITLE_EXACT,
            score = SearchMatchTier.TITLE_EXACT.baseWeight,
            matchedFields = setOf(SearchMatchField.NAME_CN),
        ),
    )

    private fun summaryOnlyRankedItem(
        id: UUID = UUID.randomUUID(),
        nameCn: String = "关联作品",
        summary: String = "前文省略, 在魔法与芙莉莲的羁绊之后开启全新的冒险篇章, 后文省略.",
    ): SearchRankedItem = SearchRankedItem(
        item = SearchBangumiItem(
            id = id,
            bgmId = 1001,
            name = "Related Show",
            nameCn = nameCn,
            summary = summary,
            type = SearchItemType.ANIME,
            subType = SearchSubTypes.OVA,
        ),
        matchInfo = SearchMatchInfo(
            tier = SearchMatchTier.SUMMARY_ONLY,
            score = SearchMatchTier.SUMMARY_ONLY.baseWeight,
            matchedFields = setOf(SearchMatchField.SUMMARY),
            summarySnippet = SummarySnippet(
                text = "...在魔法与芙莉莲的羁绊之后开启...",
                matchStart = 7,
                matchEndExclusive = 10,
            ),
            fromLocalIndex = true,
        ),
    )

    @Test
    fun entryHistoryChipsSupportSingleDeleteAndClearAll() {
        val history = FakeHistoryStore(listOf("芙莉莲", "命运", "轻音"))
        val vm = createViewModel(history = history)
        showScreen(vm)

        composeRule.onNodeWithTag(SearchEntryTestTags.PILL_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchTestTags.FIELD).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.LIST).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.item("芙莉莲")).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.item("命运")).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchEntryTestTags.QUICK_CATEGORIES).assertIsDisplayed()

        // Single delete removes only "命运"
        composeRule.onNodeWithTag(SearchEntryTestTags.deleteHistory("命运")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.item("命运")).assertDoesNotExist()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.item("芙莉莲")).assertIsDisplayed()

        // Clear all removes remaining chips
        composeRule.onNodeWithTag(SearchEntryTestTags.CLEAR_HISTORY).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchSuggestionTestTags.LIST).assertDoesNotExist()
    }

    @Test
    fun typingShowsLiveLocalSuggestionsAndQuickCategoryLaunchesSearch() {
        val suggestionItem = SearchBangumiItem(
            id = UUID.randomUUID(),
            name = "Boku no Hero",
            nameCn = "我的英雄学院",
            type = SearchItemType.ANIME,
        )
        val repo = FakeSearchRepository().apply {
            suggestResults = listOf(suggestionItem)
        }
        val vm = createViewModel(repo = repo)
        showScreen(vm)

        composeRule.onNodeWithTag(SearchTestTags.FIELD).performTextInput("我的")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SearchEntryTestTags.LOCAL_SUGGESTIONS).assertIsDisplayed()
        composeRule.onNodeWithTag(
            SearchEntryTestTags.localSuggestion(suggestionItem.id.toString()),
        ).assertIsDisplayed()

        // Clear input to return to quick categories and click Anime
        composeRule.onNodeWithTag(SearchEntryTestTags.CLEAR_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchEntryTestTags.quickCategory("anime")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SearchFilterTestTags.typeChip(SearchItemType.ANIME))
            .assertIsSelected()
    }

    @Test
    fun resultCardsRenderHighlightsSummarySectionAndHandleClick() {
        val titleItem = titleRankedItem()
        val summaryItem = summaryOnlyRankedItem()
        val repo = FakeSearchRepository().apply {
            onSearch = { _, _, _, _ ->
                SearchPageOutcome.Success(
                    primaryItems = listOf(titleItem),
                    localSummarySupplement = listOf(summaryItem),
                    totalRemote = 2,
                    nextRemoteOffset = 2,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        }
        val vm = createViewModel(repo = repo)
        val clickedIds = mutableListOf<UUID>()
        showScreen(
            viewModel = vm,
            initialQuery = "芙莉莲",
            onBangumiClick = { clickedIds.add(it.id) },
        )

        composeRule.onNodeWithTag(SearchTestTags.RESULTS).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.STATS_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.card(titleItem.item.id.toString()))
            .assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.SUMMARY_SECTION_HEADER)
            .assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.card(summaryItem.item.id.toString()))
            .assertIsDisplayed()
        composeRule.onAllNodesWithTag(SearchResultTestTags.SUMMARY_MATCH_BADGE, useUnmergedTree = true)
            .assertCountEquals(1)
        composeRule.onNodeWithTag(SearchTestTags.END).assertIsDisplayed()

        composeRule.onNodeWithTag(SearchResultTestTags.card(titleItem.item.id.toString()))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(titleItem.item.id), clickedIds)
    }

    @Test
    fun filterChipsBottomSheetAndClearFiltersEmptyStateWorkEndToEnd() {
        val item = titleRankedItem(nameCn = "星穹铁道")
        val repo = FakeSearchRepository().apply {
            onSearch = { params, _, _, _ ->
                val list = if (params.eps == 999) emptyList() else listOf(item)
                SearchPageOutcome.Success(
                    primaryItems = list,
                    localSummarySupplement = emptyList(),
                    totalRemote = list.size,
                    nextRemoteOffset = list.size,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                )
            }
        }
        val vm = createViewModel(repo = repo)
        showScreen(viewModel = vm, initialQuery = "星穹")

        composeRule.onNodeWithTag(SearchFilterTestTags.BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchFilterTestTags.typeChip(SearchItemType.ANIME))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchFilterTestTags.typeChip(SearchItemType.ANIME))
            .assertIsSelected()

        // Open More Filters ModalBottomSheet, set subType=TV and eps=999
        openMoreFiltersSheet()
        composeRule.onNodeWithTag(SearchFilterTestTags.subTypeChip(SearchSubTypes.TV)).performClick()
        composeRule.onNodeWithTag(SearchFilterTestTags.EPS_INPUT).performTextInput("999")
        composeRule.onNodeWithTag(SearchFilterTestTags.APPLY_BUTTON).performClick()
        composeRule.waitForIdle()

        // Badge count == 2 and empty state offers Clear Filters & Retry
        composeRule.onNode(
            hasText("2") and hasAnyAncestor(hasTestTag(SearchFilterTestTags.MORE_BADGE)),
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNodeWithTag(ManaStateTestTags.EMPTY).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.CLEAR_FILTERS_RETRY)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Results return after clearing filters
        composeRule.onNodeWithTag(SearchResultTestTags.card(item.item.id.toString()))
            .assertIsDisplayed()

        // Toggle sort order and reset advanced filters from sheet
        composeRule.onNodeWithTag(SearchFilterTestTags.SORT_CHIP)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchFilterTestTags.SORT_CHIP).assertIsSelected()

        openMoreFiltersSheet()
        composeRule.onNodeWithTag(SearchFilterTestTags.subTypeChip(SearchSubTypes.TV)).performClick()
        composeRule.onNodeWithTag(SearchFilterTestTags.APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        openMoreFiltersSheet()
        composeRule.onNodeWithTag(SearchFilterTestTags.RESET_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SearchFilterTestTags.MORE_BADGE).assertDoesNotExist()
    }

    private fun openMoreFiltersSheet() {
        composeRule.onNodeWithTag(SearchFilterTestTags.MORE_CHIP)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = SHEET_WAIT_TIMEOUT_MS) {
            runCatching {
                composeRule.onNodeWithTag(SearchFilterTestTags.SHEET).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag(SearchFilterTestTags.SHEET).assertIsDisplayed()
    }

    @Test
    fun offlineFallbackBannerRendersWithoutHidingCachedResults() {
        val cached = titleRankedItem(nameCn = "OfflineCached")
        val repo = FakeSearchRepository().apply {
            onSearch = { _, _, _, _ ->
                SearchPageOutcome.Success(
                    primaryItems = listOf(cached),
                    localSummarySupplement = emptyList(),
                    totalRemote = 0,
                    nextRemoteOffset = 0,
                    hasMoreRemote = false,
                    usedLegacyFallback = false,
                    isOfflineFallback = true,
                    offlineError = SearchError.Network("offline"),
                )
            }
        }
        val vm = createViewModel(repo = repo)
        showScreen(viewModel = vm, initialQuery = "Offline")

        composeRule.onNodeWithTag(SearchResultTestTags.BANNER_OFFLINE).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchResultTestTags.card(cached.item.id.toString()))
            .assertIsDisplayed()
    }

    @Test
    fun legacyAndOfflineBannersAndLoadMoreRetryRenderProperly() {
        val first = titleRankedItem(nameCn = "First")
        val second = titleRankedItem(nameCn = "Second")
        var failSecondPage = true
        val repo = FakeSearchRepository().apply {
            onSearch = { _, offset, _, _ ->
                if (offset == 0) {
                    SearchPageOutcome.Success(
                        primaryItems = listOf(first),
                        localSummarySupplement = emptyList(),
                        totalRemote = 30,
                        nextRemoteOffset = 15,
                        hasMoreRemote = true,
                        usedLegacyFallback = true,
                        isOfflineFallback = false,
                    )
                } else if (failSecondPage) {
                    SearchPageOutcome.Error(SearchError.Network("offline"))
                } else {
                    SearchPageOutcome.Success(
                        primaryItems = listOf(second),
                        localSummarySupplement = emptyList(),
                        totalRemote = 30,
                        nextRemoteOffset = 30,
                        hasMoreRemote = false,
                        usedLegacyFallback = true,
                    )
                }
            }
        }
        val vm = createViewModel(repo = repo)
        showScreen(viewModel = vm, initialQuery = "Test")

        composeRule.onNodeWithTag(SearchResultTestTags.BANNER_LEGACY).assertIsDisplayed()
        // Scroll to footer to trigger pagination error
        composeRule.onNodeWithTag(SearchTestTags.RESULTS).performScrollToIndex(2)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SearchResultTestTags.LOAD_MORE_ERROR).assertIsDisplayed()
        failSecondPage = false
        composeRule.onNodeWithTag(SearchResultTestTags.LOAD_MORE_ERROR).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SearchResultTestTags.card(second.item.id.toString()))
            .assertIsDisplayed()
        composeRule.onNodeWithTag(SearchTestTags.END).assertIsDisplayed()
    }

    @Test
    fun loadingSkeletonDoesNotHangWaitForIdle() {
        val gate = CompletableDeferred<SearchPageOutcome>()
        val repo = FakeSearchRepository().apply {
            suspendingSearch = { gate.await() }
        }
        val vm = createViewModel(repo = repo)
        showScreen(viewModel = vm, initialQuery = "LoadingTest")

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ManaStateTestTags.SKELETON).assertIsDisplayed()

        gate.complete(
            SearchPageOutcome.Success(
                primaryItems = emptyList(),
                localSummarySupplement = emptyList(),
                totalRemote = 0,
                nextRemoteOffset = 0,
                hasMoreRemote = false,
                usedLegacyFallback = false,
            ),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ManaStateTestTags.EMPTY).assertIsDisplayed()
    }

    @Test
    fun brandTopAppBarRendersAndHandlesBackInBothEntryAndResultStates() {
        var backClicks = 0
        val vm = createViewModel()
        showScreen(
            viewModel = vm,
            initialQuery = "芙莉莲",
            onBack = { backClicks++ },
        )

        val title = composeRule.activity.getString(R.string.action_search)
        val backCd = composeRule.activity.getString(R.string.compose_search_back)
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchEntryTestTags.PILL_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(SearchTestTags.FIELD).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(backCd).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, backClicks)
    }

    @Test
    fun suggestionAuthorityMatchesRuntimePackageInInstrumentation() {
        val pkg = composeRule.activity.packageName
        val expected = "$pkg.${HistorySuggestionProvider.AUTHORITY_SUFFIX}"
        assertEquals(expected, SearchResultActivity.resolveSuggestionAuthority(pkg))
        assertEquals(expected, SearchSuggestionStore.authority(composeRule.activity))
        assertTrue(expected.endsWith(HistorySuggestionProvider.AUTHORITY_SUFFIX))
    }

    private class FakeSearchRepository : BangumiSearchRepository {
        var suggestResults: List<SearchBangumiItem> = emptyList()
        var onSearch: (SearchQueryParams, Int, Set<UUID>, List<SearchRankedItem>) -> SearchPageOutcome =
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
        var suspendingSearch: (suspend () -> SearchPageOutcome)? = null

        override suspend fun searchPage(
            params: SearchQueryParams,
            remoteOffset: Int,
            seenIds: Set<UUID>,
            existingSupplement: List<SearchRankedItem>,
        ): SearchPageOutcome {
            val suspended = suspendingSearch
            if (suspended != null) {
                return suspended()
            }
            return onSearch(params, remoteOffset, seenIds, existingSupplement)
        }

        override suspend fun suggestLocal(query: String, limit: Int): List<SearchBangumiItem> =
            suggestResults.take(limit)

        override fun warmupLocalIndex() = Unit
    }

    private class FakeHistoryStore(
        initial: List<String> = emptyList(),
    ) : SearchHistoryStore {
        private val list = initial.toMutableList()

        override suspend fun getRecentQueries(limit: Int): List<String> = list.take(limit)

        override suspend fun saveQuery(query: String) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return
            list.removeAll { it == trimmed }
            list.add(0, trimmed)
        }

        override suspend fun deleteQuery(query: String) {
            list.removeAll { it == query }
        }

        override suspend fun clearAll() {
            list.clear()
        }
    }

    companion object {
        private const val SHEET_WAIT_TIMEOUT_MS = 5_000L
    }
}
