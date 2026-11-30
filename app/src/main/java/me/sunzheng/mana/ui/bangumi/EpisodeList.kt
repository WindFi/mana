package me.sunzheng.mana.ui.bangumi

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.utils.HostUtil

/**
 * 详情页选集列表（对位旧 `RecyclerView` + `EpisodeAdapter` 的单列行式布局）。
 *
 * - 单列纵向列表，每行左侧 128×96dp 封面、右侧集号 / 标题 / 放送日，行尾 40dp 下载按钮；
 * - 列表按 `episodeNo` **倒序**，最新集在最上方（TC-056，顺序反了判失败）；
 * - 未放送集取消点击并隐藏下载按钮，**不置灰**；
 * - 封面底部 3dp 观看进度条；「看过态」与「当前集」保留基线的高亮语义；
 * - 封面空 URL / 未加载完成时由 [ManaImage] 显示同尺寸占位块（TC-010）。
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
    listState: LazyListState = rememberLazyListState(),
    coverHost: String? = null,
) {
    // 顺序在列表侧再锁一次：调用方传入任何顺序都按 episodeNo 倒序呈现。
    val orderedEpisodes = remember(episodes) {
        episodes.sortedByDescending { episode -> episode.episodeNo }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item(
            key = "detail-header",
            contentType = "detail-header",
        ) {
            header()
        }
        if (orderedEpisodes.isEmpty()) {
            if (emptyContent != null) {
                item(
                    key = "detail-empty",
                    contentType = "detail-empty",
                ) {
                    emptyContent()
                }
            }
        } else {
            items(
                items = orderedEpisodes,
                key = { episode -> episode.id },
                contentType = { "episode" },
            ) { episode ->
                EpisodeRow(
                    episode = episode,
                    jaFirst = jaFirst,
                    coverHost = coverHost,
                    onClick = { onEpisodeClick(episode) },
                    onDownloadClick = { onDownloadClick(episode) },
                )
            }
        }
    }
}

/** 单行选集：128×96 封面 + 集号 / 标题 / 放送日 + 40dp 下载按钮。 */
@Composable
private fun EpisodeRow(
    episode: EpisodeUi,
    jaFirst: Boolean,
    coverHost: String?,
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag(BangumiDetailsTestTags.episodeRow(episode.id.toString()))
            .clickable(enabled = episode.aired, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
            // 未放送集不置灰：禁用态与普通态同色，只取消点击（TC-056）。
            disabledContainerColor = containerColor,
            disabledContentColor = contentColor,
        ),
        border = if (episode.isCurrent) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(modifier = Modifier.size(width = COVER_WIDTH, height = COVER_HEIGHT)) {
                val coverUrl = remember(coverHost, episode.thumbnailUrl) {
                    episode.thumbnailUrl
                        ?.takeIf { it.isNotBlank() }
                        ?.let { HostUtil.makeUp(coverHost, it) }
                }
                ManaImage(
                    url = coverUrl,
                    contentDescription = episodeTitle(episode, jaFirst),
                    width = COVER_WIDTH,
                    height = COVER_HEIGHT,
                    placeholderColor = episode.thumbnailColor,
                )
                if (episode.watchedPercent > 0) {
                    LinearProgressIndicator(
                        progress = { episode.watchedPercent / 100f },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(PROGRESS_HEIGHT),
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(COVER_HEIGHT),
            ) {
                Text(
                    text = stringResource(R.string.episode_template, episode.numberLabel),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = episodeTitle(episode, jaFirst),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = episode.airDate.ifBlank {
                        stringResource(R.string.compose_detail_not_aired)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 未放送集隐藏下载按钮；已放送集显示 40dp 下载五态按钮。
            if (episode.aired) {
                Spacer(modifier = Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .align(Alignment.CenterVertically),
                    contentAlignment = Alignment.Center,
                ) {
                    EpisodeDownloadIndicator(
                        status = episode.download?.status ?: DownloadStatus.NOT_STARTED,
                        downloadedBytes = episode.download?.downloadedBytes ?: 0L,
                        totalBytes = episode.download?.totalBytes ?: 0L,
                        onClick = onDownloadClick,
                    )
                }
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

private val COVER_WIDTH = 128.dp
private val COVER_HEIGHT = 96.dp
private val PROGRESS_HEIGHT = 3.dp
