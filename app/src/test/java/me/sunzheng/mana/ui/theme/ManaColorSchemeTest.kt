package me.sunzheng.mana.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import me.sunzheng.mana.ui.motion.resolveFavoriteStatusLabelColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * 纯 JVM 单测：浅 / 深两套 [ColorScheme] 的角色完整性与对比度，以及同帧插值。
 *
 * 用反射枚举 [ColorScheme] 的全部颜色角色，任何角色漏插值（或日后新增角色未接入）都会让
 * 「同一进度」断言失败；对比度按 WCAG AA（4.5:1）校验语义配对。
 */
class ManaColorSchemeTest {

    private val light: ColorScheme = ManaLightColorScheme
    private val dark: ColorScheme = ManaDarkColorScheme

    @Test
    fun `brand primary keeps the legacy red`() {
        assertEquals(Color(0xFFE62117), light.primary)
    }

    @Test
    fun `both schemes expose all color roles`() {
        assertEquals(ROLE_COUNT, colorRoleGetters(light).size)
        assertEquals(ROLE_COUNT, colorRoleGetters(dark).size)
    }

    @Test
    fun `progress zero equals light scheme`() {
        assertSchemeEquals(light, lerpColorScheme(light, dark, 0f))
    }

    @Test
    fun `progress one equals dark scheme`() {
        assertSchemeEquals(dark, lerpColorScheme(light, dark, 1f))
    }

    @Test
    fun `one animation clock interpolates every color role`() {
        val fraction = 0.37f
        val interpolated = lerpColorScheme(light, dark, fraction)
        colorRoleGetters(light).forEach { getter ->
            val from = colorOf(getter.invoke(light) as Long)
            val to = colorOf(getter.invoke(dark) as Long)
            val expected = lerp(from, to, fraction)
            val actual = colorOf(getter.invoke(interpolated) as Long)
            assertEquals(
                "role ${getter.name} must use the shared progress",
                expected.value.toLong(),
                actual.value.toLong(),
            )
        }
    }

    @Test
    fun `fraction is clamped to zero and one`() {
        assertSchemeEquals(light, lerpColorScheme(light, dark, -1f))
        assertSchemeEquals(dark, lerpColorScheme(light, dark, 2f))
    }

    @Test
    fun `light scheme text pairs meet wcag aa`() {
        assertContrast(light)
    }

    @Test
    fun `dark scheme text pairs meet wcag aa`() {
        assertContrast(dark)
    }

    @Test
    fun `favorite status colors are all distinct in light and dark schemes`() {
        val lightColors = (0..5).map { resolveFavoriteStatusLabelColor(it, ManaLightFavoriteStatusColors) }
        val darkColors = (0..5).map { resolveFavoriteStatusLabelColor(it, ManaDarkFavoriteStatusColors) }
        assertEquals(6, lightColors.toSet().size)
        assertEquals(6, darkColors.toSet().size)
    }

    @Test
    fun `favorite status color resolver falls back to uncollected for out of range values`() {
        assertEquals(
            ManaLightFavoriteStatusColors.uncollected,
            resolveFavoriteStatusLabelColor(-1, ManaLightFavoriteStatusColors),
        )
        assertEquals(
            ManaLightFavoriteStatusColors.uncollected,
            resolveFavoriteStatusLabelColor(6, ManaLightFavoriteStatusColors),
        )
        assertEquals(
            ManaDarkFavoriteStatusColors.uncollected,
            resolveFavoriteStatusLabelColor(99, ManaDarkFavoriteStatusColors),
        )
    }

    @Test
    fun `lerpFavoriteStatusColors interpolates all six roles and clamps fraction`() {
        val lightFav = ManaLightFavoriteStatusColors
        val darkFav = ManaDarkFavoriteStatusColors

        assertEquals(lightFav, lerpFavoriteStatusColors(lightFav, darkFav, 0f))
        assertEquals(darkFav, lerpFavoriteStatusColors(lightFav, darkFav, 1f))
        assertEquals(lightFav, lerpFavoriteStatusColors(lightFav, darkFav, -1f))
        assertEquals(darkFav, lerpFavoriteStatusColors(lightFav, darkFav, 2f))

        val fraction = 0.37f
        val mid = lerpFavoriteStatusColors(lightFav, darkFav, fraction)
        assertEquals(lerp(lightFav.uncollected, darkFav.uncollected, fraction), mid.uncollected)
        assertEquals(lerp(lightFav.wish, darkFav.wish, fraction), mid.wish)
        assertEquals(lerp(lightFav.watched, darkFav.watched, fraction), mid.watched)
        assertEquals(lerp(lightFav.watching, darkFav.watching, fraction), mid.watching)
        assertEquals(lerp(lightFav.pause, darkFav.pause, fraction), mid.pause)
        assertEquals(lerp(lightFav.abandoned, darkFav.abandoned, fraction), mid.abandoned)
    }

    @Test
    fun `favorite status colors meet wcag aa on background and surfaceContainer`() {
        listOf(
            "light" to (light to ManaLightFavoriteStatusColors),
            "dark" to (dark to ManaDarkFavoriteStatusColors),
        ).forEach { (themeName, entry) ->
            val (scheme, favColors) = entry
            (0..5).forEach { status ->
                val fg = resolveFavoriteStatusLabelColor(status, favColors)
                val onBackground = contrastRatio(fg, scheme.background)
                val onMenu = contrastRatio(fg, scheme.surfaceContainer)
                assertTrue(
                    "$themeName status $status contrast on background ($onBackground) must be >= 4.5",
                    onBackground >= 4.5f,
                )
                assertTrue(
                    "$themeName status $status contrast on surfaceContainer ($onMenu) must be >= 4.5",
                    onMenu >= 4.5f,
                )
            }
        }
    }

    @Test
    fun `splash light and dark S-D1 tokens meet contrast targets`() {
        val darkBg = Color(0xFF141218)
        val darkWordmark = Color(0xFFE6E0E9)
        val darkRuleComposited = Color(0xFFFFB4A8).copy(alpha = 0.92f).compositeOver(darkBg)
        assertTrue(contrastRatio(darkWordmark, darkBg) >= 14f)
        assertTrue(contrastRatio(darkRuleComposited, darkBg) >= 9f)

        val lightBg = Color(0xFFF12B22)
        val lightWordmark = Color(0xFFFFFFFF)
        val lightRuleComposited = Color(0xFFFFFFFF).copy(alpha = 0.92f).compositeOver(lightBg)
        assertTrue(contrastRatio(lightWordmark, lightBg) >= 3.0f)
        assertTrue(contrastRatio(lightRuleComposited, lightBg) >= 3.0f)
    }

    private fun assertSchemeEquals(expected: ColorScheme, actual: ColorScheme) {
        colorRoleGetters(expected).forEach { getter ->
            assertEquals(
                "role ${getter.name}",
                getter.invoke(expected) as Long,
                getter.invoke(actual) as Long,
            )
        }
    }

    private fun assertContrast(scheme: ColorScheme) {
        val pairs = listOf(
            "primary/onPrimary" to (scheme.primary to scheme.onPrimary),
            "primaryContainer/onPrimaryContainer" to
                (scheme.primaryContainer to scheme.onPrimaryContainer),
            "secondary/onSecondary" to (scheme.secondary to scheme.onSecondary),
            "secondaryContainer/onSecondaryContainer" to
                (scheme.secondaryContainer to scheme.onSecondaryContainer),
            "tertiary/onTertiary" to (scheme.tertiary to scheme.onTertiary),
            "tertiaryContainer/onTertiaryContainer" to
                (scheme.tertiaryContainer to scheme.onTertiaryContainer),
            "background/onBackground" to (scheme.background to scheme.onBackground),
            "surface/onSurface" to (scheme.surface to scheme.onSurface),
            "surfaceVariant/onSurfaceVariant" to
                (scheme.surfaceVariant to scheme.onSurfaceVariant),
            "inverseSurface/inverseOnSurface" to
                (scheme.inverseSurface to scheme.inverseOnSurface),
            "error/onError" to (scheme.error to scheme.onError),
            "errorContainer/onErrorContainer" to
                (scheme.errorContainer to scheme.onErrorContainer),
        )
        pairs.forEach { (name, colors) ->
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue(
                "$name contrast $ratio must be >= 4.5",
                ratio >= 4.5f,
            )
        }
    }

    private fun contrastRatio(first: Color, second: Color): Float {
        val firstLuminance = first.luminance() + 0.05f
        val secondLuminance = second.luminance() + 0.05f
        return max(firstLuminance, secondLuminance) / min(firstLuminance, secondLuminance)
    }

    private fun colorRoleGetters(scheme: ColorScheme): List<java.lang.reflect.Method> =
        scheme.javaClass.declaredMethods.filter { method ->
            method.parameterCount == 0 && method.returnType == java.lang.Long.TYPE
        }

    private fun colorOf(raw: Long): Color = Color(raw.toULong())

    private companion object {
        /** `ColorScheme` 当前的全部颜色角色数（material3 1.5.0-alpha18）。 */
        const val ROLE_COUNT = 48
    }
}
