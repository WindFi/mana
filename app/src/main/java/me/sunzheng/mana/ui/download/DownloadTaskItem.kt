package me.sunzheng.mana.ui.download

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.ui.bangumi.EpisodeDownloadIndicator
import me.sunzheng.mana.ui.components.ManaImage
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

/** 下载任务行的仪器测试锚点。 */
object DownloadTaskItemTestTags {

    const val TITLE = "mana-download-task-title"
    const val EPISODE = "mana-download-task-episode"
    const val STATUS = "mana-download-task-status"
    const val SIZE = "mana-download-task-size"
    const val DELETE = "mana-download-task-delete"

    fun item(episodeId: UUID): String = "mana-download-task-$episodeId"
}

/**
 * 下载任务行的不可变展示模型。
 *
 * 只承载展示所需字段（String / 枚举 / 基础类型 / UUID），原始 Room 实体留在 ViewModel 内部；
 * `@Immutable` 让 Compose 在列表局部刷新时能跳过内容未变的行。
 */
@Immutable
data class DownloadTaskRow(
    val episodeId: UUID,
    val bangumiId: UUID,
    val bangumiName: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val coverUrl: String?,
    val status: DownloadStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val errorMessage: String?,
)

/** Room 实体 → 不可变行模型；标题选择与封面补全语义与旧 `DownloadTaskAdapter` 逐字一致。 */
internal fun DownloadTaskEntity.toDownloadTaskRow(
    jaFirst: Boolean,
    coverHost: String,
): DownloadTaskRow = DownloadTaskRow(
    episodeId = episodeId,
    bangumiId = bangumiId,
    bangumiName = titleFor(jaFirst, bangumiName, bangumiNameCn),
    episodeNumber = episodeNo,
    episodeTitle = titleFor(jaFirst, episodeName, episodeNameCn),
    coverUrl = resolveDownloadCoverUrl(coverUrl, coverHost),
    status = DownloadStatus.fromCode(status),
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    errorMessage = errorMessage,
)

/**
 * 基线 `LanguageSwitchUtils.switchLanguageToJa(context, ja, cn) ?: cn ?: ja ?: ""` 的纯函数版。
 *
 * 日文优先开关与原文读取仍在 `DownloadUiPreferences` / ViewModel 里完成，本函数无 Android 依赖。
 */
internal fun titleFor(jaFirst: Boolean, ja: String?, cn: String?): String =
    (if (jaFirst) ja else cn) ?: cn ?: ja ?: ""

/**
 * 封面地址补全（与旧 `DownloadTaskAdapter.resolveCoverUrl` 完全一致）：
 * 已是绝对 URL 则原样使用，否则拼当前 host；host 为空时返回 null（不发起无效请求）。
 */
internal fun resolveDownloadCoverUrl(rawUrl: String?, host: String): String? {
    val url = rawUrl?.trim().orEmpty()
    if (url.isEmpty()) return null
    if (url.toHttpUrlOrNull() != null) return url
    val base = host.trim()
    if (base.isEmpty()) return null
    return base.trimEnd('/') + "/" + url.trimStart('/')
}

/**
 * 下载任务行（对位旧 `item_download_task.xml`）。
 *
 * 复用 T4 的 [EpisodeDownloadIndicator]（五态图标 + 进度环）与 T1 的 [ManaImage]（Coil 3），
 * 不复制下载按钮的状态机；点击语义与旧 `DownloadTaskAdapter` 一致：
 * 完成态点按播放本地文件，其余状态点按暂停 / 继续 / 重试。
 */
@Composable
fun DownloadTaskItem(
    row: DownloadTaskRow,
    onToggle: (DownloadTaskRow) -> Unit,
    onDelete: (DownloadTaskRow) -> Unit,
    onPlay: (DownloadTaskRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val completed = row.status == DownloadStatus.COMPLETED
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag(DownloadTaskItemTestTags.item(row.episodeId))
            .clickable(enabled = completed) { onPlay(row) },
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ManaImage(
                url = row.coverUrl,
                contentDescription = null,
                width = 56.dp,
                height = 76.dp,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.bangumiName.ifBlank { row.episodeTitle },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(DownloadTaskItemTestTags.TITLE),
                )
                Text(
                    text = episodeLabel(row),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(DownloadTaskItemTestTags.EPISODE),
                )
                Text(
                    text = statusText(row),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(DownloadTaskItemTestTags.STATUS),
                )
                Text(
                    text = sizeText(context, row),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.testTag(DownloadTaskItemTestTags.SIZE),
                )
            }
            EpisodeDownloadIndicator(
                status = row.status,
                downloadedBytes = row.downloadedBytes,
                totalBytes = row.totalBytes,
                onClick = { if (completed) onPlay(row) else onToggle(row) },
            )
            IconButton(
                onClick = { onDelete(row) },
                modifier = Modifier.testTag(DownloadTaskItemTestTags.DELETE),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_24dp),
                    contentDescription = stringResource(R.string.download_action_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun episodeLabel(row: DownloadTaskRow): String {
    val episodeNo = stringResource(R.string.episode_template, row.episodeNumber)
    return if (row.episodeTitle.isBlank()) episodeNo else "$episodeNo ${row.episodeTitle}"
}

@Composable
private fun statusText(row: DownloadTaskRow): String = when (row.status) {
    DownloadStatus.NOT_STARTED -> stringResource(R.string.download_status_not_started)
    DownloadStatus.PENDING -> stringResource(R.string.download_status_pending)
    DownloadStatus.DOWNLOADING -> stringResource(
        R.string.download_status_downloading,
        percentOf(row.downloadedBytes, row.totalBytes),
    )

    DownloadStatus.PAUSED -> stringResource(R.string.download_status_paused)
    DownloadStatus.COMPLETED -> stringResource(R.string.download_status_completed)
    DownloadStatus.FAILED -> row.errorMessage
        ?.takeIf { it.isNotBlank() }
        ?.let { stringResource(R.string.download_status_failed_reason, it) }
        ?: stringResource(R.string.download_status_failed)
}

@Composable
private fun sizeText(context: Context, row: DownloadTaskRow): String {
    val downloaded = remember(row.downloadedBytes) {
        Formatter.formatShortFileSize(context, row.downloadedBytes)
    }
    if (row.totalBytes <= 0L) {
        return stringResource(R.string.download_size_downloaded, downloaded)
    }
    val total = remember(row.totalBytes) {
        Formatter.formatShortFileSize(context, row.totalBytes)
    }
    return stringResource(R.string.download_size_format, downloaded, total)
}

private fun percentOf(downloadedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    return ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes)
        .toInt()
        .coerceIn(0, 100)
}
