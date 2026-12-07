package me.sunzheng.mana.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 单测：路由常量、参数编解码（含特殊字符）与共享元素 key。
 */
class ManaRoutesTest {

    @Test
    fun `route templates match the architecture contract`() {
        assertEquals("home", ManaRoutes.HOME)
        assertEquals("favorites", ManaRoutes.FAVORITES)
        assertEquals("profile", ManaRoutes.PROFILE)
        assertEquals("feedback", ManaRoutes.FEEDBACK)
        assertEquals("login", ManaRoutes.LOGIN)
        assertEquals("host", ManaRoutes.HOST)
        assertEquals("detail/{bangumiId}", ManaRoutes.DETAIL)
        assertEquals("search?q={q}", ManaRoutes.SEARCH)
    }

    @Test
    fun `detail route contains the encoded id`() {
        assertEquals("detail/12345", ManaRoutes.detailRoute("12345"))
    }

    @Test
    fun `detail route escapes reserved characters`() {
        val id = "a/b c?d&e"
        val route = ManaRoutes.detailRoute(id)

        assertTrue(route.startsWith("detail/"))
        assertFalse(route.removePrefix("detail/").contains('/'))
        assertFalse(route.removePrefix("detail/").contains(' '))
        assertEquals(id, ManaRoutes.decodeArgument(route.removePrefix("detail/")))
    }

    @Test
    fun `search route without query falls back to bare route`() {
        assertEquals("search", ManaRoutes.searchRoute())
        assertEquals("search", ManaRoutes.searchRoute(null))
        assertEquals("search", ManaRoutes.searchRoute(""))
    }

    @Test
    fun `search route encodes the query`() {
        assertEquals("search?q=mana", ManaRoutes.searchRoute("mana"))

        val query = "新番 & 日剧"
        val route = ManaRoutes.searchRoute(query)
        assertTrue(route.startsWith("search?q="))
        assertEquals(query, ManaRoutes.decodeArgument(route.removePrefix("search?q=")))
    }

    @Test
    fun `argument encoding round trips special characters`() {
        listOf(
            "12345",
            "a/b c",
            "a?b=c&d",
            "中文封面",
            "100%+done",
            "#tag",
            "emoji \uD83D\uDE00",
        ).forEach { original ->
            assertEquals(original, ManaRoutes.decodeArgument(ManaRoutes.encodeArgument(original)))
        }
    }

    @Test
    fun `space is encoded as percent twenty not plus`() {
        assertFalse(ManaRoutes.encodeArgument("a b").contains('+'))
        assertEquals("a%20b", ManaRoutes.encodeArgument("a b"))
    }

    @Test
    fun `shared element key uses the bangumi cover prefix`() {
        assertEquals("bangumi-cover-12345", ManaRoutes.sharedElementCoverKey("12345"))
        assertEquals(
            "bangumi-cover-a b",
            ManaRoutes.sharedElementCoverKey("a b"),
        )
    }
}
