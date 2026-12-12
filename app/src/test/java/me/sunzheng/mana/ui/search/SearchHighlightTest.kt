package me.sunzheng.mana.ui.search

import androidx.compose.ui.graphics.Color
import me.sunzheng.mana.home.search.domain.SummarySnippet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHighlightTest {

    @Test
    fun `findHighlightRanges locates multiple occurrences and multi-term matches`() {
        val text = "葬送的芙莉莲: 芙莉莲与勇者一行人的魔法冒险之旅"

        val ranges = findHighlightRanges(text, "芙莉莲 冒险")

        assertEquals(
            listOf(3 until 6, 8 until 11, 20 until 22),
            ranges,
        )
        assertEquals("芙莉莲", text.substring(ranges[0].first, ranges[0].last + 1))
        assertEquals("芙莉莲", text.substring(ranges[1].first, ranges[1].last + 1))
        assertEquals("冒险", text.substring(ranges[2].first, ranges[2].last + 1))
    }

    @Test
    fun `findHighlightRanges matches case-insensitively and across NFKC fullwidth text`() {
        val text = "联动企划: \uFF26\uFF41\uFF54\uFF45/\uFF3A\uFF45\uFF52\uFF4F 与 Re:Zero"

        val ranges = findHighlightRanges(text, "fate re:zero")

        assertEquals(2, ranges.size)
        assertEquals("\uFF26\uFF41\uFF54\uFF45", text.substring(ranges[0].first, ranges[0].last + 1))
        assertEquals("Re:Zero", text.substring(ranges[1].first, ranges[1].last + 1))
    }

    @Test
    fun `findHighlightRanges merges overlapping matches and handles blank query`() {
        assertTrue(findHighlightRanges("芙莉莲", "   ").isEmpty())
        assertTrue(findHighlightRanges("", "芙莉莲").isEmpty())

        val merged = findHighlightRanges("aaa", "aa a")
        assertEquals(listOf(0 until 3), merged)
    }

    @Test
    fun `extractCenteredSnippet crops long summary to centered 40-60 char window around keyword`() {
        val prefix = "前文故事背景介绍".repeat(8) // 64 chars
        val suffix = "后续篇章展开描写".repeat(8) // 64 chars
        val summary = "${prefix}在魔法与芙莉莲的羁绊之后开启新篇章$suffix"

        val snippet = extractCenteredSnippet(summary, "芙莉莲")

        assertNotNull(snippet)
        val nonNull = checkNotNull(snippet)
        assertTrue(nonNull.text.startsWith("..."))
        assertTrue(nonNull.text.endsWith("..."))
        val coreLength = nonNull.text.removePrefix("...").removeSuffix("...").length
        assertTrue("Expected 40..60 chars, got $coreLength", coreLength in 40..60)
        assertEquals(
            "芙莉莲",
            nonNull.text.substring(nonNull.matchStart, nonNull.matchEndExclusive),
        )
    }

    @Test
    fun `extractCenteredSnippet handles match near end and surrogate pairs safely`() {
        val prefix = "\uD83C\uDF1F".repeat(40)
        val summary = "${prefix}结尾关键词Mana在这里"

        val snippet = extractCenteredSnippet(summary, "mana")

        assertNotNull(snippet)
        val nonNull = checkNotNull(snippet)
        assertEquals("Mana", nonNull.text.substring(nonNull.matchStart, nonNull.matchEndExclusive))
        // Ensure no unpaired UTF-16 surrogates remain at boundary
        for (i in nonNull.text.indices) {
            val ch = nonNull.text[i]
            if (Character.isHighSurrogate(ch)) {
                assertTrue(i + 1 < nonNull.text.length && Character.isLowSurrogate(nonNull.text[i + 1]))
            }
            if (Character.isLowSurrogate(ch)) {
                assertTrue(i > 0 && Character.isHighSurrogate(nonNull.text[i - 1]))
            }
        }
        assertNull(extractCenteredSnippet("   ", "mana"))
    }

    @Test
    fun `recenterSnippet shrinks wide domain snippet around keyword`() {
        val wideBody = "甲".repeat(50) + "芙莉莲" + "乙".repeat(50)
        val domainSnippet = SummarySnippet(
            text = "...$wideBody...",
            matchStart = 53,
            matchEndExclusive = 56,
        )

        val recentered = recenterSnippet(domainSnippet, "芙莉莲", windowLength = 50)

        val coreLen = recentered.text.removePrefix("...").removeSuffix("...").length
        assertTrue("Expected <= 52 chars, got $coreLen", coreLen in 40..56)
        assertEquals(
            "芙莉莲",
            recentered.text.substring(recentered.matchStart, recentered.matchEndExclusive),
        )
    }

    @Test
    fun `buildHighlightedText and buildHighlightedSnippet attach expected span colors`() {
        val fg = Color(0xFF112233)
        val bg = Color(0xFFCCDDEE)

        val annotated = buildHighlightedText(
            text = "葬送的芙莉莲",
            query = "芙莉莲",
            highlightColor = fg,
            highlightBackground = bg,
        )

        assertEquals(1, annotated.spanStyles.size)
        assertEquals(3, annotated.spanStyles[0].start)
        assertEquals(6, annotated.spanStyles[0].end)
        assertEquals(fg, annotated.spanStyles[0].item.color)
        assertEquals(bg, annotated.spanStyles[0].item.background)

        val fallbackAnnotated = buildHighlightedSnippet(
            snippet = SummarySnippet(text = "...简介命中...", matchStart = 3, matchEndExclusive = 7),
            query = "",
            highlightColor = fg,
            highlightBackground = bg,
        )
        assertEquals(1, fallbackAnnotated.spanStyles.size)
        assertEquals(3, fallbackAnnotated.spanStyles[0].start)
        assertEquals(7, fallbackAnnotated.spanStyles[0].end)
    }
}
