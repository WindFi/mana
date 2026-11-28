package me.sunzheng.mana.download.storage

import kotlin.math.abs

/**
 * 纯 Kotlin 文件完整性与分片对账策略(架构设计文档 section 3.3.3).
 *
 * 严禁引入 `android.*` 依赖, 供 JVM 单测直接覆盖所有边界场景.
 */
object FileIntegrityPolicy {

    /** 兼容 FAT32 / exFAT 文件系统 2 秒时间戳精度粒度. */
    const val MTIME_TOLERANCE_MS = 2_000L

    /**
     * 校验已完成下载的媒体文件是否被第三方删除或修改.
     *
     * @param recordedLastModified 0L 代表 v8 升级历史记录或未记录快照, 跳过时间戳比对.
     */
    fun verifyCompleted(
        snapshot: FileSnapshot,
        expectedTotalBytes: Long,
        recordedLastModified: Long
    ): CompletedFileVerification {
        if (!snapshot.exists) {
            return CompletedFileVerification.DeletedExternally
        }
        if (!snapshot.canRead || snapshot.length <= 0L) {
            return CompletedFileVerification.ModifiedExternally
        }
        if (expectedTotalBytes > 0L && snapshot.length != expectedTotalBytes) {
            return CompletedFileVerification.ModifiedExternally
        }
        if (
            recordedLastModified > 0L &&
            snapshot.lastModified > 0L &&
            abs(snapshot.lastModified - recordedLastModified) > MTIME_TOLERANCE_MS
        ) {
            return CompletedFileVerification.ModifiedExternally
        }
        return CompletedFileVerification.Valid(snapshot)
    }

    /**
     * 静止态(PAUSED / FAILED)分片对账: 优先区分存储不可达, 防止撤权/拔卡期间误清断点.
     */
    fun reconcilePausedOrFailedPart(
        result: PartSnapshotResult,
        recordedDownloadedBytes: Long,
        expectedTotalBytes: Long,
        recordedLastModified: Long
    ): PartReconcileAction = when (result) {
        is PartSnapshotResult.Unavailable -> PartReconcileAction.SKIP_STORAGE_UNAVAILABLE
        is PartSnapshotResult.Accessible -> reconcilePausedOrFailedPart(
            snapshot = result.snapshot,
            recordedDownloadedBytes = recordedDownloadedBytes,
            expectedTotalBytes = expectedTotalBytes,
            recordedLastModified = recordedLastModified
        )
    }

    /**
     * 静止态(PAUSED / FAILED)分片对账(存储可达场景).
     */
    fun reconcilePausedOrFailedPart(
        snapshot: FileSnapshot,
        recordedDownloadedBytes: Long,
        expectedTotalBytes: Long,
        recordedLastModified: Long
    ): PartReconcileAction {
        if (recordedDownloadedBytes <= 0L && !snapshot.exists) {
            return PartReconcileAction.KEEP
        }
        if (!snapshot.exists) {
            return PartReconcileAction.RESET_DELETED
        }
        if (!snapshot.canRead || snapshot.length < 0L) {
            return PartReconcileAction.RESET_MODIFIED
        }
        if (expectedTotalBytes > 0L && snapshot.length > expectedTotalBytes) {
            return PartReconcileAction.RESET_MODIFIED
        }
        if (snapshot.length != recordedDownloadedBytes.coerceAtLeast(0L)) {
            return PartReconcileAction.RESET_MODIFIED
        }
        if (
            recordedLastModified > 0L &&
            snapshot.lastModified > 0L &&
            abs(snapshot.lastModified - recordedLastModified) > MTIME_TOLERANCE_MS
        ) {
            return PartReconcileAction.RESET_MODIFIED
        }
        return PartReconcileAction.KEEP
    }

    /**
     * 冷启动活跃任务分片校准: 存储不可达时跳过重置, 完好保留原断点记录.
     */
    fun reconcileColdStartPart(
        result: PartSnapshotResult,
        expectedTotalBytes: Long
    ): PartReconcileAction = when (result) {
        is PartSnapshotResult.Unavailable -> PartReconcileAction.SKIP_STORAGE_UNAVAILABLE
        is PartSnapshotResult.Accessible -> reconcileColdStartPart(
            snapshot = result.snapshot,
            expectedTotalBytes = expectedTotalBytes
        )
    }

    /**
     * 冷启动活跃任务分片校准(存储可达场景).
     *
     * 上次进程可能被系统强杀导致 Room 节流进度略滞后于磁盘字节, 只要文件可读且不超过
     * `expectedTotalBytes`, 即返回 [PartReconcileAction.KEEP] 由调用方用真实磁盘长度校准.
     */
    fun reconcileColdStartPart(
        snapshot: FileSnapshot,
        expectedTotalBytes: Long
    ): PartReconcileAction {
        if (!snapshot.exists) {
            return PartReconcileAction.RESET_DELETED
        }
        if (!snapshot.canRead || snapshot.length < 0L) {
            return PartReconcileAction.RESET_MODIFIED
        }
        if (expectedTotalBytes > 0L && snapshot.length > expectedTotalBytes) {
            return PartReconcileAction.RESET_MODIFIED
        }
        return PartReconcileAction.KEEP
    }
}
