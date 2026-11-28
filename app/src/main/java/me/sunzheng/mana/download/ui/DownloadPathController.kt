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

    private data class PendingSelectionFlow(
        val pendingPrecheck: PendingPrecheck?
    )

    private var pendingSelectionFlow: PendingSelectionFlow? = null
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
            pendingSelectionFlow = null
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
                        0 -> resetToDefaultAndNotify(pendingPrecheck = null)
                        1 -> beginCustomFolderSelection(pendingPrecheck = null)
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
                try {
                    DownloadSpacePolicy.checkPreflight(
                        availableBytes = health.availableBytes,
                        knownRemainingBytes = knownRemainingBytes,
                        activePeersRemainingBytes = peersRemaining,
                        migrationBytes = migrationBytes
                    )
                } catch (e: InsufficientStorageException) {
                    showInsufficientSpaceDialog(e)
                    return
                }
                if (host.isAlive()) {
                    onProceed()
                }
            }
        }
    }

    // ------------------------------------------------------------------ 权限与目录选择流程

    private fun beginCustomFolderSelection(pendingPrecheck: PendingPrecheck?) {
        if (!host.isAlive()) {
            return
        }
        pendingSelectionFlow = PendingSelectionFlow(pendingPrecheck)
        if (permissionGate.requiresLegacyRuntimeStoragePermission() &&
            !permissionGate.hasLegacyRuntimeStoragePermissions()
        ) {
            permissionLauncher.launch(permissionGate.legacyRuntimeStoragePermissions())
            return
        }
        launchDocumentTreePicker()
    }

    private fun onRuntimePermissionsResult(results: Map<String, Boolean>) {
        if (!host.isAlive()) {
            pendingSelectionFlow = null
            return
        }
        val permissions = permissionGate.legacyRuntimeStoragePermissions()
        val allGranted = permissionGate.hasLegacyRuntimeStoragePermissions() ||
            (results.isNotEmpty() && permissions.all { permission -> results[permission] == true })
        if (allGranted) {
            launchDocumentTreePicker()
            return
        }
        val permanentlyDenied = permissions.any { permission ->
            results[permission] != true && !host.shouldShowRequestPermissionRationale(permission)
        }
        if (permanentlyDenied) {
            showPermissionSettingsDialog()
        } else {
            pendingSelectionFlow = null
            showToast(R.string.download_storage_permission_denied)
        }
    }

    private fun onReturnedFromAppSettings() {
        val flow = pendingSelectionFlow ?: return
        if (!host.isAlive()) {
            pendingSelectionFlow = null
            return
        }
        if (permissionGate.hasLegacyRuntimeStoragePermissions()) {
            pendingSelectionFlow = flow
            launchDocumentTreePicker()
        } else {
            pendingSelectionFlow = null
            showToast(R.string.download_storage_permission_denied)
        }
    }

    private fun launchDocumentTreePicker() {
        val initialUri = resolveInitialTreeUri()
        try {
            documentTreeLauncher.launch(initialUri)
        } catch (_: ActivityNotFoundException) {
            pendingSelectionFlow = null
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
        val flow = pendingSelectionFlow
        pendingSelectionFlow = null
        if (!host.isAlive()) {
            return
        }
        if (treeUri == null) {
            showToast(R.string.download_custom_path_canceled)
            return
        }
        val scope = host.lifecycleScopeOrNull() ?: return
        activeJob?.cancel()
        activeJob = scope.launch {
            val result = repository.selectCustomSafPath(treeUri)
            if (!host.isAlive()) {
                return@launch
            }
            result.onSuccess {
                onPathUpdated?.invoke()
                val precheck = flow?.pendingPrecheck
                if (precheck != null) {
                    executePrecheck(precheck.tasksToStart, precheck.onProceed)
                }
            }.onFailure { error ->
                val messageRes = when (error) {
                    is StoragePermissionOrUnavailableException -> when (error.reason) {
                        StorageIssueReason.RUNTIME_PERMISSION_DENIED ->
                            R.string.download_storage_permission_denied

                        StorageIssueReason.SAF_PERMISSION_REVOKED ->
                            R.string.download_custom_path_not_authorized

                        StorageIssueReason.NOT_WRITABLE,
                        StorageIssueReason.DIRECTORY_MISSING,
                        StorageIssueReason.MEDIA_UNMOUNTED ->
                            R.string.download_custom_path_not_writable
                    }

                    else -> R.string.download_custom_path_not_writable
                }
                showToast(messageRes)
            }
        }
    }

    private fun resetToDefaultAndNotify(pendingPrecheck: PendingPrecheck?) {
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
            if (pendingPrecheck != null) {
                executePrecheck(pendingPrecheck.tasksToStart, pendingPrecheck.onProceed)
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
                    launchAppSettings()
                }
                .setNegativeButton(R.string.download_cancel) { _, _ ->
                    pendingSelectionFlow = null
                }
                .setOnCancelListener {
                    pendingSelectionFlow = null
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
            pendingSelectionFlow = null
            showToast(R.string.download_storage_permission_denied)
        }
    }

    private fun showRecoveryDialogInternal(
        health: StorageHealth.Invalid,
        pendingPrecheck: PendingPrecheck?
    ) {
        val context = host.contextOrNull() ?: return
        val messageRes = if (isPermissionIssue(health.reason)) {
            R.string.download_recovery_message_permission
        } else {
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

    private class PersistableOpenDocumentTreeContract : ActivityResultContracts.OpenDocumentTree() {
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

    companion object {
        private const val UNKNOWN_SPACE_PLACEHOLDER = "--"

        fun isPermissionIssue(reason: StorageIssueReason): Boolean =
            reason == StorageIssueReason.RUNTIME_PERMISSION_DENIED ||
                reason == StorageIssueReason.SAF_PERMISSION_REVOKED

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
