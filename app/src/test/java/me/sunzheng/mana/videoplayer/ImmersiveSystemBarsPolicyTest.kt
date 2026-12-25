package me.sunzheng.mana.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [ImmersiveSystemBarsPolicy].
 */
class ImmersiveSystemBarsPolicyTest {

    @Test
    fun `strategyForSdk routes API 24 to 29 including Android 8 to legacy flags`() {
        listOf(24, 25, 26, 27, 28, 29).forEach { sdk ->
            assertEquals(
                "Expected legacy strategy on API $sdk",
                ImmersiveSystemBarsStrategy.LEGACY_SYSTEM_UI_FLAGS,
                ImmersiveSystemBarsPolicy.strategyForSdk(sdk),
            )
            assertFalse(
                "Expected usesWindowInsetsController=false on API $sdk",
                ImmersiveSystemBarsPolicy.usesWindowInsetsController(sdk),
            )
        }
    }

    @Test
    fun `strategyForSdk routes API 30 and above to WindowInsetsController`() {
        listOf(30, 31, 33, 35, 36).forEach { sdk ->
            assertEquals(
                "Expected WindowInsetsController strategy on API $sdk",
                ImmersiveSystemBarsStrategy.WINDOW_INSETS_CONTROLLER,
                ImmersiveSystemBarsPolicy.strategyForSdk(sdk),
            )
            assertTrue(
                "Expected usesWindowInsetsController=true on API $sdk",
                ImmersiveSystemBarsPolicy.usesWindowInsetsController(sdk),
            )
        }
    }

    @Test
    fun `immersiveLegacyFlags includes all sticky fullscreen and navigation flags`() {
        val flags = ImmersiveSystemBarsPolicy.immersiveLegacyFlags()

        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_HIDE_NAVIGATION) != 0)
        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_FULLSCREEN) != 0)
        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_LAYOUT_STABLE) != 0)
        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_LAYOUT_HIDE_NAVIGATION) != 0)
        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_LAYOUT_FULLSCREEN) != 0)
        assertTrue((flags and ImmersiveSystemBarsPolicy.FLAG_IMMERSIVE_STICKY) != 0)
        assertEquals(0x00001706, flags)
    }

    @Test
    fun `isWindowAlive requires neither finishing nor destroyed`() {
        assertTrue(ImmersiveSystemBarsPolicy.isWindowAlive(isFinishing = false, isDestroyed = false))
        assertFalse(ImmersiveSystemBarsPolicy.isWindowAlive(isFinishing = true, isDestroyed = false))
        assertFalse(ImmersiveSystemBarsPolicy.isWindowAlive(isFinishing = false, isDestroyed = true))
        assertFalse(ImmersiveSystemBarsPolicy.isWindowAlive(isFinishing = true, isDestroyed = true))
    }

    @Test
    fun `shouldApplyImmersive requires focus and non-finishing non-destroyed window`() {
        assertTrue(
            ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = false,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = true,
                isFinishing = true,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = true,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = true,
                isFinishing = true,
                isDestroyed = true,
            ),
        )
    }

    @Test
    fun `needsLegacyReapply is false when both fullscreen and hide navigation flags remain set`() {
        val fullFlags = ImmersiveSystemBarsPolicy.immersiveLegacyFlags()
        assertFalse(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = fullFlags,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = ImmersiveSystemBarsPolicy.LEGACY_REQUIRED_HIDDEN_MASK,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
    }

    @Test
    fun `needsLegacyReapply triggers when either fullscreen or hide navigation flag is lost`() {
        val fullFlags = ImmersiveSystemBarsPolicy.immersiveLegacyFlags()
        val missingHideNav = fullFlags and ImmersiveSystemBarsPolicy.FLAG_HIDE_NAVIGATION.inv()
        val missingFullscreen = fullFlags and ImmersiveSystemBarsPolicy.FLAG_FULLSCREEN.inv()
        val layoutOnly =
            ImmersiveSystemBarsPolicy.FLAG_LAYOUT_STABLE or
                ImmersiveSystemBarsPolicy.FLAG_LAYOUT_HIDE_NAVIGATION or
                ImmersiveSystemBarsPolicy.FLAG_LAYOUT_FULLSCREEN

        assertTrue(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = missingHideNav,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertTrue(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = missingFullscreen,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertTrue(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = layoutOnly,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertTrue(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = 0,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
    }

    @Test
    fun `needsLegacyReapply respects window focus and lifecycle guards even when flags are lost`() {
        assertFalse(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = 0,
                hasWindowFocus = false,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = 0,
                hasWindowFocus = true,
                isFinishing = true,
                isDestroyed = false,
            ),
        )
        assertFalse(
            ImmersiveSystemBarsPolicy.needsLegacyReapply(
                systemUiVisibility = 0,
                hasWindowFocus = true,
                isFinishing = false,
                isDestroyed = true,
            ),
        )
    }
}
