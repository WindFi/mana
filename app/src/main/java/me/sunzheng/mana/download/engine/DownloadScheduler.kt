package me.sunzheng.mana.download.engine

import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.UUID

/**
 * 纯函数化的并发调度决策(便于 JVM 单测; 不持有 Android 依赖).
 *
 * 实际的协程启动 / 取消, 数据库写入由 [EpisodeDownloadManager] 完成,
 * 这里只回答"该启动哪些, 该让位哪些".
 */
object DownloadScheduler {

    /**
     * 从 `PENDING`(按 `createdAt ASC` 排序)里挑选可以补位的任务.
     *
     * @param pendingIdsInCreatedOrder 排队任务 id, 先进先出.
     * @param activeCount 当前占用槽位的任务数.
     * @param limit 目标并发数, 内部再钳制一次 `1..5`.
     */
    fun selectPendingToStart(
        pendingIdsInCreatedOrder: List<UUID>,
        activeCount: Int,
        limit: Int
    ): List<UUID> {
        val clamped = DownloadPreferences.clampConcurrency(limit)
        val freeSlots = (clamped - activeCount.coerceAtLeast(0)).coerceAtLeast(0)
        if (freeSlots == 0) return emptyList()
        return pendingIdsInCreatedOrder.take(freeSlots)
    }

    /**
     * 缩容时选择让位任务: 按启动时间倒序(后进先出让位), 保证先跑的任务不被反复打断.
     *
     * @param activeIdsInStartOrder 当前活跃任务 id, 按启动先后顺序.
     * @return 需要无损退回 `PENDING` 的任务 id(新 -> 旧).
     */
    fun selectActiveToPause(
        activeIdsInStartOrder: List<UUID>,
        limit: Int
    ): List<UUID> {
        val clamped = DownloadPreferences.clampConcurrency(limit)
        val overflow = (activeIdsInStartOrder.size - clamped).coerceAtLeast(0)
        if (overflow == 0) return emptyList()
        return activeIdsInStartOrder.takeLast(overflow).reversed()
    }
}

/** 一次用户点击/管理页操作对应的语义动作. */
enum class DownloadAction {
    ENQUEUE,
    PAUSE,
    RESUME,
    NONE
}

/**
 * 状态机迁移规则(架构设计文档 section 5.1).
 *
 * 只接受 `status` 码值, 保持纯函数以便单测:
 * - 无记录 / `NOT_STARTED` -> 入队;
 * - `PENDING` / `DOWNLOADING` -> 暂停;
 * - `PAUSED` / `FAILED` -> 断点续传 / 重试;
 * - `COMPLETED` -> 无动作(点击已完成由 UI 直接拉起播放器).
 */
object DownloadTransitions {

    fun actionForStatus(status: Int): DownloadAction =
        when (DownloadStatus.fromCode(status)) {
            DownloadStatus.NOT_STARTED -> DownloadAction.ENQUEUE
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING -> DownloadAction.PAUSE
            DownloadStatus.PAUSED, DownloadStatus.FAILED -> DownloadAction.RESUME
            DownloadStatus.COMPLETED -> DownloadAction.NONE
        }

    /** 冷启动: 上次进程被杀遗留的活跃/排队任务统一归位 `PAUSED`. */
    fun onColdStart(status: Int): Int =
        when (DownloadStatus.fromCode(status)) {
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING -> DownloadStatus.PAUSED.code
            else -> status
        }

    fun isActiveOrQueued(status: Int): Boolean =
        DownloadStatus.fromCode(status).isActiveOrQueued
}
