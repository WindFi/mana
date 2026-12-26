package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.sunzheng.mana.R

/**
 * Immutable payload emitted on every effective player double-tap play/pause toggle.
 *
 * [token] increments monotonically so consecutive double-taps restart the feedback
 * animation immediately without flashing through alpha 0.
 */
@Immutable
data class PlayerDoubleTapFeedback(
    val token: Long,
    val resultPlaying: Boolean,
)

/**
 * Fixed media overlay colors matching the black video canvas semantics in PlayerControls.
 */
private val DoubleTapBadgeBackground: Color = Color.Black.copy(alpha = 0.47f)
private val DoubleTapBadgeForeground: Color = Color.White

private val DOUBLE_TAP_BADGE_SIZE = 72.dp
private val DOUBLE_TAP_ICON_SIZE = 32.dp

private const val DOUBLE_TAP_FADE_IN_MS = 120
private const val DOUBLE_TAP_HOLD_TOTAL_MS = 600L
private const val DOUBLE_TAP_EXIT_MS = 200
private const val DOUBLE_TAP_REDUCED_HOLD_MS = 450L

private const val DOUBLE_TAP_ENTRY_SCALE = 0.72f
private const val DOUBLE_TAP_RESTART_SCALE = 0.88f
private const val DOUBLE_TAP_EXIT_SCALE = 1.06f

/**
 * Centered fade-in/out play/pause badge triggered only by effective video surface double-taps.
 *
 * Timeline (FIX-5):
 * - Entry: concurrent alpha (120ms EmphasizedDecelerate) + scale (0.72 -> 1.0 spatialFast).
 * - Hold: fixed 600ms from trigger before starting exit (cancels entry jobs if still settling).
 * - Exit: concurrent alpha (1 -> 0) + scale (1.0 -> 1.06) over 200ms EmphasizedAccelerate (800ms total).
 * - Rapid repeat: keeps alpha at 1.0, swaps icon immediately, re-bounces scale from 0.88.
 * - Reduced motion: snaps at full size/opacity for 450ms then snaps out.
 */
@Composable
fun PlayerDoubleTapFeedbackOverlay(
    feedback: PlayerDoubleTapFeedback?,
    modifier: Modifier = Modifier,
    suppressed: Boolean = false,
    reducedMotion: Boolean = rememberReducedMotion(),
    onActiveChanged: (Boolean) -> Unit = {},
) {
    val currentOnActiveChanged by rememberUpdatedState(onActiveChanged)
    var visible by remember { mutableStateOf(false) }
    var displayedPlaying by remember { mutableStateOf(true) }
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(DOUBLE_TAP_ENTRY_SCALE) }

    DisposableEffect(Unit) {
        onDispose {
            currentOnActiveChanged(false)
        }
    }

    LaunchedEffect(feedback?.token, suppressed, reducedMotion) {
        if (feedback == null || suppressed) {
            visible = false
            alpha.snapTo(0f)
            scale.snapTo(DOUBLE_TAP_ENTRY_SCALE)
            currentOnActiveChanged(false)
            return@LaunchedEffect
        }

        val isRestart = visible && alpha.value > 0.01f
        displayedPlaying = feedback.resultPlaying
        visible = true
        currentOnActiveChanged(true)

        if (reducedMotion) {
            alpha.snapTo(1f)
            scale.snapTo(1f)
            delay(DOUBLE_TAP_REDUCED_HOLD_MS)
            visible = false
            alpha.snapTo(0f)
            scale.snapTo(DOUBLE_TAP_ENTRY_SCALE)
            currentOnActiveChanged(false)
            return@LaunchedEffect
        }

        coroutineScope {
            if (isRestart) {
                alpha.snapTo(1f)
                scale.snapTo(DOUBLE_TAP_RESTART_SCALE)
                val scaleJob = launch {
                    scale.animateTo(1f, ManaMotionSpec.spatialFast())
                }
                delay(DOUBLE_TAP_HOLD_TOTAL_MS)
                scaleJob.cancel()
            } else {
                alpha.snapTo(0f)
                scale.snapTo(DOUBLE_TAP_ENTRY_SCALE)
                val alphaJob = launch {
                    alpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = DOUBLE_TAP_FADE_IN_MS,
                            easing = ManaMotionSpec.EmphasizedDecelerate,
                        ),
                    )
                }
                val scaleJob = launch {
                    scale.animateTo(1f, ManaMotionSpec.spatialFast())
                }
                delay(DOUBLE_TAP_HOLD_TOTAL_MS)
                alphaJob.cancel()
                scaleJob.cancel()
            }

            val exitAlphaJob = launch {
                alpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = DOUBLE_TAP_EXIT_MS,
                        easing = ManaMotionSpec.EmphasizedAccelerate,
                    ),
                )
            }
            val exitScaleJob = launch {
                scale.animateTo(
                    targetValue = DOUBLE_TAP_EXIT_SCALE,
                    animationSpec = tween(
                        durationMillis = DOUBLE_TAP_EXIT_MS,
                        easing = ManaMotionSpec.EmphasizedAccelerate,
                    ),
                )
            }
            exitAlphaJob.join()
            exitScaleJob.join()
        }

        visible = false
        currentOnActiveChanged(false)
    }

    if (visible && alpha.value > 0.001f) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(DOUBLE_TAP_BADGE_SIZE)
                    .graphicsLayer {
                        this.alpha = alpha.value
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .clip(CircleShape)
                    .background(DoubleTapBadgeBackground),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(
                        if (displayedPlaying) R.drawable.ic_mini_play_24dp
                        else R.drawable.ic_mini_pause_24dp,
                    ),
                    contentDescription = null,
                    tint = DoubleTapBadgeForeground,
                    modifier = Modifier.size(DOUBLE_TAP_ICON_SIZE),
                )
            }
        }
    }
}
