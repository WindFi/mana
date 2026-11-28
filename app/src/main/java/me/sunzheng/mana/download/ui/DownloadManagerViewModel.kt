package me.sunzheng.mana.download.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class DownloadManagerViewModel @Inject constructor(
    private val repository: DownloadRepository
) : ViewModel() {

    val tasks: LiveData<List<DownloadTaskEntity>> = repository.observeAllTasks()

    val maxConcurrency: LiveData<Int> = repository.maxConcurrency

    init {
        repository.ensureInitialized()
    }

    fun toggle(task: DownloadTaskEntity) {
        when (DownloadStatus.fromCode(task.status)) {
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING ->
                repository.pause(task.episodeId)

            DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                repository.resume(task.episodeId)

            DownloadStatus.COMPLETED, DownloadStatus.NOT_STARTED -> Unit
        }
    }

    fun remove(episodeId: UUID) = repository.remove(episodeId)

    fun pauseAll() = repository.pauseAll()

    fun resumeAll() = repository.resumeAll()

    fun setConcurrency(limit: Int) = repository.updateMaxConcurrency(limit)
}
