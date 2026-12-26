package me.sunzheng.mana.ui.motion

import android.os.Build
import androidx.compose.ui.graphics.Color
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.shouldKeepSystemSplash
import me.sunzheng.mana.shouldShowSplashMotion
import me.sunzheng.mana.ui.theme.SplashThemeKey
import me.sunzheng.mana.ui.theme.SplashThemeRegistry
import me.sunzheng.mana.ui.theme.SplashThemeSpec
import me.sunzheng.mana.ui.theme.resolveActiveSplashThemeKey
import me.sunzheng.mana.ui.theme.resolveEffectiveDarkTheme
import me.sunzheng.mana.ui.theme.resolveSplashOverlayToApply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashLaunchPolicyTest {

    @Test
    fun shouldShowSplashMotion_onlyTrueForCleanColdLauncherStart() {
        assertTrue(
            shouldShowSplashMotion(
                hasSavedInstanceState = false,
                hasStartRouteExtra = false,
                hasLoggedInExtra = false,
                allowedTargetRoute = null,
            ),
        )
    }

    @Test
    fun shouldShowSplashMotion_skipsOnSavedStateExtrasAndDeepLink() {
        assertFalse(
            shouldShowSplashMotion(
                hasSavedInstanceState = true,
                hasStartRouteExtra = false,
                hasLoggedInExtra = false,
                allowedTargetRoute = null,
            ),
        )
        assertFalse(
            shouldShowSplashMotion(
                hasSavedInstanceState = false,
                hasStartRouteExtra = true,
                hasLoggedInExtra = false,
                allowedTargetRoute = null,
            ),
        )
        assertFalse(
            shouldShowSplashMotion(
                hasSavedInstanceState = false,
                hasStartRouteExtra = false,
                hasLoggedInExtra = true,
                allowedTargetRoute = null,
            ),
        )
        assertFalse(
            shouldShowSplashMotion(
                hasSavedInstanceState = false,
                hasStartRouteExtra = false,
                hasLoggedInExtra = false,
                allowedTargetRoute = "detail/123e4567-e89b-12d3-a456-426614174000",
            ),
        )
    }

    @Test
    fun shouldKeepSystemSplash_optionDWaitsOnlyForComposeFirstFrame() {
        assertTrue(
            shouldKeepSystemSplash(
                showSplashMotion = true,
                splashComposeReady = false,
                startRouteReady = false,
            ),
        )
        assertTrue(
            shouldKeepSystemSplash(
                showSplashMotion = true,
                splashComposeReady = false,
                startRouteReady = true,
            ),
        )
        assertFalse(
            shouldKeepSystemSplash(
                showSplashMotion = true,
                splashComposeReady = true,
                startRouteReady = false,
            ),
        )
        assertFalse(
            shouldKeepSystemSplash(
                showSplashMotion = true,
                splashComposeReady = true,
                startRouteReady = true,
            ),
        )
    }

    @Test
    fun shouldKeepSystemSplash_nonSplashDeepLinkWaitsForStartRoute() {
        assertTrue(
            shouldKeepSystemSplash(
                showSplashMotion = false,
                splashComposeReady = true,
                startRouteReady = false,
            ),
        )
        assertTrue(
            shouldKeepSystemSplash(
                showSplashMotion = false,
                splashComposeReady = false,
                startRouteReady = false,
            ),
        )
        assertFalse(
            shouldKeepSystemSplash(
                showSplashMotion = false,
                splashComposeReady = false,
                startRouteReady = true,
            ),
        )
    }

    @Test
    fun resolveSplashThemeTokensOrDefaults_usesOverridesAndClampsRuleAlpha() {
        val defaultBg = 0xFFF12B22.toInt()
        val defaultWordmark = 0xFFFFFFFF.toInt()
        val defaultRule = 0xFFFFFFFF.toInt()

        val defaults = resolveSplashThemeTokensOrDefaults(
            resolvedBackground = null,
            resolvedWordmark = null,
            resolvedRule = null,
            resolvedRuleAlpha = null,
            resolvedLightSystemBarIcons = null,
            fallbackBackground = defaultBg,
            fallbackWordmark = defaultWordmark,
            fallbackRule = defaultRule,
        )
        assertEquals(Color(defaultBg), defaults.background)
        assertEquals(Color(defaultWordmark), defaults.wordmark)
        assertEquals(Color(defaultRule), defaults.rule)
        assertEquals(DEFAULT_SPLASH_RULE_ALPHA, defaults.ruleAlpha, 0.0001f)
        assertTrue(defaults.lightSystemBarIcons)

        val customBg = 0xFFF5F5F5.toInt()
        val customWordmark = 0xFF111111.toInt()
        val customRule = 0xFFE62117.toInt()
        val overridden = resolveSplashThemeTokensOrDefaults(
            resolvedBackground = customBg,
            resolvedWordmark = customWordmark,
            resolvedRule = customRule,
            resolvedRuleAlpha = 1.5f,
            resolvedLightSystemBarIcons = false,
            fallbackBackground = defaultBg,
            fallbackWordmark = defaultWordmark,
            fallbackRule = defaultRule,
        )
        assertEquals(Color(customBg), overridden.background)
        assertEquals(Color(customWordmark), overridden.wordmark)
        assertEquals(Color(customRule), overridden.rule)
        assertEquals(1f, overridden.ruleAlpha, 0.0001f)
        assertFalse(overridden.lightSystemBarIcons)

        val negativeAlpha = resolveSplashThemeTokensOrDefaults(
            resolvedBackground = null,
            resolvedWordmark = null,
            resolvedRule = null,
            resolvedRuleAlpha = -0.3f,
            resolvedLightSystemBarIcons = null,
            fallbackBackground = defaultBg,
            fallbackWordmark = defaultWordmark,
            fallbackRule = defaultRule,
        )
        assertEquals(0f, negativeAlpha.ruleAlpha, 0.0001f)
    }

    @Test
    fun motionSpec_matchesLockedSpringsCurvesAndReducedMotionHelper() {
        assertEquals(0.62f, ManaMotionSpec.spatialWordmark<Float>().dampingRatio, 0.0001f)
        assertEquals(700f, ManaMotionSpec.spatialWordmark<Float>().stiffness, 0.0001f)
        assertEquals(1.0f, ManaMotionSpec.spatialNoOvershoot<Float>().dampingRatio, 0.0001f)
        assertEquals(380f, ManaMotionSpec.spatialNoOvershoot<Float>().stiffness, 0.0001f)

        assertEquals(0f, ManaMotionSpec.StandardEasing.transform(0f), 0.0001f)
        assertEquals(1f, ManaMotionSpec.StandardEasing.transform(1f), 0.0001f)
        assertEquals(0f, ManaMotionSpec.StandardAccelerate.transform(0f), 0.0001f)
        assertEquals(1f, ManaMotionSpec.StandardAccelerate.transform(1f), 0.0001f)

        assertFalse(resolveReducedMotion(animatorDurationScale = 1f, transitionAnimationScale = 1f))
        assertTrue(resolveReducedMotion(animatorDurationScale = 0f, transitionAnimationScale = 1f))
        assertTrue(resolveReducedMotion(animatorDurationScale = 1f, transitionAnimationScale = 0f))
        assertTrue(resolveReducedMotion(animatorDurationScale = 0f, transitionAnimationScale = 0f))
    }

    @Test
    fun resolveEffectiveDarkTheme_matchesAllSixCombinations() {
        assertFalse(resolveEffectiveDarkTheme(ThemeMode.LIGHT, isSystemInDarkTheme = false))
        assertFalse(resolveEffectiveDarkTheme(ThemeMode.LIGHT, isSystemInDarkTheme = true))
        assertTrue(resolveEffectiveDarkTheme(ThemeMode.DARK, isSystemInDarkTheme = false))
        assertTrue(resolveEffectiveDarkTheme(ThemeMode.DARK, isSystemInDarkTheme = true))
        assertFalse(resolveEffectiveDarkTheme(ThemeMode.SYSTEM, isSystemInDarkTheme = false))
        assertTrue(resolveEffectiveDarkTheme(ThemeMode.SYSTEM, isSystemInDarkTheme = true))
    }

    @Test
    fun splashThemeRegistry_supportsCustomThirdThemeAndFallback() {
        val warmSandKey = SplashThemeKey("warm_sand")
        val warmSandSpec = SplashThemeSpec(
            key = warmSandKey,
            overlayStyleRes = 1001,
            fallbackBackgroundRes = 1002,
            fallbackWordmarkRes = 1003,
            fallbackRuleRes = 1004,
            fallbackRuleAlpha = 0.85f,
            fallbackLightSystemBarIcons = false,
            matchesSystemNightMode = null,
        )
        val registry = SplashThemeRegistry(
            specs = SplashThemeRegistry.defaultSpecs() + warmSandSpec,
        )

        assertTrue(registry.contains(SplashThemeKey.LIGHT))
        assertTrue(registry.contains(SplashThemeKey.DARK))
        assertTrue(registry.contains(warmSandKey))
        assertEquals(warmSandSpec, registry.resolve(warmSandKey))
        assertEquals(SplashThemeKey.LIGHT, registry.resolve(SplashThemeKey("unknown")).key)
        assertEquals(
            warmSandKey,
            resolveActiveSplashThemeKey(
                themeMode = ThemeMode.DARK,
                isSystemInDarkTheme = true,
                explicitThemeKey = warmSandKey,
                registry = registry,
            ),
        )
        assertEquals(
            SplashThemeKey.DARK,
            resolveActiveSplashThemeKey(
                themeMode = ThemeMode.DARK,
                isSystemInDarkTheme = false,
                explicitThemeKey = SplashThemeKey("unregistered"),
                registry = registry,
            ),
        )
    }

    @Test
    fun resolveActiveSplashThemeKey_mapsAllSixDayNightCombinations() {
        assertEquals(SplashThemeKey.LIGHT, resolveActiveSplashThemeKey(ThemeMode.LIGHT, false))
        assertEquals(SplashThemeKey.LIGHT, resolveActiveSplashThemeKey(ThemeMode.LIGHT, true))
        assertEquals(SplashThemeKey.DARK, resolveActiveSplashThemeKey(ThemeMode.DARK, false))
        assertEquals(SplashThemeKey.DARK, resolveActiveSplashThemeKey(ThemeMode.DARK, true))
        assertEquals(SplashThemeKey.LIGHT, resolveActiveSplashThemeKey(ThemeMode.SYSTEM, false))
        assertEquals(SplashThemeKey.DARK, resolveActiveSplashThemeKey(ThemeMode.SYSTEM, true))
    }

    @Test
    fun resolveSplashOverlayToApply_enforcesDayNightAndApi31Guardrail() {
        val lightSpec = SplashThemeRegistry.Default.resolve(SplashThemeKey.LIGHT)
        val darkSpec = SplashThemeRegistry.Default.resolve(SplashThemeKey.DARK)
        val customSpec = SplashThemeSpec(
            key = SplashThemeKey("warm_sand"),
            overlayStyleRes = 2001,
            fallbackBackgroundRes = 2002,
            fallbackWordmarkRes = 2003,
            fallbackRuleRes = 2004,
            fallbackLightSystemBarIcons = false,
            matchesSystemNightMode = null,
        )

        // DayNight matches -> no overlay needed
        assertNull(resolveSplashOverlayToApply(lightSpec, isConfigNight = false, sdkInt = Build.VERSION_CODES.S))
        assertNull(resolveSplashOverlayToApply(darkSpec, isConfigNight = true, sdkInt = Build.VERSION_CODES.S))
        // Cross-mode -> apply overlay
        assertEquals(
            R.style.ThemeOverlay_Mana_Splash_Dark,
            resolveSplashOverlayToApply(darkSpec, isConfigNight = false, sdkInt = Build.VERSION_CODES.R),
        )
        assertEquals(
            R.style.ThemeOverlay_Mana_Splash_Light,
            resolveSplashOverlayToApply(lightSpec, isConfigNight = true, sdkInt = Build.VERSION_CODES.R),
        )
        assertEquals(
            R.style.ThemeOverlay_Mana_Splash_Dark,
            resolveSplashOverlayToApply(darkSpec, isConfigNight = false, sdkInt = Build.VERSION_CODES.S),
        )
        // Already matched by Manifest/activity-alias -> skip overlay
        assertNull(
            resolveSplashOverlayToApply(
                spec = customSpec,
                isConfigNight = false,
                sdkInt = Build.VERSION_CODES.R,
                manifestThemeAlreadyMatches = true,
            ),
        )
        // Non-DayNight custom theme: API < 31 uses overlay; API 31+ without alias returns null
        assertEquals(
            2001,
            resolveSplashOverlayToApply(customSpec, isConfigNight = false, sdkInt = Build.VERSION_CODES.R),
        )
        assertNull(
            resolveSplashOverlayToApply(customSpec, isConfigNight = false, sdkInt = Build.VERSION_CODES.S),
        )
        assertNull(
            resolveSplashOverlayToApply(customSpec, isConfigNight = true, sdkInt = Build.VERSION_CODES.TIRAMISU),
        )
    }

    @Test
    fun resolveSplashThemeTokensOrDefaults_honorsCustomFallbackAlphaAndBarIcons() {
        val tokens = resolveSplashThemeTokensOrDefaults(
            resolvedBackground = null,
            resolvedWordmark = null,
            resolvedRule = null,
            resolvedRuleAlpha = null,
            resolvedLightSystemBarIcons = null,
            fallbackBackground = 0xFF141218.toInt(),
            fallbackWordmark = 0xFFE6E0E9.toInt(),
            fallbackRule = 0xFFFFB4A8.toInt(),
            fallbackRuleAlpha = 0.78f,
            fallbackLightSystemBarIcons = false,
        )
        assertEquals(Color(0xFF141218), tokens.background)
        assertEquals(Color(0xFFE6E0E9), tokens.wordmark)
        assertEquals(Color(0xFFFFB4A8), tokens.rule)
        assertEquals(0.78f, tokens.ruleAlpha, 0.0001f)
        assertFalse(tokens.lightSystemBarIcons)
    }
}
