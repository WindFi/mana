package me.sunzheng.mana.home.search

import android.content.SearchRecentSuggestionsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HistorySuggestionAuthorityTest {

    @Test
    fun `authorityOf derives release and debug authorities consistently`() {
        val releaseAuthority = HistorySuggestionProvider.authorityOf("me.sunzheng.mana")
        val debugAuthority = HistorySuggestionProvider.authorityOf("me.sunzheng.mana.debug")

        assertEquals("me.sunzheng.mana.historysugestionprovider", releaseAuthority)
        assertEquals("me.sunzheng.mana.debug.historysugestionprovider", debugAuthority)
        assertEquals(HistorySuggestionProvider.AUTHORITY, releaseAuthority)
        assertNotEquals(releaseAuthority, debugAuthority)
    }

    @Test
    fun `authorityOf trims whitespace and falls back to default authority when blank`() {
        assertEquals(
            "me.sunzheng.mana.debug.historysugestionprovider",
            HistorySuggestionProvider.authorityOf("  me.sunzheng.mana.debug  "),
        )
        assertEquals(
            HistorySuggestionProvider.AUTHORITY,
            HistorySuggestionProvider.authorityOf(null),
        )
        assertEquals(
            HistorySuggestionProvider.AUTHORITY,
            HistorySuggestionProvider.authorityOf("   "),
        )
    }

    @Test
    fun `provider keeps query mode and suffix constants`() {
        assertEquals("historysugestionprovider", HistorySuggestionProvider.AUTHORITY_SUFFIX)
        assertEquals(
            SearchRecentSuggestionsProvider.DATABASE_MODE_QUERIES,
            HistorySuggestionProvider.MODE,
        )
    }
}
