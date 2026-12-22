package me.sunzheng.mana.videoplayer

import android.support.v4.media.MediaDescriptionCompat
import androidx.compose.runtime.Immutable
import androidx.lifecycle.*
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.sunzheng.mana.core.WatchProgress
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
import me.sunzheng.mana.watchprogress.WatchProgressRecorder
import me.sunzheng.mana.watchprogress.WatchProgressRemoteMerger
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
     * 播放进度的聚合 UiState（T5）：位置 / 总时长 / 播放态 / 缓冲态。
     *
     * 高频进度流必须先经 [progressThrottle]（≥200ms 增量）才能写入，避免每一帧都触发
     * Composition（架构 13.1）。只有 [publishProgress] 会修改它，外部只读。
     */
    private val _progressUiState = MutableStateFlow(VideoPlayerProgressUiState())
    val progressUiState: StateFlow<VideoPlayerProgressUiState> = _progressUiState.asStateFlow()

    /** 播放进度节流器：供宿主在写入 UiState 之前复用同一实现。 */
    val progressThrottle = ProgressThrottle(PROGRESS_THROTTLE_INTERVAL_MS)

    /**
     * 归约一次播放进度采样；返回 true 表示本次已进入 UiState。
     * [force] 用于 seek 完成 / 切集等必须立即反映的场景。
     */
    fun publishProgress(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        isBuffering: Boolean,
        force: Boolean = false,
    ): Boolean {
        if (!progressThrottle.shouldEmit(positionMs, force)) return false
        _progressUiState.value = VideoPlayerProgressUiState(
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            isPlaying = isPlaying,
            isBuffering = isBuffering,
        )
        return true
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
    ): LiveData<Resource<WatchProgressEntity?>> {
        val record = buildWatchProgressRecord(
            bangumiId = bangumiId,
            userName = userName,
            episodeEntity = episodeEntity,
            lastWatchPosition = lastWatchPosition,
            duration = duration,
            watchprocessEntity = watchprocessEntity
        )
        if (record == null) {
            return liveData(repository.loadFromDbDispatcher) {
                emit(Resource.success(repository.fetchWatchProgress(userName, episodeEntity.id)))
            }
        }
        return repository.updateWatchProgresss(userName, record)
    }

    /**
     * Direct offline-first watch progress save without LiveData observation overhead.
     * Returns true when the record passed guards and was dispatched to the repository.
     */
    fun saveWatchProgressDirect(
        bangumiId: String,
        userName: String = this.userName,
        episodeEntity: EpisodeEntity,
        lastWatchPosition: Float,
        duration: Float,
        watchprocessEntity: WatchProgressEntity? = null,
        isFinishedOverride: Boolean? = null
    ): Boolean {
        val record = buildWatchProgressRecord(
            bangumiId = bangumiId,
            userName = userName,
            episodeEntity = episodeEntity,
            lastWatchPosition = lastWatchPosition,
            duration = duration,
            watchprocessEntity = watchprocessEntity,
            isFinishedOverride = isFinishedOverride
        ) ?: return false
        repository.recordWatchProgressDirect(userName, record)
        return true
    }

    internal fun buildWatchProgressRecord(
        bangumiId: String,
        userName: String = this.userName,
        episodeEntity: EpisodeEntity,
        lastWatchPosition: Float,
        duration: Float,
        watchprocessEntity: WatchProgressEntity? = null,
        isFinishedOverride: Boolean? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Record? {
        val parsedBangumiId = runCatching { bangumiId.toUUID() }.getOrNull() ?: return null
        val effectiveFinished = isFinishedOverride
            ?: (duration > 0f && lastWatchPosition >= duration * VideoPlayerConfig.EPISODE_FINISHED_THRESHOLD)
        if (!isValidWatchProgressForSave(lastWatchPosition, duration, effectiveFinished)) {
            return null
        }
        val effectivePosition = if (isFinishedOverride == true) {
            duration
        } else {
            lastWatchPosition.coerceIn(0f, duration)
        }
        val effectivePercentage = if (isFinishedOverride == true) {
            1.0f
        } else {
            (effectivePosition / duration).coerceIn(0f, 1.0f)
        }
        val record = watchprocessEntity?.parseRecord() ?: Record()
        record.apply {
            this.id = watchprocessEntity?.id
            this.userName = userName
            this.bangumiId = parsedBangumiId
            this.episodeId = episodeEntity.id
            this.lastWatchPosition = effectivePosition
            this.lastWatchTime = nowMs
            this.percentage = effectivePercentage
            this.isFinised = effectiveFinished
        }
        return record
    }
}

internal fun isValidWatchProgressForSave(
    positionSec: Float,
    durationSec: Float,
    isFinished: Boolean
): Boolean {
    if (!durationSec.isFinite() || durationSec <= 0f) return false
    if (!positionSec.isFinite()) return false
    return isFinished || positionSec > 0f
}

internal fun isValidWatchProgressRecord(record: Record): Boolean {
    if (record.episodeId == null || record.bangumiId == null) return false
    if (!record.lastWatchPosition.isFinite()) return false
    return record.isFinised || record.lastWatchPosition > 0f
}

class VideoRepository {

    lateinit var apiService: ApiService

    lateinit var videoFileDao: VideoFileDao

    lateinit var watchProgressDao: WatchProgressDao

    var watchProgressRecorder: WatchProgressRecorder? = null

    var watchProgressRemoteMerger: WatchProgressRemoteMerger? = null

    private val localWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchProgressWriteLock = Any()

    /**
     * 播放器本地库读取调度器。
     *
     * 架构 13.3：`liveData {}` 默认跑在 `Dispatchers.Main.immediate`，配合
     * `allowMainThreadQueries()` 就是主线程读库。这里固定为 `Dispatchers.IO`，
     * 并由 `PlayerViewModelTest` 断言它没有退回主线程（对照 `BangumiRepository`）。
     */
    internal var loadFromDbDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun fetchVideoFiles(episodeId: UUID, userName: String) =
        object : NetworkBoundResource<List<VideoFileEntity>?, EpisodeWrapper>() {
            override fun saveCallResult(item: EpisodeWrapper) {
                val gson = Gson()
                item.videoFiles?.map {
                    gson.fromJson(
                        gson.toJson(it),
                        VideoFileEntity::class.java
                    )
                }?.forEach {
                    videoFileDao.insert(it)
                }
                val resolvedBangumiId = runCatching { item.bangumiId?.let(UUID::fromString) }.getOrNull()
                    ?: runCatching { item.bangumi?.id?.let(UUID::fromString) }.getOrNull()
                    ?: episodeId
                mergeRemoteWatchProgress(
                    userName = userName,
                    bangumiId = resolvedBangumiId,
                    episodeId = episodeId,
                    rawWatchProgress = item.watchProgress,
                    gson = gson
                )
            }

            override fun shouldFetch(data: List<VideoFileEntity>?): Boolean = true

            // 主线程读库是现成的掉帧源（架构 13.3），改为 IO 调度器。
            override fun loadFromDb() = liveData(loadFromDbDispatcher) {
                var m = videoFileDao.queryByEpisodeId(episodeId)
                emit(
                    m
                )
            }

            override fun createCall(): LiveData<ApiResponse<EpisodeWrapper>> =
                apiService.queryEpisode(episodeId.toString())
        }.asLiveData()

    /**
     * Merges episode detail watch progress using the raw Double lastWatchTime value
     * so IEEE-754 Float truncation does not corrupt LWW decisions.
     */
    internal fun mergeRemoteWatchProgress(
        userName: String,
        bangumiId: UUID,
        episodeId: UUID,
        rawWatchProgress: WatchProgress?,
        gson: Gson = Gson()
    ) {
        val remoteWatchTimeRaw: Double? = rawWatchProgress?.lastWatchTime
        val remoteEntity: WatchProgressEntity? = rawWatchProgress?.let {
            runCatching { gson.fromJson(gson.toJson(it), WatchProgressEntity::class.java) }.getOrNull()
        }
        val merger = watchProgressRemoteMerger
        if (merger != null) {
            val targetBangumiId = remoteEntity?.bangumiId ?: bangumiId
            merger.mergeRemoteProgress(
                userName = userName,
                bangumiId = targetBangumiId,
                episodeId = episodeId,
                remoteEntity = remoteEntity,
                remoteWatchTimeRaw = remoteWatchTimeRaw
            )
            return
        }
        if (remoteEntity != null) {
            runCatching {
                val local = watchProgressDao.queryByEpisodeId(episodeId, userName)
                remoteEntity.id = local?.id ?: remoteEntity.id
                remoteEntity.userName = userName
                watchProgressDao.insert(remoteEntity)
            }
        }
    }

    fun fetchWatchProgress(userName: String, episodeId: UUID): WatchProgressEntity? =
        watchProgressRecorder?.resolveEffectiveProgress(userName, episodeId)
            ?: watchProgressDao.queryByEpisodeId(episodeId, userName)

    /**
     * Writes watch progress directly via [WatchProgressRecorder] without creating a LiveData
     * observer tied to Activity lifecycle.
     */
    fun recordWatchProgressDirect(userName: String, record: Record) {
        if (!isValidWatchProgressRecord(record)) {
            return
        }
        val snapshot = record.copy()
        val recorder = watchProgressRecorder
        if (recorder != null) {
            recorder.recordLocalProgress(userName, snapshot)
        } else {
            localWriteScope.launch {
                persistWatchProgressLocally(userName, snapshot)
            }
        }
    }

    fun updateWatchProgresss(userName: String, record: Record): LiveData<Resource<WatchProgressEntity?>> {
        if (!isValidWatchProgressRecord(record)) {
            return liveData(loadFromDbDispatcher) {
                val episodeId = record.episodeId
                emit(
                    Resource.success(
                        if (episodeId == null) null else fetchWatchProgress(userName, episodeId)
                    )
                )
            }
        }
        val recorder = watchProgressRecorder
        if (recorder != null) {
            // Offline-first delegation: writes pending queue, schedules WorkManager, and syncs on app scope.
            val localSnapshot = record.copy()
            recorder.recordLocalProgress(userName, localSnapshot)
            return liveData(loadFromDbDispatcher) {
                val episodeId = localSnapshot.episodeId
                emit(
                    Resource.success(
                        if (episodeId == null) {
                            null
                        } else {
                            recorder.resolveEffectiveProgress(userName, episodeId)
                        }
                    )
                )
            }
        }
        // Fallback path for isolated callers/tests where WatchProgressRecorder is not wired.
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
                liveData(loadFromDbDispatcher) {
                    val episodeId = record.episodeId
                    emit(
                        if (episodeId == null) {
                            null
                        } else {
                            watchProgressDao.queryByEpisodeId(episodeId, userName)
                        }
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
/** 播放进度进 UiState 的最小间隔（架构 13.1：播放进度 ≥200ms 节流）。 */
const val PROGRESS_THROTTLE_INTERVAL_MS = 200L

/** 播放进度的不可变快照，供 Compose 只读消费。 */
@Immutable
data class VideoPlayerProgressUiState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
)

/**
 * 位置增量节流器（纯 JVM，可单测）。
 *
 * 发射条件（任一）：
 * - [force]；
 * - 首次采样；
 * - 位置回退（seek / 切集），必须立刻反映；
 * - 与上次发射位置相差 ≥ [minIntervalMs]。
 */
class ProgressThrottle(
    private val minIntervalMs: Long = PROGRESS_THROTTLE_INTERVAL_MS,
) {
    private var lastEmittedPosition: Long = Long.MIN_VALUE

    fun shouldEmit(positionMs: Long, force: Boolean = false): Boolean {
        if (force) {
            lastEmittedPosition = positionMs
            return true
        }
        val last = lastEmittedPosition
        if (last == Long.MIN_VALUE || positionMs < last) {
            lastEmittedPosition = positionMs
            return true
        }
        if (positionMs - last >= minIntervalMs) {
            lastEmittedPosition = positionMs
            return true
        }
        return false
    }

    fun reset() {
        lastEmittedPosition = Long.MIN_VALUE
    }
}
