package me.sunzheng.mana.videoplayer

import android.support.v4.media.MediaDescriptionCompat
import androidx.lifecycle.*
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.net.ApiResponse
import me.sunzheng.mana.core.net.ApiSuccessResponse
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.v2.*
import me.sunzheng.mana.core.net.v2.database.*
import me.sunzheng.mana.core.net.v2.routing.BackendDto
import me.sunzheng.mana.home.bangumi.WatchProgressResponse
import me.sunzheng.mana.home.episode.wrapper.EpisodeWrapper
import me.sunzheng.mana.home.main.BangumiRepository
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.videoplayer.VideoPlayerConfig
import java.util.*
import javax.inject.Inject
import javax.inject.Named

@HiltViewModel
class VideoPlayerVideoModel @Inject constructor() : ViewModel() {

    @Named("userName")
    @Inject
    lateinit var userName: String

    @Named("host")
    @Inject
    lateinit var host: String

    @Inject
    lateinit var bangumiRepository: BangumiRepository

    lateinit var bangumiId: String

    @Inject
    lateinit var repository: VideoRepository

    val isPlaying = MutableLiveData(false)
    val position = MutableLiveData(-1)
    var isJaFirst = false

    val mediaDescritionLiveData by lazy {
        MutableLiveData<MediaDescriptionCompat>()
    }
    val videoFileLiveData by lazy {
        MutableLiveData<VideoFileEntity>()
    }
    val brighnessLiveData by lazy {
        MutableLiveData<Float>()
    }
    val soundLiveData by lazy {
        MutableLiveData<Float>()
    }
    val isListShowing: MutableLiveData<Boolean> by lazy {
        MutableLiveData(false)
    }

    /**
     * 播放节点路由（FR-2/FR-3/FR-7）的 UI 状态。
     * 由 [PlaybackRoutingManager] 写入，Fragment 只读观察；不额外走回调，避免同一状态两套通道。
     */
    val nodeListLiveData: MutableLiveData<List<NodeItem>> by lazy {
        MutableLiveData(emptyList())
    }

    /** 服务端**实际**选中的节点（不是用户偏好）；null = 未知/自动。 */
    val currentNodeLiveData: MutableLiveData<BackendDto?> by lazy {
        MutableLiveData(null)
    }

    /** 能力探测结果（FR-1），决定"节点"入口是否可见；null = 尚未探测。 */
    val routingSupportedLiveData: MutableLiveData<Boolean?> by lazy {
        MutableLiveData(null)
    }

    //    进度条
    val seekPositionLiveData by lazy {
        MutableLiveData<Long>()
    }
    val watchProgressLiveData: MutableLiveData<WatchProgressEntity>? by lazy {
        MutableLiveData()
    }

    fun fetchEpisodeList(id: UUID, status: Int = 2) =
        bangumiRepository.queryEpisodeList(id, status, userName).switchMap { source ->
            liveData {
                val result = Resource.switchMap(source) {
                    it?.map { entity ->
                        entity.episodeEntity.thumbnailImage?.url =
                            HostUtil.makeUp(host, entity.episodeEntity.thumbnailImage?.url)
                        entity.episodeEntity.parseMediaDescription("")
                    } ?: emptyList<MediaDescriptionCompat>()
                }
                emit(result)
            }
        }


    fun fetchVideoFiles(episodeId: UUID) = repository.fetchVideoFiles(episodeId, userName)
    fun fetchWatchProgress(episodeId: UUID) =
        repository.fetchWatchProgress(userName, episodeId)

    fun updateWatchProgress(
        bangumiId: String,
        userName: String = this.userName,
        episodeEntity: EpisodeEntity,
        lastWatchPosition: Float,
        duration: Float,
        watchprocessEntity: WatchProgressEntity? = null
    ) = run {
        var record = watchprocessEntity?.parseRecord() ?: Record()
        record.apply {
            this.userName = userName
            this.bangumiId = bangumiId.toUUID()
            this.episodeId = episodeEntity.id
            this.lastWatchPosition = lastWatchPosition
            this.lastWatchTime = System.currentTimeMillis()
            this.percentage = lastWatchPosition / duration
            this.isFinised = lastWatchPosition >= duration * VideoPlayerConfig.EPISODE_FINISHED_THRESHOLD
        }
        repository.updateWatchProgresss(userName, record)
    }
}

class VideoRepository {

    lateinit var apiService: ApiService

    lateinit var videoFileDao: VideoFileDao

    lateinit var watchProgressDao: WatchProgressDao

    private val localWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchProgressWriteLock = Any()

    fun fetchVideoFiles(episodeId: UUID, userName: String) =
        object : NetworkBoundResource<List<VideoFileEntity>?, EpisodeWrapper>() {
            override fun saveCallResult(item: EpisodeWrapper) {
                item.videoFiles?.map {
                    Gson().fromJson(
                        Gson().toJson(it),
                        VideoFileEntity::class.java
                    )
                }?.forEach {
                    videoFileDao.insert(it)
                }
                item.watchProgress?.runCatching {
                    var local = watchProgressDao.queryByEpisodeId(episodeId, userName)
                    var m =
                        Gson().fromJson(Gson().toJson(this), WatchProgressEntity::class.java)
                    m.id = local!!.id
                    m.userName = userName
                    watchProgressDao.insert(m)
                }
            }

            override fun shouldFetch(data: List<VideoFileEntity>?): Boolean = true

            override fun loadFromDb() = liveData {
                var m = videoFileDao.queryByEpisodeId(episodeId)
                emit(
                    m
                )
            }

            override fun createCall(): LiveData<ApiResponse<EpisodeWrapper>> =
                apiService.queryEpisode(episodeId.toString())
        }.asLiveData()

    fun fetchWatchProgress(userName: String, episodeId: UUID) =
        watchProgressDao.queryByEpisodeId(episodeId, userName)

    fun updateWatchProgresss(userName: String, record: Record): LiveData<Resource<WatchProgressEntity?>> {
        // 本地优先落库: 离线或退出页面时无需等待远端同步成功即可持久化观看进度
        val localSnapshot = record.copy()
        localWriteScope.launch {
            persistWatchProgressLocally(userName, localSnapshot)
        }
        return object : NetworkBoundResource<WatchProgressEntity?, WatchProgressResponse>() {
            override fun processResponse(response: ApiSuccessResponse<WatchProgressResponse>): WatchProgressResponse {
                return response.body
            }

            override fun saveCallResult(item: WatchProgressResponse) {
                synchronized(watchProgressWriteLock) {
                    val serverId = item.id?.let { runCatching { it.toUUID() }.getOrNull() }
                        ?: return
                    val episodeId = record.episodeId
                    if (episodeId != null) {
                        val existing = watchProgressDao.queryByEpisodeId(episodeId, userName)
                        if (existing != null && existing.id != serverId) {
                            runCatching { watchProgressDao.delete(existing) }
                        }
                    }
                    record.id = serverId
                    val entity = record.parseWatchProgressEntity().apply {
                        this.id = serverId
                        this.userName = userName
                    }
                    runCatching { watchProgressDao.insert(entity) }
                }
            }

            override fun shouldFetch(data: WatchProgressEntity?) = true

            override fun loadFromDb() =
                liveData {
                    emit(
                        watchProgressDao.queryByEpisodeId(
                            record.episodeId!!,
                            userName
                        )
                    )
                }

            override fun createCall() = apiService.synchronizeEpisodeHistory(
                SynchronizeEpisodeHistoryRequest(ArrayList<Record>().apply { this.add(record) })
            )
        }.asLiveData()
    }

    internal fun persistWatchProgressLocally(userName: String, record: Record): WatchProgressEntity? {
        val episodeId = record.episodeId ?: return null
        return synchronized(watchProgressWriteLock) {
            runCatching {
                val existing = watchProgressDao.queryByEpisodeId(episodeId, userName)
                val targetId = record.id ?: existing?.id ?: UUID.randomUUID()
                val entity = record.parseWatchProgressEntity().apply {
                    this.id = targetId
                    this.userName = userName
                }
                watchProgressDao.insert(entity)
                entity
            }.getOrNull()
        }
    }
}