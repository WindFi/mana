package me.sunzheng.mana.appfunction.data

import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionPermissionRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.wrappers.AirWrapper
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.home.bangumi.wrapper.BangumiDetailWrapper
import me.sunzheng.mana.home.mybangumi.wrapper.FavoriteWrapper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.UUID

class AppFunctionBangumiRepositoryTest {

    @Test
    fun searchBangumi_onlineSuccess_savesAndReturnsFromCacheFalse() = runBlocking {
        val fakeLocal = FakeLocalDataSource()
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(searchHandler = { Response.success(SearchResult(total = 1, data = emptyList())) }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val result = repo.searchBangumi(query = "Test", page = 1, count = 20, userName = "alice")
        assertFalse(result.fromCache)
        assertTrue(fakeLocal.searchSaved)
        assertEquals(1, result.data.total)
    }

    @Test
    fun searchBangumi_http401_throwsPermissionRequiredWithoutFallback() = runBlocking {
        val fakeLocal = FakeLocalDataSource(
            searchCache = BangumiSearchData(1, listOf(sampleRecord())),
        )
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(searchHandler = { errorResponse(401) }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching {
            repo.searchBangumi(query = "Test", page = 1, count = 20, userName = "alice")
        }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
        assertFalse(fakeLocal.searchCacheQueried)
    }

    @Test
    fun getBangumiDetail_http404_throwsElementNotFound() = runBlocking {
        val fakeLocal = FakeLocalDataSource()
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(detailHandler = { errorResponse(404) }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching {
            repo.getBangumiDetail(UUID.randomUUID(), "alice")
        }.exceptionOrNull()
        assertTrue(error is AppFunctionElementNotFoundException)
    }

    @Test
    fun searchBangumi_networkFailureWithCache_returnsFromCacheTrue() = runBlocking {
        val cachedRecord = sampleRecord()
        val fakeLocal = FakeLocalDataSource(
            searchCache = BangumiSearchData(total = 1, items = listOf(cachedRecord)),
        )
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(searchHandler = { throw IOException("timeout at private-host.invalid") }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val result = repo.searchBangumi(query = "Test", page = 1, count = 20, userName = "alice")
        assertTrue(result.fromCache)
        assertEquals(1, result.data.items.size)
        assertEquals(cachedRecord.entity.id, result.data.items.first().entity.id)
    }

    @Test
    fun searchBangumi_http500WithoutCache_queriesCacheOnceAndPreservesHttpReason() = runBlocking {
        val fakeLocal = FakeLocalDataSource()
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(searchHandler = { errorResponse(500) }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching {
            repo.searchBangumi(query = "Test", page = 1, count = 20, userName = "alice")
        }.exceptionOrNull()
        assertTrue(error is AppFunctionAppUnknownException)
        assertEquals(1, fakeLocal.searchCacheQueryCount)
        assertTrue(error?.message.orEmpty().contains("HTTP 500"))
        assertFalse(error?.message.orEmpty().contains("AppFunctionAppUnknownException"))
    }

    @Test
    fun getOnAirList_networkFailureWithoutCache_throwsAppUnknownWithoutLeakingHost() = runBlocking {
        val fakeLocal = FakeLocalDataSource()
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(onAirHandler = { throw IOException("failed to connect private-host.invalid") }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { repo.getOnAirList(type = 2, userName = "alice") }.exceptionOrNull()
        assertTrue(error is AppFunctionAppUnknownException)
        assertFalse(error!!.message.orEmpty().contains("private-host.invalid"))
    }

    @Test
    fun getMyFavorites_cancellationException_isRethrown() = runBlocking {
        val fakeLocal = FakeLocalDataSource(favoritesCache = listOf(sampleRecord()))
        val repo = DefaultAppFunctionBangumiRepository(
            apiProvider = { FakeApi(favoritesHandler = { throw CancellationException("cancelled") }) },
            localDataSource = fakeLocal,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val error = runCatching { repo.getMyFavorites(status = 3, userName = "alice") }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }

    private fun <T> errorResponse(code: Int): Response<T> =
        Response.error(code, "{}".toResponseBody("application/json".toMediaType()))

    private fun sampleRecord(): BangumiRecord = BangumiRecord(
        entity = BangumiEntity(id = UUID.randomUUID(), name = "Sample", nameCn = "示例", type = 2),
        favoriteStatus = 3,
        unwatchedCount = 1,
    )

    private class FakeApi(
        private val searchHandler: suspend () -> Response<SearchResult> = { error("unused") },
        private val onAirHandler: suspend () -> Response<AirWrapper> = { error("unused") },
        private val favoritesHandler: suspend () -> Response<FavoriteWrapper> = { error("unused") },
        private val detailHandler: suspend () -> Response<BangumiDetailWrapper> = { error("unused") },
    ) : ManaAppFunctionApi {
        override suspend fun searchBangumi(page: Int, count: Int, orderBy: String, name: String) = searchHandler()
        override suspend fun getOnAir(type: Int) = onAirHandler()
        override suspend fun getMyFavorites(status: Int) = favoritesHandler()
        override suspend fun getBangumiDetail(id: String) = detailHandler()
    }

    private class FakeLocalDataSource(
        private val searchCache: BangumiSearchData = BangumiSearchData(0, emptyList()),
        private val favoritesCache: List<BangumiRecord> = emptyList(),
    ) : AppFunctionLocalDataSource {
        var searchSaved = false
        var searchCacheQueryCount = 0
        val searchCacheQueried: Boolean
            get() = searchCacheQueryCount > 0

        override suspend fun saveAndMapSearchResult(result: SearchResult, userName: String): BangumiSearchData {
            searchSaved = true
            return BangumiSearchData(total = result.total, items = emptyList())
        }

        override suspend fun querySearchCache(query: String, page: Int, count: Int, userName: String): BangumiSearchData {
            searchCacheQueryCount++
            return searchCache
        }

        override suspend fun saveAndMapOnAir(wrapper: AirWrapper, type: Int, userName: String) = emptyList<BangumiRecord>()
        override suspend fun queryOnAirCache(type: Int, userName: String) = emptyList<BangumiRecord>()
        override suspend fun saveAndMapFavorites(wrapper: FavoriteWrapper, status: Int, userName: String) = emptyList<BangumiRecord>()
        override suspend fun queryFavoritesCache(status: Int, userName: String) = favoritesCache
        override suspend fun saveAndMapBangumiDetail(bangumiId: UUID, wrapper: BangumiDetailWrapper, userName: String): BangumiDetailData? = null
        override suspend fun queryBangumiDetailCache(bangumiId: UUID, userName: String): BangumiDetailData? = null
        override suspend fun findCachedBangumi(bangumiId: UUID): BangumiEntity? = null
        override suspend fun queryDownloadTasks(bangumiId: UUID?) = emptyList<DownloadTaskEntity>()
    }
}
