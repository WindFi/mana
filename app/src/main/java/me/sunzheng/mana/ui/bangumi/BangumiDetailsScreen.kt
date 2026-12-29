package me.sunzheng.mana.ui.bangumi

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.bangumi.BangumiDetailsUiState
import me.sunzheng.mana.home.bangumi.EpisodeUi
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.motion.CoverAnchorRole
import me.sunzheng.mana.ui.motion.FavoriteStatusChipWithLoading
import me.sunzheng.mana.ui.motion.ManaMotionSpec
import me.sunzheng.mana.ui.motion.rememberReducedMotion
import me.sunzheng.mana.ui.onair.airDateText
import me.sunzheng.mana.ui.onair.displayTitle
import me.sunzheng.mana.ui.onair.sharedBangumiCover
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager
import kotlin.math.roundToInt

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
 * Summary toggle contract updated per MANA-89 Gap-6 G6-3C (TC-054):
 * full-width summary text (336dp on 360dp screens, no 72dp end reservation or top-end overlay),
 * 16dp bare chevron (onSurfaceVariant at 72%) inside a centered 120x52dp touch hotspot 4dp below
 * the text (56dp total vertical footprint), hidden with zero placeholder when <= 4 lines.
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
    // 旧版详情页在 Android 15+ 是 edge-to-edge 强制（`dumpsys window` 实测 `EDGE_TO_EDGE_ENFORCED`）：
    // 198dp 的 AppBar 从屏幕 y=0 开始画，状态栏覆盖在 banner 上，198dp **已包含**状态栏区域
    // （旧版实机 banner 下沿 693px = 198dp）。折叠时 Toolbar 仍在状态栏下 56dp 处（pin），
    // 所以 banner 展开 198dp 总量、收起 56dp + 状态栏 inset，折叠行程 = 100.6dp。
    val expandedBannerHeight = LEGACY_APP_BAR_HEIGHT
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

        DetailTopBar(onBack = onBack)

        // B 版折叠大标题：展开态在 banner 左下，随折叠线性上移并缩小到顶栏标题位。
        CollapsingDetailTitle(
            title = title,
            collapseFraction = collapseFraction,
            statusBarTop = statusBarTop,
            expandedBannerHeight = expandedBannerHeight,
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
 * - 展开态 198dp 总量（edge-to-edge，含状态栏区域）、折叠态 56dp + 状态栏 inset，
 *   折叠行程 100.6dp（与旧版 `AppBarLayout` 的 `height - toolbarHeight - insetTop` 一致）；
 * - 头图固定按展开高度绘制、显式放在 banner 顶部，按 `layout_collapseMode="parallax"` 的
 *   默认倍率 0.5 上移；容器只做裁切，不能让父级对齐 / 收缩再叠加位移（QA B2）；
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
            val imageWidth = maxWidth
            Layout(
                content = {
                    ManaImage(
                        url = bannerUrl,
                        contentDescription = title,
                        width = imageWidth,
                        height = expandedHeight,
                        contentScale = ContentScale.Crop,
                        placeholderColor = placeholderColor,
                    )
                },
                modifier = Modifier.fillMaxSize(),
            ) { measurables, constraints ->
                val image = measurables.first().measure(
                    Constraints(
                        minWidth = constraints.maxWidth,
                        maxWidth = constraints.maxWidth,
                        minHeight = 0,
                        maxHeight = Constraints.Infinity,
                    ),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // 头图固定按展开高度绘制，显式放在 banner 顶部再上移视差位移（-0.5 × 折叠距离）。
                    // 不能依赖父 Box 的默认对齐 / 收缩裁切：图被按 banner 高度居中时会额外上移
                    // 折叠距离的一半，实测把半速视差抵消成 1.0×（QA B2）。
                    image.placeRelative(0, parallaxPx.roundToInt())
                }
            }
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
 * 钉在 banner 上的顶栏（只保留返回键与状态栏 inset，对位旧版 `Toolbar` 的位置 / 触控几何）：
 *
 * - 高度 `?attr/actionBarSize` = 56dp，位于状态栏之下，滚动时始终钉住；
 * - 返回图标 24dp、图标左缘距屏幕 16dp（48dp 触控区从 4dp 起）；
 * - 标题不在这里画：B 版由 [CollapsingDetailTitle] 统一画展开 / 折叠两态；
 * - 底色不在这里画：旧版 `contentScrim` 盖满整个 AppBar，见 [DetailBanner]。
 */
@Composable
private fun DetailTopBar(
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
    }
}

/**
 * B 版折叠大标题（新增行为，按 Material `CollapsingToolbarLayout` 默认参数复刻，可整体 revert）：
 *
 * - 展开态：`TextAppearance.Design.CollapsingToolbar.Expanded`（AppCompat Display1）= 34sp，
 *   `Widget.Design.CollapsingToolbar` 的 `expandedTitleMargin` = 32dp，bottom|start 落在 banner 左下；
 * - 折叠态：AppCompat `ActionBar.Title` = 20sp，start|center_vertical，落在顶栏 72dp / 垂直中心
 *   （`contentInsetStartWithNavigation`）；
 * - 字号与位置随折叠比例**线性**插值（本工程 AppCompat 主题下 `titleCollapseMode` 默认 scale，
 *   是同一段文本连续缩放，不是 fade）；
 * - 与旧版同源：旧版 `CollapsingToolbarLayout.updateTitleFromToolbarIfNeeded()` 会把 Toolbar 标题
 *   接管为折叠大标题，本实现按同一套 Material 默认参数复刻（Material 默认字号插值器是
 *   decelerate；按用户对 B 的拍板保持线性，不改）；
 * - 字重常规、颜色取主题品牌前景色；文本节点高度用 [rememberTextMeasurer] 按真实字体行高实测
 *   （本机 CJK 约 1.45 × 字号，20sp 节点 102px / 34sp 173px），不再按 1.2× 估算：
 *   折叠态节点中心 = 顶栏垂直中心，展开态节点底 = banner 底 − 32dp（QA M1 目标 ≤1dp）。
 */
@Composable
private fun CollapsingDetailTitle(
    title: String,
    collapseFraction: Float,
    statusBarTop: Dp,
    expandedBannerHeight: Dp,
) {
    if (title.isEmpty()) return
    val fraction = collapseFraction.coerceIn(0f, 1f)
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textSize = (EXPANDED_TITLE_SIZE_SP + (COLLAPSED_TITLE_SIZE_SP - EXPANDED_TITLE_SIZE_SP) * fraction).sp
    val textStyle = MaterialTheme.typography.titleLarge.copy(
        fontSize = textSize,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    )
    val nodeHeightPx = remember(title, textSize) {
        textMeasurer.measure(
            text = AnnotatedString(title),
            style = textStyle,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        ).size.height
    }
    val expandedHeightPx = remember(title) {
        textMeasurer.measure(
            text = AnnotatedString(title),
            style = textStyle.copy(fontSize = EXPANDED_TITLE_SIZE_SP.sp),
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        ).size.height
    }
    val nodeHeight = with(density) { nodeHeightPx.toDp() }
    val expandedNodeHeight = with(density) { expandedHeightPx.toDp() }
    // 展开态文本节点底 = banner 底 − 32dp；折叠态文本节点中心 = 顶栏垂直中心。
    val expandedCenter = expandedBannerHeight - EXPANDED_TITLE_MARGIN_BOTTOM - expandedNodeHeight / 2
    val collapsedCenter = statusBarTop + TOOLBAR_HEIGHT / 2
    val center = expandedCenter + (collapsedCenter - expandedCenter) * fraction
    val top = center - nodeHeight / 2
    val start = EXPANDED_TITLE_MARGIN_START +
        (COLLAPSED_TITLE_MARGIN_START - EXPANDED_TITLE_MARGIN_START) * fraction
    Text(
        text = title,
        color = LocalManaBrandContentColor.current,
        style = textStyle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .offset(y = top)
            .padding(start = start, end = TITLE_END_PADDING),
    )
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
                // 上间距由 EpisodeList 的 contentPadding(top = 8dp) 提供（旧版 header marginTop 8dp），
                // 这里不能再叠 8dp，否则 banner 下首个内容间距会变成 16dp（QA M2）。
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .sharedBangumiCover(
                        bangumiId = bangumi.id.toString(),
                        role = CoverAnchorRole.DETAIL,
                    ),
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
                FavoriteStatusChipWithLoading(
                    status = state.favoriteStatus,
                    isUpdating = state.isFavoriteUpdating,
                    onSelect = onFavoriteStatusChange,
                    testTag = BangumiDetailsTestTags.FAVORITE,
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

/**
 * Resolves the clipped summary container height in pixels for the current expansion fraction.
 */
internal fun resolveSummaryDisplayHeightPx(
    collapsedHeightPx: Int,
    fullHeightPx: Int,
    overflowAt4Lines: Boolean,
    expandedFraction: Float,
): Int {
    val safeCollapsed = collapsedHeightPx.coerceAtLeast(0)
    if (!overflowAt4Lines) return safeCollapsed
    val safeFull = fullHeightPx.coerceAtLeast(safeCollapsed)
    val fraction = expandedFraction.coerceIn(0f, 1f)
    return (safeCollapsed + (safeFull - safeCollapsed) * fraction).roundToInt()
}

/**
 * Returns true when the summary text should be laid out with 4-line ellipsis truncation.
 * Kept false during expand/collapse animation so clipping reveals/collapses full text without reflow.
 */
internal fun shouldShowSummaryCollapsedEllipsis(
    overflowAt4Lines: Boolean,
    expanded: Boolean,
    expandedFraction: Float,
): Boolean = overflowAt4Lines && !expanded && expandedFraction <= SUMMARY_SETTLE_EPSILON

/**
 * Resolves the peak alpha (0..0.94) for the 12dp bottom fade overlay.
 */
internal fun resolveSummaryBottomFadeAlpha(
    overflowAt4Lines: Boolean,
    expandedFraction: Float,
): Float = if (!overflowAt4Lines) {
    0f
} else {
    SUMMARY_BOTTOM_FADE_MAX_ALPHA * (1f - expandedFraction.coerceIn(0f, 1f))
}

/**
 * Resolves the chevron rotation target in degrees (0 collapsed, 180 expanded).
 */
internal fun resolveSummaryChevronRotationDeg(
    expanded: Boolean,
): Float = if (expanded) 180f else 0f

/**
 * Summary section implementing MANA-89 Gap-6 G6-3C (TC-054 updated spec):
 * - Full-width text (screenWidth - 24dp; 336dp on 360dp screens) with no 72dp end reservation.
 * - Single synchronous `rememberTextMeasurer` check decoupled from [expanded] (FIX-7b).
 * - Blank summary renders nothing; short summary (<= 4 lines) hides toggle, fade, and spacing.
 * - Long summary clips height via `ManaMotionSpec.spatialNoOvershoot()` without text reflow.
 * - Centered 120x52dp transparent hotspot (`top = 4dp`, total 56dp) with bare 16dp ExpandMore
 *   chevron (`onSurfaceVariant` 72%), 180ms StandardEasing rotation, 12dp bottom fade (0->0.94).
 * - FIX-7a remaps outer press coordinates to the center of the inner 40dp circular ripple.
 */
@Composable
internal fun SummarySection(
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    if (summary.isBlank()) return
    val textStyle = MaterialTheme.typography.bodyMedium
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val textMeasurer = rememberTextMeasurer()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SUMMARY_HORIZONTAL_PADDING),
    ) {
        val contentWidthPx = constraints.maxWidth
        if (contentWidthPx <= 0) return@BoxWithConstraints

        val measurement = remember(
            summary,
            contentWidthPx,
            textStyle,
            density.density,
            density.fontScale,
            layoutDirection,
        ) {
            val collapsedResult = textMeasurer.measure(
                text = AnnotatedString(summary),
                style = textStyle,
                overflow = TextOverflow.Ellipsis,
                maxLines = SUMMARY_COLLAPSED_LINES,
                constraints = Constraints(maxWidth = contentWidthPx),
            )
            val overflowAt4Lines = collapsedResult.hasVisualOverflow
            val collapsedHeightPx = collapsedResult.size.height
            val fullHeightPx = if (overflowAt4Lines) {
                textMeasurer.measure(
                    text = AnnotatedString(summary),
                    style = textStyle,
                    maxLines = Int.MAX_VALUE,
                    constraints = Constraints(maxWidth = contentWidthPx),
                ).size.height.coerceAtLeast(collapsedHeightPx)
            } else {
                collapsedHeightPx
            }
            SummaryMeasurement(
                overflowAt4Lines = overflowAt4Lines,
                collapsedHeightPx = collapsedHeightPx,
                fullHeightPx = fullHeightPx,
            )
        }

        if (!measurement.overflowAt4Lines) {
            Text(
                text = summary,
                style = textStyle,
                modifier = Modifier.fillMaxWidth(),
            )
            return@BoxWithConstraints
        }

        val targetExpandedFraction = if (expanded) 1f else 0f
        val animatedExpandedFraction by animateFloatAsState(
            targetValue = targetExpandedFraction,
            animationSpec = if (reducedMotion) snap() else ManaMotionSpec.spatialNoOvershoot(),
            label = "summaryExpandFraction",
        )
        // Bypass animateFloatAsState's async Channel/LaunchedEffect lag so Reduced Motion snaps on frame 0.
        val expandedFraction = if (reducedMotion) targetExpandedFraction else animatedExpandedFraction
        val targetChevronRotation = resolveSummaryChevronRotationDeg(expanded)
        val animatedChevronRotation by animateFloatAsState(
            targetValue = targetChevronRotation,
            animationSpec = if (reducedMotion) {
                snap()
            } else {
                tween(
                    durationMillis = SUMMARY_CHEVRON_ROTATION_MS,
                    easing = ManaMotionSpec.StandardEasing,
                )
            },
            label = "summaryChevronRotation",
        )
        val chevronRotation = if (reducedMotion) targetChevronRotation else animatedChevronRotation
        val displayHeightPx = resolveSummaryDisplayHeightPx(
            collapsedHeightPx = measurement.collapsedHeightPx,
            fullHeightPx = measurement.fullHeightPx,
            overflowAt4Lines = true,
            expandedFraction = expandedFraction,
        )
        val displayHeightDp = with(density) { displayHeightPx.toDp() }
        val showEllipsis = shouldShowSummaryCollapsedEllipsis(
            overflowAt4Lines = true,
            expanded = expanded,
            expandedFraction = expandedFraction,
        )
        val fadeAlpha = resolveSummaryBottomFadeAlpha(
            overflowAt4Lines = true,
            expandedFraction = expandedFraction,
        )
        val backgroundColor = MaterialTheme.colorScheme.background
        val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
        val toggleDescription = stringResource(
            if (expanded) {
                R.string.compose_detail_summary_collapse_a11y
            } else {
                R.string.compose_detail_summary_expand_a11y
            },
        )
        val outerInteractionSource = remember { MutableInteractionSource() }
        val centeredInteractionSource = remember { MutableInteractionSource() }
        val isPressed by outerInteractionSource.collectIsPressedAsState()
        val circleCenterPx = with(density) { (SUMMARY_PRESS_CIRCLE_SIZE / 2f).toPx() }

        LaunchedEffect(outerInteractionSource, centeredInteractionSource, circleCenterPx) {
            val centerOffset = Offset(circleCenterPx, circleCenterPx)
            val pressMap = mutableMapOf<PressInteraction.Press, PressInteraction.Press>()
            outerInteractionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        val centered = PressInteraction.Press(centerOffset)
                        pressMap[interaction] = centered
                        centeredInteractionSource.emit(centered)
                    }

                    is PressInteraction.Release -> {
                        val centered = pressMap.remove(interaction.press)
                        if (centered != null) {
                            centeredInteractionSource.emit(PressInteraction.Release(centered))
                        }
                    }

                    is PressInteraction.Cancel -> {
                        val centered = pressMap.remove(interaction.press)
                        if (centered != null) {
                            centeredInteractionSource.emit(PressInteraction.Cancel(centered))
                        }
                    }

                    else -> centeredInteractionSource.emit(interaction)
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(displayHeightDp)
                    .clipToBounds()
                    .drawWithContent {
                        drawContent()
                        if (fadeAlpha > SUMMARY_SETTLE_EPSILON && size.height > 0f) {
                            val fadeHeightPx = minOf(SUMMARY_BOTTOM_FADE_HEIGHT.toPx(), size.height)
                            val startY = size.height - fadeHeightPx
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        backgroundColor.copy(alpha = 0f),
                                        backgroundColor.copy(alpha = fadeAlpha),
                                    ),
                                    startY = startY,
                                    endY = size.height,
                                ),
                                topLeft = Offset(0f, startY),
                                size = Size(size.width, fadeHeightPx),
                            )
                        }
                    },
            ) {
                if (showEllipsis) {
                    Text(
                        text = summary,
                        style = textStyle,
                        maxLines = SUMMARY_COLLAPSED_LINES,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(
                        text = summary,
                        style = textStyle,
                        maxLines = Int.MAX_VALUE,
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight(align = Alignment.Top, unbounded = true),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .padding(top = SUMMARY_TOGGLE_TOP_GAP)
                    .align(Alignment.CenterHorizontally)
                    .size(width = SUMMARY_HOTSPOT_WIDTH, height = SUMMARY_HOTSPOT_HEIGHT)
                    .testTag(BangumiDetailsTestTags.SUMMARY_TOGGLE)
                    .semantics(mergeDescendants = true) {
                        contentDescription = toggleDescription
                    }
                    .clickable(
                        interactionSource = outerInteractionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onToggle,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val pressCircleModifier = if (reducedMotion) {
                    Modifier
                        .size(SUMMARY_PRESS_CIRCLE_SIZE)
                        .clip(CircleShape)
                        .background(
                            color = onSurfaceVariant.copy(
                                alpha = if (isPressed) SUMMARY_PRESS_ALPHA else 0f,
                            ),
                            shape = CircleShape,
                        )
                } else {
                    Modifier
                        .size(SUMMARY_PRESS_CIRCLE_SIZE)
                        .clip(CircleShape)
                        .indication(
                            interactionSource = centeredInteractionSource,
                            indication = ripple(
                                bounded = true,
                                radius = SUMMARY_PRESS_CIRCLE_SIZE / 2f,
                                color = onSurfaceVariant,
                            ),
                        )
                }
                Box(
                    modifier = pressCircleModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = onSurfaceVariant.copy(alpha = SUMMARY_CHEVRON_ALPHA),
                        modifier = Modifier
                            .size(SUMMARY_CHEVRON_SIZE)
                            .graphicsLayer { rotationZ = chevronRotation },
                    )
                }
            }
        }
    }
}

private data class SummaryMeasurement(
    val overflowAt4Lines: Boolean,
    val collapsedHeightPx: Int,
    val fullHeightPx: Int,
)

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

// B 版折叠标题：Material `CollapsingToolbarLayout` 默认参数
// （`TextAppearance.Design.CollapsingToolbar.Expanded` ← AppCompat Display1 = 34sp；
// 折叠态 `ActionBar.Title` = 20sp；`Widget.Design.CollapsingToolbar` 的 expandedTitleMargin = 32dp）。
private const val EXPANDED_TITLE_SIZE_SP = 34f
private const val COLLAPSED_TITLE_SIZE_SP = 20f
private val EXPANDED_TITLE_MARGIN_START = 32.dp
private val EXPANDED_TITLE_MARGIN_BOTTOM = 32.dp
private val COLLAPSED_TITLE_MARGIN_START = 72.dp
private val TITLE_END_PADDING = 16.dp
private val COVER_WIDTH = 96.dp
private val COVER_HEIGHT = 128.dp
private const val SUMMARY_COLLAPSED_LINES = 4
private const val SUMMARY_SETTLE_EPSILON = 0.001f
private const val SUMMARY_BOTTOM_FADE_MAX_ALPHA = 0.94f
private const val SUMMARY_CHEVRON_ALPHA = 0.72f
private const val SUMMARY_PRESS_ALPHA = 0.10f
private const val SUMMARY_CHEVRON_ROTATION_MS = 180
private val SUMMARY_HORIZONTAL_PADDING = 12.dp
private val SUMMARY_TOGGLE_TOP_GAP = 4.dp
private val SUMMARY_HOTSPOT_WIDTH = 120.dp
private val SUMMARY_HOTSPOT_HEIGHT = 52.dp
private val SUMMARY_PRESS_CIRCLE_SIZE = 40.dp
private val SUMMARY_CHEVRON_SIZE = 16.dp
private val SUMMARY_BOTTOM_FADE_HEIGHT = 12.dp
private const val PARALLAX_FACTOR = 0.5f
