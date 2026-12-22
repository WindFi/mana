package me.sunzheng.mana.watchprogress

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over background sync scheduling (DIP) so repository logic stays JVM-testable.
 */
interface WatchProgressBackgroundScheduler {
    fun enqueueConnectedSync(initialDelayMs: Long = 0L, replaceExisting: Boolean = false)
    fun cancelScheduledSync()
}

@Singleton
class WorkManagerWatchProgressScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : WatchProgressBackgroundScheduler {

    override fun enqueueConnectedSync(initialDelayMs: Long, replaceExisting: Boolean) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val requestBuilder = OneTimeWorkRequestBuilder<WatchProgressSyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_SECONDS,
                TimeUnit.SECONDS
            )
        if (initialDelayMs > 0L) {
            requestBuilder.setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
        }
        val policy = if (replaceExisting) {
            ExistingWorkPolicy.REPLACE
        } else {
            ExistingWorkPolicy.KEEP
        }
        try {
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, policy, requestBuilder.build())
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Failed to enqueue watch progress sync worker", e)
        }
    }

    override fun cancelScheduledSync() {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Failed to cancel watch progress sync worker", e)
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "mana_watch_progress_sync"
        const val BACKOFF_DELAY_SECONDS = 30L
        private const val TAG = "WatchProgressSync"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WatchProgressSyncEntryPoint {
    fun syncCoordinator(): WatchProgressSyncCoordinator

    @WatchProgressSyncIo
    fun ioDispatcher(): CoroutineDispatcher
}

/**
 * Background fallback worker (OQ-4B) using Hilt EntryPoint so utils/App.kt remains untouched.
 */
class WatchProgressSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val coordinator = try {
            EntryPointAccessors.fromApplication(
                applicationContext,
                WatchProgressSyncEntryPoint::class.java
            ).syncCoordinator()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve WatchProgressSyncCoordinator", e)
            return if (WatchProgressSyncPolicy.shouldRetryWorkManager(runAttemptCount, MAX_RETRY_ATTEMPTS)) {
                Result.retry()
            } else {
                Result.success()
            }
        }

        return when (coordinator.runSyncOnce(SyncTrigger.WORK_MANAGER)) {
            SyncOutcome.Empty,
            SyncOutcome.Success,
            SyncOutcome.PermanentFailureOnly,
            SyncOutcome.AuthRequired,
            is SyncOutcome.SkippedPrecondition -> Result.success()

            is SyncOutcome.RetryLater -> {
                if (WatchProgressSyncPolicy.shouldRetryWorkManager(runAttemptCount, MAX_RETRY_ATTEMPTS)) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }
        }
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = WatchProgressSyncPolicy.MAX_WORK_MANAGER_RETRIES
        private const val TAG = "WatchProgressSync"
    }
}
