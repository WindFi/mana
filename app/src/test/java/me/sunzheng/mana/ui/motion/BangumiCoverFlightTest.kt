package me.sunzheng.mana.ui.motion

import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for zero-Lookahead [BangumiCoverFlightController] state machine and
 * geometry helpers.
 */
class BangumiCoverFlightTest {

    private val viewport = FlightRect(left = 0f, top = 0f, right = 1440f, bottom = 3120f)
    private val homeCoverRect = FlightRect(left = 48f, top = 600f, right = 384f, bottom = 1048f)
    private val searchCoverRect = FlightRect(left = 48f, top = 420f, right = 384f, bottom = 868f)
    private val detailCoverRect = FlightRect(left = 42f, top = 690f, right = 378f, bottom = 1138f)

    private class FakeAnchorHandle(
        var bounds: AnchorBoundsSnapshot?,
        var attached: Boolean = true,
    ) : CoverAnchorHandle {
        var hidden: Boolean = false
            private set

        override fun setHiddenForFlight(hidden: Boolean) {
            this.hidden = hidden
        }

        override fun readBoundsSnapshot(): AnchorBoundsSnapshot? =
            if (attached) bounds else null

        override fun isAnchorAttached(): Boolean = attached
    }

    private fun visibleSnapshot(rect: FlightRect): AnchorBoundsSnapshot =
        AnchorBoundsSnapshot(unclipped = rect, clipped = rect, viewport = viewport)

    private fun register(
        controller: BangumiCoverFlightController,
        route: String,
        bangumiId: String,
        handle: FakeAnchorHandle,
    ) {
        controller.registerAnchor(
            CoverAnchorKey(route = route, coverKey = ManaRoutes.sharedElementCoverKey(bangumiId)),
            handle,
        )
    }

    @Test
    fun enterAndReturnFlightHideOnlyActiveAnchorsAndRestoreCleanly() {
        val controller = BangumiCoverFlightController()
        val homeHandle = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "42", homeHandle)
        register(controller, ManaRoutes.DETAIL, "42", detailHandle)

        val prepared = controller.prepareEnterFlight(
            sourceRoute = ManaRoutes.HOME,
            bangumiId = "42",
            coverUrl = "https://example.com/42.jpg",
            placeholderColor = "#112233",
            reduceMotion = false,
        )
        assertTrue(prepared)
        assertFalse("Source stays visible until detail anchor places", homeHandle.hidden)
        assertTrue(controller.hasPendingEnter("42"))

        val started = controller.onDetailAnchorPlaced("42") { visibleSnapshot(detailCoverRect) }
        assertTrue(started)
        val enterSpec = requireNotNull(controller.activeFlight)
        assertEquals(CoverFlightDirection.ENTER, enterSpec.direction)
        assertEquals(homeCoverRect, enterSpec.startRect)
        assertEquals(detailCoverRect, enterSpec.endRect)
        assertTrue(homeHandle.hidden)
        assertTrue(detailHandle.hidden)

        controller.finishFlight(enterSpec.generation)
        assertNull(controller.activeFlight)
        assertFalse(homeHandle.hidden)
        assertFalse(detailHandle.hidden)

        val returnPrepared = controller.prepareReturnFlight(
            targetRoute = ManaRoutes.HOME,
            reduceMotion = false,
        )
        assertTrue(returnPrepared)
        assertNotNull(controller.pendingReturn)

        val returnStarted = controller.tryStartPendingReturn()
        assertTrue(returnStarted)
        val returnSpec = requireNotNull(controller.activeFlight)
        assertEquals(CoverFlightDirection.RETURN, returnSpec.direction)
        assertEquals(detailCoverRect, returnSpec.startRect)
        assertEquals(homeCoverRect, returnSpec.endRect)
        assertTrue(homeHandle.hidden)
        assertTrue(detailHandle.hidden)

        controller.finishFlight(returnSpec.generation)
        assertNull(controller.activeFlight)
        assertFalse(homeHandle.hidden)
        assertFalse(detailHandle.hidden)
        // Return clears last enter metadata so stale return cannot replay.
        assertFalse(controller.prepareReturnFlight(ManaRoutes.HOME, reduceMotion = false))
    }

    @Test
    fun midFlightInterruptReversesFromLiveInterpolatedRect() {
        val controller = BangumiCoverFlightController()
        val homeHandle = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "7", homeHandle)
        register(controller, ManaRoutes.DETAIL, "7", detailHandle)

        assertTrue(
            controller.prepareEnterFlight(ManaRoutes.HOME, "7", "url", null, reduceMotion = false),
        )
        assertTrue(controller.onDetailAnchorPlaced("7") { visibleSnapshot(detailCoverRect) })
        val enterSpec = requireNotNull(controller.activeFlight)
        controller.updateFlightProgress(enterSpec.generation, 0.5f)

        val expectedMidRect = interpolateFlightRect(homeCoverRect, detailCoverRect, 0.5f)
        assertTrue(controller.prepareReturnFlight(ManaRoutes.HOME, reduceMotion = false))
        assertNull(controller.activeFlight)
        assertFalse(homeHandle.hidden)
        assertFalse(detailHandle.hidden)

        assertTrue(controller.tryStartPendingReturn())
        val returnSpec = requireNotNull(controller.activeFlight)
        assertEquals(CoverFlightDirection.RETURN, returnSpec.direction)
        assertEquals(expectedMidRect, returnSpec.startRect)
        assertEquals(homeCoverRect, returnSpec.endRect)

        // Stale completion from the interrupted enter flight must not cancel the return flight.
        controller.finishFlight(enterSpec.generation)
        assertNotNull(controller.activeFlight)
        assertTrue(homeHandle.hidden)

        controller.finishFlight(returnSpec.generation)
        assertNull(controller.activeFlight)
        assertFalse(homeHandle.hidden)
        assertFalse(detailHandle.hidden)
    }

    @Test
    fun crossRouteSameBangumiIdStaysIsolated() {
        val controller = BangumiCoverFlightController()
        val homeHandle = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val searchHandle = FakeAnchorHandle(visibleSnapshot(searchCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "99", homeHandle)
        register(controller, ManaRoutes.SEARCH, "99", searchHandle)
        register(controller, ManaRoutes.DETAIL, "99", detailHandle)

        assertTrue(
            controller.prepareEnterFlight(ManaRoutes.SEARCH, "99", "url", null, reduceMotion = false),
        )
        assertTrue(controller.onDetailAnchorPlaced("99") { visibleSnapshot(detailCoverRect) })
        val spec = requireNotNull(controller.activeFlight)
        assertEquals(searchCoverRect, spec.startRect)
        assertFalse("Home anchor with same id must remain untouched", homeHandle.hidden)
        assertTrue(searchHandle.hidden)
        assertTrue(detailHandle.hidden)

        // Returning to a different route (HOME instead of SEARCH) must degrade cleanly.
        assertFalse(controller.prepareReturnFlight(ManaRoutes.HOME, reduceMotion = false))
        assertFalse(homeHandle.hidden)
        assertFalse(searchHandle.hidden)
        assertFalse(detailHandle.hidden)
    }

    @Test
    fun offscreenOrMissingAnchorDegradesGracefullyWithoutHiding() {
        val controller = BangumiCoverFlightController()
        val offscreenRect = FlightRect(left = 48f, top = -400f, right = 384f, bottom = -10f)
        val clippedZero = FlightRect(left = 0f, top = 0f, right = 0f, bottom = 0f)
        val offscreenHandle = FakeAnchorHandle(
            AnchorBoundsSnapshot(unclipped = offscreenRect, clipped = clippedZero, viewport = viewport),
        )
        register(controller, ManaRoutes.HOME, "11", offscreenHandle)

        assertFalse(
            controller.prepareEnterFlight(ManaRoutes.HOME, "11", "url", null, reduceMotion = false),
        )
        assertNull(controller.activeFlight)
        assertFalse(offscreenHandle.hidden)

        // Valid enter followed by source scrolling offscreen before return -> pure fadeOut fallback.
        val visibleHome = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "12", visibleHome)
        register(controller, ManaRoutes.DETAIL, "12", detailHandle)
        assertTrue(
            controller.prepareEnterFlight(ManaRoutes.HOME, "12", "url", null, reduceMotion = false),
        )
        assertTrue(controller.onDetailAnchorPlaced("12") { visibleSnapshot(detailCoverRect) })
        controller.finishFlight(requireNotNull(controller.activeFlight).generation)

        visibleHome.bounds = AnchorBoundsSnapshot(
            unclipped = offscreenRect,
            clipped = clippedZero,
            viewport = viewport,
        )
        assertTrue(controller.prepareReturnFlight(ManaRoutes.HOME, reduceMotion = false))
        assertFalse(controller.tryStartPendingReturn())
        assertNull(controller.activeFlight)
        assertFalse(visibleHome.hidden)
        assertFalse(detailHandle.hidden)
    }

    @Test
    fun reducedMotionSkipsFlightAndRestoresActiveHandles() {
        val controller = BangumiCoverFlightController()
        val homeHandle = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "5", homeHandle)
        register(controller, ManaRoutes.DETAIL, "5", detailHandle)

        assertFalse(
            controller.prepareEnterFlight(ManaRoutes.HOME, "5", "url", null, reduceMotion = true),
        )
        assertNull(controller.activeFlight)
        assertFalse(controller.hasPendingEnter("5"))

        assertTrue(
            controller.prepareEnterFlight(ManaRoutes.HOME, "5", "url", null, reduceMotion = false),
        )
        assertTrue(controller.onDetailAnchorPlaced("5") { visibleSnapshot(detailCoverRect) })
        assertTrue(homeHandle.hidden)
        assertFalse(controller.prepareReturnFlight(ManaRoutes.HOME, reduceMotion = true))
        assertNull(controller.activeFlight)
        assertFalse(homeHandle.hidden)
        assertFalse(detailHandle.hidden)
    }

    @Test
    fun unregisterAndCancelRestoreHiddenFlag() {
        val controller = BangumiCoverFlightController()
        val homeHandle = FakeAnchorHandle(visibleSnapshot(homeCoverRect))
        val detailHandle = FakeAnchorHandle(visibleSnapshot(detailCoverRect))
        register(controller, ManaRoutes.HOME, "8", homeHandle)
        register(controller, ManaRoutes.DETAIL, "8", detailHandle)

        assertTrue(
            controller.prepareEnterFlight(ManaRoutes.HOME, "8", "url", null, reduceMotion = false),
        )
        assertTrue(controller.onDetailAnchorPlaced("8") { visibleSnapshot(detailCoverRect) })
        assertTrue(homeHandle.hidden)
        assertTrue(detailHandle.hidden)

        // Detaching an anchor immediately clears its hidden state.
        controller.unregisterAnchor(
            CoverAnchorKey(ManaRoutes.HOME, ManaRoutes.sharedElementCoverKey("8")),
            homeHandle,
        )
        assertFalse(homeHandle.hidden)

        // Watchdog/cancel restores remaining detail anchor.
        controller.cancelAndRestore()
        assertNull(controller.activeFlight)
        assertNull(controller.pendingReturn)
        assertFalse(detailHandle.hidden)
    }

    @Test
    fun geometryHelpersInterpolateAndValidateVisibility() {
        val mid = interpolateFlightRect(homeCoverRect, detailCoverRect, 0.5f)
        assertEquals(45f, mid.left, 0.01f)
        assertEquals(645f, mid.top, 0.01f)
        assertEquals(homeCoverRect, interpolateFlightRect(homeCoverRect, detailCoverRect, -1f))
        assertEquals(detailCoverRect, interpolateFlightRect(homeCoverRect, detailCoverRect, 2f))

        assertTrue(isAnchorVisibleForFlight(homeCoverRect, homeCoverRect, viewport))
        val tinyClip = FlightRect(48f, 600f, 50f, 602f)
        assertFalse(isAnchorVisibleForFlight(homeCoverRect, tinyClip, viewport))
        assertFalse(
            isAnchorVisibleForFlight(
                FlightRect(0f, 0f, 0f, 100f),
                FlightRect(0f, 0f, 0f, 100f),
                viewport,
            ),
        )
    }
}
