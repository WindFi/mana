package me.sunzheng.mana.download

import me.sunzheng.mana.core.net.v2.Record
import me.sunzheng.mana.core.net.v2.database.WatchProgressDao
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.videoplayer.VideoRepository
import me.sunzheng.mana.watchprogress.WatchProgressRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    private class FakeRecorder : WatchProgressRecorder {
        val recorded = ArrayList<Pair<String, Record>>()
        var effectiveProgress: WatchProgressEntity? = null

        override fun recordLocalProgress(userName: String, record: Record) {
            recorded.add(userName to record)
        }

        override fun resolveEffectiveProgress(
            userName: String,
            episodeId: UUID
        ): WatchProgressEntity? = effectiveProgress
    }

    @Test
    fun `updateWatchProgresss delegates to WatchProgressRecorder without LiveData observer`() {
        val dao = FakeWatchProgressDao()
        val recorder = FakeRecorder()
        val repository = VideoRepository().apply {
            watchProgressDao = dao
            watchProgressRecorder = recorder
        }
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()

        repository.updateWatchProgresss(
            userName = "tester",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 64f,
                percentage = 0.5f,
                lastWatchTime = 1_798_000_000_000L,
                isFinised = false
            )
        )

        assertEquals(1, recorder.recorded.size)
        assertEquals("tester", recorder.recorded.first().first)
        assertEquals(64f, recorder.recorded.first().second.lastWatchPosition)
        assertEquals(1_798_000_000_000L, recorder.recorded.first().second.lastWatchTime)
    }

    @Test
    fun `recordWatchProgressDirect delegates valid records and drops unplayed zero position`() {
        val dao = FakeWatchProgressDao()
        val recorder = FakeRecorder()
        val repository = VideoRepository().apply {
            watchProgressDao = dao
            watchProgressRecorder = recorder
        }
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()

        repository.recordWatchProgressDirect(
            userName = "tester",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 0f,
                percentage = 0f,
                lastWatchTime = 1_798_000_000_000L,
                isFinised = false
            )
        )
        assertTrue(recorder.recorded.isEmpty())

        repository.recordWatchProgressDirect(
            userName = "tester",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 120f,
                percentage = 1.0f,
                lastWatchTime = 1_798_000_010_000L,
                isFinised = true
            )
        )
        assertEquals(1, recorder.recorded.size)
        assertTrue(recorder.recorded.first().second.isFinised)
    }

    @Test
    fun `fetchWatchProgress returns merged progress from WatchProgressRecorder`() {
        val dao = FakeWatchProgressDao()
        val episodeId = UUID.randomUUID()
        val bangumiId = UUID.randomUUID()
        val staleDb = WatchProgressEntity(
            id = UUID.randomUUID(),
            userName = "tester",
            bangumiId = bangumiId,
            episodeId = episodeId,
            lastWatchPosition = 15f,
            percentage = 0.1f,
            lastWatchTime = 1_798_000_000_000f,
            isFinised = false
        )
        dao.insert(staleDb)
        val mergedPending = staleDb.copy(
            lastWatchPosition = 95f,
            percentage = 0.8f,
            lastWatchTime = 1_798_000_030_000f
        )
        val recorder = FakeRecorder().apply {
            effectiveProgress = mergedPending
        }
        val repository = VideoRepository().apply {
            watchProgressDao = dao
            watchProgressRecorder = recorder
        }

        val fetched = repository.fetchWatchProgress("tester", episodeId)
        assertNotNull(fetched)
        assertEquals(95f, fetched?.lastWatchPosition)

        recorder.effectiveProgress = null
        val fallback = repository.fetchWatchProgress("tester", episodeId)
        assertEquals(15f, fallback?.lastWatchPosition)
    }
}
