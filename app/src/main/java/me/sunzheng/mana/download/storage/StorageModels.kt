package me.sunzheng.mana.download.storage

/**
 * 存储不可用或授权异常原因(架构设计文档 section 3.3.3).
 */
enum class StorageIssueReason {
    RUNTIME_PERMISSION_DENIED,
    SAF_PERMISSION_REVOKED,
    DIRECTORY_MISSING,
    NOT_WRITABLE,
    MEDIA_UNMOUNTED
}

/**
 * 当前下载存储健康度快照.
 */
sealed interface StorageHealth {
    val isCustomSaf: Boolean
    val displayLabel: String
    val rootUri: String?
    val availableBytes: Long

    data class Ready(
        override val isCustomSaf: Boolean,
        override val displayLabel: String,
        override val rootUri: String?,
        override val availableBytes: Long
    ) : StorageHealth

    data class Invalid(
        override val isCustomSaf: Boolean,
        override val displayLabel: String,
        override val rootUri: String?,
        val reason: StorageIssueReason,
        override val availableBytes: Long = -1L
    ) : StorageHealth
}

/**
 * 底层文件或 SAF 文档的元信息快照(纯 Kotlin, 零 Android 依赖).
 */
data class FileSnapshot(
    val exists: Boolean,
    val canRead: Boolean,
    val length: Long,
    val lastModified: Long
) {
    companion object {
        val MISSING = FileSnapshot(
            exists = false,
            canRead = false,
            length = 0L,
            lastModified = 0L
        )
    }
}

/**
 * .part 分片快照结果: 显式区分"存储可达下的文件快照"与"权限撤回/介质卸载导致的存储暂不可达".
 */
sealed interface PartSnapshotResult {
    data class Accessible(val snapshot: FileSnapshot) : PartSnapshotResult

    /** 存储未授权或外置介质卸载导致暂时不可达: 严禁在对账/冷启动/暂停时清空 tempFilePath 与 downloadedBytes. */
    data class Unavailable(val reason: StorageIssueReason) : PartSnapshotResult
}

/**
 * 已完成视频文件的完整性校验结果.
 */
sealed interface CompletedFileVerification {
    data class Valid(val snapshot: FileSnapshot) : CompletedFileVerification
    object DeletedExternally : CompletedFileVerification
    object ModifiedExternally : CompletedFileVerification

    /** 存储未授权或外置介质卸载导致暂时不可达: 播放器回退在线, 但严禁删除 Room COMPLETED 记录. */
    data class StorageUnavailable(val reason: StorageIssueReason) : CompletedFileVerification
}

/**
 * 未完成 .part 分片的对账处理动作.
 */
enum class PartReconcileAction {
    KEEP,
    SKIP_STORAGE_UNAVAILABLE,
    RESET_DELETED,
    RESET_MODIFIED
}
