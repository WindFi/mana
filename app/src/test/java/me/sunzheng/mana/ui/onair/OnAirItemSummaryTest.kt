package me.sunzheng.mana.ui.onair

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure JVM unit tests for [formatSummaryPreview] whitespace normalization and truncation boundaries.
 */
class OnAirItemSummaryTest {

    @Test
    fun returnsEmptyForNullBlankOrNonPositiveLimit() {
        assertEquals("", formatSummaryPreview(null))
        assertEquals("", formatSummaryPreview(""))
        assertEquals("", formatSummaryPreview("   \n\t\r  "))
        assertEquals("", formatSummaryPreview("hello", maxChars = 0))
        assertEquals("", formatSummaryPreview("hello", maxChars = -5))
    }

    @Test
    fun collapsesNewlinesAndRepeatedWhitespace() {
        assertEquals(
            "first line second line third",
            formatSummaryPreview("  first\n\nline   \t second\r\nline  third  "),
        )
    }

    @Test
    fun keepsExactMaxLengthWithoutEllipsisAndTruncatesBeyondLimit() {
        val exact = "a".repeat(SUMMARY_PREVIEW_MAX_CHARS)
        assertEquals(exact, formatSummaryPreview(exact))

        val exactWithTrailingSpaces = "$exact   \n  "
        assertEquals(exact, formatSummaryPreview(exactWithTrailingSpaces))

        val oneOver = "${exact}b"
        assertEquals("$exact\u2026", formatSummaryPreview(oneOver))

        val spaceAtBoundary = "$exact b"
        assertEquals("$exact\u2026", formatSummaryPreview(spaceAtBoundary))
    }

    @Test
    fun doesNotSplitSurrogatePairWhenTruncating() {
        val prefix = "a".repeat(4)
        val emoji = "\uD83C\uDFAC" // clapper board
        val input = "$prefix${emoji}end"
        assertEquals("$prefix\u2026", formatSummaryPreview(input, maxChars = 5))
        assertEquals("$prefix$emoji\u2026", formatSummaryPreview(input, maxChars = 6))
    }
}
