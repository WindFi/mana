package me.sunzheng.mana.home.main

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页（T2）UiState 归约与调度器的纯 JVM 单测。
 *
 * 覆盖 DoD 要求的两件事：
 * 1. 两个 type（`2` 新番 / `6` 日剧）的 UiState 归约 —— 加载 / 成功 / 错误 / 空态 / 分页窗口 / 收藏角标；
 * 2. `BangumiRepository.loadFromDb()` 的调度器锁定为 `Dispatchers.IO`，防止退回主线程读库（架构 13.3）。
 */
class MainViewModelStateTest {

    private fun bangumi(
        name: String = "ja",
        nameCn: String = "cn",
        weekday: Long = 3L,
    ) = BangumiEntity(
        id = UUID.randomUUID(),
        name = name,
        nameCn = nameCn,
        airDate = "2026-01-0${(weekday % 9).toInt() + 1}",
        airWeekday = weekday,
    )

    @Test
    fun `loading with empty data turns on page loading without clearing rows`() {
        val previous = OnAirUiState(type = 2)

        val state = reduceOnAirState(previous, type = 2, resource = Resource.loading(null))

        assertTrue(state.isLoading)
        assertFalse(state.isRefreshing)
        assertTrue(state.rows.isEmpty())
        assertNull(state.errorMessage)
        assertEquals(2, state.type)
    }

    @Test
    fun `type 2 success maps rows and attaches favorite badges`() {
        val first = bangumi("a", weekday = 1)
        val second = bangumi("b", weekday = 2)
        val favorites = mapOf(second.id to 3)

        val state = reduceOnAirState(
            previous = OnAirUiState(type = 2),
            type = 2,
            resource = Resource.success(listOf(first, second)),
            favorites = favorites,
        )

        assertEquals(2, state.rows.size)
        assertEquals(0, state.rows[0].favoriteStatus)
        assertEquals(3, state.rows[1].favoriteStatus)
        assertEquals(second.id, state.rows[1].bangumi.id)
        assertFalse(state.isLoading)
        assertFalse(state.isRefreshing)
        assertNull(state.errorMessage)
        assertEquals(2, state.type)
    }

    @Test
    fun `type 6 success keeps its own rows`() {
        val drama = bangumi("drama", weekday = 6)

        val state = reduceOnAirState(
            previous = OnAirUiState(type = 6),
            type = 6,
            resource = Resource.success(listOf(drama)),
            favorites = emptyMap(),
        )

        assertEquals(6, state.type)
        assertEquals(listOf(drama.id), state.rows.map { it.bangumi.id })
    }

    @Test
    fun `error keeps the previously loaded rows and records the message`() {
        val loaded = bangumi("loaded")
        val previous = OnAirUiState(
            type = 2,
            rows = listOf(OnAirRow(loaded, favoriteStatus = 2)),
            visibleCount = ON_AIR_PAGE_SIZE,
        )

        val state = reduceOnAirState(
            previous = previous,
            type = 2,
            resource = Resource.error("boom", null),
        )

        assertEquals("boom", state.errorMessage)
        assertEquals(listOf(loaded.id), state.rows.map { it.bangumi.id })
        assertFalse(state.isLoading)
        assertFalse(state.isRefreshing)
        assertFalse(state.isEmpty)
    }

    @Test
    fun `loading keeps rows so the list never flashes empty while refreshing`() {
        val loaded = bangumi("kept")
        val previous = OnAirUiState(
            type = 2,
            rows = listOf(OnAirRow(loaded)),
            isRefreshing = true,
        )

        val state = reduceOnAirState(
            previous = previous,
            type = 2,
            resource = Resource.loading(emptyList()),
        )

        assertEquals(1, state.rows.size)
        assertTrue(state.isRefreshing)
        assertFalse(state.isLoading)
        assertFalse(state.isEmpty)
    }

    @Test
    fun `empty success state is the empty state`() {
        val state = reduceOnAirState(
            previous = OnAirUiState(type = 2),
            type = 2,
            resource = Resource.success(emptyList()),
        )

        assertTrue(state.isEmpty)
        assertFalse(state.hasMore)
    }

    @Test
    fun `touching the bottom appends exactly one page and stops at the end`() {
        val rows = (1..45).map { OnAirRow(bangumi("row-$it")) }
        var state = OnAirUiState(type = 2, rows = rows)

        assertEquals(ON_AIR_PAGE_SIZE, state.visibleRows.size)
        assertTrue(state.hasMore)

        state = state.withNextPage()
        assertEquals(ON_AIR_PAGE_SIZE * 2, state.visibleRows.size)
        assertTrue(state.hasMore)

        state = state.withNextPage()
        assertEquals(45, state.visibleRows.size)
        assertFalse(state.hasMore)

        // 末页之后再触底不会改变窗口（也不再追加任何条目）。
        state = state.withNextPage()
        assertEquals(45, state.visibleRows.size)
    }

    @Test
    fun `page window shrinks with the data set after a refresh`() {
        val previous = OnAirUiState(
            type = 2,
            rows = (1..45).map { OnAirRow(bangumi("row-$it")) },
            visibleCount = 45,
        )

        val state = reduceOnAirState(
            previous = previous,
            type = 2,
            resource = Resource.success(listOf(bangumi("only"))),
        )

        assertEquals(1, state.rows.size)
        assertEquals(ON_AIR_PAGE_SIZE, state.visibleCount)
        assertFalse(state.hasMore)
    }

    @Test
    fun `favorites refresh rewrites badges without touching the window`() {
        val first = bangumi("a")
        val second = bangumi("b")
        val previous = OnAirUiState(
            type = 2,
            rows = listOf(OnAirRow(first, 0), OnAirRow(second, 0)),
            visibleCount = ON_AIR_PAGE_SIZE,
        )

        val state = previous.withFavorites(mapOf(first.id to 5))

        assertEquals(5, state.rows[0].favoriteStatus)
        assertEquals(0, state.rows[1].favoriteStatus)
        assertEquals(previous.visibleCount, state.visibleCount)
        assertEquals(2, state.rows.size)
    }

    @Test
    fun `home db read is pinned to the io dispatcher`() {
        assertEquals(Dispatchers.IO, BangumiRepository().loadFromDbDispatcher)
    }
}
