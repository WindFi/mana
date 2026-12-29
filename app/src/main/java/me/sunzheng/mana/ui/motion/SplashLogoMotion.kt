package me.sunzheng.mana.ui.motion

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Build
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.theme.LocalManaSplashThemeKey
import me.sunzheng.mana.ui.theme.SplashThemeKey
import me.sunzheng.mana.ui.theme.SplashThemeRegistry
import me.sunzheng.mana.ui.theme.SplashThemeSpec

internal const val DEFAULT_SPLASH_RULE_ALPHA = 0.92f
internal const val DEFAULT_SPLASH_LIGHT_SYSTEM_BAR_ICONS = true

internal const val SPLASH_LETTER_M_DELAY_MS = 8L
internal const val SPLASH_LETTER_A_DELAY_MS = 64L
internal const val SPLASH_RULE_DELAY_MS = 120L
internal const val SPLASH_LETTER_ALPHA_DURATION_MS = 120
internal const val SPLASH_LETTER_TRANSLATE_DURATION_MS = 220
internal const val SPLASH_LETTER_SCALE_WINDOW_MS = 320L
internal const val SPLASH_RULE_WIDTH_DURATION_MS = 220
internal const val SPLASH_RULE_ALPHA_DURATION_MS = 80
internal const val SPLASH_LOCKUP_HOLD_MS = 640L
internal const val SPLASH_EXIT_RULE_WIDTH_DURATION_MS = 140
internal const val SPLASH_EXIT_RULE_ALPHA_DURATION_MS = 120
internal const val SPLASH_EXIT_LOGO_ALPHA_DURATION_MS = 160
internal const val SPLASH_EXIT_LOGO_SCALE_DURATION_MS = 200
internal const val SPLASH_EXIT_BG_DELAY_MS = 80L
internal const val SPLASH_EXIT_BG_DURATION_MS = 180
internal const val SPLASH_REDUCED_MOTION_HOLD_MS = 120L

internal const val SPLASH_LETTER_INITIAL_TRANSLATE_Y_DP = 16f
internal const val SPLASH_LETTER_INITIAL_SCALE = 0.86f
internal const val SPLASH_RULE_WIDTH_DP = 112f
internal const val SPLASH_RULE_HEIGHT_DP = 3f
internal const val SPLASH_RULE_CORNER_RADIUS_DP = 1.5f
internal const val SPLASH_RULE_OFFSET_Y_DP = 46f
internal const val SPLASH_EXIT_TARGET_SCALE = 1.06f

/**
 * Immutable multi-theme color and bar token set for the Option D kinetic wordmark splash.
 *
 * Resolution priority:
 * 1. Explicit [tokens] parameter passed to [SplashLogoMotion]
 * 2. Snapshot resolved from `manaSplash*` attributes before `installSplashScreen()` (FIX-4a)
 * 3. Default brand red / white resource fallbacks
 */
@Immutable
data class SplashThemeTokens(
    val background: Color,
    val wordmark: Color,
    val rule: Color,
    val ruleAlpha: Float = DEFAULT_SPLASH_RULE_ALPHA,
    val lightSystemBarIcons: Boolean = DEFAULT_SPLASH_LIGHT_SYSTEM_BAR_ICONS,
)

/**
 * Pure Kotlin helper that combines resolved theme attribute values with resource fallbacks.
 */
internal fun resolveSplashThemeTokensOrDefaults(
    resolvedBackground: Int?,
    resolvedWordmark: Int?,
    resolvedRule: Int?,
    resolvedRuleAlpha: Float?,
    resolvedLightSystemBarIcons: Boolean?,
    fallbackBackground: Int,
    fallbackWordmark: Int,
    fallbackRule: Int,
    fallbackRuleAlpha: Float = DEFAULT_SPLASH_RULE_ALPHA,
    fallbackLightSystemBarIcons: Boolean = DEFAULT_SPLASH_LIGHT_SYSTEM_BAR_ICONS,
): SplashThemeTokens = SplashThemeTokens(
    background = Color(resolvedBackground ?: fallbackBackground),
    wordmark = Color(resolvedWordmark ?: fallbackWordmark),
    rule = Color(resolvedRule ?: fallbackRule),
    ruleAlpha = (resolvedRuleAlpha ?: fallbackRuleAlpha).coerceIn(0f, 1f),
    lightSystemBarIcons = resolvedLightSystemBarIcons ?: fallbackLightSystemBarIcons,
)

/**
 * Snapshots all 5 `manaSplash*` attributes from [theme].
 *
 * FIX-4a: Call this in `MainActivity.onCreate()` before `installSplashScreen()`, because
 * `installSplashScreen()` switches the Activity theme to `postSplashScreenTheme`, which does
 * not declare `manaSplash*` attributes.
 */
fun resolveSplashThemeTokens(
    theme: Resources.Theme,
    resources: Resources,
    fallbackSpec: SplashThemeSpec = SplashThemeRegistry.Default.resolve(SplashThemeKey.LIGHT),
): SplashThemeTokens {
    val fallbackBackground = resolveColorRes(resources, fallbackSpec.fallbackBackgroundRes, theme)
    val fallbackWordmark = resolveColorRes(resources, fallbackSpec.fallbackWordmarkRes, theme)
    val fallbackRule = resolveColorRes(resources, fallbackSpec.fallbackRuleRes, theme)
    return resolveSplashThemeTokensOrDefaults(
        resolvedBackground = resolveColorAttr(theme, resources, R.attr.manaSplashBackground),
        resolvedWordmark = resolveColorAttr(theme, resources, R.attr.manaSplashWordmark),
        resolvedRule = resolveColorAttr(theme, resources, R.attr.manaSplashRule),
        resolvedRuleAlpha = resolveFloatAttr(theme, R.attr.manaSplashRuleAlpha),
        resolvedLightSystemBarIcons = resolveBooleanAttr(theme, R.attr.manaSplashLightSystemBarIcons),
        fallbackBackground = fallbackBackground,
        fallbackWordmark = fallbackWordmark,
        fallbackRule = fallbackRule,
        fallbackRuleAlpha = fallbackSpec.fallbackRuleAlpha,
        fallbackLightSystemBarIcons = fallbackSpec.fallbackLightSystemBarIcons,
    )
}

private fun resolveColorRes(
    resources: Resources,
    @ColorRes resId: Int,
    theme: Resources.Theme,
): Int = ResourcesCompat.getColor(resources, resId, theme)

private fun resolveColorAttr(
    theme: Resources.Theme,
    resources: Resources,
    @AttrRes attrId: Int,
): Int? {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrId, tv, true)) return null
    return when {
        tv.resourceId != 0 -> runCatching {
            ResourcesCompat.getColor(resources, tv.resourceId, theme)
        }.getOrNull()
        tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> tv.data
        else -> null
    }
}

private fun resolveFloatAttr(
    theme: Resources.Theme,
    @AttrRes attrId: Int,
): Float? {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrId, tv, true)) return null
    return if (tv.type == TypedValue.TYPE_FLOAT) tv.float else null
}

private fun resolveBooleanAttr(
    theme: Resources.Theme,
    @AttrRes attrId: Int,
): Boolean? {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrId, tv, true)) return null
    return if (tv.type == TypedValue.TYPE_INT_BOOLEAN) tv.data != 0 else null
}

/**
 * Remembers [SplashThemeTokens] using 3-tier priority:
 * explicit [tokens] > current theme `manaSplash*` attrs > [SplashThemeRegistry] fallback for [themeKey].
 */
@Composable
fun rememberSplashThemeTokens(
    tokens: SplashThemeTokens? = null,
    themeKey: SplashThemeKey = LocalManaSplashThemeKey.current,
): SplashThemeTokens {
    val context = LocalContext.current
    val resources = LocalResources.current
    val fallbackSpec = remember(themeKey) {
        SplashThemeRegistry.Default.resolve(themeKey)
    }
    return remember(tokens, context, resources, fallbackSpec) {
        tokens ?: resolveSplashThemeTokens(context.theme, resources, fallbackSpec)
    }
}

/**
 * Option D kinetic wordmark cold-start splash overlay (E3 balanced stagger, 900ms timeline,
 * content-gated).
 *
 * Timeline:
 * - 0..8ms: pure splash background handoff
 * - 8ms: letter M fades (120ms), translates (+16dp -> 0, 220ms), and springs (0.86 -> 1.0,
 *   320ms window); visibly present on 60Hz frame 1 (16.7ms)
 * - 64ms: letter a enters with 56ms stagger (same curves)
 * - 120ms: brand rule expands (0 -> 112dp, 220ms) and fades in to ruleAlpha (80ms)
 * - 384..640ms: static lockup hold (rule full at 340ms), gated on [contentReady]
 * - Exit (260ms): rule retracts, wordmark fades/scales to 1.06x, at +80ms (720ms) calls
 *   [onReleaseSystemBars] and fades background out over 180ms, then calls [onFinished].
 */
@Composable
fun SplashLogoMotion(
    start: Boolean,
    contentReady: Boolean,
    onFirstFrame: () -> Unit,
    onReleaseSystemBars: () -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: SplashThemeTokens? = null,
    systemBarsReleased: Boolean = false,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val resolvedTokens = rememberSplashThemeTokens(tokens)
    val currentOnFirstFrame = rememberUpdatedState(onFirstFrame)
    val currentOnReleaseSystemBars = rememberUpdatedState(onReleaseSystemBars)
    val currentOnFinished = rememberUpdatedState(onFinished)
    val currentContentReady = rememberUpdatedState(contentReady)

    val letterMAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val letterMTranslateY = remember { Animatable(if (reducedMotion) 0f else SPLASH_LETTER_INITIAL_TRANSLATE_Y_DP) }
    val letterMScale = remember { Animatable(if (reducedMotion) 1f else SPLASH_LETTER_INITIAL_SCALE) }

    val letterAAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val letterATranslateY = remember { Animatable(if (reducedMotion) 0f else SPLASH_LETTER_INITIAL_TRANSLATE_Y_DP) }
    val letterAScale = remember { Animatable(if (reducedMotion) 1f else SPLASH_LETTER_INITIAL_SCALE) }

    val ruleWidthFraction = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val ruleAlpha = remember { Animatable(if (reducedMotion) resolvedTokens.ruleAlpha else 0f) }

    val wordmarkAlpha = remember { Animatable(1f) }
    val wordmarkScale = remember { Animatable(1f) }
    val backgroundAlpha = remember { Animatable(1f) }

    val view = LocalView.current
    if (!systemBarsReleased && !view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity() ?: return@SideEffect
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !resolvedTokens.lightSystemBarIcons
                isAppearanceLightNavigationBars = !resolvedTokens.lightSystemBarIcons
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.window.isNavigationBarContrastEnforced = false
            }
            @Suppress("DEPRECATION")
            activity.window.navigationBarColor = resolvedTokens.background.toArgb()
        }
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        currentOnFirstFrame.value()
    }

    LaunchedEffect(start, reducedMotion, resolvedTokens.ruleAlpha) {
        if (!start) return@LaunchedEffect

        if (reducedMotion) {
            letterMAlpha.snapTo(1f)
            letterMTranslateY.snapTo(0f)
            letterMScale.snapTo(1f)
            letterAAlpha.snapTo(1f)
            letterATranslateY.snapTo(0f)
            letterAScale.snapTo(1f)
            ruleWidthFraction.snapTo(1f)
            ruleAlpha.snapTo(resolvedTokens.ruleAlpha)
            wordmarkAlpha.snapTo(1f)
            wordmarkScale.snapTo(1f)
            backgroundAlpha.snapTo(1f)

            delay(SPLASH_REDUCED_MOTION_HOLD_MS)
            if (!currentContentReady.value) {
                snapshotFlow { currentContentReady.value }.first { it }
            }
            currentOnReleaseSystemBars.value()
            currentOnFinished.value()
            return@LaunchedEffect
        }

        try {
            coroutineScope {
                val entryJobs = listOf(
                    launch {
                        delay(SPLASH_LETTER_M_DELAY_MS)
                        animateLetterIn(letterMAlpha, letterMTranslateY, letterMScale)
                    },
                    launch {
                        delay(SPLASH_LETTER_A_DELAY_MS)
                        animateLetterIn(letterAAlpha, letterATranslateY, letterAScale)
                    },
                    launch {
                        delay(SPLASH_RULE_DELAY_MS)
                        coroutineScope {
                            launch {
                                ruleWidthFraction.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(
                                        durationMillis = SPLASH_RULE_WIDTH_DURATION_MS,
                                        easing = ManaMotionSpec.EmphasizedDecelerate,
                                    ),
                                )
                            }
                            launch {
                                ruleAlpha.animateTo(
                                    targetValue = resolvedTokens.ruleAlpha,
                                    animationSpec = tween(
                                        durationMillis = SPLASH_RULE_ALPHA_DURATION_MS,
                                        easing = ManaMotionSpec.EmphasizedDecelerate,
                                    ),
                                )
                            }
                        }
                    },
                )

                delay(SPLASH_LOCKUP_HOLD_MS)
                entryJobs.forEach { it.cancel() }
            }

            // Lock to exact static frame before waiting for contentReady.
            letterMAlpha.snapTo(1f)
            letterMTranslateY.snapTo(0f)
            letterMScale.snapTo(1f)
            letterAAlpha.snapTo(1f)
            letterATranslateY.snapTo(0f)
            letterAScale.snapTo(1f)
            ruleWidthFraction.snapTo(1f)
            ruleAlpha.snapTo(resolvedTokens.ruleAlpha)

            if (!currentContentReady.value) {
                snapshotFlow { currentContentReady.value }.first { it }
            }

            coroutineScope {
                val exitJobs = listOf(
                    launch {
                        ruleWidthFraction.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = SPLASH_EXIT_RULE_WIDTH_DURATION_MS,
                                easing = ManaMotionSpec.StandardEasing,
                            ),
                        )
                    },
                    launch {
                        ruleAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = SPLASH_EXIT_RULE_ALPHA_DURATION_MS,
                                easing = ManaMotionSpec.StandardEasing,
                            ),
                        )
                    },
                    launch {
                        wordmarkAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = SPLASH_EXIT_LOGO_ALPHA_DURATION_MS,
                                easing = ManaMotionSpec.StandardEasing,
                            ),
                        )
                    },
                    launch {
                        wordmarkScale.animateTo(
                            targetValue = SPLASH_EXIT_TARGET_SCALE,
                            animationSpec = tween(
                                durationMillis = SPLASH_EXIT_LOGO_SCALE_DURATION_MS,
                                easing = ManaMotionSpec.StandardAccelerate,
                            ),
                        )
                    },
                )

                delay(SPLASH_EXIT_BG_DELAY_MS)
                currentOnReleaseSystemBars.value()
                backgroundAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = SPLASH_EXIT_BG_DURATION_MS,
                        easing = ManaMotionSpec.StandardEasing,
                    ),
                )
                exitJobs.joinAll()
            }
            currentOnFinished.value()
        } catch (e: CancellationException) {
            throw e
        }
    }

    val blockTouch = backgroundAlpha.value > 0.2f
    Box(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics { }
            .then(
                if (blockTouch) {
                    Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = backgroundAlpha.value }
                .background(resolvedTokens.background),
        )

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(240.dp)
                .graphicsLayer {
                    alpha = wordmarkAlpha.value
                    scaleX = wordmarkScale.value
                    scaleY = wordmarkScale.value
                },
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_splash_wordmark_m),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(resolvedTokens.wordmark),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = letterMAlpha.value
                        translationY = letterMTranslateY.value.dp.toPx()
                        scaleX = letterMScale.value
                        scaleY = letterMScale.value
                        transformOrigin = TransformOrigin(0.4084f, 0.4963f)
                    },
            )
            Image(
                painter = painterResource(id = R.drawable.ic_splash_wordmark_a),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(resolvedTokens.wordmark),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = letterAAlpha.value
                        translationY = letterATranslateY.value.dp.toPx()
                        scaleX = letterAScale.value
                        scaleY = letterAScale.value
                        transformOrigin = TransformOrigin(0.6365f, 0.5291f)
                    },
            )
            Canvas(
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(y = SPLASH_RULE_OFFSET_Y_DP.dp)
                    .size(width = SPLASH_RULE_WIDTH_DP.dp, height = SPLASH_RULE_HEIGHT_DP.dp),
            ) {
                val fraction = ruleWidthFraction.value.coerceIn(0f, 1f)
                val alpha = ruleAlpha.value.coerceIn(0f, 1f)
                if (fraction > 0f && alpha > 0f && size.width > 0f && size.height > 0f) {
                    val drawWidth = size.width * fraction
                    val left = (size.width - drawWidth) / 2f
                    val radius = SPLASH_RULE_CORNER_RADIUS_DP.dp.toPx()
                    drawRoundRect(
                        color = resolvedTokens.rule.copy(alpha = alpha),
                        topLeft = Offset(x = left, y = 0f),
                        size = Size(width = drawWidth, height = size.height),
                        cornerRadius = CornerRadius(x = radius, y = radius),
                    )
                }
            }
        }
    }
}

private suspend fun animateLetterIn(
    alpha: Animatable<Float, *>,
    translateY: Animatable<Float, *>,
    scale: Animatable<Float, *>,
) = coroutineScope {
    launch {
        alpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = SPLASH_LETTER_ALPHA_DURATION_MS,
                easing = ManaMotionSpec.EmphasizedDecelerate,
            ),
        )
    }
    launch {
        translateY.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                durationMillis = SPLASH_LETTER_TRANSLATE_DURATION_MS,
                easing = ManaMotionSpec.EmphasizedDecelerate,
            ),
        )
    }
    val scaleJob = launch {
        scale.animateTo(
            targetValue = 1f,
            animationSpec = ManaMotionSpec.spatialWordmark(),
        )
    }
    delay(SPLASH_LETTER_SCALE_WINDOW_MS)
    scaleJob.cancel()
    scale.snapTo(1f)
}

private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context != null) {
        if (context is Activity) return context
        context = (context as? ContextWrapper)?.baseContext
    }
    return null
}
