package me.sunzheng.mana.ui.navigation

import android.content.Context
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.feedback.FeedbackReason
import me.sunzheng.mana.feedback.FeedbackViewModel
import me.sunzheng.mana.ui.bangumi.BangumiDetailsRoute
import me.sunzheng.mana.ui.bangumi.BangumiPreviewCache
import me.sunzheng.mana.ui.favorites.FavoritesScreen
import me.sunzheng.mana.ui.feedback.FeedbackScreen
import me.sunzheng.mana.ui.TabPage
import me.sunzheng.mana.ui.home.HomeScreen
import me.sunzheng.mana.ui.host.HostScreen
import me.sunzheng.mana.ui.login.LoginScreen
import me.sunzheng.mana.ui.profile.ProfileScreen
import me.sunzheng.mana.ui.search.SearchMotion
import me.sunzheng.mana.ui.search.SearchScreen
import me.sunzheng.mana.ui.search.rememberSearchReduceMotion
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 共享元素作用域下传给列表项 / 详情头图的 CompositionLocal。
 *
 * `SharedTransitionLayout` 只能在同一 Composition 内生效（架构 10.2），因此作用域在
 * [ManaNavHost] 内创建、经这两个 local 下传：首页 / 收藏 / 搜索的封面与详情页头图使用同一个
 * `bangumi-cover-{id}` key，三条入口的动效表现一致。
 *
 * 值为 null 表示当前不在共享元素宿主内（预览 / 单元测试），此时列表项退化为普通封面。
 */
internal val LocalManaSharedTransitionScope =
    staticCompositionLocalOf<SharedTransitionScope?> { null }

/** 当前 `NavHost` 目的地的转场作用域（`composable {}` 的 receiver），供 `Modifier.sharedElement` 使用。 */
internal val LocalManaAnimatedContentScope =
    staticCompositionLocalOf<AnimatedContentScope?> { null }

/**
 * 唯一 `NavHost`（架构 4.1 / 7.1）。
 *
 * - 一级：`home` / `favorites` / `profile`；
 * - 二级：`detail/{bangumiId}` · `search?q={q}` · `feedback`；
 * - 门控：`login` · `host`（`host` 为对话框路由，节点未配置时自动弹出）；
 * - **`player` 与 `downloads` 不是路由**，终态仍是独立 Activity 宿主 + `startActivity`。
 *
 * T4 起 `detail` / `search` / `feedback` 均为真实 Compose 目的地，T2 的过渡桥已全部删除；
 * `SharedTransitionLayout` 在 `NavHost` 之上创建，使列表 → 详情的共享元素在同一 Composition 内生效。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ManaNavHost(
    navController: NavHostController,
    startRoute: String = ManaRoutes.HOME,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reduceSearchMotion = rememberSearchReduceMotion()
    // Host 页用键盘 Go 进账户页时，由账户页首个输入框接手焦点/键盘，保证两页切换「只换内容」（TC-123）。
    var focusLoginUsername by remember { mutableStateOf(false) }
    SharedTransitionLayout(modifier = modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalManaSharedTransitionScope provides this) {
            NavHost(
                navController = navController,
                startDestination = startRoute,
                modifier = Modifier.fillMaxSize(),
            ) {
                composable(
                    route = ManaRoutes.HOME,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { listExitTransition(ExitTransition.None) },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    TabPage(ManaRoutes.HOME) {
                        ProvideTransitionScope {
                            val onBangumiClick = remember(navController) {
                                { entity: BangumiEntity ->
                                    BangumiPreviewCache.remember(entity)
                                    navController.navigate(
                                        ManaRoutes.detailRoute(entity.id.toString()),
                                    )
                                }
                            }
                            HomeScreen(onBangumiClick = onBangumiClick)
                        }
                    }
                }

                // Host 与账户页之间只换内容：关闭路由转场，FAB 保持在原位（TC-123）。
                composable(
                    route = ManaRoutes.LOGIN,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    LoginScreen(
                        autoFocusUsername = focusLoginUsername,
                        onAutoFocusConsumed = { focusLoginUsername = false },
                        onLoggedIn = {
                            navController.navigate(ManaRoutes.HOME) {
                                // 清掉整个登录前图（含可能已被弹出的 HOST），首页成为新的根，
                                // 避免返回时回到登录页/账户页。
                                popUpTo(navController.graph.id) {
                                    inclusive = true
                                }
                                launchSingleTop = true
                            }
                        },
                    )
                    // 节点未配置 ⇒ 自动弹 host 对话框路由（架构 14 节「节点未配置」）。
                    LaunchedEffect(Unit) {
                        if (!hasConfiguredHost(context)) {
                            navController.navigate(ManaRoutes.HOST)
                        }
                    }
                }

                composable(
                    route = ManaRoutes.HOST,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    HostScreen(
                        onConfirmed = { viaIme ->
                            focusLoginUsername = viaIme
                            // 从登录页进入时返回登录页；登出后 HOST 是起始页，则进入账户页。
                            // 不要对起始页调用 popBackStack：部分导航版本会成功弹出 HOST，
                            // 导致登录成功后返回栈里只剩 LOGIN。
                            if (navController.previousBackStackEntry != null) {
                                navController.popBackStack()
                            } else {
                                navController.navigate(ManaRoutes.LOGIN)
                            }
                        },
                    )
                }

                composable(
                    route = ManaRoutes.FAVORITES,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { listExitTransition(ExitTransition.None) },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    TabPage(ManaRoutes.FAVORITES) {
                        ProvideTransitionScope {
                            FavoritesScreen(
                                onBangumiClick = { entity ->
                                    BangumiPreviewCache.remember(entity)
                                    navController.navigate(
                                        ManaRoutes.detailRoute(entity.id.toString()),
                                    )
                                },
                            )
                        }
                    }
                }

                composable(
                    route = ManaRoutes.PROFILE,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    TabPage(ManaRoutes.PROFILE) {
                        ProfileScreen()
                    }
                }

                composable(ManaRoutes.FEEDBACK) {
                    ProvideTransitionScope {
                        FeedbackRoute(onBack = { navController.popBackStack() })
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
                    enterTransition = { SearchMotion.enterTransition(reduceMotion = reduceSearchMotion) },
                    // Preserve KeepUntilTransitionsFinished when navigating to DETAIL for shared element flight.
                    exitTransition = {
                        listExitTransition(
                            with(SearchMotion) { exitTransition(reduceMotion = reduceSearchMotion) },
                        )
                    },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { SearchMotion.popExitTransition(reduceMotion = reduceSearchMotion) },
                ) { entry ->
                    val query = entry.arguments?.getString(ManaRoutes.ARG_QUERY)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(2f),
                    ) {
                        ProvideTransitionScope {
                            SearchScreen(
                                initialQuery = query,
                                onBack = {
                                    if (navController.currentBackStackEntry?.destination?.route == ManaRoutes.SEARCH) {
                                        navController.popBackStack()
                                    }
                                },
                                onBangumiClick = { entity ->
                                    if (navController.currentBackStackEntry?.destination?.route == ManaRoutes.SEARCH) {
                                        BangumiPreviewCache.remember(entity)
                                        navController.navigate(
                                            ManaRoutes.detailRoute(entity.id.toString()),
                                        ) {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                composable(
                    route = ManaRoutes.DETAIL,
                    arguments = listOf(
                        navArgument(ManaRoutes.ARG_BANGUMI_ID) { type = NavType.StringType },
                    ),
                    // 对齐旧版（master `18aab06`）的 Activity 场景转场（复刻映射见下）：
                    // - 旧版 `BangumiDetailsActivity` 用 `ActivityOptionsCompat.makeSceneTransitionAnimation`
                    //   启动，主题链最终继承 `android:Theme.Material`，因此拿到平台默认
                    //   `windowEnterTransition=@android:transition/fade`（Fade，300ms，FastOutSlowIn）
                    //   与 `windowSharedElementEnterTransition/ExitTransition=@android:transition/move`
                    //   （ChangeBounds+ChangeTransform+ChangeClipBounds+ChangeImageTransform，300ms）。
                    // - 这里用同一条 `fadeIn(tween(300, FastOutSlowInEasing))` 复刻「整页淡入」：
                    //   详情整条路由（含不透明底）从 0 淡到 1，透过它看到被 KeepUntilTransitionsFinished
                    //   保留的来源列表页 ⇒ 与旧版「新 Activity 淡入覆盖旧页面快照」同观感，同时这段真实
                    //   动画让转场真的跑起来，bangumi-cover-{id} 才能配成 match、封面连续飞行。
                    // - 不能用 `initialAlpha = 1f`（alpha 1→1 是空动画，Transition 不会启动，转场 0 时长，
                    //   共享元素退化成两端静态封面）；也不要再引入「不可见时钟」类 hack。
                    enterTransition = {
                        fadeIn(
                            animationSpec = tween(300, easing = FastOutSlowInEasing),
                        )
                    },
                    // 旧版没有单独设 `windowExitTransition` / `windowReturnTransition`，
                    // 框架默认返回 = 进入的 reverse（`@android:transition/fade`，300ms，FastOutSlowIn）。
                    // 这里显式补同参数 `fadeOut`：详情淡出 300ms，共享元素同用 300ms `BoundsTransform`
                    // 飞回被点条目，两个方向都对齐旧版。
                    popExitTransition = {
                        fadeOut(
                            animationSpec = tween(300, easing = FastOutSlowInEasing),
                        )
                    },
                ) { entry ->
                    val bangumiId = entry.arguments?.getString(ManaRoutes.ARG_BANGUMI_ID).orEmpty()
                    // 从搜索键盘里进入详情时收起 IME，避免详情页底下残留键盘（用户验收遗留项）。
                    val keyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(Unit) { keyboard?.hide() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 这里不再铺一层不透明主题底：`BangumiDetailsScreen` 的根 Box 已经用
                            // 同一个 `MaterialTheme.colorScheme.background` 铺满整页（含状态栏区域），
                            // 且与详情内容在同一帧绘制，来源页文字透不过来（MANA-24 不回退）；
                            // 重复一层底色只会多一次整页绘制，没有任何视觉收益。
                            // **也不要在这里叠内容 alpha 淡入**：alpha 从 0 起会让底色单独暴露
                            // 2–5 帧，浅色模式就是「整页白闪」（含状态栏区域，真机实测），
                            // 深色模式只是恰好看不出来。页面级 300ms 淡入 / 淡出由本 route 的
                            // `enterTransition` / `popExitTransition` 提供，共享元素只负责封面飞行，
                            // 其起点已在列表页侧修到与被点条目一致
                            // （`initialAlpha = 1f` 是旧口径，已随 `cb17c36` 移除）。
                            // 高于搜索（2f）：搜索→详情时详情始终画在来源页之上，不出现来源文字透出。
                            .zIndex(3f),
                    ) {
                        ProvideTransitionScope {
                            BangumiDetailsRoute(
                                bangumiId = bangumiId,
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 把当前目的地的 `AnimatedContentScope` 下传，列表项与详情头图据此挂共享元素。 */
@Composable
private fun AnimatedContentScope.ProvideTransitionScope(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalManaAnimatedContentScope provides this) {
        content()
    }
}

/**
 * 列表页（首页 / 收藏 / 搜索结果）在**进入详情**时的退出转场。
 *
 * 共享元素 `bangumi-cover-{id}` 的起点是来源列表项里的那张封面：只有来源页在详情进入转场的
 * 300ms 内仍在组合里，库才能把「出/入」两个 `sharedElement` 配成一次 match，并从来源封面的
 * 实时 bounds 动画到详情头图。
 *
 * 若来源页用 [ExitTransition.None]（没有退出动画），它的出组合条件在第一帧就满足：详情页的
 * 封面只能拿到自己的 lookahead bounds，`configureActiveMatch` 退化成「起点 = 终点」，观感就是
 * 进入方向没有动效；返回方向一直正常，因为详情页的 `popExitTransition` 是 300ms `FastOutSlowIn`
 * 淡出，来源页（详情）在整个转场里都不会被回收。
 *
 * 因此只在目标目的地是 [ManaRoutes.DETAIL] 时用 [ExitTransition.KeepUntilTransitionsFinished]
 * 把来源页保留到转场结束；其余去向（切栏 / 搜索 / 反馈 / 返回）仍用 [fallback]，不改变既有转场。
 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.listExitTransition(
    fallback: ExitTransition,
): ExitTransition =
    if (targetState.destination.route == ManaRoutes.DETAIL) {
        ExitTransition.KeepUntilTransitionsFinished
    } else {
        fallback
    }

/**
 * 反馈页路由宿主（T4 把 `feedback` 并入 NavHost）。
 *
 * 页面渲染与提交契约完全来自 T5 的 [FeedbackScreen] / [FeedbackViewModel]；本函数只补上
 * 「原因文案取资源 → 校验 → 提交 → 结果提示 / 返回」的宿主逻辑（与 `FeedbackActivity` 同口径）。
 */
@Composable
private fun FeedbackRoute(
    onBack: () -> Unit,
    viewModel: FeedbackViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // 文案统一走 stringResource：Compose 内不通过 LocalContext 查资源
    // (lint: LocalContextGetResourceValueCall)。
    val sendFromSuffix = stringResource(
        R.string.compose_feedback_send_from,
        stringResource(context.applicationInfo.labelRes),
    )
    val feedbackFailedText = stringResource(R.string.compose_feedback_failed)
    val reasonLabels = mapOf(
        FeedbackReason.NO_AUDIO to stringResource(R.string.compose_feedback_reason_no_audio),
        FeedbackReason.NO_VIDEO to stringResource(R.string.compose_feedback_reason_no_video),
        FeedbackReason.NO_AV to stringResource(R.string.compose_feedback_reason_no_av),
        FeedbackReason.OTHER to stringResource(R.string.compose_feedback_reason_other),
    )

    fun submitFeedback() {
        val reasonLabel = viewModel.uiState.value.reason?.let { reasonLabels[it] }
        val validationError = viewModel.validationError(reasonLabel, sendFromSuffix)
        if (validationError != null) {
            viewModel.onValidationFailed(validationError)
            return
        }
        viewModel.buildMessage(reasonLabel)?.let { viewModel.sendFeedback(it) }
        viewModel.markSubmitting()
        scope.launch {
            // 只关心终态；LaunchedEffect 的作用域在离开路由时取消，不残留观察者。
            val result = viewModel.submit().asFlow().first { it.code != Status.LOADING }
            when (result.code) {
                Status.SUCCESS -> viewModel.onSubmitResult(success = true)
                Status.ERROR -> viewModel.onSubmitResult(
                    success = false,
                    message = result.message ?: feedbackFailedText,
                )

                else -> Unit
            }
        }
    }

    FeedbackScreen(
        state = state,
        onReasonSelected = viewModel::selectReason,
        onContentChanged = viewModel::onContentChanged,
        onSubmit = ::submitFeedback,
        onBack = onBack,
        onMessageConsumed = viewModel::consumeMessage,
        onSubmitted = onBack,
    )
}

/** 旧节点配置读写与基线一致：`global` 私有 SP 的 `host` 键。 */
private fun hasConfiguredHost(context: Context): Boolean =
    context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
        .getString(PreferenceManager.Global.STR_KEY_HOST, "")
        .isNullOrBlank()
        .not()
