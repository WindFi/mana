package me.sunzheng.mana.download.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * T2: [DownloadSpacePolicy] 与 [InsufficientStorageClassifier] 纯函数单测.
 */
class DownloadSpacePolicyTest {

    private val mb = 1024L * 1024L

    /** 纯 JVM 下用于验证反射识别 POSIX ENOSPC(28) 的测试桩异常. */
    private class ErrnoException(val errno: Int, message: String = "errno=$errno") : Exception(message)

    @Test
    fun `computeRequiredPreflightBytes includes remaining peers reserve and migration bytes`() {
        assertEquals(
            200L * mb + 100L * mb + DownloadSpacePolicy.SAFETY_RESERVE_BYTES,
            DownloadSpacePolicy.computeRequiredPreflightBytes(
                knownRemainingBytes = 200L * mb,
                activePeersRemainingBytes = 100L * mb
            )
        )

        assertEquals(
            300L * mb + 200L * mb + 50L * mb + DownloadSpacePolicy.SAFETY_RESERVE_BYTES,
            DownloadSpacePolicy.computeRequiredPreflightBytes(
                knownRemainingBytes = 200L * mb,
                activePeersRemainingBytes = 50L * mb,
                migrationBytes = 300L * mb
            )
        )

        assertEquals(
            300L * mb + 20L * mb + DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES,
            DownloadSpacePolicy.computeRequiredPreflightBytes(
                knownRemainingBytes = 0L,
                activePeersRemainingBytes = 20L * mb,
                migrationBytes = 300L * mb
            )
        )

        assertEquals(
            DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES,
            DownloadSpacePolicy.computeRequiredPreflightBytes(
                knownRemainingBytes = -10L,
                activePeersRemainingBytes = -5L,
                migrationBytes = -1L
            )
        )
    }

    @Test
    fun `checkPreflight allows unknown available bytes and exact boundary`() {
        DownloadSpacePolicy.checkPreflight(
            availableBytes = DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES,
            knownRemainingBytes = 500L * mb,
            activePeersRemainingBytes = 200L * mb,
            migrationBytes = 300L * mb
        )

        val exactRequired = DownloadSpacePolicy.computeRequiredPreflightBytes(
            knownRemainingBytes = 200L * mb,
            activePeersRemainingBytes = 0L,
            migrationBytes = 300L * mb
        )
        DownloadSpacePolicy.checkPreflight(
            availableBytes = exactRequired,
            knownRemainingBytes = 200L * mb,
            activePeersRemainingBytes = 0L,
            migrationBytes = 300L * mb
        )
    }

    @Test
    fun `checkPreflight throws InsufficientStorageException when cross root migration exceeds free space`() {
        val available = 350L * mb
        val expectedRequired = 300L * mb + 200L * mb + DownloadSpacePolicy.SAFETY_RESERVE_BYTES
        try {
            DownloadSpacePolicy.checkPreflight(
                availableBytes = available,
                knownRemainingBytes = 200L * mb,
                activePeersRemainingBytes = 0L,
                migrationBytes = 300L * mb
            )
            fail("Expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertEquals(expectedRequired, e.requiredBytes)
            assertEquals(available, e.availableBytes)
        }
    }

    @Test
    fun `checkPreflight enforces 48MB plus migrationBytes when total length is unknown`() {
        val required = 100L * mb + DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES
        DownloadSpacePolicy.checkPreflight(
            availableBytes = required,
            knownRemainingBytes = 0L,
            activePeersRemainingBytes = 0L,
            migrationBytes = 100L * mb
        )
        try {
            DownloadSpacePolicy.checkPreflight(
                availableBytes = required - 1L,
                knownRemainingBytes = 0L,
                activePeersRemainingBytes = 0L,
                migrationBytes = 100L * mb
            )
            fail("Expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertEquals(required, e.requiredBytes)
            assertEquals(required - 1L, e.availableBytes)
        }
    }

    @Test
    fun `checkMidStream enforces 32MB safety reserve and allows unknown space`() {
        DownloadSpacePolicy.checkMidStream(DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES)
        DownloadSpacePolicy.checkMidStream(DownloadSpacePolicy.SAFETY_RESERVE_BYTES)

        try {
            DownloadSpacePolicy.checkMidStream(DownloadSpacePolicy.SAFETY_RESERVE_BYTES - 1L)
            fail("Expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertEquals(DownloadSpacePolicy.SAFETY_RESERVE_BYTES, e.requiredBytes)
            assertEquals(DownloadSpacePolicy.SAFETY_RESERVE_BYTES - 1L, e.availableBytes)
        }

        try {
            DownloadSpacePolicy.checkMidStream(0L)
            fail("Expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertEquals(DownloadSpacePolicy.SAFETY_RESERVE_BYTES, e.requiredBytes)
            assertEquals(0L, e.availableBytes)
        }
    }

    @Test
    fun `classifier detects InsufficientStorageException ErrnoException keywords and low space IOException`() {
        val direct = InsufficientStorageException(64L * mb, 10L * mb)
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(direct))
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(RuntimeException("wrap", direct)))

        val enospc = ErrnoException(InsufficientStorageClassifier.POSIX_ENOSPC, "write failed")
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(enospc))
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(IOException("write error", enospc)))

        val eacces = ErrnoException(13, "permission denied")
        assertFalse(InsufficientStorageClassifier.isInsufficientStorage(eacces))

        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(IOException("write failed: ENOSPC")))
        assertTrue(
            InsufficientStorageClassifier.isInsufficientStorage(
                IOException("No Space Left On Device")
            )
        )
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(RuntimeException("Disk is full")))
        assertTrue(InsufficientStorageClassifier.isInsufficientStorage(IOException("Not enough space")))

        val genericIo = IOException("write failed")
        assertTrue(
            InsufficientStorageClassifier.isInsufficientStorage(
                genericIo,
                latestAvailableBytes = 0L
            )
        )
        assertTrue(
            InsufficientStorageClassifier.isInsufficientStorage(
                genericIo,
                latestAvailableBytes = DownloadSpacePolicy.SAFETY_RESERVE_BYTES - 1L
            )
        )
        assertFalse(
            InsufficientStorageClassifier.isInsufficientStorage(
                genericIo,
                latestAvailableBytes = DownloadSpacePolicy.SAFETY_RESERVE_BYTES
            )
        )
        assertFalse(
            InsufficientStorageClassifier.isInsufficientStorage(
                genericIo,
                latestAvailableBytes = DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
            )
        )
        assertFalse(
            InsufficientStorageClassifier.isInsufficientStorage(
                IllegalStateException("unrelated"),
                latestAvailableBytes = 0L
            )
        )
    }

    @Test
    fun `classifier stops at cause depth limit without infinite loop`() {
        var deep: Throwable = InsufficientStorageException(64L * mb, 0L)
        repeat(12) { idx ->
            deep = RuntimeException("layer-$idx", deep)
        }
        assertFalse(InsufficientStorageClassifier.isInsufficientStorage(deep))
    }
}
