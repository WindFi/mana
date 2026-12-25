package me.sunzheng.mana.appfunction.service

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionIntValueConstraint
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import androidx.appfunctions.AppFunctionStringValueConstraint
import dagger.hilt.android.EntryPointAccessors
import me.sunzheng.mana.appfunction.di.ManaAppFunctionEntryPoint
import me.sunzheng.mana.appfunction.domain.ManaAppFunctionHandler
import me.sunzheng.mana.appfunction.model.BangumiDetailResult
import me.sunzheng.mana.appfunction.model.BangumiSearchResult
import me.sunzheng.mana.appfunction.model.DownloadTaskListResult
import me.sunzheng.mana.appfunction.model.FavoriteListResult
import me.sunzheng.mana.appfunction.model.OnAirListResult
import me.sunzheng.mana.appfunction.model.OpenBangumiDetailResult
import me.sunzheng.mana.appfunction.model.PlayEpisodeResult

/**
 * Entry point service exposing Mana's 7 read-only and foreground-launch AppFunctions.
 *
 * 向 Android 系统 AI 助手暴露 Mana 首批 7 个 AppFunction（5 个只读查询 + 2 个前台唤起），
 * 由 KSP 生成具体实现类 `ManaAppFunctionService`。
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@AppFunctionServiceEntryPoint(
    serviceName = "ManaAppFunctionService",
    appFunctionXmlFileName = "mana_app_functions",
)
abstract class BaseManaAppFunctionService : AppFunctionService() {

    private val handler: ManaAppFunctionHandler by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            ManaAppFunctionEntryPoint::class.java,
        ).handler()
    }

    /**
     * Search anime and Japanese drama catalog by keyword with pagination.
     * Falls back to local Room cache (`fromCache = true`) when offline.
     *
     * 按关键词分页搜索番剧与日剧目录；断网或超时时自动降级返回本地 Room 缓存（`fromCache = true`）。
     *
     * @param query Non-blank search keyword matching Japanese title, Chinese title, or summary. / 非空搜索关键词，匹配原标题、中文名或简介。
     * @param page Optional 1-based page number; defaults to 1 when omitted. / 可选页码（从 1 开始），省略时默认为 1。
     * @param count Optional page size in range 1..50; defaults to 20 when omitted. / 可选每页条数（1..50），省略时默认为 20。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchBangumi(
        query: String,
        page: Int? = null,
        count: Int? = null,
    ): BangumiSearchResult = handler.searchBangumi(query = query, page = page, count = count)

    /**
     * List currently airing anime or Japanese drama titles.
     * Falls back to local Room cache (`fromCache = true`) when offline.
     *
     * 获取当前在播的新番动画或日剧列表；断网或超时时自动降级返回本地 Room 缓存（`fromCache = true`）。
     *
     * @param type Optional category code: 2 = Anime, 6 = Japanese Drama; defaults to 2 when omitted. / 可选分类编码：2=新番动画，6=日剧；省略时默认为 2。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getOnAirList(
        @AppFunctionIntValueConstraint(enumValues = [2, 6])
        type: Int? = null,
    ): OnAirListResult = handler.getOnAirList(type = type)

    /**
     * List the signed-in user's favorite bangumi titles filtered by watch status.
     * Falls back to local Room cache (`fromCache = true`) when offline.
     *
     * 获取当前登录用户的收藏番剧列表；断网或超时时自动降级返回本地 Room 缓存（`fromCache = true`）。
     *
     * @param status Optional status filter: 0=all, 1=wish, 2=watched, 3=watching, 4=on hold, 5=dropped; defaults to 0. / 可选收藏状态筛选：0=全部，1=想看，2=看过，3=在看，4=搁置，5=抛弃；省略时默认为 0。
     * @param limit Optional maximum items to return (1..100); defaults to 50. / 可选返回条数上限（1..100），省略时默认为 50。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getMyFavorites(
        @AppFunctionIntValueConstraint(enumValues = [0, 1, 2, 3, 4, 5])
        status: Int? = null,
        limit: Int? = null,
    ): FavoriteListResult = handler.getMyFavorites(status = status, limit = limit)

    /**
     * Get detailed metadata, episode watch progress, offline download status, and recommended resume episode for a bangumi.
     * Call `searchBangumi`, `getOnAirList`, or `getMyFavorites` first to obtain `bangumiId`.
     *
     * 获取指定番剧的详情元信息、剧集观看进度、离线下载状态及推荐续播集。
     * 调用前请先通过搜索、在播或收藏列表获取 `bangumiId`。
     *
     * @param bangumiId Valid UUID string of the target bangumi. / 目标番剧的合法 UUID 字符串。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getBangumiDetail(
        bangumiId: String,
    ): BangumiDetailResult = handler.getBangumiDetail(bangumiId = bangumiId)

    /**
     * Query local offline download tasks without exposing file paths or SAF URIs.
     * Still requires a configured server host and valid login session.
     *
     * 查询本地离线下载任务进度与统计（不暴露本地路径与 SAF URI）；仍需通过服务器配置与登录态门禁。
     *
     * @param statusFilter Optional status filter: ALL, PENDING, DOWNLOADING, PAUSED, COMPLETED, FAILED; defaults to ALL. / 可选状态筛选：ALL、PENDING、DOWNLOADING、PAUSED、COMPLETED、FAILED；省略时默认为 ALL。
     * @param bangumiId Optional UUID string to filter downloads for a specific bangumi. / 可选番剧 UUID 字符串，用于筛选指定番剧的下载任务。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun getDownloadTasks(
        @AppFunctionStringValueConstraint(
            enumValues = ["ALL", "PENDING", "DOWNLOADING", "PAUSED", "COMPLETED", "FAILED"],
        )
        statusFilter: String? = null,
        bangumiId: String? = null,
    ): DownloadTaskListResult = handler.getDownloadTasks(
        statusFilter = statusFilter,
        bangumiId = bangumiId,
    )

    /**
     * Open the bangumi detail screen in Mana's foreground UI after confirming the bangumi exists.
     * Throws a permission-required error if Android blocks background Activity launch.
     *
     * 校验番剧存在后前台拉起 Mana 番剧详情页；若系统限制后台启动 Activity 则严格报错。
     *
     * @param bangumiId Valid UUID string of the bangumi to open. / 待打开番剧的合法 UUID 字符串。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun openBangumiDetail(
        bangumiId: String,
    ): OpenBangumiDetailResult = handler.openBangumiDetail(bangumiId = bangumiId)

    /**
     * Launch Mana's video player for an aired episode by `episodeId`, `episodeNo`, or automatic resume.
     * When offline, playback is allowed only for episodes whose local download status is COMPLETED.
     * Throws a permission-required error if Android blocks background Activity launch.
     *
     * 拉起 Mana 播放器播放或续播已放送剧集（支持按 `episodeId`、`episodeNo` 或自动续播）。
     * 离线状态下仅允许播放本地已下载完成（COMPLETED）的剧集；后台启动受限时严格报错。
     *
     * @param bangumiId Valid UUID string of the target bangumi. / 目标番剧的合法 UUID 字符串。
     * @param episodeId Optional UUID string of a specific episode to play. / 可选指定剧集 UUID 字符串。
     * @param episodeNo Optional 1-based episode number to play. / 可选指定剧集集号（从 1 开始）。
     * @param resumeLatest Optional flag to auto-select the resume episode when no episode is specified; defaults to true. / 未指定剧集时是否自动续播最近进度或下一集；省略时默认为 true。
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun playBangumiEpisode(
        bangumiId: String,
        episodeId: String? = null,
        episodeNo: Int? = null,
        resumeLatest: Boolean? = null,
    ): PlayEpisodeResult = handler.playBangumiEpisode(
        bangumiId = bangumiId,
        episodeId = episodeId,
        episodeNo = episodeNo,
        resumeLatest = resumeLatest,
    )
}
