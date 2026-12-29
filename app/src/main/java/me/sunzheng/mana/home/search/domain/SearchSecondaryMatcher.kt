package me.sunzheng.mana.home.search.domain

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/**
 * 纯 Kotlin 搜索二次匹配与排序引擎(架构设计 v2.1 §3.1.8).
 *
 * - 对标题(`nameCn` / `name`)与简介(`summary`)执行 NFKC + 大小写无关匹配;
 * - 严格保持 `TITLE_EXACT(120) > TITLE_PREFIX(100) > TITLE_CONTAINS(70) > REMOTE_OTHER(50) > SUMMARY_ONLY(30)`;
 * - 单页全量时全局合并排序;多页结果除首屏外按页内排序追加, 绝不回插既有可视区上方.
 */
class SearchSecondaryMatcher {

    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun tokenizeQuery(rawQuery: String): List<String> {
        val normalized = normalize(rawQuery)
        if (normalized.isEmpty()) return emptyList()
        return normalized.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    }

    /**
     * 计算单条目的二次匹配结果;对于非远端来源且未在本地直接命中的条目(例如 Bi-gram 跨边界假阳性), 返回 `null`.
     */
    fun classify(
        item: SearchBangumiItem,
        rawQuery: String,
        jaFirst: Boolean,
        fromRemote: Boolean,
    ): SearchMatchInfo? {
        val normQuery = normalize(rawQuery)
        if (normQuery.isEmpty()) {
            return if (fromRemote) {
                SearchMatchInfo(
                    tier = SearchMatchTier.REMOTE_OTHER,
                    score = SearchMatchTier.REMOTE_OTHER.baseWeight,
                    matchedFields = setOf(SearchMatchField.REMOTE_ONLY),
                    fromLocalIndex = false,
                )
            } else {
                null
            }
        }

        val terms = tokenizeQuery(rawQuery)
        val normName = normalize(item.name)
        val normNameCn = normalize(item.nameCn)
        val normPrimaryTitle = normalize(item.primaryTitle(jaFirst))
        val normSummary = normalize(item.summary)

        val matchedFields = LinkedHashSet<SearchMatchField>()
        val summaryMatched = matchesAllTerms(normSummary, normQuery, terms)
        if (summaryMatched) {
            matchedFields.add(SearchMatchField.SUMMARY)
        }

        val nameExact = normName.isNotEmpty() && normName == normQuery
        val nameCnExact = normNameCn.isNotEmpty() && normNameCn == normQuery
        if (nameExact || nameCnExact) {
            if (nameExact) matchedFields.add(SearchMatchField.NAME)
            if (nameCnExact) matchedFields.add(SearchMatchField.NAME_CN)
            val primaryBonus = if (normPrimaryTitle == normQuery) PRIMARY_TITLE_BONUS else 0
            return SearchMatchInfo(
                tier = SearchMatchTier.TITLE_EXACT,
                score = SearchMatchTier.TITLE_EXACT.baseWeight + primaryBonus,
                matchedFields = matchedFields,
                summarySnippet = if (summaryMatched) extractSummarySnippet(item.summary, normQuery, terms) else null,
                fromLocalIndex = !fromRemote,
            )
        }

        val namePrefix = normName.isNotEmpty() && normName.startsWith(normQuery)
        val nameCnPrefix = normNameCn.isNotEmpty() && normNameCn.startsWith(normQuery)
        if (namePrefix || nameCnPrefix) {
            if (namePrefix) matchedFields.add(SearchMatchField.NAME)
            if (nameCnPrefix) matchedFields.add(SearchMatchField.NAME_CN)
            val primaryBonus = if (normPrimaryTitle.startsWith(normQuery)) PRIMARY_TITLE_BONUS else 0
            return SearchMatchInfo(
                tier = SearchMatchTier.TITLE_PREFIX,
                score = SearchMatchTier.TITLE_PREFIX.baseWeight + primaryBonus,
                matchedFields = matchedFields,
                summarySnippet = if (summaryMatched) extractSummarySnippet(item.summary, normQuery, terms) else null,
                fromLocalIndex = !fromRemote,
            )
        }

        val nameContains = matchesAllTerms(normName, normQuery, terms)
        val nameCnContains = matchesAllTerms(normNameCn, normQuery, terms)
        val combinedTitle = when {
            normName.isNotEmpty() && normNameCn.isNotEmpty() -> "$normName $normNameCn"
            normName.isNotEmpty() -> normName
            else -> normNameCn
        }
        val combinedContains = terms.size > 1 && matchesAllTerms(combinedTitle, normQuery, terms)
        if (nameContains || nameCnContains || combinedContains) {
            if (nameContains || (combinedContains && terms.any { normName.contains(it) })) {
                matchedFields.add(SearchMatchField.NAME)
            }
            if (nameCnContains || (combinedContains && terms.any { normNameCn.contains(it) })) {
                matchedFields.add(SearchMatchField.NAME_CN)
            }
            val summaryBonus = if (summaryMatched) SUMMARY_CO_MATCH_BONUS else 0
            return SearchMatchInfo(
                tier = SearchMatchTier.TITLE_CONTAINS,
                score = SearchMatchTier.TITLE_CONTAINS.baseWeight + summaryBonus,
                matchedFields = matchedFields,
                summarySnippet = if (summaryMatched) extractSummarySnippet(item.summary, normQuery, terms) else null,
                fromLocalIndex = !fromRemote,
            )
        }

        if (summaryMatched) {
            return SearchMatchInfo(
                tier = SearchMatchTier.SUMMARY_ONLY,
                score = SearchMatchTier.SUMMARY_ONLY.baseWeight,
                matchedFields = setOf(SearchMatchField.SUMMARY),
                summarySnippet = extractSummarySnippet(item.summary, normQuery, terms),
                fromLocalIndex = !fromRemote,
            )
        }

        if (!fromRemote) {
            return null
        }

        return SearchMatchInfo(
            tier = SearchMatchTier.REMOTE_OTHER,
            score = SearchMatchTier.REMOTE_OTHER.baseWeight,
            matchedFields = setOf(SearchMatchField.REMOTE_ONLY),
            summarySnippet = null,
            fromLocalIndex = false,
        )
    }

    /**
     * 合并远端结果与本地检索命中并按分页协同规则排序.
     */
    fun mergeAndRank(
        query: String,
        sortOrder: SearchSortOrder,
        jaFirst: Boolean,
        remoteItems: List<SearchBangumiItem>,
        remoteTotal: Int,
        remoteRawCount: Int,
        currentRemoteOffset: Int,
        localHits: List<SearchBangumiItem>,
        seenIds: Set<UUID> = emptySet(),
        existingSupplement: List<SearchRankedItem> = emptyList(),
    ): RankedSearchPage {
        val nextRemoteOffset = currentRemoteOffset.coerceAtLeast(0) + remoteRawCount.coerceAtLeast(0)
        val hasMoreRemote = nextRemoteOffset < remoteTotal && remoteRawCount > 0
        val comparator = rankedComparator(sortOrder)

        val dedupRemote = remoteItems.distinctBy { it.id }
        val remoteIds = dedupRemote.mapTo(HashSet(dedupRemote.size)) { it.id }

        if (currentRemoteOffset > 0) {
            val newPageItems = dedupRemote
                .filter { it.id !in seenIds }
                .mapNotNull { item ->
                    classify(item, query, jaFirst, fromRemote = true)?.let { SearchRankedItem(item, it) }
                }
                .sortedWith(comparator)
            val remainingSupplement = existingSupplement.filter {
                it.item.id !in remoteIds && it.item.id !in seenIds
            }
            return RankedSearchPage(
                primaryItems = newPageItems,
                localSummarySupplement = remainingSupplement,
                nextRemoteOffset = nextRemoteOffset,
                hasMoreRemote = hasMoreRemote,
            )
        }

        val remoteRanked = dedupRemote.mapNotNull { item ->
            classify(item, query, jaFirst, fromRemote = true)?.let { SearchRankedItem(item, it) }
        }
        val localOnlyRanked = localHits
            .distinctBy { it.id }
            .filter { it.id !in remoteIds }
            .mapNotNull { item ->
                classify(item, query, jaFirst, fromRemote = false)?.let { SearchRankedItem(item, it) }
            }

        return if (!hasMoreRemote) {
            val merged = (remoteRanked + localOnlyRanked).sortedWith(comparator)
            RankedSearchPage(
                primaryItems = merged,
                localSummarySupplement = emptyList(),
                nextRemoteOffset = nextRemoteOffset,
                hasMoreRemote = false,
            )
        } else {
            val localTitleMatches = localOnlyRanked.filter { !it.matchInfo.isSummaryOnly }
            val localSummaryOnly = localOnlyRanked
                .filter { it.matchInfo.isSummaryOnly }
                .sortedWith(comparator)
            val primary = (remoteRanked + localTitleMatches).sortedWith(comparator)
            RankedSearchPage(
                primaryItems = primary,
                localSummarySupplement = localSummaryOnly,
                nextRemoteOffset = nextRemoteOffset,
                hasMoreRemote = true,
            )
        }
    }

    /**
     * 离线或远端失败时的纯本地检索排序.
     */
    fun rankOfflineFallback(
        query: String,
        sortOrder: SearchSortOrder,
        jaFirst: Boolean,
        localHits: List<SearchBangumiItem>,
    ): List<SearchRankedItem> {
        val comparator = rankedComparator(sortOrder)
        return localHits
            .distinctBy { it.id }
            .mapNotNull { item ->
                classify(item, query, jaFirst, fromRemote = false)?.let { SearchRankedItem(item, it) }
            }
            .sortedWith(comparator)
    }

    fun extractSummarySnippet(
        rawSummary: String,
        normQuery: String,
        terms: List<String>,
        radius: Int = DEFAULT_SUMMARY_SNIPPET_RADIUS,
    ): SummarySnippet? {
        val trimmed = rawSummary.trim()
        if (trimmed.isEmpty()) return null
        val range = findRawMatchRange(trimmed, normQuery, terms)
            ?: findNfkcMappedRawRange(trimmed, normQuery, terms)

        if (range == null) {
            // 极端组合字符边界无法映射回原串时, 保留用户原文片段而不替换为 NFKC 改写文本
            val end = minOf(trimmed.length, (radius * 2).coerceAtLeast(1))
            val suffix = if (end < trimmed.length) ELLIPSIS else ""
            return SummarySnippet(
                text = trimmed.substring(0, end) + suffix,
                matchStart = 0,
                matchEndExclusive = 0,
            )
        }

        val windowStart = (range.first - radius).coerceAtLeast(0)
        val windowEnd = (range.last + 1 + radius).coerceAtMost(trimmed.length)
        val prefix = if (windowStart > 0) ELLIPSIS else ""
        val suffix = if (windowEnd < trimmed.length) ELLIPSIS else ""
        val snippetText = prefix + trimmed.substring(windowStart, windowEnd) + suffix
        val matchStart = prefix.length + (range.first - windowStart)
        val matchEnd = prefix.length + (range.last + 1 - windowStart)
        return SummarySnippet(
            text = snippetText,
            matchStart = matchStart,
            matchEndExclusive = matchEnd,
        )
    }

    private fun findNfkcMappedRawRange(
        rawSummary: String,
        normQuery: String,
        terms: List<String>,
    ): IntRange? {
        val normBuilder = StringBuilder(rawSummary.length)
        val origStarts = ArrayList<Int>(rawSummary.length)
        val origEnds = ArrayList<Int>(rawSummary.length)
        var i = 0
        while (i < rawSummary.length) {
            val codePoint = rawSummary.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val nextIdx = i + charCount
            val normChunk = Normalizer.normalize(
                rawSummary.substring(i, nextIdx),
                Normalizer.Form.NFKC,
            ).lowercase(Locale.ROOT)
            for (k in 0 until normChunk.length) {
                normBuilder.append(normChunk[k])
                origStarts.add(i)
                origEnds.add(nextIdx)
            }
            i = nextIdx
        }
        val normLower = normBuilder.toString()
        val hit = findFirstTermRange(normLower, normQuery, terms) ?: return null
        if (hit.first !in origStarts.indices || hit.last !in origEnds.indices) return null
        val rawStart = origStarts[hit.first]
        val rawEndExclusive = origEnds[hit.last]
        if (rawStart >= rawEndExclusive) return null
        return rawStart until rawEndExclusive
    }

    private fun findRawMatchRange(
        rawText: String,
        normQuery: String,
        terms: List<String>,
    ): IntRange? {
        val directFull = rawText.indexOf(normQuery, ignoreCase = true)
        if (directFull >= 0) {
            return directFull until (directFull + normQuery.length)
        }
        var earliest: IntRange? = null
        for (term in terms) {
            val idx = rawText.indexOf(term, ignoreCase = true)
            if (idx >= 0) {
                val range = idx until (idx + term.length)
                if (earliest == null || range.first < earliest.first) {
                    earliest = range
                }
            }
        }
        return earliest
    }

    private fun findFirstTermRange(
        normLower: String,
        normQuery: String,
        terms: List<String>,
    ): IntRange? {
        val fullIdx = normLower.indexOf(normQuery)
        if (fullIdx >= 0) {
            return fullIdx until (fullIdx + normQuery.length)
        }
        var earliest: IntRange? = null
        for (term in terms) {
            val idx = normLower.indexOf(term)
            if (idx >= 0) {
                val range = idx until (idx + term.length)
                if (earliest == null || range.first < earliest.first) {
                    earliest = range
                }
            }
        }
        return earliest
    }

    private fun matchesAllTerms(
        normalizedText: String,
        normQuery: String,
        terms: List<String>,
    ): Boolean {
        if (normalizedText.isEmpty() || terms.isEmpty()) return false
        if (normalizedText.contains(normQuery)) return true
        return terms.all { normalizedText.contains(it) }
    }

    private fun rankedComparator(sortOrder: SearchSortOrder): Comparator<SearchRankedItem> =
        Comparator { a, b ->
            val scoreCompare = b.matchInfo.score.compareTo(a.matchInfo.score)
            if (scoreCompare != 0) return@Comparator scoreCompare

            val dateA = a.item.airDate?.trim().orEmpty()
            val dateB = b.item.airDate?.trim().orEmpty()
            val dateCompare = when {
                dateA.isEmpty() && dateB.isEmpty() -> 0
                dateA.isEmpty() -> 1
                dateB.isEmpty() -> -1
                sortOrder == SearchSortOrder.DESC -> dateB.compareTo(dateA)
                else -> dateA.compareTo(dateB)
            }
            if (dateCompare != 0) return@Comparator dateCompare

            a.item.id.toString().compareTo(b.item.id.toString())
        }

    companion object {
        private const val PRIMARY_TITLE_BONUS = 5
        private const val SUMMARY_CO_MATCH_BONUS = 5
        private const val ELLIPSIS = "..."
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
