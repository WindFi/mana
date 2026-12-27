package me.sunzheng.mana.home.search.data.remote

import com.google.gson.annotations.SerializedName
import me.sunzheng.mana.account.auth.SessionOrigin
import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.di.RetrofitHolder
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Query
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 搜索 Retrofit 端点契约: 包含新版 `GET /api/v2/bangumi` 与 C1-b 兼容回退端点 `GET /api/home/bangumi`.
 */
interface BangumiSearchApi {

    @GET(PATH_SEARCH_V2)
    suspend fun listBangumi(
        @Query("keyword") keyword: String?,
        @Query("offset") offset: Int,
        @Query("limit") limit: Int,
        @Query("type") type: String? = null,
        @Query("subType") subType: String? = null,
        @Query("eps") eps: Int? = null,
        @Query("orderBy") orderBy: String = "airDate",
        @Query("sort") sort: String = "desc",
    ): Response<PaginatedBangumiDto>

    @GET("/api/home/bangumi")
    suspend fun listLegacyBangumi(
        @Query("page") page: Int,
        @Query("count") count: Int,
        @Query("order_by") orderBy: String = "air_date",
        @Query("name") name: String,
    ): Response<SearchResult>

    companion object {
        const val PATH_SEARCH_V2 = "/api/v2/bangumi"
    }
}

data class PaginatedBangumiDto(
    @SerializedName("total")
    val total: Int = 0,
    @SerializedName("data")
    val data: List<BangumiSummaryDto> = emptyList(),
)

data class BangumiSummaryDto(
    @SerializedName("id")
    val id: String? = null,
    @SerializedName("bgmId")
    val bgmId: Int = 0,
    @SerializedName("name")
    val name: String? = null,
    @SerializedName("nameCn")
    val nameCn: String? = null,
    @SerializedName("summary")
    val summary: String? = null,
    @SerializedName("coverImage")
    val coverImage: BangumiCoverImageDto? = null,
    @SerializedName("airDate")
    val airDate: String? = null,
    @SerializedName("airWeekday")
    val airWeekday: Int? = null,
    @SerializedName("type")
    val type: String? = null,
    @SerializedName("subType")
    val subType: String? = null,
    @SerializedName("itemId")
    val itemId: String? = null,
)

data class BangumiCoverImageDto(
    @SerializedName("id")
    val id: String? = null,
    @SerializedName("width")
    val width: Int? = null,
    @SerializedName("height")
    val height: Int? = null,
    @SerializedName("dominantColor")
    val dominantColor: String? = null,
    @SerializedName("url")
    val url: String? = null,
)

data class SearchApiEndpoint(
    val normalizedHost: String,
    val api: BangumiSearchApi,
)

interface SearchApiEndpointProvider {
    fun currentEndpoint(): SearchApiEndpoint
}

class InvalidHostException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

/**
 * Host 归一化工具: 复用 [SessionOrigin.keyOfHost] 的合法性校验口径, 并保留 `scheme://host[:port]`.
 */
object SearchHostNormalizer {
    fun normalize(rawHost: String?): String? {
        val trimmed = rawHost?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (SessionOrigin.keyOfHost(trimmed) == null) return null
        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val port = uri.port
        val defaultPort = if (scheme == "https") 443 else 80
        return if (port > 0 && port != defaultPort) {
            "$scheme://$host:$port"
        } else {
            "$scheme://$host"
        }
    }
}

/**
 * 复用 [RetrofitHolder.current] 按当前 Host 缓存并构建 [BangumiSearchApi].
 */
@Singleton
class BangumiSearchApiFactory @Inject constructor(
    private val retrofitHolder: RetrofitHolder,
) : SearchApiEndpointProvider {

    private var cachedRetrofit: Retrofit? = null
    private var cachedEndpoint: SearchApiEndpoint? = null

    @Synchronized
    override fun currentEndpoint(): SearchApiEndpoint {
        val retrofit = try {
            retrofitHolder.current()
        } catch (e: IllegalArgumentException) {
            throw InvalidHostException("Invalid server host configuration", e)
        }
        val rawBaseUrl = retrofit.baseUrl().toString()
        val normalizedHost = SearchHostNormalizer.normalize(rawBaseUrl)
            ?: throw InvalidHostException("Unable to normalize server host")
        val existing = cachedEndpoint
        if (existing != null && cachedRetrofit === retrofit && existing.normalizedHost == normalizedHost) {
            return existing
        }
        val api = retrofit.create(BangumiSearchApi::class.java)
        return SearchApiEndpoint(
            normalizedHost = normalizedHost,
            api = api,
        ).also {
            cachedRetrofit = retrofit
            cachedEndpoint = it
        }
    }
}
