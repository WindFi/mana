package me.sunzheng.mana.videoplayer.floating

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

internal enum class VisibilityTransition {
    NONE,
    ENTERED_BACKGROUND,
    ENTERED_FOREGROUND
}

/**
 * Pure Kotlin process visibility counter and playback session state machine.
 * Contains no Android framework references so it can be unit-tested directly on plain JVM.
 *
 * Core invariants:
 * 1. onActivityStarted(): increments startedCount unconditionally; if isAppInBackground was true,
 *    resets isAppInBackground and isClosedByUserInBackground to false and returns ENTERED_FOREGROUND.
 * 2. onActivityStopped(isChangingConfigurations, isPlayerActivity, isActivityFinishing):
 *    - If isPlayerActivity && isActivityFinishing, sets isPlayerFinishing = true immediately.
 *    - Decrements startedCount with lower bound 0 unconditionally.
 *    - Only when startedCount == 0 && !isChangingConfigurations && !isAppInBackground does it set
 *      isAppInBackground = true and return ENTERED_BACKGROUND.
 * 3. onPlayerSessionActive(snapshot): validates snapshot, updates activeSessionSnapshot, and
 *    resets isPlayerFinishing = false.
 * 4. onPlayerSessionCleared(): resets activeSessionSnapshot, isPlayerFinishing, and
 *    isClosedByUserInBackground.
 */
internal class AppVisibilityStateMachine {
    var startedCount: Int = 0
        private set
    var isAppInBackground: Boolean = false
        private set
    var activeSessionSnapshot: PlaybackSessionSnapshot? = null
        private set
    var isPlayerFinishing: Boolean = false
        private set
    var isClosedByUserInBackground: Boolean = false
        private set

    fun onActivityStarted(): VisibilityTransition {
        startedCount += 1
        if (isAppInBackground) {
            isAppInBackground = false
            isClosedByUserInBackground = false
            return VisibilityTransition.ENTERED_FOREGROUND
        }
        return VisibilityTransition.NONE
    }

    fun onActivityStopped(
        isChangingConfigurations: Boolean,
        isPlayerActivity: Boolean,
        isActivityFinishing: Boolean
    ): VisibilityTransition {
        if (isPlayerActivity && isActivityFinishing) {
            isPlayerFinishing = true
        }
        startedCount = (startedCount - 1).coerceAtLeast(0)
        if (startedCount == 0 && !isChangingConfigurations && !isAppInBackground) {
            isAppInBackground = true
            return VisibilityTransition.ENTERED_BACKGROUND
        }
        return VisibilityTransition.NONE
    }

    fun onPlayerSessionActive(snapshot: PlaybackSessionSnapshot): Boolean {
        if (!snapshot.isValid()) {
            return false
        }
        activeSessionSnapshot = snapshot
        isPlayerFinishing = false
        return true
    }

    fun onPlayerSessionFinishing() {
        isPlayerFinishing = true
    }

    fun onPlayerSessionCleared() {
        activeSessionSnapshot = null
        isPlayerFinishing = false
        isClosedByUserInBackground = false
    }

    fun markClosedByUserInCurrentBackground() {
        isClosedByUserInBackground = true
    }

    fun reset() {
        startedCount = 0
        isAppInBackground = false
        activeSessionSnapshot = null
        isPlayerFinishing = false
        isClosedByUserInBackground = false
    }
}

interface AppVisibilityListener {
    fun onAppEnteredBackground()
    fun onAppEnteredForeground()

    /** Called when active session snapshot is set, updated across episodes, or cleared. */
    fun onPlayerSessionSnapshotChanged(snapshot: PlaybackSessionSnapshot?) {}

    /** Called synchronously in-process when VideoPlayerActivity finishes/destroys without config change. */
    fun onPlayerSessionReleaseRequested() {}
}

/**
 * Process-level foreground/background and playback session coordinator.
 * Installed idempotently via [FloatingPlayerInitializer]; never retains Activity or View references.
 *
 * Cross-version foreground callback ordering contract (API 21-36):
 * - API 29-36: onActivityPreStarted drives stateMachine.onActivityStarted() before Activity.onStart()
 *   and VideoPlayerFragment.onStart(); onActivityStarted returns immediately to prevent double counting.
 * - API 21-28: onActivityStarted runs inside Activity.onStart() before Fragment.onStart() and drives
 *   stateMachine.onActivityStarted().
 */
object AppBackgroundTracker : Application.ActivityLifecycleCallbacks {
    internal val stateMachine = AppVisibilityStateMachine()
    private val listeners = CopyOnWriteArraySet<AppVisibilityListener>()
    private val installed = AtomicBoolean(false)

    val isAppInBackground: Boolean get() = stateMachine.isAppInBackground
    val activeSessionSnapshot: PlaybackSessionSnapshot? get() = stateMachine.activeSessionSnapshot
    val isPlayerFinishing: Boolean get() = stateMachine.isPlayerFinishing
    val isClosedByUserInBackground: Boolean get() = stateMachine.isClosedByUserInBackground

    fun install(application: Application) {
        if (installed.compareAndSet(false, true)) {
            application.registerActivityLifecycleCallbacks(this)
        }
    }

    fun registerVisibilityListener(listener: AppVisibilityListener) {
        listeners.add(listener)
    }

    fun unregisterVisibilityListener(listener: AppVisibilityListener) {
        listeners.remove(listener)
    }

    @SuppressLint("Override")
    override fun onActivityPreStarted(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            handleActivityStarted()
        }
    }

    override fun onActivityStarted(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return
        }
        handleActivityStarted()
    }

    override fun onActivityStopped(activity: Activity) {
        val isPlayerActivity =
            activity.javaClass.name == FloatingWindowConfig.PLAYER_ACTIVITY_CLASS_NAME
        val transition = stateMachine.onActivityStopped(
            isChangingConfigurations = activity.isChangingConfigurations,
            isPlayerActivity = isPlayerActivity,
            isActivityFinishing = activity.isFinishing
        )
        if (transition == VisibilityTransition.ENTERED_BACKGROUND) {
            listeners.forEach { it.onAppEnteredBackground() }
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit

    fun onPlayerSessionActive(snapshot: PlaybackSessionSnapshot) {
        if (stateMachine.onPlayerSessionActive(snapshot)) {
            listeners.forEach { it.onPlayerSessionSnapshotChanged(snapshot) }
        }
    }

    fun onPlayerSessionFinishing() {
        stateMachine.onPlayerSessionFinishing()
    }

    fun onPlayerSessionCleared() {
        stateMachine.onPlayerSessionCleared()
        listeners.forEach { it.onPlayerSessionSnapshotChanged(null) }
    }

    fun requestPlayerSessionRelease() {
        onPlayerSessionCleared()
        listeners.forEach { it.onPlayerSessionReleaseRequested() }
    }

    fun markClosedByUserInCurrentBackground() {
        stateMachine.markClosedByUserInCurrentBackground()
    }

    internal fun resetForTest() {
        stateMachine.reset()
        listeners.clear()
        installed.set(false)
    }

    private fun handleActivityStarted() {
        if (stateMachine.onActivityStarted() == VisibilityTransition.ENTERED_FOREGROUND) {
            listeners.forEach { it.onAppEnteredForeground() }
        }
    }
}
