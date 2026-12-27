package me.sunzheng.mana.home.search.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.core.CoverImage
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.BangumiFtsDao
import me.sunzheng.mana.core.net.v2.database.BangumiFtsEntity
import me.sunzheng.mana.core.net.v2.database.BangumiSearchMetaEntity
import me.sunzheng.mana.home.search.data.local.FtsLocalSearchIndexImpl
import me.sunzheng.mana.home.search.data.local.LikeLocalSearchIndex
import me.sunzheng.mana.home.search.data.local.SearchIndexBackfillCoordinator
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchTokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FtsLocalSearchIndexTest {

    @Test
    fun `indexIncremental skips unchanged contentHash and replaces modified document atomically without duplicates`() = runBlocking {
        val bangumiDao = InMemoryBangumiDao()
        val ftsDao = InMemoryBangumiFtsDao(bangumiDao)
        val telemetry = RecordingTelemetry()
        var now = 1000L
        val index = buildIndex(
            bangumiDao = bangumiDao,
            ftsDao = ftsDao,
            telemetry = telemetry,
            clockMillis = { now },
        )

        val id = UUID.randomUUID()
        val initial = SearchBangumiItem(
            id = id,
            bgmId = 1,
            name = "Sousou no Frieren",
            nameCn = "葬送的芙莉莲",
            summary = "第一版简介",
            type = SearchItemType.ANIME,
        )
        bangumiDao.upsertSummaryFields(
            listOf(
                BangumiEntity(
                    id = id,
                    bgmId = 1,
                    name = initial.name,
                    nameCn = initial.nameCn,
                    summary = initial.summary,
                    type = 2,
                )
            )
        )

        index.indexIncremental(listOf(initial))
        assertEquals(1, ftsDao.replaceBatchCalls)
        assertEquals(1, ftsDao.countFtsRowsForBangumi(id.toString()))
        assertEquals(1000L, ftsDao.metaRows[id.toString()]?.indexedAt)

        // Identical contentHash -> 0 writes
        now = 2000L
        index.indexIncremental(listOf(initial))
        assertEquals(1, ftsDao.replaceBatchCalls)
        assertEquals(1000L, ftsDao.metaRows[id.toString()]?.indexedAt)

        // Updated summary -> delete old FTS rows before insert, count remains 1
        now = 3000L
        val updated = initial.copy(summary = "包含新关键词星辰的简介")
        bangumiDao.rows.getValue(id).summary = updated.summary
        index.indexIncremental(listOf(updated))
        assertEquals(2, ftsDao.replaceBatchCalls)
        assertEquals(1, ftsDao.countFtsRowsForBangumi(id.toString()))
        assertEquals(3000L, ftsDao.metaRows[id.toString()]?.indexedAt)

        val oldHits = index.query(SearchQueryParams("第一版"))
        assertTrue(oldHits.isEmpty())
        val newHits = index.query(SearchQueryParams("星辰"))
        assertEquals(listOf(id), newHits.map { it.id })
    }

    @Test
    fun `backfill runs in batches of 100 supports breakpoint resume and protects single-flight with Mutex`() = runBlocking {
        val bangumiDao = InMemoryBangumiDao()
        repeat(250) { idx ->
            val id = UUID.nameUUIDFromBytes("bangumi-$idx".toByteArray())
            bangumiDao.rows[id] = BangumiEntity(
                id = id,
                bgmId = idx + 1,
                name = "Title $idx",
                nameCn = "作品$idx",
                summary = if (idx == 240) "含有特殊关键词芙莉莲" else "普通简介 $idx",
                type = 2,
            )
        }
        val ftsDao = InMemoryBangumiFtsDao(bangumiDao)
        val telemetry = RecordingTelemetry()
        val coordinator = SearchIndexBackfillCoordinator(
            bangumiFtsDao = ftsDao,
            telemetry = telemetry,
            ioDispatcher = Dispatchers.Unconfined,
            batchSize = 100,
        )

        // Simulate prior interruption after 2 batches (200 rows)
        val first200 = coordinator
        ftsDao.failOnReplaceBatchCallNumber = 3
        first200.backfillIfNeeded()
        assertEquals(200, ftsDao.metaRows.size)
        assertTrue(telemetry.backfillEvents.any { it.phase == "failed" && it.indexedCount == 200 })

        // Resume remaining 50 rows without re-indexing first 200
        ftsDao.failOnReplaceBatchCallNumber = null
        telemetry.backfillEvents.clear()
        coordinator.backfillIfNeeded()
        assertEquals(250, ftsDao.metaRows.size)
        assertEquals(250, ftsDao.ftsRows.size)
        assertTrue(
            telemetry.backfillEvents.any {
                it.phase == "completed" && it.indexedCount == 50 && it.skippedCount == 200
            }
        )

        // Concurrent calls remain idempotent and never create duplicate FTS rows
        coroutineScope {
            val a = async { coordinator.backfillIfNeeded() }
            val b = async { coordinator.backfillIfNeeded() }
            a.await()
            b.await()
        }
        assertEquals(250, ftsDao.ftsRows.size)
    }

    @Test
    fun `three-tier degradation handles UNWARMED SINGLE_CHAR and FTS_ERROR gracefully`() = runBlocking {
        val bangumiDao = InMemoryBangumiDao()
        val dragonId = UUID.randomUUID()
        val frierenId = UUID.randomUUID()
        bangumiDao.rows[dragonId] = BangumiEntity(
            id = dragonId,
            bgmId = 1,
            name = "Toradora",
            nameCn = "龙与虎",
            summary = "校园恋爱",
            type = 2,
        )
        bangumiDao.rows[frierenId] = BangumiEntity(
            id = frierenId,
            bgmId = 2,
            name = "Sousou no Frieren",
            nameCn = "葬送的芙莉莲",
            summary = "勇者一行",
            type = 2,
        )
        val ftsDao = InMemoryBangumiFtsDao(bangumiDao)
        val telemetry = RecordingTelemetry()
        val index = buildIndex(bangumiDao, ftsDao, telemetry)

        // 1. UNWARMED (0 indexed rows, 2 unindexed) -> delegates to LIKE without waiting
        val unwarmedHits = index.query(SearchQueryParams("芙莉莲"))
        assertEquals(listOf(frierenId), unwarmedHits.map { it.id })
        assertTrue(telemetry.degradedEvents.any { it.reason == "UNWARMED" && it.fallbackHitCount == 1 })

        // Warm up completely
        index.ensureWarmedUp()
        telemetry.degradedEvents.clear()

        // 2. SINGLE_CHAR -> delegates to LIKE and emits SINGLE_CHAR
        val singleCharHits = index.query(SearchQueryParams("龙"))
        assertEquals(listOf(dragonId), singleCharHits.map { it.id })
        assertTrue(telemetry.degradedEvents.any { it.reason == "SINGLE_CHAR" && it.fallbackHitCount == 1 })

        // 3. FTS_ERROR -> catches SQLite/RuntimeException and degrades to LIKE
        telemetry.degradedEvents.clear()
        ftsDao.searchException = IllegalStateException("SQLiteException: database disk image is malformed")
        val errorFallbackHits = index.query(SearchQueryParams("芙莉莲"))
        assertEquals(listOf(frierenId), errorFallbackHits.map { it.id })
        assertTrue(telemetry.degradedEvents.any { it.reason == "FTS_ERROR" && it.fallbackHitCount == 1 })
    }

    @Test
    fun `rebuildIndex clears derived tables and restores searchability while preserving bangumi data`() = runBlocking {
        val bangumiDao = InMemoryBangumiDao()
        val id = UUID.randomUUID()
        bangumiDao.rows[id] = BangumiEntity(
            id = id,
            bgmId = 1,
            name = "葬送のフリーレン",
            nameCn = "葬送的芙莉莲",
            summary = "魔王倒された後の物語",
            type = 2,
        )
        val ftsDao = InMemoryBangumiFtsDao(bangumiDao)
        val telemetry = RecordingTelemetry()
        val infoLogs = mutableListOf<String>()
        val index = buildIndex(
            bangumiDao = bangumiDao,
            ftsDao = ftsDao,
            telemetry = telemetry,
            infoLogSink = { _, msg -> infoLogs.add(msg) },
        )

        index.ensureWarmedUp()
        // Corrupt derived FTS table directly
        ftsDao.ftsRows.clear()
        assertTrue(index.query(SearchQueryParams("のフリ")).isEmpty())

        index.rebuildIndex()
        assertTrue(infoLogs.any { it.contains("event=search_index_rebuild_triggered") })
        assertEquals(1, bangumiDao.countAll())
        assertEquals(1, ftsDao.countFtsRowsForBangumi(id.toString()))
        val restoredHits = index.query(SearchQueryParams("のフリ"))
        assertEquals(listOf(id), restoredHits.map { it.id })
    }

    @Test
    fun `FTS query handles filters suggest and propagates CancellationException`() = runBlocking {
        val bangumiDao = InMemoryBangumiDao()
        val animeId = UUID.randomUUID()
        val realId = UUID.randomUUID()
        bangumiDao.rows[animeId] = BangumiEntity(
            id = animeId,
            bgmId = 1,
            name = "Re:ZERO",
            nameCn = "从零开始的异世界生活",
            summary = "异世界奇幻",
            type = 2,
        )
        bangumiDao.rows[realId] = BangumiEntity(
            id = realId,
            bgmId = 2,
            name = "Re:ZERO Stage",
            nameCn = "从零舞台剧",
            summary = "舞台剧版本",
            type = 6,
        )
        val ftsDao = InMemoryBangumiFtsDao(bangumiDao)
        val telemetry = RecordingTelemetry()
        val index = buildIndex(bangumiDao, ftsDao, telemetry)
        index.ensureWarmedUp()

        val filtered = index.query(SearchQueryParams(keyword = "re:zero", type = SearchItemType.ANIME))
        assertEquals(listOf(animeId), filtered.map { it.id })

        val suggested = index.suggest(keyword = "异世界", limit = 1)
        assertEquals(1, suggested.size)

        ftsDao.searchException = CancellationException("cancelled")
        var cancelled = false
        try {
            index.query(SearchQueryParams("异世界"))
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(telemetry.degradedEvents.none { it.reason == "FTS_ERROR" })
    }

    private fun buildIndex(
        bangumiDao: BangumiDao,
        ftsDao: InMemoryBangumiFtsDao,
        telemetry: RecordingTelemetry,
        clockMillis: () -> Long = { 1000L },
        infoLogSink: (String, String) -> Unit = { _, _ -> },
    ): FtsLocalSearchIndexImpl {
        val coordinator = SearchIndexBackfillCoordinator(
            bangumiFtsDao = ftsDao,
            telemetry = telemetry,
            ioDispatcher = Dispatchers.Unconfined,
            batchSize = 100,
            clockMillis = clockMillis,
        )
        val likeFallback = LikeLocalSearchIndex(
            bangumiDao = bangumiDao,
            ioDispatcher = Dispatchers.Unconfined,
        )
        return FtsLocalSearchIndexImpl(
            bangumiDao = bangumiDao,
            bangumiFtsDao = ftsDao,
            likeFallback = likeFallback,
            backfillCoordinator = coordinator,
            telemetry = telemetry,
            ioDispatcher = Dispatchers.Unconfined,
            clockMillis = clockMillis,
            infoLogSink = infoLogSink,
        )
    }

    private data class BackfillEvent(
        val phase: String,
        val indexedCount: Int,
        val skippedCount: Int,
        val errorKind: String?,
    )

    private data class DegradedEvent(
        val reason: String,
        val queryLen: Int,
        val fallbackHitCount: Int,
    )

    private class RecordingTelemetry : SearchTelemetry {
        val backfillEvents = mutableListOf<BackfillEvent>()
        val degradedEvents = mutableListOf<DegradedEvent>()

        override fun recordApiFallbackTriggered(
            hostHash: String,
            httpCode: Int,
            offset: Int,
            limit: Int,
            hasFilters: Boolean,
        ) = Unit

        override fun recordApiLegacyServed(
            hostHash: String,
            offset: Int,
            limit: Int,
            rawCount: Int,
            latencyMs: Long,
            clientFiltered: Boolean,
        ) = Unit

        override fun recordApiFallbackFailed(
            hostHash: String,
            primaryCode: Int,
            legacyErrorKind: String,
            latencyMs: Long,
        ) = Unit

        override fun recordIndexBackfill(
            phase: String,
            indexedCount: Int,
            skippedCount: Int,
            elapsedMs: Long,
            errorKind: String?,
        ) {
            backfillEvents.add(BackfillEvent(phase, indexedCount, skippedCount, errorKind))
        }

        override fun recordIndexDegraded(
            reason: String,
            queryLen: Int,
            fallbackHitCount: Int,
        ) {
            degradedEvents.add(DegradedEvent(reason, queryLen, fallbackHitCount))
        }
    }

    private class InMemoryBangumiFtsDao(
        private val bangumiDao: InMemoryBangumiDao,
    ) : BangumiFtsDao {
        val ftsRows = ArrayList<BangumiFtsEntity>()
        val metaRows = LinkedHashMap<String, BangumiSearchMetaEntity>()
        var replaceBatchCalls = 0
        var failOnReplaceBatchCallNumber: Int? = null
        var searchException: Throwable? = null

        override fun searchMatchingBangumiIds(matchQuery: String, limit: Int): List<String> {
            searchException?.let { throw it }
            val queryTerms = parseMatchExpression(matchQuery)
            if (queryTerms.isEmpty()) return emptyList()
            return ftsRows
                .filter { row ->
                    val docTokens = buildSet {
                        addAll(row.nameTokens.split(' ').filter { it.isNotEmpty() })
                        addAll(row.nameCnTokens.split(' ').filter { it.isNotEmpty() })
                        addAll(row.summaryTokens.split(' ').filter { it.isNotEmpty() })
                    }
                    queryTerms.all { term ->
                        if (term.endsWith("*")) {
                            val prefix = term.removeSuffix("*")
                            docTokens.any { it.startsWith(prefix) }
                        } else {
                            docTokens.contains(term)
                        }
                    }
                }
                .map { it.bangumiId }
                .distinct()
                .take(limit)
        }

        override fun getMetaByIds(bangumiIds: List<String>): List<BangumiSearchMetaEntity> =
            bangumiIds.mapNotNull { metaRows[it] }

        override fun countMeta(): Int = metaRows.size

        override fun countMetaForVersion(indexVersion: Int): Int =
            metaRows.values.count { it.indexVersion == indexVersion }

        override fun countUnindexed(currentVersion: Int): Int =
            bangumiDao.rows.values.count { entity ->
                val meta = metaRows[entity.id.toString()]
                meta == null || meta.indexVersion < currentVersion
            }

        override fun queryUnindexedBatch(currentVersion: Int, batchSize: Int): List<BangumiEntity> =
            bangumiDao.rows.values
                .filter { entity ->
                    val meta = metaRows[entity.id.toString()]
                    meta == null || meta.indexVersion < currentVersion
                }
                .sortedBy { it.id.toString() }
                .take(batchSize)

        override fun countFtsRowsForBangumi(bangumiId: String): Int =
            ftsRows.count { it.bangumiId == bangumiId }

        override fun deleteFtsByBangumiId(bangumiId: String) {
            ftsRows.removeAll { it.bangumiId == bangumiId }
        }

        override fun insertFts(entity: BangumiFtsEntity) {
            ftsRows.add(entity)
        }

        override fun upsertMeta(meta: BangumiSearchMetaEntity) {
            metaRows[meta.bangumiId] = meta
        }

        override fun replaceBatch(
            ftsList: List<BangumiFtsEntity>,
            metaList: List<BangumiSearchMetaEntity>,
        ) {
            replaceBatchCalls++
            if (failOnReplaceBatchCallNumber == replaceBatchCalls) {
                throw IllegalStateException("simulated batch failure")
            }
            super.replaceBatch(ftsList, metaList)
        }

        override fun deleteAllFts() {
            ftsRows.clear()
        }

        override fun deleteAllMeta() {
            metaRows.clear()
        }

        private fun parseMatchExpression(expr: String): List<String> {
            val result = ArrayList<String>()
            var i = 0
            while (i < expr.length) {
                when {
                    expr[i].isWhitespace() -> i++
                    expr[i] == '"' -> {
                        val end = expr.indexOf('"', i + 1)
                        if (end > i) {
                            result.add(expr.substring(i + 1, end))
                            i = end + 1
                        } else {
                            i++
                        }
                    }
                    else -> {
                        var end = i
                        while (end < expr.length && !expr[end].isWhitespace()) end++
                        result.add(expr.substring(i, end))
                        i = end
                    }
                }
            }
            return result
        }
    }

    private class InMemoryBangumiDao : BangumiDao {
        val rows = LinkedHashMap<UUID, BangumiEntity>()

        override fun query(word: String, maxLimit: Int, offset: Int): List<BangumiEntity> =
            rows.values.take(maxLimit)

        override fun searchByLike(escapedWord: String, limit: Int): List<BangumiEntity> {
            val unescaped = escapedWord
                .replace("\\%", "%")
                .replace("\\_", "_")
                .replace("\\\\", "\\")
            return rows.values.filter {
                it.name.orEmpty().contains(unescaped, ignoreCase = true) ||
                    it.nameCn.orEmpty().contains(unescaped, ignoreCase = true) ||
                    it.summary.orEmpty().contains(unescaped, ignoreCase = true)
            }.take(limit)
        }

        override fun queryBatch(limit: Int, offset: Int): List<BangumiEntity> =
            rows.values.drop(offset).take(limit)

        override fun queryByIds(ids: List<UUID>): List<BangumiEntity> =
            ids.mapNotNull { rows[it] }

        override fun countAll(): Int = rows.size

        override fun queryList(type: Int): List<BangumiEntity> =
            rows.values.filter { it.type == type }

        override fun queryById(id: UUID): BangumiEntity = rows.getValue(id)

        override fun update(vararg model: BangumiEntity) {
            model.forEach { rows[it.id] = it }
        }

        override fun delete(vararg model: BangumiEntity) {
            model.forEach { rows.remove(it.id) }
        }

        override fun insert(vararg model: BangumiEntity): List<Long> {
            model.forEach { rows[it.id] = it }
            return model.indices.map { it.toLong() + 1L }
        }

        override fun insertIgnore(entity: BangumiEntity): Long {
            if (rows.containsKey(entity.id)) return -1L
            rows[entity.id] = entity
            return rows.size.toLong()
        }

        override fun updateSummaryFields(
            id: UUID,
            bgmId: Int,
            name: String?,
            nameCn: String?,
            summary: String?,
            image: String?,
            cover: String?,
            coverColor: String?,
            type: Int,
            airDate: String?,
            airWeekday: Long,
            coverImage: CoverImage?,
        ): Int {
            val existing = rows[id] ?: return 0
            existing.bgmId = bgmId
            existing.name = name
            existing.nameCn = nameCn
            existing.summary = summary
            existing.image = image
            existing.cover = cover
            existing.cover_color = coverColor
            existing.type = type
            existing.airDate = airDate
            existing.airWeekday = airWeekday
            existing.coverImage = coverImage
            return 1
        }
    }
}
