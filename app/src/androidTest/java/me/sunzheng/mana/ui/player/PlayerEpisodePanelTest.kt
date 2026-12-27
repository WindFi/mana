package me.sunzheng.mana.ui.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.motion.PlayerDoubleTapFeedback
import me.sunzheng.mana.ui.motion.PlayerDoubleTapFeedbackOverlay
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented regression tests for Req-7 / TC-117 on [PlayerEpisodePanel]:
 * - Initial frame positions directly at the active episode with no frame-0 jump.
 * - Clicking top, middle, or bottom unselected rows keeps scroll position and row bounds fixed
 *   throughout the entire panel exit animation (0px jump).
 * - Exit animation blocks repeat selection clicks.
 * - Reopening the panel creates a fresh list state positioned at the newly selected episode.
 * - External currentIndex updates while open do not drag the user's scroll position away.
 * - Deferred initial load positions once only when the user has not scrolled.
 */
@RunWith(AndroidJUnit4::class)
class PlayerEpisodePanelTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun buildEpisodes(count: Int): List<PlayerEpisode> = (0 until count).map { index ->
        PlayerEpisode(
            index = index,
            mediaId = "ep-$index",
            title = "Episode $index",
            subtitle = "JP $index",
            thumbnailUrl = null,
            displayNumber = count - index,
            episodeNo = count - index,
        )
    }

    @Test
    fun initialFramePositionsAtCurrentEpisodeWithoutJump() {
        val episodes = buildEpisodes(12)
        val listState = LazyListState(
            firstVisibleItemIndex = resolveEpisodePanelInitialScrollIndex(
                currentIndex = 6,
                episodeCount = episodes.size,
            ),
        )
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxWidth().height(600.dp)) {
                    PlayerEpisodePanel(
                        episodes = episodes,
                        currentIndex = 6,
                        onSelect = {},
                        isPanelOpen = true,
                        listState = listState,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(6, listState.firstVisibleItemIndex)
        assertEquals(0, listState.firstVisibleItemScrollOffset)
    }

    @Test
    fun clickingTopRowKeepsScrollZeroShiftDuringExit() {
        assertClickingRowKeepsScrollZeroShiftDuringExit(targetIndex = 2)
    }

    @Test
    fun clickingMiddleRowKeepsScrollZeroShiftDuringExit() {
        assertClickingRowKeepsScrollZeroShiftDuringExit(targetIndex = 3)
    }

    @Test
    fun clickingBottomRowKeepsScrollZeroShiftDuringExit() {
        assertClickingRowKeepsScrollZeroShiftDuringExit(targetIndex = 4)
    }

    private fun assertClickingRowKeepsScrollZeroShiftDuringExit(targetIndex: Int) {
        val episodes = buildEpisodes(14)
        var isOpen by mutableStateOf(true)
        var currentIndex by mutableIntStateOf(0)
        val listState = LazyListState(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 40)
        val selected = mutableListOf<Int>()

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                    Box(modifier = Modifier.fillMaxWidth().height(600.dp), contentAlignment = Alignment.CenterEnd) {
                        PlayerPanelAnimation(visible = isOpen) {
                            PlayerEpisodePanel(
                                episodes = episodes,
                                currentIndex = currentIndex,
                                onSelect = { index ->
                                    selected += index
                                    currentIndex = index
                                    isOpen = false
                                },
                                isPanelOpen = isOpen,
                                listState = listState,
                            )
                        }
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()

            val expectedIndex = listState.firstVisibleItemIndex
            val expectedOffset = listState.firstVisibleItemScrollOffset
            val targetTag = PlayerTestTags.episodeRow("ep-$targetIndex")
            val topBefore = composeRule.onNodeWithTag(targetTag).getUnclippedBoundsInRoot().top

            composeRule.onNodeWithTag(targetTag).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            repeat(12) {
                composeRule.mainClock.advanceTimeBy(16L)
                assertEquals(
                    "firstVisibleItemIndex jumped for target=$targetIndex",
                    expectedIndex,
                    listState.firstVisibleItemIndex,
                )
                assertEquals(
                    "firstVisibleItemScrollOffset jumped for target=$targetIndex",
                    expectedOffset,
                    listState.firstVisibleItemScrollOffset,
                )
                val topNow = composeRule.onNodeWithTag(targetTag).getUnclippedBoundsInRoot().top
                assertEquals(
                    "row top shifted during exit for target=$targetIndex",
                    topBefore.value,
                    topNow.value,
                    0.5f,
                )
            }

            assertEquals(listOf(targetIndex), selected)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun secondClickDuringExitAnimationIsBlocked() {
        val episodes = buildEpisodes(12)
        var isOpen by mutableStateOf(true)
        var currentIndex by mutableIntStateOf(0)
        val listState = LazyListState(firstVisibleItemIndex = 1)
        val selected = mutableListOf<Int>()

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                    Box(modifier = Modifier.fillMaxWidth().height(600.dp), contentAlignment = Alignment.CenterEnd) {
                        PlayerPanelAnimation(visible = isOpen) {
                            PlayerEpisodePanel(
                                episodes = episodes,
                                currentIndex = currentIndex,
                                onSelect = { index ->
                                    selected += index
                                    currentIndex = index
                                    isOpen = false
                                },
                                isPanelOpen = isOpen,
                                listState = listState,
                            )
                        }
                    }
                }
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PlayerTestTags.episodeRow("ep-2")).performClick()
            composeRule.mainClock.advanceTimeBy(48L)

            composeRule.onNodeWithTag(PlayerTestTags.episodeRow("ep-3")).performClick()
            composeRule.mainClock.advanceTimeBy(48L)

            assertEquals(listOf(2), selected)
            assertEquals(2, currentIndex)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun reopeningPanelPositionsAtNewlySelectedEpisode() {
        val episodes = buildEpisodes(14)
        var isOpen by mutableStateOf(true)
        var currentIndex by mutableIntStateOf(1)
        var latestListState: LazyListState? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxWidth().height(600.dp), contentAlignment = Alignment.CenterEnd) {
                    PlayerPanelAnimation(visible = isOpen) {
                        val state = remember {
                            LazyListState(
                                firstVisibleItemIndex = resolveEpisodePanelInitialScrollIndex(
                                    currentIndex = currentIndex,
                                    episodeCount = episodes.size,
                                ),
                            )
                        }
                        latestListState = state
                        PlayerEpisodePanel(
                            episodes = episodes,
                            currentIndex = currentIndex,
                            onSelect = { index ->
                                currentIndex = index
                                isOpen = false
                            },
                            isPanelOpen = isOpen,
                            listState = state,
                        )
                    }
                }
            }
        }

        composeRule.runOnIdle {
            assertEquals(1, latestListState?.firstVisibleItemIndex)
        }

        // Select episode 8 -> wait until panel exits composition completely
        composeRule.runOnIdle {
            currentIndex = 8
            isOpen = false
        }
        composeRule.waitForIdle()

        // Reopen -> fresh LazyListState must position directly at episode 8 (TC-117)
        composeRule.runOnIdle {
            isOpen = true
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(8, latestListState?.firstVisibleItemIndex)
        }
    }

    @Test
    fun externalCurrentIndexChangeWhileOpenDoesNotJumpList() {
        val episodes = buildEpisodes(12)
        var currentIndex by mutableIntStateOf(1)
        val listState = LazyListState(firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 24)

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxWidth().height(600.dp), contentAlignment = Alignment.CenterEnd) {
                    PlayerEpisodePanel(
                        episodes = episodes,
                        currentIndex = currentIndex,
                        onSelect = {},
                        isPanelOpen = true,
                        listState = listState,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, listState.firstVisibleItemIndex)
        assertEquals(24, listState.firstVisibleItemScrollOffset)

        composeRule.runOnIdle {
            currentIndex = 9
        }
        composeRule.waitForIdle()

        assertEquals(1, listState.firstVisibleItemIndex)
        assertEquals(24, listState.firstVisibleItemScrollOffset)
    }

    @Test
    fun deferredInitialLoadPositionsOnceAndDoesNotRepositionLater() {
        var episodes by mutableStateOf<List<PlayerEpisode>>(emptyList())
        var currentIndex by mutableIntStateOf(-1)
        val listState = LazyListState()

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                Box(modifier = Modifier.fillMaxWidth().height(600.dp), contentAlignment = Alignment.CenterEnd) {
                    PlayerEpisodePanel(
                        episodes = episodes,
                        currentIndex = currentIndex,
                        onSelect = {},
                        isPanelOpen = true,
                        listState = listState,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, listState.firstVisibleItemIndex)

        composeRule.runOnIdle {
            episodes = buildEpisodes(12)
            currentIndex = 7
        }
        composeRule.waitForIdle()
        assertEquals(7, listState.firstVisibleItemIndex)

        composeRule.runOnIdle {
            currentIndex = 2
        }
        composeRule.waitForIdle()
        assertEquals(7, listState.firstVisibleItemIndex)
    }

    @Test
    fun doubleTapFeedbackDoesNotReplayAfterSuppressionCycleOrWhileSuppressed() {
        var feedback by mutableStateOf<PlayerDoubleTapFeedback?>(null)
        var suppressed by mutableStateOf(false)
        val activeEvents = mutableListOf<Boolean>()
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                PlayerDoubleTapFeedbackOverlay(
                    feedback = feedback,
                    suppressed = suppressed,
                    onActiveChanged = { active ->
                        if (activeEvents.lastOrNull() != active) {
                            activeEvents += active
                        }
                    },
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        // Emit token 1 and play through the full 800ms window without clearing feedback
        composeRule.runOnUiThread {
            feedback = PlayerDoubleTapFeedback(token = 1L, resultPlaying = false)
        }
        composeRule.mainClock.advanceTimeBy(200L)
        assertEquals(listOf(true), activeEvents)
        composeRule.mainClock.advanceTimeBy(700L)
        assertEquals(listOf(true, false), activeEvents)

        // Toggling seek/brightness suppression on then off must NOT replay stale token 1
        activeEvents.clear()
        composeRule.runOnUiThread { suppressed = true }
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.runOnUiThread { suppressed = false }
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(emptyList<Boolean>(), activeEvents)

        // A new token arriving while suppressed is dropped and must NOT replay after release
        composeRule.runOnUiThread { suppressed = true }
        composeRule.mainClock.advanceTimeBy(50L)
        composeRule.runOnUiThread {
            feedback = PlayerDoubleTapFeedback(token = 2L, resultPlaying = true)
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.runOnUiThread { suppressed = false }
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(emptyList<Boolean>(), activeEvents)

        // Next token emitted after suppression clears plays normally
        composeRule.runOnUiThread {
            feedback = PlayerDoubleTapFeedback(token = 3L, resultPlaying = false)
        }
        composeRule.mainClock.advanceTimeBy(200L)
        assertEquals(listOf(true), activeEvents)
        composeRule.mainClock.advanceTimeBy(700L)
        assertEquals(listOf(true, false), activeEvents)
    }

    @Test
    fun doubleTapFeedbackDoesNotReplayAfterRecreationWithSurvivingViewModel() {
        val viewModel = PlayerViewModel()
        var generation by mutableIntStateOf(0)
        val activeEvents = mutableListOf<Boolean>()
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                val state by viewModel.uiState.collectAsState()
                key(generation) {
                    PlayerDoubleTapFeedbackOverlay(
                        feedback = state.doubleTapFeedback,
                        suppressed = state.gestureHint != null || state.seekHint != null,
                        onActiveChanged = { active ->
                            if (activeEvents.lastOrNull() != active) {
                                activeEvents += active
                            }
                        },
                        onFeedbackConsumed = viewModel::consumeDoubleTapFeedback,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        // Trigger feedback and confirm it starts animating and is consumed from ViewModel state
        composeRule.runOnUiThread {
            viewModel.showDoubleTapFeedback(resultPlaying = false)
        }
        composeRule.mainClock.advanceTimeBy(200L)
        assertEquals(listOf(true), activeEvents)
        assertEquals(null, viewModel.uiState.value.doubleTapFeedback)

        // Simulate Activity/configuration recreation with the same surviving ViewModel
        composeRule.runOnUiThread { generation += 1 }
        composeRule.mainClock.advanceTimeBy(100L)
        activeEvents.clear()
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(emptyList<Boolean>(), activeEvents)

        // Hint show + clear after recreation must not replay any old event
        composeRule.runOnUiThread { viewModel.showSeekHint(positionMs = 5_000L, durationMs = 60_000L) }
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.runOnUiThread { viewModel.clearTransientHints() }
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(emptyList<Boolean>(), activeEvents)

        // Fresh double-tap after recreation plays normally
        composeRule.runOnUiThread { viewModel.showDoubleTapFeedback(resultPlaying = true) }
        composeRule.mainClock.advanceTimeBy(200L)
        assertEquals(listOf(true), activeEvents)
        composeRule.mainClock.advanceTimeBy(700L)
        assertEquals(listOf(true, false), activeEvents)
    }

    @Test
    fun doubleTapFeedbackSuppressedMidAnimationHidesAndDoesNotReplay() {
        var feedback by mutableStateOf<PlayerDoubleTapFeedback?>(null)
        var suppressed by mutableStateOf(false)
        val activeEvents = mutableListOf<Boolean>()
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                PlayerDoubleTapFeedbackOverlay(
                    feedback = feedback,
                    suppressed = suppressed,
                    onActiveChanged = { active ->
                        if (activeEvents.lastOrNull() != active) {
                            activeEvents += active
                        }
                    },
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.runOnUiThread {
            feedback = PlayerDoubleTapFeedback(token = 1L, resultPlaying = true)
        }
        composeRule.mainClock.advanceTimeBy(200L)
        assertEquals(listOf(true), activeEvents)

        // Suppress mid-animation: must hide immediately and never replay when released
        composeRule.runOnUiThread { suppressed = true }
        composeRule.mainClock.advanceTimeBy(50L)
        assertEquals(listOf(true, false), activeEvents)

        activeEvents.clear()
        composeRule.runOnUiThread { suppressed = false }
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(emptyList<Boolean>(), activeEvents)
    }
}
