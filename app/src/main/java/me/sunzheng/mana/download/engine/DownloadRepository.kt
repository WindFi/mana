package me.sunzheng.mana.download.engine

import androidx.lifecycle.LiveData
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.EpisodeDownloadRequest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 面向 UI / Player 的统一数据门面(架构设计文档 section 3.1).
 *
 * UI 只依赖本类: 列表观察, 状态切换, 并发数读写都在这里收口;
 * 真正的调度与磁盘/网络动作委托给 [EpisodeDownloadManager].
 */
@Singleton
class DownloadRepository @Inject constructor(
    private val downloadDao: DownloadDao,
    private val manager: EpisodeDownloadManager,
    private val preferences: DownloadPreferences
) {

    val maxConcurrency: LiveData<Int>
        get() = preferences.maxConcurrency

    fun getMaxConcurrency(): Int = preferences.getMaxConcurrency()

    fun ensureInitialized() = manager.ensureInitializedAsync()

    fun observeAllTasks(): LiveData<List<DownloadTaskEntity>> =
        downloadDao.observeAllTasks()

    fun observeTasksByBangumiId(bangumiId: UUID): LiveData<List<DownloadTaskEntity>> =
        downloadDao.observeTasksByBangumiId(bangumiId)

    /** 阻塞查询, 必须由调用方在 `Dispatchers.IO` 上调用. */
    fun findTask(episodeId: UUID): DownloadTaskEntity? =
        downloadDao.queryByEpisodeId(episodeId)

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
