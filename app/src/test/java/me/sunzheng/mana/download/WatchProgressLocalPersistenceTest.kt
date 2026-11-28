package me.sunzheng.mana.download

import me.sunzheng.mana.core.net.v2.Record
import me.sunzheng.mana.core.net.v2.database.WatchProgressDao
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.videoplayer.VideoRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.UUID

/**
 * 覆盖 DA 阻塞项 3(TC-PLY-009): 离线本地播放时观看进度不依赖远端同步即可落库,
 * 且重复保存同一剧集复用本地记录 ID 不产生重复行.
 */
class WatchProgressLocalPersistenceTest {

    private class FakeWatchProgressDao : WatchProgressDao {
        val rows = LinkedHashMap<UUID, WatchProgressEntity>()

        override fun queryById(id: UUID): WatchProgressEntity? = rows[id]

        override fun queryListByBangumiId(
            bangumiId: UUID,
            userName: String
        ): List<WatchProgressEntity> = rows.values.filter {
            it.bangumiId == bangumiId && it.userName == userName
        }

        override fun queryByEpisodeId(episodeId: UUID, userName: String): WatchProgressEntity? =
            rows.values
                .filter { it.episodeId == episodeId && it.userName == userName }
                .maxByOrNull { it.lastWatchTime }

        override fun update(vararg model: WatchProgressEntity) {
            model.forEach { rows[it.id] = it }
        }

        override fun insert(vararg model: WatchProgressEntity) {
            model.forEach { rows[it.id] = it }
        }

        override fun delete(vararg model: WatchProgressEntity) {
            model.forEach { rows.remove(it.id) }
        }
    }

    @Test
    fun `offline watch progress persists locally and reuses id on subsequent updates`() {
        val dao = FakeWatchProgressDao()
        val repository = VideoRepository().apply {
            watchProgressDao = dao
        }
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val userName = "tester"

        val first = repository.persistWatchProgressLocally(
            userName = userName,
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 42f,
                percentage = 0.25f,
                lastWatchTime = 1_000L,
                isFinised = false
            )
        )
        assertNotNull(first)
        assertEquals(1, dao.rows.size)
        assertEquals(42f, dao.queryByEpisodeId(episodeId, userName)?.lastWatchPosition)
        assertEquals(userName, dao.queryByEpisodeId(episodeId, userName)?.userName)

        val second = repository.persistWatchProgressLocally(
            userName = userName,
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 98f,
                percentage = 0.58f,
                lastWatchTime = 2_000L,
                isFinised = false
            )
        )
        assertNotNull(second)
        assertEquals(first!!.id, second!!.id)
        assertEquals(1, dao.rows.size)
        assertEquals(98f, dao.queryByEpisodeId(episodeId, userName)?.lastWatchPosition)
    }
}
