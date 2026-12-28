package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withTimeoutOrNull
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.navigation.ManaRoutes

internal const val COVER_FLIGHT_DURATION_MS = 300
internal const val COVER_FLIGHT_WATCHDOG_MS = 350L
private const val MIN_VISIBLE_AREA_RATIO = 0.01f

private val CoverFlightWidth = 96.dp
private val CoverFlightHeight = 128.dp
private val CoverFlightShape = RoundedCornerShape(8.dp)

internal enum class CoverAnchorRole {
    SOURCE,
    DETAIL,
}

internal enum class CoverFlightDirection {
    ENTER,
    RETURN,
}

internal data class CoverAnchorKey(
    val route: String,
    val coverKey: String,
)

internal data class FlightRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isValid: Boolean
        get() = left.isFinite() &&
            top.isFinite() &&
            right.isFinite() &&
            bottom.isFinite() &&
            width > 0f &&
            height > 0f

    fun intersects(other: FlightRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

internal data class AnchorBoundsSnapshot(
    val unclipped: FlightRect,
    val clipped: FlightRect,
    val viewport: FlightRect,
)

internal data class CoverFlightSpec(
    val bangumiId: String,
    val sourceRoute: String,
    val coverUrl: String?,
    val placeholderColor: String?,
    val startRect: FlightRect,
    val endRect: FlightRect,
    val direction: CoverFlightDirection,
    val generation: Long,
)

internal data class PendingEnterFlight(
    val sourceRoute: String,
    val bangumiId: String,
    val coverUrl: String?,
    val placeholderColor: String?,
    val startRect: FlightRect,
)

internal data class PendingReturnFlight(
    val sourceRoute: String,
    val bangumiId: String,
    val coverUrl: String?,
    val placeholderColor: String?,
    val startRect: FlightRect,
)

internal interface CoverAnchorHandle {
    fun setHiddenForFlight(hidden: Boolean)
    fun readBoundsSnapshot(): AnchorBoundsSnapshot?
    fun isAnchorAttached(): Boolean
}

internal fun interpolateFlightRect(
    start: FlightRect,
    end: FlightRect,
    fraction: Float,
): FlightRect {
    val t = fraction.coerceIn(0f, 1f)
    return FlightRect(
        left = start.left + (end.left - start.left) * t,
        top = start.top + (end.top - start.top) * t,
        right = start.right + (end.right - start.right) * t,
        bottom = start.bottom + (end.bottom - start.bottom) * t,
    )
}

internal fun isAnchorVisibleForFlight(
    unclipped: FlightRect,
    clipped: FlightRect,
    viewport: FlightRect,
): Boolean {
    if (!unclipped.isValid || !clipped.isValid || !viewport.isValid) return false
    if (!unclipped.intersects(viewport) || !clipped.intersects(viewport)) return false
    val unclippedArea = unclipped.width * unclipped.height
    val clippedArea = clipped.width * clipped.height
    return clippedArea / unclippedArea > MIN_VISIBLE_AREA_RATIO
}

private fun Rect.toFlightRect(): FlightRect = FlightRect(
    left = left,
    top = top,
    right = right,
    bottom = bottom,
)

/**
 * Coordinates 300ms bidirectional cover flight between list routes and detail without keeping a
 * permanent `SharedTransitionLayout` / `LookaheadScope` around `NavHost`.
 *
 * Scrolling lists pay near-zero overhead: anchor nodes store only their latest `LayoutCoordinates`
 * in a plain field during `onPlaced`, and flight visibility toggles call `invalidateDraw()` solely
 * on the clicked source and detail anchor nodes.
 */
@Stable
internal class BangumiCoverFlightController {

    var activeFlight: CoverFlightSpec? by mutableStateOf(null)
        private set

    var pendingReturn: PendingReturnFlight? by mutableStateOf(null)
        private set

    private val anchors = HashMap<CoverAnchorKey, CoverAnchorHandle>()
    private var rootCoordinates: LayoutCoordinates? = null

    private var pendingEnter: PendingEnterFlight? = null
    private var lastEnterSourceRoute: String? = null
    private var lastEnterBangumiId: String? = null
    private var lastEnterCoverUrl: String? = null
    private var lastEnterPlaceholderColor: String? = null

    private var activeSourceHandle: CoverAnchorHandle? = null
    private var activeDetailHandle: CoverAnchorHandle? = null
    private var currentFlightRect: FlightRect? = null
    private var generation: Long = 0L

    fun updateRootCoordinates(coordinates: LayoutCoordinates?) {
        rootCoordinates = coordinates
    }

    fun registerAnchor(key: CoverAnchorKey, handle: CoverAnchorHandle) {
        anchors[key] = handle
    }

    fun unregisterAnchor(key: CoverAnchorKey, handle: CoverAnchorHandle) {
        if (anchors[key] === handle) {
            anchors.remove(key)
        }
        handle.setHiddenForFlight(false)
        if (activeSourceHandle === handle) {
            activeSourceHandle = null
        }
        if (activeDetailHandle === handle) {
            activeDetailHandle = null
        }
    }

    fun hasPendingEnter(bangumiId: String): Boolean =
        pendingEnter?.bangumiId == bangumiId

    fun computeBoundsSnapshot(anchorCoordinates: LayoutCoordinates): AnchorBoundsSnapshot? {
        val root = rootCoordinates ?: return null
        if (!root.isAttached || !anchorCoordinates.isAttached) return null
        val unclipped = root.localBoundingBoxOf(anchorCoordinates, clipBounds = false).toFlightRect()
        val clipped = root.localBoundingBoxOf(anchorCoordinates, clipBounds = true).toFlightRect()
        val viewport = FlightRect(
            left = 0f,
            top = 0f,
            right = root.size.width.toFloat(),
            bottom = root.size.height.toFloat(),
        )
        return AnchorBoundsSnapshot(
            unclipped = unclipped,
            clipped = clipped,
            viewport = viewport,
        )
    }

    fun prepareEnterFlight(
        sourceRoute: String,
        bangumiId: String,
        coverUrl: String?,
        placeholderColor: String?,
        reduceMotion: Boolean,
    ): Boolean {
        cancelActiveOnly()
        pendingReturn = null
        lastEnterSourceRoute = sourceRoute
        lastEnterBangumiId = bangumiId
        lastEnterCoverUrl = coverUrl
        lastEnterPlaceholderColor = placeholderColor

        if (reduceMotion) {
            pendingEnter = null
            return false
        }

        val key = CoverAnchorKey(
            route = sourceRoute,
            coverKey = ManaRoutes.sharedElementCoverKey(bangumiId),
        )
        val sourceHandle = anchors[key]
        val bounds = sourceHandle?.readBoundsSnapshot()
        if (
            bounds == null ||
            !isAnchorVisibleForFlight(bounds.unclipped, bounds.clipped, bounds.viewport)
        ) {
            pendingEnter = null
            return false
        }

        pendingEnter = PendingEnterFlight(
            sourceRoute = sourceRoute,
            bangumiId = bangumiId,
            coverUrl = coverUrl,
            placeholderColor = placeholderColor,
            startRect = bounds.unclipped,
        )
        return true
    }

    fun onDetailAnchorPlaced(
        bangumiId: String,
        boundsProvider: () -> AnchorBoundsSnapshot?,
    ): Boolean {
        val pending = pendingEnter ?: return false
        if (pending.bangumiId != bangumiId) return false
        pendingEnter = null

        val endBounds = boundsProvider() ?: return false
        if (!endBounds.unclipped.isValid) return false

        val coverKey = ManaRoutes.sharedElementCoverKey(bangumiId)
        val sourceHandle = anchors[CoverAnchorKey(pending.sourceRoute, coverKey)]
        val detailHandle = anchors[CoverAnchorKey(ManaRoutes.DETAIL, coverKey)]
        startFlight(
            bangumiId = pending.bangumiId,
            sourceRoute = pending.sourceRoute,
            coverUrl = pending.coverUrl,
            placeholderColor = pending.placeholderColor,
            startRect = pending.startRect,
            endRect = endBounds.unclipped,
            direction = CoverFlightDirection.ENTER,
            sourceHandle = sourceHandle,
            detailHandle = detailHandle,
        )
        return true
    }

    fun prepareReturnFlight(
        targetRoute: String,
        reduceMotion: Boolean,
    ): Boolean {
        pendingEnter = null
        if (reduceMotion) {
            cancelAndRestore()
            return false
        }

        val current = activeFlight
        if (current != null && current.direction == CoverFlightDirection.ENTER) {
            val interruptRect = currentFlightRect ?: current.startRect
            val sameRoute = current.sourceRoute == targetRoute
            cancelActiveOnly()
            if (!sameRoute || !interruptRect.isValid) {
                clearLastEnter()
                pendingReturn = null
                return false
            }
            pendingReturn = PendingReturnFlight(
                sourceRoute = targetRoute,
                bangumiId = current.bangumiId,
                coverUrl = current.coverUrl,
                placeholderColor = current.placeholderColor,
                startRect = interruptRect,
            )
            return true
        }

        cancelActiveOnly()
        val bangumiId = lastEnterBangumiId
        val sourceRoute = lastEnterSourceRoute
        if (bangumiId == null || sourceRoute == null || sourceRoute != targetRoute) {
            pendingReturn = null
            return false
        }

        val detailHandle = anchors[
            CoverAnchorKey(
                route = ManaRoutes.DETAIL,
                coverKey = ManaRoutes.sharedElementCoverKey(bangumiId),
            ),
        ]
        val detailBounds = detailHandle?.readBoundsSnapshot()
        if (
            detailBounds == null ||
            !isAnchorVisibleForFlight(
                detailBounds.unclipped,
                detailBounds.clipped,
                detailBounds.viewport,
            )
        ) {
            pendingReturn = null
            clearLastEnter()
            return false
        }

        pendingReturn = PendingReturnFlight(
            sourceRoute = targetRoute,
            bangumiId = bangumiId,
            coverUrl = lastEnterCoverUrl,
            placeholderColor = lastEnterPlaceholderColor,
            startRect = detailBounds.unclipped,
        )
        return true
    }

    fun tryStartPendingReturn(): Boolean {
        val pending = pendingReturn ?: return false
        pendingReturn = null

        val coverKey = ManaRoutes.sharedElementCoverKey(pending.bangumiId)
        val sourceHandle = anchors[CoverAnchorKey(pending.sourceRoute, coverKey)]
        val sourceBounds = sourceHandle?.readBoundsSnapshot()
        if (
            sourceBounds == null ||
            !isAnchorVisibleForFlight(
                sourceBounds.unclipped,
                sourceBounds.clipped,
                sourceBounds.viewport,
            )
        ) {
            cancelAndRestore()
            return false
        }

        val detailHandle = anchors[CoverAnchorKey(ManaRoutes.DETAIL, coverKey)]
        startFlight(
            bangumiId = pending.bangumiId,
            sourceRoute = pending.sourceRoute,
            coverUrl = pending.coverUrl,
            placeholderColor = pending.placeholderColor,
            startRect = pending.startRect,
            endRect = sourceBounds.unclipped,
            direction = CoverFlightDirection.RETURN,
            sourceHandle = sourceHandle,
            detailHandle = detailHandle,
        )
        return true
    }

    fun updateFlightProgress(flightGeneration: Long, fraction: Float) {
        val flight = activeFlight ?: return
        if (flight.generation != flightGeneration) return
        currentFlightRect = interpolateFlightRect(flight.startRect, flight.endRect, fraction)
    }

    fun finishFlight(flightGeneration: Long) {
        if (flightGeneration != generation) return
        val direction = activeFlight?.direction
        restoreActiveHandles()
        activeFlight = null
        currentFlightRect = null
        if (direction == CoverFlightDirection.RETURN) {
            clearLastEnter()
        }
    }

    fun cancelAndRestore() {
        generation += 1L
        pendingEnter = null
        pendingReturn = null
        restoreActiveHandles()
        activeFlight = null
        currentFlightRect = null
        clearLastEnter()
    }

    private fun startFlight(
        bangumiId: String,
        sourceRoute: String,
        coverUrl: String?,
        placeholderColor: String?,
        startRect: FlightRect,
        endRect: FlightRect,
        direction: CoverFlightDirection,
        sourceHandle: CoverAnchorHandle?,
        detailHandle: CoverAnchorHandle?,
    ) {
        restoreActiveHandles()
        generation += 1L
        val nextGeneration = generation
        activeSourceHandle = sourceHandle?.takeIf { it.isAnchorAttached() }
        activeDetailHandle = detailHandle?.takeIf { it.isAnchorAttached() }
        activeSourceHandle?.setHiddenForFlight(true)
        activeDetailHandle?.setHiddenForFlight(true)
        currentFlightRect = startRect
        activeFlight = CoverFlightSpec(
            bangumiId = bangumiId,
            sourceRoute = sourceRoute,
            coverUrl = coverUrl,
            placeholderColor = placeholderColor,
            startRect = startRect,
            endRect = endRect,
            direction = direction,
            generation = nextGeneration,
        )
    }

    private fun cancelActiveOnly() {
        generation += 1L
        pendingEnter = null
        restoreActiveHandles()
        activeFlight = null
        currentFlightRect = null
    }

    private fun restoreActiveHandles() {
        activeSourceHandle?.setHiddenForFlight(false)
        activeDetailHandle?.setHiddenForFlight(false)
        activeSourceHandle = null
        activeDetailHandle = null
    }

    private fun clearLastEnter() {
        lastEnterSourceRoute = null
        lastEnterBangumiId = null
        lastEnterCoverUrl = null
        lastEnterPlaceholderColor = null
    }
}

internal val LocalBangumiCoverFlightController =
    staticCompositionLocalOf<BangumiCoverFlightController?> { null }

internal val LocalCoverAnchorRoute =
    staticCompositionLocalOf<String?> { null }

internal fun Modifier.bangumiCoverFlightRoot(
    controller: BangumiCoverFlightController,
): Modifier = this then BangumiCoverFlightRootElement(controller)

@Composable
internal fun Modifier.bangumiCoverAnchor(
    bangumiId: String,
    role: CoverAnchorRole = CoverAnchorRole.SOURCE,
): Modifier {
    val controller = LocalBangumiCoverFlightController.current ?: return this
    val route = LocalCoverAnchorRoute.current ?: return this
    return this then BangumiCoverAnchorElement(
        controller = controller,
        route = route,
        bangumiId = bangumiId,
        role = role,
    )
}

@Composable
internal fun BangumiCoverFlightOverlay(
    controller: BangumiCoverFlightController,
    modifier: Modifier = Modifier,
) {
    val pendingReturn = controller.pendingReturn
    LaunchedEffect(pendingReturn) {
        if (pendingReturn != null) {
            // Wait 1 frame so the returning list destination completes placement.
            withFrameNanos { }
            controller.tryStartPendingReturn()
        }
    }

    val flight = controller.activeFlight ?: return
    val animatable = remember(flight.generation) { Animatable(0f) }

    LaunchedEffect(flight.generation) {
        val flightGeneration = flight.generation
        try {
            withTimeoutOrNull(COVER_FLIGHT_WATCHDOG_MS) {
                animatable.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = COVER_FLIGHT_DURATION_MS,
                        easing = FastOutSlowInEasing,
                    ),
                ) {
                    controller.updateFlightProgress(flightGeneration, value)
                }
            }
        } finally {
            controller.finishFlight(flightGeneration)
        }
    }

    // Single draw-layer overlay node; zero per-frame measure or layout passes.
    Box(
        modifier = modifier
            .graphicsLayer {
                val p = animatable.value.coerceIn(0f, 1f)
                val rect = interpolateFlightRect(flight.startRect, flight.endRect, p)
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = rect.left
                translationY = rect.top
                scaleX = if (size.width > 0f) rect.width / size.width else 1f
                scaleY = if (size.height > 0f) rect.height / size.height else 1f
            }
            .clip(CoverFlightShape),
    ) {
        ManaImage(
            url = flight.coverUrl,
            contentDescription = null,
            width = CoverFlightWidth,
            height = CoverFlightHeight,
            placeholderColor = flight.placeholderColor,
        )
    }
}

private data class BangumiCoverFlightRootElement(
    val controller: BangumiCoverFlightController,
) : ModifierNodeElement<BangumiCoverFlightRootNode>() {
    override fun create(): BangumiCoverFlightRootNode = BangumiCoverFlightRootNode(controller)

    override fun update(node: BangumiCoverFlightRootNode) {
        node.controller = controller
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "bangumiCoverFlightRoot"
    }
}

private class BangumiCoverFlightRootNode(
    var controller: BangumiCoverFlightController,
) : Modifier.Node(), LayoutAwareModifierNode {

    override fun onPlaced(coordinates: LayoutCoordinates) {
        controller.updateRootCoordinates(coordinates)
    }

    override fun onDetach() {
        controller.updateRootCoordinates(null)
    }
}

private data class BangumiCoverAnchorElement(
    val controller: BangumiCoverFlightController,
    val route: String,
    val bangumiId: String,
    val role: CoverAnchorRole,
) : ModifierNodeElement<CoverAnchorNode>() {
    override fun create(): CoverAnchorNode = CoverAnchorNode(
        controller = controller,
        route = route,
        bangumiId = bangumiId,
        role = role,
    )

    override fun update(node: CoverAnchorNode) {
        node.update(
            controller = controller,
            route = route,
            bangumiId = bangumiId,
            role = role,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "bangumiCoverAnchor"
        properties["route"] = route
        properties["bangumiId"] = bangumiId
        properties["role"] = role
    }
}

private class CoverAnchorNode(
    private var controller: BangumiCoverFlightController,
    private var route: String,
    private var bangumiId: String,
    private var role: CoverAnchorRole,
) : Modifier.Node(), LayoutAwareModifierNode, DrawModifierNode, CoverAnchorHandle {

    private var anchorKey = CoverAnchorKey(
        route = route,
        coverKey = ManaRoutes.sharedElementCoverKey(bangumiId),
    )
    private var latestCoordinates: LayoutCoordinates? = null
    private var isHiddenForFlight: Boolean = false
    private var reportedDetailPlacement: Boolean = false

    override fun onAttach() {
        reportedDetailPlacement = false
        controller.registerAnchor(anchorKey, this)
    }

    override fun onDetach() {
        controller.unregisterAnchor(anchorKey, this)
        latestCoordinates = null
        isHiddenForFlight = false
        reportedDetailPlacement = false
    }

    fun update(
        controller: BangumiCoverFlightController,
        route: String,
        bangumiId: String,
        role: CoverAnchorRole,
    ) {
        val nextKey = CoverAnchorKey(
            route = route,
            coverKey = ManaRoutes.sharedElementCoverKey(bangumiId),
        )
        val controllerChanged = this.controller !== controller
        val keyChanged = this.anchorKey != nextKey
        val roleChanged = this.role != role
        if (!controllerChanged && !keyChanged && !roleChanged) return

        if (isAttached && (controllerChanged || keyChanged)) {
            this.controller.unregisterAnchor(this.anchorKey, this)
        }
        this.controller = controller
        this.route = route
        this.bangumiId = bangumiId
        this.role = role
        this.anchorKey = nextKey
        this.reportedDetailPlacement = false
        if (isAttached && (controllerChanged || keyChanged)) {
            this.controller.registerAnchor(nextKey, this)
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        latestCoordinates = coordinates
        if (role == CoverAnchorRole.DETAIL && !reportedDetailPlacement) {
            if (controller.hasPendingEnter(bangumiId)) {
                reportedDetailPlacement = controller.onDetailAnchorPlaced(bangumiId) {
                    readBoundsSnapshot()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        if (isHiddenForFlight) return
        drawContent()
    }

    override fun setHiddenForFlight(hidden: Boolean) {
        if (isHiddenForFlight != hidden) {
            isHiddenForFlight = hidden
            if (isAttached) {
                invalidateDraw()
            }
        }
    }

    override fun readBoundsSnapshot(): AnchorBoundsSnapshot? {
        val coords = latestCoordinates ?: return null
        return controller.computeBoundsSnapshot(coords)
    }

    override fun isAnchorAttached(): Boolean = isAttached
}
