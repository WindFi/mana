package me.sunzheng.mana.ui.bangumi

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.home.bangumi.prefersJapaneseName
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.utils.HostUtil

/**
 * 详情页选集列表（对位旧 `RecyclerView` + `EpisodeAdapter` 的单列行式布局）。
 *
 * - 单列纵向列表，每行左侧 128×96dp 封面、右侧集号 / 标题 / 放送日，行尾 40dp 下载按钮；
 * - 列表按 `episodeNo` **倒序**，最新集在最上方（TC-056，顺序反了判失败）；
 * - 未放送集取消点击并隐藏下载按钮，**不置灰**；
 * - 所有可展示行基础样式一致：背景、文字颜色、字重、边框不因当前集 / 选中集变化；
 *   观看差异只体现在封面底部 3dp 进度条（TC-056 v1.5）；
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
    // TC-121：底部留出系统 NavigationBar 高度，最后一行选集可以完整滚出并被看到。
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp + navigationBarBottom),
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
    // 名称取值口径（对位旧 `EpisodeAdapter` + WORKDOC「ja_first 语义」）：
    // 应用 / 系统语言是日文 ⇒ 显示 `name`；否则按「日文优先」开关；两侧名称空值互回退。
    // 这里读 Composition 的 Configuration 而不是缓存值，`MainActivity` 声明了
    // `configChanges=locale`（语言切换不重建 Activity），缓存的语言 / 文案会停在旧 locale。
    val appLanguage = LocalConfiguration.current.locales[0].language
    val preferJapanese = prefersJapaneseName(appLanguage, jaFirst)
    val numberText = stringResource(R.string.episode_template, episode.numberLabel)
    val displayName = episodeTitle(episode, preferJapanese, numberText)
    // TC-056 v1.5：当前集 / 看过集不再换底色、字色或字重，所有可展示行用同一套基础样式。
    val containerColor = MaterialTheme.colorScheme.surfaceContainer
    val contentColor = MaterialTheme.colorScheme.onSurface
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag(BangumiDetailsTestTags.episodeRow(episode.id.toString()))
            .clickable(enabled = episode.aired, onClick = onClick),
        // 封面和该行 Card 共用同一 shape（Material3 默认 CornerMedium / 12dp）。
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
            // 未放送集不置灰：禁用态与普通态同色，只取消点击（TC-056）。
            disabledContainerColor = containerColor,
            disabledContentColor = contentColor,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = COVER_WIDTH, height = COVER_HEIGHT)
                    // 与该行 Card 的 shape 一致；详情页大封面仍使用首页的 8dp。
                    .clip(MaterialTheme.shapes.medium),
            ) {
                val coverUrl = remember(coverHost, episode.thumbnailUrl) {
                    episode.thumbnailUrl
                        ?.takeIf { it.isNotBlank() }
                        ?.let { HostUtil.makeUp(coverHost, it) }
                }
                ManaImage(
                    url = coverUrl,
                    contentDescription = displayName,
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
                    text = numberText,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.weight(1f))
                // 放送日缺失 (服务端 status=2 但 airDate 为空) 直接留空, 不显示 `未播出`:
                // 空日期不等于未放送, 对位旧 `EpisodeAdapter` 的 `mUpdateDateTextView.text = airdate`.
                Text(
                    text = episode.airDate,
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

/**
 * 选集行名称（对位旧 `EpisodeAdapter` 的 `mTitleTextView` = `switchLanguageToJa(name, nameCn)`）。
 *
 * 取值顺序：`preferJapanese` 一侧 → 另一侧；两侧都空或**只重复集号文案**时返回空串。
 * 服务端 Albireo 的 `name_cn` 有不少集就是「第 N 话」，直接展示会和上一行集号完全重复，
 * 看起来就像「没有名称」；这种情况回退到另一侧（通常是 `name` 的日文标题）。
 * 真没有名称时留空，不臆造文案（旧版 `EpisodeAdapter` 同样直接显示空文本）。
 */
internal fun episodeTitle(
    episode: EpisodeUi,
    preferJapanese: Boolean,
    numberLabelText: String = "",
): String {
    val ja = episode.name?.trim().orEmpty()
    val cn = episode.nameCn?.trim().orEmpty()
    fun usable(candidate: String): Boolean =
        candidate.isNotEmpty() && candidate.normalizeName() != numberLabelText.normalizeName()
    val preferred = if (preferJapanese) ja else cn
    val fallback = if (preferJapanese) cn else ja
    return when {
        usable(preferred) -> preferred
        usable(fallback) -> fallback
        else -> ""
    }
}

/** 比较名称与集号文案时忽略空白（「第 3 话」与「第3话」视为同一条）。 */
private fun String.normalizeName(): String = filterNot(Char::isWhitespace)

private val COVER_WIDTH = 128.dp
private val COVER_HEIGHT = 96.dp
private val PROGRESS_HEIGHT = 3.dp
