package me.sunzheng.mana.videoplayer.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FloatingWindowCompatTest {

    @Test
    fun resolveWindowLayoutType_api21To25_returnsTypePhone() {
        assertEquals(
            FloatingWindowCompat.TYPE_PHONE_LEGACY,
            FloatingWindowCompat.resolveWindowLayoutType(21)
        )
        assertEquals(
            FloatingWindowCompat.TYPE_PHONE_LEGACY,
            FloatingWindowCompat.resolveWindowLayoutType(25)
        )
    }

    @Test
    fun resolveWindowLayoutType_api26To36_returnsTypeApplicationOverlay() {
        assertEquals(
            FloatingWindowCompat.TYPE_APPLICATION_OVERLAY_MODERN,
            FloatingWindowCompat.resolveWindowLayoutType(26)
        )
        assertEquals(
            FloatingWindowCompat.TYPE_APPLICATION_OVERLAY_MODERN,
            FloatingWindowCompat.resolveWindowLayoutType(36)
        )
    }

    @Test
    fun resolvePendingIntentFlags_api21And22_omitsImmutableFlag() {
        assertEquals(
            FloatingWindowCompat.FLAG_UPDATE_CURRENT_COMPAT,
            FloatingWindowCompat.resolvePendingIntentFlags(21)
        )
        assertEquals(
            FloatingWindowCompat.FLAG_UPDATE_CURRENT_COMPAT,
            FloatingWindowCompat.resolvePendingIntentFlags(22)
        )
    }

    @Test
    fun resolvePendingIntentFlags_api23To36_includesImmutableFlag() {
        val expected = FloatingWindowCompat.FLAG_UPDATE_CURRENT_COMPAT or
            FloatingWindowCompat.FLAG_IMMUTABLE_COMPAT
        assertEquals(expected, FloatingWindowCompat.resolvePendingIntentFlags(23))
        assertEquals(expected, FloatingWindowCompat.resolvePendingIntentFlags(34))
        assertEquals(expected, FloatingWindowCompat.resolvePendingIntentFlags(36))
    }

    @Test
    fun computeWindowSize_standard16By9_returns256By144DpAtDensity3() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = FloatingWindowCompat.computeWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = portraitBounds,
            density = 3f
        )
        assertEquals(768, size.widthPx)
        assertEquals(432, size.heightPx)
    }

    @Test
    fun computeWindowSize_ultraWide21By9_respectsMinHeight120Dp() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = FloatingWindowCompat.computeWindowSize(
            videoWidth = 2560,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = portraitBounds,
            density = 3f
        )
        assertEquals(768, size.widthPx)
        assertEquals(360, size.heightPx)
    }

    @Test
    fun computeWindowSize_portrait9By16_usesPortraitBaseWidthAndRespectsBounds() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = FloatingWindowCompat.computeWindowSize(
            videoWidth = 1080,
            videoHeight = 1920,
            pixelWidthHeightRatio = 1f,
            safeBounds = portraitBounds,
            density = 3f
        )
        assertEquals(504, size.widthPx)
        assertEquals(896, size.heightPx)
        assertTrue(size.widthPx <= (portraitBounds.width * FloatingWindowCompat.MAX_WIDTH_SCREEN_FRACTION).toInt() + 1)
        assertTrue(size.heightPx <= (portraitBounds.height * FloatingWindowCompat.MAX_HEIGHT_SCREEN_FRACTION).toInt() + 1)
    }

    @Test
    fun computeWindowSize_zeroDimensions_fallsBackToDefault16By9() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = FloatingWindowCompat.computeWindowSize(
            videoWidth = 0,
            videoHeight = 0,
            pixelWidthHeightRatio = 1f,
            safeBounds = portraitBounds,
            density = 3f
        )
        assertEquals(768, size.widthPx)
        assertEquals(432, size.heightPx)
    }

    @Test
    fun computeWindowSize_smallSafeBounds_clampsWithinMaxScreenFractions() {
        val tinyBounds = SafeBounds(left = 0, top = 0, right = 400, bottom = 300)
        val size = FloatingWindowCompat.computeWindowSize(
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f,
            safeBounds = tinyBounds,
            density = 2f
        )
        assertTrue(size.widthPx <= 288)
        assertTrue(size.heightPx <= 144)
        assertTrue(size.widthPx > 0)
        assertTrue(size.heightPx > 0)
    }

    @Test
    fun computeFittedVideoSize_preservesAspectRatioFor16By9And21By9And9By16AndZero() {
        val fit16x9 = FloatingWindowCompat.computeFittedVideoSize(
            containerWidthPx = 768,
            containerHeightPx = 432,
            videoWidth = 1920,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f
        )
        assertEquals(WindowSize(768, 432), fit16x9)

        val fit21x9 = FloatingWindowCompat.computeFittedVideoSize(
            containerWidthPx = 768,
            containerHeightPx = 360,
            videoWidth = 2560,
            videoHeight = 1080,
            pixelWidthHeightRatio = 1f
        )
        assertEquals(768, fit21x9.widthPx)
        assertEquals(324, fit21x9.heightPx)

        val fit9x16 = FloatingWindowCompat.computeFittedVideoSize(
            containerWidthPx = 768,
            containerHeightPx = 432,
            videoWidth = 1080,
            videoHeight = 1920,
            pixelWidthHeightRatio = 1f
        )
        assertEquals(243, fit9x16.widthPx)
        assertEquals(432, fit9x16.heightPx)

        val fitZero = FloatingWindowCompat.computeFittedVideoSize(
            containerWidthPx = 768,
            containerHeightPx = 432,
            videoWidth = 0,
            videoHeight = 0,
            pixelWidthHeightRatio = 1f
        )
        assertEquals(WindowSize(768, 432), fitZero)
    }

    @Test
    fun clampPosition_keepsWindowStrictlyInsideAllFourSafeEdges() {
        val bounds = SafeBounds(left = 40, top = 100, right = 1040, bottom = 2200)
        val size = WindowSize(widthPx = 600, heightPx = 340)

        assertEquals(
            WindowPosition(40, 100),
            FloatingWindowCompat.clampPosition(-200, -50, size, bounds)
        )
        assertEquals(
            WindowPosition(440, 1860),
            FloatingWindowCompat.clampPosition(900, 2100, size, bounds)
        )
        assertEquals(
            WindowPosition(250, 900),
            FloatingWindowCompat.clampPosition(250, 900, size, bounds)
        )
    }

    @Test
    fun defaultInitialPosition_placesWindowAtTopRightInsideMovementBounds() {
        val bounds = SafeBounds(left = 0, top = 80, right = 1080, bottom = 2280)
        val size = WindowSize(widthPx = 600, heightPx = 340)
        val pos = FloatingWindowCompat.defaultInitialPosition(size, bounds, marginPx = 48)
        assertEquals(WindowPosition(432, 420), pos)
    }

    @Test
    fun computeMovementBounds_portrait_leavesOneWindowHeightTopAndBottomAndFullWidth() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = WindowSize(widthPx = 768, heightPx = 432)

        val movement = FloatingWindowCompat.computeMovementBounds(size, portraitBounds)
        assertEquals(0, movement.left)
        assertEquals(1080, movement.right)
        assertEquals(96 + 432, movement.top)
        assertEquals(2280 - 432, movement.bottom)
    }

    @Test
    fun computeMovementBounds_shortLandscapeScreen_scalesVerticalInsetGracefully() {
        val landscapeBounds = SafeBounds(left = 80, top = 0, right = 2320, bottom = 1080)
        val size = WindowSize(widthPx = 768, heightPx = 432)

        val movement = FloatingWindowCompat.computeMovementBounds(size, landscapeBounds)
        assertEquals(80, movement.left)
        assertEquals(2320, movement.right)
        assertEquals(216, movement.top)
        assertEquals(864, movement.bottom)
        assertTrue(movement.height > size.heightPx)
    }

    @Test
    fun resolveCornerPosition_returnsAllFourCornersWithinMovementBounds() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = WindowSize(widthPx = 768, heightPx = 432)
        val marginPx = 48

        assertEquals(
            WindowPosition(48, 528),
            FloatingWindowCompat.resolveCornerPosition(
                FloatingWindowCorner.TOP_LEFT,
                size,
                portraitBounds,
                marginPx
            )
        )
        assertEquals(
            WindowPosition(264, 528),
            FloatingWindowCompat.resolveCornerPosition(
                FloatingWindowCorner.TOP_RIGHT,
                size,
                portraitBounds,
                marginPx
            )
        )
        assertEquals(
            WindowPosition(48, 1416),
            FloatingWindowCompat.resolveCornerPosition(
                FloatingWindowCorner.BOTTOM_LEFT,
                size,
                portraitBounds,
                marginPx
            )
        )
        assertEquals(
            WindowPosition(264, 1416),
            FloatingWindowCompat.resolveCornerPosition(
                FloatingWindowCorner.BOTTOM_RIGHT,
                size,
                portraitBounds,
                marginPx
            )
        )
    }

    @Test
    fun resolveNearestCorner_mapsFourQuadrantsAndCenterTieToExpectedCorners() {
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val size = WindowSize(widthPx = 768, heightPx = 432)

        assertEquals(
            FloatingWindowCorner.TOP_LEFT,
            FloatingWindowCompat.resolveNearestCorner(WindowPosition(20, 560), size, portraitBounds)
        )
        assertEquals(
            FloatingWindowCorner.TOP_RIGHT,
            FloatingWindowCompat.resolveNearestCorner(WindowPosition(300, 560), size, portraitBounds)
        )
        assertEquals(
            FloatingWindowCorner.BOTTOM_LEFT,
            FloatingWindowCompat.resolveNearestCorner(WindowPosition(20, 1380), size, portraitBounds)
        )
        assertEquals(
            FloatingWindowCorner.BOTTOM_RIGHT,
            FloatingWindowCompat.resolveNearestCorner(WindowPosition(300, 1380), size, portraitBounds)
        )
        // Exact center ties toward default TOP_RIGHT
        assertEquals(
            FloatingWindowCorner.TOP_RIGHT,
            FloatingWindowCompat.resolveNearestCorner(WindowPosition(156, 972), size, portraitBounds)
        )
    }

    @Test
    fun floatingWindowCorner_fromStorageValue_restoresKnownValuesAndDefaultsToTopRight() {
        assertEquals(FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.DEFAULT)
        assertEquals(FloatingWindowCorner.TOP_LEFT, FloatingWindowCorner.fromStorageValue("top_left"))
        assertEquals(FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.fromStorageValue("top_right"))
        assertEquals(FloatingWindowCorner.BOTTOM_LEFT, FloatingWindowCorner.fromStorageValue("bottom_left"))
        assertEquals(FloatingWindowCorner.BOTTOM_RIGHT, FloatingWindowCorner.fromStorageValue("bottom_right"))
        assertEquals(FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.fromStorageValue(null))
        assertEquals(FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.fromStorageValue(""))
        assertEquals(FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.fromStorageValue("unknown"))
    }

    @Test
    fun remapPositionOnBoundsChange_landscape2400x1080ToPortrait1080x2400_staysInBounds() {
        val landscapeBounds = SafeBounds(left = 80, top = 0, right = 2320, bottom = 1080)
        val portraitBounds = SafeBounds(left = 0, top = 96, right = 1080, bottom = 2280)
        val oldSize = WindowSize(widthPx = 768, heightPx = 432)
        val newSize = WindowSize(widthPx = 768, heightPx = 432)
        val oldBottomRight = WindowPosition(x = 1504, y = 600)

        val remapped = FloatingWindowCompat.remapPositionOnBoundsChange(
            oldPos = oldBottomRight,
            oldSize = oldSize,
            oldBounds = landscapeBounds,
            newSize = newSize,
            newBounds = portraitBounds
        )

        assertTrue(remapped.x >= portraitBounds.left)
        assertTrue(remapped.x + newSize.widthPx <= portraitBounds.right)
        assertTrue(remapped.y >= portraitBounds.top)
        assertTrue(remapped.y + newSize.heightPx <= portraitBounds.bottom)
        assertTrue(abs(remapped.x - (portraitBounds.right - newSize.widthPx)) <= 40)
        assertTrue(abs(remapped.y - (portraitBounds.bottom - newSize.heightPx)) <= 200)
    }

    @Test
    fun isDragExceededSlop_boundaryValuesAndNonFiniteInputs() {
        assertFalse(FloatingWindowCompat.isDragExceededSlop(0f, 0f, 24))
        assertFalse(FloatingWindowCompat.isDragExceededSlop(24f, 0f, 24))
        assertFalse(FloatingWindowCompat.isDragExceededSlop(0f, -24f, 24))
        assertTrue(FloatingWindowCompat.isDragExceededSlop(24.1f, 0f, 24))
        assertTrue(FloatingWindowCompat.isDragExceededSlop(17f, 17f, 24))
        assertFalse(FloatingWindowCompat.isDragExceededSlop(16f, 16f, 24))
        assertFalse(FloatingWindowCompat.isDragExceededSlop(Float.NaN, 30f, 24))
        assertFalse(FloatingWindowCompat.isDragExceededSlop(30f, Float.POSITIVE_INFINITY, 24))
    }

    @Test
    fun playbackSessionSnapshot_isValid_acceptsValidUuidsAndRejectsMalformedOrBlank() {
        val validBangumi = "11111111-1111-4111-8111-111111111111"
        val validEpisode = "22222222-2222-4222-8222-222222222222"

        assertTrue(PlaybackSessionSnapshot(validBangumi, validEpisode, 0).isValid())
        assertTrue(PlaybackSessionSnapshot(validBangumi, validEpisode, 5).isValid())
        assertFalse(PlaybackSessionSnapshot(validBangumi, validEpisode, -1).isValid())
        assertFalse(PlaybackSessionSnapshot("", validEpisode, 0).isValid())
        assertFalse(PlaybackSessionSnapshot("   ", validEpisode, 0).isValid())
        assertFalse(PlaybackSessionSnapshot(validBangumi, "", 0).isValid())
        assertFalse(PlaybackSessionSnapshot("not-a-uuid", validEpisode, 0).isValid())
        assertFalse(PlaybackSessionSnapshot(validBangumi, "invalid-episode", 0).isValid())

        assertTrue(PlaybackSessionSnapshot.isValidUuid(validBangumi))
        assertFalse(PlaybackSessionSnapshot.isValidUuid(null))
        assertFalse(PlaybackSessionSnapshot.isValidUuid(""))
        assertFalse(PlaybackSessionSnapshot.isValidUuid("abc"))
    }
}
