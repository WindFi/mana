package me.sunzheng.mana.home.search.data.remote

import android.util.Log
import kotlinx.coroutines.CancellationException
import me.sunzheng.mana.home.search.data.SearchRemoteDataSource
import me.sunzheng.mana.home.search.data.SearchTelemetry
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Host 脱敏哈希工具: 输出 SHA-256 前 8 位十六进制摘要, 严禁输出明文域名或完整 URL.
 */
object SearchHostTelemetryHasher {
    fun hashHost(normalizedHost: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalizedHost.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(8)
        for (i in 0 until 4) {
            val b = digest[i].toInt() and 0xFF
            sb.append(HEX_CHARS[b ushr 4])
            sb.append(HEX_CHARS[b and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

/**
 * 基于 Logcat 的脱敏埋点实现(统一 TAG = `ManaSearch`).
 */
class LogcatSearchTelemetry(
    private val sink: (level: String, tag: String, message: String) -> Unit = ::defaultLogSink,
) : SearchTelemetry {

    override fun recordApiFallbackTriggered(
        hostHash: String,
        httpCode: Int,
        offset: Int,
        limit: Int,
        hasFilters: Boolean,
    ) {
        sink(
            LEVEL_WARN,
            TAG,
            "event=search_api_fallback_triggered hostHash=$hostHash httpCode=$httpCode offset=$offset limit=$limit hasFilters=$hasFilters",
        )
    }

    override fun recordApiLegacyServed(
        hostHash: String,
        offset: Int,
        limit: Int,
        rawCount: Int,
        latencyMs: Long,
        clientFiltered: Boolean,
    ) {
        sink(
            LEVEL_INFO,
            TAG,
            "event=search_api_legacy_served hostHash=$hostHash offset=$offset limit=$limit rawCount=$rawCount latencyMs=$latencyMs clientFiltered=$clientFiltered",
        )
    }

    override fun recordApiFallbackFailed(
        hostHash: String,
        primaryCode: Int,
        legacyErrorKind: String,
        latencyMs: Long,
    ) {
        sink(
            LEVEL_WARN,
            TAG,
            "event=search_api_fallback_failed hostHash=$hostHash primaryCode=$primaryCode legacyErrorKind=$legacyErrorKind latencyMs=$latencyMs",
        )
    }

    override fun recordIndexBackfill(
        phase: String,
        indexedCount: Int,
        skippedCount: Int,
        elapsedMs: Long,
        errorKind: String?,
    ) {
        val errorPart = if (errorKind != null) " errorKind=$errorKind" else ""
        val level = if (phase == "failed") LEVEL_WARN else LEVEL_INFO
        sink(
            level,
            TAG,
            "event=search_index_backfill phase=$phase indexedCount=$indexedCount skippedCount=$skippedCount elapsedMs=$elapsedMs$errorPart",
        )
    }

    override fun recordIndexDegraded(
        reason: String,
        queryLen: Int,
        fallbackHitCount: Int,
    ) {
        val level = if (reason == "FTS_ERROR") LEVEL_WARN else LEVEL_INFO
        sink(
            level,
            TAG,
            "event=search_index_degraded reason=$reason queryLen=$queryLen fallbackHitCount=$fallbackHitCount",
        )
    }

    companion object {
        const val TAG = "ManaSearch"
        const val LEVEL_INFO = "INFO"
        const val LEVEL_WARN = "WARN"

        private fun defaultLogSink(level: String, tag: String, message: String) {
            try {
                if (level == LEVEL_WARN) {
                    Log.w(tag, message)
                } else {
                    Log.i(tag, message)
                }
            } catch (_: RuntimeException) {
                // 纯 JVM 测试未 mock android.util.Log 时静默降级
            }
        }
    }
}

/**
 * C1-b 旧接口按 Host 自动回退装饰器(架构设计 v2.1 §3.2.3).
 *
 * 仅当主接口 `GET /api/v2/bangumi` 返回 HTTP `404` 或 `405` 时: 
 * 1. 按归一化 Host 写入 30 分钟 TTL `LEGACY_ONLY` 缓存;
 * 2. 在同次挂起调用内透明回退至旧端点 `GET /api/home/bangumi`.
 * 401/403/5xx/网络超时/非法 Host/取消均严禁回退或缓存为旧 Host.
 */
class FallbackSearchRemoteDataSource(
    private val primary: SearchRemoteDataSource,
    private val endpointProvider: SearchApiEndpointProvider,
    private val telemetry: SearchTelemetry,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val capabilityTtlMillis: Long = DEFAULT_CAPABILITY_TTL_MILLIS,
) : SearchRemoteDataSource {

    private enum class HostCapability {
        LEGACY_ONLY,
    }

    private data class CachedCapability(
        val capability: HostCapability,
        val cachedAtMillis: Long,
    )

    private val hostCapabilities = ConcurrentHashMap<String, CachedCapability>()

    override suspend fun search(
        params: SearchQueryParams,
        offset: Int,
    ): SearchRemoteResult {
        val endpoint = try {
            endpointProvider.currentEndpoint()
        } catch (e: InvalidHostException) {
            return SearchRemoteResult.Failure(SearchError.InvalidHost(e.message))
        }

        val normalizedHost = endpoint.normalizedHost
        val hostHash = SearchHostTelemetryHasher.hashHost(normalizedHost)
        val cached = hostCapabilities[normalizedHost]
        val now = clockMillis()

        if (cached != null) {
            if (now - cached.cachedAtMillis < capabilityTtlMillis &&
                cached.capability == HostCapability.LEGACY_ONLY
            ) {
                return executeLegacy(
                    endpoint = endpoint,
                    hostHash = hostHash,
                    params = params,
                    offset = offset,
                    primaryCode = 0,
                    recordServedOnSuccess = true,
                )
            } else {
                hostCapabilities.remove(normalizedHost, cached)
            }
        }

        val primaryResult = primary.search(params, offset)
        if (primaryResult is SearchRemoteResult.Success) {
            return primaryResult
        }

        val failure = primaryResult as SearchRemoteResult.Failure
        val error = failure.error
        if (error is SearchError.Http && (error.code == 404 || error.code == 405)) {
            hostCapabilities[normalizedHost] = CachedCapability(
                capability = HostCapability.LEGACY_ONLY,
                cachedAtMillis = clockMillis(),
            )
            telemetry.recordApiFallbackTriggered(
                hostHash = hostHash,
                httpCode = error.code,
                offset = offset.coerceAtLeast(0),
                limit = params.normalizedLimit,
                hasFilters = params.hasFilters,
            )
            return executeLegacy(
                endpoint = endpoint,
                hostHash = hostHash,
                params = params,
                offset = offset,
                primaryCode = error.code,
                recordServedOnSuccess = false,
            )
        }

        return failure
    }

    private suspend fun executeLegacy(
        endpoint: SearchApiEndpoint,
        hostHash: String,
        params: SearchQueryParams,
        offset: Int,
        primaryCode: Int,
        recordServedOnSuccess: Boolean,
    ): SearchRemoteResult {
        val safeOffset = offset.coerceAtLeast(0)
        val limit = params.normalizedLimit
        val page = safeOffset / limit + 1
        val startMs = clockMillis()

        return try {
            val response = endpoint.api.listLegacyBangumi(
                page = page,
                count = limit,
                orderBy = LEGACY_ORDER_BY,
                name = params.normalizedKeyword,
            )
            val latencyMs = (clockMillis() - startMs).coerceAtLeast(0L)
            if (!response.isSuccessful) {
                telemetry.recordApiFallbackFailed(
                    hostHash = hostHash,
                    primaryCode = primaryCode,
                    legacyErrorKind = "HTTP_${response.code()}",
                    latencyMs = latencyMs,
                )
                return SearchRemoteResult.Failure(
                    SearchError.Http(code = response.code(), message = response.message()),
                )
            }

            val body = response.body()
            val rawModels = body?.data.orEmpty()
            val mapped = rawModels.map { SearchBangumiMapper.fromLegacyModel(it) }
            val filtered = SearchBangumiMapper.filterLegacy(mapped, params)
            val rawCount = rawModels.size
            val total = (body?.total?.takeIf { it >= 0 } ?: rawCount)

            if (recordServedOnSuccess) {
                telemetry.recordApiLegacyServed(
                    hostHash = hostHash,
                    offset = safeOffset,
                    limit = limit,
                    rawCount = rawCount,
                    latencyMs = latencyMs,
                    clientFiltered = filtered.size != mapped.size || params.hasFilters,
                )
            }

            SearchRemoteResult.Success(
                items = filtered,
                rawCount = rawCount,
                total = total,
                usedLegacyFallback = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val latencyMs = (clockMillis() - startMs).coerceAtLeast(0L)
            telemetry.recordApiFallbackFailed(
                hostHash = hostHash,
                primaryCode = primaryCode,
                legacyErrorKind = e::class.java.simpleName,
                latencyMs = latencyMs,
            )
            SearchRemoteResult.Failure(SearchError.Network(e.message))
        } catch (e: Exception) {
            val latencyMs = (clockMillis() - startMs).coerceAtLeast(0L)
            telemetry.recordApiFallbackFailed(
                hostHash = hostHash,
                primaryCode = primaryCode,
                legacyErrorKind = e::class.java.simpleName,
                latencyMs = latencyMs,
            )
            SearchRemoteResult.Failure(SearchError.Unknown(e.message))
        }
    }

    companion object {
        const val DEFAULT_CAPABILITY_TTL_MILLIS = 30L * 60L * 1000L
        private const val LEGACY_ORDER_BY = "air_date"
    }
}
