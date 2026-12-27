package me.sunzheng.mana.home.search.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SearchSecondaryMatcherTest {

    private val matcher = SearchSecondaryMatcher()

    private fun item(
        id: String = UUID.randomUUID().toString(),
        name: String = "",
        nameCn: String = "",
        summary: String = "",
        airDate: String? = "2024-01-01",
    ) = SearchBangumiItem(
        id = UUID.fromString(id),
        bgmId = 1,
        name = name,
        nameCn = nameCn,
        summary = summary,
        airDate = airDate,
    )

    @Test
    fun `tier weights strictly obey exact greater than prefix greater than contains greater than remote other greater than summary only`() {
        val exact = item(nameCn = "Frieren", airDate = "2020-01-01")
        val prefix = item(nameCn = "Frieren: Beyond", airDate = "2025-01-01")
        val contains = item(nameCn = "Story of Frieren", summary = "Frieren", airDate = "2026-01-01")
        val remoteOther = item(name = "Sousou", nameCn = "葬送的芙莉莲", summary = "魔法使", airDate = "2026-06-01")
        val summaryOnly = item(name = "Other", nameCn = "其他番剧", summary = "关于 Frieren 的旅途", airDate = "2026-12-01")

        val ranked = matcher.mergeAndRank(
            query = "frieren",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = false,
            remoteItems = listOf(summaryOnly, remoteOther, contains, prefix, exact),
            remoteTotal = 5,
            remoteRawCount = 5,
            currentRemoteOffset = 0,
            localHits = emptyList(),
        )

        assertEquals(
            listOf(exact.id, prefix.id, contains.id, remoteOther.id, summaryOnly.id),
            ranked.primaryItems.map { it.item.id },
        )
        assertEquals(
            listOf(
                SearchMatchTier.TITLE_EXACT,
                SearchMatchTier.TITLE_PREFIX,
                SearchMatchTier.TITLE_CONTAINS,
                SearchMatchTier.REMOTE_OTHER,
                SearchMatchTier.SUMMARY_ONLY,
            ),
            ranked.primaryItems.map { it.matchInfo.tier },
        )
        assertTrue(
            ranked.primaryItems[3].matchInfo.score > ranked.primaryItems[4].matchInfo.score,
        )
        assertTrue(ranked.localSummarySupplement.isEmpty())
        assertFalse(ranked.hasMoreRemote)
    }

    @Test
    fun `nfkc normalization matches fullwidth ascii and case insensitively`() {
        val fullwidthItem = item(name = "\uFF26\uFF41\uFF54\uFF45/\uFF3A\uFF45\uFF52\uFF4F", nameCn = "命运之夜前传")

        val match = matcher.classify(
            item = fullwidthItem,
            rawQuery = "fate/zero",
            jaFirst = true,
            fromRemote = false,
        )

        assertNotNull(match)
        assertEquals(SearchMatchTier.TITLE_EXACT, match!!.tier)
        assertEquals(125, match.score)
    }

    @Test
    fun `jaFirst grants bonus when primary display title matches`() {
        val jaExact = item(name = "Mana", nameCn = "魔法世界", airDate = "2024-05-01")
        val cnExact = item(name = "Mahou", nameCn = "Mana", airDate = "2024-05-01")

        val jaPreferred = matcher.mergeAndRank(
            query = "Mana",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = true,
            remoteItems = listOf(cnExact, jaExact),
            remoteTotal = 2,
            remoteRawCount = 2,
            currentRemoteOffset = 0,
            localHits = emptyList(),
        )
        assertEquals(jaExact.id, jaPreferred.primaryItems.first().item.id)
        assertEquals(125, jaPreferred.primaryItems.first().matchInfo.score)
        assertEquals(120, jaPreferred.primaryItems[1].matchInfo.score)

        val cnPreferred = matcher.mergeAndRank(
            query = "Mana",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = false,
            remoteItems = listOf(jaExact, cnExact),
            remoteTotal = 2,
            remoteRawCount = 2,
            currentRemoteOffset = 0,
            localHits = emptyList(),
        )
        assertEquals(cnExact.id, cnPreferred.primaryItems.first().item.id)
    }

    @Test
    fun `multi term query matches across title and rejects local bigram cross boundary false positive`() {
        val multiHit = item(name = "Sousou no Frieren", nameCn = "葬送的芙莉莲")
        // Query "芙莉莲" tokenizes to bi-grams "芙莉" + "莉莲":
        // "魔法芙莉与红莉莲" contains both "芙莉" and "莉莲" across boundaries without containing "芙莉莲".
        val crossBoundaryFalsePositive = item(
            name = "芙莉和莉莲",
            nameCn = "魔法芙莉与红莉莲",
            summary = "包含芙莉以及莉莲但不连续",
        )

        val hitInfo = matcher.classify(multiHit, "葬送 芙莉莲", jaFirst = false, fromRemote = false)
        assertNotNull(hitInfo)
        assertEquals(SearchMatchTier.TITLE_CONTAINS, hitInfo!!.tier)

        val rejected = matcher.classify(crossBoundaryFalsePositive, "芙莉莲", jaFirst = false, fromRemote = false)
        assertNull(rejected)
    }

    @Test
    fun `secondary sort orders by airDate desc or asc with blank dates last and id tie breaker`() {
        val newer = item(id = "00000000-0000-0000-0000-000000000002", nameCn = "Mana A", airDate = "2024-04-01")
        val older = item(id = "00000000-0000-0000-0000-000000000001", nameCn = "Mana B", airDate = "2022-04-01")
        val noDate = item(id = "00000000-0000-0000-0000-000000000000", nameCn = "Mana C", airDate = null)
        val sameDateB = item(id = "00000000-0000-0000-0000-000000000004", nameCn = "Mana D", airDate = "2024-04-01")

        val descPage = matcher.mergeAndRank(
            query = "Mana",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = false,
            remoteItems = listOf(noDate, older, sameDateB, newer),
            remoteTotal = 4,
            remoteRawCount = 4,
            currentRemoteOffset = 0,
            localHits = emptyList(),
        )
        assertEquals(
            listOf(newer.id, sameDateB.id, older.id, noDate.id),
            descPage.primaryItems.map { it.item.id },
        )

        val ascPage = matcher.mergeAndRank(
            query = "Mana",
            sortOrder = SearchSortOrder.ASC,
            jaFirst = false,
            remoteItems = listOf(noDate, newer, older),
            remoteTotal = 3,
            remoteRawCount = 3,
            currentRemoteOffset = 0,
            localHits = emptyList(),
        )
        assertEquals(
            listOf(older.id, newer.id, noDate.id),
            ascPage.primaryItems.map { it.item.id },
        )
    }

    @Test
    fun `summary snippet extracts centered window with valid highlight bounds`() {
        val prefix = "a".repeat(80)
        val suffix = "b".repeat(80)
        val target = item(nameCn = "标题不命中", summary = "${prefix}魔法使芙莉莲${suffix}")

        val info = matcher.classify(target, "芙莉莲", jaFirst = false, fromRemote = false)

        assertNotNull(info)
        assertEquals(SearchMatchTier.SUMMARY_ONLY, info!!.tier)
        val snippet = info.summarySnippet
        assertNotNull(snippet)
        assertTrue(snippet!!.text.startsWith("..."))
        assertTrue(snippet.text.endsWith("..."))
        assertEquals(
            "芙莉莲",
            snippet.text.substring(snippet.matchStart, snippet.matchEndExclusive),
        )
    }

    @Test
    fun `fullwidth summary snippet preserves original characters and maps highlight range accurately`() {
        val rawFullwidth = "\uFF26\uFF41\uFF54\uFF45/\uFF33\uFF54\uFF41\uFF59"
        val target = item(nameCn = "其他作品", summary = "关于${rawFullwidth}的故事")

        val info = matcher.classify(target, "fate", jaFirst = false, fromRemote = false)

        assertNotNull(info)
        assertEquals(SearchMatchTier.SUMMARY_ONLY, info!!.tier)
        val snippet = info.summarySnippet
        assertNotNull(snippet)
        assertTrue(snippet!!.text.contains(rawFullwidth))
        assertEquals(
            "\uFF26\uFF41\uFF54\uFF45",
            snippet.text.substring(snippet.matchStart, snippet.matchEndExclusive),
        )
    }

    @Test
    fun `multipage keeps local summary in supplement and promotes without duplication on later page`() {
        val remoteP1 = item(id = "00000000-0000-0000-0000-000000000010", nameCn = "Frieren Part 1")
        val localTitle = item(id = "00000000-0000-0000-0000-000000000011", nameCn = "Frieren")
        val localSummary = item(
            id = "00000000-0000-0000-0000-000000000012",
            nameCn = "Unrelated Title",
            summary = "mentions Frieren in summary",
        )

        val page1 = matcher.mergeAndRank(
            query = "Frieren",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = false,
            remoteItems = listOf(remoteP1),
            remoteTotal = 30,
            remoteRawCount = 15,
            currentRemoteOffset = 0,
            localHits = listOf(localTitle, localSummary),
        )

        assertEquals(15, page1.nextRemoteOffset)
        assertTrue(page1.hasMoreRemote)
        assertEquals(listOf(localTitle.id, remoteP1.id), page1.primaryItems.map { it.item.id })
        assertEquals(listOf(localSummary.id), page1.localSummarySupplement.map { it.item.id })

        val remoteP2Exact = item(
            id = "00000000-0000-0000-0000-000000000013",
            nameCn = "Frieren",
        )
        val page2 = matcher.mergeAndRank(
            query = "Frieren",
            sortOrder = SearchSortOrder.DESC,
            jaFirst = false,
            remoteItems = listOf(localSummary, remoteP2Exact),
            remoteTotal = 30,
            remoteRawCount = 15,
            currentRemoteOffset = 15,
            localHits = emptyList(),
            seenIds = page1.primaryItems.map { it.item.id }.toSet(),
            existingSupplement = page1.localSummarySupplement,
        )

        assertEquals(30, page2.nextRemoteOffset)
        assertFalse(page2.hasMoreRemote)
        assertEquals(listOf(remoteP2Exact.id, localSummary.id), page2.primaryItems.map { it.item.id })
        assertTrue(page2.localSummarySupplement.isEmpty())
    }
}
