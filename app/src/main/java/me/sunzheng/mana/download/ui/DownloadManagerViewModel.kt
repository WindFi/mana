package me.sunzheng.mana.download.ui

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.StorageHealth
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class DownloadManagerViewModel @Inject constructor(
    private val repository: DownloadRepository
) : ViewModel() {

    val tasks: LiveData<List<DownloadTaskEntity>> = repository.observeAllTasks()

    val maxConcurrency: LiveData<Int> = repository.maxConcurrency

    val pathConfig: LiveData<DownloadPathConfig> = repository.pathConfig

    private val _storageHealth = MutableLiveData<StorageHealth>()
    val storageHealth: LiveData<StorageHealth> = _storageHealth

    private var healthRefreshJob: Job? = null

    init {
        repository.ensureInitialized()
    }

    fun refreshStorageHealth() {
        healthRefreshJob?.cancel()
        healthRefreshJob = viewModelScope.launch {
            _storageHealth.value = repository.inspectStorageHealth()
        }
    }

    fun refreshStorageAndReconcileAll() {
        repository.reconcileAllTasks()
        refreshStorageHealth()
    }

    fun resumableTasks(): List<DownloadTaskEntity> =
        tasks.value.orEmpty().filter { task ->
            val status = DownloadStatus.fromCode(task.status)
            status == DownloadStatus.PAUSED || status == DownloadStatus.FAILED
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
