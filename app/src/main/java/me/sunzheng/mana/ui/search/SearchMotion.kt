package me.sunzheng.mana.ui.search

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import me.sunzheng.mana.ui.components.ManaStateViews
import me.sunzheng.mana.ui.navigation.ManaRoutes

/**
 * CompositionLocal allowing tests or accessibility settings to force reduced motion.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

private const val MAX_STAGGERED_FIRST_PAGE_ITEMS = 8
private const val STAGGER_STEP_DELAY_MS = 24
private const val STAGGER_DURATION_MS = 180
private const val SKELETON_REVEAL_DURATION_MS = 220

private val isRunningInAndroidTest: Boolean by lazy {
    runCatching {
        Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        true
    }.getOrDefault(false)
}

internal fun readAnimatorDurationScale(context: Context): Float =
    runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)

/**
 * Returns `true` when motion should be reduced (explicit [LocalReduceMotion],
 * system `ANIMATOR_DURATION_SCALE <= 0f`, or Compose instrumentation test runner).
 */
@Composable
fun rememberSearchReduceMotion(): Boolean {
    if (LocalReduceMotion.current || isRunningInAndroidTest) return true
    val context = LocalContext.current
    return remember(context) {
        readAnimatorDurationScale(context) <= 0f
    }
}

/**
 * Expressive route transitions for [ManaRoutes.SEARCH].
 * Detail navigation MUST preserve `KeepUntilTransitionsFinished` so `sharedBangumiCover` flight
 * matches source bounds without degeneration (architecture v2.1 §7.3 V3-B).
 */
object SearchMotion {

    private val expressiveScheme: MotionScheme = MotionScheme.expressive()

    fun enterTransition(reduceMotion: Boolean = false): EnterTransition {
        if (reduceMotion) return EnterTransition.None
        return fadeIn(animationSpec = expressiveScheme.defaultEffectsSpec()) +
            slideInVertically(
                animationSpec = expressiveScheme.defaultSpatialSpec<IntOffset>(),
                initialOffsetY = { fullHeight -> (fullHeight * 0.04f).toInt() },
            )
    }

    fun popExitTransition(reduceMotion: Boolean = false): ExitTransition {
        if (reduceMotion) return ExitTransition.None
        return fadeOut(animationSpec = expressiveScheme.defaultEffectsSpec()) +
            slideOutVertically(
                animationSpec = expressiveScheme.defaultSpatialSpec<IntOffset>(),
                targetOffsetY = { fullHeight -> (fullHeight * 0.04f).toInt() },
            )
    }

    fun AnimatedContentTransitionScope<NavBackStackEntry>.exitTransition(
        reduceMotion: Boolean = false,
    ): ExitTransition =
        if (targetState.destination.route == ManaRoutes.DETAIL) {
            ExitTransition.KeepUntilTransitionsFinished
        } else if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = expressiveScheme.defaultEffectsSpec())
        }
}

/**
 * Vertical expand/collapse visibility using M3 Expressive motion specs, gated by [rememberSearchReduceMotion].
 */
@Composable
fun SearchExpandVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val reduceMotion = rememberSearchReduceMotion()
    val motionScheme = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                expandVertically(animationSpec = motionScheme.fastSpatialSpec())
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
                shrinkVertically(animationSpec = motionScheme.fastSpatialSpec())
        },
        content = content,
    )
}

/**
 * Horizontal expand/collapse visibility for inline controls (clear button, filter count badge).
 */
@Composable
fun SearchHorizontalExpandVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val reduceMotion = rememberSearchReduceMotion()
    val motionScheme = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                expandHorizontally(animationSpec = motionScheme.fastSpatialSpec())
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
                shrinkHorizontally(animationSpec = motionScheme.fastSpatialSpec())
        },
        content = content,
    )
}

/**
 * Applies `animateContentSize(fastSpatialSpec)` unless reduced motion is active.
 */
@Composable
fun Modifier.searchContentSizeAnimation(): Modifier {
    if (rememberSearchReduceMotion()) return this
    return animateContentSize(animationSpec = MaterialTheme.motionScheme.fastSpatialSpec())
}

/**
 * Test-safe skeleton loading state:
 * - Falls back immediately to static [ManaStateViews.Loading] when [rememberSearchReduceMotion] is `true`;
 * - Otherwise performs a finite reveal transition (never an infinite animation, so `waitForIdle()` never hangs).
 */
@Composable
fun SearchLoadingSkeleton(
    modifier: Modifier = Modifier,
    rows: Int = 5,
) {
    val reduceMotion = rememberSearchReduceMotion()
    if (reduceMotion) {
        ManaStateViews.Loading(modifier = modifier, rows = rows)
        return
    }
    val alphaAnim = remember { Animatable(0.68f) }
    LaunchedEffect(Unit) {
        alphaAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = SKELETON_REVEAL_DURATION_MS),
        )
    }
    ManaStateViews.Loading(
        modifier = modifier.graphicsLayer { alpha = alphaAnim.value },
        rows = rows,
    )
}

/**
 * Applies a subtle finite staggered entrance only to the initial first-page items (indices 0..7).
 * Pagination batches (`isFirstPageBatch == false` or `index >= 8`) render immediately with zero replay.
 */
@Composable
fun Modifier.searchStaggeredItemEntrance(
    itemKey: Any,
    index: Int,
    isFirstPageBatch: Boolean,
): Modifier {
    val reduceMotion = rememberSearchReduceMotion()
    if (reduceMotion || !isFirstPageBatch || index !in 0 until MAX_STAGGERED_FIRST_PAGE_ITEMS) {
        return this
    }
    var animated by remember(itemKey) { mutableStateOf(false) }
    val alpha = remember(itemKey) { Animatable(if (animated) 1f else 0f) }
    val offsetY = remember(itemKey) { Animatable(if (animated) 0f else 18f) }
    LaunchedEffect(itemKey) {
        if (!animated) {
            val delay = index * STAGGER_STEP_DELAY_MS
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = STAGGER_DURATION_MS, delayMillis = delay),
            )
            offsetY.snapTo(0f)
            animated = true
        }
    }
    return graphicsLayer {
        this.alpha = alpha.value
        translationY = offsetY.value * (1f - alpha.value)
    }
}
