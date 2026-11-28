package me.sunzheng.mana.download.engine

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.VideoFileEntity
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
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 下载调度核心(架构设计文档 section 5.2-3 / T3).
 *
 * 线程模型: 所有对 [jobs] 登记表 / 数据库状态的变更都在 [mutex] 内串行执行, 保证快速连点,
 * 并发扩缩容, 暂停/删除之间的幂等性; 真正的网络/磁盘 IO 在 [scope](`Dispatchers.IO`)里跑.
 * 状态机迁移规则见 [DownloadTransitions], 并发补位/让位决策见 [DownloadScheduler],
 * "同一集最多一个活动 Job"的不变式由 [DownloadJobRegistry] 强制.
 */
@Singleton
class EpisodeDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val database: AppDatabase,
    private val apiFactory: DownloadEpisodeApiFactory,
    private val downloader: HttpRangeDownloader,
    private val preferences: DownloadPreferences,
    private val urlResolver: DownloadUrlResolver
) {

    companion object {
        private const val TAG = "EpisodeDownloadManager"
        const val DOWNLOAD_ROOT_DIR = "episode_downloads"
        private const val TRASH_PREFIX = ".trash-"
        private const val MAX_ERROR_MESSAGE_LENGTH = 160
        private val EXTENSION_REGEX = Regex("[a-z0-9]{1,5}")

        /**
         * 将待删任务的目录/文件原子重命名到独立 `.trash-*` 路径, 供调度锁外安全递归删盘.
         *
         * 这样在删除 DB 记录并释放调度锁后, 即使用户立刻重新下载同一集, 新任务写入
         * `episode_downloads/<episodeId>/` 时与旧清理路径完全隔离, 不会出现删新文件竞态.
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
                    // 极少数文件系统 rename 失败时同步清理, 确保同路径不遗留冲突文件.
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

        /** 冷启动时清理上次进程异常退出残留的 `.trash-*` 孤儿目录/文件. */
        internal fun cleanupOrphanedTrash(downloadRoot: File) {
            if (!downloadRoot.isDirectory) return
            downloadRoot.listFiles { _, name -> name.startsWith(TRASH_PREFIX) }
                ?.forEach { orphan ->
                    runCatching { orphan.deleteRecursively() }
                }
        }
    }

    /**
     * 调度作用域: 所有入口都是"投递即返回"(UI 不阻塞), 因此必须兜住未捕获异常,
     * 否则磁盘满 / 数据库异常会走默认 uncaught handler 直接崩进程.
     */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "uncaught exception in download scope", throwable)
        }
    )
    private val mutex = Mutex()
    private val initMutex = Mutex()
    private val gson = Gson()

    /**
     * 每集的下载 Job 登记表.
     *
     * 值必须按 [Job] 身份比较: `cancel()` 是异步的, 被取消的旧 Job 仍可能在网络读,
     * 甚至进入收尾逻辑; 只有"当前登记的同一 Job"才有资格回收槽位 / 回写状态.
     * 登记表同时记录每集**所有仍然存活的 Job**, 同一集再次启动前先 `join()` 掉它们
     * (在锁外等待), 确保旧协程都已经关闭 `.part` 的写句柄.
     */
    private val jobs = DownloadJobRegistry()

    /** 正在执行删除清理的剧集集合: 锁外 join 期间禁止 rebalance 捞起, 并串行化立即重下请求. */
    private val removingIds = mutableSetOf<UUID>()

    /** 删除退场期间若用户立刻重下同一集, 暂存请求待旧文件隔离与旧行删除后再入队. */
    private val pendingReenqueue = mutableMapOf<UUID, EpisodeDownloadRequest>()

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

    // ------------------------------------------------------------------ 初始化

    /** 冷启动惰性恢复: 把遗留的活跃/排队任务归位 `PAUSED`, 并用磁盘 `.part` 真实长度校准进度. */
    suspend fun ensureInitialized() {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                downloadDao.queryActiveTasks(
                    DownloadStatus.DOWNLOADING.code,
                    DownloadStatus.PENDING.code
                ).forEach { task ->
                    val bytes = actualPartLength(task)
                    downloadDao.updateProgress(
                        task.episodeId,
                        bytes,
                        task.totalBytes,
                        task.status,
                        now
                    )
                }
                downloadDao.resetActiveTasksOnColdStart(
                    DownloadStatus.DOWNLOADING.code,
                    DownloadStatus.PENDING.code,
                    DownloadStatus.PAUSED.code,
                    now
                )
                cleanupOrphanedTrash(downloadRootDir())
            }
            initialized = true
        }
    }

    fun ensureInitializedAsync() {
        scope.launch { ensureInitialized() }
    }

    // ------------------------------------------------------------------ 对外操作

    /** 详情页 / 管理页统一入口: 未开始 -> 入队; 排队/下载中 -> 暂停; 暂停/失败 -> 继续. */
    fun enqueueOrToggle(request: EpisodeDownloadRequest) {
        scope.launch {
            ensureInitialized()
            mutex.withLock {
                if (request.episodeId in removingIds) {
                    // 该集正在删除退场: 记录立即重下请求, 待旧目录隔离与旧记录删除后无缝入队.
                    pendingReenqueue[request.episodeId] = request
                    return@withLock
                }
                val existing = downloadDao.queryByEpisodeId(request.episodeId)
                when (DownloadTransitions.actionForStatus(existing?.status ?: DownloadStatus.NOT_STARTED.code)) {
                    DownloadAction.ENQUEUE -> {
                        enqueueNewTaskLocked(request)
                        rebalanceLocked()
                    }

                    DownloadAction.PAUSE -> pauseLocked(request.episodeId)
                    DownloadAction.RESUME -> resumeLocked(request.episodeId)
                    DownloadAction.NONE -> Unit
                }
            }
        }
    }

    private fun enqueueNewTaskLocked(request: EpisodeDownloadRequest) {
        val now = System.currentTimeMillis()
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
                updatedAt = now
            )
        )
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
                (
                    downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PAUSED.code) +
                        downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.FAILED.code)
                    ).filterNot { it.episodeId in removingIds }
                    .forEach { task ->
                    downloadDao.updateStatus(task.episodeId, DownloadStatus.PENDING.code, null, now)
                }
                rebalanceLocked()
            }
        }
    }

    /**
     * 删除任务并清盘.
     *
     * 关键点:
     * 1. `removingIds` 在锁内立即登记, 阻止锁外 `join()` 期间被 `rebalanceLocked()` 再次捞起;
     * 2. 旧协程退出并关闭 `.part` 写句柄后, 在锁内将旧目录/文件原子重命名到 `.trash-*` 再删库,
     *    确保用户删除后立即重下同一集(TC-CON-010)时新旧文件路径彻底隔离, 锁外异步删盘无竞态.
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
            var cleanupTargets: List<File> = emptyList()
            try {
                // 锁外等待: 旧协程关闭 .part 写句柄后再隔离文件, 避免边写边删.
                retired.forEach { it.join() }
                mutex.withLock {
                    val task = downloadDao.queryByEpisodeId(episodeId)
                    cleanupTargets = isolateFilesForDeletion(
                        downloadRoot = downloadRootDir(),
                        episodeId = episodeId,
                        tempFilePath = task?.tempFilePath,
                        localFilePath = task?.localFilePath
                    )
                    downloadDao.deleteByEpisodeId(episodeId)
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
            // 实际递归删盘放到调度锁外执行, 不阻塞下载队列, 也不影响已隔离的新任务.
            if (cleanupTargets.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    cleanupTargets.forEach { target ->
                        runCatching {
                            if (target.exists()) target.deleteRecursively()
                        }.onFailure {
                            Log.w(TAG, "delete file failed: ${target.absolutePath}", it)
                        }
                    }
                }
            }
        }
    }

    /** 并发数变更: 写配置并立即重平衡(扩容补位 / 缩容无损退回排队). */
    fun updateMaxConcurrency(limit: Int) {
        preferences.setMaxConcurrency(limit)
        scope.launch {
            ensureInitialized()
            mutex.withLock { rebalanceLocked() }
        }
    }

    /** 前台服务达到系统时限(Android 15+ `dataSync` 累计 6h): 保存断点并全部挂起. */
    fun onServiceTimeout() {
        scope.launch {
            ensureInitialized()
            mutex.withLock { pauseAllLocked() }
        }
    }

    // ------------------------------------------------------------------ 内部实现

    private suspend fun pauseLocked(episodeId: UUID) {
        if (episodeId in removingIds) return
        jobs.retire(episodeId)
        val task = downloadDao.queryByEpisodeId(episodeId)
        if (task != null && task.downloadStatus != DownloadStatus.COMPLETED) {
            downloadDao.updateProgress(
                episodeId,
                actualPartLength(task),
                task.totalBytes,
                DownloadStatus.PAUSED.code,
                System.currentTimeMillis()
            )
        }
        // 让出的槽位立即补位, 不再依赖被取消 Job 的迟到收尾(那条路径现在只做身份校验).
        rebalanceLocked()
    }

    private suspend fun resumeLocked(episodeId: UUID) {
        if (episodeId in removingIds) return
        val task = downloadDao.queryByEpisodeId(episodeId) ?: return
        // 幂等(CRer 复核阻塞项): 只有 PAUSED / FAILED 才允许续传.
        // 快速双击"继续"时第二次读到的是 PENDING / DOWNLOADING, 这里直接返回;
        // 否则会把正在下载的任务改回 PENDING, 并在同一集上启动第二个 Job.
        if (DownloadTransitions.actionForStatus(task.status) != DownloadAction.RESUME) return
        downloadDao.updateStatus(
            episodeId,
            DownloadStatus.PENDING.code,
            null,
            System.currentTimeMillis()
        )
        rebalanceLocked()
    }

    private suspend fun pauseAllLocked() {
        jobs.activeIds.forEach { id ->
            jobs.retire(id)
        }
        val now = System.currentTimeMillis()
        downloadDao.queryActiveTasks(
            DownloadStatus.DOWNLOADING.code,
            DownloadStatus.PENDING.code
        ).forEach { task ->
            downloadDao.updateProgress(
                task.episodeId,
                actualPartLength(task),
                task.totalBytes,
                DownloadStatus.PAUSED.code,
                now
            )
        }
        updateServiceStateLocked()
    }

    /**
     * 并发重平衡:
     * 1. 超出上限的活跃任务按"后进先出"无损退回 `PENDING`(保留 `.part` 与进度);
     * 2. 按 `createdAt ASC` 从 `PENDING` 补位;
     * 3. 根据最终是否有活跃/排队任务启停前台服务.
     */
    private suspend fun rebalanceLocked() {
        val limit = preferences.getMaxConcurrency()

        DownloadScheduler.selectActiveToPause(jobs.activeIds, limit).forEach { id ->
            jobs.retire(id)
            val task = downloadDao.queryByEpisodeId(id)
            if (task != null && task.downloadStatus != DownloadStatus.COMPLETED) {
                downloadDao.updateProgress(
                    id,
                    actualPartLength(task),
                    task.totalBytes,
                    DownloadStatus.PENDING.code,
                    System.currentTimeMillis()
                )
            }
        }

        val pendingTasks = downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PENDING.code)
        // 已在跑或正在删除退场的任务不得再次启动(否则同一个 `.part` 会有并发读写/删盘冲突).
        val toStart = DownloadScheduler.selectPendingToStart(
            pendingTasks.map { it.episodeId }
                .filterNot { jobs.isActive(it) || it in removingIds },
            jobs.activeCount,
            limit
        )
        toStart.forEach { id ->
            val task = downloadDao.queryByEpisodeId(id) ?: return@forEach
            downloadDao.updateStatus(
                id,
                DownloadStatus.DOWNLOADING.code,
                null,
                System.currentTimeMillis()
            )
            startTask(id)
        }

        updateServiceStateLocked()
    }

    private fun startTask(episodeId: UUID) {
        // 同一集可能刚被暂停 / 缩容取消: 先等旧协程真正退出(锁外 join),
        // 确保它已经关闭 `.part` 的写句柄, 否则同一集会出现两个协程并发写盘.
        var predecessors: List<Job> = emptyList()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            predecessors.forEach { it.join() }
            executeTask(episodeId)
        }
        // 兜底不变式: 该集已有活动 Job(典型场景是管理页快速双击"继续",
        // 两次点击都基于旧快照)时直接拒绝本次启动, 绝不能覆盖登记,
        // 否则旧 Job 会失去跟踪并和新 Job 并发 append 同一个 `.part`.
        val pending = jobs.register(episodeId, job)
        if (pending == null) {
            Log.w(TAG, "duplicate start ignored episodeId=$episodeId")
            job.cancel()
            return
        }
        predecessors = pending
        // 使用 invokeOnCompletion 回收槽位: 即使 job 在进入协程体前即被取消, 也必能清理 live 登记.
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
        val task = downloadDao.queryByEpisodeId(episodeId)
        if (task == null || task.downloadStatus != DownloadStatus.DOWNLOADING) {
            return
        }
        try {
            val videoFile = resolveVideoFile(task)
            if (videoFile == null) {
                fail(episodeId, context.getString(R.string.download_error_no_source))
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
                    fail(episodeId, reasonMessage(result.reason))
                    return
                }
            }

            val files = buildFileLayout(
                episodeId = episodeId,
                videoFileId = videoFile.id,
                fileName = videoFile.fileName,
                url = resolvedUrl
            )
            downloadDao.updateSource(
                episodeId,
                videoFile.id,
                videoFile.url ?: videoFile.downloadUrl,
                files.partFile.absolutePath,
                System.currentTimeMillis()
            )

            val finalFile = downloader.download(
                url = resolvedUrl,
                partFile = files.partFile,
                finalFile = files.finalFile,
                savedEtag = task.etag,
                savedLastModified = task.lastModified,
                onMetadataResolved = { totalBytes, etag, lastModified ->
                    downloadDao.updateMetadata(
                        episodeId,
                        totalBytes,
                        etag,
                        lastModified,
                        System.currentTimeMillis()
                    )
                },
                onProgress = { downloadedBytes, totalBytes ->
                    // 条件更新: 任务已被暂停 / 缩容 / 删除时, 迟到的进展回调不得把状态写回下载中.
                    downloadDao.updateProgressIfStatus(
                        episodeId,
                        downloadedBytes,
                        totalBytes,
                        DownloadStatus.DOWNLOADING.code,
                        System.currentTimeMillis()
                    )
                }
            )

            downloadDao.markCompleted(
                episodeId,
                DownloadStatus.COMPLETED.code,
                finalFile.absolutePath,
                finalFile.length(),
                System.currentTimeMillis()
            )
            Log.i(TAG, "task completed episodeId=$episodeId size=${finalFile.length()}")
        } catch (e: CancellationException) {
            // 暂停 / 并发缩容 / 删除: 保留 .part, 状态由调用方写入, 这里不记失败.
            Log.d(TAG, "task cancelled episodeId=$episodeId")
            throw e
        } catch (e: Exception) {
            // 取消触发的 IO 异常(OkHttp call.cancel())必须按"取消"处理, 不能落成 FAILED.
            coroutineContext.ensureActive()
            Log.e(TAG, "task failed episodeId=$episodeId", e)
            fail(episodeId, errorMessage(e))
        }
    }

    /** 先查本地 `VideoFile` 缓存, 缺失时后台拉取一次并落库(T3-4). */
    private suspend fun resolveVideoFile(task: DownloadTaskEntity): VideoFileEntity? {
        val cached = database.videoFileDao().queryByEpisodeId(task.episodeId).orEmpty()
        val preferred = task.videoFileId?.let { id -> cached.firstOrNull { it.id == id } }
        val chosen = preferred ?: cached.firstOrNull()
        if (chosen != null) {
            applySourceIfMissing(task, chosen)
            return chosen
        }

        // 无本地 VideoFile 缓存时需走 Retrofit 拉取片源, 前置校验 Host 避免抛出原始 IllegalArgumentException.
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
        entities.forEach { database.videoFileDao().insert(it) }
        applySourceIfMissing(task, entities.first())
        return entities.first()
    }

    private fun applySourceIfMissing(task: DownloadTaskEntity, videoFile: VideoFileEntity) {
        if (task.videoFileId == videoFile.id && !task.sourceUrl.isNullOrBlank()) return
        downloadDao.updateSource(
            task.episodeId,
            videoFile.id,
            videoFile.url ?: videoFile.downloadUrl,
            task.tempFilePath,
            System.currentTimeMillis()
        )
    }

    private fun downloadRootDir(): File = File(
        context.getExternalFilesDir(null) ?: context.filesDir,
        DOWNLOAD_ROOT_DIR
    )

    private fun buildFileLayout(
        episodeId: UUID,
        videoFileId: UUID,
        fileName: String?,
        url: String
    ): TaskFiles {
        val dir = File(downloadRootDir(), episodeId.toString())
        dir.mkdirs()
        val extension = resolveExtension(fileName, url)
        return TaskFiles(
            partFile = File(dir, "$videoFileId.part"),
            finalFile = File(dir, "$videoFileId.$extension")
        )
    }

    private fun resolveExtension(fileName: String?, url: String?): String {
        val fromName = fileName?.substringAfterLast('/')
            ?.substringAfterLast('.')
            ?.lowercase()
            ?.takeIf { it.matches(EXTENSION_REGEX) }
        if (fromName != null) return fromName
        val fromUrl = url?.substringBefore('?')
            ?.substringAfterLast('/')
            ?.substringAfterLast('.', "")
            ?.lowercase()
            ?.takeIf { it.matches(EXTENSION_REGEX) }
        return fromUrl ?: "mp4"
    }

    private fun actualPartLength(task: DownloadTaskEntity): Long {
        val part = task.tempFilePath?.let { File(it) }
        return if (part != null && part.exists()) part.length() else task.downloadedBytes
    }

    /** 只有"仍在下载中"的任务才允许落成失败, 避免取消竞态把已暂停的项目标成 FAILED. */
    private fun fail(episodeId: UUID, message: String) {
        downloadDao.updateStatusIfStatus(
            episodeId,
            DownloadStatus.DOWNLOADING.code,
            DownloadStatus.FAILED.code,
            message.take(MAX_ERROR_MESSAGE_LENGTH),
            System.currentTimeMillis()
        )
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

    /**
     * 任务协程结束后的统一收尾: 回收槽位, 补一次"取消竞态"兜底(取消瞬间的进度回调
     * 可能把状态又写回 DOWNLOADING), 再重平衡队列.
     *
     * 必须做 **Job 身份校验**(CRer 阻塞项 1): 该集可能已被"暂停->恢复 / 缩容->扩容 /
     * 删除->重下"接管为新 Job, 此时旧 Job 的迟到收尾若直接回收槽位,
     * 会把新 Job 摘掉(却不取消它), 把状态写回 PAUSED, 再让 rebalance 起第三个 Job,
     * 最终两个协程并发 append 同一个 `.part`.
     */
    private suspend fun onTaskJobFinishedLocked(episodeId: UUID, finishedJob: Job?) {
        if (finishedJob == null) return
        if (!jobs.onFinished(episodeId, finishedJob)) {
            Log.d(TAG, "stale job finished, skip cleanup episodeId=$episodeId")
            return
        }
        val task = downloadDao.queryByEpisodeId(episodeId)
        if (task != null && task.downloadStatus == DownloadStatus.DOWNLOADING) {
            downloadDao.updateProgress(
                episodeId,
                actualPartLength(task),
                task.totalBytes,
                DownloadStatus.PAUSED.code,
                System.currentTimeMillis()
            )
        }
        rebalanceLocked()
    }

    private fun updateServiceStateLocked() {
        val hasWork = jobs.activeCount > 0 ||
            downloadDao.queryByStatusOrderByCreatedAsc(DownloadStatus.PENDING.code)
                .any { it.episodeId !in removingIds }
        if (hasWork) {
            EpisodeDownloadService.start(context)
        } else {
            EpisodeDownloadService.stop(context)
        }
    }

    private class InvalidHostException : IllegalStateException("invalid host")

    private data class TaskFiles(val partFile: File, val finalFile: File)
}
