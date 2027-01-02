package me.sunzheng.mana.videoplayer.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FloatingWindowResizeMathTest {

    @Test
    fun computeResizeBounds_tabletLandscape16By9_matchesSpec2A() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        assertEquals(214, bounds.minWidthPx)
        assertEquals(1000, bounds.maxWidthPx)
        assertEquals(563, bounds.maxHeightPx)
        assertEquals(120, bounds.heightForWidth(bounds.minWidthPx))
        assertEquals(563, bounds.heightForWidth(bounds.maxWidthPx))
    }

    @Test
    fun computeResizeBounds_tabletPortrait16By9_matchesSpec2A() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 750, bottom = 1220)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        assertEquals(214, bounds.minWidthPx)
        assertEquals(638, bounds.maxWidthPx)
        assertEquals(120, bounds.heightForWidth(bounds.minWidthPx))
        assertEquals(359, bounds.heightForWidth(bounds.maxWidthPx))
    }

    @Test
    fun computeResizeBounds_phonePortrait16By9_matchesSpec2A() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 393, bottom = 800)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        assertEquals(214, bounds.minWidthPx)
        assertEquals(334, bounds.maxWidthPx)
        assertEquals(120, bounds.heightForWidth(bounds.minWidthPx))
        assertEquals(188, bounds.heightForWidth(bounds.maxWidthPx))
    }

    @Test
    fun computeResizeBounds_phoneLandscape16By9_matchesSpec2A() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 800, bottom = 360)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        assertEquals(214, bounds.minWidthPx)
        assertEquals(480, bounds.maxWidthPx)
        assertEquals(270, bounds.maxHeightPx)
        assertEquals(270, bounds.heightForWidth(bounds.maxWidthPx))
    }

    @Test
    fun computeResizeBounds_4By3_usesMinWidth160DpAndMinHeight120Dp() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1440,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 2f
        )
        assertEquals(320, bounds.minWidthPx)
        assertEquals(240, bounds.heightForWidth(bounds.minWidthPx))
        assertTrue(bounds.maxWidthPx <= (safeBounds.width * 0.85f).toInt() + 1)
    }

    @Test
    fun computeResizeBounds_ultraWide21By9_locksAspectAndRespectsMinHeight() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 2560, bottom = 1500)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 2560,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 2f
        )
        assertEquals(240, bounds.heightForWidth(bounds.minWidthPx))
        assertTrue(bounds.minWidthPx >= 320)
        val expectedRatio = 2560f / 1080f
        assertEquals(expectedRatio, bounds.aspectRatio, 0.001f)
    }

    @Test
    fun computeResizeBounds_portrait9By16_locksAspectAndMinWidth160Dp() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1080, bottom = 2200)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1080,
            videoHeight = 1920,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 3f
        )
        assertEquals(480, bounds.minWidthPx)
        assertEquals(853, bounds.heightForWidth(bounds.minWidthPx))
        assertEquals(9f / 16f, bounds.aspectRatio, 0.001f)
        assertTrue(bounds.heightForWidth(bounds.maxWidthPx) <= bounds.maxHeightPx)
    }

    @Test
    fun computeResizeBounds_extremeAspectRatios_clampedToSupportedRange() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val superWide = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 4000,
            videoHeight = 500,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        val superTall = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 500,
            videoHeight = 4000,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 1f
        )
        assertEquals(FloatingWindowCompat.MAX_ASPECT_RATIO, superWide.aspectRatio, 0.001f)
        assertEquals(FloatingWindowCompat.MIN_ASPECT_RATIO, superTall.aspectRatio, 0.001f)
    }

    @Test
    fun computeResizeBounds_zeroSafeBoundsAndInvalidDensity_fallsBackSafely() {
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 0,
            videoHeight = 0,
            pixelWidthHeightRatio = Float.NaN,
            safeBounds = SafeBounds(left = 0, top = 0, right = 0, bottom = 0),
            density = Float.NaN
        )
        assertTrue(bounds.minWidthPx >= 160)
        assertTrue(bounds.maxWidthPx >= bounds.minWidthPx)
        assertTrue(bounds.maxHeightPx >= 120)
        assertEquals(FloatingWindowCompat.DEFAULT_ASPECT_RATIO, bounds.aspectRatio, 0.001f)
    }

    @Test
    fun computeResizeBounds_tinySafeBounds_keepsMinLessOrEqualMax() {
        val tinyBounds = SafeBounds(left = 0, top = 0, right = 120, bottom = 90)
        val bounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = tinyBounds,
            density = 2f
        )
        assertTrue(bounds.minWidthPx >= 1)
        assertTrue(bounds.minWidthPx <= bounds.maxWidthPx)
    }

    @Test
    fun resolveWindowSize_nullOrInvalidScale_delegatesToCompatBaselineOnTabletAndPhone() {
        val tabletBounds = SafeBounds(left = 0, top = 0, right = 2560, bottom = 1500)
        val compatBaseline = FloatingWindowCompat.computeWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = tabletBounds,
            density = 2f
        )
        assertEquals(
            compatBaseline,
            FloatingWindowResizeMath.resolveWindowSize(1920, 1080, 1f, tabletBounds, 2f, null)
        )
        assertEquals(
            compatBaseline,
            FloatingWindowResizeMath.resolveWindowSize(1920, 1080, 1f, tabletBounds, 2f, Float.NaN)
        )
        assertEquals(
            compatBaseline,
            FloatingWindowResizeMath.resolveWindowSize(1920, 1080, 1f, tabletBounds, 2f, 0f)
        )
        assertEquals(
            compatBaseline,
            FloatingWindowResizeMath.resolveWindowSize(1920, 1080, 1f, tabletBounds, 2f, -2f)
        )
    }

    @Test
    fun resolveWindowSize_persistedScale_clampsNonDestructivelyAcrossRotation() {
        val landscapeTablet = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val portraitTablet = SafeBounds(left = 0, top = 0, right = 750, bottom = 1220)
        val persistedScale = 3.5f // 3.5 * 256dp = 896dp

        val landscapeSize = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = landscapeTablet,
            density = 1f,
            persistedScaleFactor = persistedScale
        )
        assertEquals(896, landscapeSize.widthPx)
        assertEquals(504, landscapeSize.heightPx)

        val portraitSize = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = portraitTablet,
            density = 1f,
            persistedScaleFactor = persistedScale
        )
        assertEquals(638, portraitSize.widthPx)
        assertEquals(359, portraitSize.heightPx)

        val restoredLandscape = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = landscapeTablet,
            density = 1f,
            persistedScaleFactor = persistedScale
        )
        assertEquals(landscapeSize, restoredLandscape)
    }

    @Test
    fun resolveWindowSize_portraitVideoWithPersistedScale_usesPortraitBaseWidth() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1080, bottom = 2200)
        val size = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = 1080,
            videoHeight = 1920,
            pixelWidthHeightRatio = 1f,
            safeBounds = safeBounds,
            density = 2f,
            persistedScaleFactor = 2.0f
        )
        // 168dp * 2 * 2.0 = 672px
        assertEquals(672, size.widthPx)
        assertEquals(1195, size.heightPx)
    }

    @Test
    fun computeHandleResizedGeometry_topRight_anchorsTopRightAndExpandsDownLeft() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 1008, y = 144)

        val enlarged = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.TOP_RIGHT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = -160f,
            deltaRawY = 90f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertTrue(enlarged.size.widthPx > startSize.widthPx)
        assertEquals(startPos.x + startSize.widthPx, enlarged.position.x + enlarged.size.widthPx)
        assertEquals(startPos.y, enlarged.position.y)
        assertEquals(
            resizeBounds.aspectRatio,
            enlarged.size.widthPx.toFloat() / enlarged.size.heightPx.toFloat(),
            0.02f
        )
    }

    @Test
    fun computeHandleResizedGeometry_bottomRight_anchorsBottomRightAndExpandsUpLeft() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 1008, y = 462)

        val enlarged = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.BOTTOM_RIGHT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = -160f,
            deltaRawY = -90f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertTrue(enlarged.size.widthPx > startSize.widthPx)
        assertEquals(startPos.x + startSize.widthPx, enlarged.position.x + enlarged.size.widthPx)
        assertEquals(startPos.y + startSize.heightPx, enlarged.position.y + enlarged.size.heightPx)
    }

    @Test
    fun computeHandleResizedGeometry_topLeft_anchorsTopLeftAndExpandsDownRight() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 16, y = 144)

        val enlarged = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.TOP_LEFT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = 160f,
            deltaRawY = 90f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertTrue(enlarged.size.widthPx > startSize.widthPx)
        assertEquals(startPos.x, enlarged.position.x)
        assertEquals(startPos.y, enlarged.position.y)
    }

    @Test
    fun computeHandleResizedGeometry_bottomLeft_anchorsBottomLeftAndExpandsUpRight() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 16, y = 462)

        val enlarged = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.BOTTOM_LEFT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = 160f,
            deltaRawY = -90f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertTrue(enlarged.size.widthPx > startSize.widthPx)
        assertEquals(startPos.x, enlarged.position.x)
        assertEquals(startPos.y + startSize.heightPx, enlarged.position.y + enlarged.size.heightPx)
    }

    @Test
    fun computeHandleResizedGeometry_horizontalOnlyDrag_growsMonotonically() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 1008, y = 144)

        var previousWidth = startSize.widthPx
        for (step in 1..5) {
            val result = FloatingWindowResizeMath.computeHandleResizedGeometry(
                corner = FloatingWindowCorner.TOP_RIGHT,
                startSize = startSize,
                startPosition = startPos,
                deltaRawX = -60f * step,
                deltaRawY = 0f,
                resizeBounds = resizeBounds,
                safeBounds = safeBounds
            )
            assertTrue(result.size.widthPx > previousWidth)
            previousWidth = result.size.widthPx
        }
    }

    @Test
    fun computeHandleResizedGeometry_overshootBeyondBounds_clampsSizeAndPosition() {
        val safeBounds = SafeBounds(left = 0, top = 50, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 1008, y = 144)

        val maxed = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.TOP_RIGHT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = -3000f,
            deltaRawY = 3000f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertEquals(resizeBounds.maxWidthPx, maxed.size.widthPx)
        assertEquals(resizeBounds.heightForWidth(resizeBounds.maxWidthPx), maxed.size.heightPx)
        assertTrue(maxed.position.x >= safeBounds.left)
        assertTrue(maxed.position.y >= safeBounds.top)
        assertTrue(maxed.position.x + maxed.size.widthPx <= safeBounds.right)
        assertTrue(maxed.position.y + maxed.size.heightPx <= safeBounds.bottom)

        val minned = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.TOP_RIGHT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = 3000f,
            deltaRawY = -3000f,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertEquals(resizeBounds.minWidthPx, minned.size.widthPx)
        assertEquals(resizeBounds.heightForWidth(resizeBounds.minWidthPx), minned.size.heightPx)
    }

    @Test
    fun computeHandleResizedGeometry_nonFiniteDelta_returnsClampedStartGeometry() {
        val safeBounds = SafeBounds(left = 0, top = 0, right = 1280, bottom = 750)
        val resizeBounds = FloatingWindowResizeMath.computeResizeBounds(1920, 1080, 1f, safeBounds, 1f)
        val startSize = WindowSize(256, 144)
        val startPos = WindowPosition(x = 1008, y = 144)

        val result = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = FloatingWindowCorner.TOP_RIGHT,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = Float.NaN,
            deltaRawY = Float.POSITIVE_INFINITY,
            resizeBounds = resizeBounds,
            safeBounds = safeBounds
        )
        assertEquals(startSize, result.size)
        assertEquals(startPos, result.position)
    }

    @Test
    fun sanitizePersistedScaleFactor_filtersInvalidAndClampsRange() {
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(null))
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(Float.NaN))
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(Float.POSITIVE_INFINITY))
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(Float.NEGATIVE_INFINITY))
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(0f))
        assertNull(FloatingWindowResizeMath.sanitizePersistedScaleFactor(-1.5f))
        assertEquals(
            FloatingWindowResizeMath.MIN_PERSISTED_SCALE,
            FloatingWindowResizeMath.sanitizePersistedScaleFactor(0.1f)
        )
        assertEquals(
            FloatingWindowResizeMath.MAX_PERSISTED_SCALE,
            FloatingWindowResizeMath.sanitizePersistedScaleFactor(10.0f)
        )
        assertEquals(2.25f, FloatingWindowResizeMath.sanitizePersistedScaleFactor(2.25f))
    }

    @Test
    fun computeScaleFactorFromWidth_roundTripsWithResolveWindowSize() {
        val tabletBounds = SafeBounds(left = 0, top = 0, right = 2560, bottom = 1500)
        val scale = FloatingWindowResizeMath.computeScaleFactorFromWidth(
            widthPx = 1024,
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            density = 2f
        )
        assertEquals(2.0f, scale, 0.001f)
        val restored = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = tabletBounds,
            density = 2f,
            persistedScaleFactor = scale
        )
        assertTrue(abs(restored.widthPx - 1024) <= 1)
    }

    @Test
    fun computeScaleFactorFromWidth_invalidWidth_fallsBackToDefaultScale() {
        val scale = FloatingWindowResizeMath.computeScaleFactorFromWidth(
            widthPx = 0,
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            density = 2f
        )
        assertEquals(FloatingWindowResizeMath.DEFAULT_WINDOW_SCALE, scale, 0.001f)
    }

    @Test
    fun resizeHandleSideAndMirror_matchesAllFourCorners() {
        assertTrue(FloatingWindowResizeMath.isResizeHandleOnLeft(FloatingWindowCorner.TOP_RIGHT))
        assertTrue(FloatingWindowResizeMath.isResizeHandleMirrored(FloatingWindowCorner.TOP_RIGHT))

        assertTrue(FloatingWindowResizeMath.isResizeHandleOnLeft(FloatingWindowCorner.BOTTOM_RIGHT))
        assertFalse(FloatingWindowResizeMath.isResizeHandleMirrored(FloatingWindowCorner.BOTTOM_RIGHT))

        assertFalse(FloatingWindowResizeMath.isResizeHandleOnLeft(FloatingWindowCorner.TOP_LEFT))
        assertFalse(FloatingWindowResizeMath.isResizeHandleMirrored(FloatingWindowCorner.TOP_LEFT))

        assertFalse(FloatingWindowResizeMath.isResizeHandleOnLeft(FloatingWindowCorner.BOTTOM_LEFT))
        assertTrue(FloatingWindowResizeMath.isResizeHandleMirrored(FloatingWindowCorner.BOTTOM_LEFT))
    }
}
