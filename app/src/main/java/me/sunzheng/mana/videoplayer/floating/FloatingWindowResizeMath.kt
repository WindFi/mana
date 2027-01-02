package me.sunzheng.mana.videoplayer.floating

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure Kotlin proportional resize bounds, unified window sizing, single-pointer handle geometry,
 * and scale factor sanitization algorithms. Zero Android runtime dependencies so all methods
 * can be unit-tested on plain JVM.
 */
object FloatingWindowResizeMath {
    /** Maximum floating window width relative to safeBounds width (2A). */
    const val RESIZE_MAX_WIDTH_SCREEN_FRACTION = 0.85f

    /** Maximum floating window height relative to safeBounds height (2A). */
    const val RESIZE_MAX_HEIGHT_SCREEN_FRACTION = 0.75f

    /** Default unscaled factor when no user preference is persisted. */
    const val DEFAULT_WINDOW_SCALE = 1.0f

    /** Lower bound of sanitized persisted scale factor (3A). */
    const val MIN_PERSISTED_SCALE = 0.5f

    /** Upper bound of sanitized persisted scale factor (3A). */
    const val MAX_PERSISTED_SCALE = 6.0f

    /**
     * Computes proportional resize bounds obeying both minimum dp constraints and maximum
     * safeBounds fractions while strictly locking aspectRatio.
     */
    fun computeResizeBounds(
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float,
        safeBounds: SafeBounds,
        density: Float
    ): ResizeBounds {
        val safeDensity = resolveSafeDensity(density)
        val aspectRatio = FloatingWindowCompat.resolveClampedAspectRatio(
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            pixelWidthHeightRatio = pixelWidthHeightRatio
        )
        val minAllowedW = (FloatingWindowCompat.MIN_WINDOW_WIDTH_DP * safeDensity)
            .roundToInt()
            .coerceAtLeast(1)
        val minAllowedH = (FloatingWindowCompat.MIN_WINDOW_HEIGHT_DP * safeDensity)
            .roundToInt()
            .coerceAtLeast(1)
        val desiredMinW = maxOf(minAllowedW, ceil(minAllowedH * aspectRatio).toInt())
            .coerceAtLeast(1)

        if (safeBounds.width <= 0 || safeBounds.height <= 0) {
            val baseWidthDp = resolveBaseWidthDp(aspectRatio)
            val fallbackMaxW = maxOf(
                desiredMinW,
                (baseWidthDp * safeDensity * MAX_PERSISTED_SCALE).roundToInt()
            )
            val fallbackMaxH = ceil(fallbackMaxW / aspectRatio).toInt().coerceAtLeast(minAllowedH)
            return ResizeBounds(
                minWidthPx = desiredMinW,
                maxWidthPx = fallbackMaxW,
                maxHeightPx = fallbackMaxH,
                aspectRatio = aspectRatio
            )
        }

        val maxAllowedW = (safeBounds.width * RESIZE_MAX_WIDTH_SCREEN_FRACTION)
            .roundToInt()
            .coerceAtLeast(1)
        val maxAllowedH = (safeBounds.height * RESIZE_MAX_HEIGHT_SCREEN_FRACTION)
            .roundToInt()
            .coerceAtLeast(1)
        val maxWidthPx = minOf(maxAllowedW, floor(maxAllowedH * aspectRatio).toInt().coerceAtLeast(1))
            .coerceAtLeast(1)
        val minWidthPx = minOf(desiredMinW, maxWidthPx).coerceAtLeast(1)

        return ResizeBounds(
            minWidthPx = minWidthPx,
            maxWidthPx = maxWidthPx,
            maxHeightPx = maxAllowedH,
            aspectRatio = aspectRatio
        )
    }

    /**
     * Resolves floating window size from persistedScaleFactor:
     * - When persistedScaleFactor is null/invalid (first use on phone or tablet, 2A), delegates
     *   directly to FloatingWindowCompat.computeWindowSize() with zero behavioral change.
     * - Otherwise applies the valid scale factor and non-destructively clamps into ResizeBounds.
     */
    fun resolveWindowSize(
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float,
        safeBounds: SafeBounds,
        density: Float,
        persistedScaleFactor: Float?
    ): WindowSize {
        val validScale = sanitizePersistedScaleFactor(persistedScaleFactor)
            ?: return FloatingWindowCompat.computeWindowSize(
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                pixelWidthHeightRatio = pixelWidthHeightRatio,
                safeBounds = safeBounds,
                density = density
            )

        val safeDensity = resolveSafeDensity(density)
        val bounds = computeResizeBounds(
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            pixelWidthHeightRatio = pixelWidthHeightRatio,
            safeBounds = safeBounds,
            density = safeDensity
        )
        val baseWidthDp = resolveBaseWidthDp(bounds.aspectRatio)
        val desiredW = (baseWidthDp * safeDensity * validScale).roundToInt()
        val clampedW = desiredW.coerceIn(bounds.minWidthPx, bounds.maxWidthPx)
        val clampedH = bounds.heightForWidth(clampedW)
        return WindowSize(widthPx = clampedW, heightPx = clampedH)
    }

    /**
     * Computes updated window geometry for a single-pointer inner-bottom handle drag using
     * diagonal projection, keeping the snapped outer corner anchored and clamping to safeBounds.
     */
    fun computeHandleResizedGeometry(
        corner: FloatingWindowCorner,
        startSize: WindowSize,
        startPosition: WindowPosition,
        deltaRawX: Float,
        deltaRawY: Float,
        resizeBounds: ResizeBounds,
        safeBounds: SafeBounds
    ): WindowGeometry {
        if (!deltaRawX.isFinite() || !deltaRawY.isFinite() ||
            startSize.widthPx <= 0 || startSize.heightPx <= 0
        ) {
            return WindowGeometry(
                size = startSize,
                position = FloatingWindowCompat.clampPosition(
                    x = startPosition.x,
                    y = startPosition.y,
                    windowSize = startSize,
                    safeBounds = safeBounds
                )
            )
        }

        val signX = if (corner == FloatingWindowCorner.TOP_RIGHT ||
            corner == FloatingWindowCorner.BOTTOM_RIGHT
        ) {
            -1.0
        } else {
            1.0
        }
        val signY = if (corner == FloatingWindowCorner.TOP_LEFT ||
            corner == FloatingWindowCorner.TOP_RIGHT
        ) {
            1.0
        } else {
            -1.0
        }

        val w0 = startSize.widthPx.toDouble()
        val h0 = startSize.heightPx.toDouble()
        val denom = w0 * w0 + h0 * h0
        val scale = if (denom > 0.0) {
            1.0 + (signX * w0 * deltaRawX + signY * h0 * deltaRawY) / denom
        } else {
            1.0
        }
        val safeScale = if (scale.isFinite()) scale else 1.0
        val targetW = (w0 * safeScale).roundToInt()
            .coerceIn(resizeBounds.minWidthPx, resizeBounds.maxWidthPx)
        val targetH = resizeBounds.heightForWidth(targetW)

        val rawX = when (corner) {
            FloatingWindowCorner.TOP_LEFT, FloatingWindowCorner.BOTTOM_LEFT -> startPosition.x
            FloatingWindowCorner.TOP_RIGHT, FloatingWindowCorner.BOTTOM_RIGHT ->
                startPosition.x + startSize.widthPx - targetW
        }
        val rawY = when (corner) {
            FloatingWindowCorner.TOP_LEFT, FloatingWindowCorner.TOP_RIGHT -> startPosition.y
            FloatingWindowCorner.BOTTOM_LEFT, FloatingWindowCorner.BOTTOM_RIGHT ->
                startPosition.y + startSize.heightPx - targetH
        }
        val targetSize = WindowSize(widthPx = targetW, heightPx = targetH)
        val clampedPos = FloatingWindowCompat.clampPosition(
            x = rawX,
            y = rawY,
            windowSize = targetSize,
            safeBounds = safeBounds
        )
        return WindowGeometry(size = targetSize, position = clampedPos)
    }

    /**
     * Converts a concrete window width into a sanitized global scale factor relative to the
     * baseline dp width for the video's aspect ratio class.
     */
    fun computeScaleFactorFromWidth(
        widthPx: Int,
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float,
        density: Float
    ): Float {
        val safeDensity = resolveSafeDensity(density)
        val aspectRatio = FloatingWindowCompat.resolveClampedAspectRatio(
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            pixelWidthHeightRatio = pixelWidthHeightRatio
        )
        val baseWidthDp = resolveBaseWidthDp(aspectRatio)
        val rawScale = widthPx.toFloat() / (baseWidthDp * safeDensity)
        return sanitizePersistedScaleFactor(rawScale) ?: DEFAULT_WINDOW_SCALE
    }

    /**
     * Sanitizes a persisted scale factor, returning null for missing, non-finite, or non-positive
     * values and clamping positive finite values into [MIN_PERSISTED_SCALE, MAX_PERSISTED_SCALE].
     */
    fun sanitizePersistedScaleFactor(raw: Float?): Float? {
        if (raw == null || !raw.isFinite() || raw <= 0f) {
            return null
        }
        return raw.coerceIn(MIN_PERSISTED_SCALE, MAX_PERSISTED_SCALE)
    }

    /**
     * Returns true when the resize handle sits at the physical bottom-left corner
     * (facing inward when docked on the right side of the screen).
     */
    fun isResizeHandleOnLeft(corner: FloatingWindowCorner): Boolean =
        corner == FloatingWindowCorner.TOP_RIGHT || corner == FloatingWindowCorner.BOTTOM_RIGHT

    /**
     * Returns true when the base '\' diagonal resize icon must be horizontally mirrored to '/'
     * so its arrows align with the inward expansion diagonal of the given snap corner.
     */
    fun isResizeHandleMirrored(corner: FloatingWindowCorner): Boolean =
        corner == FloatingWindowCorner.TOP_RIGHT || corner == FloatingWindowCorner.BOTTOM_LEFT

    private fun resolveSafeDensity(density: Float): Float =
        if (density.isFinite() && density > 0f) density else 1f

    private fun resolveBaseWidthDp(aspectRatio: Float): Float =
        if (aspectRatio >= 1f) {
            FloatingWindowCompat.BASE_LANDSCAPE_WIDTH_DP
        } else {
            FloatingWindowCompat.BASE_PORTRAIT_VIDEO_WIDTH_DP
        }
}
