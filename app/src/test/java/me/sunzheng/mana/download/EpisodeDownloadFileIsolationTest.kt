package me.sunzheng.mana.download

import me.sunzheng.mana.download.engine.EpisodeDownloadManager
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * 覆盖 TC-CON-010 删盘与立即重下隔离机制:
 * 1. 旧目录原子重命名到 `.trash-*` 后, 新任务立即写入同一 `episodeId` 路径不受旧删盘影响;
 * 2. 冷启动孤儿 `.trash-*` 清理不影响正常剧集下载目录.
 */
class EpisodeDownloadFileIsolationTest {

    private lateinit var rootDir: File

    @Before
    fun setUp() {
        rootDir = Files.createTempDirectory("mana-dl-isolation").toFile()
    }

    @After
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun `isolating deleted episode directory protects immediate redownload at same path`() {
        val episodeId = UUID.randomUUID()
        val videoFileId = UUID.randomUUID()
        val episodeDir = File(rootDir, episodeId.toString()).apply { mkdirs() }
        val oldPart = File(episodeDir, "$videoFileId.part").apply {
            writeBytes("old-partial-data".toByteArray())
        }

        val targets = EpisodeDownloadManager.isolateFilesForDeletion(
            downloadRoot = rootDir,
            episodeId = episodeId,
            tempFilePath = oldPart.absolutePath,
            localFilePath = null
        )

        assertTrue(targets.isNotEmpty())
        assertFalse(episodeDir.exists())

        // 模拟用户在删除 DB 记录释放锁后立即重新下载同一集, 写入相同路径
        val newDir = File(rootDir, episodeId.toString()).apply { mkdirs() }
        val newPart = File(newDir, "$videoFileId.part").apply {
            writeBytes("fresh-redownload-data".toByteArray())
        }

        // 模拟锁外异步删盘清理被隔离的旧文件
        targets.forEach { it.deleteRecursively() }

        assertTrue(newPart.exists())
        assertArrayEquals("fresh-redownload-data".toByteArray(), newPart.readBytes())
        assertTrue(targets.none { it.exists() })
    }

    @Test
    fun `cleanupOrphanedTrash removes trash entries without touching active episode directories`() {
        val activeEpisodeId = UUID.randomUUID()
        val activeDir = File(rootDir, activeEpisodeId.toString()).apply { mkdirs() }
        val activeFile = File(activeDir, "video.mp4").apply {
            writeBytes("keep-me".toByteArray())
        }
        val orphanTrash = File(rootDir, ".trash-${UUID.randomUUID()}").apply { mkdirs() }
        File(orphanTrash, "stale.part").writeBytes("remove-me".toByteArray())

        EpisodeDownloadManager.cleanupOrphanedTrash(rootDir)

        assertFalse(orphanTrash.exists())
        assertTrue(activeFile.exists())
        assertArrayEquals("keep-me".toByteArray(), activeFile.readBytes())
    }
}
