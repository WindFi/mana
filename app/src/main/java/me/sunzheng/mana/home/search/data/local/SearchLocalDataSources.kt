package me.sunzheng.mana.home.search.data.local

import android.app.SearchManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.SearchRecentSuggestions
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.sunzheng.mana.core.net.v2.database.BangumiDao
import me.sunzheng.mana.home.search.HistorySuggestionProvider
import me.sunzheng.mana.home.search.data.LocalSearchIndex
import me.sunzheng.mana.home.search.data.SearchHistoryStore
import me.sunzheng.mana.home.search.data.remote.SearchBangumiMapper
import me.sunzheng.mana.home.search.domain.SearchBangumiItem
import me.sunzheng.mana.home.search.domain.SearchQueryParams

/**
 * 基于 Room `BangumiDao.searchByLike` 的默认本地检索实现(也是 T2 FTS4 的降级委派目标).
 */
class LikeLocalSearchIndex(
    private val bangumiDao: BangumiDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LocalSearchIndex {

    override suspend fun query(
        params: SearchQueryParams,
        cap: Int,
    ): List<SearchBangumiItem> {
        val keyword = params.normalizedKeyword
        if (keyword.isEmpty() && !params.hasFilters) {
            return emptyList()
        }
        val queryTerm = selectPrimaryLikeTerm(keyword)
        val escaped = escapeLikePattern(queryTerm)
        val safeCap = cap.coerceAtLeast(1)
        return withContext(ioDispatcher) {
            bangumiDao.searchByLike(escapedWord = escaped, limit = safeCap)
                .map { SearchBangumiMapper.fromEntity(it) }
                .filter { it.matchesFilters(params) }
        }
    }

    override suspend fun suggest(
        keyword: String,
        limit: Int,
    ): List<SearchBangumiItem> {
        val normalized = keyword.trim()
        if (normalized.isEmpty()) return emptyList()
        val safeLimit = limit.coerceAtLeast(1)
        val escaped = escapeLikePattern(selectPrimaryLikeTerm(normalized))
        return withContext(ioDispatcher) {
            bangumiDao.searchByLike(escapedWord = escaped, limit = safeLimit * 2)
                .map { SearchBangumiMapper.fromEntity(it) }
                .take(safeLimit)
        }
    }

    internal fun selectPrimaryLikeTerm(normalizedKeyword: String): String {
        if (normalizedKeyword.isEmpty()) return ""
        val terms = normalizedKeyword.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        return terms.maxByOrNull { it.length } ?: normalizedKeyword
    }

    internal fun escapeLikePattern(raw: String): String {
        if (raw.isEmpty()) return ""
        return buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
        }
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}

/**
 * 与旧系统 [SearchRecentSuggestions] 同步的轻量桥接接口(便于纯 JVM 单测隔离 Android ContentResolver).
 */
interface LegacySearchSuggestionsBridge {
    fun readRecentQueries(limit: Int): List<String>
    fun saveQuery(query: String)
    fun clearAll()
}

/**
 * Android 运行期 [SearchRecentSuggestions] 同步桥接, 支持旧搜索建议源互操作.
 */
class AndroidLegacySearchSuggestionsBridge(
    context: Context,
) : LegacySearchSuggestionsBridge {

    private val appContext = context.applicationContext

    private fun authority(): String =
        "${appContext.packageName}.${HistorySuggestionProvider.AUTHORITY.substringAfterLast('.')}"

    override fun readRecentQueries(limit: Int): List<String> {
        val uri = Uri.parse("content://${authority()}/suggestions")
        val pairs = runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val textIndex = cursor.getColumnIndex(SearchManager.SUGGEST_COLUMN_TEXT_1)
                val dateIndex = cursor.getColumnIndex("date")
                if (textIndex < 0) {
                    emptyList()
                } else {
                    val rows = ArrayList<Pair<String, Long>>()
                    while (cursor.moveToNext()) {
                        val text = cursor.getString(textIndex)?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            val date = if (dateIndex >= 0) cursor.getLong(dateIndex) else 0L
                            rows.add(text to date)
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
            .take(limit.coerceAtLeast(1))
    }

    override fun saveQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        runCatching {
            SearchRecentSuggestions(appContext, authority(), HistorySuggestionProvider.MODE)
                .saveRecentQuery(trimmed, null)
        }
    }

    override fun clearAll() {
        runCatching {
            SearchRecentSuggestions(appContext, authority(), HistorySuggestionProvider.MODE)
                .clearHistory()
        }
    }
}

/**
 * 搜索历史存储实现: 支持去重置顶/单条删除/全部清空及与 [LegacySearchSuggestionsBridge] 同步.
 */
class SearchHistoryStoreImpl(
    private val preferences: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val legacyBridge: LegacySearchSuggestionsBridge? = null,
    private val maxStoredEntries: Int = DEFAULT_MAX_STORED_ENTRIES,
) : SearchHistoryStore {

    private val mutex = Mutex()
    private val gson = Gson()
    private val listType = object : TypeToken<List<String>>() {}.type

    override suspend fun getRecentQueries(limit: Int): List<String> {
        val safeLimit = limit.coerceAtLeast(1)
        return withContext(ioDispatcher) {
            mutex.withLock {
                val stored = readStoredList()
                if (stored != null) {
                    return@withLock stored.take(safeLimit)
                }
                val seeded = legacyBridge?.readRecentQueries(maxStoredEntries)
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.distinct()
                    .orEmpty()
                if (seeded.isNotEmpty()) {
                    writeStoredList(seeded)
                }
                seeded.take(safeLimit)
            }
        }
    }

    override suspend fun saveQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        withContext(ioDispatcher) {
            mutex.withLock {
                val current = readStoredList().orEmpty()
                val updated = ArrayList<String>(minOf(current.size + 1, maxStoredEntries))
                updated.add(trimmed)
                for (existing in current) {
                    if (existing != trimmed && updated.size < maxStoredEntries) {
                        updated.add(existing)
                    }
                }
                writeStoredList(updated)
            }
            legacyBridge?.saveQuery(trimmed)
        }
    }

    override suspend fun deleteQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        withContext(ioDispatcher) {
            mutex.withLock {
                val current = readStoredList() ?: return@withLock
                val updated = current.filter { it != trimmed }
                writeStoredList(updated)
            }
        }
    }

    override suspend fun clearAll() {
        withContext(ioDispatcher) {
            mutex.withLock {
                preferences.edit().putString(KEY_HISTORY_LIST, EMPTY_JSON_ARRAY).apply()
            }
            legacyBridge?.clearAll()
        }
    }

    private fun readStoredList(): List<String>? {
        if (!preferences.contains(KEY_HISTORY_LIST)) return null
        val raw = preferences.getString(KEY_HISTORY_LIST, null) ?: return emptyList()
        return try {
            val parsed: List<String>? = gson.fromJson(raw, listType)
            parsed?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: emptyList()
        } catch (_: JsonSyntaxException) {
            emptyList()
        }
    }

    private fun writeStoredList(items: List<String>) {
        preferences.edit().putString(KEY_HISTORY_LIST, gson.toJson(items)).apply()
    }

    companion object {
        const val KEY_HISTORY_LIST = "search_history_queries"
        private const val EMPTY_JSON_ARRAY = "[]"
        private const val DEFAULT_MAX_STORED_ENTRIES = 20
    }
}
