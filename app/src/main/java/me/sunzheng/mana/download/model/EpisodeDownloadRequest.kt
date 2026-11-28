package me.sunzheng.mana.download.model

import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import java.util.UUID

/**
 * 发起下载时的元数据入参(架构设计文档 section 3.1 / DA 审计意见 section 5).
 *
 * 详情页在已知当前选集与当前播放源时, 可把 [videoFileId] / [sourceUrl] 一并带下来,
 * 保证"详情页点下载"与"播放器默认源 `firstOrNull()`"选择同一路视频; 两者都为空时由
 * [me.sunzheng.mana.download.engine.EpisodeDownloadManager] 执行期再解析.
 */
data class EpisodeDownloadRequest(
    val episodeId: UUID,
    val bangumiId: UUID,
    val episodeNo: Int = 0,
    val episodeName: String? = null,
    val episodeNameCn: String? = null,
    val bangumiName: String? = null,
    val bangumiNameCn: String? = null,
    val coverUrl: String? = null,
    val videoFileId: UUID? = null,
    val sourceUrl: String? = null
) {
    companion object {
        /**
         * 从详情页的实体构造请求. 下载源默认与播放器一致: 不显式指定 `videoFileId`,
         * 由调度器执行时取 `VideoFileDao.queryByEpisodeId(episodeId).firstOrNull()`.
         */
        fun from(episode: EpisodeEntity, bangumi: BangumiEntity): EpisodeDownloadRequest =
            EpisodeDownloadRequest(
                episodeId = episode.id,
                bangumiId = bangumi.id,
                episodeNo = episode.episodeNo,
                episodeName = episode.name,
                episodeNameCn = episode.nameCn,
                bangumiName = bangumi.name,
                bangumiNameCn = bangumi.nameCn,
                coverUrl = episode.thumbnailImage?.url ?: bangumi.coverImage?.url ?: bangumi.cover
            )
    }
}
