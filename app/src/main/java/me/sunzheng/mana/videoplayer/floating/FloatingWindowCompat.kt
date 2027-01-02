package me.sunzheng.mana.videoplayer.floating

import kotlin.math.roundToInt

/**
 * Pure Kotlin Android compatibility constants and floating window geometry algorithms.
 * Zero Android runtime dependencies so all methods can be unit-tested on plain JVM.
 */
object FloatingWindowCompat {
    /** WindowManager.LayoutParams.TYPE_PHONE constant value (used on API 21-25). */
    const val TYPE_PHONE_LEGACY = 2002

    /** WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY constant value (used on API 26+). */
    const val TYPE_APPLICATION_OVERLAY_MODERN = 2038

    /** PendingIntent.FLAG_UPDATE_CURRENT constant value (1 shl 27). */
    const val FLAG_UPDATE_CURRENT_COMPAT = 1 shl 27

    /** PendingIntent.FLAG_IMMUTABLE constant value (1 shl 26, introduced in API 23). */
    const val FLAG_IMMUTABLE_COMPAT = 1 shl 26

    const val BASE_LANDSCAPE_WIDTH_DP = 256f
    const val BASE_PORTRAIT_VIDEO_WIDTH_DP = 168f
    const val MIN_WINDOW_WIDTH_DP = 160f
    const val MIN_WINDOW_HEIGHT_DP = 120f
    const val DEFAULT_EDGE_MARGIN_DP = 16f
    const val DEFAULT_ASPECT_RATIO = 16f / 9f
    const val MIN_ASPECT_RATIO = 9f / 16f
    const val MAX_ASPECT_RATIO = 2.4f
    const val MAX_WIDTH_SCREEN_FRACTION = 0.72f
    const val MAX_HEIGHT_SCREEN_FRACTION = 0.48f
    const val FLING_PROJECTION_SECONDS = 0.35f
    const val FLING_AXIS_VELOCITY_THRESHOLD_DP_PER_SEC = 300f

    /**
     * Returns TYPE_APPLICATION_OVERLAY (2038) on API 26+, or TYPE_PHONE (2002) on API 21-25.
     */
    fun resolveWindowLayoutType(sdkInt: Int): Int =
        if (sdkInt >= 26) TYPE_APPLICATION_OVERLAY_MODERN else TYPE_PHONE_LEGACY

    /**
     * Returns FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE on API 23+,
     * or only FLAG_UPDATE_CURRENT on API 21-22.
     */
    fun resolvePendingIntentFlags(sdkInt: Int): Int =
        if (sdkInt >= 23) {
            FLAG_UPDATE_CURRENT_COMPAT or FLAG_IMMUTABLE_COMPAT
        } else {
            FLAG_UPDATE_CURRENT_COMPAT
        }

    /**
     * Computes the floating window container dimensions based on video aspect ratio
     * (including pixelWidthHeightRatio) and current screen safe bounds:
     * - Landscape video (ratio >= 1f) starts from 256dp width; portrait video starts from 168dp width.
     * - Width and height are bounded by 72% / 48% of safe bounds while guaranteeing
     *   a minimum size of 160dp x 120dp (within safe bounds upper limits).
     */
    fun computeWindowSize(
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float,
        safeBounds: SafeBounds,
        density: Float
    ): WindowSize {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val aspectRatio = resolveClampedAspectRatio(videoWidth, videoHeight, pixelWidthHeightRatio)
        val baseWidthDp = if (aspectRatio >= 1f) {
            BASE_LANDSCAPE_WIDTH_DP
        } else {
            BASE_PORTRAIT_VIDEO_WIDTH_DP
        }

        var widthPx = baseWidthDp * safeDensity
        var heightPx = widthPx / aspectRatio

        val minWidthPx = (MIN_WINDOW_WIDTH_DP * safeDensity).roundToInt().coerceAtLeast(1)
        val minHeightPx = (MIN_WINDOW_HEIGHT_DP * safeDensity).roundToInt().coerceAtLeast(1)

        val safeWidth = safeBounds.width
        val safeHeight = safeBounds.height
        if (safeWidth <= 0 || safeHeight <= 0) {
            return WindowSize(
                widthPx = widthPx.roundToInt().coerceAtLeast(minWidthPx),
                heightPx = heightPx.roundToInt().coerceAtLeast(minHeightPx)
            )
        }

        val maxWidthPx = (safeWidth * MAX_WIDTH_SCREEN_FRACTION).roundToInt().coerceAtLeast(1)
        val maxHeightPx = (safeHeight * MAX_HEIGHT_SCREEN_FRACTION).roundToInt().coerceAtLeast(1)

        val widthScale = if (widthPx > maxWidthPx) maxWidthPx / widthPx else 1f
        val heightScale = if (heightPx > maxHeightPx) maxHeightPx / heightPx else 1f
        val scale = minOf(widthScale, heightScale)
        widthPx *= scale
        heightPx *= scale

        val effectiveMinWidthPx = minOf(minWidthPx, maxWidthPx)
        val effectiveMinHeightPx = minOf(minHeightPx, maxHeightPx)

        val finalWidthPx = widthPx.roundToInt().coerceIn(effectiveMinWidthPx, maxWidthPx)
        val finalHeightPx = heightPx.roundToInt().coerceIn(effectiveMinHeightPx, maxHeightPx)
        return WindowSize(widthPx = finalWidthPx, heightPx = finalHeightPx)
    }

    /**
     * Computes fitCenter dimensions for the inner TextureView inside the floating container,
     * preserving true video aspect ratio without stretching on ultra-wide (e.g. 21:9) or
     * portrait videos.
     */
    fun computeFittedVideoSize(
        containerWidthPx: Int,
        containerHeightPx: Int,
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float
    ): WindowSize {
        if (containerWidthPx <= 0 || containerHeightPx <= 0) {
            return WindowSize(
                widthPx = containerWidthPx.coerceAtLeast(0),
                heightPx = containerHeightPx.coerceAtLeast(0)
            )
        }

        val videoRatio = resolveRawAspectRatio(videoWidth, videoHeight, pixelWidthHeightRatio)
        val containerRatio = containerWidthPx.toFloat() / containerHeightPx.toFloat()

        return if (videoRatio >= containerRatio) {
            val fittedHeight = (containerWidthPx / videoRatio).roundToInt().coerceIn(1, containerHeightPx)
            WindowSize(widthPx = containerWidthPx, heightPx = fittedHeight)
        } else {
            val fittedWidth = (containerHeightPx * videoRatio).roundToInt().coerceIn(1, containerWidthPx)
            WindowSize(widthPx = fittedWidth, heightPx = containerHeightPx)
        }
    }

    /**
     * Computes active movement bounds for the floating window inside safeBounds:
     * - Horizontal range spans the full safeBounds width (no extra left/right inset).
     * - Vertical range reserves approximately one mini-window height at both top and bottom
     *   (gracefully scaled down on short/landscape screens so all 4 corners remain distinct).
     */
    fun computeMovementBounds(
        windowSize: WindowSize,
        safeBounds: SafeBounds
    ): SafeBounds {
        val windowHeight = windowSize.heightPx.coerceAtLeast(0)
        val availableVerticalSlack = (safeBounds.height - windowHeight).coerceAtLeast(0)
        val verticalInset = if (availableVerticalSlack >= windowHeight * 2) {
            windowHeight
        } else {
            availableVerticalSlack / 3
        }
        val top = safeBounds.top + verticalInset
        val bottom = (safeBounds.bottom - verticalInset).coerceAtLeast(top)
        return SafeBounds(
            left = safeBounds.left,
            top = top,
            right = safeBounds.right,
            bottom = bottom
        )
    }

    /**
     * Resolves the snap coordinates for the specified corner inside computeMovementBounds.
     */
    fun resolveCornerPosition(
        corner: FloatingWindowCorner,
        windowSize: WindowSize,
        safeBounds: SafeBounds,
        horizontalMarginPx: Int = 0
    ): WindowPosition {
        val movementBounds = computeMovementBounds(windowSize, safeBounds)
        val minX = movementBounds.left
        val maxX = (movementBounds.right - windowSize.widthPx).coerceAtLeast(minX)
        val safeMargin = horizontalMarginPx.coerceIn(0, (maxX - minX) / 2)
        val leftX = minX + safeMargin
        val rightX = maxX - safeMargin
        val topY = movementBounds.top
        val bottomY = (movementBounds.bottom - windowSize.heightPx).coerceAtLeast(topY)
        return when (corner) {
            FloatingWindowCorner.TOP_LEFT -> WindowPosition(leftX, topY)
            FloatingWindowCorner.TOP_RIGHT -> WindowPosition(rightX, topY)
            FloatingWindowCorner.BOTTOM_LEFT -> WindowPosition(leftX, bottomY)
            FloatingWindowCorner.BOTTOM_RIGHT -> WindowPosition(rightX, bottomY)
        }
    }

    /**
     * Resolves the target snap corner from release position and optional screen-space fling
     * velocity vector (px/s):
     * - Strong per-axis fling velocity (>= 300 dp/s) directly commits that axis direction
     *   (e.g. flinging upward from bottom-right snaps to TOP_RIGHT/TOP_LEFT even if release y
     *   is still below screen midpoint).
     * - Sub-threshold velocity projects the window center forward by 0.35s before quadrant check.
     * - Zero velocity reduces cleanly to static quadrant comparison (tie-breaking to TOP_RIGHT).
     */
    fun resolveNearestCorner(
        position: WindowPosition,
        windowSize: WindowSize,
        safeBounds: SafeBounds,
        velocityX: Float = 0f,
        velocityY: Float = 0f,
        density: Float = 1f
    ): FloatingWindowCorner {
        val movementBounds = computeMovementBounds(windowSize, safeBounds)
        val safeVx = if (velocityX.isFinite()) velocityX else 0f
        val safeVy = if (velocityY.isFinite()) velocityY else 0f
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val axisThresholdPx = FLING_AXIS_VELOCITY_THRESHOLD_DP_PER_SEC * safeDensity

        val projectedCenterX =
            position.x + windowSize.widthPx / 2f + safeVx * FLING_PROJECTION_SECONDS
        val projectedCenterY =
            position.y + windowSize.heightPx / 2f + safeVy * FLING_PROJECTION_SECONDS
        val midX = (movementBounds.left + movementBounds.right) / 2f
        val midY = (movementBounds.top + movementBounds.bottom) / 2f

        val isRight = when {
            safeVx >= axisThresholdPx -> true
            safeVx <= -axisThresholdPx -> false
            else -> projectedCenterX >= midX
        }
        val isBottom = when {
            safeVy >= axisThresholdPx -> true
            safeVy <= -axisThresholdPx -> false
            else -> projectedCenterY > midY
        }
        return when {
            !isRight && !isBottom -> FloatingWindowCorner.TOP_LEFT
            isRight && !isBottom -> FloatingWindowCorner.TOP_RIGHT
            !isRight -> FloatingWindowCorner.BOTTOM_LEFT
            else -> FloatingWindowCorner.BOTTOM_RIGHT
        }
    }

    /**
     * Computes the default initial position anchored at the default TOP_RIGHT corner
     * inside movement bounds.
     */
    fun defaultInitialPosition(
        windowSize: WindowSize,
        safeBounds: SafeBounds,
        marginPx: Int
    ): WindowPosition {
        return resolveCornerPosition(
            corner = FloatingWindowCorner.DEFAULT,
            windowSize = windowSize,
            safeBounds = safeBounds,
            horizontalMarginPx = marginPx
        )
    }

    /**
     * Clamps drag coordinates strictly inside
     * [safeBounds.left .. safeBounds.right - width] x [safeBounds.top .. safeBounds.bottom - height].
     */
    fun clampPosition(
        x: Int,
        y: Int,
        windowSize: WindowSize,
        safeBounds: SafeBounds
    ): WindowPosition {
        val minX = safeBounds.left
        val maxX = (safeBounds.right - windowSize.widthPx).coerceAtLeast(minX)
        val minY = safeBounds.top
        val maxY = (safeBounds.bottom - windowSize.heightPx).coerceAtLeast(minY)
        return WindowPosition(
            x = x.coerceIn(minX, maxX),
            y = y.coerceIn(minY, maxY)
        )
    }

    /**
     * Remaps window coordinates proportionally when screen bounds change
     * (e.g. landscape to portrait rotation) and clamps strictly inside newBounds.
     */
    fun remapPositionOnBoundsChange(
        oldPos: WindowPosition,
        oldSize: WindowSize,
        oldBounds: SafeBounds,
        newSize: WindowSize,
        newBounds: SafeBounds
    ): WindowPosition {
        val oldRangeX = (oldBounds.width - oldSize.widthPx).coerceAtLeast(0)
        val oldRangeY = (oldBounds.height - oldSize.heightPx).coerceAtLeast(0)

        val fractionX = if (oldRangeX > 0) {
            ((oldPos.x - oldBounds.left).toFloat() / oldRangeX.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val fractionY = if (oldRangeY > 0) {
            ((oldPos.y - oldBounds.top).toFloat() / oldRangeY.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        val newRangeX = (newBounds.width - newSize.widthPx).coerceAtLeast(0)
        val newRangeY = (newBounds.height - newSize.heightPx).coerceAtLeast(0)

        val mappedX = newBounds.left + (fractionX * newRangeX).roundToInt()
        val mappedY = newBounds.top + (fractionY * newRangeY).roundToInt()
        return clampPosition(mappedX, mappedY, newSize, newBounds)
    }

    /**
     * Checks whether pointer displacement exceeds touchSlop (dx^2 + dy^2 > touchSlop^2).
     */
    fun isDragExceededSlop(dx: Float, dy: Float, touchSlop: Int): Boolean {
        if (!dx.isFinite() || !dy.isFinite()) return false
        val slop = touchSlop.coerceAtLeast(0).toDouble()
        val distanceSquared = dx.toDouble() * dx.toDouble() + dy.toDouble() * dy.toDouble()
        return distanceSquared > slop * slop
    }

    private fun resolveRawAspectRatio(
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float
    ): Float {
        if (videoWidth <= 0 || videoHeight <= 0) return DEFAULT_ASPECT_RATIO
        val safePar = if (pixelWidthHeightRatio.isFinite() && pixelWidthHeightRatio > 0f) {
            pixelWidthHeightRatio
        } else {
            1f
        }
        val ratio = (videoWidth.toFloat() / videoHeight.toFloat()) * safePar
        return if (ratio.isFinite() && ratio > 0f) ratio else DEFAULT_ASPECT_RATIO
    }

    internal fun resolveClampedAspectRatio(
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float
    ): Float {
        return resolveRawAspectRatio(videoWidth, videoHeight, pixelWidthHeightRatio)
            .coerceIn(MIN_ASPECT_RATIO, MAX_ASPECT_RATIO)
    }
}
