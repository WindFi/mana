package me.sunzheng.mana.ui.navigation

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.navArgument
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.sunzheng.mana.BangumiDetailsActivity
import me.sunzheng.mana.FeedbackActivity
import me.sunzheng.mana.MyFavoritesActivity
import me.sunzheng.mana.MySettingsActivity
import me.sunzheng.mana.SearchResultActivity
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.ui.home.HomeScreen
import me.sunzheng.mana.ui.host.HostScreen
import me.sunzheng.mana.ui.login.LoginScreen
import me.sunzheng.mana.utils.PreferenceManager
import java.util.UUID
import javax.inject.Inject

/**
 * 唯一 `NavHost`（架构 4.1 / 7.1）。
 *
 * - 一级：`home` / `favorites` / `profile`；
 * - 二级：`detail/{bangumiId}` · `search?q={q}` · `feedback`；
 * - 门控：`login` · `host`（`host` 为对话框路由，节点未配置时自动弹出）；
 * - **`player` 与 `downloads` 不是路由**，终态仍是独立 Activity 宿主 + `startActivity`。
 *
 * T2 期间除 `home` 外的目标页面尚未迁移，因此 `favorites` / `profile` / `detail` / `search` /
 * `feedback` 一律注册为**过渡桥**：`LaunchedEffect` 内拉起旧 Activity 后立即 `popBackStack()`，
 * 保证本单可独立交付；各自对应的子任务完成时删除自己的桥（架构 7.5）。
 */
@Composable
fun ManaNavHost(
    navController: NavHostController,
    startRoute: String = ManaRoutes.HOME,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    NavHost(
        navController = navController,
        startDestination = startRoute,
        modifier = modifier,
    ) {
        composable(ManaRoutes.HOME) {
            HomeScreen(
                onBangumiClick = { entity ->
                    navController.navigate(ManaRoutes.detailRoute(entity.id.toString()))
                },
            )
        }

        composable(ManaRoutes.LOGIN) {
            LoginScreen(
                onLoggedIn = {
                    navController.navigate(ManaRoutes.HOME) {
                        popUpTo(ManaRoutes.LOGIN) { inclusive = true }
                    }
                },
                onOpenHost = { navController.navigate(ManaRoutes.HOST) },
            )
            // 节点未配置 ⇒ 自动弹 host 对话框路由（架构 14 节「节点未配置」）。
            LaunchedEffect(Unit) {
                if (!hasConfiguredHost(context)) {
                    navController.navigate(ManaRoutes.HOST)
                }
            }
        }

        dialog(ManaRoutes.HOST) {
            HostScreen(onConfirmed = { navController.popBackStack() })
        }

        composable(ManaRoutes.FAVORITES) {
            LegacyBridgeRoute(navController) {
                it.startActivity(Intent(it, MyFavoritesActivity::class.java))
            }
        }

        composable(ManaRoutes.PROFILE) {
            LegacyBridgeRoute(navController) {
                it.startActivity(Intent(it, MySettingsActivity::class.java))
            }
        }

        composable(ManaRoutes.FEEDBACK) {
            LegacyBridgeRoute(navController) {
                it.startActivity(Intent(it, FeedbackActivity::class.java))
            }
        }

        composable(
            route = ManaRoutes.SEARCH,
            arguments = listOf(
                navArgument(ManaRoutes.ARG_QUERY) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            val query = entry.arguments?.getString(ManaRoutes.ARG_QUERY)
            LegacyBridgeRoute(navController) { context ->
                val intent = Intent(context, SearchResultActivity::class.java)
                if (!query.isNullOrBlank()) {
                    intent.action = Intent.ACTION_SEARCH
                    intent.putExtra(SearchManager.QUERY, query)
                }
                context.startActivity(intent)
            }
        }

        composable(
            route = ManaRoutes.DETAIL,
            arguments = listOf(
                navArgument(ManaRoutes.ARG_BANGUMI_ID) { type = NavType.StringType },
            ),
        ) { entry ->
            val bangumiId = entry.arguments?.getString(ManaRoutes.ARG_BANGUMI_ID)
            LegacyDetailBridge(navController, bangumiId)
        }
    }
}

/** 旧节点配置读写与基线一致：`global` 私有 SP 的 `host` 键。 */
private fun hasConfiguredHost(context: Context): Boolean =
    context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
        .getString(PreferenceManager.Global.STR_KEY_HOST, "")
        .isNullOrBlank()
        .not()

/**
 * 通用过渡桥：拉起旧 Activity 后立即出栈。
 *
 * `LaunchedEffect` 以 `navController` 为 key，进入该路由只跑一次；用户返回时不会重复拉起。
 */
@Composable
private fun LegacyBridgeRoute(
    navController: NavHostController,
    onStart: (Context) -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(navController) {
        onStart(context)
        navController.popBackStack()
    }
    BridgeSurface()
}

/**
 * `detail` 的过渡桥：旧 `BangumiDetailsActivity` 需要 `Parcelable` 的 [BangumiEntity]，
 * 而路由只能携带 id，因此按 id 从本地库取回实体再拉起（首页数据本就来自本地库）。
 *
 * 该桥只存在于 T2–T3；T4 用 Compose 详情页替换后整段删除。
 */
@Composable
private fun LegacyDetailBridge(
    navController: NavHostController,
    bangumiId: String?,
) {
    val context = LocalContext.current
    val bridgeViewModel: LegacyDetailBridgeViewModel = hiltViewModel()
    LaunchedEffect(bangumiId) {
        val entity = bridgeViewModel.find(bangumiId)
        if (entity != null) {
            context.startActivity(
                Intent(context, BangumiDetailsActivity::class.java).apply {
                    putExtra(BangumiDetailsActivity.ARGS_ID_STR, entity)
                },
            )
        }
        navController.popBackStack()
    }
    BridgeSurface()
}

/** 过渡桥的占位背景：只铺主题色，不画加载态，避免跳旧页前闪一下。 */
@Composable
private fun BridgeSurface() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    )
}

/**
 * 过渡桥专用的最小 ViewModel：只负责按 id 从本地库取回实体（IO 线程）。
 *
 * 落位在本文件内是因为它只服务于 T2 的 `detail` 桥，T4 删除桥时一并删除，不污染业务包。
 */
@HiltViewModel
internal class LegacyDetailBridgeViewModel @Inject constructor(
    private val bangumiDao: BangumiDao,
) : ViewModel() {

    suspend fun find(bangumiId: String?): BangumiEntity? {
        val uuid = bangumiId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { bangumiDao.queryById(uuid) }.getOrNull()
        }
    }
}
