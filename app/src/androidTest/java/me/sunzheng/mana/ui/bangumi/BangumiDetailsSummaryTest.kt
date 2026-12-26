package me.sunzheng.mana.ui.bangumi

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented regression tests for MANA-89 Gap-6 G6-3C (TC-054 updated spec) on [SummarySection]:
 * - Blank summary renders nothing and no toggle node.
 * - Short summary (<= 4 lines at full width) hides toggle, fade, and 4dp/52dp spacing.
 * - Long summary (> 4 lines) uses full 336dp width on 360dp screens and renders a centered
 *   120x52dp hotspot 4dp below text bottom with Role.Button and localized contentDescription.
 * - Clicking near the hotspot edge toggles and switches a11y description.
 * - Mid-animation toggle reverses smoothly from the current height.
 * - Wide screen hides toggle with zero placeholder even when `expanded == true`.
 * - Vertical drag inside hotspot scrolls LazyColumn without triggering toggle.
 * - Reduced motion snaps height immediately with no spring transition.
 */
@RunWith(AndroidJUnit4::class)
class BangumiDetailsSummaryTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context
        get() = composeRule.activity

    private val longSummary = (1..10).joinToString(" ") { index ->
        "Line $index describes an unfolding mystery with rich details that wraps well past four full lines."
    }

    private val shortSummary = "A short two-word summary."

    @Test
    fun blankSummaryRendersNothingAndNoToggle() {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Column(modifier = Modifier.width(360.dp)) {
                    SummarySection(summary = "", expanded = false, onToggle = {})
                    SummarySection(summary = "   \n\t ", expanded = false, onToggle = {})
                    Text(text = "Episodes", modifier = Modifier.testTag("marker-episodes"))
                }
            }
        }

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).assertDoesNotExist()
        val markerTop = composeRule.onNodeWithTag("marker-episodes").getUnclippedBoundsInRoot().top
        assertEquals(0f, markerTop.value, 1f)
    }

    @Test
    fun shortSummaryHidesToggleAndAddsNoVerticalPlaceholder() {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Column(modifier = Modifier.width(360.dp)) {
                    SummarySection(
                        summary = shortSummary,
                        expanded = false,
                        onToggle = {},
                        reducedMotion = true,
                    )
                    Text(text = "Episodes", modifier = Modifier.testTag("marker-episodes"))
                }
            }
        }

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE, useUnmergedTree = true)
            .assertDoesNotExist()
        val textBottom = composeRule.onNodeWithText(shortSummary).getUnclippedBoundsInRoot().bottom
        val markerTop = composeRule.onNodeWithTag("marker-episodes").getUnclippedBoundsInRoot().top
        assertEquals(textBottom.value, markerTop.value, 1f)
    }

    @Test
    fun longSummaryUsesFullWidth336dpAnd120x52Hotspot4dpBelow() {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Box(modifier = Modifier.width(360.dp)) {
                    SummarySection(
                        summary = longSummary,
                        expanded = false,
                        onToggle = {},
                        reducedMotion = true,
                    )
                }
            }
        }

        val textBounds = composeRule.onNodeWithText(longSummary).getUnclippedBoundsInRoot()
        val toggleNode = composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE)
        val toggleBounds = toggleNode.getUnclippedBoundsInRoot()

        assertEquals(336f, (textBounds.right - textBounds.left).value, 2f)
        assertEquals(120f, (toggleBounds.right - toggleBounds.left).value, 1f)
        assertEquals(52f, (toggleBounds.bottom - toggleBounds.top).value, 1f)
        assertEquals(4f, (toggleBounds.top - textBounds.bottom).value, 1.5f)
        assertEquals(56f, (toggleBounds.bottom - textBounds.bottom).value, 1.5f)
        assertEquals(180f, ((toggleBounds.left + toggleBounds.right) / 2f).value, 1.5f)

        toggleNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(context.getString(R.string.compose_detail_summary_expand_a11y))
    }

    @Test
    fun clickingHotspotEdgeTogglesSummaryAndUpdatesA11yDescription() {
        var expanded by mutableStateOf(false)
        var toggleCount by mutableIntStateOf(0)

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Box(modifier = Modifier.width(360.dp)) {
                    SummarySection(
                        summary = longSummary,
                        expanded = expanded,
                        onToggle = {
                            toggleCount += 1
                            expanded = !expanded
                        },
                        reducedMotion = true,
                    )
                }
            }
        }

        val collapsedTextHeight = with(composeRule.onNodeWithText(longSummary).getUnclippedBoundsInRoot()) {
            (bottom - top).value
        }

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).performTouchInput {
            val edgeOffset = Offset(x = centerX + 50.dp.toPx(), y = centerY)
            click(edgeOffset)
        }
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        assertTrue(expanded)
        val expandedTextHeight = with(composeRule.onNodeWithText(longSummary).getUnclippedBoundsInRoot()) {
            (bottom - top).value
        }
        assertTrue(expandedTextHeight > collapsedTextHeight)

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE)
            .assertContentDescriptionEquals(context.getString(R.string.compose_detail_summary_collapse_a11y))
    }

    @Test
    fun midAnimationToggleReversesCleanlyWithoutReset() {
        var expanded by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                    Box(modifier = Modifier.width(360.dp)) {
                        SummarySection(
                            summary = longSummary,
                            expanded = expanded,
                            onToggle = { expanded = !expanded },
                            reducedMotion = false,
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()

            val collapsedToggleTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value

            composeRule.runOnIdle { expanded = true }
            composeRule.mainClock.advanceTimeBy(120L)
            val midToggleTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value
            assertTrue(midToggleTop > collapsedToggleTop)

            composeRule.runOnIdle { expanded = false }
            composeRule.mainClock.advanceTimeBy(600L)
            val settledToggleTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value
            assertEquals(collapsedToggleTop, settledToggleTop, 1.5f)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun wideScreenHidesToggleEvenWhenExpandedIsTrue() {
        // Fits in <= 4 lines at 720dp wide but overflows at 360dp
        val mediumSummary = (1..3).joinToString(" ") { index ->
            "Sentence $index fits easily inside two or three lines on a wide tablet screen layout."
        }
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Column(modifier = Modifier.width(720.dp)) {
                    SummarySection(
                        summary = mediumSummary,
                        expanded = true,
                        onToggle = {},
                        reducedMotion = true,
                    )
                    Text(text = "Episodes", modifier = Modifier.testTag("marker-episodes"))
                }
            }
        }

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE, useUnmergedTree = true)
            .assertDoesNotExist()
        val textBottom = composeRule.onNodeWithText(mediumSummary).getUnclippedBoundsInRoot().bottom
        val markerTop = composeRule.onNodeWithTag("marker-episodes").getUnclippedBoundsInRoot().top
        assertEquals(textBottom.value, markerTop.value, 1f)
    }

    @Test
    fun verticalDragInsideHotspotScrollsLazyColumnWithoutToggling() {
        var toggleCount by mutableIntStateOf(0)
        var capturedListState: androidx.compose.foundation.lazy.LazyListState? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                val listState = rememberLazyListState()
                capturedListState = listState
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .width(360.dp)
                        .height(400.dp)
                        .testTag("summary-host-list"),
                ) {
                    item {
                        SummarySection(
                            summary = longSummary,
                            expanded = false,
                            onToggle = { toggleCount += 1 },
                            reducedMotion = true,
                        )
                    }
                    items(20) { idx ->
                        Text(
                            text = "Row $idx",
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).performTouchInput {
            swipeUp()
        }
        composeRule.waitForIdle()

        assertEquals(0, toggleCount)
        composeRule.runOnIdle {
            val state = checkNotNull(capturedListState)
            assertTrue(state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > 0)
        }
    }

    @Test
    fun reducedMotionSnapsHeightImmediately() {
        var expanded by mutableStateOf(false)
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                    Box(modifier = Modifier.width(360.dp)) {
                        SummarySection(
                            summary = longSummary,
                            expanded = expanded,
                            onToggle = { expanded = !expanded },
                            reducedMotion = true,
                        )
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()

            val collapsedToggleTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value

            composeRule.runOnIdle { expanded = true }
            composeRule.mainClock.advanceTimeBy(16L)
            val expandedToggleTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value
            assertTrue(expandedToggleTop > collapsedToggleTop)

            composeRule.runOnIdle { expanded = false }
            composeRule.mainClock.advanceTimeBy(16L)
            val snappedBackTop =
                composeRule.onNodeWithTag(BangumiDetailsTestTags.SUMMARY_TOGGLE).getUnclippedBoundsInRoot().top.value
            assertEquals(collapsedToggleTop, snappedBackTop, 1f)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
