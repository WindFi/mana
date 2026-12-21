package me.sunzheng.mana.appfunction.data

import me.sunzheng.mana.appfunction.domain.AppFunctionPolicies
import androidx.appfunctions.AppFunctionElementNotFoundException
import androidx.appfunctions.AppFunctionPermissionRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import me.sunzheng.mana.appfunction.di.AppFunctionIoDispatcher
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.download.db.DownloadTaskEntity
import retrofit2.Response
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wrapper marking whether data came from live network or Room offline cache.
 *
 * 标注数据来源为在线请求（`fromCache = false`）或 Room 离线缓存降级（`fromCache = true`）。
 */
data class CachedResult<T>(
    val data: T,
    val fromCache: Boolean,
)

data class BangumiRecord(
    val entity: BangumiEntity,
    val favoriteStatus: Int,
    val unwatchedCount: Int,
)

data class BangumiSearchData(
    val total: Int,
    val items: List<BangumiRecord>,
)

data class BangumiDetailData(
    val entity: BangumiEntity,
    val favoriteStatus: Int,
    val unwatchedCount: Int,
    val episodes: List<EpisodeAndWatchprogress>,
    val downloadTasksByEpisodeId: Map<UUID, DownloadTaskEntity>,
)

/**
 * Read-only repository coordinating live Retrofit calls and Room cache fallbacks.
 *
 * 只读业务仓库：协调在线优先查询、Room 回写、401/403 严格拦截、404 未找到与离线降级。
 */
interface AppFunctionBangumiRepository {

    suspend fun searchBangumi(
        query: String,
        page: Int,
        count: Int,
        userName: String,
    ): CachedResult<BangumiSearchData>

    suspend fun getOnAirList(
        type: Int,
        userName: String,
    ): CachedResult<List<BangumiRecord>>

    suspend fun getMyFavorites(
        status: Int,
        userName: String,
    ): CachedResult<List<BangumiRecord>>

    suspend fun getBangumiDetail(
        bangumiId: UUID,
        userName: String,
    ): CachedResult<BangumiDetailData>

    suspend fun findCachedBangumi(bangumiId: UUID): BangumiEntity?

    suspend fun getDownloadTasks(bangumiId: UUID?): List<DownloadTaskEntity>
}

@Singleton
internal class DefaultAppFunctionBangumiRepository @Inject constructor(
    private val apiProvider: ManaAppFunctionApiProvider,
    private val localDataSource: AppFunctionLocalDataSource,
    @param:AppFunctionIoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AppFunctionBangumiRepository {

    override suspend fun searchBangumi(
        query: String,
        page: Int,
        count: Int,
        userName: String,
    ): CachedResult<BangumiSearchData> = fetchOnlineFirst(
        operationName = "searchBangumi",
        call = { apiProvider.current().searchBangumi(page = page, count = count, name = query) },
        onSuccess = { body -> localDataSource.saveAndMapSearchResult(body, userName) },
        onFallback = {
            localDataSource.querySearchCache(
                query = query,
                page = page,
                count = count,
                userName = userName,
            ).takeIf { it.items.isNotEmpty() }
        },
        handleNotFound = false,
    )

    override suspend fun getOnAirList(
        type: Int,
        userName: String,
    ): CachedResult<List<BangumiRecord>> = fetchOnlineFirst(
        operationName = "getOnAirList",
        call = { apiProvider.current().getOnAir(type = type) },
        onSuccess = { body -> localDataSource.saveAndMapOnAir(body, type, userName) },
        onFallback = {
            localDataSource.queryOnAirCache(type = type, userName = userName)
                .takeIf { it.isNotEmpty() }
        },
        handleNotFound = false,
    )

    override suspend fun getMyFavorites(
        status: Int,
        userName: String,
    ): CachedResult<List<BangumiRecord>> = fetchOnlineFirst(
        operationName = "getMyFavorites",
        call = { apiProvider.current().getMyFavorites(status = status) },
        onSuccess = { body -> localDataSource.saveAndMapFavorites(body, status, userName) },
        onFallback = {
            localDataSource.queryFavoritesCache(status = status, userName = userName)
                .takeIf { it.isNotEmpty() }
        },
        handleNotFound = false,
    )

    override suspend fun getBangumiDetail(
        bangumiId: UUID,
        userName: String,
    ): CachedResult<BangumiDetailData> = fetchOnlineFirst(
        operationName = "getBangumiDetail",
        call = { apiProvider.current().getBangumiDetail(id = bangumiId.toString()) },
        onSuccess = { body ->
            localDataSource.saveAndMapBangumiDetail(bangumiId, body, userName)
                ?: throw AppFunctionPolicies.elementNotFound(
                    "Bangumi not found. / 未找到对应番剧详情。"
                )
        },
        onFallback = {
            localDataSource.queryBangumiDetailCache(bangumiId = bangumiId, userName = userName)
        },
        handleNotFound = true,
    )

    override suspend fun findCachedBangumi(bangumiId: UUID): BangumiEntity? =
        withContext(ioDispatcher) { localDataSource.findCachedBangumi(bangumiId) }

    override suspend fun getDownloadTasks(bangumiId: UUID?): List<DownloadTaskEntity> =
        withContext(ioDispatcher) { localDataSource.queryDownloadTasks(bangumiId) }

    private suspend fun <Wire, Domain> fetchOnlineFirst(
        operationName: String,
        call: suspend () -> Response<Wire>,
        onSuccess: suspend (Wire) -> Domain,
        onFallback: suspend () -> Domain?,
        handleNotFound: Boolean,
    ): CachedResult<Domain> = withContext(ioDispatcher) {
        try {
            val response = call()
            when {
                response.isSuccessful -> {
                    val body = response.body()
                        ?: throw IOException("Empty response body for $operationName")
                    CachedResult(data = onSuccess(body), fromCache = false)
                }

                response.code() == 401 || response.code() == 403 -> {
                    throw AppFunctionPolicies.permissionRequired(
                        "Session expired or unauthorized (HTTP ${response.code()}). " +
                            "Please open Mana and sign in again. / " +
                            "登录会话已失效或无权限（HTTP ${response.code()}），请打开 Mana 重新登录。"
                    )
                }

                handleNotFound && response.code() == 404 -> {
                    throw AppFunctionPolicies.elementNotFound(
                        "Requested bangumi was not found (HTTP 404). / 未找到请求的番剧（HTTP 404）。"
                    )
                }

                else -> {
                    fallbackOrThrow(operationName, "HTTP ${response.code()}", onFallback)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: AppFunctionPermissionRequiredException) {
            throw e
        } catch (e: AppFunctionElementNotFoundException) {
            throw e
        } catch (e: Exception) {
            // Never leak server host, URL, or raw exception messages containing endpoints.
            val reason = e::class.java.simpleName.ifEmpty { "NetworkError" }
            fallbackOrThrow(operationName, reason, onFallback)
        }
    }

    private suspend fun <Domain> fallbackOrThrow(
        operationName: String,
        reason: String,
        onFallback: suspend () -> Domain?,
    ): CachedResult<Domain> {
        val cached = onFallback()
        if (cached != null) {
            return CachedResult(data = cached, fromCache = true)
        }
        throw AppFunctionPolicies.appUnknown(
            "Unable to load $operationName ($reason) and no local cache is available. / " +
                "无法获取 $operationName（$reason），且本地无可用缓存。"
        )
    }
}
