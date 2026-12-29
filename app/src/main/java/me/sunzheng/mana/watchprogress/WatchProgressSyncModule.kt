package me.sunzheng.mana.watchprogress

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.account.auth.SessionStore
import me.sunzheng.mana.core.net.v2.SynchronizeEpisodeHistoryRequest
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.utils.PreferenceManager
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressDao
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class WatchProgressSyncIo

/**
 * Hilt wiring for the standalone watchprogress data domain (SingletonComponent).
 */
@Module
@InstallIn(SingletonComponent::class)
object WatchProgressSyncModule {

    private const val TAG = "WatchProgressSync"

    @Provides
    @Singleton
    fun providePendingWatchProgressDao(database: AppDatabase): PendingWatchProgressDao =
        database.pendingWatchProgressDao()

    @Provides
    @WatchProgressSyncIo
    fun provideWatchProgressSyncIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun provideWatchProgressBackgroundScheduler(
        scheduler: WorkManagerWatchProgressScheduler
    ): WatchProgressBackgroundScheduler = scheduler

    @Provides
    @Singleton
    fun provideDefaultWatchProgressSyncRepository(
        @ApplicationContext context: Context,
        database: AppDatabase,
        pendingDao: PendingWatchProgressDao,
        apiFactory: WatchProgressSyncApiFactory,
        backgroundScheduler: WatchProgressBackgroundScheduler,
        sessionStore: SessionStore,
        @WatchProgressSyncIo ioDispatcher: CoroutineDispatcher
    ): DefaultWatchProgressSyncRepository {
        val prefs = context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        )
        val sessionProvider = object : WatchProgressSessionProvider {
            override fun currentUserName(): String =
                prefs.getString(PreferenceManager.Global.STR_USERNAME, "") ?: ""

            override fun currentHost(): String =
                prefs.getString(PreferenceManager.Global.STR_KEY_HOST, "") ?: ""

            override fun hasUsableCredential(origin: String): Boolean =
                sessionStore.hasUsableCredential(origin)
        }
        val networkMonitor = WatchProgressNetworkMonitor {
            isAnyValidatedNetworkAvailable(context)
        }
        val transport = WatchProgressBatchTransport { records ->
            val response = apiFactory.current()
                .synchronizeEpisodeHistory(SynchronizeEpisodeHistoryRequest(records))
            val body = response.body()
            BatchSyncResponse(
                httpCode = response.code(),
                isSuccessful = response.isSuccessful,
                bodyStatus = body?.status,
                bodyMessage = body?.message
            )
        }
        val logger = object : WatchProgressLogger {
            override fun debug(message: String) {
                Log.d(TAG, message)
            }

            override fun warn(message: String) {
                Log.w(TAG, message)
            }
        }
        return DefaultWatchProgressSyncRepository(
            pendingDao = pendingDao,
            watchProgressDao = database.watchProgressDao(),
            transport = transport,
            backgroundScheduler = backgroundScheduler,
            sessionProvider = sessionProvider,
            networkMonitor = networkMonitor,
            ioDispatcher = ioDispatcher,
            logger = logger
        )
    }

    @Provides
    @Singleton
    fun provideWatchProgressRecorder(
        repository: DefaultWatchProgressSyncRepository
    ): WatchProgressRecorder = repository

    @Provides
    @Singleton
    fun provideWatchProgressRemoteMerger(
        repository: DefaultWatchProgressSyncRepository
    ): WatchProgressRemoteMerger = repository

    @Provides
    @Singleton
    fun provideWatchProgressSyncCoordinator(
        repository: DefaultWatchProgressSyncRepository
    ): WatchProgressSyncCoordinator = repository

    private fun isAnyValidatedNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val active = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(active) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
