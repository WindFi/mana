package me.sunzheng.mana.ui.theme

import android.os.Build
import androidx.annotation.ColorRes
import androidx.annotation.StyleRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode

/**
 * Extensible `<ThemeKey>` identifier for Splash theming.
 *
 * Uses a value class rather than a closed light/dark enum so new themes can be
 * registered without changing orchestration code.
 */
@JvmInline
value class SplashThemeKey(val id: String) {
    companion object {
        val LIGHT = SplashThemeKey("light")
        val DARK = SplashThemeKey("dark")
    }
}

/**
 * Declarative binding for one Splash theme variant.
 *
 * - [overlayStyleRes]: `ThemeOverlay.Mana.Splash.<ThemeKey>` applied before `installSplashScreen()`.
 * - `fallback*`: semantic resource IDs / defaults used only when theme attrs are absent.
 * - [matchesSystemNightMode]: `false` for Day (`values/`), `true` for Night (`values-night/`),
 *   or `null` for non-DayNight custom themes (which require `activity-alias` / derived themes on API 31+).
 */
@Immutable
data class SplashThemeSpec(
    val key: SplashThemeKey,
    @StyleRes val overlayStyleRes: Int,
    @ColorRes val fallbackBackgroundRes: Int,
    @ColorRes val fallbackWordmarkRes: Int,
    @ColorRes val fallbackRuleRes: Int,
    val fallbackRuleAlpha: Float = 0.92f,
    val fallbackLightSystemBarIcons: Boolean = true,
    val matchesSystemNightMode: Boolean? = null,
)

/**
 * Registry mapping [SplashThemeKey] values to [SplashThemeSpec] entries.
 */
class SplashThemeRegistry(
    specs: List<SplashThemeSpec> = defaultSpecs(),
    private val defaultKey: SplashThemeKey = SplashThemeKey.LIGHT,
) {
    private val byKey: Map<SplashThemeKey, SplashThemeSpec> = specs.associateBy { it.key }

    fun resolve(key: SplashThemeKey): SplashThemeSpec =
        byKey[key] ?: requireNotNull(byKey[defaultKey] ?: byKey.values.firstOrNull()) {
            "SplashThemeRegistry must contain at least one SplashThemeSpec"
        }

    fun contains(key: SplashThemeKey): Boolean = key in byKey

    fun keys(): Set<SplashThemeKey> = byKey.keys

    companion object {
        val Default: SplashThemeRegistry = SplashThemeRegistry()

        fun defaultSpecs(): List<SplashThemeSpec> = listOf(
            SplashThemeSpec(
                key = SplashThemeKey.LIGHT,
                overlayStyleRes = R.style.ThemeOverlay_Mana_Splash_Light,
                fallbackBackgroundRes = R.color.mana_splash_background_light,
                fallbackWordmarkRes = R.color.mana_splash_wordmark_light,
                fallbackRuleRes = R.color.mana_splash_rule_light,
                fallbackRuleAlpha = 0.92f,
                fallbackLightSystemBarIcons = true,
                matchesSystemNightMode = false,
            ),
            SplashThemeSpec(
                key = SplashThemeKey.DARK,
                overlayStyleRes = R.style.ThemeOverlay_Mana_Splash_Dark,
                fallbackBackgroundRes = R.color.mana_splash_background_dark,
                fallbackWordmarkRes = R.color.mana_splash_wordmark_dark,
                fallbackRuleRes = R.color.mana_splash_rule_dark,
                fallbackRuleAlpha = 0.92f,
                fallbackLightSystemBarIcons = true,
                matchesSystemNightMode = true,
            ),
        )
    }
}

/** Active Splash `<ThemeKey>` propagated by [ManaTheme] for theme-aware fallback resolution. */
val LocalManaSplashThemeKey = staticCompositionLocalOf { SplashThemeKey.LIGHT }

/**
 * Resolves the active [SplashThemeKey].
 *
 * A registered [explicitThemeKey] wins; otherwise Day/Night is resolved via [resolveEffectiveDarkTheme].
 */
internal fun resolveActiveSplashThemeKey(
    themeMode: ThemeMode,
    isSystemInDarkTheme: Boolean,
    explicitThemeKey: SplashThemeKey? = null,
    registry: SplashThemeRegistry = SplashThemeRegistry.Default,
): SplashThemeKey {
    if (explicitThemeKey != null && registry.contains(explicitThemeKey)) {
        return explicitThemeKey
    }
    return if (resolveEffectiveDarkTheme(themeMode, isSystemInDarkTheme)) {
        SplashThemeKey.DARK
    } else {
        SplashThemeKey.LIGHT
    }
}

/**
 * Decides whether `MainActivity.onCreate()` should apply `ThemeOverlay.Mana.Splash.<ThemeKey>`
 * before `installSplashScreen()`.
 */
@StyleRes
internal fun resolveSplashOverlayToApply(
    spec: SplashThemeSpec,
    isConfigNight: Boolean,
    sdkInt: Int,
    manifestThemeAlreadyMatches: Boolean = false,
): Int? {
    if (manifestThemeAlreadyMatches) return null
    val expectedNight = spec.matchesSystemNightMode
    return when {
        // Day/Night themes: Android values/ vs values-night/ matches when equal;
        // apply overlay only on cross-mode (API 24-30 or API 31+ upgrade first launch).
        expectedNight != null -> if (expectedNight == isConfigNight) null else spec.overlayStyleRes
        // Non-DayNight custom themes on API < 31: core-splashscreen compat view reads activity.theme.
        sdkInt < Build.VERSION_CODES.S -> spec.overlayStyleRes
        // API 31+ without matching Manifest/activity-alias: do not diverge Compose from the OS starting window.
        else -> null
    }
}
