package me.sunzheng.mana.ui.download

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StoragePermissionGate
import me.sunzheng.mana.download.ui.DownloadPathStateMachine
import me.sunzheng.mana.download.ui.PersistableOpenDocumentTreeContract
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Compose 侧下载路径数据访问抽象（实现见 [AndroidDownloadPathGateway]）。
 *
 * 判定逻辑不在这里：空间水位 / 权限 / 完整性全部复用下载模块既有策略与
 * [DownloadPathStateMachine]，本接口只做数据搬运。
 */
interface DownloadPathGateway {
    fun maxConcurrency(): Int

    fun setMaxConcurrency(value: Int)

    fun isCustomSafPath(): Boolean

    /** 当前生效的 SAF 根 URI（仅用于目录选择器的初始定位）。 */
    fun activeStorageRootUri(): String?

    fun requiresLegacyStoragePermission(): Boolean

    fun hasLegacyStoragePermission(): Boolean

    fun legacyStoragePermissions(): Array<String>

    suspend fun inspectStorageHealth(): StorageHealth

    suspend fun resetToDefaultPath(): DownloadPathConfig

    suspend fun selectCustomSafPath(treeUri: String): Result<DownloadPathConfig>
}

/** 生产实现：直接转发到 `DownloadRepository` / `StoragePermissionGate`，不复制任何策略。 */
@Singleton
class AndroidDownloadPathGateway @Inject constructor(
    private val repository: DownloadRepository,
    private val permissionGate: StoragePermissionGate,
) : DownloadPathGateway {

    override fun maxConcurrency(): Int = repository.getMaxConcurrency()

    override fun setMaxConcurrency(value: Int) = repository.updateMaxConcurrency(value)

    override fun isCustomSafPath(): Boolean = repository.getPathConfig().isCustomSaf

    override fun activeStorageRootUri(): String? = repository.getPathConfig().activeStorageRootUri

    override fun requiresLegacyStoragePermission(): Boolean =
        permissionGate.requiresLegacyRuntimeStoragePermission()

    override fun hasLegacyStoragePermission(): Boolean =
        permissionGate.hasLegacyRuntimeStoragePermissions()

    override fun legacyStoragePermissions(): Array<String> =
        permissionGate.legacyRuntimeStoragePermissions()

    override suspend fun inspectStorageHealth(): StorageHealth = repository.inspectStorageHealth()

    override suspend fun resetToDefaultPath(): DownloadPathConfig = repository.resetToDefaultPath()

    override suspend fun selectCustomSafPath(treeUri: String): Result<DownloadPathConfig> =
        repository.selectCustomSafPath(Uri.parse(treeUri))
}

/** 下载路径对话框族的当前弹框。 */
internal sealed interface DownloadPathDialog {
    data class Choose(val customSelected: Boolean) : DownloadPathDialog

    data object PermissionSettings : DownloadPathDialog

    data class Recovery(val message: DownloadPathStateMachine.RecoveryMessage) : DownloadPathDialog

    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) :
        DownloadPathDialog
}

/** 需要宿主执行的系统调用。 */
internal sealed interface DownloadPathRequest {
    data object RequestRuntimePermission : DownloadPathRequest

    data class PickDirectory(val initialTreeUri: String?) : DownloadPathRequest

    data object OpenAppSettings : DownloadPathRequest
}

/** 需要以 Toast 呈现的提示（文案与旧 `DownloadPathController` 完全一致）。 */
internal enum class DownloadPathToast {
    PERMISSION_DENIED,
    CUSTOM_PATH_NOT_AUTHORIZED,
    CUSTOM_PATH_NOT_WRITABLE,
    SELECTION_CANCELED,
    PICKER_UNAVAILABLE,
    ;
}

/**
 * Compose 宿主的下载路径协调器（对位旧 `DownloadPathController` 的 UI 协调部分）。
 *
 * 所有分支判定都交给 [DownloadPathStateMachine]；本类只负责把 Decision 转成「弹框 / 系统调用 /
 * Toast」三件事，因此我的页（T3）、详情页（T4）与下载管理页（T6）可共享同一份行为。
 */
internal class DownloadPathUiController(
    internal val gateway: DownloadPathGateway,
    private val scope: CoroutineScope,
) {
    private val machine = DownloadPathStateMachine()

    var dialog by mutableStateOf<DownloadPathDialog?>(null)
        private set

    var request by mutableStateOf<DownloadPathRequest?>(null)
        private set

    var toast by mutableStateOf<DownloadPathToast?>(null)
        private set

    /** 路径变化后的回调（我的页据此刷新摘要）。 */
    var onPathUpdated: () -> Unit = {}

    private data class PendingPrecheck(
        val knownRemainingBytes: Long,
        val onProceed: () -> Unit,
    )

    private var pendingPrecheck: PendingPrecheck? = null

    fun showPathConfigDialog() {
        dialog = DownloadPathDialog.Choose(customSelected = gateway.isCustomSafPath())
    }

    fun showRecoveryDialog(health: StorageHealth.Invalid) {
        dialog = DownloadPathDialog.Recovery(DownloadPathStateMachine.recoveryMessage(health))
    }

    fun dismissDialog() {
        dialog = null
        pendingPrecheck = null
        machine.cancelSelection()
    }

    fun onChooseDefault() {
        dialog = null
        scope.launch {
            gateway.resetToDefaultPath()
            onPathUpdated()
            resumePendingPrecheck()
        }
    }

    fun onChooseCustom() {
        dialog = null
        startCustomSelection()
    }

    fun onRecoveryReauthorize() {
        dialog = null
        startCustomSelection()
    }

    fun onRecoveryUseDefault() {
        dialog = null
        onChooseDefault()
    }

    fun onInsufficientSpaceChangePath() {
        dialog = DownloadPathDialog.Choose(customSelected = gateway.isCustomSafPath())
    }

    fun onOpenPermissionSettings() {
        handle(machine.beginAppSettings())
    }

    fun onRuntimePermissionsResult(allGranted: Boolean, permanentlyDenied: Boolean) {
        handle(machine.onRuntimePermissionResult(allGranted, permanentlyDenied))
    }

    fun onReturnedFromSettings() {
        handle(machine.onSettingsReturned(gateway.hasLegacyStoragePermission()))
    }

    fun onDirectoryPicked(treeUri: String?) {
        if (treeUri == null) {
            handle(machine.onDirectoryPicked(false))
            return
        }
        if (machine.onDirectoryPicked(true) == DownloadPathStateMachine.Decision.Ignored) {
            return
        }
        scope.launch {
            val error = gateway.selectCustomSafPath(treeUri).exceptionOrNull()
            handle(
                machine.onPathApplyResult(
                    error?.let { DownloadPathStateMachine.pathApplyError(it) }
                )
            )
        }
    }

    fun onPickerLaunchFailed() {
        machine.cancelSelection()
        pendingPrecheck = null
        toast = DownloadPathToast.PICKER_UNAVAILABLE
    }

    fun onSettingsLaunchFailed() {
        machine.cancelSelection()
        pendingPrecheck = null
        toast = DownloadPathToast.PERMISSION_DENIED
    }

    fun onRequestHandled() {
        request = null
    }

    fun dismissToast() {
        toast = null
    }

    /**
     * 发起下载 / 续传前的存储预检（详情页 T4 与下载管理页 T6 复用）。
     *
     * @param knownRemainingBytes 本次待写字节；未知长度传 0，由 `DownloadSpacePolicy` 走最小水位门槛。
     */
    fun runWithPrecheck(knownRemainingBytes: Long = 0L, onProceed: () -> Unit) {
        runWithPrecheckInternal(PendingPrecheck(knownRemainingBytes, onProceed))
    }

    private fun runWithPrecheckInternal(pending: PendingPrecheck) {
        scope.launch {
            // 取消异常必须先抛出去，恢复结构化并发；其余失败只降级为「预检未通过」。
            val health = try {
                gateway.inspectStorageHealth()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                return@launch
            }
            when (health) {
                is StorageHealth.Invalid -> {
                    pendingPrecheck = pending
                    dialog = DownloadPathDialog.Recovery(
                        DownloadPathStateMachine.recoveryMessage(health)
                    )
                }

                is StorageHealth.Ready -> when (
                    val decision = DownloadPathStateMachine.decidePrecheck(
                        availableBytes = health.availableBytes,
                        knownRemainingBytes = pending.knownRemainingBytes,
                        activePeersRemainingBytes = 0L,
                    )
                ) {
                    DownloadPathStateMachine.PrecheckDecision.Proceed -> {
                        pendingPrecheck = null
                        pending.onProceed()
                    }

                    is DownloadPathStateMachine.PrecheckDecision.InsufficientSpace -> {
                        pendingPrecheck = null
                        dialog = DownloadPathDialog.InsufficientSpace(
                            requiredBytes = decision.requiredBytes,
                            availableBytes = decision.availableBytes,
                        )
                    }
                }
            }
        }
    }

    private fun startCustomSelection() {
        handle(
            machine.beginSelection(
                requiresRuntimePermission = gateway.requiresLegacyStoragePermission(),
                hasRuntimePermission = gateway.hasLegacyStoragePermission(),
            )
        )
    }

    private fun resumePendingPrecheck() {
        val pending = pendingPrecheck
        pendingPrecheck = null
        if (pending != null) {
            runWithPrecheckInternal(pending)
        }
    }

    private fun handle(decision: DownloadPathStateMachine.Decision) {
        when (decision) {
            DownloadPathStateMachine.Decision.RequestRuntimePermission ->
                request = DownloadPathRequest.RequestRuntimePermission

            DownloadPathStateMachine.Decision.LaunchDirectoryPicker ->
                request = DownloadPathRequest.PickDirectory(gateway.activeStorageRootUri())

            DownloadPathStateMachine.Decision.OpenAppSettings ->
                request = DownloadPathRequest.OpenAppSettings

            DownloadPathStateMachine.Decision.ShowPermissionSettingsDialog ->
                dialog = DownloadPathDialog.PermissionSettings

            DownloadPathStateMachine.Decision.ShowPermissionDenied -> {
                pendingPrecheck = null
                toast = DownloadPathToast.PERMISSION_DENIED
            }

            DownloadPathStateMachine.Decision.ShowSelectionCanceled -> {
                pendingPrecheck = null
                toast = DownloadPathToast.SELECTION_CANCELED
            }

            DownloadPathStateMachine.Decision.ShowPickerUnavailable -> {
                pendingPrecheck = null
                toast = DownloadPathToast.PICKER_UNAVAILABLE
            }

            is DownloadPathStateMachine.Decision.ShowPathApplyError -> {
                pendingPrecheck = null
                toast = when (decision.error) {
                    DownloadPathStateMachine.PathApplyError.PERMISSION_DENIED ->
                        DownloadPathToast.PERMISSION_DENIED

                    DownloadPathStateMachine.PathApplyError.SAF_PERMISSION_REVOKED ->
                        DownloadPathToast.CUSTOM_PATH_NOT_AUTHORIZED

                    DownloadPathStateMachine.PathApplyError.NOT_WRITABLE,
                    DownloadPathStateMachine.PathApplyError.UNKNOWN ->
                        DownloadPathToast.CUSTOM_PATH_NOT_WRITABLE
                }
            }

            DownloadPathStateMachine.Decision.Applied -> {
                onPathUpdated()
                resumePendingPrecheck()
            }

            DownloadPathStateMachine.Decision.ApplyDirectory,
            DownloadPathStateMachine.Decision.Ignored -> Unit
        }
    }
}

/**
 * 创建（并随组合保持）一个 [DownloadPathUiController]。
 *
 * 宿主页面在 `ON_RESUME` 等时机会自己调用 `refresh`；[onPathUpdated] 只用于路径变化后回刷摘要。
 */
@Composable
internal fun rememberDownloadPathController(
    gateway: DownloadPathGateway,
    onPathUpdated: () -> Unit = {},
): DownloadPathUiController {
    val scope = rememberCoroutineScope()
    val controller = remember(gateway, scope) { DownloadPathUiController(gateway, scope) }
    val latestOnPathUpdated = rememberUpdatedState(onPathUpdated)
    SideEffect {
        controller.onPathUpdated = { latestOnPathUpdated.value() }
    }
    return controller
}

/**
 * 下载路径对话框族 + 系统调用的唯一宿主。
 *
 * 权限 / SAF / 应用设置三个 launcher 都在这里注册，确保 Compose 宿主不需要自己处理
 * `registerForActivityResult` 的生命周期约束。
 */
@Composable
internal fun DownloadPathDialogHost(controller: DownloadPathUiController) {
    val context = LocalContext.current

    // 存储权限引导统一走 DownloadPermissionUi（通知 / 存储 / 悬浮窗三类引导的共享实现）。
    val permissionLauncher = DownloadPermissionUi.rememberStoragePermissionLauncher(
        permissions = { controller.gateway.legacyStoragePermissions() },
        alreadyGranted = { controller.gateway.hasLegacyStoragePermission() },
        onResult = controller::onRuntimePermissionsResult,
    )

    val treeLauncher = rememberLauncherForActivityResult(
        PersistableOpenDocumentTreeContract()
    ) { uri ->
        controller.onDirectoryPicked(uri?.toString())
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        controller.onReturnedFromSettings()
    }

    LaunchedEffect(controller.request) {
        when (val request = controller.request) {
            DownloadPathRequest.RequestRuntimePermission ->
                permissionLauncher.launch(controller.gateway.legacyStoragePermissions())

            is DownloadPathRequest.PickDirectory -> try {
                treeLauncher.launch(initialDocumentUri(request.initialTreeUri))
            } catch (_: ActivityNotFoundException) {
                controller.onPickerLaunchFailed()
            }

            DownloadPathRequest.OpenAppSettings -> try {
                settingsLauncher.launch(appSettingsIntent(context))
            } catch (_: ActivityNotFoundException) {
                controller.onSettingsLaunchFailed()
            }

            null -> Unit
        }
        controller.onRequestHandled()
    }

    LaunchedEffect(controller.toast) {
        val toast = controller.toast ?: return@LaunchedEffect
        Toast.makeText(context, toast.messageRes(), Toast.LENGTH_SHORT).show()
        controller.dismissToast()
    }

    when (val dialog = controller.dialog) {
        is DownloadPathDialog.Choose -> PathChoiceDialog(
            customSelected = dialog.customSelected,
            onDefaultSelected = controller::onChooseDefault,
            onCustomSelected = controller::onChooseCustom,
            onDismiss = controller::dismissDialog,
        )

        DownloadPathDialog.PermissionSettings -> DownloadPermissionUi.StoragePermissionSettingsDialog(
            onOpenSettings = controller::onOpenPermissionSettings,
            onDismiss = controller::dismissDialog,
        )

        is DownloadPathDialog.Recovery -> RecoveryDialog(
            message = dialog.message,
            onReauthorize = controller::onRecoveryReauthorize,
            onUseDefault = controller::onRecoveryUseDefault,
            onDismiss = controller::dismissDialog,
        )

        is DownloadPathDialog.InsufficientSpace -> InsufficientSpaceDialog(
            requiredBytes = dialog.requiredBytes,
            availableBytes = dialog.availableBytes,
            onChangePath = controller::onInsufficientSpaceChangePath,
            onDismiss = controller::dismissDialog,
        )

        null -> Unit
    }
}

@Composable
private fun PathChoiceDialog(
    customSelected: Boolean,
    onDefaultSelected: () -> Unit,
    onCustomSelected: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_path_dialog_title)) },
        text = {
            Column {
                ChoiceRow(
                    selected = !customSelected,
                    label = stringResource(R.string.download_path_option_default),
                    onClick = onDefaultSelected,
                )
                ChoiceRow(
                    selected = customSelected,
                    label = stringResource(R.string.download_path_option_custom),
                    onClick = onCustomSelected,
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.download_cancel))
            }
        },
    )
}

@Composable
private fun ChoiceRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun RecoveryDialog(
    message: DownloadPathStateMachine.RecoveryMessage,
    onReauthorize: () -> Unit,
    onUseDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_recovery_dialog_title)) },
        text = {
            Text(
                text = stringResource(
                    when (message) {
                        DownloadPathStateMachine.RecoveryMessage.PERMISSION ->
                            R.string.download_recovery_message_permission

                        DownloadPathStateMachine.RecoveryMessage.MISSING_DIRECTORY ->
                            R.string.download_recovery_message_missing_dir
                    }
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onReauthorize) {
                Text(text = stringResource(R.string.download_recovery_action_reauthorize))
            }
        },
        dismissButton = {
            // 基线是「重新授权 / 切回默认路径 / 取消」三按钮；dismiss 槽位放两枚按钮保持三按钮语义。
            Row {
                TextButton(onClick = onUseDefault) {
                    Text(text = stringResource(R.string.download_recovery_action_use_default))
                }
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.download_cancel))
                }
            }
        },
    )
}

@Composable
private fun InsufficientSpaceDialog(
    requiredBytes: Long,
    availableBytes: Long,
    onChangePath: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val required = remember(requiredBytes) {
        Formatter.formatShortFileSize(context, requiredBytes.coerceAtLeast(0L))
    }
    val available = remember(availableBytes) {
        Formatter.formatShortFileSize(context, availableBytes.coerceAtLeast(0L))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_insufficient_space_title)) },
        text = {
            Text(
                text = stringResource(
                    R.string.download_insufficient_space_message,
                    required,
                    available,
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onChangePath) {
                Text(text = stringResource(R.string.download_insufficient_space_change_path))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.download_cancel))
            }
        },
    )
}

private fun DownloadPathToast.messageRes(): Int = when (this) {
    DownloadPathToast.PERMISSION_DENIED -> R.string.download_storage_permission_denied
    DownloadPathToast.CUSTOM_PATH_NOT_AUTHORIZED -> R.string.download_custom_path_not_authorized
    DownloadPathToast.CUSTOM_PATH_NOT_WRITABLE -> R.string.download_custom_path_not_writable
    DownloadPathToast.SELECTION_CANCELED -> R.string.download_custom_path_canceled
    DownloadPathToast.PICKER_UNAVAILABLE -> R.string.download_custom_path_picker_unavailable
}

/** API 26+ 的目录选择器初始定位（与旧 `DownloadPathController.resolveInitialTreeUri` 同语义）。 */
private fun initialDocumentUri(activeTreeUri: String?): Uri? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        return null
    }
    val raw = activeTreeUri ?: return null
    return runCatching {
        val treeUri = Uri.parse(raw)
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
    }.getOrElse {
        runCatching { Uri.parse(raw) }.getOrNull()
    }
}

private fun appSettingsIntent(context: Context): Intent = Intent(
    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    Uri.fromParts("package", context.packageName, null),
)

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) {
            return current
        }
        current = current.baseContext
    }
    return current as? Activity
}

/** 接口绑定（SingletonComponent）：与页面 / Activity 生命周期无关。 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class DownloadPathUiModule {

    @Binds
    @Singleton
    abstract fun bindDownloadPathGateway(impl: AndroidDownloadPathGateway): DownloadPathGateway
}
