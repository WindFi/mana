package me.sunzheng.mana.home.search.data

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.home.search.data.local.LegacySearchSuggestionsBridge
import me.sunzheng.mana.home.search.data.local.SearchHistoryStoreImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryStoreTest {

    @Test
    fun `saveQuery trims ignores blank deduplicates and moves existing query to top`() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val bridge = RecordingLegacyBridge()
        val store = SearchHistoryStoreImpl(prefs, Dispatchers.Unconfined, bridge)

        store.saveQuery("   ")
        store.saveQuery("  Frieren  ")
        store.saveQuery("Mana")
        store.saveQuery("Frieren")

        assertEquals(listOf("Frieren", "Mana"), store.getRecentQueries())
        assertEquals(listOf("Frieren", "Mana", "Frieren"), bridge.savedQueries)
    }

    @Test
    fun `deleteQuery removes single entry without touching others`() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val store = SearchHistoryStoreImpl(prefs, Dispatchers.Unconfined)

        store.saveQuery("A")
        store.saveQuery("B")
        store.saveQuery("C")
        store.deleteQuery("B")

        assertEquals(listOf("C", "A"), store.getRecentQueries())
    }

    @Test
    fun `clearAll clears stored queries and notifies legacy bridge`() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val bridge = RecordingLegacyBridge()
        val store = SearchHistoryStoreImpl(prefs, Dispatchers.Unconfined, bridge)

        store.saveQuery("A")
        store.saveQuery("B")
        store.clearAll()

        assertTrue(store.getRecentQueries().isEmpty())
        assertEquals(1, bridge.clearCalls)
    }

    @Test
    fun `getRecentQueries seeds from legacy bridge on first read and respects limit`() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val bridge = RecordingLegacyBridge(initialLegacy = listOf("Q1", "Q2", "Q3"))
        val store = SearchHistoryStoreImpl(prefs, Dispatchers.Unconfined, bridge)

        assertEquals(listOf("Q1", "Q2"), store.getRecentQueries(limit = 2))
        assertEquals(listOf("Q1", "Q2", "Q3"), store.getRecentQueries(limit = 10))
    }

    @Test
    fun `corrupt json in preferences degrades safely to empty list`() = runBlocking {
        val prefs = InMemorySharedPreferences(
            mutableMapOf(SearchHistoryStoreImpl.KEY_HISTORY_LIST to "{corrupt"),
        )
        val store = SearchHistoryStoreImpl(prefs, Dispatchers.Unconfined)

        assertTrue(store.getRecentQueries().isEmpty())
        store.saveQuery("Recovered")
        assertEquals(listOf("Recovered"), store.getRecentQueries())
    }

    private class RecordingLegacyBridge(
        private val initialLegacy: List<String> = emptyList(),
    ) : LegacySearchSuggestionsBridge {
        val savedQueries = mutableListOf<String>()
        var clearCalls = 0

        override fun readRecentQueries(limit: Int): List<String> = initialLegacy.take(limit)

        override fun saveQuery(query: String) {
            savedQueries.add(query)
        }

        override fun clearAll() {
            clearCalls++
        }
    }

    private class InMemorySharedPreferences(
        private val values: MutableMap<String, Any?> = HashMap(),
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap(values)
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor(values)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class Editor(
            private val target: MutableMap<String, Any?>,
        ) : SharedPreferences.Editor {
            private val staged = HashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putStringSet(key: String?, values: Set<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) target.clear()
                staged.forEach { (k, v) ->
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }
}
