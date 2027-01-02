package me.sunzheng.mana.ui.motion

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for MANA-128 [ShellNavMotionSpec] math helpers and [SharedPillState].
 */
class ShellNavMotionTest {

    @Test
    fun normalizeSpanPreservesNormalSpanAndExpandsInvertedOrTinySpan() {
        val (s1, e1) = ShellNavMotionSpec.normalizeSpan(100f, 220f, 64f)
        assertEquals(100f, s1, 0.001f)
        assertEquals(220f, e1, 0.001f)

        // Inverted edges swap and expand symmetrically around midpoint (120f) to 64f.
        val (s2, e2) = ShellNavMotionSpec.normalizeSpan(130f, 110f, 64f)
        assertEquals(88f, s2, 0.001f)
        assertEquals(152f, e2, 0.001f)

        // Narrower than rest length expands symmetrically around midpoint (100f) to 64f.
        val (s3, e3) = ShellNavMotionSpec.normalizeSpan(90f, 110f, 64f)
        assertEquals(68f, s3, 0.001f)
        assertEquals(132f, e3, 0.001f)
    }

    @Test
    fun computeCrossAxisScaleMatchesVolumeConservationAndClamps() {
        assertEquals(1f, ShellNavMotionSpec.computeCrossAxisScale(64f, 64f), 0.001f)
        assertEquals(1f, ShellNavMotionSpec.computeCrossAxisScale(40f, 64f), 0.001f)
        assertEquals(1f, ShellNavMotionSpec.computeCrossAxisScale(64f, 0f), 0.001f)

        val stretched = ShellNavMotionSpec.computeCrossAxisScale(128f, 64f)
        assertTrue("Expected stretched scale < 1f, got $stretched", stretched < 1f)
        assertEquals(0.7071f, stretched, 0.001f)

        assertEquals(
            ShellNavMotionSpec.PILL_MIN_CROSS_AXIS_SCALE,
            ShellNavMotionSpec.computeCrossAxisScale(500f, 64f),
            0.001f,
        )
    }

    @Test
    fun resolvePillEdgeSpecsSwapsLeadingAndTrailingByDirection() {
        val (forwardStart, forwardEnd) = ShellNavMotionSpec.resolvePillEdgeSpecs(movingForward = true)
        assertEquals(ShellNavMotionSpec.PILL_TRAILING_STIFFNESS, forwardStart.stiffness, 0.001f)
        assertEquals(ShellNavMotionSpec.PILL_LEADING_STIFFNESS, forwardEnd.stiffness, 0.001f)

        val (backwardStart, backwardEnd) = ShellNavMotionSpec.resolvePillEdgeSpecs(movingForward = false)
        assertEquals(ShellNavMotionSpec.PILL_LEADING_STIFFNESS, backwardStart.stiffness, 0.001f)
        assertEquals(ShellNavMotionSpec.PILL_TRAILING_STIFFNESS, backwardEnd.stiffness, 0.001f)
    }

    @Test
    fun computePillDrawGeometryHandlesHorizontalAndVerticalAxes() {
        val horizontalRest = ShellNavMotionSpec.computePillDrawGeometry(
            axis = ShellPillAxis.Horizontal,
            startEdgePx = 68f,
            endEdgePx = 132f,
            crossCenterPx = 40f,
            restMainPx = 64f,
            restCrossPx = 32f,
        )
        assertEquals(68f, horizontalRest.leftPx, 0.001f)
        assertEquals(24f, horizontalRest.topPx, 0.001f)
        assertEquals(64f, horizontalRest.widthPx, 0.001f)
        assertEquals(32f, horizontalRest.heightPx, 0.001f)
        assertEquals(16f, horizontalRest.cornerRadiusPx, 0.001f)

        val horizontalStretched = ShellNavMotionSpec.computePillDrawGeometry(
            axis = ShellPillAxis.Horizontal,
            startEdgePx = 68f,
            endEdgePx = 196f,
            crossCenterPx = 40f,
            restMainPx = 64f,
            restCrossPx = 32f,
        )
        assertEquals(128f, horizontalStretched.widthPx, 0.001f)
        assertTrue(horizontalStretched.heightPx < 32f)
        assertEquals(horizontalStretched.heightPx / 2f, horizontalStretched.cornerRadiusPx, 0.001f)

        val verticalRest = ShellNavMotionSpec.computePillDrawGeometry(
            axis = ShellPillAxis.Vertical,
            startEdgePx = 104f,
            endEdgePx = 136f,
            crossCenterPx = 40f,
            restMainPx = 32f,
            restCrossPx = 56f,
        )
        assertEquals(12f, verticalRest.leftPx, 0.001f)
        assertEquals(104f, verticalRest.topPx, 0.001f)
        assertEquals(56f, verticalRest.widthPx, 0.001f)
        assertEquals(32f, verticalRest.heightPx, 0.001f)
        assertEquals(16f, verticalRest.cornerRadiusPx, 0.001f)

        val verticalStretched = ShellNavMotionSpec.computePillDrawGeometry(
            axis = ShellPillAxis.Vertical,
            startEdgePx = 100f,
            endEdgePx = 164f,
            crossCenterPx = 40f,
            restMainPx = 32f,
            restCrossPx = 56f,
        )
        assertEquals(64f, verticalStretched.heightPx, 0.001f)
        assertTrue(verticalStretched.widthPx < 56f)
        assertEquals(verticalStretched.widthPx / 2f, verticalStretched.cornerRadiusPx, 0.001f)
    }

    @Test
    fun resolveIconScaleStartUsesDipAtRestAndLiveValueMidRecovery() {
        assertEquals(
            ShellNavMotionSpec.HOME_INITIAL_SCALE,
            ShellNavMotionSpec.resolveIconScaleStart(1.0f, ShellNavMotionSpec.HOME_INITIAL_SCALE),
            0.001f,
        )
        assertEquals(
            ShellNavMotionSpec.PROFILE_INITIAL_SCALE,
            ShellNavMotionSpec.resolveIconScaleStart(1.005f, ShellNavMotionSpec.PROFILE_INITIAL_SCALE),
            0.001f,
        )
        assertEquals(
            1.11f,
            ShellNavMotionSpec.resolveIconScaleStart(1.11f, ShellNavMotionSpec.HOME_INITIAL_SCALE),
            0.001f,
        )
    }

    @Test
    fun coldStartSnapsOnlyWhenSelectedSlotRegisters() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ImmediateFrameClock())
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.FAVORITES, 180f, 32f, 64f, ManaRoutes.HOME)
            assertFalse(state.isReady())

            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            assertTrue(state.isReady())
            assertEquals(28f, state.startEdgePx.value, 0.001f)
            assertEquals(92f, state.endEdgePx.value, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun forwardStretchAndMidFlightReversalKeepSingleContinuousCapsule() {
        val clock = SteppableFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            state.registerSlot(ManaRoutes.FAVORITES, 180f, 32f, 64f, ManaRoutes.HOME)
            state.registerSlot(ManaRoutes.PROFILE, 300f, 32f, 64f, ManaRoutes.HOME)

            state.animateToRoute(ManaRoutes.PROFILE, 64f)
            repeat(8) { clock.step() }

            val midSpan = state.endEdgePx.value - state.startEdgePx.value
            assertTrue("Expected forward stretch > 64f, got $midSpan", midSpan > 70f)

            val centerAtInterrupt = (state.startEdgePx.value + state.endEdgePx.value) / 2f
            state.animateToRoute(ManaRoutes.FAVORITES, 64f)
            clock.step()
            val centerAfterInterrupt = (state.startEdgePx.value + state.endEdgePx.value) / 2f
            assertTrue(
                "Reversal must not jump back to origin (before=$centerAtInterrupt, after=$centerAfterInterrupt)",
                abs(centerAfterInterrupt - centerAtInterrupt) < 80f,
            )

            repeat(90) { clock.step() }
            assertEquals(148f, state.startEdgePx.value, 0.5f)
            assertEquals(212f, state.endEdgePx.value, 0.5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reselectingCurrentRouteIsIdempotent() {
        val clock = SteppableFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            state.animateToRoute(ManaRoutes.HOME, 64f)
            assertFalse(state.startEdgePx.isRunning)
            assertFalse(state.endEdgePx.isRunning)
            assertEquals(28f, state.startEdgePx.value, 0.001f)
            assertEquals(92f, state.endEdgePx.value, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun pendingTargetRouteReplaysWhenSlotRegisters() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ImmediateFrameClock())
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            state.animateToRoute(ManaRoutes.PROFILE, 64f)
            assertEquals(28f, state.startEdgePx.value, 0.001f)

            state.registerSlot(ManaRoutes.PROFILE, 300f, 32f, 64f, ManaRoutes.HOME)
            assertEquals(268f, state.startEdgePx.value, 0.5f)
            assertEquals(332f, state.endEdgePx.value, 0.5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun reanchorsWhenSelectedSlotShiftsAfterResize() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + ImmediateFrameClock())
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            assertEquals(28f, state.startEdgePx.value, 0.001f)
            assertEquals(92f, state.endEdgePx.value, 0.001f)

            // Simulate split-screen resize moving the active slot center from 60f -> 84f.
            state.registerSlot(ManaRoutes.HOME, 84f, 32f, 64f, ManaRoutes.HOME)
            assertEquals(52f, state.startEdgePx.value, 0.001f)
            assertEquals(116f, state.endEdgePx.value, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun resolveShellTabIconActionIgnoresReducedMotionRestoreWithoutSelectionChange() {
        assertEquals(
            ShellTabIconAction.SnapRest,
            resolveShellTabIconAction(
                isFirstComposition = true,
                selected = true,
                wasSelected = true,
                reducedMotion = false,
            ),
        )
        assertEquals(
            ShellTabIconAction.SnapRest,
            resolveShellTabIconAction(
                isFirstComposition = true,
                selected = false,
                wasSelected = false,
                reducedMotion = true,
            ),
        )
        // Turning reducedMotion ON always snaps to rest even when selection changes simultaneously.
        assertEquals(
            ShellTabIconAction.SnapRest,
            resolveShellTabIconAction(
                isFirstComposition = false,
                selected = true,
                wasSelected = false,
                reducedMotion = true,
            ),
        )
        // Restoring reducedMotion (true -> false) without changing selection must NOT replay or launch recovery.
        assertEquals(
            ShellTabIconAction.HoldRest,
            resolveShellTabIconAction(
                isFirstComposition = false,
                selected = true,
                wasSelected = true,
                reducedMotion = false,
            ),
        )
        assertEquals(
            ShellTabIconAction.HoldRest,
            resolveShellTabIconAction(
                isFirstComposition = false,
                selected = false,
                wasSelected = false,
                reducedMotion = false,
            ),
        )
        // Real selection changes under normal motion play select/deselect scripts.
        assertEquals(
            ShellTabIconAction.AnimateSelect,
            resolveShellTabIconAction(
                isFirstComposition = false,
                selected = true,
                wasSelected = false,
                reducedMotion = false,
            ),
        )
        assertEquals(
            ShellTabIconAction.AnimateDeselect,
            resolveShellTabIconAction(
                isFirstComposition = false,
                selected = false,
                wasSelected = true,
                reducedMotion = false,
            ),
        )
    }

    @Test
    fun reducedMotionAndSnapToRouteJumpImmediatelyWithoutStretch() {
        val clock = SteppableFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val state = SharedPillState(axis = ShellPillAxis.Horizontal, scope = scope, reducedMotion = false)
        try {
            state.registerSlot(ManaRoutes.HOME, 60f, 32f, 64f, ManaRoutes.HOME)
            state.registerSlot(ManaRoutes.PROFILE, 300f, 32f, 64f, ManaRoutes.HOME)

            state.animateToRoute(ManaRoutes.PROFILE, 64f)
            repeat(4) { clock.step() }

            state.reducedMotion = true
            state.snapToRoute(ManaRoutes.PROFILE, 64f)
            assertEquals(268f, state.startEdgePx.value, 0.001f)
            assertEquals(332f, state.endEdgePx.value, 0.001f)
            assertEquals(64f, state.endEdgePx.value - state.startEdgePx.value, 0.001f)
        } finally {
            scope.cancel()
        }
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
        private val pending = mutableListOf<(Long) -> Unit>()

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                val callback: (Long) -> Unit = { nanos ->
                    if (cont.isActive) {
                        cont.resumeWith(runCatching { onFrame(nanos) })
                    }
                }
                pending.add(callback)
                cont.invokeOnCancellation { pending.remove(callback) }
            }

        fun step(deltaNanos: Long = FRAME_DURATION_NANOS) {
            currentNanos += deltaNanos
            if (pending.isEmpty()) return
            val batch = pending.toList()
            pending.clear()
            batch.forEach { callback -> callback(currentNanos) }
        }

        private companion object {
            const val FRAME_DURATION_NANOS = 16_000_000L
        }
    }
}
