package me.sunzheng.mana.home.search.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.sunzheng.mana.core.net.v2.database.BangumiFtsDao
import me.sunzheng.mana.core.net.v2.database.BangumiFtsEntity
import me.sunzheng.mana.core.net.v2.database.BangumiSearchMetaEntity
import me.sunzheng.mana.home.search.data.SearchTelemetry
import me.sunzheng.mana.home.search.domain.SearchTokenizer

/**
 * 存量番剧异步分片回填协调器(架构设计 v2.1 §3.1.3).
 *
 * - 通过进程内 [Mutex] 单飞保护避免重复扫描;
 * - 以 [DEFAULT_BATCH_SIZE] (100 条/批) 差量拉取 `bangumi LEFT JOIN bangumi_search_meta`,
 *   每批单事务提交且批间 `yield()`, 天然支持强杀断点续传且不阻塞冷启动.
 */
class SearchIndexBackfillCoordinator(
    private val bangumiFtsDao: BangumiFtsDao,
    private val telemetry: SearchTelemetry,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    val indexVersion: Int = SearchTokenizer.CURRENT_INDEX_VERSION,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val safeBatchSize = batchSize.coerceAtLeast(1)

    suspend fun backfillIfNeeded() {
        withContext(ioDispatcher) {
            mutex.withLock {
                if (runCatchingCheckUnindexed() == 0) {
                    return@withLock
                }
                runBackfillLocked()
            }
        }
    }

    suspend fun rebuildFromScratch() {
        withContext(ioDispatcher) {
            mutex.withLock {
                val startMs = clockMillis()
                try {
                    bangumiFtsDao.clearAll()
                    runBackfillLocked(startMsOverride = startMs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    telemetry.recordIndexBackfill(
                        phase = PHASE_FAILED,
                        indexedCount = 0,
                        skippedCount = 0,
                        elapsedMs = (clockMillis() - startMs).coerceAtLeast(0L),
                        errorKind = e::class.java.simpleName,
                    )
                }
            }
        }
    }

    private fun runCatchingCheckUnindexed(): Int =
        try {
            bangumiFtsDao.countUnindexed(indexVersion)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 留给 runBackfillLocked 统一捕获并上报 failed 埋点
            1
        }

    private suspend fun runBackfillLocked(startMsOverride: Long? = null) {
        val startMs = startMsOverride ?: clockMillis()
        var totalIndexed = 0
        var skippedAtStart = 0
        try {
            skippedAtStart = bangumiFtsDao.countMetaForVersion(indexVersion).coerceAtLeast(0)
            telemetry.recordIndexBackfill(
                phase = PHASE_STARTED,
                indexedCount = 0,
                skippedCount = skippedAtStart,
                elapsedMs = 0L,
            )

            while (true) {
                currentCoroutineContext().ensureActive()
                val batch = bangumiFtsDao.queryUnindexedBatch(
                    currentVersion = indexVersion,
                    batchSize = safeBatchSize,
                )
                if (batch.isEmpty()) {
                    break
                }

                val now = clockMillis()
                val ftsList = ArrayList<BangumiFtsEntity>(batch.size)
                val metaList = ArrayList<BangumiSearchMetaEntity>(batch.size)
                for (entity in batch) {
                    val idStr = entity.id.toString()
                    val hash = SearchTokenizer.contentHash(
                        indexVersion = indexVersion,
                        name = entity.name,
                        nameCn = entity.nameCn,
                        summary = entity.summary,
                    )
                    ftsList.add(
                        BangumiFtsEntity(
                            bangumiId = idStr,
                            nameTokens = SearchTokenizer.indexText(entity.name),
                            nameCnTokens = SearchTokenizer.indexText(entity.nameCn),
                            summaryTokens = SearchTokenizer.indexText(entity.summary),
                        )
                    )
                    metaList.add(
                        BangumiSearchMetaEntity(
                            bangumiId = idStr,
                            contentHash = hash,
                            indexedAt = now,
                            indexVersion = indexVersion,
                        )
                    )
                }
                bangumiFtsDao.replaceBatch(ftsList, metaList)
                totalIndexed += batch.size
                yield()
            }

            telemetry.recordIndexBackfill(
                phase = PHASE_COMPLETED,
                indexedCount = totalIndexed,
                skippedCount = skippedAtStart,
                elapsedMs = (clockMillis() - startMs).coerceAtLeast(0L),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            telemetry.recordIndexBackfill(
                phase = PHASE_FAILED,
                indexedCount = totalIndexed,
                skippedCount = skippedAtStart,
                elapsedMs = (clockMillis() - startMs).coerceAtLeast(0L),
                errorKind = e::class.java.simpleName,
            )
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE: Int = 100
        const val PHASE_STARTED: String = "started"
        const val PHASE_COMPLETED: String = "completed"
        const val PHASE_FAILED: String = "failed"
    }
}
