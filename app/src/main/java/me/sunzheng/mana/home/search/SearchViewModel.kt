package me.sunzheng.mana.home.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.NetworkBoundResource
import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.FavirouteDao
import me.sunzheng.mana.core.net.v2.database.FavriouteEntity
import javax.inject.Inject

/** 搜索每页条数（基线 `SearchResultActivity` 的 30 条一页）。 */
internal const val SEARCH_PAGE_SIZE = 30

/**
 * 搜索页不可变 UiState。
 *
 * - [results] 是已累加的结果（第一页替换、后续页追加并按 id 去重）；
 * - [page] 是最近一页的页码，[endReached] 由「本页返回条数 < 每页条数」判定；
 * - [errorMessage] 非空时保留既有结果，只做提示（不白屏）。
 */
@Immutable
data class SearchUiState(
    val query: String = "",
    val results: List<BangumiEntity> = emptyList(),
    val page: Int = 0,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val endReached: Boolean = false,
    val errorMessage: String? = null,
) {
    val isEmpty: Boolean
        get() = query.isNotBlank() &&
            results.isEmpty() &&
            !isLoading &&
            !isLoadingMore &&
            errorMessage == null

    val canLoadMore: Boolean
        get() = query.isNotBlank() && !isLoading && !isLoadingMore && !endReached && results.isNotEmpty()
}

/**
 * 搜索结果的**纯函数**归约（JVM 单测直接覆盖正常流 / 空结果 / 网络异常 / 分页边界）。
 *
 * - `LOADING`：守住已有结果，只有首页才显示整页加载；
 * - `SUCCESS`：`page == 1` 替换，后续页追加并按 `id` 去重；本页不足一页即视为末页；
 * - `ERROR`：保留已有结果，仅记录错误文案（架构 14 节）。
 */
internal fun reduceSearchState(
    previous: SearchUiState,
    resource: Resource<List<BangumiEntity>>,
): SearchUiState = when (resource.code) {
    Status.LOADING -> previous.copy(
        isLoading = previous.results.isEmpty() && !previous.isLoadingMore,
        errorMessage = null,
    )

    Status.SUCCESS -> {
        val data = resource.data.orEmpty()
        val merged = if (previous.page > 1) {
            (previous.results + data).distinctBy { it.id }
        } else {
            data.distinctBy { it.id }
        }
        previous.copy(
            results = merged,
            isLoading = false,
            isLoadingMore = false,
            endReached = data.size < SEARCH_PAGE_SIZE,
            errorMessage = null,
        )
    }

    Status.ERROR -> previous.copy(
        isLoading = false,
        isLoadingMore = false,
        errorMessage = resource.message,
    )
}

/**
 * 搜索页 ViewModel（T4）：在旧 `query` / `loadMore` 之上补一层 Compose 分页 UiState。
 *
 * 旧 `SearchResultActivity` 仍在使用的 `query(word)` / `loadMore()` 语义保持不变（旧页面留在
 * `main`，改写归 T7）；Compose 侧走 [submitQuery] / [loadNextPage]。
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: SearchRepository,
) : ViewModel() {

    /** 旧入口使用的字段，语义与迁移前一致。 */
    var count = -1
    var page = 1
    lateinit var key: String

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    /** 提交新关键词：重置分页并从第一页开始请求。 */
    fun submitQuery(word: String) {
        val query = word.trim()
        if (query.isEmpty()) return
        searchJob?.cancel()
        _uiState.value = SearchUiState(
            query = query,
            page = 1,
            isLoading = true,
        )
        loadPage(query = query, pageNumber = 1)
    }

    /** 触底加载下一页；加载中 / 已到末页 / 无关键词时不重复请求。 */
    fun loadNextPage() {
        val state = _uiState.value
        if (!state.canLoadMore) return
        val nextPage = state.page + 1
        _uiState.value = state.copy(
            page = nextPage,
            isLoadingMore = true,
            errorMessage = null,
        )
        loadPage(query = state.query, pageNumber = nextPage)
    }

    /** 错误重试：回到第一页重新搜索（保留关键词）。 */
    fun retry() {
        val query = _uiState.value.query
        if (query.isNotEmpty()) submitQuery(query)
    }

    /** 清空输入：取消在途请求并把状态复位（历史建议随之出现）。 */
    fun clearQuery() {
        searchJob?.cancel()
        _uiState.value = SearchUiState()
    }

    private fun loadPage(query: String, pageNumber: Int) {
        searchJob = viewModelScope.launch {
            repository.query(query, SEARCH_PAGE_SIZE, pageNumber)
                .asFlow()
                .collect { resource ->
                    _uiState.value = reduceSearchState(_uiState.value, resource)
                }
        }
    }

    // ------------------------------------------------------------ 旧页面入口（保留）

    fun query(word: String) = liveData<Resource<List<BangumiEntity>>> {
        key = word
        page = 1
        count = 30
        emitSource(repository.query(key, count, page))
    }

    fun loadMore() = repository.query(key, count, 1 + page++)
}

class SearchRepository {
    lateinit var apiService: ApiService
    lateinit var bangumiDao: BangumiDao
    lateinit var favriouteDao: FavirouteDao
    lateinit var userName: String

    /**
     * 搜索本地库读取调度器。
     *
     * 架构 13.3：`liveData {}` 默认跑在 `Dispatchers.Main.immediate`，配合
     * `allowMainThreadQueries()` 就是主线程读库。这里固定为 `Dispatchers.IO`，
     * `SearchViewModelTest` 断言它没有退回主线程。
     */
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
