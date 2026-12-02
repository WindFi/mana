package me.sunzheng.mana.ui.bangumi

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.bangumi.BangumiDetailsUiState
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.onair.airDateText
import me.sunzheng.mana.ui.onair.displayTitle
import me.sunzheng.mana.ui.onair.sharedBangumiCover
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager

/** 详情页 UI 测试锚点。 */
object BangumiDetailsTestTags {
    const val CONTENT = "mana-detail-content"
    const val FAVORITE = "mana-detail-favorite"
    const val SUMMARY_TOGGLE = "mana-detail-summary-toggle"
    const val EPISODES = "mana-detail-episodes"
    const val BANNER = "mana-detail-banner"
    const val BANNER_PROGRESS = "mana-detail-banner-progress"

    /** 单行选集（`episodeNo` 倒序与未放送禁用由 QA / 仪器测试直接判定）。 */
    fun episodeRow(episodeId: String): String = "mana-detail-episode-$episodeId"
}

/**
 * 番剧详情（对位 `BangumiDetailsActivity` + `BangumiDetailsFragment`）。
 *
 * 1:1 项（TC-053 / TC-054 / TC-056）：
 * - 顶栏 banner 全宽、约 198dp，向上滚动时视差收起；标题栏钉住；加载时 banner 底部显示横向进度条；
 * - 选集为单列行式列表（128×96 封面 + 集号 / 标题 / 放送日 + 3dp 进度条 + 40dp 下载按钮），
 *   按 `episodeNo` 倒序、最新集在上；未放送集取消点击并隐藏下载按钮、不置灰；
 * - 简介展开折叠按设计稿保留（用户已拍板）。
 *
 * 顶栏参数逐项对位旧版 `fragment_bangumidetails.xml`：AppBar 198dp / 顶栏 56dp（均在状态栏之下）、
 * 折叠行程 142dp、banner 视差系数 0.5、`contentScrim` 随折叠线性淡入；一级页的统一样式不适用于本
 * 二级页，因此顶栏在 banner 上叠加。
 */
@Composable
fun BangumiDetailsScreen(
    state: BangumiDetailsUiState,
    jaFirst: Boolean,
    onBack: () -> Unit,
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
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val context = LocalContext.current
    val host = remember(context) {
        context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        ).getString(PreferenceManager.Global.STR_KEY_HOST, "")
    }
    val title = bangumi?.let { displayTitle(it, jaFirst) }.orEmpty()

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 旧版 `CoordinatorLayout` / `AppBarLayout` 都 fitsSystemWindows：198dp 的 AppBar 在状态栏
    // **之下**。新版整页 edge-to-edge，banner 从屏幕顶开始画，因此这里要额外加上状态栏高度，
    // 状态栏以下的可见高度才对得上旧版（展开 198dp / 折叠 56dp）。
    val expandedBannerHeight = LEGACY_APP_BAR_HEIGHT + statusBarTop
    val collapsedBannerHeight = TOOLBAR_HEIGHT + statusBarTop
    val maxCollapsePx = with(density) {
        (expandedBannerHeight - collapsedBannerHeight).toPx().coerceAtLeast(0f)
    }
    val scrollOffsetPx = if (listState.firstVisibleItemIndex == 0) {
        listState.firstVisibleItemScrollOffset.toFloat()
    } else {
        maxCollapsePx
    }
    val collapsePx = scrollOffsetPx.coerceIn(0f, maxCollapsePx)
    val collapseFraction = if (maxCollapsePx > 0f) collapsePx / maxCollapsePx else 1f
    val bannerHeight = expandedBannerHeight - with(density) { collapsePx.toDp() }
    val bannerUrl = remember(host, bangumi?.image, bangumi?.cover, bangumi?.coverImage?.url) {
        (bangumi?.image ?: bangumi?.coverImage?.url)
            ?.takeIf { it.isNotBlank() }
            ?.let { HostUtil.makeUp(host, it) }
    }
    val bannerPlaceholder = remember(bangumi?.coverImage?.dominantColor, bangumi?.cover_color) {
        bangumi?.coverImage?.dominantColor ?: bangumi?.cover_color
    }

    Box(
        // 不透明底：转场交接帧里来源页仍会被组合，详情页没有底色时会把来源页的文字透出来。
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when {
            !state.hasContent && state.errorMessage != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    // 无 banner 的错误态：内容从折叠态顶栏（56dp + 状态栏）之下开始。
                    .padding(top = collapsedBannerHeight),
            ) {
                ManaStateViews.Error(
                    message = state.errorMessage.orEmpty(),
                    onRetry = onRetry,
                )
            }

            !state.hasContent -> ManaStateViews.Loading(
                showBanner = true,
                bannerHeight = expandedBannerHeight,
            )

            else -> {
                EpisodeList(
                    episodes = state.episodes,
                    jaFirst = jaFirst,
                    coverHost = host,
                    listState = listState,
                    modifier = Modifier.testTag(BangumiDetailsTestTags.EPISODES),
                    onEpisodeClick = onEpisodeClick,
                    onDownloadClick = onDownloadClick,
                    emptyContent = if (state.isLoading) {
                        null
                    } else {
                        { ManaStateViews.Empty() }
                    },
                    header = {
                        Column(modifier = Modifier.testTag(BangumiDetailsTestTags.CONTENT)) {
                            // 与展开态 banner 等高的占位：滚动时 banner 视差收起，内容从其下方穿过。
                            Spacer(modifier = Modifier.height(expandedBannerHeight))
                            BangumiHeader(
                                state = state,
                                jaFirst = jaFirst,
                                onFavoriteStatusChange = onFavoriteStatusChange,
                                onSummaryToggle = onSummaryToggle,
                            )
                        }
                    },
                )
                // banner 覆盖在列表上方，按滚动偏移收缩；高度最小到顶栏高度。
                DetailBanner(
                    bannerUrl = bannerUrl,
                    title = title,
                    placeholderColor = bannerPlaceholder,
                    expandedHeight = expandedBannerHeight,
                    height = bannerHeight,
                    parallaxPx = -collapsePx * PARALLAX_FACTOR,
                    scrimFraction = collapseFraction,
                    loading = state.isLoading,
                )
            }
        }

        DetailTopBar(
            title = title,
            onBack = onBack,
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}

/**
 * 详情顶栏 banner（对位旧版 `AppBarLayout` + `CollapsingToolbarLayout`）：
 *
 * - 展开态状态栏以下 198dp、折叠态 56dp，折叠行程 142dp；
 * - 头图固定按展开高度绘制，按 `layout_collapseMode="parallax"` 的默认倍率 0.5 上移，
 *   容器只做裁切，不再把头图一起压扁（否则视差会被约束吃掉）；
 * - `contentScrim`（品牌容器色）随折叠行程线性淡入并盖满整个 banner，等价旧版
 *   `CollapsingToolbarLayout` 的 scrim；
 * - 加载中在底部叠加横向进度条（TC-053）。
 */
@Composable
private fun DetailBanner(
    bannerUrl: String?,
    title: String,
    placeholderColor: String?,
    expandedHeight: Dp,
    height: Dp,
    parallaxPx: Float,
    scrimFraction: Float,
    loading: Boolean,
) {
    val scrim = LocalManaBrandContainerColor.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clipToBounds()
            .testTag(BangumiDetailsTestTags.BANNER),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            ManaImage(
                url = bannerUrl,
                contentDescription = title,
                width = maxWidth,
                height = expandedHeight,
                contentScale = ContentScale.Crop,
                placeholderColor = placeholderColor,
                modifier = Modifier
                    // requiredHeight：父容器折叠后只剩 56dp 时，头图仍保持展开高度，位移才可见。
                    .requiredHeight(expandedHeight)
                    .fillMaxWidth()
                    .graphicsLayer { translationY = parallaxPx },
            )
        }
        val fraction = scrimFraction.coerceIn(0f, 1f)
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(scrim.copy(alpha = fraction)),
            )
        }
        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .testTag(BangumiDetailsTestTags.BANNER_PROGRESS),
            )
        }
    }
}

/**
 * 钉在 banner 上的标题栏（对位旧版 `Toolbar`）：
 *
 * - 高度 `?attr/actionBarSize` = 56dp，位于状态栏之下，滚动时始终钉住；
 * - 返回图标 24dp、图标左缘距屏幕 16dp（48dp 触控区从 4dp 起）；
 * - 标题从 72dp 起（旧 `Toolbar` 的 `contentInsetStartWithNavigation`），20sp、常规字重、
 *   单行省略，颜色取主题品牌前景色（浅色白 / 深色 onSurface）；
 * - 底色不在这里画：旧版 `contentScrim` 盖满整个 AppBar，见 [DetailBanner]。
 */
@Composable
private fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
) {
    val contentColor = LocalManaBrandContentColor.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(TOOLBAR_HEIGHT)
            .padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = DetailBackIcon,
                contentDescription = stringResource(R.string.compose_detail_back),
                tint = contentColor,
            )
        }
        Text(
            text = title,
            color = contentColor,
            // 旧 Toolbar 标题：20sp / 常规字重 / 单行省略（AppCompat ActionBar.Title）。
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 20.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Normal,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 20.dp, end = 16.dp),
        )
    }
}

/** 头图下方的元信息 + 简介 + 集数标签。 */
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
    val coverUrl = remember(host, bangumi.image, bangumi.cover, bangumi.coverImage?.url) {
        (bangumi.image ?: bangumi.coverImage?.url)
            ?.takeIf { it.isNotBlank() }
            ?.let { HostUtil.makeUp(host, it) }
    }
    val coverPlaceholder = remember(bangumi.coverImage?.dominantColor, bangumi.cover_color) {
        bangumi.coverImage?.dominantColor ?: bangumi.cover_color
    }
    val title = displayTitle(bangumi, jaFirst)
    val altTitle = if (jaFirst) bangumi.nameCn else bangumi.name
    val airDate = remember(context, bangumi.airDate, bangumi.airWeekday) {
        airDateText(context, bangumi.airDate, bangumi.airWeekday)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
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
                    url = coverUrl,
                    contentDescription = title,
                    width = COVER_WIDTH,
                    height = COVER_HEIGHT,
                    placeholderColor = coverPlaceholder,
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
    val showToggle = hasOverflow || expanded
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else SUMMARY_COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            // 给右上角按钮留位，展开后按钮仍在同一位置（TC-054）。
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = if (showToggle) SUMMARY_TOGGLE_WIDTH else 0.dp),
            onTextLayout = { result -> hasOverflow = result.hasVisualOverflow },
        )
        if (showToggle) {
            TextButton(
                onClick = onToggle,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .testTag(BangumiDetailsTestTags.SUMMARY_TOGGLE),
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

/** 旧版 `AppBarLayout` 展开高度（状态栏以下，`fragment_bangumidetails.xml`）。 */
private val LEGACY_APP_BAR_HEIGHT = 198.dp

/** 旧版 `?attr/actionBarSize`：折叠态高度 / 钉住顶栏高度。 */
private val TOOLBAR_HEIGHT = 56.dp
private val COVER_WIDTH = 96.dp
private val COVER_HEIGHT = 128.dp
private const val SUMMARY_COLLAPSED_LINES = 4
private val SUMMARY_TOGGLE_WIDTH = 72.dp
private const val PARALLAX_FACTOR = 0.5f
