package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.sunzheng.mana.ui.navigation.ManaRoutes

internal const val BOTTOM_BAR_HIDE_THRESHOLD_DP = 24f
internal const val BOTTOM_BAR_SHOW_THRESHOLD_DP = 8f
internal const val BOTTOM_BAR_HIDE_DURATION_MS = 180
internal const val BOTTOM_BAR_SECONDARY_EXIT_DELAY_MS = 320L
internal const val BOTTOM_BAR_HIDDEN_INTERACTION_THRESHOLD = 0.5f
internal const val BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD = 0.05f

/**
 * Minimal control surface exposed to primary tab screens to restore the bottom navigation bar.
 */
@Stable
interface ShellBottomBarController {
    fun show()
    fun hide()
    fun resetForNewTab()
}

/**
 * Provides the active [ShellBottomBarController] on narrow layouts; null on wide layouts where
 * NavigationRail remains persistently visible.
 */
val LocalShellBottomBarController = staticCompositionLocalOf<ShellBottomBarController?> { null }

/**
 * Route transition action resolved for the bottom bar state machine in MainScaffold.
 */
internal enum class BottomBarRouteTransition {
    NONE,
    FREEZE,
    SNAP_TO_SHOWN,
    RESET_FOR_NEW_TAB,
    SHOW_AFTER_SECONDARY_EXIT,
}

/**
 * Resolves how the bottom bar reacts when navigating between [previousRoute] and [currentRoute].
 *
 * Entering or staying on a secondary/gate route freezes the current hide progress so shared
 * element transitions are not disturbed. Returning from a secondary route delays reveal until
 * the exit transition settles.
 */
internal fun resolveBottomBarRouteTransition(
    previousRoute: String?,
    currentRoute: String?,
    tabRoutes: List<String>,
    gateRoutes: List<String> = listOf(ManaRoutes.LOGIN, ManaRoutes.HOST),
): BottomBarRouteTransition {
    if (currentRoute == null || currentRoute !in tabRoutes) {
        return BottomBarRouteTransition.FREEZE
    }
    if (previousRoute == null || previousRoute in gateRoutes) {
        return BottomBarRouteTransition.SNAP_TO_SHOWN
    }
    if (previousRoute == currentRoute) {
        return BottomBarRouteTransition.NONE
    }
    return if (previousRoute in tabRoutes) {
        BottomBarRouteTransition.RESET_FOR_NEW_TAB
    } else {
        BottomBarRouteTransition.SHOW_AFTER_SECONDARY_EXIT
    }
}

/**
 * Linearly interpolates the bottom content inset between [shownInset] and [navBarInset] based on
 * [hideProgress] clamped to `[0f, 1f]`, never returning a negative inset.
 */
internal fun animatedBottomInset(
    shownInset: Dp,
    navBarInset: Dp,
    hideProgress: Float,
): Dp {
    val clamped = hideProgress.coerceIn(0f, 1f)
    return (shownInset + (navBarInset - shownInset) * clamped).coerceAtLeast(0.dp)
}

/**
 * Scroll-driven bottom navigation bar motion state machine (Gap-2, FIX-1).
 *
 * Coordinate convention in Jetpack Compose NestedScroll:
 * - Swiping up (scrolling list forward) yields negative deltas (`consumed.y < 0f`).
 * - Swiping down (scrolling list backward) yields positive deltas (`available.y > 0f`).
 *
 * Mount [nestedScrollConnection] outside the top bar's `enterAlwaysScrollBehavior` connection:
 * - Hide observes `onPostScroll(consumed.y < 0f)` so non-scrollable/empty/error screens never hide.
 * - Show observes `onPreScroll(available.y > 0f)` when hidden so the top bar does not swallow the
 *   first downward gesture; a per-event flag prevents double-counting in `onPostScroll`.
 */
@Stable
class ShellBottomBarMotionState(
    private val hideThresholdPx: Float,
    private val showThresholdPx: Float,
    private val scope: CoroutineScope,
    internal var reducedMotion: Boolean = false,
) : ShellBottomBarController {

    private val progressAnimatable = Animatable(0f)
    private var animJob: Job? = null

    private var accumulatedHidePx = 0f
    private var accumulatedShowPx = 0f
    private var preScrollShowHandled = false

    /** Target hidden state; flips immediately when [hide] or [show] is triggered. */
    var isHidden: Boolean by mutableStateOf(false)
        private set

    /** Animated hide progress in `[0f, 1f]` where `0f` is fully shown and `1f` is fully hidden. */
    val hideProgress: Float
        get() = progressAnimatable.value

    /** True once the bar is sufficiently translated off-screen to drop semantics and clicks. */
    internal var isHiddenForSemantics: Boolean by mutableStateOf(false)
        private set

    /**
     * Discrete settled-shown flag used by [TabPage] layout so height changes happen at most once
     * per show/hide transition instead of every animation frame.
     */
    internal var isSettledShown: Boolean by mutableStateOf(true)
        private set

    /**
     * Discrete settled-hidden flag used by [shellBottomBarTranslation] so `graphicsLayer`
     * updates only on transition boundaries instead of every animation frame.
     */
    internal var isSettledHidden: Boolean by mutableStateOf(false)
        private set

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            preScrollShowHandled = false
            if (available.y == 0f || abs(available.y) < abs(available.x)) {
                return Offset.Zero
            }
            if (available.y < 0f) {
                accumulatedShowPx = 0f
            } else {
                accumulatedHidePx = 0f
                if (isHidden) {
                    preScrollShowHandled = true
                    accumulatedShowPx += available.y
                    if (accumulatedShowPx >= showThresholdPx) {
                        show()
                    }
                }
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            val handledShowInPre = preScrollShowHandled
            preScrollShowHandled = false
            if (consumed.y == 0f || abs(consumed.y) < abs(consumed.x)) {
                return Offset.Zero
            }
            if (consumed.y < 0f) {
                accumulatedShowPx = 0f
                if (!isHidden) {
                    accumulatedHidePx += -consumed.y
                    if (accumulatedHidePx >= hideThresholdPx) {
                        hide()
                    }
                }
            } else if (!handledShowInPre) {
                accumulatedHidePx = 0f
                if (isHidden) {
                    accumulatedShowPx += consumed.y
                    if (accumulatedShowPx >= showThresholdPx) {
                        show()
                    }
                }
            }
            return Offset.Zero
        }
    }

    override fun hide() {
        resetAccumulators()
        if (isHidden) return
        isHidden = true
        // Defer discrete state sync to animation frames so onPreScroll/onPostScroll never trigger
        // a synchronous TabPage layout invalidation on the same fling frame.
        animateToTarget(target = 1f, hiding = true)
    }

    override fun show() {
        resetAccumulators()
        if (!isHidden && progressAnimatable.targetValue == 0f) return
        isHidden = false
        syncDiscreteStates()
        animateToTarget(target = 0f, hiding = false)
    }

    override fun resetForNewTab() {
        show()
    }

    suspend fun snapToShown() {
        resetAccumulators()
        isHidden = false
        animJob?.cancel()
        animJob = null
        progressAnimatable.snapTo(0f)
        syncDiscreteStates()
    }

    private fun syncDiscreteStates() {
        val progress = progressAnimatable.value
        val nextHiddenForSemantics = progress > BOTTOM_BAR_HIDDEN_INTERACTION_THRESHOLD
        if (isHiddenForSemantics != nextHiddenForSemantics) {
            isHiddenForSemantics = nextHiddenForSemantics
        }
        val nextSettledShown = !isHidden && progress <= BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD
        if (isSettledShown != nextSettledShown) {
            isSettledShown = nextSettledShown
        }
        val nextSettledHidden = isHidden && progress >= 1f - BOTTOM_BAR_SETTLED_SHOWN_THRESHOLD
        if (isSettledHidden != nextSettledHidden) {
            isSettledHidden = nextSettledHidden
        }
    }

    private fun resetAccumulators() {
        accumulatedHidePx = 0f
        accumulatedShowPx = 0f
    }

    private fun animateToTarget(target: Float, hiding: Boolean) {
        animJob?.cancel()
        animJob = scope.launch {
            if (reducedMotion) {
                progressAnimatable.snapTo(target)
                syncDiscreteStates()
            } else {
                val spec = if (hiding) {
                    tween<Float>(
                        durationMillis = BOTTOM_BAR_HIDE_DURATION_MS,
                        easing = ManaMotionSpec.EmphasizedAccelerate,
                    )
                } else {
                    ManaMotionSpec.spatialNoOvershoot()
                }
                progressAnimatable.animateTo(
                    targetValue = target,
                    animationSpec = spec,
                    block = { syncDiscreteStates() },
                )
                syncDiscreteStates()
            }
        }
    }
}

/**
 * Remembers a [ShellBottomBarMotionState] scoped to the current composition.
 */
@Composable
fun rememberShellBottomBarMotionState(
    reducedMotion: Boolean = rememberReducedMotion(),
): ShellBottomBarMotionState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val hideThresholdPx = with(density) { BOTTOM_BAR_HIDE_THRESHOLD_DP.dp.toPx() }
    val showThresholdPx = with(density) { BOTTOM_BAR_SHOW_THRESHOLD_DP.dp.toPx() }
    return remember(scope, hideThresholdPx, showThresholdPx) {
        ShellBottomBarMotionState(
            hideThresholdPx = hideThresholdPx,
            showThresholdPx = showThresholdPx,
            scope = scope,
            reducedMotion = reducedMotion,
        )
    }.also { state ->
        state.reducedMotion = reducedMotion
    }
}

/**
 * Applies translationY hide/show motion in the draw layer without altering measured layout height
 * or alpha, and clears descendant accessibility semantics once hidden past the threshold.
 */
fun Modifier.shellBottomBarMotion(state: ShellBottomBarMotionState): Modifier = this
    .shellBottomBarTranslation(state)
    .shellBottomBarSemantics(state)

/**
 * Applies settled `translationY` in `graphicsLayer` so layout bounds match resting state while
 * animating in `drawWithContent` at 120fps without triggering per-frame `updateLayerParameters`,
 * `requestOnPositionedCallback`, or `ContentCapture.onLayoutChange`.
 */
internal fun Modifier.shellBottomBarTranslation(state: ShellBottomBarMotionState): Modifier =
    this
        .graphicsLayer {
            translationY = if (state.isSettledHidden) size.height else 0f
        }
        .drawWithContent {
            val settled = if (state.isSettledHidden) 1f else 0f
            val delta = (state.hideProgress.coerceIn(0f, 1f) - settled) * size.height
            if (delta == 0f) {
                drawContent()
            } else {
                translate(top = delta) {
                    this@drawWithContent.drawContent()
                }
            }
        }

/**
 * Clears descendant accessibility semantics once the bottom bar hides past the threshold.
 */
internal fun Modifier.shellBottomBarSemantics(state: ShellBottomBarMotionState): Modifier =
    if (state.isHiddenForSemantics) {
        this.clearAndSetSemantics {}
    } else {
        this
    }
