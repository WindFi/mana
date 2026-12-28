package me.sunzheng.mana.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [ManaImageShimmerController], verifying `<150ms` cache hits trigger zero
 * state transitions and `>150ms` slow loads show, fade out, cancel, and clean up properly.
 */
class ManaImageShimmerControllerTest {

    private class FakeScheduler : ShimmerDelayScheduler {
        data class Entry(
            val delayMs: Long,
            val action: () -> Unit,
            var cancelled: Boolean = false,
            var executed: Boolean = false,
        )

        val entries = mutableListOf<Entry>()

        override fun schedule(delayMs: Long, action: () -> Unit): ShimmerCancellable {
            val entry = Entry(delayMs = delayMs, action = action)
            entries += entry
            return ShimmerCancellable { entry.cancelled = true }
        }

        fun fireLast() {
            val entry = entries.last()
            if (!entry.cancelled) {
                entry.executed = true
                entry.action()
            }
        }
    }

    @Test
    fun fastLoadUnder150msNeverChangesShimmerStateAndCancelsTimer() {
        val scheduler = FakeScheduler()
        val controller = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler)
        controller.onRemembered()
        controller.updateConfig(enabled = true)

        assertEquals(ShimmerState.IDLE, controller.shimmerState)

        controller.onLoading()
        assertEquals(1, scheduler.entries.size)
        assertEquals(150L, scheduler.entries[0].delayMs)
        assertEquals(ShimmerState.IDLE, controller.shimmerState)

        controller.onFinished()
        assertTrue(scheduler.entries[0].cancelled)
        assertEquals(ShimmerState.IDLE, controller.shimmerState)

        scheduler.fireLast()
        assertFalse(scheduler.entries[0].executed)
        assertEquals(ShimmerState.IDLE, controller.shimmerState)
    }

    @Test
    fun slowLoadPast150msShowsShimmerFadesOutAndUnmounts() {
        val scheduler = FakeScheduler()
        val controller = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler)
        controller.onRemembered()
        controller.updateConfig(enabled = true)

        controller.onLoading()
        // Duplicate loading callback must not schedule a second timer.
        controller.onLoading()
        assertEquals(1, scheduler.entries.size)

        scheduler.fireLast()
        assertEquals(ShimmerState.SHOWING, controller.shimmerState)

        controller.onFinished()
        assertEquals(ShimmerState.HIDING, controller.shimmerState)

        controller.onFadedOut()
        assertEquals(ShimmerState.IDLE, controller.shimmerState)
    }

    @Test
    fun reloadingWhileHidingReturnsDirectlyToShowing() {
        val scheduler = FakeScheduler()
        val controller = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler)
        controller.onRemembered()
        controller.updateConfig(enabled = true)

        controller.onLoading()
        scheduler.fireLast()
        controller.onFinished()
        assertEquals(ShimmerState.HIDING, controller.shimmerState)

        controller.onLoading()
        assertEquals(ShimmerState.SHOWING, controller.shimmerState)
        assertEquals(1, scheduler.entries.size)
    }

    @Test
    fun onErrorCancelsPendingAndResetsActiveShimmerImmediately() {
        val scheduler = FakeScheduler()
        val controller = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler)
        controller.onRemembered()
        controller.updateConfig(enabled = true)

        controller.onLoading()
        controller.onError()
        assertTrue(scheduler.entries[0].cancelled)
        assertEquals(ShimmerState.IDLE, controller.shimmerState)

        controller.onLoading()
        scheduler.fireLast()
        assertEquals(ShimmerState.SHOWING, controller.shimmerState)
        controller.onError()
        assertEquals(ShimmerState.IDLE, controller.shimmerState)
    }

    @Test
    fun onForgottenAndOnAbandonedCancelPendingTimerAndIgnoreCallbacks() {
        val scheduler1 = FakeScheduler()
        val forgotten = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler1)
        forgotten.onRemembered()
        forgotten.updateConfig(enabled = true)
        forgotten.onLoading()
        forgotten.onForgotten()
        assertTrue(scheduler1.entries[0].cancelled)
        forgotten.onLoading()
        assertEquals(1, scheduler1.entries.size)
        assertEquals(ShimmerState.IDLE, forgotten.shimmerState)

        val scheduler2 = FakeScheduler()
        val abandoned = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler2)
        abandoned.updateConfig(enabled = true)
        abandoned.onLoading()
        abandoned.onAbandoned()
        assertTrue(scheduler2.entries[0].cancelled)
        assertEquals(ShimmerState.IDLE, abandoned.shimmerState)
    }

    @Test
    fun disablingConfigCancelsPendingAndResetsShowingState() {
        val scheduler = FakeScheduler()
        val controller = ManaImageShimmerController(delayMs = 150L, scheduler = scheduler)
        controller.onRemembered()
        controller.updateConfig(enabled = false)
        controller.onLoading()
        assertEquals(0, scheduler.entries.size)

        controller.updateConfig(enabled = true)
        controller.onLoading()
        scheduler.fireLast()
        assertEquals(ShimmerState.SHOWING, controller.shimmerState)

        controller.updateConfig(enabled = false)
        assertEquals(ShimmerState.IDLE, controller.shimmerState)
    }
}
