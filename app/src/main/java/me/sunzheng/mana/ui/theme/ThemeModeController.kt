package me.sunzheng.mana.ui.theme

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.preference.PreferenceManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import javax.inject.Singleton

/**
 * 「我的」页深浅模式可选项的一项。
 *
 * [labelRes] 是模式名称的**字符串资源 id**，在 Compose 侧用 `stringResource` 解析；[value] 来自
 * `R.array.theme_values`。项数随 API 分化：API 24–28 只有浅色 / 深色两项，API 29+ 才有
 * 「跟随系统」，因此 UI 必须动态读取，禁止硬编码三项。
 *
 * 这里**不缓存已解析的字符串**：`MainActivity` 声明了 `configChanges=locale`，切换应用语言时
 * Activity 不重建，本类是进程级单例，缓存文案会让深浅模式区块停在旧语言（其余 `stringResource`
 * 文案已随 Configuration 刷新，表现为「只有深浅模式没有英 / 日翻译」）。
 */
@Immutable
data class ThemeOption(
    val labelRes: Int,
    val value: String,
    val mode: ThemeMode,
)

/** Persists per-app night mode to the OS (API 31+ UiModeManager) so cold-start SplashScreen matches. */
fun interface SystemNightModeApplier {
    fun apply(mode: ThemeMode)
}

internal fun toUiModeManagerNightMode(mode: ThemeMode): Int = when (mode) {
    ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
    ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
    ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
}

internal fun applySystemApplicationNightMode(context: Context, mode: ThemeMode) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    runCatching {
        context.getSystemService(UiModeManager::class.java)
            ?.setApplicationNightMode(toUiModeManagerNightMode(mode))
    }
}

/** 偏好读写的最小抽象：让主题状态机可以脱离 Android framework 做纯 JVM 单测。 */
interface ThemeModeStore {
    fun read(): String?
    fun write(value: String)
}

internal class SharedPreferencesThemeModeStore(
    private val preferences: SharedPreferences,
    private val key: String,
) : ThemeModeStore {

    override fun read(): String? = preferences.getString(key, null)

    override fun write(value: String) {
        preferences.edit().putString(key, value).apply()
    }
}

/**
 * 进程级深浅模式 SSOT。
 *
 * 读写一律走 `ThemeModeController`，运行期只更新 [themeMode] 这个 [StateFlow]；**绝不调用
 * `AppCompatDelegate.setDefaultNightMode()`**，否则会重建 Activity，造成主题切换割裂。
 *
 * 偏好键由 DI 装配点用 `getString(R.string.pref_key_dark_theme)` 取（实际键 `dark_theme`），
 * 本类不感知资源名，避免写死键名后与旧设置数据分裂。
 */
@Singleton
class ThemeModeController(
    private val store: ThemeModeStore,
    options: List<ThemeOption>,
    private val supportsFollowSystem: Boolean,
    private val systemNightModeApplier: SystemNightModeApplier = SystemNightModeApplier {},
) {

    /** 当前系统真正可用的主题项；API < 29 过滤掉「跟随系统」。 */
    val options: List<ThemeOption> =
        options.filter { supportsFollowSystem || it.mode != ThemeMode.SYSTEM }

    private val _themeMode = MutableStateFlow(resolveInitialMode())

    /** 当前主题模式；Compose 宿主用 `collectAsStateWithLifecycle()` 订阅。 */
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /**
     * 切换主题。API < 29 上传入 [ThemeMode.SYSTEM] 会按当前可用性回退为浅色，
     * 不抛异常、不写不可用的值。
     */
    fun setThemeMode(mode: ThemeMode) {
        val normalized = normalize(mode)
        store.write(normalized.preferenceValue)
        _themeMode.value = normalized
        systemNightModeApplier.apply(normalized)
    }

    private fun resolveInitialMode(): ThemeMode {
        val raw = store.read()
        val normalized = normalize(ThemeMode.fromPreferenceValue(raw))
        // 「跟随系统」只存在于 values-v29；持久化值可能来自换机 / 系统降级，必须回退并回写。
        if (raw != null && raw != normalized.preferenceValue) {
            store.write(normalized.preferenceValue)
        }
        return normalized
    }

    private fun normalize(mode: ThemeMode): ThemeMode =
        if (mode == ThemeMode.SYSTEM && !supportsFollowSystem) ThemeMode.LIGHT else mode
}

/** 把 [ThemeModeController] 装配成 Hilt 单例（进程内唯一）。 */
@Module
@InstallIn(SingletonComponent::class)
object ThemeModeModule {

    @Singleton
    @Provides
    fun provideThemeModeController(@ApplicationContext context: Context): ThemeModeController =
        ThemeModeController(
            store = SharedPreferencesThemeModeStore(
                PreferenceManager.getDefaultSharedPreferences(context),
                context.getString(R.string.pref_key_dark_theme),
            ),
            options = readThemeOptions(context),
            supportsFollowSystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            systemNightModeApplier = SystemNightModeApplier { mode ->
                applySystemApplicationNightMode(context, mode)
            },
        )

    /** 动态读取 `theme_values`，禁止在 Compose 侧硬编码三项；名称只保留资源 id。 */
    internal fun readThemeOptions(context: Context): List<ThemeOption> =
        context.resources.getStringArray(R.array.theme_values).map { value ->
            val mode = ThemeMode.fromPreferenceValue(value)
            ThemeOption(
                labelRes = themeLabelRes(mode),
                value = value,
                mode = mode,
            )
        }

    /** 模式名只与 [ThemeMode] 绑定，语言切换时由 Compose 重新解析。 */
    private fun themeLabelRes(mode: ThemeMode): Int = when (mode) {
        ThemeMode.LIGHT -> R.string.title_light_theme
        ThemeMode.DARK -> R.string.title_dark_theme
        ThemeMode.SYSTEM -> R.string.title_default_theme
    }
}
