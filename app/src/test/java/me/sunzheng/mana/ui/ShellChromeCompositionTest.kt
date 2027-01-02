package me.sunzheng.mana.ui

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import me.sunzheng.mana.ui.components.manaImageSemantics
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

    @Test
    fun shellTabInsetsStateDerivesBottomPxOverlapAndExtraDpAcrossProgressAndModes() {
        var hideProgress = 0f
        val density = Density(density = 2f)
        val state = ShellTabInsetsState(
            isWide = false,
            bottomInset = 0.dp,
            expandedBottomInset = 104.dp,
            navBarInset = 24.dp,
            bottomBarHideProgressProvider = { hideProgress },
        )
        val initialRef = state

        // Narrow fallback (shown = 104dp = 208px, navBar = 24dp = 48px, extra = 80dp = 160px).
        assertEquals(48, state.collapsedBottomPx(density))
        assertEquals(208, state.shownBottomPx(density))
        assertEquals(208, state.currentBottomPx(density))
        assertEquals(160, state.bottomBarOverlapPx(density))
        assertEquals(80.dp, state.shownBottomBarExtraDp())

        // Measured bottomInset overrides fallback without changing identity.
        state.bottomInset = 100.dp
        assertSame(initialRef, state)
        assertEquals(200, state.shownBottomPx(density))
        assertEquals(200, state.currentBottomPx(density))
        assertEquals(152, state.bottomBarOverlapPx(density))
        assertEquals(76.dp, state.shownBottomBarExtraDp())

        // Half hidden: currentBottomPx = 124px, overlap = 76px; shownBottomBarExtraDp stays constant.
        hideProgress = 0.5f
        assertSame(initialRef, state)
        assertEquals(124, state.currentBottomPx(density))
        assertEquals(76, state.bottomBarOverlapPx(density))
        assertEquals(76.dp, state.shownBottomBarExtraDp())

        // Fully hidden and out-of-range progress clamp cleanly.
        hideProgress = 1f
        assertEquals(48, state.currentBottomPx(density))
        assertEquals(0, state.bottomBarOverlapPx(density))
        assertEquals(76.dp, state.shownBottomBarExtraDp())

        hideProgress = 1.5f
        assertEquals(48, state.currentBottomPx(density))
        assertEquals(0, state.bottomBarOverlapPx(density))

        hideProgress = -0.5f
        assertEquals(200, state.currentBottomPx(density))
        assertEquals(152, state.bottomBarOverlapPx(density))

        // Zero navBarInset collapses cleanly to 0px.
        state.navBarInset = 0.dp
        hideProgress = 1f
        assertEquals(0, state.collapsedBottomPx(density))
        assertEquals(0, state.currentBottomPx(density))
        assertEquals(0, state.bottomBarOverlapPx(density))
        assertEquals(100.dp, state.shownBottomBarExtraDp())

        // Bottom inset smaller than navBarInset clamps cleanly to collapsedBottomPx / 0.dp extra.
        state.navBarInset = 32.dp
        state.bottomInset = 16.dp
        hideProgress = 0f
        assertEquals(64, state.collapsedBottomPx(density))
        assertEquals(64, state.shownBottomPx(density))
        assertEquals(64, state.currentBottomPx(density))
        assertEquals(0, state.bottomBarOverlapPx(density))
        assertEquals(0.dp, state.shownBottomBarExtraDp())

        // Wide mode drops all bottom measurements and extra padding.
        state.isWide = true
        state.bottomInset = 104.dp
        hideProgress = 0.3f
        assertEquals(0, state.collapsedBottomPx(density))
        assertEquals(0, state.shownBottomPx(density))
        assertEquals(0, state.currentBottomPx(density))
        assertEquals(0, state.bottomBarOverlapPx(density))
        assertEquals(0.dp, state.shownBottomBarExtraDp())
    }

    @Test
    fun shellTabInsetsStateDiscreteBottomPxSwitchesOnlyOnSettledShown() {
        var hideProgress = 0f
        var settledShown = true
        val density = Density(density = 2f)
        val state = ShellTabInsetsState(
            isWide = false,
            bottomInset = 104.dp,
            expandedBottomInset = 104.dp,
            navBarInset = 24.dp,
            bottomBarHideProgressProvider = { hideProgress },
            bottomBarSettledShownProvider = { settledShown },
        )

        // Settled shown reserves full bottom bar height (208px) for click pass-through.
        assertTrue(state.isBottomBarSettledShown())
        assertEquals(208, state.discreteBottomPx(density))
        assertEquals(208, state.currentBottomPx(density))

        // Start hiding (progress still 0f): discrete inset drops once to collapsedBottomPx (48px),
        // while currentBottomPx stays at 208px so draw-phase clipping stays seamless.
        settledShown = false
        assertFalse(state.isBottomBarSettledShown())
        assertEquals(48, state.discreteBottomPx(density))
        assertEquals(208, state.currentBottomPx(density))

        // Mid-animation hide/reveal keeps discrete inset constant at 48px.
        hideProgress = 0.5f
        assertEquals(48, state.discreteBottomPx(density))
        assertEquals(128, state.currentBottomPx(density))
        hideProgress = 1f
        assertEquals(48, state.discreteBottomPx(density))
        assertEquals(48, state.currentBottomPx(density))
        hideProgress = 0.06f
        assertEquals(48, state.discreteBottomPx(density))

        // Settled back at shown restores 208px once.
        hideProgress = 0.04f
        settledShown = true
        assertTrue(state.isBottomBarSettledShown())
        assertEquals(208, state.discreteBottomPx(density))

        // Wide layout always reports settled shown with 0px bottom reservation.
        state.isWide = true
        settledShown = false
        assertTrue(state.isBottomBarSettledShown())
        assertEquals(0, state.discreteBottomPx(density))
    }

    @Test
    fun shellTabInsetsStateDefaultSettledShownFollowsThresholdBoundary() {
        var hideProgress = 0f
        val density = Density(density = 2f)
        val state = ShellTabInsetsState(
            isWide = false,
            bottomInset = 100.dp,
            expandedBottomInset = 100.dp,
            navBarInset = 20.dp,
            bottomBarHideProgressProvider = { hideProgress },
        )

        assertTrue(state.isBottomBarSettledShown())
        assertEquals(200, state.discreteBottomPx(density))

        hideProgress = 0.05f
        assertTrue(state.isBottomBarSettledShown())
        assertEquals(200, state.discreteBottomPx(density))

        hideProgress = 0.051f
        assertFalse(state.isBottomBarSettledShown())
        assertEquals(40, state.discreteBottomPx(density))

        state.navBarInset = 0.dp
        assertEquals(0, state.discreteBottomPx(density))
    }

    @Test
    fun shellTabInsetsStateIsTopBarSettledCollapsedFollowsLimitAndEpsilon() {
        val offsetPx = mutableFloatStateOf(0f)
        val limitPx = mutableFloatStateOf(0f)
        val state = ShellTabInsetsState(
            isWide = false,
            collapsedTopInset = 24.dp,
            expandedTopInset = 88.dp,
            topHeightOffsetPxProvider = { offsetPx.floatValue },
            topHeightOffsetLimitPxProvider = { limitPx.floatValue },
        )

        // Zero or uninitialized limit never reports collapsed.
        assertFalse(state.isTopBarSettledCollapsed())
        offsetPx.floatValue = -10f
        assertFalse(state.isTopBarSettledCollapsed())

        // Expanded and mid-collapse remain false.
        limitPx.floatValue = -160f
        offsetPx.floatValue = 0f
        assertFalse(state.isTopBarSettledCollapsed())
        offsetPx.floatValue = -80f
        assertFalse(state.isTopBarSettledCollapsed())
        offsetPx.floatValue = -159.4f
        assertFalse(state.isTopBarSettledCollapsed())

        // Exact epsilon boundary and beyond report settled collapsed.
        offsetPx.floatValue = -159.5f
        assertTrue(state.isTopBarSettledCollapsed())
        offsetPx.floatValue = -160f
        assertTrue(state.isTopBarSettledCollapsed())
        offsetPx.floatValue = -200f
        assertTrue(state.isTopBarSettledCollapsed())

        // Starting to expand immediately exits settled collapsed.
        offsetPx.floatValue = -159f
        assertFalse(state.isTopBarSettledCollapsed())

        // Swapping provider lambdas updates the derived state cleanly.
        val replacementOffset = mutableFloatStateOf(-128f)
        val replacementLimit = mutableFloatStateOf(-128f)
        state.topHeightOffsetPx = { replacementOffset.floatValue }
        state.topHeightOffsetLimitPx = { replacementLimit.floatValue }
        assertTrue(state.isTopBarSettledCollapsed())
        replacementOffset.floatValue = -120f
        assertFalse(state.isTopBarSettledCollapsed())
    }

    @Test
    fun manaImageSemanticsAttachesRoleAndDescriptionOnlyWhenNonNull() {
        assertSame(Modifier, Modifier.manaImageSemantics(null))

        val described = Modifier.manaImageSemantics("Cover art")
        val semanticsModifier = described.foldIn<SemanticsModifier?>(null) { acc, element ->
            acc ?: (element as? SemanticsModifier)
        }
        val config = requireNotNull(semanticsModifier).semanticsConfiguration
        assertEquals(listOf("Cover art"), config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Image, config.getOrNull(SemanticsProperties.Role))
    }

    @Test
    fun computeTabPageLayoutMetricsReservesBottomBarWithoutCenterShift() {
        // Pixel 6 Pro 1440x3120 reference dimensions: status bar 127px, nav bar 84px, bottom bar 364px.
        val shown = computeTabPageLayoutMetrics(
            maxHeightPx = 3120,
            minHeightPx = 0,
            collapsedTopPx = 127,
            collapsedBottomPx = 84,
            discreteBottomPx = 364,
        )
        assertEquals(2909, shown.contentHeightPx)
        assertEquals(2756, shown.visibleHeightPx)
        assertEquals(127, shown.placeTopPx)
        assertEquals(0, shown.apparentCenterOffsetPx)

        val hidden = computeTabPageLayoutMetrics(
            maxHeightPx = 3120,
            minHeightPx = 0,
            collapsedTopPx = 127,
            collapsedBottomPx = 84,
            discreteBottomPx = 84,
        )
        assertEquals(2909, hidden.contentHeightPx)
        assertEquals(3036, hidden.visibleHeightPx)
        assertEquals(127, hidden.placeTopPx)
        assertEquals(0, hidden.apparentCenterOffsetPx)

        // Wide screen (landscape): zero bottom inset leaves full height visible.
        val wide = computeTabPageLayoutMetrics(
            maxHeightPx = 1440,
            minHeightPx = 0,
            collapsedTopPx = 127,
            collapsedBottomPx = 0,
            discreteBottomPx = 0,
        )
        assertEquals(1313, wide.contentHeightPx)
        assertEquals(1440, wide.visibleHeightPx)
        assertEquals(127, wide.placeTopPx)
        assertEquals(0, wide.apparentCenterOffsetPx)
    }

    @Test
    fun computeTabPageLayoutMetricsDetectsTightMinHeightRegressionAndClampsBounds() {
        // Passing minHeight == maxHeight (e.g., fillMaxSize before .layout) reproduces the
        // 182px downward shift that occluded the bottom bar icons on Pixel 6 Pro.
        val tight = computeTabPageLayoutMetrics(
            maxHeightPx = 3120,
            minHeightPx = 3120,
            collapsedTopPx = 127,
            collapsedBottomPx = 84,
            discreteBottomPx = 364,
        )
        assertEquals(3120, tight.visibleHeightPx)
        assertEquals(182, tight.apparentCenterOffsetPx)

        // Clamps safely when insets exceed available height or height is unbounded.
        val clamped = computeTabPageLayoutMetrics(
            maxHeightPx = 100,
            minHeightPx = 0,
            collapsedTopPx = 80,
            collapsedBottomPx = 50,
            discreteBottomPx = 140,
        )
        assertEquals(0, clamped.contentHeightPx)
        assertEquals(0, clamped.visibleHeightPx)
        assertEquals(80, clamped.placeTopPx)

        val unbounded = computeTabPageLayoutMetrics(
            maxHeightPx = -1,
            minHeightPx = 0,
            collapsedTopPx = 64,
            collapsedBottomPx = 24,
            discreteBottomPx = 100,
        )
        assertEquals(0, unbounded.contentHeightPx)
        assertEquals(0, unbounded.visibleHeightPx)
        assertEquals(64, unbounded.placeTopPx)
        assertEquals(0, unbounded.apparentCenterOffsetPx)
    }

    @Test
    fun isTopBarSearchClickableRequiresHalfVisibleBarHeight() {
        val offsetPx = mutableFloatStateOf(0f)
        val state = ShellTabInsetsState(
            isWide = false,
            collapsedTopInset = 32.dp,
            expandedTopInset = 96.dp,
            topHeightOffsetPxProvider = { offsetPx.floatValue },
        )
        val density = Density(density = 2f) // collapsed=64px, expanded=192px, range=128px, half=128px.

        assertTrue(state.isTopBarSearchClickable(density))
        offsetPx.floatValue = -64f
        assertTrue(state.isTopBarSearchClickable(density))
        offsetPx.floatValue = -65f
        assertFalse(state.isTopBarSearchClickable(density))
        offsetPx.floatValue = -128f
        assertFalse(state.isTopBarSearchClickable(density))
    }

    @Test
    fun isPredictiveBackTransitionMatchesOnlyActiveBackDirection() {
        val backEvent = NavigationEvent(progress = 0.25f)
        assertFalse(isPredictiveBackTransition(NavigationEventTransitionState.Idle))
        assertTrue(
            isPredictiveBackTransition(
                NavigationEventTransitionState.InProgress(
                    latestEvent = backEvent,
                    direction = NavigationEventTransitionState.TRANSITIONING_BACK,
                ),
            ),
        )
        assertFalse(
            isPredictiveBackTransition(
                NavigationEventTransitionState.InProgress(
                    latestEvent = backEvent,
                    direction = NavigationEventTransitionState.TRANSITIONING_FORWARD,
                ),
            ),
        )
    }

    @Test
    fun resolvePredictiveBackTabRouteReturnsPreviousTabOnlyFromSecondaryDuringGesture() {
        assertEquals(
            ManaRoutes.FAVORITES,
            resolvePredictiveBackTabRoute(
                currentRoute = detailRoute,
                previousRoute = ManaRoutes.FAVORITES,
                isPredictiveBackInProgress = true,
                tabRoutes = tabRoutes,
            ),
        )
        assertEquals(
            ManaRoutes.HOME,
            resolvePredictiveBackTabRoute(
                currentRoute = detailRoute,
                previousRoute = ManaRoutes.HOME,
                isPredictiveBackInProgress = true,
                tabRoutes = tabRoutes,
            ),
        )
        assertNull(
            resolvePredictiveBackTabRoute(
                currentRoute = detailRoute,
                previousRoute = ManaRoutes.FAVORITES,
                isPredictiveBackInProgress = false,
                tabRoutes = tabRoutes,
            ),
        )
        assertNull(
            resolvePredictiveBackTabRoute(
                currentRoute = detailRoute,
                previousRoute = ManaRoutes.SEARCH,
                isPredictiveBackInProgress = true,
                tabRoutes = tabRoutes,
            ),
        )
        assertNull(
            resolvePredictiveBackTabRoute(
                currentRoute = ManaRoutes.HOME,
                previousRoute = ManaRoutes.FAVORITES,
                isPredictiveBackInProgress = true,
                tabRoutes = tabRoutes,
            ),
        )
        assertNull(
            resolvePredictiveBackTabRoute(
                currentRoute = detailRoute,
                previousRoute = null,
                isPredictiveBackInProgress = true,
                tabRoutes = tabRoutes,
            ),
        )
    }

    @Test
    fun predictiveBackFromDetailComposesRevealedTabChromeWithoutOpeningClickGate() {
        val visibleRoutes = listOf(detailRoute)
        val predictiveBackTabRoute = resolvePredictiveBackTabRoute(
            currentRoute = detailRoute,
            previousRoute = ManaRoutes.FAVORITES,
            isPredictiveBackInProgress = true,
            tabRoutes = tabRoutes,
        )
        val effectiveVisibleRoutes = effectiveShellVisibleRoutes(visibleRoutes, predictiveBackTabRoute)
        assertTrue(shouldComposeShellChrome(detailRoute, effectiveVisibleRoutes, tabRoutes))
        assertEquals(
            ManaRoutes.FAVORITES,
            shellChromeTabRoute(detailRoute, effectiveVisibleRoutes, tabRoutes),
        )
        assertFalse(shellChromeInteractive(visibleRoutes, tabRoutes))

        // Avoid duplicating routes already present in visibleEntries.
        assertEquals(
            listOf(detailRoute, ManaRoutes.HOME),
            effectiveShellVisibleRoutes(listOf(detailRoute, ManaRoutes.HOME), ManaRoutes.HOME),
        )
        assertEquals(
            listOf(detailRoute),
            effectiveShellVisibleRoutes(listOf(detailRoute), null),
        )
    }
}
