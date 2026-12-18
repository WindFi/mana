package me.sunzheng.mana.ui.download

import androidx.compose.ui.unit.dp
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.ui.navigation.ManaRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure JVM unit tests for [DownloadTaskItem] cover/play specs and helpers.
 */
class DownloadTaskItemSpecTest {

    @Test
    fun coverSpecMatchesEpisodeList4By3Dimensions() {
        assertEquals(128.dp, DownloadTaskCoverSpec.WIDTH)
        assertEquals(96.dp, DownloadTaskCoverSpec.HEIGHT)
        assertEquals(
            4f / 3f,
            DownloadTaskCoverSpec.WIDTH.value / DownloadTaskCoverSpec.HEIGHT.value,
            0.0001f,
        )
    }

    @Test
    fun playButtonSpecMatches40dpTouchTarget() {
        assertEquals(40.dp, DownloadTaskCoverSpec.PLAY_BUTTON_SIZE)
        assertEquals(24.dp, DownloadTaskCoverSpec.PLAY_ICON_SIZE)
    }

    @Test
    fun onlyCompletedStatusUsesStandalonePlayAction() {
        DownloadStatus.entries.forEach { status ->
            if (status == DownloadStatus.COMPLETED) {
                assertTrue(isCompletedPlayAction(status))
            } else {
                assertFalse(isCompletedPlayAction(status))
            }
        }
    }

    @Test
    fun testTagsExposeCoverPlayAndItemTag() {
        val episodeId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        assertEquals("mana-download-task-cover", DownloadTaskItemTestTags.COVER)
        assertEquals("mana-download-task-play", DownloadTaskItemTestTags.PLAY)
        assertEquals(
            "mana-download-task-11111111-2222-3333-4444-555555555555",
            DownloadTaskItemTestTags.item(episodeId),
        )
    }

    @Test
    fun percentOfHandlesBoundariesAndZeroTotal() {
        assertEquals(0, percentOf(0L, 0L))
        assertEquals(0, percentOf(50L, -10L))
        assertEquals(0, percentOf(-5L, 100L))
        assertEquals(45, percentOf(45L, 100L))
        assertEquals(100, percentOf(150L, 100L))
    }

    @Test
    fun resolveDownloadCoverUrlNormalizesRelativeAndBlankInputs() {
        assertNull(resolveDownloadCoverUrl(null, "https://example.com"))
        assertNull(resolveDownloadCoverUrl("  ", "https://example.com"))
        assertNull(resolveDownloadCoverUrl("images/cover.jpg", ""))
        assertEquals(
            "https://cdn.example.com/a.jpg",
            resolveDownloadCoverUrl("https://cdn.example.com/a.jpg", ""),
        )
        assertEquals(
            "https://example.com/images/cover.jpg",
            resolveDownloadCoverUrl("/images/cover.jpg", "https://example.com/"),
        )
    }

    @Test
    fun detailRouteFormatsBangumiUuid() {
        val bangumiId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        assertEquals(
            "detail/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            ManaRoutes.detailRoute(bangumiId.toString()),
        )
    }
}
