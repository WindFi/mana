package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Density
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Travel axis for [SharedPillState]: Horizontal for NavigationBar, Vertical for NavigationRail. */
internal enum class ShellPillAxis {
    Horizontal,
    Vertical,
}

private const val PILL_REANCHOR_EPSILON_PX = 0.5f

/**
 * State holder for the single shared PILL-1 stretched indicator capsule.
 *
 * Uses two independent [Animatable] edges ([startEdgePx] and [endEdgePx]) driven by one merged
 * [animationJob] so rapid taps and mid-flight reversals deterministically preserve instantaneous
 * velocity and position with zero double-pill flicker or cold-start slide-in from coordinate 0.
 *
 * Placement uses `Modifier.onPlaced` with plain non-state coordinate maps (FIX-1) and rendering
 * runs strictly in the draw phase ([drawSharedPill]) without altering measured container height.
 */
@Stable
internal class SharedPillState(
    internal val axis: ShellPillAxis,
    private val scope: CoroutineScope,
    var reducedMotion: Boolean = false,
) {
    val startEdgePx = Animatable(0f)
    val endEdgePx = Animatable(0f)

    /** Orthogonal center of the active indicator slot (Y for Horizontal bar, X for Vertical rail). */
    var crossCenterPx by mutableFloatStateOf(Float.NaN)
        private set

    // Plain fields avoid SnapshotState churn and satisfy MANA-113 placement hygiene (FIX-1).
    private var hostCoordinates: LayoutCoordinates? = null
    private val slotCoordinates = HashMap<String, LayoutCoordinates>()
    private val slotCenters = HashMap<String, Float>()
    private val slotRestLengths = HashMap<String, Float>()
    private var lastObservedSelectedRoute: String? = null

    private var hasInitialized by mutableStateOf(false)
    private var animationJob: Job? = null
    private var lastTargetRoute: String? = null
    private var lastTargetCenterPx: Float = Float.NaN
    private var pendingTargetRoute: String? = null

    /** Records the host container coordinates and resolves any already-attached slots (FIX-1). */
    fun onHostPlaced(coordinates: LayoutCoordinates) {
        hostCoordinates = coordinates
        if (!coordinates.isAttached) return
        val iterator = slotCoordinates.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val itemCoords = entry.value
            if (!itemCoords.isAttached) {
                iterator.remove()
            } else {
                val restLengthPx = slotRestLengths[entry.key] ?: continue
                resolveSlotCoordinates(
                    host = coordinates,
                    route = entry.key,
                    item = itemCoords,
                    restLengthPx = restLengthPx,
                    selectedRoute = lastObservedSelectedRoute,
                )
            }
        }
    }

    /** Records an untransformed icon slot coordinate and resolves against the host if attached (FIX-1). */
    fun onSlotPlaced(
        route: String,
        coordinates: LayoutCoordinates,
        restLengthPx: Float,
        selectedRoute: String?,
    ) {
        slotCoordinates[route] = coordinates
        slotRestLengths[route] = restLengthPx
        lastObservedSelectedRoute = selectedRoute
        val host = hostCoordinates ?: return
        if (!host.isAttached || !coordinates.isAttached) return
        resolveSlotCoordinates(
            host = host,
            route = route,
            item = coordinates,
            restLengthPx = restLengthPx,
            selectedRoute = selectedRoute,
        )
    }

    private fun resolveSlotCoordinates(
        host: LayoutCoordinates,
        route: String,
        item: LayoutCoordinates,
        restLengthPx: Float,
        selectedRoute: String?,
    ) {
        val local = host.localBoundingBoxOf(item, clipBounds = false)
        val primaryCenterPx = if (axis == ShellPillAxis.Horizontal) {
            local.center.x
        } else {
            local.center.y
        }
        val crossPx = if (axis == ShellPillAxis.Horizontal) {
            local.center.y
        } else {
            local.center.x
        }
        registerSlot(
            route = route,
            primaryCenterPx = primaryCenterPx,
            crossCenterPx = crossPx,
            restLengthPx = restLengthPx,
            selectedRoute = selectedRoute,
        )
    }

    /**
     * Pure coordinate entry point shared by `onPlaced` resolution and JVM unit tests.
     *
     * Handles:
     * - Cold-start snap to [selectedRoute] (no fly-in from coordinate 0);
     * - Replaying deferred [pendingTargetRoute] requests (FIX-4);
     * - Re-anchoring when window size, density, or RTL shifts the active slot (FIX-4).
     */
    fun registerSlot(
        route: String,
        primaryCenterPx: Float,
        crossCenterPx: Float,
        restLengthPx: Float,
        selectedRoute: String?,
    ) {
        slotCenters[route] = primaryCenterPx
        slotRestLengths[route] = restLengthPx
        lastObservedSelectedRoute = selectedRoute
        if (crossCenterPx.isFinite()) {
            this.crossCenterPx = crossCenterPx
        }
        if (!hasInitialized && route == selectedRoute) {
            snapToCenter(primaryCenterPx, restLengthPx)
            lastTargetRoute = route
            lastTargetCenterPx = primaryCenterPx
            hasInitialized = true
            if (pendingTargetRoute == route) {
                pendingTargetRoute = null
            }
            return
        }
        if (pendingTargetRoute == route && hasInitialized) {
            pendingTargetRoute = null
            animateToRoute(route, restLengthPx)
            return
        }
        if (hasInitialized && route == lastTargetRoute) {
            val currentCenter = (startEdgePx.value + endEdgePx.value) / 2f
            val currentSpan = abs(endEdgePx.value - startEdgePx.value)
            val isAnimating = startEdgePx.isRunning || endEdgePx.isRunning
            if (!isAnimating) {
                if (
                    abs(currentCenter - primaryCenterPx) > PILL_REANCHOR_EPSILON_PX ||
                    abs(currentSpan - restLengthPx) > PILL_REANCHOR_EPSILON_PX
                ) {
                    snapToCenter(primaryCenterPx, restLengthPx)
                    lastTargetCenterPx = primaryCenterPx
                }
            } else if (
                !lastTargetCenterPx.isNaN() &&
                abs(lastTargetCenterPx - primaryCenterPx) > PILL_REANCHOR_EPSILON_PX
            ) {
                launchEdgeAnimation(targetCenterPx = primaryCenterPx, restLengthPx = restLengthPx)
                lastTargetCenterPx = primaryCenterPx
            }
        }
    }

    /**
     * Moves the shared capsule toward [targetRoute]. Safe to call from `LaunchedEffect(selectedRoute)`.
     */
    fun animateToRoute(targetRoute: String?, restLengthPx: Float) {
        if (targetRoute == null) return
        val targetCenter = slotCenters[targetRoute]
        if (targetCenter == null) {
            pendingTargetRoute = targetRoute
            return
        }
        pendingTargetRoute = null

        if (!hasInitialized || reducedMotion) {
            snapToCenter(targetCenter, restLengthPx)
            lastTargetRoute = targetRoute
            lastTargetCenterPx = targetCenter
            hasInitialized = true
            return
        }
        if (targetRoute == lastTargetRoute) return
        lastTargetRoute = targetRoute
        lastTargetCenterPx = targetCenter
        launchEdgeAnimation(targetCenterPx = targetCenter, restLengthPx = restLengthPx)
    }

    /** Cancels active animations and snaps immediately (e.g. axis switch or Reduced Motion toggle). */
    fun snapToRoute(route: String?, restLengthPx: Float) {
        if (route == null) return
        val center = slotCenters[route]
        if (center == null) {
            pendingTargetRoute = route
            return
        }
        pendingTargetRoute = null
        snapToCenter(center, restLengthPx)
        lastTargetRoute = route
        lastTargetCenterPx = center
        hasInitialized = true
    }

    private fun launchEdgeAnimation(targetCenterPx: Float, restLengthPx: Float) {
        val half = restLengthPx / 2f
        val targetStart = targetCenterPx - half
        val targetEnd = targetCenterPx + half
        val currentCenter = (startEdgePx.value + endEdgePx.value) / 2f
        val movingForward = ShellNavMotionSpec.resolvePillDirectionForward(
            currentCenterPx = currentCenter,
            targetCenterPx = targetCenterPx,
        )
        val (startSpec, endSpec) = ShellNavMotionSpec.resolvePillEdgeSpecs(movingForward)

        // Capture instantaneous edge velocities BEFORE cancelling the active job because
        // Animatable.runAnimation clears velocityVector in its finally block (FIX-4).
        val startVelocity = startEdgePx.velocity
        val endVelocity = endEdgePx.velocity

        animationJob?.cancel()
        animationJob = scope.launch {
            coroutineScope {
                launch {
                    startEdgePx.animateTo(
                        targetValue = targetStart,
                        animationSpec = startSpec,
                        initialVelocity = startVelocity,
                    )
                }
                launch {
                    endEdgePx.animateTo(
                        targetValue = targetEnd,
                        animationSpec = endSpec,
                        initialVelocity = endVelocity,
                    )
                }
            }
        }
    }

    private fun snapToCenter(centerPx: Float, restLengthPx: Float) {
        animationJob?.cancel()
        val half = restLengthPx / 2f
        animationJob = scope.launch {
            startEdgePx.snapTo(centerPx - half)
            endEdgePx.snapTo(centerPx + half)
        }
    }

    fun isReady(): Boolean = hasInitialized && crossCenterPx.isFinite()
}

@Composable
internal fun rememberSharedPillState(
    axis: ShellPillAxis,
    reducedMotion: Boolean,
): SharedPillState {
    val scope = rememberCoroutineScope()
    return remember(axis, scope) {
        SharedPillState(axis = axis, scope = scope, reducedMotion = reducedMotion)
    }.also { state ->
        state.reducedMotion = reducedMotion
    }
}

/** Registers the container hosting [drawSharedPill] using `onPlaced` (FIX-1). */
internal fun Modifier.shellPillHost(state: SharedPillState): Modifier =
    this.onPlaced { coordinates ->
        state.onHostPlaced(coordinates)
    }

/** Registers an untransformed icon slot anchor using `onPlaced` (FIX-1). */
internal fun Modifier.shellPillSlot(
    state: SharedPillState,
    route: String,
    restLengthPx: Float,
    selectedRoute: String?,
): Modifier = this.onPlaced { coordinates ->
    state.onSlotPlaced(
        route = route,
        coordinates = coordinates,
        restLengthPx = restLengthPx,
        selectedRoute = selectedRoute,
    )
}

/**
 * Draws the shared PILL-1 capsule strictly behind child icon/label slots.
 * Never affects layout measurement or `bottomInset`.
 */
internal fun Modifier.drawSharedPill(
    state: SharedPillState,
    colors: ShellNavMotionColors,
    density: Density,
): Modifier = this.drawBehind {
    if (!state.isReady()) return@drawBehind
    val restMainPx = with(density) {
        if (state.axis == ShellPillAxis.Horizontal) {
            ShellNavMotionSpec.NarrowPillRestWidth.toPx()
        } else {
            ShellNavMotionSpec.WidePillRestHeight.toPx()
        }
    }
    val restCrossPx = with(density) {
        if (state.axis == ShellPillAxis.Horizontal) {
            ShellNavMotionSpec.NarrowPillRestHeight.toPx()
        } else {
            ShellNavMotionSpec.WidePillRestWidth.toPx()
        }
    }
    val geometry = ShellNavMotionSpec.computePillDrawGeometry(
        axis = state.axis,
        startEdgePx = state.startEdgePx.value,
        endEdgePx = state.endEdgePx.value,
        crossCenterPx = state.crossCenterPx,
        restMainPx = restMainPx,
        restCrossPx = restCrossPx,
    )
    val topLeft = Offset(x = geometry.leftPx, y = geometry.topPx)
    val pillSize = Size(width = geometry.widthPx, height = geometry.heightPx)

    drawRoundRect(
        color = colors.pillFill,
        topLeft = topLeft,
        size = pillSize,
        cornerRadius = CornerRadius(geometry.cornerRadiusPx, geometry.cornerRadiusPx),
    )
}
