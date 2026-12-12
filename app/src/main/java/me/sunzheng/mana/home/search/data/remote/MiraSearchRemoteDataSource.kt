package me.sunzheng.mana.home.search.data.remote

import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import me.sunzheng.mana.core.CoverImage
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.BangumiModel
import me.sunzheng.mana.home.search.data.SearchRemoteDataSource
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import java.io.IOException
import java.util.UUID

/**
 * 搜索领域模型/OpenAPI DTO 与本地 Room 实体之间的反腐映射层.
 */
object SearchBangumiMapper {

    private val coverImageGson = Gson()

    fun toDomain(dto: BangumiSummaryDto): SearchBangumiItem? {
        val id = parseUuidOrNull(dto.id) ?: return null
        val cover = dto.coverImage
        return SearchBangumiItem(
            id = id,
            bgmId = dto.bgmId,
            name = dto.name.orEmpty(),
            nameCn = dto.nameCn.orEmpty(),
            summary = dto.summary.orEmpty(),
            coverUrl = cover?.url?.takeIf { it.isNotBlank() },
            coverColor = cover?.dominantColor?.takeIf { it.isNotBlank() },
            coverWidth = cover?.width,
            coverHeight = cover?.height,
            airDate = dto.airDate?.takeIf { it.isNotBlank() },
            airWeekday = dto.airWeekday?.takeIf { it in 0..6 },
            type = SearchItemType.fromApiValue(dto.type),
            subType = dto.subType?.takeIf { it.isNotBlank() },
            eps = null,
            itemId = parseUuidOrNull(dto.itemId),
        )
    }

    fun toEntity(item: SearchBangumiItem): BangumiEntity {
        val resolvedUrl = item.coverUrl?.takeIf { it.isNotBlank() }
        val resolvedColor = item.coverColor?.takeIf { it.isNotBlank() }
        val resolvedCoverImage = if (
            resolvedUrl != null ||
            resolvedColor != null ||
            item.coverWidth != null ||
            item.coverHeight != null
        ) {
            buildCoverImage(
                url = resolvedUrl.orEmpty(),
                dominantColor = resolvedColor,
                width = item.coverWidth ?: 0,
                height = item.coverHeight ?: 0,
            )
        } else {
            null
        }
        return BangumiEntity(
            id = item.id,
            bgmId = item.bgmId,
            name = item.name,
            nameCn = item.nameCn,
            summary = item.summary,
            image = resolvedUrl,
            cover = resolvedUrl,
            cover_color = resolvedColor,
            type = item.type?.legacyTypeCode ?: 0,
            airDate = item.airDate,
            // 旧版 ArrarysResourceUtils.dayInWeek 会直接下标访问 weekday % 7, 不可写负值
            airWeekday = item.airWeekday?.takeIf { it in 0..6 }?.toLong() ?: 0L,
            eps = item.eps ?: 0,
            coverImage = resolvedCoverImage,
        )
    }

    fun fromEntity(entity: BangumiEntity): SearchBangumiItem {
        val coverUrl = entity.coverImage?.url?.takeIf { it.isNotBlank() }
            ?: entity.image?.takeIf { it.isNotBlank() }
            ?: entity.cover?.takeIf { it.isNotBlank() }
        val coverColor = entity.coverImage?.dominantColor?.takeIf { it.isNotBlank() }
            ?: entity.cover_color?.takeIf { it.isNotBlank() }
        return SearchBangumiItem(
            id = entity.id,
            bgmId = entity.bgmId,
            name = entity.name.orEmpty(),
            nameCn = entity.nameCn.orEmpty(),
            summary = entity.summary.orEmpty(),
            coverUrl = coverUrl,
            coverColor = coverColor,
            coverWidth = entity.coverImage?.width?.takeIf { it > 0 },
            coverHeight = entity.coverImage?.height?.takeIf { it > 0 },
            airDate = entity.airDate?.takeIf { it.isNotBlank() },
            airWeekday = entity.airWeekday.toInt().takeIf { it in 0..6 },
            type = SearchItemType.fromLegacyCode(entity.type),
            subType = null,
            eps = entity.eps.takeIf { it > 0 },
            itemId = null,
        )
    }

    fun fromLegacyModel(model: BangumiModel): SearchBangumiItem {
        val coverUrl = model.coverImage?.url?.takeIf { it.isNotBlank() }
            ?: model.image?.takeIf { it.isNotBlank() }
            ?: model.cover?.takeIf { it.isNotBlank() }
        val coverColor = model.coverImage?.dominantColor?.takeIf { it.isNotBlank() }
            ?: model.cover_color?.takeIf { it.isNotBlank() }
        return SearchBangumiItem(
            id = model.id,
            bgmId = model.bgmId,
            name = model.name.orEmpty(),
            nameCn = model.nameCn.orEmpty(),
            summary = model.summary.orEmpty(),
            coverUrl = coverUrl,
            coverColor = coverColor,
            coverWidth = model.coverImage?.width?.takeIf { it > 0 },
            coverHeight = model.coverImage?.height?.takeIf { it > 0 },
            airDate = model.airDate?.takeIf { it.isNotBlank() },
            airWeekday = model.airWeekday.toInt().takeIf { it in 0..6 },
            type = SearchItemType.fromLegacyCode(model.type),
            subType = null,
            eps = model.eps.takeIf { it > 0 },
            itemId = null,
        )
    }

    /**
     * C1-b 旧接口不原生支持 type / eps 筛选, 回退时在客户端侧做兼容过滤.
     */
    fun filterLegacy(
        items: List<SearchBangumiItem>,
        params: SearchQueryParams,
    ): List<SearchBangumiItem> {
        val expectedType = params.type
        val expectedEps = params.normalizedEps
        if (expectedType == null && expectedEps == null) return items
        return items.filter { item ->
            val typeOk = expectedType == null || item.type == expectedType
            val epsOk = expectedEps == null || item.eps == expectedEps
            typeOk && epsOk
        }
    }

    private fun buildCoverImage(
        url: String,
        dominantColor: String?,
        width: Int,
        height: Int,
    ): CoverImage {
        val json = JsonObject().apply {
            addProperty("url", url)
            if (dominantColor != null) {
                addProperty("dominant_color", dominantColor)
            }
            addProperty("width", width)
            addProperty("height", height)
        }
        return coverImageGson.fromJson(json, CoverImage::class.java)
    }

    private fun parseUuidOrNull(raw: String?): UUID? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            UUID.fromString(trimmed)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/**
 * 新版 `GET /api/bangumi` 主远端数据源.
 */
class MiraSearchRemoteDataSource(
    private val endpointProvider: SearchApiEndpointProvider,
) : SearchRemoteDataSource {

    override suspend fun search(
        params: SearchQueryParams,
        offset: Int,
    ): SearchRemoteResult {
        val endpoint = try {
            endpointProvider.currentEndpoint()
        } catch (e: InvalidHostException) {
            return SearchRemoteResult.Failure(SearchError.InvalidHost(e.message))
        }

        return try {
            val response = endpoint.api.listBangumi(
                keyword = params.normalizedKeyword.takeIf { it.isNotEmpty() },
                offset = offset.coerceAtLeast(0),
                limit = params.normalizedLimit,
                type = params.type?.apiQueryValue,
                subType = params.normalizedSubType,
                eps = params.normalizedEps,
                orderBy = params.orderBy.apiValue,
                sort = params.sort.apiValue,
            )
            if (!response.isSuccessful) {
                return SearchRemoteResult.Failure(
                    SearchError.Http(code = response.code(), message = response.message()),
                )
            }
            val body = response.body()
            val rawDtos = body?.data.orEmpty()
            val mapped = rawDtos.mapNotNull { SearchBangumiMapper.toDomain(it) }
            SearchRemoteResult.Success(
                items = mapped,
                rawCount = rawDtos.size,
                total = (body?.total ?: mapped.size).coerceAtLeast(0),
                usedLegacyFallback = false,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            SearchRemoteResult.Failure(SearchError.Network(e.message))
        } catch (e: Exception) {
            SearchRemoteResult.Failure(SearchError.Unknown(e.message))
        }
    }
}
