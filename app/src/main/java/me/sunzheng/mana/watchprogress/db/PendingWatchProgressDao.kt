package me.sunzheng.mana.watchprogress.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import java.util.UUID

/**
 * DAO for [PendingWatchProgressEntity].
 *
 * Delete and failure status updates are guarded by [snapshotUpdatedAtMs] (CAS)
 * so newer progress recorded during an in-flight HTTP sync is never overwritten or deleted.
 */
@Dao
interface PendingWatchProgressDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(entity: PendingWatchProgressEntity)

    @Query("SELECT * FROM pending_watch_progress WHERE userName = :userName AND episodeId = :episodeId")
    fun queryByKey(userName: String, episodeId: UUID): PendingWatchProgressEntity?

    @Query(
        "SELECT * FROM pending_watch_progress " +
            "WHERE userName = :userName AND hostOrigin = :hostOrigin " +
            "AND syncStatus = :pendingStatus AND nextRetryAtMs <= :nowMs " +
            "ORDER BY updatedAtMs ASC LIMIT :limit"
    )
    fun queryDuePending(
        userName: String,
        hostOrigin: String,
        nowMs: Long,
        limit: Int,
        pendingStatus: Int = PendingWatchProgressEntity.SYNC_STATUS_PENDING
    ): List<PendingWatchProgressEntity>

    @Query(
        "SELECT COUNT(*) FROM pending_watch_progress " +
            "WHERE userName = :userName AND hostOrigin = :hostOrigin " +
            "AND syncStatus = :pendingStatus"
    )
    fun countPending(
        userName: String,
        hostOrigin: String,
        pendingStatus: Int = PendingWatchProgressEntity.SYNC_STATUS_PENDING
    ): Int

    @Query(
        "DELETE FROM pending_watch_progress " +
            "WHERE userName = :userName AND episodeId = :episodeId " +
            "AND updatedAtMs <= :snapshotUpdatedAtMs"
    )
    fun deleteIfNotUpdatedAfter(
        userName: String,
        episodeId: UUID,
        snapshotUpdatedAtMs: Long
    ): Int

    @Query(
        "UPDATE pending_watch_progress " +
            "SET retryCount = :retryCount, nextRetryAtMs = :nextRetryAtMs, lastError = :lastError " +
            "WHERE userName = :userName AND episodeId = :episodeId " +
            "AND updatedAtMs <= :snapshotUpdatedAtMs"
    )
    fun recordRetryableFailure(
        userName: String,
        episodeId: UUID,
        snapshotUpdatedAtMs: Long,
        retryCount: Int,
        nextRetryAtMs: Long,
        lastError: String?
    ): Int

    @Query(
        "UPDATE pending_watch_progress " +
            "SET syncStatus = :failedStatus, lastError = :lastError " +
            "WHERE userName = :userName AND episodeId = :episodeId " +
            "AND updatedAtMs <= :snapshotUpdatedAtMs"
    )
    fun markPermanentFailure(
        userName: String,
        episodeId: UUID,
        snapshotUpdatedAtMs: Long,
        lastError: String?,
        failedStatus: Int = PendingWatchProgressEntity.SYNC_STATUS_FAILED_PERMANENT
    ): Int

    @Query(
        "UPDATE pending_watch_progress " +
            "SET nextRetryAtMs = 0 " +
            "WHERE userName = :userName AND hostOrigin = :hostOrigin " +
            "AND syncStatus = :pendingStatus"
    )
    fun resetRetryBackoff(
        userName: String,
        hostOrigin: String,
        pendingStatus: Int = PendingWatchProgressEntity.SYNC_STATUS_PENDING
    ): Int
}
