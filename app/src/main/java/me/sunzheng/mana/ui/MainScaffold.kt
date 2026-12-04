package me.sunzheng.mana.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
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
 * 原因：共享元素 `bangumi-cover-{id}` 的起始 bounds 记在 `SharedTransitionLayout` 的坐标空间里，
 * 一旦内容区在进入详情的第一帧因顶栏消失而整体上移，被记录到的起点就会比用户看到的封面位置
 * 高出一个顶栏高度（真机录屏实测 ~144px），进入方向会「先跳一下再飞」，返回方向也会落在
 * 目标位置上方同样的距离。把内边距下放到一级页后，一级页的布局与内容区坐标都不再随顶栏显隐变化。
 */
internal val LocalShellTabInsets = staticCompositionLocalOf { PaddingValues(0.dp) }

/**
 * 一级页是否绘制「顶栏 / 底栏替身」色块（见 [TabPage]）。
 *
 * - `true`（默认）：进入二级页时主壳立刻隐藏顶栏 / 底栏，来源一级页用与栏相同的底色补上这两条
 *   边距，避免浅色模式下露出一条「背景色空带」（历史 MANA-24 口径）；
 * - `false`：二级页**退场回到一级页**期间。此时一级顶栏 / 底栏要等退场结束才整页出现，若仍画
 *   替身，详情淡出时会先透出一条「空品牌条」——真机逐帧实测品牌条 +90ms 可见、标题 / 底栏要
 *   +322ms 才出，用户感知为「整页 chrome 不同步」。不画替身 ⇒ 退场结束前顶 / 底栏任何部分都不
 *   出现，退场结束再一次性出现。
 */
internal val LocalShellBarPlaceholdersVisible = staticCompositionLocalOf { true }

/**
 * 三栏模型：顺序固定为 首页 / 收藏 / 我的（架构 7.2），图标选中态实心、未选中态线性。
 */
internal enum class ShellTab(
    val route: String,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    Home(
        route = ManaRoutes.HOME,
        labelRes = R.string.compose_shell_tab_home,
        selectedIcon = ShellIcons.HomeFilled,
        unselectedIcon = ShellIcons.HomeOutlined,
    ),
    Favorites(
        route = ManaRoutes.FAVORITES,
        labelRes = R.string.title_activity_favorites,
        selectedIcon = ShellIcons.FavoriteFilled,
        unselectedIcon = ShellIcons.FavoriteOutlined,
    ),
    Profile(
        route = ManaRoutes.PROFILE,
        labelRes = R.string.compose_shell_tab_profile,
        selectedIcon = ShellIcons.PersonFilled,
        unselectedIcon = ShellIcons.PersonOutlined,
    ),
}

/**
 * 主壳顶栏 / 底栏是否显示（[MainScaffold] 的唯一判定口径）。
 *
 * 两个条件同时成立才显示：当前停留在一级页，且**没有任何二级页留在可见条目里**。
 *
 * 后半条是回退动效的关键：`NavController.visibleEntries` 会把「已出栈、但仍在跑
 * `popExitTransition`」的二级页条目以 `CREATED` 状态继续列在最前，转场结束才移除
 * （与 `NavHost` 组合目的地用的是同一个信号）。顶栏 / 底栏画在 `NavHost` 之上
 * （Material3 `Scaffold` 先摆放正文、再摆放 topBar / bottomBar），若按
 * `currentBackStackEntry` 在 pop 首帧就显示，就会盖在仍在淡出的详情内容上，形成
 * 「首页 Toolbar + 详情内容残留」的混合帧。用可见条目判断可让顶栏 / 底栏一直隐藏到退出
 * 转场结束，与进入方向（详情出现时才隐藏）对称。
 *
 * 抽成纯函数便于单元测试（`ShellChromeVisibilityTest`）。
 */
internal fun shouldShowShellChrome(
    currentRoute: String?,
    visibleRoutes: Collection<String?>,
): Boolean {
    if (ShellTab.entries.none { it.route == currentRoute }) return false
    return visibleRoutes.none { route -> ShellTab.entries.none { it.route == route } }
}

/**
 * 主壳：三栏（宽屏切 Rail）+ **同一个**统一顶栏实例 + 唯一 `NavHost` 的宿主。
 *
 * - 三个一级页的标题由 [ManaBrandTopAppBar] 直接展示、**与当前栏同帧切换**，高度 / 颜色 / 阴影 / 内边距
 *   不随页面变化（架构 7.3）；
 * - 切栏用 `popUpTo(当前栏){inclusive, saveState}` + `restoreState` + `launchSingleTop`：把当前栏
 *   自己也弹掉，任一时刻可见返回栈只剩一条一级页条目，返回不跨栏、直接交系统退出（TC-024 / TC-125）；
 *   各栏滚动位置与筛选 / 分页状态按自身路由保存 / 恢复（架构 7.2 / TC-021 / TC-034）。
 * - 门控路由（`login` / `host`）与二级页不显示三栏与一级顶栏；二级页**退出转场期间**也继续隐藏，
 *   直到它离开 `NavController.visibleEntries`（见 [shouldShowShellChrome]），避免 pop 混合帧。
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
    // `backStackEntry` 保留为 State：下面 `derivedStateOf` 内要读它的 `.value`，路由变化时结论
    // 才能跟着更新（若在这里解包成普通 val，会被 remember 生命周期捕获成旧值）。
    val backStackEntry = navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry.value?.destination?.route ?: startRoute
    val selectedTab = ShellTab.entries.firstOrNull { it.route == currentRoute }
    // 顶栏 / 底栏显隐必须与退出转场结束同步（见 [shouldShowShellChrome]）：
    // `visibleEntries` 在详情 popExitTransition 跑完前仍包含详情条目，因此顶栏 / 底栏会一直隐藏到
    // 详情淡出结束，不会出现「首页 Toolbar 已显示 + 详情内容残留」的混合帧。
    val visibleEntries = navController.visibleEntries.collectAsStateWithLifecycle()
    // 只把「是否显示」这个结论暴露给读取方：`visibleEntries` 在二级页进入 / 退场途中会多次发射，
    // 但多数发射不改变结论。`derivedStateOf` 直接读 State（不捕获当帧的普通 val），结论不变时
    // 不会触发重组；路由列表也只在可见条目变化时才重新映射，避免每次重组都新建临时 list。
    val showChrome by remember(startRoute) {
        derivedStateOf {
            shouldShowShellChrome(
                currentRoute = backStackEntry.value?.destination?.route ?: startRoute,
                visibleRoutes = visibleEntries.value.map { it.destination.route },
            )
        }
    }
    val density = LocalDensity.current
    // 顶栏 / 底栏的**实测**高度：它们只在一级页存在，进入二级页后不再上报，
    // 记录值就保持为「离开前」的尺寸，一级页（含正在退出的来源页）据此避让，
    // 共享元素起点 / 返回落点才不会因为顶栏消失而上移。
    // 注意不要用 Scaffold 内容 lambda 里的 innerPadding 写缓存：那段代码在布局阶段的子组合里，
    // 写入无法保证在转场首帧读到（真机实测会取到 0，来源页整体上移一个顶栏高度）。
    var topInset by remember { mutableStateOf(0.dp) }
    // 顶栏「完全展开」时的实测高度：顶栏布局高度 = 展开高度 + heightOffset（折叠时 heightOffset
    // 为负），任意滚动位置都能由这两者反推。二级页退场期间一级页按它提前布局，顶栏一次出现时
    // 内容不再二次位移。
    var expandedTopInset by remember { mutableStateOf(0.dp) }
    var bottomInset by remember { mutableStateOf(0.dp) }
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    // 「二级页正在退场、当前路由已回到一级页」：此刻 `showChrome` 仍为 false（详情 / 搜索还在
    // `visibleEntries` 里），直到退场结束才翻 true。这段是回退整页同步的关键：
    // - 一级页按「顶栏已展开」的最终布局提前落位（`layoutTopInset`），退场结束顶栏出现时内容不再
    //   二次位移；
    // - 不画栏替身（`LocalShellBarPlaceholdersVisible` = false），退场结束前不出现任何栏部件；
    // - 把 `heightOffset` 清零：详情 / 搜索页自身的滚动会经 nestedScroll 收掉隐藏中的一级顶栏，
    //   不重置会一直停在折叠态、标题与搜索图标不恢复。取舍：回退时顶栏按「展开」显示，不再保持
    //   列表滚动前的折叠态（与旧版返回后标题恢复一致）；列表滚动位置仍保留，之后下滚会重新折叠。
    val secondaryExitingOverTab = selectedTab != null && !showChrome
    LaunchedEffect(secondaryExitingOverTab) {
        if (secondaryExitingOverTab && expandedTopInset > 0.dp) {
            // 顶栏以展开态出现；同时把冻结高度对齐到展开高度，退场结束 `showChrome` 翻 true 的
            // 那一帧就不会因为 `topInset` 还是折叠值而让内容先回跳、下一帧再落回。
            scrollBehavior.state.heightOffset = 0f
            topInset = expandedTopInset
        }
    }
    // N1：gate 页（login / host）没有 shell 顶栏，但它的 verticalScroll 仍会把 nested scroll
    // 传给 shell 的 enterAlwaysScrollBehavior，把隐藏中的 topBar offset 收起；登录成功回到
    // 一级页时顶栏就会保持收起。只在「gate → 一级页」时复位展开，不改变 tab 互切 / 详情返回
    // 时既有的顶栏状态（MANA-31）。
    var previousRoute by remember { mutableStateOf(currentRoute) }
    LaunchedEffect(currentRoute) {
        val cameFromGate =
            previousRoute == ManaRoutes.LOGIN || previousRoute == ManaRoutes.HOST
        if (selectedTab != null && cameFromGate) {
            scrollBehavior.state.heightOffset = 0f
        }
        previousRoute = currentRoute
    }
    val context = LocalContext.current
    val tabViewModelOwner = remember(context) { context.findHostActivity() }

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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // WindowWidthSizeClass.Medium = 600dp；不额外引入 material3-window-size-class 依赖。
        val isWide = maxWidth >= 600.dp
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            // 系统栏 inset 由顶栏 / 底栏 / 门控页各自的组件处理，这里不再重复叠加。
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (showChrome) {
                    ManaBrandTopAppBar(
                        title = stringResource(selectedTab?.labelRes ?: R.string.app_name),
                        modifier = Modifier.testTag(ShellTestTags.TOP_BAR),
                        primaryAction = if (currentRoute == ManaRoutes.HOME) {
                            {
                                IconButton(
                                    onClick = {
                                        navController.navigate(ManaRoutes.searchRoute())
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
                        scrollBehavior = scrollBehavior,
                        // 折叠过程中高度连续变化，逐帧记录；离开一级页后不再上报，记录值即冻结。
                        // 同时由「当前高度 − heightOffset」反推完全展开高度，供二级页退场期间
                        // 一级页提前按展开态布局（顶栏一次出现时内容不再二次位移）。
                        onSizeChanged = {
                            topInset = with(density) { it.height.toDp() }
                            expandedTopInset = with(density) {
                                (it.height - scrollBehavior.state.heightOffset).toDp()
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (showChrome && !isWide) {
                    NavigationBar(
                        modifier = Modifier
                            .testTag(ShellTestTags.NAV_BAR)
                            .onSizeChanged { bottomInset = with(density) { it.height.toDp() } },
                    ) {
                        ShellTab.entries.forEach { tab ->
                            val selected = tab.route == currentRoute
                            NavigationBarItem(
                                modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                                selected = selected,
                                onClick = { if (!selected) navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) {
                                            tab.selectedIcon
                                        } else {
                                            tab.unselectedIcon
                                        },
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(text = stringResource(tab.labelRes)) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            // 内容区不消费 Scaffold 的内边距（始终整屏），把「有栏时」的内边距留给一级页自己用：
            // 这样进入二级页、顶栏 / 底栏消失时，来源页的布局与共享元素坐标都不会跳变。
            // 内边距取顶栏 / 底栏的实测记录值（离开一级页后冻结）；记录值尚未产生时用当帧的
            // Scaffold 内边距兜底，避免一级页首帧少一次避让。
            // 二级页退场期间直接用「展开态」高度：一级页提前落在最终布局，退场结束顶栏一次出现时
            // 内容不再位移（折叠态返回时内边距会从折叠高度切到展开高度，不能等顶栏出现后才切）。
            val layoutTopInset = if (secondaryExitingOverTab && expandedTopInset > 0.dp) {
                expandedTopInset
            } else {
                topInset
            }
            val tabInsets = PaddingValues(
                top = if (layoutTopInset > 0.dp) layoutTopInset else innerPadding.calculateTopPadding(),
                bottom = if (isWide || bottomInset <= 0.dp) {
                    innerPadding.calculateBottomPadding()
                } else {
                    bottomInset
                },
            )
            Row(
                modifier = Modifier.fillMaxSize(),
            ) {
                if (showChrome && isWide) {
                    NavigationRail(
                        modifier = Modifier
                            .padding(top = tabInsets.calculateTopPadding())
                            .testTag(ShellTestTags.NAV_RAIL),
                    ) {
                        ShellTab.entries.forEach { tab ->
                            val selected = tab.route == currentRoute
                            NavigationRailItem(
                                modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                                selected = selected,
                                onClick = { if (!selected) navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) {
                                            tab.selectedIcon
                                        } else {
                                            tab.unselectedIcon
                                        },
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(text = stringResource(tab.labelRes)) },
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        // 快速切栏时先铺底，避免 NavHost 内容交接瞬间透出白/黑帧。
                        .background(MaterialTheme.colorScheme.background)
                        .testTag(ShellTestTags.CONTENT),
                ) {
                    CompositionLocalProvider(
                        LocalTabViewModelStoreOwner provides tabViewModelOwner,
                        LocalTabCurrentRoute provides currentRoute,
                        LocalShellTabInsets provides tabInsets,
                        LocalShellBarPlaceholdersVisible provides !secondaryExitingOverTab,
                    ) {
                        navHostContent(navController)
                    }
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
