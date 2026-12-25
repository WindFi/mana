package me.sunzheng.mana.download.engine

import android.net.Uri
import androidx.lifecycle.LiveData
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.EpisodeDownloadRequest
import me.sunzheng.mana.download.storage.DownloadRecoveryResult
import me.sunzheng.mana.download.storage.StorageHealth
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 面向 UI / Player 的统一数据门面(架构设计文档 section 2.2 / T4).
 *
 * UI 只依赖本类: 列表观察, 状态切换, 并发数与下载路径配置读写, 存储健康度巡检及
 * 文件完整性对账均在此收口; 真正的调度与锁内路径切换编排委托给 [EpisodeDownloadManager].
 */
@Singleton
class DownloadRepository @Inject constructor(
    private val downloadDao: DownloadDao,
    private val manager: EpisodeDownloadManager,
    private val preferences: DownloadPreferences
) {

    val maxConcurrency: LiveData<Int>
        get() = preferences.maxConcurrency

    val pathConfig: LiveData<DownloadPathConfig>
        get() = preferences.pathConfig

    fun getMaxConcurrency(): Int = preferences.getMaxConcurrency()

    fun getPathConfig(): DownloadPathConfig = preferences.getPathConfig()

    fun ensureInitialized() = manager.ensureInitializedAsync()

    fun observeAllTasks(): LiveData<List<DownloadTaskEntity>> =
        downloadDao.observeAllTasks()

    fun observeTasksByBangumiId(bangumiId: UUID): LiveData<List<DownloadTaskEntity>> =
        downloadDao.observeTasksByBangumiId(bangumiId)

    /** 阻塞查询, 必须由调用方在 `@Named("downloadIo")` / `Dispatchers.IO` 线程调用. */
    fun findTask(episodeId: UUID): DownloadTaskEntity? =
        downloadDao.queryByEpisodeId(episodeId)

    suspend fun selectCustomSafPath(treeUri: Uri): Result<DownloadPathConfig> =
        manager.selectCustomSafPath(treeUri)

    suspend fun resetToDefaultPath(): DownloadPathConfig =
        manager.resetToDefaultPath()

    suspend fun inspectStorageHealth(): StorageHealth =
        manager.inspectStorageHealth()

    suspend fun queryActivePeersRemainingBytes(
        storageRootUri: String?,
        excludeEpisodeId: UUID? = null
    ): Long = manager.queryActivePeersRemainingBytes(storageRootUri, excludeEpisodeId)

    fun reconcileAllTasks() = manager.reconcileAllTasksAsync()

    fun reconcileBangumiTasks(bangumiId: UUID) = manager.reconcileBangumiTasksAsync(bangumiId)

    fun discoverDownloadedEpisodes(bangumi: BangumiEntity, episodes: List<EpisodeEntity>) =
        manager.discoverDownloadedEpisodesAsync(bangumi, episodes)

    suspend fun recoverAllDownloadedFromCurrentStorage(): DownloadRecoveryResult =
        manager.recoverAllDownloadedFromCurrentStorage()

    fun onLocalFileExternallyInvalidated(episodeId: UUID, deleted: Boolean) =
        manager.onLocalFileExternallyInvalidated(episodeId, deleted)

    fun onLocalPlaybackCorrupted(episodeId: UUID) =
        manager.onLocalPlaybackCorrupted(episodeId)

    fun enqueueOrToggle(request: EpisodeDownloadRequest) =
        manager.enqueueOrToggle(request)

    fun pause(episodeId: UUID) = manager.pause(episodeId)

    fun resume(episodeId: UUID) = manager.resume(episodeId)

    fun retry(episodeId: UUID) = manager.retry(episodeId)

    fun remove(episodeId: UUID) = manager.remove(episodeId)

    fun pauseAll() = manager.pauseAll()

    fun resumeAll() = manager.resumeAll()

    fun updateMaxConcurrency(limit: Int) = manager.updateMaxConcurrency(limit)

    fun onServiceTimeout() = manager.onServiceTimeout()
}
