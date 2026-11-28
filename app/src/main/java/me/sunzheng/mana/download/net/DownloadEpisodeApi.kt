package me.sunzheng.mana.download.net

import me.sunzheng.mana.home.episode.wrapper.EpisodeWrapper
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path

/**
 * 下载模块专用的剧集接口(架构设计文档 section 3.2-1).
 *
 * 刻意**不**复用 `core.net.v2.ApiService`: 后者所有方法都返回 `LiveData<ApiResponse<T>>`,
 * 在后台协程里直接 `observeForever` 会因非主线程而崩溃. 这里用 `suspend` + `Response`,
 * 由 [me.sunzheng.mana.download.di.DownloadEpisodeApiFactory] 按当前 host 动态创建.
 */
interface DownloadEpisodeApi {

    companion object {
        const val EPISODE_PATH = "/api/home/episode"
    }

    @GET("$EPISODE_PATH/{id}")
    suspend fun queryEpisode(@Path("id") id: String): Response<EpisodeWrapper>
}
