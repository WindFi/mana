package me.sunzheng.mana.download.di

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.account.auth.PersistentHttpCookieStore
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.net.DownloadEpisodeApi
import me.sunzheng.mana.core.net.v2.di.RetrofitHolder
import okhttp3.JavaNetCookieJar
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.net.CookieManager
import java.net.CookiePolicy
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

/**
 * 下载模块 Hilt 装配(架构设计文档 section 3.1 / T1).
 *
 * 关键红线: 下载客户端**不挂** `HttpLoggingInterceptor(Level.BODY)`, 避免大文件响应体进内存;
 * 同时复用账号模块的 [PersistentHttpCookieStore], 保证下载请求与在线播放鉴权一致.
 */
@Module
@InstallIn(SingletonComponent::class)
object DownloadModule {

    @Provides
    @Singleton
    fun provideDownloadDao(database: AppDatabase): DownloadDao = database.downloadDao()

    @Provides
    @Named("downloadIo")
    fun provideDownloadIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    @Named("download")
    fun provideDownloadOkHttpClient(
        @ApplicationContext context: Context,
        cookieStore: PersistentHttpCookieStore
    ): OkHttpClient {
        val userAgent = buildUserAgent(context)
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            // 0 = 不限制整次调用时长, 大文件下载不应被 callTimeout 截断
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                val existing = request.header("User-Agent")
                val merged = if (existing.isNullOrBlank()) userAgent else "$existing;$userAgent"
                chain.proceed(
                    request.newBuilder().header("User-Agent", merged).build()
                )
            }
            .cookieJar(
                JavaNetCookieJar(
                    CookieManager(cookieStore, CookiePolicy.ACCEPT_ALL)
                )
            )
            .build()
    }

    private fun buildUserAgent(context: Context): String {
        val versionCode = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toString()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toString()
            }
        } catch (e: PackageManager.NameNotFoundException) {
            "0"
        }
        val label = context.applicationInfo.loadLabel(context.packageManager).toString()
        return "$label/$versionCode"
    }
}

/**
 * 按当前 host 动态构建 [DownloadEpisodeApi](架构设计文档 section 3.2-1).
 *
 * `RetrofitHolder.current()` 在 host 未变化时返回同一实例, 这里据此缓存 api,
 * 不向既有的 `core.net.v2.ApiService` 增加任何方法.
 */
@Singleton
class DownloadEpisodeApiFactory @javax.inject.Inject constructor(
    private val retrofitHolder: RetrofitHolder
) {
    private var cachedRetrofit: Retrofit? = null
    private var cachedApi: DownloadEpisodeApi? = null

    @Synchronized
    fun current(): DownloadEpisodeApi {
        val retrofit = retrofitHolder.current()
        val api = cachedApi
        if (api != null && cachedRetrofit === retrofit) return api
        return retrofit.create(DownloadEpisodeApi::class.java).also {
            cachedRetrofit = retrofit
            cachedApi = it
        }
    }
}
