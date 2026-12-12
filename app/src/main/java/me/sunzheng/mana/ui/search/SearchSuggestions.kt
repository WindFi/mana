package me.sunzheng.mana.ui.search

import android.app.SearchManager
import android.content.Context
import android.net.Uri
import android.provider.SearchRecentSuggestions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.search.HistorySuggestionProvider

/** Test tags for search history suggestions. */
object SearchSuggestionTestTags {
    const val LIST = "mana-search-suggestions"

    fun item(query: String): String = "mana-search-suggestion-$query"
}

/**
 * Legacy search suggestion bridge aligning runtime authority to [HistorySuggestionProvider.authorityOf].
 */
object SearchSuggestionStore {

    const val MAX_SUGGESTIONS = 10

    fun authority(context: Context): String =
        HistorySuggestionProvider.authorityOf(context.packageName)

    fun recentQueries(context: Context, limit: Int = MAX_SUGGESTIONS): List<String> {
        val uri = Uri.parse("content://${authority(context)}/suggestions")
        val pairs = runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val textIndex = cursor.getColumnIndex(SearchManager.SUGGEST_COLUMN_TEXT_1)
                val dateIndex = cursor.getColumnIndex("date")
                if (textIndex < 0) {
                    emptyList<Pair<String, Long>>()
                } else {
                    val rows = mutableListOf<Pair<String, Long>>()
                    while (cursor.moveToNext()) {
                        val text = cursor.getString(textIndex)?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            rows.add(text to if (dateIndex >= 0) cursor.getLong(dateIndex) else 0L)
                        }
                    }
                    rows
                }
            }
        }.getOrNull().orEmpty()

        return pairs
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()
            .take(limit)
    }

    fun saveQuery(context: Context, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            SearchRecentSuggestions(context, authority(context), HistorySuggestionProvider.MODE)
                .saveRecentQuery(trimmed, null)
        }
    }

    fun clearAll(context: Context) {
        runCatching {
            SearchRecentSuggestions(context, authority(context), HistorySuggestionProvider.MODE)
                .clearHistory()
        }
    }
}

/**
 * Fallback/standalone search history suggestion list supporting click, single-delete, and clear-all.
 */
@Composable
fun SearchSuggestions(
    suggestions: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDelete: ((String) -> Unit)? = null,
    onClearAll: (() -> Unit)? = null,
) {
    if (suggestions.isEmpty()) return
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(SearchSuggestionTestTags.LIST),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item(key = "history-title", contentType = "history-title") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.compose_search_history_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onClearAll != null) {
                    TextButton(
                        onClick = onClearAll,
                        modifier = Modifier.testTag(SearchEntryTestTags.CLEAR_HISTORY),
                    ) {
                        Text(text = stringResource(R.string.search_history_clear_all))
                    }
                }
            }
        }
        items(
            items = suggestions,
            key = { query -> "history-$query" },
            contentType = { "history" },
        ) { query ->
            ListItem(
                headlineContent = { Text(text = query) },
                leadingContent = {
                    Icon(
                        painter = painterResource(R.drawable.ic_menu_history_24dp),
                        contentDescription = null,
                    )
                },
                trailingContent = if (onDelete != null) {
                    {
                        IconButton(
                            onClick = { onDelete(query) },
                            modifier = Modifier.testTag(SearchEntryTestTags.deleteHistory(query)),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.search_history_delete_cd, query),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .testTag(SearchSuggestionTestTags.item(query))
                    .clickable { onSelect(query) },
            )
        }
    }
}
