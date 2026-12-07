package me.sunzheng.mana.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
