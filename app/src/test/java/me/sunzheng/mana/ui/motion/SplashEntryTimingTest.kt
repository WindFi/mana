package me.sunzheng.mana.ui.motion

import me.sunzheng.mana.SPLASH_EXIT_WATCHDOG_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashEntryTimingTest {

    @Test
    fun entryConstants_matchLockedE3BalancedStaggerSpec() {
        assertEquals(8L, SPLASH_LETTER_M_DELAY_MS)
        assertEquals(64L, SPLASH_LETTER_A_DELAY_MS)
        assertEquals(120L, SPLASH_RULE_DELAY_MS)
        assertEquals(120, SPLASH_LETTER_ALPHA_DURATION_MS)
        assertEquals(220, SPLASH_LETTER_TRANSLATE_DURATION_MS)
        assertEquals(320L, SPLASH_LETTER_SCALE_WINDOW_MS)
        assertEquals(220, SPLASH_RULE_WIDTH_DURATION_MS)
        assertEquals(80, SPLASH_RULE_ALPHA_DURATION_MS)
        assertEquals(16f, SPLASH_LETTER_INITIAL_TRANSLATE_Y_DP, 0.0001f)
        assertEquals(0.86f, SPLASH_LETTER_INITIAL_SCALE, 0.0001f)
    }

    @Test
    fun derivedEntryMilestones_completeBeforeLockupHold() {
        val staggerMs = SPLASH_LETTER_A_DELAY_MS - SPLASH_LETTER_M_DELAY_MS
        assertEquals(56L, staggerMs)

        val letterMAlphaEndMs = SPLASH_LETTER_M_DELAY_MS + SPLASH_LETTER_ALPHA_DURATION_MS
        val letterMTranslateEndMs = SPLASH_LETTER_M_DELAY_MS + SPLASH_LETTER_TRANSLATE_DURATION_MS
        val letterMScaleEndMs = SPLASH_LETTER_M_DELAY_MS + SPLASH_LETTER_SCALE_WINDOW_MS
        assertEquals(128L, letterMAlphaEndMs)
        assertEquals(228L, letterMTranslateEndMs)
        assertEquals(328L, letterMScaleEndMs)

        val letterAAlphaEndMs = SPLASH_LETTER_A_DELAY_MS + SPLASH_LETTER_ALPHA_DURATION_MS
        val letterATranslateEndMs = SPLASH_LETTER_A_DELAY_MS + SPLASH_LETTER_TRANSLATE_DURATION_MS
        val letterAScaleEndMs = SPLASH_LETTER_A_DELAY_MS + SPLASH_LETTER_SCALE_WINDOW_MS
        assertEquals(184L, letterAAlphaEndMs)
        assertEquals(284L, letterATranslateEndMs)
        assertEquals(384L, letterAScaleEndMs)

        val ruleAlphaEndMs = SPLASH_RULE_DELAY_MS + SPLASH_RULE_ALPHA_DURATION_MS
        val ruleWidthEndMs = SPLASH_RULE_DELAY_MS + SPLASH_RULE_WIDTH_DURATION_MS
        assertEquals(200L, ruleAlphaEndMs)
        assertEquals(340L, ruleWidthEndMs)

        val entryCompleteMs = maxOf(
            letterMAlphaEndMs,
            letterMTranslateEndMs,
            letterMScaleEndMs,
            letterAAlphaEndMs,
            letterATranslateEndMs,
            letterAScaleEndMs,
            ruleAlphaEndMs,
            ruleWidthEndMs,
        )
        assertEquals(384L, entryCompleteMs)
        assertTrue(entryCompleteMs < SPLASH_LOCKUP_HOLD_MS)
        assertEquals(256L, SPLASH_LOCKUP_HOLD_MS - entryCompleteMs)
    }

    @Test
    fun firstFrameAt60Hz_showsLetterMAboveHalfAlphaWhilePreservingStagger() {
        val frame0Ms = 0f
        assertTrue(frame0Ms < SPLASH_LETTER_M_DELAY_MS)

        val frame1Ms = 16.67f
        assertTrue(frame1Ms > SPLASH_LETTER_M_DELAY_MS)
        assertTrue(frame1Ms < SPLASH_LETTER_A_DELAY_MS)
        assertTrue(frame1Ms < SPLASH_RULE_DELAY_MS)

        val letterMFraction = (frame1Ms - SPLASH_LETTER_M_DELAY_MS) / SPLASH_LETTER_ALPHA_DURATION_MS
        val letterMAlpha = ManaMotionSpec.EmphasizedDecelerate.transform(letterMFraction)
        assertTrue("Expected 60Hz frame 1 M alpha > 0.50, got $letterMAlpha", letterMAlpha > 0.50f)
        assertEquals(0.54f, letterMAlpha, 0.02f)
    }

    @Test
    fun lockupExitReducedMotionWatchdogAndCurves_remainUnchanged() {
        assertEquals(640L, SPLASH_LOCKUP_HOLD_MS)
        assertEquals(140, SPLASH_EXIT_RULE_WIDTH_DURATION_MS)
        assertEquals(120, SPLASH_EXIT_RULE_ALPHA_DURATION_MS)
        assertEquals(160, SPLASH_EXIT_LOGO_ALPHA_DURATION_MS)
        assertEquals(200, SPLASH_EXIT_LOGO_SCALE_DURATION_MS)
        assertEquals(80L, SPLASH_EXIT_BG_DELAY_MS)
        assertEquals(180, SPLASH_EXIT_BG_DURATION_MS)

        val exitDurationMs = maxOf(
            SPLASH_EXIT_RULE_WIDTH_DURATION_MS.toLong(),
            SPLASH_EXIT_RULE_ALPHA_DURATION_MS.toLong(),
            SPLASH_EXIT_LOGO_ALPHA_DURATION_MS.toLong(),
            SPLASH_EXIT_LOGO_SCALE_DURATION_MS.toLong(),
            SPLASH_EXIT_BG_DELAY_MS + SPLASH_EXIT_BG_DURATION_MS,
        )
        assertEquals(260L, exitDurationMs)
        assertEquals(720L, SPLASH_LOCKUP_HOLD_MS + SPLASH_EXIT_BG_DELAY_MS)
        assertEquals(900L, SPLASH_LOCKUP_HOLD_MS + exitDurationMs)

        assertEquals(120L, SPLASH_REDUCED_MOTION_HOLD_MS)
        assertEquals(150L, SPLASH_EXIT_WATCHDOG_MS)

        assertEquals(0.92f, DEFAULT_SPLASH_RULE_ALPHA, 0.0001f)
        assertTrue(DEFAULT_SPLASH_LIGHT_SYSTEM_BAR_ICONS)
        assertEquals(112f, SPLASH_RULE_WIDTH_DP, 0.0001f)
        assertEquals(3f, SPLASH_RULE_HEIGHT_DP, 0.0001f)
        assertEquals(1.5f, SPLASH_RULE_CORNER_RADIUS_DP, 0.0001f)
        assertEquals(46f, SPLASH_RULE_OFFSET_Y_DP, 0.0001f)
        assertEquals(1.06f, SPLASH_EXIT_TARGET_SCALE, 0.0001f)

        val wordmarkSpring = ManaMotionSpec.spatialWordmark<Float>()
        assertEquals(0.62f, wordmarkSpring.dampingRatio, 0.0001f)
        assertEquals(700f, wordmarkSpring.stiffness, 0.0001f)
    }
}
