package me.sunzheng.mana.ui.profile

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.sunzheng.mana.MainActivity
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.account.auth.SessionLogout
import me.sunzheng.mana.account.auth.SessionOrigin
import me.sunzheng.mana.core.net.v2.routing.RoutingPreferences
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.ui.download.DownloadPathGateway
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.ThemeModeController
import me.sunzheng.mana.ui.theme.ThemeOption
import me.sunzheng.mana.utils.PreferenceManager as ManaPreferenceManager
import me.sunzheng.mana.videoplayer.VideoPlayerConfig
import me.sunzheng.mana.videoplayer.floating.AndroidOverlayPermissionHelper
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * 「我的」页 8 项设置的实际偏好键。
 *
 * 基线 `res/xml/pref_settings.xml` 的键有两类：带资源名的（`pref_key_*`，键值由资源给出）与字面量键
 * （`isAutoplay` / `pref_key_current_node`）。生产装配点用 `getString(R.string.pref_key_*)` 取真实值，
 * 本类的默认值即这些资源的实际内容（`isAutoplay`、`ja_first`、`background_playback`、
 * `floating_window_playback`、`download_max_concurrency`、`download_storage_path`、`dark_theme`），
 * 供纯 JVM 单测断言，避免测试里再抄一份键名。
 */
@Immutable
data class ProfilePreferenceKeys(
    val autoPlay: String = VideoPlayerConfig.PREF_KEY_AUTOPLAY,
    val jaFirst: String = "ja_first",
    val backgroundPlayback: String = "background_playback",
    val floatingWindow: String = "floating_window_playback",
    val downloadConcurrency: String = "download_max_concurrency",
    val downloadPath: String = "download_storage_path",
    val darkTheme: String = "dark_theme",
    val currentNode: String = CURRENT_NODE_KEY,
) {
    companion object {
        /** 基线 `pref_settings.xml` 里当前节点项的**字面量**键（没有对应 `pref_key_*` 资源）。 */
        const val CURRENT_NODE_KEY = "pref_key_current_node"

        /** 与资源实际值一致的默认键组，供单测使用。 */
        val DEFAULT = ProfilePreferenceKeys()
    }
}

/**
 * 偏好读写的最小抽象：让 [ProfileViewModel] 可以脱离 Android framework 做纯 JVM 单测。
 *
 * 只承载 boolean 类型的开关；并发数与下载路径由下载模块自己的存储（[DownloadPathGateway]）维护，
 * 不写默认 SharedPreferences（基线 `persistent=false` 语义）。
 */
interface ProfileSettingsStore {
    fun getBoolean(key: String, default: Boolean): Boolean

    fun putBoolean(key: String, value: Boolean)
}

/** 当前节点只读摘要（FR-7：设置页只展示，不提供编辑入口）。 */
interface ProfileNodeSummaryProvider {
    fun summary(): String
}

/** 悬浮窗权限判定；实现落在 Android 侧，ViewModel 只消费布尔结果。 */
interface ProfileOverlayPermission {
    fun canDrawOverlays(): Boolean
}

/** 登出动作：清会话 + 重启到登录页（`NEW_TASK|CLEAR_TASK` 语义与基线一致）。 */
interface ProfileSessionActions {
    fun logout()
}

/**
 * 「我的」页 UiState。
 *
 * 8 项设置按基线 `pref_settings.xml` 的顺序排列，另含「下载管理」行与「登出」项。
 * 下载路径摘要所需的健康快照直接复用下载模块的 [StorageHealth]，文案由 UI 层用
 * `DownloadPathController.formatSettingsSummary` 生成，**不在 ViewModel 里重复判定**。
 */
@Immutable
data class ProfileUiState(
    val autoPlay: Boolean = false,
    val jaFirst: Boolean = false,
    val backgroundPlayback: Boolean = false,
    val floatingWindow: Boolean = false,
    val downloadConcurrency: Int = 2,
    val storageHealth: StorageHealth? = null,
    val themeOptions: List<ThemeOption> = emptyList(),
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val currentNodeSummary: String = "",
    val overlayPermissionGranted: Boolean = true,
    /** 点开「后台小窗播放」但缺悬浮窗权限时为 true，UI 据此弹权限引导。 */
    val pendingOverlayPermission: Boolean = false,
    val hasLoaded: Boolean = false,
) {
    /** 后台小窗依赖后台播放（基线 `android:dependency`）。 */
    val floatingWindowEnabled: Boolean
        get() = backgroundPlayback
}

/**
 * 「我的」页 ViewModel（对位 `MySettingsActivity` + `GeneralSettingsFragment`）。
 *
 * 职责：8 项设置的读写、后台小窗对后台播放的依赖、下载并发/路径的非持久化语义、
 * 当前节点只读摘要、登出。
 */
@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val keys: ProfilePreferenceKeys,
    private val settings: ProfileSettingsStore,
    private val themeController: ThemeModeController,
    private val downloadPathGateway: DownloadPathGateway,
    private val nodeSummary: ProfileNodeSummaryProvider,
    private val overlayPermission: ProfileOverlayPermission,
    private val sessionActions: ProfileSessionActions,
    @Named("profileMainDispatcher") private val mainDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    /** 下载路径对话框族需要的数据访问入口（`ui/download/DownloadPathUi` 复用同一份实现）。 */
    val downloadGateway: DownloadPathGateway
        get() = downloadPathGateway

    private var themeJob: Job? = null
    private var healthJob: Job? = null

    init {
        themeJob = viewModelScope.launch(mainDispatcher) {
            themeController.themeMode.collect { mode ->
                _state.update { it.copy(themeMode = mode) }
            }
        }
        refresh()
    }

    override fun onCleared() {
        themeJob?.cancel()
        healthJob?.cancel()
        themeJob = null
        healthJob = null
        super.onCleared()
    }

    /**
     * 重新读取全部设置。回到前台时调用：节点可能在播放页被改、并发数可能在下载管理页被改，
     * 但**不发起任何网络请求**。
     */
    fun refresh() {
        val floatingPersisted = settings.getBoolean(keys.floatingWindow, false)
        val backgroundPlayback = settings.getBoolean(keys.backgroundPlayback, false)
        val overlayGranted = overlayPermission.canDrawOverlays()
        // 基线 `syncFloatingWindowSwitchWithPermission`：权限被撤销时开关归位为关闭（并落盘）。
        val floating = floatingPersisted && backgroundPlayback && overlayGranted
        if (floatingPersisted && !floating) {
            settings.putBoolean(keys.floatingWindow, false)
        }
        _state.update {
            it.copy(
                autoPlay = settings.getBoolean(keys.autoPlay, false),
                jaFirst = settings.getBoolean(keys.jaFirst, false),
                backgroundPlayback = backgroundPlayback,
                floatingWindow = floating,
                downloadConcurrency = downloadPathGateway.maxConcurrency(),
                themeOptions = themeController.options,
                themeMode = themeController.themeMode.value,
                currentNodeSummary = nodeSummary.summary(),
                overlayPermissionGranted = overlayGranted,
                hasLoaded = true,
            )
        }
        healthJob?.cancel()
        healthJob = viewModelScope.launch(mainDispatcher) {
            // 取消异常必须继续向上抛，否则 onCleared/refresh 的取消会被吞掉，
            // 旧的健康检查结果可能覆盖新一轮 refresh。
            val health = try {
                downloadPathGateway.inspectStorageHealth()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            }
            _state.update { it.copy(storageHealth = health) }
        }
    }

    fun setAutoPlay(enabled: Boolean) {
        settings.putBoolean(keys.autoPlay, enabled)
        _state.update { it.copy(autoPlay = enabled) }
    }

    fun setJaFirst(enabled: Boolean) {
        settings.putBoolean(keys.jaFirst, enabled)
        _state.update { it.copy(jaFirst = enabled) }
    }

    /**
     * 后台播放开关。关闭时同时清除「后台小窗」：基线里小窗依赖后台播放，关闭后不得残留开启态
     * （测试用例 TC-043）。
     */
    fun setBackgroundPlayback(enabled: Boolean) {
        settings.putBoolean(keys.backgroundPlayback, enabled)
        if (!enabled) {
            settings.putBoolean(keys.floatingWindow, false)
        }
        _state.update {
            it.copy(
                backgroundPlayback = enabled,
                floatingWindow = if (enabled) it.floatingWindow else false,
                pendingOverlayPermission = if (enabled) it.pendingOverlayPermission else false,
            )
        }
    }

    /**
     * 后台小窗开关。
     *
     * - 关闭：直接落盘；
     * - 后台播放关闭时不可开启（依赖禁用，不写值）；
     * - 缺悬浮窗权限：不写值，置 [ProfileUiState.pendingOverlayPermission] 等待 UI 引导授权。
     */
    fun requestFloatingWindowToggle(enabled: Boolean) {
        if (!enabled) {
            settings.putBoolean(keys.floatingWindow, false)
            _state.update { it.copy(floatingWindow = false, pendingOverlayPermission = false) }
            return
        }
        val current = _state.value
        if (!current.backgroundPlayback) {
            return
        }
        if (!overlayPermission.canDrawOverlays()) {
            _state.update { it.copy(pendingOverlayPermission = true) }
            return
        }
        settings.putBoolean(keys.floatingWindow, true)
        _state.update { it.copy(floatingWindow = true, pendingOverlayPermission = false) }
    }

    /** 从系统悬浮窗设置授权返回且已授权：开启小窗（仍需后台播放处于开启态）。 */
    fun confirmFloatingWindowEnabled() {
        val current = _state.value
        if (!current.backgroundPlayback || !overlayPermission.canDrawOverlays()) {
            _state.update { it.copy(pendingOverlayPermission = false) }
            return
        }
        settings.putBoolean(keys.floatingWindow, true)
        _state.update {
            it.copy(
                floatingWindow = true,
                overlayPermissionGranted = true,
                pendingOverlayPermission = false,
            )
        }
    }

    /** 取消 / 未授权返回：只收起引导，不写任何值。 */
    fun dismissOverlayPermissionRequest() {
        _state.update { it.copy(pendingOverlayPermission = false) }
    }

    /**
     * 最大同时下载数：写下载模块自己的存储（`global` SP 的 `download_max_concurrency`），
     * 不走 `pref_settings` 的 `download_max_concurrency` 偏好项（基线 `persistent=false`）。
     */
    fun setDownloadConcurrency(value: Int) {
        val clamped = value.coerceIn(DownloadConcurrencyRange.MIN, DownloadConcurrencyRange.MAX)
        downloadPathGateway.setMaxConcurrency(clamped)
        _state.update { it.copy(downloadConcurrency = clamped) }
    }

    fun setThemeMode(mode: ThemeMode) {
        themeController.setThemeMode(mode)
        _state.update { it.copy(themeMode = themeController.themeMode.value) }
    }

    fun logout() {
        sessionActions.logout()
    }

    /** 下载路径变化后刷新摘要（由 `DownloadPathUi` 在选中 / 重置成功后回调）。 */
    fun refreshDownloadPath() {
        refresh()
    }

    /** 并发数合法区间与下载模块 `DownloadPreferences` 的硬边界一致。 */
    private object DownloadConcurrencyRange {
        const val MIN = 1
        const val MAX = 5
    }
}

/**
 * 默认 SharedPreferences 实现：与基线 `PreferenceManager.getDefaultSharedPreferences` 同源，
 * 存量数据（用户升级前写下的开关）直接可读。
 */
@Singleton
class SharedPreferencesProfileSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
) : ProfileSettingsStore {

    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)

    override fun getBoolean(key: String, default: Boolean): Boolean =
        preferences.getBoolean(key, default)

    override fun putBoolean(key: String, value: Boolean) {
        preferences.edit { putBoolean(key, value) }
    }
}

@Singleton
class AndroidProfileNodeSummaryProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : ProfileNodeSummaryProvider {

    private val routingPreferences = RoutingPreferences(context)

    override fun summary(): String {
        if (routingPreferences.capability() == RoutingPreferences.CAPABILITY_NO) {
            return context.getString(R.string.node_unsupported)
        }
        val preference = routingPreferences.preference()
        if (!preference.isBackend) {
            return context.getString(R.string.node_auto)
        }
        val cached = routingPreferences.cachedBackends()
            ?.firstOrNull { it.id == preference.backendId }
        val label = preference.label
            ?: cached?.displayLabel
            ?: preference.backendId.orEmpty()
        val region = cached?.region
        return if (region.isNullOrBlank()) label else "$label ($region)"
    }
}

@Singleton
class AndroidProfileOverlayPermission @Inject constructor(
    @ApplicationContext context: Context,
) : ProfileOverlayPermission {

    private val helper = AndroidOverlayPermissionHelper(context.applicationContext)

    override fun canDrawOverlays(): Boolean = helper.canDrawOverlays()
}

/**
 * 登出：清理该 origin 的会话（账号库 + 内存 cookie + 登录态判据），
 * 然后 `NEW_TASK|CLEAR_TASK` 重启到登录页，返回栈整体清空（TC-051）。
 */
@Singleton
class DefaultProfileSessionActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionLogout: SessionLogout,
) : ProfileSessionActions {

    override fun logout() {
        val global = context.getSharedPreferences(
            ManaPreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        )
        val origin = SessionOrigin.keyOfHost(
            global.getString(ManaPreferenceManager.Global.STR_KEY_HOST, "") ?: "",
        )
        sessionLogout.clearSession(origin)
        context.startActivity(
            // TC-122：确认退出后回到 Host 设置页，而不是登录页。
            MainActivity.intentFor(context, loggedIn = false)
                .putExtra(MainActivity.EXTRA_START_ROUTE, ManaRoutes.HOST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }
}

/** 生产装配点：偏好键一律从资源取实际值，禁止在业务代码里写 `pref_key_*` 资源名。 */
@Module
@InstallIn(SingletonComponent::class)
object ProfileModule {

    /**
     * 页面协程统一跑在 `viewModelScope` 上；这里只提供默认主线程调度器，
     * 便于纯 JVM 单测替换为 `Dispatchers.Unconfined`（不是与进程同寿的作用域）。
     */
    @Provides
    @Named("profileMainDispatcher")
    fun provideProfileMainDispatcher(): CoroutineDispatcher = Dispatchers.Main.immediate

    @Provides
    fun provideProfilePreferenceKeys(@ApplicationContext context: Context): ProfilePreferenceKeys =
        ProfilePreferenceKeys(
            autoPlay = VideoPlayerConfig.PREF_KEY_AUTOPLAY,
            jaFirst = context.getString(R.string.pref_key_ja_first_bool),
            backgroundPlayback = context.getString(R.string.pref_key_background_playback),
            floatingWindow = context.getString(R.string.pref_key_floating_window),
            downloadConcurrency = context.getString(R.string.pref_key_download_concurrency),
            downloadPath = context.getString(R.string.pref_key_download_path),
            darkTheme = context.getString(R.string.pref_key_dark_theme),
            currentNode = ProfilePreferenceKeys.CURRENT_NODE_KEY,
        )
}

/** 接口 → 实现的绑定（全部 SingletonComponent，与 Activity/Fragment 生命周期无关）。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ProfileBindingsModule {

    @Binds
    @Singleton
    abstract fun bindProfileSettingsStore(impl: SharedPreferencesProfileSettingsStore): ProfileSettingsStore

    @Binds
    @Singleton
    abstract fun bindProfileNodeSummaryProvider(impl: AndroidProfileNodeSummaryProvider): ProfileNodeSummaryProvider

    @Binds
    @Singleton
    abstract fun bindProfileOverlayPermission(impl: AndroidProfileOverlayPermission): ProfileOverlayPermission

    @Binds
    @Singleton
    abstract fun bindProfileSessionActions(impl: DefaultProfileSessionActions): ProfileSessionActions
}
