package me.sunzheng.mana.home.bangumi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.map
import dagger.hilt.android.lifecycle.HiltViewModel
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.EpisodeDownloadRequest
import me.sunzheng.mana.home.main.BangumiRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named

@HiltViewModel
class BangumiDetailsViewModel @Inject constructor() : ViewModel() {

    @Named("userName")
    @Inject
    lateinit var userName: String

    @Inject
    lateinit var repository: BangumiRepository

    @Inject
    lateinit var downloadRepository: DownloadRepository

    fun fetchEpisodeList(bangumiId: UUID, userName: String) =
        repository.queryEpisodeList(bangumiId, 2, userName)

    fun updateBangumiFavoriteState(bangumiId: UUID, status: Int, userName: String = this.userName) =
        repository.updateBangumiFavrioteState(bangumiId, status, userName)

    fun queryBangumiAndFavorite(bangumiId: UUID) =
        repository.queryBangumiAndFavriote(bangumiId, userName)

    /** 该番剧下所有下载任务, 按 `episodeId` 建索引供列表局部刷新. */
    fun observeDownloadTasks(bangumiId: UUID) =
        downloadRepository.observeTasksByBangumiId(bangumiId).map { tasks ->
            tasks.associateBy { task -> task.episodeId }
        }

    fun ensureDownloadsInitialized() = downloadRepository.ensureInitialized()

    fun reconcileDownloads(bangumiId: UUID) = downloadRepository.reconcileBangumiTasks(bangumiId)

    fun toggleDownload(episode: EpisodeEntity, bangumi: BangumiEntity) =
        downloadRepository.enqueueOrToggle(EpisodeDownloadRequest.from(episode, bangumi))
}
