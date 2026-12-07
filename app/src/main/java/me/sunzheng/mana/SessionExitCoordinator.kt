package me.sunzheng.mana

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference
import androidx.lifecycle.Observer
import me.sunzheng.mana.account.auth.SessionStateHolder
import me.sunzheng.mana.ui.navigation.ManaRoutes

/**
 * 「会话被外部清掉」⇒ **任意页面** 都必须离开并回到登录页（openspec change `fix-session-store-defects` design D16）。
 *
 * 为什么需要它：清空信号（[SessionStateHolder.revision]）原本只有 `AccountViewModel` 在听，而它驱动的是
 * `LoginActivity` 里的 NavHost。用户在**播放页 / 搜索页 / 收藏页 / 详情页 / 设置页**（都是独立 Activity）
 * 删除系统账号时，数据虽然清了，界面却停在原地 —— 尤其播放器会继续放音。
 *
 * 做法：进程级监听 [SessionStateHolder.revision]，一旦递增（= 会话被外部清掉）且当前页不在登录门控页，
 * 就 `NEW_TASK|CLEAR_TASK` 启动 [MainActivity] 并路由到 `host` / `login` 门控：**整个返回栈被清掉**
 * （播放器等页面一起 finish，播放器 `onDestroy` 会自行发 `ACTION_RELEASE`/`ACTION_STOP` ⇒ 播放随之停止），
 * 登录壳重新按判据渲染门控路由。当前页已在门控页时不动作，交给它自己的会话判定，避免闪一下重建。
 *
 * 落位说明：T2 起从 `LoginActivity.kt` 抽为独立文件，便于 T6 归档旧壳后仍可复用；T6 起重启目标
 * 改为 `MainActivity`（架构 4.1 / 7.4），门控判断也随单 Activity 架构改为看 NavHost 当前目的地
 * （见 [isLoginGateRoute]）。
 *
 * 生命周期：协调器与进程同寿，`observeForever` 不解除（进程级单例，见 [install] 的幂等）。
 */
class SessionExitCoordinator private constructor(
    private val application: Application,
    private val sessionState: SessionStateHolder
) : Application.ActivityLifecycleCallbacks {

    /** 当前处于 resumed 的 Activity（弱引用，避免持有已销毁页面）。 */
    private var resumedActivity = WeakReference<Activity>(null)

    /** 上一次看到的版本号；`-1` 表示还没收到过回调。只在主线程读写。 */
    private var seenRevision = -1L

    private val revisionObserver = Observer<Long> { revision ->
        val previous = seenRevision
        seenRevision = revision
        onRevisionChanged(previous, revision)
    }

    private fun onRevisionChanged(previous: Long, current: Long) {
        if (!shouldRelocate(previous, current)) {
            return
        }
        val currentActivity = resumedActivity.get()
        if (currentActivity.isAtLoginGate()) {
            Log.i(TAG, "会话被清空：当前已在登录门控页，不重启宿主")
            return
        }
        Log.i(
            TAG,
            "会话被清空 ⇒ 退出当前页面(${currentActivity?.javaClass?.simpleName})并回到登录页"
        )
        application.startActivity(
            MainActivity.intentFor(application, loggedIn = false)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    override fun onActivityResumed(activity: Activity) {
        resumedActivity = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumedActivity.get() === activity) {
            resumedActivity.clear()
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumedActivity.get() === activity) {
            resumedActivity.clear()
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    companion object {
        private const val TAG = "SessionStore"

        @Volatile
        private var installed: SessionExitCoordinator? = null

        /**
         * 幂等安装（由 [LoginActivity] 在 `onCreate` 调用一次；T6 起移交 [MainActivity]）。
         *
         * `observeForever` 会**立刻回调当前值**（初始 `0`），那不是「刚被清掉」的事件，因此
         * [shouldRelocate] 会跳过第一次投递。
         */
        fun install(
            application: Application,
            sessionState: SessionStateHolder
        ): SessionExitCoordinator {
            installed?.let { return it }
            synchronized(this) {
                installed?.let { return it }
                val coordinator = SessionExitCoordinator(application, sessionState)
                application.registerActivityLifecycleCallbacks(coordinator)
                sessionState.revision.observeForever(coordinator.revisionObserver)
                installed = coordinator
                Log.i(TAG, "已安装会话退出协调器：会话被清空后任意页面都会退出并回到登录页")
                return coordinator
            }
        }
    }
}

/**
 * 当前 Activity 是否**已经在登录门控页**上。
 *
 * 旧架构里登录壳是独立 [LoginActivity]，判断退化成类型检查；单 Activity 架构下 `MainActivity`
 * 同时承载「已登录页面」与 `host` / `login` 门控路由，必须再看 NavHost 当前目的地，
 * 否则「主动登出 → 已经落在 Host」会被当成需要退出并重启的登录后页面：
 * 账号监听在 `RECHECK_DELAY_MS` 后补发的 `notifySessionCleared` 会把刚画出来的 Host 整页重建一次。
 */
private fun Activity?.isAtLoginGate(): Boolean = when (this) {
    is LoginActivity -> true
    is MainActivity -> isShowingLoginGate()
    else -> false
}

/**
 * 门控判定应使用的路由。
 *
 * - [hasNavController] 为 `false`（NavHost 尚未组合）：用启动路由 [startRoute] 兜底，它与 NavHost 的
 *   `startDestination` 同源，首帧之前也能得到正确判断；
 * - [hasNavController] 为 `true`：只认 NavHost 的当前目的地。此时 [currentDestinationRoute] 为空
 *   表示还在建图 / 交接，返回 `null`（[isLoginGateRoute] 判 false）—— **不得**回退到启动初值
 *   [startRoute]（登录后它不再更新），否则可能把已登录页误判成门控而漏掉应有的清栈。
 *   判 false 只是让协调器多做一次「清栈回门控」，宁可重启，不可漏清。
 */
internal fun loginGateRoute(
    hasNavController: Boolean,
    currentDestinationRoute: String?,
    startRoute: String?,
): String? = if (hasNavController) currentDestinationRoute else startRoute

/**
 * 登录门控路由：`host`（节点配置）与 `login`（账户页）。
 *
 * 命中任一都表示界面已在登录壳上，没有「已登录页面」需要退出；切换宿主只会让页面重建。
 */
internal fun isLoginGateRoute(route: String?): Boolean =
    route == ManaRoutes.HOST || route == ManaRoutes.LOGIN

/**
 * 该版本号变化是否代表「会话刚被外部清掉」。
 *
 * - 第一次投递（`previous < 0`，LiveData 的初始值）**不算**事件，否则安装即误判并弹出登录页；
 * - 只有**递增**才算（`clearAllSessions` 每次 `postValue` 都会 +1）。
 */
internal fun shouldRelocate(previous: Long, current: Long): Boolean =
    previous >= 0L && current > previous
