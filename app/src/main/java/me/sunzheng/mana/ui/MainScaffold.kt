package me.sunzheng.mana.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.components.ManaTopAppBar
import me.sunzheng.mana.ui.navigation.ManaNavHost
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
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
 * 主壳：三栏（宽屏切 Rail）+ **同一个**统一顶栏实例 + 唯一 `NavHost` 的宿主。
 *
 * - 三个一级页的标题由 [ManaTopAppBar] 的 `AnimatedContent` 过渡，高度 / 颜色 / 阴影 / 内边距
 *   不随页面变化（架构 7.3）；
 * - 切栏用 `popUpTo(startDestination){saveState}` + `restoreState` + `launchSingleTop`，
 *   保证三栏各自独立回退栈与滚动位置（架构 7.2）；
 * - 门控路由（`login` / `host`）与二级页不显示三栏与一级顶栏。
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
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val context = LocalContext.current
    val tabViewModelOwner = remember(context) { context.findHostActivity() }

    // 三栏访问历史只记录一级页；登录前的 HOST/LOGIN 不进入这里。
    val initialTab = ShellTab.entries.firstOrNull { it.route == startRoute }?.route
        ?: ManaRoutes.HOME
    val tabHistory = remember { mutableStateListOf(initialTab) }

    fun navigateToTab(route: String) {
        // 已在返回栈中：弹回原实例，保留滚动/筛选状态，不再创建重复条目。
        if (navController.popBackStack(route, inclusive = false, saveState = true)) {
            return
        }
        navController.navigate(route) {
            // 不要用 graph.startDestination：登录后根是 HOME，graph 根仍是 HOST。
            popUpTo(ManaRoutes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun selectTab(route: String) {
        if (ShellTab.entries.none { it.route == route }) return
        if (route == navController.currentDestination?.route) return
        if (tabHistory.lastOrNull() != route) {
            tabHistory.add(route)
        }
        navigateToTab(route)
    }

    fun handleTabBack() {
        if (tabHistory.size <= 1) return
        tabHistory.removeAt(tabHistory.lastIndex)
        navigateToTab(tabHistory.last())
    }

    val tabBackHandler: (() -> Unit)? =
        if (showChrome && tabHistory.size > 1) ::handleTabBack else null

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // WindowWidthSizeClass.Medium = 600dp；不额外引入 material3-window-size-class 依赖。
        val isWide = maxWidth >= 600.dp
        val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        // TC-022 / TC-120：顶栏与状态栏区域使用和整页同一个主题进度插值出的品牌色。
        val topBarSurface = LocalManaBrandContainerColor.current
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            // 系统栏 inset 由顶栏 / 底栏 / 门控页各自的组件处理，这里不再重复叠加。
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (showChrome) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = statusBarTop)
                            .background(topBarSurface),
                    ) {
                        ManaTopAppBar(
                            title = stringResource(selectedTab?.labelRes ?: R.string.app_name),
                            modifier = Modifier.testTag(ShellTestTags.TOP_BAR),
                            brandContainer = true,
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
                        )
                    }
                }
            },
            bottomBar = {
                if (showChrome && !isWide) {
                    NavigationBar(modifier = Modifier.testTag(ShellTestTags.NAV_BAR)) {
                        ShellTab.entries.forEach { tab ->
                            val selected = tab.route == currentRoute
                            NavigationBarItem(
                                modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                                selected = selected,
                                onClick = { if (!selected) selectTab(tab.route) },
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
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (showChrome && isWide) {
                    NavigationRail(modifier = Modifier.testTag(ShellTestTags.NAV_RAIL)) {
                        ShellTab.entries.forEach { tab ->
                            val selected = tab.route == currentRoute
                            NavigationRailItem(
                                modifier = Modifier.testTag(ShellTestTags.navItem(tab.route)),
                                selected = selected,
                                onClick = { if (!selected) selectTab(tab.route) },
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
                        LocalTabBackHandler provides tabBackHandler,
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
