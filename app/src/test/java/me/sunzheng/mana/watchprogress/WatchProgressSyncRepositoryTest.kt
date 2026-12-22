package me.sunzheng.mana.watchprogress

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.core.net.v2.Record
import me.sunzheng.mana.core.net.v2.database.WatchProgressDao
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressDao
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class WatchProgressSyncRepositoryTest {

    private class FakePendingDao : PendingWatchProgressDao {
        private val lock = Any()
        val rows = LinkedHashMap<Pair<String, UUID>, PendingWatchProgressEntity>()

        override fun upsert(entity: PendingWatchProgressEntity) {
            synchronized(lock) {
                rows[entity.userName to entity.episodeId] = entity
            }
        }

        override fun queryByKey(userName: String, episodeId: UUID): PendingWatchProgressEntity? =
            synchronized(lock) { rows[userName to episodeId] }

        override fun queryDuePending(
            userName: String,
            hostOrigin: String,
            nowMs: Long,
            limit: Int,
            pendingStatus: Int
        ): List<PendingWatchProgressEntity> = synchronized(lock) {
            rows.values
                .filter {
                    it.userName == userName &&
                        it.hostOrigin == hostOrigin &&
                        it.syncStatus == pendingStatus &&
                        it.nextRetryAtMs <= nowMs
                }
                .sortedBy { it.updatedAtMs }
                .take(limit)
        }

        override fun countPending(
            userName: String,
            hostOrigin: String,
            pendingStatus: Int
        ): Int = synchronized(lock) {
            rows.values.count {
                it.userName == userName &&
                    it.hostOrigin == hostOrigin &&
                    it.syncStatus == pendingStatus
            }
        }

        override fun deleteIfNotUpdatedAfter(
            userName: String,
            episodeId: UUID,
            snapshotUpdatedAtMs: Long
        ): Int = synchronized(lock) {
            val key = userName to episodeId
            val existing = rows[key] ?: return 0
            if (existing.updatedAtMs <= snapshotUpdatedAtMs) {
                rows.remove(key)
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
        ): Int = synchronized(lock) {
            val key = userName to episodeId
            val existing = rows[key] ?: return 0
            if (existing.updatedAtMs <= snapshotUpdatedAtMs) {
                rows[key] = existing.copy(
                    retryCount = retryCount,
                    nextRetryAtMs = nextRetryAtMs,
                    lastError = lastError
                )
                1
            } else {
                0
            }
        }

        override fun markPermanentFailure(
            userName: String,
            episodeId: UUID,
            snapshotUpdatedAtMs: Long,
            lastError: String?,
            failedStatus: Int
        ): Int = synchronized(lock) {
            val key = userName to episodeId
            val existing = rows[key] ?: return 0
            if (existing.updatedAtMs <= snapshotUpdatedAtMs) {
                rows[key] = existing.copy(
                    syncStatus = failedStatus,
                    lastError = lastError
                )
                1
            } else {
                0
            }
        }

        override fun resetRetryBackoff(
            userName: String,
            hostOrigin: String,
            pendingStatus: Int
        ): Int = synchronized(lock) {
            var count = 0
            rows.entries.toList().forEach { (key, value) ->
                if (value.userName == userName &&
                    value.hostOrigin == hostOrigin &&
                    value.syncStatus == pendingStatus
                ) {
                    rows[key] = value.copy(nextRetryAtMs = 0L)
                    count += 1
                }
            }
            count
        }
    }

    private class FakeWatchProgressDao(
        var throwOnWrite: Boolean = false
    ) : WatchProgressDao {
        private val lock = Any()
        val rows = LinkedHashMap<UUID, WatchProgressEntity>()

        override fun queryById(id: UUID): WatchProgressEntity? = synchronized(lock) { rows[id] }

        override fun queryListByBangumiId(
            bangumiId: UUID,
            userName: String
        ): List<WatchProgressEntity> = synchronized(lock) {
            rows.values.filter { it.bangumiId == bangumiId && it.userName == userName }
        }

        override fun queryByEpisodeId(episodeId: UUID, userName: String): WatchProgressEntity? =
            synchronized(lock) {
                rows.values
                    .filter { it.episodeId == episodeId && it.userName == userName }
                    .maxByOrNull { it.lastWatchTime }
            }

        override fun update(vararg model: WatchProgressEntity) {
            if (throwOnWrite) {
                throw IllegalStateException("foreign key constraint failed")
            }
            synchronized(lock) { model.forEach { rows[it.id] = it } }
        }

        override fun insert(vararg model: WatchProgressEntity) {
            if (throwOnWrite) {
                throw IllegalStateException("foreign key constraint failed")
            }
            synchronized(lock) { model.forEach { rows[it.id] = it } }
        }

        override fun delete(vararg model: WatchProgressEntity) {
            synchronized(lock) { model.forEach { rows.remove(it.id) } }
        }
    }

    private class FakeBackgroundScheduler : WatchProgressBackgroundScheduler {
        data class EnqueueCall(val initialDelayMs: Long, val replaceExisting: Boolean)

        val enqueues = mutableListOf<EnqueueCall>()
        var cancelCount = 0

        override fun enqueueConnectedSync(initialDelayMs: Long, replaceExisting: Boolean) {
            enqueues += EnqueueCall(initialDelayMs, replaceExisting)
        }

        override fun cancelScheduledSync() {
            cancelCount += 1
        }
    }

    private class FakeSessionProvider(
        var userName: String = "alice",
        var host: String = "https://mana.example.test",
        var usableCredential: Boolean = true
    ) : WatchProgressSessionProvider {
        override fun currentUserName(): String = userName
        override fun currentHost(): String = host
        override fun hasUsableCredential(origin: String): Boolean = usableCredential
    }

    private class Harness(
        var networkAvailable: Boolean = true,
        var nowMs: Long = 1_798_000_000_000L,
        throwOnWatchProgressWrite: Boolean = false,
        val transportHandler: suspend (List<Record>) -> BatchSyncResponse = {
            BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
        }
    ) {
        val pendingDao = FakePendingDao()
        val watchProgressDao = FakeWatchProgressDao(throwOnWrite = throwOnWatchProgressWrite)
        val scheduler = FakeBackgroundScheduler()
        val session = FakeSessionProvider()
        val sentBatches = mutableListOf<List<Record>>()

        val repository = DefaultWatchProgressSyncRepository(
            pendingDao = pendingDao,
            watchProgressDao = watchProgressDao,
            transport = { records ->
                synchronized(sentBatches) { sentBatches += records }
                transportHandler(records)
            },
            backgroundScheduler = scheduler,
            sessionProvider = session,
            networkMonitor = { networkAvailable },
            ioDispatcher = Dispatchers.Unconfined,
            clock = { nowMs }
        )
    }

    @Test
    fun offlineWriteSurvivesForeignKeyFailureEnqueuesWorkerAndResolvesOnRead() {
        val harness = Harness(networkAvailable = false, throwOnWatchProgressWrite = true)
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()

        harness.repository.recordLocalProgress(
            userName = "alice",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 120f,
                percentage = 0.5f,
                lastWatchTime = 1_798_000_000_500L,
                isFinised = false
            )
        )

        val pending = harness.pendingDao.queryByKey("alice", episodeId)
        assertNotNull(pending)
        assertEquals(120f, pending?.lastWatchPosition)
        assertEquals(1_798_000_000_500L, pending?.lastWatchTimeMs)
        assertEquals(
            listOf(FakeBackgroundScheduler.EnqueueCall(initialDelayMs = 0L, replaceExisting = false)),
            harness.scheduler.enqueues
        )

        // Effective read falls back to pending queue when watchprogress table has no row.
        val effective = harness.repository.resolveEffectiveProgress("alice", episodeId)
        assertNotNull(effective)
        assertEquals(120f, effective?.lastWatchPosition)
        assertEquals(0.5f, effective?.percentage)
    }

    @Test
    fun repeatedWritesCoalesceAndStrictlyAdvanceUpdatedAtMs() {
        val harness = Harness(networkAvailable = false)
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()

        harness.repository.recordLocalProgress(
            userName = "alice",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 30f,
                percentage = 0.1f,
                lastWatchTime = harness.nowMs
            )
        )
        val firstUpdatedAt = harness.pendingDao.queryByKey("alice", episodeId)?.updatedAtMs ?: 0L

        harness.repository.recordLocalProgress(
            userName = "alice",
            record = Record(
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 90f,
                percentage = 0.3f,
                lastWatchTime = harness.nowMs + 100L
            )
        )
        val second = harness.pendingDao.queryByKey("alice", episodeId)
        assertEquals(1, harness.pendingDao.rows.size)
        assertEquals(90f, second?.lastWatchPosition)
        assertTrue((second?.updatedAtMs ?: 0L) > firstUpdatedAt)
    }

    @Test
    fun mergeRemoteProgressProjectsOfflineEpisodeWhenRemoteIsNull() {
        val harness = Harness(networkAvailable = false)
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 300f,
                percentage = 0.75f,
                isFinished = false,
                lastWatchTimeMs = 1_798_000_000_500L,
                updatedAtMs = 1_798_000_000_500L
            )
        )

        harness.repository.mergeRemoteProgress(
            userName = "alice",
            bangumiId = bangumiId,
            episodeId = episodeId,
            remoteEntity = null,
            remoteWatchTimeRaw = null
        )

        val projected = harness.watchProgressDao.queryByEpisodeId(episodeId, "alice")
        assertNotNull(projected)
        assertEquals(300f, projected?.lastWatchPosition)
        assertNotNull(harness.pendingDao.queryByKey("alice", episodeId))
    }

    @Test
    fun mergeRemoteProgressUsesDoubleLwwToProtectLocalOrAcceptNewerRemote() {
        val harness = Harness(networkAvailable = false)
        val bangumiId = UUID.randomUUID()
        val episodeId = UUID.randomUUID()
        val baseTime = 1_798_000_000_000L

        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 200f,
                percentage = 0.5f,
                isFinished = false,
                lastWatchTimeMs = baseTime + 500L,
                updatedAtMs = baseTime + 500L
            )
        )

        // Older remote (by 500ms, equal in Float) must NOT overwrite local pending.
        harness.repository.mergeRemoteProgress(
            userName = "alice",
            bangumiId = bangumiId,
            episodeId = episodeId,
            remoteEntity = WatchProgressEntity(
                id = UUID.randomUUID(),
                userName = "alice",
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 50f,
                percentage = 0.12f,
                lastWatchTime = baseTime.toFloat()
            ),
            remoteWatchTimeRaw = baseTime.toDouble()
        )
        assertEquals(200f, harness.watchProgressDao.queryByEpisodeId(episodeId, "alice")?.lastWatchPosition)
        assertNotNull(harness.pendingDao.queryByKey("alice", episodeId))

        // Newer remote (by 1000ms over local) replaces watchprogress and CAS-deletes pending.
        harness.repository.mergeRemoteProgress(
            userName = "alice",
            bangumiId = bangumiId,
            episodeId = episodeId,
            remoteEntity = WatchProgressEntity(
                id = UUID.randomUUID(),
                userName = "alice",
                bangumiId = bangumiId,
                episodeId = episodeId,
                lastWatchPosition = 450f,
                percentage = 0.9f,
                lastWatchTime = (baseTime + 1500L).toFloat()
            ),
            remoteWatchTimeRaw = (baseTime + 1500L).toDouble()
        )
        assertEquals(450f, harness.watchProgressDao.queryByEpisodeId(episodeId, "alice")?.lastWatchPosition)
        assertNull(harness.pendingDao.queryByKey("alice", episodeId))
    }

    @Test
    fun syncBatchSuccessWithNullBodyIdClearsQueueAndCancelsWorker() = runBlocking {
        val harness = Harness(
            transportHandler = {
                BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
            }
        )
        val bangumiId = UUID.randomUUID()
        repeat(25) { index ->
            harness.pendingDao.upsert(
                PendingWatchProgressEntity(
                    userName = "alice",
                    episodeId = UUID.randomUUID(),
                    bangumiId = bangumiId,
                    hostOrigin = "http://mana.example.test",
                    lastWatchPosition = index.toFloat(),
                    percentage = 0.5f,
                    lastWatchTimeMs = harness.nowMs + index,
                    updatedAtMs = harness.nowMs + index
                )
            )
        }

        val outcome = harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(2, harness.sentBatches.size)
        assertEquals(20, harness.sentBatches[0].size)
        assertEquals(5, harness.sentBatches[1].size)
        assertTrue(harness.pendingDao.rows.isEmpty())
        assertEquals(1, harness.scheduler.cancelCount)
    }

    @Test
    fun poisonPillBatchDowngradesToSingleItemReplayAndIsolatesBadRecord() = runBlocking {
        val badEpisodeId = UUID.randomUUID()
        val goodEpisode1 = UUID.randomUUID()
        val goodEpisode2 = UUID.randomUUID()
        val bangumiId = UUID.randomUUID()

        val harness = Harness(
            transportHandler = { records ->
                if (records.size > 1) {
                    BatchSyncResponse(httpCode = 404, isSuccessful = false, bodyStatus = null, bodyMessage = "missing")
                } else if (records.single().episodeId == badEpisodeId) {
                    BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 1L, bodyMessage = "deleted")
                } else {
                    BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
                }
            }
        )

        listOf(goodEpisode1, badEpisodeId, goodEpisode2).forEachIndexed { idx, epId ->
            harness.pendingDao.upsert(
                PendingWatchProgressEntity(
                    userName = "alice",
                    episodeId = epId,
                    bangumiId = bangumiId,
                    hostOrigin = "http://mana.example.test",
                    lastWatchPosition = (idx + 1) * 10f,
                    percentage = 0.4f,
                    lastWatchTimeMs = harness.nowMs + idx,
                    updatedAtMs = harness.nowMs + idx
                )
            )
        }

        val outcome = harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
        assertEquals(SyncOutcome.Success, outcome)
        assertNull(harness.pendingDao.queryByKey("alice", goodEpisode1))
        assertNull(harness.pendingDao.queryByKey("alice", goodEpisode2))
        val badRow = harness.pendingDao.queryByKey("alice", badEpisodeId)
        assertEquals(PendingWatchProgressEntity.SYNC_STATUS_FAILED_PERMANENT, badRow?.syncStatus)
        assertEquals(1, harness.scheduler.cancelCount)
    }

    @Test
    fun casDeletePreservesNewerProgressWrittenDuringInFlightSync() = runBlocking {
        val episodeId = UUID.randomUUID()
        val bangumiId = UUID.randomUUID()
        var callCount = 0
        lateinit var harness: Harness
        harness = Harness(
            transportHandler = {
                callCount += 1
                if (callCount == 1) {
                    // Simulate user advancing playback while HTTP request 1 is in flight.
                    harness.pendingDao.upsert(
                        PendingWatchProgressEntity(
                            userName = "alice",
                            episodeId = episodeId,
                            bangumiId = bangumiId,
                            hostOrigin = "http://mana.example.test",
                            lastWatchPosition = 600f,
                            percentage = 0.9f,
                            lastWatchTimeMs = harness.nowMs + 5_000L,
                            updatedAtMs = harness.nowMs + 5_000L
                        )
                    )
                    BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
                } else {
                    // Second attempt (carrying the newer snapshot) fails transiently.
                    BatchSyncResponse(httpCode = 503, isSuccessful = false, bodyStatus = null, bodyMessage = "busy")
                }
            }
        )
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 100f,
                percentage = 0.2f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        val outcome = harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
        assertTrue(outcome is SyncOutcome.RetryLater)
        assertEquals(2, harness.sentBatches.size)
        assertEquals(100f, harness.sentBatches[0].single().lastWatchPosition)
        assertEquals(600f, harness.sentBatches[1].single().lastWatchPosition)
        val retained = harness.pendingDao.queryByKey("alice", episodeId)
        assertNotNull(retained)
        assertEquals(600f, retained?.lastWatchPosition)
        assertEquals(0, harness.scheduler.cancelCount)
    }

    @Test
    fun authRequired401KeepsQueueIntactWithoutCancelingOrRetrying() = runBlocking {
        val harness = Harness(
            transportHandler = {
                BatchSyncResponse(httpCode = 401, isSuccessful = false, bodyStatus = null, bodyMessage = "unauthorized")
            }
        )
        val episodeId = UUID.randomUUID()
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = episodeId,
                bangumiId = UUID.randomUUID(),
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 80f,
                percentage = 0.3f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        val outcome = harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
        assertEquals(SyncOutcome.AuthRequired, outcome)
        val row = harness.pendingDao.queryByKey("alice", episodeId)
        assertNotNull(row)
        assertEquals(PendingWatchProgressEntity.SYNC_STATUS_PENDING, row?.syncStatus)
        assertEquals(0, row?.retryCount)
        assertEquals(0, harness.scheduler.cancelCount)
    }

    @Test
    fun retryableFailureRecordsBackoffReschedulesWorkerAndResetsOnNetworkAvailable() = runBlocking {
        var shouldFail = true
        val harness = Harness(
            transportHandler = {
                if (shouldFail) {
                    throw IOException("timeout")
                }
                BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
            }
        )
        val episodeId = UUID.randomUUID()
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = episodeId,
                bangumiId = UUID.randomUUID(),
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 80f,
                percentage = 0.3f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        val failedOutcome = harness.repository.runSyncOnce(SyncTrigger.LOCAL_SAVE)
        assertTrue(failedOutcome is SyncOutcome.RetryLater)
        assertEquals(30_000L, (failedOutcome as SyncOutcome.RetryLater).nextDelayMs)
        val backedOff = harness.pendingDao.queryByKey("alice", episodeId)
        assertEquals(1, backedOff?.retryCount)
        assertEquals(harness.nowMs + 30_000L, backedOff?.nextRetryAtMs)
        assertEquals(
            listOf(FakeBackgroundScheduler.EnqueueCall(initialDelayMs = 30_000L, replaceExisting = true)),
            harness.scheduler.enqueues
        )

        // Fresh NETWORK_AVAILABLE trigger resets backoff and drains immediately.
        shouldFail = false
        val recoveredOutcome = harness.repository.runSyncOnce(SyncTrigger.NETWORK_AVAILABLE)
        assertEquals(SyncOutcome.Success, recoveredOutcome)
        assertNull(harness.pendingDao.queryByKey("alice", episodeId))
        assertEquals(1, harness.scheduler.cancelCount)
    }

    @Test
    fun isolatesPendingRowsByUserNameAndHostOrigin() = runBlocking {
        val harness = Harness()
        val bangumiId = UUID.randomUUID()
        val aliceEp = UUID.randomUUID()
        val bobEp = UUID.randomUUID()
        val otherOriginEp = UUID.randomUUID()

        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = aliceEp,
                bangumiId = bangumiId,
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 10f,
                percentage = 0.1f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "bob",
                episodeId = bobEp,
                bangumiId = bangumiId,
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 20f,
                percentage = 0.2f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = otherOriginEp,
                bangumiId = bangumiId,
                hostOrigin = "http://other.example.test",
                lastWatchPosition = 30f,
                percentage = 0.3f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        val outcome = harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, harness.sentBatches.size)
        assertEquals(listOf(aliceEp), harness.sentBatches.single().map { it.episodeId })
        assertNull(harness.pendingDao.queryByKey("alice", aliceEp))
        assertNotNull(harness.pendingDao.queryByKey("bob", bobEp))
        assertNotNull(harness.pendingDao.queryByKey("alice", otherOriginEp))
    }

    @Test
    fun runSyncOnceSerializesConcurrentCallsWithSingleFlightMutex() = runBlocking {
        val activeCalls = AtomicInteger(0)
        val maxConcurrentCalls = AtomicInteger(0)
        val harness = Harness(
            transportHandler = {
                val active = activeCalls.incrementAndGet()
                maxConcurrentCalls.updateAndGet { prev -> maxOf(prev, active) }
                try {
                    delay(50L)
                    BatchSyncResponse(httpCode = 200, isSuccessful = true, bodyStatus = 0L, bodyMessage = null)
                } finally {
                    activeCalls.decrementAndGet()
                }
            }
        )
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = UUID.randomUUID(),
                bangumiId = UUID.randomUUID(),
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 50f,
                percentage = 0.5f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        val first = async(Dispatchers.Default) { harness.repository.runSyncOnce(SyncTrigger.APP_FOREGROUND) }
        val second = async(Dispatchers.Default) { harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER) }
        first.await()
        second.await()

        assertEquals(1, maxConcurrentCalls.get())
    }

    @Test(expected = CancellationException::class)
    fun cancellationExceptionPropagatesOutOfRunSyncOnce(): Unit = runBlocking {
        val harness = Harness(
            transportHandler = {
                throw CancellationException("cancelled")
            }
        )
        harness.pendingDao.upsert(
            PendingWatchProgressEntity(
                userName = "alice",
                episodeId = UUID.randomUUID(),
                bangumiId = UUID.randomUUID(),
                hostOrigin = "http://mana.example.test",
                lastWatchPosition = 50f,
                percentage = 0.5f,
                lastWatchTimeMs = harness.nowMs,
                updatedAtMs = harness.nowMs
            )
        )

        harness.repository.runSyncOnce(SyncTrigger.WORK_MANAGER)
    }
}
