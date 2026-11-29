package me.sunzheng.mana.download.ui

import java.io.IOException
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.DownloadSpacePolicy
import me.sunzheng.mana.download.storage.FileSnapshot
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.download.storage.StoragePermissionOrUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 下载路径状态机的纯 JVM 单测。
 *
 * 覆盖架构 14 节的三类异常处置：
 * 1. **不可写**（`NOT_WRITABLE` / `DIRECTORY_MISSING` / `MEDIA_UNMOUNTED`）→ 目录缺失类自愈文案；
 * 2. **空间不足**（`DownloadSpacePolicy` 预检）→ 所需 / 可用字节；
 * 3. **完整性校验失败**（外部删除 / 篡改）→ 两类结果。
 *
 * 另覆盖 SAF 选择流程的阶段迁移（权限 → 选择器 → 提交 → 结果），确保与旧
 * `DownloadPathController` 的判定顺序一致。
 */
class DownloadPathStateMachineTest {

    // ---------------------------------------------------------------- 目录选择流程

    @Test
    fun `selection without legacy runtime permission goes straight to directory picker`() {
        val machine = DownloadPathStateMachine()

        assertEquals(
            DownloadPathStateMachine.Decision.LaunchDirectoryPicker,
            machine.beginSelection(requiresRuntimePermission = false, hasRuntimePermission = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.AWAITING_DIRECTORY, machine.stage)
    }

    @Test
    fun `selection requests legacy permission only when it is required but missing`() {
        val machine = DownloadPathStateMachine()

        assertEquals(
            DownloadPathStateMachine.Decision.RequestRuntimePermission,
            machine.beginSelection(requiresRuntimePermission = true, hasRuntimePermission = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.AWAITING_PERMISSION, machine.stage)

        assertEquals(
            DownloadPathStateMachine.Decision.LaunchDirectoryPicker,
            machine.onRuntimePermissionResult(allGranted = true, permanentlyDenied = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.AWAITING_DIRECTORY, machine.stage)

        assertEquals(
            DownloadPathStateMachine.Decision.ApplyDirectory,
            machine.onDirectoryPicked(picked = true),
        )
        assertEquals(DownloadPathStateMachine.Stage.APPLYING, machine.stage)
        assertEquals(DownloadPathStateMachine.Decision.Applied, machine.onPathApplyResult(null))
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)
    }

    @Test
    fun `permission granted already skips the request and opens the picker`() {
        val machine = DownloadPathStateMachine()

        assertEquals(
            DownloadPathStateMachine.Decision.LaunchDirectoryPicker,
            machine.beginSelection(requiresRuntimePermission = true, hasRuntimePermission = true),
        )
    }

    @Test
    fun `cancelling the directory picker restores idle and reports cancellation`() {
        val machine = DownloadPathStateMachine()
        machine.beginSelection(requiresRuntimePermission = false, hasRuntimePermission = false)

        assertEquals(
            DownloadPathStateMachine.Decision.ShowSelectionCanceled,
            machine.onDirectoryPicked(picked = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)
    }

    @Test
    fun `permanently denied permission opens the app settings dialog and can resume`() {
        val machine = DownloadPathStateMachine()
        machine.beginSelection(requiresRuntimePermission = true, hasRuntimePermission = false)

        assertEquals(
            DownloadPathStateMachine.Decision.ShowPermissionSettingsDialog,
            machine.onRuntimePermissionResult(allGranted = false, permanentlyDenied = true),
        )
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)

        assertEquals(
            DownloadPathStateMachine.Decision.OpenAppSettings,
            machine.beginAppSettings(),
        )
        assertEquals(DownloadPathStateMachine.Stage.AWAITING_SETTINGS, machine.stage)

        assertEquals(
            DownloadPathStateMachine.Decision.LaunchDirectoryPicker,
            machine.onSettingsReturned(granted = true),
        )
        assertEquals(DownloadPathStateMachine.Stage.AWAITING_DIRECTORY, machine.stage)
    }

    @Test
    fun `denied permission without permanent flag only reports denial`() {
        val machine = DownloadPathStateMachine()
        machine.beginSelection(requiresRuntimePermission = true, hasRuntimePermission = false)

        assertEquals(
            DownloadPathStateMachine.Decision.ShowPermissionDenied,
            machine.onRuntimePermissionResult(allGranted = false, permanentlyDenied = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)
    }

    @Test
    fun `returning from settings without grant reports denial`() {
        val machine = DownloadPathStateMachine()
        machine.beginSelection(requiresRuntimePermission = true, hasRuntimePermission = false)
        machine.onRuntimePermissionResult(allGranted = false, permanentlyDenied = true)
        machine.beginAppSettings()

        assertEquals(
            DownloadPathStateMachine.Decision.ShowPermissionDenied,
            machine.onSettingsReturned(granted = false),
        )
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)
    }

    @Test
    fun `decisions outside their stage are ignored`() {
        val machine = DownloadPathStateMachine()

        assertEquals(
            DownloadPathStateMachine.Decision.Ignored,
            machine.onDirectoryPicked(picked = true),
        )
        assertEquals(DownloadPathStateMachine.Decision.Ignored, machine.onPathApplyResult(null))
        assertEquals(
            DownloadPathStateMachine.Decision.Ignored,
            machine.onRuntimePermissionResult(allGranted = true, permanentlyDenied = false),
        )
        assertEquals(
            DownloadPathStateMachine.Decision.Ignored,
            machine.onSettingsReturned(granted = true),
        )
    }

    // ---------------------------------------------------------------- 1. 不可写

    @Test
    fun `not writable custom folder maps to not writable apply error`() {
        assertEquals(
            DownloadPathStateMachine.PathApplyError.NOT_WRITABLE,
            DownloadPathStateMachine.pathApplyError(
                StoragePermissionOrUnavailableException(StorageIssueReason.NOT_WRITABLE)
            ),
        )
        assertEquals(
            DownloadPathStateMachine.PathApplyError.NOT_WRITABLE,
            DownloadPathStateMachine.pathApplyError(
                StoragePermissionOrUnavailableException(StorageIssueReason.DIRECTORY_MISSING)
            ),
        )
        assertEquals(
            DownloadPathStateMachine.PathApplyError.NOT_WRITABLE,
            DownloadPathStateMachine.pathApplyError(
                StoragePermissionOrUnavailableException(StorageIssueReason.MEDIA_UNMOUNTED)
            ),
        )
        assertEquals(
            DownloadPathStateMachine.PathApplyError.UNKNOWN,
            DownloadPathStateMachine.pathApplyError(IOException("boom")),
        )
    }

    @Test
    fun `permission related apply errors keep their own classification`() {
        assertEquals(
            DownloadPathStateMachine.PathApplyError.PERMISSION_DENIED,
            DownloadPathStateMachine.pathApplyError(
                StoragePermissionOrUnavailableException(StorageIssueReason.RUNTIME_PERMISSION_DENIED)
            ),
        )
        assertEquals(
            DownloadPathStateMachine.PathApplyError.SAF_PERMISSION_REVOKED,
            DownloadPathStateMachine.pathApplyError(
                StoragePermissionOrUnavailableException(StorageIssueReason.SAF_PERMISSION_REVOKED)
            ),
        )
    }

    @Test
    fun `recovery message distinguishes permission issues from missing directories`() {
        assertEquals(
            DownloadPathStateMachine.RecoveryMessage.PERMISSION,
            DownloadPathStateMachine.recoveryMessage(invalid(StorageIssueReason.RUNTIME_PERMISSION_DENIED)),
        )
        assertEquals(
            DownloadPathStateMachine.RecoveryMessage.PERMISSION,
            DownloadPathStateMachine.recoveryMessage(invalid(StorageIssueReason.SAF_PERMISSION_REVOKED)),
        )
        assertEquals(
            DownloadPathStateMachine.RecoveryMessage.MISSING_DIRECTORY,
            DownloadPathStateMachine.recoveryMessage(invalid(StorageIssueReason.NOT_WRITABLE)),
        )
        assertEquals(
            DownloadPathStateMachine.RecoveryMessage.MISSING_DIRECTORY,
            DownloadPathStateMachine.recoveryMessage(invalid(StorageIssueReason.DIRECTORY_MISSING)),
        )
        assertEquals(
            DownloadPathStateMachine.RecoveryMessage.MISSING_DIRECTORY,
            DownloadPathStateMachine.recoveryMessage(invalid(StorageIssueReason.MEDIA_UNMOUNTED)),
        )
    }

    @Test
    fun `not writable apply error short circuits the flow`() {
        val machine = DownloadPathStateMachine()
        machine.beginSelection(requiresRuntimePermission = false, hasRuntimePermission = false)
        machine.onDirectoryPicked(picked = true)

        assertEquals(
            DownloadPathStateMachine.Decision.ShowPathApplyError(
                DownloadPathStateMachine.PathApplyError.NOT_WRITABLE
            ),
            machine.onPathApplyResult(DownloadPathStateMachine.PathApplyError.NOT_WRITABLE),
        )
        assertEquals(DownloadPathStateMachine.Stage.IDLE, machine.stage)
    }

    // ---------------------------------------------------------------- 2. 空间不足

    @Test
    fun `precheck reports required and available bytes when space is insufficient`() {
        val available = 10L * 1024L * 1024L
        val knownRemaining = 100L * 1024L * 1024L

        val decision = DownloadPathStateMachine.decidePrecheck(
            availableBytes = available,
            knownRemainingBytes = knownRemaining,
            activePeersRemainingBytes = 0L,
        ) as DownloadPathStateMachine.PrecheckDecision.InsufficientSpace

        assertEquals(available, decision.availableBytes)
        assertEquals(
            knownRemaining + DownloadSpacePolicy.SAFETY_RESERVE_BYTES,
            decision.requiredBytes,
        )
    }

    @Test
    fun `precheck includes peer and migration bytes`() {
        val available = 100L
        val peers = 60L * 1024L * 1024L
        val migration = 10L * 1024L * 1024L

        val decision = DownloadPathStateMachine.decidePrecheck(
            availableBytes = available,
            knownRemainingBytes = 0L,
            activePeersRemainingBytes = peers,
            migrationBytes = migration,
        ) as DownloadPathStateMachine.PrecheckDecision.InsufficientSpace

        assertEquals(
            peers + migration + DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES,
            decision.requiredBytes,
        )
        assertEquals(available, decision.availableBytes)
    }

    @Test
    fun `precheck proceeds when available space is enough or unknown`() {
        assertEquals(
            DownloadPathStateMachine.PrecheckDecision.Proceed,
            DownloadPathStateMachine.decidePrecheck(
                availableBytes = DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES + 1024L,
                knownRemainingBytes = 0L,
                activePeersRemainingBytes = 0L,
            ),
        )
        // 容量未知（-1）放行，交由写盘 ENOSPC 兜底：与 DownloadSpacePolicy 语义一致。
        assertEquals(
            DownloadPathStateMachine.PrecheckDecision.Proceed,
            DownloadPathStateMachine.decidePrecheck(
                availableBytes = DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES,
                knownRemainingBytes = 0L,
                activePeersRemainingBytes = 0L,
            ),
        )
    }

    // ---------------------------------------------------------------- 3. 完整性校验失败

    @Test
    fun `integrity failure reports deleted and modified files`() {
        assertEquals(
            DownloadPathStateMachine.IntegrityIssue.FILE_DELETED,
            DownloadPathStateMachine.integrityIssue(
                CompletedFileVerification.DeletedExternally
            ),
        )
        assertEquals(
            DownloadPathStateMachine.IntegrityIssue.FILE_MODIFIED,
            DownloadPathStateMachine.integrityIssue(
                CompletedFileVerification.ModifiedExternally
            ),
        )
    }

    @Test
    fun `valid and temporarily unavailable storage are not integrity failures`() {
        assertNull(
            DownloadPathStateMachine.integrityIssue(
                CompletedFileVerification.Valid(
                    FileSnapshot(
                        exists = true,
                        canRead = true,
                        length = 1024L,
                        lastModified = 1L,
                    )
                )
            )
        )
        assertNull(
            DownloadPathStateMachine.integrityIssue(
                CompletedFileVerification.StorageUnavailable(StorageIssueReason.MEDIA_UNMOUNTED)
            )
        )
    }

    private fun invalid(reason: StorageIssueReason): StorageHealth.Invalid =
        StorageHealth.Invalid(
            isCustomSaf = true,
            displayLabel = "custom",
            rootUri = "content://tree/custom",
            reason = reason,
        )
}
