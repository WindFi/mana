package me.sunzheng.mana.videoplayer.floating

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FloatingWindowPreferencesTest {

    @Test
    fun getFloatingWindowScaleFactor_unset_returnsNull() {
        val prefs = DefaultFloatingWindowPreferences(FakeSharedPreferences())
        assertNull(prefs.getFloatingWindowScaleFactor())
    }

    @Test
    fun setAndGetFloatingWindowScaleFactor_validValue_roundTrips() {
        val storage = FakeSharedPreferences()
        val prefs = DefaultFloatingWindowPreferences(storage)

        prefs.setFloatingWindowScaleFactor(2.75f)
        assertEquals(2.75f, prefs.getFloatingWindowScaleFactor())
        assertEquals(
            2.75f,
            storage.rawValue(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE)
        )
    }

    @Test
    fun setFloatingWindowScaleFactor_outOfRangePositive_clampsToBounds() {
        val prefs = DefaultFloatingWindowPreferences(FakeSharedPreferences())

        prefs.setFloatingWindowScaleFactor(0.1f)
        assertEquals(
            FloatingWindowResizeMath.MIN_PERSISTED_SCALE,
            prefs.getFloatingWindowScaleFactor()
        )

        prefs.setFloatingWindowScaleFactor(9.5f)
        assertEquals(
            FloatingWindowResizeMath.MAX_PERSISTED_SCALE,
            prefs.getFloatingWindowScaleFactor()
        )
    }

    @Test
    fun setFloatingWindowScaleFactor_invalidValues_doNotOverwriteExistingValue() {
        val prefs = DefaultFloatingWindowPreferences(FakeSharedPreferences())
        prefs.setFloatingWindowScaleFactor(2.4f)

        prefs.setFloatingWindowScaleFactor(Float.NaN)
        prefs.setFloatingWindowScaleFactor(Float.POSITIVE_INFINITY)
        prefs.setFloatingWindowScaleFactor(Float.NEGATIVE_INFINITY)
        prefs.setFloatingWindowScaleFactor(0f)
        prefs.setFloatingWindowScaleFactor(-1f)

        assertEquals(2.4f, prefs.getFloatingWindowScaleFactor())
    }

    @Test
    fun getFloatingWindowScaleFactor_corruptedType_returnsNullWithoutCrashing() {
        val storage = FakeSharedPreferences().apply {
            putRaw(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE, "corrupted_string")
        }
        val prefs = DefaultFloatingWindowPreferences(storage)
        assertNull(prefs.getFloatingWindowScaleFactor())
    }

    @Test
    fun getFloatingWindowScaleFactor_corruptedNonPositiveStoredFloat_returnsNull() {
        val storage = FakeSharedPreferences().apply {
            putRaw(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE, -3.0f)
        }
        val prefs = DefaultFloatingWindowPreferences(storage)
        assertNull(prefs.getFloatingWindowScaleFactor())
    }

    @Test
    fun floatingWindowCorner_persistsIndependentlyFromScaleFactor() {
        val prefs = DefaultFloatingWindowPreferences(FakeSharedPreferences())
        assertEquals(FloatingWindowCorner.TOP_RIGHT, prefs.getFloatingWindowCorner())

        prefs.setFloatingWindowCorner(FloatingWindowCorner.BOTTOM_LEFT)
        prefs.setFloatingWindowScaleFactor(3.0f)

        assertEquals(FloatingWindowCorner.BOTTOM_LEFT, prefs.getFloatingWindowCorner())
        assertEquals(3.0f, prefs.getFloatingWindowScaleFactor())
    }

    @Test
    fun switches_defaultFalseAndRemainIndependent() {
        val prefs = DefaultFloatingWindowPreferences(FakeSharedPreferences())
        assertFalse(prefs.isBackgroundPlaybackEnabled())
        assertFalse(prefs.isFloatingWindowSwitchChecked())

        prefs.setFloatingWindowScaleFactor(2.0f)
        assertFalse(prefs.isFloatingWindowSwitchChecked())
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        fun putRaw(key: String, value: Any?) {
            data[key] = value
        }

        fun rawValue(key: String): Any? = data[key]

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? {
            if (key == null || !data.containsKey(key)) return defValue
            val value = data[key]
            if (value == null) return null
            return value as? String ?: throw ClassCastException("Expected String for $key")
        }

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (key == null || !data.containsKey(key)) return defValues
            @Suppress("UNCHECKED_CAST")
            return data[key] as? MutableSet<String> ?: throw ClassCastException("Expected Set for $key")
        }

        override fun getInt(key: String?, defValue: Int): Int {
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as? Int ?: throw ClassCastException("Expected Int for $key")
        }

        override fun getLong(key: String?, defValue: Long): Long {
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as? Long ?: throw ClassCastException("Expected Long for $key")
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as? Float ?: throw ClassCastException("Expected Float for $key")
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (key == null || !data.containsKey(key)) return defValue
            return data[key] as? Boolean ?: throw ClassCastException("Expected Boolean for $key")
        }

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearRequested = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?
            ): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toMutableSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = REMOVED
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearRequested = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearRequested) {
                    data.clear()
                    clearRequested = false
                }
                for ((key, value) in pending) {
                    if (value === REMOVED) {
                        data.remove(key)
                    } else {
                        data[key] = value
                    }
                }
                pending.clear()
            }
        }

        private companion object {
            val REMOVED = Any()
        }
    }
}
