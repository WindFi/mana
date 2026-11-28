package me.sunzheng.mana.download.engine

import android.net.Uri
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import java.io.File
import java.util.UUID

/**
 * VideoPlayer 本地优先与双阶段回退(架构设计文档 section 5.2-6).
 *
 * 会话级回退黑名单绑定单次 `VideoPlayerFragment` 生命周期: 一旦本次会话已因本地文件
 * 损坏/播放失败回退到在线链路, 后续切集再回到该集时不再尝试本地文件, 避免死循环.
 *
 * 构造参数是任务查询函数, 便于 JVM 单测注入内存数据; 生产环境由
 * [DownloadRepository.findTask] 提供(调用方需在 IO 线程执行).
 */
class LocalPlaybackResolver(
    private val taskLookup: (UUID) -> DownloadTaskEntity?
) {

    // resolveLocalFile 在 IO 线程执行, markFallback 在播放错误回调(主线程)执行, 用同步集合防竞态.
    private val fallbackEpisodeIds: MutableSet<UUID> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    data class ResolvedLocalPlayback(
        val file: File,
        val task: DownloadTaskEntity
    )

    /**
     * 单次查询返回本地可播放文件与下载任务元信息, 避免调用方重复查库.
     *
     * @param selectedVideoFileId 用户在播放器里手动切换的片源; 与下载记录不一致时
     *        不再命中本地文件(允许用户在多源场景下切到其它在线源).
     */
    fun resolveLocalPlayback(
        episodeId: UUID,
        selectedVideoFileId: UUID? = null
    ): ResolvedLocalPlayback? {
        if (episodeId in fallbackEpisodeIds) return null
        val task = taskLookup(episodeId) ?: return null
        if (task.downloadStatus != DownloadStatus.COMPLETED) return null

        if (selectedVideoFileId != null &&
            task.videoFileId != null &&
            selectedVideoFileId != task.videoFileId
        ) {
            return null
        }

        val file = task.localFilePath?.let { File(it) }
        if (file == null || !isPlayableLocalFile(file)) {
            markFallback(episodeId)
            return null
        }
        return ResolvedLocalPlayback(file = file, task = task)
    }

    /**
     * @param selectedVideoFileId 用户在播放器里手动切换的片源; 与下载记录不一致时
     *        不再命中本地文件(允许用户在多源场景下切到其它在线源).
     */
    fun resolveLocalFile(episodeId: UUID, selectedVideoFileId: UUID? = null): File? =
        resolveLocalPlayback(episodeId, selectedVideoFileId)?.file

    fun resolveLocalUri(episodeId: UUID, selectedVideoFileId: UUID? = null): Uri? =
        resolveLocalFile(episodeId, selectedVideoFileId)?.let { Uri.fromFile(it) }

    fun markFallback(episodeId: UUID) {
        fallbackEpisodeIds.add(episodeId)
    }

    fun isFallback(episodeId: UUID): Boolean = episodeId in fallbackEpisodeIds

    fun resetFallback(episodeId: UUID) {
        fallbackEpisodeIds.remove(episodeId)
    }

    companion object {
        /** 本地文件必须真实存在, 可读且长度大于 0, 否则视为"本地失效". */
        fun isPlayableLocalFile(file: File): Boolean =
            file.exists() && file.isFile && file.canRead() && file.length() > 0L
    }
}
