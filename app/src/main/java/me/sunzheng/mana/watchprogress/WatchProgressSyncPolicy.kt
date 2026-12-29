package me.sunzheng.mana.watchprogress

import kotlin.math.roundToLong

/**
 * Pure Kotlin watch progress sync policy.
 *
 * Intentionally has zero android.* dependencies so all timestamp normalization,
 * LWW conflict resolution, error classification, poison-pill splitting, batching,
 * and backoff rules can be unit-tested directly on plain JVM.
 */
object WatchProgressSyncPolicy {

    const val MAX_BATCH_SIZE = 20
    const val MAX_WORK_MANAGER_RETRIES = 5
    const val EPOCH_SECONDS_THRESHOLD = 100_000_000_000.0
    const val NETWORK_DEBOUNCE_MS = 2_000L
    const val FOREGROUND_THROTTLE_MS = 10_000L

    val BACKOFF_SCHEDULE_MS = longArrayOf(
        30_000L,
        120_000L,
        600_000L,
        1_800_000L
    )

    enum class MergeDecision {
        NO_OP,
        USE_REMOTE_NO_PENDING,
        KEEP_LOCAL_AND_SYNC,
        ACCEPT_REMOTE_AND_CLEAR_PENDING
    }

    enum class SyncErrorKind {
        AUTH_REQUIRED,
        CLIENT_PERMANENT,
        RETRYABLE
    }

    /**
     * Normalizes a raw epoch timestamp to 64-bit milliseconds.
     *
     * Values in the 10-digit Unix seconds range (0 < raw < 1e11) are multiplied by 1000;
     * values >= 1e11 are treated as Unix milliseconds and truncated directly to Long.
     */
    fun normalizeEpochMillis(raw: Double): Long {
        if (!raw.isFinite() || raw <= 0.0) {
            return 0L
        }
        if (raw >= Long.MAX_VALUE.toDouble()) {
            return Long.MAX_VALUE
        }
        return if (raw < EPOCH_SECONDS_THRESHOLD) {
            (raw * 1000.0).roundToLong()
        } else {
            raw.toLong()
        }
    }

    fun normalizeEpochMillis(raw: Float): Long = normalizeEpochMillis(raw.toDouble())

    /**
     * Resolves remote-vs-local watch progress conflicts using exact millisecond LWW.
     *
     * When [localPendingMs] is present and [hasRemote] is false (offline-only episode),
     * returns [MergeDecision.KEEP_LOCAL_AND_SYNC] so the caller projects local progress
     * back into watchprogress and triggers sync.
     */
    fun resolveMerge(
        localPendingMs: Long?,
        hasRemote: Boolean,
        remoteWatchTimeRaw: Double?
    ): MergeDecision {
        if (localPendingMs == null) {
            return if (hasRemote) {
                MergeDecision.USE_REMOTE_NO_PENDING
            } else {
                MergeDecision.NO_OP
            }
        }
        if (!hasRemote) {
            return MergeDecision.KEEP_LOCAL_AND_SYNC
        }
        val normalizedRemoteMs = remoteWatchTimeRaw?.let(::normalizeEpochMillis) ?: 0L
        return if (localPendingMs >= normalizedRemoteMs) {
            MergeDecision.KEEP_LOCAL_AND_SYNC
        } else {
            MergeDecision.ACCEPT_REMOTE_AND_CLEAR_PENDING
        }
    }

    /**
     * Determines whether the pending queue row should win when reading the resume position.
     */
    fun shouldUsePendingForRead(
        localPendingMs: Long?,
        existingWatchTimeRaw: Float?
    ): Boolean {
        if (localPendingMs == null) {
            return false
        }
        if (existingWatchTimeRaw == null) {
            return true
        }
        return localPendingMs >= normalizeEpochMillis(existingWatchTimeRaw)
    }

    /**
     * Batch success criterion per OQ-6(1): never require body.id != null.
     */
    fun isResponseSuccess(
        isSuccessful: Boolean,
        bodyStatus: Long?
    ): Boolean = isSuccessful && (bodyStatus == null || bodyStatus == 0L)

    /**
     * Classifies HTTP or application-level status failures.
     */
    fun classifyFailure(
        httpCode: Int,
        isSuccessful: Boolean,
        bodyStatus: Long? = null
    ): SyncErrorKind {
        if (httpCode == 401 || httpCode == 403) {
            return SyncErrorKind.AUTH_REQUIRED
        }
        if (isSuccessful && bodyStatus != null && bodyStatus != 0L) {
            return SyncErrorKind.CLIENT_PERMANENT
        }
        if (httpCode == 400 || httpCode == 404 || httpCode == 422) {
            return SyncErrorKind.CLIENT_PERMANENT
        }
        return SyncErrorKind.RETRYABLE
    }

    /**
     * Per OQ-6(1), when a multi-item batch hits a client/business error,
     * downgrade to single-item replay to isolate poison-pill records.
     */
    fun shouldSplitBatchOnFailure(
        batchSize: Int,
        errorKind: SyncErrorKind
    ): Boolean = batchSize > 1 && errorKind == SyncErrorKind.CLIENT_PERMANENT

    fun <T> chunkBatches(
        items: List<T>,
        maxBatchSize: Int = MAX_BATCH_SIZE
    ): List<List<T>> {
        require(maxBatchSize > 0) { "maxBatchSize must be positive" }
        if (items.isEmpty()) {
            return emptyList()
        }
        return items.chunked(maxBatchSize)
    }

    /**
     * Computes exponential backoff delay: 30s -> 2m -> 10m -> 30m.
     */
    fun computeBackoffDelayMs(nextRetryCount: Int): Long {
        val index = (nextRetryCount - 1).coerceIn(0, BACKOFF_SCHEDULE_MS.lastIndex)
        return BACKOFF_SCHEDULE_MS[index]
    }

    fun shouldRetryWorkManager(
        runAttemptCount: Int,
        maxAttempts: Int = MAX_WORK_MANAGER_RETRIES
    ): Boolean = runAttemptCount < maxAttempts
}
