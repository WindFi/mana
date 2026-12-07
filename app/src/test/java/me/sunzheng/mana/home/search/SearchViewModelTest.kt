package me.sunzheng.mana.home.search

import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * 搜索页 ViewModel 纯 JVM 单测。
 *
 * 覆盖 DoD 要求的正常流 / 空结果 / 网络异常 / 分页边界 / 调度器断言：
 * - 第一页替换、后续页追加并按 id 去重（TC-065）；
 * - 本页不足 30 条即末页；
 * - 错误保留既有结果；
 * - 本地库读取固定在 IO。
 */
class SearchViewModelTest {

    private fun bangumi(name: String) = BangumiEntity(
        id = UUID.randomUUID(),
        name = name,
        nameCn = name,
    )

    // ------------------------------------------------------------ 正常流

    @Test
    fun `first page replaces results and clears loading flags`() {
        val previous = SearchUiState(query = "mana", page = 1, isLoading = true)
        val data = listOf(bangumi("a"), bangumi("b"))

        val state = reduceSearchState(previous, Resource.success(data))

        assertEquals(listOf("a", "b"), state.results.map { it.name })
        assertFalse(state.isLoading)
        assertFalse(state.isLoadingMore)
        assertEquals("mana", state.query)
        assertNull(state.errorMessage)
    }

    // ------------------------------------------------------------ 分页边界

    @Test
    fun `second page appends and deduplicates by id`() {
        val shared = bangumi("shared")
        val firstPage = SearchUiState(
            query = "mana",
            page = 1,
            results = listOf(shared, bangumi("a")),
        )
        val secondPageRows = (0 until SEARCH_PAGE_SIZE).map { bangumi("b$it") } + shared

        val state = reduceSearchState(
            previous = firstPage.copy(page = 2, isLoadingMore = true),
            resource = Resource.success(secondPageRows),
        )

        assertEquals(SEARCH_PAGE_SIZE + 2, state.results.size)
        assertEquals(1, state.results.count { it.id == shared.id })
        assertFalse(state.isLoadingMore)
        assertFalse(state.endReached)
    }

    @Test
    fun `a short page marks the end of pagination`() {
        val previous = SearchUiState(query = "mana", page = 2, isLoadingMore = true)
        val shortPage = (0 until SEARCH_PAGE_SIZE - 1).map { bangumi("row$it") }

        val state = reduceSearchState(previous, Resource.success(shortPage))

        assertTrue(state.endReached)
        assertFalse(state.canLoadMore)
    }

    @Test
    fun `empty page marks the end of pagination`() {
        val state = reduceSearchState(
            previous = SearchUiState(query = "mana", page = 1, isLoading = true),
            resource = Resource.success(emptyList()),
        )

        assertTrue(state.results.isEmpty())
        assertTrue(state.endReached)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `can load more only when there is a query page and no in flight request`() {
        assertFalse(SearchUiState(query = "").canLoadMore)
        assertFalse(SearchUiState(query = "mana").canLoadMore)
        assertFalse(
            SearchUiState(query = "mana", results = listOf(bangumi("a")), isLoadingMore = true)
                .canLoadMore,
        )
        assertFalse(
            SearchUiState(query = "mana", results = listOf(bangumi("a")), endReached = true)
                .canLoadMore,
        )
        assertTrue(
            SearchUiState(query = "mana", results = listOf(bangumi("a")), page = 1)
                .canLoadMore,
        )
    }

    // ------------------------------------------------------------ 异常 / 空结果

    @Test
    fun `network error keeps existing results and records the message`() {
        val cached = SearchUiState(
            query = "mana",
            page = 1,
            results = listOf(bangumi("cached")),
        )

        val state = reduceSearchState(cached, Resource.error("offline", null))

        assertEquals(1, state.results.size)
        assertEquals("offline", state.errorMessage)
        assertFalse(state.isLoading)
        assertFalse(state.isEmpty)
    }

    @Test
    fun `loading resource only shows the full page spinner on an empty list`() {
        val empty = reduceSearchState(SearchUiState(query = "mana"), Resource.loading(null))
        assertTrue(empty.isLoading)

        val cached = SearchUiState(query = "mana", results = listOf(bangumi("a")))
        val kept = reduceSearchState(cached, Resource.loading(cached.results))
        assertFalse(kept.isLoading)
    }

    // ------------------------------------------------------------ ViewModel 守卫

    @Test
    fun `blank query is ignored and does not start a request`() {
        val viewModel = SearchViewModel(SearchRepository())

        viewModel.submitQuery("   ")

        // 空白关键词不触发请求：状态保持初始值，不依赖主线程调度器。
        assertEquals(SearchUiState(), viewModel.uiState.value)
    }

    @Test
    fun `load next page does nothing before a query is submitted`() {
        val viewModel = SearchViewModel(SearchRepository())

        viewModel.loadNextPage()

        assertFalse(viewModel.uiState.value.isLoadingMore)
        assertEquals(0, viewModel.uiState.value.page)
    }

    // ------------------------------------------------------------ 调度器

    @Test
    fun `search repository db read is pinned to the io dispatcher`() {
        // 架构 13.3 的防回退锁：`liveData {}` 默认主线程，这里必须固定为 IO。
        assertEquals(Dispatchers.IO, SearchRepository().loadFromDbDispatcher)
    }
}
