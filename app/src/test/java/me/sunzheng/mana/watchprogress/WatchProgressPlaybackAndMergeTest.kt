package me.sunzheng.mana.watchprogress

import androidx.media3.common.C
import androidx.media3.common.Player
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.sunzheng.mana.core.WatchProgress
import me.sunzheng.mana.core.net.v2.Record
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressDao
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.home.main.BangumiRepository
import me.sunzheng.mana.videoplayer.PlaybackSaveScheduler
import me.sunzheng.mana.videoplayer.PlaybackStateManager
import me.sunzheng.mana.videoplayer.VideoPlayerVideoModel
import me.sunzheng.mana.videoplayer.VideoRepository
import me.sunzheng.mana.videoplayer.isValidWatchProgressForSave
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressDao
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID

class WatchProgressPlaybackAndMergeTest {

    private class FakePendingDao : PendingWatchProgressDao {
        val rows = LinkedHashMap<Pair<String, UUID>, PendingWatchProgressEntity>()

        override fun upsert(entity: PendingWatchProgressEntity) {
            rows[entity.userName to entity.episodeId] = entity
        }

        override fun queryByKey(userName: String, episodeId: UUID): PendingWatchProgressEntity? =
            rows[userName to episodeId]

        override fun queryDuePending(
            userName: String,
            hostOrigin: String,
            nowMs: Long,
            limit: Int,
            pendingStatus: Int
        ): List<PendingWatchProgressEntity> = rows.values
            .filter {
                it.userName == userName &&
                    it.hostOrigin == hostOrigin &&
                    it.syncStatus == pendingStatus &&
                    it.nextRetryAtMs <= nowMs
            }
            .sortedBy { it.updatedAtMs }
            .take(limit)

        override fun countPending(
            userName: String,
            hostOrigin: String,
            pendingStatus: Int
        ): Int = rows.values.count {
            it.userName == userName &&
                it.hostOrigin == hostOrigin &&
                it.syncStatus == pendingStatus
        }

        override fun deleteIfNotUpdatedAfter(
            userName: String,
            episodeId: UUID,
            snapshotUpdatedAtMs: Long
        ): Int {
            val current = rows[userName to episodeId] ?: return 0
            return if (current.updatedAtMs <= snapshotUpdatedAtMs) {
                rows.remove(userName to episodeId)
                1
            } else {
                0
            }
        }

        override fun recordRetryableFailure(
            userName: String,
            episodeId: UUID,
            snapshotUpdatedAtMs: Long,
            retryCount: Int,
            nextRetryAtMs: Long,
            lastError: String?
        ): Int = 0

        override fun markPermanentFailure(
            userName: String,
            episodeId: UUID,
            snapshotUpdatedAtMs: Long,
            lastError: String?,
            failedStatus: Int
        ): Int = 0

        override fun resetRetryBackoff(
            userName: String,
            hostOrigin: String,
            pendingStatus: Int
        ): Int = 0
    }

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

    private class FakeBackgroundScheduler : WatchProgressBackgroundScheduler {
        var enqueueCount = 0
        var cancelCount = 0

        override fun enqueueConnectedSync(initialDelayMs: Long, replaceExisting: Boolean) {
            enqueueCount += 1
        }

        override fun cancelScheduledSync() {
            cancelCount += 1
        }
    }

    private class FakePlaybackSaveScheduler : PlaybackSaveScheduler {
        data class ScheduledTask(val task: Runnable, val triggerAtMs: Long)

        var nowMs: Long = 0L
        val tasks = ArrayList<ScheduledTask>()

        override fun schedule(task: Runnable, delayMs: Long) {
            cancel(task)
            tasks.add(ScheduledTask(task, nowMs + delayMs))
        }

        override fun cancel(task: Runnable) {
            tasks.removeAll { it.task === task }
        }

        override fun cancelAll() {
            tasks.clear()
        }

        fun advanceBy(deltaMs: Long) {
            nowMs += deltaMs
            while (true) {
                val due = tasks.filter { it.triggerAtMs <= nowMs }.minByOrNull { it.triggerAtMs }
                    ?: break
                tasks.remove(due)
                due.task.run()
            }
        }
    }

    private class FakeRecorder : WatchProgressRecorder {
        val records = ArrayList<Pair<String, Record>>()

        override fun recordLocalProgress(userName: String, record: Record) {
            records.add(userName to record)
        }

        override fun resolveEffectiveProgress(
            userName: String,
            episodeId: UUID
        ): WatchProgressEntity? = null
    }

    private class FakePlayerState(
        var currentPositionMs: Long = 0L,
        var durationMs: Long = 0L
    ) {
        fun asPlayer(): Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getCurrentPosition" -> currentPositionMs
                "getDuration" -> durationMs
                "toString" -> "FakePlayer(pos=$currentPositionMs, dur=$durationMs)"
                "hashCode" -> System.identityHashCode(this)
                "equals" -> false
                else -> defaultReturnValue(method.returnType)
            }
        } as Player

        private fun defaultReturnValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            else -> null
        }
    }

    private fun createSyncRepo(
        pendingDao: FakePendingDao,
        watchProgressDao: FakeWatchProgressDao,
        scheduler: FakeBackgroundScheduler = FakeBackgroundScheduler()
    ): DefaultWatchProgressSyncRepository {
        val sessionProvider = object : WatchProgressSessionProvider {
            override fun currentUserName(): String = "tester"
            override fun currentHost(): String = "https://example.com"
            override fun hasUsableCredential(origin: String): Boolean = false
        }
        return DefaultWatchProgressSyncRepository(
            pendingDao = pendingDao,
            watchProgressDao = watchProgressDao,
            transport = WatchProgressBatchTransport {
                BatchSyncResponse(200, true, 0L, null)
            },
            backgroundScheduler = scheduler,
            sessionProvider = sessionProvider,
            networkMonitor = WatchProgressNetworkMonitor { false },
            ioDispatcher = Dispatchers.Unconfined,
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
    }

    private fun remoteWatchProgress(
        bangumiId: UUID,
        episodeId: UUID,
        positionSec: Double,
        percentage: Double,
        lastWatchTimeMs: Double
    ): WatchProgress {
        val json = """
            {
              "id": "${UUID.randomUUID()}",
              "user_id": "${UUID.randomUUID()}",
              "bangumi_id": "$bangumiId",
              "episode_id": "$episodeId",
              "last_watch_position": $positionSec,
              "percentage": $percentage,
              "watch_status": 0,
              "last_watch_time": $lastWatchTimeMs
            }
        """.trimIndent()
        return Gson().fromJson(json, WatchProgress::class.java)
    }

    @Test
    fun `BangumiRepository preserves raw Double timestamp and prevents 131s Float rounding overwrite`() {
        val pendingDao = FakePendingDao()
        val watchProgressDao = FakeWatchProgressDao()
        val syncRepo = createSyncRepo(pendingDao, watchProgressDao)
        val bangumiRepo = BangumiRepository().apply {
            this.watchProgressDao = watchProgressDao
            this.watchProgressRemoteMerger = syncRepo
        }

        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val baseTimeMs = 1_798_000_000_000L.toFloat().toLong()
        val newerLocalMs = baseTimeMs + 30_000L
        // Verify both values collapse to the same IEEE-754 Float bucket.
        assertEquals(baseTimeMs.toFloat(), newerLocalMs.toFloat())

        pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "tester",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "https://example.com",
                lastWatchPosition = 320f,
                percentage = 0.25f,
                isFinished = false,
                lastWatchTimeMs = newerLocalMs,
                updatedAtMs = newerLocalMs
            )
        )

        bangumiRepo.mergeEpisodeWatchProgress(
            userName = "tester",
            bangumiId = bangumiId,
            episodeId = episodeId,
            rawWatchProgress = remoteWatchProgress(
                bangumiId = bangumiId,
                episodeId = episodeId,
                positionSec = 10.0,
                percentage = 0.01,
                lastWatchTimeMs = baseTimeMs.toDouble()
            )
        )

        assertEquals(320f, watchProgressDao.queryByEpisodeId(episodeId, "tester")?.lastWatchPosition)
        assertNotNull(pendingDao.queryByKey("tester", episodeId))
    }

    @Test
    fun `BangumiRepository accepts newer remote Double timestamp inside same Float bucket and clears pending`() {
        val pendingDao = FakePendingDao()
        val watchProgressDao = FakeWatchProgressDao()
        val syncRepo = createSyncRepo(pendingDao, watchProgressDao)
        val bangumiRepo = BangumiRepository().apply {
            this.watchProgressDao = watchProgressDao
            this.watchProgressRemoteMerger = syncRepo
        }

        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val localOlderMs = 1_798_000_000_000L.toFloat().toLong()
        val remoteNewerMs = localOlderMs + 30_000L
        assertEquals(localOlderMs.toFloat(), remoteNewerMs.toFloat())

        pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "tester",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "https://example.com",
                lastWatchPosition = 45f,
                percentage = 0.05f,
                isFinished = false,
                lastWatchTimeMs = localOlderMs,
                updatedAtMs = localOlderMs
            )
        )

        bangumiRepo.mergeEpisodeWatchProgress(
            userName = "tester",
            bangumiId = bangumiId,
            episodeId = episodeId,
            rawWatchProgress = remoteWatchProgress(
                bangumiId = bangumiId,
                episodeId = episodeId,
                positionSec = 600.0,
                percentage = 0.5,
                lastWatchTimeMs = remoteNewerMs.toDouble()
            )
        )

        assertEquals(600f, watchProgressDao.queryByEpisodeId(episodeId, "tester")?.lastWatchPosition)
        assertNull(pendingDao.queryByKey("tester", episodeId))
    }

    @Test
    fun `BangumiRepository projects offline-only pending progress when remote watchProgress is null`() {
        val pendingDao = FakePendingDao()
        val watchProgressDao = FakeWatchProgressDao()
        val syncRepo = createSyncRepo(pendingDao, watchProgressDao)
        val bangumiRepo = BangumiRepository().apply {
            this.watchProgressDao = watchProgressDao
            this.watchProgressRemoteMerger = syncRepo
        }

        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "tester",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "https://example.com",
                lastWatchPosition = 210f,
                percentage = 0.35f,
                isFinished = false,
                lastWatchTimeMs = 1_798_000_050_000L,
                updatedAtMs = 1_798_000_050_000L
            )
        )

        bangumiRepo.mergeEpisodeWatchProgress(
            userName = "tester",
            bangumiId = bangumiId,
            episodeId = episodeId,
            rawWatchProgress = null
        )

        val projected = watchProgressDao.queryByEpisodeId(episodeId, "tester")
        assertNotNull(projected)
        assertEquals(210f, projected?.lastWatchPosition)
        assertEquals(0.35f, projected?.percentage)
        assertNotNull(pendingDao.queryByKey("tester", episodeId))
    }

    @Test
    fun `VideoRepository merges remote episode watchProgress with raw Double precision`() {
        val pendingDao = FakePendingDao()
        val watchProgressDao = FakeWatchProgressDao()
        val syncRepo = createSyncRepo(pendingDao, watchProgressDao)
        val videoRepo = VideoRepository().apply {
            this.watchProgressDao = watchProgressDao
            this.watchProgressRemoteMerger = syncRepo
        }

        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val baseMs = 1_798_000_000_000L.toFloat().toLong()
        val localNewerMs = baseMs + 25_000L
        assertEquals(baseMs.toFloat(), localNewerMs.toFloat())

        pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "tester",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "https://example.com",
                lastWatchPosition = 480f,
                percentage = 0.4f,
                isFinished = false,
                lastWatchTimeMs = localNewerMs,
                updatedAtMs = localNewerMs
            )
        )

        videoRepo.mergeRemoteWatchProgress(
            userName = "tester",
            bangumiId = bangumiId,
            episodeId = episodeId,
            rawWatchProgress = remoteWatchProgress(
                bangumiId = bangumiId,
                episodeId = episodeId,
                positionSec = 12.0,
                percentage = 0.01,
                lastWatchTimeMs = baseMs.toDouble()
            )
        )
        assertEquals(480f, watchProgressDao.queryByEpisodeId(episodeId, "tester")?.lastWatchPosition)
    }

    @Test
    fun `watch progress guards reject invalid duration and unplayed zero position`() {
        assertFalse(isValidWatchProgressForSave(positionSec = 30f, durationSec = 0f, isFinished = false))
        assertFalse(isValidWatchProgressForSave(positionSec = 30f, durationSec = -10f, isFinished = true))
        assertFalse(isValidWatchProgressForSave(positionSec = 0f, durationSec = 120f, isFinished = false))
        assertFalse(isValidWatchProgressForSave(positionSec = Float.NaN, durationSec = 120f, isFinished = false))
        assertFalse(isValidWatchProgressForSave(positionSec = 10f, durationSec = Float.POSITIVE_INFINITY, isFinished = false))
        assertTrue(isValidWatchProgressForSave(positionSec = 0f, durationSec = 120f, isFinished = true))
        assertTrue(isValidWatchProgressForSave(positionSec = 0.5f, durationSec = 120f, isFinished = false))

        val vm = VideoPlayerVideoModel().apply {
            userName = "tester"
        }
        val bangumiId = UUID.randomUUID().toString()
        val episode = EpisodeEntity(id = UUID.randomUUID(), bangumiId = UUID.fromString(bangumiId))

        assertNull(vm.buildWatchProgressRecord(bangumiId, "tester", episode, 0f, 120f))
        assertNull(vm.buildWatchProgressRecord(bangumiId, "tester", episode, 30f, 0f))

        val finished = vm.buildWatchProgressRecord(
            bangumiId = bangumiId,
            userName = "tester",
            episodeEntity = episode,
            lastWatchPosition = 0f,
            duration = 120f,
            isFinishedOverride = true,
            nowMs = 1_798_000_000_000L
        )
        assertNotNull(finished)
        assertEquals(120f, finished?.lastWatchPosition)
        assertEquals(1.0f, finished?.percentage)
        assertEquals(true, finished?.isFinised)
        assertEquals(1_798_000_000_000L, finished?.lastWatchTime)
    }

    @Test
    fun `PlaybackStateManager debounces pause and seek, saves completion, and blocks zero position`() {
        val recorder = FakeRecorder()
        val repo = VideoRepository().apply {
            watchProgressRecorder = recorder
        }
        val vm = VideoPlayerVideoModel().apply {
            userName = "tester"
            repository = repo
        }
        val scheduler = FakePlaybackSaveScheduler()
        val playerState = FakePlayerState(currentPositionMs = 0L, durationMs = 120_000L)
        val manager = PlaybackStateManager(
            player = playerState.asPlayer(),
            viewModel = vm,
            lifecycleOwner = null,
            scheduler = scheduler
        )
        val bangumiId = UUID.randomUUID()
        val episode = EpisodeEntity(id = UUID.randomUUID(), bangumiId = bangumiId)
        manager.startTracking(episode, null, bangumiId.toString())

        // 0s guard prevents overwriting history when exiting before playback starts.
        manager.saveNow()
        assertTrue(recorder.records.isEmpty())

        // Rapid pause/resume cancels pending pause save.
        playerState.currentPositionMs = 15_000L
        manager.onPaused()
        scheduler.advanceBy(200L)
        assertTrue(recorder.records.isEmpty())
        manager.onResumed()
        scheduler.advanceBy(1_000L)
        assertTrue(recorder.records.isEmpty())

        // Pause debounce collapses rapid pause calls into a single save after 500ms.
        manager.onPaused()
        scheduler.advanceBy(300L)
        playerState.currentPositionMs = 18_000L
        manager.onPaused()
        scheduler.advanceBy(400L)
        assertTrue(recorder.records.isEmpty())
        scheduler.advanceBy(100L)
        assertEquals(1, recorder.records.size)
        assertEquals(18f, recorder.records.last().second.lastWatchPosition)

        // Seek debounce (1.5s) collapses rapid drags into one save.
        playerState.currentPositionMs = 40_000L
        manager.onSeek()
        scheduler.advanceBy(1_000L)
        playerState.currentPositionMs = 75_000L
        manager.onSeek()
        scheduler.advanceBy(1_400L)
        assertEquals(1, recorder.records.size)
        scheduler.advanceBy(100L)
        assertEquals(2, recorder.records.size)
        assertEquals(75f, recorder.records.last().second.lastWatchPosition)

        // STATE_ENDED completion writes duration, percentage=1.0f, isFinished=true immediately
        // and falls back to lastKnownDurationMs even if player.duration becomes TIME_UNSET.
        manager.onSeek()
        playerState.durationMs = C.TIME_UNSET
        manager.saveCompleted()
        assertEquals(3, recorder.records.size)
        val completed = recorder.records.last().second
        assertEquals(120f, completed.lastWatchPosition)
        assertEquals(1.0f, completed.percentage)
        assertTrue(completed.isFinised)

        // Pending seek task was cancelled by saveCompleted().
        scheduler.advanceBy(2_000L)
        assertEquals(3, recorder.records.size)

        // Episode switch (stopTracking) saves ep1 and clears callbacks.
        playerState.durationMs = 120_000L
        playerState.currentPositionMs = 90_000L
        manager.stopTracking()
        assertEquals(4, recorder.records.size)
        assertEquals(90f, recorder.records.last().second.lastWatchPosition)
        assertTrue(scheduler.tasks.isEmpty())
    }
}
