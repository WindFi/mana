package me.sunzheng.mana.home.bangumi

import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.core.net.ApiEmptyResponse
import me.sunzheng.mana.core.net.ApiErrorResponse
import me.sunzheng.mana.core.net.ApiSuccessResponse
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.main.BangumiRepository
import me.sunzheng.mana.home.main.normalizeFavoriteUpdateResponse
import me.sunzheng.mana.ui.bangumi.episodeTitle
import me.sunzheng.mana.ui.bangumi.resolveSummaryBottomFadeAlpha
import me.sunzheng.mana.ui.bangumi.resolveSummaryChevronRotationDeg
import me.sunzheng.mana.ui.bangumi.resolveSummaryDisplayHeightPx
import me.sunzheng.mana.ui.bangumi.shouldShowSummaryCollapsedEllipsis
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

    // ------------------------------------------------------------ Favorite 2a-A (Gap-4)

    @Test
    fun `favorite loading keeps previous status while updating`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 1),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.loading(3),
        )

        assertEquals(1, state.favoriteStatus)
        assertTrue(state.isFavoriteUpdating)
        assertNull(state.errorMessage)
    }

    @Test
    fun `favorite success switches to server confirmed status`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 1, isFavoriteUpdating = true),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.success(2),
        )

        assertEquals(2, state.favoriteStatus)
        assertFalse(state.isFavoriteUpdating)
        assertNull(state.errorMessage)
    }

    @Test
    fun `favorite success falls back to requested status when data is null`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 1, isFavoriteUpdating = true),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.success(null),
        )

        assertEquals(3, state.favoriteStatus)
        assertFalse(state.isFavoriteUpdating)
    }

    @Test
    fun `favorite error retains previous status and records message`() {
        val state = reduceFavoriteState(
            previous = BangumiDetailsUiState(favoriteStatus = 1, isFavoriteUpdating = true),
            previousStatus = 1,
            requestedStatus = 3,
            resource = Resource.error("offline", 1),
        )

        assertEquals(1, state.favoriteStatus)
        assertFalse(state.isFavoriteUpdating)
        assertEquals("offline", state.errorMessage)
    }

    @Test
    fun `normalizeFavoriteUpdateResponse converts non zero business status to error`() {
        val okResponse = ApiSuccessResponse(body = Response(message = "ok", status = 0L))
        assertEquals(okResponse, normalizeFavoriteUpdateResponse(okResponse))

        val bizFailure = ApiSuccessResponse(body = Response(message = "unauthorized", status = 401L))
        val normalized = normalizeFavoriteUpdateResponse(bizFailure)
        assertTrue(normalized is ApiErrorResponse)
        assertEquals("unauthorized", (normalized as ApiErrorResponse).errorMessage)

        val blankMsgFailure = ApiSuccessResponse(body = Response(message = "  ", status = 500L))
        val normalizedBlank = normalizeFavoriteUpdateResponse(blankMsgFailure)
        assertTrue(normalizedBlank is ApiErrorResponse)
        assertTrue((normalizedBlank as ApiErrorResponse).errorMessage.contains("500"))

        val transportError = ApiErrorResponse<Response>("timeout")
        assertEquals(transportError, normalizeFavoriteUpdateResponse(transportError))

        val empty = ApiEmptyResponse<Response>()
        assertEquals(empty, normalizeFavoriteUpdateResponse(empty))
    }

    @Test
    fun `shouldAcceptFavoriteStatusUpdate guards re-entry and duplicate status`() {
        assertFalse(
            shouldAcceptFavoriteStatusUpdate(
                isFavoriteUpdating = true,
                previousStatus = 1,
                requestedStatus = 3,
            ),
        )
        assertFalse(
            shouldAcceptFavoriteStatusUpdate(
                isFavoriteUpdating = false,
                previousStatus = 2,
                requestedStatus = 2,
            ),
        )
        assertTrue(
            shouldAcceptFavoriteStatusUpdate(
                isFavoriteUpdating = false,
                previousStatus = 1,
                requestedStatus = 3,
            ),
        )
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

    private fun episodeUi(
        name: String? = null,
        nameCn: String? = null,
        numberLabel: String = "1",
    ) = EpisodeUi(
        id = UUID.randomUUID(),
        numberLabel = numberLabel,
        name = name,
        nameCn = nameCn,
        airDate = "",
        aired = true,
        watched = false,
        watchedPercent = 0,
        isCurrent = false,
    )

    @Test
    fun `japanese app language prefers japanese name regardless of the ja first switch`() {
        // WORKDOC ja_first 规则 1：应用 / 系统语言是日文 ⇒ name，与开关无关。
        assertTrue(prefersJapaneseName("ja", jaFirst = false))
        assertTrue(prefersJapaneseName("JA", jaFirst = false))
        assertTrue(prefersJapaneseName("ja", jaFirst = true))
    }

    @Test
    fun `non japanese app language falls back to the ja first switch`() {
        assertFalse(prefersJapaneseName("zh", jaFirst = false))
        assertFalse(prefersJapaneseName("en", jaFirst = false))
        assertTrue(prefersJapaneseName("en", jaFirst = true))
        assertFalse(prefersJapaneseName(null, jaFirst = false))
        assertTrue(prefersJapaneseName(null, jaFirst = true))
    }

    @Test
    fun `episode title picks the preferred side and falls back when missing`() {
        val withBoth = episodeUi(name = "日本語タイトル", nameCn = "中文名")

        assertEquals("日本語タイトル", episodeTitle(withBoth, preferJapanese = true))
        assertEquals("中文名", episodeTitle(withBoth, preferJapanese = false))
    }

    @Test
    fun `episode title falls back to the other locale when preferred side is blank`() {
        assertEquals(
            "中文名",
            episodeTitle(episodeUi(name = "", nameCn = "中文名"), preferJapanese = true),
        )
        assertEquals(
            "日本語タイトル",
            episodeTitle(episodeUi(name = "日本語タイトル", nameCn = null), preferJapanese = false),
        )
    }

    @Test
    fun `episode title rejects a name that only repeats the episode number label`() {
        // 服务端 Albireo 的 name_cn 常有「第 3 话」这类与集号重复的值：不能当名称展示，
        // 否则选集行看起来没有任何名称；应回退到另一侧（通常是 name 的标题）。
        val duplicated = episodeUi(name = "悪魔", nameCn = "第 3 话", numberLabel = "3")

        assertEquals(
            "悪魔",
            episodeTitle(duplicated, preferJapanese = false, numberLabelText = "第 3 话"),
        )
        assertEquals(
            "悪魔",
            episodeTitle(duplicated, preferJapanese = true, numberLabelText = "第 3 话"),
        )
    }

    @Test
    fun `episode title is empty when both sides are missing`() {
        assertEquals("", episodeTitle(episodeUi(), preferJapanese = true, numberLabelText = "第 1 话"))
        assertEquals("", episodeTitle(episodeUi(), preferJapanese = false, numberLabelText = "第 1 话"))
    }

    // ------------------------------------------------------------ 本地恢复触发去重防抖 (OQ-1A)

    @Test
    fun `local discovery debounces identical keys and triggers on key change or force`() {
        val bangumiId = UUID.randomUUID()
        val epA = UUID.randomUUID()
        val epB = UUID.randomUUID()
        val key1 = buildLocalDiscoveryKey(bangumiId, "content://tree/1", listOf(epA, epB))
        val key1Reordered = buildLocalDiscoveryKey(bangumiId, "content://tree/1", listOf(epB, epA))
        val keyOtherRoot = buildLocalDiscoveryKey(bangumiId, "content://tree/2", listOf(epA, epB))

        assertEquals(key1, key1Reordered)
        assertTrue(shouldTriggerLocalDiscovery(null, 0L, key1, nowMs = 1_000L, force = false))
        assertFalse(shouldTriggerLocalDiscovery(key1, 1_000L, key1, nowMs = 2_000L, force = false))
        assertTrue(shouldTriggerLocalDiscovery(key1, 1_000L, key1, nowMs = 3_000L, force = false))
        assertTrue(shouldTriggerLocalDiscovery(key1, 1_000L, key1, nowMs = 1_500L, force = true))
        assertTrue(shouldTriggerLocalDiscovery(key1, 1_000L, keyOtherRoot, nowMs = 1_100L, force = false))
    }

    // ------------------------------------------------------------ Gap-6 G6-3C pure helpers

    @Test
    fun `summary display height interpolates linearly when overflowing and stays collapsed otherwise`() {
        assertEquals(
            80,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 160,
                overflowAt4Lines = false,
                expandedFraction = 1f,
            ),
        )
        assertEquals(
            80,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 160,
                overflowAt4Lines = true,
                expandedFraction = 0f,
            ),
        )
        assertEquals(
            120,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 160,
                overflowAt4Lines = true,
                expandedFraction = 0.5f,
            ),
        )
        assertEquals(
            160,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 160,
                overflowAt4Lines = true,
                expandedFraction = 1f,
            ),
        )
        assertEquals(
            160,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 160,
                overflowAt4Lines = true,
                expandedFraction = 1.5f,
            ),
        )
        assertEquals(
            80,
            resolveSummaryDisplayHeightPx(
                collapsedHeightPx = 80,
                fullHeightPx = 40,
                overflowAt4Lines = true,
                expandedFraction = 1f,
            ),
        )
    }

    @Test
    fun `summary collapsed ellipsis shows only when settled and collapsed`() {
        assertFalse(
            shouldShowSummaryCollapsedEllipsis(
                overflowAt4Lines = false,
                expanded = false,
                expandedFraction = 0f,
            ),
        )
        assertTrue(
            shouldShowSummaryCollapsedEllipsis(
                overflowAt4Lines = true,
                expanded = false,
                expandedFraction = 0f,
            ),
        )
        assertFalse(
            shouldShowSummaryCollapsedEllipsis(
                overflowAt4Lines = true,
                expanded = false,
                expandedFraction = 0.2f,
            ),
        )
        assertFalse(
            shouldShowSummaryCollapsedEllipsis(
                overflowAt4Lines = true,
                expanded = true,
                expandedFraction = 0f,
            ),
        )
        assertFalse(
            shouldShowSummaryCollapsedEllipsis(
                overflowAt4Lines = true,
                expanded = true,
                expandedFraction = 1f,
            ),
        )
    }

    @Test
    fun `summary bottom fade alpha tracks expansion fraction and stays zero for short text`() {
        assertEquals(0f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = false, expandedFraction = 0f), 0.0001f)
        assertEquals(0.94f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = true, expandedFraction = 0f), 0.0001f)
        assertEquals(0.47f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = true, expandedFraction = 0.5f), 0.0001f)
        assertEquals(0f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = true, expandedFraction = 1f), 0.0001f)
        assertEquals(0f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = true, expandedFraction = 1.5f), 0.0001f)
        assertEquals(0.94f, resolveSummaryBottomFadeAlpha(overflowAt4Lines = true, expandedFraction = -0.2f), 0.0001f)
    }

    @Test
    fun `summary chevron rotation maps collapsed to 0 and expanded to 180`() {
        assertEquals(0f, resolveSummaryChevronRotationDeg(expanded = false), 0.0001f)
        assertEquals(180f, resolveSummaryChevronRotationDeg(expanded = true), 0.0001f)
    }
}
