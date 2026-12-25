package me.sunzheng.mana.core.net.v2.di

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import me.sunzheng.mana.account.AccountRepository
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.database.*
import me.sunzheng.mana.home.main.BangumiRepository
import me.sunzheng.mana.home.mybangumi.FavoritesRepository
import me.sunzheng.mana.home.search.SearchRepository
import me.sunzheng.mana.account.auth.PersistentHttpCookieStore
import me.sunzheng.mana.utils.PreferenceManager
import me.sunzheng.mana.videoplayer.VideoRepository
import me.sunzheng.mana.watchprogress.WatchProgressRecorder
import me.sunzheng.mana.watchprogress.WatchProgressRemoteMerger
import okhttp3.JavaNetCookieJar
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.net.CookieManager
import java.net.CookiePolicy
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(ViewModelComponent::class)
object RepositoryModule {
    @Provides
    fun providerBanugmiModelDao(database: AppDatabase): BangumiDao {
        return database.bangumiDao()
    }

    @Provides
    fun providerEpisodeDao(database: AppDatabase): EpisodeDao {
        return database.episodeDao()
    }

    @Provides
    fun providerFavriouteDao(database: AppDatabase): FavirouteDao {
        return database.favriouteDao()
    }

    @Provides
    fun providerVideoFileDao(database: AppDatabase): VideoFileDao {
        return database.videoFileDao()
    }

    @Provides
    fun providerApiService(retrofit: Retrofit): ApiService {
        return retrofit.create(ApiService::class.java)
    }

    @Provides
    fun providerOnAirDao(database: AppDatabase): OnAirDao {
        return database.onAirDao()
    }

    @Provides
    fun providerWatchProgressDao(database: AppDatabase): WatchProgressDao {
        return database.watchProgressDao()
    }
}

@Module
@InstallIn(ViewModelComponent::class)
object ViewModelModule {
    @Provides
    fun providerAccountRepository(apiService: ApiService): AccountRepository {
        return AccountRepository().apply {
            this.apiService = apiService
        }
    }

    @Provides
    fun providerSearchRepository(
        apiService: ApiService,
        favriouteDao: FavirouteDao,
        bangumiDao: BangumiDao,
        @Named("userName") userName: String
    ): SearchRepository {
        return SearchRepository().apply {
            this.apiService = apiService
            this.bangumiDao = bangumiDao
            this.favriouteDao = favriouteDao
            this.userName = userName
        }
    }

    @Provides
    fun providerFavoritesRepository(
        apiService: ApiService,
        favriouteDao: FavirouteDao,
        bangumiDao: BangumiDao
    ): FavoritesRepository {
        return FavoritesRepository().apply {
            this.apiService = apiService
            this.bangumiDao = bangumiDao
            this.favriouteDao = favriouteDao
        }
    }

    @Provides
    fun providerBangumiRepository(
        apiService: ApiService,
        bangumiDao: BangumiDao,
        favriouteDao: FavirouteDao,
        episodeDao: EpisodeDao,
        onAirDao: OnAirDao,
        watchProgressDao: WatchProgressDao,
        watchProgressRemoteMerger: WatchProgressRemoteMerger
    ): BangumiRepository {
        return BangumiRepository().apply {
            this.apiService = apiService
            this.bangumiDao = bangumiDao
            this.favriouteDao = favriouteDao
            this.episodeDao = episodeDao
            this.onAirDao = onAirDao
            this.watchProgressDao = watchProgressDao
            this.watchProgressRemoteMerger = watchProgressRemoteMerger
        }
    }

    @Provides
    fun providerVideoRepository(
        apiService: ApiService,
        videoFileDao: VideoFileDao,
        watchProgressDao: WatchProgressDao,
        watchProgressRecorder: WatchProgressRecorder,
        watchProgressRemoteMerger: WatchProgressRemoteMerger
    ): VideoRepository {
        return VideoRepository().apply {
            this.apiService = apiService
            this.videoFileDao = videoFileDao
            this.watchProgressDao = watchProgressDao
            this.watchProgressRecorder = watchProgressRecorder
            this.watchProgressRemoteMerger = watchProgressRemoteMerger
        }
    }

    @Named("userName")
    @Provides
    fun providerUserName(@ApplicationContext context: Context): String {
        return context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        ).getString(PreferenceManager.Global.STR_USERNAME, "") ?: ""
    }

    @Named(PreferenceManager.Global.STR_KEY_HOST)
    @Provides
    fun providerHost(@ApplicationContext context: Context): String {
        return context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        ).getString(PreferenceManager.Global.STR_KEY_HOST, "") ?: ""
    }
}

@Module
@InstallIn(SingletonComponent::class)
object SingletionProvider {
    @Singleton
    @Provides
    fun providerDataBase(@ApplicationContext context: Context): AppDatabase {
        Log.i("providerDataBase","11233")
        return Room.databaseBuilder(context, AppDatabase::class.java, "data-base")
            .allowMainThreadQueries()
            .addMigrations(
//                Migration(5, 6) {
//
//            },
                Migration(6, 7) {
                    it.execSQL("ALTER TABLE `favorite` ADD COLUMN `favorite_update_time` INTEGER NOT NULL DEFAULT 0")
                },
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11
            )
            // 保留兜底仅用于更老的历史版本(< 7)缺少迁移链时的开发/测试场景;
            // v7 -> v8 -> v9 -> v10 -> v11 由 MIGRATION_7_8 / MIGRATION_8_9 / MIGRATION_9_10 / MIGRATION_10_11 无损迁移, 仪器测试对迁移后数据完整性有断言.
            .fallbackToDestructiveMigration()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
    }

    @Provides
    fun provideBangumiFtsDao(database: AppDatabase): BangumiFtsDao {
        return database.bangumiFtsDao()
    }

    /**
     * FR-10（Host 热更新）：不再缓存 Retrofit 单例，改由 [RetrofitHolder] 按当前 host 提供。
     * 原来这里的 `isConfigChanged` + `configListener` 是无效逻辑（标志被设置但从未被读取），已删除。
     */
    @Provides
    fun providerRetrofit(holder: RetrofitHolder): Retrofit = holder.current()

    /**
     * cookie 的持久化后端由 [me.sunzheng.mana.account.auth.SessionModule] 装配（账号库 / 私有存储，
     * 见 openspec change `accountmanager-session-store`）；这里仍用 `JavaNetCookieJar`，
     * 请求链路的 cookie 匹配/过期/续期语义不变。
     */
    @Singleton
    @Provides
    fun defaultOkHttpClient(
        @ApplicationContext context: Context,
        cookieStore: PersistentHttpCookieStore
    ): OkHttpClient {
        var applicationInfo = context.applicationInfo
        var packageManager = context.packageManager
        var packageName = context.packageName
        var versionCode = try {
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= 28)
                packageInfo.longVersionCode.toString()
            else
                packageInfo.versionCode.toString()
        } catch (e: PackageManager.NameNotFoundException) {
            e.printStackTrace()
            "0"
        }

        var applicationLabel = applicationInfo.loadLabel(packageManager).toString()
        var userAgent = "$applicationLabel/$versionCode"
        return OkHttpClient.Builder()
            .connectTimeout(10000, TimeUnit.MILLISECONDS)
            .addNetworkInterceptor(HttpLoggingInterceptor().setLevel(HttpLoggingInterceptor.Level.BODY))
            .addInterceptor { chain ->
                var request = chain.request()
                var headers = request.headers
                var s = headers["User-Agent"]
                if (TextUtils.isEmpty(s)) {
                    s = userAgent
                } else {
                    s += ";$userAgent"
                }
                headers = headers.newBuilder().set("User-Agent", s).build()
                request = request.newBuilder().headers(headers).build()
                chain.proceed(request)
            }
            .cookieJar(
                JavaNetCookieJar(
                    CookieManager(
                        cookieStore,
                        CookiePolicy.ACCEPT_ALL
                    )
                )
            )
            .build()
    }
}

/**
 * v7 -> v8 无损迁移: 新增 `download_task` 表与 `bangumiId` / `status` 索引
 * (架构设计文档 section 4.1 的 SQL 契约).
 *
 * 只做 CREATE, 不触碰既有 6 张表, 因此收藏 / 观看历史等数据零丢失.
 */
internal val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(database: androidx.sqlite.db.SupportSQLiteDatabase) {
        database.execSQL(
            """CREATE TABLE IF NOT EXISTS `download_task` (
                `episodeId` TEXT NOT NULL,
                `bangumiId` TEXT NOT NULL,
                `videoFileId` TEXT,
                `bangumiName` TEXT,
                `bangumiNameCn` TEXT,
                `episodeNo` INTEGER NOT NULL DEFAULT 0,
                `episodeName` TEXT,
                `episodeNameCn` TEXT,
                `coverUrl` TEXT,
                `sourceUrl` TEXT,
                `localFilePath` TEXT,
                `tempFilePath` TEXT,
                `downloadedBytes` INTEGER NOT NULL DEFAULT 0,
                `totalBytes` INTEGER NOT NULL DEFAULT 0,
                `etag` TEXT,
                `lastModified` TEXT,
                `status` INTEGER NOT NULL DEFAULT 1,
                `errorMessage` TEXT,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`episodeId`)
            )"""
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_download_task_bangumiId` ON `download_task` (`bangumiId`)"
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_download_task_status` ON `download_task` (`status`)"
        )
    }
}

/**
 * v8 -> v9 无损迁移: 为 `download_task` 表追加 `storageRootUri` 与 `fileLastModified` 两列
 * (架构设计文档 section 3.3.1 的 SQL 契约).
 */
internal val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(database: androidx.sqlite.db.SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE `download_task` ADD COLUMN `storageRootUri` TEXT")
        database.execSQL(
            "ALTER TABLE `download_task` ADD COLUMN `fileLastModified` INTEGER NOT NULL DEFAULT 0"
        )
    }
}

/**
 * Idempotently creates the foreign-key-free `pending_watch_progress` table and its indices
 * (MANA-90 section 3.2.2). Shared by [MIGRATION_9_10] and [MIGRATION_10_11] so both
 * canonical master v10 and pre-merge feat/mana-25 v10 (FTS-only) converge to the v11 schema.
 */
private fun createPendingWatchProgressSchema(database: androidx.sqlite.db.SupportSQLiteDatabase) {
    database.execSQL(
        """CREATE TABLE IF NOT EXISTS `pending_watch_progress` (
            `userName` TEXT NOT NULL,
            `episodeId` TEXT NOT NULL,
            `bangumiId` TEXT NOT NULL,
            `hostOrigin` TEXT NOT NULL,
            `lastWatchPosition` REAL NOT NULL,
            `percentage` REAL NOT NULL,
            `isFinished` INTEGER NOT NULL DEFAULT 0,
            `lastWatchTimeMs` INTEGER NOT NULL,
            `updatedAtMs` INTEGER NOT NULL,
            `syncStatus` INTEGER NOT NULL DEFAULT 0,
            `retryCount` INTEGER NOT NULL DEFAULT 0,
            `nextRetryAtMs` INTEGER NOT NULL DEFAULT 0,
            `lastError` TEXT,
            PRIMARY KEY(`userName`, `episodeId`)
        )"""
    )
    database.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_pending_watch_progress_user_origin_status` " +
            "ON `pending_watch_progress` (`userName`, `hostOrigin`, `syncStatus`, `nextRetryAtMs`)"
    )
    database.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_pending_watch_progress_bangumiId` " +
            "ON `pending_watch_progress` (`bangumiId`)"
    )
}

/**
 * v9 -> v10 lossless migration: create foreign-key-free `pending_watch_progress` table
 * and its indices for offline-first watch progress sync (MANA-90 section 3.2.2).
 */
internal val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(database: androidx.sqlite.db.SupportSQLiteDatabase) {
        createPendingWatchProgressSchema(database)
    }
}

/**
 * v10 -> v11 无损迁移(MANA-25 / T2, 合入 master MANA-90 v10 后顺延版本号):
 * 幂等补齐 `pending_watch_progress` 表与索引(兼容合入前已升至 v10 的本分支旧 APK)
 * 并新增派生索引表 `bangumi_fts` 与 `bangumi_search_meta`,
 * 严禁触碰既有 8 张业务表, 且禁止在迁移回调中执行同步存量回填.
 */
internal val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(database: androidx.sqlite.db.SupportSQLiteDatabase) {
        createPendingWatchProgressSchema(database)
        database.execSQL(
            """CREATE VIRTUAL TABLE IF NOT EXISTS `bangumi_fts` USING FTS4(
                `bangumiId` TEXT NOT NULL,
                `nameTokens` TEXT NOT NULL,
                `nameCnTokens` TEXT NOT NULL,
                `summaryTokens` TEXT NOT NULL
            )"""
        )
        database.execSQL(
            """CREATE TABLE IF NOT EXISTS `bangumi_search_meta` (
                `bangumiId` TEXT NOT NULL,
                `contentHash` INTEGER NOT NULL,
                `indexedAt` INTEGER NOT NULL,
                `indexVersion` INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY(`bangumiId`)
            )"""
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_bangumi_search_meta_indexVersion` ON `bangumi_search_meta` (`indexVersion`)"
        )
    }
}
