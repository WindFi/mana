package me.sunzheng.mana.download.storage

import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure JVM tests for [DownloadRecoveryPolicy] covering OQ-2aA, OQ-2bA,
 * deterministic candidate selection, recovery action decisions, and `.mana-meta.json` codec.
 */
class DownloadRecoveryPolicyTest {

    private val episodeId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val bangumiId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val videoId1 = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val videoId2 = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @Test
    fun `parseUuidDirName accepts canonical UUID and rejects hidden or invalid names`() {
        assertEquals(episodeId, DownloadRecoveryPolicy.parseUuidDirName(episodeId.toString()))
        assertEquals(
            episodeId,
            DownloadRecoveryPolicy.parseUuidDirName(episodeId.toString().uppercase())
        )
        assertNull(DownloadRecoveryPolicy.parseUuidDirName(null))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName(""))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName(".$episodeId"))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName(".trash-$episodeId-123"))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName(".mana_probe_123"))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName("not-a-uuid"))
        assertNull(DownloadRecoveryPolicy.parseUuidDirName("1-2-3-4-5"))
    }

    @Test
    fun `parseMediaFileName enforces strict uuid and video extension whitelist`() {
        val supported = listOf("mp4", "mkv", "webm", "m4v", "mov", "ts", "flv", "avi", "MP4", "Mkv")
        supported.forEach { ext ->
            val parsed = DownloadRecoveryPolicy.parseMediaFileName("$videoId1.$ext")
            assertNotNull("expected $ext to be accepted", parsed)
            assertEquals(videoId1, parsed?.videoFileId)
            assertEquals(ext.lowercase(), parsed?.extension)
        }

        val rejected = listOf(
            null,
            "",
            ".mana-meta.json",
            ".$videoId1.mp4",
            "$videoId1.part",
            "$videoId1.mp4.part",
            "$videoId1.srt",
            "$videoId1.ass",
            "$videoId1.jpg",
            "$videoId1.json",
            "$videoId1.txt",
            "episode1.mp4",
            "dir/$videoId1.mp4",
            "$videoId1.extra.mp4",
            "$videoId1."
        )
        rejected.forEach { name ->
            assertNull("expected $name to be rejected", DownloadRecoveryPolicy.parseMediaFileName(name))
        }
    }

    @Test
    fun `selectCompletedCandidate ignores part meta hidden zero byte directories and non video`() {
        val valid = CandidateFileEntry(
            displayName = "$videoId1.mp4",
            location = "/root/$episodeId/$videoId1.mp4",
            size = 1024L,
            lastModified = 1_000L
        )
        val candidates = listOf(
            CandidateFileEntry("$videoId2.part", "/p", 9999L, 9_000L),
            CandidateFileEntry(".mana-meta.json", "/m", 512L, 9_000L),
            CandidateFileEntry(".$videoId2.mp4", "/h", 5000L, 9_000L),
            CandidateFileEntry("$videoId2.mkv", "/z", 0L, 9_000L),
            CandidateFileEntry("$videoId2.mp4", "/d", 5000L, 9_000L, isDirectory = true),
            CandidateFileEntry("$videoId2.mp4", "/u", 5000L, 9_000L, canRead = false),
            CandidateFileEntry("$videoId2.srt", "/s", 5000L, 9_000L),
            valid
        )

        val selected = DownloadRecoveryPolicy.selectCompletedCandidate(
            episodeId = episodeId,
            candidates = candidates,
            storageRootUri = null
        )
        assertNotNull(selected)
        assertEquals(videoId1, selected?.videoFileId)
        assertEquals(1024L, selected?.size)
        assertEquals(valid.location, selected?.location)
    }

    @Test
    fun `selectCompletedCandidate returns null when only orphan part and sidecar exist`() {
        val candidates = listOf(
            CandidateFileEntry("$videoId1.part", "/p", 4096L, 2_000L),
            CandidateFileEntry(".mana-meta.json", "/m", 256L, 2_000L)
        )
        assertNull(DownloadRecoveryPolicy.selectCompletedCandidate(episodeId, candidates))
    }

    @Test
    fun `selectCompletedCandidate prefers known videoFileId then mtime size and name`() {
        val olderKnown = CandidateFileEntry("$videoId1.mp4", "/1", 100L, 1_000L)
        val newerUnknown = CandidateFileEntry("$videoId2.mp4", "/2", 999L, 9_000L)

        val knownWin = DownloadRecoveryPolicy.selectCompletedCandidate(
            episodeId = episodeId,
            candidates = listOf(newerUnknown, olderKnown),
            knownVideoFileIds = setOf(videoId1)
        )
        assertEquals(videoId1, knownWin?.videoFileId)

        val mtimeWin = DownloadRecoveryPolicy.selectCompletedCandidate(
            episodeId = episodeId,
            candidates = listOf(olderKnown, newerUnknown)
        )
        assertEquals(videoId2, mtimeWin?.videoFileId)

        val sameTimeSmaller = CandidateFileEntry("$videoId1.mp4", "/1", 100L, 5_000L)
        val sameTimeLarger = CandidateFileEntry("$videoId2.mp4", "/2", 500L, 5_000L)
        val sizeWin = DownloadRecoveryPolicy.selectCompletedCandidate(
            episodeId = episodeId,
            candidates = listOf(sameTimeSmaller, sameTimeLarger)
        )
        assertEquals(videoId2, sizeWin?.videoFileId)

        val tieA = CandidateFileEntry("$videoId1.mp4", "/a", 500L, 5_000L)
        val tieB = CandidateFileEntry("$videoId2.mkv", "/b", 500L, 5_000L)
        val nameWin = DownloadRecoveryPolicy.selectCompletedCandidate(
            episodeId = episodeId,
            candidates = listOf(tieB, tieA)
        )
        assertEquals("$videoId1.mp4", nameWin?.displayName)
    }

    @Test
    fun `decideRecoveryAction covers all task states and active protection`() {
        assertEquals(
            RecoveryAction.ADOPT_AS_COMPLETED,
            DownloadRecoveryPolicy.decideRecoveryAction(null, isActiveOrRemoving = false)
        )
        assertEquals(
            RecoveryAction.ADOPT_AS_COMPLETED,
            DownloadRecoveryPolicy.decideRecoveryAction(
                DownloadStatus.NOT_STARTED.code,
                isActiveOrRemoving = false
            )
        )
        assertEquals(
            RecoveryAction.RECOVER_FAILED_TO_COMPLETED,
            DownloadRecoveryPolicy.decideRecoveryAction(
                DownloadStatus.FAILED.code,
                isActiveOrRemoving = false
            )
        )
        listOf(
            DownloadStatus.COMPLETED.code,
            DownloadStatus.PENDING.code,
            DownloadStatus.DOWNLOADING.code,
            DownloadStatus.PAUSED.code
        ).forEach { code ->
            assertEquals(
                RecoveryAction.KEEP_EXISTING,
                DownloadRecoveryPolicy.decideRecoveryAction(code, isActiveOrRemoving = false)
            )
        }
        assertEquals(
            RecoveryAction.KEEP_EXISTING,
            DownloadRecoveryPolicy.decideRecoveryAction(null, isActiveOrRemoving = true)
        )
        assertEquals(
            RecoveryAction.KEEP_EXISTING,
            DownloadRecoveryPolicy.decideRecoveryAction(
                DownloadStatus.FAILED.code,
                isActiveOrRemoving = true
            )
        )
    }

    @Test
    fun `episode meta encodes and parses cleanly when valid`() {
        val meta = DownloadEpisodeMeta(
            schemaVersion = 1,
            episodeId = episodeId.toString(),
            bangumiId = bangumiId.toString(),
            videoFileId = videoId1.toString(),
            bangumiName = "JA",
            bangumiNameCn = "CN",
            episodeNo = 12,
            episodeName = "ep ja",
            episodeNameCn = "ep cn",
            coverUrl = "/cover.jpg",
            sourceUrl = "/video.mp4",
            fileName = "$videoId1.mp4",
            fileSize = 2048L,
            completedAt = 1_798_000_000_000L
        )
        val json = DownloadRecoveryPolicy.encodeEpisodeMeta(meta)
        val decoded = DownloadRecoveryPolicy.parseEpisodeMeta(json, episodeId)
        assertEquals(meta, decoded)
    }

    @Test
    fun `parseEpisodeMeta rejects malformed schema mismatched episode and invalid bangumi`() {
        assertNull(DownloadRecoveryPolicy.parseEpisodeMeta(null, episodeId))
        assertNull(DownloadRecoveryPolicy.parseEpisodeMeta("", episodeId))
        assertNull(DownloadRecoveryPolicy.parseEpisodeMeta("{corrupt json", episodeId))
        assertNull(
            DownloadRecoveryPolicy.parseEpisodeMeta(
                """{"schemaVersion":0,"episodeId":"$episodeId","bangumiId":"$bangumiId"}""",
                episodeId
            )
        )
        assertNull(
            DownloadRecoveryPolicy.parseEpisodeMeta(
                """{"schemaVersion":1,"episodeId":"$videoId1","bangumiId":"$bangumiId"}""",
                episodeId
            )
        )
        assertNull(
            DownloadRecoveryPolicy.parseEpisodeMeta(
                """{"schemaVersion":1,"episodeId":"$episodeId","bangumiId":"invalid"}""",
                episodeId
            )
        )
    }

    @Test
    fun `isMetaSizeWithinLimit enforces 1 to 64KB boundary`() {
        assertFalse(DownloadRecoveryPolicy.isMetaSizeWithinLimit(0L))
        assertFalse(DownloadRecoveryPolicy.isMetaSizeWithinLimit(-1L))
        assertTrue(DownloadRecoveryPolicy.isMetaSizeWithinLimit(1L))
        assertTrue(DownloadRecoveryPolicy.isMetaSizeWithinLimit(DownloadRecoveryPolicy.MAX_META_FILE_BYTES))
        assertFalse(DownloadRecoveryPolicy.isMetaSizeWithinLimit(DownloadRecoveryPolicy.MAX_META_FILE_BYTES + 1L))
    }
}
