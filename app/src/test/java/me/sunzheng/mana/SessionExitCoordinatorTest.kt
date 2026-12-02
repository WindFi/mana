package me.sunzheng.mana

import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * design D16：「会话被清掉 ⇒ 离开当前页面回登录页」的触发闸门。
 *
 * 协调器本身要 Android 运行时（Activity/Application），因此这里只锁最容易写错的两处纯逻辑：
 * 1. `observeForever` 的**初始投递**（LiveData 初值 0）不能被当成「刚被清掉」，否则一安装就弹出登录页；
 * 2. 当前页**已经**在 `host` / `login` 门控页时不得再重启宿主 —— 主动登出后账号监听补发的
 *    `notifySessionCleared` 会落在已经画出来的 Host 上，再重启一次就是「登出后 Host 闪一下」。
 *
 * 真实「账号库删除 ⇒ 400ms 复核 ⇒ revision+1」时序由 `account/auth` 侧既有测试覆盖，
 * 这里锁协调器侧的判定表。
 */
class SessionExitCoordinatorTest {

    @Test
    fun `initial delivery of the live data is not a relocation trigger`() {
        assertFalse(shouldRelocate(previous = -1L, current = 0L))
    }

    @Test
    fun `a bumped revision triggers relocation`() {
        assertTrue(shouldRelocate(previous = 0L, current = 1L))
        assertTrue(shouldRelocate(previous = 4L, current = 5L))
    }

    @Test
    fun `a repeated value does not trigger relocation twice`() {
        assertFalse(shouldRelocate(previous = 1L, current = 1L))
    }

    @Test
    fun `a lower value never triggers relocation`() {
        assertFalse(shouldRelocate(previous = 3L, current = 2L))
    }

    @Test
    fun `host and login are login gate routes`() {
        assertTrue(isLoginGateRoute(ManaRoutes.HOST))
        assertTrue(isLoginGateRoute(ManaRoutes.LOGIN))
    }

    @Test
    fun `logged in pages are not login gate routes`() {
        listOf(ManaRoutes.HOME, ManaRoutes.FAVORITES, ManaRoutes.PROFILE).forEach { route ->
            assertFalse("$route 是登录后的页面，必须允许协调器退出", isLoginGateRoute(route))
        }
    }

    @Test
    fun `detail search feedback and unknown routes are not login gate routes`() {
        listOf(
            ManaRoutes.detailRoute("1"),
            ManaRoutes.searchRoute("q"),
            ManaRoutes.FEEDBACK,
            null,
            "",
        ).forEach { route ->
            assertFalse("$route 不是登录门控页", isLoginGateRoute(route))
        }
    }
}
