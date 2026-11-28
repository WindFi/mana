package me.sunzheng.mana.videoplayer.floating

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingMiniPlayerPolicyTest {

    private fun baseInput(
        isBackgroundPlaybackEnabled: Boolean = true,
        isFloatingWindowSwitchEnabled: Boolean = true,
        canDrawOverlays: Boolean = true,
        isAppInBackground: Boolean = true,
        hasActivePlayerSession: Boolean = true,
        isActivityFinishing: Boolean = false,
        isChangingConfigurations: Boolean = false,
        closedByUserInCurrentBackground: Boolean = false,
        hasMediaItem: Boolean = true,
        playWhenReady: Boolean = true,
        playbackState: Int = Player.STATE_READY
    ): EnterDecisionInput {
        return EnterDecisionInput(
            isBackgroundPlaybackEnabled = isBackgroundPlaybackEnabled,
            isFloatingWindowSwitchEnabled = isFloatingWindowSwitchEnabled,
            canDrawOverlays = canDrawOverlays,
            isAppInBackground = isAppInBackground,
            hasActivePlayerSession = hasActivePlayerSession,
            isActivityFinishing = isActivityFinishing,
            isChangingConfigurations = isChangingConfigurations,
            closedByUserInCurrentBackground = closedByUserInCurrentBackground,
            hasMediaItem = hasMediaItem,
            playWhenReady = playWhenReady,
            playbackState = playbackState
        )
    }

    @Test
    fun evaluateEnter_switchCombinations_onlyBothEnabledCanEnter() {
        assertEquals(
            EnterDecision.ENTER_MINI_WINDOW,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(isBackgroundPlaybackEnabled = true, isFloatingWindowSwitchEnabled = true)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(isBackgroundPlaybackEnabled = true, isFloatingWindowSwitchEnabled = false)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(isBackgroundPlaybackEnabled = false, isFloatingWindowSwitchEnabled = true)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(isBackgroundPlaybackEnabled = false, isFloatingWindowSwitchEnabled = false)
            )
        )
    }

    @Test
    fun evaluateEnter_overlayPermissionMissing_fallsBackToBackgroundAudio() {
        assertEquals(
            EnterDecision.FALLBACK_BACKGROUND_AUDIO_NO_PERMISSION,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(canDrawOverlays = false))
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(isFloatingWindowSwitchEnabled = false, canDrawOverlays = false)
            )
        )
    }

    @Test
    fun evaluateEnter_playbackStates_allowsReadyAndBufferingWhenPlayWhenReadyTrue() {
        assertEquals(
            EnterDecision.ENTER_MINI_WINDOW,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = true, playbackState = Player.STATE_READY)
            )
        )
        assertEquals(
            EnterDecision.ENTER_MINI_WINDOW,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = true, playbackState = Player.STATE_BUFFERING)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = false, playbackState = Player.STATE_READY)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = false, playbackState = Player.STATE_BUFFERING)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = true, playbackState = Player.STATE_ENDED)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(
                baseInput(playWhenReady = true, playbackState = Player.STATE_IDLE)
            )
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(hasMediaItem = false))
        )
    }

    @Test
    fun evaluateEnter_lifecycleAndUserCloseGuards_preventUnintendedMiniWindow() {
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(isAppInBackground = false))
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(hasActivePlayerSession = false))
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(isActivityFinishing = true))
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(isChangingConfigurations = true))
        )
        assertEquals(
            EnterDecision.DO_NOT_ENTER,
            FloatingMiniPlayerPolicy.evaluateEnter(baseInput(closedByUserInCurrentBackground = true))
        )
    }
}
