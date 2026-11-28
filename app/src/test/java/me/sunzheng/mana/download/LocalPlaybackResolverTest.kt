package me.sunzheng.mana.download

import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.LocalPlaybackResolver
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.FileSnapshot
import me.sunzheng.mana.download.storage.StorageIssueReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * MANA-12 T6: LocalPlaybackResolver 双协议(`file://` + `content://`)解析,
 * 手动多源切换旁路, 外部删改失效回调与权限不可达保护逻辑单元测试.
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
        videoFile: UUID? = videoFileId,
        totalBytes: Long = 0L,
        fileLastModified: Long = 0L,
        storageRootUri: String? = null,
        rawLocalPath: String? = file?.absolutePath
    ) = DownloadTaskEntity(
        episodeId = episodeId,
        bangumiId = UUID.randomUUID(),
        videoFileId = videoFile,
        localFilePath = rawLocalPath,
        totalBytes = totalBytes,
        status = status,
        createdAt = 1L,
        updatedAt = 1L,
        storageRootUri = storageRootUri,
        fileLastModified = fileLastModified
    )

    @Test
    fun `isLocalPlaybackScheme accepts file and content and rejects remote schemes`() {
        assertTrue(LocalPlaybackResolver.isLocalPlaybackScheme("file"))
        assertTrue(LocalPlaybackResolver.isLocalPlaybackScheme("content"))
        assertFalse(LocalPlaybackResolver.isLocalPlaybackScheme("http"))
        assertFalse(LocalPlaybackResolver.isLocalPlaybackScheme("https"))
        assertFalse(LocalPlaybackResolver.isLocalPlaybackScheme(""))
        assertFalse(LocalPlaybackResolver.isLocalPlaybackScheme(null))
    }

    @Test
    fun `completed local file is resolved`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver(taskLookup = { task(file) })
        assertEquals(file, resolver.resolveLocalFile(episodeId))
        assertFalse(resolver.isFallback(episodeId))
    }

    @Test
    fun `missing task is not resolved`() {
        val resolver = LocalPlaybackResolver(taskLookup = { null })
        assertNull(resolver.resolveLocalFile(episodeId))
        assertFalse(resolver.isFallback(episodeId))
    }

    @Test
    fun `non completed task is ignored`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver(taskLookup = {
            task(file, status = DownloadStatus.DOWNLOADING.code)
        })
        assertNull(resolver.resolveLocalFile(episodeId))
        assertFalse(resolver.isFallback(episodeId))
    }

    @Test
    fun `missing local file triggers DeletedExternally invalidation and marks fallback`() {
        val missing = File(tempDir, "gone.mp4")
        val invalidated = mutableListOf<Pair<UUID, CompletedFileVerification>>()
        val resolver = LocalPlaybackResolver(
            taskLookup = { task(missing) },
            onInvalidated = { id, verification -> invalidated.add(id to verification) }
        )
        assertNull(resolver.resolveLocalFile(episodeId))
        assertTrue(resolver.isFallback(episodeId))
        assertEquals(1, invalidated.size)
        assertEquals(episodeId, invalidated.single().first)
        assertEquals(CompletedFileVerification.DeletedExternally, invalidated.single().second)
    }

    @Test
    fun `zero byte local file triggers ModifiedExternally invalidation and marks fallback`() {
        val empty = localFile(size = 0)
        val invalidated = mutableListOf<Pair<UUID, CompletedFileVerification>>()
        val resolver = LocalPlaybackResolver(
            taskLookup = { task(empty) },
            onInvalidated = { id, verification -> invalidated.add(id to verification) }
        )
        assertNull(resolver.resolveLocalFile(episodeId))
        assertTrue(resolver.isFallback(episodeId))
        assertEquals(1, invalidated.size)
        assertEquals(CompletedFileVerification.ModifiedExternally, invalidated.single().second)
    }

    @Test
    fun `tampered file size or mtime triggers ModifiedExternally invalidation`() {
        val file = localFile(size = 512)
        val invalidated = mutableListOf<CompletedFileVerification>()
        val sizeMismatchResolver = LocalPlaybackResolver(
            taskLookup = {
                task(
                    file = file,
                    totalBytes = 1024L,
                    fileLastModified = file.lastModified()
                )
            },
            onInvalidated = { _, verification -> invalidated.add(verification) }
        )
        assertNull(sizeMismatchResolver.resolveLocalFile(episodeId))
        assertTrue(sizeMismatchResolver.isFallback(episodeId))
        assertEquals(listOf(CompletedFileVerification.ModifiedExternally), invalidated)

        val mtimeInvalidated = mutableListOf<CompletedFileVerification>()
        val mtimeMismatchResolver = LocalPlaybackResolver(
            taskLookup = {
                task(
                    file = file,
                    totalBytes = 512L,
                    fileLastModified = file.lastModified() - 10_000L
                )
            },
            onInvalidated = { _, verification -> mtimeInvalidated.add(verification) }
        )
        assertNull(mtimeMismatchResolver.resolveLocalFile(episodeId))
        assertTrue(mtimeMismatchResolver.isFallback(episodeId))
        assertEquals(listOf(CompletedFileVerification.ModifiedExternally), mtimeInvalidated)
    }

    @Test
    fun `different selected video source bypasses local file without fallback or invalidation`() {
        val file = localFile()
        var invalidatedCount = 0
        val resolver = LocalPlaybackResolver(
            taskLookup = { task(file) },
            onInvalidated = { _, _ -> invalidatedCount++ }
        )
        assertNull(resolver.resolveLocalFile(episodeId, selectedVideoFileId = UUID.randomUUID()))
        // 切源不是 "本地文件损坏", 不应污染回退黑名单或触发失效回调
        assertFalse(resolver.isFallback(episodeId))
        assertEquals(0, invalidatedCount)
        // 切回已下载片源时仍应命中本地文件
        assertEquals(file, resolver.resolveLocalFile(episodeId, selectedVideoFileId = videoFileId))
    }

    @Test
    fun `file scheme resolves target and task in single lookup`() {
        val file = localFile()
        val expectedTask = task(file)
        var lookupCount = 0
        val resolver = LocalPlaybackResolver(
            taskLookup = {
                lookupCount++
                expectedTask
            }
        )
        val resolved = resolver.resolveLocalTarget(episodeId)
        assertNotNull(resolved)
        assertEquals("file", resolved?.scheme)
        assertEquals(file.toURI().toString(), resolved?.uriString)
        assertEquals(expectedTask, resolved?.task)
        assertEquals(1, lookupCount)
    }

    @Test
    fun `content scheme resolves saf target and resolveLocalFile returns null without fallback`() {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"
        val docUri =
            "content://com.android.externalstorage.documents/tree/primary%3AMana/document/primary%3AMana%2Fep1.mp4"
        val safTask = task(
            file = null,
            totalBytes = 2048L,
            fileLastModified = 10_000L,
            storageRootUri = treeUri,
            rawLocalPath = docUri
        )
        val validSnapshot = FileSnapshot(
            exists = true,
            canRead = true,
            length = 2048L,
            lastModified = 10_000L
        )
        var invalidatedCount = 0
        val resolver = LocalPlaybackResolver(
            taskLookup = { safTask },
            verifier = { CompletedFileVerification.Valid(validSnapshot) },
            onInvalidated = { _, _ -> invalidatedCount++ }
        )

        val resolved = resolver.resolveLocalTarget(episodeId, selectedVideoFileId = videoFileId)
        assertNotNull(resolved)
        assertEquals("content", resolved?.scheme)
        assertEquals(docUri, resolved?.uriString)
        assertEquals(safTask, resolved?.task)
        assertFalse(resolver.isFallback(episodeId))

        // 手动切换到其他在线片源时旁路本地 SAF 文件且不拉黑
        assertNull(resolver.resolveLocalTarget(episodeId, selectedVideoFileId = UUID.randomUUID()))
        assertFalse(resolver.isFallback(episodeId))

        // 兼容方法对 content:// 返回 null, 且严禁误标记 fallback 或触发失效
        assertNull(resolver.resolveLocalFile(episodeId))
        assertFalse(resolver.isFallback(episodeId))
        assertEquals(0, invalidatedCount)
    }

    @Test
    fun `storage unavailable marks fallback without triggering onInvalidated`() {
        val reasons = listOf(
            StorageIssueReason.SAF_PERMISSION_REVOKED,
            StorageIssueReason.RUNTIME_PERMISSION_DENIED,
            StorageIssueReason.MEDIA_UNMOUNTED
        )
        for (reason in reasons) {
            var invalidatedCount = 0
            val safTask = task(
                file = null,
                storageRootUri = "content://com.android.externalstorage.documents/tree/1234-5678%3AMana",
                rawLocalPath = "content://com.android.externalstorage.documents/tree/1234-5678%3AMana/document/ep1.mp4"
            )
            val resolver = LocalPlaybackResolver(
                taskLookup = { safTask },
                verifier = { CompletedFileVerification.StorageUnavailable(reason) },
                onInvalidated = { _, _ -> invalidatedCount++ }
            )
            assertNull(resolver.resolveLocalPlayback(episodeId))
            assertTrue("expected fallback marked for $reason", resolver.isFallback(episodeId))
            assertEquals("must not invalidate COMPLETED task for $reason", 0, invalidatedCount)
        }
    }

    @Test
    fun `null uri from uriResolver marks fallback without triggering onInvalidated`() {
        val file = localFile()
        var invalidatedCount = 0
        val resolver = LocalPlaybackResolver(
            taskLookup = { task(file) },
            uriResolver = { null },
            onInvalidated = { _, _ -> invalidatedCount++ }
        )
        assertNull(resolver.resolveLocalPlayback(episodeId))
        assertTrue(resolver.isFallback(episodeId))
        assertEquals(0, invalidatedCount)
    }

    @Test
    fun `markFallback prevents repeated local attempts until reset`() {
        val file = localFile()
        val resolver = LocalPlaybackResolver(taskLookup = { task(file) })
        resolver.markFallback(episodeId)
        assertNull(resolver.resolveLocalFile(episodeId))
        resolver.resetFallback(episodeId)
        assertEquals(file, resolver.resolveLocalFile(episodeId))
    }
}
