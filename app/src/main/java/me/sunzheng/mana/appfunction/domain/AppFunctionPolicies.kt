package me.sunzheng.mana.appfunction.domain

import androidx.appfunctions.AppFunctionAppUnknownException
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionNotSupportedException
import androidx.appfunctions.AppFunctionPermissionRequiredException
import me.sunzheng.mana.appfunction.model.BangumiDetailInfo
import me.sunzheng.mana.appfunction.model.BangumiSummary
import me.sunzheng.mana.appfunction.model.DownloadTaskSummary
import me.sunzheng.mana.appfunction.model.EpisodeSummary
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.Locale
import java.util.UUID

/**
 * Pure Kotlin validation, default normalization, resume selection, and privacy-safe mapping policies.
 *
 * 纯 Kotlin 业务策略：入参校验与可空默认值归一、自动续播选集策略、进度计算与隐私脱敏映射。
 */
internal object AppFunctionPolicies {

    const val EPISODE_STATUS_AIRED = 2L
    const val TYPE_ANIME = 2
    const val TYPE_DRAMA = 6

    const val DEFAULT_SEARCH_PAGE = 1
    const val DEFAULT_SEARCH_COUNT = 20
    const val MAX_SEARCH_COUNT = 50

    const val DEFAULT_ON_AIR_TYPE = TYPE_ANIME

    const val DEFAULT_FAVORITE_STATUS = 0
    const val DEFAULT_FAVORITE_LIMIT = 50
    const val MAX_FAVORITE_LIMIT = 100

    const val STATUS_FILTER_ALL = "ALL"

    val ALLOWED_ON_AIR_TYPES = setOf(TYPE_ANIME, TYPE_DRAMA)
    val ALLOWED_FAVORITE_STATUSES = setOf(0, 1, 2, 3, 4, 5)
    val ALLOWED_DOWNLOAD_FILTERS = setOf(
        STATUS_FILTER_ALL,
        DownloadStatus.PENDING.name,
        DownloadStatus.DOWNLOADING.name,
        DownloadStatus.PAUSED.name,
        DownloadStatus.COMPLETED.name,
        DownloadStatus.FAILED.name,
    )

    data class SearchParams(
        val query: String,
        val page: Int,
        val count: Int,
    )

    data class FavoriteParams(
        val status: Int,
        val limit: Int,
    )

    data class DownloadFilterParams(
        val statusFilter: String,
        val bangumiId: UUID?,
    )

    data class EpisodeResumeCandidate(
        val episodeId: String,
        val episodeNo: Int,
        val aired: Boolean,
        val watched: Boolean,
        val isFinished: Boolean,
        val lastWatchTime: Float,
    )

    fun normalizeSearchParams(query: String, page: Int?, count: Int?): SearchParams {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            throw AppFunctionPolicies.invalidArgument(
                "query must not be blank. / 搜索关键词 query 不能为空。"
            )
        }
        val resolvedPage = page ?: DEFAULT_SEARCH_PAGE
        if (resolvedPage < 1) {
            throw AppFunctionPolicies.invalidArgument(
                "page must be >= 1. / 页码 page 必须大于或等于 1。"
            )
        }
        val resolvedCount = count ?: DEFAULT_SEARCH_COUNT
        if (resolvedCount !in 1..MAX_SEARCH_COUNT) {
            throw AppFunctionPolicies.invalidArgument(
                "count must be between 1 and $MAX_SEARCH_COUNT. / 每页数量 count 必须在 1..$MAX_SEARCH_COUNT 之间。"
            )
        }
        return SearchParams(query = trimmed, page = resolvedPage, count = resolvedCount)
    }

    fun normalizeOnAirType(type: Int?): Int {
        val resolved = type ?: DEFAULT_ON_AIR_TYPE
        if (resolved !in ALLOWED_ON_AIR_TYPES) {
            throw AppFunctionPolicies.invalidArgument(
                "type must be 2 (Anime) or 6 (Japanese Drama). / 类型 type 仅支持 2（新番动画）或 6（日剧）。"
            )
        }
        return resolved
    }

    fun normalizeFavoriteParams(status: Int?, limit: Int?): FavoriteParams {
        val resolvedStatus = status ?: DEFAULT_FAVORITE_STATUS
        if (resolvedStatus !in ALLOWED_FAVORITE_STATUSES) {
            throw AppFunctionPolicies.invalidArgument(
                "status must be between 0 and 5. / 收藏状态 status 必须在 0..5 之间。"
            )
        }
        val resolvedLimit = limit ?: DEFAULT_FAVORITE_LIMIT
        if (resolvedLimit !in 1..MAX_FAVORITE_LIMIT) {
            throw AppFunctionPolicies.invalidArgument(
                "limit must be between 1 and $MAX_FAVORITE_LIMIT. / 返回上限 limit 必须在 1..$MAX_FAVORITE_LIMIT 之间。"
            )
        }
        return FavoriteParams(status = resolvedStatus, limit = resolvedLimit)
    }

    fun normalizeDownloadFilter(statusFilter: String?, bangumiId: String?): DownloadFilterParams {
        val resolvedStatus = statusFilter?.trim()?.uppercase(Locale.ROOT)?.ifEmpty { null }
            ?: STATUS_FILTER_ALL
        if (resolvedStatus !in ALLOWED_DOWNLOAD_FILTERS) {
            throw AppFunctionPolicies.invalidArgument(
                "statusFilter must be one of ALL, PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED. / " +
                    "statusFilter 仅支持 ALL、PENDING、DOWNLOADING、PAUSED、COMPLETED、FAILED。"
            )
        }
        val resolvedBangumiId = bangumiId?.trim()?.ifEmpty { null }?.let {
            parseUuid(it, "bangumiId")
        }
        return DownloadFilterParams(statusFilter = resolvedStatus, bangumiId = resolvedBangumiId)
    }

    fun parseUuid(raw: String, fieldName: String): UUID {
        val trimmed = raw.trim()
        return runCatching { UUID.fromString(trimmed) }.getOrElse {
            throw AppFunctionPolicies.invalidArgument(
                "$fieldName must be a valid UUID string. / $fieldName 必须是合法的 UUID 字符串。"
            )
        }
    }

    fun bangumiTypeLabel(type: Int): String = when (type) {
        TYPE_ANIME -> "Anime / 新番动画"
        TYPE_DRAMA -> "Japanese Drama / 日剧"
        else -> "Unknown / 未知"
    }

    fun favoriteStatusLabel(status: Int): String = when (status) {
        0 -> "All/None / 未收藏"
        1 -> "Wish / 想看"
        2 -> "Watched / 看过"
        3 -> "Watching / 在看"
        4 -> "On Hold / 搁置"
        5 -> "Dropped / 抛弃"
        else -> "Unknown / 未知"
    }

    fun permissionRequired(message: String): AppFunctionPermissionRequiredException =
        AppFunctionPermissionRequiredException(message)

    fun invalidArgument(message: String): AppFunctionInvalidArgumentException =
        AppFunctionInvalidArgumentException(message)

    fun elementNotFound(message: String): AppFunctionElementNotFoundException =
        AppFunctionElementNotFoundException(message)

    fun notSupported(message: String): AppFunctionNotSupportedException =
        AppFunctionNotSupportedException(message)

    fun appUnknown(message: String): AppFunctionAppUnknownException =
        AppFunctionAppUnknownException(message)

    fun preferredTitle(name: String, nameCn: String): String =
        nameCn.trim().ifEmpty { name.trim() }

    fun calculatePercent(current: Long, total: Long): Int {
        if (total <= 0L || current <= 0L) return 0
        if (current >= total) return 100
        // Use floating division to avoid Long multiplication overflow on large byte sizes.
        return ((current.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    fun calculateWatchedPercent(percentage: Float, isFinished: Boolean): Int {
        if (isFinished) return 100
        if (percentage <= 0f || percentage.isNaN()) return 0
        val normalized = if (percentage > 1f) percentage else percentage * 100f
        return normalized.toInt().coerceIn(1, 100)
    }

    fun pickRecommendedResumeEpisode(episodes: List<EpisodeResumeCandidate>): EpisodeResumeCandidate? {
        val airedEpisodes = episodes
            .filter { it.aired }
            .sortedBy { it.episodeNo }
        if (airedEpisodes.isEmpty()) return null

        val latestWatched = airedEpisodes
            .filter { it.watched }
            .maxWithOrNull(compareBy<EpisodeResumeCandidate> { it.lastWatchTime }.thenBy { it.episodeNo })
            ?: return airedEpisodes.first()

        if (!latestWatched.isFinished) {
            return latestWatched
        }
        return airedEpisodes.firstOrNull { it.episodeNo > latestWatched.episodeNo }
            ?: latestWatched
    }

    fun resolveEpisodeToPlay(
        episodes: List<EpisodeResumeCandidate>,
        episodeId: String?,
        episodeNo: Int?,
        resumeLatest: Boolean?,
    ): EpisodeResumeCandidate {
        val cleanEpisodeId = episodeId?.trim()?.ifEmpty { null }
        if (cleanEpisodeId != null) {
            val targetUuid = parseUuid(cleanEpisodeId, "episodeId").toString()
            val match = episodes.firstOrNull { it.episodeId.equals(targetUuid, ignoreCase = true) }
                ?: throw AppFunctionPolicies.elementNotFound(
                    "Episode not found for the specified episodeId. / 未找到指定的 episodeId 剧集。"
                )
            if (!match.aired) {
                throw AppFunctionPolicies.notSupported(
                    "The specified episode has not aired yet. / 指定剧集尚未放送，暂不支持播放。"
                )
            }
            return match
        }

        if (episodeNo != null) {
            if (episodeNo <= 0) {
                throw AppFunctionPolicies.invalidArgument(
                    "episodeNo must be > 0. / 集号 episodeNo 必须大于 0。"
                )
            }
            val match = episodes.firstOrNull { it.episodeNo == episodeNo }
                ?: throw AppFunctionPolicies.elementNotFound(
                    "Episode #$episodeNo was not found. / 未找到第 $episodeNo 集。"
                )
            if (!match.aired) {
                throw AppFunctionPolicies.notSupported(
                    "Episode #$episodeNo has not aired yet. / 第 $episodeNo 集尚未放送，暂不支持播放。"
                )
            }
            return match
        }

        val shouldResume = resumeLatest ?: true
        val chosen = if (shouldResume) {
            pickRecommendedResumeEpisode(episodes)
        } else {
            episodes.filter { it.aired }.minByOrNull { it.episodeNo }
        }
        return chosen ?: throw AppFunctionPolicies.elementNotFound(
            "No aired episode is available to play. / 该番剧暂无已放送的可播放剧集。"
        )
    }

    fun toBangumiSummary(
        entity: BangumiEntity,
        favoriteStatus: Int,
        unwatchedCount: Int,
    ): BangumiSummary = BangumiSummary(
        bangumiId = entity.id.toString(),
        name = entity.name.orEmpty(),
        nameCn = entity.nameCn.orEmpty(),
        summary = entity.summary.orEmpty(),
        type = entity.type,
        airDate = entity.airDate.orEmpty(),
        airWeekday = entity.airWeekday.toInt(),
        totalEpisodes = entity.eps,
        favoriteStatus = favoriteStatus,
        favoriteStatusLabel = favoriteStatusLabel(favoriteStatus),
        unwatchedCount = unwatchedCount,
    )

    fun toBangumiDetailInfo(
        entity: BangumiEntity,
        favoriteStatus: Int,
        unwatchedCount: Int,
    ): BangumiDetailInfo = BangumiDetailInfo(
        bangumiId = entity.id.toString(),
        name = entity.name.orEmpty(),
        nameCn = entity.nameCn.orEmpty(),
        summary = entity.summary.orEmpty(),
        type = entity.type,
        typeLabel = bangumiTypeLabel(entity.type),
        airDate = entity.airDate.orEmpty(),
        airWeekday = entity.airWeekday.toInt(),
        totalEpisodes = entity.eps,
        favoriteStatus = favoriteStatus,
        favoriteStatusLabel = favoriteStatusLabel(favoriteStatus),
        unwatchedCount = unwatchedCount,
    )

    fun toEpisodeSummary(
        row: EpisodeAndWatchprogress,
        downloadTask: DownloadTaskEntity?,
    ): EpisodeSummary {
        val ep = row.episodeEntity
        val wp = row.watchProgress
        val status = downloadTask?.let { DownloadStatus.fromCode(it.status) }
            ?: DownloadStatus.NOT_STARTED
        val isFinished = wp?.isFinised == true
        val watchedPercent = if (wp != null) {
            calculateWatchedPercent(wp.percentage, isFinished)
        } else {
            0
        }
        return EpisodeSummary(
            episodeId = ep.id.toString(),
            episodeNo = ep.episodeNo,
            name = ep.name.orEmpty(),
            nameCn = ep.nameCn.orEmpty(),
            airDate = ep.airdate.orEmpty(),
            duration = ep.duration.orEmpty(),
            aired = ep.status == EPISODE_STATUS_AIRED,
            watched = wp != null,
            watchedPercent = watchedPercent,
            lastWatchPositionSeconds = wp?.lastWatchPosition?.toInt()?.coerceAtLeast(0) ?: 0,
            isFinished = isFinished,
            downloadStatus = status.name,
            downloadProgressPercent = downloadTask?.let {
                calculatePercent(it.downloadedBytes, it.totalBytes)
            } ?: 0,
        )
    }

    fun toDownloadTaskSummary(task: DownloadTaskEntity): DownloadTaskSummary {
        val status = DownloadStatus.fromCode(task.status)
        return DownloadTaskSummary(
            episodeId = task.episodeId.toString(),
            bangumiId = task.bangumiId.toString(),
            bangumiName = task.bangumiName.orEmpty(),
            bangumiNameCn = task.bangumiNameCn.orEmpty(),
            episodeNo = task.episodeNo,
            episodeName = task.episodeName.orEmpty(),
            episodeNameCn = task.episodeNameCn.orEmpty(),
            status = status.name,
            downloadedBytes = task.downloadedBytes,
            totalBytes = task.totalBytes,
            progressPercent = calculatePercent(task.downloadedBytes, task.totalBytes),
            updatedAtEpochMs = task.updatedAt,
        )
    }
}
