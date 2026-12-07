package me.sunzheng.mana.home.mybangumi

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.liveData
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.ApiResponse
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.NetworkBoundResource
import me.sunzheng.mana.core.net.v2.database.*
import me.sunzheng.mana.home.mybangumi.wrapper.FavoriteWrapper
import java.util.*
import javax.inject.Inject
import javax.inject.Named

/** 收藏列表的一行：番剧实体 + 该番剧在本账号下的收藏状态。 */
@Immutable
data class FavoritesRow(
    val bangumi: BangumiEntity,
    val status: Int,
)

/**
 * 收藏页不可变 UiState。
 *
 * [filterIndex] 同时是收藏状态值（0 = 全部，1 = 想看 … 5 = 抛弃），与基线 spinner position
 * 直接透传 `filter(status)` 的语义一致。切换筛选时保留旧列表，新结果通过 animateItem 差分替换。
 */
@Immutable
data class FavoritesUiState(
    val filterIndex: Int = 0,
    val rows: List<FavoritesRow> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
) {
    val isEmpty: Boolean
        get() = rows.isEmpty() && !isLoading && errorMessage == null
}

/**
 * 收藏页 UiState 归约：**纯函数**，可被 JVM 单测直接覆盖。
 *
 * - `LOADING`：保留既有行（有缓存时不清空），空列表才进入加载态；
 * - `SUCCESS`：以最新数据重建行（空结果就是空态，不再保留旧筛选数据）；
 * - `ERROR`：保留既有行，仅记录错误文案。
 */
internal fun reduceFavoritesState(
    previous: FavoritesUiState,
    resource: Resource<List<BangumiAndFavorites>>,
): FavoritesUiState {
    val rows = when {
        resource.code == Status.SUCCESS -> resource.data.orEmpty().map {
            FavoritesRow(it.entity, it.state.status)
        }
        resource.data != null -> resource.data.map {
            FavoritesRow(it.entity, it.state.status)
        }
        else -> previous.rows
    }
    return previous.copy(
        rows = rows,
        isLoading = resource.code == Status.LOADING && rows.isEmpty(),
        errorMessage = if (resource.code == Status.ERROR) resource.message.orEmpty() else null,
    )
}

@HiltViewModel
class MyFavoriteViewModel @Inject constructor() : ViewModel() {

    val positionLiveData: MutableLiveData<Int> by lazy {
        MutableLiveData()
    }

    @Named("userName")
    @Inject
    lateinit var userName: String

    @Inject
    lateinit var repository: FavoritesRepository

    private val _uiState = MutableStateFlow(FavoritesUiState())
    val uiState: StateFlow<FavoritesUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    /** 旧 `FavriouteFragmentCompat` 仍在用的入口（按状态直接拿 LiveData），语义不变。 */
    fun filter(status: Int = 0, page: Int = 0) = repository.query(status, page, userName)

    /** 收藏页（Compose）入口：按筛选索引加载列表，索引即收藏状态值。 */
    fun selectFilter(index: Int) {
        val status = index.coerceIn(MIN_FILTER_INDEX, MAX_FILTER_INDEX)
        // 切换筛选保留旧列表，等待新结果差分替换；只有首次加载（列表为空）才显示骨架。
        _uiState.update {
            it.copy(
                filterIndex = status,
                isLoading = it.rows.isEmpty(),
                errorMessage = null,
            )
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.query(status, 0, userName).asFlow().collect { resource ->
                _uiState.value = reduceFavoritesState(_uiState.value, resource)
            }
        }
    }

    /** 重新加载当前筛选（错误重试 / 回到前台）。 */
    fun refresh() {
        selectFilter(_uiState.value.filterIndex)
    }

    private companion object {
        const val MIN_FILTER_INDEX = 0

        /** `favorite_status_values_ontitle` 共 6 项，索引 0..5。 */
        const val MAX_FILTER_INDEX = 5
    }
}

class FavoritesRepository {
    lateinit var favriouteDao: FavirouteDao
    lateinit var bangumiDao: BangumiDao
    lateinit var apiService: ApiService

    /**
     * 收藏列表的本地库读取调度器。
     *
     * 架构 13.3：`liveData {}` 默认跑在 `Dispatchers.Main.immediate`，配合
     * `allowMainThreadQueries()` 即主线程读库。这里固定为 `Dispatchers.IO`。
     */
    internal var loadFromDbDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun query(status: Int, page: Int, userName: String) =
        object : NetworkBoundResource<List<BangumiAndFavorites>, FavoriteWrapper>() {
            override fun saveCallResult(item: FavoriteWrapper) {
                item.data?.forEach {
                    bangumiDao.insert(Gson().fromJson(Gson().toJson(it), BangumiEntity::class.java))
                }
                item.data.forEach {
                    var source = favriouteDao.queryByBangumiId(UUID.fromString(it.id), userName)
                        ?.let { dataView ->
                            dataView.state.apply {
                                this.status = it.favoriteStatus
                                unwatched_count = it.unwatched_count
                                favoriteUpdateTime = it.favoriteUpdateTime
                            }
                        } ?: FavriouteEntity(
                        UUID.fromString(it.id),
                        status = it.favoriteStatus,
                        userName = userName,
                        favoriteUpdateTime = it.favoriteUpdateTime,
                        unwatched_count = it.unwatched_count
                    )
                    favriouteDao.insert(source)
                }
            }

            override fun shouldFetch(data: List<BangumiAndFavorites>?): Boolean = true

            override fun loadFromDb(): LiveData<List<BangumiAndFavorites>> =
                liveData(loadFromDbDispatcher) {
                    emit(
                        if (status != 0) favriouteDao.queryBangumiList(
                            status,
                            userName
                        ) else favriouteDao.queryBangumiListAll(status, userName)
                    )
                }

            override fun createCall(): LiveData<ApiResponse<FavoriteWrapper>> =
                apiService.listMyBangumi(status)
        }.asLiveData()
}
