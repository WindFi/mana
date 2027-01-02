package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * MANA-128 finalized motion specification for shell navigation chrome.
 *
 * Locked selection:
 * - Indicator: PILL-1 (shared dual-spring stretch capsule)
 * - Icon: ICON-2 (per-tab character micro-action)
 * - Haptics: NONE (strictly disabled)
 *
 * Color literals are strictly forbidden in this file. All colors flow from
 * [MaterialTheme.colorScheme] with explicit parameter overrides for future theming.
 */
internal object ShellNavMotionSpec {
    // --- PILL-1 Dual-Edge Spring Specs ---
    const val PILL_LEADING_DAMPING = 0.72f
    const val PILL_LEADING_STIFFNESS = 620f
    const val PILL_TRAILING_DAMPING = 0.70f
    const val PILL_TRAILING_STIFFNESS = 210f

    const val PILL_MIN_CROSS_AXIS_SCALE = 0.62f

    val NarrowPillRestWidth: Dp = 64.dp
    val NarrowPillRestHeight: Dp = 32.dp
    val WidePillRestWidth: Dp = 56.dp
    val WidePillRestHeight: Dp = 32.dp

    // --- ICON-2 Durations, Start Scales & Recovery ---
    const val HOME_TOTAL_MS = 480
    const val HOME_FILL_MS = 140
    const val HOME_INITIAL_SCALE = 0.90f

    const val FAVORITE_TOTAL_MS = 600
    const val FAVORITE_FILL_MS = 120

    const val PROFILE_TOTAL_MS = 500
    const val PROFILE_FILL_MS = 140
    const val PROFILE_INITIAL_SCALE = 0.94f
    const val PROFILE_PIVOT_Y = 0.72f

    const val DESELECT_FILL_EXIT_MS = 110
    const val RECOVERY_DAMPING = 0.94f
    const val RECOVERY_STIFFNESS = 950f
    const val ICON_REST_EPSILON = 0.01f

    fun pillLeadingSpring(): SpringSpec<Float> = spring(
        dampingRatio = PILL_LEADING_DAMPING,
        stiffness = PILL_LEADING_STIFFNESS,
    )

    fun pillTrailingSpring(): SpringSpec<Float> = spring(
        dampingRatio = PILL_TRAILING_DAMPING,
        stiffness = PILL_TRAILING_STIFFNESS,
    )

    fun iconRecoverySpring(): SpringSpec<Float> = spring(
        dampingRatio = RECOVERY_DAMPING,
        stiffness = RECOVERY_STIFFNESS,
    )

    fun iconDeselectFillSpec() = tween<Float>(
        durationMillis = DESELECT_FILL_EXIT_MS,
        easing = ManaMotionSpec.EmphasizedAccelerate,
    )

    /**
     * Volume-preserving cross-axis scale factor for the stretched capsule.
     * Returns 1f when resting, clamped down to [PILL_MIN_CROSS_AXIS_SCALE] (0.62f).
     */
    fun computeCrossAxisScale(spanPx: Float, restLengthPx: Float): Float {
        if (restLengthPx <= 0f) return 1f
        val ratio = (spanPx / restLengthPx).coerceAtLeast(1f)
        return (1f / sqrt(ratio)).coerceIn(PILL_MIN_CROSS_AXIS_SCALE, 1f)
    }

    /**
     * Normalizes raw [startEdgePx]/[endEdgePx] to guarantee minimum resting span centered around
     * the midpoint when dual springs momentarily cross during rapid reversal.
     */
    fun normalizeSpan(
        startEdgePx: Float,
        endEdgePx: Float,
        restLengthPx: Float,
    ): Pair<Float, Float> {
        var s = minOf(startEdgePx, endEdgePx)
        var e = maxOf(startEdgePx, endEdgePx)
        val span = e - s
        if (span < restLengthPx) {
            val mid = (s + e) / 2f
            s = mid - restLengthPx / 2f
            e = mid + restLengthPx / 2f
        }
        return s to e
    }

    /** Returns true when moving toward the positive end of the primary axis. */
    fun resolvePillDirectionForward(currentCenterPx: Float, targetCenterPx: Float): Boolean =
        targetCenterPx >= currentCenterPx

    /**
     * Resolves `(startEdgeSpec, endEdgeSpec)` so the leading edge always tracks the target
     * with the fast spring and the trailing edge follows with the slower stretch spring.
     */
    fun resolvePillEdgeSpecs(movingForward: Boolean): Pair<SpringSpec<Float>, SpringSpec<Float>> =
        if (movingForward) {
            pillTrailingSpring() to pillLeadingSpring()
        } else {
            pillLeadingSpring() to pillTrailingSpring()
        }

    /**
     * Computes axis-aware capsule draw geometry from raw edge animatable values.
     * Pure Kotlin math so horizontal and vertical capsules can be verified directly in JVM tests.
     */
    fun computePillDrawGeometry(
        axis: ShellPillAxis,
        startEdgePx: Float,
        endEdgePx: Float,
        crossCenterPx: Float,
        restMainPx: Float,
        restCrossPx: Float,
    ): PillDrawGeometry {
        val (s, e) = normalizeSpan(
            startEdgePx = startEdgePx,
            endEdgePx = endEdgePx,
            restLengthPx = restMainPx,
        )
        val span = e - s
        val crossScale = computeCrossAxisScale(span, restMainPx)
        val crossSize = restCrossPx * crossScale

        val leftPx: Float
        val topPx: Float
        val widthPx: Float
        val heightPx: Float
        if (axis == ShellPillAxis.Horizontal) {
            leftPx = s
            topPx = crossCenterPx - crossSize / 2f
            widthPx = span
            heightPx = crossSize
        } else {
            leftPx = crossCenterPx - crossSize / 2f
            topPx = s
            widthPx = crossSize
            heightPx = span
        }
        return PillDrawGeometry(
            leftPx = leftPx,
            topPx = topPx,
            widthPx = widthPx,
            heightPx = heightPx,
            cornerRadiusPx = min(widthPx, heightPx) / 2f,
        )
    }

    /**
     * Resolves the t = 0 scale keyframe for tabs that begin with a subtle dip (Home, Profile).
     * When starting from rest, returns [initialDip]; when re-entering mid-recovery, keeps
     * [currentScale] so rapid back-and-forth taps never produce a 1-frame snap (FIX-5).
     */
    fun resolveIconScaleStart(
        currentScale: Float,
        initialDip: Float,
        restValue: Float = 1f,
    ): Float = if (abs(currentScale - restValue) < ICON_REST_EPSILON) {
        initialDip
    } else {
        currentScale
    }
}

/** Pure geometric snapshot consumed by `Modifier.drawSharedPill` and JVM unit tests. */
@Immutable
internal data class PillDrawGeometry(
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val cornerRadiusPx: Float,
)

/**
 * Semantic color roles used by PILL-1 and ICON-2. Defaults derive exclusively from
 * [MaterialTheme.colorScheme] so Light, Dark, Dynamic Color, and future custom themes
 * work seamlessly with zero hardcoded hex values.
 */
@Immutable
internal data class ShellNavMotionColors(
    val pillFill: Color,
    val selectedIcon: Color,
    val unselectedIcon: Color,
    val favoritePulsePeak: Color,
)

@Composable
internal fun rememberShellNavMotionColors(
    pillFill: Color = MaterialTheme.colorScheme.secondaryContainer,
    selectedIcon: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    unselectedIcon: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    favoritePulsePeak: Color = MaterialTheme.colorScheme.primary,
): ShellNavMotionColors = ShellNavMotionColors(
    pillFill = pillFill,
    selectedIcon = selectedIcon,
    unselectedIcon = unselectedIcon,
    favoritePulsePeak = favoritePulsePeak,
)
