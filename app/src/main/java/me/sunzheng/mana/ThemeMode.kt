package me.sunzheng.mana

import androidx.appcompat.app.AppCompatDelegate

enum class ThemeMode {
    LIGHT,
    DARK,
    SYSTEM,
    ;

    companion object {
        /** `theme_values` 中浅色模式的持久化值。 */
        const val VALUE_LIGHT = "0"

        /** `theme_values` 中深色模式的持久化值。 */
        const val VALUE_DARK = "1"

        /** `values-v29/strings.xml` 中「跟随系统」的持久化值；API < 29 不存在该选项。 */
        const val VALUE_SYSTEM = "2"

        /**
         * 把偏好里持久化的字符串还原为 [ThemeMode]。
         *
         * 未知值按浅色处理，避免历史脏数据把界面带进意外的深色 / 跟随系统状态。
         * `2`（跟随系统）在 API < 29 上的回退由 [me.sunzheng.mana.ui.theme.ThemeModeController]
         * 负责，本函数只做无状态映射。
         */
        @JvmStatic
        fun fromPreferenceValue(value: String?): ThemeMode = when (value) {
            VALUE_DARK -> DARK
            VALUE_SYSTEM -> SYSTEM
            else -> LIGHT
        }
    }

    /** 写回偏好时使用的字符串值，与 `theme_values` 资源一致。 */
    val preferenceValue: String
        get() = when (this) {
            LIGHT -> VALUE_LIGHT
            DARK -> VALUE_DARK
            SYSTEM -> VALUE_SYSTEM
        }
}

/**
 * 仅在进程启动时调用一次，供尚未迁移的 View / AppCompat 宿主对齐夜间模式。
 *
 * **运行期禁止调用**：它会触发 Activity 重建，正是 Issue 中「切换深浅模式割裂」的根因。
 * 运行期主题切换必须走 `ThemeModeController` + `ManaTheme` 的同帧插值。
 */
fun setAppCompatDelegateTheme(themeMode: ThemeMode) {
    AppCompatDelegate.setDefaultNightMode(
        when (themeMode) {
            ThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            ThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            ThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        },
    )
}
