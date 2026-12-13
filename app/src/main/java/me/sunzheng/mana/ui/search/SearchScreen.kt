package me.sunzheng.mana.ui.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.search.SearchUiState
import me.sunzheng.mana.home.search.SearchViewModel
import me.sunzheng.mana.home.search.data.remote.SearchBangumiMapper
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.ui.bangumi.DetailBackIcon
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.home.readJaFirst

/** Search screen UI test tags (kept compatible with MANA-13 baseline). */
object SearchTestTags {
    const val FIELD = "mana-search-field"
    const val RESULTS = "mana-search-results"
    const val LOADING_MORE = "mana-search-loading-more"
    const val END = "mana-search-end"
}

/**
 * Search route entry integrating V1-B entry, V2-B cards/filters, and V3-B motion.
 */
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onBangumiClick: (BangumiEntity) -> Unit,
    initialQuery: String? = null,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    var jaFirst by remember { mutableStateOf(readJaFirst(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        jaFirst = readJaFirst(context)
        viewModel.refreshHistory()
    }

    LaunchedEffect(Unit) {
        if (initialQuery.isNullOrBlank()) {
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(initialQuery) {
        val seed = initialQuery.orEmpty().trim()
        if (seed.isNotEmpty() && state.query != seed) {
            keyboardController?.hide()
            viewModel.submitQuery(seed)
        }
    }

    SearchScreenContent(
        state = state,
        jaFirst = jaFirst,
        focusRequester = focusRequester,
        onBack = {
            keyboardController?.hide()
            onBack()
        },
        onQueryChange = viewModel::onQueryChange,
        onSearch = {
            keyboardController?.hide()
            viewModel.submitQuery()
        },
        onClearQuery = {
            viewModel.clearQuery()
            focusRequester.requestFocus()
        },
        onHistoryClick = { query ->
            keyboardController?.hide()
            viewModel.submitQuery(query)
        },
        onDeleteHistory = viewModel::deleteHistory,
        onClearHistory = viewModel::clearHistory,
        onQuickCategoryClick = { category ->
            keyboardController?.hide()
            viewModel.selectQuickCategory(category.type, category.subType)
        },
        onLocalSuggestionClick = { item ->
            keyboardController?.hide()
            onBangumiClick(SearchBangumiMapper.toEntity(item))
        },
        onSelectType = viewModel::selectType,
        onToggleSortOrder = viewModel::toggleSortOrder,
        onApplyAdvancedFilters = viewModel::applyAdvancedFilters,
        onResetAdvancedFilters = viewModel::resetAdvancedFilters,
        onClearAllFilters = viewModel::clearAllFiltersAndRetry,
        onRefresh = viewModel::refresh,
        onRetry = viewModel::retry,
        onDismissLegacyBanner = viewModel::dismissLegacyBanner,
        onConsumeRefreshError = viewModel::consumeRefreshError,
        onLoadMore = viewModel::loadNextPage,
        onRetryLoadMore = viewModel::retryLoadMore,
        onItemClick = { item ->
            keyboardController?.hide()
            onBangumiClick(SearchBangumiMapper.toEntity(item))
        },
    )
}

/**
 * Stateless search screen content for end-to-end rendering and instrumentation testing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreenContent(
    state: SearchUiState,
    jaFirst: Boolean,
    focusRequester: FocusRequester,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClearQuery: () -> Unit,
    onHistoryClick: (String) -> Unit,
    onDeleteHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onQuickCategoryClick: (SearchQuickCategory) -> Unit,
    onLocalSuggestionClick: (SearchBangumiItem) -> Unit,
    onSelectType: (SearchItemType?) -> Unit,
    onToggleSortOrder: () -> Unit,
    onApplyAdvancedFilters: (subType: String?, eps: Int?) -> Unit,
    onResetAdvancedFilters: () -> Unit,
    onClearAllFilters: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onDismissLegacyBanner: () -> Unit,
    onConsumeRefreshError: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onItemClick: (SearchBangumiItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val refreshError = state.refreshErrorMessage
    LaunchedEffect(refreshError) {
        if (refreshError != null) {
            snackbarHostState.showSnackbar(refreshError)
            onConsumeRefreshError()
        }
    }

    Scaffold(
        modifier = modifier.imePadding(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            ManaBrandTopAppBar(
                title = stringResource(R.string.action_search),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = DetailBackIcon,
                            contentDescription = stringResource(R.string.compose_search_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            SearchPillTopBar(
                query = state.inputQuery,
                onQueryChange = onQueryChange,
                onSearch = onSearch,
                onClear = onClearQuery,
                focusRequester = focusRequester,
            )
            if (!state.hasActiveSearch) {
                SearchEntrySection(
                    query = state.inputQuery,
                    history = state.history,
                    localSuggestions = state.localSuggestions,
                    jaFirst = jaFirst,
                    onHistoryClick = onHistoryClick,
                    onDeleteHistory = onDeleteHistory,
                    onClearHistory = onClearHistory,
                    onQuickCategoryClick = onQuickCategoryClick,
                    onLocalSuggestionClick = onLocalSuggestionClick,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SearchFilterBar(
                    selectedType = state.selectedType,
                    selectedSubType = state.selectedSubType,
                    selectedEps = state.selectedEps,
                    sortOrder = state.sortOrder,
                    onSelectType = onSelectType,
                    onToggleSortOrder = onToggleSortOrder,
                    onApplyAdvancedFilters = onApplyAdvancedFilters,
                    onResetAdvancedFilters = onResetAdvancedFilters,
                )
                SearchStatusBanner(
                    usedLegacyFallback = state.showLegacyBanner,
                    isOfflineFallback = state.isOfflineFallback,
                    onRetry = onRetry,
                    onDismissLegacyBanner = onDismissLegacyBanner,
                )
                PullToRefreshBox(
                    isRefreshing = state.isRefreshing && state.hasResults,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    SearchResultsBody(
                        state = state,
                        jaFirst = jaFirst,
                        onClearAllFilters = onClearAllFilters,
                        onRetry = onRetry,
                        onLoadMore = onLoadMore,
                        onRetryLoadMore = onRetryLoadMore,
                        onItemClick = onItemClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultsBody(
    state: SearchUiState,
    jaFirst: Boolean,
    onClearAllFilters: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onItemClick: (SearchBangumiItem) -> Unit,
) {
    when {
        state.isLoading && !state.hasResults -> SearchLoadingSkeleton()

        state.errorMessage != null && !state.hasResults -> {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item(key = "search-error", contentType = "search-error") {
                    Box(modifier = Modifier.fillParentMaxSize()) {
                        ManaStateViews.Error(
                            message = state.errorMessage,
                            onRetry = onRetry,
                        )
                    }
                }
            }
        }

        state.isEmpty -> {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item(key = "search-empty", contentType = "search-empty") {
                    Box(modifier = Modifier.fillParentMaxSize()) {
                        SearchEmptyState(
                            hasActiveFilters = state.hasFilters,
                            onClearFilters = onClearAllFilters,
                        )
                    }
                }
            }
        }

        else -> SearchResultList(
            state = state,
            jaFirst = jaFirst,
            onLoadMore = onLoadMore,
            onRetryLoadMore = onRetryLoadMore,
            onItemClick = onItemClick,
        )
    }
}

@Composable
private fun SearchResultList(
    state: SearchUiState,
    jaFirst: Boolean,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onItemClick: (SearchBangumiItem) -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.collect { (lastVisible, itemCount) ->
            if (itemCount > 0 && lastVisible >= itemCount - PREFETCH_DISTANCE) {
                onLoadMore()
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag(SearchTestTags.RESULTS),
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        item(key = "search-stats", contentType = "search-stats") {
            SearchResultStatsRow(
                totalRemote = state.totalRemote,
                displayedCount = state.displayedCount,
                isOfflineFallback = state.isOfflineFallback,
            )
        }

        itemsIndexed(
            items = state.primaryItems,
            key = { _, ranked -> ranked.item.id.toString() },
            contentType = { _, _ -> "search-result" },
        ) { index, ranked ->
            SearchResultCard(
                rankedItem = ranked,
                query = state.query,
                jaFirst = jaFirst,
                modifier = Modifier
                    .animateItem()
                    .searchStaggeredItemEntrance(
                        itemKey = ranked.item.id,
                        index = index,
                        isFirstPageBatch = state.isFirstPageBatch,
                    ),
                onClick = { onItemClick(ranked.item) },
            )
        }

        if (state.localSummarySupplement.isNotEmpty()) {
            item(key = "search-summary-header", contentType = "search-summary-header") {
                SearchSummarySectionHeader()
            }
            itemsIndexed(
                items = state.localSummarySupplement,
                key = { _, ranked -> ranked.item.id.toString() },
                contentType = { _, _ -> "search-result" },
            ) { index, ranked ->
                SearchResultCard(
                    rankedItem = ranked,
                    query = state.query,
                    jaFirst = jaFirst,
                    modifier = Modifier
                        .animateItem()
                        .searchStaggeredItemEntrance(
                            itemKey = ranked.item.id,
                            index = state.primaryItems.size + index,
                            isFirstPageBatch = state.isFirstPageBatch,
                        ),
                    onClick = { onItemClick(ranked.item) },
                )
            }
        }

        item(key = "search-footer", contentType = "search-footer") {
            SearchPagingFooter(
                isLoadingMore = state.isLoadingMore,
                loadMoreError = state.loadMoreError,
                endReached = !state.hasMoreRemote && state.hasActiveSearch,
                hasResults = state.hasResults,
                onRetryLoadMore = onRetryLoadMore,
            )
        }
    }
}

private const val PREFETCH_DISTANCE = 3
