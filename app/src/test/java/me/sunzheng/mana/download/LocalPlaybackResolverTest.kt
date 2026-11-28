package me.sunzheng.mana.download

import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.LocalPlaybackResolver
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * AC-T7 的纯逻辑部分: 本地已完成文件命中, 缺失/0 字节回退, `markFallback` 防死循环.
 */
class LocalPlaybackResolverTest {

    private lateinit var tempDir: File
    private lateinit var episodeId: UUID
    private lateinit var videoFileId: UUID

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mana-local-playback").toFile()
        episodeId = UUID.randomUUID()
        videoFileId = UUID.randomUUID()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun localFile(name: String = "ep1.mp4", size: Int = 1024): File =
        File(tempDir, name).apply { writeBytes(ByteArray(size) { 1 }) }

    private fun task(
        file: File?,
        status: Int = DownloadStatus.COMPLETED.code,
        videoFile: UUID? = videoFileId
    ) = DownloadTaskEntity(
        episodeId = episodeId,
        bangumiId = UUID.randomUUID(),
        videoFileId = videoFile,
        localFilePath = file?.absolutePath,
        status = status,
        createdAt = 1L,
        updatedAt = 1L
    )

    @Test
    fun `completed local file is resolved`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver { task(file) }
        assertEquals(file, resolver.resolveLocalFile(episodeId))
        assertFalse(resolver.isFallback(episodeId))
    }

    @Test
    fun `missing task is not resolved`() {
        val resolver = LocalPlaybackResolver { null }
        assertNull(resolver.resolveLocalFile(episodeId))
    }

    @Test
    fun `non completed task is ignored`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver {
            task(file, status = DownloadStatus.DOWNLOADING.code)
        }
        assertNull(resolver.resolveLocalFile(episodeId))
    }

    @Test
    fun `missing local file falls back and marks episode`() {
        val missing = File(tempDir, "gone.mp4")
        val resolver = LocalPlaybackResolver { task(missing) }
        assertNull(resolver.resolveLocalFile(episodeId))
        assertTrue(resolver.isFallback(episodeId))
    }

    @Test
    fun `zero byte local file falls back`() {
        val empty = localFile(size = 0)
        val resolver = LocalPlaybackResolver { task(empty) }
        assertNull(resolver.resolveLocalFile(episodeId))
        assertTrue(resolver.isFallback(episodeId))
    }

    @Test
    fun `different selected video source bypasses local file`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver { task(file) }
        assertNull(resolver.resolveLocalFile(episodeId, selectedVideoFileId = UUID.randomUUID()))
        // 切源不是"本地文件损坏", 不应污染回退黑名单
        assertFalse(resolver.isFallback(episodeId))
        // 切回已下载片源时仍应命中本地文件
        assertEquals(file, resolver.resolveLocalFile(episodeId, selectedVideoFileId = videoFileId))
    }

    @Test
    fun `resolveLocalPlayback returns file and task in single lookup`() {
        val file = localFile()
        val expectedTask = task(file)
        var lookupCount = 0
        val resolver = LocalPlaybackResolver {
            lookupCount++
            expectedTask
        }
        val resolved = resolver.resolveLocalPlayback(episodeId)
        assertEquals(file, resolved?.file)
        assertEquals(expectedTask, resolved?.task)
        assertEquals(1, lookupCount)
    }

    @Test
    fun `markFallback prevents repeated local attempts until reset`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver { task(file) }
        resolver.markFallback(episodeId)
        assertNull(resolver.resolveLocalFile(episodeId))
        resolver.resetFallback(episodeId)
        assertEquals(file, resolver.resolveLocalFile(episodeId))
    }
}
