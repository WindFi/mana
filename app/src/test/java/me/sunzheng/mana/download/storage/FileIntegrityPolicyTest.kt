package me.sunzheng.mana.download.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T2: [FileIntegrityPolicy] 纯函数单测, 覆盖已完成文件校验, 静止态 .part 对账与冷启动校准.
 */
class FileIntegrityPolicyTest {

    @Test
    fun `verifyCompleted returns DeletedExternally when file is missing`() {
        val result = FileIntegrityPolicy.verifyCompleted(
            snapshot = FileSnapshot.MISSING,
            expectedTotalBytes = 1024L,
            recordedLastModified = 10_000L
        )
        assertEquals(CompletedFileVerification.DeletedExternally, result)
    }

    @Test
    fun `verifyCompleted returns ModifiedExternally for unreadable or zero length file`() {
        val unreadable = FileSnapshot(exists = true, canRead = false, length = 1024L, lastModified = 10_000L)
        assertEquals(
            CompletedFileVerification.ModifiedExternally,
            FileIntegrityPolicy.verifyCompleted(unreadable, 1024L, 10_000L)
        )

        val emptyFile = FileSnapshot(exists = true, canRead = true, length = 0L, lastModified = 10_000L)
        assertEquals(
            CompletedFileVerification.ModifiedExternally,
            FileIntegrityPolicy.verifyCompleted(emptyFile, 1024L, 10_000L)
        )
    }

    @Test
    fun `verifyCompleted detects truncated or appended file length mismatch`() {
        val truncated = FileSnapshot(exists = true, canRead = true, length = 512L, lastModified = 10_000L)
        assertEquals(
            CompletedFileVerification.ModifiedExternally,
            FileIntegrityPolicy.verifyCompleted(truncated, 1024L, 10_000L)
        )

        val appended = FileSnapshot(exists = true, canRead = true, length = 2048L, lastModified = 10_000L)
        assertEquals(
            CompletedFileVerification.ModifiedExternally,
            FileIntegrityPolicy.verifyCompleted(appended, 1024L, 10_000L)
        )
    }

    @Test
    fun `verifyCompleted enforces 2000ms mtime tolerance and allows v8 legacy zero mtime`() {
        val withinTolerance = FileSnapshot(exists = true, canRead = true, length = 1024L, lastModified = 12_000L)
        val valid = FileIntegrityPolicy.verifyCompleted(withinTolerance, 1024L, 10_000L)
        assertTrue(valid is CompletedFileVerification.Valid)
        assertEquals(withinTolerance, (valid as CompletedFileVerification.Valid).snapshot)

        val exceededTolerance = FileSnapshot(exists = true, canRead = true, length = 1024L, lastModified = 12_001L)
        assertEquals(
            CompletedFileVerification.ModifiedExternally,
            FileIntegrityPolicy.verifyCompleted(exceededTolerance, 1024L, 10_000L)
        )

        val v8Legacy = FileSnapshot(exists = true, canRead = true, length = 1024L, lastModified = 999_999L)
        assertTrue(FileIntegrityPolicy.verifyCompleted(v8Legacy, 1024L, 0L) is CompletedFileVerification.Valid)

        val unknownExpectedLength = FileSnapshot(exists = true, canRead = true, length = 512L, lastModified = 10_000L)
        assertTrue(
            FileIntegrityPolicy.verifyCompleted(unknownExpectedLength, 0L, 10_000L) is CompletedFileVerification.Valid
        )
    }

    @Test
    fun `reconcilePausedOrFailedPart skips reset when storage is unavailable`() {
        for (reason in StorageIssueReason.values()) {
            val action = FileIntegrityPolicy.reconcilePausedOrFailedPart(
                result = PartSnapshotResult.Unavailable(reason),
                recordedDownloadedBytes = 4096L,
                expectedTotalBytes = 8192L,
                recordedLastModified = 10_000L
            )
            assertEquals(PartReconcileAction.SKIP_STORAGE_UNAVAILABLE, action)
        }
    }

    @Test
    fun `reconcilePausedOrFailedPart handles zero recorded progress and intercepts dirty external writes`() {
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(
                snapshot = FileSnapshot.MISSING,
                recordedDownloadedBytes = 0L,
                expectedTotalBytes = 1024L,
                recordedLastModified = 0L
            )
        )

        val validEmptyPart = FileSnapshot(exists = true, canRead = true, length = 0L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(
                snapshot = validEmptyPart,
                recordedDownloadedBytes = 0L,
                expectedTotalBytes = 1024L,
                recordedLastModified = 0L
            )
        )

        val dirtyPartAtZero = FileSnapshot(exists = true, canRead = true, length = 128L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(
                result = PartSnapshotResult.Accessible(dirtyPartAtZero),
                recordedDownloadedBytes = 0L,
                expectedTotalBytes = 1024L,
                recordedLastModified = 0L
            )
        )
    }

    @Test
    fun `reconcilePausedOrFailedPart detects deleted and modified parts when storage is accessible`() {
        assertEquals(
            PartReconcileAction.RESET_DELETED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(
                result = PartSnapshotResult.Accessible(FileSnapshot.MISSING),
                recordedDownloadedBytes = 2048L,
                expectedTotalBytes = 4096L,
                recordedLastModified = 10_000L
            )
        )

        val unreadable = FileSnapshot(exists = true, canRead = false, length = 2048L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(unreadable, 2048L, 4096L, 10_000L)
        )

        val lengthMismatch = FileSnapshot(exists = true, canRead = true, length = 1024L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(lengthMismatch, 2048L, 4096L, 10_000L)
        )

        val exceedsTotal = FileSnapshot(exists = true, canRead = true, length = 5000L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(exceedsTotal, 5000L, 4096L, 10_000L)
        )

        val mtimeDrift = FileSnapshot(exists = true, canRead = true, length = 2048L, lastModified = 12_001L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(mtimeDrift, 2048L, 4096L, 10_000L)
        )

        val exactWithinTolerance = FileSnapshot(exists = true, canRead = true, length = 2048L, lastModified = 12_000L)
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(exactWithinTolerance, 2048L, 4096L, 10_000L)
        )

        val v8LegacyPart = FileSnapshot(exists = true, canRead = true, length = 2048L, lastModified = 888_888L)
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcilePausedOrFailedPart(v8LegacyPart, 2048L, 4096L, 0L)
        )
    }

    @Test
    fun `reconcileColdStartPart protects unavailable storage and calibrates accessible parts`() {
        assertEquals(
            PartReconcileAction.SKIP_STORAGE_UNAVAILABLE,
            FileIntegrityPolicy.reconcileColdStartPart(
                result = PartSnapshotResult.Unavailable(StorageIssueReason.MEDIA_UNMOUNTED),
                expectedTotalBytes = 4096L
            )
        )

        assertEquals(
            PartReconcileAction.RESET_DELETED,
            FileIntegrityPolicy.reconcileColdStartPart(
                result = PartSnapshotResult.Accessible(FileSnapshot.MISSING),
                expectedTotalBytes = 4096L
            )
        )

        val unreadable = FileSnapshot(exists = true, canRead = false, length = 1000L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcileColdStartPart(unreadable, 4096L)
        )

        val oversized = FileSnapshot(exists = true, canRead = true, length = 4097L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.RESET_MODIFIED,
            FileIntegrityPolicy.reconcileColdStartPart(oversized, 4096L)
        )

        val validPart = FileSnapshot(exists = true, canRead = true, length = 4096L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcileColdStartPart(
                result = PartSnapshotResult.Accessible(validPart),
                expectedTotalBytes = 4096L
            )
        )

        val unknownTotalPart = FileSnapshot(exists = true, canRead = true, length = 9999L, lastModified = 10_000L)
        assertEquals(
            PartReconcileAction.KEEP,
            FileIntegrityPolicy.reconcileColdStartPart(unknownTotalPart, 0L)
        )
    }
}
