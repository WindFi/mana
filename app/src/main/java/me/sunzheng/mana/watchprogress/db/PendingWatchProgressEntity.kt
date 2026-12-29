package me.sunzheng.mana.watchprogress.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import java.util.UUID

/**
 * Room v10 offline-first watch progress queue table.
 *
 * Intentionally has no foreign keys so offline playback of locally recovered episodes
 * can persist progress even when bangumi/episode rows are absent.
 * Uses 64-bit millisecond timestamps to avoid Float truncation on epoch millis.
 */
@Entity(
    tableName = "pending_watch_progress",
    primaryKeys = ["userName", "episodeId"],
    indices = [
        Index(
            name = "index_pending_watch_progress_user_origin_status",
            value = ["userName", "hostOrigin", "syncStatus", "nextRetryAtMs"]
        ),
        Index(
            name = "index_pending_watch_progress_bangumiId",
            value = ["bangumiId"]
        )
    ]
)
data class PendingWatchProgressEntity(
    val userName: String,
    val episodeId: UUID,
    val bangumiId: UUID,
    val hostOrigin: String,
    val lastWatchPosition: Float,
    val percentage: Float,
    @ColumnInfo(defaultValue = "0")
    val isFinished: Boolean = false,
    val lastWatchTimeMs: Long,
    val updatedAtMs: Long,
    @ColumnInfo(defaultValue = "0")
    val syncStatus: Int = SYNC_STATUS_PENDING,
    @ColumnInfo(defaultValue = "0")
    val retryCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val nextRetryAtMs: Long = 0L,
    val lastError: String? = null
) {
    companion object {
        const val SYNC_STATUS_PENDING = 0
        const val SYNC_STATUS_FAILED_PERMANENT = 2
    }
}
