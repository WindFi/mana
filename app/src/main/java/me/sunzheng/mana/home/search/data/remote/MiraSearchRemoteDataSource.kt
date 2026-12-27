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
        val itemId = parseUuidOrNull(dto.itemId)
        val id = resolveDomainId(dto, itemId) ?: return null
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
            itemId = itemId,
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

    fun fromEntity(entity: BangumiEntity): SearchBangumiItem =
        buildStoredItem(
            id = entity.id,
            bgmId = entity.bgmId,
            name = entity.name,
            nameCn = entity.nameCn,
            summary = entity.summary,
            coverImage = entity.coverImage,
            image = entity.image,
            cover = entity.cover,
            coverColorFallback = entity.cover_color,
            airDate = entity.airDate,
            storedWeekday = entity.airWeekday,
            legacyType = entity.type,
            eps = entity.eps,
        )

    fun fromLegacyModel(model: BangumiModel): SearchBangumiItem =
        buildStoredItem(
            id = model.id,
            bgmId = model.bgmId,
            name = model.name,
            nameCn = model.nameCn,
            summary = model.summary,
            coverImage = model.coverImage,
            image = model.image,
            cover = model.cover,
            coverColorFallback = model.cover_color,
            airDate = model.airDate,
            storedWeekday = model.airWeekday,
            legacyType = model.type,
            eps = model.eps,
        )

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

    private fun buildStoredItem(
        id: UUID,
        bgmId: Int,
        name: String?,
        nameCn: String?,
        summary: String?,
        coverImage: CoverImage?,
        image: String?,
        cover: String?,
        coverColorFallback: String?,
        airDate: String?,
        storedWeekday: Long,
        legacyType: Int,
        eps: Int,
    ): SearchBangumiItem {
        val coverUrl = coverImage?.url?.takeIf { it.isNotBlank() }
            ?: image?.takeIf { it.isNotBlank() }
            ?: cover?.takeIf { it.isNotBlank() }
        val coverColor = coverImage?.dominantColor?.takeIf { it.isNotBlank() }
            ?: coverColorFallback?.takeIf { it.isNotBlank() }
        return SearchBangumiItem(
            id = id,
            bgmId = bgmId,
            name = name.orEmpty(),
            nameCn = nameCn.orEmpty(),
            summary = summary.orEmpty(),
            coverUrl = coverUrl,
            coverColor = coverColor,
            coverWidth = coverImage?.width?.takeIf { it > 0 },
            coverHeight = coverImage?.height?.takeIf { it > 0 },
            airDate = airDate?.takeIf { it.isNotBlank() },
            // Room/旧模型 airWeekday 默认值为 0, 仅 1..6 视为有效星期几, 0 视为无值以防误显星期日
            airWeekday = storedWeekday.toInt().takeIf { it in 1..6 },
            type = SearchItemType.fromLegacyCode(legacyType),
            subType = null,
            eps = eps.takeIf { it > 0 },
            itemId = null,
        )
    }

    private fun resolveDomainId(dto: BangumiSummaryDto, itemId: UUID?): UUID? {
        parseUuidOrNull(dto.id)?.let { return it }
        if (itemId != null) return itemId
        if (dto.bgmId > 0) {
            return UUID.nameUUIDFromBytes("bangumi:bgm:${dto.bgmId}".toByteArray(Charsets.UTF_8))
        }
        val name = dto.name?.trim().orEmpty()
        val nameCn = dto.nameCn?.trim().orEmpty()
        if (name.isNotEmpty() || nameCn.isNotEmpty()) {
            val seed = "bangumi:name:$name:$nameCn:${dto.airDate.orEmpty()}"
            return UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8))
        }
        return null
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
 * 新版 `GET /api/v2/bangumi` 主远端数据源.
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
