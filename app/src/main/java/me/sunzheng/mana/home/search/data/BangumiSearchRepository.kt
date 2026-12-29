package me.sunzheng.mana.home.search.data

import me.sunzheng.mana.home.search.domain.DEFAULT_LOCAL_SEARCH_CAP
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import java.util.UUID

/**
 * 搜索主仓储契约(ISP).
 */
interface BangumiSearchRepository {
    suspend fun searchPage(
        params: SearchQueryParams,
        remoteOffset: Int,
        seenIds: Set<UUID> = emptySet(),
        existingSupplement: List<SearchRankedItem> = emptyList(),
    ): SearchPageOutcome

    suspend fun suggestLocal(
        query: String,
        limit: Int = DEFAULT_LOCAL_SUGGEST_LIMIT,
    ): List<SearchBangumiItem>

    fun warmupLocalIndex()

    companion object {
        const val DEFAULT_LOCAL_SUGGEST_LIMIT = 5
    }
}

/**
 * 远端搜索数据源契约(OCP 扩展点: 主数据源与 C1-b 回退装饰器).
 */
interface SearchRemoteDataSource {
    suspend fun search(
        params: SearchQueryParams,
        offset: Int,
    ): SearchRemoteResult
}

/**
 * 本地检索扩展契约(OCP 扩展点: T1 默认 LIKE 实现, T2 升级为 FTS4 Bi-gram 实现).
 */
interface LocalSearchIndex {
    suspend fun query(
        params: SearchQueryParams,
        cap: Int = DEFAULT_LOCAL_SEARCH_CAP,
    ): List<SearchBangumiItem>

    suspend fun suggest(
        keyword: String,
        limit: Int = BangumiSearchRepository.DEFAULT_LOCAL_SUGGEST_LIMIT,
    ): List<SearchBangumiItem>

    suspend fun indexIncremental(items: List<SearchBangumiItem>) {}

    suspend fun ensureWarmedUp() {}
}

/**
 * 搜索历史持久化契约(ISP).
 */
interface SearchHistoryStore {
    suspend fun getRecentQueries(limit: Int = DEFAULT_HISTORY_LIMIT): List<String>

    suspend fun saveQuery(query: String)

    suspend fun deleteQuery(query: String)

    suspend fun clearAll()

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 10
    }
}

/**
 * 脱敏埋点与可观测事件契约(ISP).
 */
interface SearchTelemetry {
    fun recordApiFallbackTriggered(
        hostHash: String,
        httpCode: Int,
        offset: Int,
        limit: Int,
        hasFilters: Boolean,
    )

    fun recordApiLegacyServed(
        hostHash: String,
        offset: Int,
        limit: Int,
        rawCount: Int,
        latencyMs: Long,
        clientFiltered: Boolean,
    )

    fun recordApiFallbackFailed(
        hostHash: String,
        primaryCode: Int,
        legacyErrorKind: String,
        latencyMs: Long,
    )

    fun recordIndexBackfill(
        phase: String,
        indexedCount: Int,
        skippedCount: Int,
        elapsedMs: Long,
        errorKind: String? = null,
    )

    fun recordIndexDegraded(
        reason: String,
        queryLen: Int,
        fallbackHitCount: Int,
    )
}
