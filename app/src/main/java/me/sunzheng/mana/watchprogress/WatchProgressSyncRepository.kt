package me.sunzheng.mana.watchprogress

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.sunzheng.mana.account.auth.SessionOrigin
import me.sunzheng.mana.core.net.v2.Record
import me.sunzheng.mana.core.net.v2.database.WatchProgressDao
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressDao
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class SyncTrigger {
    LOCAL_SAVE,
    REMOTE_MERGE_CONFLICT,
    NETWORK_AVAILABLE,
    APP_FOREGROUND,
    WORK_MANAGER,
    LOGIN_RESTORED
}

sealed class SyncOutcome {
    object Empty : SyncOutcome()
    object Success : SyncOutcome()
    object PermanentFailureOnly : SyncOutcome()
    object AuthRequired : SyncOutcome()
    data class SkippedPrecondition(val reason: String) : SyncOutcome()
    data class RetryLater(val nextDelayMs: Long, val error: String?) : SyncOutcome()
}

/**
 * ISP role interface for video playback writes and merged resume-position reads.
 */
interface WatchProgressRecorder {
    fun recordLocalProgress(userName: String, record: Record)
    fun resolveEffectiveProgress(userName: String, episodeId: UUID): WatchProgressEntity?
}

/**
 * ISP role interface for remote response LWW merging.
 */
interface WatchProgressRemoteMerger {
    fun mergeRemoteProgress(
        userName: String,
        bangumiId: UUID,
        episodeId: UUID,
        remoteEntity: WatchProgressEntity?,
        remoteWatchTimeRaw: Double?
    )
}

/**
 * Sync orchestration entry point shared by foreground listeners and WorkManager.
 */
interface WatchProgressSyncCoordinator {
    fun requestSync(trigger: SyncTrigger)
    suspend fun runSyncOnce(trigger: SyncTrigger): SyncOutcome
}

fun interface WatchProgressClock {
    fun nowMs(): Long
}

interface WatchProgressSessionProvider {
    fun currentUserName(): String
    fun currentHost(): String
    fun hasUsableCredential(origin: String): Boolean
}

fun interface WatchProgressNetworkMonitor {
    fun isNetworkValidated(): Boolean
}

data class BatchSyncResponse(
    val httpCode: Int,
    val isSuccessful: Boolean,
    val bodyStatus: Long?,
    val bodyMessage: String?
)

fun interface WatchProgressBatchTransport {
    suspend fun synchronize(records: List<Record>): BatchSyncResponse
}

interface WatchProgressLogger {
    fun debug(message: String) {}
    fun warn(message: String) {}
}

/**
 * Default offline-first watch progress repository and single-flight sync coordinator.
 */
class DefaultWatchProgressSyncRepository(
    private val pendingDao: PendingWatchProgressDao,
    private val watchProgressDao: WatchProgressDao,
    private val transport: WatchProgressBatchTransport,
    private val backgroundScheduler: WatchProgressBackgroundScheduler,
    private val sessionProvider: WatchProgressSessionProvider,
    private val networkMonitor: WatchProgressNetworkMonitor,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: WatchProgressClock = WatchProgressClock { System.currentTimeMillis() },
    private val logger: WatchProgressLogger = object : WatchProgressLogger {},
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
) : WatchProgressRecorder, WatchProgressRemoteMerger, WatchProgressSyncCoordinator {

    private val syncMutex = Mutex()
    private val writeLock = Any()
    private val requestLoopRunning = AtomicBoolean(false)
    private val pendingResync = AtomicBoolean(false)
    private val pendingTrigger = AtomicReference(SyncTrigger.LOCAL_SAVE)

    override fun recordLocalProgress(userName: String, record: Record) {
        val episodeId = record.episodeId ?: return
        val bangumiId = record.bangumiId ?: return
        val resolvedUser = userName.trim().ifEmpty { sessionProvider.currentUserName().trim() }
        if (resolvedUser.isEmpty()) {
            logger.warn("Skip local progress save: empty userName")
            return
        }
        val hostOrigin = SessionOrigin.keyOfHost(sessionProvider.currentHost())
        if (hostOrigin == null) {
            logger.warn("Skip local progress save: invalid host origin")
            return
        }
        val snapshotRecord = record.copy()
        appScope.launch {
            persistLocalProgress(resolvedUser, hostOrigin, bangumiId, episodeId, snapshotRecord)
        }
    }

    override fun resolveEffectiveProgress(
        userName: String,
        episodeId: UUID
    ): WatchProgressEntity? {
        val resolvedUser = userName.trim()
        if (resolvedUser.isEmpty()) {
            return null
        }
        val existing = watchProgressDao.queryByEpisodeId(episodeId, resolvedUser)
        val pending = pendingDao.queryByKey(resolvedUser, episodeId)
        return if (
            pending != null &&
            WatchProgressSyncPolicy.shouldUsePendingForRead(
                pending.lastWatchTimeMs,
                existing?.lastWatchTime
            )
        ) {
            pending.toWatchProgressEntity(existing)
        } else {
            existing
        }
    }

    override fun mergeRemoteProgress(
        userName: String,
        bangumiId: UUID,
        episodeId: UUID,
        remoteEntity: WatchProgressEntity?,
        remoteWatchTimeRaw: Double?
    ) {
        val resolvedUser = userName.trim()
        if (resolvedUser.isEmpty()) {
            return
        }
        synchronized(writeLock) {
            val pending = pendingDao.queryByKey(resolvedUser, episodeId)
            val existing = watchProgressDao.queryByEpisodeId(episodeId, resolvedUser)
            val decision = WatchProgressSyncPolicy.resolveMerge(
                localPendingMs = pending?.lastWatchTimeMs,
                hasRemote = remoteEntity != null,
                remoteWatchTimeRaw = remoteWatchTimeRaw
            )
            when (decision) {
                WatchProgressSyncPolicy.MergeDecision.NO_OP -> Unit

                WatchProgressSyncPolicy.MergeDecision.USE_REMOTE_NO_PENDING -> {
                    val remote = remoteEntity ?: return
                    upsertWatchProgressSafely(
                        target = remote.withMergedIdentity(existing, resolvedUser, bangumiId, episodeId),
                        existing = existing
                    )
                }

                WatchProgressSyncPolicy.MergeDecision.KEEP_LOCAL_AND_SYNC -> {
                    val localPending = pending ?: return
                    upsertWatchProgressSafely(
                        target = localPending.toWatchProgressEntity(existing),
                        existing = existing
                    )
                    if (localPending.syncStatus == PendingWatchProgressEntity.SYNC_STATUS_PENDING) {
                        requestSync(SyncTrigger.REMOTE_MERGE_CONFLICT)
                    }
                }

                WatchProgressSyncPolicy.MergeDecision.ACCEPT_REMOTE_AND_CLEAR_PENDING -> {
                    val remote = remoteEntity ?: return
                    val localPending = pending ?: return
                    upsertWatchProgressSafely(
                        target = remote.withMergedIdentity(existing, resolvedUser, bangumiId, episodeId),
                        existing = existing
                    )
                    pendingDao.deleteIfNotUpdatedAfter(
                        userName = resolvedUser,
                        episodeId = episodeId,
                        snapshotUpdatedAtMs = localPending.updatedAtMs
                    )
                }
            }
        }
    }

    override fun requestSync(trigger: SyncTrigger) {
        pendingTrigger.set(trigger)
        pendingResync.set(true)
        if (!requestLoopRunning.compareAndSet(false, true)) {
            return
        }
        appScope.launch {
            try {
                while (pendingResync.getAndSet(false)) {
                    val nextTrigger = pendingTrigger.get()
                    runSyncOnce(nextTrigger)
                }
            } finally {
                requestLoopRunning.set(false)
                // Guard against a trigger arriving between getAndSet(false) and set(false).
                if (pendingResync.get()) {
                    requestSync(pendingTrigger.get())
                }
            }
        }
    }

    override suspend fun runSyncOnce(trigger: SyncTrigger): SyncOutcome =
        syncMutex.withLock {
            runSyncOnceLocked(trigger)
        }

    private fun persistLocalProgress(
        userName: String,
        hostOrigin: String,
        bangumiId: UUID,
        episodeId: UUID,
        record: Record
    ) {
        synchronized(writeLock) {
            val nowMs = clock.nowMs()
            val previous = pendingDao.queryByKey(userName, episodeId)
            val updatedAtMs = if (previous != null && previous.updatedAtMs >= nowMs) {
                previous.updatedAtMs + 1L
            } else {
                nowMs
            }
            val lastWatchTimeMs = if (record.lastWatchTime > 0L) {
                WatchProgressSyncPolicy.normalizeEpochMillis(record.lastWatchTime.toDouble())
            } else {
                nowMs
            }
            val pending = PendingWatchProgressEntity(
                userName = userName,
                episodeId = episodeId,
                bangumiId = bangumiId,
                hostOrigin = hostOrigin,
                lastWatchPosition = record.lastWatchPosition,
                percentage = record.percentage,
                isFinished = record.isFinised,
                lastWatchTimeMs = lastWatchTimeMs,
                updatedAtMs = updatedAtMs,
                syncStatus = PendingWatchProgressEntity.SYNC_STATUS_PENDING,
                retryCount = 0,
                nextRetryAtMs = 0L,
                lastError = null
            )
            pendingDao.upsert(pending)

            val existing = watchProgressDao.queryByEpisodeId(episodeId, userName)
            upsertWatchProgressSafely(
                target = pending.toWatchProgressEntity(existing, record),
                existing = existing
            )
        }
        backgroundScheduler.enqueueConnectedSync(initialDelayMs = 0L, replaceExisting = false)
        requestSync(SyncTrigger.LOCAL_SAVE)
    }

    private suspend fun runSyncOnceLocked(trigger: SyncTrigger): SyncOutcome {
        val hostOrigin = SessionOrigin.keyOfHost(sessionProvider.currentHost())
            ?: return SyncOutcome.SkippedPrecondition("invalid_host")
        val userName = sessionProvider.currentUserName().trim()
        if (userName.isEmpty()) {
            return SyncOutcome.SkippedPrecondition("empty_user")
        }
        if (!sessionProvider.hasUsableCredential(hostOrigin)) {
            logger.debug("Skip sync ($trigger): no usable credential for $hostOrigin")
            return SyncOutcome.AuthRequired
        }
        if (!networkMonitor.isNetworkValidated()) {
            logger.debug("Skip sync ($trigger): network unavailable")
            return SyncOutcome.SkippedPrecondition("network_unavailable")
        }

        if (trigger == SyncTrigger.NETWORK_AVAILABLE || trigger == SyncTrigger.LOGIN_RESTORED) {
            pendingDao.resetRetryBackoff(userName, hostOrigin)
        }

        var sawSuccess = false
        var sawPermanentFailure = false
        var sawRetryableFailure = false
        var minRetryDelayMs = Long.MAX_VALUE
        var lastError: String? = null
        var drainedBatches = 0

        while (drainedBatches < MAX_DRAIN_BATCHES) {
            val dueItems = pendingDao.queryDuePending(
                userName = userName,
                hostOrigin = hostOrigin,
                nowMs = clock.nowMs(),
                limit = WatchProgressSyncPolicy.MAX_BATCH_SIZE
            )
            if (dueItems.isEmpty()) {
                break
            }
            drainedBatches += 1
            val batchResult = syncBatch(dueItems)
            when (batchResult) {
                is BatchOutcome.Completed -> {
                    sawSuccess = sawSuccess || batchResult.succeededCount > 0
                    sawPermanentFailure = sawPermanentFailure || batchResult.permanentFailureCount > 0
                    if (batchResult.retryableFailureCount > 0) {
                        sawRetryableFailure = true
                        minRetryDelayMs = minOf(minRetryDelayMs, batchResult.minRetryDelayMs)
                        lastError = batchResult.lastError
                        break
                    }
                }

                BatchOutcome.AuthRequired -> {
                    logger.warn("Watch progress sync paused on 401/403; keeping queue intact")
                    return SyncOutcome.AuthRequired
                }
            }
        }

        val remainingPending = pendingDao.countPending(userName, hostOrigin)
        if (remainingPending == 0) {
            backgroundScheduler.cancelScheduledSync()
            return when {
                sawSuccess -> SyncOutcome.Success
                sawPermanentFailure -> SyncOutcome.PermanentFailureOnly
                else -> SyncOutcome.Empty
            }
        }
        if (sawRetryableFailure) {
            val scheduleDelay = if (minRetryDelayMs == Long.MAX_VALUE) {
                WatchProgressSyncPolicy.BACKOFF_SCHEDULE_MS.first()
            } else {
                minRetryDelayMs
            }
            if (trigger != SyncTrigger.WORK_MANAGER) {
                backgroundScheduler.enqueueConnectedSync(
                    initialDelayMs = scheduleDelay,
                    replaceExisting = true
                )
            }
            return SyncOutcome.RetryLater(scheduleDelay, lastError)
        }
        if (drainedBatches == 0) {
            return SyncOutcome.RetryLater(
                nextDelayMs = WatchProgressSyncPolicy.BACKOFF_SCHEDULE_MS.first(),
                error = "pending_in_backoff"
            )
        }
        return SyncOutcome.Success
    }

    private suspend fun syncBatch(items: List<PendingWatchProgressEntity>): BatchOutcome {
        val response = executeTransport(items)
        when (response) {
            TransportResult.Success -> {
                items.forEach { item ->
                    pendingDao.deleteIfNotUpdatedAfter(
                        userName = item.userName,
                        episodeId = item.episodeId,
                        snapshotUpdatedAtMs = item.updatedAtMs
                    )
                }
                return BatchOutcome.Completed(succeededCount = items.size)
            }

            is TransportResult.Failure -> {
                if (response.kind == WatchProgressSyncPolicy.SyncErrorKind.AUTH_REQUIRED) {
                    return BatchOutcome.AuthRequired
                }
                if (WatchProgressSyncPolicy.shouldSplitBatchOnFailure(items.size, response.kind)) {
                    logger.warn("Downgrading batch of ${items.size} to single-item replay: ${response.error}")
                    return replayIndividually(items)
                }
                return applyFailureToItems(items, response.kind, response.error)
            }
        }
    }

    private suspend fun replayIndividually(items: List<PendingWatchProgressEntity>): BatchOutcome {
        var succeeded = 0
        var permanentFailed = 0
        var retryableFailed = 0
        var minDelay = Long.MAX_VALUE
        var lastError: String? = null

        for (item in items) {
            when (val result = executeTransport(listOf(item))) {
                TransportResult.Success -> {
                    pendingDao.deleteIfNotUpdatedAfter(
                        userName = item.userName,
                        episodeId = item.episodeId,
                        snapshotUpdatedAtMs = item.updatedAtMs
                    )
                    succeeded += 1
                }

                is TransportResult.Failure -> {
                    if (result.kind == WatchProgressSyncPolicy.SyncErrorKind.AUTH_REQUIRED) {
                        return BatchOutcome.AuthRequired
                    }
                    val applied = applyFailureToItems(listOf(item), result.kind, result.error)
                    if (applied is BatchOutcome.Completed) {
                        permanentFailed += applied.permanentFailureCount
                        retryableFailed += applied.retryableFailureCount
                        if (applied.retryableFailureCount > 0) {
                            minDelay = minOf(minDelay, applied.minRetryDelayMs)
                            lastError = applied.lastError
                        }
                    }
                }
            }
        }
        return BatchOutcome.Completed(
            succeededCount = succeeded,
            permanentFailureCount = permanentFailed,
            retryableFailureCount = retryableFailed,
            minRetryDelayMs = minDelay,
            lastError = lastError
        )
    }

    private fun applyFailureToItems(
        items: List<PendingWatchProgressEntity>,
        kind: WatchProgressSyncPolicy.SyncErrorKind,
        error: String?
    ): BatchOutcome {
        if (kind == WatchProgressSyncPolicy.SyncErrorKind.CLIENT_PERMANENT) {
            items.forEach { item ->
                pendingDao.markPermanentFailure(
                    userName = item.userName,
                    episodeId = item.episodeId,
                    snapshotUpdatedAtMs = item.updatedAtMs,
                    lastError = error
                )
            }
            logger.warn("Marked ${items.size} watch progress item(s) permanent failure: $error")
            return BatchOutcome.Completed(permanentFailureCount = items.size, lastError = error)
        }

        val nowMs = clock.nowMs()
        var minDelay = Long.MAX_VALUE
        items.forEach { item ->
            val nextRetryCount = item.retryCount + 1
            val delayMs = WatchProgressSyncPolicy.computeBackoffDelayMs(nextRetryCount)
            minDelay = minOf(minDelay, delayMs)
            pendingDao.recordRetryableFailure(
                userName = item.userName,
                episodeId = item.episodeId,
                snapshotUpdatedAtMs = item.updatedAtMs,
                retryCount = nextRetryCount,
                nextRetryAtMs = nowMs + delayMs,
                lastError = error
            )
        }
        logger.warn("Scheduled retry for ${items.size} watch progress item(s) in ${minDelay}ms: $error")
        return BatchOutcome.Completed(
            retryableFailureCount = items.size,
            minRetryDelayMs = minDelay,
            lastError = error
        )
    }

    private suspend fun executeTransport(items: List<PendingWatchProgressEntity>): TransportResult {
        return try {
            val response = transport.synchronize(items.map { it.toSyncRecord() })
            if (WatchProgressSyncPolicy.isResponseSuccess(response.isSuccessful, response.bodyStatus)) {
                TransportResult.Success
            } else {
                val kind = WatchProgressSyncPolicy.classifyFailure(
                    httpCode = response.httpCode,
                    isSuccessful = response.isSuccessful,
                    bodyStatus = response.bodyStatus
                )
                val detail = "http=${response.httpCode}, status=${response.bodyStatus}, msg=${response.bodyMessage}"
                TransportResult.Failure(kind, detail)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TransportResult.Failure(
                kind = WatchProgressSyncPolicy.SyncErrorKind.RETRYABLE,
                error = e.message ?: e.javaClass.simpleName
            )
        }
    }

    private fun upsertWatchProgressSafely(
        target: WatchProgressEntity,
        existing: WatchProgressEntity?
    ) {
        try {
            if (existing != null) {
                watchProgressDao.update(target)
            } else {
                watchProgressDao.insert(target)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline recovered episodes may not have bangumi/episode foreign key rows yet.
            logger.debug("Deferred watchprogress projection: ${e.message}")
        }
    }

    private fun PendingWatchProgressEntity.toSyncRecord(): Record = Record(
        id = null,
        userId = null,
        userName = null,
        lastWatchPosition = lastWatchPosition,
        bangumiId = bangumiId,
        watchStatus = 0L,
        episodeId = episodeId,
        percentage = percentage,
        lastWatchTime = lastWatchTimeMs,
        isFinised = isFinished
    )

    private fun PendingWatchProgressEntity.toWatchProgressEntity(
        existing: WatchProgressEntity?,
        record: Record? = null
    ): WatchProgressEntity = WatchProgressEntity(
        id = existing?.id ?: record?.id ?: UUID.randomUUID(),
        userId = existing?.userId ?: record?.userId,
        userName = userName,
        lastWatchPosition = lastWatchPosition,
        bangumiId = bangumiId,
        watchStatus = existing?.watchStatus ?: record?.watchStatus ?: 0L,
        episodeId = episodeId,
        percentage = percentage,
        lastWatchTime = lastWatchTimeMs.toFloat(),
        isFinised = isFinished
    )

    private fun WatchProgressEntity.withMergedIdentity(
        existing: WatchProgressEntity?,
        resolvedUser: String,
        bangumiId: UUID,
        episodeId: UUID
    ): WatchProgressEntity = copy(
        id = existing?.id ?: id,
        userName = resolvedUser,
        bangumiId = this.bangumiId ?: bangumiId,
        episodeId = this.episodeId ?: episodeId
    )

    private sealed class TransportResult {
        object Success : TransportResult()
        data class Failure(
            val kind: WatchProgressSyncPolicy.SyncErrorKind,
            val error: String?
        ) : TransportResult()
    }

    private sealed class BatchOutcome {
        object AuthRequired : BatchOutcome()
        data class Completed(
            val succeededCount: Int = 0,
            val permanentFailureCount: Int = 0,
            val retryableFailureCount: Int = 0,
            val minRetryDelayMs: Long = Long.MAX_VALUE,
            val lastError: String? = null
        ) : BatchOutcome()
    }

    companion object {
        private const val MAX_DRAIN_BATCHES = 10
    }
}
