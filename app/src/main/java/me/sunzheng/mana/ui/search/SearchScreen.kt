package me.sunzheng.mana.ui.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.main.OnAirRow
import me.sunzheng.mana.home.search.SearchUiState
import me.sunzheng.mana.home.search.SearchViewModel
import me.sunzheng.mana.ui.bangumi.DetailBackIcon
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.ui.home.readJaFirst
import me.sunzheng.mana.ui.onair.OnAirItem

/** 搜索页 UI 测试锚点。 */
object SearchTestTags {
    const val FIELD = "mana-search-field"
    const val RESULTS = "mana-search-results"
    const val LOADING_MORE = "mana-search-loading-more"
    const val END = "mana-search-end"
}

/**
 * 搜索页（对位 `SearchResultActivity`）：输入框 + 历史建议 + 结果分页 + 空态。
 *
 * 1:1 项：历史建议（复用 [SearchSuggestionStore] / `HistorySuggestionProvider`）、空结果文案
 * （`title_empty_data`）、每页 30 条追加；新增「末页结束态」与「加载更多」进度（TC-065）。
 *
 * 顶栏与一级页共用 [ManaBrandTopAppBar]（容器色 / 前景色 / 高度 / 标题排版一致）；
 * 搜索框放在顶栏下方，提交后收起键盘（TC-066）。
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
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    var query by rememberSaveable { mutableStateOf(initialQuery.orEmpty()) }
    var history by remember { mutableStateOf<List<String>>(emptyList()) }
    var jaFirst by remember { mutableStateOf(readJaFirst(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        jaFirst = readJaFirst(context)
    }

    suspend fun reloadHistory() {
        history = withContext(Dispatchers.IO) {
            SearchSuggestionStore.recentQueries(context)
        }
    }

    fun submit(word: String) {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        query = trimmed
        keyboardController?.hide()
        viewModel.submitQuery(trimmed)
        scope.launch {
            withContext(Dispatchers.IO) { SearchSuggestionStore.saveQuery(context, trimmed) }
            reloadHistory()
        }
    }

    LaunchedEffect(Unit) {
        reloadHistory()
        if (initialQuery.isNullOrBlank()) {
            // 从「首页顶栏搜索图标」进入时直接聚焦，键盘随焦点弹出（TC-062）。
            focusRequester.requestFocus()
        }
    }
    LaunchedEffect(initialQuery) {
        val seed = initialQuery.orEmpty().trim()
        if (seed.isNotEmpty() && state.query != seed) {
            submit(seed)
        }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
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
            OutlinedTextField(
                value = query,
                onValueChange = { value ->
                    query = value
                    if (value.isBlank()) viewModel.clearQuery()
                },
                placeholder = { Text(text = stringResource(R.string.hint_search)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_menu_search_24dp),
                        contentDescription = null,
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                query = ""
                                viewModel.clearQuery()
                                focusRequester.requestFocus()
                            },
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_mini_close_24dp),
                                contentDescription = stringResource(R.string.compose_search_clear),
                            )
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit(query) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .focusRequester(focusRequester)
                    .testTag(SearchTestTags.FIELD),
            )
            Box(modifier = Modifier.fillMaxSize()) {
                SearchBody(
                    state = state,
                    query = query,
                    history = history,
                    jaFirst = jaFirst,
                    onHistorySelected = { submit(it) },
                    onRetry = viewModel::retry,
                    onBangumiClick = onBangumiClick,
                    onLoadMore = viewModel::loadNextPage,
                )
            }
        }
    }
}

@Composable
private fun SearchBody(
    state: SearchUiState,
    query: String,
    history: List<String>,
    jaFirst: Boolean,
    onHistorySelected: (String) -> Unit,
    onRetry: () -> Unit,
    onBangumiClick: (BangumiEntity) -> Unit,
    onLoadMore: () -> Unit,
) {
    when {
        state.query.isBlank() || query.isBlank() -> SearchSuggestions(
            suggestions = history,
            onSelect = onHistorySelected,
        )

        state.isLoading && state.results.isEmpty() -> ManaStateViews.Loading()

        state.errorMessage != null && state.results.isEmpty() -> ManaStateViews.Error(
            message = state.errorMessage.orEmpty(),
            onRetry = onRetry,
        )

        state.isEmpty -> ManaStateViews.Empty()

        else -> SearchResultList(
            state = state,
            jaFirst = jaFirst,
            onBangumiClick = onBangumiClick,
            onLoadMore = onLoadMore,
        )
    }
}

@Composable
private fun SearchResultList(
    state: SearchUiState,
    jaFirst: Boolean,
    onBangumiClick: (BangumiEntity) -> Unit,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    // 触底前一屏就预取；`loadNextPage` 内部有 loading / 末页双重防抖（TC-065 / TC-104）。
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                val itemCount = listState.layoutInfo.totalItemsCount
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
        items(
            items = state.results,
            key = { entity -> entity.id.toString() },
            contentType = { "search-result" },
        ) { entity ->
            OnAirItem(
                row = OnAirRow(entity),
                jaFirst = jaFirst,
                modifier = Modifier.animateItem(),
                onClick = { onBangumiClick(entity) },
            )
        }
        item(key = "search-footer", contentType = "search-footer") {
            SearchFooter(state = state)
        }
    }
}

@Composable
private fun SearchFooter(state: SearchUiState) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            state.isLoadingMore -> CircularProgressIndicator(
                modifier = Modifier
                    .testTag(SearchTestTags.LOADING_MORE)
                    .padding(4.dp),
            )

            state.endReached && state.results.isNotEmpty() -> Text(
                text = stringResource(R.string.compose_search_end),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTestTags.END),
            )
        }
    }
}

private const val PREFETCH_DISTANCE = 3
