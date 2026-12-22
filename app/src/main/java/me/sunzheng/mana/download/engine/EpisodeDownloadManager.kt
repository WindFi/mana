package me.sunzheng.mana.download.engine

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.text.format.Formatter
import android.util.Log
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.VideoFileEntity
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.di.DownloadEpisodeApiFactory
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.model.EpisodeDownloadRequest
import me.sunzheng.mana.download.net.DownloadHttpException
import me.sunzheng.mana.download.net.DownloadUrlResolver
import me.sunzheng.mana.download.net.HttpRangeDownloader
import me.sunzheng.mana.download.service.EpisodeDownloadService
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.DownloadEpisodeMeta
import me.sunzheng.mana.download.storage.DownloadRecoveryPolicy
import me.sunzheng.mana.download.storage.DownloadRecoveryResult
import me.sunzheng.mana.download.storage.DownloadSpacePolicy
import me.sunzheng.mana.download.storage.DownloadStorageManager
import me.sunzheng.mana.download.storage.DownloadTarget
import me.sunzheng.mana.download.storage.ExternalFileTamperedException
import me.sunzheng.mana.download.storage.FileIntegrityPolicy
import me.sunzheng.mana.download.storage.InsufficientStorageClassifier
import me.sunzheng.mana.download.storage.InsufficientStorageException
import me.sunzheng.mana.download.storage.IsolatedDeletionHandle
import me.sunzheng.mana.download.storage.PartReconcileAction
import me.sunzheng.mana.download.storage.PartSnapshotResult
import me.sunzheng.mana.download.storage.RecoveryAction
import me.sunzheng.mana.download.storage.ScannedEpisodeEntry
import me.sunzheng.mana.download.storage.ScannedMediaFile
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.download.storage.StoragePermissionOrUnavailableException
import me.sunzheng.mana.download.storage.StorageScanResult
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * 下载调度核心(架构设计文档 section 3.3 / T4).
 *
 * 线程与并发契约:
 * 1. 所有对 [jobs] 登记表, 任务状态迁移及路径切换提交的变更均在 [mutex] 内串行执行;
 * 2. 路径切换经 [selectCustomSafPath] / [resetToDefaultPath] 串行收口: 锁外先做 SAF 写探针,
 *    锁内同步完成 `pauseAllLocked()` 与偏好写入, 严禁通过监听 `DownloadPreferences` 异步驱动暂停(B-02);
 * 3. 暂停 / 缩容 / 冷启动 / 对账统一调用 [DownloadStorageManager.snapshotPart], 显式区分
 *    "存储暂不可达(保留断点)"与"存储可达但被外部删改(归零重试)"(B-01);
 * 4. 所有 Room DAO 写操作均防护 [SQLiteException](含 `SQLiteFullException`), 确保极限 0B 满盘零崩溃.
 */
@Singleton
class EpisodeDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val database: AppDatabase,
    private val apiFactory: DownloadEpisodeApiFactory,
    private val downloader: HttpRangeDownloader,
    private val preferences: DownloadPreferences,
    private val urlResolver: DownloadUrlResolver,
    private val storageManager: DownloadStorageManager,
    @Named("downloadIo") private val downloadIoDispatcher: CoroutineDispatcher
) {

    companion object {
        private const val TAG = "EpisodeDownloadManager"
        const val DOWNLOAD_ROOT_DIR = "episode_downloads"
        private const val TRASH_PREFIX = ".trash-"
        private const val MAX_ERROR_MESSAGE_LENGTH = 160

        /**
         * 将待删任务的目录/文件原子重命名到独立 `.trash-*` 路径, 供调度锁外安全递归删盘.
         *
         * 保留既有签名不变以兼容 `EpisodeDownloadFileIsolationTest`.
         */
        internal fun isolateFilesForDeletion(
            downloadRoot: File,
            episodeId: UUID,
            tempFilePath: String?,
            localFilePath: String?
        ): List<File> {
            val targets = mutableListOf<File>()
            val episodeDir = File(downloadRoot, episodeId.toString())
            val canonicalEpisodeDir = runCatching { episodeDir.canonicalFile }.getOrNull()
            if (episodeDir.exists()) {
                val trashDir = File(downloadRoot, "$TRASH_PREFIX$episodeId-${UUID.randomUUID()}")
                if (episodeDir.renameTo(trashDir)) {
                    targets.add(trashDir)
                } else {
                    runCatching { episodeDir.deleteRecursively() }
                }
            }
            val extraFiles = listOfNotNull(
                tempFilePath?.let { File(it) },
                localFilePath?.let { File(it) }
            )
            extraFiles.forEach { file ->
                if (!file.exists()) return@forEach
                val canonicalFile = runCatching { file.canonicalFile }.getOrNull()
                if (canonicalEpisodeDir != null &&
                    canonicalFile != null &&
                    canonicalFile.path.startsWith(canonicalEpisodeDir.path + File.separator)
                ) {
                    return@forEach
                }
                val parent = file.parentFile
                val trashFile = if (parent != null) {
                    File(parent, "$TRASH_PREFIX${UUID.randomUUID()}-${file.name}")
                } else {
                    null
                }
                if (trashFile != null && file.renameTo(trashFile)) {
                    targets.add(trashFile)
                } else {
                    runCatching { file.delete() }
                }
            }
            return targets
        }

        /** 冷启动时清理上次进程异常退出残留的 `.trash-*` 孤儿目录/文件(保留既有签名). */
        internal fun cleanupOrphanedTrash(downloadRoot: File) {
            if (!downloadRoot.isDirectory) return
            downloadRoot.listFiles { _, name -> name.startsWith(TRASH_PREFIX) }
                ?.forEach { orphan ->
                    runCatching { orphan.deleteRecursively() }
                }
        }
    }

    private val scope = CoroutineScope(
        SupervisorJob() + downloadIoDispatcher + CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "uncaught exception in download scope", throwable)
        }
    )
    private val mutex = Mutex()
    private val initMutex = Mutex()
    private val gson = Gson()

    private val jobs = DownloadJobRegistry()
    private val removingIds = mutableSetOf<UUID>()
    private val pendingReenqueue = mutableMapOf<UUID, EpisodeDownloadRequest>()

    private val recoveryCoordinator: DownloadRecoveryCoordinator by lazy {
        DownloadRecoveryCoordinator(
            ioDispatcher = downloadIoDispatcher,
            mutex = mutex,
            isActiveOrRemoving = { episodeId -> jobs.isActive(episodeId) || episodeId in removingIds },
            queryTask = { episodeId ->
                safeDaoQuery("recoveryQueryTask", null) { downloadDao.queryByEpisodeId(episodeId) }
            },
            queryPreferredVideoFileIds = { episodeId -> collectPreferredVideoFileIds(episodeId) },
            queryRoomMetaFallback = { episodeId -> loadRoomMetaFallback(episodeId) },
            insertCompletedTask = { entity ->
                safeDaoWrite("recoveryInsertCompleted") { downloadDao.insertOrReplace(entity) }
            },
            recoverFailedTask = { episodeId, existing, media, now ->
                var committed = true
                if (existing.videoFileId != media.videoFileId) {
                    committed = safeDaoWrite("recoveryUpdateFailedSource") {
                        downloadDao.updateSource(
                            episodeId = episodeId,
                            videoFileId = media.videoFileId,
                            sourceUrl = existing.sourceUrl,
                            tempFilePath = null,
                            updatedAt = now
                        )
                    }
                }
                if (committed) {
                    committed = safeDaoWrite("recoveryMarkFailedCompleted") {
                        downloadDao.markCompletedWithStorage(
                            episodeId = episodeId,
                            status = DownloadStatus.COMPLETED.code,
                            localFilePath = media.location,
                            storageRootUri = media.storageRootUri,
                            size = media.size,
                            fileLastModified = media.lastModified,
                            updatedAt = now
                        )
                    }
                }
                committed
            },
            scanEpisodes = { episodeIds, preferred ->
                storageManager.scanCompletedMediaForEpisodes(episodeIds, preferred)
            },
            scanAll = { preferredProvider ->
                storageManager.scanAllCompletedMediaInCurrentStorage(preferredProvider)
            },
            writeMetaSidecar = { meta, storageRootUri ->
                storageManager.writeEpisodeMetaSidecar(meta, storageRootUri)
            },
            clock = { System.currentTimeMillis() }
        )
    }

    @Volatile
    private var initialized = false

    private val concurrencyListener: () -> Unit = {
        scope.launch {
            ensureInitialized()
            mutex.withLock { rebalanceLocked() }
        }
    }

    init {
        preferences.addOnConcurrencyChangedListener(concurrencyListener)
    }

    // ------------------------------------------------------------------ 初始化与冷启动恢复

    /**
     * 冷启动惰性恢复: 把遗留活跃任务归位 `PAUSED`, 并在存储可达时以磁盘 `.part` 真实快照校准;
     * 若外置卡未挂载或权限被撤回(`SKIP_STORAGE_UNAVAILABLE`), 严禁清空原断点记录(B-01).
     */
    suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            withContext(downloadIoDispatcher) {
                val now = System.currentTimeMillis()
                val activeTasks = safeDaoQuery("queryActiveTasksOnColdStart", emptyList()) {
                    downloadDao.queryActiveTasks(
                        DownloadStatus.DOWNLOADING.code,
                        DownloadStatus.PENDING.code
                    )
                }
                activeTasks.forEach { task ->
                    val snapResult = storageManager.snapshotPart(task)
                    when (FileIntegrityPolicy.reconcileColdStartPart(snapResult, task.totalBytes)) {
                        PartReconcileAction.SKIP_STORAGE_UNAVAILABLE -> {
                            // 撤权/拔卡期间保留原 tempFilePath / downloadedBytes / fileLastModified
                        }

                        PartReconcileAction.KEEP -> {
                            if (snapResult is PartSnapshotResult.Accessible) {
                                val snap = snapResult.snapshot
                                safeDaoWrite("coldStartCalibratePart") {
                                    downloadDao.updateSnapshotAndStatus(
                                        episodeId = task.episodeId,
                                        downloadedBytes = snap.length,
                                        totalBytes = task.totalBytes,
                                        fileLastModified = snap.lastModified,
                                        status = task.status,
                                        errorMessage = task.errorMessage,
                                        updatedAt = now
                                    )
                                }
                            }
                        }

                        PartReconcileAction.RESET_DELETED,
                        PartReconcileAction.RESET_MODIFIED -> {
                            storageManager.deletePartFileOnly(task)
                            safeDaoWrite("coldStartResetCorruptedPart") {
                                downloadDao.updateSourceAndStorage(
                                    episodeId = task.episodeId,
                                    videoFileId = task.videoFileId,
                                    sourceUrl = task.sourceUrl,
                                    tempFilePath = null,
                                    storageRootUri = task.storageRootUri,
                                    downloadedBytes = 0L,
                                    fileLastModified = 0L,
                                    updatedAt = now
                                )
                            }
                        }
                    }
                }
                safeDaoWrite("resetActiveTasksOnColdStart") {
                    downloadDao.resetActiveTasksOnColdStart(
                        DownloadStatus.DOWNLOADING.code,
                        DownloadStatus.PENDING.code,
                        DownloadStatus.PAUSED.code,
                        now
                    )
                }
                storageManager.cleanupOrphanedTrash()
                storageManager.pruneUnusedPersistedPermissions()
            }
            initialized = true
        }
    }

    fun ensureInitializedAsync() {
        scope.launch { ensureInitialized() }
    }

    // ------------------------------------------------------------------ 锁内无竞态路径切换与健康查询

    /**
     * 切换自定义 SAF 路径(B-02):
     * 1. 锁外执行写探针校验(失败直接返回, 不打断现有活跃下载);
     * 2. 校验通过后获取调度 `mutex`, 同步挂起活跃任务并保存 `.part` 快照;
     * 3. 锁内提交偏好并回收闲置权限, 释放锁后返回新配置.
     */
    suspend fun selectCustomSafPath(treeUri: Uri): Result<DownloadPathConfig> {
        ensureInitialized()
        val validated = storageManager.probeCustomTree(treeUri).getOrElse { error ->
            return Result.failure(error)
        }
        val newConfig = withContext(downloadIoDispatcher) {
            mutex.withLock {
                pauseAllLocked()
                storageManager.commitCustomSafPath(validated)
            }
        }
        scope.launch {
            try {
                recoverAllDownloadedFromCurrentStorage()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "auto recovery after custom SAF path selection failed", e)
            }
        }
        return Result.success(newConfig)
    }

    /**
     * 切回默认应用专属路径(B-02): 在调度 `mutex` 内同步挂起活跃任务后再提交默认偏好.
     */
    suspend fun resetToDefaultPath(): DownloadPathConfig {
        ensureInitialized()
        return withContext(downloadIoDispatcher) {
            mutex.withLock {
                pauseAllLocked()
                storageManager.commitDefaultStorage()
            }
        }
    }

    suspend fun inspectStorageHealth(): StorageHealth = storageManager.inspectCurrentStorage()

    /**
     * 核算目标存储根下其他并发活跃任务(DOWNLOADING / PENDING)的待写字节,
     * 包含尚未完成跨根迁移的待启动同伴 `.part` 迁入占用(B-03).
     */
    suspend fun queryActivePeersRemainingBytes(
        storageRootUri: String?,
        excludeEpisodeId: UUID? = null
    ): Long = withContext(downloadIoDispatcher) {
        computeActivePeersRemainingBytesSync(storageRootUri, excludeEpisodeId)
    }

    private fun computeActivePeersRemainingBytesSync(
        storageRootUri: String?,
        excludeEpisodeId: UUID?
    ): Long {
        val activeConfigRoot = preferences.getPathConfig().activeStorageRootUri
        val activeTasks = safeDaoQuery("queryActivePeers", emptyList()) {
            downloadDao.queryActiveTasks(
                DownloadStatus.DOWNLOADING.code,
                DownloadStatus.PENDING.code
            )
        }
        var total = 0L
        activeTasks.forEach { peer ->
            if (peer.episodeId == excludeEpisodeId) return@forEach
            val peerRemaining = if (peer.totalBytes > 0L) {
                (peer.totalBytes - peer.downloadedBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
            } else {
                0L
            }
            if (peer.storageRootUri == storageRootUri) {
                total += peerRemaining
            } else if (storageRootUri == activeConfigRoot && peer.downloadStatus == DownloadStatus.PENDING) {
                val peerMigration = if (!peer.tempFilePath.isNullOrBlank() && peer.downloadedBytes > 0L) {
                    peer.downloadedBytes.coerceAtLeast(0L)
                } else {
                    0L
                }
                total += peerMigration + peerRemaining
            }
        }
        return total.coerceAtLeast(0L)
    }

    // ------------------------------------------------------------------ 生命周期对账与播放器失效回调

    fun reconcileAllTasksAsync() {
        scope.launch {
            ensureInitialized()
            val tasks = safeDaoQuery("reconcileAllQuery", emptyList()) { downloadDao.queryAll() }
            reconcileTasks(tasks)
        }
    }

    fun reconcileBangumiTasksAsync(bangumiId: UUID) {
        scope.launch {
            ensureInitialized()
            val tasks = safeDaoQuery("reconcileBangumiQuery", emptyList()) {
                downloadDao.queryByBangumiId(bangumiId)
            }
            reconcileTasks(tasks)
        }
    }

    // ------------------------------------------------------------------ 离线目录恢复 (OQ-1A / OQ-1B)

    /**
     * 路径 A (OQ-1A): 后台扫描当前有效目录下该番剧命中的已完成本地视频,
     * 幂等恢复为 `COMPLETED` 并尽力补写 `.mana-meta.json`.
     */
    fun discoverDownloadedEpisodesAsync(bangumi: BangumiEntity, episodes: List<EpisodeEntity>) {
        if (episodes.isEmpty()) return
        scope.launch {
            try {
                discoverDownloadedEpisodes(bangumi, episodes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "discoverDownloadedEpisodesAsync failed bangumiId=${bangumi.id}", e)
            }
        }
    }

    suspend fun discoverDownloadedEpisodes(
        bangumi: BangumiEntity,
        episodes: List<EpisodeEntity>
    ): Int = withContext(downloadIoDispatcher) {
        ensureInitialized()
        recoveryCoordinator.discoverForBangumi(
            bangumi = bangumi,
            episodes = episodes
        )
    }

    /**
     * 路径 B (OQ-1B): 全量扫描当前有效目录下所有 UUID 子目录, 优先读取 `.mana-meta.json`,
     * 缺失时回落本地 Room 缓存; 仍缺元数据时计入 `skippedWithoutMetaCount`, 绝不写脏行.
     */
    suspend fun recoverAllDownloadedFromCurrentStorage(): DownloadRecoveryResult =
        withContext(downloadIoDispatcher) {
            ensureInitialized()
            try {
                recoveryCoordinator.recoverAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "recoverAllDownloadedFromCurrentStorage failed", e)
                DownloadRecoveryResult.Failed(e.message)
            }
        }

    /**
     * 播放器起播前发现本地视频文件已被外部删除/修改时调用:
     * 清理残损文件并将 Room `COMPLETED` 状态原子回退为可重试的 `FAILED`.
     */
    fun onLocalFileExternallyInvalidated(episodeId: UUID, deleted: Boolean) {
        scope.launch {
            ensureInitialized()
            mutex.withLock {
                if (jobs.isActive(episodeId) || episodeId in removingIds) return@withLock
                val task = safeDaoQuery("onLocalFileExternallyInvalidatedQuery", null) {
                    downloadDao.queryByEpisodeId(episodeId)
                } ?: return@withLock
                if (task.downloadStatus != DownloadStatus.COMPLETED) return@withLock
                val message = context.getString(
                    if (deleted) {
                        R.string.download_error_file_deleted_externally
                    } else {
                        R.string.download_error_file_modified_externally
                    }
                )
                var updated = 0
                safeDaoWrite("invalidateCompletedOnPlaybackPrecheck") {
                    updated = downloadDao.invalidateCompletedToFailed(
                        episodeId = episodeId,
                        expectedCompletedStatus = DownloadStatus.COMPLETED.code,
                        failedStatus = DownloadStatus.FAILED.code,
                        errorMessage = message,
                        updatedAt = System.currentTimeMillis()
                    )
                }
                if (updated > 0 && !deleted) {
                    storageManager.deleteCompletedFileOnly(task)
                }
            }
        }
    }

    /**
     * 播放器播放期遇到本地媒体解码异常时调用:
     * 先在后台核实非权限/拔卡不可达(`StorageUnavailable`)后, 锁内先更新状态再清理残损文件.
     */
    fun onLocalPlaybackCorrupted(episodeId: UUID) {
        scope.launch {
            ensureInitialized()
            val task = safeDaoQuery("onLocalPlaybackCorruptedQuery", null) {
                downloadDao.queryByEpisodeId(episodeId)
            } ?: return@launch
            if (task.downloadStatus != DownloadStatus.COMPLETED) return@launch
            val verification = storageManager.verifyCompletedTask(task)
            if (verification is CompletedFileVerification.StorageUnavailable) {
                return@launch
            }
            val deleted = verification is CompletedFileVerification.DeletedExternally
            val message = context.getString(
                if (deleted) {
                    R.string.download_error_file_deleted_externally
                } else {
                    R.string.download_error_file_modified_externally
                }
            )
            mutex.withLock {
                if (jobs.isActive(episodeId) || episodeId in removingIds) return@withLock
                val current = safeDaoQuery("onLocalPlaybackCorruptedRecheck", null) {
                    downloadDao.queryByEpisodeId(episodeId)
                } ?: return@withLock
                if (current.downloadStatus != DownloadStatus.COMPLETED ||
                    current.localFilePath != task.localFilePath ||
                    current.storageRootUri != task.storageRootUri
                ) {
                    return@withLock
                }
                var updated = 0
                safeDaoWrite("invalidateCompletedOnPlaybackCorrupted") {
                    updated = downloadDao.invalidateCompletedToFailed(
                        episodeId = episodeId,
                        expectedCompletedStatus = DownloadStatus.COMPLETED.code,
                        failedStatus = DownloadStatus.FAILED.code,
                        errorMessage = message,
                        updatedAt = System.currentTimeMillis()
                    )
                }
                if (updated > 0 && !deleted) {
                    storageManager.deleteCompletedFileOnly(current)
                }
            }
        }
    }

    private suspend fun reconcileTasks(tasks: List<DownloadTaskEntity>) {
        val now = System.currentTimeMillis()
        tasks.forEach { task ->
            val skip = mutex.withLock {
                jobs.isActive(task.episodeId) || task.episodeId in removingIds
            }
            if (skip) return@forEach

            when (task.downloadStatus) {
                DownloadStatus.COMPLETED -> {
                    when (storageManager.verifyCompletedTask(task)) {
                        is CompletedFileVerification.Valid,
                        is CompletedFileVerification.StorageUnavailable -> {
                            // 文件完整或存储暂不可达(撤权/拔卡): 严格保护 COMPLETED 记录
                        }

                        CompletedFileVerification.DeletedExternally -> {
                            mutex.withLock {
                                if (jobs.isActive(task.episodeId) || task.episodeId in removingIds) {
                                    return@withLock
                                }
                                val current = safeDaoQuery("reconcileCompletedDeletedRecheck", null) {
                                    downloadDao.queryByEpisodeId(task.episodeId)
                                } ?: return@withLock
                                if (current.downloadStatus != DownloadStatus.COMPLETED ||
                                    current.localFilePath != task.localFilePath ||
                                    current.storageRootUri != task.storageRootUri
                                ) {
                                    return@withLock
                                }
                                safeDaoWrite("reconcileCompletedDeleted") {
                                    downloadDao.invalidateCompletedToFailed(
                                        episodeId = task.episodeId,
                                        expectedCompletedStatus = DownloadStatus.COMPLETED.code,
                                        failedStatus = DownloadStatus.FAILED.code,
                                        errorMessage = context.getString(
                                            R.string.download_error_file_deleted_externally
                                        ),
                                        updatedAt = now
                                    )
                                }
                            }
                        }

                        CompletedFileVerification.ModifiedExternally -> {
                            mutex.withLock {
                                if (jobs.isActive(task.episodeId) || task.episodeId in removingIds) {
                                    return@withLock
                                }
                                val current = safeDaoQuery("reconcileCompletedModifiedRecheck", null) {
                                    downloadDao.queryByEpisodeId(task.episodeId)
                                } ?: return@withLock
                                if (current.downloadStatus != DownloadStatus.COMPLETED ||
                                    current.localFilePath != task.localFilePath ||
                                    current.storageRootUri != task.storageRootUri
                                ) {
                                    return@withLock
                                }
                                var updated = 0
                                safeDaoWrite("reconcileCompletedModified") {
                                    updated = downloadDao.invalidateCompletedToFailed(
                                        episodeId = task.episodeId,
                                        expectedCompletedStatus = DownloadStatus.COMPLETED.code,
                                        failedStatus = DownloadStatus.FAILED.code,
                                        errorMessage = context.getString(
                                            R.string.download_error_file_modified_externally
                                        ),
                                        updatedAt = now
                                    )
                                }
                                if (updated > 0) {
                                    storageManager.deleteCompletedFileOnly(current)
                                }
                            }
                        }
                    }
                }

                DownloadStatus.PAUSED,
                DownloadStatus.FAILED -> {
                    val snapResult = storageManager.snapshotPart(task)
                    val action = FileIntegrityPolicy.reconcilePausedOrFailedPart(
                        result = snapResult,
                        recordedDownloadedBytes = task.downloadedBytes,
                        expectedTotalBytes = task.totalBytes,
                        recordedLastModified = task.fileLastModified
                    )
                    when (action) {
                        PartReconcileAction.KEEP,
                        PartReconcileAction.SKIP_STORAGE_UNAVAILABLE -> {
                            // 分片有效或存储不可达(B-01): 保留断点与 tempFilePath 不清零
                        }

                        PartReconcileAction.RESET_DELETED,
                        PartReconcileAction.RESET_MODIFIED -> {
                            mutex.withLock {
                                if (jobs.isActive(task.episodeId) || task.episodeId in removingIds) {
                                    return@withLock
                                }
                                val current = safeDaoQuery("reconcilePartRecheck", null) {
                                    downloadDao.queryByEpisodeId(task.episodeId)
                                } ?: return@withLock
                                if ((current.downloadStatus != DownloadStatus.PAUSED &&
                                        current.downloadStatus != DownloadStatus.FAILED) ||
                                    current.tempFilePath != task.tempFilePath ||
                                    current.storageRootUri != task.storageRootUri ||
                                    current.downloadedBytes != task.downloadedBytes ||
                                    current.fileLastModified != task.fileLastModified
                                ) {
                                    return@withLock
                                }
                                var updated = 0
                                safeDaoWrite("reconcileResetCorruptedPart") {
                                    updated = downloadDao.resetCorruptedPartIfIdle(
                                        episodeId = task.episodeId,
                                        pausedStatus = DownloadStatus.PAUSED.code,
                                        failedStatus = DownloadStatus.FAILED.code,
                                        updatedAt = now
                                    )
                                }
                                if (updated > 0) {
                                    storageManager.deletePartFileOnly(current)
                                }
                            }
                        }
                    }
                }

                else -> Unit
            }
        }
    }

    // ------------------------------------------------------------------ 对外任务调度操作

    /** 详情页 / 管理页统一入口: 未开始 -> (先查盘防重下, 否则)入队; 排队/下载中 -> 暂停; 暂停/失败 -> 继续. */
    fun enqueueOrToggle(request: EpisodeDownloadRequest) {
        scope.launch {
            ensureInitialized()
            val shouldProbeExisting = mutex.withLock {
                if (request.episodeId in removingIds) {
                    pendingReenqueue[request.episodeId] = request
                    return@launch
                }
                val existing = safeDaoQuery("enqueueOrTogglePreQuery", null) {
                    downloadDao.queryByEpisodeId(request.episodeId)
                }
                DownloadTransitions.actionForStatus(
                    existing?.status ?: DownloadStatus.NOT_STARTED.code
                ) == DownloadAction.ENQUEUE
            }

            // 锁外探测当前目录是否已存在完整视频文件, 命中则直接转正 COMPLETED 避免重复拉流.
            val existingMedia = if (shouldProbeExisting) {
                val preferred = collectPreferredVideoFileIds(request.episodeId, request.videoFileId)
                val scanResult = try {
                    storageManager.scanCompletedMediaForEpisodes(
                        episodeIds = setOf(request.episodeId),
                        preferredVideoFileIds = mapOf(request.episodeId to preferred)
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "enqueueOrToggle scan failed episodeId=${request.episodeId}", e)
                    null
                }
                (scanResult as? StorageScanResult.Ready)?.data?.get(request.episodeId)
            } else {
                null
            }

            var metaToBackfill: Pair<DownloadEpisodeMeta, String?>? = null
            mutex.withLock {
                if (request.episodeId in removingIds) {
                    pendingReenqueue[request.episodeId] = request
                    return@withLock
                }
                val existing = safeDaoQuery("enqueueOrToggleQuery", null) {
                    downloadDao.queryByEpisodeId(request.episodeId)
                }
                when (DownloadTransitions.actionForStatus(existing?.status ?: DownloadStatus.NOT_STARTED.code)) {
                    DownloadAction.ENQUEUE -> {
                        if (existingMedia != null) {
                            val now = System.currentTimeMillis()
                            val adopted = DownloadTaskEntity(
                                episodeId = request.episodeId,
                                bangumiId = request.bangumiId,
                                videoFileId = existingMedia.videoFileId,
                                bangumiName = request.bangumiName,
                                bangumiNameCn = request.bangumiNameCn,
                                episodeNo = request.episodeNo,
                                episodeName = request.episodeName,
                                episodeNameCn = request.episodeNameCn,
                                coverUrl = request.coverUrl,
                                sourceUrl = request.sourceUrl,
                                localFilePath = existingMedia.location,
                                tempFilePath = null,
                                downloadedBytes = existingMedia.size,
                                totalBytes = existingMedia.size,
                                status = DownloadStatus.COMPLETED.code,
                                errorMessage = null,
                                createdAt = now,
                                updatedAt = now,
                                storageRootUri = existingMedia.storageRootUri,
                                fileLastModified = existingMedia.lastModified
                            )
                            val inserted = safeDaoWrite("enqueueAdoptCompleted") {
                                downloadDao.insertOrReplace(adopted)
                            }
                            if (inserted) {
                                metaToBackfill = buildMetaFromTask(
                                    task = adopted,
                                    fileName = existingMedia.displayName,
                                    completedAt = now
                                ) to existingMedia.storageRootUri
                            }
                        } else {
                            enqueueNewTaskLocked(request)
                            rebalanceLocked()
                        }
                    }

                    DownloadAction.PAUSE -> pauseLocked(request.episodeId)
                    DownloadAction.RESUME -> resumeLocked(request.episodeId)
                    DownloadAction.NONE -> Unit
                }
            }
            metaToBackfill?.let { (meta, rootUri) ->
                storageManager.writeEpisodeMetaSidecar(meta, rootUri)
            }
        }
    }

    private fun enqueueNewTaskLocked(request: EpisodeDownloadRequest) {
        val now = System.currentTimeMillis()
        safeDaoWrite("enqueueNewTask") {
            downloadDao.insertOrReplace(
                DownloadTaskEntity(
                    episodeId = request.episodeId,
                    bangumiId = request.bangumiId,
                    videoFileId = request.videoFileId,
                    bangumiName = request.bangumiName,
                    bangumiNameCn = request.bangumiNameCn,
                    episodeNo = request.episodeNo,
                    episodeName = request.episodeName,
                    episodeNameCn = request.episodeNameCn,
                    coverUrl = request.coverUrl,
                    sourceUrl = request.sourceUrl,
                    status = DownloadStatus.PENDING.code,
                    createdAt = now,
                    updatedAt = now,
                    storageRootUri = preferences.getPathConfig().activeStorageRootUri,
                    fileLastModified = 0L
                )
            )
        }
    }

    fun pause(episodeId: UUID) {
        scope.launch {
            ensureInitialized()
            mutex.withLock { pauseLocked(episodeId) }
        }
    }

    fun resume(episodeId: UUID) {
        scope.launch {
            ensureInitialized()
            mutex.withLock { resumeLocked(episodeId) }
        }
    }

    fun retry(episodeId: UUID) = resume(episodeId)

    fun pauseAll() {
        scope.launch {
            ensureInitialized()
            mutex.withLock { pauseAllLocked() }
        }
    }

    fun resumeAll() {
        scope.launch {
            ensureInitialized()
            mutex.withLock {
                val now = System.currentTimeMillis()
                val candidates = safeDaoQuery("resumeAllQuery", emptyList()) {
                    downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PAUSED.code) +
                        downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.FAILED.code)
                }
                candidates.filterNot { it.episodeId in removingIds }.forEach { task ->
                    safeDaoWrite("resumeAllUpdateStatus") {
                        downloadDao.updateStatus(
                            task.episodeId,
                            DownloadStatus.PENDING.code,
                            null,
                            now
                        )
                    }
                }
                rebalanceLocked()
            }
        }
    }

    /**
     * 删除任务并容错清盘(M-05):
     * 即使 SAF 权限已被撤回或外置卡已移除, 仍保证正常删除 Room 记录并在锁外回收闲置 URI 权限.
     */
    fun remove(episodeId: UUID) {
        scope.launch {
            ensureInitialized()
            val retired = mutex.withLock {
                if (!removingIds.add(episodeId)) {
                    pendingReenqueue.remove(episodeId)
                    return@launch
                }
                pendingReenqueue.remove(episodeId)
                jobs.retire(episodeId)
            }
            var cleanupHandle = IsolatedDeletionHandle()
            try {
                retired.forEach { it.join() }
                mutex.withLock {
                    val task = safeDaoQuery("removeQuery", null) {
                        downloadDao.queryByEpisodeId(episodeId)
                    }
                    cleanupHandle = runCatching {
                        storageManager.isolateTaskForDeletion(task, episodeId)
                    }.onFailure { e ->
                        Log.w(TAG, "isolateTaskForDeletion error episodeId=$episodeId", e)
                    }.getOrDefault(IsolatedDeletionHandle())

                    safeDaoWrite("deleteByEpisodeId") {
                        downloadDao.deleteByEpisodeId(episodeId)
                    }
                    removingIds.remove(episodeId)
                    val reenqueue = pendingReenqueue.remove(episodeId)
                    if (reenqueue != null) {
                        enqueueNewTaskLocked(reenqueue)
                    }
                    rebalanceLocked()
                }
            } catch (t: Throwable) {
                mutex.withLock {
                    removingIds.remove(episodeId)
                    pendingReenqueue.remove(episodeId)
                }
                throw t
            }
            storageManager.executeIsolatedCleanup(cleanupHandle)
        }
    }

    fun updateMaxConcurrency(limit: Int) {
        preferences.setMaxConcurrency(limit)
        scope.launch {
            ensureInitialized()
            mutex.withLock { rebalanceLocked() }
        }
    }

    fun onServiceTimeout() {
        scope.launch {
            ensureInitialized()
            mutex.withLock { pauseAllLocked() }
        }
    }

    // ------------------------------------------------------------------ 内部调度与执行

    private suspend fun pauseLocked(episodeId: UUID) {
        if (episodeId in removingIds) return
        jobs.retire(episodeId)
        val task = safeDaoQuery("pauseLockedQuery", null) {
            downloadDao.queryByEpisodeId(episodeId)
        }
        if (task != null && task.downloadStatus != DownloadStatus.COMPLETED) {
            persistTaskSnapshotLocked(
                task = task,
                targetStatus = DownloadStatus.PAUSED.code,
                errorMessage = task.errorMessage,
                now = System.currentTimeMillis()
            )
        }
        rebalanceLocked()
    }

    private suspend fun resumeLocked(episodeId: UUID) {
        if (episodeId in removingIds) return
        val task = safeDaoQuery("resumeLockedQuery", null) {
            downloadDao.queryByEpisodeId(episodeId)
        } ?: return
        if (DownloadTransitions.actionForStatus(task.status) != DownloadAction.RESUME) return
        safeDaoWrite("resumeLockedUpdateStatus") {
            downloadDao.updateStatus(
                episodeId,
                DownloadStatus.PENDING.code,
                null,
                System.currentTimeMillis()
            )
        }
        rebalanceLocked()
    }

    private suspend fun pauseAllLocked() {
        jobs.activeIds.forEach { id ->
            jobs.retire(id)
        }
        val now = System.currentTimeMillis()
        val activeTasks = safeDaoQuery("pauseAllQuery", emptyList()) {
            downloadDao.queryActiveTasks(
                DownloadStatus.DOWNLOADING.code,
                DownloadStatus.PENDING.code
            )
        }
        activeTasks.forEach { task ->
            persistTaskSnapshotLocked(
                task = task,
                targetStatus = DownloadStatus.PAUSED.code,
                errorMessage = task.errorMessage,
                now = now
            )
        }
        updateServiceStateLocked()
    }

    private suspend fun rebalanceLocked() {
        val limit = preferences.getMaxConcurrency()
        val now = System.currentTimeMillis()

        DownloadScheduler.selectActiveToPause(jobs.activeIds, limit).forEach { id ->
            jobs.retire(id)
            val task = safeDaoQuery("rebalanceDemoteQuery", null) {
                downloadDao.queryByEpisodeId(id)
            }
            if (task != null && task.downloadStatus != DownloadStatus.COMPLETED) {
                persistTaskSnapshotLocked(
                    task = task,
                    targetStatus = DownloadStatus.PENDING.code,
                    errorMessage = null,
                    now = now
                )
            }
        }

        val pendingTasks = safeDaoQuery("rebalancePendingQuery", emptyList()) {
            downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PENDING.code)
        }
        val toStart = DownloadScheduler.selectPendingToStart(
            pendingTasks.map { it.episodeId }
                .filterNot { jobs.isActive(it) || it in removingIds },
            jobs.activeCount,
            limit
        )
        toStart.forEach { id ->
            val task = safeDaoQuery("rebalanceStartQuery", null) {
                downloadDao.queryByEpisodeId(id)
            } ?: return@forEach
            if (task.downloadStatus != DownloadStatus.PENDING) return@forEach
            safeDaoWrite("rebalanceMarkDownloading") {
                downloadDao.updateStatus(
                    id,
                    DownloadStatus.DOWNLOADING.code,
                    null,
                    System.currentTimeMillis()
                )
            }
            startTask(id)
        }

        updateServiceStateLocked()
    }

    private fun startTask(episodeId: UUID) {
        var predecessors: List<Job> = emptyList()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            predecessors.forEach { it.join() }
            executeTask(episodeId)
        }
        val pending = jobs.register(episodeId, job)
        if (pending == null) {
            Log.w(TAG, "duplicate start ignored episodeId=$episodeId")
            job.cancel()
            return
        }
        predecessors = pending
        job.invokeOnCompletion {
            scope.launch {
                mutex.withLock {
                    onTaskJobFinishedLocked(episodeId, job)
                }
            }
        }
        job.start()
    }

    private suspend fun executeTask(episodeId: UUID) {
        val task = safeDaoQuery("executeTaskQuery", null) {
            downloadDao.queryByEpisodeId(episodeId)
        }
        if (task == null || task.downloadStatus != DownloadStatus.DOWNLOADING) {
            return
        }
        var preparedTarget: DownloadTarget? = null
        try {
            val videoFile = resolveVideoFile(task)
            if (videoFile == null) {
                failPreservingPartSnapshot(episodeId, context.getString(R.string.download_error_no_source))
                return
            }
            val resolvedUrl = when (
                val result = urlResolver.resolve(
                    preferences.getHost(),
                    videoFile.url,
                    videoFile.downloadUrl
                )
            ) {
                is DownloadUrlResolver.Result.Success -> result.url
                is DownloadUrlResolver.Result.Failure -> {
                    failPreservingPartSnapshot(episodeId, reasonMessage(result.reason))
                    return
                }
            }

            val currentRoot = preferences.getPathConfig().activeStorageRootUri
            val peersRemaining = computeActivePeersRemainingBytesSync(currentRoot, episodeId)
            val prepared = storageManager.prepareDownloadTarget(
                task = task,
                videoFileId = videoFile.id,
                fileName = videoFile.fileName,
                resolvedUrl = resolvedUrl,
                activePeersRemainingBytes = peersRemaining
            )
            preparedTarget = prepared.target

            // 先落库 updateSourceAndStorage, 确认提交成功后再清理已迁移的旧存储根 .part (B-03)
            val sourceCommitted = safeDaoWrite("updateSourceAndStorage") {
                downloadDao.updateSourceAndStorage(
                    episodeId = episodeId,
                    videoFileId = videoFile.id,
                    sourceUrl = videoFile.url ?: videoFile.downloadUrl,
                    tempFilePath = prepared.target.partLocation,
                    storageRootUri = prepared.target.storageRootUri,
                    downloadedBytes = prepared.initialBytes,
                    fileLastModified = prepared.initialLastModified,
                    updatedAt = System.currentTimeMillis()
                )
            }
            if (sourceCommitted) {
                prepared.cleanupMigratedOldSource()
            }

            val completed = downloader.download(
                url = resolvedUrl,
                target = prepared.target,
                savedEtag = task.etag,
                savedLastModified = task.lastModified,
                activePeersRemainingBytes = {
                    computeActivePeersRemainingBytesSync(prepared.target.storageRootUri, episodeId)
                },
                onMetadataResolved = { totalBytes, etag, lastModified ->
                    safeDaoWrite("updateMetadata") {
                        downloadDao.updateMetadata(
                            episodeId,
                            totalBytes,
                            etag,
                            lastModified,
                            System.currentTimeMillis()
                        )
                    }
                },
                onProgress = { downloadedBytes, totalBytes ->
                    safeDaoWrite("updateProgressIfStatus") {
                        downloadDao.updateProgressIfStatus(
                            episodeId,
                            downloadedBytes,
                            totalBytes,
                            DownloadStatus.DOWNLOADING.code,
                            System.currentTimeMillis()
                        )
                    }
                }
            )

            val completedAt = System.currentTimeMillis()
            val completedCommitted = safeDaoWrite("markCompletedWithStorage") {
                downloadDao.markCompletedWithStorage(
                    episodeId = episodeId,
                    status = DownloadStatus.COMPLETED.code,
                    localFilePath = completed.finalLocation,
                    storageRootUri = prepared.target.storageRootUri,
                    size = completed.size,
                    fileLastModified = completed.lastModified,
                    updatedAt = completedAt
                )
            }
            if (completedCommitted) {
                val sidecarFileName = prepared.finalDisplayName.ifBlank {
                    completed.finalLocation.substringAfterLast('/')
                }
                val sidecarMeta = DownloadEpisodeMeta(
                    schemaVersion = DownloadRecoveryPolicy.META_SCHEMA_VERSION,
                    episodeId = task.episodeId.toString(),
                    bangumiId = task.bangumiId.toString(),
                    videoFileId = videoFile.id.toString(),
                    bangumiName = task.bangumiName,
                    bangumiNameCn = task.bangumiNameCn,
                    episodeNo = task.episodeNo,
                    episodeName = task.episodeName,
                    episodeNameCn = task.episodeNameCn,
                    coverUrl = task.coverUrl,
                    sourceUrl = videoFile.url ?: videoFile.downloadUrl ?: task.sourceUrl,
                    fileName = sidecarFileName,
                    fileSize = completed.size,
                    completedAt = completedAt
                )
                storageManager.writeEpisodeMetaSidecar(sidecarMeta, prepared.target.storageRootUri)
            }
            Log.i(TAG, "task completed episodeId=$episodeId size=${completed.size}")
        } catch (e: CancellationException) {
            Log.d(TAG, "task cancelled episodeId=$episodeId")
            throw e
        } catch (e: ExternalFileTamperedException) {
            coroutineContext.ensureActive()
            Log.w(TAG, "part tampered externally episodeId=$episodeId deleted=${e.deleted}", e)
            runCatching { preparedTarget?.deletePart() }
            val message = context.getString(
                if (e.deleted) {
                    R.string.download_error_file_deleted_externally
                } else {
                    R.string.download_error_file_modified_externally
                }
            )
            failResettingPart(episodeId, message)
        } catch (e: InsufficientStorageException) {
            coroutineContext.ensureActive()
            Log.w(TAG, "insufficient storage episodeId=$episodeId", e)
            failPreservingPartSnapshot(episodeId, insufficientStorageMessage(e))
        } catch (e: StoragePermissionOrUnavailableException) {
            coroutineContext.ensureActive()
            Log.w(TAG, "storage unavailable episodeId=$episodeId reason=${e.reason}", e)
            failPreservingPartSnapshot(episodeId, storageIssueMessage(e.reason))
        } catch (e: SecurityException) {
            coroutineContext.ensureActive()
            Log.w(TAG, "storage security exception episodeId=$episodeId", e)
            failPreservingPartSnapshot(
                episodeId,
                context.getString(R.string.download_error_storage_permission)
            )
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            Log.e(TAG, "task failed episodeId=$episodeId", e)
            val latestAvail = runCatching {
                preparedTarget?.queryAvailableBytes() ?: DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
            }.getOrDefault(DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES)
            val message = if (InsufficientStorageClassifier.isInsufficientStorage(e, latestAvail)) {
                context.getString(R.string.download_error_insufficient_storage)
            } else {
                errorMessage(e)
            }
            failPreservingPartSnapshot(episodeId, message)
        }
    }

    /** 先查本地 `VideoFile` 缓存, 缺失时后台拉取一次并落库. */
    private suspend fun resolveVideoFile(task: DownloadTaskEntity): VideoFileEntity? {
        val cached = safeDaoQuery("queryVideoFiles", emptyList()) {
            database.videoFileDao().queryByEpisodeId(task.episodeId).orEmpty()
        }
        val preferred = task.videoFileId?.let { id -> cached.firstOrNull { it.id == id } }
        val chosen = preferred ?: cached.firstOrNull()
        if (chosen != null) {
            applySourceIfMissing(task, chosen)
            return chosen
        }

        if (!urlResolver.isValidHost(preferences.getHost())) {
            throw InvalidHostException()
        }
        val response = apiFactory.current().queryEpisode(task.episodeId.toString())
        if (!response.isSuccessful) {
            throw DownloadHttpException(response.code())
        }
        val wrapper = response.body()
        val entities = wrapper?.videoFiles?.map { videoFile ->
            gson.fromJson(gson.toJson(videoFile), VideoFileEntity::class.java)
        }.orEmpty()
        if (entities.isEmpty()) return null
        entities.forEach { entity ->
            safeDaoWrite("insertVideoFile") { database.videoFileDao().insert(entity) }
        }
        applySourceIfMissing(task, entities.first())
        return entities.first()
    }

    private fun applySourceIfMissing(task: DownloadTaskEntity, videoFile: VideoFileEntity) {
        if (task.videoFileId == videoFile.id && !task.sourceUrl.isNullOrBlank()) return
        safeDaoWrite("applySourceIfMissing") {
            downloadDao.updateSource(
                task.episodeId,
                videoFile.id,
                videoFile.url ?: videoFile.downloadUrl,
                task.tempFilePath,
                System.currentTimeMillis()
            )
        }
    }

    /**
     * 统一快照持久化:
     * - 存储不可达([PartSnapshotResult.Unavailable])时保留库内原 `downloadedBytes` / `fileLastModified`;
     * - 存储可达([PartSnapshotResult.Accessible])时写入真实磁盘长度(不存在归 0)与 `lastModified`.
     */
    private fun persistTaskSnapshotLocked(
        task: DownloadTaskEntity,
        targetStatus: Int,
        errorMessage: String?,
        now: Long
    ) {
        val (bytes, mtime) = resolvePersistedPartMetrics(task)
        safeDaoWrite("persistTaskSnapshot") {
            downloadDao.updateSnapshotAndStatus(
                episodeId = task.episodeId,
                downloadedBytes = bytes,
                totalBytes = task.totalBytes,
                fileLastModified = mtime,
                status = targetStatus,
                errorMessage = errorMessage,
                updatedAt = now
            )
        }
    }

    private fun failPreservingPartSnapshot(episodeId: UUID, message: String) {
        val now = System.currentTimeMillis()
        val task = safeDaoQuery("failSnapshotQuery", null) {
            downloadDao.queryByEpisodeId(episodeId)
        }
        val (bytes, mtime) = if (task != null) {
            resolvePersistedPartMetrics(task)
        } else {
            0L to 0L
        }
        safeDaoWrite("failWithSnapshotIfStatus") {
            downloadDao.failWithSnapshotIfStatus(
                episodeId = episodeId,
                expectedStatus = DownloadStatus.DOWNLOADING.code,
                failedStatus = DownloadStatus.FAILED.code,
                downloadedBytes = bytes,
                fileLastModified = mtime,
                errorMessage = message.take(MAX_ERROR_MESSAGE_LENGTH),
                updatedAt = now
            )
        }
    }

    private fun failResettingPart(episodeId: UUID, message: String) {
        val now = System.currentTimeMillis()
        var updatedRows = 0
        safeDaoWrite("failResettingPartStatus") {
            updatedRows = downloadDao.failWithSnapshotIfStatus(
                episodeId = episodeId,
                expectedStatus = DownloadStatus.DOWNLOADING.code,
                failedStatus = DownloadStatus.FAILED.code,
                downloadedBytes = 0L,
                fileLastModified = 0L,
                errorMessage = message.take(MAX_ERROR_MESSAGE_LENGTH),
                updatedAt = now
            )
        }
        if (updatedRows > 0) {
            safeDaoWrite("failResettingPartClearTemp") {
                downloadDao.resetCorruptedPartIfIdle(
                    episodeId = episodeId,
                    pausedStatus = DownloadStatus.PAUSED.code,
                    failedStatus = DownloadStatus.FAILED.code,
                    updatedAt = now
                )
            }
        }
    }

    private fun resolvePersistedPartMetrics(task: DownloadTaskEntity): Pair<Long, Long> {
        return when (val snapResult = storageManager.snapshotPart(task)) {
            is PartSnapshotResult.Unavailable -> task.downloadedBytes to task.fileLastModified
            is PartSnapshotResult.Accessible -> {
                val snap = snapResult.snapshot
                if (snap.exists) snap.length to snap.lastModified else 0L to 0L
            }
        }
    }

    private fun insufficientStorageMessage(error: InsufficientStorageException): String {
        if (error.requiredBytes > 0L && error.availableBytes >= 0L) {
            val req = Formatter.formatShortFileSize(context, error.requiredBytes)
            val avail = Formatter.formatShortFileSize(context, error.availableBytes)
            return context.getString(R.string.download_error_insufficient_storage_detail, req, avail)
        }
        return context.getString(R.string.download_error_insufficient_storage)
    }

    private fun storageIssueMessage(reason: StorageIssueReason): String = when (reason) {
        StorageIssueReason.RUNTIME_PERMISSION_DENIED,
        StorageIssueReason.SAF_PERMISSION_REVOKED ->
            context.getString(R.string.download_error_storage_permission)

        StorageIssueReason.DIRECTORY_MISSING,
        StorageIssueReason.NOT_WRITABLE,
        StorageIssueReason.MEDIA_UNMOUNTED ->
            context.getString(R.string.download_error_storage_unavailable)
    }

    private fun reasonMessage(reason: String): String = when (reason) {
        DownloadUrlResolver.REASON_NO_SOURCE ->
            context.getString(R.string.download_error_no_source)

        DownloadUrlResolver.REASON_INVALID_HOST ->
            context.getString(R.string.download_error_invalid_host)

        else -> context.getString(R.string.download_error_invalid_url)
    }

    private fun errorMessage(error: Exception): String = when (error) {
        is InvalidHostException ->
            reasonMessage(DownloadUrlResolver.REASON_INVALID_HOST)

        is DownloadHttpException ->
            context.getString(R.string.download_error_http, error.code)

        is IOException ->
            context.getString(R.string.download_error_io, error.message ?: "")

        else -> context.getString(R.string.download_error_unknown, error.message ?: "")
    }

    private suspend fun onTaskJobFinishedLocked(episodeId: UUID, finishedJob: Job?) {
        if (finishedJob == null) return
        if (!jobs.onFinished(episodeId, finishedJob)) {
            // 退场协程彻底关闭写句柄后补刷一次真实 .part 快照, 消除 pause/pauseAll/缩容
            // 早于关流落库导致的 downloadedBytes/fileLastModified 偏差(CR-03).
            if (!jobs.isActive(episodeId) && episodeId !in removingIds) {
                val pausedOrPending = safeDaoQuery("onRetiredJobFinishedQuery", null) {
                    downloadDao.queryByEpisodeId(episodeId)
                }
                if (pausedOrPending != null &&
                    (pausedOrPending.downloadStatus == DownloadStatus.PAUSED ||
                        pausedOrPending.downloadStatus == DownloadStatus.PENDING)
                ) {
                    persistTaskSnapshotLocked(
                        task = pausedOrPending,
                        targetStatus = pausedOrPending.status,
                        errorMessage = pausedOrPending.errorMessage,
                        now = System.currentTimeMillis()
                    )
                }
            }
            Log.d(TAG, "stale job finished, skip cleanup episodeId=$episodeId")
            return
        }
        val task = safeDaoQuery("onTaskJobFinishedQuery", null) {
            downloadDao.queryByEpisodeId(episodeId)
        }
        if (task != null && task.downloadStatus == DownloadStatus.DOWNLOADING) {
            persistTaskSnapshotLocked(
                task = task,
                targetStatus = DownloadStatus.PAUSED.code,
                errorMessage = task.errorMessage,
                now = System.currentTimeMillis()
            )
        }
        rebalanceLocked()
    }

    private fun updateServiceStateLocked() {
        val pendingIds = safeDaoQuery("updateServiceStateQuery", emptyList()) {
            downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PENDING.code)
        }
        val hasWork = jobs.activeCount > 0 || pendingIds.any { it.episodeId !in removingIds }
        if (hasWork) {
            EpisodeDownloadService.start(context)
        } else {
            EpisodeDownloadService.stop(context)
        }
    }

    /** 极限 0B 满盘下防护 `SQLiteFullException` 等数据库写异常, 杜绝崩溃. */
    private inline fun safeDaoWrite(operation: String, block: () -> Unit): Boolean {
        return try {
            block()
            true
        } catch (e: SQLiteException) {
            Log.e(TAG, "SQLite write failed ($operation)", e)
            false
        }
    }

    private inline fun <T> safeDaoQuery(operation: String, fallback: T, block: () -> T): T {
        return try {
            block()
        } catch (e: SQLiteException) {
            Log.e(TAG, "SQLite query failed ($operation)", e)
            fallback
        }
    }

    private fun collectPreferredVideoFileIds(
        episodeId: UUID,
        extraVideoFileId: UUID? = null
    ): Set<UUID> = buildSet {
        extraVideoFileId?.let(::add)
        safeDaoQuery("recoveryPreferredTask", null) {
            downloadDao.queryByEpisodeId(episodeId)?.videoFileId
        }?.let(::add)
        safeDaoQuery("recoveryPreferredVideoFiles", emptyList()) {
            database.videoFileDao().queryByEpisodeId(episodeId).orEmpty()
        }.forEach { add(it.id) }
    }

    private fun loadRoomMetaFallback(episodeId: UUID): DownloadEpisodeMeta? {
        val episode = safeDaoQuery("recoveryFallbackEpisode", null) {
            database.episodeDao().queryById(episodeId)
        } ?: return null
        val bangumiId = episode.bangumiId ?: return null
        val bangumi = safeDaoQuery("recoveryFallbackBangumi", null) {
            runCatching { database.bangumiDao().queryById(bangumiId) }.getOrNull()
        } ?: return null
        return DownloadEpisodeMeta(
            schemaVersion = DownloadRecoveryPolicy.META_SCHEMA_VERSION,
            episodeId = episode.id.toString(),
            bangumiId = bangumi.id.toString(),
            bangumiName = bangumi.name,
            bangumiNameCn = bangumi.nameCn,
            episodeNo = episode.episodeNo,
            episodeName = episode.name,
            episodeNameCn = episode.nameCn,
            coverUrl = episode.thumbnailImage?.url ?: bangumi.coverImage?.url ?: bangumi.cover
        )
    }

    private class InvalidHostException : IllegalStateException("invalid host")
}

internal fun buildMetaFromTask(
    task: DownloadTaskEntity,
    fileName: String,
    completedAt: Long
): DownloadEpisodeMeta = DownloadEpisodeMeta(
    schemaVersion = DownloadRecoveryPolicy.META_SCHEMA_VERSION,
    episodeId = task.episodeId.toString(),
    bangumiId = task.bangumiId.toString(),
    videoFileId = task.videoFileId?.toString(),
    bangumiName = task.bangumiName,
    bangumiNameCn = task.bangumiNameCn,
    episodeNo = task.episodeNo,
    episodeName = task.episodeName,
    episodeNameCn = task.episodeNameCn,
    coverUrl = task.coverUrl,
    sourceUrl = task.sourceUrl,
    fileName = fileName,
    fileSize = task.totalBytes.coerceAtLeast(0L),
    completedAt = completedAt
)

/**
 * Pure-Kotlin recovery orchestrator executing the lock-outside-scan + lock-inside-recheck
 * contract (architecture section 3.1.4). Separated internally so JVM tests exercise the exact
 * production recovery logic without Android framework stubs.
 */
internal class DownloadRecoveryCoordinator(
    private val ioDispatcher: CoroutineDispatcher,
    private val mutex: Mutex,
    private val isActiveOrRemoving: (UUID) -> Boolean,
    private val queryTask: (UUID) -> DownloadTaskEntity?,
    private val queryPreferredVideoFileIds: (UUID) -> Set<UUID>,
    private val queryRoomMetaFallback: (UUID) -> DownloadEpisodeMeta?,
    private val insertCompletedTask: (DownloadTaskEntity) -> Boolean,
    private val recoverFailedTask: (UUID, DownloadTaskEntity, ScannedMediaFile, Long) -> Boolean,
    private val scanEpisodes: suspend (Set<UUID>, Map<UUID, Set<UUID>>) -> StorageScanResult<Map<UUID, ScannedMediaFile>>,
    private val scanAll: suspend ((UUID) -> Set<UUID>) -> StorageScanResult<List<ScannedEpisodeEntry>>,
    private val writeMetaSidecar: suspend (DownloadEpisodeMeta, String?) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    suspend fun discoverForBangumi(
        bangumi: BangumiEntity,
        episodes: List<EpisodeEntity>
    ): Int = withContext(ioDispatcher) {
        if (episodes.isEmpty()) return@withContext 0
        val episodeById = episodes.associateBy { it.id }
        val candidateIds = mutableSetOf<UUID>()
        val preferredIds = mutableMapOf<UUID, Set<UUID>>()

        mutex.withLock {
            episodes.forEach { episode ->
                val existing = queryTask(episode.id)
                val action = DownloadRecoveryPolicy.decideRecoveryAction(
                    existingStatusCode = existing?.status,
                    isActiveOrRemoving = isActiveOrRemoving(episode.id)
                )
                if (action != RecoveryAction.KEEP_EXISTING) {
                    candidateIds.add(episode.id)
                    val ids = queryPreferredVideoFileIds(episode.id)
                    if (ids.isNotEmpty()) {
                        preferredIds[episode.id] = ids
                    }
                }
            }
        }
        if (candidateIds.isEmpty()) return@withContext 0

        val scanResult = scanEpisodes(candidateIds, preferredIds)
        val scannedMap = when (scanResult) {
            is StorageScanResult.Unavailable -> return@withContext 0
            is StorageScanResult.Ready -> scanResult.data
        }
        if (scannedMap.isEmpty()) return@withContext 0

        var recoveredCount = 0
        val sidecarsToWrite = mutableListOf<Pair<DownloadEpisodeMeta, String?>>()

        mutex.withLock {
            val now = clock()
            scannedMap.forEach { (episodeId, media) ->
                val episode = episodeById[episodeId] ?: return@forEach
                val existing = queryTask(episodeId)
                when (
                    DownloadRecoveryPolicy.decideRecoveryAction(
                        existingStatusCode = existing?.status,
                        isActiveOrRemoving = isActiveOrRemoving(episodeId)
                    )
                ) {
                    RecoveryAction.ADOPT_AS_COMPLETED -> {
                        val request = EpisodeDownloadRequest.from(episode, bangumi)
                        val adopted = DownloadTaskEntity(
                            episodeId = episodeId,
                            bangumiId = bangumi.id,
                            videoFileId = media.videoFileId,
                            bangumiName = request.bangumiName,
                            bangumiNameCn = request.bangumiNameCn,
                            episodeNo = request.episodeNo,
                            episodeName = request.episodeName,
                            episodeNameCn = request.episodeNameCn,
                            coverUrl = request.coverUrl,
                            sourceUrl = request.sourceUrl,
                            localFilePath = media.location,
                            tempFilePath = null,
                            downloadedBytes = media.size,
                            totalBytes = media.size,
                            status = DownloadStatus.COMPLETED.code,
                            errorMessage = null,
                            createdAt = now,
                            updatedAt = now,
                            storageRootUri = media.storageRootUri,
                            fileLastModified = media.lastModified
                        )
                        if (insertCompletedTask(adopted)) {
                            recoveredCount += 1
                            sidecarsToWrite.add(
                                buildMetaFromTask(adopted, media.displayName, now) to media.storageRootUri
                            )
                        }
                    }

                    RecoveryAction.RECOVER_FAILED_TO_COMPLETED -> {
                        if (existing != null && recoverFailedTask(episodeId, existing, media, now)) {
                            recoveredCount += 1
                            val updatedTask = existing.copy(
                                videoFileId = media.videoFileId,
                                localFilePath = media.location,
                                storageRootUri = media.storageRootUri,
                                downloadedBytes = media.size,
                                totalBytes = media.size,
                                fileLastModified = media.lastModified,
                                status = DownloadStatus.COMPLETED.code,
                                errorMessage = null,
                                updatedAt = now
                            )
                            sidecarsToWrite.add(
                                buildMetaFromTask(updatedTask, media.displayName, now) to media.storageRootUri
                            )
                        }
                    }

                    RecoveryAction.KEEP_EXISTING -> Unit
                }
            }
        }

        // Best-effort sidecar backfill strictly outside mutex.
        sidecarsToWrite.forEach { (meta, rootUri) ->
            writeMetaSidecar(meta, rootUri)
        }
        recoveredCount
    }

    suspend fun recoverAll(): DownloadRecoveryResult = withContext(ioDispatcher) {
        val scanResult = scanAll(queryPreferredVideoFileIds)
        val entries = when (scanResult) {
            is StorageScanResult.Unavailable -> {
                return@withContext DownloadRecoveryResult.StorageUnavailable(scanResult.health)
            }
            is StorageScanResult.Ready -> scanResult.data
        }
        if (entries.isEmpty()) {
            return@withContext DownloadRecoveryResult.Success(
                recoveredCount = 0,
                alreadyPresentCount = 0,
                skippedWithoutMetaCount = 0,
                failedCount = 0
            )
        }

        // Pre-resolve Room cache fallbacks outside mutex for entries without valid sidecar.
        val fallbackByEpisode = mutableMapOf<UUID, DownloadEpisodeMeta>()
        entries.forEach { entry ->
            if (entry.meta == null) {
                queryRoomMetaFallback(entry.episodeId)?.let { meta ->
                    fallbackByEpisode[entry.episodeId] = meta
                }
            }
        }

        var recoveredCount = 0
        var alreadyPresentCount = 0
        var skippedWithoutMetaCount = 0
        var failedCount = 0
        val sidecarsToWrite = mutableListOf<Pair<DownloadEpisodeMeta, String?>>()

        mutex.withLock {
            val now = clock()
            entries.forEach { entry ->
                val episodeId = entry.episodeId
                val media = entry.media
                val existing = queryTask(episodeId)
                when (
                    DownloadRecoveryPolicy.decideRecoveryAction(
                        existingStatusCode = existing?.status,
                        isActiveOrRemoving = isActiveOrRemoving(episodeId)
                    )
                ) {
                    RecoveryAction.KEEP_EXISTING -> {
                        alreadyPresentCount += 1
                    }

                    RecoveryAction.RECOVER_FAILED_TO_COMPLETED -> {
                        if (existing == null) {
                            failedCount += 1
                        } else if (recoverFailedTask(episodeId, existing, media, now)) {
                            recoveredCount += 1
                            if (entry.meta == null) {
                                val updatedTask = existing.copy(
                                    videoFileId = media.videoFileId,
                                    localFilePath = media.location,
                                    storageRootUri = media.storageRootUri,
                                    downloadedBytes = media.size,
                                    totalBytes = media.size,
                                    fileLastModified = media.lastModified,
                                    status = DownloadStatus.COMPLETED.code,
                                    errorMessage = null,
                                    updatedAt = now
                                )
                                sidecarsToWrite.add(
                                    buildMetaFromTask(updatedTask, media.displayName, now) to media.storageRootUri
                                )
                            }
                        } else {
                            failedCount += 1
                        }
                    }

                    RecoveryAction.ADOPT_AS_COMPLETED -> {
                        val meta = entry.meta ?: fallbackByEpisode[episodeId]
                        val bangumiId = meta?.bangumiId?.let {
                            DownloadRecoveryPolicy.parseCanonicalUuid(it)
                        }
                        if (meta == null || bangumiId == null) {
                            skippedWithoutMetaCount += 1
                        } else {
                            val adopted = DownloadTaskEntity(
                                episodeId = episodeId,
                                bangumiId = bangumiId,
                                videoFileId = media.videoFileId,
                                bangumiName = meta.bangumiName,
                                bangumiNameCn = meta.bangumiNameCn,
                                episodeNo = meta.episodeNo,
                                episodeName = meta.episodeName,
                                episodeNameCn = meta.episodeNameCn,
                                coverUrl = meta.coverUrl,
                                sourceUrl = meta.sourceUrl,
                                localFilePath = media.location,
                                tempFilePath = null,
                                downloadedBytes = media.size,
                                totalBytes = media.size,
                                status = DownloadStatus.COMPLETED.code,
                                errorMessage = null,
                                createdAt = meta.completedAt.takeIf { it > 0L } ?: now,
                                updatedAt = now,
                                storageRootUri = media.storageRootUri,
                                fileLastModified = media.lastModified
                            )
                            if (insertCompletedTask(adopted)) {
                                recoveredCount += 1
                                if (entry.meta == null) {
                                    sidecarsToWrite.add(
                                        buildMetaFromTask(adopted, media.displayName, now) to media.storageRootUri
                                    )
                                }
                            } else {
                                failedCount += 1
                            }
                        }
                    }
                }
            }
        }

        // Best-effort sidecar backfill strictly outside mutex.
        sidecarsToWrite.forEach { (meta, rootUri) ->
            writeMetaSidecar(meta, rootUri)
        }
        DownloadRecoveryResult.Success(
            recoveredCount = recoveredCount,
            alreadyPresentCount = alreadyPresentCount,
            skippedWithoutMetaCount = skippedWithoutMetaCount,
            failedCount = failedCount
        )
    }
}
