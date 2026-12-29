package me.sunzheng.mana.ui.download

import android.os.Build
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.download.ui.DownloadManagerActivity
import me.sunzheng.mana.download.ui.DownloadManagerUiState
import me.sunzheng.mana.ui.bangumi.EpisodeDownloadIndicatorTestTags
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor
import me.sunzheng.mana.ui.theme.ManaLightColorScheme
import me.sunzheng.mana.ui.theme.ManaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.math.abs

/**
 * T6 仪器测试：下载管理页的列表 / 状态条 / 顶栏菜单 / 对话框契约。
 *
 * 覆盖：
 * 1. 任务行的五态文案、`Formatter` 大小格式与集数字样（对位旧 `item_download_task.xml`）；
 * 2. 完成态播放、其余状态暂停/继续、删除三类点击语义；
 * 3. 存储状态条的「默认 / 自定义 / 异常 / 低空间」文案与动作按钮；
 * 4. 顶栏「更多操作」四项菜单（并发数 / 路径 / 全部开始 / 全部暂停）与并发对话框 1–5。
 *
 * 运行方式（AGP 8.13 的 `connectedDebugAndroidTest` 不认 `--tests`）：
 * `./gradlew :app:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=me.sunzheng.mana.ui.download.DownloadManagerScreenTest`
 */
@RunWith(AndroidJUnit4::class)
class DownloadManagerScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context
        get() = composeRule.activity

    // ---------------------------------------------------------------- 测试数据

    private fun row(
        episodeId: UUID = UUID.randomUUID(),
        status: DownloadStatus = DownloadStatus.DOWNLOADING,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 100L,
        episodeNumber: Int = 3,
        episodeTitle: String = "Pilot",
        bangumiName: String = "Bangumi",
        errorMessage: String? = null,
    ): DownloadTaskRow = DownloadTaskRow(
        episodeId = episodeId,
        bangumiId = UUID.randomUUID(),
        bangumiName = bangumiName,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        coverUrl = null,
        status = status,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
        errorMessage = errorMessage,
    )

    private fun state(
        rows: List<DownloadTaskRow> = emptyList(),
        storageHealth: StorageHealth? = null,
        maxConcurrency: Int = 2,
        isRecovering: Boolean = false,
    ): DownloadManagerUiState = DownloadManagerUiState(
        rows = rows,
        maxConcurrency = maxConcurrency,
        storageHealth = storageHealth,
        hasLoaded = true,
        isRecovering = isRecovering,
    )

    private fun show(
        state: DownloadManagerUiState,
        onBack: () -> Unit = {},
        onToggle: (DownloadTaskRow) -> Unit = {},
        onDelete: (DownloadTaskRow) -> Unit = {},
        onPlay: (DownloadTaskRow) -> Unit = {},
        onOpenDetail: (DownloadTaskRow) -> Unit = {},
        onStorageAction: (StorageHealth) -> Unit = {},
        onConcurrencyClick: () -> Unit = {},
        onPathClick: () -> Unit = {},
        onStartAll: () -> Unit = {},
        onPauseAll: () -> Unit = {},
        onRecoverClick: () -> Unit = {},
    ) {
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                DownloadManagerContent(
                    state = state,
                    onBack = onBack,
                    onToggle = onToggle,
                    onDelete = onDelete,
                    onPlay = onPlay,
                    onOpenDetail = onOpenDetail,
                    onStorageAction = onStorageAction,
                    onConcurrencyClick = onConcurrencyClick,
                    onPathClick = onPathClick,
                    onStartAll = onStartAll,
                    onPauseAll = onPauseAll,
                    onRecoverClick = onRecoverClick,
                )
            }
        }
    }

    // ---------------------------------------------------------------- 空态 / 行内容

    @Test
    fun emptyStateShowsBaselineEmptyText() {
        show(state())

        composeRule.onNodeWithTag(DownloadManagerTestTags.EMPTY)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.download_empty))
    }

    @Test
    fun completedTaskShowsStatusSizeAndEpisodeLabel() {
        val task = row(
            status = DownloadStatus.COMPLETED,
            downloadedBytes = 512L,
            totalBytes = 1_024L,
        )
        show(state(rows = listOf(task)))

        composeRule.onNodeWithTag(DownloadTaskItemTestTags.item(task.episodeId)).assertExists()
        composeRule
            .onNodeWithTag(DownloadManagerTestTags.TASK_LIST)
            .assertIsDisplayed()

        val downloaded = Formatter.formatShortFileSize(context, 512L)
        val total = Formatter.formatShortFileSize(context, 1_024L)
        composeRule.onNodeWithTag(DownloadTaskItemTestTags.STATUS, useUnmergedTree = true)
            .assertTextEquals(context.getString(R.string.download_status_completed))
        composeRule.onNodeWithTag(DownloadTaskItemTestTags.SIZE, useUnmergedTree = true)
            .assertTextEquals(
                context.getString(R.string.download_size_format, downloaded, total)
            )
        composeRule.onNodeWithTag(DownloadTaskItemTestTags.EPISODE, useUnmergedTree = true)
            .assertTextEquals(
                context.getString(R.string.episode_template, 3) + " Pilot"
            )
    }

    @Test
    fun downloadingTaskShowsPercentAndDeterminateProgress() {
        val task = row(
            status = DownloadStatus.DOWNLOADING,
            downloadedBytes = 30L,
            totalBytes = 100L,
        )
        show(state(rows = listOf(task)))

        composeRule.onNodeWithTag(DownloadTaskItemTestTags.STATUS, useUnmergedTree = true)
            .assertTextEquals(context.getString(R.string.download_status_downloading, 30))
        composeRule
            .onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS, useUnmergedTree = true)
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.3f, 0f..1f))
    }

    @Test
    fun failedTaskShowsBaselineReason() {
        val task = row(
            status = DownloadStatus.FAILED,
            errorMessage = "HTTP 404",
        )
        show(state(rows = listOf(task)))

        composeRule.onNodeWithTag(DownloadTaskItemTestTags.STATUS, useUnmergedTree = true)
            .assertTextEquals(
                context.getString(R.string.download_status_failed_reason, "HTTP 404")
            )
    }

    // ---------------------------------------------------------------- 点击语义

    @Test
    fun pausedTaskInvokesToggleFromDownloadButton() {
        var toggled: DownloadTaskRow? = null
        val task = row(status = DownloadStatus.PAUSED, downloadedBytes = 50L)
        show(state(rows = listOf(task)), onToggle = { toggled = it })

        composeRule
            .onNodeWithContentDescription(
                context.getString(R.string.download_action_resume),
            )
            .performClick()

        assertEquals(task.episodeId, toggled?.episodeId)
    }

    @Test
    fun completedTaskInvokesPlayFromDownloadButton() {
        var played: DownloadTaskRow? = null
        var opened: DownloadTaskRow? = null
        val task = row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L)
        show(
            state(rows = listOf(task)),
            onPlay = { played = it },
            onOpenDetail = { opened = it },
        )

        composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.PLAY, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(
                context.getString(R.string.download_action_play),
            )
            .performClick()

        assertEquals(task.episodeId, played?.episodeId)
        assertNull(opened)
    }

    @Test
    fun taskItemCoverMatchesEpisodeList128x96Spec() {
        val task = row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L)
        show(state(rows = listOf(task)))

        val coverBounds = composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.COVER, useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertEquals(128f, coverBounds.width.value, 0.5f)
        assertEquals(96f, coverBounds.height.value, 0.5f)
    }

    @Test
    fun completedTaskShowsPlayButtonWithoutEpisodeIndicator() {
        val task = row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L)
        show(state(rows = listOf(task)))

        composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.PLAY, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(EpisodeDownloadIndicatorTestTags.INDICATOR, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(EpisodeDownloadIndicatorTestTags.PROGRESS, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun incompleteTasksKeepIndicatorWithoutStandalonePlayButton() {
        val rows = listOf(
            row(status = DownloadStatus.DOWNLOADING, downloadedBytes = 40L, totalBytes = 100L),
            row(status = DownloadStatus.PAUSED, downloadedBytes = 40L, totalBytes = 100L),
            row(status = DownloadStatus.FAILED, downloadedBytes = 40L, totalBytes = 100L),
        )
        show(state(rows = rows))

        composeRule
            .onAllNodesWithTag(EpisodeDownloadIndicatorTestTags.INDICATOR, useUnmergedTree = true)
            .assertCountEquals(rows.size)
        composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.PLAY, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun clickingItemCardAcrossAllStatusesInvokesOpenDetailOnly() {
        val rows = listOf(
            row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L),
            row(status = DownloadStatus.DOWNLOADING, downloadedBytes = 40L),
            row(status = DownloadStatus.PAUSED, downloadedBytes = 20L),
            row(status = DownloadStatus.FAILED, errorMessage = "HTTP 500"),
        )
        val opened = mutableListOf<UUID>()
        var playCount = 0
        var toggleCount = 0
        show(
            state(rows = rows),
            onPlay = { playCount += 1 },
            onToggle = { toggleCount += 1 },
            onOpenDetail = { opened += it.episodeId },
        )

        rows.forEach { task ->
            composeRule
                .onNodeWithTag(DownloadTaskItemTestTags.item(task.episodeId))
                .performScrollTo()
                .performClick()
        }

        assertEquals(rows.map { it.episodeId }, opened)
        assertEquals(0, playCount)
        assertEquals(0, toggleCount)
    }

    @Test
    fun clickingCompletedPlayButtonDoesNotTriggerOpenDetail() {
        var played: DownloadTaskRow? = null
        var opened: DownloadTaskRow? = null
        val task = row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L)
        show(
            state(rows = listOf(task)),
            onPlay = { played = it },
            onOpenDetail = { opened = it },
        )

        composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.PLAY)
            .performClick()

        assertEquals(task.episodeId, played?.episodeId)
        assertNull(opened)
    }

    @Test
    fun deleteButtonInvokesDeleteCallback() {
        var deleted: DownloadTaskRow? = null
        val task = row(status = DownloadStatus.DOWNLOADING)
        show(state(rows = listOf(task)), onDelete = { deleted = it })

        composeRule
            .onNodeWithTag(DownloadTaskItemTestTags.DELETE, useUnmergedTree = true)
            .performClick()

        assertEquals(task.episodeId, deleted?.episodeId)
    }

    @Test
    fun backButtonInvokesCallback() {
        var backCount = 0
        show(state(), onBack = { backCount += 1 })

        composeRule.onNodeWithTag(DownloadManagerTestTags.BACK).performClick()

        assertEquals(1, backCount)
    }

    // ---------------------------------------------------------------- 存储状态条

    @Test
    fun invalidStorageShowsWarningAndFixAction() {
        val health = StorageHealth.Invalid(
            isCustomSaf = false,
            displayLabel = "Default",
            rootUri = null,
            reason = StorageIssueReason.RUNTIME_PERMISSION_DENIED,
        )
        var action: StorageHealth? = null
        show(state(storageHealth = health), onStorageAction = { action = it })

        composeRule.onNodeWithTag(DownloadManagerTestTags.STORAGE_BANNER).assertIsDisplayed()
        composeRule.onNodeWithTag(DownloadManagerTestTags.STORAGE_STATUS)
            .assertTextEquals(context.getString(R.string.download_storage_bar_warning_permission))
        composeRule.onNodeWithTag(DownloadManagerTestTags.STORAGE_ACTION)
            .assertTextEquals(context.getString(R.string.download_storage_action_fix))
            .performClick()

        assertEquals(health, action)
    }

    @Test
    fun customReadyStorageShowsUsageAndChangeAction() {
        // 必须高于 DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES(48 MB)，否则会命中低空间告警分支；
        // 本用例只验证「自定义路径正常态」的摘要与动作按钮。
        val availableBytes = 64L * 1024L * 1024L
        val health = StorageHealth.Ready(
            isCustomSaf = true,
            displayLabel = "SD card",
            rootUri = "content://tree/1",
            availableBytes = availableBytes,
        )
        show(state(storageHealth = health))

        val available = Formatter.formatShortFileSize(context, availableBytes)
        composeRule.onNodeWithTag(DownloadManagerTestTags.STORAGE_STATUS)
            .assertTextEquals(
                context.getString(
                    R.string.download_storage_bar_custom,
                    "SD card",
                    available,
                )
            )
        composeRule.onNodeWithTag(DownloadManagerTestTags.STORAGE_ACTION)
            .assertTextEquals(context.getString(R.string.download_storage_action_change))
    }

    // ---------------------------------------------------------------- 顶栏菜单 / 对话框

    @Test
    fun emptyStateShowsRecoverActionAndTriggersCallback() {
        var recoverClicks = 0
        show(state(), onRecoverClick = { recoverClicks += 1 })

        composeRule.onNodeWithTag(DownloadManagerTestTags.EMPTY)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.download_empty))
        composeRule.onNodeWithTag(DownloadManagerTestTags.EMPTY_RECOVER_ACTION)
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()

        assertEquals(1, recoverClicks)
    }

    @Test
    fun recoverActionsAreDisabledWhileRecovering() {
        show(state(isRecovering = true))

        composeRule.onNodeWithTag(DownloadManagerTestTags.EMPTY_RECOVER_ACTION)
            .assertIsDisplayed()
            .assertIsNotEnabled()

        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU).performClick()
        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_RECOVER_LOCAL)
            .assertIsDisplayed()
            .assertIsNotEnabled()
    }

    @Test
    fun overflowMenuExposesRecoverLocalAction() {
        var recoverClicks = 0
        show(state(), onRecoverClick = { recoverClicks += 1 })

        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU).performClick()
        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_RECOVER_LOCAL)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.download_menu_recover_local))
            .performClick()

        assertEquals(1, recoverClicks)
    }

    @Test
    fun overflowMenuExposesAllBaselineActions() {
        var concurrencyClicked = false
        show(state(maxConcurrency = 3), onConcurrencyClick = { concurrencyClicked = true })

        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU).performClick()

        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_CONCURRENCY)
            .assertIsDisplayed()
            .assertTextEquals(context.getString(R.string.download_concurrency_menu_title, 3))
        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_PATH)
            .assertTextEquals(context.getString(R.string.download_menu_path))
        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_START_ALL)
            .assertTextEquals(context.getString(R.string.download_menu_start_all))
        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_PAUSE_ALL)
            .assertTextEquals(context.getString(R.string.download_menu_pause_all))

        composeRule.onNodeWithTag(DownloadManagerTestTags.MENU_CONCURRENCY).performClick()
        assertTrue(concurrencyClicked)
    }

    @Test
    fun concurrencyDialogRendersOneToFiveAndReportsSelection() {
        var selected: Int? = null
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                DownloadConcurrencyDialog(
                    current = 2,
                    onSelect = { selected = it },
                    onDismiss = {},
                )
            }
        }

        (1..5).forEach { value ->
            composeRule.onNodeWithTag(DownloadManagerTestTags.concurrencyOption(value))
                .assertIsDisplayed()
        }
        composeRule.onNodeWithTag(DownloadManagerTestTags.concurrencyOption(4)).performClick()

        assertEquals(4, selected)
    }

    @Test
    fun deleteDialogConfirmsDeletion() {
        var confirmed = false
        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                DownloadDeleteDialog(
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(DownloadManagerTestTags.DELETE_DIALOG).assertExists()
        composeRule.onNodeWithTag(DownloadManagerTestTags.DELETE_CONFIRM).performClick()

        assertTrue(confirmed)
    }

    // ---------------------------------------------------------------- 浅色主题 / 宿主契约

    @Test
    fun lightThemeAlignsBackgroundBrandTopBarAndTaskCardContainer() {
        val task = row(status = DownloadStatus.COMPLETED, downloadedBytes = 100L)
        var capturedScheme: ColorScheme? = null
        var brandContainer: Color? = null
        var brandContent: Color? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                capturedScheme = MaterialTheme.colorScheme
                brandContainer = LocalManaBrandContainerColor.current
                brandContent = LocalManaBrandContentColor.current
                DownloadManagerContent(state = state(rows = listOf(task)))
            }
        }
        composeRule.waitForIdle()

        val scheme = requireNotNull(capturedScheme)
        assertEquals(ManaLightColorScheme.background, scheme.background)
        assertEquals(ManaLightColorScheme.primary, brandContainer)
        assertEquals(ManaLightColorScheme.onPrimary, brandContent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val contentPixels: PixelMap = composeRule.onNodeWithTag(DownloadManagerTestTags.CONTENT)
                .captureToImage()
                .toPixelMap()
            val bgSample = contentPixels[8, contentPixels.height - 12]
            assertColorClose(ManaLightColorScheme.background, bgSample)

            val cardPixels: PixelMap = composeRule
                .onNodeWithTag(DownloadTaskItemTestTags.item(task.episodeId))
                .captureToImage()
                .toPixelMap()
            val cardSample = cardPixels[cardPixels.width / 2, cardPixels.height - 4]
            assertColorClose(ManaLightColorScheme.surfaceContainer, cardSample)
        }
    }

    @Test
    fun downloadManagerActivityIsComponentActivityAndDisablesForceDark() {
        ActivityScenario.launch(DownloadManagerActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertNotNull(activity)
                assertTrue(
                    "DownloadManagerActivity must extend ComponentActivity",
                    ComponentActivity::class.java.isAssignableFrom(activity.javaClass),
                )
                assertFalse(
                    "DownloadManagerActivity must not extend AppCompatActivity",
                    AppCompatActivity::class.java.isInstance(activity),
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    assertFalse(
                        "isForceDarkAllowed must be false on API 29+",
                        activity.window.decorView.isForceDarkAllowed,
                    )
                }
            }
        }
    }

    private fun assertColorClose(expected: Color, actual: Color, tolerance: Float = 0.05f) {
        assertTrue(
            "Expected color $expected but got $actual",
            abs(expected.red - actual.red) <= tolerance &&
                abs(expected.green - actual.green) <= tolerance &&
                abs(expected.blue - actual.blue) <= tolerance,
        )
    }
}
