package me.sunzheng.mana.home.search.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTokenizerTest {

    @Test
    fun `tokenizeForIndex splits Chinese Hiragana Katakana and Hangul into overlapping bigrams`() {
        assertEquals(
            listOf("葬送", "送の", "のフ", "フリ", "リー", "ーレ", "レン"),
            SearchTokenizer.tokenizeForIndex("葬送のフリーレン"),
        )
        assertEquals(
            listOf("葬送", "送的", "的芙", "芙莉", "莉莲"),
            SearchTokenizer.tokenizeForIndex("葬送的芙莉莲"),
        )
        assertEquals(
            listOf("테스", "스트"),
            SearchTokenizer.tokenizeForIndex("테스트"),
        )
    }

    @Test
    fun `normalize and tokenize apply NFKC and case folding while keeping alphanumeric words`() {
        val tokens = SearchTokenizer.tokenizeForIndex("\uFF32\uFF25\uFF10全角与Fate联动")
        assertEquals(
            listOf("re0", "全角", "角与", "fate", "联动"),
            tokens,
        )
    }

    @Test
    fun `buildQueryPlan triggers SingleCharFallback for standalone or mixed single CJK character`() {
        assertEquals(
            SearchTokenizer.FtsQueryPlan.SingleCharFallback,
            SearchTokenizer.buildQueryPlan("龙"),
        )
        assertEquals(
            SearchTokenizer.FtsQueryPlan.SingleCharFallback,
            SearchTokenizer.buildQueryPlan("  の  "),
        )
        assertEquals(
            SearchTokenizer.FtsQueryPlan.SingleCharFallback,
            SearchTokenizer.buildQueryPlan("第1季"),
        )
    }

    @Test
    fun `buildQueryPlan safely strips or escapes FTS4 reserved operators and punctuation`() {
        val reZeroPlan = SearchTokenizer.buildQueryPlan("Re:Zero")
        assertTrue(reZeroPlan is SearchTokenizer.FtsQueryPlan.Match)
        assertEquals("re* zero*", (reZeroPlan as SearchTokenizer.FtsQueryPlan.Match).matchExpression)

        val operatorPlan = SearchTokenizer.buildQueryPlan("\"test*\" -foo")
        assertTrue(operatorPlan is SearchTokenizer.FtsQueryPlan.Match)
        val expr = (operatorPlan as SearchTokenizer.FtsQueryPlan.Match).matchExpression
        assertEquals("test* foo*", expr)

        val percentPlan = SearchTokenizer.buildQueryPlan("100%")
        assertTrue(percentPlan is SearchTokenizer.FtsQueryPlan.Match)
        assertEquals("100*", (percentPlan as SearchTokenizer.FtsQueryPlan.Match).matchExpression)

        assertEquals(
            SearchTokenizer.FtsQueryPlan.Empty,
            SearchTokenizer.buildQueryPlan("()'\""),
        )
        assertEquals(
            "\"foo\"\"bar\"",
            SearchTokenizer.escapeFtsToken("foo\"bar"),
        )
    }

    @Test
    fun `buildQueryPlan quotes CJK bigrams and deduplicates repeated query tokens`() {
        val plan = SearchTokenizer.buildQueryPlan("のフリー フリ")
        assertTrue(plan is SearchTokenizer.FtsQueryPlan.Match)
        assertEquals(
            "\"のフ\" \"フリ\" \"リー\"",
            (plan as SearchTokenizer.FtsQueryPlan.Match).matchExpression,
        )
    }

    @Test
    fun `contentHash is deterministic 64-bit FNV-1a and sensitive to indexVersion and all text fields`() {
        val base = SearchTokenizer.contentHash(
            indexVersion = 1,
            name = "Sousou no Frieren",
            nameCn = "葬送的芙莉莲",
            summary = "勇者一行人的旅途",
        )
        val same = SearchTokenizer.contentHash(
            indexVersion = 1,
            name = "Sousou no Frieren",
            nameCn = "葬送的芙莉莲",
            summary = "勇者一行人的旅途",
        )
        assertEquals(base, same)

        // Null vs empty equivalence matches BangumiEntity/SearchBangumiItem contract
        assertEquals(
            SearchTokenizer.contentHash(1, null, null, null),
            SearchTokenizer.contentHash(1, "", "", ""),
        )

        assertNotEquals(
            base,
            SearchTokenizer.contentHash(2, "Sousou no Frieren", "葬送的芙莉莲", "勇者一行人的旅途"),
        )
        assertNotEquals(
            base,
            SearchTokenizer.contentHash(1, "Sousou no Frieren", "葬送的芙莉莲", "新简介"),
        )
        assertNotEquals(
            SearchTokenizer.contentHash(1, "ab", "c", ""),
            SearchTokenizer.contentHash(1, "a", "bc", ""),
        )
    }
}
