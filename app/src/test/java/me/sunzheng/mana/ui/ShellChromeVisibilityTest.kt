package me.sunzheng.mana.ui

import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：主壳顶栏 / 底栏显隐判定（[shouldShowShellChrome]）。
 *
 * 覆盖回退动效的关键约束：详情已出栈、但仍在跑 `popExitTransition`（因此仍留在
 * `visibleEntries`）期间，一级顶栏 / 底栏必须继续隐藏，直到详情退出转场结束才显示，
 * 否则会出现「首页 Toolbar + 详情内容残留」的混合帧。
 */
class ShellChromeVisibilityTest {

    @Test
    fun `home shows chrome when it is the only visible entry`() {
        assertTrue(shouldShowShellChrome(ManaRoutes.HOME, listOf(ManaRoutes.HOME)))
    }

    @Test
    fun `empty visible entries keep chrome while navigation settles`() {
        assertTrue(shouldShowShellChrome(ManaRoutes.HOME, emptyList()))
    }

    @Test
    fun `detail hides chrome while it is the current route`() {
        assertFalse(
            shouldShowShellChrome(
                ManaRoutes.DETAIL,
                listOf(ManaRoutes.HOME, ManaRoutes.DETAIL),
            ),
        )
    }

    /**
     * pop 首帧：返回栈已经回到首页，但详情仍在跑 300ms `popExitTransition`，
     * 因此仍出现在 `visibleEntries` 里 —— 顶栏 / 底栏必须继续隐藏。
     */
    @Test
    fun `detail still hides chrome during its pop exit transition`() {
        assertFalse(
            shouldShowShellChrome(
                ManaRoutes.HOME,
                listOf(ManaRoutes.DETAIL, ManaRoutes.HOME),
            ),
        )
    }

    /** 详情退出转场结束、离开 `visibleEntries` 后，顶栏 / 底栏才显示。 */
    @Test
    fun `chrome returns after detail leaves the visible entries`() {
        assertTrue(shouldShowShellChrome(ManaRoutes.HOME, listOf(ManaRoutes.HOME)))
    }

    /** 切栏时两个一级页可能同帧存在，但都是三栏路由，顶栏 / 底栏不闪。 */
    @Test
    fun `tab-only transition keeps chrome`() {
        assertTrue(
            shouldShowShellChrome(
                ManaRoutes.FAVORITES,
                listOf(ManaRoutes.HOME, ManaRoutes.FAVORITES),
            ),
        )
    }

    @Test
    fun `search route keeps chrome hidden on enter and pop`() {
        assertFalse(
            shouldShowShellChrome(
                ManaRoutes.SEARCH,
                listOf(ManaRoutes.HOME, ManaRoutes.SEARCH),
            ),
        )
    }

    @Test
    fun `unresolved route hides chrome`() {
        assertFalse(shouldShowShellChrome(null, listOf(ManaRoutes.HOME)))
    }
}
