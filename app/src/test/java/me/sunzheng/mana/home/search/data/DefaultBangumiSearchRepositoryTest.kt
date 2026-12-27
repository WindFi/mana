package me.sunzheng.mana.home.search.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import me.sunzheng.mana.core.CoverImage
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.search.data.local.LikeLocalSearchIndex
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchMatchTier
import me.sunzheng.mana.home.search.domain.SearchPageOutcome
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import me.sunzheng.mana.home.search.domain.SearchSecondaryMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

class DefaultBangumiSearchRepositoryTest {

    @Test
    fun `searchPage merges local summary and advances remoteOffset strictly by rawCount`() = runBlocking {
        val existingId = UUID.randomUUID()
        val remoteOnlyId = UUID.randomUUID()
        val localSummaryId = UUID.randomUUID()

        val dao = InMemoryBangumiDao().apply {
            rows[existingId] = BangumiEntity(
                id = existingId,
                bgmId = 10,
                name = "Old Name",
                nameCn = "Frieren",
                eps = 28,
                status = 2,
                type = 2,
            )
            rows[localSummaryId] = BangumiEntity(
                id = localSummaryId,
                bgmId = 20,
                name = "Other Show",
                nameCn = "其他作品",
                summary = "Features Frieren cameo",
                type = 2,
            )
        }
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val localIndex = LikeLocalSearchIndex(dao, Dispatchers.Unconfined)
        val remote = FakeRemoteDataSource { _, _ ->
            SearchRemoteResult.Success(
                items = listOf(
                    SearchBangumiItem(
                        id = existingId,
                        bgmId = 10,
                        name = "Sousou no Frieren",
                        nameCn = "Frieren",
                        summary = "Updated summary",
                        coverUrl = "https://cdn.example.com/new.jpg",
                        type = SearchItemType.ANIME,
                    ),
                    SearchBangumiItem(
                        id = remoteOnlyId,
                        bgmId = 11,
                        name = "Frieren Extra",
                        nameCn = "芙莉莲外传",
                        type = SearchItemType.ANIME,
                    ),
                ),
                rawCount = 15,
                total = 30,
                usedLegacyFallback = true,
            )
        }

        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = remote,
            localSearchIndex = localIndex,
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
        )

        val outcome = repo.searchPage(SearchQueryParams("Frieren"), remoteOffset = 0)
        persistenceScope.coroutineContext.job.children.forEach { it.join() }

        assertTrue(outcome is SearchPageOutcome.Success)
        val success = outcome as SearchPageOutcome.Success
        assertEquals(15, success.nextRemoteOffset)
        assertTrue(success.hasMoreRemote)
        assertTrue(success.usedLegacyFallback)
        assertFalse(success.isOfflineFallback)
        assertEquals(listOf(existingId, remoteOnlyId), success.primaryItems.map { it.item.id })
        assertEquals(listOf(localSummaryId), success.localSummarySupplement.map { it.item.id })

        // Verify safe upsert preserved detail fields eps/status and never used REPLACE delete
        val updatedRow = dao.rows[existingId]!!
        assertEquals("Sousou no Frieren", updatedRow.name)
        assertEquals("Updated summary", updatedRow.summary)
        assertEquals("https://cdn.example.com/new.jpg", updatedRow.image)
        assertEquals(28, updatedRow.eps)
        assertEquals(2, updatedRow.status)
        assertEquals(0, dao.replaceInsertCalls)
        assertTrue(dao.upsertTransactionCalls >= 1)

        persistenceScope.cancel()
    }

    @Test
    fun `remote failure on first page falls back to ranked local results`() = runBlocking {
        val titleId = UUID.randomUUID()
        val summaryId = UUID.randomUUID()
        val dao = InMemoryBangumiDao().apply {
            rows[summaryId] = BangumiEntity(
                id = summaryId,
                name = "Other",
                nameCn = "其他",
                summary = "Contains mana keyword",
                airDate = "2026-01-01",
                type = 2,
            )
            rows[titleId] = BangumiEntity(
                id = titleId,
                name = "Mana",
                nameCn = "Mana",
                summary = "",
                airDate = "2022-01-01",
                type = 2,
            )
        }
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                SearchRemoteResult.Failure(SearchError.Network("offline"))
            },
            localSearchIndex = LikeLocalSearchIndex(dao, Dispatchers.Unconfined),
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
        )

        val outcome = repo.searchPage(SearchQueryParams("Mana"), remoteOffset = 0)

        assertTrue(outcome is SearchPageOutcome.Success)
        val success = outcome as SearchPageOutcome.Success
        assertTrue(success.isOfflineFallback)
        assertTrue(success.offlineError is SearchError.Network)
        assertFalse(success.hasMoreRemote)
        assertEquals(listOf(titleId, summaryId), success.primaryItems.map { it.item.id })
        assertEquals(SearchMatchTier.TITLE_EXACT, success.primaryItems[0].matchInfo.tier)
        assertEquals(SearchMatchTier.SUMMARY_ONLY, success.primaryItems[1].matchInfo.tier)

        persistenceScope.cancel()
    }

    @Test
    fun `remote failure with no local hits returns Error`() = runBlocking {
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dao = InMemoryBangumiDao()
        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                SearchRemoteResult.Failure(SearchError.Http(500, "Server Error"))
            },
            localSearchIndex = LikeLocalSearchIndex(dao, Dispatchers.Unconfined),
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
        )

        val outcome = repo.searchPage(SearchQueryParams("nonexistent"), remoteOffset = 0)

        assertTrue(outcome is SearchPageOutcome.Error)
        assertEquals(500, ((outcome as SearchPageOutcome.Error).error as SearchError.Http).code)
        persistenceScope.cancel()
    }

    @Test
    fun `LikeLocalSearchIndex escapes wildcards percent underscore and backslash`() = runBlocking {
        val dao = InMemoryBangumiDao()
        val index = LikeLocalSearchIndex(dao, Dispatchers.Unconfined)

        index.query(SearchQueryParams("100%_a\\b"), cap = 50)

        assertEquals("100\\%\\_a\\\\b", dao.lastSearchByLikeWord)
    }

    @Test
    fun `cancellation exception from remote is propagated`() = runBlocking {
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dao = InMemoryBangumiDao()
        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                throw CancellationException("cancelled")
            },
            localSearchIndex = LikeLocalSearchIndex(dao, Dispatchers.Unconfined),
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
        )

        try {
            repo.searchPage(SearchQueryParams("mana"), remoteOffset = 0)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
        persistenceScope.cancel()
    }

    @Test
    fun `suggestLocal and warmupLocalIndex delegate safely`() = runBlocking {
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dao = InMemoryBangumiDao().apply {
            val id = UUID.randomUUID()
            rows[id] = BangumiEntity(id = id, name = "Mana", nameCn = "魔力")
        }
        var warmedUp = false
        val index = object : LocalSearchIndex {
            val delegate = LikeLocalSearchIndex(dao, Dispatchers.Unconfined)
            override suspend fun query(params: SearchQueryParams, cap: Int) = delegate.query(params, cap)
            override suspend fun suggest(keyword: String, limit: Int) = delegate.suggest(keyword, limit)
            override suspend fun ensureWarmedUp() {
                warmedUp = true
            }
        }
        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                SearchRemoteResult.Success(emptyList(), 0, 0, false)
            },
            localSearchIndex = index,
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
        )

        repo.warmupLocalIndex()
        persistenceScope.coroutineContext.job.children.forEach { it.join() }
        assertTrue(warmedUp)

        assertTrue(repo.suggestLocal("   ").isEmpty())
        assertEquals(1, repo.suggestLocal("Mana", limit = 5).size)

        persistenceScope.cancel()
    }

    @Test
    fun `searchPage dispatches remote call and jaFirstProvider onto ioDispatcher`() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "search-io-test-thread")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val persistenceScope = CoroutineScope(SupervisorJob() + ioDispatcher)
        val dao = InMemoryBangumiDao()
        val callerThread = Thread.currentThread()
        var jaFirstThread: Thread? = null
        var remoteThread: Thread? = null

        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                remoteThread = Thread.currentThread()
                SearchRemoteResult.Success(emptyList(), 0, 0, false)
            },
            localSearchIndex = LikeLocalSearchIndex(dao, ioDispatcher),
            bangumiDao = dao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = {
                jaFirstThread = Thread.currentThread()
                false
            },
            ioDispatcher = ioDispatcher,
            defaultDispatcher = Dispatchers.Default,
            persistenceScope = persistenceScope,
        )

        try {
            repo.searchPage(SearchQueryParams("mana"), remoteOffset = 0)
            assertTrue(jaFirstThread?.name.orEmpty().startsWith("search-io-test-thread"))
            assertTrue(remoteThread?.name.orEmpty().startsWith("search-io-test-thread"))
            assertTrue(callerThread !== jaFirstThread)
            assertTrue(callerThread !== remoteThread)
        } finally {
            persistenceScope.cancel()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `warmup and async cache persist failures log sanitized errorKind without crashing`() = runBlocking {
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val warnLogs = mutableListOf<Pair<String, String>>()
        val failingDao = object : InMemoryBangumiDao() {
            override fun upsertSummaryFields(entities: List<BangumiEntity>) {
                throw IllegalStateException("https://secret.example.com/db-fail")
            }
        }
        val failingIndex = object : LocalSearchIndex {
            override suspend fun query(params: SearchQueryParams, cap: Int) = emptyList<SearchBangumiItem>()
            override suspend fun suggest(keyword: String, limit: Int) = emptyList<SearchBangumiItem>()
            override suspend fun ensureWarmedUp() {
                throw IllegalStateException("warmup boom")
            }
        }
        val repo = DefaultBangumiSearchRepository(
            remoteDataSource = FakeRemoteDataSource { _, _ ->
                SearchRemoteResult.Success(
                    items = listOf(SearchBangumiItem(id = UUID.randomUUID(), name = "Mana")),
                    rawCount = 1,
                    total = 1,
                    usedLegacyFallback = false,
                )
            },
            localSearchIndex = failingIndex,
            bangumiDao = failingDao,
            matcher = SearchSecondaryMatcher(),
            jaFirstProvider = { false },
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
            persistenceScope = persistenceScope,
            warnLogSink = { tag, msg -> warnLogs.add(tag to msg) },
        )

        repo.warmupLocalIndex()
        val outcome = repo.searchPage(SearchQueryParams("Mana"), remoteOffset = 0)
        persistenceScope.coroutineContext.job.children.forEach { it.join() }

        assertTrue(outcome is SearchPageOutcome.Success)
        assertTrue(warnLogs.any { (tag, msg) ->
            tag == DefaultBangumiSearchRepository.LOG_TAG &&
                msg.contains("event=search_index_warmup_failed") &&
                msg.contains("errorKind=IllegalStateException")
        })
        assertTrue(warnLogs.any { (tag, msg) ->
            tag == DefaultBangumiSearchRepository.LOG_TAG &&
                msg.contains("event=search_cache_persist_failed") &&
                msg.contains("errorKind=IllegalStateException") &&
                !msg.contains("secret.example.com")
        })
        persistenceScope.cancel()
    }

    private class FakeRemoteDataSource(
        private val block: suspend (SearchQueryParams, Int) -> SearchRemoteResult,
    ) : SearchRemoteDataSource {
        override suspend fun search(params: SearchQueryParams, offset: Int): SearchRemoteResult =
            block(params, offset)
    }

    private open class InMemoryBangumiDao : BangumiDao {
        val rows = LinkedHashMap<UUID, BangumiEntity>()
        var lastSearchByLikeWord: String? = null
        var replaceInsertCalls = 0
        var upsertTransactionCalls = 0

        override fun query(word: String, maxLimit: Int, offset: Int): List<BangumiEntity> =
            rows.values.take(maxLimit)

        override fun searchByLike(escapedWord: String, limit: Int): List<BangumiEntity> {
            lastSearchByLikeWord = escapedWord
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
            replaceInsertCalls++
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

        override fun upsertSummaryFields(entities: List<BangumiEntity>) {
            upsertTransactionCalls++
            super.upsertSummaryFields(entities)
        }
    }
}
