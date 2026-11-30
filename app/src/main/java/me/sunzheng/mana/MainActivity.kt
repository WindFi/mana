package me.sunzheng.mana

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.account.AccountViewModel
import me.sunzheng.mana.account.auth.SessionStateHolder
import me.sunzheng.mana.ui.MainScaffold
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import javax.inject.Inject

/**
 * 唯一 Compose 宿主（架构 4.1 拓扑）。
 *
 * 组装顺序固定为：`ManaTheme` → `SharedTransitionLayout` → `MainScaffold` → `ManaNavHost`。
 * 三栏 / 统一顶栏 / 回退栈保存恢复都在 [MainScaffold] 内，本 Activity 只负责主题、共享元素作用域、
 * **会话判定**与启动路由的落点。
 *
 * T6 起本 Activity 接管 LAUNCHER：冷启动没有转发来的路由时，用 [AccountViewModel.checkIsLogin]
 * 做一次会话判定 —— 已登录进 `home`、未登录进 `login` 门控路由；从 T6 起
 * [SessionExitCoordinator] 也在这里安装（进程内幂等）。系统通知 / 主动登出等显式入口仍带
 * [EXTRA_START_ROUTE] 直接落点，不重复判定。
 */
@AndroidEntryPoint
class MainActivity @Inject constructor() : ComponentActivity() {

    @Inject
    lateinit var themeModeController: ThemeModeController

    /** 「会话被外部清掉就退出当前页面回登录页」的进程级协调器安装点（design D16）。 */
    @Inject
    lateinit var sessionState: SessionStateHolder

    private val accountViewModel by viewModels<AccountViewModel>()

    /**
     * 起始路由；`null` 表示 LAUNCHER 冷启动的会话判定尚未完成。
     *
     * 先用主题底色占位（避免闪白），判定完成后一次性建 NavHost，保证起始目的地只决定一次。
     */
    private var startRoute by mutableStateOf<String?>(null)

    @OptIn(ExperimentalSharedTransitionApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SessionExitCoordinator.install(application, sessionState)

        startRoute = resolveStartRouteFromIntent()
        setContent {
            ManaTheme(controller = themeModeController) {
                val route = startRoute
                if (route == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    )
                } else {
                    // 共享元素作用域必须在 Composition 内、NavHost 之上；T4 把 AnimatedContentScope 透传给列表项。
                    SharedTransitionLayout {
                        MainScaffold(
                            navController = rememberNavController(),
                            startRoute = route,
                        )
                    }
                }
            }
        }

        if (startRoute == null) {
            accountViewModel.isLoginLiveData.observe(this) { isLoggedIn ->
                if (startRoute == null) {
                    // TC-119：未登录默认停在 Host 设置页，Host 确认后才进入账户页。
                    startRoute = if (isLoggedIn) ManaRoutes.HOME else ManaRoutes.HOST
                }
            }
            accountViewModel.checkIsLogin(this)
        }
    }

    /**
     * 显式转发来的路由优先；只带 [EXTRA_LOGGED_IN] 的旧调用方按布尔落点；
     * 两者都没有（LAUNCHER 冷启动）返回 `null`，交给会话判定。
     */
    private fun resolveStartRouteFromIntent(): String? {
        intent.getStringExtra(EXTRA_START_ROUTE)?.let { return it }
        if (!intent.hasExtra(EXTRA_LOGGED_IN)) {
            return null
        }
        return if (intent.getBooleanExtra(EXTRA_LOGGED_IN, false)) {
            ManaRoutes.HOME
        } else {
            ManaRoutes.HOST
        }
    }

    companion object {
        /** 起始路由（[ManaRoutes.HOME] / [ManaRoutes.HOST]）；LAUNCHER 冷启动时由本 Activity 自己判定。 */
        const val EXTRA_START_ROUTE = "me.sunzheng.mana.extra.START_ROUTE"

        /** 兼容只转交会话结果的调用方；[EXTRA_START_ROUTE] 优先。 */
        const val EXTRA_LOGGED_IN = "me.sunzheng.mana.extra.LOGGED_IN"

        /** 构造进入本宿主的 Intent；[loggedIn] 决定落在 `home` 还是登录前的 `host` 门控路由。 */
        @JvmStatic
        fun intentFor(context: Context, loggedIn: Boolean): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_LOGGED_IN, loggedIn)
                .putExtra(
                    EXTRA_START_ROUTE,
                    if (loggedIn) ManaRoutes.HOME else ManaRoutes.HOST,
                )
    }
}
