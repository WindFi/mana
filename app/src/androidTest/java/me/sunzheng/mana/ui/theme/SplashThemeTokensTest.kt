package me.sunzheng.mana.ui.theme

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.motion.SplashThemeTokens
import me.sunzheng.mana.ui.motion.rememberSplashThemeTokens
import me.sunzheng.mana.ui.motion.resolveSplashThemeTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented verification for OQ-D1 multi-theme Splash XML styles and 3-tier token resolution.
 */
@RunWith(AndroidJUnit4::class)
class SplashThemeTokensTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val lightExpected = SplashThemeTokens(
        background = Color(0xFFF12B22),
        wordmark = Color(0xFFFFFFFF),
        rule = Color(0xFFFFFFFF),
        ruleAlpha = 0.92f,
        lightSystemBarIcons = true,
    )

    private val darkExpected = SplashThemeTokens(
        background = Color(0xFF141218),
        wordmark = Color(0xFFE6E0E9),
        rule = Color(0xFFFFB4A8),
        ruleAlpha = 0.92f,
        lightSystemBarIcons = true,
    )

    @Test
    fun derivedLightAndDarkThemesResolveAllFiveTokens() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext

        val lightTheme = baseContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic_Light, true)
        }
        assertEquals(lightExpected, resolveSplashThemeTokens(lightTheme, baseContext.resources))

        val darkTheme = baseContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic_Dark, true)
        }
        assertEquals(darkExpected, resolveSplashThemeTokens(darkTheme, baseContext.resources))
    }

    @Test
    fun themeOverlaysForceOverrideDerivedThemes() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext

        val lightThenDarkOverlay = baseContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic_Light, true)
            applyStyle(R.style.ThemeOverlay_Mana_Splash_Dark, true)
        }
        assertEquals(
            darkExpected,
            resolveSplashThemeTokens(lightThenDarkOverlay, baseContext.resources),
        )

        val darkThenLightOverlay = baseContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic_Dark, true)
            applyStyle(R.style.ThemeOverlay_Mana_Splash_Light, true)
        }
        assertEquals(
            lightExpected,
            resolveSplashThemeTokens(darkThenLightOverlay, baseContext.resources),
        )
    }

    @Test
    fun baseKineticThemeFollowsDayAndNightQualifiers() {
        val baseContext = InstrumentationRegistry.getInstrumentation().targetContext

        val dayConfig = Configuration(baseContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_NO
        }
        val dayContext = baseContext.createConfigurationContext(dayConfig)
        val dayTheme = dayContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic, true)
        }
        assertEquals(lightExpected, resolveSplashThemeTokens(dayTheme, dayContext.resources))

        val nightConfig = Configuration(baseContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                Configuration.UI_MODE_NIGHT_YES
        }
        val nightContext = baseContext.createConfigurationContext(nightConfig)
        val nightTheme = nightContext.resources.newTheme().apply {
            applyStyle(R.style.Theme_Mana_Splash_Kinetic, true)
        }
        assertEquals(darkExpected, resolveSplashThemeTokens(nightTheme, nightContext.resources))
    }

    @Test
    fun rememberSplashThemeTokensFollowsThreeTierPriority() {
        val explicit = SplashThemeTokens(
            background = Color(0xFF102030),
            wordmark = Color(0xFFEFEFEF),
            rule = Color(0xFF33AA55),
            ruleAlpha = 0.75f,
            lightSystemBarIcons = false,
        )
        var tier1Result: SplashThemeTokens? = null
        var tier2Result: SplashThemeTokens? = null
        var tier3LightResult: SplashThemeTokens? = null
        var tier3DarkResult: SplashThemeTokens? = null
        var activeKeyInDark: SplashThemeKey? = null

        composeRule.setContent {
            val baseContext = LocalContext.current
            val darkSplashContext = ContextThemeWrapper(baseContext, R.style.Theme_Mana_Splash_Kinetic_Dark)
            val postSplashContext = ContextThemeWrapper(baseContext, R.style.AppTheme_MainActivity)

            // Tier 1: explicit tokens override theme attr and LocalManaSplashThemeKey.
            CompositionLocalProvider(LocalContext provides darkSplashContext) {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, applySystemBars = false) {
                    tier1Result = rememberSplashThemeTokens(tokens = explicit)
                    tier2Result = rememberSplashThemeTokens(tokens = null)
                }
            }

            // Tier 3: without manaSplash* attrs, LocalManaSplashThemeKey drives fallback spec.
            CompositionLocalProvider(LocalContext provides postSplashContext) {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, applySystemBars = false) {
                    tier3LightResult = rememberSplashThemeTokens(tokens = null)
                }
                ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false, applySystemBars = false) {
                    activeKeyInDark = LocalManaSplashThemeKey.current
                    tier3DarkResult = rememberSplashThemeTokens(tokens = null)
                }
            }
        }

        composeRule.runOnIdle {
            assertEquals(explicit, tier1Result)
            assertEquals(darkExpected, tier2Result)
            assertEquals(lightExpected, tier3LightResult)
            assertEquals(SplashThemeKey.DARK, activeKeyInDark)
            assertEquals(darkExpected, tier3DarkResult)
            assertTrue(SplashThemeRegistry.Default.contains(SplashThemeKey.DARK))
        }
    }
}
