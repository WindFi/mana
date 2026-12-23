package me.sunzheng.mana.appfunction.domain

import me.sunzheng.mana.appfunction.data.AppFunctionBangumiRepository
import me.sunzheng.mana.appfunction.model.BangumiDetailResult
import me.sunzheng.mana.appfunction.model.BangumiSearchResult
import me.sunzheng.mana.appfunction.model.DownloadTaskListResult
import me.sunzheng.mana.appfunction.model.FavoriteListResult
import me.sunzheng.mana.appfunction.model.OnAirListResult
import me.sunzheng.mana.appfunction.model.OpenBangumiDetailResult
import me.sunzheng.mana.appfunction.model.PlayEpisodeResult
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates all 7 AppFunction use cases (Group A read-only queries + Group C foreground launches).
 *
 * 编排全部 7 个 AppFunction 业务用例：统一会话门禁 → 参数校验 → 仓库查询/离线判定 → 脱敏映射/前台唤起。
 */
@Singleton
class ManaAppFunctionHandler @Inject constructor(
    private val sessionGate: AppFunctionSessionGate,
    private val repository: AppFunctionBangumiRepository,
    private val navigator: AppFunctionNavigator,
) {

    suspend fun searchBangumi(
        query: String,
        page: Int? = null,
        count: Int? = null,
    ): BangumiSearchResult {
        val session = sessionGate.requireValidSession()
        val params = AppFunctionPolicies.normalizeSearchParams(query, page, count)
        val result = repository.searchBangumi(
            query = params.query,
            page = params.page,
            count = params.count,
            userName = session.userName,
        )
        val summaries = result.data.items.map { item ->
            AppFunctionPolicies.toBangumiSummary(
                entity = item.entity,
                favoriteStatus = item.favoriteStatus,
                unwatchedCount = item.unwatchedCount,
            )
        }
        val hasMore = params.page * params.count < result.data.total
        return BangumiSearchResult(
            query = params.query,
            page = params.page,
            count = params.count,
            total = result.data.total,
            hasMore = hasMore,
            fromCache = result.fromCache,
            items = summaries,
        )
    }

    suspend fun getOnAirList(type: Int? = null): OnAirListResult {
        val session = sessionGate.requireValidSession()
        val resolvedType = AppFunctionPolicies.normalizeOnAirType(type)
        val result = repository.getOnAirList(type = resolvedType, userName = session.userName)
        val summaries = result.data.map { item ->
            AppFunctionPolicies.toBangumiSummary(
                entity = item.entity,
                favoriteStatus = item.favoriteStatus,
                unwatchedCount = item.unwatchedCount,
            )
        }
        return OnAirListResult(
            type = resolvedType,
            typeLabel = AppFunctionPolicies.bangumiTypeLabel(resolvedType),
            totalCount = summaries.size,
            fromCache = result.fromCache,
            items = summaries,
        )
    }

    suspend fun getMyFavorites(
        status: Int? = null,
        limit: Int? = null,
    ): FavoriteListResult {
        val session = sessionGate.requireValidSession()
        val params = AppFunctionPolicies.normalizeFavoriteParams(status, limit)
        val result = repository.getMyFavorites(status = params.status, userName = session.userName)
        val totalCount = result.data.size
        val limited = result.data.take(params.limit).map { item ->
            AppFunctionPolicies.toBangumiSummary(
                entity = item.entity,
                favoriteStatus = item.favoriteStatus,
                unwatchedCount = item.unwatchedCount,
            )
        }
        return FavoriteListResult(
            status = params.status,
            statusLabel = AppFunctionPolicies.favoriteStatusLabel(params.status),
            totalCount = totalCount,
            returnedCount = limited.size,
            fromCache = result.fromCache,
            items = limited,
        )
    }

    suspend fun getBangumiDetail(bangumiId: String): BangumiDetailResult {
        val session = sessionGate.requireValidSession()
        val uuid = AppFunctionPolicies.parseUuid(bangumiId, "bangumiId")
        val result = repository.getBangumiDetail(bangumiId = uuid, userName = session.userName)
        val detail = result.data
        val sortedRows = detail.episodes.sortedBy { it.episodeEntity.episodeNo }
        val episodeSummaries = sortedRows.map { row ->
            AppFunctionPolicies.toEpisodeSummary(
                row = row,
                downloadTask = detail.downloadTasksByEpisodeId[row.episodeEntity.id],
            )
        }
        val candidates = sortedRows.map { row ->
            val summary = AppFunctionPolicies.toEpisodeSummary(
                row = row,
                downloadTask = detail.downloadTasksByEpisodeId[row.episodeEntity.id],
            )
            AppFunctionPolicies.EpisodeResumeCandidate(
                episodeId = summary.episodeId,
                episodeNo = summary.episodeNo,
                aired = summary.aired,
                watched = summary.watched,
                isFinished = summary.isFinished,
                lastWatchTime = row.watchProgress?.lastWatchTime ?: 0f,
            )
        }
        val recommended = AppFunctionPolicies.pickRecommendedResumeEpisode(candidates)
        val airedCount = episodeSummaries.count { it.aired }
        val downloadedCount = episodeSummaries.count { it.downloadStatus == DownloadStatus.COMPLETED.name }
        return BangumiDetailResult(
            bangumi = AppFunctionPolicies.toBangumiDetailInfo(
                entity = detail.entity,
                favoriteStatus = detail.favoriteStatus,
                unwatchedCount = detail.unwatchedCount,
            ),
            episodes = episodeSummaries,
            airedEpisodeCount = airedCount,
            downloadedEpisodeCount = downloadedCount,
            recommendedResumeEpisodeId = recommended?.episodeId,
            recommendedResumeEpisodeNo = recommended?.episodeNo,
            fromCache = result.fromCache,
        )
    }

    suspend fun getDownloadTasks(
        statusFilter: String? = null,
        bangumiId: String? = null,
    ): DownloadTaskListResult {
        // OQ-3 = 3A: session gate applies to local download queries as well.
        sessionGate.requireValidSession()
        val filter = AppFunctionPolicies.normalizeDownloadFilter(statusFilter, bangumiId)
        val rawTasks = repository.getDownloadTasks(bangumiId = filter.bangumiId)
        val filtered = rawTasks.filter { task ->
            filter.statusFilter == AppFunctionPolicies.STATUS_FILTER_ALL ||
                DownloadStatus.fromCode(task.status).name == filter.statusFilter
        }
        val summaries = filtered.map(AppFunctionPolicies::toDownloadTaskSummary)
        val completedCount = summaries.count { it.status == DownloadStatus.COMPLETED.name }
        val activeCount = summaries.count {
            it.status == DownloadStatus.PENDING.name || it.status == DownloadStatus.DOWNLOADING.name
        }
        return DownloadTaskListResult(
            statusFilter = filter.statusFilter,
            totalCount = summaries.size,
            completedCount = completedCount,
            activeCount = activeCount,
            items = summaries,
        )
    }

    suspend fun openBangumiDetail(bangumiId: String): OpenBangumiDetailResult {
        val session = sessionGate.requireValidSession()
        val uuid = AppFunctionPolicies.parseUuid(bangumiId, "bangumiId")
        val entity = repository.findCachedBangumi(uuid)
            ?: repository.getBangumiDetail(bangumiId = uuid, userName = session.userName).data.entity
        when (val launch = navigator.openBangumiDetail(uuid)) {
            ActivityLaunchResult.Launched -> Unit
            is ActivityLaunchResult.Blocked -> throw AppFunctionPolicies.permissionRequired(
                "Unable to open Mana detail screen from background (${launch.reason}). " +
                    "Please open Mana manually and try again. / " +
                    "当前无法从后台拉起 Mana 详情页（${launch.reason}），请先手动打开 Mana 后重试。"
            )
        }
        return OpenBangumiDetailResult(
            opened = true,
            bangumiId = uuid.toString(),
            title = AppFunctionPolicies.preferredTitle(entity.name.orEmpty(), entity.nameCn.orEmpty()),
        )
    }

    suspend fun playBangumiEpisode(
        bangumiId: String,
        episodeId: String? = null,
        episodeNo: Int? = null,
        resumeLatest: Boolean? = null,
    ): PlayEpisodeResult {
        val session = sessionGate.requireValidSession()
        val bangumiUuid = AppFunctionPolicies.parseUuid(bangumiId, "bangumiId")
        val detailResult = repository.getBangumiDetail(bangumiId = bangumiUuid, userName = session.userName)
        val detail = detailResult.data
        val sortedRows = detail.episodes.sortedBy { it.episodeEntity.episodeNo }
        val summaryById = sortedRows.associate { row ->
            row.episodeEntity.id.toString() to AppFunctionPolicies.toEpisodeSummary(
                row = row,
                downloadTask = detail.downloadTasksByEpisodeId[row.episodeEntity.id],
            )
        }
        val candidates = sortedRows.map { row ->
            val summary = summaryById.getValue(row.episodeEntity.id.toString())
            AppFunctionPolicies.EpisodeResumeCandidate(
                episodeId = summary.episodeId,
                episodeNo = summary.episodeNo,
                aired = summary.aired,
                watched = summary.watched,
                isFinished = summary.isFinished,
                lastWatchTime = row.watchProgress?.lastWatchTime ?: 0f,
            )
        }
        val targetCandidate = AppFunctionPolicies.resolveEpisodeToPlay(
            episodes = candidates,
            episodeId = episodeId,
            episodeNo = episodeNo,
            resumeLatest = resumeLatest,
        )
        val targetSummary = summaryById.getValue(targetCandidate.episodeId)
        val offlineLocalPlayback = targetSummary.downloadStatus == DownloadStatus.COMPLETED.name
        if (detailResult.fromCache && !offlineLocalPlayback) {
            throw AppFunctionPolicies.appUnknown(
                "Network unavailable and episode #${targetSummary.episodeNo} is not downloaded locally. / " +
                    "当前网络不可用，且第 ${targetSummary.episodeNo} 集尚未离线下载完成，无法播放。"
            )
        }
        val targetEpisodeUuid = UUID.fromString(targetSummary.episodeId)
        val airedIndex = sortedRows
            .filter { it.episodeEntity.status == AppFunctionPolicies.EPISODE_STATUS_AIRED }
            .indexOfFirst { it.episodeEntity.id == targetEpisodeUuid }
            .coerceAtLeast(0)
        when (val launch = navigator.playEpisode(bangumiUuid, targetEpisodeUuid, airedIndex)) {
            ActivityLaunchResult.Launched -> Unit
            is ActivityLaunchResult.Blocked -> throw AppFunctionPolicies.permissionRequired(
                "Unable to launch Mana video player from background (${launch.reason}). " +
                    "Please open Mana manually and try again. / " +
                    "当前无法从后台拉起 Mana 播放器（${launch.reason}），请先手动打开 Mana 后重试。"
            )
        }
        return PlayEpisodeResult(
            launched = true,
            bangumiId = bangumiUuid.toString(),
            episodeId = targetSummary.episodeId,
            episodeNo = targetSummary.episodeNo,
            episodeTitle = AppFunctionPolicies.preferredTitle(targetSummary.name, targetSummary.nameCn),
            resumedFromPercent = targetSummary.watchedPercent,
            offlineLocalPlayback = offlineLocalPlayback,
        )
    }
}
