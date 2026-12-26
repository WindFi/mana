package me.sunzheng.mana.ui.motion

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for Gap-2 [ShellBottomBarMotionState], [animatedBottomInset],
 * and [resolveBottomBarRouteTransition].
 */
class ShellBottomBarMotionTest {

    private val tabRoutes = listOf(ManaRoutes.HOME, ManaRoutes.FAVORITES, ManaRoutes.PROFILE)

    private fun createState(
        hideThresholdPx: Float = 24f,
        showThresholdPx: Float = 8f,
        reducedMotion: Boolean = true,
    ): Pair<ShellBottomBarMotionState, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ImmediateFrameClock())
        val state = ShellBottomBarMotionState(
            hideThresholdPx = hideThresholdPx,
            showThresholdPx = showThresholdPx,
            scope = scope,
            reducedMotion = reducedMotion,
        )
        return state to scope
    }

    @Test
    fun swipeUpPastThresholdInPostScrollHidesBarAndNeverConsumes() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            val pre = state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, -15f),
                source = NestedScrollSource.UserInput,
            )
            val post1 = state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -15f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertEquals(Offset.Zero, pre)
            assertEquals(Offset.Zero, post1)
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)

            val post2 = state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -10f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertEquals(Offset.Zero, post2)
            assertTrue(state.isHidden)
            assertEquals(1f, state.hideProgress, 0.001f)
            assertTrue(state.isHiddenForSemantics)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun zeroConsumedPostScrollNeverHidesBar() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            repeat(5) {
                state.nestedScrollConnection.onPreScroll(
                    available = Offset(0f, -40f),
                    source = NestedScrollSource.UserInput,
                )
                state.nestedScrollConnection.onPostScroll(
                    consumed = Offset.Zero,
                    available = Offset(0f, -40f),
                    source = NestedScrollSource.UserInput,
                )
            }
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun swipeDownInOuterPreScrollShowsHiddenBarAndPreventsDoubleCount() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            state.hide()
            assertTrue(state.isHidden)

            // PreScroll sees +5f (below 8f). PostScroll reports the same +5f and MUST NOT double count.
            val pre1 = state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, 5f),
                source = NestedScrollSource.UserInput,
            )
            val post1 = state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, 5f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertEquals(Offset.Zero, pre1)
            assertEquals(Offset.Zero, post1)
            assertTrue("5f in pre + 5f in post must not double-count past 8f", state.isHidden)

            // Next +4f brings accumulated downward scroll to 9f >= 8f -> immediately shows.
            state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, 4f),
                source = NestedScrollSource.UserInput,
            )
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)
            assertFalse(state.isHiddenForSemantics)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun postScrollDownwardFallbackShowsHiddenBarWhenPreScrollSkipped() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            state.hide()
            assertTrue(state.isHidden)

            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, 9f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun directionReversalClearsOppositeAccumulator() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            // Accumulate 18f upward, then reverse down briefly -> hide accumulator must reset.
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -18f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, 2f),
                source = NestedScrollSource.UserInput,
            )
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -10f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertFalse("Reversal should have cleared prior 18f hide accumulation", state.isHidden)

            // Hide, accumulate 6f downward, reverse up briefly -> show accumulator must reset.
            state.hide()
            assertTrue(state.isHidden)
            state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, 6f),
                source = NestedScrollSource.UserInput,
            )
            state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, -2f),
                source = NestedScrollSource.UserInput,
            )
            state.nestedScrollConnection.onPreScroll(
                available = Offset(0f, 5f),
                source = NestedScrollSource.UserInput,
            )
            assertTrue("Reversal should have cleared prior 6f show accumulation", state.isHidden)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun horizontalScrollIsIgnored() {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            state.nestedScrollConnection.onPreScroll(
                available = Offset(50f, -30f),
                source = NestedScrollSource.UserInput,
            )
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(50f, -30f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertFalse(state.isHidden)

            state.hide()
            state.nestedScrollConnection.onPreScroll(
                available = Offset(-50f, 20f),
                source = NestedScrollSource.UserInput,
            )
            assertTrue(state.isHidden)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resetForNewTabAndSnapToShownClearAccumulatorsAndRevealBar() = runBlocking {
        val (state, scope) = createState(hideThresholdPx = 24f, showThresholdPx = 8f)
        try {
            state.hide()
            assertTrue(state.isHidden)
            state.resetForNewTab()
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)

            // Accumulate partial upward scroll, then snapToShown -> next partial scroll must not hide.
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -20f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            state.snapToShown()
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -10f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput,
            )
            assertFalse(state.isHidden)

            state.hide()
            assertTrue(state.isHidden)
            state.snapToShown()
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reducedMotionFalseAnimatesToTargetsWithFrameClock() {
        val (state, scope) = createState(
            hideThresholdPx = 24f,
            showThresholdPx = 8f,
            reducedMotion = false,
        )
        try {
            state.hide()
            assertTrue(state.isHidden)
            assertEquals(1f, state.hideProgress, 0.001f)

            state.show()
            assertFalse(state.isHidden)
            assertEquals(0f, state.hideProgress, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animatedBottomInsetInterpolatesAndClampsSafely() {
        assertEquals(104.dp, animatedBottomInset(104.dp, 24.dp, hideProgress = 0f))
        assertEquals(64.dp, animatedBottomInset(104.dp, 24.dp, hideProgress = 0.5f))
        assertEquals(24.dp, animatedBottomInset(104.dp, 24.dp, hideProgress = 1f))
        assertEquals(0.dp, animatedBottomInset(80.dp, 0.dp, hideProgress = 1f))
        assertEquals(104.dp, animatedBottomInset(104.dp, 24.dp, hideProgress = -0.3f))
        assertEquals(24.dp, animatedBottomInset(104.dp, 24.dp, hideProgress = 1.4f))
    }

    @Test
    fun resolveBottomBarRouteTransitionHandlesAllNavigationPaths() {
        val detail = ManaRoutes.detailRoute("1")
        assertEquals(
            BottomBarRouteTransition.NONE,
            resolveBottomBarRouteTransition(ManaRoutes.HOME, ManaRoutes.HOME, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.FREEZE,
            resolveBottomBarRouteTransition(ManaRoutes.HOME, detail, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.FREEZE,
            resolveBottomBarRouteTransition(ManaRoutes.HOME, ManaRoutes.SEARCH, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.FREEZE,
            resolveBottomBarRouteTransition(ManaRoutes.HOME, null, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.SNAP_TO_SHOWN,
            resolveBottomBarRouteTransition(ManaRoutes.LOGIN, ManaRoutes.HOME, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.SNAP_TO_SHOWN,
            resolveBottomBarRouteTransition(ManaRoutes.HOST, ManaRoutes.FAVORITES, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.SNAP_TO_SHOWN,
            resolveBottomBarRouteTransition(null, ManaRoutes.HOME, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.RESET_FOR_NEW_TAB,
            resolveBottomBarRouteTransition(ManaRoutes.HOME, ManaRoutes.FAVORITES, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.SHOW_AFTER_SECONDARY_EXIT,
            resolveBottomBarRouteTransition(detail, ManaRoutes.HOME, tabRoutes),
        )
        assertEquals(
            BottomBarRouteTransition.SHOW_AFTER_SECONDARY_EXIT,
            resolveBottomBarRouteTransition(ManaRoutes.SEARCH, ManaRoutes.HOME, tabRoutes),
        )
    }

    private class ImmediateFrameClock : MonotonicFrameClock {
        private var currentNanos = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            currentNanos += FRAME_DURATION_NANOS
            return onFrame(currentNanos)
        }

        private companion object {
            const val FRAME_DURATION_NANOS = 16_000_000L
        }
    }
}
