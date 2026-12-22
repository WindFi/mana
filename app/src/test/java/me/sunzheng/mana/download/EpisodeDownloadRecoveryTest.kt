package me.sunzheng.mana.download

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.Executors
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRecoveryCoordinator
import me.sunzheng.mana.download.engine.LocalPlaybackResolver
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.DownloadEpisodeMeta
import me.sunzheng.mana.download.storage.DownloadRecoveryResult
import me.sunzheng.mana.download.storage.ScannedEpisodeEntry
import me.sunzheng.mana.download.storage.ScannedMediaFile
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.download.storage.StorageScanResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Pure JVM tests for [DownloadRecoveryCoordinator] exercising OQ-1A Bangumi discovery,
 * OQ-1B full recovery, sidecar backfill, `skippedWithoutMetaCount`, FAILED recovery,
 * active/paused task protection, SAF unavailability, idempotency, and playback resolver compatibility.
 */
class EpisodeDownloadRecoveryTest {

    private lateinit var tempDir: File

    private val bangumiId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val ep1 = UUID.fromString("10000000-0000-0000-0000-000000000001")
    private val ep2 = UUID.fromString("10000000-0000-0000-0000-000000000002")
    private val ep3 = UUID.fromString("10000000-0000-0000-0000-000000000003")
    private val vid1 = UUID.fromString("20000000-0000-0000-0000-000000000001")
    private val vid2 = UUID.fromString("20000000-0000-0000-0000-000000000002")
    private val vid3 = UUID.fromString("20000000-0000-0000-0000-000000000003")

    private val tasks = mutableMapOf<UUID, DownloadTaskEntity>()
    private val activeOrRemoving = mutableSetOf<UUID>()
    private val roomMetaFallbacks = mutableMapOf<UUID, DownloadEpisodeMeta>()
    private val writtenSidecars = mutableListOf<Pair<DownloadEpisodeMeta, String?>>()

    private var episodeScanResult: StorageScanResult<Map<UUID, ScannedMediaFile>> =
        StorageScanResult.Ready(emptyMap())
    private var fullScanResult: StorageScanResult<List<ScannedEpisodeEntry>> =
        StorageScanResult.Ready(emptyList())

    private var insertResult: Boolean = true
    private var recoverFailedResult: Boolean = true

    private fun coordinator(
        now: Long = 5_000L,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        onCallback: (String) -> Unit = {}
    ): DownloadRecoveryCoordinator =
        DownloadRecoveryCoordinator(
            ioDispatcher = ioDispatcher,
            mutex = Mutex(),
            isActiveOrRemoving = { it in activeOrRemoving },
            queryTask = {
                onCallback("queryTask")
                tasks[it]
            },
            queryPreferredVideoFileIds = {
                onCallback("queryPreferredVideoFileIds")
                emptySet()
            },
            queryRoomMetaFallback = {
                onCallback("queryRoomMetaFallback")
                roomMetaFallbacks[it]
            },
            insertCompletedTask = { entity ->
                onCallback("insertCompletedTask")
                if (insertResult) {
                    tasks[entity.episodeId] = entity
                }
                insertResult
            },
            recoverFailedTask = { episodeId, existing, media, updatedAt ->
                onCallback("recoverFailedTask")
                if (recoverFailedResult) {
                    tasks[episodeId] = existing.copy(
                        videoFileId = media.videoFileId,
                        localFilePath = media.location,
                        storageRootUri = media.storageRootUri,
                        tempFilePath = null,
                        downloadedBytes = media.size,
                        totalBytes = media.size,
                        fileLastModified = media.lastModified,
                        status = DownloadStatus.COMPLETED.code,
                        errorMessage = null,
                        updatedAt = updatedAt
                    )
                }
                recoverFailedResult
            },
            scanEpisodes = { ids, _ ->
                onCallback("scanEpisodes")
                when (val current = episodeScanResult) {
                    is StorageScanResult.Unavailable -> current
                    is StorageScanResult.Ready ->
                        StorageScanResult.Ready(current.data.filterKeys { it in ids })
                }
            },
            scanAll = {
                onCallback("scanAll")
                fullScanResult
            },
            writeMetaSidecar = { meta, root ->
                onCallback("writeMetaSidecar")
                writtenSidecars.add(meta to root)
                true
            },
            clock = { now }
        )

    private fun bangumi(): BangumiEntity = BangumiEntity(
        id = bangumiId,
        name = "Test JA",
        nameCn = "Test CN",
        cover = "/cover.jpg"
    )

    private fun episode(id: UUID, no: Int): EpisodeEntity = EpisodeEntity(
        id = id,
        bangumiId = bangumiId,
        episodeNo = no,
        name = "Ep $no JA",
        nameCn = "Ep $no CN"
    )

    private fun sidecarMeta(episodeId: UUID, videoId: UUID, fakeFileSize: Long = 1L): DownloadEpisodeMeta =
        DownloadEpisodeMeta(
            schemaVersion = 1,
            episodeId = episodeId.toString(),
            bangumiId = bangumiId.toString(),
            videoFileId = videoId.toString(),
            bangumiName = "Meta JA",
            bangumiNameCn = "Meta CN",
            episodeNo = 1,
            episodeName = "Meta Ep JA",
            episodeNameCn = "Meta Ep CN",
            coverUrl = "/meta-cover.jpg",
            fileName = "$videoId.mp4",
            fileSize = fakeFileSize,
            completedAt = 1_000L
        )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mana-recovery-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `bangumi discovery recovers legacy video without sidecar and backfills meta`() = runBlocking {
        val file = File(tempDir, "$vid1.mp4").apply { writeBytes(ByteArray(2048) { 7 }) }
        val media = ScannedMediaFile(
            episodeId = ep1,
            videoFileId = vid1,
            displayName = file.name,
            location = file.absolutePath,
            size = file.length(),
            lastModified = file.lastModified(),
            storageRootUri = null
        )
        episodeScanResult = StorageScanResult.Ready(mapOf(ep1 to media))

        val recovered = coordinator(now = 9_999L).discoverForBangumi(bangumi(), listOf(episode(ep1, 1)))
        assertEquals(1, recovered)

        val saved = tasks[ep1]
        assertNotNull(saved)
        assertEquals(DownloadStatus.COMPLETED, saved?.downloadStatus)
        assertEquals(bangumiId, saved?.bangumiId)
        assertEquals(vid1, saved?.videoFileId)
        assertEquals(2048L, saved?.totalBytes)
        assertEquals(file.absolutePath, saved?.localFilePath)

        // Sidecar backfilled for future one-tap recovery.
        assertEquals(1, writtenSidecars.size)
        assertEquals(ep1.toString(), writtenSidecars.single().first.episodeId)
        assertEquals(file.name, writtenSidecars.single().first.fileName)

        // Recovered task passes LocalPlaybackResolver immediately.
        val resolver = LocalPlaybackResolver(taskLookup = { tasks[it] })
        assertEquals(file, resolver.resolveLocalFile(ep1))
    }

    @Test
    fun `recoverAll restores sidecar entry using disk snapshot sizes and falls back to room cache`() = runBlocking {
        val media1 = ScannedMediaFile(ep1, vid1, "$vid1.mp4", "/disk/$ep1/$vid1.mp4", 4096L, 2_000L, "content://tree/1")
        val media2 = ScannedMediaFile(ep2, vid2, "$vid2.mkv", "/disk/$ep2/$vid2.mkv", 8192L, 3_000L, "content://tree/1")
        val media3 = ScannedMediaFile(ep3, vid3, "$vid3.mp4", "/disk/$ep3/$vid3.mp4", 1024L, 4_000L, "content://tree/1")

        // ep1 has sidecar with stale fileSize=1L; disk size 4096L must win.
        // ep2 has no sidecar, falls back to roomMetaFallbacks, and triggers backfill.
        // ep3 has neither sidecar nor room cache; counted as skippedWithoutMetaCount.
        roomMetaFallbacks[ep2] = sidecarMeta(ep2, vid2).copy(episodeNo = 2)
        fullScanResult = StorageScanResult.Ready(
            listOf(
                ScannedEpisodeEntry(ep1, media1, sidecarMeta(ep1, vid1, fakeFileSize = 1L)),
                ScannedEpisodeEntry(ep2, media2, meta = null),
                ScannedEpisodeEntry(ep3, media3, meta = null)
            )
        )

        val result = coordinator(now = 10_000L).recoverAll()
        assertEquals(
            DownloadRecoveryResult.Success(
                recoveredCount = 2,
                alreadyPresentCount = 0,
                skippedWithoutMetaCount = 1
            ),
            result
        )
        assertEquals(4096L, tasks[ep1]?.totalBytes)
        assertEquals(2_000L, tasks[ep1]?.fileLastModified)
        assertEquals("content://tree/1", tasks[ep1]?.storageRootUri)
        assertEquals(8192L, tasks[ep2]?.totalBytes)
        assertNull(tasks[ep3])

        // Only ep2 (which lacked sidecar) should be backfilled.
        assertEquals(1, writtenSidecars.size)
        assertEquals(ep2.toString(), writtenSidecars.single().first.episodeId)

        // Second run is idempotent: ep1 and ep2 are counted as alreadyPresentCount.
        writtenSidecars.clear()
        val second = coordinator(now = 11_000L).recoverAll()
        assertEquals(
            DownloadRecoveryResult.Success(
                recoveredCount = 0,
                alreadyPresentCount = 2,
                skippedWithoutMetaCount = 1
            ),
            second
        )
        assertTrue(writtenSidecars.isEmpty())
    }

    @Test
    fun `recoverAll restores FAILED task and leaves active or paused tasks untouched`() = runBlocking {
        tasks[ep1] = DownloadTaskEntity(
            episodeId = ep1,
            bangumiId = bangumiId,
            status = DownloadStatus.FAILED.code,
            errorMessage = "deleted externally"
        )
        tasks[ep2] = DownloadTaskEntity(
            episodeId = ep2,
            bangumiId = bangumiId,
            status = DownloadStatus.PAUSED.code,
            downloadedBytes = 123L,
            totalBytes = 1000L
        )
        tasks[ep3] = DownloadTaskEntity(
            episodeId = ep3,
            bangumiId = bangumiId,
            status = DownloadStatus.DOWNLOADING.code,
            downloadedBytes = 456L,
            totalBytes = 1000L
        )
        activeOrRemoving.add(ep3)

        fullScanResult = StorageScanResult.Ready(
            listOf(
                ScannedEpisodeEntry(ep1, ScannedMediaFile(ep1, vid1, "$vid1.mp4", "/p1", 1000L, 100L, null), null),
                ScannedEpisodeEntry(ep2, ScannedMediaFile(ep2, vid2, "$vid2.mp4", "/p2", 1000L, 100L, null), sidecarMeta(ep2, vid2)),
                ScannedEpisodeEntry(ep3, ScannedMediaFile(ep3, vid3, "$vid3.mp4", "/p3", 1000L, 100L, null), sidecarMeta(ep3, vid3))
            )
        )

        val result = coordinator().recoverAll()
        assertEquals(
            DownloadRecoveryResult.Success(
                recoveredCount = 1,
                alreadyPresentCount = 2,
                skippedWithoutMetaCount = 0
            ),
            result
        )
        assertEquals(DownloadStatus.COMPLETED, tasks[ep1]?.downloadStatus)
        assertNull(tasks[ep1]?.errorMessage)
        assertEquals(DownloadStatus.PAUSED, tasks[ep2]?.downloadStatus)
        assertEquals(123L, tasks[ep2]?.downloadedBytes)
        assertEquals(DownloadStatus.DOWNLOADING, tasks[ep3]?.downloadStatus)
        assertEquals(456L, tasks[ep3]?.downloadedBytes)
    }

    @Test
    fun `storage unavailable skips bangumi discovery quietly and returns unavailable for full scan`() = runBlocking {
        val health = StorageHealth.Invalid(
            isCustomSaf = true,
            displayLabel = "SD",
            rootUri = "content://tree/1",
            reason = StorageIssueReason.SAF_PERMISSION_REVOKED
        )
        episodeScanResult = StorageScanResult.Unavailable(health)
        fullScanResult = StorageScanResult.Unavailable(health)

        val count = coordinator().discoverForBangumi(bangumi(), listOf(episode(ep1, 1)))
        assertEquals(0, count)
        assertTrue(tasks.isEmpty())

        val result = coordinator().recoverAll()
        assertEquals(DownloadRecoveryResult.StorageUnavailable(health), result)
    }

    @Test
    fun `recoverAll and discoverForBangumi dispatch all DAO and scan calls on ioDispatcher`() = runBlocking {
        val ioThreadName = "mana-recovery-io-test"
        var ioThread: Thread? = null
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, ioThreadName).also { ioThread = it }
        }
        val testIoDispatcher = executor.asCoroutineDispatcher()
        try {
            val observedThreads = mutableMapOf<String, Thread>()
            val callerThread = Thread.currentThread()
            roomMetaFallbacks[ep1] = sidecarMeta(ep1, vid1)
            tasks[ep2] = DownloadTaskEntity(
                episodeId = ep2,
                bangumiId = bangumiId,
                status = DownloadStatus.FAILED.code
            )
            fullScanResult = StorageScanResult.Ready(
                listOf(
                    ScannedEpisodeEntry(ep1, ScannedMediaFile(ep1, vid1, "$vid1.mp4", "/p1", 100L, 1L, null), null),
                    ScannedEpisodeEntry(ep2, ScannedMediaFile(ep2, vid2, "$vid2.mp4", "/p2", 100L, 1L, null), null)
                )
            )
            episodeScanResult = StorageScanResult.Ready(
                mapOf(ep3 to ScannedMediaFile(ep3, vid3, "$vid3.mp4", "/p3", 100L, 1L, null))
            )

            val coord = coordinator(ioDispatcher = testIoDispatcher) { name ->
                observedThreads[name] = Thread.currentThread()
            }

            coord.recoverAll()
            val expectedThread = ioThread
            assertNotNull(expectedThread)
            assertEquals(expectedThread, observedThreads["scanAll"])
            assertEquals(expectedThread, observedThreads["queryRoomMetaFallback"])
            assertEquals(expectedThread, observedThreads["queryTask"])
            assertEquals(expectedThread, observedThreads["insertCompletedTask"])
            assertEquals(expectedThread, observedThreads["recoverFailedTask"])
            assertEquals(expectedThread, observedThreads["writeMetaSidecar"])
            assertTrue(observedThreads.values.none { it === callerThread })

            observedThreads.clear()
            coord.discoverForBangumi(bangumi(), listOf(episode(ep3, 3)))
            assertEquals(expectedThread, observedThreads["queryTask"])
            assertEquals(expectedThread, observedThreads["queryPreferredVideoFileIds"])
            assertEquals(expectedThread, observedThreads["scanEpisodes"])
            assertEquals(expectedThread, observedThreads["insertCompletedTask"])
            assertEquals(expectedThread, observedThreads["writeMetaSidecar"])
            assertTrue(observedThreads.values.none { it === callerThread })
        } finally {
            testIoDispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `recoverAll counts db write failures instead of misreporting empty or already present`() = runBlocking {
        insertResult = false
        recoverFailedResult = false
        tasks[ep2] = DownloadTaskEntity(
            episodeId = ep2,
            bangumiId = bangumiId,
            status = DownloadStatus.FAILED.code,
            errorMessage = "failed before"
        )
        fullScanResult = StorageScanResult.Ready(
            listOf(
                ScannedEpisodeEntry(ep1, ScannedMediaFile(ep1, vid1, "$vid1.mp4", "/p1", 1000L, 100L, null), sidecarMeta(ep1, vid1)),
                ScannedEpisodeEntry(ep2, ScannedMediaFile(ep2, vid2, "$vid2.mp4", "/p2", 1000L, 100L, null), null)
            )
        )

        val result = coordinator().recoverAll()
        assertEquals(
            DownloadRecoveryResult.Success(
                recoveredCount = 0,
                alreadyPresentCount = 0,
                skippedWithoutMetaCount = 0,
                failedCount = 2
            ),
            result
        )
        assertNull(tasks[ep1])
        assertEquals(DownloadStatus.FAILED, tasks[ep2]?.downloadStatus)
        assertTrue(writtenSidecars.isEmpty())
    }
}
