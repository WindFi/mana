package me.sunzheng.mana.ui.download

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.ui.DownloadManagerUiState
import me.sunzheng.mana.download.ui.DownloadManagerViewModel
import me.sunzheng.mana.download.ui.DownloadPathController
import me.sunzheng.mana.download.ui.DownloadRecoveryFeedback
import me.sunzheng.mana.ui.bangumi.DetailBackIcon
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.ui.components.ManaStateViews

/** 下载管理页的仪器测试锚点。 */
object DownloadManagerTestTags {

    const val CONTENT = "mana-download-content"
    const val BACK = "mana-download-back"
    const val TASK_LIST = "mana-download-task-list"
    const val EMPTY = "mana-download-empty"

    const val STORAGE_BANNER = "mana-download-storage-banner"
    const val STORAGE_STATUS = "mana-download-storage-status"
    const val STORAGE_ACTION = "mana-download-storage-action"

    const val MENU = "mana-download-menu"
    const val MENU_CONCURRENCY = "mana-download-menu-concurrency"
    const val MENU_PATH = "mana-download-menu-path"
    const val MENU_START_ALL = "mana-download-menu-start-all"
    const val MENU_PAUSE_ALL = "mana-download-menu-pause-all"
    const val MENU_RECOVER_LOCAL = "mana-download-menu-recover-local"
    const val EMPTY_RECOVER_ACTION = "mana-download-empty-recover-action"

    const val CONCURRENCY_DIALOG = "mana-download-concurrency-dialog"
    const val DELETE_DIALOG = "mana-download-delete-dialog"
    const val DELETE_CONFIRM = "mana-download-delete-confirm"
    const val DELETE_CANCEL = "mana-download-delete-cancel"

    fun concurrencyOption(value: Int): String = "mana-download-concurrency-option-$value"
}

/**
 * 下载管理页的 Compose 宿主（保留 `DownloadManagerActivity` 作为 Activity 宿主，
 * 因此下载通知的 `PendingIntent` 契约不变）。
 *
 * 组合顺序：ViewModel 状态 → 纯展示的 [DownloadManagerContent] → 路径 / 权限对话框族。
 * 下载路径与权限判定全部复用 T3 的 `DownloadPathUi` / `DownloadPermissionUi`，不复制策略。
 */
@Composable
fun DownloadManagerScreen(
    viewModel: DownloadManagerViewModel,
    downloadPathGateway: DownloadPathGateway,
    onBack: () -> Unit,
    onPlay: (DownloadTaskRow) -> Unit,
    onOpenDetail: (DownloadTaskRow) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val downloadPathController = rememberDownloadPathController(
        gateway = downloadPathGateway,
        onPathUpdated = viewModel::refreshStorageHealth,
    )
    val notificationPermissionRequester =
        DownloadPermissionUi.rememberNotificationPermissionRequester()
    DownloadPathDialogHost(controller = downloadPathController)

    LaunchedEffect(state.recoveryFeedback) {
        val feedback = state.recoveryFeedback ?: return@LaunchedEffect
        when (feedback) {
            is DownloadRecoveryFeedback.StorageUnavailable ->
                downloadPathController.showRecoveryDialog(feedback.health)

            is DownloadRecoveryFeedback.Success -> {
                val message = when {
                    feedback.failedCount > 0 &&
                        feedback.recoveredCount == 0 &&
                        feedback.skippedWithoutMetaCount == 0 ->
                        resources.getString(
                            R.string.download_recover_result_write_failed,
                            feedback.failedCount,
                        )

                    feedback.failedCount > 0 ->
                        resources.getString(
                            R.string.download_recover_result_partial_failed,
                            feedback.recoveredCount,
                            feedback.failedCount,
                        )

                    feedback.recoveredCount > 0 && feedback.skippedWithoutMetaCount > 0 ->
                        resources.getString(
                            R.string.download_recover_result_partial,
                            feedback.recoveredCount,
                            feedback.skippedWithoutMetaCount,
                        )

                    feedback.recoveredCount > 0 ->
                        resources.getString(
                            R.string.download_recover_result_recovered,
                            feedback.recoveredCount,
                        )

                    feedback.skippedWithoutMetaCount > 0 ->
                        resources.getString(
                            R.string.download_recover_result_skipped_only,
                            feedback.skippedWithoutMetaCount,
                        )

                    else -> resources.getString(R.string.download_recover_result_none)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }

            is DownloadRecoveryFeedback.Failed -> {
                val message = resources.getString(
                    R.string.download_recover_result_failed,
                    feedback.message.orEmpty(),
                )
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        viewModel.consumeRecoveryFeedback()
    }

    // 回到前台重读偏好 / 重查存储 / 对账文件；与旧 Activity 的 onResume 语义一致。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResume()
    }
    // 通知权限与旧 `DownloadNotificationPermission.ensure` 同权限同语义（API 33+，非阻断）。
    LaunchedEffect(Unit) {
        notificationPermissionRequester()
    }

    var showConcurrencyDialog by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }

    fun toggleTask(row: DownloadTaskRow) {
        when (row.status) {
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING -> viewModel.toggle(row)

            DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                downloadPathController.runWithPrecheck(remainingBytes(row)) {
                    viewModel.toggle(row)
                }

            DownloadStatus.COMPLETED, DownloadStatus.NOT_STARTED -> Unit
        }
    }

    DownloadManagerContent(
        state = state,
        onBack = onBack,
        onToggle = ::toggleTask,
        onDelete = { row -> pendingDeleteId = row.episodeId.toString() },
        onPlay = onPlay,
        onOpenDetail = onOpenDetail,
        onStorageAction = { health ->
            when (health) {
                is StorageHealth.Invalid -> downloadPathController.showRecoveryDialog(health)
                is StorageHealth.Ready -> downloadPathController.showPathConfigDialog()
            }
        },
        onConcurrencyClick = { showConcurrencyDialog = true },
        onPathClick = downloadPathController::showPathConfigDialog,
        onStartAll = {
            downloadPathController.runWithPrecheck(viewModel.resumableRemainingBytes()) {
                viewModel.resumeAll()
            }
        },
        onPauseAll = viewModel::pauseAll,
        onRecoverClick = viewModel::recoverFromStorage,
    )

    if (showConcurrencyDialog) {
        DownloadConcurrencyDialog(
            current = state.maxConcurrency,
            onSelect = { value ->
                viewModel.setConcurrency(value)
                showConcurrencyDialog = false
            },
            onDismiss = { showConcurrencyDialog = false },
        )
    }

    val pendingDelete = pendingDeleteId?.let { id ->
        state.rows.firstOrNull { it.episodeId.toString() == id }
    }
    if (pendingDelete != null) {
        DownloadDeleteDialog(
            onConfirm = {
                viewModel.remove(pendingDelete)
                pendingDeleteId = null
            },
            onDismiss = { pendingDeleteId = null },
        )
    }
}

/**
 * 纯展示的下载管理页：不持有 ViewModel / Hilt，仪器测试可直接组合。
 *
 * 列表给出 `key`（`episodeId`）与 `contentType`；行内容用 [DownloadTaskRow] 的不可变字段投影，
 * 进度高频刷新时只有变化的行会重组。
 */
@Composable
internal fun DownloadManagerContent(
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
    var menuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag(DownloadManagerTestTags.CONTENT),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            ManaBrandTopAppBar(
                title = stringResource(R.string.title_download_manager),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag(DownloadManagerTestTags.BACK),
                    ) {
                        Icon(
                            imageVector = DetailBackIcon,
                            contentDescription = stringResource(R.string.compose_download_back),
                        )
                    }
                },
                primaryAction = {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.testTag(DownloadManagerTestTags.MENU),
                        ) {
                            Icon(
                                imageVector = DownloadMoreActionsIcon,
                                contentDescription = stringResource(
                                    R.string.compose_download_actions
                                ),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(
                                            R.string.download_concurrency_menu_title,
                                            state.maxConcurrency,
                                        )
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onConcurrencyClick()
                                },
                                modifier = Modifier.testTag(
                                    DownloadManagerTestTags.MENU_CONCURRENCY
                                ),
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_menu_path)) },
                                onClick = {
                                    menuExpanded = false
                                    onPathClick()
                                },
                                modifier = Modifier.testTag(DownloadManagerTestTags.MENU_PATH),
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_menu_start_all)) },
                                onClick = {
                                    menuExpanded = false
                                    onStartAll()
                                },
                                modifier = Modifier.testTag(
                                    DownloadManagerTestTags.MENU_START_ALL
                                ),
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.download_menu_pause_all)) },
                                onClick = {
                                    menuExpanded = false
                                    onPauseAll()
                                },
                                modifier = Modifier.testTag(
                                    DownloadManagerTestTags.MENU_PAUSE_ALL
                                ),
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (state.isRecovering) {
                                                R.string.download_recovering
                                            } else {
                                                R.string.download_menu_recover_local
                                            }
                                        )
                                    )
                                },
                                enabled = !state.isRecovering,
                                onClick = {
                                    menuExpanded = false
                                    onRecoverClick()
                                },
                                modifier = Modifier.testTag(
                                    DownloadManagerTestTags.MENU_RECOVER_LOCAL
                                ),
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            state.storageHealth?.let { health ->
                StorageBanner(health = health, onAction = { onStorageAction(health) })
            }
            Box(modifier = Modifier.fillMaxSize()) {
                if (!state.hasLoaded) {
                    // TC-115：下载管理首屏数据返回前与其它四个入口一致，用骨架屏而非空白列表。
                    ManaStateViews.Loading(rows = 4)
                } else if (state.rows.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.download_empty),
                            style = MaterialTheme.typography.bodyLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(DownloadManagerTestTags.EMPTY),
                        )
                        OutlinedButton(
                            onClick = onRecoverClick,
                            enabled = !state.isRecovering,
                            modifier = Modifier.testTag(
                                DownloadManagerTestTags.EMPTY_RECOVER_ACTION
                            ),
                        ) {
                            Text(
                                text = stringResource(
                                    if (state.isRecovering) {
                                        R.string.download_recovering
                                    } else {
                                        R.string.download_empty_recover_action
                                    }
                                ),
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(DownloadManagerTestTags.TASK_LIST),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(
                            items = state.rows,
                            key = { row -> row.episodeId },
                            contentType = { "download-task" },
                        ) { row ->
                            DownloadTaskItem(
                                row = row,
                                onToggle = onToggle,
                                onDelete = onDelete,
                                onPlay = onPlay,
                                onOpenDetail = onOpenDetail,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 存储状态条（对位旧 `activity_download_manager.xml` 的 banner 区）。 */
@Composable
private fun StorageBanner(health: StorageHealth, onAction: () -> Unit) {
    val context = LocalContext.current
    val isWarning = health is StorageHealth.Invalid ||
        (health is StorageHealth.Ready && DownloadPathController.isLowSpace(health))
    val message = when (health) {
        is StorageHealth.Invalid -> stringResource(
            if (DownloadPathController.isPermissionIssue(health.reason)) {
                R.string.download_storage_bar_warning_permission
            } else {
                R.string.download_storage_bar_warning_missing
            }
        )

        is StorageHealth.Ready -> {
            val available = DownloadPathController.formatAvailableSpace(
                context,
                health.availableBytes,
            )
            when {
                DownloadPathController.isLowSpace(health) -> stringResource(
                    R.string.download_storage_bar_warning_low_space,
                    available,
                )

                health.isCustomSaf -> stringResource(
                    R.string.download_storage_bar_custom,
                    DownloadPathController.resolveDisplayLabel(context, health),
                    available,
                )

                else -> stringResource(R.string.download_storage_bar_default, available)
            }
        }
    }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp)
                .testTag(DownloadManagerTestTags.STORAGE_BANNER),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (isWarning) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag(DownloadManagerTestTags.STORAGE_STATUS),
            )
            TextButton(
                onClick = onAction,
                modifier = Modifier.testTag(DownloadManagerTestTags.STORAGE_ACTION),
            ) {
                Text(
                    text = stringResource(
                        if (isWarning) {
                            R.string.download_storage_action_fix
                        } else {
                            R.string.download_storage_action_change
                        }
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        HorizontalDivider()
    }
}

/** 最大同时下载数对话框（1–5，与「我的」页、下载模块同一个真源）。 */
@Composable
internal fun DownloadConcurrencyDialog(
    current: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val entries = stringArrayResource(R.array.download_concurrency_entries)
    val values = stringArrayResource(R.array.download_concurrency_values)
    AlertDialog(
        modifier = Modifier.testTag(DownloadManagerTestTags.CONCURRENCY_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_concurrency_title)) },
        text = {
            Column {
                values.zip(entries).forEach { (value, label) ->
                    val option = value.toIntOrNull() ?: return@forEach
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(DownloadManagerTestTags.concurrencyOption(option))
                            .clickable { onSelect(option) }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = option == current,
                            onClick = { onSelect(option) },
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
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

/** 删除下载确认框（文案与旧 Activity 的 `AlertDialog` 逐字一致）。 */
@Composable
internal fun DownloadDeleteDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        modifier = Modifier.testTag(DownloadManagerTestTags.DELETE_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_delete_title)) },
        text = { Text(text = stringResource(R.string.download_delete_message)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(DownloadManagerTestTags.DELETE_CONFIRM),
            ) {
                Text(
                    text = stringResource(R.string.download_delete_confirm),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(DownloadManagerTestTags.DELETE_CANCEL),
            ) {
                Text(text = stringResource(R.string.download_cancel))
            }
        },
    )
}

private fun remainingBytes(row: DownloadTaskRow): Long =
    if (row.totalBytes <= 0L) {
        0L
    } else {
        (row.totalBytes - row.downloadedBytes).coerceAtLeast(0L)
    }

/** 顶栏「更多操作」图标（等价于旧 Toolbar 的 `more_vert`）。 */
internal val DownloadMoreActionsIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DownloadMoreActions",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            circlePath(centerY = 6f)
            circlePath(centerY = 12f)
            circlePath(centerY = 18f)
        }
    }.build()
}

private fun PathBuilder.circlePath(centerY: Float) {
    moveTo(12f, centerY - 2f)
    curveTo(13.1f, centerY - 2f, 14f, centerY - 0.9f, 14f, centerY)
    curveTo(14f, centerY + 0.9f, 13.1f, centerY + 2f, 12f, centerY + 2f)
    curveTo(10.9f, centerY + 2f, 10f, centerY + 0.9f, 10f, centerY)
    curveTo(10f, centerY - 0.9f, 10.9f, centerY - 2f, 12f, centerY - 2f)
    close()
}
