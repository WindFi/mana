package me.sunzheng.mana.home.search.domain

import java.util.UUID

/** 默认单页搜索条数(架构设计 v2.1 §3.1.8 / §3.2.1). */
const val DEFAULT_SEARCH_LIMIT: Int = 15

/** 本地索引默认检索上限. */
const val DEFAULT_LOCAL_SEARCH_CAP: Int = 200

/** 简介命中窗口前后截取字符数. */
const val DEFAULT_SUMMARY_SNIPPET_RADIUS: Int = 50

/**
 * 搜索媒体大类(对齐 OpenAPI `0298448` `ItemTypeQuery` 与本地 `BangumiEntity.type` 编码).
 */
enum class SearchItemType(
    val apiQueryValue: String,
    val responseValue: String,
    val legacyTypeCode: Int,
) {
    ANIME("Anime", "anime", 2),
    REAL("RealWorld", "real", 6),
    BOOK("Book", "book", 1),
    MUSIC("Music", "music", 3),
    GAME("Game", "game", 4);

    companion object {
        fun fromApiValue(raw: String?): SearchItemType? {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull {
                it.responseValue == normalized || it.apiQueryValue.lowercase() == normalized
            }
        }

        fun fromLegacyCode(code: Int): SearchItemType? =
            entries.firstOrNull { it.legacyTypeCode == code }
    }
}

/** 常用子类型常量(对齐 OpenAPI `ItemSubTypeQuery`). */
object SearchSubTypes {
    const val TV = "TV"
    const val WEB = "Web"
    const val OVA = "OVA"
    const val MOVIE = "Movie"
    const val OTHER = "Other"
    const val NOVEL = "Novel"
    const val MANGA = "Manga"
    const val DRAMA_JP = "DramaJp"
    const val DRAMA_EN = "DramaEn"
    const val DRAMA_CN = "DramaCn"
}

/** 搜索排序字段. */
enum class SearchOrderBy(val apiValue: String) {
    AIR_DATE("airDate"),
}

/** 搜索排序方向. */
enum class SearchSortOrder(val apiValue: String) {
    DESC("desc"),
    ASC("asc"),
}

/**
 * 强类型搜索查询参数.
 */
data class SearchQueryParams(
    val keyword: String,
    val type: SearchItemType? = null,
    val subType: String? = null,
    val eps: Int? = null,
    val limit: Int = DEFAULT_SEARCH_LIMIT,
    val orderBy: SearchOrderBy = SearchOrderBy.AIR_DATE,
    val sort: SearchSortOrder = SearchSortOrder.DESC,
) {
    val normalizedKeyword: String
        get() = keyword.trim()

    val normalizedSubType: String?
        get() = subType?.trim()?.takeIf { it.isNotEmpty() }

    val normalizedEps: Int?
        get() = eps?.takeIf { it >= 1 }

    val normalizedLimit: Int
        get() = limit.coerceIn(1, 300)

    val hasFilters: Boolean
        get() = type != null || normalizedSubType != null || normalizedEps != null
}

/**
 * 纯 Kotlin 番剧搜索条目领域模型(`airWeekday` 保留可空以防误显星期日).
 */
data class SearchBangumiItem(
    val id: UUID,
    val bgmId: Int = 0,
    val name: String = "",
    val nameCn: String = "",
    val summary: String = "",
    val coverUrl: String? = null,
    val coverColor: String? = null,
    val coverWidth: Int? = null,
    val coverHeight: Int? = null,
    val airDate: String? = null,
    val airWeekday: Int? = null,
    val type: SearchItemType? = null,
    val subType: String? = null,
    val eps: Int? = null,
    val itemId: UUID? = null,
) {
    fun primaryTitle(jaFirst: Boolean): String {
        val ja = name.trim()
        val cn = nameCn.trim()
        return if (jaFirst) {
            ja.ifEmpty { cn }
        } else {
            cn.ifEmpty { ja }
        }
    }

    fun matchesFilters(params: SearchQueryParams): Boolean {
        params.type?.let { expectedType ->
            if (type != expectedType) return false
        }
        params.normalizedSubType?.let { expectedSubType ->
            if (!expectedSubType.equals(subType, ignoreCase = true)) return false
        }
        params.normalizedEps?.let { expectedEps ->
            if (eps != expectedEps) return false
        }
        return true
    }
}

/**
 * 五档搜索匹配权重(严格满足标题类命中 > 远端其他维度 > 仅简介命中).
 */
enum class SearchMatchTier(val baseWeight: Int) {
    TITLE_EXACT(120),
    TITLE_PREFIX(100),
    TITLE_CONTAINS(70),
    REMOTE_OTHER(50),
    SUMMARY_ONLY(30),
}

/** 命中字段标识. */
enum class SearchMatchField {
    NAME,
    NAME_CN,
    SUMMARY,
    REMOTE_ONLY,
}

/**
 * 简介命中上下文片段及关键词高亮相对偏移.
 */
data class SummarySnippet(
    val text: String,
    val matchStart: Int,
    val matchEndExclusive: Int,
)

/**
 * 单条搜索结果的二次匹配元信息.
 */
data class SearchMatchInfo(
    val tier: SearchMatchTier,
    val score: Int,
    val matchedFields: Set<SearchMatchField>,
    val summarySnippet: SummarySnippet? = null,
    val fromLocalIndex: Boolean = false,
) {
    val isSummaryOnly: Boolean
        get() = tier == SearchMatchTier.SUMMARY_ONLY
}

/** 附带匹配权重信息的可展示条目. */
data class SearchRankedItem(
    val item: SearchBangumiItem,
    val matchInfo: SearchMatchInfo,
)

/**
 * 二次匹配与分页防跳动排序后的单页输出.
 */
data class RankedSearchPage(
    val primaryItems: List<SearchRankedItem>,
    val localSummarySupplement: List<SearchRankedItem>,
    val nextRemoteOffset: Int,
    val hasMoreRemote: Boolean,
)

/** 远端错误语义. */
sealed class SearchError {
    data class Http(val code: Int, val message: String? = null) : SearchError()
    data class Network(val message: String? = null) : SearchError()
    data class InvalidHost(val message: String? = null) : SearchError()
    data class Unknown(val message: String? = null) : SearchError()
}

/** 远端数据源单页结果. */
sealed interface SearchRemoteResult {
    data class Success(
        val items: List<SearchBangumiItem>,
        val rawCount: Int,
        val total: Int,
        val usedLegacyFallback: Boolean,
    ) : SearchRemoteResult

    data class Failure(
        val error: SearchError,
    ) : SearchRemoteResult
}

/** 仓储层返回给上层的分页结果契约. */
sealed interface SearchPageOutcome {
    data class Success(
        val primaryItems: List<SearchRankedItem>,
        val localSummarySupplement: List<SearchRankedItem>,
        val totalRemote: Int,
        val nextRemoteOffset: Int,
        val hasMoreRemote: Boolean,
        val usedLegacyFallback: Boolean,
        val isOfflineFallback: Boolean = false,
        val offlineError: SearchError? = null,
    ) : SearchPageOutcome

    data class Error(
        val error: SearchError,
    ) : SearchPageOutcome
}
