package me.sunzheng.mana.home.main

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.liveData
import androidx.lifecycle.map
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.sunzheng.mana.core.AnnounceModel
import me.sunzheng.mana.core.WatchProgress
import me.sunzheng.mana.core.net.ApiErrorResponse
import me.sunzheng.mana.core.net.ApiResponse
import me.sunzheng.mana.core.net.ApiSuccessResponse
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.NetworkBoundResource
import me.sunzheng.mana.core.net.v2.database.*
import me.sunzheng.mana.core.net.v2.wrappers.AirWrapper
import me.sunzheng.mana.home.FavoriteStatusRequest
import me.sunzheng.mana.home.bangumi.Response
import me.sunzheng.mana.home.bangumi.wrapper.BangumiDetailWrapper
import me.sunzheng.mana.watchprogress.WatchProgressRemoteMerger
import java.util.*
import javax.inject.Inject
import javax.inject.Named

/** 首页每个 Tab 每次追加展示的条目数（分页加载的「一页」）。 */
internal const val ON_AIR_PAGE_SIZE = 20

/**
 * 首页列表的一行：番剧本体 + 该番剧在当前账号下的收藏状态（`0` = 未收藏）。
 *
 * 收藏态角标按用户拍板「按设计稿」纳入 T2（基线 `item_onairfragment.xml` 无角标）。
 */
@Immutable
data class OnAirRow(
    val bangumi: BangumiEntity,
    val favoriteStatus: Int = 0,
)

/**
 * 首页单个 Tab 的不可变 UiState。
 *
 * - [rows] 是完整数据（来自本地库 + 网络刷新），[visibleCount] 控制当前已展示多少行，
 *   触底时递增 [visibleCount] 即「加载下一页」，不产生重复条目、也不会重复请求同一页；
 * - [isLoading] 只在列表为空时表示整页加载，已有内容时刷新走 [isRefreshing]；
 * - [errorMessage] 非空表示最近一次加载失败，但**不清空**已加载的 [rows]（架构 14 节）。
 */
@Immutable
data class OnAirUiState(
    val type: Int = 0,
    val rows: List<OnAirRow> = emptyList(),
    val visibleCount: Int = ON_AIR_PAGE_SIZE,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
) {
    /** 当前已展示的行（分页窗口）。 */
    val visibleRows: List<OnAirRow>
        get() = if (visibleCount >= rows.size) rows else rows.take(visibleCount)

    /** 是否还有下一页可加载。 */
    val hasMore: Boolean
        get() = visibleCount < rows.size

    /** 空态：既不在加载、也没有错误、且没有任何数据。 */
    val isEmpty: Boolean
        get() = rows.isEmpty() && !isLoading && errorMessage == null
}

/**
 * 首页 UiState 归约：**纯函数**，不触达 Android framework，可被 JVM 单测直接覆盖（两个 type）。
 *
 * 归约规则：
 * - `LOADING`：保留既有行（刷新时列表不闪空），空列表才进入整页 loading；
 * - `SUCCESS`：以最新数据重建行并按 [favorites] 挂收藏态角标；
 * - `ERROR`：保留既有行，仅记录错误文案，供页面提示 / 重试。
 */
internal fun reduceOnAirState(
    previous: OnAirUiState,
    type: Int,
    resource: Resource<List<BangumiEntity>>,
    favorites: Map<UUID, Int> = emptyMap(),
): OnAirUiState {
    val data = resource.data
    val rows = if (data.isNullOrEmpty()) {
        previous.rows
    } else {
        data.map { OnAirRow(it, favorites[it.id] ?: 0) }
    }
    val isLoading = resource.code == Status.LOADING && rows.isEmpty()
    val isRefreshing = resource.code == Status.LOADING && previous.isRefreshing
    return previous.copy(
        type = type,
        rows = rows,
        isLoading = isLoading,
        isRefreshing = isRefreshing,
        errorMessage = if (resource.code == Status.ERROR) resource.message.orEmpty() else null,
        // 数据变短时把窗口收回到数据长度，避免 hasMore 永远为 true。
        visibleCount = previous.visibleCount.coerceAtMost(maxOf(rows.size, ON_AIR_PAGE_SIZE)),
    )
}

/** 追加下一页：只扩大展示窗口，不复制数据、不触发新请求。 */
internal fun OnAirUiState.withNextPage(): OnAirUiState =
    if (!hasMore) {
        this
    } else {
        copy(visibleCount = (visibleCount + ON_AIR_PAGE_SIZE).coerceAtMost(rows.size))
    }

/** 只刷新角标，不改变加载状态与展示窗口（从详情页返回时同步收藏态）。 */
internal fun OnAirUiState.withFavorites(favorites: Map<UUID, Int>): OnAirUiState =
    copy(rows = rows.map { it.copy(favoriteStatus = favorites[it.bangumi.id] ?: 0) })

@HiltViewModel
class MainViewModel @Inject constructor() : ViewModel() {
    @Named("userName")
    @Inject
    lateinit var userName: String

    @Inject
    lateinit var repository: BangumiRepository

    val announceLiveData: LiveData<AnnounceModel> by lazy {
        MutableLiveData<AnnounceModel>()
    }

    private val onAirStates = mutableMapOf<Int, MutableStateFlow<OnAirUiState>>()
    private val onAirStateFlows = mutableMapOf<Int, StateFlow<OnAirUiState>>()
    private val refreshJobs = mutableMapOf<Int, Job>()

    /**
     * 首页每个 Tab 各自一份 UiState，互不串数据。
     *
     * 返回值**按 type 缓存同一个实例**：Compose 侧 `collectAsStateWithLifecycle` 以 Flow 身份
     * 作为 key，若每次重组都 new 一个包装器会导致收集反复重启。
     */
    fun onAirState(type: Int): StateFlow<OnAirUiState> =
        onAirStateFlows.getOrPut(type) { stateOf(type).asStateFlow() }

    /** 首次进入 / 下拉刷新：重新拉取该 type 的数据；刷新未结束时再次调用会被忽略（不叠加请求）。 */
    fun refresh(type: Int) {
        val state = stateOf(type)
        if (state.value.isRefreshing) {
            return
        }
        state.value = state.value.copy(isRefreshing = true, errorMessage = null)
        refreshJobs.remove(type)?.cancel()
        refreshJobs[type] = viewModelScope.launch {
            repository.queryOnAir(type, userName).asFlow().collect { resource ->
                val favorites = if (resource.code == Status.SUCCESS) readFavorites() else emptyMap()
                state.value = reduceOnAirState(state.value, type, resource, favorites)
            }
        }
    }

    /** 触底加载下一页（仅扩大已展示窗口）。 */
    fun loadNextPage(type: Int) {
        val state = stateOf(type)
        state.value = state.value.withNextPage()
    }

    /** 从详情页等页面返回时同步收藏态角标，不重新请求网络。 */
    fun refreshFavorites(type: Int) {
        viewModelScope.launch {
            val favorites = readFavorites()
            val state = stateOf(type)
            state.value = state.value.withFavorites(favorites)
        }
    }

    private fun stateOf(type: Int): MutableStateFlow<OnAirUiState> =
        onAirStates.getOrPut(type) { MutableStateFlow(OnAirUiState(type = type)) }

    private suspend fun readFavorites(): Map<UUID, Int> =
        withContext(Dispatchers.IO) { repository.queryFavorites(userName) }

    fun queryAir(type: Int = 0, userName: String = this.userName) =
        repository.queryOnAir(type, userName)
}

class BangumiRepository {

    lateinit var apiService: ApiService

    lateinit var bangumiDao: BangumiDao

    lateinit var favriouteDao: FavirouteDao

    lateinit var episodeDao: EpisodeDao

    lateinit var onAirDao: OnAirDao

    lateinit var watchProgressDao: WatchProgressDao

    var watchProgressRemoteMerger: WatchProgressRemoteMerger? = null

    /**
     * 本地库读取调度器（首页新番 / 集列表 / 番剧+收藏 / 收藏切换）。
     *
     * 架构 13.3：`liveData {}` 默认跑在 `Dispatchers.Main.immediate`，配合
     * `allowMainThreadQueries()` 就是主线程读库。这里固定为 `Dispatchers.IO`，
     * 首页与详情页的单测分别断言它没有退回主线程（`MainViewModelStateTest` /
     * `BangumiDetailsViewModelTest`）。
     */
    internal var loadFromDbDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun queryOnAir(type: Int, userName: String) =
        object : NetworkBoundResource<List<BangumiEntity>, AirWrapper>() {
            override fun saveCallResult(item: AirWrapper) {
                val models = item.data?.takeIf { it.isNotEmpty() } ?: return
                val bangumiEntities = ArrayList<BangumiEntity>(models.size)
                val favoriteEntities = ArrayList<FavriouteEntity>(models.size)
                val relations = ArrayList<RelationOnAir>(models.size)
                models.forEach { model ->
                    val bangumiEntity = model.toBangumiEntity()
                    bangumiEntities.add(bangumiEntity)
                    val existing = favriouteDao.queryByBangumiId(bangumiEntity.id, userName)?.state
                    val favoriteEntity = if (existing != null) {
                        existing.status = model.favoriteStatus
                        existing.unwatched_count = model.unwatched_count
                        existing
                    } else {
                        FavriouteEntity(
                            bangumiId = bangumiEntity.id,
                            status = model.favoriteStatus,
                            userName = userName,
                            unwatched_count = model.unwatched_count,
                        )
                    }
                    favoriteEntities.add(favoriteEntity)
                    relations.add(RelationOnAir(model.id))
                }
                bangumiDao.insert(*bangumiEntities.toTypedArray())
                favriouteDao.insert(*favoriteEntities.toTypedArray())
                onAirDao.deleteAll()
                onAirDao.insert(*relations.toTypedArray())
            }

            override fun shouldFetch(data: List<BangumiEntity>?): Boolean = true

            override fun loadFromDb(): LiveData<List<BangumiEntity>> =
                liveData(loadFromDbDispatcher) {
                    emit(onAirDao.queryList(type))
                }

            override fun createCall() = apiService.listAllAir(type)
        }.asLiveData()

    /**
     * 当前账号所有收藏的 `bangumiId -> status` 映射，供首页收藏态角标使用。
     *
     * `status = 0` 在外层 DAO 里表示「不限状态」（见 `FavirouteDao.queryBangumiListAll`），
     * 因此这里能一次拿到该账号的全部收藏，避免逐条查询造成 N+1。
     */
    fun queryFavorites(userName: String): Map<UUID, Int> =
        favriouteDao.queryBangumiListAll(0, userName)
            .associate { it.state.bangumiId to it.state.status }

    fun queryEpisodeList(id: UUID, status: Int, userName: String) =
        object : NetworkBoundResource<List<EpisodeAndWatchprogress>, BangumiDetailWrapper>() {
            override fun saveCallResult(item: BangumiDetailWrapper) {
                bangumiDao.insert(
                    Gson().fromJson(
                        Gson().toJson(item.bangumiDetails),
                        BangumiEntity::class.java
                    )
                )
                item.bangumiDetails.let { entity ->
                    var source =
                        favriouteDao.queryByBangumiId(id, userName)?.let { it.state }?.apply {
                            this.status = entity.favoriteStatus
                            unwatched_count = entity.unwatched_count
                        }
                    var model = source ?: FavriouteEntity(
                        bangumiId = id,
                        status = entity.favoriteStatus,
                        userName = userName,
                        unwatched_count = entity.unwatched_count
                    )
                    favriouteDao.insert(model)
                }
                val gson = Gson()
                item.bangumiDetails.episodes.forEach { episode ->
                    val episodeEntity = gson.fromJson(
                        gson.toJson(episode),
                        EpisodeEntity::class.java
                    )
                    episodeDao.insert(episodeEntity)
                    mergeEpisodeWatchProgress(
                        userName = userName,
                        bangumiId = episodeEntity.bangumiId ?: id,
                        episodeId = episodeEntity.id,
                        rawWatchProgress = episode.watchProgress,
                        gson = gson
                    )
                }

            }

            override fun shouldFetch(data: List<EpisodeAndWatchprogress>?): Boolean = true

            override fun loadFromDb(): LiveData<List<EpisodeAndWatchprogress>> =
                liveData(loadFromDbDispatcher) {
                    emit(episodeDao.queryListByBangumiId(id, status, userName))
                }


            override fun createCall(): LiveData<ApiResponse<BangumiDetailWrapper>> =
                apiService.queryBangumiDetail(id.toString())
        }.asLiveData()

    /**
     * Merges a single remote episode watch progress into local storage using raw Double
     * precision for lastWatchTime (avoiding Float 131s rounding before LWW comparison).
     * Always invoked per episode, including when [rawWatchProgress] is null.
     */
    internal fun mergeEpisodeWatchProgress(
        userName: String,
        bangumiId: UUID,
        episodeId: UUID,
        rawWatchProgress: WatchProgress?,
        gson: Gson = Gson()
    ) {
        val remoteWatchTimeRaw: Double? = rawWatchProgress?.lastWatchTime
        val remoteEntity: WatchProgressEntity? = rawWatchProgress?.let {
            gson.fromJson(gson.toJson(it), WatchProgressEntity::class.java)
        }
        val merger = watchProgressRemoteMerger
        if (merger != null) {
            merger.mergeRemoteProgress(
                userName = userName,
                bangumiId = bangumiId,
                episodeId = episodeId,
                remoteEntity = remoteEntity,
                remoteWatchTimeRaw = remoteWatchTimeRaw
            )
            return
        }
        val existing = watchProgressDao.queryByEpisodeId(episodeId, userName)
        val fallback = remoteEntity?.apply {
            this.id = existing?.id ?: this.id
            this.userName = userName
        }
        if (fallback != null) {
            runCatching { watchProgressDao.insert(fallback) }
        }
    }

    fun queryBangumiAndFavriote(id: UUID, userName: String) =
        liveData(loadFromDbDispatcher) { emit(favriouteDao.queryByBangumiId(id, userName)) }

    /**
     * 按 id 读番剧本体（详情页离线兜底：收藏记录尚未建立时，仍能展示列表里已缓存的元信息）。
     */
    fun queryBangumiById(id: UUID) =
        liveData(loadFromDbDispatcher) {
            emit(runCatching { bangumiDao.queryById(id) }.getOrNull())
        }


    fun updateBangumiFavrioteState(id: UUID, status: Int, userName: String) =
        object : NetworkBoundResource<Int, Response>() {
            override fun saveCallResult(item: Response) {
                when (item.status) {
                    0L -> {
                        var source = favriouteDao.queryByBangumiId(id, userName)
                        var model = source?.state ?: FavriouteEntity(id, status, userName)
                        model.apply {
                            bangumiId = id
                            this.status = status
                            this.userName = userName
                        }
                        favriouteDao.insert(model)
                    }
                }
            }

            override fun shouldFetch(data: Int?): Boolean = true

            override fun loadFromDb(): LiveData<Int> = liveData(loadFromDbDispatcher) {
                emit(favriouteDao.queryByBangumiId(id, userName)?.state?.status ?: 0)
            }

            override fun createCall(): LiveData<ApiResponse<Response>> =
                apiService.putBangumiFavoriteStatus(
                    id.toString(),
                    FavoriteStatusRequest().apply { this.status = status },
                ).map(::normalizeFavoriteUpdateResponse)
        }.asLiveData()
}

internal fun BangumiModel.toBangumiEntity(): BangumiEntity = BangumiEntity(
    id = id,
    bgmId = bgmId,
    name = name,
    nameCn = nameCn,
    summary = summary,
    image = image,
    cover = cover,
    cover_color = cover_color,
    createTime = createTime,
    updateTime = updateTime,
    epsNoOffset = epsNoOffset,
    bangumiMoe = bangumiMoe,
    libykSo = libykSo,
    dmhy = dmhy,
    type = type,
    airDate = airDate,
    airWeekday = airWeekday,
    deleteMark = deleteMark,
    acgRip = acgRip,
    rss = rss,
    epsRegex = epsRegex,
    eps = eps,
    status = status,
    coverImage = coverImage,
)

/**
 * Normalizes HTTP 200 responses whose business status code is non-zero into [ApiErrorResponse],
 * preventing silent false-success favorite updates (FIX-6 / Gap-4).
 */
internal fun normalizeFavoriteUpdateResponse(
    apiResponse: ApiResponse<Response>,
): ApiResponse<Response> = when (apiResponse) {
    is ApiSuccessResponse -> {
        if (apiResponse.body.status != 0L) {
            ApiErrorResponse(
                apiResponse.body.message
                    ?.takeIf { it.isNotBlank() }
                    ?: "Favorite update failed (status=${apiResponse.body.status})",
            )
        } else {
            apiResponse
        }
    }

    else -> apiResponse
}
