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
            assertFalse(state.isSettledShown)
            assertTrue(state.isSettledHidden)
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
            assertTrue(state.isSettledShown)
            assertFalse(state.isSettledHidden)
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
            assertTrue(state.isSettledShown)
            assertFalse(state.isSettledHidden)

            state.hide()
            assertTrue(state.isHidden)
            assertFalse(state.isSettledShown)
            assertTrue(state.isSettledHidden)
            assertTrue(state.isHiddenForSemantics)
            assertEquals(1f, state.hideProgress, 0.001f)

            state.show()
            assertFalse(state.isHidden)
            assertTrue(state.isSettledShown)
            assertFalse(state.isSettledHidden)
            assertFalse(state.isHiddenForSemantics)
            assertEquals(0f, state.hideProgress, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun discreteStatesFlipOnlyAtThresholdBoundariesDuringAnimation() = runBlocking {
        val clock = SteppableFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val state = ShellBottomBarMotionState(
            hideThresholdPx = 24f,
            showThresholdPx = 8f,
            scope = scope,
            reducedMotion = false,
        )
        try {
            assertTrue(state.isSettledShown)
            assertFalse(state.isHiddenForSemantics)
            assertFalse(state.isSettledHidden)

            state.hide()
            // Start of hide: isHidden flips immediately to block clicks, while isSettledShown
            // defers flipping to animation frames so fling frames avoid synchronous TabPage
            // layout invalidation.
            assertTrue(state.isHidden)
            assertTrue(state.isSettledShown)
            assertFalse(state.isHiddenForSemantics)
            assertFalse(state.isSettledHidden)

            var sawMidBeforeSemantics = false
            var sawMidAfterSemanticsBeforeSettled = false
            repeat(40) {
                clock.step()
                val p = state.hideProgress
                if (p in 0.01f..BOTTOM_BAR_HIDDEN_INTERACTION_THRESHOLD) {
                    assertFalse("progress=$p must keep semantics visible", state.isHiddenForSemantics)
                    assertFalse("progress=$p must not settle hidden", state.isSettledHidden)
                    sawMidBeforeSemantics = true
                } else if (
                    p > BOTTOM_BAR_HIDDEN_INTERACTION_THRESHOLD &&
                    p < 1f - BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD
                ) {
                    assertTrue("progress=$p must clear semantics", state.isHiddenForSemantics)
                    assertFalse("progress=$p must not settle hidden yet", state.isSettledHidden)
                    sawMidAfterSemanticsBeforeSettled = true
                } else if (p >= 1f - BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD) {
                    assertTrue("progress=$p must clear semantics", state.isHiddenForSemantics)
                    assertTrue("progress=$p must settle hidden", state.isSettledHidden)
                }
            }
            assertTrue("Expected frames before semantics threshold", sawMidBeforeSemantics)
            assertTrue(
                "Expected frames between semantics and settled-hidden thresholds",
                sawMidAfterSemanticsBeforeSettled,
            )
            assertTrue(state.isSettledHidden)
            assertEquals(1f, state.hideProgress, 0.001f)

            // Start of show: isSettledHidden flips false immediately even before first frame.
            state.show()
            assertFalse(state.isHidden)
            assertFalse(state.isSettledHidden)
            assertFalse(state.isSettledShown)

            repeat(80) {
                clock.step()
                val p = state.hideProgress
                assertFalse("show must never report settled hidden (p=$p)", state.isSettledHidden)
                assertEquals(
                    "semantics threshold mismatch at p=$p",
                    p > BOTTOM_BAR_HIDDEN_INTERACTION_THRESHOLD,
                    state.isHiddenForSemantics,
                )
                assertEquals(
                    "settled-shown threshold mismatch at p=$p",
                    p <= BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD,
                    state.isSettledShown,
                )
            }
            assertTrue(state.isSettledShown)
            assertFalse(state.isHiddenForSemantics)
            assertFalse(state.isSettledHidden)
            assertEquals(0f, state.hideProgress, 0.001f)

            // snapToShown always resets every discrete flag immediately.
            state.hide()
            clock.step()
            state.snapToShown()
            assertFalse(state.isHidden)
            assertTrue(state.isSettledShown)
            assertFalse(state.isHiddenForSemantics)
            assertFalse(state.isSettledHidden)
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

    private class SteppableFrameClock : MonotonicFrameClock {
        private var currentNanos = 0L
        private var pending: ((Long) -> Unit)? = null

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                pending = { nanos ->
                    if (cont.isActive) {
                        cont.resumeWith(runCatching { onFrame(nanos) })
                    }
                }
                cont.invokeOnCancellation { pending = null }
            }

        fun step(deltaNanos: Long = FRAME_DURATION_NANOS) {
            currentNanos += deltaNanos
            val callback = pending ?: return
            pending = null
            callback(currentNanos)
        }

        private companion object {
            const val FRAME_DURATION_NANOS = 16_000_000L
        }
    }
}
