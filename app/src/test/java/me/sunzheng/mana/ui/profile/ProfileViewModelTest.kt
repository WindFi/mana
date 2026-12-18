package me.sunzheng.mana.ui.profile

import kotlinx.coroutines.Dispatchers
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.ui.download.DownloadPathGateway
import me.sunzheng.mana.ui.theme.ThemeModeController
import me.sunzheng.mana.ui.theme.ThemeModeStore
import me.sunzheng.mana.ui.theme.ThemeOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「我的」页 ViewModel 纯 JVM 单测。
 *
 * 断言基线 `pref_settings.xml` 的**实际 SP 键**（不是资源名），并锁定：
 * - 后台小窗对后台播放的依赖禁用关系；
 * - 并发数 / 下载路径的非持久化语义（写下载模块自己的存储，不写 `pref_settings` 的偏好键）；
 * - 当前节点只读；
 * - 深浅模式经 `ThemeModeController` 落盘 `dark_theme`，选项数随 API 分化。
 */
class ProfileViewModelTest {

    // ---------------------------------------------------------------- 假实现

    private class FakeSettingsStore : ProfileSettingsStore {
        val booleans = mutableMapOf<String, Boolean>()

        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default

        override fun putBoolean(key: String, value: Boolean) {
            booleans[key] = value
        }
    }

    private class FakeThemeStore(var value: String? = null) : ThemeModeStore {
        override fun read(): String? = value

        override fun write(value: String) {
            this.value = value
        }
    }

    private class FakeGateway(
        var concurrency: Int = 2,
        var health: StorageHealth = READY_HEALTH,
        var customPath: Boolean = false,
    ) : DownloadPathGateway {
        val appliedConcurrency = mutableListOf<Int>()
        var resetCount = 0
        var lastSelectedTreeUri: String? = null

        override fun maxConcurrency(): Int = concurrency

        override fun setMaxConcurrency(value: Int) {
            concurrency = value
            appliedConcurrency += value
        }

        override fun isCustomSafPath(): Boolean = customPath

        override fun activeStorageRootUri(): String? = null

        override fun requiresLegacyStoragePermission(): Boolean = false

        override fun hasLegacyStoragePermission(): Boolean = true

        override fun legacyStoragePermissions(): Array<String> = emptyArray()

        override suspend fun inspectStorageHealth(): StorageHealth = health

        override suspend fun resetToDefaultPath(): DownloadPathConfig {
            resetCount += 1
            customPath = false
            return DownloadPathConfig()
        }

        override suspend fun selectCustomSafPath(treeUri: String): Result<DownloadPathConfig> {
            lastSelectedTreeUri = treeUri
            customPath = true
            return Result.success(DownloadPathConfig())
        }
    }

    private class FakeNodeSummary(var value: String = "Auto (server chooses)") :
        ProfileNodeSummaryProvider {
        override fun summary(): String = value
    }

    private class FakeOverlayPermission(var granted: Boolean = true) : ProfileOverlayPermission {
        override fun canDrawOverlays(): Boolean = granted
    }

    private class FakeSessionActions : ProfileSessionActions {
        var logoutCount = 0

        override fun logout() {
            logoutCount += 1
        }
    }

    // ---------------------------------------------------------------- 构造

    private fun keys() = ProfilePreferenceKeys.DEFAULT

    private fun themeOptions(includeSystem: Boolean): List<ThemeOption> = buildList {
        add(ThemeOption(R.string.title_light_theme, ThemeMode.VALUE_LIGHT, ThemeMode.LIGHT))
        add(ThemeOption(R.string.title_dark_theme, ThemeMode.VALUE_DARK, ThemeMode.DARK))
        if (includeSystem) {
            add(
                ThemeOption(
                    R.string.title_default_theme,
                    ThemeMode.VALUE_SYSTEM,
                    ThemeMode.SYSTEM,
                ),
            )
        }
    }

    private fun viewModel(
        store: FakeSettingsStore = FakeSettingsStore(),
        gateway: FakeGateway = FakeGateway(),
        overlay: FakeOverlayPermission = FakeOverlayPermission(),
        node: FakeNodeSummary = FakeNodeSummary(),
        session: FakeSessionActions = FakeSessionActions(),
        themeStore: FakeThemeStore = FakeThemeStore(),
        supportsFollowSystem: Boolean = false,
    ): ProfileViewModel = ProfileViewModel(
        keys = keys(),
        settings = store,
        themeController = ThemeModeController(
            store = themeStore,
            options = themeOptions(supportsFollowSystem),
            supportsFollowSystem = supportsFollowSystem,
        ),
        downloadPathGateway = gateway,
        nodeSummary = node,
        overlayPermission = overlay,
        sessionActions = session,
        mainDispatcher = Dispatchers.Unconfined,
    )

    // ---------------------------------------------------------------- 键值与读写

    @Test
    fun `default keys match baseline pref_settings actual values`() {
        val keys = ProfilePreferenceKeys.DEFAULT

        assertEquals("isAutoplay", keys.autoPlay)
        assertEquals("ja_first", keys.jaFirst)
        assertEquals("background_playback", keys.backgroundPlayback)
        assertEquals("floating_window_playback", keys.floatingWindow)
        assertEquals("download_max_concurrency", keys.downloadConcurrency)
        assertEquals("download_storage_path", keys.downloadPath)
        assertEquals("dark_theme", keys.darkTheme)
        assertEquals("pref_key_current_node", keys.currentNode)
    }

    @Test
    fun `every switch writes the baseline preference key`() {
        val store = FakeSettingsStore()
        val gateway = FakeGateway()
        val vm = viewModel(store = store, gateway = gateway)

        vm.setAutoPlay(true)
        vm.setJaFirst(true)
        vm.setBackgroundPlayback(true)
        vm.requestFloatingWindowToggle(true)

        assertEquals(true, store.booleans["isAutoplay"])
        assertEquals(true, store.booleans["ja_first"])
        assertEquals(true, store.booleans["background_playback"])
        assertEquals(true, store.booleans["floating_window_playback"])

        val state = vm.state.value
        assertTrue(state.autoPlay)
        assertTrue(state.jaFirst)
        assertTrue(state.backgroundPlayback)
        assertTrue(state.floatingWindow)
    }

    @Test
    fun `refresh reads persisted switches and node summary`() {
        val store = FakeSettingsStore().apply {
            booleans["isAutoplay"] = true
            booleans["ja_first"] = true
            booleans["background_playback"] = true
            booleans["floating_window_playback"] = true
        }
        val node = FakeNodeSummary("Tokyo (JP)")
        val vm = viewModel(store = store, node = node)

        val state = vm.state.value
        assertTrue(state.autoPlay)
        assertTrue(state.jaFirst)
        assertTrue(state.backgroundPlayback)
        assertTrue(state.floatingWindow)
        assertEquals("Tokyo (JP)", state.currentNodeSummary)
        assertTrue(state.hasLoaded)
        // 当前节点只读：没有 setter，状态只来自 Provider。
        assertFalse(store.booleans.containsKey("pref_key_current_node"))
    }

    // ---------------------------------------------------------------- 后台小窗依赖

    @Test
    fun `floating window cannot be enabled while background playback is off`() {
        val store = FakeSettingsStore()
        val vm = viewModel(store = store)

        vm.requestFloatingWindowToggle(true)

        assertFalse(vm.state.value.floatingWindow)
        assertFalse(store.booleans["floating_window_playback"] ?: false)
        assertFalse(vm.state.value.floatingWindowEnabled)
    }

    @Test
    fun `turning background playback off disables and clears floating window`() {
        val store = FakeSettingsStore()
        val gateway = FakeGateway()
        val vm = viewModel(store = store, gateway = gateway)

        vm.setBackgroundPlayback(true)
        vm.requestFloatingWindowToggle(true)
        assertTrue(vm.state.value.floatingWindow)

        vm.setBackgroundPlayback(false)

        assertFalse(vm.state.value.backgroundPlayback)
        assertFalse(vm.state.value.floatingWindow)
        assertFalse(vm.state.value.floatingWindowEnabled)
        assertEquals(false, store.booleans["floating_window_playback"])
        assertEquals(false, store.booleans["background_playback"])
    }

    // ---------------------------------------------------------------- 悬浮窗权限

    @Test
    fun `missing overlay permission blocks the switch until granted`() {
        val store = FakeSettingsStore()
        val overlay = FakeOverlayPermission(granted = false)
        val vm = viewModel(store = store, overlay = overlay)

        vm.setBackgroundPlayback(true)
        vm.requestFloatingWindowToggle(true)

        assertFalse(vm.state.value.floatingWindow)
        assertTrue(vm.state.value.pendingOverlayPermission)
        assertFalse(store.booleans["floating_window_playback"] ?: false)

        overlay.granted = true
        vm.confirmFloatingWindowEnabled()

        assertTrue(vm.state.value.floatingWindow)
        assertFalse(vm.state.value.pendingOverlayPermission)
        assertEquals(true, store.booleans["floating_window_playback"])
    }

    @Test
    fun `cancelling the overlay guidance keeps everything unchanged`() {
        val store = FakeSettingsStore()
        val vm = viewModel(store = store, overlay = FakeOverlayPermission(granted = false))
        vm.setBackgroundPlayback(true)
        vm.requestFloatingWindowToggle(true)

        vm.dismissOverlayPermissionRequest()

        assertFalse(vm.state.value.pendingOverlayPermission)
        assertFalse(vm.state.value.floatingWindow)
    }

    @Test
    fun `refresh clears a floating switch whose overlay permission was revoked`() {
        val store = FakeSettingsStore().apply {
            booleans["background_playback"] = true
            booleans["floating_window_playback"] = true
        }
        val vm = viewModel(store = store, overlay = FakeOverlayPermission(granted = false))

        assertFalse(vm.state.value.floatingWindow)
        assertEquals(false, store.booleans["floating_window_playback"])
    }

    // ---------------------------------------------------------------- 下载并发与路径

    @Test
    fun `download concurrency clamps to one through five and uses the download module store`() {
        val store = FakeSettingsStore()
        val gateway = FakeGateway()
        val vm = viewModel(store = store, gateway = gateway)

        vm.setDownloadConcurrency(0)
        assertEquals(1, vm.state.value.downloadConcurrency)

        vm.setDownloadConcurrency(9)
        assertEquals(5, vm.state.value.downloadConcurrency)
        assertEquals(listOf(1, 5), gateway.appliedConcurrency)

        // 非持久化语义：不走 pref_settings 的 download_max_concurrency / download_storage_path 偏好键。
        assertFalse(store.booleans.containsKey("download_max_concurrency"))
        assertFalse(store.booleans.containsKey("download_storage_path"))
        assertNull(store.booleans["download_max_concurrency"])
    }

    @Test
    fun `refresh reads concurrency and storage health from the download gateway`() {
        val health = StorageHealth.Ready(
            isCustomSaf = true,
            displayLabel = "SD card",
            rootUri = "content://tree/sd",
            availableBytes = 42L,
        )
        val gateway = FakeGateway(concurrency = 4, health = health)
        val vm = viewModel(gateway = gateway)

        assertEquals(4, vm.state.value.downloadConcurrency)
        assertEquals(health, vm.state.value.storageHealth)
    }

    // ---------------------------------------------------------------- 主题

    @Test
    fun `theme options expose two entries below api 29 and three above`() {
        val withoutSystem = viewModel(supportsFollowSystem = false)
        val withSystem = viewModel(supportsFollowSystem = true)

        assertEquals(2, withoutSystem.state.value.themeOptions.size)
        assertEquals(3, withSystem.state.value.themeOptions.size)
        assertEquals(
            listOf(ThemeMode.LIGHT, ThemeMode.DARK),
            withoutSystem.state.value.themeOptions.map { it.mode },
        )
        assertEquals(
            listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.SYSTEM),
            withSystem.state.value.themeOptions.map { it.mode },
        )
    }

    @Test
    fun `theme selection writes dark_theme through the theme controller`() {
        val themeStore = FakeThemeStore()
        val vm = viewModel(themeStore = themeStore, supportsFollowSystem = true)

        vm.setThemeMode(ThemeMode.DARK)

        assertEquals(ThemeMode.VALUE_DARK, themeStore.value)
        assertEquals(ThemeMode.DARK, vm.state.value.themeMode)

        vm.setThemeMode(ThemeMode.SYSTEM)

        assertEquals(ThemeMode.VALUE_SYSTEM, themeStore.value)
        assertEquals(ThemeMode.SYSTEM, vm.state.value.themeMode)
    }

    @Test
    fun `follow system falls back to light below api 29 and writes back light`() {
        val themeStore = FakeThemeStore(ThemeMode.VALUE_SYSTEM)
        val vm = viewModel(themeStore = themeStore, supportsFollowSystem = false)

        assertEquals(ThemeMode.LIGHT, vm.state.value.themeMode)
        assertEquals(ThemeMode.VALUE_LIGHT, themeStore.value)
    }

    // ---------------------------------------------------------------- 并发滑块触觉反馈

    @Test
    fun `concurrency slider triggers haptic only when rounded step changes`() {
        assertTrue(shouldTriggerConcurrencyHaptic(2f, 3f))
        assertTrue(shouldTriggerConcurrencyHaptic(2.4f, 2.6f))
        assertTrue(shouldTriggerConcurrencyHaptic(5f, 4f))
        assertFalse(shouldTriggerConcurrencyHaptic(2f, 2f))
        assertFalse(shouldTriggerConcurrencyHaptic(2.1f, 2.4f))
        assertFalse(shouldTriggerConcurrencyHaptic(2.6f, 3.0f))
    }

    // ---------------------------------------------------------------- 登出

    @Test
    fun `logout delegates to session actions`() {
        val session = FakeSessionActions()
        val vm = viewModel(session = session)

        vm.logout()

        assertEquals(1, session.logoutCount)
    }

    private companion object {
        val READY_HEALTH = StorageHealth.Ready(
            isCustomSaf = false,
            displayLabel = "internal",
            rootUri = null,
            availableBytes = 1_000L,
        )
    }
}
