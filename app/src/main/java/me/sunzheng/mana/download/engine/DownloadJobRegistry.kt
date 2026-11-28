package me.sunzheng.mana.download.engine

import kotlinx.coroutines.Job
import java.util.UUID

/**
 * "同一集同一时刻最多一个活动下载 Job"不变式的登记表(CRer 复核阻塞项).
 *
 * 只做纯内存登记, 不持有 Android 依赖, 便于 JVM 单测. 所有方法都要求调用方在
 * [EpisodeDownloadManager] 的调度锁内串行调用([Job.start]/[Job.cancel] 本身不阻塞).
 *
 * 两个集合的职责不同:
 * - [active]: 当前占用并发槽位的 Job, 决定并发上限与缩容让位顺序;
 * - [live]: 已启动但协程尚未真正结束的全部 Job, **包含**已摘出槽位的旧 Job.
 *
 * 为什么需要 [live]: `cancel()` 是异步的, 旧 Job 可能仍阻塞在网络读里; 同一集再次启动时
 * 必须先 `join()` 掉所有仍然存活的旧 Job, 才能保证它们都已关闭 `.part` 的写句柄.
 * 若只记录"最后一个旧 Job", 在"暂停->恢复->再暂停->再恢复"的链路里最早的 Job 会失去引用,
 * 新 Job 就可能与它并发写同一个 `.part`.
 */
internal class DownloadJobRegistry {

    private val active = LinkedHashMap<UUID, Job>()

    private val live = HashMap<UUID, LinkedHashSet<Job>>()

    /** 当前占用并发槽位的任务数. */
    val activeCount: Int
        get() = active.size

    /** 当前活跃任务 id, 按启动先后顺序排列(缩容时后进先出让位). */
    val activeIds: List<UUID>
        get() = active.keys.toList()

    fun isActive(episodeId: UUID): Boolean = active.containsKey(episodeId)

    /**
     * 原子地登记一个新 Job.
     *
     * @return 需要先 `join()` 的旧 Job 快照(该集所有仍存活的 Job);
     *         **同一集已有活动 Job 时返回 `null`**, 调用方必须放弃本次启动 -- 这正是
     *         "快速双击继续"不会在同一集上启动第二个协程的兜底.
     */
    fun register(episodeId: UUID, job: Job): List<Job>? {
        if (active.containsKey(episodeId)) return null
        val predecessors = live[episodeId]?.toList().orEmpty()
        live.getOrPut(episodeId) { LinkedHashSet() }.add(job)
        active[episodeId] = job
        return predecessors
    }

    /**
     * 摘出并发槽位并请求取消.
     *
     * @return 该集所有仍未结束的 Job, 供调用方**在锁外**逐个 `join()`(持锁等待会卡住整个队列).
     */
    fun retire(episodeId: UUID): List<Job> {
        active.remove(episodeId)?.cancel()
        return live[episodeId]?.toList().orEmpty()
    }

    /**
     * 回收已结束的 Job.
     *
     * 先按**自身身份**从 [live] 移除(迟到的旧 Job 也能正常清理登记),
     * 再判断它是否仍是该集的活动 Job: 只有身份一致才回收槽位并返回 `true`,
     * 否则说明该集已被新 Job 接管, 调用方必须跳过状态回写与重平衡.
     */
    fun onFinished(episodeId: UUID, finishedJob: Job): Boolean {
        val lives = live[episodeId]
        if (lives != null) {
            lives.remove(finishedJob)
            if (lives.isEmpty()) live.remove(episodeId)
        }
        if (active[episodeId] !== finishedJob) return false
        active.remove(episodeId)
        return true
    }
}
