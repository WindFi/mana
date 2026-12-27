package me.sunzheng.mana.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.sunzheng.mana.ThemeMode

/**
 * 品牌回退配色（S+ 之外的设备）。取自旧主题的 `@color/colorPrimary` 红色系，
 * 其余角色沿用 Material 3 基线以保持对比度达标（见 `ManaColorSchemeTest`）。
 */
val ManaLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFFE62117),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDAD5),
    onPrimaryContainer = Color(0xFF410001),
    inversePrimary = Color(0xFFFFB4A8),
    secondary = Color(0xFF775651),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDAD5),
    onSecondaryContainer = Color(0xFF2C1512),
    tertiary = Color(0xFF705C2E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFBDD9D),
    onTertiaryContainer = Color(0xFF251A00),
    surfaceTint = Color(0xFFE62117),
)

val ManaDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFB4A8),
    onPrimary = Color(0xFF690000),
    primaryContainer = Color(0xFF930005),
    onPrimaryContainer = Color(0xFFFFDAD5),
    inversePrimary = Color(0xFFE62117),
    secondary = Color(0xFFE7BDB5),
    onSecondary = Color(0xFF442925),
    secondaryContainer = Color(0xFF5D3F3B),
    onSecondaryContainer = Color(0xFFFFDAD5),
    tertiary = Color(0xFFDEC48A),
    onTertiary = Color(0xFF3E2E04),
    tertiaryContainer = Color(0xFF574400),
    onTertiaryContainer = Color(0xFFFBDD9D),
    surfaceTint = Color(0xFFFFB4A8),
)

/** 当前是否处于深色主题；供需要区分深浅色的品牌组件（如一级页 AppBar）读取。 */
val LocalManaDarkTheme = staticCompositionLocalOf { false }

/** 一级页 AppBar 容器色：浅色 `#E62117` → 深色 surface，和整页共用同一个主题进度。 */
val LocalManaBrandContainerColor = staticCompositionLocalOf { ManaLightColorScheme.primary }

/** 一级页 AppBar 前景色：浅色 onPrimary → 深色 onSurface，同样跟随主题进度。 */
val LocalManaBrandContentColor = staticCompositionLocalOf { ManaLightColorScheme.onPrimary }

/**
 * Semantic text colors for the 6 favorite status chip states (locked F-2 + D2b-1).
 *
 * Reuses 3 M3 roles (`uncollected`=`onSurfaceVariant`, `pause`=`tertiary`, `abandoned`=`error`)
 * and adds 3 WCAG AA (>= 4.5:1) hues (amber/green/indigo), lerped on the same progress clock as M3.
 */
@Immutable
data class ManaFavoriteStatusColors(
    val uncollected: Color,
    val wish: Color,
    val watched: Color,
    val watching: Color,
    val pause: Color,
    val abandoned: Color,
)

private val ManaLightFavoriteWishColor = Color(0xFFB24D00)
private val ManaLightFavoriteWatchedColor = Color(0xFF386A20)
private val ManaLightFavoriteWatchingColor = Color(0xFF0061A4)

private val ManaDarkFavoriteWishColor = Color(0xFFFFB686)
private val ManaDarkFavoriteWatchedColor = Color(0xFF9CD67D)
private val ManaDarkFavoriteWatchingColor = Color(0xFF9ECAFF)

internal fun favoriteStatusColorsFor(
    colorScheme: ColorScheme,
    isDark: Boolean,
): ManaFavoriteStatusColors = ManaFavoriteStatusColors(
    uncollected = colorScheme.onSurfaceVariant,
    wish = if (isDark) ManaDarkFavoriteWishColor else ManaLightFavoriteWishColor,
    watched = if (isDark) ManaDarkFavoriteWatchedColor else ManaLightFavoriteWatchedColor,
    watching = if (isDark) ManaDarkFavoriteWatchingColor else ManaLightFavoriteWatchingColor,
    pause = colorScheme.tertiary,
    abandoned = colorScheme.error,
)

val ManaLightFavoriteStatusColors: ManaFavoriteStatusColors =
    favoriteStatusColorsFor(ManaLightColorScheme, isDark = false)

val ManaDarkFavoriteStatusColors: ManaFavoriteStatusColors =
    favoriteStatusColorsFor(ManaDarkColorScheme, isDark = true)

fun lerpFavoriteStatusColors(
    light: ManaFavoriteStatusColors,
    dark: ManaFavoriteStatusColors,
    fraction: Float,
): ManaFavoriteStatusColors {
    val progress = fraction.coerceIn(0f, 1f)
    return ManaFavoriteStatusColors(
        uncollected = lerp(light.uncollected, dark.uncollected, progress),
        wish = lerp(light.wish, dark.wish, progress),
        watched = lerp(light.watched, dark.watched, progress),
        watching = lerp(light.watching, dark.watching, progress),
        pause = lerp(light.pause, dark.pause, progress),
        abandoned = lerp(light.abandoned, dark.abandoned, progress),
    )
}

val LocalManaFavoriteStatusColors = staticCompositionLocalOf { ManaLightFavoriteStatusColors }

/** Shared effective dark-theme resolver reused by [ManaTheme] and Splash theme resolution. */
internal fun resolveEffectiveDarkTheme(
    themeMode: ThemeMode,
    isSystemInDarkTheme: Boolean,
): Boolean = when (themeMode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
    ThemeMode.SYSTEM -> isSystemInDarkTheme
}

/** Expressive 字阶（emphasized 系列）已内置于 Material 3 的默认 [Typography]。 */
val ManaTypography: Typography = Typography()

/** 圆角统一取自同一套 Shapes token，页面禁止自写圆角。 */
val ManaShapes: Shapes = Shapes()

/**
 * 用**同一个**动画进度对浅 / 深两套 [ColorScheme] 的**全部 48 个颜色角色**做 `lerp`。
 *
 * 所有颜色在同一帧、同一进度推进，这是「整页同时切换、不割裂」的充分条件；
 * 禁止在 Composable 里写死 `Color(0xFF...)`，一律取 `MaterialTheme.colorScheme`。
 */
fun lerpColorScheme(light: ColorScheme, dark: ColorScheme, fraction: Float): ColorScheme {
    val progress = fraction.coerceIn(0f, 1f)
    fun blend(from: Color, to: Color): Color = lerp(from, to, progress)
    return light.copy(
        primary = blend(light.primary, dark.primary),
        onPrimary = blend(light.onPrimary, dark.onPrimary),
        primaryContainer = blend(light.primaryContainer, dark.primaryContainer),
        onPrimaryContainer = blend(light.onPrimaryContainer, dark.onPrimaryContainer),
        inversePrimary = blend(light.inversePrimary, dark.inversePrimary),
        secondary = blend(light.secondary, dark.secondary),
        onSecondary = blend(light.onSecondary, dark.onSecondary),
        secondaryContainer = blend(light.secondaryContainer, dark.secondaryContainer),
        onSecondaryContainer = blend(light.onSecondaryContainer, dark.onSecondaryContainer),
        tertiary = blend(light.tertiary, dark.tertiary),
        onTertiary = blend(light.onTertiary, dark.onTertiary),
        tertiaryContainer = blend(light.tertiaryContainer, dark.tertiaryContainer),
        onTertiaryContainer = blend(light.onTertiaryContainer, dark.onTertiaryContainer),
        background = blend(light.background, dark.background),
        onBackground = blend(light.onBackground, dark.onBackground),
        surface = blend(light.surface, dark.surface),
        onSurface = blend(light.onSurface, dark.onSurface),
        surfaceVariant = blend(light.surfaceVariant, dark.surfaceVariant),
        onSurfaceVariant = blend(light.onSurfaceVariant, dark.onSurfaceVariant),
        surfaceTint = blend(light.surfaceTint, dark.surfaceTint),
        inverseSurface = blend(light.inverseSurface, dark.inverseSurface),
        inverseOnSurface = blend(light.inverseOnSurface, dark.inverseOnSurface),
        error = blend(light.error, dark.error),
        onError = blend(light.onError, dark.onError),
        errorContainer = blend(light.errorContainer, dark.errorContainer),
        onErrorContainer = blend(light.onErrorContainer, dark.onErrorContainer),
        outline = blend(light.outline, dark.outline),
        outlineVariant = blend(light.outlineVariant, dark.outlineVariant),
        scrim = blend(light.scrim, dark.scrim),
        surfaceBright = blend(light.surfaceBright, dark.surfaceBright),
        surfaceDim = blend(light.surfaceDim, dark.surfaceDim),
        surfaceContainer = blend(light.surfaceContainer, dark.surfaceContainer),
        surfaceContainerHigh = blend(light.surfaceContainerHigh, dark.surfaceContainerHigh),
        surfaceContainerHighest = blend(light.surfaceContainerHighest, dark.surfaceContainerHighest),
        surfaceContainerLow = blend(light.surfaceContainerLow, dark.surfaceContainerLow),
        surfaceContainerLowest = blend(light.surfaceContainerLowest, dark.surfaceContainerLowest),
        primaryFixed = blend(light.primaryFixed, dark.primaryFixed),
        primaryFixedDim = blend(light.primaryFixedDim, dark.primaryFixedDim),
        onPrimaryFixed = blend(light.onPrimaryFixed, dark.onPrimaryFixed),
        onPrimaryFixedVariant = blend(light.onPrimaryFixedVariant, dark.onPrimaryFixedVariant),
        secondaryFixed = blend(light.secondaryFixed, dark.secondaryFixed),
        secondaryFixedDim = blend(light.secondaryFixedDim, dark.secondaryFixedDim),
        onSecondaryFixed = blend(light.onSecondaryFixed, dark.onSecondaryFixed),
        onSecondaryFixedVariant = blend(light.onSecondaryFixedVariant, dark.onSecondaryFixedVariant),
        tertiaryFixed = blend(light.tertiaryFixed, dark.tertiaryFixed),
        tertiaryFixedDim = blend(light.tertiaryFixedDim, dark.tertiaryFixedDim),
        onTertiaryFixed = blend(light.onTertiaryFixed, dark.onTertiaryFixed),
        onTertiaryFixedVariant = blend(light.onTertiaryFixedVariant, dark.onTertiaryFixedVariant),
    )
}

/**
 * 全局主题入口：Expressive 配色 / 字阶 / 形状 / 动效一次性接入，并驱动深浅同帧插值。
 *
 * 主题来源必须是 [ThemeModeController]（进程级 SSOT）；本函数不读业务状态，也不调用
 * `AppCompatDelegate.setDefaultNightMode()`。
 */
@Composable
fun ManaTheme(
    themeMode: ThemeMode,
    // TC-009：浅色主色必须恒为基线红 `#E62117`，不随壁纸取色改变色相。动态取色关闭是默认值，
    // 仅预览 / 测试可显式打开。
    dynamicColor: Boolean = false,
    applySystemBars: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemInDarkTheme = isSystemInDarkTheme()
    val darkTheme = resolveEffectiveDarkTheme(themeMode, systemInDarkTheme)
    // 同一主题时钟：Material 3 Expressive 的空间动效 spec
    val motionScheme = MotionScheme.expressive()
    val progress by animateFloatAsState(
        targetValue = if (darkTheme) 1f else 0f,
        animationSpec = motionScheme.defaultSpatialSpec(),
        label = "ManaThemeProgress",
    )

    // 动态取色只在进入主题 / 切换 dynamicColor 时构建一次；不能每帧重建两套 ColorScheme，否则会掉帧。
    val supportsDynamicColor = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val lightColors = remember(supportsDynamicColor, context) {
        if (supportsDynamicColor) dynamicLightColorScheme(context) else ManaLightColorScheme
    }
    val darkColors = remember(supportsDynamicColor, context) {
        if (supportsDynamicColor) dynamicDarkColorScheme(context) else ManaDarkColorScheme
    }
    val colorScheme = lerpColorScheme(lightColors, darkColors, progress)
    val brandContainerColor = lerp(lightColors.primary, darkColors.surface, progress)
    val brandContentColor = lerp(lightColors.onPrimary, darkColors.onSurface, progress)
    val lightFavoriteColors = remember(lightColors) {
        favoriteStatusColorsFor(lightColors, isDark = false)
    }
    val darkFavoriteColors = remember(darkColors) {
        favoriteStatusColorsFor(darkColors, isDark = true)
    }
    val favoriteStatusColors = lerpFavoriteStatusColors(
        light = lightFavoriteColors,
        dark = darkFavoriteColors,
        fraction = progress,
    )
    val splashThemeKey = resolveActiveSplashThemeKey(themeMode, systemInDarkTheme)

    // 系统栏图标与整页同步换相：进度跨过 0.5 才翻转，避免图标先变。
    val useDarkSystemBars = progress >= 0.5f
    val view = LocalView.current
    if (applySystemBars && !view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity() ?: return@SideEffect
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = !useDarkSystemBars
                isAppearanceLightNavigationBars = !useDarkSystemBars
            }
            // TC-121：三键导航的系统栏与 App 底部三栏同色；关闭系统对比度遮罩避免出现色带。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.window.isNavigationBarContrastEnforced = false
            }
            @Suppress("DEPRECATION")
            activity.window.navigationBarColor = colorScheme.surfaceContainer.toArgb()
        }
    }

    CompositionLocalProvider(
        LocalManaDarkTheme provides darkTheme,
        LocalManaBrandContainerColor provides brandContainerColor,
        LocalManaBrandContentColor provides brandContentColor,
        LocalManaFavoriteStatusColors provides favoriteStatusColors,
        LocalManaSplashThemeKey provides splashThemeKey,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ManaTypography,
            shapes = ManaShapes,
            motionScheme = motionScheme,
            content = content,
        )
    }
}

/** 与 [ThemeModeController] 联动的重载：宿主只需注入 controller，即可获得同帧切换。 */
@Composable
fun ManaTheme(
    controller: ThemeModeController,
    dynamicColor: Boolean = false,
    applySystemBars: Boolean = true,
    content: @Composable () -> Unit,
) {
    val themeMode by controller.themeMode.collectAsStateWithLifecycle()
    ManaTheme(
        themeMode = themeMode,
        dynamicColor = dynamicColor,
        applySystemBars = applySystemBars,
        content = content,
    )
}

private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context != null) {
        if (context is Activity) return context
        context = (context as? ContextWrapper)?.baseContext
    }
    return null
}
