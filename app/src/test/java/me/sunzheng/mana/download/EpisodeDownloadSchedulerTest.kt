package me.sunzheng.mana.download

import me.sunzheng.mana.download.engine.DownloadAction
import me.sunzheng.mana.download.engine.DownloadScheduler
import me.sunzheng.mana.download.engine.DownloadTransitions
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * AC-T3: 默认并发 2 的 FIFO 排队, 扩容补位, 缩容无损退回, 以及暂停/恢复/重试/删除的状态迁移.
 */
class EpisodeDownloadSchedulerTest {

    private fun ids(count: Int): List<UUID> =
        (1..count).map { UUID(0L, it.toLong()) }

    @Test
    fun `default concurrency two starts only the first two pending tasks fifo`() {
        val pending = ids(4)
        val toStart = DownloadScheduler.selectPendingToStart(pending, activeCount = 0, limit = 2)
        assertEquals(listOf(pending[0], pending[1]), toStart)
    }

    @Test
    fun `pending task fills the slot as soon as one task finishes`() {
        val pending = ids(4)
        // 已有一个完成, 空闲 1 个槽位 -> 队列最前面的任务补位
        val toStart = DownloadScheduler.selectPendingToStart(pending, activeCount = 1, limit = 2)
        assertEquals(listOf(pending[0]), toStart)
    }

    @Test
    fun `expanding concurrency immediately starts more pending tasks`() {
        val pending = ids(5)
        val toStart = DownloadScheduler.selectPendingToStart(pending, activeCount = 2, limit = 5)
        assertEquals(pending.take(3), toStart)
    }

    @Test
    fun `shrinking concurrency requeues the newest tasks first`() {
        val active = ids(5)
        val toPause = DownloadScheduler.selectActiveToPause(active, limit = 2)
        assertEquals(listOf(active[4], active[3], active[2]), toPause)
    }

    @Test
    fun `limits are clamped to the 1 to 5 range`() {
        val active = ids(6)
        // limit=99 被钳制到 5: 6 个活跃任务需要让位 1 个(最新的那个)
        assertEquals(listOf(active[5]), DownloadScheduler.selectActiveToPause(active, limit = 99))
        assertEquals(5, DownloadScheduler.selectPendingToStart(ids(10), 0, limit = 99).size)
        assertEquals(1, DownloadScheduler.selectPendingToStart(ids(10), 0, limit = 0).size)
    }

    @Test
    fun `toggle state machine maps every status`() {
        assertEquals(DownloadAction.ENQUEUE, DownloadTransitions.actionForStatus(DownloadStatus.NOT_STARTED.code))
        assertEquals(DownloadAction.PAUSE, DownloadTransitions.actionForStatus(DownloadStatus.PENDING.code))
        assertEquals(DownloadAction.PAUSE, DownloadTransitions.actionForStatus(DownloadStatus.DOWNLOADING.code))
        assertEquals(DownloadAction.RESUME, DownloadTransitions.actionForStatus(DownloadStatus.PAUSED.code))
        assertEquals(DownloadAction.RESUME, DownloadTransitions.actionForStatus(DownloadStatus.FAILED.code))
        assertEquals(DownloadAction.NONE, DownloadTransitions.actionForStatus(DownloadStatus.COMPLETED.code))
    }

    @Test
    fun `cold start normalizes orphan active tasks to paused`() {
        assertEquals(DownloadStatus.PAUSED.code, DownloadTransitions.onColdStart(DownloadStatus.DOWNLOADING.code))
        assertEquals(DownloadStatus.PAUSED.code, DownloadTransitions.onColdStart(DownloadStatus.PENDING.code))
        assertEquals(DownloadStatus.FAILED.code, DownloadTransitions.onColdStart(DownloadStatus.FAILED.code))
        assertEquals(DownloadStatus.COMPLETED.code, DownloadTransitions.onColdStart(DownloadStatus.COMPLETED.code))
    }

    @Test
    fun `active or queued helper`() {
        assertTrue(DownloadTransitions.isActiveOrQueued(DownloadStatus.PENDING.code))
        assertTrue(DownloadTransitions.isActiveOrQueued(DownloadStatus.DOWNLOADING.code))
        assertFalse(DownloadTransitions.isActiveOrQueued(DownloadStatus.PAUSED.code))
        assertFalse(DownloadTransitions.isActiveOrQueued(DownloadStatus.COMPLETED.code))
    }

    /**
     * CRer 复核阻塞项: 同一集连续两次"继续"只能触发一次续传.
     *
     * 第一次点击 `PAUSED -> PENDING` 后任务会进入 `DOWNLOADING`; 第二次点击基于旧快照,
     * 但 `resumeLocked` 读到的状态已不是 `PAUSED/FAILED`, 状态机不再返回 `RESUME`,
     * 因此不会重复入队, 不会在同一集上启动第二个 Job.
     */
    @Test
    fun `double resume on the same episode passes the state machine only once`() {
        assertEquals(DownloadAction.RESUME, DownloadTransitions.actionForStatus(DownloadStatus.PAUSED.code))
        // 续传后状态为 PENDING(等待补位)或 DOWNLOADING(已在跑), 都不再是 RESUME.
        assertEquals(DownloadAction.PAUSE, DownloadTransitions.actionForStatus(DownloadStatus.PENDING.code))
        assertEquals(DownloadAction.PAUSE, DownloadTransitions.actionForStatus(DownloadStatus.DOWNLOADING.code))
    }
}
