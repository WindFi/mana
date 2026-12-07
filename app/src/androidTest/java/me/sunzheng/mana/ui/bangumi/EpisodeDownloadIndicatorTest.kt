package me.sunzheng.mana.ui.bangumi

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T4 仪器测试：选集下载按钮的状态语义（对位旧 `EpisodeDownloadButton` 的五态）。
 *
 * 覆盖：未开始 / 等待 / 下载中 / 暂停 / 完成 / 失败 —— 图标（内容描述）与进度环
 * （确定性百分比或不定进度）都必须与基线一致，点按回调只触发一次状态切换语义。
 *
 * 运行方式（AGP 8.13 的 `connectedDebugAndroidTest` 不认 `--tests`）：
 * `./gradlew :app:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=me.sunzheng.mana.ui.bangumi.EpisodeDownloadIndicatorTest`
 */
@RunWith(AndroidJUnit4::class)
class EpisodeDownloadIndicatorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context
        get() = composeRule.activity

    private fun show(
        status: DownloadStatus,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 0L,
        onClick: () -> Unit = {},
    ) {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                EpisodeDownloadIndicator(
                    status = status,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes,
                    onClick = onClick,
                )
            }
        }
    }

    private fun assertIcon(@androidx.annotation.StringRes descriptionRes: Int) {
        composeRule.onNodeWithContentDescription(context.getString(descriptionRes)).assertExists()
    }

    // ---------------------------------------------------------------- 未开始

    @Test
    fun notStartedShowsDownloadIconWithoutRing() {
        show(DownloadStatus.NOT_STARTED)

        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.INDICATOR).assertExists()
        assertIcon(R.string.download_action_download)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 等待

    @Test
    fun pendingShowsIndeterminateRingAndPauseIcon() {
        show(DownloadStatus.PENDING)

        assertIcon(R.string.download_action_pause)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS)
            .assertExists()
            .assertRangeInfoEquals(ProgressBarRangeInfo.Indeterminate)
    }

    // ---------------------------------------------------------------- 下载中

    @Test
    fun downloadingShowsDeterminateRing() {
        show(DownloadStatus.DOWNLOADING, downloadedBytes = 30L, totalBytes = 100L)

        assertIcon(R.string.download_action_pause)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS)
            .assertExists()
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.3f, 0f..1f))
    }

    @Test
    fun downloadingWithUnknownTotalFallsBackToIndeterminateRing() {
        show(DownloadStatus.DOWNLOADING, downloadedBytes = 30L, totalBytes = 0L)

        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS)
            .assertExists()
            .assertRangeInfoEquals(ProgressBarRangeInfo.Indeterminate)
    }

    // ---------------------------------------------------------------- 暂停

    @Test
    fun pausedKeepsProgressAndShowsResumeIcon() {
        show(DownloadStatus.PAUSED, downloadedBytes = 30L, totalBytes = 100L)

        assertIcon(R.string.download_action_resume)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS)
            .assertExists()
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.3f, 0f..1f))
    }

    // ---------------------------------------------------------------- 完成 / 失败

    @Test
    fun completedShowsPlayIconWithoutRing() {
        show(DownloadStatus.COMPLETED, downloadedBytes = 100L, totalBytes = 100L)

        assertIcon(R.string.download_action_play)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS).assertDoesNotExist()
    }

    @Test
    fun failedShowsRetryIconWithoutRing() {
        show(DownloadStatus.FAILED)

        assertIcon(R.string.download_action_retry)
        composeRule.onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 点击

    @Test
    fun clickIsForwardedOnce() {
        var clicks = 0
        show(DownloadStatus.NOT_STARTED, onClick = { clicks++ })

        composeRule.onNodeWithContentDescription(
            context.getString(R.string.download_action_download)
        ).performClick()

        composeRule.waitForIdle()
        assertEquals(1, clicks)
    }
}
