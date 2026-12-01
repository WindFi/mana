package me.sunzheng.mana.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 主壳（T2）仪器测试：三栏切换、各栏独立回退栈与滚动位置恢复、统一顶栏在三栏间尺寸不变、
 * Tab 文案与顺序、宽窗口切 NavigationRail。
 *
 * 测试注入一个只注册三条一级路由的假 NavHost，只验证壳本身；真实的 [ManaNavHost] 依赖
 * Hilt 与旧 Activity 过渡桥，不在这里验证。
 */
@RunWith(AndroidJUnit4::class)
class MainScaffoldTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val homeLabel: String
        get() = composeRule.activity.getString(R.string.compose_shell_tab_home)
    private val favoritesLabel: String
        get() = composeRule.activity.getString(R.string.title_activity_favorites)
    private val profileLabel: String
        get() = composeRule.activity.getString(R.string.compose_shell_tab_profile)

    private fun setShell(wideWindow: Boolean = false) {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                val shell: @Composable () -> Unit = {
                    MainScaffold(navController = rememberNavController()) { controller ->
                        NavHost(
                            navController = controller,
                            startDestination = ManaRoutes.HOME,
                        ) {
                            composable(ManaRoutes.HOME) {
                                TabPage(ManaRoutes.HOME) { FakeHomePage() }
                            }
                            composable(ManaRoutes.FAVORITES) {
                                TabPage(ManaRoutes.FAVORITES) { FakePage("favorites-page") }
                            }
                            composable(ManaRoutes.PROFILE) {
                                TabPage(ManaRoutes.PROFILE) { FakePage("profile-page") }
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
        composeRule.onNodeWithText("favorites-page").assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.FAVORITES)).assertIsSelected()
        composeRule.onNodeWithTag(ShellTestTags.navItem(ManaRoutes.HOME)).assertIsNotSelected()

        selectTab(ManaRoutes.PROFILE)
        composeRule.onNodeWithText("profile-page").assertIsDisplayed()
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
    fun scrollPositionIsRestoredAfterSwitchingTabs() {
        setShell()

        composeRule.onNodeWithTag(FakeHomeListTag).performScrollToIndex(30)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithText("favorites-page").assertIsDisplayed()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithText("item-30").assertIsDisplayed()
    }

    @Test
    fun wideWindowUsesNavigationRailInsteadOfBottomBar() {
        setShell(wideWindow = true)

        composeRule.onNodeWithTag(ShellTestTags.NAV_RAIL).assertIsDisplayed()
        composeRule.onNodeWithTag(ShellTestTags.NAV_BAR).assertDoesNotExist()

        selectTab(ManaRoutes.FAVORITES)
        composeRule.onNodeWithText("favorites-page").assertIsDisplayed()

        selectTab(ManaRoutes.HOME)
        composeRule.onNodeWithTag(FakeHomeListTag).assertIsDisplayed()
    }
}

private const val FakeHomeListTag = "fake-home-list"

@Composable
private fun FakeHomePage() {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(FakeHomeListTag),
    ) {
        items((0 until 60).toList(), key = { it }) { index ->
            Text(
                text = "item-$index",
                modifier = Modifier
                    .height(48.dp)
                    .testTag("fake-item-$index"),
            )
        }
    }
}

@Composable
private fun FakePage(tag: String) {
    Box(modifier = Modifier.fillMaxSize()) {
        Text(text = tag, modifier = Modifier.testTag(tag))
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
