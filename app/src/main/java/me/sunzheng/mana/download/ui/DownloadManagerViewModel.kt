package me.sunzheng.mana.download.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.viewModelScope
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.DownloadRecoveryResult
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.ui.download.DownloadTaskRow
import me.sunzheng.mana.ui.download.toDownloadTaskRow
import me.sunzheng.mana.utils.PreferenceManager as ManaPreferenceManager
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * 下载管理页对数据层的唯一入口（生产实现直接转发 [DownloadRepository]，不复制任何调度策略）。
 *
 * 用 `Flow` 而不是 `LiveData` 暴露观察源：页面 ViewModel 因此可以脱离 Android framework 做纯 JVM
 * 单测（进度节流、状态切换、并发数边界）；生产实现在 [AndroidDownloadTasksGateway] 里做一次
 * `LiveData.asFlow()` 适配。
 */
interface DownloadTasksGateway {

    fun ensureInitialized()

    fun observeAllTasks(): Flow<List<DownloadTaskEntity>>

    fun observeMaxConcurrency(): Flow<Int>

    fun observePathConfig(): Flow<DownloadPathConfig>

    suspend fun inspectStorageHealth(): StorageHealth

    fun reconcileAllTasks()

    fun pause(episodeId: UUID)

    fun resume(episodeId: UUID)

    fun remove(episodeId: UUID)

    fun pauseAll()

    fun resumeAll()

    fun updateMaxConcurrency(limit: Int)

    suspend fun recoverAllDownloadedFromCurrentStorage(): DownloadRecoveryResult
}

/** 生产实现：只做 `LiveData → Flow` 适配，判定与调度语义仍归下载模块。 */
@Singleton
class AndroidDownloadTasksGateway @Inject constructor(
    private val repository: DownloadRepository,
) : DownloadTasksGateway {

    override fun ensureInitialized() = repository.ensureInitialized()

    override fun observeAllTasks(): Flow<List<DownloadTaskEntity>> =
        repository.observeAllTasks().asFlow()

    override fun observeMaxConcurrency(): Flow<Int> = repository.maxConcurrency.asFlow()

    override fun observePathConfig(): Flow<DownloadPathConfig> = repository.pathConfig.asFlow()

    override suspend fun inspectStorageHealth(): StorageHealth = repository.inspectStorageHealth()

    override fun reconcileAllTasks() = repository.reconcileAllTasks()

    override fun pause(episodeId: UUID) = repository.pause(episodeId)

    override fun resume(episodeId: UUID) = repository.resume(episodeId)

    override fun remove(episodeId: UUID) = repository.remove(episodeId)

    override fun pauseAll() = repository.pauseAll()

    override fun resumeAll() = repository.resumeAll()

    override fun updateMaxConcurrency(limit: Int) = repository.updateMaxConcurrency(limit)

    override suspend fun recoverAllDownloadedFromCurrentStorage(): DownloadRecoveryResult =
        repository.recoverAllDownloadedFromCurrentStorage()
}

/**
 * 下载管理页的展示偏好：日文优先开关与封面 host。
 *
 * 由 ViewModel 在协程里读取并投影进 UiState，**不在 Composition 中读 SharedPreferences**
 * （架构 13.1：禁止在 Composition 中做 I/O）。
 */
interface DownloadUiPreferences {

    fun jaFirst(): Boolean

    fun coverHost(): String
}

/** 默认实现：与基线 `LanguageSwitchUtils` / `DownloadTaskAdapter` 读同一份 SP 键。 */
@Singleton
class SharedPreferencesDownloadUiPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) : DownloadUiPreferences {

    private val defaultPreferences =
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)

    private val globalPreferences =
        context.getSharedPreferences(ManaPreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)

    override fun jaFirst(): Boolean =
        defaultPreferences.getBoolean(context.getString(R.string.pref_key_ja_first_bool), false)

    override fun coverHost(): String =
        globalPreferences.getString(ManaPreferenceManager.Global.STR_KEY_HOST, "").orEmpty()
}

/**
 * 单调时钟抽象：生产用 `System.nanoTime()`，单测用可推进的假时钟。
 *
 * 不用 `SystemClock` 是为了让 ViewModel 保持纯 JVM 可测（不依赖 android.os 桩）。
 */
fun interface DownloadTimeSource {

    fun elapsedMillis(): Long
}

/**
 * One-shot feedback event produced by [DownloadManagerViewModel.recoverFromStorage].
 */
@Immutable
sealed interface DownloadRecoveryFeedback {
    data class Success(
        val recoveredCount: Int,
        val alreadyPresentCount: Int,
        val skippedWithoutMetaCount: Int,
        val failedCount: Int = 0,
    ) : DownloadRecoveryFeedback

    data class StorageUnavailable(val health: StorageHealth.Invalid) : DownloadRecoveryFeedback

    data class Failed(val message: String?) : DownloadRecoveryFeedback
}

/**
 * 下载管理页不可变 UiState（架构 13.1）。
 *
 * [rows] 是已投影成展示字段的列表：只含 `@Immutable` 的 String / 枚举 / 基础类型，
 * 原始 Room 实体不进入 Composition。
 */
@Immutable
data class DownloadManagerUiState(
    val rows: List<DownloadTaskRow> = emptyList(),
    val maxConcurrency: Int = DownloadPreferences.DEFAULT_CONCURRENCY,
    val storageHealth: StorageHealth? = null,
    val jaFirst: Boolean = false,
    val coverHost: String = "",
    val hasLoaded: Boolean = false,
    val isRecovering: Boolean = false,
    val recoveryFeedback: DownloadRecoveryFeedback? = null,
)

/**
 * 下载管理页表现层状态机。
 *
 * 职责边界：
 * - 只做 UiState 归约与命令转发，不碰 Room / SharedPreferences / 下载引擎；
 * - **进度节流 ≥ [PROGRESS_THROTTLE_MS]**：只有「进度字段变化」受节流窗口约束，
 *   状态 / 结构变化（暂停、失败、删除、排序）立即反映 —— 与旧 `DownloadTaskAdapter`
 *   的 `PAYLOAD_PROGRESS` 局部刷新语义一致；
 * - 并发数硬边界与 `DownloadPreferences` 一致（1..5，默认 2）。
 */
@HiltViewModel
class DownloadManagerViewModel @Inject constructor(
    private val gateway: DownloadTasksGateway,
    private val preferences: DownloadUiPreferences,
    private val timeSource: DownloadTimeSource,
    @Named("downloadManagerMainDispatcher") private val mainDispatcher: CoroutineDispatcher,
) : ViewModel() {

    companion object {
        /** 下载进度进 Composition 的最小间隔（架构 13.1：下载 ≥500ms 节流）。 */
        const val PROGRESS_THROTTLE_MS = 500L

        private const val CONCURRENCY_MIN = DownloadPreferences.MIN_CONCURRENCY
        private const val CONCURRENCY_MAX = DownloadPreferences.MAX_CONCURRENCY
    }

    private val _uiState = MutableStateFlow(DownloadManagerUiState())
    val uiState: StateFlow<DownloadManagerUiState> = _uiState.asStateFlow()

    /** 节流比较用的原始列表；不进入 Composition，避免把 Room 实体带进 UI。 */
    private var rawTasks: List<DownloadTaskEntity> = emptyList()

    /** 上一次真正下发到 UiState 的进度时间戳；null 表示还没有发过。 */
    private var lastProgressEmittedAt: Long? = null

    private var storageHealthJob: Job? = null
    private var recoveryJob: Job? = null

    init {
        gateway.ensureInitialized()
        refreshPreferences()
        viewModelScope.launch(mainDispatcher) {
            gateway.observeAllTasks().collect { tasks -> onTasksChanged(tasks) }
        }
        viewModelScope.launch(mainDispatcher) {
            gateway.observeMaxConcurrency().collect { limit ->
                val clamped = limit.coerceIn(CONCURRENCY_MIN, CONCURRENCY_MAX)
                _uiState.update { it.copy(maxConcurrency = clamped) }
            }
        }
        viewModelScope.launch(mainDispatcher) {
            gateway.observePathConfig().collect { refreshStorageHealth() }
        }
    }

    override fun onCleared() {
        storageHealthJob?.cancel()
        storageHealthJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        super.onCleared()
    }

    /**
     * 任务列表归约。
     *
     * - 列表与当前一致且已完成首次下发：忽略；
     * - **仅进度字段变化**：距上次下发不足 [PROGRESS_THROTTLE_MS] 时丢弃（下一次数据库回调会补上最新值，
     *   终态不会丢：完成 / 暂停 / 失败属于状态变化，走立即下发）；
     * - 其余变化（新增 / 删除 / 排序 / 状态 / 错误文案）：立即下发并重置节流基准。
     */
    internal fun onTasksChanged(
        tasks: List<DownloadTaskEntity>,
        nowMillis: Long = timeSource.elapsedMillis(),
    ) {
        if (tasks == rawTasks && _uiState.value.hasLoaded) {
            return
        }
        if (isProgressOnlyChange(rawTasks, tasks)) {
            val last = lastProgressEmittedAt
            if (last != null && nowMillis - last < PROGRESS_THROTTLE_MS) {
                return
            }
        }
        rawTasks = tasks
        lastProgressEmittedAt = nowMillis
        _uiState.update { state ->
            state.copy(
                rows = tasks.map { task -> task.toDownloadTaskRow(state.jaFirst, state.coverHost) },
                hasLoaded = true,
            )
        }
    }

    /** 回到前台：对账文件、重读偏好（可能在别处被改）、重查存储健康。 */
    fun onResume() {
        gateway.reconcileAllTasks()
        refreshPreferences()
        refreshStorageHealth()
    }

    /** 重读日文优先 / 封面 host；两者变化时重新投影整个列表。 */
    fun refreshPreferences() {
        val jaFirst = preferences.jaFirst()
        val coverHost = preferences.coverHost()
        val current = _uiState.value
        if (current.jaFirst == jaFirst && current.coverHost == coverHost) {
            return
        }
        _uiState.update { state ->
            state.copy(
                jaFirst = jaFirst,
                coverHost = coverHost,
                rows = rawTasks.map { task -> task.toDownloadTaskRow(jaFirst, coverHost) },
            )
        }
    }

    /** 重查存储健康度；异常只降级为「未知」，不影响任务列表。 */
    fun refreshStorageHealth() {
        storageHealthJob?.cancel()
        storageHealthJob = viewModelScope.launch(mainDispatcher) {
            val health = try {
                gateway.inspectStorageHealth()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            }
            _uiState.update { it.copy(storageHealth = health) }
        }
    }

    /** 「全部开始」的存储预检字节数：仅暂停 / 失败任务尚未写完的部分。 */
    fun resumableRemainingBytes(): Long = rawTasks
        .filter { DownloadStatus.fromCode(it.status).isResumable }
        .sumOf { (it.totalBytes - it.downloadedBytes).coerceAtLeast(0L) }

    /**
     * 单任务暂停 / 继续。
     *
     * 与旧的五态点击语义一致：排队 / 下载中 → 暂停；暂停 / 失败 → 继续；
     * 已完成 / 未开始在本页不做状态切换（完成态点击由 UI 转发到播放器）。
     */
    fun toggle(row: DownloadTaskRow) {
        when (row.status) {
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING -> gateway.pause(row.episodeId)

            DownloadStatus.PAUSED, DownloadStatus.FAILED -> gateway.resume(row.episodeId)

            DownloadStatus.COMPLETED, DownloadStatus.NOT_STARTED -> Unit
        }
    }

    fun remove(row: DownloadTaskRow) = gateway.remove(row.episodeId)

    fun pauseAll() = gateway.pauseAll()

    fun resumeAll() = gateway.resumeAll()

    /** 最大同时下载数：按下载模块的硬边界收敛后写回（与「我的」页同一个真源）。 */
    fun setConcurrency(limit: Int) {
        val clamped = limit.coerceIn(CONCURRENCY_MIN, CONCURRENCY_MAX)
        gateway.updateMaxConcurrency(clamped)
        _uiState.update { it.copy(maxConcurrency = clamped) }
    }

    /**
     * Triggers a one-tap full scan and recovery from the current storage directory (OQ-1B).
     * Guards against re-entry while a scan is already running.
     */
    fun recoverFromStorage() {
        if (_uiState.value.isRecovering) return
        _uiState.update { it.copy(isRecovering = true) }
        recoveryJob?.cancel()
        recoveryJob = viewModelScope.launch(mainDispatcher) {
            val feedback = try {
                when (val result = gateway.recoverAllDownloadedFromCurrentStorage()) {
                    is DownloadRecoveryResult.Success -> DownloadRecoveryFeedback.Success(
                        recoveredCount = result.recoveredCount,
                        alreadyPresentCount = result.alreadyPresentCount,
                        skippedWithoutMetaCount = result.skippedWithoutMetaCount,
                        failedCount = result.failedCount,
                    )

                    is DownloadRecoveryResult.StorageUnavailable ->
                        DownloadRecoveryFeedback.StorageUnavailable(result.health)

                    is DownloadRecoveryResult.Failed ->
                        DownloadRecoveryFeedback.Failed(result.message)
                }
            } catch (cancellation: CancellationException) {
                _uiState.update { it.copy(isRecovering = false) }
                throw cancellation
            } catch (e: Exception) {
                DownloadRecoveryFeedback.Failed(e.message)
            }
            _uiState.update { it.copy(isRecovering = false, recoveryFeedback = feedback) }
        }
    }

    /** Clears the one-shot recovery feedback after the UI has displayed or acted on it. */
    fun consumeRecoveryFeedback() {
        _uiState.update { it.copy(recoveryFeedback = null) }
    }

    private val DownloadStatus.isResumable: Boolean
        get() = this == DownloadStatus.PAUSED || this == DownloadStatus.FAILED
}

/**
 * 两次列表之间是否只有「进度字段」变化。
 *
 * `downloadedBytes` / `totalBytes` / `updatedAt` 是每个进度回调都会写的字段；其余字段
 * （状态、错误文案、标题、路径……）任一变化都不允许被节流窗口吞掉。
 */
internal fun isProgressOnlyChange(
    previous: List<DownloadTaskEntity>,
    current: List<DownloadTaskEntity>,
): Boolean {
    if (previous == current || previous.size != current.size) {
        return false
    }
    return previous.indices.all { index ->
        previous[index].withoutProgressFields() == current[index].withoutProgressFields()
    }
}

private fun DownloadTaskEntity.withoutProgressFields(): DownloadTaskEntity = copy(
    downloadedBytes = 0L,
    totalBytes = 0L,
    updatedAt = 0L,
)

/** 接口 → 生产实现的绑定（SingletonComponent，生命周期与页面无关）。 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class DownloadManagerUiBindingsModule {

    @Binds
    @Singleton
    abstract fun bindDownloadTasksGateway(impl: AndroidDownloadTasksGateway): DownloadTasksGateway

    @Binds
    @Singleton
    abstract fun bindDownloadUiPreferences(
        impl: SharedPreferencesDownloadUiPreferences,
    ): DownloadUiPreferences
}

/** 页面级调度器与单调时钟的装配点（单测替换为 `Dispatchers.Unconfined` 与假时钟）。 */
@Module
@InstallIn(SingletonComponent::class)
internal object DownloadManagerUiModule {

    @Provides
    @Named("downloadManagerMainDispatcher")
    fun provideDownloadManagerMainDispatcher(): CoroutineDispatcher = Dispatchers.Main.immediate

    @Provides
    @Singleton
    fun provideDownloadTimeSource(): DownloadTimeSource =
        DownloadTimeSource { System.nanoTime() / 1_000_000L }
}
