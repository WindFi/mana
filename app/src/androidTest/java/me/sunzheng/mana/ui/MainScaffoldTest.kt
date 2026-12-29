package me.sunzheng.mana.ui

import androidx.activity.ComponentActivity
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.components.manaImageSemantics
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 主壳（T2）仪器测试：三栏切换、切栏后返回栈只剩当前栏一条、各栏滚动位置恢复、
 * 统一顶栏在三栏间尺寸不变、Tab 文案与顺序、宽窗口切 NavigationRail、
 * 一级页根返回退桌面（TC-024 / TC-125）。
 *
 * 测试注入一个只注册三条一级路由的假 NavHost，只验证壳本身；真实的 [ManaNavHost] 依赖
 * Hilt 与旧 Activity 过渡桥，不在这里验证。
 *
 * 方案 1「切栏清根」的状态恢复门在这里断言：切走时当前栏被 inclusive 弹出并保存，
 * 切回时 `restoreState` 按目标栏 route 命中，列表滚动位置不回顶（TC-021 / TC-034）。
 */
@RunWith(AndroidJUnit4::class)
class MainScaffoldTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** 假 NavHost 的控制器；由 [setShell] 在组合时捕获，用于断言返回栈条数。 */
    private lateinit var navController: NavHostController

    private val homeLabel: String
        get() = composeRule.activity.getString(R.string.compose_shell_tab_home)
    private val favoritesLabel: String
        get() = composeRule.activity.getString(R.string.title_activity_favorites)
    private val profileLabel: String
        get() = composeRule.activity.getString(R.string.compose_shell_tab_profile)

    private fun setShell(
        wideWindow: Boolean = false,
        homeItemCount: Int = 60,
        onHomeItemClick: (() -> Unit)? = null,
        onHomeListPositioned: ((LayoutCoordinates) -> Unit)? = null,
        onHomeRecompose: (() -> Unit)? = null,
    ) {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                val shell: @Composable () -> Unit = {
                    val controller = rememberNavController()
                    navController = controller
                    MainScaffold(navController = controller) { navHostController ->
                        NavHost(
                            navController = navHostController,
                            startDestination = ManaRoutes.HOME,
                        ) {
                            composable(
                                route = ManaRoutes.HOME,
                                exitTransition = {
                                    if (targetState.destination.route == ManaRoutes.DETAIL) {
                                        ExitTransition.KeepUntilTransitionsFinished
                                    } else {
                                        ExitTransition.None
                                    }
                                },
                            ) {
                                TabPage(ManaRoutes.HOME) {
                                    FakeHomePage(
                                        itemCount = homeItemCount,
                                        onItemClick = onHomeItemClick,
                                        onListPositioned = onHomeListPositioned,
                                        onRecompose = onHomeRecompose,
                                    )
                                }
                            }
                            composable(ManaRoutes.FAVORITES) {
                                TabPage(ManaRoutes.FAVORITES) { FakeFavoritesPage() }
                            }
                            composable(ManaRoutes.PROFILE) {
                                TabPage(ManaRoutes.PROFILE) { FakeProfilePage() }
                            }
                            composable(ManaRoutes.SEARCH) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.background)
                                        .testTag(FakeSearchScreenTag),
                                ) {
                                    Text(text = "search")
                                }
                            }
                            composable(
                                route = ManaRoutes.DETAIL,
                                arguments = listOf(
                                    navArgument(ManaRoutes.ARG_BANGUMI_ID) {
                                        type = NavType.StringType
                                    },
                                ),
                                enterTransition = {
                                    fadeIn(animationSpec = tween(300, easing = FastOutSlowInEasing))
                                },
                                popExitTransition = {
                                    fadeOut(animationSpec = tween(300, easing = FastOutSlowInEasing))
                                },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.background)
                                        .testTag(FakeDetailScreenTag),
                                ) {
                                    Text(
                                        text = "detail",
                                        modifier = Modifier.padding(top = 64.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (wideWindow) {
                    // 模拟 WindowWidthSizeClass.Medium+：给壳 800dp 宽，但仍然从窗口左上角开始摆放，
                    // 这样 NavigationRail 落在可视范围内（直接用 requiredWidth 会被居中/裁掉）。
                    FixedWidthContainer(width = 800.dp) { shell() }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) { shell() }
                }
            }
        }
    }

    private fun selectTab(route: String) {
        composeRule.onNodeWithTag(ShellTestTags.navItem(route)).performClick()
        composeRule.waitForIdle()
    }

    /** 断言当前停在 [route]，且可见返回栈只剩这一条一级条目（切栏不再产生可回退条目）。 */
    private fun assertOnlyTabOnBackStack(route: String) {
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("当前栏应为 $route", route, navController.currentDestination?.route)
            assertEquals(
                "切栏后可见返回栈应只剩当前栏一条，$route 实际是 ${navController.visibleEntries.value}",
                1,
                navController.visibleEntries.value.size,
            )
            assertEquals(
                route,
                navController.visibleEntries.value.first().destination.route,
            )
        }
    }

    /**
     * 模拟系统返回（按键 / 手势最终都走 `OnBackPressedDispatcher`）。
     *
     * 一级页只有一条可见条目时，NavController 的返回回调应处于 disabled，dispatcher 落到
     * Activity 默认的 `finish()`；若回调被启用（说明切栏又压栈了），这里会弹栈而不是结束，
     * 断言会失败并暴露回归。
     *
     * `onBackPressed()` 之后系统退场动画（手势导航下由 Quickstep 接管）会让 `finish()` /
     * `DESTROYED` 异步到达，同步读 `isFinishing` 会与之竞态：这里带超时上限轮询终态，
     * 超时后仍用同一断言判失败，不放宽成「调用过返回就算过」。
     */
    private fun pressSystemBackAndAssertFinishing(reason: String) {
        val activity = composeRule.activity
        composeRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }

        val deadlineNanos = System.nanoTime() + FINISH_WAIT_TIMEOUT_MS * NANOS_PER_MILLI
        while (!isFinishingOrDestroyed(activity) && System.nanoTime() < deadlineNanos) {
            Thread.sleep(FINISH_POLL_INTERVAL_MS)
        }
        assertTrue(reason, isFinishingOrDestroyed(activity))
    }

    /** 退桌面终态：`finish()` 已调用或 Activity 已走到 `DESTROYED`（系统退场异步完成）。 */
    private fun isFinishingOrDestroyed(activity: ComponentActivity): Boolean =
        activity.isFinishing || activity.lifecycle.currentState == Lifecycle.State.DESTROYED

    private fun titleHeight(): Float =
        composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).getUnclippedBoundsInRoot().height.value

    @Test
    fun threeTabsAreLabelledAndKeepTheirOwnPages() {
        setShell()

        composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.PROFILE)).assertIsDisplayed()

        // 顶栏标题与底栏 label 都是同一份文案，故按「至少有一个可见」断言。
        composeRule.onAllNodesWithText(homeLabel).onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText(favoritesLabel).onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText(profileLabel).onFirst().assertIsDisplayed()

        // 默认在首页；切到收藏再切回首页，各自的页面都存在。
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).assertIsSelected()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsSelected()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).assertIsNotSelected()

        selectTab(ManaRoutes.PROFILE)
        composeRule.onNodeWithTag(FakeProfileListTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.PROFILE)).assertIsSelected()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithTag(FakeHomeListTag).assertIsDisplayed()
    }

    @Test
    fun tabOrderIsHomeThenFavoritesThenProfile() {
        setShell()

        val home = composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME))
            .getUnclippedBoundsInRoot()
        val favorites = composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES))
            .getUnclippedBoundsInRoot()
        val profile = composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.PROFILE))
            .getUnclippedBoundsInRoot()

        assertTrue("首页必须在最左", home.left < favorites.left)
        assertTrue("收藏必须在「我的」左侧", favorites.left < profile.left)
    }

    @Test
    fun topAppBarKeepsSameHeightAndTitleFollowsSelectedTab() {
        setShell()

        val homeHeight = titleHeight()
        composeRule.onAllNodes(
            hasText(homeLabel) and hasAnyAncestor(hasTestTag(ShellTestTags.TOP_BAR)),
        ).onFirst().assertExists()

        selectTab(ManaRoutes.FAVORITES)
        val favoritesHeight = titleHeight()
        composeRule.onAllNodes(
            hasText(favoritesLabel) and hasAnyAncestor(hasTestTag(ShellTestTags.TOP_BAR)),
        ).onFirst().assertExists()

        selectTab(ManaRoutes.PROFILE)
        val profileHeight = titleHeight()
        composeRule.onAllNodes(
            hasText(profileLabel) and hasAnyAncestor(hasTestTag(ShellTestTags.TOP_BAR)),
        ).onFirst().assertExists()

        assertEquals(homeHeight, favoritesHeight, 0.5f)
        assertEquals(homeHeight, profileHeight, 0.5f)
    }

    @Test
    fun eachTabLeavesOnlyItselfOnTheVisibleBackStack() {
        setShell()
        assertOnlyTabOnBackStack(ManaRoutes.HOME)

        selectTab(ManaRoutes.FAVORITES)
        assertOnlyTabOnBackStack(ManaRoutes.FAVORITES)

        selectTab(ManaRoutes.PROFILE)
        assertOnlyTabOnBackStack(ManaRoutes.PROFILE)

        // 往返切回也不能累积条目（TC-024 步骤 4）。
        selectTab(ManaRoutes.HOME)
        assertOnlyTabOnBackStack(ManaRoutes.HOME)
        selectTab(ManaRoutes.FAVORITES)
        assertOnlyTabOnBackStack(ManaRoutes.FAVORITES)
    }

    @Test
    fun repeatedTabSwitchDoesNotAccumulateBackStackEntries() {
        setShell()

        repeat(3) {
            selectTab(ManaRoutes.FAVORITES)
            assertOnlyTabOnBackStack(ManaRoutes.FAVORITES)
            selectTab(ManaRoutes.PROFILE)
            assertOnlyTabOnBackStack(ManaRoutes.PROFILE)
            selectTab(ManaRoutes.HOME)
            assertOnlyTabOnBackStack(ManaRoutes.HOME)
        }
    }

    @Test
    fun scrollPositionIsRestoredAfterSwitchingTabs() {
        setShell()

        composeRule.onNodeWithTag(FakeHomeListTag).performScrollToIndex(30)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()
    }

    /**
     * 方案 1 的状态恢复硬门：首页 / 收藏 / 我的各自滚到中部，再按 首页 → 收藏 → 我的 顺序逐栏切回，
     * 三栏的滚动位置都必须按各自 route 的 saved state 恢复、不回顶（TC-021 / TC-034）。
     */
    @Test
    fun everyTabRestoresItsOwnScrollPositionAfterRoundTrip() {
        setShell()

        composeRule.onNodeWithTag(FakeHomeListTag).performScrollToIndex(30)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithTag(FakeFavoritesListTag).performScrollToIndex(20)
        composeRule.onNodeWithText("fav-item-20").assertIsDisplayed()

        selectTab(ManaRoutes.PROFILE)
        composeRule.onNodeWithTag(FakeProfileListTag).performScrollToIndex(40)
        composeRule.onNodeWithText("profile-item-40").assertIsDisplayed()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithText("fav-item-20").assertIsDisplayed()

        selectTab(ManaRoutes.PROFILE)
        composeRule.onNodeWithText("profile-item-40").assertIsDisplayed()
    }

    @Test
    fun backOnHomeRootFinishesActivity() {
        setShell()
        assertOnlyTabOnBackStack(ManaRoutes.HOME)
        pressSystemBackAndAssertFinishing("首页根返回应退桌面（TC-125）")
    }

    @Test
    fun backOnFavoritesRootFinishesActivity() {
        setShell()
        selectTab(ManaRoutes.FAVORITES)
        assertOnlyTabOnBackStack(ManaRoutes.FAVORITES)
        pressSystemBackAndAssertFinishing("非首页根返回应直接退桌面")
    }

    @Test
    fun backOnProfileRootFinishesActivity() {
        setShell()
        selectTab(ManaRoutes.PROFILE)
        assertOnlyTabOnBackStack(ManaRoutes.PROFILE)
        pressSystemBackAndAssertFinishing("非首页根返回应直接退桌面")
    }

    @Test
    fun wideWindowUsesNavigationRailInsteadOfBottomBar() {
        setShell(wideWindow = true)

        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).assertDoesNotExist()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithTag(FakeHomeListTag).assertIsDisplayed()
    }

    @Test
    fun wideWindowKeepsNavigationRailAndHomeLeftStableDuringDetailTransition() {
        var homeListCoordinates: LayoutCoordinates? = null
        val recordedLefts = mutableListOf<Float>()
        setShell(
            wideWindow = true,
            onHomeItemClick = { navController.navigate(ManaRoutes.detailRoute("1")) },
            onHomeListPositioned = { coords ->
                homeListCoordinates = coords
                recordedLefts.add(coords.boundsInRoot().left)
            },
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
        val railBounds = composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).getUnclippedBoundsInRoot()
        val homeBoundsBefore = composeRule.onNodeWithTag(FakeHomeListTag).getUnclippedBoundsInRoot()
        assertTrue(
            "Home content must start after NavigationRail",
            homeBoundsBefore.left >= railBounds.right - 0.5.dp,
        )
        val homeLeftBeforePx = requireNotNull(homeListCoordinates).boundsInRoot().left

        recordedLefts.clear()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("fake-item-0").performClick()
            composeRule.mainClock.advanceTimeBy(100L)

            composeRule.runOnIdle {
                assertEquals(ManaRoutes.DETAIL, navController.currentDestination?.route)
            }
            composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).assertIsDisplayed()

            val coords = requireNotNull(homeListCoordinates)
            assertTrue("HOME should stay attached during detail enter transition", coords.isAttached)
            assertEquals(homeLeftBeforePx, coords.boundsInRoot().left, 0.5f)
            recordedLefts.forEach { leftPx ->
                assertEquals(homeLeftBeforePx, leftPx, 0.5f)
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FakeDetailScreenTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertDoesNotExist()
        composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).assertDoesNotExist()

        recordedLefts.clear()
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnUiThread {
                navController.popBackStack()
            }
            composeRule.mainClock.advanceTimeBy(100L)

            composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).assertIsDisplayed()
            val homeLeftDuringPop =
                composeRule.onNodeWithTag(FakeHomeListTag).getUnclippedBoundsInRoot().left
            assertEquals(homeBoundsBefore.left.value, homeLeftDuringPop.value, 0.5f)
            recordedLefts.forEach { leftPx ->
                assertEquals(homeLeftBeforePx, leftPx, 0.5f)
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
        composeRule.onNodeWithTag(FakeHomeListTag).assertIsDisplayed()
        val homeBoundsAfter = composeRule.onNodeWithTag(FakeHomeListTag).getUnclippedBoundsInRoot()
        assertEquals(homeBoundsBefore.left.value, homeBoundsAfter.left.value, 0.5f)
    }

    @Test
    fun narrowScreenHidesBottomBarOnSwipeUpAndShowsOnSwipeDown() {
        setShell()
        composeRule.waitForIdle()

        val initialBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        val initialTopBarBottom =
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).getBoundsInRoot().bottom
        val initialHomeBounds =
            composeRule.onNodeWithTag(FakeHomeListTag).getBoundsInRoot()
        assertEquals(
            "Home content top must align flush below expanded top bar (no vertical center shift)",
            initialTopBarBottom.value,
            initialHomeBounds.top.value,
            1.0f,
        )
        assertTrue(
            "Home content must not overlap NavigationBar when settled shown (homeBottom=${initialHomeBounds.bottom}, barTop=$initialBarTop)",
            initialHomeBounds.bottom <= initialBarTop + 1.dp,
        )
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()

        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + height * 0.1f)
        }
        composeRule.waitForIdle()

        val hiddenBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        assertTrue(
            "Bottom bar should translate downward when scrolling up",
            hiddenBarTop > initialBarTop + 16.dp,
        )
        // Semantics cleared while hidden past threshold.
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertDoesNotExist()

        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeDown(startY = top + height * 0.3f, endY = bottom * 0.7f)
        }
        composeRule.waitForIdle()

        val restoredBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        assertEquals(initialBarTop.value, restoredBarTop.value, 1.0f)
        val restoredHomeBounds =
            composeRule.onNodeWithTag(FakeHomeListTag).getBoundsInRoot()
        assertTrue(
            "Restored home content must not occlude NavigationBar (homeBottom=${restoredHomeBounds.bottom}, barTop=$restoredBarTop)",
            restoredHomeBounds.bottom <= restoredBarTop + 1.dp,
        )
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()

        // Restored bar accepts clicks in its upper ICON zone (proving Layer 2 does not occlude it).
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).performTouchInput {
            click(Offset(x = centerX, y = top + height * 0.25f))
        }
        composeRule.waitForIdle()
        val favoritesBounds =
            composeRule.onNodeWithTag(FakeFavoritesListTag).getBoundsInRoot()
        assertTrue(
            "Favorites content must not occlude NavigationBar (favBottom=${favoritesBounds.bottom}, barTop=$restoredBarTop)",
            favoritesBounds.bottom <= restoredBarTop + 1.dp,
        )
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()
    }

    @Test
    fun narrowScreenNonScrollableListNeverHidesBottomBar() {
        setShell(homeItemCount = 2)
        composeRule.waitForIdle()

        val initialBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top

        repeat(3) {
            composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
                swipeUp(startY = bottom * 0.8f, endY = top + height * 0.1f)
            }
            composeRule.waitForIdle()
        }

        val afterBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        assertEquals(initialBarTop.value, afterBarTop.value, 0.5f)
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()
    }

    @Test
    fun narrowScreenFreezesBottomBarDuringDetailTransitionAndRevealsAfterExit() {
        setShell(
            onHomeItemClick = { navController.navigate(ManaRoutes.detailRoute("1")) },
        )
        composeRule.waitForIdle()

        val initialBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top

        // Hide the bottom bar via upward scroll (bounded distance, no wild fling past target items).
        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeUp(startY = bottom * 0.85f, endY = top + height * 0.15f, durationMillis = 400)
        }
        composeRule.waitForIdle()

        val hiddenBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        assertTrue("Bottom bar must be hidden before opening detail", hiddenBarTop > initialBarTop + 16.dp)
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertDoesNotExist()

        // Navigate to detail via a currently visible middle list item and verify bar stays frozen.
        composeRule.mainClock.autoAdvance = false
        try {
            val clickableItems = composeRule.onAllNodes(
                hasAnyAncestor(hasTestTag(FakeHomeListTag)) and hasClickAction(),
            )
            val middleIndex = clickableItems.fetchSemanticsNodes().size / 2
            clickableItems[middleIndex].performClick()
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.runOnIdle {
                assertEquals(ManaRoutes.DETAIL, navController.currentDestination?.route)
            }
            val barTopDuringEnter =
                composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
            assertEquals(hiddenBarTop.value, barTopDuringEnter.value, 1.0f)
            composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FakeDetailScreenTag).assertIsDisplayed()

        // Pop back and verify bar stays frozen during exit transition.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnUiThread {
                navController.popBackStack()
            }
            composeRule.mainClock.advanceTimeBy(100L)
            val barTopDuringExit =
                composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
            assertEquals(hiddenBarTop.value, barTopDuringExit.value, 1.0f)
            composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        // After the 320ms delay + spring animation, the bottom bar reveals back to initial top.
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top <=
                initialBarTop + 1.dp
        }
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()
    }

    @Test
    fun wideWindowKeepsNavigationRailPersistentOnScroll() {
        setShell(wideWindow = true)
        composeRule.waitForIdle()

        val initialRailBounds =
            composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).getBoundsInRoot()

        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + height * 0.1f)
        }
        composeRule.waitForIdle()

        val afterRailBounds =
            composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).getBoundsInRoot()
        val afterTopBarBounds =
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).getUnclippedBoundsInRoot()
        assertEquals(initialRailBounds.left.value, afterRailBounds.left.value, 0.5f)
        assertEquals(initialRailBounds.right.value, afterRailBounds.right.value, 0.5f)
        assertEquals(initialRailBounds.bottom.value, afterRailBounds.bottom.value, 0.5f)
        // NavigationRail tracks the collapsing TopAppBar flush (no empty gap), clipped at window bottom.
        assertEquals(afterTopBarBounds.bottom.value, afterRailBounds.top.value, 0.5f)
        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.PROFILE)).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).assertDoesNotExist()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()
    }

    @Test
    fun topBarCollapseAndExpandDoesNotRecomposeHomePage() {
        var homeRecomposeCount = 0
        var latestHomeCoords: LayoutCoordinates? = null
        setShell(
            onHomeListPositioned = { coords -> latestHomeCoords = coords },
            onHomeRecompose = { homeRecomposeCount += 1 },
        )
        composeRule.waitForIdle()

        val initialHeight = titleHeight()
        val initialTopBarBottom =
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).getBoundsInRoot().bottom
        val initialNavBarTop =
            composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).getUnclippedBoundsInRoot().top
        val initialHomeBounds =
            composeRule.onNodeWithTag(FakeHomeListTag).getBoundsInRoot()
        assertEquals(
            "Initial home top must sit flush below expanded top bar",
            initialTopBarBottom.value,
            initialHomeBounds.top.value,
            1.0f,
        )
        assertEquals(
            "Initial home clipped bottom must sit flush above NavigationBar",
            initialNavBarTop.value,
            initialHomeBounds.bottom.value,
            1.0f,
        )
        val initialHomeHeightPx = requireNotNull(latestHomeCoords).size.height
        val initialHomeTopPx = requireNotNull(latestHomeCoords).boundsInRoot().top
        val initialRecomposeCount = homeRecomposeCount
        assertEquals("Home should compose once initially", 1, initialRecomposeCount)

        // Collapse top bar by scrolling up (narrow screen also hides bottom bar per MANA-89 Gap-2).
        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + 16f, durationMillis = 300)
        }
        composeRule.waitForIdle()
        val collapsedHeight = titleHeight()
        val collapsedTopBarBottom =
            composeRule.onNodeWithTag(ShellTestTags.TOP_BAR).getBoundsInRoot().bottom
        val collapsedHomeBounds =
            composeRule.onNodeWithTag(FakeHomeListTag).getBoundsInRoot()
        val collapsedHomeHeightPx = requireNotNull(latestHomeCoords).size.height
        val collapsedHomeTopPx = requireNotNull(latestHomeCoords).boundsInRoot().top
        assertTrue(
            "Top bar should collapse on upward swipe (before=$initialHeight, after=$collapsedHeight)",
            collapsedHeight < initialHeight,
        )
        assertEquals(
            "Collapsed home top must sit flush below collapsed top bar (no navBarInset/2 gap)",
            collapsedTopBarBottom.value,
            collapsedHomeBounds.top.value,
            1.0f,
        )
        assertEquals(
            "Home subtree must not recompose while top bar collapses and bottom bar hides",
            initialRecomposeCount,
            homeRecomposeCount,
        )
        assertEquals(
            "Home content height must stay constant while top bar collapses and bottom bar hides (before=$initialHomeHeightPx, after=$collapsedHomeHeightPx)",
            initialHomeHeightPx,
            collapsedHomeHeightPx,
        )
        assertTrue(
            "Home content top should move up with collapsed top bar (before=$initialHomeTopPx, after=$collapsedHomeTopPx)",
            collapsedHomeTopPx < initialHomeTopPx,
        )

        // Expand top bar and reveal bottom bar by scrolling down.
        val searchDesc = composeRule.activity.getString(R.string.action_search)
        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeDown(startY = top + 16f, endY = bottom * 0.8f, durationMillis = 300)
        }
        composeRule.waitForIdle()
        val expandedHeight = titleHeight()
        val expandedHomeHeightPx = requireNotNull(latestHomeCoords).size.height
        val expandedHomeTopPx = requireNotNull(latestHomeCoords).boundsInRoot().top
        assertTrue(
            "Top bar should expand on downward swipe (collapsed=$collapsedHeight, after=$expandedHeight)",
            expandedHeight > collapsedHeight,
        )
        assertEquals(
            "Home subtree must not recompose while top bar expands and bottom bar shows",
            initialRecomposeCount,
            homeRecomposeCount,
        )
        assertEquals(
            "Home content height must return to initial height once top and bottom bars are restored",
            initialHomeHeightPx,
            expandedHomeHeightPx,
        )
        assertTrue(
            "Home content top should move down with expanded top bar (collapsed=$collapsedHomeTopPx, after=$expandedHomeTopPx)",
            expandedHomeTopPx > collapsedHomeTopPx,
        )

        // Restored bottom bar remains reachable and clickable after expand.
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FakeFavoritesListTag).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).performClick()
        composeRule.waitForIdle()

        // Search action remains clickable above TabPage overlay after top bar expands.
        composeRule.onNodeWithContentDescription(searchDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FakeSearchScreenTag).assertIsDisplayed()
    }

    @Test
    fun topBarCollapseAndExpandDirectlyKeepsHomeRecomposeCountUnchanged() {
        var homeRecomposeCount = 0
        setShell(
            onHomeRecompose = { homeRecomposeCount += 1 },
        )
        composeRule.waitForIdle()
        val initialHeight = titleHeight()
        assertEquals("Home should compose once initially", 1, homeRecomposeCount)

        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + 16f, durationMillis = 300)
        }
        composeRule.waitForIdle()
        val collapsedHeight = titleHeight()
        assertTrue(collapsedHeight < initialHeight)
        assertEquals(1, homeRecomposeCount)

        composeRule.onNodeWithTag(FakeHomeListTag).performTouchInput {
            swipeDown(startY = top + 16f, endY = bottom * 0.8f, durationMillis = 300)
        }
        composeRule.waitForIdle()
        assertTrue(titleHeight() > collapsedHeight)
        assertEquals(1, homeRecomposeCount)
    }

    @Test
    fun manaImageSemanticsMatchesContentDescriptionPresence() {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Box(
                    modifier = Modifier
                        .testTag("mana-image-described")
                        .manaImageSemantics("Bangumi cover"),
                )
                Box(
                    modifier = Modifier
                        .testTag("mana-image-decorative")
                        .manaImageSemantics(null),
                )
            }
        }

        composeRule.onNodeWithTag("mana-image-described")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Bangumi cover"),
                ),
            )
        val decorativeConfig = composeRule.onNodeWithTag("mana-image-decorative")
            .fetchSemanticsNode()
            .config
        assertEquals(null, decorativeConfig.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(null, decorativeConfig.getOrNull(SemanticsProperties.Role))
    }
}

/** 等待系统退场动画把 Activity 带到 finish / DESTROYED 的上限。 */
private const val FINISH_WAIT_TIMEOUT_MS = 5_000L
private const val FINISH_POLL_INTERVAL_MS = 50L
private const val NANOS_PER_MILLI = 1_000_000L

private const val FakeHomeListTag = "fake-home-list"
private const val FakeFavoritesListTag = "fake-favorites-list"
private const val FakeProfileListTag = "fake-profile-list"
private const val FakeDetailScreenTag = "fake-detail-screen"
private const val FakeSearchScreenTag = "fake-search-screen"

@Composable
private fun FakeHomePage(
    itemCount: Int = 60,
    onItemClick: (() -> Unit)? = null,
    onListPositioned: ((LayoutCoordinates) -> Unit)? = null,
    onRecompose: (() -> Unit)? = null,
) {
    if (onRecompose != null) {
        SideEffect(onRecompose)
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (onListPositioned != null) {
                    Modifier.onGloballyPositioned(onListPositioned)
                } else {
                    Modifier
                },
            )
            .testTag(FakeHomeListTag),
    ) {
        items((0 until itemCount).toList(), key = { it }) { index ->
            Text(
                text = "item-$index",
                modifier = Modifier
                    .height(48.dp)
                    .then(
                        if (onItemClick != null) {
                            Modifier.clickable(onClick = onItemClick)
                        } else {
                            Modifier
                        },
                    )
                    .testTag("fake-item-$index"),
            )
        }
    }
}

@Composable
private fun FakeFavoritesPage() {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(FakeFavoritesListTag),
    ) {
        items((0 until 60).toList(), key = { it }) { index ->
            Text(
                text = "fav-item-$index",
                modifier = Modifier
                    .height(48.dp)
                    .testTag("fake-fav-item-$index"),
            )
        }
    }
}

@Composable
private fun FakeProfilePage() {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(FakeProfileListTag),
    ) {
        items((0 until 60).toList(), key = { it }) { index ->
            Text(
                text = "profile-item-$index",
                modifier = Modifier
                    .height(48.dp)
                    .testTag("fake-profile-item-$index"),
            )
        }
    }
}

/** 把内容测量为 [width] 宽，但始终从窗口左上角摆放（用于模拟宽窗口而不改变真实屏幕尺寸）。 */
@Composable
private fun FixedWidthContainer(width: Dp, content: @Composable () -> Unit) {
    Layout(content = content) { measurables, constraints ->
        val targetWidth = width.roundToPx()
        val placeable = measurables.first().measure(
            Constraints(
                minWidth = targetWidth,
                maxWidth = targetWidth,
                minHeight = constraints.minHeight,
                maxHeight = constraints.maxHeight,
            ),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(0, 0)
        }
    }
}
