package me.sunzheng.mana.download.ui

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.ui.bangumi.BangumiDetailsRoute
import me.sunzheng.mana.ui.download.DownloadManagerScreen
import me.sunzheng.mana.ui.download.DownloadPathGateway
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import javax.inject.Inject

/**
 * 下载管理页的 Activity 宿主(架构 4.1: 下载管理不是主壳层 NavHost 路由).
 *
 * 保留 Activity 而不是并入 `MainActivity` 的唯一原因: 它同时是下载前台通知
 * `PendingIntent` 的目标, **通知契约不变**. 继承 [ComponentActivity] 并禁用 ForceDark,
 * 避免 `AppCompatDelegate` 覆盖 `Configuration.uiMode` 导致浅色模式下与主壳层样式不一致;
 * 内部用双目的地 `NavHost` (`download_manager` -> `ManaRoutes.DETAIL`)承接点击任务条目跳番剧详情并保留列表滚动位置;
 * 顶栏返回, 并发菜单, 路径 / 权限对话框与任务行都复用公共组件.
 *
 * 入口: 下载前台通知, 详情页顶栏, 我的页下载管理行(均为 `startActivity`).
 */
@AndroidEntryPoint
class DownloadManagerActivity : ComponentActivity() {

    @Inject
    lateinit var downloadPathGateway: DownloadPathGateway

    @Inject
    lateinit var themeModeController: ThemeModeController

    private val viewModel by viewModels<DownloadManagerViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.decorView.isForceDarkAllowed = false
        }
        setContent {
            ManaTheme(controller = themeModeController) {
                val bgArgb = MaterialTheme.colorScheme.background.toArgb()
                LaunchedEffect(bgArgb) {
                    window.setBackgroundDrawable(bgArgb.toDrawable())
                }
                val navController = rememberNavController()
                CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_DOWNLOAD_MANAGER,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        composable(ROUTE_DOWNLOAD_MANAGER) {
                            DownloadManagerScreen(
                                viewModel = viewModel,
                                downloadPathGateway = downloadPathGateway,
                                onBack = { onBackPressedDispatcher.onBackPressed() },
                                onPlay = { row ->
                                    startActivity(
                                        VideoPlayerActivity.newInstance(
                                            context = this@DownloadManagerActivity,
                                            bangumiId = row.bangumiId,
                                            episodeId = row.episodeId,
                                            position = 0,
                                        )
                                    )
                                },
                                onOpenDetail = { row ->
                                    if (navController.currentDestination?.route == ROUTE_DOWNLOAD_MANAGER) {
                                        navController.navigate(
                                            ManaRoutes.detailRoute(row.bangumiId.toString())
                                        ) {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                            )
                        }
                        composable(
                            route = ManaRoutes.DETAIL,
                            arguments = listOf(
                                navArgument(ManaRoutes.ARG_BANGUMI_ID) {
                                    type = NavType.StringType
                                },
                            ),
                            enterTransition = {
                                fadeIn(
                                    animationSpec = tween(300, easing = FastOutSlowInEasing),
                                )
                            },
                            popExitTransition = {
                                fadeOut(
                                    animationSpec = tween(300, easing = FastOutSlowInEasing),
                                )
                            },
                        ) { entry ->
                            val bangumiId =
                                entry.arguments?.getString(ManaRoutes.ARG_BANGUMI_ID).orEmpty()
                            BangumiDetailsRoute(
                                bangumiId = bangumiId,
                                onBack = {
                                    if (navController.currentDestination?.route == ManaRoutes.DETAIL) {
                                        navController.popBackStack()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val ROUTE_DOWNLOAD_MANAGER = "download_manager"
    }
}
