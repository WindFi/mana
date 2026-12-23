package me.sunzheng.mana.appfunction.domain

import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionNotSupportedException
import androidx.appfunctions.AppFunctionPermissionRequiredException
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.appfunction.data.AppFunctionBangumiRepository
import me.sunzheng.mana.appfunction.data.BangumiDetailData
import me.sunzheng.mana.appfunction.data.BangumiRecord
import me.sunzheng.mana.appfunction.data.BangumiSearchData
import me.sunzheng.mana.appfunction.data.CachedResult
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ManaAppFunctionHandlerTest {

    private val bangumiId = UUID.randomUUID()
    private val ep1Id = UUID.randomUUID()
    private val ep2Id = UUID.randomUUID()

    @Test
    fun getDownloadTasks_unauthenticated_isBlockedBySessionGate() = runBlocking {
        val handler = ManaAppFunctionHandler(
            sessionGate = failingGate(),
            repository = FakeRepository(),
            navigator = FakeNavigator(),
        )

        val error = runCatching { handler.getDownloadTasks() }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
    }

    @Test
    fun searchOnAirFavorites_returnNormalizedResults() = runBlocking {
        val repo = FakeRepository(
            records = listOf(
                BangumiRecord(
                    entity = BangumiEntity(id = bangumiId, name = "Alpha", nameCn = "阿尔法", type = 2),
                    favoriteStatus = 3,
                    unwatchedCount = 2,
                ),
            ),
        )
        val handler = ManaAppFunctionHandler(validGate(), repo, FakeNavigator())

        val search = handler.searchBangumi(query = "Alpha")
        assertEquals(1, search.page)
        assertEquals(20, search.count)
        assertEquals(1, search.items.size)

        val onAir = handler.getOnAirList(type = null)
        assertEquals(2, onAir.type)
        assertEquals(1, onAir.totalCount)

        val favorites = handler.getMyFavorites(status = null, limit = null)
        assertEquals(0, favorites.status)
        assertEquals(1, favorites.returnedCount)
    }

    @Test
    fun getBangumiDetail_ordersEpisodesAndComputesRecommendedResume() = runBlocking {
        val detail = sampleDetailData(downloadedEpId = ep1Id, ep2Aired = false)
        val handler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(detailResult = CachedResult(detail, fromCache = false)),
            navigator = FakeNavigator(),
        )

        val result = handler.getBangumiDetail(bangumiId.toString())
        assertEquals(listOf(1, 2), result.episodes.map { it.episodeNo })
        assertEquals(1, result.airedEpisodeCount)
        assertEquals(1, result.downloadedEpisodeCount)
        assertEquals(ep1Id.toString(), result.recommendedResumeEpisodeId)
        assertEquals(1, result.recommendedResumeEpisodeNo)
    }

    @Test
    fun openBangumiDetail_balBlocked_throwsPermissionRequired() = runBlocking {
        val cachedEntity = BangumiEntity(id = bangumiId, name = "Alpha", nameCn = "阿尔法", type = 2)
        val navigator = FakeNavigator(detailResult = ActivityLaunchResult.Blocked("timeout"))
        val handler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(cachedBangumi = cachedEntity),
            navigator = navigator,
        )

        val error = runCatching { handler.openBangumiDetail(bangumiId.toString()) }.exceptionOrNull()
        assertTrue(error is AppFunctionPermissionRequiredException)
        assertEquals(bangumiId, navigator.lastOpenedBangumiId)
    }

    @Test
    fun openBangumiDetail_success_returnsOpenedTrue() = runBlocking {
        val cachedEntity = BangumiEntity(id = bangumiId, name = "Alpha", nameCn = "阿尔法", type = 2)
        val handler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(cachedBangumi = cachedEntity),
            navigator = FakeNavigator(detailResult = ActivityLaunchResult.Launched),
        )

        val result = handler.openBangumiDetail(bangumiId.toString())
        assertTrue(result.opened)
        assertEquals("阿尔法", result.title)
    }

    @Test
    fun playBangumiEpisode_offlineCompletedAllowed_offlineMissingThrows() = runBlocking {
        val navigator = FakeNavigator()
        val offlineCompletedHandler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(detailResult = CachedResult(sampleDetailData(downloadedEpId = ep1Id, ep2Aired = false), fromCache = true)),
            navigator = navigator,
        )
        val played = offlineCompletedHandler.playBangumiEpisode(bangumiId.toString(), episodeNo = 1)
        assertTrue(played.launched)
        assertTrue(played.offlineLocalPlayback)
        assertEquals(ep1Id.toString(), played.episodeId)

        val offlineMissingHandler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(detailResult = CachedResult(sampleDetailData(downloadedEpId = null, ep2Aired = false), fromCache = true)),
            navigator = FakeNavigator(),
        )
        val error = runCatching { offlineMissingHandler.playBangumiEpisode(bangumiId.toString(), episodeNo = 1) }.exceptionOrNull()
        assertTrue(error is AppFunctionAppUnknownException)
    }

    @Test
    fun playBangumiEpisode_unairedThrowsNotSupported_balBlockedThrowsPermissionRequired() = runBlocking {
        val unairedHandler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(detailResult = CachedResult(sampleDetailData(downloadedEpId = null, ep2Aired = false), fromCache = false)),
            navigator = FakeNavigator(),
        )
        val unairedErr = runCatching { unairedHandler.playBangumiEpisode(bangumiId.toString(), episodeNo = 2) }.exceptionOrNull()
        assertTrue(unairedErr is AppFunctionNotSupportedException)

        val blockedHandler = ManaAppFunctionHandler(
            sessionGate = validGate(),
            repository = FakeRepository(detailResult = CachedResult(sampleDetailData(downloadedEpId = ep1Id, ep2Aired = false), fromCache = false)),
            navigator = FakeNavigator(playResult = ActivityLaunchResult.Blocked("BAL denied")),
        )
        val blockedErr = runCatching { blockedHandler.playBangumiEpisode(bangumiId.toString(), episodeNo = 1) }.exceptionOrNull()
        assertTrue(blockedErr is AppFunctionPermissionRequiredException)
        assertFalse(blockedErr!!.message.isNullOrBlank())
    }

    private fun validGate() = object : AppFunctionSessionGate {
        override suspend fun requireValidSession() = AppFunctionSession(
            host = "https://media.test/",
            origin = "http://media.test",
            userName = "alice",
        )
    }

    private fun failingGate() = object : AppFunctionSessionGate {
        override suspend fun requireValidSession(): AppFunctionSession {
            throw AppFunctionPolicies.permissionRequired("Not signed in")
        }
    }

    private fun sampleDetailData(downloadedEpId: UUID?, ep2Aired: Boolean): BangumiDetailData {
        val entity = BangumiEntity(id = bangumiId, name = "Alpha", nameCn = "阿尔法", type = 2, eps = 2)
        val ep1 = EpisodeAndWatchprogress(
            episodeEntity = EpisodeEntity(id = ep1Id, bangumiId = bangumiId, episodeNo = 1, name = "E1", status = 2L),
            watchProgress = WatchProgressEntity(
                id = UUID.randomUUID(),
                bangumiId = bangumiId,
                episodeId = ep1Id,
                percentage = 0.5f,
                lastWatchTime = 100f,
                isFinised = false,
            ),
        )
        val ep2 = EpisodeAndWatchprogress(
            episodeEntity = EpisodeEntity(id = ep2Id, bangumiId = bangumiId, episodeNo = 2, name = "E2", status = if (ep2Aired) 2L else 1L),
            watchProgress = null,
        )
        val downloads = downloadedEpId?.let { id ->
            mapOf(
                id to DownloadTaskEntity(
                    episodeId = id,
                    bangumiId = bangumiId,
                    episodeNo = 1,
                    status = DownloadStatus.COMPLETED.code,
                    downloadedBytes = 100L,
                    totalBytes = 100L,
                ),
            )
        } ?: emptyMap()
        return BangumiDetailData(
            entity = entity,
            favoriteStatus = 3,
            unwatchedCount = 1,
            episodes = listOf(ep2, ep1),
            downloadTasksByEpisodeId = downloads,
        )
    }

    private class FakeRepository(
        private val records: List<BangumiRecord> = emptyList(),
        private val cachedBangumi: BangumiEntity? = null,
        private val detailResult: CachedResult<BangumiDetailData>? = null,
    ) : AppFunctionBangumiRepository {
        override suspend fun searchBangumi(query: String, page: Int, count: Int, userName: String) =
            CachedResult(BangumiSearchData(total = records.size, items = records), fromCache = false)

        override suspend fun getOnAirList(type: Int, userName: String) =
            CachedResult(records, fromCache = false)

        override suspend fun getMyFavorites(status: Int, userName: String) =
            CachedResult(records, fromCache = false)

        override suspend fun getBangumiDetail(bangumiId: UUID, userName: String) =
            detailResult ?: error("detailResult not configured")

        override suspend fun findCachedBangumi(bangumiId: UUID) = cachedBangumi
        override suspend fun getDownloadTasks(bangumiId: UUID?) = emptyList<DownloadTaskEntity>()
    }

    private class FakeNavigator(
        private val detailResult: ActivityLaunchResult = ActivityLaunchResult.Launched,
        private val playResult: ActivityLaunchResult = ActivityLaunchResult.Launched,
    ) : AppFunctionNavigator {
        var lastOpenedBangumiId: UUID? = null

        override suspend fun openBangumiDetail(bangumiId: UUID): ActivityLaunchResult {
            lastOpenedBangumiId = bangumiId
            return detailResult
        }

        override suspend fun playEpisode(bangumiId: UUID, episodeId: UUID, position: Int): ActivityLaunchResult =
            playResult
    }
}
