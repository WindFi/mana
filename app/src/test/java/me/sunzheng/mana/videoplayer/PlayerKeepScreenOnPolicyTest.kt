package me.sunzheng.mana.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerKeepScreenOnPolicyTest {

    @Test
    fun shouldKeepScreenOn_onlyWhenStartedAliveAndPlayingOrActivelyBuffering() {
        assertTrue(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = true,
                isBuffering = false,
                playWhenReady = true,
            )
        )
        assertTrue(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = true,
                playWhenReady = true,
            )
        )
        assertTrue(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = true,
                playWhenReady = false,
                awaitingInitialAutoPlay = true,
            )
        )
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = false,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = true,
                isBuffering = false,
                playWhenReady = true,
            )
        )
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = false,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = true,
                playWhenReady = true,
            )
        )
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = true,
                isDestroyed = false,
                isPlaying = true,
                isBuffering = false,
                playWhenReady = true,
            )
        )
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = true,
                isPlaying = true,
                isBuffering = false,
                playWhenReady = true,
            )
        )
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = true,
                isDestroyed = true,
                isPlaying = true,
                isBuffering = false,
                playWhenReady = true,
            )
        )
    }

    @Test
    fun shouldKeepScreenOn_allowsSleepWhenPausedIdleOrEnded() {
        // Paused (STATE_READY, playWhenReady = false)
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = false,
                playWhenReady = false,
            )
        )
        // Paused during buffering (after initial auto-play already happened)
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = true,
                playWhenReady = false,
                awaitingInitialAutoPlay = false,
            )
        )
        // Idle or ended with playWhenReady = true
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = false,
                playWhenReady = true,
            )
        )
        // Idle before initial auto-play (not buffering yet)
        assertFalse(
            PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                isHostStarted = true,
                isFinishing = false,
                isDestroyed = false,
                isPlaying = false,
                isBuffering = false,
                playWhenReady = false,
                awaitingInitialAutoPlay = true,
            )
        )
    }

    @Test
    fun applyKeepScreenOnFlag_setsFlagWithoutClobberingOtherFlags() {
        val existingFlags = 0x00000400 or 0x01000000
        val updated = PlayerKeepScreenOnPolicy.applyKeepScreenOnFlag(
            currentFlags = existingFlags,
            keepScreenOn = true,
        )
        assertEquals(existingFlags or PlayerKeepScreenOnPolicy.FLAG_KEEP_SCREEN_ON, updated)
    }

    @Test
    fun applyKeepScreenOnFlag_clearsOnlyKeepScreenOnFlag() {
        val existingFlags = 0x00000400 or PlayerKeepScreenOnPolicy.FLAG_KEEP_SCREEN_ON
        val updated = PlayerKeepScreenOnPolicy.applyKeepScreenOnFlag(
            currentFlags = existingFlags,
            keepScreenOn = false,
        )
        assertEquals(0x00000400, updated)
    }

    @Test
    fun applyKeepScreenOnFlag_isIdempotent() {
        val withFlag = 0x00000400 or PlayerKeepScreenOnPolicy.FLAG_KEEP_SCREEN_ON
        assertEquals(
            withFlag,
            PlayerKeepScreenOnPolicy.applyKeepScreenOnFlag(withFlag, keepScreenOn = true),
        )
        val withoutFlag = 0x00000400
        assertEquals(
            withoutFlag,
            PlayerKeepScreenOnPolicy.applyKeepScreenOnFlag(withoutFlag, keepScreenOn = false),
        )
    }
}
