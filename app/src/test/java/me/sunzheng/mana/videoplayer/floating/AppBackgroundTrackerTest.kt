package me.sunzheng.mana.videoplayer.floating

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppBackgroundTrackerTest {

    private val bangumiUuid = "11111111-1111-4111-8111-111111111111"
    private val episodeUuid1 = "22222222-2222-4222-8222-222222222222"
    private val episodeUuid2 = "33333333-3333-4333-8333-333333333333"

    @Before
    fun setUp() {
        AppBackgroundTracker.resetForTest()
    }

    @After
    fun tearDown() {
        AppBackgroundTracker.resetForTest()
    }

    @Test
    fun stateMachine_multiActivitySwitch_transitionsOnlyWhenCountHitsZero() {
        val sm = AppVisibilityStateMachine()

        assertEquals(VisibilityTransition.NONE, sm.onActivityStarted())
        assertEquals(1, sm.startedCount)
        assertFalse(sm.isAppInBackground)

        // Second Activity starts before first Activity stops
        assertEquals(VisibilityTransition.NONE, sm.onActivityStarted())
        assertEquals(2, sm.startedCount)

        // First Activity stops while second remains visible
        assertEquals(
            VisibilityTransition.NONE,
            sm.onActivityStopped(
                isChangingConfigurations = false,
                isPlayerActivity = false,
                isActivityFinishing = false
            )
        )
        assertEquals(1, sm.startedCount)
        assertFalse(sm.isAppInBackground)

        // Second Activity stops -> app enters background
        assertEquals(
            VisibilityTransition.ENTERED_BACKGROUND,
            sm.onActivityStopped(
                isChangingConfigurations = false,
                isPlayerActivity = true,
                isActivityFinishing = false
            )
        )
        assertEquals(0, sm.startedCount)
        assertTrue(sm.isAppInBackground)

        // Repeated stop at 0 stays bounded and does not double-fire
        assertEquals(
            VisibilityTransition.NONE,
            sm.onActivityStopped(
                isChangingConfigurations = false,
                isPlayerActivity = false,
                isActivityFinishing = false
            )
        )
        assertEquals(0, sm.startedCount)

        // Return to foreground
        assertEquals(VisibilityTransition.ENTERED_FOREGROUND, sm.onActivityStarted())
        assertEquals(1, sm.startedCount)
        assertFalse(sm.isAppInBackground)
    }

    @Test
    fun stateMachine_configurationChange_doesNotEnterBackgroundOrDriftCounter() {
        val sm = AppVisibilityStateMachine()

        sm.onActivityStarted()
        assertEquals(1, sm.startedCount)

        // Old instance stops due to rotation
        assertEquals(
            VisibilityTransition.NONE,
            sm.onActivityStopped(
                isChangingConfigurations = true,
                isPlayerActivity = true,
                isActivityFinishing = false
            )
        )
        assertEquals(0, sm.startedCount)
        assertFalse(sm.isAppInBackground)

        // Recreated instance starts -> counter returns cleanly to 1
        assertEquals(VisibilityTransition.NONE, sm.onActivityStarted())
        assertEquals(1, sm.startedCount)
        assertFalse(sm.isAppInBackground)

        // Subsequent real background transition still works accurately
        assertEquals(
            VisibilityTransition.ENTERED_BACKGROUND,
            sm.onActivityStopped(
                isChangingConfigurations = false,
                isPlayerActivity = true,
                isActivityFinishing = false
            )
        )
        assertEquals(0, sm.startedCount)
        assertTrue(sm.isAppInBackground)
    }

    @Test
    fun stateMachine_playerFinishingAndNextEpisodeActive_resetsFinishingFlag() {
        val sm = AppVisibilityStateMachine()
        val firstEpisode = PlaybackSessionSnapshot(bangumiUuid, episodeUuid1, 0)
        val secondEpisode = PlaybackSessionSnapshot(bangumiUuid, episodeUuid2, 1)

        assertTrue(sm.onPlayerSessionActive(firstEpisode))
        assertEquals(firstEpisode, sm.activeSessionSnapshot)
        assertFalse(sm.isPlayerFinishing)

        // Non-player Activity finishing does not mark player finishing
        sm.onActivityStarted()
        sm.onActivityStopped(
            isChangingConfigurations = false,
            isPlayerActivity = false,
            isActivityFinishing = true
        )
        assertFalse(sm.isPlayerFinishing)

        // Player Activity finishing automatically sets isPlayerFinishing = true
        sm.onActivityStarted()
        sm.onActivityStopped(
            isChangingConfigurations = false,
            isPlayerActivity = true,
            isActivityFinishing = true
        )
        assertTrue(sm.isPlayerFinishing)

        // Entering a new episode resets isPlayerFinishing so future mini windows are not locked out
        assertTrue(sm.onPlayerSessionActive(secondEpisode))
        assertEquals(secondEpisode, sm.activeSessionSnapshot)
        assertFalse(sm.isPlayerFinishing)
    }

    @Test
    fun stateMachine_closedByUserFlag_resetsOnForegroundAndSessionClear() {
        val sm = AppVisibilityStateMachine()
        sm.onActivityStarted()
        sm.onActivityStopped(
            isChangingConfigurations = false,
            isPlayerActivity = true,
            isActivityFinishing = false
        )
        assertTrue(sm.isAppInBackground)

        sm.markClosedByUserInCurrentBackground()
        assertTrue(sm.isClosedByUserInBackground)

        assertEquals(VisibilityTransition.ENTERED_FOREGROUND, sm.onActivityStarted())
        assertFalse(sm.isClosedByUserInBackground)

        sm.markClosedByUserInCurrentBackground()
        sm.onPlayerSessionFinishing()
        sm.onPlayerSessionCleared()
        assertNull(sm.activeSessionSnapshot)
        assertFalse(sm.isPlayerFinishing)
        assertFalse(sm.isClosedByUserInBackground)
    }

    @Test
    fun tracker_pureStateCallbacks_notifiesSnapshotChangesAndReleaseRequest() {
        val snapshots = mutableListOf<PlaybackSessionSnapshot?>()
        var releaseCount = 0
        val listener = object : AppVisibilityListener {
            override fun onAppEnteredBackground() = Unit

            override fun onAppEnteredForeground() = Unit

            override fun onPlayerSessionSnapshotChanged(snapshot: PlaybackSessionSnapshot?) {
                snapshots.add(snapshot)
            }

            override fun onPlayerSessionReleaseRequested() {
                releaseCount += 1
            }
        }
        AppBackgroundTracker.registerVisibilityListener(listener)

        // Invalid snapshot is rejected without mutating state or notifying listeners
        AppBackgroundTracker.onPlayerSessionActive(PlaybackSessionSnapshot("bad", "bad", 0))
        assertNull(AppBackgroundTracker.activeSessionSnapshot)
        assertTrue(snapshots.isEmpty())

        // Valid snapshot notifies listener and resets finishing flag
        AppBackgroundTracker.onPlayerSessionFinishing()
        assertTrue(AppBackgroundTracker.isPlayerFinishing)

        val validSnapshot = PlaybackSessionSnapshot(bangumiUuid, episodeUuid1, 2)
        AppBackgroundTracker.onPlayerSessionActive(validSnapshot)
        assertEquals(validSnapshot, AppBackgroundTracker.activeSessionSnapshot)
        assertFalse(AppBackgroundTracker.isPlayerFinishing)
        assertEquals(listOf<PlaybackSessionSnapshot?>(validSnapshot), snapshots)

        // Request release clears session, emits null snapshot, and triggers release callback
        AppBackgroundTracker.markClosedByUserInCurrentBackground()
        assertTrue(AppBackgroundTracker.isClosedByUserInBackground)
        AppBackgroundTracker.requestPlayerSessionRelease()
        assertNull(AppBackgroundTracker.activeSessionSnapshot)
        assertFalse(AppBackgroundTracker.isPlayerFinishing)
        assertFalse(AppBackgroundTracker.isClosedByUserInBackground)
        assertEquals(listOf(validSnapshot, null), snapshots)
        assertEquals(1, releaseCount)

        // Unregistered listener receives no further callbacks
        AppBackgroundTracker.unregisterVisibilityListener(listener)
        AppBackgroundTracker.onPlayerSessionActive(PlaybackSessionSnapshot(bangumiUuid, episodeUuid2, 3))
        assertEquals(2, snapshots.size)
    }
}
