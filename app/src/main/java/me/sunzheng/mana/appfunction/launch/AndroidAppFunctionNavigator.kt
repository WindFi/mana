package me.sunzheng.mana.appfunction.launch

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.sunzheng.mana.MainActivity
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.appfunction.di.AppFunctionMainDispatcher
import me.sunzheng.mana.appfunction.domain.ActivityLaunchResult
import me.sunzheng.mana.appfunction.domain.AppFunctionNavigator
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure JVM-testable coordinator confirming that a launched Activity actually resumed.
 *
 * 用于检测 Android 14-17 后台启动 Activity（BAL）静默拦截的纯协调器；
 * 注册回调后触发启动，并在 `finally` 中无条件注销回调以防止泄漏。
 */
internal class LaunchConfirmationCoordinator(
    private val mainDispatcher: CoroutineDispatcher,
    private val timeoutMs: Long = DEFAULT_LAUNCH_TIMEOUT_MS,
) {

    suspend fun launchAndConfirm(
        registerResumeListener: (onResumed: () -> Unit) -> () -> Unit,
        startActivity: () -> Unit,
    ): ActivityLaunchResult {
        val resumed = CompletableDeferred<Unit>()
        val unregister = registerResumeListener {
            resumed.complete(Unit)
        }
        return try {
            val startResult = withContext(mainDispatcher) {
                try {
                    startActivity()
                    null
                } catch (se: SecurityException) {
                    ActivityLaunchResult.Blocked("BAL denied: SecurityException")
                }
            }
            if (startResult != null) {
                return startResult
            }
            val confirmed = withTimeoutOrNull(timeoutMs) {
                resumed.await()
                true
            }
            if (confirmed == true) {
                ActivityLaunchResult.Launched
            } else {
                ActivityLaunchResult.Blocked("Activity did not resume within ${timeoutMs}ms")
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            unregister()
        }
    }

    companion object {
        const val DEFAULT_LAUNCH_TIMEOUT_MS = 1500L
    }
}

@Singleton
internal class AndroidAppFunctionNavigator @Inject constructor(
    private val application: Application,
    @param:AppFunctionMainDispatcher private val mainDispatcher: CoroutineDispatcher,
) : AppFunctionNavigator {

    private val coordinator = LaunchConfirmationCoordinator(
        mainDispatcher = mainDispatcher,
        timeoutMs = LaunchConfirmationCoordinator.DEFAULT_LAUNCH_TIMEOUT_MS,
    )

    override suspend fun openBangumiDetail(bangumiId: UUID): ActivityLaunchResult {
        val intent = MainActivity.intentForDetail(application, bangumiId.toString())
        return launchTarget(MainActivity::class.java, intent)
    }

    override suspend fun playEpisode(
        bangumiId: UUID,
        episodeId: UUID,
        position: Int,
    ): ActivityLaunchResult {
        val intent = VideoPlayerActivity.newInstance(
            context = application,
            bangumiId = bangumiId,
            episodeId = episodeId,
            position = position,
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchTarget(VideoPlayerActivity::class.java, intent)
    }

    private suspend fun launchTarget(
        targetClass: Class<out Activity>,
        intent: Intent,
    ): ActivityLaunchResult = coordinator.launchAndConfirm(
        registerResumeListener = { onResumed ->
            val callbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    if (targetClass.isInstance(activity)) {
                        onResumed()
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
            application.registerActivityLifecycleCallbacks(callbacks)
            return@launchAndConfirm { application.unregisterActivityLifecycleCallbacks(callbacks) }
        },
        startActivity = { application.startActivity(intent) },
    )
}
