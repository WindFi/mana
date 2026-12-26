package me.sunzheng.mana.ui.player

import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.EpisodeClickAutoPlayTracker
import me.sunzheng.mana.OnlineVideoFileAction
import me.sunzheng.mana.SwitchState
import me.sunzheng.mana.applyDescendingPlaylistOrder
import me.sunzheng.mana.consumeEpisodeClickSwitchState
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.createPlayerEpisode
import me.sunzheng.mana.onLocalProbeMissedWithoutDeferred
import me.sunzheng.mana.onVideoFilesFetchTerminated
import me.sunzheng.mana.resolveNextAutoPlayPosition
import me.sunzheng.mana.resolveOnlineVideoFileAction
import me.sunzheng.mana.resolvePlayStateDoubleTapOutcome
import me.sunzheng.mana.resolvePlaybackUriApplyAction
import me.sunzheng.mana.videoplayer.VideoRepository
import me.sunzheng.mana.videoplayer.compareEpisodeEntitiesAscending
import me.sunzheng.mana.videoplayer.mergeAndSortUnique
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * [PlayerViewModel] 的纯 JVM 用例（T5）：播放状态流转、200ms 进度节流、选集切换、
 * 面板 / 控制条状态与历史进度提示。
 *
 * ViewModel 只依赖 Compose 的 `@Immutable` 注解与 Kotlin 协程 Flow，不需要 Android 运行时；
 * 引擎命令通过 [RecordingActions] 断言。
 */
class PlayerViewModelTest {

    private class RecordingActions : PlayerActions {
        val playedEpisodes = mutableListOf<Int>()
        val selectedSources = mutableListOf<Int>()
        val selectedNodes = mutableListOf<Int>()
        val seeks = mutableListOf<Long>()
        var playPauseCount = 0
        var feedbackCount = 0

        override fun playEpisode(index: Int) {
            playedEpisodes += index
        }

        override fun selectSource(index: Int) {
            selectedSources += index
        }

        override fun selectNode(index: Int) {
            selectedNodes += index
        }

        override fun seekTo(positionMs: Long) {
            seeks += positionMs
        }

        override fun togglePlayPause() {
            playPauseCount++
        }

        override fun openFeedback() {
            feedbackCount++
        }
    }

    private val actions = RecordingActions()
    private val viewModel = PlayerViewModel().also { it.actions = actions }

    private fun episodes(count: Int) = (0 until count).map { index ->
        PlayerEpisode(
            index = index,
            mediaId = "episode-$index",
            title = "Episode $index",
            subtitle = "第 $index 话",
            thumbnailUrl = null,
            displayNumber = count - index,
        )
    }

    // ---------------------------- 初始状态 ----------------------------

    @Test
    fun `initial state is idle and controls visible`() {
        val state = viewModel.uiState.value
        assertEquals("", state.title)
        assertTrue(state.episodes.isEmpty())
        assertEquals(PlayerPanel.NONE, state.panel)
        assertTrue(state.controlsVisible)
        assertTrue(state.isBuffering)
        assertFalse(state.isPlaying)
    }

    // ---------------------------- 播放状态流转 ----------------------------

    @Test
    fun `playback state only updates when values change`() {
        viewModel.onPlaybackState(isPlaying = true, isBuffering = false)
        assertTrue(viewModel.uiState.value.isPlaying)
        assertFalse(viewModel.uiState.value.isBuffering)

        viewModel.onPlaybackState(isPlaying = true, isBuffering = false)
        assertTrue(viewModel.uiState.value.isPlaying)
    }

    @Test
    fun `progress is throttled to 200ms increments`() {
        viewModel.onPlaybackProgress(positionMs = 1_000L, durationMs = 60_000L)
        assertEquals(1_000L, viewModel.uiState.value.positionMs)

        // +100ms：丢弃，避免高频重组
        viewModel.onPlaybackProgress(positionMs = 1_100L, durationMs = 60_000L)
        assertEquals(1_000L, viewModel.uiState.value.positionMs)

        // 累计 ≥200ms：放行
        viewModel.onPlaybackProgress(positionMs = 1_250L, durationMs = 60_000L)
        assertEquals(1_250L, viewModel.uiState.value.positionMs)

        // 回退（seek / 切集）必须立刻反映
        viewModel.onPlaybackProgress(positionMs = 400L, durationMs = 60_000L)
        assertEquals(400L, viewModel.uiState.value.positionMs)
    }

    @Test
    fun `forced progress bypasses the throttle`() {
        viewModel.onPlaybackProgress(positionMs = 1_000L, durationMs = 60_000L)
        viewModel.onPlaybackProgress(positionMs = 1_050L, durationMs = 60_000L, force = true)
        assertEquals(1_050L, viewModel.uiState.value.positionMs)
    }

    @Test
    fun `duration change is not swallowed by position throttle`() {
        viewModel.onPlaybackProgress(positionMs = 1_000L, durationMs = 0L)
        viewModel.onPlaybackProgress(positionMs = 1_050L, durationMs = 60_000L)
        assertEquals(60_000L, viewModel.uiState.value.durationMs)
        assertEquals(1_050L, viewModel.uiState.value.positionMs)
    }

    // ---------------------------- 选集切换 ----------------------------

    @Test
    fun `episodes load and title follows current episode`() {
        val list = episodes(3)
        viewModel.onEpisodesLoaded(list, initialIndex = 1)

        val state = viewModel.uiState.value
        assertEquals(3, state.episodes.size)
        assertEquals(1, state.currentEpisodeIndex)
        assertEquals("Episode 1", state.title)
    }

    @Test
    fun `selecting an episode updates index and dispatches engine command`() {
        viewModel.onEpisodesLoaded(episodes(3), initialIndex = 0)

        viewModel.selectEpisode(2)

        assertEquals(2, viewModel.uiState.value.currentEpisodeIndex)
        assertEquals("Episode 2", viewModel.uiState.value.title)
        assertEquals(listOf(2), actions.playedEpisodes)
        assertEquals(PlayerPanel.NONE, viewModel.uiState.value.panel)
    }

    @Test
    fun `selecting an out of range episode is ignored`() {
        viewModel.onEpisodesLoaded(episodes(2), initialIndex = 0)
        viewModel.selectEpisode(5)
        assertTrue(actions.playedEpisodes.isEmpty())
    }

    @Test
    fun `selecting the already current episode is a no-op`() {
        viewModel.onEpisodesLoaded(episodes(3), initialIndex = 1)
        viewModel.openPanel(PlayerPanel.EPISODES)

        viewModel.selectEpisode(1)

        assertEquals(1, viewModel.uiState.value.currentEpisodeIndex)
        assertEquals(PlayerPanel.EPISODES, viewModel.uiState.value.panel)
        assertTrue(actions.playedEpisodes.isEmpty())
    }

    @Test
    fun `episode title formats episodeNo with resolved name and omits colon when empty`() {
        val list = listOf(
            PlayerEpisode(
                index = 0,
                mediaId = "ep-1",
                title = "恶魔",
                subtitle = "悪魔",
                thumbnailUrl = null,
                displayNumber = 3,
                episodeNo = 1,
            ),
            PlayerEpisode(
                index = 1,
                mediaId = "ep-2",
                title = "第 2 话",
                subtitle = "星屑",
                thumbnailUrl = null,
                displayNumber = 2,
                episodeNo = 2,
            ),
            PlayerEpisode(
                index = 2,
                mediaId = "ep-3",
                title = "  ",
                subtitle = null,
                thumbnailUrl = null,
                displayNumber = 1,
                episodeNo = 3,
            ),
        )
        viewModel.onEpisodesLoaded(list, initialIndex = 0)
        assertEquals("第1话:恶魔", viewModel.uiState.value.title)

        viewModel.onJaFirstChanged(true)
        assertEquals("第1话:悪魔", viewModel.uiState.value.title)

        // nameCn 仅重复「第 2 话」时回退到日文标题（MANA-36）
        viewModel.onJaFirstChanged(false)
        viewModel.selectEpisode(1)
        assertEquals("第2话:星屑", viewModel.uiState.value.title)
        assertEquals(listOf(1), actions.playedEpisodes)

        // 两侧都没有名称时只显示「第3话」，不留冒号
        viewModel.selectEpisode(2)
        assertEquals("第3话", viewModel.uiState.value.title)
        assertEquals(listOf(1, 2), actions.playedEpisodes)
    }

    @Test
    fun `japanese app language resolves japanese title in viewmodel even when jaFirst is false`() {
        val withNo = PlayerEpisode(
            index = 0,
            mediaId = "ep-1",
            title = "中文名",
            subtitle = "日本語名",
            thumbnailUrl = null,
            displayNumber = 1,
            episodeNo = 1,
        )
        val withoutNo = PlayerEpisode(
            index = 1,
            mediaId = "ep-2",
            title = "中文兜底",
            subtitle = "日本語フォールバック",
            thumbnailUrl = null,
            displayNumber = 2,
            episodeNo = null,
        )
        viewModel.onDisplayLanguageChanged(jaFirst = false, appLanguage = "zh")
        viewModel.onEpisodesLoaded(listOf(withNo, withoutNo), initialIndex = 0)
        assertEquals("第1话:中文名", viewModel.uiState.value.title)

        viewModel.onAppLanguageChanged("ja")
        assertEquals("ja", viewModel.uiState.value.appLanguage)
        assertEquals("第1话:日本語名", viewModel.uiState.value.title)

        viewModel.selectEpisode(1)
        assertEquals("日本語フォールバック", viewModel.uiState.value.title)

        viewModel.onAppLanguageChanged("zh")
        assertEquals("中文兜底", viewModel.uiState.value.title)
    }

    @Test
    fun `unclicked source refresh leaves playWhenReady unchanged in apply action`() {
        val tracker = EpisodeClickAutoPlayTracker()
        val ep1 = UUID.randomUUID()

        val onlineAction = resolveOnlineVideoFileAction(
            tracker = tracker,
            episodeId = ep1,
            localProbePending = false,
        )
        assertEquals(OnlineVideoFileAction.StartNow(null), onlineAction)
        assertNull(consumeEpisodeClickSwitchState(tracker, ep1))

        val sameUriNoSwitch = resolvePlaybackUriApplyAction(
            sameUri = true,
            isIdle = false,
            switchPositionMs = null,
            switchPlayWhenReady = null,
        )
        assertFalse(sameUriNoSwitch.shouldPrepare)
        assertNull(sameUriNoSwitch.seekPositionMs)
        assertNull(sameUriNoSwitch.targetPlayWhenReady)

        val newUriNoSwitch = resolvePlaybackUriApplyAction(
            sameUri = false,
            isIdle = false,
            switchPositionMs = null,
            switchPlayWhenReady = null,
        )
        assertTrue(newUriNoSwitch.shouldPrepare)
        assertNull(newUriNoSwitch.seekPositionMs)
        assertNull(newUriNoSwitch.targetPlayWhenReady)
    }

    @Test
    fun `clicked episode consumes playWhenReady once for local hit and ignores subsequent refresh`() {
        val tracker = EpisodeClickAutoPlayTracker()
        val ep2 = UUID.randomUUID()
        tracker.markUserEpisodeClick(ep2)

        // null episodeId 不能误消费目标集意图（CR-01-A）
        assertNull(consumeEpisodeClickSwitchState(tracker, null))

        val clickSwitch = consumeEpisodeClickSwitchState(tracker, ep2)
        assertEquals(SwitchState(positionMs = 0L, playWhenReady = true), clickSwitch)

        val applyAction = resolvePlaybackUriApplyAction(
            sameUri = false,
            isIdle = true,
            switchPositionMs = clickSwitch?.positionMs,
            switchPlayWhenReady = clickSwitch?.playWhenReady,
        )
        assertTrue(applyAction.shouldPrepare)
        assertEquals(0L, applyAction.seekPositionMs)
        assertEquals(true, applyAction.targetPlayWhenReady)

        // 同一集后续刷新不再消费点击意图，也不再改写 playWhenReady
        assertNull(consumeEpisodeClickSwitchState(tracker, ep2))
    }

    @Test
    fun `clicked episode consumes playWhenReady once for online start and ignores refresh`() {
        val tracker = EpisodeClickAutoPlayTracker()
        val ep1 = UUID.randomUUID()
        val ep2 = UUID.randomUUID()
        tracker.markUserEpisodeClick(ep2)

        // 非目标集不消费
        assertEquals(
            OnlineVideoFileAction.StartNow(null),
            resolveOnlineVideoFileAction(tracker, ep1, localProbePending = false),
        )

        val firstStart = resolveOnlineVideoFileAction(tracker, ep2, localProbePending = false)
        assertEquals(
            OnlineVideoFileAction.StartNow(SwitchState(positionMs = 0L, playWhenReady = true)),
            firstStart,
        )

        // 暂停后同集源刷新：switchState 为 null，apply 不写入 playWhenReady
        val refreshAction = resolveOnlineVideoFileAction(tracker, ep2, localProbePending = false)
        assertEquals(OnlineVideoFileAction.StartNow(null), refreshAction)
        val switchState = (refreshAction as OnlineVideoFileAction.StartNow).switchState
        val applyAfterRefresh = resolvePlaybackUriApplyAction(
            sameUri = true,
            isIdle = false,
            switchPositionMs = switchState?.positionMs,
            switchPlayWhenReady = switchState?.playWhenReady,
        )
        assertNull(applyAfterRefresh.targetPlayWhenReady)
    }

    @Test
    fun `pending local probe defers click consumption until local hit or deferred online start`() {
        // 分支 1：本地探测挂起期间 fetchVideoFiles 先返回，之后本地探测命中已下载文件（CR-01-A）
        val localHitTracker = EpisodeClickAutoPlayTracker()
        val epDownloaded = UUID.randomUUID()
        localHitTracker.markUserEpisodeClick(epDownloaded)

        val deferredAction = resolveOnlineVideoFileAction(
            tracker = localHitTracker,
            episodeId = epDownloaded,
            localProbePending = true,
        )
        assertEquals(OnlineVideoFileAction.DeferUntilLocalProbeFinishes, deferredAction)

        // 本地命中时仍能消费点击意图并以 playWhenReady = true 从 0 起播
        assertEquals(
            SwitchState(positionMs = 0L, playWhenReady = true),
            consumeEpisodeClickSwitchState(localHitTracker, epDownloaded),
        )

        // 分支 2：本地探测挂起后未命中，在 deferredOnlineStart lambda 内消费
        val localMissTracker = EpisodeClickAutoPlayTracker()
        val epOnline = UUID.randomUUID()
        localMissTracker.markUserEpisodeClick(epOnline)
        assertEquals(
            OnlineVideoFileAction.DeferUntilLocalProbeFinishes,
            resolveOnlineVideoFileAction(localMissTracker, epOnline, localProbePending = true),
        )
        assertEquals(
            SwitchState(positionMs = 0L, playWhenReady = true),
            consumeEpisodeClickSwitchState(localMissTracker, epOnline),
        )
        assertNull(consumeEpisodeClickSwitchState(localMissTracker, epOnline))
    }

    @Test
    fun `terminal source fetch failure clears click intent so retry does not auto resume`() {
        // 场景 1：非挂起态下取源失败 / 空列表，立即清掉点击标记（CR-01-B）
        val tracker = EpisodeClickAutoPlayTracker()
        val ep2 = UUID.randomUUID()
        tracker.markUserEpisodeClick(ep2)

        onVideoFilesFetchTerminated(
            tracker = tracker,
            episodeId = ep2,
            localProbePending = false,
            isLocalPlayback = false,
        )
        assertEquals(
            OnlineVideoFileAction.StartNow(null),
            resolveOnlineVideoFileAction(tracker, ep2, localProbePending = false),
        )

        // 场景 2：取源失败时本地探测仍在跑 -> 暂保留；随后本地探测未命中且无 deferred -> 清空标记
        val pendingTracker = EpisodeClickAutoPlayTracker()
        pendingTracker.markUserEpisodeClick(ep2)
        onVideoFilesFetchTerminated(
            tracker = pendingTracker,
            episodeId = ep2,
            localProbePending = true,
            isLocalPlayback = false,
        )
        onLocalProbeMissedWithoutDeferred(
            tracker = pendingTracker,
            episodeId = ep2,
            terminalFetchEpisodeId = ep2,
        )
        assertEquals(
            OnlineVideoFileAction.StartNow(null),
            resolveOnlineVideoFileAction(pendingTracker, ep2, localProbePending = false),
        )
    }

    @Test
    fun `apply action handles same uri idle prepare and explicit switch states`() {
        val idleClickAction = resolvePlaybackUriApplyAction(
            sameUri = true,
            isIdle = true,
            switchPositionMs = 0L,
            switchPlayWhenReady = true,
        )
        assertTrue(idleClickAction.shouldPrepare)
        assertNull(idleClickAction.seekPositionMs)
        assertEquals(true, idleClickAction.targetPlayWhenReady)

        val pausedSourceSwitchAction = resolvePlaybackUriApplyAction(
            sameUri = true,
            isIdle = false,
            switchPositionMs = 5_000L,
            switchPlayWhenReady = false,
        )
        assertFalse(pausedSourceSwitchAction.shouldPrepare)
        assertEquals(5_000L, pausedSourceSwitchAction.seekPositionMs)
        assertEquals(false, pausedSourceSwitchAction.targetPlayWhenReady)
    }

    // ---------------------------- 面板 / 控制条 ----------------------------

    @Test
    fun `opening a panel hides controls and closes back to controls`() {
        viewModel.openPanel(PlayerPanel.EPISODES)

        assertEquals(PlayerPanel.EPISODES, viewModel.uiState.value.panel)
        assertFalse(viewModel.uiState.value.controlsVisible)

        viewModel.closePanel()

        assertEquals(PlayerPanel.NONE, viewModel.uiState.value.panel)
        assertTrue(viewModel.uiState.value.controlsVisible)
    }

    @Test
    fun `back consumes the event only while a panel is open`() {
        viewModel.openPanel(PlayerPanel.SOURCES)
        assertTrue(viewModel.handleBack())
        assertEquals(PlayerPanel.NONE, viewModel.uiState.value.panel)

        assertFalse(viewModel.handleBack())
    }

    @Test
    fun `single tap toggles controls or closes the panel first`() {
        assertTrue(viewModel.uiState.value.controlsVisible)
        viewModel.toggleControls()
        assertFalse(viewModel.uiState.value.controlsVisible)
        viewModel.toggleControls()
        assertTrue(viewModel.uiState.value.controlsVisible)

        viewModel.openPanel(PlayerPanel.NODES)
        viewModel.toggleControls()
        assertEquals(PlayerPanel.NONE, viewModel.uiState.value.panel)
    }

    // ---------------------------- 片源 / 节点 ----------------------------

    @Test
    fun `source list only exposes the entry when more than one source exists`() {
        viewModel.onSourcesLoaded(
            listOf(PlayerSource(0, "a", "Source A"), PlayerSource(1, "b", "Source B"))
        )
        assertTrue(viewModel.uiState.value.canShowSource)
        assertEquals(2, viewModel.uiState.value.sources.size)

        viewModel.selectSource(1)
        assertEquals(listOf(1), actions.selectedSources)
    }

    @Test
    fun `single source hides the source entry`() {
        viewModel.onSourcesLoaded(listOf(PlayerSource(0, "a", "Source A")))
        assertFalse(viewModel.uiState.value.canShowSource)
    }

    @Test
    fun `node list surfaces label and dispatches selection`() {
        viewModel.onNodesLoaded(
            nodes = listOf(
                PlayerNode(index = 0, label = "Auto", enabled = true, current = true),
                PlayerNode(index = 1, label = "Backend", enabled = true, current = false),
            ),
            nodeLabel = "Backend",
        )

        assertTrue(viewModel.uiState.value.canShowNode)
        assertEquals("Backend", viewModel.uiState.value.nodeLabel)

        viewModel.selectNode(1)
        assertEquals(listOf(1), actions.selectedNodes)
    }

    @Test
    fun `disabled node is not selectable`() {
        viewModel.onNodesLoaded(
            nodes = listOf(
                PlayerNode(index = 0, label = "Offline", enabled = false, current = false),
            ),
            nodeLabel = null,
        )
        viewModel.selectNode(0)
        assertTrue(actions.selectedNodes.isEmpty())
    }

    // ---------------------------- 手势浮层 / 历史进度 ----------------------------

    @Test
    fun `gesture hints replace each other and can be cleared`() {
        viewModel.showBrightnessHint(42)
        assertEquals(PlayerGestureKind.BRIGHTNESS, viewModel.uiState.value.gestureHint?.kind)
        assertEquals(42, viewModel.uiState.value.gestureHint?.value)

        viewModel.showVolumeHint(60)
        assertEquals(PlayerGestureKind.VOLUME, viewModel.uiState.value.gestureHint?.kind)

        viewModel.showSeekHint(10_000L, 60_000L)
        assertNull(viewModel.uiState.value.gestureHint)
        assertEquals(10_000L, viewModel.uiState.value.seekHint?.positionMs)

        viewModel.clearTransientHints()
        assertNull(viewModel.uiState.value.gestureHint)
        assertNull(viewModel.uiState.value.seekHint)
    }

    @Test
    fun `watch progress prompt seeks and dismisses`() {
        viewModel.onPlaybackProgress(positionMs = 1_000L, durationMs = 60_000L)
        viewModel.showWatchProgressPrompt("seek to 00:30", seekPositionMs = 30_000L)

        assertEquals(30_000L, viewModel.uiState.value.watchProgressPrompt?.seekPositionMs)

        viewModel.acceptWatchProgressPrompt()

        assertNull(viewModel.uiState.value.watchProgressPrompt)
        assertEquals(listOf(30_000L), actions.seeks)
        assertEquals(30_000L, viewModel.uiState.value.positionMs)
    }

    @Test
    fun `dismissing the watch progress prompt does not seek`() {
        viewModel.showWatchProgressPrompt("seek to 00:30", seekPositionMs = 30_000L)
        viewModel.dismissWatchProgressPrompt()

        assertNull(viewModel.uiState.value.watchProgressPrompt)
        assertTrue(actions.seeks.isEmpty())
    }

    @Test
    fun `seek is clamped to the known duration`() {
        viewModel.onPlaybackProgress(positionMs = 0L, durationMs = 60_000L)
        viewModel.seekTo(90_000L)
        assertEquals(listOf(60_000L), actions.seeks)
    }

    // ---------------------------- 命令透传 ----------------------------

    @Test
    fun `video repository db read is pinned to the io dispatcher`() {
        // 架构 13.3 的防回退锁：`liveData {}` 默认主线程，这里必须固定为 IO。
        assertEquals(Dispatchers.IO, VideoRepository().loadFromDbDispatcher)
    }

    @Test
    fun `play pause and feedback are delegated to the engine`() {
        viewModel.togglePlayPause()
        viewModel.openFeedback()

        assertEquals(1, actions.playPauseCount)
        assertEquals(1, actions.feedbackCount)
    }

    // ---------------------------- 方案 B 倒序选集与集号映射 ----------------------------

    private fun episodeEntity(
        episodeNo: Int,
        nameCn: String? = "标题$episodeNo",
        name: String? = "JP$episodeNo",
    ): EpisodeEntity = EpisodeEntity(
        id = UUID.randomUUID(),
        episodeNo = episodeNo,
        name = name,
        nameCn = nameCn,
    )

    private fun projectThroughProductionOrderer(
        backingList: MutableList<EpisodeEntity?>,
        incoming: List<EpisodeEntity?>,
    ): List<PlayerEpisode> {
        mergeAndSortUnique(
            target = backingList,
            items = incoming,
            sameTo = { old, new -> old?.id == new?.id },
            compareTo = { old, new -> compareEpisodeEntitiesAscending(old, new) },
        )
        return applyDescendingPlaylistOrder(backingList) { index, total, entity ->
            createPlayerEpisode(
                index = index,
                total = total,
                mediaId = (entity?.id ?: UUID(0L, index.toLong())).toString(),
                title = entity?.nameCn,
                subtitle = entity?.name,
                thumbnailUrl = null,
                episodeNo = entity?.episodeNo,
            )
        }
    }

    @Test
    fun `descending playlist reverses ascending episodes and re-sorts idempotently on incremental loads`() {
        val ep1 = episodeEntity(1)
        val ep2 = episodeEntity(2)
        val ep3 = episodeEntity(3)
        val ep4 = episodeEntity(4)
        val backingList = mutableListOf<EpisodeEntity?>()

        // 首轮回调（本地缓存）：乱序子集 `[3, 1, 2]` → 倒序 `[3, 2, 1]`
        val firstProjected = projectThroughProductionOrderer(backingList, listOf(ep3, ep1, ep2))
        assertEquals(listOf(3, 2, 1), backingList.map { it?.episodeNo })
        assertEquals(listOf(3, 2, 1), firstProjected.map { it.displayNumber })
        assertEquals(listOf(ep3.id, ep2.id, ep1.id).map { it.toString() }, firstProjected.map { it.mediaId })

        // 次轮回调（接口增量新增第 4 话并含重复项）：重排升序后再反转 → `[4, 3, 2, 1]`
        val secondProjected = projectThroughProductionOrderer(backingList, listOf(ep2, ep4, ep1, ep3))
        assertEquals(listOf(4, 3, 2, 1), backingList.map { it?.episodeNo })
        assertEquals(listOf(4, 3, 2, 1), secondProjected.map { it.displayNumber })
        assertEquals(
            listOf(ep4.id, ep3.id, ep2.id, ep1.id).map { it.toString() },
            secondProjected.map { it.mediaId },
        )
    }

    @Test
    fun `displayNumber prefers real episodeNo for gapped and 13-based seasons and falls back when raw is null`() {
        // 缺集场景：`[1, 2, 4, 7]` → 倒序 `[7, 4, 2, 1]`
        val gappedBacking = mutableListOf<EpisodeEntity?>()
        val gappedProjected = projectThroughProductionOrderer(
            gappedBacking,
            listOf(episodeEntity(2), episodeEntity(7), episodeEntity(1), episodeEntity(4)),
        )
        assertEquals(listOf(7, 4, 2, 1), gappedProjected.map { it.displayNumber })
        assertEquals(listOf(7, 4, 2, 1), gappedProjected.map { it.episodeNo })

        // 跨季第 13 话起号场景：`[13, 14, 15, 16]` → 倒序 `[16, 15, 14, 13]`
        val splitCourBacking = mutableListOf<EpisodeEntity?>()
        val splitCourProjected = projectThroughProductionOrderer(
            splitCourBacking,
            listOf(episodeEntity(14), episodeEntity(13), episodeEntity(16), episodeEntity(15)),
        )
        assertEquals(listOf(16, 15, 14, 13), splitCourProjected.map { it.displayNumber })
        assertEquals(listOf(16, 15, 14, 13), splitCourProjected.map { it.episodeNo })

        // `rawEpisode` 缺失兜底：`episodeNo == null` 时回退 `total - index`
        val rawNullProjected = (0 until 4).map { idx ->
            createPlayerEpisode(
                index = idx,
                total = 4,
                mediaId = "missing-raw-$idx",
                title = "Ep",
                subtitle = null,
                thumbnailUrl = null,
                episodeNo = null,
            )
        }
        assertEquals(listOf(4, 3, 2, 1), rawNullProjected.map { it.displayNumber })
    }

    @Test
    fun `clicked row visible displayNumber matches backing episodeNo title and selected index`() {
        val entities = listOf(
            episodeEntity(1, nameCn = "初遇", name = "First"),
            episodeEntity(6, nameCn = "转折", name = "Turn"),
            episodeEntity(12, nameCn = "终章", name = "Final"),
            episodeEntity(13, nameCn = "番外", name = "Extra"),
        )
        val backingList = mutableListOf<EpisodeEntity?>()
        val projected = projectThroughProductionOrderer(backingList, entities)

        // 从第 1 话起播（位于末行 `index = 3`，可见数字 `displayNumber = 1`）
        viewModel.onEpisodesLoaded(projected, initialIndex = 3)
        assertEquals(3, viewModel.uiState.value.currentEpisodeIndex)
        assertEquals(1, viewModel.uiState.value.episodes[3].displayNumber)
        assertEquals("第1话:初遇", viewModel.uiState.value.title)

        // 依次点击首 / 中 / 末行（可见 `13 / 12 / 6 / 1`），校验索引、集号、标题、红框与实体一致
        val clicks = listOf(
            0 to (13 to "番外"),
            1 to (12 to "终章"),
            2 to (6 to "转折"),
            3 to (1 to "初遇"),
        )
        clicks.forEach { (index, expected) ->
            val (expectedNo, expectedName) = expected
            viewModel.openPanel(PlayerPanel.EPISODES)
            viewModel.selectEpisode(index)

            val ui = viewModel.uiState.value
            val backingAtIndex = backingList[index]!!
            assertEquals(index, ui.currentEpisodeIndex)
            assertEquals(expectedNo, ui.episodes[index].displayNumber)
            assertEquals(expectedNo, backingAtIndex.episodeNo)
            assertEquals(backingAtIndex.id.toString(), ui.episodes[index].mediaId)
            assertEquals("第${expectedNo}话:$expectedName", ui.title)
            assertEquals(index, actions.playedEpisodes.last())
            assertEquals(PlayerPanel.NONE, ui.panel)
        }

        // 再次点击当前正在播放的集（`index = 3`）必须保持无操作
        val playedCountBefore = actions.playedEpisodes.size
        viewModel.openPanel(PlayerPanel.EPISODES)
        viewModel.selectEpisode(3)
        assertEquals(playedCountBefore, actions.playedEpisodes.size)
        assertEquals(PlayerPanel.EPISODES, viewModel.uiState.value.panel)
    }

    @Test
    fun `auto play next moves chronologically forward in descending list and stops at latest or invalid bounds`() {
        // 4 集倒序列表：`[ep4(0), ep3(1), ep2(2), ep1(3)]`
        assertEquals(2, resolveNextAutoPlayPosition(currentPosition = 3, episodeCount = 4))
        assertEquals(1, resolveNextAutoPlayPosition(currentPosition = 2, episodeCount = 4))
        assertEquals(0, resolveNextAutoPlayPosition(currentPosition = 1, episodeCount = 4))
        // 最新集（`index = 0`）播完后停止，不得递减到 `-1`
        assertNull(resolveNextAutoPlayPosition(currentPosition = 0, episodeCount = 4))

        // 单集番剧：第 1 话同样在 `index = 0`，播完安全停止
        assertNull(resolveNextAutoPlayPosition(currentPosition = 0, episodeCount = 1))

        // 空列表或越界索引返回 `null`
        assertNull(resolveNextAutoPlayPosition(currentPosition = 0, episodeCount = 0))
        assertNull(resolveNextAutoPlayPosition(currentPosition = -1, episodeCount = 4))
        assertNull(resolveNextAutoPlayPosition(currentPosition = 4, episodeCount = 4))
    }

    // ---------------------------- Gap-1: double-tap feedback ----------------------------

    @Test
    fun `double tap feedback token increments monotonically and reflects resultPlaying`() {
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.showDoubleTapFeedback(resultPlaying = false)
        val first = checkNotNull(viewModel.uiState.value.doubleTapFeedback)
        assertEquals(1L, first.token)
        assertFalse(first.resultPlaying)

        viewModel.showDoubleTapFeedback(resultPlaying = true)
        val second = checkNotNull(viewModel.uiState.value.doubleTapFeedback)
        assertEquals(2L, second.token)
        assertTrue(second.resultPlaying)

        viewModel.showDoubleTapFeedback(resultPlaying = false)
        val third = checkNotNull(viewModel.uiState.value.doubleTapFeedback)
        assertEquals(3L, third.token)
        assertFalse(third.resultPlaying)
    }

    @Test
    fun `togglePlayPause button does not emit double tap feedback`() {
        viewModel.togglePlayPause()

        assertEquals(1, actions.playPauseCount)
        assertNull(viewModel.uiState.value.doubleTapFeedback)
    }

    @Test
    fun `consumeDoubleTapFeedback clears matching token and ignores stale token`() {
        viewModel.showDoubleTapFeedback(resultPlaying = false)
        val first = checkNotNull(viewModel.uiState.value.doubleTapFeedback)

        // Stale or mismatched token must not clear the current event
        viewModel.consumeDoubleTapFeedback(first.token + 99L)
        assertEquals(first, viewModel.uiState.value.doubleTapFeedback)

        viewModel.consumeDoubleTapFeedback(first.token)
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        // Re-consuming the cleared token is a safe no-op
        viewModel.consumeDoubleTapFeedback(first.token)
        assertNull(viewModel.uiState.value.doubleTapFeedback)
    }

    @Test
    fun `double tap feedback is dropped while gesture or seek hint is active`() {
        viewModel.showSeekHint(positionMs = 10_000L, durationMs = 60_000L)
        viewModel.showDoubleTapFeedback(resultPlaying = true)
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.clearTransientHints()
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.showBrightnessHint(40)
        viewModel.showDoubleTapFeedback(resultPlaying = false)
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.clearTransientHints()
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        // Next double-tap after hints clear emits normally
        viewModel.showDoubleTapFeedback(resultPlaying = true)
        assertEquals(true, viewModel.uiState.value.doubleTapFeedback?.resultPlaying)
    }

    @Test
    fun `showing gesture or seek hint clears pending double tap feedback`() {
        viewModel.showDoubleTapFeedback(resultPlaying = false)
        assertNotNull(viewModel.uiState.value.doubleTapFeedback)
        viewModel.showSeekHint(positionMs = 15_000L, durationMs = 60_000L)
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.clearTransientHints()
        viewModel.showDoubleTapFeedback(resultPlaying = true)
        assertNotNull(viewModel.uiState.value.doubleTapFeedback)
        viewModel.showBrightnessHint(55)
        assertNull(viewModel.uiState.value.doubleTapFeedback)

        viewModel.clearTransientHints()
        viewModel.showDoubleTapFeedback(resultPlaying = false)
        assertNotNull(viewModel.uiState.value.doubleTapFeedback)
        viewModel.showVolumeHint(10)
        assertNull(viewModel.uiState.value.doubleTapFeedback)
    }

    @Test
    fun `resolvePlayStateDoubleTapOutcome covers inactive ended and toggle branches`() {
        // Inactive / error sessions return null
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = false,
                isConnected = true,
                playbackState = Player.STATE_READY,
                itemCount = 1,
                hasError = false,
                playWhenReady = true,
                isPlaying = true,
            ),
        )
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = false,
                playbackState = Player.STATE_READY,
                itemCount = 1,
                hasError = false,
                playWhenReady = true,
                isPlaying = true,
            ),
        )
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_IDLE,
                itemCount = 1,
                hasError = false,
                playWhenReady = false,
                isPlaying = false,
            ),
        )
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_READY,
                itemCount = 0,
                hasError = false,
                playWhenReady = false,
                isPlaying = false,
            ),
        )
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_READY,
                itemCount = 1,
                hasError = true,
                playWhenReady = false,
                isPlaying = false,
            ),
        )

        // STATE_ENDED replays to true only if replay succeeded
        assertEquals(
            true,
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_ENDED,
                itemCount = 1,
                hasError = false,
                playWhenReady = true,
                isPlaying = false,
                replaySucceeded = true,
            ),
        )
        assertNull(
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_ENDED,
                itemCount = 1,
                hasError = false,
                playWhenReady = true,
                isPlaying = false,
                replaySucceeded = false,
            ),
        )

        // Normal toggle branches
        assertEquals(
            false,
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_READY,
                itemCount = 1,
                hasError = false,
                playWhenReady = true,
                isPlaying = false,
            ),
        )
        assertEquals(
            false,
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_BUFFERING,
                itemCount = 1,
                hasError = false,
                playWhenReady = false,
                isPlaying = true,
            ),
        )
        assertEquals(
            true,
            resolvePlayStateDoubleTapOutcome(
                hasController = true,
                isConnected = true,
                playbackState = Player.STATE_READY,
                itemCount = 1,
                hasError = false,
                playWhenReady = false,
                isPlaying = false,
            ),
        )
    }

    // ---------------------------- Req-7: episode panel positioning ----------------------------

    @Test
    fun `resolveEpisodePanelInitialScrollIndex returns valid index or zero`() {
        assertEquals(0, resolveEpisodePanelInitialScrollIndex(currentIndex = -1, episodeCount = 10))
        assertEquals(0, resolveEpisodePanelInitialScrollIndex(currentIndex = 0, episodeCount = 10))
        assertEquals(6, resolveEpisodePanelInitialScrollIndex(currentIndex = 6, episodeCount = 10))
        assertEquals(9, resolveEpisodePanelInitialScrollIndex(currentIndex = 9, episodeCount = 10))
        assertEquals(0, resolveEpisodePanelInitialScrollIndex(currentIndex = 10, episodeCount = 10))
        assertEquals(0, resolveEpisodePanelInitialScrollIndex(currentIndex = 0, episodeCount = 0))
    }

    @Test
    fun `resolveEpisodePanelDeferredScrollTarget enforces triple lock`() {
        // Only open + not yet positioned + not yet interacted + valid index returns target
        assertEquals(
            5,
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = true,
                hasInitialPositioned = false,
                hasUserInteracted = false,
                currentIndex = 5,
                episodeCount = 12,
            ),
        )

        // Panel closing/closed blocks scroll
        assertNull(
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = false,
                hasInitialPositioned = false,
                hasUserInteracted = false,
                currentIndex = 5,
                episodeCount = 12,
            ),
        )

        // Already positioned blocks scroll
        assertNull(
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = true,
                hasInitialPositioned = true,
                hasUserInteracted = false,
                currentIndex = 5,
                episodeCount = 12,
            ),
        )

        // User already interacted/scrolled blocks scroll
        assertNull(
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = true,
                hasInitialPositioned = false,
                hasUserInteracted = true,
                currentIndex = 5,
                episodeCount = 12,
            ),
        )

        // Out-of-bounds or empty list returns null
        assertNull(
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = true,
                hasInitialPositioned = false,
                hasUserInteracted = false,
                currentIndex = -1,
                episodeCount = 12,
            ),
        )
        assertNull(
            resolveEpisodePanelDeferredScrollTarget(
                isPanelOpen = true,
                hasInitialPositioned = false,
                hasUserInteracted = false,
                currentIndex = 0,
                episodeCount = 0,
            ),
        )
    }
}
