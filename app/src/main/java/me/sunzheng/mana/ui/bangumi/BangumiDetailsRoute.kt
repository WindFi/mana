package me.sunzheng.mana.ui.bangumi

import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.sunzheng.mana.R
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.ui.DownloadManagerActivity
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.home.bangumi.BangumiDetailsUiState
import me.sunzheng.mana.home.bangumi.BangumiDetailsViewModel
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.ui.download.DownloadPathDialogHost
import me.sunzheng.mana.ui.download.DownloadPermissionUi
import me.sunzheng.mana.ui.download.rememberDownloadPathController
import me.sunzheng.mana.ui.home.readJaFirst
import java.util.UUID

/**
 * 详情页共享元素的「首帧数据」缓存（进程级、有界、只存实体，不持 Context）。
 *
 * 列表页点击时先把被点条目放进这里，详情页在**第一帧**就能画出与列表同一个 `bangumi-cover-{id}`
 * 的封面，共享元素动画才有起点与终点；随后本地库 / 网络结果覆盖它。若不这样做，详情页要等
 * ViewModel 读完库才有封面，共享元素动画会退化为普通转场（TC-059）。
 */
internal object BangumiPreviewCache {

    private const val MAX_ENTRIES = 8

    private val entries = object : LinkedHashMap<String, BangumiEntity>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BangumiEntity>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun remember(entity: BangumiEntity) {
        entries[entity.id.toString()] = entity
    }

    @Synchronized
    fun peek(bangumiId: String): BangumiEntity? = entries[bangumiId]
}

/**
 * 详情页路由宿主（T4）：把 ViewModel 状态、存储预检对话框族、播放器与管理页跳转接到
 * 纯展示的 [BangumiDetailsScreen]。
 *
 * - 下载对话框**复用** T3 的 `DownloadPathUi` / `DownloadPermissionUi`，本文件不复制任何
 *   路径判定、权限判定或自愈策略；
 * - 「下载管理」是从「我的」页移来的次入口：只 `startActivity(DownloadManagerActivity)`，
 *   不改变通知 `PendingIntent` 契约；
 * - 播放仍由 `VideoPlayerActivity` 宿主承载（架构 12 节，未变）。
 */
@Composable
fun BangumiDetailsRoute(
    bangumiId: String,
    onBack: () -> Unit,
    viewModel: BangumiDetailsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // 「日文优先」偏好与首页同源；回到前台重读，无需杀进程即可生效。
    var jaFirst by remember { mutableStateOf(readJaFirst(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        jaFirst = readJaFirst(context)
        viewModel.onResume()
    }

    val downloadPathController = rememberDownloadPathController(gateway = viewModel.downloadGateway)
    val notificationPermissionRequester =
        DownloadPermissionUi.rememberNotificationPermissionRequester()
    DownloadPathDialogHost(controller = downloadPathController)

    val uuid = remember(bangumiId) {
        runCatching { UUID.fromString(bangumiId) }.getOrNull()
    }
    LaunchedEffect(uuid) {
        if (uuid != null) viewModel.start(uuid)
    }

    // 快速连点保护：一次点击到播放器 onCreate 之间不再重复拉起（TC-061 / TC-104）。
    var lastNavigationAt by remember { mutableLongStateOf(0L) }
    fun openPlayer(episode: EpisodeUi) {
        if (!episode.aired) return
        val bangumi = state.bangumi ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavigationAt < NAVIGATION_THROTTLE_MS) return
        lastNavigationAt = now
        val position = state.episodes
            .indexOfFirst { it.id == episode.id }
            .coerceAtLeast(0)
        context.startActivity(
            VideoPlayerActivity.newInstance(
                context = context,
                bangumiId = bangumi.id,
                episodeId = episode.id,
                position = position,
            ),
        )
    }

    fun onDownloadClick(episode: EpisodeUi) {
        if (!episode.aired) return
        val status = episode.download?.status ?: DownloadStatus.NOT_STARTED
        when (status) {
            // 完成态点击播放本地文件（与基线 `EpisodeDownloadButton` 的播放语义一致）。
            DownloadStatus.COMPLETED -> openPlayer(episode)

            // 排队 / 下载中 / 失败重试前的暂停与恢复只切状态，不再做存储预检。
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING ->
                viewModel.toggleDownload(episode.id)

            DownloadStatus.PAUSED, DownloadStatus.FAILED, DownloadStatus.NOT_STARTED -> {
                notificationPermissionRequester()
                val remaining = episode.download
                    ?.takeIf { it.totalBytes > 0L }
                    ?.let { (it.totalBytes - it.downloadedBytes).coerceAtLeast(0L) }
                    ?: 0L
                downloadPathController.runWithPrecheck(remaining) {
                    viewModel.toggleDownload(episode.id)
                }
            }
        }
    }

    // 首帧用点击时缓存下来的实体渲染封面 / 标题，保证共享元素动画在数据加载前就开始；
    // 本地库与网络结果回来后会覆盖这份预览（收藏状态以库里的为准）。
    val preview = remember(bangumiId) { BangumiPreviewCache.peek(bangumiId) }
    val displayState = when {
        uuid == null -> BangumiDetailsUiState(
            bangumiId = bangumiId,
            errorMessage = stringResource(R.string.compose_detail_load_failed),
        )

        state.bangumi == null && preview != null -> state.copy(
            bangumi = preview,
            isLoading = state.isLoading || !state.hasContent,
        )

        else -> state
    }

    BangumiDetailsScreen(
        state = displayState,
        jaFirst = jaFirst,
        onBack = onBack,
        onDownloadManagerClick = {
            context.startActivity(Intent(context, DownloadManagerActivity::class.java))
        },
        onFavoriteStatusChange = viewModel::selectFavoriteStatus,
        onSummaryToggle = viewModel::toggleSummaryExpanded,
        onRetry = viewModel::retry,
        onEpisodeClick = ::openPlayer,
        onDownloadClick = ::onDownloadClick,
    )
}

private const val NAVIGATION_THROTTLE_MS = 500L
