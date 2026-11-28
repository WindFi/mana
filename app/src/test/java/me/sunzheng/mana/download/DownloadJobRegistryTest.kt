package me.sunzheng.mana.download

import kotlinx.coroutines.Job
import me.sunzheng.mana.download.engine.DownloadJobRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * CRer 复核阻塞项的回归用例: **同一集始终最多一个活动下载 Job**.
 *
 * 场景来源于管理页快速双击"继续": 两次点击都基于旧快照 `PAUSED`,
 * 修复前第二次会把任务改回 `PENDING` 并覆盖 `activeJobs[episodeId]`,
 * 旧 Job 失去跟踪后与新 Job 并发 append 同一个 `.part`.
 */
class DownloadJobRegistryTest {

    private val episodeId: UUID = UUID(0L, 1L)
    private val otherEpisodeId: UUID = UUID(0L, 2L)

    @Test
    fun `two consecutive starts for the same episode keep exactly one active job`() {
        val registry = DownloadJobRegistry()
        val first = Job()
        val second = Job()

        assertTrue("首次启动应被接受", registry.register(episodeId, first) != null)
        assertNull("同一集已有活动 Job 时第二次启动必须被拒绝", registry.register(episodeId, second))
        assertEquals(1, registry.activeCount)
        assertTrue(registry.isActive(episodeId))

        // 不同集互不影响, 仍可正常占位.
        assertTrue(registry.register(otherEpisodeId, Job()) != null)
        assertEquals(2, registry.activeCount)
    }

    @Test
    fun `a new start must wait for every retired job of the same episode`() {
        val registry = DownloadJobRegistry()
        val first = Job()
        registry.register(episodeId, first)

        // 暂停 / 缩容 / 删除: 摘出槽位并请求取消, 返回仍需等待退出的 Job.
        val retired = registry.retire(episodeId)
        assertEquals(listOf<Job>(first), retired)
        assertFalse(registry.isActive(episodeId))

        // 恢复 / 扩容 / 重下: 新 Job 启动前必须 join 旧 Job(等它关闭 `.part` 写句柄).
        val second = Job()
        val predecessors = registry.register(episodeId, second)
        assertEquals(listOf<Job>(first), predecessors)
        assertTrue(registry.isActive(episodeId))
    }

    @Test
    fun `retire chain keeps every still-living job so the next start waits for all of them`() {
        val registry = DownloadJobRegistry()
        val first = Job()
        registry.register(episodeId, first)

        // 第一次"暂停->恢复": second 等在 first 后面, 但尚未开始写盘.
        registry.retire(episodeId)
        val second = Job()
        registry.register(episodeId, second)

        // second 还卡在 join(first) 时又被暂停: first 与 second 都仍然存活.
        val retired = registry.retire(episodeId)
        assertEquals(setOf(first, second), retired.toSet())

        // 再次恢复: third 必须同时等待 first 和 second, 不能只等最后一个, 否则会与 first 重叠写盘.
        val third = Job()
        val predecessors = registry.register(episodeId, third)
        assertEquals(setOf(first, second), predecessors?.toSet())
        assertEquals(1, registry.activeCount)
    }

    @Test
    fun `a stale job finishing does not release the slot of the new job`() {
        val registry = DownloadJobRegistry()
        val first = Job()
        registry.register(episodeId, first)
        registry.retire(episodeId)

        val second = Job()
        registry.register(episodeId, second)

        // first 的迟到收尾: 只是从 live 集合里清掉自己, 绝不能回收 second 的槽位.
        assertFalse(registry.onFinished(episodeId, first))
        assertTrue(registry.isActive(episodeId))
        assertEquals(1, registry.activeCount)

        // second 正常结束才回收槽位.
        assertTrue(registry.onFinished(episodeId, second))
        assertFalse(registry.isActive(episodeId))
        assertEquals(0, registry.activeCount)
    }

    @Test
    fun `retire keeps live jobs after the active one is gone`() {
        val registry = DownloadJobRegistry()
        val first = Job()
        registry.register(episodeId, first)
        registry.retire(episodeId)

        // 没有活动 Job 时再次退位: 仍要返回未结束的旧 Job, 供删除路径等待后再清盘.
        assertEquals(listOf<Job>(first), registry.retire(episodeId))
        // 旧 Job 结束后登记表不再残留.
        assertFalse(registry.onFinished(episodeId, first))
        assertTrue(registry.retire(episodeId).isEmpty())
    }
}
