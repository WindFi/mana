package me.sunzheng.mana.ui.motion

import androidx.compose.ui.graphics.Color
import me.sunzheng.mana.shouldKeepSystemSplash
import me.sunzheng.mana.shouldShowSplashMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
