package me.sunzheng.mana.download.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.DownloadSpacePolicy
import me.sunzheng.mana.download.storage.InsufficientStorageException
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StorageIssueReason
import me.sunzheng.mana.download.storage.StoragePermissionGate
import me.sunzheng.mana.download.storage.StoragePermissionOrUnavailableException
import java.lang.ref.WeakReference

/**
 * 生命周期安全的下载路径配置与异常自愈 UI 协调器(架构设计文档 section 2.2 & 4.1 / T5).
 *
 * 职责:
 * 1. 统一托管 API 23..29 运行时存储权限请求与 SAF OpenDocumentTree 目录选择器;
 * 2. 提供路径配置单选弹窗(默认应用专属目录 / 自定义 SAF 目录);
 * 3. 在发起或恢复下载前执行存储健康度与含跨根迁入量的空间预检, 异常时拉起自愈弹窗
 *    (重新授权 / 切回默认路径并复检空间继续 / 更改下载路径), 严禁静态持有 Context/Activity/View.
 */
class DownloadPathController private constructor(
    private val host: Host,
    private val repository: DownloadRepository,
    private val permissionGate: StoragePermissionGate,
    private val onPathUpdated: (() -> Unit)?
) {
    constructor(
        activity: AppCompatActivity,
        repository: DownloadRepository,
        permissionGate: StoragePermissionGate,
        onPathUpdated: (() -> Unit)? = null
    ) : this(ActivityHost(activity), repository, permissionGate, onPathUpdated)

    constructor(
        fragment: Fragment,
        repository: DownloadRepository,
        permissionGate: StoragePermissionGate,
        onPathUpdated: (() -> Unit)? = null
    ) : this(FragmentHost(fragment), repository, permissionGate, onPathUpdated)

    private data class PendingPrecheck(
        val tasksToStart: List<DownloadTaskEntity>,
        val onProceed: () -> Unit
    )

    /** 下载路径选择/异常自愈的唯一判定核心；Android 侧只负责执行它给出的 Decision。 */
    private val stateMachine = DownloadPathStateMachine()

    /** 目录选择成功后需要续跑的下载预检（路径配置对话框直接打开时为 null）。 */
    private var pendingPrecheck: PendingPrecheck? = null

    private var activeDialog: AlertDialog? = null
    private var activeJob: Job? = null

    private val permissionLauncher: ActivityResultLauncher<Array<String>> =
        host.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            onRuntimePermissionsResult(results)
        }

    private val documentTreeLauncher: ActivityResultLauncher<Uri?> =
        host.registerForActivityResult(PersistableOpenDocumentTreeContract()) { treeUri ->
            onDocumentTreeSelected(treeUri)
        }

    private val appSettingsLauncher: ActivityResultLauncher<Intent> =
        host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            onReturnedFromAppSettings()
        }

    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            activeJob?.cancel()
            activeJob = null
            dismissActiveDialog()
            pendingPrecheck = null
            stateMachine.cancelSelection()
            owner.lifecycle.removeObserver(this)
        }
    }

    init {
        host.lifecycle.addObserver(lifecycleObserver)
    }

    /**
     * 展示下载保存路径单选弹窗(默认路径 / 自定义 SAF 目录).
     */
    fun showPathConfigDialog() {
        val context = host.contextOrNull() ?: return
        val items = arrayOf(
            context.getString(R.string.download_path_option_default),
            context.getString(R.string.download_path_option_custom)
        )
        val checkedItem = if (repository.getPathConfig().isCustomSaf) 1 else 0
        showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.download_path_dialog_title)
                .setSingleChoiceItems(items, checkedItem) { dialog, which ->
                    dialog.dismiss()
                    when (which) {
                        0 -> resetToDefaultAndNotify(precheck = null)
                        1 -> beginCustomFolderSelection(precheck = null)
                    }
                }
                .setNegativeButton(R.string.download_cancel, null)
                .create()
        )
    }

    /**
     * 展示存储异常自愈弹窗(供下载管理页告警栏 "处理" 按钮直接呼起).
     */
    fun showStorageRecoveryDialog(health: StorageHealth.Invalid) {
        showRecoveryDialogInternal(health, pendingPrecheck = null)
    }

    /**
     * 单任务下载/恢复前预检便捷重载.
     */
    fun runWithPrecheck(
        task: DownloadTaskEntity?,
        onProceed: () -> Unit
    ) {
        runWithPrecheck(listOfNotNull(task), onProceed)
    }

    /**
     * 发起或恢复下载前的存储健康度与空间水位预检(架构设计文档 section 4.1 & 5.1).
     *
     * - 存储异常: 弹出三按钮自愈对话框(重新授权 / 切回默认路径 / 取消), 切换成功后重新进入本预检复检空间再继续;
     * - 存储就绪: 核算跨存储根迁入量 migrationBytes + 已知剩余量 + 同根活跃同伴剩余量, 不足时弹窗引导更改路径;
     * - 预检通过: 在主线程回调 [onProceed].
     */
    fun runWithPrecheck(
        tasksToStart: List<DownloadTaskEntity> = emptyList(),
        onProceed: () -> Unit
    ) {
        if (!host.isAlive()) {
            return
        }
        val scope = host.lifecycleScopeOrNull() ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            executePrecheck(tasksToStart, onProceed)
        }
    }

    private suspend fun executePrecheck(
        tasksToStart: List<DownloadTaskEntity>,
        onProceed: () -> Unit
    ) {
        val health = repository.inspectStorageHealth()
        if (!host.isAlive()) {
            return
        }
        when (health) {
            is StorageHealth.Invalid -> {
                showRecoveryDialogInternal(
                    health = health,
                    pendingPrecheck = PendingPrecheck(tasksToStart, onProceed)
                )
            }

            is StorageHealth.Ready -> {
                val migrationBytes = tasksToStart
                    .filter { task ->
                        !task.tempFilePath.isNullOrBlank() &&
                            task.downloadedBytes > 0L &&
                            task.storageRootUri != health.rootUri
                    }
                    .sumOf { task -> task.downloadedBytes.coerceAtLeast(0L) }
                val knownRemainingBytes = tasksToStart
                    .filter { task -> task.totalBytes > 0L }
                    .sumOf { task ->
                        (task.totalBytes - task.downloadedBytes.coerceAtLeast(0L))
                            .coerceAtLeast(0L)
                    }
                val peersRemaining = repository.queryActivePeersRemainingBytes(
                    storageRootUri = health.rootUri,
                    excludeEpisodeId = tasksToStart.singleOrNull()?.episodeId
                )
                if (!host.isAlive()) {
                    return
                }
                when (
                    val decision = DownloadPathStateMachine.decidePrecheck(
                        availableBytes = health.availableBytes,
                        knownRemainingBytes = knownRemainingBytes,
                        activePeersRemainingBytes = peersRemaining,
                        migrationBytes = migrationBytes,
                    )
                ) {
                    DownloadPathStateMachine.PrecheckDecision.Proceed -> {
                        if (host.isAlive()) {
                            onProceed()
                        }
                    }

                    is DownloadPathStateMachine.PrecheckDecision.InsufficientSpace ->
                        showInsufficientSpaceDialog(
                            InsufficientStorageException(
                                requiredBytes = decision.requiredBytes,
                                availableBytes = decision.availableBytes,
                            )
                        )
                }
            }
        }
    }

    // ------------------------------------------------------------------ 权限与目录选择流程

    private fun beginCustomFolderSelection(precheck: PendingPrecheck?) {
        if (!host.isAlive()) {
            return
        }
        pendingPrecheck = precheck
        handleDecision(
            stateMachine.beginSelection(
                requiresRuntimePermission = permissionGate.requiresLegacyRuntimeStoragePermission(),
                hasRuntimePermission = permissionGate.hasLegacyRuntimeStoragePermissions(),
            )
        )
    }

    private fun onRuntimePermissionsResult(results: Map<String, Boolean>) {
        if (!host.isAlive()) {
            pendingPrecheck = null
            stateMachine.cancelSelection()
            return
        }
        val permissions = permissionGate.legacyRuntimeStoragePermissions()
        val allGranted = permissionGate.hasLegacyRuntimeStoragePermissions() ||
            (results.isNotEmpty() && permissions.all { permission -> results[permission] == true })
        val permanentlyDenied = !allGranted && permissions.any { permission ->
            results[permission] != true && !host.shouldShowRequestPermissionRationale(permission)
        }
        handleDecision(stateMachine.onRuntimePermissionResult(allGranted, permanentlyDenied))
    }

    private fun onReturnedFromAppSettings() {
        if (!host.isAlive()) {
            pendingPrecheck = null
            stateMachine.cancelSelection()
            return
        }
        handleDecision(stateMachine.onSettingsReturned(permissionGate.hasLegacyRuntimeStoragePermissions()))
    }

    private fun launchDocumentTreePicker() {
        val initialUri = resolveInitialTreeUri()
        try {
            documentTreeLauncher.launch(initialUri)
        } catch (_: ActivityNotFoundException) {
            stateMachine.cancelSelection()
            pendingPrecheck = null
            showToast(R.string.download_custom_path_picker_unavailable)
        }
    }

    private fun resolveInitialTreeUri(): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return null
        }
        val activeUriStr = repository.getPathConfig().activeStorageRootUri ?: return null
        return runCatching {
            val treeUri = Uri.parse(activeUriStr)
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        }.getOrElse {
            runCatching { Uri.parse(activeUriStr) }.getOrNull()
        }
    }

    private fun onDocumentTreeSelected(treeUri: Uri?) {
        if (!host.isAlive()) {
            pendingPrecheck = null
            stateMachine.cancelSelection()
            return
        }
        if (treeUri == null) {
            handleDecision(stateMachine.onDirectoryPicked(false))
            return
        }
        if (stateMachine.onDirectoryPicked(true) == DownloadPathStateMachine.Decision.Ignored) {
            // 非「等待目录」阶段（重复回调等），不重复提交路径。
            return
        }
        val scope = host.lifecycleScopeOrNull() ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            val error = repository.selectCustomSafPath(treeUri).exceptionOrNull()
            if (!host.isAlive()) {
                return@launch
            }
            handleDecision(
                stateMachine.onPathApplyResult(
                    error?.let { DownloadPathStateMachine.pathApplyError(it) }
                )
            )
        }
    }

    private fun resetToDefaultAndNotify(precheck: PendingPrecheck?) {
        if (!host.isAlive()) {
            return
        }
        val scope = host.lifecycleScopeOrNull() ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            repository.resetToDefaultPath()
            if (!host.isAlive()) {
                return@launch
            }
            onPathUpdated?.invoke()
            if (precheck != null) {
                executePrecheck(precheck.tasksToStart, precheck.onProceed)
            }
        }
    }

    // ------------------------------------------------------------------ 弹窗渲染

    private fun showPermissionSettingsDialog() {
        val context = host.contextOrNull() ?: return
        showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.download_storage_permission_settings_title)
                .setMessage(R.string.download_storage_permission_settings_message)
                .setPositiveButton(R.string.download_storage_permission_go_settings) { _, _ ->
                    handleDecision(stateMachine.beginAppSettings())
                }
                .setNegativeButton(R.string.download_cancel) { _, _ ->
                    pendingPrecheck = null
                    stateMachine.cancelSelection()
                }
                .setOnCancelListener {
                    pendingPrecheck = null
                    stateMachine.cancelSelection()
                }
                .create()
        )
    }

    private fun launchAppSettings() {
        val context = host.contextOrNull() ?: return
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
        try {
            appSettingsLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pendingPrecheck = null
            stateMachine.cancelSelection()
            showToast(R.string.download_storage_permission_denied)
        }
    }

    private fun showRecoveryDialogInternal(
        health: StorageHealth.Invalid,
        pendingPrecheck: PendingPrecheck?
    ) {
        val context = host.contextOrNull() ?: return
        val messageRes = when (DownloadPathStateMachine.recoveryMessage(health)) {
            DownloadPathStateMachine.RecoveryMessage.PERMISSION ->
                R.string.download_recovery_message_permission

            DownloadPathStateMachine.RecoveryMessage.MISSING_DIRECTORY ->
                R.string.download_recovery_message_missing_dir
        }
        showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.download_recovery_dialog_title)
                .setMessage(messageRes)
                .setPositiveButton(R.string.download_recovery_action_reauthorize) { _, _ ->
                    beginCustomFolderSelection(pendingPrecheck)
                }
                .setNeutralButton(R.string.download_recovery_action_use_default) { _, _ ->
                    resetToDefaultAndNotify(pendingPrecheck)
                }
                .setNegativeButton(R.string.download_cancel, null)
                .create()
        )
    }

    private fun showInsufficientSpaceDialog(error: InsufficientStorageException) {
        val context = host.contextOrNull() ?: return
        val requiredText = Formatter.formatShortFileSize(context, error.requiredBytes.coerceAtLeast(0L))
        val availableText = Formatter.formatShortFileSize(context, error.availableBytes.coerceAtLeast(0L))
        val message = context.getString(
            R.string.download_insufficient_space_message,
            requiredText,
            availableText
        )
        showDialog(
            AlertDialog.Builder(context)
                .setTitle(R.string.download_insufficient_space_title)
                .setMessage(message)
                .setPositiveButton(R.string.download_insufficient_space_change_path) { _, _ ->
                    showPathConfigDialog()
                }
                .setNegativeButton(R.string.download_cancel, null)
                .create()
        )
    }

    // ------------------------------------------------------------------ 状态机 Decision 执行

    /**
     * 把纯状态机给出的 [DownloadPathStateMachine.Decision] 翻译成 Android 侧副作用。
     *
     * 所有分支判定都在状态机里，本方法只做「申请权限 / 拉起选择器 / 弹框 / 提示」这类宿主动作，
     * 与 Compose 侧 `ui/download/DownloadPathUi` 共用同一份状态机。
     */
    private fun handleDecision(decision: DownloadPathStateMachine.Decision) {
        when (decision) {
            DownloadPathStateMachine.Decision.RequestRuntimePermission ->
                permissionLauncher.launch(permissionGate.legacyRuntimeStoragePermissions())

            DownloadPathStateMachine.Decision.LaunchDirectoryPicker -> launchDocumentTreePicker()

            DownloadPathStateMachine.Decision.OpenAppSettings -> launchAppSettings()

            DownloadPathStateMachine.Decision.ShowPermissionSettingsDialog ->
                showPermissionSettingsDialog()

            DownloadPathStateMachine.Decision.ShowPermissionDenied -> {
                pendingPrecheck = null
                showToast(R.string.download_storage_permission_denied)
            }

            DownloadPathStateMachine.Decision.ShowSelectionCanceled -> {
                pendingPrecheck = null
                showToast(R.string.download_custom_path_canceled)
            }

            DownloadPathStateMachine.Decision.ShowPickerUnavailable -> {
                pendingPrecheck = null
                showToast(R.string.download_custom_path_picker_unavailable)
            }

            is DownloadPathStateMachine.Decision.ShowPathApplyError -> {
                pendingPrecheck = null
                showToast(decision.error.messageRes())
            }

            DownloadPathStateMachine.Decision.Applied -> {
                onPathUpdated?.invoke()
                val precheck = pendingPrecheck
                pendingPrecheck = null
                val scope = if (precheck != null) host.lifecycleScopeOrNull() else null
                if (precheck != null && scope != null) {
                    scope.launch { executePrecheck(precheck.tasksToStart, precheck.onProceed) }
                }
            }

            // ApplyDirectory 由 onDocumentTreeSelected 直接发起异步提交，Ignored 无需动作。
            DownloadPathStateMachine.Decision.ApplyDirectory,
            DownloadPathStateMachine.Decision.Ignored -> Unit
        }
    }

    private fun DownloadPathStateMachine.PathApplyError.messageRes(): Int = when (this) {
        DownloadPathStateMachine.PathApplyError.PERMISSION_DENIED ->
            R.string.download_storage_permission_denied

        DownloadPathStateMachine.PathApplyError.SAF_PERMISSION_REVOKED ->
            R.string.download_custom_path_not_authorized

        DownloadPathStateMachine.PathApplyError.NOT_WRITABLE,
        DownloadPathStateMachine.PathApplyError.UNKNOWN ->
            R.string.download_custom_path_not_writable
    }

    private fun showDialog(dialog: AlertDialog) {
        if (!host.isAlive()) {
            return
        }
        dismissActiveDialog()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
        }
        dialog.show()
    }

    private fun dismissActiveDialog() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun showToast(messageRes: Int) {
        val context = host.contextOrNull() ?: return
        Toast.makeText(context, messageRes, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ 宿主抽象(无静态引用)

    private interface Host {
        val lifecycle: Lifecycle
        fun isAlive(): Boolean
        fun contextOrNull(): Context?
        fun lifecycleScopeOrNull(): LifecycleCoroutineScope?
        fun shouldShowRequestPermissionRationale(permission: String): Boolean
        fun <I, O> registerForActivityResult(
            contract: ActivityResultContract<I, O>,
            callback: (O) -> Unit
        ): ActivityResultLauncher<I>
    }

    private class ActivityHost(activity: AppCompatActivity) : Host {
        private val ref = WeakReference(activity)

        override val lifecycle: Lifecycle
            get() = ref.get()?.lifecycle
                ?: throw IllegalStateException("Host Activity has been garbage collected")

        override fun isAlive(): Boolean {
            val activity = ref.get() ?: return false
            return !activity.isFinishing && !activity.isDestroyed
        }

        override fun contextOrNull(): Context? = ref.get()?.takeIf { isAlive() }

        override fun lifecycleScopeOrNull(): LifecycleCoroutineScope? =
            ref.get()?.takeIf { isAlive() }?.lifecycleScope

        override fun shouldShowRequestPermissionRationale(permission: String): Boolean {
            val activity = ref.get() ?: return false
            return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        }

        override fun <I, O> registerForActivityResult(
            contract: ActivityResultContract<I, O>,
            callback: (O) -> Unit
        ): ActivityResultLauncher<I> {
            val activity = ref.get()
                ?: throw IllegalStateException("Host Activity is unavailable")
            return activity.registerForActivityResult(contract) { result -> callback(result) }
        }
    }

    private class FragmentHost(fragment: Fragment) : Host {
        private val ref = WeakReference(fragment)

        override val lifecycle: Lifecycle
            get() = ref.get()?.lifecycle
                ?: throw IllegalStateException("Host Fragment has been garbage collected")

        override fun isAlive(): Boolean {
            val fragment = ref.get() ?: return false
            val hostActivity = fragment.activity
            return fragment.isAdded &&
                fragment.context != null &&
                hostActivity != null &&
                !hostActivity.isFinishing &&
                !hostActivity.isDestroyed
        }

        override fun contextOrNull(): Context? = ref.get()?.takeIf { isAlive() }?.context

        override fun lifecycleScopeOrNull(): LifecycleCoroutineScope? =
            ref.get()?.takeIf { isAlive() }?.lifecycleScope

        override fun shouldShowRequestPermissionRationale(permission: String): Boolean {
            val fragment = ref.get()?.takeIf { isAlive() } ?: return false
            return fragment.shouldShowRequestPermissionRationale(permission)
        }

        override fun <I, O> registerForActivityResult(
            contract: ActivityResultContract<I, O>,
            callback: (O) -> Unit
        ): ActivityResultLauncher<I> {
            val fragment = ref.get()
                ?: throw IllegalStateException("Host Fragment is unavailable")
            return fragment.registerForActivityResult(contract) { result -> callback(result) }
        }
    }

    companion object {
        private const val UNKNOWN_SPACE_PLACEHOLDER = "--"

        fun isPermissionIssue(reason: StorageIssueReason): Boolean =
            DownloadPathStateMachine.isPermissionIssue(reason)

        fun isLowSpace(health: StorageHealth.Ready): Boolean =
            health.availableBytes in 0L until DownloadSpacePolicy.MIN_PREFLIGHT_FREE_BYTES

        fun formatAvailableSpace(context: Context, availableBytes: Long): String =
            if (availableBytes >= 0L) {
                Formatter.formatShortFileSize(context, availableBytes)
            } else {
                UNKNOWN_SPACE_PLACEHOLDER
            }

        fun resolveDisplayLabel(context: Context, health: StorageHealth): String =
            health.displayLabel.takeIf { it.isNotBlank() }
                ?: context.getString(
                    if (health.isCustomSaf) {
                        R.string.download_path_option_custom
                    } else {
                        R.string.download_path_option_default
                    }
                )

        fun formatSettingsSummary(context: Context, health: StorageHealth): String =
            when (health) {
                is StorageHealth.Ready -> {
                    val available = formatAvailableSpace(context, health.availableBytes)
                    if (health.isCustomSaf) {
                        context.getString(
                            R.string.download_path_summary_custom,
                            resolveDisplayLabel(context, health),
                            available
                        )
                    } else {
                        context.getString(R.string.download_path_summary_default, available)
                    }
                }

                is StorageHealth.Invalid -> {
                    context.getString(
                        R.string.download_path_summary_invalid,
                        resolveDisplayLabel(context, health)
                    )
                }
            }
    }
}

/**
 * 可持久化的 SAF 目录选择契约（旧 `DownloadPathController` 私有实现提升为顶层，供 Compose 复用）。
 *
 * 必须带 `READ|WRITE|PERSISTABLE|PREFIX` 四个 flag，并在 API 26+ 带上初始目录，
 * 否则选择结果拿不到跨进程持久授权或每次都要重新定位。
 */
internal class PersistableOpenDocumentTreeContract : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent {
        return super.createIntent(context, input).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && input != null) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, input)
            }
        }
    }
}

/**
 * 下载路径选择与存储异常处置的**宿主无关状态机**（零 `android.*` 依赖）。
 *
 * 由 [DownloadPathController]（旧的 View 宿主）与 `ui/download/DownloadPathUi`（Compose 宿主）
 * 共用：两边只负责执行 [Decision] 对应的系统调用，**所有分支判定只在这里发生**，
 * 因此「不可写 / 空间不足 / 完整性校验失败」三类异常的处置可被纯 JVM 单测直接覆盖。
 */
internal class DownloadPathStateMachine {

    /** 目录选择流程的阶段。 */
    enum class Stage { IDLE, AWAITING_PERMISSION, AWAITING_DIRECTORY, AWAITING_SETTINGS, APPLYING }

    /** 状态机对外下达的动作。 */
    sealed interface Decision {
        data object RequestRuntimePermission : Decision
        data object LaunchDirectoryPicker : Decision
        data object OpenAppSettings : Decision
        data object ShowPermissionSettingsDialog : Decision
        data object ShowPermissionDenied : Decision
        data object ShowSelectionCanceled : Decision
        data object ShowPickerUnavailable : Decision
        data object ApplyDirectory : Decision
        data object Applied : Decision
        data object Ignored : Decision

        data class ShowPathApplyError(val error: PathApplyError) : Decision
    }

    /** 提交自定义目录失败的归类，与旧实现的文案映射一一对应。 */
    enum class PathApplyError { PERMISSION_DENIED, SAF_PERMISSION_REVOKED, NOT_WRITABLE, UNKNOWN }

    /** 存储异常自愈对话框的两种文案。 */
    enum class RecoveryMessage { PERMISSION, MISSING_DIRECTORY }

    /** 存储水位预检结论。 */
    sealed interface PrecheckDecision {
        data object Proceed : PrecheckDecision

        data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) :
            PrecheckDecision
    }

    /** 已完成文件完整性校验失败的两类结果（存储不可达不算完整性失败）。 */
    enum class IntegrityIssue { FILE_DELETED, FILE_MODIFIED }

    var stage: Stage = Stage.IDLE
        private set

    /** 开始一次「选择自定义目录」流程：API 23–29 先申请运行时存储权限，其余直接拉起目录选择器。 */
    fun beginSelection(
        requiresRuntimePermission: Boolean,
        hasRuntimePermission: Boolean,
    ): Decision {
        if (requiresRuntimePermission && !hasRuntimePermission) {
            stage = Stage.AWAITING_PERMISSION
            return Decision.RequestRuntimePermission
        }
        stage = Stage.AWAITING_DIRECTORY
        return Decision.LaunchDirectoryPicker
    }

    fun onRuntimePermissionResult(allGranted: Boolean, permanentlyDenied: Boolean): Decision {
        if (stage != Stage.AWAITING_PERMISSION) {
            return Decision.Ignored
        }
        if (allGranted) {
            stage = Stage.AWAITING_DIRECTORY
            return Decision.LaunchDirectoryPicker
        }
        stage = Stage.IDLE
        return if (permanentlyDenied) {
            Decision.ShowPermissionSettingsDialog
        } else {
            Decision.ShowPermissionDenied
        }
    }

    /** 权限设置对话框点「前往设置」：把阶段推进到等待系统设置返回。 */
    fun beginAppSettings(): Decision {
        if (stage != Stage.IDLE) {
            return Decision.Ignored
        }
        stage = Stage.AWAITING_SETTINGS
        return Decision.OpenAppSettings
    }

    fun onSettingsReturned(granted: Boolean): Decision {
        if (stage != Stage.AWAITING_SETTINGS) {
            return Decision.Ignored
        }
        if (granted) {
            stage = Stage.AWAITING_DIRECTORY
            return Decision.LaunchDirectoryPicker
        }
        stage = Stage.IDLE
        return Decision.ShowPermissionDenied
    }

    fun onDirectoryPicked(picked: Boolean): Decision {
        if (stage != Stage.AWAITING_DIRECTORY) {
            return Decision.Ignored
        }
        if (!picked) {
            stage = Stage.IDLE
            return Decision.ShowSelectionCanceled
        }
        stage = Stage.APPLYING
        return Decision.ApplyDirectory
    }

    fun onPathApplyResult(error: PathApplyError?): Decision {
        if (stage != Stage.APPLYING) {
            return Decision.Ignored
        }
        stage = Stage.IDLE
        return if (error == null) Decision.Applied else Decision.ShowPathApplyError(error)
    }

    /** 流程被取消（宿主销毁 / 拉起选择器失败）。 */
    fun cancelSelection() {
        stage = Stage.IDLE
    }

    companion object {

        /** 权限类异常（重新授权）还是目录缺失类异常（重选 / 切回默认）。 */
        fun recoveryMessage(health: StorageHealth.Invalid): RecoveryMessage =
            if (isPermissionIssue(health.reason)) {
                RecoveryMessage.PERMISSION
            } else {
                RecoveryMessage.MISSING_DIRECTORY
            }

        fun isPermissionIssue(reason: StorageIssueReason): Boolean =
            reason == StorageIssueReason.RUNTIME_PERMISSION_DENIED ||
                reason == StorageIssueReason.SAF_PERMISSION_REVOKED

        /**
         * 存储水位预检：判定复用 [DownloadSpacePolicy.checkPreflight]，**不重写策略语义**。
         */
        fun decidePrecheck(
            availableBytes: Long,
            knownRemainingBytes: Long,
            activePeersRemainingBytes: Long,
            migrationBytes: Long = 0L,
        ): PrecheckDecision =
            try {
                DownloadSpacePolicy.checkPreflight(
                    availableBytes = availableBytes,
                    knownRemainingBytes = knownRemainingBytes,
                    activePeersRemainingBytes = activePeersRemainingBytes,
                    migrationBytes = migrationBytes,
                )
                PrecheckDecision.Proceed
            } catch (error: InsufficientStorageException) {
                PrecheckDecision.InsufficientSpace(
                    requiredBytes = error.requiredBytes,
                    availableBytes = error.availableBytes,
                )
            }

        /** 提交自定义目录的异常归类（文案映射见 `DownloadPathController` / `DownloadPathUi`）。 */
        fun pathApplyError(error: Throwable): PathApplyError =
            when (error) {
                is StoragePermissionOrUnavailableException -> when (error.reason) {
                    StorageIssueReason.RUNTIME_PERMISSION_DENIED -> PathApplyError.PERMISSION_DENIED
                    StorageIssueReason.SAF_PERMISSION_REVOKED -> PathApplyError.SAF_PERMISSION_REVOKED
                    StorageIssueReason.NOT_WRITABLE,
                    StorageIssueReason.DIRECTORY_MISSING,
                    StorageIssueReason.MEDIA_UNMOUNTED -> PathApplyError.NOT_WRITABLE
                }

                else -> PathApplyError.UNKNOWN
            }

        /** 完整性校验失败归类：`Valid` 与「存储暂不可达」不归为完整性失败。 */
        fun integrityIssue(verification: CompletedFileVerification): IntegrityIssue? =
            when (verification) {
                is CompletedFileVerification.Valid,
                is CompletedFileVerification.StorageUnavailable -> null

                CompletedFileVerification.DeletedExternally -> IntegrityIssue.FILE_DELETED
                CompletedFileVerification.ModifiedExternally -> IntegrityIssue.FILE_MODIFIED
            }
    }
}
