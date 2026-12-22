package me.sunzheng.mana.watchprogress

import me.sunzheng.mana.watchprogress.WatchProgressSyncPolicy.MergeDecision
import me.sunzheng.mana.watchprogress.WatchProgressSyncPolicy.SyncErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchProgressSyncPolicyTest {

    @Test
    fun normalizeEpochMillisHandlesSecondsMillisAndInvalidValues() {
        assertEquals(0L, WatchProgressSyncPolicy.normalizeEpochMillis(0.0))
        assertEquals(0L, WatchProgressSyncPolicy.normalizeEpochMillis(-100.0))
        assertEquals(0L, WatchProgressSyncPolicy.normalizeEpochMillis(Double.NaN))
        assertEquals(0L, WatchProgressSyncPolicy.normalizeEpochMillis(Double.POSITIVE_INFINITY))
        assertEquals(0L, WatchProgressSyncPolicy.normalizeEpochMillis(Double.NEGATIVE_INFINITY))

        // 10-digit Unix seconds (including fractional seconds) -> millis
        assertEquals(1_700_000_000_000L, WatchProgressSyncPolicy.normalizeEpochMillis(1_700_000_000.0))
        assertEquals(1_700_000_000_290L, WatchProgressSyncPolicy.normalizeEpochMillis(1_700_000_000.29))

        // 13-digit Unix millis -> exact Long without Float precision loss
        val exactMillis = 1_798_000_000_123L
        assertEquals(exactMillis, WatchProgressSyncPolicy.normalizeEpochMillis(exactMillis.toDouble()))
        assertEquals(Long.MAX_VALUE, WatchProgressSyncPolicy.normalizeEpochMillis(Double.MAX_VALUE))
    }

    @Test
    fun resolveMergePreservesDoublePrecisionAgainstFloatTruncation() {
        val baseMillis = 1_798_000_000_000L
        // Two timestamps separated by 500ms would collapse into the same 32-bit Float value.
        val localNewer = baseMillis + 500L
        assertEquals(
            baseMillis.toFloat(),
            localNewer.toFloat()
        )

        assertEquals(
            MergeDecision.KEEP_LOCAL_AND_SYNC,
            WatchProgressSyncPolicy.resolveMerge(
                localPendingMs = localNewer,
                hasRemote = true,
                remoteWatchTimeRaw = baseMillis.toDouble()
            )
        )
        assertEquals(
            MergeDecision.ACCEPT_REMOTE_AND_CLEAR_PENDING,
            WatchProgressSyncPolicy.resolveMerge(
                localPendingMs = baseMillis,
                hasRemote = true,
                remoteWatchTimeRaw = localNewer.toDouble()
            )
        )
        assertEquals(
            MergeDecision.KEEP_LOCAL_AND_SYNC,
            WatchProgressSyncPolicy.resolveMerge(
                localPendingMs = baseMillis,
                hasRemote = true,
                remoteWatchTimeRaw = baseMillis.toDouble()
            )
        )
    }

    @Test
    fun resolveMergeHandlesRemoteNullAndNoPending() {
        assertEquals(
            MergeDecision.NO_OP,
            WatchProgressSyncPolicy.resolveMerge(null, false, null)
        )
        assertEquals(
            MergeDecision.USE_REMOTE_NO_PENDING,
            WatchProgressSyncPolicy.resolveMerge(null, true, 1_798_000_000_000.0)
        )
        assertEquals(
            MergeDecision.KEEP_LOCAL_AND_SYNC,
            WatchProgressSyncPolicy.resolveMerge(1_798_000_000_000L, false, null)
        )
    }

    @Test
    fun resolveMergeComparesSecondsRemoteAgainstMillisLocal() {
        val seconds = 1_700_000_100.0
        val olderMillis = 1_700_000_050_000L
        val newerMillis = 1_700_000_150_000L

        assertEquals(
            MergeDecision.ACCEPT_REMOTE_AND_CLEAR_PENDING,
            WatchProgressSyncPolicy.resolveMerge(olderMillis, true, seconds)
        )
        assertEquals(
            MergeDecision.KEEP_LOCAL_AND_SYNC,
            WatchProgressSyncPolicy.resolveMerge(newerMillis, true, seconds)
        )
    }

    @Test
    fun responseSuccessDoesNotRequireBodyId() {
        assertTrue(WatchProgressSyncPolicy.isResponseSuccess(isSuccessful = true, bodyStatus = null))
        assertTrue(WatchProgressSyncPolicy.isResponseSuccess(isSuccessful = true, bodyStatus = 0L))
        assertFalse(WatchProgressSyncPolicy.isResponseSuccess(isSuccessful = true, bodyStatus = 1L))
        assertFalse(WatchProgressSyncPolicy.isResponseSuccess(isSuccessful = false, bodyStatus = 0L))
    }

    @Test
    fun classifyFailureAndPoisonPillSplitWorkAsExpected() {
        assertEquals(SyncErrorKind.AUTH_REQUIRED, WatchProgressSyncPolicy.classifyFailure(401, false))
        assertEquals(SyncErrorKind.AUTH_REQUIRED, WatchProgressSyncPolicy.classifyFailure(403, false))
        assertEquals(SyncErrorKind.CLIENT_PERMANENT, WatchProgressSyncPolicy.classifyFailure(400, false))
        assertEquals(SyncErrorKind.CLIENT_PERMANENT, WatchProgressSyncPolicy.classifyFailure(404, false))
        assertEquals(SyncErrorKind.CLIENT_PERMANENT, WatchProgressSyncPolicy.classifyFailure(422, false))
        assertEquals(SyncErrorKind.CLIENT_PERMANENT, WatchProgressSyncPolicy.classifyFailure(200, true, 5L))
        assertEquals(SyncErrorKind.RETRYABLE, WatchProgressSyncPolicy.classifyFailure(408, false))
        assertEquals(SyncErrorKind.RETRYABLE, WatchProgressSyncPolicy.classifyFailure(429, false))
        assertEquals(SyncErrorKind.RETRYABLE, WatchProgressSyncPolicy.classifyFailure(500, false))
        assertEquals(SyncErrorKind.RETRYABLE, WatchProgressSyncPolicy.classifyFailure(503, false))

        assertTrue(WatchProgressSyncPolicy.shouldSplitBatchOnFailure(2, SyncErrorKind.CLIENT_PERMANENT))
        assertFalse(WatchProgressSyncPolicy.shouldSplitBatchOnFailure(1, SyncErrorKind.CLIENT_PERMANENT))
        assertFalse(WatchProgressSyncPolicy.shouldSplitBatchOnFailure(3, SyncErrorKind.RETRYABLE))
        assertFalse(WatchProgressSyncPolicy.shouldSplitBatchOnFailure(3, SyncErrorKind.AUTH_REQUIRED))
    }

    @Test
    fun chunkBatchesRespectsMaxBatchSize() {
        assertTrue(WatchProgressSyncPolicy.chunkBatches(emptyList<Int>()).isEmpty())
        val items = (1..45).toList()
        val batches = WatchProgressSyncPolicy.chunkBatches(items)
        assertEquals(3, batches.size)
        assertEquals(20, batches[0].size)
        assertEquals(20, batches[1].size)
        assertEquals(5, batches[2].size)
    }

    @Test
    fun backoffScheduleAndWorkManagerRetryLimitMatchSpec() {
        assertEquals(30_000L, WatchProgressSyncPolicy.computeBackoffDelayMs(1))
        assertEquals(120_000L, WatchProgressSyncPolicy.computeBackoffDelayMs(2))
        assertEquals(600_000L, WatchProgressSyncPolicy.computeBackoffDelayMs(3))
        assertEquals(1_800_000L, WatchProgressSyncPolicy.computeBackoffDelayMs(4))
        assertEquals(1_800_000L, WatchProgressSyncPolicy.computeBackoffDelayMs(9))

        assertTrue(WatchProgressSyncPolicy.shouldRetryWorkManager(0))
        assertTrue(WatchProgressSyncPolicy.shouldRetryWorkManager(4))
        assertFalse(WatchProgressSyncPolicy.shouldRetryWorkManager(5))
        assertFalse(WatchProgressSyncPolicy.shouldRetryWorkManager(6))
    }
}
