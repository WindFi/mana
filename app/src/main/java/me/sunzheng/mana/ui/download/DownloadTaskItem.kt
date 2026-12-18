package me.sunzheng.mana.ui.download

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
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

    const val COVER = "mana-download-task-cover"
    const val PLAY = "mana-download-task-play"
    const val TITLE = "mana-download-task-title"
    const val EPISODE = "mana-download-task-episode"
    const val STATUS = "mana-download-task-status"
    const val SIZE = "mana-download-task-size"
    const val DELETE = "mana-download-task-delete"

    fun item(episodeId: UUID): String = "mana-download-task-$episodeId"
}

/** 下载任务行封面与完成态播放按钮规格(封面尺寸与 `EpisodeList` 对齐为 4:3 横图). */
internal object DownloadTaskCoverSpec {
    val WIDTH = 128.dp
    val HEIGHT = 96.dp
    val PLAY_BUTTON_SIZE = 40.dp
    val PLAY_ICON_SIZE = 24.dp
}

/** 完成态渲染独立 Play 按钮; 未完成态复用 [EpisodeDownloadIndicator] 进度环. */
internal fun isCompletedPlayAction(status: DownloadStatus): Boolean =
    status == DownloadStatus.COMPLETED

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
 * 下载任务行(对位旧 `item_download_task.xml`).
 *
 * 封面规格对齐详情页 `EpisodeList`(128x96dp, 4:3 圆角); 完成态渲染独立 40dp 圆形 Play 按钮
 * 触发 [onPlay], 未完成态复用 [EpisodeDownloadIndicator] 触发 [onToggle]; 点击整行卡片均
 * 触发 [onOpenDetail] 跳转详情页.
 */
@Composable
fun DownloadTaskItem(
    row: DownloadTaskRow,
    onToggle: (DownloadTaskRow) -> Unit,
    onDelete: (DownloadTaskRow) -> Unit,
    onPlay: (DownloadTaskRow) -> Unit,
    modifier: Modifier = Modifier,
    onOpenDetail: (DownloadTaskRow) -> Unit = {},
) {
    val context = LocalContext.current
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(MaterialTheme.shapes.medium)
            .testTag(DownloadTaskItemTestTags.item(row.episodeId))
            .clickable { onOpenDetail(row) },
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(
                        width = DownloadTaskCoverSpec.WIDTH,
                        height = DownloadTaskCoverSpec.HEIGHT,
                    )
                    .clip(MaterialTheme.shapes.medium)
                    .testTag(DownloadTaskItemTestTags.COVER),
            ) {
                ManaImage(
                    url = row.coverUrl,
                    contentDescription = null,
                    width = DownloadTaskCoverSpec.WIDTH,
                    height = DownloadTaskCoverSpec.HEIGHT,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DownloadTaskCoverSpec.HEIGHT),
                verticalArrangement = Arrangement.Center,
            ) {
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
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(DownloadTaskItemTestTags.SIZE),
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            if (isCompletedPlayAction(row.status)) {
                DownloadTaskPlayButton(onClick = { onPlay(row) })
            } else {
                EpisodeDownloadIndicator(
                    status = row.status,
                    downloadedBytes = row.downloadedBytes,
                    totalBytes = row.totalBytes,
                    onClick = { onToggle(row) },
                )
            }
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

/** 完成态专用 40dp 圆形播放按钮(与详情页 `EpisodeDownloadIndicator` 分离, 避免耦合). */
@Composable
private fun DownloadTaskPlayButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.download_action_play)
    val baseViewConfiguration = LocalViewConfiguration.current
    val compactViewConfiguration = remember(baseViewConfiguration) {
        object : ViewConfiguration by baseViewConfiguration {
            override val minimumTouchTargetSize: DpSize = DpSize(
                DownloadTaskCoverSpec.PLAY_BUTTON_SIZE,
                DownloadTaskCoverSpec.PLAY_BUTTON_SIZE,
            )
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides compactViewConfiguration) {
        Box(
            modifier = modifier
                .size(DownloadTaskCoverSpec.PLAY_BUTTON_SIZE)
                .testTag(DownloadTaskItemTestTags.PLAY)
                .semantics {
                    contentDescription = description
                    role = Role.Button
                }
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mini_play_24dp),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(DownloadTaskCoverSpec.PLAY_ICON_SIZE),
            )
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

internal fun percentOf(downloadedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    return ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes)
        .toInt()
        .coerceIn(0, 100)
}
