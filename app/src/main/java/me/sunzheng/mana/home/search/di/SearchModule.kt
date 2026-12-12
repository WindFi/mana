package me.sunzheng.mana.home.search.di

import android.content.Context
import androidx.preference.PreferenceManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.BangumiFtsDao
import me.sunzheng.mana.core.net.v2.di.RetrofitHolder
import me.sunzheng.mana.home.search.data.BangumiSearchRepository
import me.sunzheng.mana.home.search.data.DefaultBangumiSearchRepository
import me.sunzheng.mana.home.search.data.LocalSearchIndex
import me.sunzheng.mana.home.search.data.SearchHistoryStore
import me.sunzheng.mana.home.search.data.SearchRemoteDataSource
import me.sunzheng.mana.home.search.data.SearchTelemetry
import me.sunzheng.mana.home.search.data.local.AndroidLegacySearchSuggestionsBridge
import me.sunzheng.mana.home.search.data.local.FtsLocalSearchIndexImpl
import me.sunzheng.mana.home.search.data.local.LikeLocalSearchIndex
import me.sunzheng.mana.home.search.data.local.SearchHistoryStoreImpl
import me.sunzheng.mana.home.search.data.local.SearchIndexBackfillCoordinator
import me.sunzheng.mana.home.search.data.remote.BangumiSearchApiFactory
import me.sunzheng.mana.home.search.data.remote.FallbackSearchRemoteDataSource
import me.sunzheng.mana.home.search.data.remote.LogcatSearchTelemetry
import me.sunzheng.mana.home.search.data.remote.MiraSearchRemoteDataSource
import me.sunzheng.mana.home.search.data.remote.SearchApiEndpointProvider
import me.sunzheng.mana.home.search.domain.SearchSecondaryMatcher
import javax.inject.Named
import javax.inject.Singleton

/**
 * Search 模块独立 Hilt 装配(T2 升级绑定 [FtsLocalSearchIndexImpl], 保留 [LikeLocalSearchIndex] 供降级与软回滚).
 */
@Module
@InstallIn(SingletonComponent::class)
object SearchModule {

    private const val SEARCH_HISTORY_PREFS = "mana_search_history"

    @Provides
    @Named("searchIo")
    fun provideSearchIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Named("searchDefault")
    fun provideSearchDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    @Named("searchPersistenceScope")
    fun provideSearchPersistenceScope(
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
    ): CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Provides
    @Singleton
    fun provideSearchSecondaryMatcher(): SearchSecondaryMatcher = SearchSecondaryMatcher()

    @Provides
    @Singleton
    fun provideSearchTelemetry(): SearchTelemetry = LogcatSearchTelemetry()

    @Provides
    @Singleton
    fun provideSearchApiEndpointProvider(
        retrofitHolder: RetrofitHolder,
    ): SearchApiEndpointProvider = BangumiSearchApiFactory(retrofitHolder)

    @Provides
    @Singleton
    fun provideSearchRemoteDataSource(
        endpointProvider: SearchApiEndpointProvider,
        telemetry: SearchTelemetry,
    ): SearchRemoteDataSource = FallbackSearchRemoteDataSource(
        primary = MiraSearchRemoteDataSource(endpointProvider),
        endpointProvider = endpointProvider,
        telemetry = telemetry,
    )

    @Provides
    @Singleton
    fun provideLikeLocalSearchIndex(
        database: AppDatabase,
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
    ): LikeLocalSearchIndex = LikeLocalSearchIndex(
        bangumiDao = database.bangumiDao(),
        ioDispatcher = ioDispatcher,
    )

    @Provides
    @Singleton
    fun provideSearchIndexBackfillCoordinator(
        ftsDao: BangumiFtsDao,
        telemetry: SearchTelemetry,
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
    ): SearchIndexBackfillCoordinator = SearchIndexBackfillCoordinator(
        bangumiFtsDao = ftsDao,
        telemetry = telemetry,
        ioDispatcher = ioDispatcher,
    )

    @Provides
    @Singleton
    fun provideFtsLocalSearchIndexImpl(
        database: AppDatabase,
        ftsDao: BangumiFtsDao,
        likeFallback: LikeLocalSearchIndex,
        backfillCoordinator: SearchIndexBackfillCoordinator,
        telemetry: SearchTelemetry,
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
    ): FtsLocalSearchIndexImpl = FtsLocalSearchIndexImpl(
        bangumiDao = database.bangumiDao(),
        bangumiFtsDao = ftsDao,
        likeFallback = likeFallback,
        backfillCoordinator = backfillCoordinator,
        telemetry = telemetry,
        ioDispatcher = ioDispatcher,
    )

    @Provides
    @Singleton
    fun provideLocalSearchIndex(
        impl: FtsLocalSearchIndexImpl,
    ): LocalSearchIndex = impl

    @Provides
    @Singleton
    fun provideSearchHistoryStore(
        @ApplicationContext context: Context,
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
    ): SearchHistoryStore = SearchHistoryStoreImpl(
        preferences = context.getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE),
        ioDispatcher = ioDispatcher,
        legacyBridge = AndroidLegacySearchSuggestionsBridge(context),
    )

    @Provides
    @Singleton
    fun provideBangumiSearchRepository(
        @ApplicationContext context: Context,
        remoteDataSource: SearchRemoteDataSource,
        localSearchIndex: LocalSearchIndex,
        database: AppDatabase,
        matcher: SearchSecondaryMatcher,
        @Named("searchIo") ioDispatcher: CoroutineDispatcher,
        @Named("searchDefault") defaultDispatcher: CoroutineDispatcher,
        @Named("searchPersistenceScope") persistenceScope: CoroutineScope,
    ): BangumiSearchRepository {
        val appContext = context.applicationContext
        val jaFirstKey = appContext.getString(R.string.pref_key_ja_first_bool)
        val defaultPrefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        return DefaultBangumiSearchRepository(
            remoteDataSource = remoteDataSource,
            localSearchIndex = localSearchIndex,
            bangumiDao = database.bangumiDao(),
            matcher = matcher,
            jaFirstProvider = { defaultPrefs.getBoolean(jaFirstKey, false) },
            ioDispatcher = ioDispatcher,
            defaultDispatcher = defaultDispatcher,
            persistenceScope = persistenceScope,
        )
    }
}
