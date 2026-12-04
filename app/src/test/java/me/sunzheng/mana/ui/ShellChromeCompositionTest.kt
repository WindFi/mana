package me.sunzheng.mana.ui

import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 壳层 chrome 组合条件（[shouldComposeShellChrome]）的纯 JVM 单测。
 *
 * 只验证「一级页可见期间 chrome 留在页面栈之下」这一条不变量（MANA-41）：
 * - 当前是一级页 → 组合（回退首帧就靠这条把 chrome 铺在详情之下）；
 * - 二级页仍在转场、一级页还在 `visibleEntries` → 组合（来源页淡出期间顶部不能出空带）；
 * - 二级页成为唯一可见条目 / 门控页 / 空路由 → 不组合。
 */
class ShellChromeCompositionTest {

    private val tabRoutes = listOf(ManaRoutes.HOME, ManaRoutes.FAVORITES, ManaRoutes.PROFILE)
    private val detailRoute = ManaRoutes.detailRoute("1")

    @Test
    fun currentTabComposesChromeEvenBeforeVisibleEntriesArrive() {
        // 冷启动首帧 visibleEntries 可能还是空列表；当前路由已是一级页，chrome 必须直接组合。
        assertTrue(
            shouldComposeShellChrome(
                currentRoute = ManaRoutes.HOME,
                visibleRoutes = emptyList(),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun secondaryPageKeepsChromeWhileSourceTabIsStillVisible() {
        // 详情退场 / 进入的 300ms 里，来源一级页仍在 visibleEntries：chrome 留在页面栈之下，
        // 由二级页自己的 alpha 一起揭示 / 盖住。
        assertTrue(
            shouldComposeShellChrome(
                currentRoute = detailRoute,
                visibleRoutes = listOf(detailRoute, ManaRoutes.HOME),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun secondaryPageAloneDropsChrome() {
        // 二级页完全覆盖后 chrome 退出组合：不可见，也不会留下能点到的隐形栏。
        assertFalse(
            shouldComposeShellChrome(
                currentRoute = detailRoute,
                visibleRoutes = listOf(detailRoute),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun everyTabRouteCountsAsShellHost() {
        listOf(ManaRoutes.FAVORITES, ManaRoutes.PROFILE).forEach { route ->
            assertTrue(
                shouldComposeShellChrome(
                    currentRoute = route,
                    visibleRoutes = listOf(route),
                    tabRoutes = tabRoutes,
                ),
            )
        }
    }

    @Test
    fun gateAndSecondaryRoutesNeverComposeChrome() {
        listOf(
            ManaRoutes.LOGIN to listOf(ManaRoutes.LOGIN, ManaRoutes.HOST),
            ManaRoutes.HOST to listOf(ManaRoutes.HOST),
            ManaRoutes.SEARCH to listOf(ManaRoutes.SEARCH, ManaRoutes.FEEDBACK),
        ).forEach { (current, visible) ->
            assertFalse(
                "route=$current 不应组合壳层 chrome",
                shouldComposeShellChrome(current, visible, tabRoutes),
            )
        }
    }

    @Test
    fun nullRoutesAreIgnored() {
        // NavGraph 条目的 route 可能为 null，不能当成一级页。
        assertFalse(
            shouldComposeShellChrome(
                currentRoute = null,
                visibleRoutes = listOf(null, null),
                tabRoutes = tabRoutes,
            ),
        )
        assertTrue(
            shouldComposeShellChrome(
                currentRoute = null,
                visibleRoutes = listOf(null, ManaRoutes.HOME),
                tabRoutes = tabRoutes,
            ),
        )
    }
}
