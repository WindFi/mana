package me.sunzheng.mana.appfunction.domain

import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionNotSupportedException
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AppFunctionPoliciesTest {

    @Test
    fun normalizeSearchParams_nullOptionalValues_useSafeDefaults() {
        val params = AppFunctionPolicies.normalizeSearchParams("  Frieren  ", null, null)
        assertEquals("Frieren", params.query)
        assertEquals(1, params.page)
        assertEquals(20, params.count)
    }

    @Test(expected = AppFunctionInvalidArgumentException::class)
    fun normalizeSearchParams_blankQuery_throws() {
        AppFunctionPolicies.normalizeSearchParams("   ", 1, 20)
    }

    @Test(expected = AppFunctionInvalidArgumentException::class)
    fun normalizeSearchParams_zeroPage_throws() {
        AppFunctionPolicies.normalizeSearchParams("abc", 0, 20)
    }

    @Test(expected = AppFunctionInvalidArgumentException::class)
    fun normalizeSearchParams_countOutOfRange_throws() {
        AppFunctionPolicies.normalizeSearchParams("abc", 1, 51)
    }

    @Test
    fun normalizeOnAirType_defaultsToAnimeAndRejectsInvalid() {
        assertEquals(2, AppFunctionPolicies.normalizeOnAirType(null))
        assertEquals(6, AppFunctionPolicies.normalizeOnAirType(6))
        val err = runCatching { AppFunctionPolicies.normalizeOnAirType(0) }.exceptionOrNull()
        assertTrue(err is AppFunctionInvalidArgumentException)
    }

    @Test
    fun normalizeFavoriteParams_defaultsAndBounds() {
        val defaults = AppFunctionPolicies.normalizeFavoriteParams(null, null)
        assertEquals(0, defaults.status)
        assertEquals(50, defaults.limit)
        assertTrue(runCatching { AppFunctionPolicies.normalizeFavoriteParams(6, 10) }.exceptionOrNull() is AppFunctionInvalidArgumentException)
        assertTrue(runCatching { AppFunctionPolicies.normalizeFavoriteParams(3, 101) }.exceptionOrNull() is AppFunctionInvalidArgumentException)
    }

    @Test
    fun normalizeDownloadFilter_defaultsAndCaseInsensitiveValidation() {
        val defaults = AppFunctionPolicies.normalizeDownloadFilter(null, null)
        assertEquals("ALL", defaults.statusFilter)
        assertNull(defaults.bangumiId)

        val id = UUID.randomUUID()
        val parsed = AppFunctionPolicies.normalizeDownloadFilter(" completed ", id.toString())
        assertEquals("COMPLETED", parsed.statusFilter)
        assertEquals(id, parsed.bangumiId)

        assertTrue(runCatching { AppFunctionPolicies.normalizeDownloadFilter("DELETED", null) }.exceptionOrNull() is AppFunctionInvalidArgumentException)
        assertTrue(runCatching { AppFunctionPolicies.normalizeDownloadFilter("ALL", "bad-uuid") }.exceptionOrNull() is AppFunctionInvalidArgumentException)
    }

    @Test
    fun pickRecommendedResumeEpisode_coversAllStates() {
        val ep1 = candidate(1, aired = true, watched = true, isFinished = true, lastWatchTime = 100f)
        val ep2 = candidate(2, aired = true, watched = true, isFinished = false, lastWatchTime = 200f)
        val ep3 = candidate(3, aired = true, watched = false, isFinished = false, lastWatchTime = 0f)
        val ep4 = candidate(4, aired = false, watched = false, isFinished = false, lastWatchTime = 0f)

        // Resume unfinished latest watched episode.
        assertEquals(ep2.episodeId, AppFunctionPolicies.pickRecommendedResumeEpisode(listOf(ep1, ep2, ep3, ep4))?.episodeId)

        // Advance to next aired episode when latest watched is finished.
        val ep2Finished = ep2.copy(isFinished = true)
        assertEquals(ep3.episodeId, AppFunctionPolicies.pickRecommendedResumeEpisode(listOf(ep1, ep2Finished, ep3, ep4))?.episodeId)

        // Fall back to latest watched episode if already finished latest aired episode.
        val ep3Finished = ep3.copy(watched = true, isFinished = true, lastWatchTime = 300f)
        assertEquals(ep3Finished.episodeId, AppFunctionPolicies.pickRecommendedResumeEpisode(listOf(ep1, ep2Finished, ep3Finished, ep4))?.episodeId)

        // No watch history -> pick first aired episode.
        assertEquals(1, AppFunctionPolicies.pickRecommendedResumeEpisode(listOf(ep3.copy(watched = false), ep1.copy(watched = false, isFinished = false)))?.episodeNo)

        // No aired episode -> null.
        assertNull(AppFunctionPolicies.pickRecommendedResumeEpisode(listOf(ep4)))
    }

    @Test
    fun resolveEpisodeToPlay_handlesUnairedAndMissingAndAutoResume() {
        val ep1 = candidate(1, aired = true, watched = false, isFinished = false, lastWatchTime = 0f)
        val ep2 = candidate(2, aired = false, watched = false, isFinished = false, lastWatchTime = 0f)

        assertEquals(ep1.episodeId, AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), null, null, null).episodeId)
        assertEquals(ep1.episodeId, AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), ep1.episodeId, null, null).episodeId)
        assertTrue(runCatching { AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), ep2.episodeId, null, null) }.exceptionOrNull() is AppFunctionNotSupportedException)
        assertTrue(runCatching { AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), null, 2, null) }.exceptionOrNull() is AppFunctionNotSupportedException)
        assertTrue(runCatching { AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), null, 9, null) }.exceptionOrNull() is AppFunctionElementNotFoundException)
        assertTrue(runCatching { AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep1, ep2), null, 0, null) }.exceptionOrNull() is AppFunctionInvalidArgumentException)
        assertTrue(runCatching { AppFunctionPolicies.resolveEpisodeToPlay(listOf(ep2), null, null, true) }.exceptionOrNull() is AppFunctionElementNotFoundException)
    }

    @Test
    fun calculatePercent_avoidsZeroDivisionAndOverflow() {
        assertEquals(0, AppFunctionPolicies.calculatePercent(50L, 0L))
        assertEquals(0, AppFunctionPolicies.calculatePercent(0L, 100L))
        assertEquals(50, AppFunctionPolicies.calculatePercent(50L, 100L))
        assertEquals(100, AppFunctionPolicies.calculatePercent(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(100, AppFunctionPolicies.calculateWatchedPercent(0.8f, isFinished = true))
        assertEquals(42, AppFunctionPolicies.calculateWatchedPercent(0.42f, isFinished = false))
    }

    @Test
    fun privacySafeMappers_neverIncludeUrlsPathsOrHost() {
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val sensitiveHost = "https://private-host.invalid"
        val sensitiveLocalPath = "/data/user/0/me.sunzheng.mana/files/video.mp4"
        val sensitiveSafUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"

        val entity = BangumiEntity(
            id = bangumiId,
            name = "Sample Anime",
            nameCn = "示例动画",
            summary = "Summary text",
            image = "$sensitiveHost/cover.jpg",
            cover = "$sensitiveHost/cover_big.jpg",
            type = 2,
            airDate = "2026-10-01",
            airWeekday = 5L,
            eps = 12,
        )
        val summary = AppFunctionPolicies.toBangumiSummary(entity, favoriteStatus = 3, unwatchedCount = 4)
        assertFalse(summary.toString().contains("private-host.invalid"))
        assertFalse(summary.toString().contains("cover.jpg"))

        val episodeRow = EpisodeAndWatchprogress(
            episodeEntity = EpisodeEntity(
                id = episodeId,
                status = 2L,
                episodeNo = 1,
                name = "Ep 1",
                nameCn = "第1集",
                bangumiId = bangumiId,
                thumbnail = "$sensitiveHost/thumb.jpg",
            ),
            watchProgress = WatchProgressEntity(
                id = UUID.randomUUID(),
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 120f,
                percentage = 0.25f,
                isFinised = false,
            ),
        )
        val task = DownloadTaskEntity(
            episodeId = episodeId,
            bangumiId = bangumiId,
            bangumiName = "Sample Anime",
            bangumiNameCn = "示例动画",
            episodeNo = 1,
            episodeName = "Ep 1",
            episodeNameCn = "第1集",
            coverUrl = "$sensitiveHost/cover.jpg",
            sourceUrl = "$sensitiveHost/stream.mp4",
            localFilePath = sensitiveLocalPath,
            tempFilePath = "$sensitiveLocalPath.part",
            storageRootUri = sensitiveSafUri,
            downloadedBytes = 50L,
            totalBytes = 100L,
            status = DownloadStatus.DOWNLOADING.code,
            updatedAt = 123456L,
        )

        val epSummary = AppFunctionPolicies.toEpisodeSummary(episodeRow, task)
        val taskSummary = AppFunctionPolicies.toDownloadTaskSummary(task)
        assertEquals(25, epSummary.watchedPercent)
        assertEquals(50, epSummary.downloadProgressPercent)
        assertEquals("DOWNLOADING", taskSummary.status)
        assertEquals(50, taskSummary.progressPercent)

        val serialized = epSummary.toString() + taskSummary.toString()
        assertFalse(serialized.contains("private-host.invalid"))
        assertFalse(serialized.contains(sensitiveLocalPath))
        assertFalse(serialized.contains("content://"))
        assertFalse(serialized.contains("stream.mp4"))
    }

    private fun candidate(
        no: Int,
        aired: Boolean,
        watched: Boolean,
        isFinished: Boolean,
        lastWatchTime: Float,
    ) = AppFunctionPolicies.EpisodeResumeCandidate(
        episodeId = UUID.randomUUID().toString(),
        episodeNo = no,
        aired = aired,
        watched = watched,
        isFinished = isFinished,
        lastWatchTime = lastWatchTime,
    )
}
