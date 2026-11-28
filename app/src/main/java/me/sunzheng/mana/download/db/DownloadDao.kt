package me.sunzheng.mana.download.db

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import java.util.UUID

/**
 * 下载任务 DAO(架构设计文档 section 5.2-1).
 *
 * 所有写操作都设计为"单条 SQL 原子更新", 进度回调高频触发时不会整行覆盖并发字段;
 * 调用方必须保证在 `Dispatchers.IO` 上执行(`allowMainThreadQueries` 仅为历史兼容).
 */
@Dao
interface DownloadDao {

    @Query("SELECT * FROM download_task ORDER BY createdAt DESC")
    fun observeAllTasks(): LiveData<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_task WHERE bangumiId = :bangumiId ORDER BY createdAt DESC")
    fun observeTasksByBangumiId(bangumiId: UUID): LiveData<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_task WHERE episodeId = :episodeId LIMIT 1")
    fun observeTaskByEpisodeId(episodeId: UUID): LiveData<DownloadTaskEntity?>

    @Query("SELECT * FROM download_task WHERE episodeId = :episodeId LIMIT 1")
    fun queryByEpisodeId(episodeId: UUID): DownloadTaskEntity?

    @Query("SELECT * FROM download_task ORDER BY createdAt DESC")
    fun queryAll(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_task WHERE status = :status ORDER BY createdAt ASC")
    fun queryByStatusOrderByCreatedAsc(status: Int): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_task WHERE status IN (:downloadingStatus, :pendingStatus) ORDER BY createdAt ASC")
    fun queryActiveTasks(downloadingStatus: Int, pendingStatus: Int): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertOrReplace(entity: DownloadTaskEntity)

    @Query(
        "UPDATE download_task SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "status = :status, updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateProgress(
        episodeId: UUID,
        downloadedBytes: Long,
        totalBytes: Long,
        status: Int,
        updatedAt: Long
    )

    /**
     * 带状态断言的高频进度回写(CRer 阻塞项 1-3).
     *
     * 下载协程被取消后, 阻塞在网络读上的那一轮 `onProgress` 可能迟到; 用
     * `AND status = :expectedStatus` 把写入限定在"仍是下载中"的任务上,
     * 避免暂停 / 缩容 / 删除后被迟到的进展回调把状态又写回 `DOWNLOADING`.
     *
     * @return 实际更新行数(0 表示任务已被暂停 / 删除, 调用方应视为陈旧回调)
     */
    @Query(
        "UPDATE download_task SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId AND status = :expectedStatus"
    )
    fun updateProgressIfStatus(
        episodeId: UUID,
        downloadedBytes: Long,
        totalBytes: Long,
        expectedStatus: Int,
        updatedAt: Long
    ): Int

    @Query(
        "UPDATE download_task SET status = :status, errorMessage = :errorMessage, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateStatus(episodeId: UUID, status: Int, errorMessage: String?, updatedAt: Long)

    /**
     * 带状态断言的状态回写: 只允许把"仍在下载中"的任务置为失败.
     *
     * 取消竞态下 `cancel()` 触发的 `IOException` 不能把已暂停的任务改成 `FAILED`.
     */
    @Query(
        "UPDATE download_task SET status = :status, errorMessage = :errorMessage, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId AND status = :expectedStatus"
    )
    fun updateStatusIfStatus(
        episodeId: UUID,
        expectedStatus: Int,
        status: Int,
        errorMessage: String?,
        updatedAt: Long
    ): Int

    @Query(
        "UPDATE download_task SET totalBytes = :totalBytes, etag = :etag, lastModified = :lastModified, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateMetadata(
        episodeId: UUID,
        totalBytes: Long,
        etag: String?,
        lastModified: String?,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_task SET videoFileId = :videoFileId, sourceUrl = :sourceUrl, " +
            "tempFilePath = :tempFilePath, updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateSource(
        episodeId: UUID,
        videoFileId: UUID?,
        sourceUrl: String?,
        tempFilePath: String?,
        updatedAt: Long
    )

    /**
     * 冷启动归位: 上次进程被杀遗留的 `DOWNLOADING` / `PENDING` 统一置为 `PAUSED`.
     * 逐条的真实字节数校准由调用方先用 [updateProgress] 完成.
     */
    @Query(
        "UPDATE download_task SET status = :pausedStatus, updatedAt = :updatedAt " +
            "WHERE status IN (:downloadingStatus, :pendingStatus)"
    )
    fun resetActiveTasksOnColdStart(
        downloadingStatus: Int,
        pendingStatus: Int,
        pausedStatus: Int,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_task SET status = :status, localFilePath = :localFilePath, " +
            "tempFilePath = NULL, downloadedBytes = :size, totalBytes = :size, errorMessage = NULL, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun markCompleted(episodeId: UUID, status: Int, localFilePath: String, size: Long, updatedAt: Long)

    @Query("DELETE FROM download_task WHERE episodeId = :episodeId")
    fun deleteByEpisodeId(episodeId: UUID)

    @Query("SELECT * FROM download_task WHERE bangumiId = :bangumiId")
    fun queryByBangumiId(bangumiId: UUID): List<DownloadTaskEntity>

    @Query("SELECT DISTINCT storageRootUri FROM download_task WHERE storageRootUri IS NOT NULL")
    fun queryDistinctCustomStorageUris(): List<String>

    @Query(
        "UPDATE download_task SET videoFileId = :videoFileId, sourceUrl = :sourceUrl, " +
            "tempFilePath = :tempFilePath, storageRootUri = :storageRootUri, " +
            "downloadedBytes = :downloadedBytes, fileLastModified = :fileLastModified, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateSourceAndStorage(
        episodeId: UUID,
        videoFileId: UUID?,
        sourceUrl: String?,
        tempFilePath: String?,
        storageRootUri: String?,
        downloadedBytes: Long,
        fileLastModified: Long,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_task SET downloadedBytes = :downloadedBytes, totalBytes = :totalBytes, " +
            "fileLastModified = :fileLastModified, status = :status, errorMessage = :errorMessage, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun updateSnapshotAndStatus(
        episodeId: UUID,
        downloadedBytes: Long,
        totalBytes: Long,
        fileLastModified: Long,
        status: Int,
        errorMessage: String?,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_task SET downloadedBytes = :downloadedBytes, fileLastModified = :fileLastModified, " +
            "status = :failedStatus, errorMessage = :errorMessage, updatedAt = :updatedAt " +
            "WHERE episodeId = :episodeId AND status = :expectedStatus"
    )
    fun failWithSnapshotIfStatus(
        episodeId: UUID,
        expectedStatus: Int,
        failedStatus: Int,
        downloadedBytes: Long,
        fileLastModified: Long,
        errorMessage: String?,
        updatedAt: Long
    ): Int

    @Query(
        "UPDATE download_task SET status = :status, localFilePath = :localFilePath, " +
            "storageRootUri = :storageRootUri, tempFilePath = NULL, downloadedBytes = :size, " +
            "totalBytes = :size, fileLastModified = :fileLastModified, errorMessage = NULL, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId"
    )
    fun markCompletedWithStorage(
        episodeId: UUID,
        status: Int,
        localFilePath: String,
        storageRootUri: String?,
        size: Long,
        fileLastModified: Long,
        updatedAt: Long
    )

    @Query(
        "UPDATE download_task SET status = :failedStatus, localFilePath = NULL, tempFilePath = NULL, " +
            "downloadedBytes = 0, fileLastModified = 0, errorMessage = :errorMessage, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId AND status = :expectedCompletedStatus"
    )
    fun invalidateCompletedToFailed(
        episodeId: UUID,
        expectedCompletedStatus: Int,
        failedStatus: Int,
        errorMessage: String?,
        updatedAt: Long
    ): Int

    @Query(
        "UPDATE download_task SET tempFilePath = NULL, downloadedBytes = 0, fileLastModified = 0, " +
            "updatedAt = :updatedAt WHERE episodeId = :episodeId AND status IN (:pausedStatus, :failedStatus)"
    )
    fun resetCorruptedPartIfIdle(
        episodeId: UUID,
        pausedStatus: Int,
        failedStatus: Int,
        updatedAt: Long
    ): Int
}
