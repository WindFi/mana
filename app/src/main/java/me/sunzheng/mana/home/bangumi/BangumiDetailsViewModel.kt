package me.sunzheng.mana.home.bangumi

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.map
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.database.BangumiAndFavorites
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.model.EpisodeDownloadRequest
import me.sunzheng.mana.home.main.BangumiRepository
import me.sunzheng.mana.ui.download.DownloadPathGateway
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named

/** 已放送的集才可播放 / 下载（基线 `EpisodeAdapter.EPISODE_STATUS_AIRED`）。 */
internal const val EPISODE_STATUS_AIRED = 2L

/**
 * 选集名称的「日文优先」最终判定（纯函数，JVM 单测直接覆盖）。
 *
 * 对位 `workdoc/reference/004-home.bangumi` 记录的 ja_first 规则：
 * 1. 应用 / 系统语言是日文 ⇒ 显示 `name`（日文名），与「日文优先」开关无关；
 * 2. 否则由「日文优先」开关决定；
 * 3. 名称一侧为空时回退另一侧（由 [me.sunzheng.mana.ui.bangumi.episodeTitle] 完成）。
 *
 * 语言取自 Compose 当前的 Configuration（而不是偏好里缓存的值）：`MainActivity` 声明了
 * `configChanges=locale`，切换语言不会重建 Activity，缓存的判定会停在旧语言。
 */
internal fun prefersJapaneseName(appLanguage: String?, jaFirst: Boolean): Boolean =
    jaFirst || appLanguage.equals("ja", ignoreCase = true)

/** 一集的下载态（对应 `EpisodeDownloadButton` 的中心图标 + 外环）。 */
@Immutable
data class EpisodeDownloadUi(
    val status: DownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

/**
 * 选集网格的一集。
 *
 * 只承载**展示所需**的不可变字段；原始 `EpisodeEntity` 留在 ViewModel 内部，避免把 Room 的
 * 可变实体带进 Composition（架构 13.1）。
 */
@Immutable
data class EpisodeUi(
    val id: UUID,
    /** 集号；详情选集按它倒序、播放页选集按它升序。 */
    val episodeNo: Int = 0,
    val numberLabel: String,
    val name: String?,
    val nameCn: String?,
    val airDate: String,
    val aired: Boolean,
    val watched: Boolean,
    /** 0 表示没有观看进度；有进度时至少 1，与基线 `ProgressBar` 的 `max(1)` 语义一致。 */
    val watchedPercent: Int,
    val isCurrent: Boolean,
    val download: EpisodeDownloadUi? = null,
    /** 选集行 128×96 缩略图（原始 URL，展示时再按 host 补全）；空 URL 由占位块兜底。 */
    val thumbnailUrl: String? = null,
    /** 服务端下发的缩略图主色，用于占位块（TC-010）。 */
    val thumbnailColor: String? = null,
)

/**
 * 详情页不可变 UiState。
 *
 * - [episodes] 按集数**倒序**（与基线 `sortedBy(episodeNo).reversed()` 一致）；
 * - [errorMessage] 非空表示最近一次加载失败，但不清空已有内容（架构 14 节）；
 * - [summaryExpanded] 是简介展开 / 折叠状态（设计稿新增，旋转后仍需保持）。
 */
@Immutable
data class BangumiDetailsUiState(
    val bangumiId: String = "",
    val bangumi: BangumiEntity? = null,
    val favoriteStatus: Int = 0,
    val episodes: List<EpisodeUi> = emptyList(),
    val summaryExpanded: Boolean = false,
    val isLoading: Boolean = false,
    val isFavoriteUpdating: Boolean = false,
    val errorMessage: String? = null,
) {
    /** 首屏没有任何可展示内容（用于区分「空 / 错误」与「有内容 + 提示」）。 */
    val hasContent: Boolean
        get() = bangumi != null || episodes.isNotEmpty()

    val isEmpty: Boolean
        get() = bangumi != null && episodes.isEmpty() && !isLoading && errorMessage == null

    /** 集数标签的分母：优先服务端总集数，缺失时回落到已加载集数。 */
    val totalEpisodes: Int
        get() = bangumi?.eps?.takeIf { it > 0 } ?: episodes.size
}

/**
 * 把「集列表 + 下载任务」归约为网格行：纯函数，JVM 单测直接覆盖。
 *
 * - 倒序：与基线一致，最新一集在最前；
 * - 看过态：`watchProgress != null` 即视为看过（基线以进度条是否可见表达同一语义）；
 * - 当前集：观看时间最晚的一集（`lastWatchTime` 最大），无进度时不设当前集。
 */
internal fun buildEpisodeUiList(
    rows: List<EpisodeAndWatchprogress>,
    downloadTasks: Map<UUID, DownloadTaskEntity>,
): List<EpisodeUi> {
    val currentEpisodeId = rows.asSequence()
        .filter { it.watchProgress != null }
        .maxByOrNull { it.watchProgress?.lastWatchTime ?: 0f }
        ?.episodeEntity
        ?.id
    return rows
        .sortedByDescending { it.episodeEntity.episodeNo }
        .map { row ->
            val entity = row.episodeEntity
            val progress = row.watchProgress
            val task = downloadTasks[entity.id]
            EpisodeUi(
                id = entity.id,
                episodeNo = entity.episodeNo,
                numberLabel = entity.episodeNo.toString(),
                name = entity.name,
                nameCn = entity.nameCn,
                airDate = entity.airdate.orEmpty(),
                aired = entity.status == EPISODE_STATUS_AIRED,
                watched = progress != null,
                watchedPercent = progress
                    ?.let { ((it.percentage * 100f).toInt()).coerceIn(1, 100) }
                    ?: 0,
                isCurrent = entity.id == currentEpisodeId,
                thumbnailUrl = entity.thumbnailImage?.url ?: entity.thumbnail,
                thumbnailColor = entity.thumbnailImage?.dominantColor ?: entity.thumbnailColor,
                download = task?.let {
                    EpisodeDownloadUi(
                        status = DownloadStatus.fromCode(it.status),
                        downloadedBytes = it.downloadedBytes,
                        totalBytes = it.totalBytes,
                    )
                },
            )
        }
}

/** 集列表资源（正常流 / 空结果 / 网络异常）的归约。 */
internal fun reduceDetailsEpisodes(
    previous: BangumiDetailsUiState,
    resource: Resource<List<EpisodeAndWatchprogress>>,
    downloadTasks: Map<UUID, DownloadTaskEntity>,
): BangumiDetailsUiState {
    val data = resource.data
    return when (resource.code) {
        Status.LOADING -> previous.copy(
            episodes = if (!data.isNullOrEmpty()) {
                buildEpisodeUiList(data, downloadTasks)
            } else {
                previous.episodes
            },
            isLoading = previous.episodes.isEmpty(),
            errorMessage = null,
        )

        Status.SUCCESS -> previous.copy(
            episodes = buildEpisodeUiList(data.orEmpty(), downloadTasks),
            isLoading = false,
            errorMessage = null,
        )

        Status.ERROR -> previous.copy(
            episodes = if (!data.isNullOrEmpty()) {
                buildEpisodeUiList(data, downloadTasks)
            } else {
                previous.episodes
            },
            isLoading = false,
            errorMessage = resource.message,
        )
    }
}

/** 下载任务流（Room）的归约：只更新每集的下载字段，不重建整张表。 */
internal fun reduceDownloadTasks(
    previous: BangumiDetailsUiState,
    downloadTasks: Map<UUID, DownloadTaskEntity>,
): BangumiDetailsUiState = previous.copy(
    episodes = previous.episodes.map { episode ->
        val task = downloadTasks[episode.id]
        episode.copy(
            download = task?.let {
                EpisodeDownloadUi(
                    status = DownloadStatus.fromCode(it.status),
                    downloadedBytes = it.downloadedBytes,
                    totalBytes = it.totalBytes,
                )
            },
        )
    },
)

/** 「番剧 + 收藏」本地查询的归约；无记录（尚未落库）时保持原状态。 */
internal fun reduceBangumiAndFavorite(
    previous: BangumiDetailsUiState,
    data: BangumiAndFavorites?,
): BangumiDetailsUiState = if (data == null) {
    previous
} else {
    previous.copy(
        bangumi = data.entity,
        favoriteStatus = data.state.status,
    )
}

/** Pure re-entry guard for 2a-A favorite status selection. */
internal fun shouldAcceptFavoriteStatusUpdate(
    isFavoriteUpdating: Boolean,
    previousStatus: Int,
    requestedStatus: Int,
): Boolean = !isFavoriteUpdating && requestedStatus != previousStatus

/**
 * Reduces favorite status updates using 2a-A semantics:
 * - LOADING keeps [previousStatus] while flagging `isFavoriteUpdating = true`;
 * - SUCCESS switches to server-confirmed `resource.data` (falling back to [requestedStatus]);
 * - ERROR retains [previousStatus] and exposes the error message.
 */
internal fun reduceFavoriteState(
    previous: BangumiDetailsUiState,
    previousStatus: Int,
    requestedStatus: Int,
    resource: Resource<Int>,
): BangumiDetailsUiState = when (resource.code) {
    Status.LOADING -> previous.copy(
        favoriteStatus = previousStatus,
        isFavoriteUpdating = true,
        errorMessage = null,
    )

    Status.SUCCESS -> previous.copy(
        favoriteStatus = resource.data ?: requestedStatus,
        isFavoriteUpdating = false,
        errorMessage = null,
    )

    Status.ERROR -> previous.copy(
        favoriteStatus = previousStatus,
        isFavoriteUpdating = false,
        errorMessage = resource.message,
    )
}

/**
 * 详情页 ViewModel（T4）：集列表 / 收藏 / 下载状态三条流归约为 [BangumiDetailsUiState]。
 *
 * 旧 `BangumiDetailsFragment` 仍在使用的方法（`fetchEpisodeList` / `queryBangumiAndFavorite` /
 * `updateBangumiFavoriteState` / `observeDownloadTasks` / `ensureDownloadsInitialized` /
 * `reconcileDownloads` / `toggleDownload(episode, bangumi)`）全部保留，语义不变；本单只新增
 * Compose 侧入口，不退场旧 API（旧页面文件留在 `main`，改写归 T7）。
 */
/**
 * Pure helper deciding whether a debounced local-media discovery scan should run.
 */
internal fun shouldTriggerLocalDiscovery(
    previousKey: String?,
    previousAtMs: Long,
    currentKey: String,
    nowMs: Long,
    force: Boolean,
    debounceMs: Long = BangumiDetailsViewModel.DISCOVERY_DEBOUNCE_MS,
): Boolean {
    if (force) return true
    if (previousKey != currentKey) return true
    return nowMs - previousAtMs >= debounceMs
}

internal fun buildLocalDiscoveryKey(
    bangumiId: UUID,
    storageRootUri: String?,
    episodeIds: List<UUID>,
): String = buildString {
    append(bangumiId)
    append('|')
    append(storageRootUri.orEmpty())
    append('|')
    append(episodeIds.size)
    append('|')
    episodeIds.sortedBy { it.toString() }.forEach {
        append(it)
        append(',')
    }
}

@HiltViewModel
class BangumiDetailsViewModel @Inject constructor(
    private val repository: BangumiRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadPathGateway: DownloadPathGateway,
    @Named("userName") private val userName: String,
) : ViewModel() {

    companion object {
        internal const val DISCOVERY_DEBOUNCE_MS = 2_000L
    }

    private val _uiState = MutableStateFlow(BangumiDetailsUiState())
    val uiState: StateFlow<BangumiDetailsUiState> = _uiState.asStateFlow()

    /** 下载路径对话框族（我的页 / 详情页复用同一份实现，详情页不复制策略）。 */
    val downloadGateway: DownloadPathGateway
        get() = downloadPathGateway

    private var currentBangumiId: UUID? = null
    private var latestRows: List<EpisodeAndWatchprogress> = emptyList()
    private var latestDownloadTasks: Map<UUID, DownloadTaskEntity> = emptyMap()
    private var lastDiscoveryKey: String? = null
    private var lastDiscoveryAtMs: Long = 0L
    private var lastObservedPathRootUri: String? = null
    private var hasObservedPathConfig: Boolean = false

    private var loadJob: Job? = null
    private var downloadJob: Job? = null
    private var favoriteJob: Job? = null
    private var bangumiJob: Job? = null
    private var pathConfigJob: Job? = null

    /**
     * 进入详情（幂等）：同一番剧不重复订阅；换番剧时取消旧的集 / 下载订阅。
     *
     * 本地库读取调度器由 `BangumiRepository.loadFromDbDispatcher` 固定为 IO（架构 13.3），
     * 本方法不把 Room 查询带回主线程。
     */
    fun start(bangumiId: UUID) {
        if (currentBangumiId == bangumiId && loadJob?.isActive == true) return
        currentBangumiId = bangumiId
        latestRows = emptyList()
        latestDownloadTasks = emptyMap()
        lastDiscoveryKey = null
        lastDiscoveryAtMs = 0L
        hasObservedPathConfig = false
        lastObservedPathRootUri = null
        _uiState.value = BangumiDetailsUiState(
            bangumiId = bangumiId.toString(),
            isLoading = true,
        )
        loadJob?.cancel()
        downloadJob?.cancel()
        pathConfigJob?.cancel()
        observeDownloads(bangumiId)
        observePathConfig(bangumiId)
        observeEpisodes(bangumiId)
        loadBangumiAndFavorite(bangumiId)
        downloadRepository.ensureInitialized()
        downloadRepository.reconcileBangumiTasks(bangumiId)
    }

    /** 回到前台: 对账下载任务并触发一次本地已下载发现 (OQ-1A). */
    fun onResume() {
        currentBangumiId?.let { bangumiId ->
            downloadRepository.reconcileBangumiTasks(bangumiId)
            triggerDiscoveryIfReady(bangumiId, force = false)
        }
    }

    /** 错误态重试：重新订阅集列表与番剧本体，保留当前下载态。 */
    fun retry() {
        val bangumiId = currentBangumiId ?: return
        _uiState.update { it.copy(isLoading = it.episodes.isEmpty(), errorMessage = null) }
        observeEpisodes(bangumiId)
    }

    fun toggleSummaryExpanded() {
        _uiState.update { it.copy(summaryExpanded = !it.summaryExpanded) }
    }

    /** Updates favorite status using 2a-A semantics with re-entry guard while syncing. */
    fun selectFavoriteStatus(status: Int) {
        val bangumiId = currentBangumiId ?: return
        val previousStatus = _uiState.value.favoriteStatus
        if (
            !shouldAcceptFavoriteStatusUpdate(
                isFavoriteUpdating = _uiState.value.isFavoriteUpdating,
                previousStatus = previousStatus,
                requestedStatus = status,
            )
        ) {
            return
        }
        _uiState.update {
            it.copy(isFavoriteUpdating = true, errorMessage = null)
        }
        favoriteJob?.cancel()
        favoriteJob = viewModelScope.launch {
            repository.updateBangumiFavrioteState(bangumiId, status, userName)
                .asFlow()
                .collect { resource ->
                    _uiState.value = reduceFavoriteState(
                        previous = _uiState.value,
                        previousStatus = previousStatus,
                        requestedStatus = status,
                        resource = resource,
                    )
                }
        }
    }

    /** Compose 侧下载点击：只做状态切换，存储预检 / 权限由详情页 Route 负责。 */
    fun toggleDownload(episodeId: UUID) {
        val bangumi = _uiState.value.bangumi ?: return
        val episode = latestRows.firstOrNull { it.episodeEntity.id == episodeId }
            ?.episodeEntity
            ?: return
        downloadRepository.enqueueOrToggle(EpisodeDownloadRequest.from(episode, bangumi))
    }

    private fun observeEpisodes(bangumiId: UUID) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.queryEpisodeList(bangumiId, EPISODE_STATUS_AIRED.toInt(), userName)
                .asFlow()
                .collect { resource ->
                    latestRows = resource.data ?: latestRows
                    _uiState.value = reduceDetailsEpisodes(
                        previous = _uiState.value,
                        resource = resource,
                        downloadTasks = latestDownloadTasks,
                    )
                    if (!resource.data.isNullOrEmpty()) {
                        triggerDiscoveryIfReady(bangumiId, force = false)
                    }
                    if (resource.code == Status.SUCCESS) {
                        loadBangumiAndFavorite(bangumiId)
                    }
                }
        }
    }

    /**
     * 番剧 + 收藏记录的一次性查询。
     *
     * 进入页面时先读一次（离线可用列表缓存过的元信息）；集列表 `SUCCESS` 后再读一次，
     * 以拿到网络刷新后的收藏状态（`queryEpisodeList` 的 `saveCallResult` 会补建收藏记录）。
     * 收藏记录尚不存在时回落到 `bangumi` 表，避免离线打开详情只有空白头图。
     */
    private fun loadBangumiAndFavorite(bangumiId: UUID) {
        bangumiJob?.cancel()
        bangumiJob = viewModelScope.launch {
            repository.queryBangumiAndFavriote(bangumiId, userName)
                .asFlow()
                .collect { data ->
                    if (data != null) {
                        _uiState.value = reduceBangumiAndFavorite(_uiState.value, data)
                        triggerDiscoveryIfReady(bangumiId, force = false)
                    } else {
                        // 尚未建立收藏记录时：离线仍可从 `bangumi` 表读到列表缓存过的元信息。
                        repository.queryBangumiById(bangumiId)
                            .asFlow()
                            .collect { entity ->
                                if (entity != null) {
                                    _uiState.update { state ->
                                        if (state.bangumi == null) {
                                            state.copy(bangumi = entity)
                                        } else {
                                            state
                                        }
                                    }
                                    triggerDiscoveryIfReady(bangumiId, force = false)
                                }
                            }
                    }
                }
        }
    }

    private fun observeDownloads(bangumiId: UUID) {
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            downloadRepository.observeTasksByBangumiId(bangumiId)
                .asFlow()
                .collect { tasks ->
                    latestDownloadTasks = tasks.orEmpty().associateBy { it.episodeId }
                    _uiState.value = reduceDownloadTasks(_uiState.value, latestDownloadTasks)
                }
        }
    }

    private fun observePathConfig(bangumiId: UUID) {
        pathConfigJob?.cancel()
        pathConfigJob = viewModelScope.launch {
            downloadRepository.pathConfig
                .asFlow()
                .collect { config ->
                    val rootUri = config.activeStorageRootUri
                    if (!hasObservedPathConfig) {
                        hasObservedPathConfig = true
                        lastObservedPathRootUri = rootUri
                        return@collect
                    }
                    if (rootUri != lastObservedPathRootUri) {
                        lastObservedPathRootUri = rootUri
                        triggerDiscoveryIfReady(bangumiId, force = true)
                    }
                }
        }
    }

    private fun triggerDiscoveryIfReady(bangumiId: UUID, force: Boolean) {
        val bangumi = _uiState.value.bangumi ?: return
        if (bangumi.id != bangumiId) return
        val episodes = latestRows.map { it.episodeEntity }
        if (episodes.isEmpty()) return
        val rootUri = downloadRepository.getPathConfig().activeStorageRootUri
        val key = buildLocalDiscoveryKey(bangumiId, rootUri, episodes.map { it.id })
        val now = System.currentTimeMillis()
        if (!shouldTriggerLocalDiscovery(lastDiscoveryKey, lastDiscoveryAtMs, key, now, force)) {
            return
        }
        lastDiscoveryKey = key
        lastDiscoveryAtMs = now
        downloadRepository.discoverDownloadedEpisodes(bangumi, episodes)
    }

    override fun onCleared() {
        pathConfigJob?.cancel()
        pathConfigJob = null
        super.onCleared()
    }

    // ------------------------------------------------------------ 旧页面入口（保留）

    fun fetchEpisodeList(bangumiId: UUID, userName: String) =
        repository.queryEpisodeList(bangumiId, 2, userName)

    fun updateBangumiFavoriteState(bangumiId: UUID, status: Int, userName: String = this.userName) =
        repository.updateBangumiFavrioteState(bangumiId, status, userName)

    fun queryBangumiAndFavorite(bangumiId: UUID) =
        repository.queryBangumiAndFavriote(bangumiId, userName)

    /** 该番剧下所有下载任务, 按 `episodeId` 建索引供列表局部刷新. */
    fun observeDownloadTasks(bangumiId: UUID): LiveData<Map<UUID, DownloadTaskEntity>> =
        downloadRepository.observeTasksByBangumiId(bangumiId).map { tasks ->
            tasks.associateBy { task -> task.episodeId }
        }

    fun ensureDownloadsInitialized() = downloadRepository.ensureInitialized()

    fun reconcileDownloads(bangumiId: UUID) = downloadRepository.reconcileBangumiTasks(bangumiId)

    fun discoverDownloadedEpisodes(bangumi: BangumiEntity, episodes: List<EpisodeEntity>) =
        downloadRepository.discoverDownloadedEpisodes(bangumi, episodes)

    fun toggleDownload(episode: EpisodeEntity, bangumi: BangumiEntity) =
        downloadRepository.enqueueOrToggle(EpisodeDownloadRequest.from(episode, bangumi))
}
