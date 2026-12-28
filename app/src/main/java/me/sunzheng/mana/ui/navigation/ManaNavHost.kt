package me.sunzheng.mana.ui.navigation

import android.content.Context
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.asFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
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
import me.sunzheng.mana.ui.TabPage
import me.sunzheng.mana.ui.bangumi.BangumiDetailsRoute
import me.sunzheng.mana.ui.bangumi.BangumiPreviewCache
import me.sunzheng.mana.ui.favorites.FavoritesScreen
import me.sunzheng.mana.ui.feedback.FeedbackScreen
import me.sunzheng.mana.ui.home.HomeScreen
import me.sunzheng.mana.ui.host.HostScreen
import me.sunzheng.mana.ui.login.LoginScreen
import me.sunzheng.mana.ui.motion.BangumiCoverFlightController
import me.sunzheng.mana.ui.motion.BangumiCoverFlightOverlay
import me.sunzheng.mana.ui.motion.LocalBangumiCoverFlightController
import me.sunzheng.mana.ui.motion.LocalCoverAnchorRoute
import me.sunzheng.mana.ui.motion.LocalReducedMotion
import me.sunzheng.mana.ui.motion.bangumiCoverFlightRoot
import me.sunzheng.mana.ui.profile.ProfileScreen
import me.sunzheng.mana.ui.search.SearchMotion
import me.sunzheng.mana.ui.search.SearchScreen
import me.sunzheng.mana.ui.search.rememberSearchReduceMotion
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager

private val CoverSourceRoutes = setOf(
    ManaRoutes.HOME,
    ManaRoutes.FAVORITES,
    ManaRoutes.SEARCH,
)

/**
 * Single `NavHost` (architecture 4.1 / 7.1).
 *
 * - Primary: `home` / `favorites` / `profile`;
 * - Secondary: `detail/{bangumiId}`, `search?q={q}`, `feedback`;
 * - Gate: `login`, `host`;
 * - Cover transitions between list routes and `detail` run via [BangumiCoverFlightOverlay]
 *   without wrapping `NavHost` in a persistent `SharedTransitionLayout` / `LookaheadScope`.
 */
@Composable
fun ManaNavHost(
    navController: NavHostController,
    startRoute: String = ManaRoutes.HOME,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val host = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
            .getString(PreferenceManager.Global.STR_KEY_HOST, "")
            .orEmpty()
    }
    val reduceSearchMotion = rememberSearchReduceMotion()
    val reduceCoverMotion = reduceSearchMotion || (LocalReducedMotion.current == true)
    // Focus handoff between HOST IME Go and LOGIN username field (TC-123).
    var focusLoginUsername by remember { mutableStateOf(false) }
    val coverFlightController = remember { BangumiCoverFlightController() }

    DisposableEffect(navController, coverFlightController, reduceCoverMotion) {
        var previousRoute: String? = navController.currentBackStackEntry?.destination?.route
        val listener = NavController.OnDestinationChangedListener { _, destination, _ ->
            val nextRoute = destination.route
            val prev = previousRoute
            previousRoute = nextRoute
            if (prev == ManaRoutes.DETAIL && nextRoute != null && nextRoute in CoverSourceRoutes) {
                coverFlightController.prepareReturnFlight(
                    targetRoute = nextRoute,
                    reduceMotion = reduceCoverMotion,
                )
            } else if (nextRoute != ManaRoutes.DETAIL && nextRoute !in CoverSourceRoutes) {
                coverFlightController.cancelAndRestore()
            }
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose {
            navController.removeOnDestinationChangedListener(listener)
            coverFlightController.cancelAndRestore()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .bangumiCoverFlightRoot(coverFlightController),
    ) {
        CompositionLocalProvider(
            LocalBangumiCoverFlightController provides coverFlightController,
        ) {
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
                        CompositionLocalProvider(LocalCoverAnchorRoute provides ManaRoutes.HOME) {
                            val onBangumiClick = remember(
                                navController,
                                coverFlightController,
                                host,
                                reduceCoverMotion,
                            ) {
                                { entity: BangumiEntity ->
                                    val bangumiId = entity.id.toString()
                                    coverFlightController.prepareEnterFlight(
                                        sourceRoute = ManaRoutes.HOME,
                                        bangumiId = bangumiId,
                                        coverUrl = resolveBangumiCoverUrl(host, entity),
                                        placeholderColor = entity.coverImage?.dominantColor
                                            ?: entity.cover_color,
                                        reduceMotion = reduceCoverMotion,
                                    )
                                    BangumiPreviewCache.remember(entity)
                                    navController.navigate(
                                        ManaRoutes.detailRoute(bangumiId),
                                    )
                                }
                            }
                            HomeScreen(onBangumiClick = onBangumiClick)
                        }
                    }
                }

                // Host and login switch content only without transition (TC-123).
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
                                popUpTo(navController.graph.id) {
                                    inclusive = true
                                }
                                launchSingleTop = true
                            }
                        },
                    )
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
                        CompositionLocalProvider(LocalCoverAnchorRoute provides ManaRoutes.FAVORITES) {
                            FavoritesScreen(
                                onBangumiClick = { entity ->
                                    val bangumiId = entity.id.toString()
                                    coverFlightController.prepareEnterFlight(
                                        sourceRoute = ManaRoutes.FAVORITES,
                                        bangumiId = bangumiId,
                                        coverUrl = resolveBangumiCoverUrl(host, entity),
                                        placeholderColor = entity.coverImage?.dominantColor
                                            ?: entity.cover_color,
                                        reduceMotion = reduceCoverMotion,
                                    )
                                    BangumiPreviewCache.remember(entity)
                                    navController.navigate(
                                        ManaRoutes.detailRoute(bangumiId),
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
                    FeedbackRoute(onBack = { navController.popBackStack() })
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
                    // Preserve KeepUntilTransitionsFinished when navigating to DETAIL for cover flight.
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
                        CompositionLocalProvider(LocalCoverAnchorRoute provides ManaRoutes.SEARCH) {
                            SearchScreen(
                                initialQuery = query,
                                onBack = {
                                    if (navController.currentBackStackEntry?.destination?.route == ManaRoutes.SEARCH) {
                                        navController.popBackStack()
                                    }
                                },
                                onBangumiClick = { entity ->
                                    if (navController.currentBackStackEntry?.destination?.route == ManaRoutes.SEARCH) {
                                        val bangumiId = entity.id.toString()
                                        coverFlightController.prepareEnterFlight(
                                            sourceRoute = ManaRoutes.SEARCH,
                                            bangumiId = bangumiId,
                                            coverUrl = resolveBangumiCoverUrl(host, entity),
                                            placeholderColor = entity.coverImage?.dominantColor
                                                ?: entity.cover_color,
                                            reduceMotion = reduceCoverMotion,
                                        )
                                        BangumiPreviewCache.remember(entity)
                                        navController.navigate(
                                            ManaRoutes.detailRoute(bangumiId),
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
                    val bangumiId = entry.arguments?.getString(ManaRoutes.ARG_BANGUMI_ID).orEmpty()
                    val keyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(Unit) { keyboard?.hide() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(3f),
                    ) {
                        CompositionLocalProvider(LocalCoverAnchorRoute provides ManaRoutes.DETAIL) {
                            BangumiDetailsRoute(
                                bangumiId = bangumiId,
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }

            BangumiCoverFlightOverlay(
                controller = coverFlightController,
                modifier = Modifier.zIndex(10f),
            )
        }
    }
}

private fun resolveBangumiCoverUrl(host: String, entity: BangumiEntity): String? =
    (entity.image ?: entity.coverImage?.url)
        ?.takeIf { it.isNotBlank() }
        ?.let { HostUtil.makeUp(host, it) }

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
