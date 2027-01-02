package me.sunzheng.mana.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Character script identity matching the 3 primary Mana shell tabs. */
internal enum class ShellTabMotionKind {
    Home,
    Favorites,
    Profile,
}

/** Transition action decided whenever [ShellTabIcon]'s selection or reduced-motion inputs change. */
internal enum class ShellTabIconAction {
    SnapRest,
    HoldRest,
    AnimateSelect,
    AnimateDeselect,
}

/**
 * Resolves the state-machine transition for [ShellTabIcon].
 *
 * Only genuine selection changes (`selected != wasSelected`) under normal motion trigger
 * select/deselect scripts. Restoring [reducedMotion] from `true` to `false` without changing
 * [selected] returns [ShellTabIconAction.HoldRest] so already-selected tabs do not replay and
 * unselected tabs do not launch idle recovery coroutines (CR-01).
 */
internal fun resolveShellTabIconAction(
    isFirstComposition: Boolean,
    selected: Boolean,
    wasSelected: Boolean,
    reducedMotion: Boolean,
): ShellTabIconAction = when {
    isFirstComposition || reducedMotion -> ShellTabIconAction.SnapRest
    selected == wasSelected -> ShellTabIconAction.HoldRest
    selected -> ShellTabIconAction.AnimateSelect
    else -> ShellTabIconAction.AnimateDeselect
}

/** Container for the 5 GPU-backed animatable channels driving a single [ShellTabIcon]. */
private class ShellTabIconAnimatables(initialSelected: Boolean) {
    val fill = Animatable(if (initialSelected) 1f else 0f)
    val scale = Animatable(1f)
    val rotationZ = Animatable(0f)
    val translationYDp = Animatable(0f)
    val primaryBlend = Animatable(0f)

    suspend fun snapToRest(selected: Boolean) {
        fill.snapTo(if (selected) 1f else 0f)
        scale.snapTo(1f)
        rotationZ.snapTo(0f)
        translationYDp.snapTo(0f)
        primaryBlend.snapTo(0f)
    }
}

/**
 * ICON-2 per-tab character micro-action composable reusing Mana's existing `ShellIcons`.
 *
 * - [ShellTabMotionKind.Home]: tilted hop & settle (480 ms, max peak -6.0dp, -14 deg, 1.12x)
 * - [ShellTabMotionKind.Favorites]: double-beat heartbeat + temporary primary tint flash (600 ms, 1.44x)
 * - [ShellTabMotionKind.Profile]: shoulder-pivot nod & counter-swing (500 ms, +20/-13 deg, pivotY=0.72f)
 *
 * All animatable reads are deferred to `graphicsLayer` and `drawBehind` via [rememberVectorPainter]
 * so transitions cause 0 recompositions per frame and 0 extra semantics nodes (FIX-2).
 * Rapid re-entry anchors keyframe `t = 0` to live poses to eliminate 1-frame snap jumps (FIX-5).
 * Under [reducedMotion] == true, swaps Outlined <-> Filled instantly with zero motion or flash.
 * Zero haptic feedback.
 */
@Composable
internal fun ShellTabIcon(
    kind: ShellTabMotionKind,
    selected: Boolean,
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    colors: ShellNavMotionColors,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val animatables = remember { ShellTabIconAnimatables(selected) }

    // Track first composition and last observed selection so launch and reducedMotion restoration
    // stay resting without replaying character scripts.
    var isFirstComposition by remember { mutableStateOf(true) }
    var wasSelected by remember { mutableStateOf(selected) }

    LaunchedEffect(selected, reducedMotion) {
        val action = resolveShellTabIconAction(
            isFirstComposition = isFirstComposition,
            selected = selected,
            wasSelected = wasSelected,
            reducedMotion = reducedMotion,
        )
        isFirstComposition = false
        wasSelected = selected

        when (action) {
            ShellTabIconAction.SnapRest -> animatables.snapToRest(selected)
            ShellTabIconAction.HoldRest -> Unit
            ShellTabIconAction.AnimateSelect -> animateTabSelect(kind, animatables)
            ShellTabIconAction.AnimateDeselect -> animateDeselect(animatables)
        }
    }

    val unselectedPainter = rememberVectorPainter(image = unselectedIcon)
    val selectedPainter = rememberVectorPainter(image = selectedIcon)
    val pivotOrigin = if (kind == ShellTabMotionKind.Profile) {
        TransformOrigin(0.5f, ShellNavMotionSpec.PROFILE_PIVOT_Y)
    } else {
        TransformOrigin.Center
    }

    // Incoming modifier MUST sit before graphicsLayer so shellPillSlot measures the untransformed 24dp box.
    Box(
        modifier = modifier
            .size(24.dp)
            .graphicsLayer {
                this.transformOrigin = pivotOrigin
                this.scaleX = animatables.scale.value
                this.scaleY = animatables.scale.value
                this.rotationZ = animatables.rotationZ.value
                this.translationY = animatables.translationYDp.value.dp.toPx()
            }
            .drawBehind {
                val fillProgress = animatables.fill.value.coerceIn(0f, 1f)
                val baseTint = lerp(colors.unselectedIcon, colors.selectedIcon, fillProgress)
                val resolvedTint = lerp(
                    baseTint,
                    colors.favoritePulsePeak,
                    animatables.primaryBlend.value.coerceIn(0f, 1f),
                )
                val tintFilter = ColorFilter.tint(resolvedTint)
                val unselectedAlpha = 1f - fillProgress
                if (unselectedAlpha > 0.001f) {
                    with(unselectedPainter) {
                        draw(size = size, alpha = unselectedAlpha, colorFilter = tintFilter)
                    }
                }
                if (fillProgress > 0.001f) {
                    with(selectedPainter) {
                        draw(size = size, alpha = fillProgress, colorFilter = tintFilter)
                    }
                }
            },
    )
}

private suspend fun animateTabSelect(
    kind: ShellTabMotionKind,
    animatables: ShellTabIconAnimatables,
) {
    when (kind) {
        ShellTabMotionKind.Home -> animateHomeSelect(animatables)
        ShellTabMotionKind.Favorites -> animateFavoritesSelect(animatables)
        ShellTabMotionKind.Profile -> animateProfileSelect(animatables)
    }
}

private suspend fun animateHomeSelect(animatables: ShellTabIconAnimatables) {
    val recovery = ShellNavMotionSpec.iconRecoverySpring()
    val startTy = animatables.translationYDp.value
    val startRot = animatables.rotationZ.value
    val startBlend = animatables.primaryBlend.value
    val startScale = ShellNavMotionSpec.resolveIconScaleStart(
        currentScale = animatables.scale.value,
        initialDip = ShellNavMotionSpec.HOME_INITIAL_SCALE,
    )
    coroutineScope {
        launch {
            animatables.fill.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = ShellNavMotionSpec.HOME_FILL_MS,
                    easing = ManaMotionSpec.StandardEasing,
                ),
            )
        }
        launch {
            animatables.translationYDp.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.HOME_TOTAL_MS
                    startTy at 0 using ManaMotionSpec.EmphasizedDecelerate
                    -6.0f at 135 using ManaMotionSpec.StandardEasing
                    1.5f at 295 using ManaMotionSpec.EmphasizedDecelerate
                    0f at 480
                },
            )
        }
        launch {
            animatables.rotationZ.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.HOME_TOTAL_MS
                    startRot at 0 using ManaMotionSpec.EmphasizedDecelerate
                    -14f at 130 using ManaMotionSpec.StandardEasing
                    4f at 300 using ManaMotionSpec.EmphasizedDecelerate
                    0f at 480
                },
            )
        }
        launch {
            if (startScale != animatables.scale.value) {
                animatables.scale.snapTo(startScale)
            }
            animatables.scale.animateTo(
                targetValue = 1f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.HOME_TOTAL_MS
                    startScale at 0 using ManaMotionSpec.EmphasizedDecelerate
                    1.12f at 135 using ManaMotionSpec.StandardEasing
                    0.95f at 295 using ManaMotionSpec.EmphasizedDecelerate
                    1.00f at 480
                },
            )
        }
        launch {
            if (startBlend != 0f) {
                animatables.primaryBlend.animateTo(0f, animationSpec = recovery)
            } else {
                animatables.primaryBlend.snapTo(0f)
            }
        }
    }
}

private suspend fun animateFavoritesSelect(animatables: ShellTabIconAnimatables) {
    val recovery = ShellNavMotionSpec.iconRecoverySpring()
    val startTy = animatables.translationYDp.value
    val startRot = animatables.rotationZ.value
    val startBlend = animatables.primaryBlend.value
    val startScale = animatables.scale.value
    coroutineScope {
        launch {
            animatables.fill.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = ShellNavMotionSpec.FAVORITE_FILL_MS,
                    easing = ManaMotionSpec.StandardEasing,
                ),
            )
        }
        launch {
            animatables.scale.animateTo(
                targetValue = 1f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.FAVORITE_TOTAL_MS
                    startScale at 0 using ManaMotionSpec.EmphasizedDecelerate
                    1.32f at 115 using ManaMotionSpec.StandardEasing
                    0.94f at 220 using ManaMotionSpec.EmphasizedDecelerate
                    1.44f at 340 using ManaMotionSpec.StandardEasing
                    0.97f at 465 using ManaMotionSpec.EmphasizedDecelerate
                    1.00f at 600
                },
            )
        }
        launch {
            animatables.rotationZ.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.FAVORITE_TOTAL_MS
                    startRot at 0 using ManaMotionSpec.EmphasizedDecelerate
                    -9f at 115 using ManaMotionSpec.StandardEasing
                    9f at 275 using ManaMotionSpec.StandardEasing
                    -4f at 425 using ManaMotionSpec.EmphasizedDecelerate
                    0f at 600
                },
            )
        }
        launch {
            if (startTy != 0f) {
                animatables.translationYDp.animateTo(0f, animationSpec = recovery)
            } else {
                animatables.translationYDp.snapTo(0f)
            }
        }
        launch {
            animatables.primaryBlend.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.FAVORITE_TOTAL_MS
                    startBlend at 0 using ManaMotionSpec.EmphasizedDecelerate
                    1f at 110
                    1f at 340 using ManaMotionSpec.StandardEasing
                    0f at 600
                },
            )
        }
    }
}

private suspend fun animateProfileSelect(animatables: ShellTabIconAnimatables) {
    val recovery = ShellNavMotionSpec.iconRecoverySpring()
    val startTy = animatables.translationYDp.value
    val startRot = animatables.rotationZ.value
    val startBlend = animatables.primaryBlend.value
    val startScale = ShellNavMotionSpec.resolveIconScaleStart(
        currentScale = animatables.scale.value,
        initialDip = ShellNavMotionSpec.PROFILE_INITIAL_SCALE,
    )
    coroutineScope {
        launch {
            animatables.fill.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = ShellNavMotionSpec.PROFILE_FILL_MS,
                    easing = ManaMotionSpec.StandardEasing,
                ),
            )
        }
        launch {
            animatables.rotationZ.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.PROFILE_TOTAL_MS
                    startRot at 0 using ManaMotionSpec.EmphasizedDecelerate
                    20f at 140 using ManaMotionSpec.StandardEasing
                    -13f at 305 using ManaMotionSpec.StandardEasing
                    3f at 415 using ManaMotionSpec.EmphasizedDecelerate
                    0f at 500
                },
            )
        }
        launch {
            animatables.translationYDp.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.PROFILE_TOTAL_MS
                    startTy at 0 using ManaMotionSpec.EmphasizedDecelerate
                    -3.5f at 140 using ManaMotionSpec.StandardEasing
                    1.2f at 305 using ManaMotionSpec.EmphasizedDecelerate
                    0f at 500
                },
            )
        }
        launch {
            if (startScale != animatables.scale.value) {
                animatables.scale.snapTo(startScale)
            }
            animatables.scale.animateTo(
                targetValue = 1f,
                animationSpec = keyframes {
                    durationMillis = ShellNavMotionSpec.PROFILE_TOTAL_MS
                    startScale at 0 using ManaMotionSpec.EmphasizedDecelerate
                    1.14f at 160 using ManaMotionSpec.EmphasizedDecelerate
                    1.00f at 500
                },
            )
        }
        launch {
            if (startBlend != 0f) {
                animatables.primaryBlend.animateTo(0f, animationSpec = recovery)
            } else {
                animatables.primaryBlend.snapTo(0f)
            }
        }
    }
}

private suspend fun animateDeselect(animatables: ShellTabIconAnimatables) {
    // Immediate cancellation + high-damping recovery from current mid-flight pose.
    val recovery = ShellNavMotionSpec.iconRecoverySpring()
    coroutineScope {
        launch {
            animatables.fill.animateTo(0f, animationSpec = ShellNavMotionSpec.iconDeselectFillSpec())
        }
        launch { animatables.scale.animateTo(1f, animationSpec = recovery) }
        launch { animatables.rotationZ.animateTo(0f, animationSpec = recovery) }
        launch { animatables.translationYDp.animateTo(0f, animationSpec = recovery) }
        launch { animatables.primaryBlend.animateTo(0f, animationSpec = recovery) }
    }
}
