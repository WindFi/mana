package me.sunzheng.mana.ui.bangumi

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.bangumi.EpisodeUi

/**
 * 选集网格（对位旧 `RecyclerView` + `EpisodeAdapter`）。
 *
 * - 网格列宽自适应，`key` 用 `episodeId`，`contentType` 固定为 `episode`（架构 13.1 的列表硬约束）；
 * - 序号 / 标题 / 放送日 / 观看进度与基线一致，**未放送集**（`episodes.status != 2`）不可点、不可下载；
 * - 「看过态」用行内 `LinearProgressIndicator` 呈现；「当前集」用 `primaryContainer` + 边框高亮。
 */
@Composable
internal fun EpisodeList(
    episodes: List<EpisodeUi>,
    jaFirst: Boolean,
    header: @Composable () -> Unit,
    onEpisodeClick: (EpisodeUi) -> Unit,
    onDownloadClick: (EpisodeUi) -> Unit,
    modifier: Modifier = Modifier,
    emptyContent: (@Composable () -> Unit)? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(
            key = "detail-header",
            contentType = "detail-header",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            header()
        }
        if (episodes.isEmpty()) {
            if (emptyContent != null) {
                item(
                    key = "detail-empty",
                    contentType = "detail-empty",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    emptyContent()
                }
            }
        } else {
            items(
                items = episodes,
                key = { episode -> episode.id },
                contentType = { "episode" },
            ) { episode ->
                EpisodeGridItem(
                    episode = episode,
                    jaFirst = jaFirst,
                    onClick = { onEpisodeClick(episode) },
                    onDownloadClick = { onDownloadClick(episode) },
                )
            }
        }
    }
}

/** 单集卡片：序号 + 标题 + 放送日 + 观看进度 + 下载五态按钮。 */
@Composable
private fun EpisodeGridItem(
    episode: EpisodeUi,
    jaFirst: Boolean,
    onClick: () -> Unit,
    onDownloadClick: () -> Unit,
) {
    val containerColor = when {
        episode.isCurrent -> MaterialTheme.colorScheme.primaryContainer
        episode.watched -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = when {
        episode.isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
        episode.watched -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Card(
        onClick = { if (episode.aired) onClick() },
        enabled = episode.aired,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (episode.aired) 1f else DISABLED_ALPHA),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor,
            disabledContentColor = contentColor,
        ),
        border = if (episode.isCurrent) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.episode_template, episode.numberLabel),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (episode.aired) {
                    EpisodeDownloadIndicator(
                        status = episode.download?.status ?: DownloadStatus.NOT_STARTED,
                        downloadedBytes = episode.download?.downloadedBytes ?: 0L,
                        totalBytes = episode.download?.totalBytes ?: 0L,
                        onClick = onDownloadClick,
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = episodeTitle(episode, jaFirst),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (episode.aired) {
                    episode.airDate
                } else {
                    stringResource(R.string.compose_detail_not_aired)
                },
                style = MaterialTheme.typography.bodySmall,
                color = contentColor.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (episode.watchedPercent > 0) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { episode.watchedPercent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        }
    }
}

/** 集标题随「日文优先」切换；日文缺失时回退中文（基线 `LanguageSwitchUtils` 语义）。 */
internal fun episodeTitle(episode: EpisodeUi, jaFirst: Boolean): String {
    val ja = episode.name?.trim().orEmpty()
    val cn = episode.nameCn?.trim().orEmpty()
    return if (jaFirst) {
        ja.ifEmpty { cn }
    } else {
        cn.ifEmpty { ja }
    }
}

private const val DISABLED_ALPHA = 0.45f
