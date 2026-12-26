package me.sunzheng.mana.ui.motion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.theme.LocalManaFavoriteStatusColors
import me.sunzheng.mana.ui.theme.ManaFavoriteStatusColors

/** Test tag for the favorite chip's delayed independent loading indicator. */
const val FavoriteChipProgressTestTag = "mana-detail-favorite-progress"

private const val FAVORITE_PROGRESS_DELAY_MS = 120L
private const val FAVORITE_PROGRESS_FADE_IN_MS = 120
private const val FAVORITE_PROGRESS_EXPAND_MS = 160
private const val FAVORITE_PROGRESS_FADE_OUT_MS = 100
private const val FAVORITE_PROGRESS_SHRINK_MS = 120
private const val FAVORITE_LABEL_COLOR_DURATION_MS = 160
private const val FAVORITE_REDUCED_PROGRESS_FRACTION = 0.75f

/**
 * Maps a favorite status index (`0..5`) to its semantic label color token (locked F-2 / D2b-1).
 *
 * Out-of-range values fall back to [ManaFavoriteStatusColors.uncollected].
 */
internal fun resolveFavoriteStatusLabelColor(
    status: Int,
    colors: ManaFavoriteStatusColors,
): Color = when (status) {
    1 -> colors.wish
    2 -> colors.watched
    3 -> colors.watching
    4 -> colors.pause
    5 -> colors.abandoned
    else -> colors.uncollected
}

private val FAVORITE_PROGRESS_SIZE = 16.dp
private val FAVORITE_PROGRESS_STROKE = 2.dp
private val FAVORITE_PROGRESS_SPACING = 8.dp

/**
 * Favorite status chip using 2a-A semantics (Gap-4 / FIX-2):
 * - Keeps the previously confirmed label visible while [isUpdating] is true;
 * - Disables re-entry without dimming label or container colors to M3 disabled alpha;
 * - Shows a 16dp/2dp primary progress ring on the left only after a 120ms delay;
 * - Animates chip width smoothly via `androidx.compose.animation.animateContentSize`;
 * - Under reduced motion, skips horizontal/width animations and renders a static 75% ring;
 * - Emits `SegmentTick` haptics on dropdown selection and exposes localized `stateDescription`.
 */
@Composable
fun FavoriteStatusChipWithLoading(
    status: Int,
    isUpdating: Boolean,
    onSelect: (Int) -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val labels = stringArrayResource(R.array.favorite_status_values)
    val updatingDescription = stringResource(R.string.compose_detail_favorite_updating)
    val haptic = LocalHapticFeedback.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showProgress by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isUpdating) {
        if (isUpdating) {
            delay(FAVORITE_PROGRESS_DELAY_MS)
            showProgress = true
        } else {
            showProgress = false
        }
    }

    val favoriteColors = LocalManaFavoriteStatusColors.current
    val targetLabelColor = resolveFavoriteStatusLabelColor(status, favoriteColors)
    val labelColor by if (reducedMotion) {
        rememberUpdatedState(targetLabelColor)
    } else {
        animateColorAsState(
            targetValue = targetLabelColor,
            animationSpec = tween(
                durationMillis = FAVORITE_LABEL_COLOR_DURATION_MS,
                easing = ManaMotionSpec.StandardEasing,
            ),
            label = "FavoriteChipLabelColor",
        )
    }
    val defaultColors = AssistChipDefaults.assistChipColors()
    val chipColors = AssistChipDefaults.assistChipColors(
        labelColor = labelColor,
        disabledContainerColor = defaultColors.containerColor,
        disabledLabelColor = labelColor,
        disabledLeadingIconContentColor = defaultColors.leadingIconContentColor,
        disabledTrailingIconContentColor = defaultColors.trailingIconContentColor,
    )
    val chipBorder = AssistChipDefaults.assistChipBorder(
        enabled = !isUpdating,
        borderColor = MaterialTheme.colorScheme.outlineVariant,
        disabledBorderColor = MaterialTheme.colorScheme.outlineVariant,
    )
    val chipModifier = modifier
        .testTag(testTag)
        .semantics {
            if (isUpdating) {
                stateDescription = updatingDescription
            }
        }
        .let { base ->
            if (reducedMotion) {
                base
            } else {
                base.animateContentSize(animationSpec = ManaMotionSpec.spatialDefault())
            }
        }

    val enterTransition: EnterTransition = if (reducedMotion) {
        EnterTransition.None
    } else {
        fadeIn(
            animationSpec = tween(
                durationMillis = FAVORITE_PROGRESS_FADE_IN_MS,
                easing = ManaMotionSpec.EmphasizedDecelerate,
            ),
        ) + expandHorizontally(
            animationSpec = tween(
                durationMillis = FAVORITE_PROGRESS_EXPAND_MS,
                easing = ManaMotionSpec.EmphasizedDecelerate,
            ),
            expandFrom = Alignment.Start,
        )
    }
    val exitTransition: ExitTransition = if (reducedMotion) {
        ExitTransition.None
    } else {
        fadeOut(
            animationSpec = tween(
                durationMillis = FAVORITE_PROGRESS_FADE_OUT_MS,
                easing = ManaMotionSpec.EmphasizedAccelerate,
            ),
        ) + shrinkHorizontally(
            animationSpec = tween(
                durationMillis = FAVORITE_PROGRESS_SHRINK_MS,
                easing = ManaMotionSpec.EmphasizedAccelerate,
            ),
            shrinkTowards = Alignment.Start,
        )
    }

    Box {
        AssistChip(
            onClick = { if (!isUpdating) expanded = true },
            enabled = !isUpdating,
            colors = chipColors,
            border = chipBorder,
            label = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(
                        visible = showProgress,
                        enter = enterTransition,
                        exit = exitTransition,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (reducedMotion) {
                                CircularProgressIndicator(
                                    progress = { FAVORITE_REDUCED_PROGRESS_FRACTION },
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = FAVORITE_PROGRESS_STROKE,
                                    modifier = Modifier
                                        .size(FAVORITE_PROGRESS_SIZE)
                                        .testTag(FavoriteChipProgressTestTag),
                                )
                            } else {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = FAVORITE_PROGRESS_STROKE,
                                    modifier = Modifier
                                        .size(FAVORITE_PROGRESS_SIZE)
                                        .testTag(FavoriteChipProgressTestTag),
                                )
                            }
                            Spacer(modifier = Modifier.width(FAVORITE_PROGRESS_SPACING))
                        }
                    }
                    Text(text = labels.getOrElse(status) { labels.first() })
                }
            },
            modifier = chipModifier,
        )
        DropdownMenu(
            expanded = expanded && !isUpdating,
            onDismissRequest = { expanded = false },
        ) {
            labels.forEachIndexed { index, label ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = label,
                            color = resolveFavoriteStatusLabelColor(index, favoriteColors),
                        )
                    },
                    onClick = {
                        expanded = false
                        haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(index)
                    },
                )
            }
        }
    }
}
