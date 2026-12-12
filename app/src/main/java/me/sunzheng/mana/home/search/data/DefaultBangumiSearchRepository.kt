package me.sunzheng.mana.home.search.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.home.search.data.remote.SearchBangumiMapper
import me.sunzheng.mana.home.search.domain.DEFAULT_LOCAL_SEARCH_CAP
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRankedItem
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import me.sunzheng.mana.home.search.domain.SearchSecondaryMatcher
import java.util.UUID

/**
 * 默认搜索仓储实现(架构设计 v2.1 §3.2.2 / §4.1): 
 * - 首屏并行触发远端分页与本地存量检索;
 * - 严格按远端原始返回条数推进 `remoteOffset`;
 * - 返回前完成二次匹配与分页防跳动排序, 渲染后异步安全 Upsert `bangumi` 表(严禁触碰 `FavirouteDao`);
 * - 远端失败时若有本地有效命中则降级返回离线本地结果.
 */
class DefaultBangumiSearchRepository(
    private val remoteDataSource: SearchRemoteDataSource,
    private val localSearchIndex: LocalSearchIndex,
    private val bangumiDao: BangumiDao,
    private val matcher: SearchSecondaryMatcher,
    private val jaFirstProvider: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val persistenceScope: CoroutineScope,
) : BangumiSearchRepository {

    override suspend fun searchPage(
        params: SearchQueryParams,
        remoteOffset: Int,
        seenIds: Set<UUID>,
        existingSupplement: List<SearchRankedItem>,
    ): SearchPageOutcome {
        val safeOffset = remoteOffset.coerceAtLeast(0)
        val jaFirst = jaFirstProvider()

        val (remoteResult, localHits) = coroutineScope {
            val remoteDeferred = async {
                remoteDataSource.search(params = params, offset = safeOffset)
            }
            val localDeferred = if (safeOffset == 0) {
                async<List<SearchBangumiItem>> {
                    try {
                        localSearchIndex.query(params = params, cap = DEFAULT_LOCAL_SEARCH_CAP)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            } else {
                null
            }
            remoteDeferred.await() to (localDeferred?.await().orEmpty())
        }

        return when (remoteResult) {
            is SearchRemoteResult.Success -> {
                val ranked = withContext(defaultDispatcher) {
                    matcher.mergeAndRank(
                        query = params.normalizedKeyword,
                        sortOrder = params.sort,
                        jaFirst = jaFirst,
                        remoteItems = remoteResult.items,
                        remoteTotal = remoteResult.total,
                        remoteRawCount = remoteResult.rawCount,
                        currentRemoteOffset = safeOffset,
                        localHits = localHits,
                        seenIds = seenIds,
                        existingSupplement = existingSupplement,
                    )
                }
                scheduleAsyncCachePersist(remoteResult.items)
                SearchPageOutcome.Success(
                    primaryItems = ranked.primaryItems,
                    localSummarySupplement = ranked.localSummarySupplement,
                    totalRemote = remoteResult.total,
                    nextRemoteOffset = ranked.nextRemoteOffset,
                    hasMoreRemote = ranked.hasMoreRemote,
                    usedLegacyFallback = remoteResult.usedLegacyFallback,
                    isOfflineFallback = false,
                    offlineError = null,
                )
            }

            is SearchRemoteResult.Failure -> {
                if (safeOffset == 0 && localHits.isNotEmpty()) {
                    val offlineRanked = withContext(defaultDispatcher) {
                        matcher.rankOfflineFallback(
                            query = params.normalizedKeyword,
                            sortOrder = params.sort,
                            jaFirst = jaFirst,
                            localHits = localHits,
                        )
                    }
                    if (offlineRanked.isNotEmpty()) {
                        return SearchPageOutcome.Success(
                            primaryItems = offlineRanked,
                            localSummarySupplement = emptyList(),
                            totalRemote = 0,
                            nextRemoteOffset = 0,
                            hasMoreRemote = false,
                            usedLegacyFallback = false,
                            isOfflineFallback = true,
                            offlineError = remoteResult.error,
                        )
                    }
                }
                SearchPageOutcome.Error(remoteResult.error)
            }
        }
    }

    override suspend fun suggestLocal(
        query: String,
        limit: Int,
    ): List<SearchBangumiItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            localSearchIndex.suggest(keyword = trimmed, limit = limit)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun warmupLocalIndex() {
        persistenceScope.launch(ioDispatcher) {
            try {
                localSearchIndex.ensureWarmedUp()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 索引预热失败不影响主搜索链路
            }
        }
    }

    private fun scheduleAsyncCachePersist(items: List<SearchBangumiItem>) {
        if (items.isEmpty()) return
        persistenceScope.launch(ioDispatcher) {
            try {
                val entities = items.map { SearchBangumiMapper.toEntity(it) }
                bangumiDao.upsertSummaryFields(entities)
                localSearchIndex.indexIncremental(items)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 异步缓存落库失败不阻断已展示结果
            }
        }
    }
}
