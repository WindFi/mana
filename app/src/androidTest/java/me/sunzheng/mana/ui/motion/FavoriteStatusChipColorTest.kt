package me.sunzheng.mana.ui.motion

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.theme.LocalManaFavoriteStatusColors
import me.sunzheng.mana.ui.theme.ManaDarkFavoriteStatusColors
import me.sunzheng.mana.ui.theme.ManaFavoriteStatusColors
import me.sunzheng.mana.ui.theme.ManaLightFavoriteStatusColors
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sqrt

/**
 * Instrumented verification for OQ-D2 (F-2) 6-state favorite chip colors,
 * OQ-D2b (D2b-1) dropdown menu color parity, and 2a-A non-dimming updating state.
 */
@RunWith(AndroidJUnit4::class)
class FavoriteStatusChipColorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val chipTag = "favorite-chip-color-test"

    @Test
    fun manaThemeProvidesExactFavoriteStatusTokens() {
        var lightProvided: ManaFavoriteStatusColors? = null
        var darkProvided: ManaFavoriteStatusColors? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, applySystemBars = false) {
                lightProvided = LocalManaFavoriteStatusColors.current
            }
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false, applySystemBars = false) {
                darkProvided = LocalManaFavoriteStatusColors.current
            }
        }

        composeRule.runOnIdle {
            assertEquals(ManaLightFavoriteStatusColors, lightProvided)
            assertEquals(ManaDarkFavoriteStatusColors, darkProvided)
        }
    }

    @Test
    fun chipRendersDistinctSemanticColorsInLightTheme() {
        assertSixStateColors(
            mode = ThemeMode.LIGHT,
            palette = ManaLightFavoriteStatusColors,
            bgColor = Color(0xFFFEF7FF),
        )
    }

    @Test
    fun chipRendersDistinctSemanticColorsInDarkTheme() {
        assertSixStateColors(
            mode = ThemeMode.DARK,
            palette = ManaDarkFavoriteStatusColors,
            bgColor = Color(0xFF141218),
        )
    }

    private fun assertSixStateColors(
        mode: ThemeMode,
        palette: ManaFavoriteStatusColors,
        bgColor: Color,
    ) {
        val labels = composeRule.activity.resources.getStringArray(R.array.favorite_status_values)
        var status by mutableIntStateOf(0)
        composeRule.setContent {
            ManaTheme(themeMode = mode, dynamicColor = false, applySystemBars = false) {
                Box(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                ) {
                    FavoriteStatusChipWithLoading(
                        status = status,
                        isUpdating = false,
                        onSelect = {},
                        testTag = chipTag,
                        reducedMotion = true,
                    )
                }
            }
        }

        val sampledColors = (0..5).map { index ->
            composeRule.runOnIdle { status = index }
            composeRule.waitForIdle()
            val expected = resolveFavoriteStatusLabelColor(index, palette)
            val dominant = dominantForegroundColor(
                image = composeRule.onNodeWithText(labels[index], useUnmergedTree = true)
                    .captureToImage(),
                background = bgColor,
            )
            assertColorClose(
                message = "$mode status $index expected $expected but rendered $dominant",
                expected = expected,
                actual = dominant,
                tolerance = 0.20f,
            )
            dominant
        }
        assertTrue(colorDistance(sampledColors[1], sampledColors[2]) > 0.25f)
        assertTrue(colorDistance(sampledColors[2], sampledColors[3]) > 0.25f)
        assertTrue(colorDistance(sampledColors[3], sampledColors[5]) > 0.25f)
    }

    @Test
    fun updatingStateKeepsPreviousLabelAndDoesNotDimColor() {
        var status by mutableIntStateOf(3) // WATCHING (indigo)
        var isUpdating by mutableStateOf(false)
        val labels = composeRule.activity.resources.getStringArray(R.array.favorite_status_values)

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, applySystemBars = false) {
                    Box(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.background)
                            .padding(16.dp),
                    ) {
                        FavoriteStatusChipWithLoading(
                            status = status,
                            isUpdating = isUpdating,
                            onSelect = {},
                            testTag = chipTag,
                            reducedMotion = true,
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()

            val idleTextColor = dominantForegroundColor(
                image = composeRule.onNodeWithText(labels[3], useUnmergedTree = true)
                    .captureToImage(),
                background = Color(0xFFFEF7FF),
            )
            assertColorClose(
                message = "Idle watching label must match token",
                expected = ManaLightFavoriteStatusColors.watching,
                actual = idleTextColor,
                tolerance = 0.20f,
            )

            composeRule.runOnIdle { isUpdating = true }
            composeRule.mainClock.advanceTimeBy(160L)
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithTag(FavoriteChipProgressTestTag).assertIsDisplayed()
            composeRule.onNodeWithTag(chipTag).assertTextEquals(labels[3])

            val updatingTextColor = dominantForegroundColor(
                image = composeRule.onNodeWithText(labels[3], useUnmergedTree = true)
                    .captureToImage(),
                background = Color(0xFFFEF7FF),
            )
            assertColorClose(
                message = "Updating label color must not dim (disabledLabelColor == labelColor)",
                expected = idleTextColor,
                actual = updatingTextColor,
                tolerance = 0.08f,
            )

            // Confirming update switches label and color synchronously under reduced motion.
            composeRule.runOnIdle {
                status = 2 // WATCHED (green)
                isUpdating = false
            }
            composeRule.mainClock.advanceTimeBy(32L)
            composeRule.onNodeWithTag(chipTag).assertTextEquals(labels[2])
            val confirmedTextColor = dominantForegroundColor(
                image = composeRule.onNodeWithText(labels[2], useUnmergedTree = true)
                    .captureToImage(),
                background = Color(0xFFFEF7FF),
            )
            assertColorClose(
                message = "Confirmed watched label must switch to green token",
                expected = ManaLightFavoriteStatusColors.watched,
                actual = confirmedTextColor,
                tolerance = 0.20f,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun dropdownMenuItemsUseSameSemanticColorsAsChip() {
        val labels = composeRule.activity.resources.getStringArray(R.array.favorite_status_values)

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false, applySystemBars = false) {
                Box(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                ) {
                    FavoriteStatusChipWithLoading(
                        status = 0,
                        isUpdating = false,
                        onSelect = {},
                        testTag = chipTag,
                        reducedMotion = true,
                    )
                }
            }
        }

        composeRule.onNodeWithTag(chipTag).performClick()
        composeRule.waitForIdle()

        val menuBg = Color(0xFFF3EDF7)
        labels.forEachIndexed { index, label ->
            val node = composeRule.onNode(
                matcher = hasText(label) and hasAnyAncestor(isPopup()),
                useUnmergedTree = true,
            )
            node.assertIsDisplayed()
            val dominant = dominantForegroundColor(node.captureToImage(), menuBg)
            val expected = resolveFavoriteStatusLabelColor(index, ManaLightFavoriteStatusColors)
            assertColorClose(
                message = "Dropdown item $index ($label) expected $expected but rendered $dominant",
                expected = expected,
                actual = dominant,
                tolerance = 0.22f,
            )
        }
    }

    private fun dominantForegroundColor(image: ImageBitmap, background: Color): Color {
        val pixels = image.toPixelMap()
        var bestColor = background
        var bestDistance = -1f
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                val pixel = pixels[x, y]
                val dist = colorDistance(pixel, background)
                if (dist > bestDistance) {
                    bestDistance = dist
                    bestColor = pixel
                }
            }
        }
        return bestColor
    }

    private fun colorDistance(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun assertColorClose(
        message: String,
        expected: Color,
        actual: Color,
        tolerance: Float,
    ) {
        val dist = colorDistance(expected, actual)
        assertTrue("$message (distance=$dist > $tolerance)", dist <= tolerance)
    }
}
