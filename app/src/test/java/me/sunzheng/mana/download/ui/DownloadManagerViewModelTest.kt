package me.sunzheng.mana.download.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.DownloadRecoveryResult
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.ui.download.DownloadTaskRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * 下载管理页 ViewModel 纯 JVM 单测（T6）。
 *
 * 锁定四件事：
 * 1. 任务列表投影成 `@Immutable` 行模型，日文优先开关只影响标题选择；
 * 2. **进度节流 ≥500ms** 且只吞「进度字段」，状态变化立即下发（对位旧 `PAYLOAD_PROGRESS` 语义）；
 * 3. 单任务 / 全量命令与并发数 1..5 边界都落到下载模块的统一真源；
 * 4. 存储健康度与 `ON_RESUME` 对账不会把 Android framework 带进表现层。
 */
class DownloadManagerViewModelTest {

    // ---------------------------------------------------------------- 假实现

    private class FakeGateway : DownloadTasksGateway {
        val tasks = MutableStateFlow<List<DownloadTaskEntity>>(emptyList())
        val concurrency =
            MutableStateFlow(DownloadPreferences.DEFAULT_CONCURRENCY)
        val pathConfig = MutableStateFlow(DownloadPathConfig())

        var health: StorageHealth = READY_HEALTH
        var initialized = false
        var reconcileCount = 0
        val paused = mutableListOf<UUID>()
        val resumed = mutableListOf<UUID>()
        val removed = mutableListOf<UUID>()
        var pauseAllCount = 0
        var resumeAllCount = 0
        val concurrencyUpdates = mutableListOf<Int>()
        var recoverCallCount = 0
        var recoveryResult: DownloadRecoveryResult = DownloadRecoveryResult.Success(0, 0, 0)

        override fun ensureInitialized() {
            initialized = true
        }

        override fun observeAllTasks() = tasks

        override fun observeMaxConcurrency() = concurrency

        override fun observePathConfig() = pathConfig

        override suspend fun inspectStorageHealth(): StorageHealth = health

        override fun reconcileAllTasks() {
            reconcileCount += 1
        }

        override fun pause(episodeId: UUID) {
            paused += episodeId
        }

        override fun resume(episodeId: UUID) {
            resumed += episodeId
        }

        override fun remove(episodeId: UUID) {
            removed += episodeId
        }

        override fun pauseAll() {
            pauseAllCount += 1
        }

        override fun resumeAll() {
            resumeAllCount += 1
        }

        override fun updateMaxConcurrency(limit: Int) {
            concurrencyUpdates += limit
            concurrency.value = limit
        }

        override suspend fun recoverAllDownloadedFromCurrentStorage(): DownloadRecoveryResult {
            recoverCallCount += 1
            return recoveryResult
        }
    }

    private class FakePreferences(
        var jaFirst: Boolean = false,
        var host: String = "",
    ) : DownloadUiPreferences {
        override fun jaFirst(): Boolean = jaFirst

        override fun coverHost(): String = host
    }

    private class FakeTimeSource(var now: Long = 0L) : DownloadTimeSource {
        override fun elapsedMillis(): Long = now
    }

    // ---------------------------------------------------------------- 构造

    private fun viewModel(
        gateway: FakeGateway,
        preferences: FakePreferences = FakePreferences(),
        time: FakeTimeSource = FakeTimeSource(),
    ): DownloadManagerViewModel = DownloadManagerViewModel(
        gateway = gateway,
        preferences = preferences,
        timeSource = time,
        mainDispatcher = Dispatchers.Unconfined,
    )

    private fun task(
        episodeId: UUID = UUID.randomUUID(),
        bangumiId: UUID = DEFAULT_BANGUMI_ID,
        status: DownloadStatus = DownloadStatus.DOWNLOADING,
        downloadedBytes: Long = 0L,
        totalBytes: Long = 100L,
        errorMessage: String? = null,
    ): DownloadTaskEntity = DownloadTaskEntity(
        episodeId = episodeId,
        bangumiId = bangumiId,
        bangumiName = "ja bangumi",
        bangumiNameCn = "cn bangumi",
        episodeNo = 3,
        episodeName = "ja episode",
        episodeNameCn = "cn episode",
        coverUrl = "/cover/1.jpg",
        status = status.code,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
        errorMessage = errorMessage,
    )

    private fun row(
        episodeId: UUID = UUID.randomUUID(),
        status: DownloadStatus = DownloadStatus.DOWNLOADING,
    ): DownloadTaskRow = DownloadTaskRow(
        episodeId = episodeId,
        bangumiId = UUID.randomUUID(),
        bangumiName = "bangumi",
        episodeNumber = 1,
        episodeTitle = "episode",
        coverUrl = null,
        status = status,
        downloadedBytes = 0L,
        totalBytes = 100L,
        errorMessage = null,
    )

    // ---------------------------------------------------------------- 初始状态

    @Test
    fun `initial state loads tasks concurrency and storage health`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)

        assertTrue(gateway.initialized)
        assertTrue(viewModel.uiState.value.hasLoaded)
        assertTrue(viewModel.uiState.value.rows.isEmpty())
        assertEquals(DownloadPreferences.DEFAULT_CONCURRENCY, viewModel.uiState.value.maxConcurrency)
        assertEquals(READY_HEALTH, viewModel.uiState.value.storageHealth)
    }

    // ---------------------------------------------------------------- 行投影

    @Test
    fun `rows follow the ja-first preference and resolve cover host`() {
        val gateway = FakeGateway()
        val preferences = FakePreferences(jaFirst = false, host = "https://mana.example")
        val viewModel = viewModel(gateway, preferences)
        val episodeId = UUID.randomUUID()

        gateway.tasks.value = listOf(task(episodeId = episodeId))

        val row = viewModel.uiState.value.rows.single()
        assertEquals("cn bangumi", row.bangumiName)
        assertEquals("cn episode", row.episodeTitle)
        assertEquals("https://mana.example/cover/1.jpg", row.coverUrl)
        assertEquals(DownloadStatus.DOWNLOADING, row.status)

        preferences.jaFirst = true
        viewModel.refreshPreferences()

        val updated = viewModel.uiState.value.rows.single()
        assertEquals("ja bangumi", updated.bangumiName)
        assertEquals("ja episode", updated.episodeTitle)
    }

    @Test
    fun `blank ja title falls back to cn title`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway, FakePreferences(jaFirst = true))

        gateway.tasks.value = listOf(
            task(episodeId = UUID.randomUUID()).copy(bangumiName = null, episodeName = null),
        )

        val row = viewModel.uiState.value.rows.single()
        assertEquals("cn bangumi", row.bangumiName)
        assertEquals("cn episode", row.episodeTitle)
    }

    // ---------------------------------------------------------------- 进度节流

    @Test
    fun `progress only updates are throttled to at least 500ms`() {
        val gateway = FakeGateway()
        val time = FakeTimeSource(now = 1_000L)
        val viewModel = viewModel(gateway, time = time)
        val episodeId = UUID.randomUUID()

        time.now = 1_000L
        gateway.tasks.value = listOf(task(episodeId = episodeId, downloadedBytes = 10L))
        assertEquals(10L, viewModel.uiState.value.rows.single().downloadedBytes)

        // 200ms：窗口内，丢弃
        time.now = 1_200L
        gateway.tasks.value = listOf(task(episodeId = episodeId, downloadedBytes = 20L))
        assertEquals(10L, viewModel.uiState.value.rows.single().downloadedBytes)

        // 499ms：仍不足 500ms，丢弃
        time.now = 1_499L
        gateway.tasks.value = listOf(task(episodeId = episodeId, downloadedBytes = 30L))
        assertEquals(10L, viewModel.uiState.value.rows.single().downloadedBytes)

        // 500ms：放行，并带上最新的进度值
        time.now = 1_500L
        gateway.tasks.value = listOf(task(episodeId = episodeId, downloadedBytes = 40L))
        assertEquals(40L, viewModel.uiState.value.rows.single().downloadedBytes)
    }

    @Test
    fun `status changes bypass the progress throttle`() {
        val gateway = FakeGateway()
        val time = FakeTimeSource(now = 2_000L)
        val viewModel = viewModel(gateway, time = time)
        val episodeId = UUID.randomUUID()

        gateway.tasks.value = listOf(task(episodeId = episodeId, downloadedBytes = 10L))

        // 10ms 后暂停：不是进度变化，必须立刻下发（终态不能被节流吞掉）。
        time.now = 2_010L
        gateway.tasks.value = listOf(
            task(
                episodeId = episodeId,
                status = DownloadStatus.PAUSED,
                downloadedBytes = 20L,
            ),
        )

        val row = viewModel.uiState.value.rows.single()
        assertEquals(DownloadStatus.PAUSED, row.status)
        assertEquals(20L, row.downloadedBytes)
    }

    // ---------------------------------------------------------------- 命令转发

    @Test
    fun `toggle maps status to pause resume or no-op`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)
        val episodeId = UUID.randomUUID()

        viewModel.toggle(row(episodeId, DownloadStatus.PENDING))
        viewModel.toggle(row(episodeId, DownloadStatus.DOWNLOADING))
        viewModel.toggle(row(episodeId, DownloadStatus.PAUSED))
        viewModel.toggle(row(episodeId, DownloadStatus.FAILED))
        viewModel.toggle(row(episodeId, DownloadStatus.COMPLETED))
        viewModel.toggle(row(episodeId, DownloadStatus.NOT_STARTED))

        assertEquals(listOf(episodeId, episodeId), gateway.paused)
        assertEquals(listOf(episodeId, episodeId), gateway.resumed)
    }

    @Test
    fun `delete and bulk commands delegate to the gateway`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)
        val episodeId = UUID.randomUUID()

        viewModel.remove(row(episodeId))
        viewModel.pauseAll()
        viewModel.resumeAll()

        assertEquals(listOf(episodeId), gateway.removed)
        assertEquals(1, gateway.pauseAllCount)
        assertEquals(1, gateway.resumeAllCount)
    }

    @Test
    fun `concurrency is clamped to the download module hard bounds`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)

        viewModel.setConcurrency(0)
        assertEquals(DownloadPreferences.MIN_CONCURRENCY, viewModel.uiState.value.maxConcurrency)

        viewModel.setConcurrency(9)
        assertEquals(DownloadPreferences.MAX_CONCURRENCY, viewModel.uiState.value.maxConcurrency)

        assertEquals(listOf(1, 5), gateway.concurrencyUpdates)
    }

    @Test
    fun `resumable remaining bytes only counts paused and failed tasks`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)

        gateway.tasks.value = listOf(
            task(status = DownloadStatus.PAUSED, downloadedBytes = 40L, totalBytes = 100L),
            task(status = DownloadStatus.FAILED, downloadedBytes = 0L, totalBytes = 50L),
            task(status = DownloadStatus.DOWNLOADING, downloadedBytes = 0L, totalBytes = 999L),
            task(status = DownloadStatus.COMPLETED, downloadedBytes = 10L, totalBytes = 10L),
        )

        assertEquals(110L, viewModel.resumableRemainingBytes())
    }

    // ---------------------------------------------------------------- 存储与生命周期

    @Test
    fun `on resume reconciles files and refreshes preferences and health`() {
        val gateway = FakeGateway()
        val preferences = FakePreferences(jaFirst = false, host = "")
        val viewModel = viewModel(gateway, preferences)

        gateway.health = StorageHealth.Invalid(
            isCustomSaf = true,
            displayLabel = "SD",
            rootUri = "content://tree/1",
            reason = StorageIssueReason.DIRECTORY_MISSING,
        )
        preferences.jaFirst = true
        preferences.host = "https://mana.example"

        viewModel.onResume()

        assertEquals(1, gateway.reconcileCount)
        assertTrue(viewModel.uiState.value.jaFirst)
        assertEquals("https://mana.example", viewModel.uiState.value.coverHost)
        assertEquals(gateway.health, viewModel.uiState.value.storageHealth)
    }

    @Test
    fun `storage health is unknown until the first inspection succeeds`() {
        val gateway = FakeGateway()
        val viewModel = viewModel(gateway)

        gateway.health = READY_HEALTH
        viewModel.refreshStorageHealth()

        assertEquals(READY_HEALTH, viewModel.uiState.value.storageHealth)
        assertTrue(viewModel.uiState.value.rows.isEmpty())
    }

    // ---------------------------------------------------------------- 本地一键恢复 (OQ-1B)

    @Test
    fun `recoverFromStorage emits success feedback and clears on consume`() {
        val gateway = FakeGateway().apply {
            recoveryResult = DownloadRecoveryResult.Success(
                recoveredCount = 3,
                alreadyPresentCount = 1,
                skippedWithoutMetaCount = 2,
                failedCount = 1,
            )
        }
        val viewModel = viewModel(gateway)

        viewModel.recoverFromStorage()

        assertEquals(1, gateway.recoverCallCount)
        assertFalse(viewModel.uiState.value.isRecovering)
        assertEquals(
            DownloadRecoveryFeedback.Success(
                recoveredCount = 3,
                alreadyPresentCount = 1,
                skippedWithoutMetaCount = 2,
                failedCount = 1,
            ),
            viewModel.uiState.value.recoveryFeedback,
        )

        viewModel.consumeRecoveryFeedback()
        assertNull(viewModel.uiState.value.recoveryFeedback)
    }

    @Test
    fun `recoverFromStorage emits storage unavailable feedback`() {
        val invalidHealth = StorageHealth.Invalid(
            isCustomSaf = true,
            displayLabel = "SD",
            rootUri = "content://tree/1",
            reason = StorageIssueReason.SAF_PERMISSION_REVOKED,
        )
        val gateway = FakeGateway().apply {
            recoveryResult = DownloadRecoveryResult.StorageUnavailable(invalidHealth)
        }
        val viewModel = viewModel(gateway)

        viewModel.recoverFromStorage()

        assertFalse(viewModel.uiState.value.isRecovering)
        assertEquals(
            DownloadRecoveryFeedback.StorageUnavailable(invalidHealth),
            viewModel.uiState.value.recoveryFeedback,
        )
    }

    private companion object {
        val DEFAULT_BANGUMI_ID: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")

        val READY_HEALTH = StorageHealth.Ready(
            isCustomSaf = false,
            displayLabel = "Default",
            rootUri = null,
            availableBytes = 1_024L,
        )
    }
}
