package me.sunzheng.mana.appfunction.data

import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.di.RetrofitHolder
import me.sunzheng.mana.core.net.v2.wrappers.AirWrapper
import me.sunzheng.mana.home.bangumi.wrapper.BangumiDetailWrapper
import me.sunzheng.mana.home.mybangumi.wrapper.FavoriteWrapper
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dedicated read-only suspend Retrofit API for AppFunction queries.
 *
 * AppFunction 专属只读挂起 Retrofit 接口，不反向改动 `core.net.v2.ApiService`。
 */
interface ManaAppFunctionApi {

    @GET("/api/home/bangumi")
    suspend fun searchBangumi(
        @Query("page") page: Int,
        @Query("count") count: Int,
        @Query("order_by") orderBy: String = "air_date",
        @Query("name") name: String,
    ): Response<SearchResult>

    @GET("/api/home/on_air")
    suspend fun getOnAir(
        @Query("type") type: Int,
    ): Response<AirWrapper>

    @GET("/api/home/my_bangumi")
    suspend fun getMyFavorites(
        @Query("status") status: Int,
    ): Response<FavoriteWrapper>

    @GET("/api/home/bangumi/{id}")
    suspend fun getBangumiDetail(
        @Path("id") id: String,
    ): Response<BangumiDetailWrapper>
}

/**
 * Provides a [ManaAppFunctionApi] bound to the currently configured host.
 *
 * 按当前配置的 host 动态提供 [ManaAppFunctionApi] 实例，确保 Host 热更新后立即生效。
 */
fun interface ManaAppFunctionApiProvider {
    fun current(): ManaAppFunctionApi
}

@Singleton
internal class RetrofitManaAppFunctionApiProvider @Inject constructor(
    private val retrofitHolder: RetrofitHolder,
) : ManaAppFunctionApiProvider {

    private var cachedRetrofit: Retrofit? = null
    private var cachedApi: ManaAppFunctionApi? = null

    @Synchronized
    override fun current(): ManaAppFunctionApi {
        val retrofit = retrofitHolder.current()
        val existing = cachedApi
        if (existing != null && cachedRetrofit === retrofit) {
            return existing
        }
        return retrofit.create(ManaAppFunctionApi::class.java).also {
            cachedRetrofit = retrofit
            cachedApi = it
        }
    }
}
