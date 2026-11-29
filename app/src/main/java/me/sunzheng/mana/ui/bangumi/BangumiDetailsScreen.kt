package me.sunzheng.mana.ui.bangumi

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.bangumi.BangumiDetailsUiState
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.components.ManaTopAppBar
import me.sunzheng.mana.ui.onair.airDateText
import me.sunzheng.mana.ui.onair.displayTitle
import me.sunzheng.mana.ui.onair.sharedBangumiCover
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager

/** 详情页 UI 测试锚点。 */
object BangumiDetailsTestTags {
    const val CONTENT = "mana-detail-content"
    const val DOWNLOAD_MANAGER = "mana-detail-download-manager"
    const val FAVORITE = "mana-detail-favorite"
    const val SUMMARY_TOGGLE = "mana-detail-summary-toggle"
    const val EPISODES = "mana-detail-episodes"
}

/**
 * 番剧详情（对位 `BangumiDetailsActivity` + `BangumiDetailsFragment`）。
 *
 * 1:1 项：头图 + 元信息（标题 / 原名 / 放送日 / 收藏状态 / 集数）、简介展开折叠（设计稿新增）、
 * 选集网格（看过态 / 当前集高亮）、收藏切换、选集下载五态、顶栏「下载管理」次入口。
 *
 * 顶栏与一级页共用 [ManaTopAppBar]；本页只注入返回图标与 1 个操作位（架构 7.3 的 2 槽上限）。
 * 下载路径 / 权限对话框由 Route 注入，本组件只负责渲染与回调。
 */
@Composable
fun BangumiDetailsScreen(
    state: BangumiDetailsUiState,
    jaFirst: Boolean,
    onBack: () -> Unit,
    onDownloadManagerClick: () -> Unit,
    onFavoriteStatusChange: (Int) -> Unit,
    onSummaryToggle: () -> Unit,
    onRetry: () -> Unit,
    onEpisodeClick: (EpisodeUi) -> Unit,
    onDownloadClick: (EpisodeUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bangumi = state.bangumi
    val snackbarHostState = remember { SnackbarHostState() }
    val errorMessage = state.errorMessage
    LaunchedEffect(errorMessage, state.hasContent) {
        if (errorMessage != null && state.hasContent) {
            snackbarHostState.showSnackbar(errorMessage)
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ManaTopAppBar(
                title = bangumi?.let { displayTitle(it, jaFirst) }.orEmpty(),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = DetailBackIcon,
                            contentDescription = stringResource(R.string.compose_detail_back),
                        )
                    }
                },
                primaryAction = {
                    IconButton(
                        onClick = onDownloadManagerClick,
                        modifier = Modifier.testTag(BangumiDetailsTestTags.DOWNLOAD_MANAGER),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_menu_download_24dp),
                            contentDescription = stringResource(R.string.title_download_manager),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag(BangumiDetailsTestTags.CONTENT),
        ) {
            if (state.isLoading && state.hasContent) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    !state.hasContent && state.errorMessage != null -> ManaStateViews.Error(
                        message = state.errorMessage.orEmpty(),
                        onRetry = onRetry,
                    )

                    !state.hasContent -> ManaStateViews.Loading()

                    else -> EpisodeList(
                        episodes = state.episodes,
                        jaFirst = jaFirst,
                        modifier = Modifier.testTag(BangumiDetailsTestTags.EPISODES),
                        onEpisodeClick = onEpisodeClick,
                        onDownloadClick = onDownloadClick,
                        emptyContent = if (state.isLoading) {
                            null
                        } else {
                            { ManaStateViews.Empty() }
                        },
                        header = {
                            BangumiHeader(
                                state = state,
                                jaFirst = jaFirst,
                                onFavoriteStatusChange = onFavoriteStatusChange,
                                onSummaryToggle = onSummaryToggle,
                            )
                        },
                    )
                }
            }
        }
    }
}

/** 头图 + 元信息 + 简介 + 集数标签（在网格里整行跨列）。 */
@Composable
private fun BangumiHeader(
    state: BangumiDetailsUiState,
    jaFirst: Boolean,
    onFavoriteStatusChange: (Int) -> Unit,
    onSummaryToggle: () -> Unit,
) {
    val bangumi = state.bangumi ?: return
    val context = LocalContext.current
    val host = remember(context) {
        context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        ).getString(PreferenceManager.Global.STR_KEY_HOST, "")
    }
    val bannerUrl = remember(host, bangumi.image, bangumi.cover, bangumi.coverImage?.url) {
        (bangumi.coverImage?.url ?: bangumi.image ?: bangumi.cover)
            ?.takeIf { it.isNotBlank() }
            ?.let { HostUtil.makeUp(host, it) }
    }
    val title = displayTitle(bangumi, jaFirst)
    val altTitle = if (jaFirst) bangumi.nameCn else bangumi.name
    val airDate = remember(context, bangumi.airDate, bangumi.airWeekday) {
        airDateText(context, bangumi.airDate, bangumi.airWeekday)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(BANNER_HEIGHT),
        ) {
            ManaImage(
                url = bannerUrl,
                contentDescription = title,
                width = maxWidth,
                height = BANNER_HEIGHT,
                contentScale = ContentScale.Crop,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .sharedBangumiCover(bangumi.id.toString()),
            ) {
                ManaImage(
                    url = bannerUrl,
                    contentDescription = title,
                    width = COVER_WIDTH,
                    height = COVER_HEIGHT,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(COVER_HEIGHT),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val secondary = altTitle?.takeIf { it.isNotBlank() && it != title }
                if (secondary != null) {
                    Text(
                        text = secondary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = airDate,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                FavoriteStatusChip(
                    status = state.favoriteStatus,
                    enabled = !state.isFavoriteUpdating,
                    onSelect = onFavoriteStatusChange,
                )
            }
        }
        SummarySection(
            summary = bangumi.summary.orEmpty(),
            expanded = state.summaryExpanded,
            onToggle = onSummaryToggle,
        )
        Text(
            text = stringResource(
                R.string.title_episode_textview,
                state.episodes.size,
                state.totalEpisodes,
            ),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** 收藏状态按钮 + 六项下拉（取值顺序与基线 `favorite_values` 完全一致）。 */
@Composable
private fun FavoriteStatusChip(
    status: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val labels = stringArrayResource(R.array.favorite_status_values)
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { if (enabled) expanded = true },
            enabled = enabled,
            label = {
                Text(text = labels.getOrElse(status) { labels.first() })
            },
            modifier = Modifier.testTag(BangumiDetailsTestTags.FAVORITE),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            labels.forEachIndexed { index, label ->
                DropdownMenuItem(
                    text = { Text(text = label) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                )
            }
        }
    }
}

/**
 * 简介展开 / 折叠（设计稿新增行为，用户已拍板保留）。
 *
 * 只有真的溢出时才出现切换按钮，避免短简介下方多出无意义的操作项。
 */
@Composable
private fun SummarySection(
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    if (summary.isBlank()) return
    var hasOverflow by remember(summary) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else SUMMARY_COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> hasOverflow = result.hasVisualOverflow },
        )
        if (hasOverflow || expanded) {
            TextButton(
                onClick = onToggle,
                modifier = Modifier.testTag(BangumiDetailsTestTags.SUMMARY_TOGGLE),
            ) {
                Text(
                    text = stringResource(
                        if (expanded) {
                            R.string.compose_detail_summary_collapse
                        } else {
                            R.string.compose_detail_summary_expand
                        },
                    ),
                )
            }
        }
    }
}

/** 详情页返回图标：就地声明 ImageVector，避免为单个图标新增资源文件（与播放页同一做法）。 */
internal val DetailBackIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DetailBack",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            backPath()
        }
    }.build()
}

private fun PathBuilder.backPath() {
    moveTo(20f, 11f)
    horizontalLineTo(7.83f)
    lineToRelative(5.59f, -5.59f)
    lineTo(12f, 4f)
    lineToRelative(-8f, 8f)
    lineToRelative(8f, 8f)
    lineToRelative(1.41f, -1.41f)
    lineTo(7.83f, 13f)
    horizontalLineTo(20f)
    close()
}

private val BANNER_HEIGHT = 160.dp
private val COVER_WIDTH = 96.dp
private val COVER_HEIGHT = 128.dp
private const val SUMMARY_COLLAPSED_LINES = 4
