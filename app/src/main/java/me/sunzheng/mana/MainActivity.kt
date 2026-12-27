package me.sunzheng.mana

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay
import me.sunzheng.mana.account.AccountViewModel
import me.sunzheng.mana.account.auth.SessionStateHolder
import me.sunzheng.mana.ui.MainScaffold
import me.sunzheng.mana.ui.motion.SplashLogoMotion
import me.sunzheng.mana.ui.motion.SplashThemeTokens
import me.sunzheng.mana.ui.motion.resolveSplashThemeTokens
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.SplashThemeRegistry
import me.sunzheng.mana.ui.theme.ThemeModeController
import me.sunzheng.mana.ui.theme.resolveActiveSplashThemeKey
import me.sunzheng.mana.ui.theme.resolveSplashOverlayToApply
import java.util.UUID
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

    /** Optional validated deep-link route consumed only after leaving login gate routes. */
    private var pendingTargetRoute by mutableStateOf<String?>(null)

    /**
     * 当前 `NavHost` 的控制器；用于回答「壳是不是已经停在登录门控页」。
     *
     * [SessionExitCoordinator] 需要在「会话被清掉」时判断当前页是不是登录壳：若是就不重启宿主。
     * 旧架构这条判断靠 `resumedActivity is LoginActivity`；单 Activity 架构下只能看 NavHost 的当前目的地。
     * 只在 Compose 内赋值（`SideEffect`），持有方是 Activity 自身，不会泄漏到进程级协调器。
     */
    private var navController: NavHostController? = null

    private var splashTokens: SplashThemeTokens? = null
    private var showSplashMotion by mutableStateOf(false)
    private var splashComposeReady by mutableStateOf(false)
    private var splashSystemDismissed by mutableStateOf(false)
    private var splashSystemBarsReleased by mutableStateOf(false)
    private var splashMotionDone by mutableStateOf(false)

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SplashThemeEntryPoint {
        fun themeModeController(): ThemeModeController
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // FIX-8: Read ThemeMode via Hilt EntryPoint before super.onCreate()/installSplashScreen()
        // because field injection has not run yet.
        val initialThemeMode = EntryPointAccessors.fromApplication(
            applicationContext,
            SplashThemeEntryPoint::class.java,
        ).themeModeController().themeMode.value
        val isConfigNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val activeThemeKey = resolveActiveSplashThemeKey(initialThemeMode, isConfigNight)
        val activeSpec = SplashThemeRegistry.Default.resolve(activeThemeKey)
        val overlayRes = resolveSplashOverlayToApply(
            spec = activeSpec,
            isConfigNight = isConfigNight,
            sdkInt = Build.VERSION.SDK_INT,
        )
        if (overlayRes != null) {
            theme.applyStyle(overlayRes, true)
        }
        // FIX-4a: Snapshot splash theme attributes before installSplashScreen() switches to postSplashScreenTheme.
        splashTokens = resolveSplashThemeTokens(theme, resources, fallbackSpec = activeSpec)
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SessionExitCoordinator.install(application, sessionState)

        startRoute = resolveStartRouteFromIntent()
        pendingTargetRoute = parseAllowedTargetRoute(intent)
        showSplashMotion = shouldShowSplashMotion(
            hasSavedInstanceState = savedInstanceState != null,
            hasStartRouteExtra = intent.hasExtra(EXTRA_START_ROUTE),
            hasLoggedInExtra = intent.hasExtra(EXTRA_LOGGED_IN),
            allowedTargetRoute = pendingTargetRoute,
        )
        if (!showSplashMotion) {
            splashSystemDismissed = true
            splashSystemBarsReleased = true
            splashMotionDone = true
        }
        splashScreen.setKeepOnScreenCondition {
            shouldKeepSystemSplash(
                showSplashMotion = showSplashMotion,
                splashComposeReady = splashComposeReady,
                startRouteReady = startRoute != null,
            )
        }
        if (showSplashMotion) {
            splashScreen.setOnExitAnimationListener { provider ->
                provider.remove()
                splashSystemDismissed = true
            }
        }
        setContent {
            // FIX-4b: Keep overlay mounted through 900ms exit while releasing system bars at 720ms.
            val splashOverlayActive = showSplashMotion && !splashMotionDone
            val splashSystemBarsOwned = splashOverlayActive && !splashSystemBarsReleased
            LaunchedEffect(showSplashMotion, splashComposeReady, splashSystemDismissed) {
                if (showSplashMotion && splashComposeReady && !splashSystemDismissed) {
                    delay(SPLASH_EXIT_WATCHDOG_MS)
                    splashSystemDismissed = true
                }
            }
            ManaTheme(
                controller = themeModeController,
                applySystemBars = !splashSystemBarsOwned,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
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
                            val controller = rememberNavController()
                            SideEffect { navController = controller }
                            val currentBackStackEntry by controller.currentBackStackEntryAsState()
                            val currentDestinationRoute = currentBackStackEntry?.destination?.route
                            val targetRoute = pendingTargetRoute
                            LaunchedEffect(targetRoute, currentDestinationRoute) {
                                if (targetRoute != null &&
                                    shouldConsumePendingTargetRoute(targetRoute, currentDestinationRoute)
                                ) {
                                    controller.navigate(targetRoute) {
                                        launchSingleTop = true
                                    }
                                    pendingTargetRoute = null
                                }
                            }
                            MainScaffold(
                                navController = controller,
                                startRoute = route,
                            )
                        }
                    }
                    if (splashOverlayActive) {
                        SplashLogoMotion(
                            start = splashSystemDismissed,
                            contentReady = route != null,
                            tokens = splashTokens,
                            systemBarsReleased = splashSystemBarsReleased,
                            onFirstFrame = { splashComposeReady = true },
                            onReleaseSystemBars = { splashSystemBarsReleased = true },
                            onFinished = { splashMotionDone = true },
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val allowedRoute = parseAllowedTargetRoute(intent)
        allowedRoute?.let { pendingTargetRoute = it }
        if (allowedRoute != null ||
            intent.hasExtra(EXTRA_START_ROUTE) ||
            intent.hasExtra(EXTRA_LOGGED_IN)
        ) {
            // Double-clear splash immediately on deep-link or explicit route interruption.
            if (showSplashMotion && !splashMotionDone) {
                splashSystemBarsReleased = true
                splashMotionDone = true
            }
        }
    }

    /**
     * 壳当前是否停在登录门控页（`host` / `login`）。
     *
     * `SessionExitCoordinator` 据此避免「已经在登录壳还再 `NEW_TASK|CLEAR_TASK` 重建宿主」：
     * 主动登出先清会话（账号库删除账号会被系统账号监听当成「外部删除」，400ms 后广播一次
     * `notifySessionCleared`），此时宿主已经落在 `host`；若再重启一次，就会把刚画出来的 Host 页
     * 整页重建（用户可见「闪一下」）。
     *
     * `NavHost` 还没组合（控制器为 null）时才用 [startRoute] 兜底，它与 NavHost 的
     * `startDestination` 同源；控制器已存在但暂时取不到当前目的地时按「不在门控」返回 false ——
     * 宁可让协调器重启宿主（清栈），也不能误判成已在门控而漏掉应有的清理。
     */
    internal fun isShowingLoginGate(): Boolean {
        val controller = navController
        return isLoginGateRoute(
            loginGateRoute(
                hasNavController = controller != null,
                currentDestinationRoute = controller?.currentDestination?.route,
                startRoute = startRoute,
            ),
        )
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

        /** Optional validated detail route consumed after session gate resolves to `home`. */
        const val EXTRA_TARGET_ROUTE = "me.sunzheng.mana.extra.TARGET_ROUTE"

        /** 构造进入本宿主的 Intent；[loggedIn] 决定落在 `home` 还是登录前的 `host` 门控路由。 */
        @JvmStatic
        fun intentFor(context: Context, loggedIn: Boolean): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_LOGGED_IN, loggedIn)
                .putExtra(
                    EXTRA_START_ROUTE,
                    if (loggedIn) ManaRoutes.HOME else ManaRoutes.HOST,
                )

        internal const val DETAIL_LAUNCH_FLAGS =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP

        /** Construct an Intent targeting a specific bangumi detail route while preserving home gating. */
        @JvmStatic
        fun intentForDetail(context: Context, bangumiId: String): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_TARGET_ROUTE, ManaRoutes.detailRoute(bangumiId))
                .addFlags(DETAIL_LAUNCH_FLAGS)
    }
}

/**
 * Pure allow-list parser for external target routes delivered to [MainActivity].
 *
 * Only `detail/<valid UUID>` is accepted so arbitrary or login-gate routes cannot be injected.
 */
internal fun parseAllowedTargetRoute(route: String?): String? {
    val trimmed = route?.trim().orEmpty()
    if (!trimmed.startsWith("detail/")) return null
    val rawId = trimmed.removePrefix("detail/")
    if (rawId.isEmpty() || rawId.contains('/') || rawId.contains('?') || rawId.contains('#')) {
        return null
    }
    val uuid = runCatching { UUID.fromString(rawId) }.getOrNull() ?: return null
    return ManaRoutes.detailRoute(uuid.toString())
}

internal fun parseAllowedTargetRoute(intent: Intent?): String? =
    parseAllowedTargetRoute(intent?.getStringExtra(MainActivity.EXTRA_TARGET_ROUTE))

internal const val SPLASH_EXIT_WATCHDOG_MS = 150L

/**
 * Pure launch policy deciding whether the Option D cold-start splash overlay should run.
 */
internal fun shouldShowSplashMotion(
    hasSavedInstanceState: Boolean,
    hasStartRouteExtra: Boolean,
    hasLoggedInExtra: Boolean,
    allowedTargetRoute: String?,
): Boolean =
    !hasSavedInstanceState &&
        !hasStartRouteExtra &&
        !hasLoggedInExtra &&
        allowedTargetRoute == null

/**
 * Pure condition for `SplashScreen.setKeepOnScreenCondition`.
 *
 * When Option D runs, only waits for the Compose first frame (startRoute is gated in Compose).
 * When splash is skipped (e.g. cold-start deep link), waits for startRoute to avoid white flash.
 */
internal fun shouldKeepSystemSplash(
    showSplashMotion: Boolean,
    splashComposeReady: Boolean,
    startRouteReady: Boolean,
): Boolean =
    if (showSplashMotion) {
        !splashComposeReady
    } else {
        !startRouteReady
    }

/**
 * Determines whether a validated external target route can be navigated right now.
 *
 * Uses the active NavHost destination rather than the initial `startRoute`, because logging in
 * navigates from `host`/`login` to `home` without recreating [MainActivity].
 */
internal fun shouldConsumePendingTargetRoute(
    targetRoute: String?,
    currentDestinationRoute: String?,
): Boolean =
    !targetRoute.isNullOrBlank() &&
        !currentDestinationRoute.isNullOrBlank() &&
        !isLoginGateRoute(currentDestinationRoute)
