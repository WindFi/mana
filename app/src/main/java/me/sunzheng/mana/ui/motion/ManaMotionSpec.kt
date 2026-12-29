package me.sunzheng.mana.ui.motion

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/**
 * Shared Material 3 Expressive motion tokens for Mana Compose UI.
 *
 * Contains pure easing curves, spring specifications, and reduced-motion detection.
 * Color literals are strictly forbidden in this module.
 */
object ManaMotionSpec {
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.70f, 0.10f, 1.00f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.30f, 0.00f, 0.80f, 0.15f)
    val StandardEasing: Easing = CubicBezierEasing(0.20f, 0.00f, 0.00f, 1.00f)
    val StandardAccelerate: Easing = CubicBezierEasing(0.30f, 0.00f, 1.00f, 1.00f)

    fun <T> spatialFast(): SpringSpec<T> = spring(
        dampingRatio = 0.6f,
        stiffness = 800f,
    )

    fun <T> spatialWordmark(): SpringSpec<T> = spring(
        dampingRatio = 0.62f,
        stiffness = 700f,
    )

    fun <T> spatialDefault(): SpringSpec<T> = spring(
        dampingRatio = 0.8f,
        stiffness = 380f,
    )

    fun <T> spatialNoOvershoot(): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 380f,
    )

    fun <T> effectsFast(): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 3800f,
    )

    fun <T> effectsDefault(): SpringSpec<T> = spring(
        dampingRatio = 1.0f,
        stiffness = 1600f,
    )
}

internal fun resolveReducedMotion(
    animatorDurationScale: Float,
    transitionAnimationScale: Float,
): Boolean = animatorDurationScale == 0f || transitionAnimationScale == 0f

/**
 * Returns true when system animation scales request reduced motion.
 */
fun isReducedMotionEnabled(context: Context): Boolean {
    val resolver = context.contentResolver
    val animatorScale = readGlobalFloatSetting(
        resolver = resolver,
        key = Settings.Global.ANIMATOR_DURATION_SCALE,
        defaultValue = 1f,
    )
    val transitionScale = readGlobalFloatSetting(
        resolver = resolver,
        key = Settings.Global.TRANSITION_ANIMATION_SCALE,
        defaultValue = 1f,
    )
    return resolveReducedMotion(
        animatorDurationScale = animatorScale,
        transitionAnimationScale = transitionScale,
    )
}

private fun readGlobalFloatSetting(
    resolver: android.content.ContentResolver,
    key: String,
    defaultValue: Float,
): Float = runCatching {
    Settings.Global.getFloat(resolver, key, defaultValue)
}.getOrDefault(defaultValue)

/**
 * Optional hoisted reduced-motion flag provided by the app shell so scrolling items avoid
 * querying Settings.Global on every newly composed node. Falls back to [isReducedMotionEnabled]
 * when null (e.g. previews and isolated tests).
 */
val LocalReducedMotion = staticCompositionLocalOf<Boolean?> { null }

/**
 * Remembers the reduced-motion flag for the current Compose context.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val localReducedMotion = LocalReducedMotion.current
    if (localReducedMotion != null) return localReducedMotion
    val view = LocalView.current
    val context = LocalContext.current
    return remember(context, view.isInEditMode) {
        if (view.isInEditMode) false else isReducedMotionEnabled(context)
    }
}
