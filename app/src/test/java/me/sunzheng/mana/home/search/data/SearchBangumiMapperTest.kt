package me.sunzheng.mana.home.search.data

import me.sunzheng.mana.core.net.v2.database.BangumiModel
import me.sunzheng.mana.home.search.data.remote.BangumiCoverImageDto
import me.sunzheng.mana.home.search.data.remote.BangumiSummaryDto
import me.sunzheng.mana.home.search.data.remote.SearchBangumiMapper
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class SearchBangumiMapperTest {

    @Test
    fun `toDomain maps camelCase fields coverImage and preserves nullable airWeekday`() {
        val id = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val dto = BangumiSummaryDto(
            id = id.toString(),
            bgmId = 400602,
            name = "葬送のフリーレン",
            nameCn = "葬送的芙莉莲",
            summary = "魔法使故事",
            coverImage = BangumiCoverImageDto(
                id = UUID.randomUUID().toString(),
                width = 400,
                height = 600,
                dominantColor = "#AABBCC",
                url = "https://cdn.example.com/cover.jpg",
            ),
            airDate = "2023-09-29",
            airWeekday = null,
            type = "anime",
            subType = "TV",
            itemId = itemId.toString(),
        )

        val item = SearchBangumiMapper.toDomain(dto)

        assertNotNull(item)
        assertEquals(id, item!!.id)
        assertEquals(400602, item.bgmId)
        assertEquals("葬送のフリーレン", item.name)
        assertEquals("葬送的芙莉莲", item.nameCn)
        assertEquals("魔法使故事", item.summary)
        assertEquals("https://cdn.example.com/cover.jpg", item.coverUrl)
        assertEquals("#AABBCC", item.coverColor)
        assertEquals(400, item.coverWidth)
        assertEquals(600, item.coverHeight)
        assertEquals("2023-09-29", item.airDate)
        assertNull(item.airWeekday)
        assertEquals(SearchItemType.ANIME, item.type)
        assertEquals("TV", item.subType)
        assertEquals(itemId, item.itemId)
    }

    @Test
    fun `toDomain falls back deterministically when id is missing and skips completely empty dto`() {
        assertNull(SearchBangumiMapper.toDomain(BangumiSummaryDto(id = "not-a-uuid")))
        assertNull(SearchBangumiMapper.toDomain(BangumiSummaryDto(id = null)))

        val itemUuid = UUID.randomUUID()
        val viaItemId = SearchBangumiMapper.toDomain(
            BangumiSummaryDto(id = null, itemId = itemUuid.toString(), name = "FallbackItem"),
        )
        assertNotNull(viaItemId)
        assertEquals(itemUuid, viaItemId!!.id)

        val viaBgmIdA = SearchBangumiMapper.toDomain(
            BangumiSummaryDto(id = "invalid-uuid", bgmId = 400602, name = "Frieren"),
        )
        val viaBgmIdB = SearchBangumiMapper.toDomain(
            BangumiSummaryDto(id = null, bgmId = 400602, name = "Frieren"),
        )
        assertNotNull(viaBgmIdA)
        assertEquals(viaBgmIdA!!.id, viaBgmIdB!!.id)

        val expected = mapOf(
            "anime" to SearchItemType.ANIME,
            "real" to SearchItemType.REAL,
            "RealWorld" to SearchItemType.REAL,
            "book" to SearchItemType.BOOK,
            "music" to SearchItemType.MUSIC,
            "game" to SearchItemType.GAME,
        )
        expected.forEach { (raw, enumValue) ->
            val mapped = SearchBangumiMapper.toDomain(
                BangumiSummaryDto(id = UUID.randomUUID().toString(), type = raw, airWeekday = 5),
            )
            assertEquals(enumValue, mapped!!.type)
            assertEquals(5, mapped.airWeekday)
        }
    }

    @Test
    fun `toEntity populates image cover coverColor and coverImage roundtrip safely`() {
        val dto = BangumiSummaryDto(
            id = UUID.randomUUID().toString(),
            bgmId = 123,
            name = "Test",
            nameCn = "测试",
            summary = "简介",
            coverImage = BangumiCoverImageDto(
                url = "https://cdn.example.com/a.jpg",
                dominantColor = "#112233",
                width = 300,
                height = 450,
            ),
            airDate = "2024-01-10",
            airWeekday = null,
            type = "real",
        )
        val domain = SearchBangumiMapper.toDomain(dto)!!
        val entity = SearchBangumiMapper.toEntity(domain)

        assertEquals("https://cdn.example.com/a.jpg", entity.image)
        assertEquals("https://cdn.example.com/a.jpg", entity.cover)
        assertEquals("#112233", entity.cover_color)
        assertNotNull(entity.coverImage)
        assertEquals("https://cdn.example.com/a.jpg", entity.coverImage!!.url)
        assertEquals("#112233", entity.coverImage!!.dominantColor)
        assertEquals(300, entity.coverImage!!.width)
        assertEquals(450, entity.coverImage!!.height)
        assertEquals(6, entity.type)
        assertEquals(0L, entity.airWeekday)

        val restored = SearchBangumiMapper.fromEntity(entity)
        assertEquals(SearchItemType.REAL, restored.type)
        assertEquals("https://cdn.example.com/a.jpg", restored.coverUrl)
        assertEquals("#112233", restored.coverColor)
        assertNull(restored.airWeekday)
    }

    @Test
    fun `airWeekday null and Room default 0 roundtrip never misrenders as Sunday`() {
        val nullWeekdayDto = BangumiSummaryDto(
            id = UUID.randomUUID().toString(),
            bgmId = 1,
            name = "NoWeekday",
            airWeekday = null,
        )
        val fromNullDto = SearchBangumiMapper.toDomain(nullWeekdayDto)!!
        assertNull(fromNullDto.airWeekday)
        val entityFromNull = SearchBangumiMapper.toEntity(fromNullDto)
        assertEquals(0L, entityFromNull.airWeekday)
        assertNull(SearchBangumiMapper.fromEntity(entityFromNull).airWeekday)

        val legacyDefaultZero = BangumiModel(id = UUID.randomUUID(), name = "LegacyZero", airWeekday = 0L)
        assertNull(SearchBangumiMapper.fromLegacyModel(legacyDefaultZero).airWeekday)

        val apiSundayDto = BangumiSummaryDto(
            id = UUID.randomUUID().toString(),
            bgmId = 2,
            name = "ApiSunday",
            airWeekday = 0,
        )
        assertEquals(0, SearchBangumiMapper.toDomain(apiSundayDto)!!.airWeekday)

        val validWeekdayDto = BangumiSummaryDto(
            id = UUID.randomUUID().toString(),
            bgmId = 3,
            name = "FridayShow",
            airWeekday = 5,
        )
        val fridayEntity = SearchBangumiMapper.toEntity(SearchBangumiMapper.toDomain(validWeekdayDto)!!)
        assertEquals(5, SearchBangumiMapper.fromEntity(fridayEntity).airWeekday)
    }

    @Test
    fun `filterLegacy applies type and eps filtering on mapped legacy models`() {
        val anime12 = SearchBangumiMapper.fromLegacyModel(
            BangumiModel(id = UUID.randomUUID(), name = "A12", type = 2, eps = 12),
        )
        val anime24 = SearchBangumiMapper.fromLegacyModel(
            BangumiModel(id = UUID.randomUUID(), name = "A24", type = 2, eps = 24),
        )
        val real12 = SearchBangumiMapper.fromLegacyModel(
            BangumiModel(id = UUID.randomUUID(), name = "R12", type = 6, eps = 12),
        )

        val filtered = SearchBangumiMapper.filterLegacy(
            items = listOf(anime12, anime24, real12),
            params = SearchQueryParams(
                keyword = "A",
                type = SearchItemType.ANIME,
                eps = 12,
            ),
        )

        assertEquals(listOf(anime12.id), filtered.map { it.id })
    }
}
