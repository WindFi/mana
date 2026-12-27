package me.sunzheng.mana.home.search.data.local

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiFtsDao
import me.sunzheng.mana.core.net.v2.database.BangumiFtsEntity
import me.sunzheng.mana.core.net.v2.database.BangumiSearchMetaEntity
import me.sunzheng.mana.home.search.data.LocalSearchIndex
import me.sunzheng.mana.home.search.data.SearchTelemetry
import me.sunzheng.mana.home.search.data.remote.SearchBangumiMapper
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchTokenizer
import java.util.UUID

/**
 * 基于 FTS4 Bi-gram 倒排索引的本地全文检索实现(架构设计 v2.1 §3.1).
 *
 * - 支持 `contentHash` + `indexVersion` 增量跳过与先删后插原子更新;
 * - 支持三级自动降级(回填未完成 [DEGRADE_REASON_UNWARMED] / 单字查询 [DEGRADE_REASON_SINGLE_CHAR]
 *   / FTS 异常 [DEGRADE_REASON_FTS_ERROR])及派生表清空重建 [rebuildIndex].
 */
class FtsLocalSearchIndexImpl(
    private val bangumiDao: BangumiDao,
    private val bangumiFtsDao: BangumiFtsDao,
    private val likeFallback: LocalSearchIndex,
    private val backfillCoordinator: SearchIndexBackfillCoordinator,
    private val telemetry: SearchTelemetry,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val indexVersion: Int = SearchTokenizer.CURRENT_INDEX_VERSION,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val infoLogSink: (tag: String, message: String) -> Unit = ::defaultInfoLog,
) : LocalSearchIndex {

    override suspend fun query(
        params: SearchQueryParams,
        cap: Int,
    ): List<SearchBangumiItem> {
        val keyword = params.normalizedKeyword
        if (keyword.isEmpty() && !params.hasFilters) {
            return emptyList()
        }
        val safeCap = cap.coerceAtLeast(1)
        if (keyword.isEmpty()) {
            return likeFallback.query(params, safeCap)
        }

        return when (val plan = SearchTokenizer.buildQueryPlan(keyword)) {
            SearchTokenizer.FtsQueryPlan.Empty -> likeFallback.query(params, safeCap)
            SearchTokenizer.FtsQueryPlan.SingleCharFallback -> {
                val hits = likeFallback.query(params, safeCap)
                telemetry.recordIndexDegraded(
                    reason = DEGRADE_REASON_SINGLE_CHAR,
                    queryLen = keyword.length,
                    fallbackHitCount = hits.size,
                )
                hits
            }
            is SearchTokenizer.FtsQueryPlan.Match -> executeFtsQuery(
                keyword = keyword,
                plan = plan,
                params = params,
                safeCap = safeCap,
            )
        }
    }

    override suspend fun suggest(
        keyword: String,
        limit: Int,
    ): List<SearchBangumiItem> {
        val normalized = keyword.trim()
        if (normalized.isEmpty()) return emptyList()
        val safeLimit = limit.coerceAtLeast(1)
        return when (val plan = SearchTokenizer.buildQueryPlan(normalized)) {
            SearchTokenizer.FtsQueryPlan.Empty -> likeFallback.suggest(normalized, safeLimit)
            SearchTokenizer.FtsQueryPlan.SingleCharFallback -> {
                val hits = likeFallback.suggest(normalized, safeLimit)
                telemetry.recordIndexDegraded(
                    reason = DEGRADE_REASON_SINGLE_CHAR,
                    queryLen = normalized.length,
                    fallbackHitCount = hits.size,
                )
                hits
            }
            is SearchTokenizer.FtsQueryPlan.Match -> executeFtsSuggest(
                keyword = normalized,
                plan = plan,
                safeLimit = safeLimit,
            )
        }
    }

    override suspend fun indexIncremental(items: List<SearchBangumiItem>) {
        if (items.isEmpty()) return
        val uniqueItems = items.distinctBy { it.id }
        withContext(ioDispatcher) {
            try {
                val idStrings = uniqueItems.map { it.id.toString() }
                val existingById = HashMap<String, BangumiSearchMetaEntity>(idStrings.size)
                for (chunk in idStrings.chunked(MAX_SQL_BIND_PARAMS)) {
                    for (meta in bangumiFtsDao.getMetaByIds(chunk)) {
                        existingById[meta.bangumiId] = meta
                    }
                }

                val now = clockMillis()
                val pendingFts = ArrayList<BangumiFtsEntity>()
                val pendingMeta = ArrayList<BangumiSearchMetaEntity>()

                for (item in uniqueItems) {
                    val idStr = item.id.toString()
                    val hash = SearchTokenizer.contentHash(
                        indexVersion = indexVersion,
                        name = item.name,
                        nameCn = item.nameCn,
                        summary = item.summary,
                    )
                    val existing = existingById[idStr]
                    if (existing != null &&
                        existing.indexVersion == indexVersion &&
                        existing.contentHash == hash
                    ) {
                        continue
                    }
                    pendingFts.add(
                        BangumiFtsEntity(
                            bangumiId = idStr,
                            nameTokens = SearchTokenizer.indexText(item.name),
                            nameCnTokens = SearchTokenizer.indexText(item.nameCn),
                            summaryTokens = SearchTokenizer.indexText(item.summary),
                        )
                    )
                    pendingMeta.add(
                        BangumiSearchMetaEntity(
                            bangumiId = idStr,
                            contentHash = hash,
                            indexedAt = now,
                            indexVersion = indexVersion,
                        )
                    )
                }

                if (pendingFts.isNotEmpty()) {
                    bangumiFtsDao.replaceBatch(pendingFts, pendingMeta)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                infoLogSink(
                    LOG_TAG,
                    "event=search_index_incremental_failed errorKind=${e::class.java.simpleName}",
                )
            }
        }
    }

    override suspend fun ensureWarmedUp() {
        backfillCoordinator.backfillIfNeeded()
    }

    /**
     * 清空纯派生表并立即异步重触发全量分片重建(权威缓存 `bangumi` 与 `favorite` 零丢失).
     */
    suspend fun rebuildIndex() {
        infoLogSink(LOG_TAG, "event=search_index_rebuild_triggered")
        backfillCoordinator.rebuildFromScratch()
    }

    private suspend fun executeFtsQuery(
        keyword: String,
        plan: SearchTokenizer.FtsQueryPlan.Match,
        params: SearchQueryParams,
        safeCap: Int,
    ): List<SearchBangumiItem> {
        return try {
            withContext(ioDispatcher) {
                val indexedCount = bangumiFtsDao.countMetaForVersion(indexVersion)
                val unindexedCount = bangumiFtsDao.countUnindexed(indexVersion)
                if (indexedCount == 0 && unindexedCount > 0) {
                    val fallbackHits = likeFallback.query(params, safeCap)
                    telemetry.recordIndexDegraded(
                        reason = DEGRADE_REASON_UNWARMED,
                        queryLen = keyword.length,
                        fallbackHitCount = fallbackHits.size,
                    )
                    return@withContext fallbackHits
                }

                val ftsLimit = if (params.hasFilters) {
                    (safeCap * 3).coerceAtMost(MAX_SQL_BIND_PARAMS)
                } else {
                    safeCap.coerceAtMost(MAX_SQL_BIND_PARAMS)
                }
                val uuids = bangumiFtsDao
                    .searchMatchingBangumiIds(plan.matchExpression, ftsLimit)
                    .mapNotNull { parseUuidOrNull(it) }
                    .distinct()
                val hits = fetchAndFilterByIds(uuids, params, safeCap)
                if (unindexedCount > 0) {
                    telemetry.recordIndexDegraded(
                        reason = DEGRADE_REASON_UNWARMED,
                        queryLen = keyword.length,
                        fallbackHitCount = hits.size,
                    )
                }
                hits
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val fallbackHits = likeFallback.query(params, safeCap)
            telemetry.recordIndexDegraded(
                reason = DEGRADE_REASON_FTS_ERROR,
                queryLen = keyword.length,
                fallbackHitCount = fallbackHits.size,
            )
            fallbackHits
        }
    }

    private suspend fun executeFtsSuggest(
        keyword: String,
        plan: SearchTokenizer.FtsQueryPlan.Match,
        safeLimit: Int,
    ): List<SearchBangumiItem> {
        return try {
            withContext(ioDispatcher) {
                val indexedCount = bangumiFtsDao.countMetaForVersion(indexVersion)
                val unindexedCount = bangumiFtsDao.countUnindexed(indexVersion)
                if (indexedCount == 0 && unindexedCount > 0) {
                    val fallbackHits = likeFallback.suggest(keyword, safeLimit)
                    telemetry.recordIndexDegraded(
                        reason = DEGRADE_REASON_UNWARMED,
                        queryLen = keyword.length,
                        fallbackHitCount = fallbackHits.size,
                    )
                    return@withContext fallbackHits
                }

                val uuids = bangumiFtsDao
                    .searchMatchingBangumiIds(plan.matchExpression, (safeLimit * 2).coerceAtMost(MAX_SQL_BIND_PARAMS))
                    .mapNotNull { parseUuidOrNull(it) }
                    .distinct()
                val hits = if (uuids.isEmpty()) {
                    emptyList()
                } else {
                    uuids.chunked(MAX_SQL_BIND_PARAMS)
                        .flatMap { chunk -> bangumiDao.queryByIds(chunk) }
                        .map { SearchBangumiMapper.fromEntity(it) }
                        .take(safeLimit)
                }
                if (unindexedCount > 0) {
                    telemetry.recordIndexDegraded(
                        reason = DEGRADE_REASON_UNWARMED,
                        queryLen = keyword.length,
                        fallbackHitCount = hits.size,
                    )
                }
                hits
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val fallbackHits = likeFallback.suggest(keyword, safeLimit)
            telemetry.recordIndexDegraded(
                reason = DEGRADE_REASON_FTS_ERROR,
                queryLen = keyword.length,
                fallbackHitCount = fallbackHits.size,
            )
            fallbackHits
        }
    }

    private fun fetchAndFilterByIds(
        uuids: List<UUID>,
        params: SearchQueryParams,
        safeCap: Int,
    ): List<SearchBangumiItem> {
        if (uuids.isEmpty()) return emptyList()
        return uuids.chunked(MAX_SQL_BIND_PARAMS)
            .flatMap { chunk -> bangumiDao.queryByIds(chunk) }
            .map { SearchBangumiMapper.fromEntity(it) }
            .filter { it.matchesFilters(params) }
            .take(safeCap)
    }

    private fun parseUuidOrNull(raw: String): UUID? =
        try {
            UUID.fromString(raw)
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        const val LOG_TAG = "ManaSearch"
        const val DEGRADE_REASON_UNWARMED = "UNWARMED"
        const val DEGRADE_REASON_SINGLE_CHAR = "SINGLE_CHAR"
        const val DEGRADE_REASON_FTS_ERROR = "FTS_ERROR"
        private const val MAX_SQL_BIND_PARAMS = 500

        private fun defaultInfoLog(tag: String, message: String) {
            try {
                Log.i(tag, message)
            } catch (_: RuntimeException) {
                // 纯 JVM 测试未 mock android.util.Log 时静默降级
            }
        }
    }
}
