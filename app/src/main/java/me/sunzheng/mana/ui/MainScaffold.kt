package me.sunzheng.mana.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.components.LocalManaImageLoader
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.ui.image.ManaImageLoader
import me.sunzheng.mana.ui.motion.BOTTOM_BAR_SECONDARY_EXIT_DELAY_MS
import me.sunzheng.mana.ui.motion.BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD
import me.sunzheng.mana.ui.motion.BottomBarRouteTransition
import me.sunzheng.mana.ui.motion.LocalReducedMotion
import me.sunzheng.mana.ui.motion.LocalShellBottomBarController
import me.sunzheng.mana.ui.motion.ShellNavMotionSpec
import me.sunzheng.mana.ui.motion.ShellPillAxis
import me.sunzheng.mana.ui.motion.ShellTabIcon
import me.sunzheng.mana.ui.motion.ShellTabMotionKind
import me.sunzheng.mana.ui.motion.animatedBottomInset
import me.sunzheng.mana.ui.motion.drawSharedPill
import me.sunzheng.mana.ui.motion.isReducedMotionEnabled
import me.sunzheng.mana.ui.motion.rememberSharedPillState
import me.sunzheng.mana.ui.motion.rememberShellBottomBarMotionState
import me.sunzheng.mana.ui.motion.rememberShellNavMotionColors
import me.sunzheng.mana.ui.motion.resolveBottomBarRouteTransition
import me.sunzheng.mana.ui.motion.shellBottomBarSemantics
import me.sunzheng.mana.ui.motion.shellBottomBarTranslation
import me.sunzheng.mana.ui.motion.shellPillHost
import me.sunzheng.mana.ui.motion.shellPillSlot
import me.sunzheng.mana.ui.navigation.ManaNavHost
import me.sunzheng.mana.ui.navigation.ManaRoutes

/** 三栏切换与统一顶栏的仪器测试锚点（`MainScaffoldTest` 使用）。 */
object ShellTestTags {
    const val TOP_BAR = "mana-shell-top-bar"
    const val NAV_BAR = "mana-shell-nav-bar"
    const val NAV_RAIL = "mana-shell-nav-rail"
    const val CONTENT = "mana-shell-content"

    /** 底部 / 侧边栏的一个入口（`home` / `favorites` / `profile`）。 */
    fun navItem(route: String): String = "mana-shell-nav-item-$route"
}

/**
 * 一级页需要避让的「有顶栏 / 底栏时」的内边距。
 *
 * 三栏与一级顶栏只在一级页显示；进入详情 / 搜索等二级页时它们会消失，但**内容区不跟着变**：
 * 内容区始终整屏，一级页自己按这个内边距落位（见 [TabPage]）。
 *
 * Reason: cover flight anchors record bounds in `ManaNavHost`'s root coordinate space; keeping
 * primary tab content full-screen avoids shifting the anchor origin when chrome hides or shows.
 */
internal val LocalShellTabInsets = staticCompositionLocalOf { ShellTabInsetsState() }

/**
 * M3 `TopAppBar` 展开态容器高度（壳层统一顶栏的内容高度；状态栏 inset 另加）。
 *
 * 页面栈已经移出 `Scaffold` 的 content 槽、叠在它之上，拿不到 Scaffold 当帧算出的 `innerPadding`，
 * 所以首帧（实测高度还没上报）用「状态栏 + 本高度」兜底；首帧布局后 `onSizeChanged` 的实测值
 * （含折叠态）立即接管，这里不再参与。
 */
private val ShellTopBarHeight = 64.dp

/** M3 `NavigationBar` 容器高度（壳层底栏；导航栏 inset 另加）。同样只用作首帧兜底。 */
private val ShellBottomBarHeight = 80.dp

/** M3 NavigationRail container width fallback before first onSizeChanged measurement. */
private val ShellNavRailWidth = 80.dp

/** Epsilon used to determine when the collapsing top bar has settled at its minimum height. */
internal const val TOP_BAR_SETTLED_COLLAPSED_EPSILON_PX = 0.5f

/**
 * Duration to keep shell chrome composed after a cancelled predictive back gesture returns
 * `transitionState` to [NavigationEventTransitionState.Idle], covering the
 * `SeekableTransitionState` spring-back animation of secondary routes (detail popExit is 300ms).
 */
internal const val PREDICTIVE_BACK_CANCEL_SETTLE_MS = 320L

private val IdleNavEventTransitionState: StateFlow<NavigationEventTransitionState> =
    MutableStateFlow(NavigationEventTransitionState.Idle)

/**
 * 三栏模型：顺序固定为 首页 / 收藏 / 我的（架构 7.2），图标选中态实心、未选中态线性。
 */
internal enum class ShellTab(
    val route: String,
    @StringRes val labelRes: Int,
    val motionKind: ShellTabMotionKind,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    Home(
        route = ManaRoutes.HOME,
        labelRes = R.string.compose_shell_tab_home,
        motionKind = ShellTabMotionKind.Home,
        selectedIcon = ShellIcons.HomeFilled,
        unselectedIcon = ShellIcons.HomeOutlined,
    ),
    Favorites(
        route = ManaRoutes.FAVORITES,
        labelRes = R.string.title_activity_favorites,
        motionKind = ShellTabMotionKind.Favorites,
        selectedIcon = ShellIcons.FavoriteFilled,
        unselectedIcon = ShellIcons.FavoriteOutlined,
    ),
    Profile(
        route = ManaRoutes.PROFILE,
        labelRes = R.string.compose_shell_tab_profile,
        motionKind = ShellTabMotionKind.Profile,
        selectedIcon = ShellIcons.PersonFilled,
        unselectedIcon = ShellIcons.PersonOutlined,
    ),
}

/**
 * 壳层 chrome（三栏顶栏 / 底栏）是否参与组合 —— **不是**「是否显示」。
 *
 * 壳层栏画在 `NavHost` 页面栈**之下**（见 [MainScaffold]），本身始终不透明、没有自己的显隐动画：
 * 二级页（详情 / 搜索）是全屏不透明页，它的进入 / 退场 300ms `fadeOut` 带着整页 alpha 盖住 / 揭开
 * 下面的「一级页 chrome + 内容」，两者同乘一条曲线。因此这里只需要回答一个组合问题：**一级页可见期间
 * chrome 必须留在组合里**。
 *
 * - [currentRoute] 已是一级页：回退首帧就成立（`currentBackStackEntry` 在 pop 一开始就切回一级页）；
 * - 一级页仍留在 [visibleRoutes]（`NavController.visibleEntries`）：进入二级页的 300ms 淡入期间来源
 *   一级页还在里面，chrome 不能提前拆掉，否则来源页顶部会露出没有品牌色的空带；
 * - 二级页成为唯一可见条目后 chrome 退出组合：此时它已被不透明页面完全盖住、肉眼不可见，
 *   退出组合同时避免留下「看不见却能点到」的栏。
 *
 * [tabRoutes] 显式传入只为让纯 JVM 单测不触碰 [ShellTab]（它持有 `ImageVector`）。
 */
internal fun shouldComposeShellChrome(
    currentRoute: String?,
    visibleRoutes: List<String?>,
    tabRoutes: List<String> = ShellTab.entries.map { it.route },
): Boolean {
    if (currentRoute != null && tabRoutes.contains(currentRoute)) return true
    return visibleRoutes.any { route -> route != null && tabRoutes.contains(route) }
}

/**
 * 转场期间壳层栏**内容**应显示的一级页路由（标题 / 搜索 / 底栏选中态都据此派生）。
 *
 * 进入二级页的 300ms 淡入期间 `currentRoute` 已经是二级页，但壳层栏仍留在组合里、由二级页的 alpha
 * 慢慢盖住 —— 此时栏内容必须继续显示**来源一级页**，否则标题会回落成 app 名（"Mana"）、搜索图标消失、
 * 底栏三项全部未选中，进入方向肉眼可见。返回方向 `currentRoute` 已是一级页，两者等价。
 *
 * 取值顺序与 [shouldComposeShellChrome] 同源：当前路由是一级页就用它，否则取可见返回栈里仍在场的
 * 一级页（进入转场中即来源页）。
 */
internal fun shellChromeTabRoute(
    currentRoute: String?,
    visibleRoutes: List<String?>,
    tabRoutes: List<String> = ShellTab.entries.map { it.route },
): String? {
    if (currentRoute != null && tabRoutes.contains(currentRoute)) return currentRoute
    return visibleRoutes.firstOrNull { route -> route != null && tabRoutes.contains(route) }
}

/**
 * 转场期间壳层栏是否可接收点击（「点击穿透」的唯一闸门）。
 *
 * 壳层栏在二级页转场期间仍画在页面栈**之下**（可见但正被页面逐渐盖住）；此时若它的可点区域保持
 * 可交互，点详情页的空白处会透传到下面的首页搜索 / 底栏切栏。因此只有可见返回栈里**没有**二级页时
 * 壳层栏才接收点击；转场结束、二级页彻底离开可见条目后恢复。
 *
 * `null` 路由（NavGraph / 门控图条目）不算二级页；门控页（`login` / `host`）本身不是一级页，仍会
 * 让闸门关闭。抽成纯函数以便 JVM 单测覆盖（[shellChromeTabRoute] 同款口径）。
 */
internal fun shellChromeInteractive(
    visibleRoutes: List<String?>,
    tabRoutes: List<String> = ShellTab.entries.map { it.route },
): Boolean = visibleRoutes.none { route -> route != null && route !in tabRoutes }

/**
 * Returns whether [state] represents an active predictive back gesture.
 */
internal fun isPredictiveBackTransition(state: NavigationEventTransitionState): Boolean =
    state is NavigationEventTransitionState.InProgress &&
        state.direction == NavigationEventTransitionState.TRANSITIONING_BACK

/**
 * Returns the primary tab route behind the current secondary route while a predictive back gesture
 * is running, or `null` when idle, already on a primary tab, or revealing a non-tab route.
 */
internal fun resolvePredictiveBackTabRoute(
    currentRoute: String?,
    previousRoute: String?,
    isPredictiveBackInProgress: Boolean,
    tabRoutes: List<String> = ShellTab.entries.map { it.route },
): String? {
    if (!isPredictiveBackInProgress) return null
    if (currentRoute == null || currentRoute in tabRoutes) return null
    if (previousRoute == null || previousRoute !in tabRoutes) return null
    return previousRoute
}

/**
 * Merges [predictiveBackRoute] into [visibleRoutes] so shell chrome composes and binds to the
 * revealed primary tab during predictive back gestures, even though Navigation Compose's
 * `prepareForTransition` does not add the previous entry to `NavController.visibleEntries`.
 */
internal fun effectiveShellVisibleRoutes(
    visibleRoutes: List<String?>,
    predictiveBackRoute: String?,
): List<String?> =
    if (predictiveBackRoute != null && predictiveBackRoute !in visibleRoutes) {
        visibleRoutes + predictiveBackRoute
    } else {
        visibleRoutes
    }

/**
 * Computes [LocalShellTabInsets] for primary tab pages across narrow and wide layouts.
 *
 * - Narrow (`isWide == false`): `start = 0.dp`, `bottom` interpolates between measured
 *   [bottomInset] (or [expandedBottomInset] on the first frame) and [navBarInset] according to
 *   [bottomBarHideProgress], avoiding fallback to [expandedBottomInset] when [navBarInset] is `0.dp`.
 * - Wide (`isWide == true`): `bottom = 0.dp`, `start` uses measured [startInset] or
 *   [expandedStartInset] on the first frame so `NavigationRail` stays in Layer (1) without
 *   shifting tab content horizontally during transitions.
 */
private fun computeStartTabInset(
    isWide: Boolean,
    startInset: Dp,
    expandedStartInset: Dp,
): Dp = when {
    !isWide -> 0.dp
    startInset > 0.dp -> startInset
    else -> expandedStartInset
}

private fun computeTopTabInset(
    topInset: Dp,
    expandedTopInset: Dp,
): Dp = if (topInset > 0.dp) topInset else expandedTopInset

private fun computeBottomTabInset(
    isWide: Boolean,
    bottomInset: Dp,
    expandedBottomInset: Dp,
    navBarInset: Dp = 0.dp,
    bottomBarHideProgress: Float = 0f,
): Dp = if (isWide) {
    0.dp
} else {
    val shownBottom = if (bottomInset > 0.dp) bottomInset else expandedBottomInset
    animatedBottomInset(
        shownInset = shownBottom,
        navBarInset = navBarInset,
        hideProgress = bottomBarHideProgress,
    )
}

/**
 * Stable [PaddingValues] holder for primary tab insets.
 *
 * Chrome dimensions, live top-bar scroll offset (`topHeightOffsetPx`), and bottom-bar hide progress
 * (`bottomBarHideProgress`) are read only during the layout, placement, or draw phase, avoiding
 * frame-by-frame recomposition and top-bar height-constraint remeasurement of `MainScaffold` and the
 * `NavHost` subtree during top bar collapse/expand or bottom bar hide/show.
 *
 * - `collapsedTopInset`: constant status-bar band height remaining when the top bar collapses.
 * - `topInset`: calibrated expanded top-bar height recorded only when `heightOffset == 0f`
 *   (falls back to `expandedTopInset` before first measurement).
 * - `topHeightOffsetPx`: reads `scrollBehavior.state.heightOffset` (<= 0f); freezes automatically
 *   on secondary pages because `nestedScroll` is only attached while `showChrome == true`.
 * - `navBarInset`: system navigation bar bottom inset kept when the bottom bar is hidden.
 * - `bottomBarHideProgress`: reads `bottomBarState.hideProgress` in `[0f, 1f]`.
 */
@Stable
internal class ShellTabInsetsState(
    isWide: Boolean = false,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    startInset: Dp = 0.dp,
    collapsedTopInset: Dp = 0.dp,
    expandedTopInset: Dp = 0.dp,
    expandedBottomInset: Dp = 0.dp,
    expandedStartInset: Dp = 0.dp,
    navBarInset: Dp = 0.dp,
    topHeightOffsetPxProvider: (() -> Float)? = null,
    topHeightOffsetLimitPxProvider: (() -> Float)? = null,
    bottomBarHideProgressProvider: (() -> Float)? = null,
    bottomBarSettledShownProvider: (() -> Boolean)? = null,
) : PaddingValues {
    var isWide by mutableStateOf(isWide)
    var topInset by mutableStateOf(topInset)
    var bottomInset by mutableStateOf(bottomInset)
    var startInset by mutableStateOf(startInset)
    var collapsedTopInset by mutableStateOf(collapsedTopInset)
    var expandedTopInset by mutableStateOf(expandedTopInset)
    var expandedBottomInset by mutableStateOf(expandedBottomInset)
    var expandedStartInset by mutableStateOf(expandedStartInset)
    var navBarInset by mutableStateOf(navBarInset)
    var density by mutableFloatStateOf(1f)
    private var _topHeightOffsetPx by mutableStateOf(topHeightOffsetPxProvider ?: { 0f })
    var topHeightOffsetPx: () -> Float
        get() = _topHeightOffsetPx
        set(value) {
            _topHeightOffsetPx = value
        }
    private var _topHeightOffsetLimitPx by mutableStateOf(topHeightOffsetLimitPxProvider ?: { 0f })
    var topHeightOffsetLimitPx: () -> Float
        get() = _topHeightOffsetLimitPx
        set(value) {
            _topHeightOffsetLimitPx = value
        }
    var bottomBarHideProgress: () -> Float = bottomBarHideProgressProvider ?: { 0f }
    var bottomBarSettledShown: () -> Boolean = bottomBarSettledShownProvider ?: {
        bottomBarHideProgress() <= BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD
    }
    private val topBarSettledCollapsedState by derivedStateOf {
        val limit = _topHeightOffsetLimitPx()
        limit < 0f && _topHeightOffsetPx() <= limit + TOP_BAR_SETTLED_COLLAPSED_EPSILON_PX
    }

    /**
     * Discrete settled-collapsed flag read only in layout, draw, semantics, and click-guard
     * phases so top bar collapse/expand animations run in draw phase without per-frame relayout
     * or composition invalidation.
     */
    fun isTopBarSettledCollapsed(): Boolean = topBarSettledCollapsedState

    /**
     * True when at least half of the collapsible top bar height is visible, preventing accidental
     * search clicks while the bar is collapsed or mostly hidden.
     */
    fun isTopBarSearchClickable(density: Density): Boolean {
        val collapsedPx = collapsedTopPx(density)
        val expandedPx = expandedTopPx(density)
        val range = expandedPx - collapsedPx
        if (range <= 0) return true
        return currentTopPx(density) >= collapsedPx + range / 2
    }

    fun collapsedTopPx(density: Density): Int =
        with(density) { collapsedTopInset.roundToPx() }.coerceAtLeast(0)

    fun expandedTopPx(density: Density): Int {
        val collapsedPx = collapsedTopPx(density)
        val expandedDp = computeTopTabInset(topInset, expandedTopInset)
        return with(density) { expandedDp.roundToPx() }.coerceAtLeast(collapsedPx)
    }

    fun currentTopPx(density: Density): Int {
        val collapsedPx = collapsedTopPx(density)
        val expandedPx = expandedTopPx(density)
        return (expandedPx + topHeightOffsetPx()).roundToInt().coerceIn(collapsedPx, expandedPx)
    }

    fun topExpandOverlapPx(density: Density): Int =
        (currentTopPx(density) - collapsedTopPx(density)).coerceAtLeast(0)

    fun collapsedBottomPx(density: Density): Int =
        if (isWide) 0 else with(density) { navBarInset.roundToPx() }.coerceAtLeast(0)

    fun shownBottomPx(density: Density): Int {
        if (isWide) return 0
        val collapsedPx = collapsedBottomPx(density)
        val shownDp = if (bottomInset > 0.dp) bottomInset else expandedBottomInset
        return with(density) { shownDp.roundToPx() }.coerceAtLeast(collapsedPx)
    }

    fun currentBottomPx(density: Density): Int {
        if (isWide) return 0
        val collapsedPx = collapsedBottomPx(density)
        val shownPx = shownBottomPx(density)
        val progress = bottomBarHideProgress().coerceIn(0f, 1f)
        return (shownPx + (collapsedPx - shownPx) * progress).roundToInt()
            .coerceIn(collapsedPx, shownPx)
    }

    fun bottomBarOverlapPx(density: Density): Int =
        (currentBottomPx(density) - collapsedBottomPx(density)).coerceAtLeast(0)

    fun isBottomBarSettledShown(): Boolean =
        isWide || bottomBarSettledShown()

    /**
     * Discrete bottom inset used during layout measurement: reserves the full bottom bar height
     * only when settled shown (enabling click pass-through), and stays fixed at the system nav
     * bar inset throughout hide/show animations to eliminate per-frame relayout.
     */
    fun discreteBottomPx(density: Density): Int =
        if (isBottomBarSettledShown()) shownBottomPx(density) else collapsedBottomPx(density)

    fun shownBottomBarExtraDp(): Dp {
        if (isWide) return 0.dp
        val shownBottom = if (bottomInset > 0.dp) bottomInset else expandedBottomInset
        return (shownBottom - navBarInset).coerceAtLeast(0.dp)
    }

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Ltr) {
            computeStartTabInset(isWide, startInset, expandedStartInset)
        } else {
            0.dp
        }

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        if (layoutDirection == LayoutDirection.Rtl) {
            computeStartTabInset(isWide, startInset, expandedStartInset)
        } else {
            0.dp
        }

    override fun calculateTopPadding(): Dp {
        val expanded = computeTopTabInset(topInset, expandedTopInset)
        val offsetPx = topHeightOffsetPx()
        if (offsetPx == 0f) {
            return expanded
        }
        val safeCollapsed = collapsedTopInset.coerceIn(0.dp, expanded)
        val safeDensity = density.takeIf { it > 0f } ?: 1f
        return (expanded + (offsetPx / safeDensity).dp).coerceIn(safeCollapsed, expanded)
    }

    override fun calculateBottomPadding(): Dp =
        computeBottomTabInset(
            isWide = isWide,
            bottomInset = bottomInset,
            expandedBottomInset = expandedBottomInset,
            navBarInset = navBarInset,
            bottomBarHideProgress = bottomBarHideProgress(),
        )
}

internal fun computeShellTabInsets(
    isWide: Boolean,
    topInset: Dp,
    bottomInset: Dp,
    startInset: Dp,
    expandedTopInset: Dp,
    expandedBottomInset: Dp,
    expandedStartInset: Dp,
    navBarInset: Dp = 0.dp,
    bottomBarHideProgress: Float = 0f,
): PaddingValues = PaddingValues(
    start = computeStartTabInset(isWide, startInset, expandedStartInset),
    top = computeTopTabInset(topInset, expandedTopInset),
    bottom = computeBottomTabInset(
        isWide = isWide,
        bottomInset = bottomInset,
        expandedBottomInset = expandedBottomInset,
        navBarInset = navBarInset,
        bottomBarHideProgress = bottomBarHideProgress,
    ),
)

/**
 * 主壳：三栏（宽屏切 Rail）+ **同一个**统一顶栏实例 + 唯一 `NavHost` 的宿主。
 *
 * - 三个一级页的标题由 [ManaBrandTopAppBar] 直接展示、**与当前栏同帧切换**，高度 / 颜色 / 阴影 / 内边距
 *   不随页面变化（架构 7.3）；
 * - 切栏用 `popUpTo(当前栏){inclusive, saveState}` + `restoreState` + `launchSingleTop`：把当前栏
 *   自己也弹掉，任一时刻可见返回栈只剩一条一级页条目，返回不跨栏、直接交系统退出（TC-024 / TC-125）；
 *   各栏滚动位置与筛选 / 分页状态按自身路由保存 / 恢复（架构 7.2 / TC-021 / TC-034）。
 * - **层级**：壳层顶栏 / 底栏在 `Scaffold` 里，页面栈是它在根 `Box` 里的**兄弟节点**、声明在它之后，
 *   因此整层永远画在壳层栏之上（不依赖 Scaffold 槽位的绘制顺序）。二级页是全屏不透明页，进入 / 退场时
 *   会盖住 / 揭开壳层栏；回退时首页「顶栏 + 内容 + 底栏」作为一层，被详情自己的 300ms `fadeOut`
 *   同比例揭示，不会出现「栏先出来盖在详情上」的混合帧。
 * - 门控路由（`login` / `host`）没有一级页在返回栈里，壳层栏不参与组合。
 *
 * [navHostContent] 默认就是 [ManaNavHost]；仪器测试注入一个只注册三条路由的假 NavHost，
 * 从而只验证壳本身的行为（三栏切换、回退栈保存恢复、顶栏不变）。
 */
@Composable
fun MainScaffold(
    navController: NavHostController,
    startRoute: String = ManaRoutes.HOME,
    navHostContent: @Composable (NavHostController) -> Unit = { controller ->
        ManaNavHost(navController = controller, startRoute = startRoute)
    },
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: startRoute
    val selectedTab = ShellTab.entries.firstOrNull { it.route == currentRoute }
    val showChrome = selectedTab != null
    // 壳层栏在页面栈之下的**组合**条件（与「何时显示」无关）：只要还有一级页可见就留在组合里，
    // 二级页完全覆盖后才拆掉。竖屏靠它在回退首帧就把 chrome 铺在详情之下。
    val visibleEntries by navController.visibleEntries.collectAsStateWithLifecycle()
    val tabRoutes = remember { ShellTab.entries.map { it.route } }
    val visibleRoutes = remember(visibleEntries) { visibleEntries.map { it.destination.route } }
    val navEventDispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val navEventTransitionState by (navEventDispatcher?.transitionState ?: IdleNavEventTransitionState)
        .collectAsStateWithLifecycle()
    val previousBackStackRoute = navController.previousBackStackEntry?.destination?.route
    val predictiveBackTabRoute = resolvePredictiveBackTabRoute(
        currentRoute = currentRoute,
        previousRoute = previousBackStackRoute,
        isPredictiveBackInProgress = isPredictiveBackTransition(navEventTransitionState),
        tabRoutes = tabRoutes,
    )
    var heldPredictiveBackRoute by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(predictiveBackTabRoute, currentRoute, previousBackStackRoute) {
        if (predictiveBackTabRoute != null) {
            heldPredictiveBackRoute = predictiveBackTabRoute
        } else if (heldPredictiveBackRoute != null) {
            if (currentRoute in tabRoutes || heldPredictiveBackRoute != previousBackStackRoute) {
                heldPredictiveBackRoute = null
            } else {
                delay(PREDICTIVE_BACK_CANCEL_SETTLE_MS)
                heldPredictiveBackRoute = null
            }
        }
    }
    val effectivePredictiveBackRoute = predictiveBackTabRoute
        ?: heldPredictiveBackRoute?.takeIf {
            currentRoute !in tabRoutes && it == previousBackStackRoute
        }
    val effectiveVisibleRoutes = remember(visibleRoutes, effectivePredictiveBackRoute) {
        effectiveShellVisibleRoutes(visibleRoutes, effectivePredictiveBackRoute)
    }
    val composeChrome = shouldComposeShellChrome(currentRoute, effectiveVisibleRoutes, tabRoutes)
    // 栏内容按「可见的一级页」派生：进入二级页的 300ms 淡入期间 currentRoute 已是详情，但栏还画在
    // 页面栈之下被逐渐盖住，标题 / 搜索 / 底栏选中态必须继续显示来源栏（见 [shellChromeTabRoute]）。
    val chromeTab = shellChromeTabRoute(currentRoute, effectiveVisibleRoutes, tabRoutes)
        ?.let { route -> ShellTab.entries.firstOrNull { it.route == route } }
    // 壳层栏在二级页转场期间仍画在页面栈之下（可见但正被页面盖住）：此时它的可点区域若保持可交互，
    // 点详情页的空白处会透传到下面的首页搜索 / 底栏切栏。因此只有「可见返回栈里没有二级页」时
    // 壳层栏才接收点击；转场结束、二级页彻底离开可见条目后恢复。
    val chromeInteractive = shellChromeInteractive(visibleRoutes, tabRoutes)
    val context = LocalContext.current
    val view = LocalView.current
    var reducedMotion by remember(context, view.isInEditMode) {
        mutableStateOf(if (view.isInEditMode) false else isReducedMotionEnabled(context))
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val latest = if (view.isInEditMode) false else isReducedMotionEnabled(context)
        if (reducedMotion != latest) {
            reducedMotion = latest
        }
    }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val bottomBarState = rememberShellBottomBarMotionState(reducedMotion = reducedMotion)
    // Gate routes (login / host) have no shell chrome, yet their verticalScroll can still drive
    // enterAlwaysScrollBehavior. Route transitions also coordinate bottom bar freeze/reveal so
    // shared element bounds remain stable during secondary exit animations (Gap-2 / MANA-31).
    var previousRoute by remember { mutableStateOf(currentRoute) }
    LaunchedEffect(currentRoute) {
        val transition = resolveBottomBarRouteTransition(
            previousRoute = previousRoute,
            currentRoute = currentRoute,
            tabRoutes = tabRoutes,
        )
        previousRoute = currentRoute
        when (transition) {
            BottomBarRouteTransition.NONE,
            BottomBarRouteTransition.FREEZE,
            -> Unit

            BottomBarRouteTransition.SNAP_TO_SHOWN -> {
                scrollBehavior.state.heightOffset = 0f
                bottomBarState.snapToShown()
            }

            BottomBarRouteTransition.RESET_FOR_NEW_TAB -> {
                bottomBarState.resetForNewTab()
            }

            BottomBarRouteTransition.SHOW_AFTER_SECONDARY_EXIT -> {
                delay(BOTTOM_BAR_SECONDARY_EXIT_DELAY_MS)
                bottomBarState.show()
            }
        }
    }
    val tabViewModelOwner = remember(context) { context.findHostActivity() }
    val manaImageLoader = remember(context, view.isInEditMode) {
        if (view.isInEditMode) null else ManaImageLoader.imageLoader(context)
    }
    val density = LocalDensity.current

    fun navigateToTab(route: String) {
        if (ShellTab.entries.none { it.route == route }) return
        val fromRoute = navController.currentDestination?.route ?: return
        if (route == fromRoute) return
        navController.navigate(route) {
            // 把当前一级栏自己也弹掉（inclusive）并保存它的状态，使任一时刻可见返回栈只剩目标栏一条：
            // 系统按键返回与手势返回都由 Navigation 判为「无可弹条目」→ 交系统退出（TC-024 / TC-125），
            // 不再退回上一栏。状态以「被弹掉的栏」自己的 route 为键存档，回到该栏时 restoreState
            // 按目标 route 命中，所以滚动位置 / 筛选 / 分页仍保留（TC-021 / TC-034）。
            popUpTo(fromRoute) {
                inclusive = true
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 页面栈放在 Scaffold 之外的独立图层，拿不到 Scaffold 当帧的 innerPadding：首帧用 M3 组件
    // 展开高度 + 系统栏 inset 兜底，首帧布局后 onSizeChanged 的实测值（含折叠态）立即接管。
    val statusBarInsets = WindowInsets.statusBars
    val navBarInsets = WindowInsets.navigationBars
    val navRailInsets = NavigationRailDefaults.windowInsets
    val layoutDirection = LocalLayoutDirection.current
    val collapsedTopInset = with(density) { statusBarInsets.getTop(this).toDp() }
    val navBarBottomInset = with(density) { navBarInsets.getBottom(this).toDp() }
    val expandedTopInset = collapsedTopInset + ShellTopBarHeight
    val expandedBottomInset = navBarBottomInset + ShellBottomBarHeight
    val startSystemInset = with(density) {
        if (layoutDirection == LayoutDirection.Ltr) {
            navRailInsets.getLeft(this, layoutDirection).toDp()
        } else {
            navRailInsets.getRight(this, layoutDirection).toDp()
        }
    }
    val expandedStartInset = startSystemInset + ShellNavRailWidth

    // 根 Box 让壳层（Scaffold）与页面栈成为**并列的两个子节点**：页面栈在 Scaffold 之后声明，
    // 永远绘制 / 命中在 Scaffold 之上 —— 不依赖 Scaffold 槽位的绘制顺序（`zIndex` 放在槽里实测不生效）。
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
    ) {
        // WindowWidthSizeClass.Medium = 600dp；不额外引入 material3-window-size-class 依赖。
        val isWide = maxWidth >= 600.dp
        LaunchedEffect(isWide) {
            if (isWide) {
                bottomBarState.snapToShown()
            }
        }
        val nestedScrollModifier = when {
            !showChrome -> Modifier
            !isWide -> Modifier
                // Bottom bar listener must sit OUTSIDE scrollBehavior so downward scrolls reach
                // onPreScroll before the top bar consumes them (FIX-1).
                .nestedScroll(bottomBarState.nestedScrollConnection)
                .nestedScroll(scrollBehavior.nestedScrollConnection)

            else -> Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
        }
        // Unify wide and narrow shell chrome composition (Plan A): keep NavigationRail and TopAppBar
        // in Layer (1) while a source tab remains in visibleEntries so tab lists do not jump left
        // before the 300ms detail transition runs.
        val shellChrome = composeChrome
        // Primary tab pages apply padding via LocalShellTabInsets so content coordinates remain
        // invariant across chrome entry/exit transitions. Keep one stable ShellTabInsetsState
        // instance and derive live top offset / bottom bar hide progress only during
        // layout/placement/draw phases (never read during composition or top-bar scrolling measure).
        val topHeightOffsetProvider = remember(scrollBehavior) {
            { scrollBehavior.state.heightOffset }
        }
        val topHeightOffsetLimitProvider = remember(scrollBehavior) {
            { scrollBehavior.state.heightOffsetLimit }
        }
        val bottomBarHideProgressProvider = remember(bottomBarState) {
            { bottomBarState.hideProgress }
        }
        val bottomBarSettledShownProvider = remember(bottomBarState) {
            { bottomBarState.isSettledShown }
        }
        val tabInsetsState = remember {
            ShellTabInsetsState(
                isWide = isWide,
                collapsedTopInset = collapsedTopInset,
                expandedTopInset = expandedTopInset,
                expandedBottomInset = expandedBottomInset,
                expandedStartInset = expandedStartInset,
                navBarInset = navBarBottomInset,
                topHeightOffsetPxProvider = topHeightOffsetProvider,
                topHeightOffsetLimitPxProvider = topHeightOffsetLimitProvider,
                bottomBarHideProgressProvider = bottomBarHideProgressProvider,
                bottomBarSettledShownProvider = bottomBarSettledShownProvider,
            )
        }
        SideEffect {
            val prevExpandedFallback = tabInsetsState.expandedTopInset
            if (tabInsetsState.isWide != isWide) {
                tabInsetsState.isWide = isWide
            }
            if (tabInsetsState.collapsedTopInset != collapsedTopInset) {
                tabInsetsState.collapsedTopInset = collapsedTopInset
            }
            if (prevExpandedFallback != expandedTopInset) {
                tabInsetsState.expandedTopInset = expandedTopInset
                // Re-calibrate expanded top bar height only when system bar / density changes.
                tabInsetsState.topInset = 0.dp
            }
            if (tabInsetsState.expandedBottomInset != expandedBottomInset) {
                tabInsetsState.expandedBottomInset = expandedBottomInset
            }
            if (tabInsetsState.expandedStartInset != expandedStartInset) {
                tabInsetsState.expandedStartInset = expandedStartInset
            }
            if (tabInsetsState.navBarInset != navBarBottomInset) {
                tabInsetsState.navBarInset = navBarBottomInset
            }
            if (tabInsetsState.density != density.density) {
                tabInsetsState.density = density.density
            }
            if (tabInsetsState.topHeightOffsetPx !== topHeightOffsetProvider) {
                tabInsetsState.topHeightOffsetPx = topHeightOffsetProvider
            }
            if (tabInsetsState.topHeightOffsetLimitPx !== topHeightOffsetLimitProvider) {
                tabInsetsState.topHeightOffsetLimitPx = topHeightOffsetLimitProvider
            }
            if (tabInsetsState.bottomBarHideProgress !== bottomBarHideProgressProvider) {
                tabInsetsState.bottomBarHideProgress = bottomBarHideProgressProvider
            }
            if (tabInsetsState.bottomBarSettledShown !== bottomBarSettledShownProvider) {
                tabInsetsState.bottomBarSettledShown = bottomBarSettledShownProvider
            }
            val targetLimit = -(
                tabInsetsState.expandedTopPx(density) - tabInsetsState.collapsedTopPx(density)
                ).coerceAtLeast(0).toFloat()
            if (scrollBehavior.state.heightOffsetLimit != targetLimit) {
                scrollBehavior.state.heightOffsetLimit = targetLimit
            }
            if (scrollBehavior.state.heightOffset < targetLimit) {
                scrollBehavior.state.heightOffset = targetLimit
            }
        }

        Box(modifier = Modifier.fillMaxSize().then(nestedScrollModifier)) {

            // (1) Shell chrome layer without empty Scaffold SubcomposeLayout: draws background,
            // top bar (TopStart), and narrow bottom bar (BottomStart) beneath the page stack.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                if (shellChrome) {
                    ManaBrandTopAppBar(
                        title = stringResource(chromeTab?.labelRes ?: R.string.app_name),
                        modifier = Modifier
                            .clipToBounds()
                            .testTag(ShellTestTags.TOP_BAR)
                            .layout { measurable, constraints ->
                                val measureDensity = this
                                val placeable = measurable.measure(constraints)
                                val collapsedPx = tabInsetsState.collapsedTopPx(measureDensity)
                                val visibleHeight = if (tabInsetsState.isTopBarSettledCollapsed()) {
                                    collapsedPx.coerceAtMost(placeable.height)
                                } else {
                                    placeable.height
                                }
                                layout(placeable.width, visibleHeight) {
                                    placeable.place(0, 0)
                                }
                            }
                            .drawWithContent {
                                if (tabInsetsState.isTopBarSettledCollapsed()) {
                                    return@drawWithContent
                                }
                                val collapsedPx = tabInsetsState.collapsedTopPx(this).toFloat()
                                    .coerceIn(0f, size.height)
                                val liveTopPx = tabInsetsState.currentTopPx(this).toFloat()
                                    .coerceIn(collapsedPx, size.height)
                                val liveOffsetPx = liveTopPx - size.height
                                if (liveOffsetPx == 0f) {
                                    drawContent()
                                } else {
                                    clipRect(
                                        left = 0f,
                                        top = collapsedPx,
                                        right = size.width,
                                        bottom = liveTopPx,
                                    ) {
                                        translate(top = liveOffsetPx) {
                                            this@drawWithContent.drawContent()
                                        }
                                    }
                                }
                            },
                        primaryAction = if (chromeTab?.route == ManaRoutes.HOME) {
                            {
                                IconButton(
                                    modifier = Modifier.semantics {
                                        if (tabInsetsState.isTopBarSettledCollapsed()) {
                                            hideFromAccessibility()
                                        }
                                    },
                                    onClick = {
                                        if (
                                            chromeInteractive &&
                                            tabInsetsState.isTopBarSearchClickable(density)
                                        ) {
                                            navController.navigate(ManaRoutes.searchRoute())
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = ShellIcons.Search,
                                        contentDescription = stringResource(
                                            R.string.action_search
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        // Keep scrollBehavior driving nestedScrollConnection while passing null to
                        // Material3 TopAppBar so it never remeasures or runs targetColor checks on
                        // scroll frames.
                        scrollBehavior = null,
                        onSizeChanged = { size ->
                            if (scrollBehavior.state.heightOffset == 0f) {
                                val measured = with(density) { size.height.toDp() }
                                if (tabInsetsState.topInset != measured) {
                                    tabInsetsState.topInset = measured
                                }
                                val collapsedPx = tabInsetsState.collapsedTopPx(density)
                                val limit = -(size.height - collapsedPx).coerceAtLeast(0).toFloat()
                                if (scrollBehavior.state.heightOffsetLimit != limit) {
                                    scrollBehavior.state.heightOffsetLimit = limit
                                }
                            }
                        },
                    )
                }
                if (shellChrome && !isWide) {
                    ShellNavigationBar(
                        selectedRoute = chromeTab?.route,
                        chromeInteractive = chromeInteractive,
                        bottomBarHidden = bottomBarState.isHidden || bottomBarState.isHiddenForSemantics,
                        reducedMotion = reducedMotion,
                        onSelectTab = ::navigateToTab,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            // Apply graphicsLayer before testTag so NAV_BAR bounds reflect
                            // translationY; keep clearAndSetSemantics after testTag so the
                            // container tag remains queryable while descendants are cleared.
                            .shellBottomBarTranslation(bottomBarState)
                            .testTag(ShellTestTags.NAV_BAR)
                            .shellBottomBarSemantics(bottomBarState)
                            .onSizeChanged {
                                val measured = with(density) { it.height.toDp() }
                                if (tabInsetsState.bottomInset != measured) {
                                    tabInsetsState.bottomInset = measured
                                }
                            },
                    )
                }
            }

            if (shellChrome && isWide) {
                ShellNavigationRail(
                    selectedRoute = chromeTab?.route,
                    chromeInteractive = chromeInteractive,
                    reducedMotion = reducedMotion,
                    onSelectTab = ::navigateToTab,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .clipToBounds()
                        .layout { measurable, constraints ->
                            val measureDensity = this
                            val collapsedTopPx = tabInsetsState.collapsedTopPx(measureDensity)
                            val maxHeight = if (constraints.hasBoundedHeight) {
                                (constraints.maxHeight - collapsedTopPx).coerceAtLeast(0)
                            } else {
                                constraints.maxHeight
                            }
                            val placeable = measurable.measure(
                                constraints.copy(
                                    minHeight = constraints.minHeight.coerceAtMost(maxHeight),
                                    maxHeight = maxHeight,
                                ),
                            )
                            layout(placeable.width, constraints.maxHeight) {
                                placeable.place(0, tabInsetsState.currentTopPx(measureDensity))
                            }
                        }
                        .testTag(ShellTestTags.NAV_RAIL)
                        .onSizeChanged {
                            val measured = with(density) { it.width.toDp() }
                            if (tabInsetsState.startInset != measured) {
                                tabInsetsState.startInset = measured
                            }
                        },
                )
            }

            // (2) 页面栈：显式叠在 Scaffold 与 NavigationRail 之上。BoxWithConstraints 子节点按声明顺序绘制，
            // 整层（含全屏不透明的二级页）永远在壳层栏之上：进入 / 退场由二级页自己的 300ms alpha
            // 盖住 / 揭开下面的「壳层栏 + 一级页内容」，chrome 不可能画在页面之上。
            Box(
                // 这里不铺整屏底色：它画在壳层栏之上，会把下面的 chrome 整个盖掉。底色由
                // Scaffold 的 containerColor 垫底，一级页只铺自己的内容区（见 TabPage），
                // 顶栏 / 底栏 / 侧栏的内边距留给下层真实的壳层栏。
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ShellTestTags.CONTENT),
            ) {
                CompositionLocalProvider(
                    LocalTabViewModelStoreOwner provides tabViewModelOwner,
                    LocalTabCurrentRoute provides currentRoute,
                    LocalShellTabInsets provides tabInsetsState,
                    LocalReducedMotion provides reducedMotion,
                    LocalManaImageLoader provides manaImageLoader,
                    LocalShellBottomBarController provides if (!isWide) bottomBarState else null,
                    // 页面栈已经移出 Scaffold 的 content 槽（见上），不再继承 Scaffold 的
                    // LocalContentColor；这里补回与 Scaffold containerColor 对应的前景色
                    // （background → onBackground），否则未显式指定颜色的文本会回落到默认黑，
                    // 深色模式下就是黑字压深底（#000000 on #141218，1.13:1）。
                    LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                ) {
                    navHostContent(navController)
                }
            }
        }
    }
}

@Composable
private fun ShellNavigationBar(
    selectedRoute: String?,
    chromeInteractive: Boolean,
    bottomBarHidden: Boolean,
    reducedMotion: Boolean,
    onSelectTab: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pillColors = rememberShellNavMotionColors()
    val pillState = rememberSharedPillState(
        axis = ShellPillAxis.Horizontal,
        reducedMotion = reducedMotion,
    )
    val restWidthPx = with(density) { ShellNavMotionSpec.NarrowPillRestWidth.toPx() }
    val containerColor = NavigationBarDefaults.containerColor

    LaunchedEffect(selectedRoute, reducedMotion) {
        if (reducedMotion) {
            pillState.snapToRoute(selectedRoute, restWidthPx)
        } else {
            pillState.animateToRoute(selectedRoute, restWidthPx)
        }
    }

    // Keep the outer Surface carrying containerColor/tonalElevation and existing modifiers;
    // inner NavigationBar clears tonalElevation and explicitly preserves baseline contentColor (FIX-3).
    Surface(
        modifier = modifier,
        color = containerColor,
        tonalElevation = NavigationBarDefaults.Elevation,
    ) {
        Box(
            modifier = Modifier
                .shellPillHost(pillState)
                .drawSharedPill(state = pillState, colors = pillColors, density = density),
        ) {
            NavigationBar(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.contentColorFor(containerColor),
                tonalElevation = 0.dp,
            ) {
                ShellTab.entries.forEach { tab ->
                    val selected = tab.route == selectedRoute
                    NavigationBarItem(
                        modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                        selected = selected,
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = Color.Transparent,
                        ),
                        // Guard against clicks during secondary transitions or while the
                        // bottom bar is hidden/sliding out.
                        onClick = {
                            val canClick = chromeInteractive &&
                                !bottomBarHidden &&
                                !selected
                            if (canClick) onSelectTab(tab.route)
                        },
                        icon = {
                            ShellTabIcon(
                                kind = tab.motionKind,
                                selected = selected,
                                selectedIcon = tab.selectedIcon,
                                unselectedIcon = tab.unselectedIcon,
                                colors = pillColors,
                                reducedMotion = reducedMotion,
                                modifier = Modifier.shellPillSlot(
                                    state = pillState,
                                    route = tab.route,
                                    restLengthPx = restWidthPx,
                                    selectedRoute = selectedRoute,
                                ),
                            )
                        },
                        label = { Text(text = stringResource(tab.labelRes)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ShellNavigationRail(
    selectedRoute: String?,
    chromeInteractive: Boolean,
    reducedMotion: Boolean,
    onSelectTab: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pillColors = rememberShellNavMotionColors()
    val pillState = rememberSharedPillState(
        axis = ShellPillAxis.Vertical,
        reducedMotion = reducedMotion,
    )
    val restHeightPx = with(density) { ShellNavMotionSpec.WidePillRestHeight.toPx() }
    val containerColor = NavigationRailDefaults.ContainerColor

    LaunchedEffect(selectedRoute, reducedMotion) {
        if (reducedMotion) {
            pillState.snapToRoute(selectedRoute, restHeightPx)
        } else {
            pillState.animateToRoute(selectedRoute, restHeightPx)
        }
    }

    // Outer Surface keeps the existing clipToBounds/layout/testTag/onSizeChanged chain;
    // inner NavigationRail preserves baseline contentColor (FIX-3).
    Surface(
        modifier = modifier,
        color = containerColor,
    ) {
        Box(
            modifier = Modifier
                .shellPillHost(pillState)
                .drawSharedPill(state = pillState, colors = pillColors, density = density),
        ) {
            NavigationRail(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.contentColorFor(containerColor),
            ) {
                ShellTab.entries.forEach { tab ->
                    val selected = tab.route == selectedRoute
                    NavigationRailItem(
                        modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                        selected = selected,
                        colors = NavigationRailItemDefaults.colors(
                            indicatorColor = Color.Transparent,
                        ),
                        onClick = {
                            if (chromeInteractive && !selected) onSelectTab(tab.route)
                        },
                        icon = {
                            ShellTabIcon(
                                kind = tab.motionKind,
                                selected = selected,
                                selectedIcon = tab.selectedIcon,
                                unselectedIcon = tab.unselectedIcon,
                                colors = pillColors,
                                reducedMotion = reducedMotion,
                                modifier = Modifier.shellPillSlot(
                                    state = pillState,
                                    route = tab.route,
                                    restLengthPx = restHeightPx,
                                    selectedRoute = selectedRoute,
                                ),
                            )
                        },
                        label = { Text(text = stringResource(tab.labelRes)) },
                    )
                }
            }
        }
    }
}

/**
 * 底部三栏的图标。
 *
 * material3 1.5 不再把 `material-icons-core` 传递进来，而 `material-icons-extended` 体积过大且
 * 不在本单允许的依赖变更范围内，因此这几枚图标由 `svg2vectors` 从 Material Symbols 的 24dp 源 SVG
 * 生成后内联到本文件（源 SVG：`ic_shell_*.svg`）。
 */
internal object ShellIcons {

    val HomeFilled: ImageVector by lazy {
        shellIcon("Shell.Home") {
            moveTo(10f, 20f)
            verticalLineToRelative(-6f)
            horizontalLineToRelative(4f)
            verticalLineToRelative(6f)
            horizontalLineToRelative(5f)
            verticalLineToRelative(-8f)
            horizontalLineToRelative(3f)
            lineTo(12f, 3f)
            lineTo(2f, 12f)
            horizontalLineToRelative(3f)
            verticalLineToRelative(8f)
            close()
        }
    }

    val HomeOutlined: ImageVector by lazy {
        shellIcon("Shell.HomeOutlined") {
            moveTo(12f, 5.69f)
            lineToRelative(5f, 4.5f)
            verticalLineTo(18f)
            horizontalLineToRelative(-2f)
            verticalLineToRelative(-6f)
            horizontalLineTo(9f)
            verticalLineToRelative(6f)
            horizontalLineTo(7f)
            verticalLineToRelative(-7.81f)
            lineToRelative(5f, -4.5f)
            moveTo(12f, 3f)
            lineTo(2f, 12f)
            horizontalLineToRelative(3f)
            verticalLineToRelative(8f)
            horizontalLineToRelative(6f)
            verticalLineToRelative(-6f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(6f)
            horizontalLineToRelative(6f)
            verticalLineToRelative(-8f)
            horizontalLineToRelative(3f)
            lineTo(12f, 3f)
            close()
        }
    }

    val FavoriteFilled: ImageVector by lazy {
        shellIcon("Shell.Favorite") {
            moveTo(12f, 21.35f)
            lineToRelative(-1.45f, -1.32f)
            curveTo(5.4f, 15.36f, 2f, 12.28f, 2f, 8.5f)
            curveTo(2f, 5.42f, 4.42f, 3f, 7.5f, 3f)
            curveToRelative(1.74f, 0f, 3.41f, 0.81f, 4.5f, 2.09f)
            curveTo(13.09f, 3.81f, 14.76f, 3f, 16.5f, 3f)
            curveTo(19.58f, 3f, 22f, 5.42f, 22f, 8.5f)
            curveToRelative(0f, 3.78f, -3.4f, 6.86f, -8.55f, 11.54f)
            lineTo(12f, 21.35f)
            close()
        }
    }

    val FavoriteOutlined: ImageVector by lazy {
        shellIcon("Shell.FavoriteBorder") {
            moveTo(16.5f, 3f)
            curveToRelative(-1.74f, 0f, -3.41f, 0.81f, -4.5f, 2.09f)
            curveTo(10.91f, 3.81f, 9.24f, 3f, 7.5f, 3f)
            curveTo(4.42f, 3f, 2f, 5.42f, 2f, 8.5f)
            curveToRelative(0f, 3.78f, 3.4f, 6.86f, 8.55f, 11.54f)
            lineTo(12f, 21.35f)
            lineToRelative(1.45f, -1.32f)
            curveTo(18.6f, 15.36f, 22f, 12.28f, 22f, 8.5f)
            curveTo(22f, 5.42f, 19.58f, 3f, 16.5f, 3f)
            close()
            moveToRelative(-4.4f, 15.55f)
            lineToRelative(-0.1f, 0.1f)
            lineToRelative(-0.1f, -0.1f)
            curveTo(7.14f, 14.24f, 4f, 11.39f, 4f, 8.5f)
            curveTo(4f, 6.5f, 5.5f, 5f, 7.5f, 5f)
            curveToRelative(1.54f, 0f, 3.04f, 0.99f, 3.57f, 2.36f)
            horizontalLineToRelative(1.87f)
            curveTo(13.46f, 5.99f, 14.96f, 5f, 16.5f, 5f)
            curveToRelative(2f, 0f, 3.5f, 1.5f, 3.5f, 3.5f)
            curveToRelative(0f, 2.89f, -3.14f, 5.74f, -7.9f, 10.05f)
            close()
        }
    }

    val PersonFilled: ImageVector by lazy {
        shellIcon("Shell.Person") {
            moveTo(12f, 12f)
            curveToRelative(2.21f, 0f, 4f, -1.79f, 4f, -4f)
            reflectiveCurveToRelative(-1.79f, -4f, -4f, -4f)
            reflectiveCurveToRelative(-4f, 1.79f, -4f, 4f)
            reflectiveCurveToRelative(1.79f, 4f, 4f, 4f)
            close()
            moveToRelative(0f, 2f)
            curveToRelative(-2.67f, 0f, -8f, 1.34f, -8f, 4f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(16f)
            verticalLineToRelative(-2f)
            curveToRelative(0f, -2.66f, -5.33f, -4f, -8f, -4f)
            close()
        }
    }

    val PersonOutlined: ImageVector by lazy {
        shellIcon("Shell.PersonOutline") {
            moveTo(12f, 5.9f)
            curveToRelative(1.16f, 0f, 2.1f, 0.94f, 2.1f, 2.1f)
            reflectiveCurveToRelative(-0.94f, 2.1f, -2.1f, 2.1f)
            reflectiveCurveTo(9.9f, 9.16f, 9.9f, 8f)
            reflectiveCurveToRelative(0.94f, -2.1f, 2.1f, -2.1f)
            moveToRelative(0f, 9f)
            curveToRelative(2.97f, 0f, 6.1f, 1.46f, 6.1f, 2.1f)
            verticalLineToRelative(1.1f)
            horizontalLineTo(5.9f)
            verticalLineTo(17f)
            curveToRelative(0f, -0.64f, 3.13f, -2.1f, 6.1f, -2.1f)
            moveTo(12f, 4f)
            curveTo(9.79f, 4f, 8f, 5.79f, 8f, 8f)
            reflectiveCurveToRelative(1.79f, 4f, 4f, 4f)
            reflectiveCurveToRelative(4f, -1.79f, 4f, -4f)
            reflectiveCurveToRelative(-1.79f, -4f, -4f, -4f)
            close()
            moveToRelative(0f, 9f)
            curveToRelative(-2.67f, 0f, -8f, 1.34f, -8f, 4f)
            verticalLineToRelative(3f)
            horizontalLineToRelative(16f)
            verticalLineToRelative(-3f)
            curveToRelative(0f, -2.66f, -5.33f, -4f, -8f, -4f)
            close()
        }
    }

    val Search: ImageVector by lazy {
        shellIcon("Shell.Search") {
            moveTo(15.5f, 14f)
            horizontalLineToRelative(-0.79f)
            lineToRelative(-0.28f, -0.27f)
            curveTo(15.41f, 12.59f, 16f, 11.11f, 16f, 9.5f)
            curveTo(16f, 5.91f, 13.09f, 3f, 9.5f, 3f)
            reflectiveCurveTo(3f, 5.91f, 3f, 9.5f)
            reflectiveCurveTo(5.91f, 16f, 9.5f, 16f)
            curveToRelative(1.61f, 0f, 3.09f, -0.59f, 4.23f, -1.57f)
            lineToRelative(0.27f, 0.28f)
            verticalLineToRelative(0.79f)
            lineToRelative(5f, 4.99f)
            lineTo(20.49f, 19f)
            lineToRelative(-4.99f, -5f)
            close()
            moveToRelative(-6f, 0f)
            curveTo(7.01f, 14f, 5f, 11.99f, 5f, 9.5f)
            reflectiveCurveTo(7.01f, 5f, 9.5f, 5f)
            reflectiveCurveTo(14f, 7.01f, 14f, 9.5f)
            reflectiveCurveTo(11.99f, 14f, 9.5f, 14f)
            close()
        }
    }

    private fun shellIcon(name: String, pathBuilder: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black), pathBuilder = pathBuilder)
        }.build()
}
