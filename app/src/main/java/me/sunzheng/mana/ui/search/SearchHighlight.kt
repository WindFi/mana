package me.sunzheng.mana.ui.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import me.sunzheng.mana.home.search.domain.SummarySnippet
import java.text.Normalizer
import java.util.Locale

/** Default centered context window length (40-60 chars per TC-033). */
const val DEFAULT_SNIPPET_WINDOW_LENGTH: Int = 56

private const val SNIPPET_ELLIPSIS = "..."
private val WHITESPACE_REGEX = Regex("\\s+")

/**
 * Finds all NFKC- and case-insensitive match ranges in [text] for tokens in [query].
 * Overlapping or adjacent ranges are merged and sorted ascending.
 */
fun findHighlightRanges(
    text: String,
    query: String,
): List<IntRange> {
    if (text.isEmpty() || query.isBlank()) return emptyList()
    val normQuery = normalizeForHighlight(query)
    if (normQuery.isEmpty()) return emptyList()

    val terms = buildSearchTerms(normQuery)
    if (terms.isEmpty()) return emptyList()

    val mapped = mapNormalizedWithIndices(text)
    if (mapped.normalized.isEmpty()) return emptyList()

    val rawRanges = ArrayList<IntRange>()
    for (term in terms) {
        var searchFrom = 0
        while (searchFrom < mapped.normalized.length) {
            val hitIndex = mapped.normalized.indexOf(term, startIndex = searchFrom)
            if (hitIndex < 0) break
            val hitLast = hitIndex + term.length - 1
            if (hitIndex in mapped.origStarts.indices && hitLast in mapped.origEnds.indices) {
                val origStart = mapped.origStarts[hitIndex]
                val origEndExclusive = mapped.origEnds[hitLast]
                if (origStart < origEndExclusive) {
                    rawRanges.add(origStart until origEndExclusive)
                }
            }
            searchFrom = hitIndex + term.length.coerceAtLeast(1)
        }
    }

    return mergeRanges(rawRanges)
}

/**
 * Crops [text] into a centered context window around the first keyword hit in [query].
 * Returns `null` when [text] is blank.
 */
fun extractCenteredSnippet(
    text: String,
    query: String,
    windowLength: Int = DEFAULT_SNIPPET_WINDOW_LENGTH,
): SummarySnippet? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val safeWindow = windowLength.coerceAtLeast(1)
    val ranges = findHighlightRanges(trimmed, query)

    if (ranges.isEmpty()) {
        if (trimmed.length <= safeWindow) {
            return SummarySnippet(text = trimmed, matchStart = 0, matchEndExclusive = 0)
        }
        val end = alignEndBeforeSurrogate(trimmed, safeWindow)
        return SummarySnippet(
            text = trimmed.substring(0, end) + SNIPPET_ELLIPSIS,
            matchStart = 0,
            matchEndExclusive = 0,
        )
    }

    val primary = ranges.first()
    if (trimmed.length <= safeWindow) {
        return SummarySnippet(
            text = trimmed,
            matchStart = primary.first,
            matchEndExclusive = primary.last + 1,
        )
    }

    val hitLength = (primary.last + 1 - primary.first).coerceAtLeast(1)
    val halfPadding = ((safeWindow - hitLength) / 2).coerceAtLeast(0)
    val initialStart = (primary.first - halfPadding).coerceAtLeast(0)
    val rawEnd = (initialStart + maxOf(safeWindow, hitLength)).coerceAtMost(trimmed.length)
    val adjustedStart = (rawEnd - maxOf(safeWindow, hitLength)).coerceAtLeast(0)

    val start = alignStartAfterSurrogate(trimmed, adjustedStart)
    val end = alignEndBeforeSurrogate(trimmed, rawEnd)
    val prefix = if (start > 0) SNIPPET_ELLIPSIS else ""
    val suffix = if (end < trimmed.length) SNIPPET_ELLIPSIS else ""
    val body = trimmed.substring(start, end)
    val snippetText = prefix + body + suffix

    val matchStart = (prefix.length + (primary.first - start)).coerceIn(0, snippetText.length)
    val matchEnd = (prefix.length + (primary.last + 1 - start)).coerceIn(matchStart, snippetText.length)
    return SummarySnippet(
        text = snippetText,
        matchStart = matchStart,
        matchEndExclusive = matchEnd,
    )
}

/**
 * Re-centers an existing [SummarySnippet] to fit within [windowLength] if it is wider than desired.
 */
fun recenterSnippet(
    snippet: SummarySnippet,
    query: String,
    windowLength: Int = DEFAULT_SNIPPET_WINDOW_LENGTH,
): SummarySnippet {
    val body = snippet.text
    if (body.length <= windowLength + SNIPPET_ELLIPSIS.length * 2) {
        return snippet
    }
    val hadLeadingEllipsis = body.startsWith(SNIPPET_ELLIPSIS)
    val hadTrailingEllipsis = body.endsWith(SNIPPET_ELLIPSIS)
    val stripped = body
        .removePrefix(SNIPPET_ELLIPSIS)
        .removeSuffix(SNIPPET_ELLIPSIS)
    val recentered = extractCenteredSnippet(stripped, query, windowLength) ?: return snippet
    val prefix = if (hadLeadingEllipsis && !recentered.text.startsWith(SNIPPET_ELLIPSIS)) {
        SNIPPET_ELLIPSIS
    } else {
        ""
    }
    val suffix = if (hadTrailingEllipsis && !recentered.text.endsWith(SNIPPET_ELLIPSIS)) {
        SNIPPET_ELLIPSIS
    } else {
        ""
    }
    val finalText = prefix + recentered.text + suffix
    val shift = prefix.length
    val start = (recentered.matchStart + shift).coerceIn(0, finalText.length)
    val end = (recentered.matchEndExclusive + shift).coerceIn(start, finalText.length)
    return SummarySnippet(
        text = finalText,
        matchStart = start,
        matchEndExclusive = end,
    )
}

/**
 * Builds an [AnnotatedString] highlighting all matches of [query] in [text].
 */
fun buildHighlightedText(
    text: String,
    query: String,
    highlightColor: Color,
    highlightBackground: Color = Color.Unspecified,
    highlightWeight: FontWeight = FontWeight.SemiBold,
): AnnotatedString {
    if (text.isEmpty() || query.isBlank()) return AnnotatedString(text)
    val ranges = findHighlightRanges(text, query)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        val spanStyle = SpanStyle(
            color = highlightColor,
            background = highlightBackground,
            fontWeight = highlightWeight,
        )
        for (range in ranges) {
            val start = range.first.coerceIn(0, text.length)
            val end = (range.last + 1).coerceIn(start, text.length)
            if (start < end) {
                addStyle(style = spanStyle, start = start, end = end)
            }
        }
    }
}

/**
 * Builds an [AnnotatedString] for a [SummarySnippet], highlighting all [query] hits or falling back
 * to the snippet's precomputed match bounds.
 */
fun buildHighlightedSnippet(
    snippet: SummarySnippet,
    query: String,
    highlightColor: Color,
    highlightBackground: Color = Color.Unspecified,
    highlightWeight: FontWeight = FontWeight.SemiBold,
): AnnotatedString {
    if (snippet.text.isEmpty()) return AnnotatedString("")
    val queryHighlighted = buildHighlightedText(
        text = snippet.text,
        query = query,
        highlightColor = highlightColor,
        highlightBackground = highlightBackground,
        highlightWeight = highlightWeight,
    )
    if (queryHighlighted.spanStyles.isNotEmpty()) {
        return queryHighlighted
    }
    val start = snippet.matchStart.coerceIn(0, snippet.text.length)
    val end = snippet.matchEndExclusive.coerceIn(start, snippet.text.length)
    if (start >= end) return AnnotatedString(snippet.text)
    return buildAnnotatedString {
        append(snippet.text)
        addStyle(
            style = SpanStyle(
                color = highlightColor,
                background = highlightBackground,
                fontWeight = highlightWeight,
            ),
            start = start,
            end = end,
        )
    }
}

@Composable
fun rememberSearchHighlightedText(
    text: String,
    query: String,
): AnnotatedString {
    val highlightColor = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    return remember(text, query, highlightColor, highlightBg) {
        buildHighlightedText(
            text = text,
            query = query,
            highlightColor = highlightColor,
            highlightBackground = highlightBg,
        )
    }
}

@Composable
fun rememberSearchHighlightedSnippet(
    snippet: SummarySnippet,
    query: String,
): AnnotatedString {
    val highlightColor = MaterialTheme.colorScheme.onPrimaryContainer
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    return remember(snippet, query, highlightColor, highlightBg) {
        buildHighlightedSnippet(
            snippet = snippet,
            query = query,
            highlightColor = highlightColor,
            highlightBackground = highlightBg,
        )
    }
}

private fun normalizeForHighlight(raw: String): String {
    if (raw.isEmpty()) return ""
    return Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .trim()
        .lowercase(Locale.ROOT)
}

private fun buildSearchTerms(normQuery: String): List<String> {
    val splitTerms = normQuery.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
    if (splitTerms.isEmpty()) return emptyList()
    val distinct = LinkedHashSet<String>(splitTerms.size + 1)
    distinct.add(normQuery)
    distinct.addAll(splitTerms)
    return distinct.sortedByDescending { it.length }
}

private data class MappedNormalizedText(
    val normalized: String,
    val origStarts: IntArray,
    val origEnds: IntArray,
)

private fun mapNormalizedWithIndices(rawText: String): MappedNormalizedText {
    val normBuilder = StringBuilder(rawText.length)
    val starts = ArrayList<Int>(rawText.length)
    val ends = ArrayList<Int>(rawText.length)
    var index = 0
    while (index < rawText.length) {
        val codePoint = rawText.codePointAt(index)
        val charCount = Character.charCount(codePoint)
        val nextIndex = index + charCount
        val normChunk = Normalizer.normalize(
            rawText.substring(index, nextIndex),
            Normalizer.Form.NFKC,
        ).lowercase(Locale.ROOT)
        for (k in 0 until normChunk.length) {
            normBuilder.append(normChunk[k])
            starts.add(index)
            ends.add(nextIndex)
        }
        index = nextIndex
    }
    return MappedNormalizedText(
        normalized = normBuilder.toString(),
        origStarts = starts.toIntArray(),
        origEnds = ends.toIntArray(),
    )
}

private fun mergeRanges(rawRanges: List<IntRange>): List<IntRange> {
    if (rawRanges.isEmpty()) return emptyList()
    val sorted = rawRanges.sortedWith(compareBy<IntRange> { it.first }.thenBy { it.last })
    val merged = ArrayList<IntRange>(sorted.size)
    var current = sorted.first()
    for (i in 1 until sorted.size) {
        val next = sorted[i]
        if (next.first <= current.last + 1) {
            current = current.first..maxOf(current.last, next.last)
        } else {
            merged.add(current)
            current = next
        }
    }
    merged.add(current)
    return merged
}

private fun alignStartAfterSurrogate(text: String, index: Int): Int {
    if (index <= 0 || index >= text.length) return index.coerceIn(0, text.length)
    return if (Character.isLowSurrogate(text[index]) && Character.isHighSurrogate(text[index - 1])) {
        (index + 1).coerceAtMost(text.length)
    } else {
        index
    }
}

private fun alignEndBeforeSurrogate(text: String, index: Int): Int {
    if (index <= 0 || index >= text.length) return index.coerceIn(0, text.length)
    return if (Character.isLowSurrogate(text[index]) && Character.isHighSurrogate(text[index - 1])) {
        (index - 1).coerceAtLeast(0)
    } else {
        index
    }
}
