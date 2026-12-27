package me.sunzheng.mana.ui

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 壳层 chrome 的纯 JVM 单测（MANA-41）。
 *
 * [shouldComposeShellChrome] 验证「一级页可见期间 chrome 留在页面栈之下」：
 * - 当前是一级页 → 组合（回退首帧就靠这条把 chrome 铺在详情之下）；
 * - 二级页仍在转场、一级页还在 `visibleEntries` → 组合（来源页淡出期间顶部不能出空带）；
 * - 二级页成为唯一可见条目 / 门控页 / 空路由 → 不组合。
 *
 * [shellChromeTabRoute] 验证「栏内容按可见的一级页派生」：进入二级页的淡入期间 currentRoute 已是
 * 详情，标题 / 搜索 / 底栏选中态仍须显示来源一级页（CR-01）。
 *
 * [shellChromeInteractive] 验证转场期「点击穿透」闸门：可见返回栈里只要有二级页，壳层栏即使仍画在
 * 页面栈之下也必须拒绝点击；二级页彻底离开后才恢复可交互（CR-04）。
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
    fun chromeContentFollowsCurrentTabWhenAlreadyPrimary() {
        assertEquals(
            ManaRoutes.HOME,
            shellChromeTabRoute(ManaRoutes.HOME, listOf(ManaRoutes.HOME), tabRoutes),
        )
        assertEquals(
            ManaRoutes.PROFILE,
            shellChromeTabRoute(ManaRoutes.PROFILE, emptyList(), tabRoutes),
        )
    }

    @Test
    fun enteringDetailKeepsSourceTabForChromeContent() {
        // 进入详情 300ms 淡入期间：currentRoute 已是详情，但栏仍被逐渐盖住，
        // 标题 / 搜索 / 底栏选中态必须继续显示来源一级页（否则会看到 "Mana"、搜索消失、三项全未选中）。
        assertEquals(
            ManaRoutes.HOME,
            shellChromeTabRoute(
                currentRoute = ManaRoutes.detailRoute("1"),
                visibleRoutes = listOf(ManaRoutes.detailRoute("1"), ManaRoutes.HOME),
                tabRoutes = tabRoutes,
            ),
        )
        assertEquals(
            ManaRoutes.FAVORITES,
            shellChromeTabRoute(
                currentRoute = ManaRoutes.SEARCH,
                visibleRoutes = listOf(ManaRoutes.SEARCH, ManaRoutes.FAVORITES),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun secondaryPageAloneHasNoChromeContent() {
        // 二级页完全覆盖后 chrome 通常已退出组合；此时没有可显示的一级页内容。
        assertNull(
            shellChromeTabRoute(
                currentRoute = ManaRoutes.detailRoute("1"),
                visibleRoutes = listOf(ManaRoutes.detailRoute("1")),
                tabRoutes = tabRoutes,
            ),
        )
        assertNull(
            shellChromeTabRoute(
                currentRoute = ManaRoutes.LOGIN,
                visibleRoutes = listOf(null, ManaRoutes.LOGIN),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun chromeContentSkipsNullRoutes() {
        assertEquals(
            ManaRoutes.HOME,
            shellChromeTabRoute(
                currentRoute = null,
                visibleRoutes = listOf(null, ManaRoutes.HOME),
                tabRoutes = tabRoutes,
            ),
        )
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

    @Test
    fun secondaryPageInVisibleRoutesBlocksChromeClicks() {
        // 二级页转场期间（详情 / 搜索 / 反馈仍在 visibleEntries）壳层栏虽可见，但必须拦截点击穿透。
        listOf(
            ManaRoutes.detailRoute("1"),
            ManaRoutes.SEARCH,
            ManaRoutes.FEEDBACK,
        ).forEach { secondary ->
            assertFalse(
                "secondary=$secondary 时壳层栏不应可交互",
                shellChromeInteractive(
                    visibleRoutes = listOf(secondary, ManaRoutes.HOME),
                    tabRoutes = tabRoutes,
                ),
            )
        }
    }

    @Test
    fun chromeIsInteractiveWhenOnlyTabsAreVisible() {
        assertTrue(shellChromeInteractive(listOf(ManaRoutes.HOME), tabRoutes))
        assertTrue(
            shellChromeInteractive(
                listOf(ManaRoutes.HOME, ManaRoutes.FAVORITES),
                tabRoutes,
            ),
        )
    }

    @Test
    fun emptyVisibleEntriesLeaveChromeInteractive() {
        // 冷启动首帧 visibleEntries 可能为空：没有二级页，壳层栏可交互。
        assertTrue(shellChromeInteractive(emptyList(), tabRoutes))
    }

    @Test
    fun nullRoutesDoNotBlockChromeWhileGateRoutesDo() {
        // NavGraph 条目的 route 为 null，不算二级页；门控页（login / host）不是一级页，闸门关闭。
        assertTrue(
            shellChromeInteractive(
                visibleRoutes = listOf(null, ManaRoutes.HOME),
                tabRoutes = tabRoutes,
            ),
        )
        assertFalse(
            shellChromeInteractive(
                visibleRoutes = listOf(ManaRoutes.LOGIN, ManaRoutes.HOST),
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun computeShellTabInsetsUsesFallbackAndIgnoresStartOnNarrowScreen() {
        val insets = computeShellTabInsets(
            isWide = false,
            topInset = 0.dp,
            bottomInset = 0.dp,
            startInset = 88.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 80.dp,
        )

        assertEquals(0.dp, insets.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, insets.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(96.dp, insets.calculateTopPadding())
        assertEquals(104.dp, insets.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsUsesMeasuredTopAndBottomOnNarrowScreen() {
        val insets = computeShellTabInsets(
            isWide = false,
            topInset = 72.dp,
            bottomInset = 92.dp,
            startInset = 88.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 80.dp,
        )

        assertEquals(0.dp, insets.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, insets.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(72.dp, insets.calculateTopPadding())
        assertEquals(92.dp, insets.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsUsesExpandedStartFallbackOnWideFirstFrame() {
        val insets = computeShellTabInsets(
            isWide = true,
            topInset = 0.dp,
            bottomInset = 92.dp,
            startInset = 0.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 84.dp,
        )

        assertEquals(84.dp, insets.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(84.dp, insets.calculateRightPadding(LayoutDirection.Rtl))
        assertEquals(0.dp, insets.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(96.dp, insets.calculateTopPadding())
        assertEquals(0.dp, insets.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsUsesMeasuredStartAndDropsBottomOnWideScreen() {
        val insets = computeShellTabInsets(
            isWide = true,
            topInset = 68.dp,
            bottomInset = 92.dp,
            startInset = 88.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 84.dp,
        )

        assertEquals(88.dp, insets.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(88.dp, insets.calculateRightPadding(LayoutDirection.Rtl))
        assertEquals(0.dp, insets.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(68.dp, insets.calculateTopPadding())
        assertEquals(0.dp, insets.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsHiddenWithZeroNavBarDoesNotFallbackToExpandedBottom() {
        val insets = computeShellTabInsets(
            isWide = false,
            topInset = 72.dp,
            bottomInset = 80.dp,
            startInset = 0.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 80.dp,
            expandedStartInset = 80.dp,
            navBarInset = 0.dp,
            bottomBarHideProgress = 1f,
        )

        assertEquals(0.dp, insets.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsInterpolatesBottomWithNavBarInsetOnNarrowScreen() {
        val halfHidden = computeShellTabInsets(
            isWide = false,
            topInset = 72.dp,
            bottomInset = 104.dp,
            startInset = 0.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 80.dp,
            navBarInset = 24.dp,
            bottomBarHideProgress = 0.5f,
        )
        val hidden = computeShellTabInsets(
            isWide = false,
            topInset = 72.dp,
            bottomInset = 0.dp,
            startInset = 0.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 80.dp,
            navBarInset = 24.dp,
            bottomBarHideProgress = 1f,
        )

        assertEquals(64.dp, halfHidden.calculateBottomPadding())
        assertEquals(24.dp, hidden.calculateBottomPadding())
    }

    @Test
    fun computeShellTabInsetsKeepsBottomZeroOnWideScreenRegardlessOfHideProgress() {
        val insets = computeShellTabInsets(
            isWide = true,
            topInset = 68.dp,
            bottomInset = 104.dp,
            startInset = 88.dp,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 84.dp,
            navBarInset = 24.dp,
            bottomBarHideProgress = 0.5f,
        )

        assertEquals(0.dp, insets.calculateBottomPadding())
    }

    @Test
    fun shellTabInsetsStateHandlesNarrowFallbackMeasuredAndWideSwitchWithStableReference() {
        val state = ShellTabInsetsState(
            isWide = false,
            expandedTopInset = 96.dp,
            expandedBottomInset = 104.dp,
            expandedStartInset = 84.dp,
        )
        val initialRef = state

        // Narrow screen first-frame fallback.
        assertEquals(0.dp, state.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, state.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(96.dp, state.calculateTopPadding())
        assertEquals(104.dp, state.calculateBottomPadding())

        // Narrow screen measured takeover keeps exact instance reference.
        state.topInset = 72.dp
        state.bottomInset = 92.dp
        state.startInset = 88.dp
        assertSame(initialRef, state)
        assertEquals(0.dp, state.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(72.dp, state.calculateTopPadding())
        assertEquals(92.dp, state.calculateBottomPadding())

        // Wide screen switch uses measured start (LTR/RTL) and drops bottom padding.
        state.isWide = true
        assertSame(initialRef, state)
        assertEquals(88.dp, state.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, state.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, state.calculateLeftPadding(LayoutDirection.Rtl))
        assertEquals(88.dp, state.calculateRightPadding(LayoutDirection.Rtl))
        assertEquals(72.dp, state.calculateTopPadding())
        assertEquals(0.dp, state.calculateBottomPadding())

        // Wide screen fallback when startInset is cleared.
        state.startInset = 0.dp
        assertEquals(84.dp, state.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(84.dp, state.calculateRightPadding(LayoutDirection.Rtl))

        // Top inset updates during collapse/expand keep reference identity.
        state.topInset = 24.dp
        assertSame(initialRef, state)
        assertEquals(24.dp, state.calculateTopPadding())

        // Switching back to narrow screen restores bottom inset and clears start inset.
        state.isWide = false
        assertEquals(0.dp, state.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(92.dp, state.calculateBottomPadding())
    }

    @Test
    fun shellTabInsetsStateDerivesCurrentTopAndOverlapFromHeightOffset() {
        var heightOffsetPx = 0f
        val density = Density(density = 2f)
        val state = ShellTabInsetsState(
            isWide = false,
            collapsedTopInset = 24.dp,
            expandedTopInset = 88.dp,
            expandedBottomInset = 80.dp,
            topHeightOffsetPxProvider = { heightOffsetPx },
        ).apply {
            this.density = density.density
        }
        val initialRef = state

        // Expanded state (heightOffset = 0): full 64dp (128px) overlap.
        assertEquals(48, state.collapsedTopPx(density))
        assertEquals(176, state.expandedTopPx(density))
        assertEquals(176, state.currentTopPx(density))
        assertEquals(128, state.topExpandOverlapPx(density))
        assertEquals(88.dp, state.calculateTopPadding())

        // Half collapsed (heightOffset = -64px = -32dp): overlap halves with same instance.
        heightOffsetPx = -64f
        assertSame(initialRef, state)
        assertEquals(112, state.currentTopPx(density))
        assertEquals(64, state.topExpandOverlapPx(density))
        assertEquals(56.dp, state.calculateTopPadding())

        // Fully collapsed and over-collapsed clamp cleanly to collapsedTopInset.
        heightOffsetPx = -128f
        assertEquals(48, state.currentTopPx(density))
        assertEquals(0, state.topExpandOverlapPx(density))
        assertEquals(24.dp, state.calculateTopPadding())

        heightOffsetPx = -200f
        assertEquals(48, state.currentTopPx(density))
        assertEquals(0, state.topExpandOverlapPx(density))
        assertEquals(24.dp, state.calculateTopPadding())

        // Positive offset clamps cleanly to expanded top height.
        heightOffsetPx = 20f
        assertEquals(176, state.currentTopPx(density))
        assertEquals(128, state.topExpandOverlapPx(density))
        assertEquals(88.dp, state.calculateTopPadding())

        // Calibrated expanded height (topInset) overrides fallback.
        heightOffsetPx = -20f
        state.topInset = 92.dp
        assertEquals(184, state.expandedTopPx(density))
        assertEquals(164, state.currentTopPx(density))
        assertEquals(116, state.topExpandOverlapPx(density))
        assertEquals(82.dp, state.calculateTopPadding())
    }

    @Test
    fun shellTabInsetsStateInterpolatesBottomBarHideProgressWithStableReference() {
        var hideProgress = 0f
        val state = ShellTabInsetsState(
            isWide = false,
            bottomInset = 104.dp,
            expandedBottomInset = 104.dp,
            navBarInset = 24.dp,
            bottomBarHideProgressProvider = { hideProgress },
        )
        val initialRef = state

        assertEquals(104.dp, state.calculateBottomPadding())

        hideProgress = 0.5f
        assertSame(initialRef, state)
        assertEquals(64.dp, state.calculateBottomPadding())

        hideProgress = 1f
        assertSame(initialRef, state)
        assertEquals(24.dp, state.calculateBottomPadding())

        state.navBarInset = 0.dp
        assertEquals(0.dp, state.calculateBottomPadding())

        state.isWide = true
        hideProgress = 0.5f
        assertEquals(0.dp, state.calculateBottomPadding())
    }
}
