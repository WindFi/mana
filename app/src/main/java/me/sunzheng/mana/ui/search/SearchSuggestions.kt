package me.sunzheng.mana.ui.search

import android.app.SearchManager
import android.content.Context
import android.net.Uri
import android.provider.SearchRecentSuggestions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.search.HistorySuggestionProvider

/** 历史建议的仪器 / UI 测试锚点。 */
object SearchSuggestionTestTags {
    const val LIST = "mana-search-suggestions"

    fun item(query: String): String = "mana-search-suggestion-$query"
}

/**
 * 搜索历史（复用基线 [HistorySuggestionProvider] 的 `SearchRecentSuggestions` 数据）。
 *
 * 读取走 `ContentResolver`，因此必须由调用方放到 IO 线程执行（见 [recentQueries]）；
 * 写入复用基线能力，不改数据库结构、不新增持久化。
 *
 * authority 用 `packageName` 组装：Manifest 里声明的是 `${applicationId}.historysugestionprovider`，
 * 而 `HistorySuggestionProvider.AUTHORITY` 是 release 包名常量；debug 包名带 `.debug` 后缀时
 * 只有按包名组装才能命中同一个 provider（release 下两者等价，与基线行为一致）。
 */
object SearchSuggestionStore {

    const val MAX_SUGGESTIONS = 10

    fun authority(context: Context): String =
        "${context.packageName}.${HistorySuggestionProvider.AUTHORITY.substringAfterLast('.')}"

    /** 读取最近的搜索词（按时间倒序、去重、截断）；任何 provider 异常都降级为空列表。 */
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

    /** 记录一次搜索（与基线 `SearchRecentSuggestions.saveRecentQuery` 同源）。 */
    fun saveQuery(context: Context, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            SearchRecentSuggestions(context, authority(context), HistorySuggestionProvider.MODE)
                .saveRecentQuery(trimmed, null)
        }
    }
}

/**
 * 搜索历史建议列表（输入为空 / 刚进入搜索页时展示）。
 *
 * 1:1 还原基线 `SearchView` 的 suggestion 点击行为：点一条即用它发起搜索。
 */
@Composable
fun SearchSuggestions(
    suggestions: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (suggestions.isEmpty()) return
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(SearchSuggestionTestTags.LIST),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item(key = "history-title", contentType = "history-title") {
            Text(
                text = stringResource(R.string.compose_search_history_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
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
                modifier = Modifier
                    .testTag(SearchSuggestionTestTags.item(query))
                    .clickable { onSelect(query) },
            )
        }
    }
}
