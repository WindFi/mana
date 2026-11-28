package me.sunzheng.mana.download.db

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.UUID

/**
 * 下载任务持久化实体(架构设计文档 section 3.3.1, 表名 `download_task`, 一集一条记录).
 *
 * Room 版本 v7 -> v8(`MIGRATION_7_8`) -> v9(`MIGRATION_8_9`),
 * 迁移 SQL 与本实体的字段类型/可空性/默认值严格一致.
 */
@Parcelize
@Entity(
    tableName = "download_task",
    indices = [Index("bangumiId"), Index("status")]
)
data class DownloadTaskEntity(
    @PrimaryKey
    @ColumnInfo
    val episodeId: UUID,

    @ColumnInfo
    val bangumiId: UUID,

    @ColumnInfo
    val videoFileId: UUID? = null,

    @ColumnInfo
    val bangumiName: String? = null,

    @ColumnInfo
    val bangumiNameCn: String? = null,

    @ColumnInfo(defaultValue = "0")
    val episodeNo: Int = 0,

    @ColumnInfo
    val episodeName: String? = null,

    @ColumnInfo
    val episodeNameCn: String? = null,

    @ColumnInfo
    val coverUrl: String? = null,

    /** 由接口拿到的原始视频路径(相对或绝对), 执行期再结合当前 host 补全. */
    @ColumnInfo
    val sourceUrl: String? = null,

    @ColumnInfo
    val localFilePath: String? = null,

    @ColumnInfo
    val tempFilePath: String? = null,

    @ColumnInfo(defaultValue = "0")
    val downloadedBytes: Long = 0,

    /** 总字节数; 服务端未返回 Content-Length 或长度未知时统一为 0 (UNKNOWN_TOTAL_BYTES). */
    @ColumnInfo(defaultValue = "0")
    val totalBytes: Long = UNKNOWN_TOTAL_BYTES,

    @ColumnInfo
    val etag: String? = null,

    @ColumnInfo
    val lastModified: String? = null,

    @ColumnInfo(defaultValue = "1")
    val status: Int = DownloadStatus.PENDING.code,

    @ColumnInfo
    val errorMessage: String? = null,

    @ColumnInfo
    val createdAt: Long = 0,

    @ColumnInfo
    val updatedAt: Long = 0,

    /** 自定义 SAF 根树 URI 字符串; null 表示默认应用专属目录(File 后端). */
    @ColumnInfo
    val storageRootUri: String? = null,

    /** 文件/文档最近一次合法关闭写句柄时的真实 lastModified 毫秒快照; 0 表示历史任务或未落盘. */
    @ColumnInfo(defaultValue = "0")
    val fileLastModified: Long = 0L
) : Parcelable {

    val downloadStatus: DownloadStatus
        get() = DownloadStatus.fromCode(status)

    companion object {
        const val UNKNOWN_TOTAL_BYTES = 0L
    }
}
