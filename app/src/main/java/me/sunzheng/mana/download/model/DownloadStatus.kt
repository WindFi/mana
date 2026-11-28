package me.sunzheng.mana.download.model

/**
 * 下载状态机(架构设计文档 section 5.1).
 *
 * 数据库 `download_task.status` 存的是 [code], `0 = NOT_STARTED` 意味着**没有记录**,
 * 因此不会出现在表里; 其余状态与用户需求的四个主态对应关系见设计文档.
 */
enum class DownloadStatus(val code: Int) {
    NOT_STARTED(0),
    PENDING(1),
    DOWNLOADING(2),
    PAUSED(3),
    COMPLETED(4),
    FAILED(5);

    /** 该状态是否代表"任务正在占用并发槽位 / 已进入队列". */
    val isActiveOrQueued: Boolean
        get() = this == PENDING || this == DOWNLOADING

    companion object {
        fun fromCode(code: Int): DownloadStatus =
            entries.firstOrNull { it.code == code } ?: NOT_STARTED
    }
}
