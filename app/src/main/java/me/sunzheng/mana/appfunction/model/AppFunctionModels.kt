package me.sunzheng.mana.appfunction.model

import androidx.appfunctions.AppFunctionSerializable

/**
 * Privacy-safe summary of a bangumi item (anime or Japanese drama).
 *
 * 番剧（新番动画或日剧）隐私脱敏摘要，不包含服务器地址、封面 URL 或本地路径。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BangumiSummary(
    /** Unique UUID string of the bangumi. / 番剧唯一 UUID 字符串。 */
    val bangumiId: String,
    /** Original title (usually Japanese). / 番剧原标题（通常为日文）。 */
    val name: String,
    /** Localized Chinese title if available, otherwise empty. / 番剧中文译名，无则为空字符串。 */
    val nameCn: String,
    /** Synopsis text of the bangumi. / 番剧简介。 */
    val summary: String,
    /** Category code: 2 = Anime, 6 = Japanese Drama. / 分类编码：2=新番动画，6=日剧。 */
    val type: Int,
    /** Premiere air date string (e.g. yyyy-MM-dd). / 首播日期字符串。 */
    val airDate: String,
    /** Broadcast weekday index (1 = Monday .. 7 = Sunday, 0 = unknown). / 放送星期索引（1=周一..7=周日，0=未知）。 */
    val airWeekday: Int,
    /** Total number of planned episodes. / 总集数。 */
    val totalEpisodes: Int,
    /** Favorite status code (0=none, 1=wish, 2=watched, 3=watching, 4=on hold, 5=dropped). / 收藏状态编码（0=未收藏，1=想看，2=看过，3=在看，4=搁置，5=抛弃）。 */
    val favoriteStatus: Int,
    /** Bilingual human-readable favorite status label. / 中英双语收藏状态说明。 */
    val favoriteStatusLabel: String,
    /** Number of unwatched aired episodes for the current user. / 当前用户未观看已放送集数。 */
    val unwatchedCount: Int,
)

/**
 * Paginated result returned by `searchBangumi`.
 *
 * `searchBangumi` 返回的分页搜索结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BangumiSearchResult(
    /** Normalized search keyword used for the query. / 实际执行查询的归一化关键词。 */
    val query: String,
    /** 1-based page number returned. / 当前返回的页码（从 1 开始）。 */
    val page: Int,
    /** Maximum number of items requested per page. / 本页请求条数上限。 */
    val count: Int,
    /** Total matched bangumi count reported by server or local cache. / 服务端或本地缓存报告的总匹配条数。 */
    val total: Int,
    /** Whether more pages are available after this page. / 是否存在下一页。 */
    val hasMore: Boolean,
    /** True when served from Room local cache due to network failure or timeout. / 断网或超时降级自 Room 本地缓存时为 true。 */
    val fromCache: Boolean,
    /** Matched bangumi summaries on this page. / 当前页匹配的番剧摘要列表。 */
    val items: List<BangumiSummary>,
)

/**
 * Result returned by `getOnAirList`.
 *
 * `getOnAirList` 返回的当前在播列表结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class OnAirListResult(
    /** Category code: 2 = Anime, 6 = Japanese Drama. / 分类编码：2=新番动画，6=日剧。 */
    val type: Int,
    /** Bilingual category label. / 中英双语分类标签。 */
    val typeLabel: String,
    /** Total number of on-air items returned. / 返回的在播番剧总数。 */
    val totalCount: Int,
    /** True when served from Room local cache due to network failure or timeout. / 断网或超时降级自 Room 本地缓存时为 true。 */
    val fromCache: Boolean,
    /** Currently airing bangumi summaries. / 当前在播番剧摘要列表。 */
    val items: List<BangumiSummary>,
)

/**
 * Result returned by `getMyFavorites`.
 *
 * `getMyFavorites` 返回的用户收藏列表结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class FavoriteListResult(
    /** Queried favorite status filter (0=all, 1=wish, 2=watched, 3=watching, 4=on hold, 5=dropped). / 查询的收藏状态筛选（0=全部，1=想看，2=看过，3=在看，4=搁置，5=抛弃）。 */
    val status: Int,
    /** Bilingual label of the queried status filter. / 查询收藏状态筛选的中英双语标签。 */
    val statusLabel: String,
    /** Total matching favorites before applying `limit`. / 应用 `limit` 之前的收藏总数。 */
    val totalCount: Int,
    /** Number of items included in `items`. / `items` 实际返回条数。 */
    val returnedCount: Int,
    /** True when served from Room local cache due to network failure or timeout. / 断网或超时降级自 Room 本地缓存时为 true。 */
    val fromCache: Boolean,
    /** Favorite bangumi summaries. / 收藏番剧摘要列表。 */
    val items: List<BangumiSummary>,
)

/**
 * Detailed metadata of a single bangumi item without any host or URL fields.
 *
 * 单部番剧的详情元信息（不含服务器地址或封面 URL）。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BangumiDetailInfo(
    /** Unique UUID string of the bangumi. / 番剧唯一 UUID 字符串。 */
    val bangumiId: String,
    /** Original title (usually Japanese). / 番剧原标题（通常为日文）。 */
    val name: String,
    /** Localized Chinese title if available, otherwise empty. / 番剧中文译名，无则为空字符串。 */
    val nameCn: String,
    /** Synopsis text of the bangumi. / 番剧简介。 */
    val summary: String,
    /** Category code: 2 = Anime, 6 = Japanese Drama. / 分类编码：2=新番动画，6=日剧。 */
    val type: Int,
    /** Bilingual category label. / 中英双语分类标签。 */
    val typeLabel: String,
    /** Premiere air date string (e.g. yyyy-MM-dd). / 首播日期字符串。 */
    val airDate: String,
    /** Broadcast weekday index (1 = Monday .. 7 = Sunday, 0 = unknown). / 放送星期索引（1=周一..7=周日，0=未知）。 */
    val airWeekday: Int,
    /** Total number of planned episodes. / 总集数。 */
    val totalEpisodes: Int,
    /** Favorite status code (0=none, 1=wish, 2=watched, 3=watching, 4=on hold, 5=dropped). / 收藏状态编码（0=未收藏，1=想看，2=看过，3=在看，4=搁置，5=抛弃）。 */
    val favoriteStatus: Int,
    /** Bilingual favorite status label. / 中英双语收藏状态说明。 */
    val favoriteStatusLabel: String,
    /** Number of unwatched aired episodes for the current user. / 当前用户未观看已放送集数。 */
    val unwatchedCount: Int,
)

/**
 * Watch progress and offline download summary for a single episode.
 *
 * 单集剧集的观看进度与离线下载状态摘要（不含任何视频 URL 或本地路径）。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class EpisodeSummary(
    /** Unique UUID string of the episode. / 剧集唯一 UUID 字符串。 */
    val episodeId: String,
    /** 1-based episode number. / 剧集集号。 */
    val episodeNo: Int,
    /** Original episode title. / 剧集原标题。 */
    val name: String,
    /** Localized Chinese episode title if available, otherwise empty. / 剧集中文标题，无则为空字符串。 */
    val nameCn: String,
    /** Air date string for this episode. / 本集放送日期。 */
    val airDate: String,
    /** Formatted duration string if known. / 本集时长字符串（未知则为空）。 */
    val duration: String,
    /** Whether this episode has aired and is eligible for playback. / 是否已放送（可播放）。 */
    val aired: Boolean,
    /** Whether the current user has any watch progress record for this episode. / 当前用户是否已有本集观看记录。 */
    val watched: Boolean,
    /** Watch progress percentage clamped to 0..100. / 观看进度百分比（0..100）。 */
    val watchedPercent: Int,
    /** Last recorded watch position in seconds. / 最近记录的观看位置（秒）。 */
    val lastWatchPositionSeconds: Int,
    /** Whether playback of this episode is considered finished. / 是否已看完本集。 */
    val isFinished: Boolean,
    /** Local download status name (NOT_STARTED, PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED). / 本地下载状态名称。 */
    val downloadStatus: String,
    /** Local download progress percentage clamped to 0..100. / 本地下载进度百分比（0..100）。 */
    val downloadProgressPercent: Int,
)

/**
 * Result returned by `getBangumiDetail`.
 *
 * `getBangumiDetail` 返回的番剧详情、剧集进度与推荐续播集聚合结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class BangumiDetailResult(
    /** Core metadata of the bangumi. / 番剧核心元信息。 */
    val bangumi: BangumiDetailInfo,
    /** Episodes ordered by ascending episode number. / 按集号升序排列的剧集摘要列表。 */
    val episodes: List<EpisodeSummary>,
    /** Count of episodes that have aired. / 已放送集数。 */
    val airedEpisodeCount: Int,
    /** Count of episodes downloaded locally with COMPLETED status. / 已离线下载完成的集数。 */
    val downloadedEpisodeCount: Int,
    /** Recommended episode UUID to resume playback, or null if no aired episode exists. / 推荐续播剧集 UUID（无已放送集时为 null）。 */
    val recommendedResumeEpisodeId: String?,
    /** Recommended episode number to resume playback, or null if no aired episode exists. / 推荐续播剧集集号（无已放送集时为 null）。 */
    val recommendedResumeEpisodeNo: Int?,
    /** True when served from Room local cache due to network failure or timeout. / 断网或超时降级自 Room 本地缓存时为 true。 */
    val fromCache: Boolean,
)

/**
 * Privacy-safe summary of a local offline download task.
 *
 * 本地离线下载任务脱敏摘要（严禁暴露本地文件路径、临时路径或 SAF URI）。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class DownloadTaskSummary(
    /** Unique UUID string of the episode. / 剧集唯一 UUID 字符串。 */
    val episodeId: String,
    /** Unique UUID string of the parent bangumi. / 所属番剧唯一 UUID 字符串。 */
    val bangumiId: String,
    /** Original bangumi title. / 番剧原标题。 */
    val bangumiName: String,
    /** Localized Chinese bangumi title if available. / 番剧中文译名。 */
    val bangumiNameCn: String,
    /** Episode number. / 剧集集号。 */
    val episodeNo: Int,
    /** Original episode title. / 剧集原标题。 */
    val episodeName: String,
    /** Localized Chinese episode title if available. / 剧集中文标题。 */
    val episodeNameCn: String,
    /** Task status name (PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED, NOT_STARTED). / 下载任务状态名称。 */
    val status: String,
    /** Bytes downloaded so far. / 已下载字节数。 */
    val downloadedBytes: Long,
    /** Total expected bytes (0 if unknown). / 预期总字节数（未知为 0）。 */
    val totalBytes: Long,
    /** Download progress percentage clamped to 0..100. / 下载进度百分比（0..100）。 */
    val progressPercent: Int,
    /** Last update timestamp in epoch milliseconds. / 最近更新时间（毫秒时间戳）。 */
    val updatedAtEpochMs: Long,
)

/**
 * Result returned by `getDownloadTasks`.
 *
 * `getDownloadTasks` 返回的离线下载任务清单与汇总统计。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class DownloadTaskListResult(
    /** Applied status filter (ALL, PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED). / 生效的状态筛选值。 */
    val statusFilter: String,
    /** Total number of tasks returned after filtering. / 筛选后返回的任务总数。 */
    val totalCount: Int,
    /** Number of COMPLETED tasks in the returned list. / 返回列表中已完成下载的任务数。 */
    val completedCount: Int,
    /** Number of active (PENDING or DOWNLOADING) tasks in the returned list. / 返回列表中排队中或下载中的任务数。 */
    val activeCount: Int,
    /** Filtered download task summaries. / 筛选后的下载任务摘要列表。 */
    val items: List<DownloadTaskSummary>,
)

/**
 * Result returned by `openBangumiDetail`.
 *
 * `openBangumiDetail` 前台拉起番剧详情页的确认结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class OpenBangumiDetailResult(
    /** True only after MainActivity was confirmed resumed in foreground. / 仅在确认 MainActivity 已进入前台 onResume 后为 true。 */
    val opened: Boolean,
    /** UUID string of the opened bangumi. / 已打开的番剧 UUID 字符串。 */
    val bangumiId: String,
    /** Display title of the opened bangumi. / 已打开的番剧展示标题。 */
    val title: String,
)

/**
 * Result returned by `playBangumiEpisode`.
 *
 * `playBangumiEpisode` 前台拉起播放页播放或续播剧集的确认结果。
 */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class PlayEpisodeResult(
    /** True only after VideoPlayerActivity was confirmed resumed in foreground. / 仅在确认 VideoPlayerActivity 已进入前台 onResume 后为 true。 */
    val launched: Boolean,
    /** UUID string of the parent bangumi. / 所属番剧 UUID 字符串。 */
    val bangumiId: String,
    /** UUID string of the episode being played. / 起播剧集 UUID 字符串。 */
    val episodeId: String,
    /** Episode number being played. / 起播剧集集号。 */
    val episodeNo: Int,
    /** Display title of the episode being played. / 起播剧集展示标题。 */
    val episodeTitle: String,
    /** Previously recorded watch progress percentage (0..100). / 已有观看进度百分比（0..100）。 */
    val resumedFromPercent: Int,
    /** True if a completed local offline download is available for this episode. / 本集已离线下载完成可用于本地起播时为 true。 */
    val offlineLocalPlayback: Boolean,
)
