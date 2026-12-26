package me.sunzheng.mana.ui.theme

import android.app.UiModeManager
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：主题状态机与持久化。
 *
 * 偏好键由 Hilt 装配点用 `getString(R.string.pref_key_dark_theme)` 取（实际值 `dark_theme`），
 * 本测试用假 [ThemeModeStore] 验证状态机，不依赖 Android framework。
 */
class ThemeModeControllerTest {

    private class FakeStore(var value: String? = null) : ThemeModeStore {
        val writtenValues = mutableListOf<String>()
        override fun read(): String? = value
        override fun write(value: String) {
            this.value = value
            writtenValues += value
        }
    }

    private fun allOptions() = listOf(
        ThemeOption(R.string.title_light_theme, ThemeMode.VALUE_LIGHT, ThemeMode.LIGHT),
        ThemeOption(R.string.title_dark_theme, ThemeMode.VALUE_DARK, ThemeMode.DARK),
        ThemeOption(R.string.title_default_theme, ThemeMode.VALUE_SYSTEM, ThemeMode.SYSTEM),
    )

    private fun controller(
        store: FakeStore,
        supportsFollowSystem: Boolean,
        systemNightModeApplier: SystemNightModeApplier = SystemNightModeApplier {},
    ) = ThemeModeController(
        store = store,
        options = allOptions(),
        supportsFollowSystem = supportsFollowSystem,
        systemNightModeApplier = systemNightModeApplier,
    )

    @Test
    fun `empty preference defaults to light without writing`() {
        val store = FakeStore(value = null)
        val controller = controller(store, supportsFollowSystem = false)

        assertEquals(ThemeMode.LIGHT, controller.themeMode.value)
        assertTrue(store.writtenValues.isEmpty())
    }

    @Test
    fun `persisted dark value is restored`() {
        val store = FakeStore(ThemeMode.VALUE_DARK)
        val controller = controller(store, supportsFollowSystem = true)

        assertEquals(ThemeMode.DARK, controller.themeMode.value)
        assertTrue(store.writtenValues.isEmpty())
    }

    @Test
    fun `persisted follow system is restored on api 29`() {
        val store = FakeStore(ThemeMode.VALUE_SYSTEM)
        val controller = controller(store, supportsFollowSystem = true)

        assertEquals(ThemeMode.SYSTEM, controller.themeMode.value)
        assertTrue(store.writtenValues.isEmpty())
    }

    @Test
    fun `follow system falls back to light and is written back below api 29`() {
        val store = FakeStore(ThemeMode.VALUE_SYSTEM)
        val controller = controller(store, supportsFollowSystem = false)

        assertEquals(ThemeMode.LIGHT, controller.themeMode.value)
        assertEquals(listOf(ThemeMode.VALUE_LIGHT), store.writtenValues)
        assertEquals(ThemeMode.VALUE_LIGHT, store.value)
    }

    @Test
    fun `unknown persisted value falls back to light and is repaired`() {
        val store = FakeStore("9")
        val controller = controller(store, supportsFollowSystem = true)

        assertEquals(ThemeMode.LIGHT, controller.themeMode.value)
        assertEquals(listOf(ThemeMode.VALUE_LIGHT), store.writtenValues)
    }

    @Test
    fun `set theme mode updates state and persists value`() {
        val store = FakeStore()
        val controller = controller(store, supportsFollowSystem = true)

        controller.setThemeMode(ThemeMode.DARK)

        assertEquals(ThemeMode.DARK, controller.themeMode.value)
        assertEquals(ThemeMode.VALUE_DARK, store.value)
    }

    @Test
    fun `set follow system on api 29 persists two`() {
        val store = FakeStore()
        val controller = controller(store, supportsFollowSystem = true)

        controller.setThemeMode(ThemeMode.SYSTEM)

        assertEquals(ThemeMode.SYSTEM, controller.themeMode.value)
        assertEquals(ThemeMode.VALUE_SYSTEM, store.value)
    }

    @Test
    fun `set follow system below api 29 normalizes to light`() {
        val store = FakeStore()
        val controller = controller(store, supportsFollowSystem = false)

        controller.setThemeMode(ThemeMode.SYSTEM)

        assertEquals(ThemeMode.LIGHT, controller.themeMode.value)
        assertEquals(ThemeMode.VALUE_LIGHT, store.value)
    }

    @Test
    fun `options hide follow system below api 29`() {
        val withoutSystem = controller(FakeStore(), supportsFollowSystem = false)
        val withSystem = controller(FakeStore(), supportsFollowSystem = true)

        assertEquals(
            listOf(ThemeMode.LIGHT, ThemeMode.DARK),
            withoutSystem.options.map { it.mode },
        )
        assertFalse(withoutSystem.options.any { it.mode == ThemeMode.SYSTEM })

        assertEquals(3, withSystem.options.size)
    }

    @Test
    fun `theme mode preference values round trip`() {
        listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM).forEach { mode ->
            assertEquals(mode, ThemeMode.fromPreferenceValue(mode.preferenceValue))
        }
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromPreferenceValue(null))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromPreferenceValue(""))
    }

    @Test
    fun `toUiModeManagerNightMode maps every theme mode`() {
        assertEquals(UiModeManager.MODE_NIGHT_NO, toUiModeManagerNightMode(ThemeMode.LIGHT))
        assertEquals(UiModeManager.MODE_NIGHT_YES, toUiModeManagerNightMode(ThemeMode.DARK))
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, toUiModeManagerNightMode(ThemeMode.SYSTEM))
    }

    @Test
    fun `system night mode applier is invoked only on setThemeMode with normalized value`() {
        val applied = mutableListOf<ThemeMode>()
        val applier = SystemNightModeApplier { applied += it }

        // Init (even when repairing persisted SYSTEM on API < 29) must not trigger global side effects.
        val repairingController = controller(
            store = FakeStore(ThemeMode.VALUE_SYSTEM),
            supportsFollowSystem = false,
            systemNightModeApplier = applier,
        )
        assertEquals(ThemeMode.LIGHT, repairingController.themeMode.value)
        assertTrue(applied.isEmpty())

        repairingController.setThemeMode(ThemeMode.DARK)
        repairingController.setThemeMode(ThemeMode.SYSTEM)
        assertEquals(listOf(ThemeMode.DARK, ThemeMode.LIGHT), applied)

        val api29Applied = mutableListOf<ThemeMode>()
        val api29Controller = controller(
            store = FakeStore(),
            supportsFollowSystem = true,
            systemNightModeApplier = SystemNightModeApplier { api29Applied += it },
        )
        api29Controller.setThemeMode(ThemeMode.SYSTEM)
        assertEquals(listOf(ThemeMode.SYSTEM), api29Applied)
    }
}
