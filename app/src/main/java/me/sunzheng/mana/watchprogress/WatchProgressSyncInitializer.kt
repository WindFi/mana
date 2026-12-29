package me.sunzheng.mana.watchprogress

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import androidx.startup.Initializer
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * AndroidX App Startup initializer that mounts foreground network and lifecycle triggers
 * for watch progress sync without modifying utils/App.kt.
 */
class WatchProgressSyncInitializer : Initializer<Unit> {

    override fun create(context: Context) {
        val application = context.applicationContext as? Application ?: return
        WatchProgressSyncMonitor.install(application)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

private object WatchProgressSyncMonitor {

    private const val TAG = "WatchProgressSync"

    private val installed = AtomicBoolean(false)
    private val wasValidated = AtomicBoolean(false)
    private val startedCount = AtomicInteger(0)
    private val inBackground = AtomicBoolean(true)
    private val lastForegroundSyncMs = AtomicLong(0L)
    private val debounceLock = Any()

    private var debounceJob: Job? = null

    fun install(application: Application) {
        if (!installed.compareAndSet(false, true)) {
            return
        }
        val entryPoint = try {
            EntryPointAccessors.fromApplication(
                application,
                WatchProgressSyncEntryPoint::class.java
            )
        } catch (e: IllegalStateException) {
            installed.set(false)
            Log.w(TAG, "Failed to access WatchProgressSyncEntryPoint during startup", e)
            return
        }
        val coordinator = entryPoint.syncCoordinator()
        val scope = CoroutineScope(SupervisorJob() + entryPoint.ioDispatcher())

        registerNetworkCallback(application, scope, coordinator)
        registerLifecycleCallbacks(application, coordinator)
    }

    private fun registerNetworkCallback(
        application: Application,
        scope: CoroutineScope,
        coordinator: WatchProgressSyncCoordinator
    ) {
        val cm = application.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val initialNetwork = cm.activeNetwork
        val initialCaps = initialNetwork?.let { cm.getNetworkCapabilities(it) }
        wasValidated.set(isValidatedInternet(initialCaps))

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val validated = isValidatedInternet(networkCapabilities)
                val previouslyValidated = wasValidated.getAndSet(validated)
                if (validated && !previouslyValidated) {
                    scheduleDebouncedNetworkSync(scope, coordinator)
                }
            }

            override fun onLost(network: Network) {
                val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                wasValidated.set(isValidatedInternet(activeCaps))
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to register network callback for watch progress sync", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Network callback registration failed for watch progress sync", e)
        }
    }

    private fun registerLifecycleCallbacks(
        application: Application,
        coordinator: WatchProgressSyncCoordinator
    ) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                val count = startedCount.incrementAndGet()
                if (count > 0 && inBackground.compareAndSet(true, false)) {
                    val nowMs = System.currentTimeMillis()
                    val previous = lastForegroundSyncMs.get()
                    if (nowMs - previous >= WatchProgressSyncPolicy.FOREGROUND_THROTTLE_MS &&
                        lastForegroundSyncMs.compareAndSet(previous, nowMs)
                    ) {
                        coordinator.requestSync(SyncTrigger.APP_FOREGROUND)
                    }
                }
            }

            override fun onActivityStopped(activity: Activity) {
                val remaining = startedCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
                if (remaining == 0 && !activity.isChangingConfigurations) {
                    inBackground.set(true)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun scheduleDebouncedNetworkSync(
        scope: CoroutineScope,
        coordinator: WatchProgressSyncCoordinator
    ) {
        synchronized(debounceLock) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(WatchProgressSyncPolicy.NETWORK_DEBOUNCE_MS)
                coordinator.requestSync(SyncTrigger.NETWORK_AVAILABLE)
            }
        }
    }

    private fun isValidatedInternet(capabilities: NetworkCapabilities?): Boolean {
        if (capabilities == null) {
            return false
        }
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
