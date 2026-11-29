package me.sunzheng.mana

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.navigation.compose.rememberNavController
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.ui.MainScaffold
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import javax.inject.Inject

/**
 * 唯一 Compose 宿主（架构 4.1 拓扑）。
 *
 * 组装顺序固定为：`ManaTheme` → `SharedTransitionLayout` → `MainScaffold` → `ManaNavHost`。
 * 三栏 / 统一顶栏 / 回退栈保存恢复都在 [MainScaffold] 内，本 Activity 只负责主题、共享元素作用域
 * 与启动路由的落点。
 *
 * 过渡态说明（T2–T5）：LAUNCHER 仍在 [LoginActivity]，由它做会话判定后带着
 * [EXTRA_START_ROUTE] 转发进来；T6 把 LAUNCHER 与会话判定一并移交本 Activity。
 */
@AndroidEntryPoint
class MainActivity @Inject constructor() : ComponentActivity() {

    @Inject
    lateinit var themeModeController: ThemeModeController

    @OptIn(ExperimentalSharedTransitionApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 进程重建（配置变更 / 进程回收）时 NavController 会自行恢复回退栈，
        // 这里只在首次创建时按转发来的会话结果决定起始路由。
        val startRoute = intent.getStringExtra(EXTRA_START_ROUTE)
            ?: if (intent.getBooleanExtra(EXTRA_LOGGED_IN, true)) {
                ManaRoutes.HOME
            } else {
                ManaRoutes.LOGIN
            }
        setContent {
            ManaTheme(controller = themeModeController) {
                // 共享元素作用域必须在 Composition 内、NavHost 之上；T4 把 AnimatedContentScope 透传给列表项。
                SharedTransitionLayout {
                    MainScaffold(
                        navController = rememberNavController(),
                        startRoute = startRoute,
                    )
                }
            }
        }
    }

    companion object {
        /** 起始路由（[ManaRoutes.HOME] / [ManaRoutes.LOGIN]），T6 起由本 Activity 自己判定。 */
        const val EXTRA_START_ROUTE = "me.sunzheng.mana.extra.START_ROUTE"

        /** 兼容只转交会话结果的调用方；[EXTRA_START_ROUTE] 优先。 */
        const val EXTRA_LOGGED_IN = "me.sunzheng.mana.extra.LOGGED_IN"

        /** 构造进入本宿主的 Intent；[loggedIn] 决定落在 `home` 还是 `login` 门控路由。 */
        @JvmStatic
        fun intentFor(context: Context, loggedIn: Boolean): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_LOGGED_IN, loggedIn)
                .putExtra(
                    EXTRA_START_ROUTE,
                    if (loggedIn) ManaRoutes.HOME else ManaRoutes.LOGIN,
                )
    }
}
