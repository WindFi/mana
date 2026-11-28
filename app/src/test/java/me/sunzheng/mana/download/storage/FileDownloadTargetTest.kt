package me.sunzheng.mana.download.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * T3 / B-04: [FileDownloadTarget] 纯 JVM 单测.
 *
 * 验证默认容量探测在纯 JVM 下无异常安全回退 JDK `File.usableSpace`, 并通过注入确定性
 * `availableBytesProvider` 覆盖空间充足/不足, 追加续写, 截断覆盖, 写盘期外部删改 `.part`,
 * 原子转正及拷贝回退遇模拟 ENOSPC 时完好保留原 `.part`.
 */
class FileDownloadTargetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `defaultAvailableBytes safely falls back to JDK usableSpace on pure JVM`() {
        val nestedPart = File(tempFolder.root, "nested/ep1/video.part")
        val target = FileDownloadTarget(
            partFile = nestedPart,
            finalFile = File(tempFolder.root, "nested/ep1/video.mp4")
        )
        val available = target.queryAvailableBytes()
        assertTrue("Expected non-negative usable space on JVM, got $available", available >= 0L)
    }

    @Test
    fun `injected availableBytesProvider controls deterministic space preflight checks`() {
        val mb = 1024L * 1024L
        val partFile = File(tempFolder.root, "ep1.part")
        val finalFile = File(tempFolder.root, "ep1.mp4")

        val sufficientTarget = FileDownloadTarget(
            partFile = partFile,
            finalFile = finalFile,
            availableBytesProvider = { 100L * mb }
        )
        assertEquals(100L * mb, sufficientTarget.queryAvailableBytes())
        DownloadSpacePolicy.checkPreflight(
            availableBytes = sufficientTarget.queryAvailableBytes(),
            knownRemainingBytes = 50L * mb,
            activePeersRemainingBytes = 0L
        )

        val lowSpaceTarget = FileDownloadTarget(
            partFile = partFile,
            finalFile = finalFile,
            availableBytesProvider = { 10L * mb }
        )
        assertEquals(10L * mb, lowSpaceTarget.queryAvailableBytes())
        try {
            DownloadSpacePolicy.checkPreflight(
                availableBytes = lowSpaceTarget.queryAvailableBytes(),
                knownRemainingBytes = 50L * mb,
                activePeersRemainingBytes = 0L
            )
            fail("Expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertEquals(50L * mb + DownloadSpacePolicy.SAFETY_RESERVE_BYTES, e.requiredBytes)
            assertEquals(10L * mb, e.availableBytes)
        }
    }

    @Test
    fun `overwrite truncates and append resumes from verified offset`() {
        val partFile = File(tempFolder.root, "ep2/video.part")
        val finalFile = File(tempFolder.root, "ep2/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)

        // 首次覆盖写入
        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            val first = "hello-".toByteArray()
            session.write(first, 0, first.size)
            session.checkAliveAndIntegrity(first.size.toLong())
        }
        assertEquals(6L, target.currentPartSnapshot().length)

        // 从 offset = 6 追加续写
        target.openPartSession(append = true, expectedOffset = 6L).use { session ->
            val second = "world".toByteArray()
            session.write(second, 0, second.size)
            session.checkAliveAndIntegrity(11L)
        }
        assertArrayEquals("hello-world".toByteArray(), partFile.readBytes())

        // 再次覆盖截断重写
        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            val fresh = "abc".toByteArray()
            session.write(fresh, 0, fresh.size)
            session.checkAliveAndIntegrity(3L)
        }
        assertArrayEquals("abc".toByteArray(), partFile.readBytes())
    }

    @Test
    fun `append rejects missing part or offset mismatch with ExternalFileTamperedException`() {
        val partFile = File(tempFolder.root, "ep3/video.part")
        val finalFile = File(tempFolder.root, "ep3/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)

        try {
            target.openPartSession(append = true, expectedOffset = 10L)
            fail("Expected ExternalFileTamperedException when part is missing")
        } catch (e: ExternalFileTamperedException) {
            assertTrue(e.deleted)
        }

        partFile.parentFile?.mkdirs()
        partFile.writeBytes("12345".toByteArray())
        try {
            target.openPartSession(append = true, expectedOffset = 10L)
            fail("Expected ExternalFileTamperedException when part length differs from offset")
        } catch (e: ExternalFileTamperedException) {
            assertFalse(e.deleted)
        }
    }

    @Test
    fun `mid write external deletion throws ExternalFileTamperedException with deleted true`() {
        val partFile = File(tempFolder.root, "ep4/video.part")
        val finalFile = File(tempFolder.root, "ep4/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)

        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            val chunk = ByteArray(1024) { 0x11 }
            session.write(chunk, 0, chunk.size)
            session.checkAliveAndIntegrity(1024L)

            assertTrue(partFile.delete())
            try {
                session.checkAliveAndIntegrity(1024L)
                fail("Expected ExternalFileTamperedException on external delete")
            } catch (e: ExternalFileTamperedException) {
                assertTrue(e.deleted)
            }
        }
    }

    @Test
    fun `mid write external truncation throws ExternalFileTamperedException with deleted false`() {
        val partFile = File(tempFolder.root, "ep5/video.part")
        val finalFile = File(tempFolder.root, "ep5/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)

        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            val chunk = ByteArray(2048) { 0x22 }
            session.write(chunk, 0, chunk.size)
            session.checkAliveAndIntegrity(2048L)

            // 模拟第三方外部截断 .part 文件
            FileOutputStream(partFile, false).use { external ->
                external.write(ByteArray(100) { 0x33 })
                external.flush()
            }
            try {
                session.checkAliveAndIntegrity(2048L)
                fail("Expected ExternalFileTamperedException on external truncation")
            } catch (e: ExternalFileTamperedException) {
                assertFalse(e.deleted)
            }
        }
    }

    @Test
    fun `finalizeToCompleted atomically renames part file and verifies length`() {
        val partFile = File(tempFolder.root, "ep6/video.part")
        val finalFile = File(tempFolder.root, "ep6/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)
        val payload = "complete-video-bytes".toByteArray()

        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            session.write(payload, 0, payload.size)
            session.flush()
        }

        val result = target.finalizeToCompleted(verifiedTotalBytes = payload.size.toLong())
        assertEquals(finalFile.absolutePath, result.finalLocation)
        assertEquals(payload.size.toLong(), result.size)
        assertTrue(result.lastModified > 0L)
        assertTrue(finalFile.exists())
        assertFalse(partFile.exists())
        assertArrayEquals(payload, finalFile.readBytes())
    }

    @Test
    fun `finalizeToCompleted falls back to copy when rename fails and preserves part on simulated ENOSPC`() {
        val partFile = File(tempFolder.root, "ep7/video.part")
        val finalFile = File(tempFolder.root, "ep7/video.mp4")
        val payload = ByteArray(4096) { (it % 127).toByte() }

        // 1. 模拟 rename 失败且拷贝中途抛出 ENOSPC: 必须删除残缺正式文件并完好保留 .part
        val failingCopyTarget = FileDownloadTarget(
            partFile = partFile,
            finalFile = finalFile,
            tryRename = { _, _ -> false },
            streamCopy = { _, dst ->
                dst.writeBytes(ByteArray(512) { 0x55 })
                throw IOException("ENOSPC: No space left on device")
            }
        )
        failingCopyTarget.openPartSession(append = false, expectedOffset = 0L).use { session ->
            session.write(payload, 0, payload.size)
            session.flush()
        }

        try {
            failingCopyTarget.finalizeToCompleted(verifiedTotalBytes = payload.size.toLong())
            fail("Expected IOException on simulated ENOSPC during copy fallback")
        } catch (e: IOException) {
            assertTrue(InsufficientStorageClassifier.isInsufficientStorage(e))
        }
        assertFalse("Partial final file must be cleaned up on copy failure", finalFile.exists())
        assertTrue("Original .part must be preserved on copy failure", partFile.exists())
        assertArrayEquals(payload, partFile.readBytes())

        // 2. 空间恢复后通过拷贝回退成功转正并清理 .part
        val succeedingCopyTarget = FileDownloadTarget(
            partFile = partFile,
            finalFile = finalFile,
            tryRename = { _, _ -> false }
        )
        val result = succeedingCopyTarget.finalizeToCompleted(verifiedTotalBytes = payload.size.toLong())
        assertEquals(payload.size.toLong(), result.size)
        assertTrue(finalFile.exists())
        assertFalse(partFile.exists())
        assertArrayEquals(payload, finalFile.readBytes())
    }

    @Test
    fun `finalizeToCompleted rejects verifiedTotalBytes mismatch while preserving part`() {
        val partFile = File(tempFolder.root, "ep8/video.part")
        val finalFile = File(tempFolder.root, "ep8/video.mp4")
        val target = FileDownloadTarget(partFile, finalFile)
        val payload = "partial".toByteArray()

        target.openPartSession(append = false, expectedOffset = 0L).use { session ->
            session.write(payload, 0, payload.size)
            session.flush()
        }

        try {
            target.finalizeToCompleted(verifiedTotalBytes = 100L)
            fail("Expected ExternalFileTamperedException on length mismatch")
        } catch (e: ExternalFileTamperedException) {
            assertFalse(e.deleted)
        }
        assertFalse(finalFile.exists())
        assertTrue(partFile.exists())
    }
}
