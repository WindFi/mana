package me.sunzheng.mana.home.bangumi

import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.main.BangumiRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * 详情页 ViewModel 纯 JVM 单测。
 *
 * 覆盖 DoD 要求的正常流 / 空结果 / 网络异常 / 调度器断言，并锁定 1:1 语义：
 * - 选集按集数倒序（基线 `sortedBy(episodeNo).reversed()`）；
 * - `watchProgress != null` ⇒ 看过态（百分比至少 1）；
 * - 观看时间最晚的一集为「当前集」；
 * - 未放送集（`status != 2`）不可播放 / 不可下载；
 * - 收藏失败回滚到原状态（TC-055）。
 */
class BangumiDetailsViewModelTest {

    // ------------------------------------------------------------ 构造工具

    private fun episode(
        no: Int,
        status: Long = 2L,
        name: String? = "ep-$no",
        nameCn: String? = "第${no}集",
    ) = EpisodeEntity(
        id = UUID.randomUUID(),
        status = status,
        episodeNo = no,
        name = name,
        nameCn = nameCn,
        airdate = "2026-01-0$no",
    )

    private fun watchProgress(
        episodeId: UUID,
        percentage: Float,
        lastWatchTime: Float,
    ) = WatchProgressEntity(
        id = UUID.randomUUID(),
        episodeId = episodeId,
        percentage = percentage,
        lastWatchTime = lastWatchTime,
    )

    private fun row(
        entity: EpisodeEntity,
        progress: WatchProgressEntity? = null,
    ) = EpisodeAndWatchprogress(episodeEntity = entity, watchProgress = progress)

    private fun downloadTask(
        episodeId: UUID,
        status: Int = DownloadStatus.DOWNLOADING.code,
        downloaded: Long = 0L,
        total: Long = 0L,
    ) = DownloadTaskEntity(
        episodeId = episodeId,
        bangumiId = UUID.randomUUID(),
        downloadedBytes = downloaded,
        totalBytes = total,
        status = status,
    )

    // ------------------------------------------------------------ 正常流 / 倒序 / 看过态

    @Test
    fun `episodes are sorted descending and flagged with watched and current state`() {
        val first = episode(no = 1)
        val second = episode(no = 2)
        val third = episode(no = 3)
        val rows = listOf(
            row(first, watchProgress(first.id, percentage = 0.5f, lastWatchTime = 10f)),
            row(second),
            row(third, watchProgress(third.id, percentage = 1f, lastWatchTime = 50f)),
        )

        val episodes = buildEpisodeUiList(rows, emptyMap())

        assertEquals(listOf(3, 2, 1), episodes.map { it.numberLabel.toInt() })
        // 观看时间最晚 = 当前集；「看过」只看 watchProgress 是否存在。
        assertEquals(third.id, episodes.first { it.isCurrent }.id)
        assertTrue(episodes.first { it.id == third.id }.watched)
        assertEquals(100, episodes.first { it.id == third.id }.watchedPercent)
        assertTrue(episodes.first { it.id == first.id }.watched)
        assertEquals(50, episodes.first { it.id == first.id }.watchedPercent)
        assertFalse(episodes.first { it.id == second.id }.watched)
        assertEquals(0, episodes.first { it.id == second.id }.watchedPercent)
    }

    @Test
    fun `watch progress below one percent still shows a visible bar`() {
        val entity = episode(no = 1)
        val rows = listOf(
            row(entity, watchProgress(entity.id, percentage = 0.001f, lastWatchTime = 1f)),
        )

        assertEquals(1, buildEpisodeUiList(rows, emptyMap()).single().watchedPercent)
    }

    @Test
    fun `unaired episodes are neither playable nor downloadable`() {
        val aired = episode(no = 1, status = 2L)
        val unaired = episode(no = 2, status = 0L)
        val tasks = mapOf(aired.id to downloadTask(aired.id))

        val episodes = buildEpisodeUiList(listOf(row(aired), row(unaired)), tasks)

        assertTrue(episodes.first { it.id == aired.id }.aired)
        assertFalse(episodes.first { it.id == unaired.id }.aired)
        assertEquals(DownloadStatus.DOWNLOADING, episodes.first { it.id == aired.id }.download?.status)
        assertNull(episodes.first { it.id == unaired.id }.download)
    }

    // ------------------------------------------------------------ 下载任务归约

    @Test
    fun `download tasks are merged by episode id and mapped to status enum`() {
        val first = episode(no = 1)
        val second = episode(no = 2)
        val previous = BangumiDetailsUiState(
            episodes = buildEpisodeUiList(listOf(row(first), row(second)), emptyMap()),
        )
        val tasks = mapOf(
            first.id to downloadTask(
                episodeId = first.id,
                status = DownloadStatus.COMPLETED.code,
                downloaded = 100L,
                total = 100L,
            ),
            second.id to downloadTask(
                episodeId = second.id,
                status = DownloadStatus.PAUSED.code,
                downloaded = 30L,
                total = 100L,
            ),
        )

        val updated = reduceDownloadTasks(previous, tasks)

        val firstUi = checkNotNull(updated.episodes.first { it.id == first.id }.download) {
            "第 1 集应归约出下载任务"
        }
        assertEquals(DownloadStatus.COMPLETED, firstUi.status)
        assertEquals(100L, firstUi.totalBytes)
        val secondUi = checkNotNull(updated.episodes.first { it.id == second.id }.download) {
            "第 2 集应归约出下载任务"
        }
        assertEquals(DownloadStatus.PAUSED, secondUi.status)
        assertEquals(30L, secondUi.downloadedBytes)
    }

    // ------------------------------------------------------------ 集列表资源归约

    @Test
    fun `loading resource keeps cached episodes and only shows spinner on empty list`() {
        val cached = BangumiDetailsUiState(
            episodes = buildEpisodeUiList(listOf(row(episode(no = 1))), emptyMap()),
        )

        val kept = reduceDetailsEpisodes(cached, Resource.loading(null), emptyMap())
        assertTrue(kept.episodes.isNotEmpty())
        assertFalse(kept.isLoading)

        val empty = reduceDetailsEpisodes(BangumiDetailsUiState(), Resource.loading(null), emptyMap())
        assertTrue(empty.isLoading)
    }

    @Test
    fun `success with empty result becomes empty state`() {
        val state = reduceDetailsEpisodes(
            previous = BangumiDetailsUiState(isLoading = true),
            resource = Resource.success(emptyList()),
            downloadTasks = emptyMap(),
        )

        assertTrue(state.episodes.isEmpty())
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
    }

    @Test
    fun `network error keeps cached episodes and records the message`() {
        val cached = BangumiDetailsUiState(
            episodes = buildEpisodeUiList(listOf(row(episode(no = 1))), emptyMap()),
        )

        val state = reduceDetailsEpisodes(
            previous = cached,
            resource = Resource.error("boom", null),
            downloadTasks = emptyMap(),
        )

        assertEquals(1, state.episodes.size)
        assertEquals("boom", state.errorMessage)
        assertFalse(state.isLoading)
        assertTrue(state.hasContent)
    }

    @Test
    fun `network error without cache surfaces an error state`() {
        val state = reduceDetailsEpisodes(
            previous = BangumiDetailsUiState(isLoading = true),
            resource = Resource.error("timeout", null),
            downloadTasks = emptyMap(),
        )

        assertFalse(state.hasContent)
        assertEquals("timeout", state.errorMessage)
        assertFalse(state.isLoading)
        assertFalse(state.isEmpty)
    }

    // ------------------------------------------------------------ 收藏归约

    @Test
    fun `favorite success keeps the requested status`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 1),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.success(3),
        )

        assertEquals(3, state.favoriteStatus)
        assertFalse(state.isFavoriteUpdating)
    }

    @Test
    fun `favorite error rolls back to the previous status`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 3, isFavoriteUpdating = true),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.error("offline", 1),
        )

        assertEquals(1, state.favoriteStatus)
        assertFalse(state.isFavoriteUpdating)
        assertEquals("offline", state.errorMessage)
    }

    @Test
    fun `missing bangumi record keeps the previous state`() {
        val previous = BangumiDetailsUiState(favoriteStatus = 2)

        assertEquals(previous, reduceBangumiAndFavorite(previous, null))
    }

    // ------------------------------------------------------------ 调度器

    @Test
    fun `bangumi repository db read is pinned to the io dispatcher`() {
        // 架构 13.3 的防回退锁：`liveData {}` 默认主线程，这里必须固定为 IO。
        assertEquals(Dispatchers.IO, BangumiRepository().loadFromDbDispatcher)
    }

    // ------------------------------------------------------------ 标题语义

    @Test
    fun `episode title follows the ja first preference and falls back when missing`() {
        val withBoth = EpisodeUi(
            id = UUID.randomUUID(),
            numberLabel = "1",
            name = null,
            nameCn = "中文名",
            airDate = "",
            aired = true,
            watched = false,
            watchedPercent = 0,
            isCurrent = false,
        )

        assertEquals("中文名", me.sunzheng.mana.ui.bangumi.episodeTitle(withBoth, jaFirst = true))
        assertEquals("中文名", me.sunzheng.mana.ui.bangumi.episodeTitle(withBoth, jaFirst = false))
    }
}
