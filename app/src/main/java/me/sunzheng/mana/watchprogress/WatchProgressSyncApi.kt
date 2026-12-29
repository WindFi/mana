package me.sunzheng.mana.watchprogress

import me.sunzheng.mana.core.net.v2.SynchronizeEpisodeHistoryRequest
import me.sunzheng.mana.core.net.v2.di.RetrofitHolder
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.POST
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Independent response DTO for watch progress sync.
 * Defined inside watchprogress to keep module dependencies strictly DAG (no home.* import).
 */
data class WatchProgressSyncResponse(
    var message: String? = null,
    var status: Long = 0L,
    var id: String? = null
)

/**
 * Dedicated suspend API for watch progress synchronization.
 * Reuses [RetrofitHolder] without modifying core.net.v2.ApiService.
 */
interface WatchProgressSyncApi {

    companion object {
        const val SYNCHRONIZE_PATH = "/api/watch/history/synchronize"
    }

    @POST(SYNCHRONIZE_PATH)
    suspend fun synchronizeEpisodeHistory(
        @Body request: SynchronizeEpisodeHistoryRequest
    ): Response<WatchProgressSyncResponse>
}

@Singleton
class WatchProgressSyncApiFactory @Inject constructor(
    private val retrofitHolder: RetrofitHolder
) {
    private var cachedRetrofit: Retrofit? = null
    private var cachedApi: WatchProgressSyncApi? = null

    @Synchronized
    fun current(): WatchProgressSyncApi {
        val retrofit = retrofitHolder.current()
        val api = cachedApi
        if (api != null && cachedRetrofit === retrofit) {
            return api
        }
        return retrofit.create(WatchProgressSyncApi::class.java).also {
            cachedRetrofit = retrofit
            cachedApi = it
        }
    }
}
