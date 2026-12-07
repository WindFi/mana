package me.sunzheng.mana.ui.download

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import me.sunzheng.mana.R
import me.sunzheng.mana.videoplayer.floating.AndroidOverlayPermissionHelper
import me.sunzheng.mana.videoplayer.floating.FloatingWindowConfig

/**
 * 通知 / 存储 / 悬浮窗三类权限引导的 Compose 封装（架构 4.4 / 14）。
 *
 * **只做引导**：判定仍复用既有实现 —— 存储走 `StoragePermissionGate`（经 [DownloadPathGateway]），
 * 悬浮窗走 `AndroidOverlayPermissionHelper`，通知与旧 `DownloadNotificationPermission` 同权限同语义。
 * 本对象不承载任何下载调度逻辑。
 */
internal object DownloadPermissionUi {

    /**
     * 运行时存储权限请求 launcher。
     *
     * @param permissions 申请哪一组权限（由 `StoragePermissionGate` 给出，API 30+ 为空数组）。
     * @param alreadyGranted 已经授权时直接视为通过（避免系统弹窗重复出现）。
     * @param onResult 回调：全部授权 / 是否永久拒绝（「不再询问」）。
     */
    @Composable
    fun rememberStoragePermissionLauncher(
        permissions: () -> Array<String>,
        alreadyGranted: () -> Boolean,
        onResult: (allGranted: Boolean, permanentlyDenied: Boolean) -> Unit,
    ): ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>> {
        val context = LocalContext.current
        val activity = remember(context) { context.findActivity() }
        val latest = rememberUpdatedState(onResult)
        val permissionProvider = rememberUpdatedState(permissions)
        val grantedProvider = rememberUpdatedState(alreadyGranted)
        return rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { results ->
            val requested = permissionProvider.value()
            val allGranted = grantedProvider.value() ||
                (results.isNotEmpty() && requested.all { results[it] == true })
            val permanentlyDenied = !allGranted && requested.any { permission ->
                results[permission] != true &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            }
            latest.value(allGranted, permanentlyDenied)
        }
    }

    /** 存储权限「已永久拒绝，请前往设置」对话框（文案与旧设置页一致）。 */
    @Composable
    fun StoragePermissionSettingsDialog(
        onOpenSettings: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(text = stringResource(R.string.download_storage_permission_settings_title))
            },
            text = {
                Text(text = stringResource(R.string.download_storage_permission_settings_message))
            },
            confirmButton = {
                TextButton(onClick = onOpenSettings) {
                    Text(text = stringResource(R.string.download_storage_permission_go_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.download_cancel))
                }
            },
        )
    }

    /** 悬浮窗权限引导对话框（文案取基线 `floating_window_permission_*`）。 */
    @Composable
    fun OverlayPermissionDialog(
        onGoToSettings: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(text = stringResource(R.string.floating_window_permission_dialog_title))
            },
            text = {
                Text(text = stringResource(R.string.floating_window_permission_dialog_message))
            },
            confirmButton = {
                TextButton(onClick = onGoToSettings) {
                    Text(text = stringResource(R.string.floating_window_permission_go_settings))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            },
        )
    }

    /**
     * 悬浮窗授权流程：拉起系统设置 → 回前台复检。
     *
     * API 26–27 的 AppOps 回调有延迟，沿用基线在
     * [FloatingWindowConfig.OVERLAY_PERMISSION_RECHECK_DELAY_MS] 后再查一次，避免误判为未授权。
     */
    @Composable
    fun rememberOverlayPermissionFlow(
        onResult: (granted: Boolean) -> Unit,
    ): OverlayPermissionFlow {
        val context = LocalContext.current
        val checker = remember(context) {
            AndroidOverlayPermissionHelper(context.applicationContext)
        }
        val handler = remember { Handler(Looper.getMainLooper()) }
        val latest = rememberUpdatedState(onResult)
        var awaitingResult by remember { mutableStateOf(false) }

        val launcher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) {
            if (!awaitingResult) {
                return@rememberLauncherForActivityResult
            }
            awaitingResult = false
            if (checker.canDrawOverlays()) {
                latest.value(true)
                return@rememberLauncherForActivityResult
            }
            if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.O_MR1) {
                handler.postDelayed(
                    { latest.value(checker.canDrawOverlays()) },
                    FloatingWindowConfig.OVERLAY_PERMISSION_RECHECK_DELAY_MS,
                )
            } else {
                latest.value(false)
            }
        }
        DisposableEffect(handler) {
            onDispose { handler.removeCallbacksAndMessages(null) }
        }
        return remember(checker, launcher, handler) {
            OverlayPermissionFlow(
                requestPermission = {
                    awaitingResult = true
                    if (!checker.launchManageOverlaySettings(launcher)) {
                        awaitingResult = false
                        latest.value(false)
                    }
                },
                isGranted = { checker.canDrawOverlays() },
            )
        }
    }

    /**
     * 通知运行时权限请求（API 33+）。与基线 `DownloadNotificationPermission.ensure` 同为**不阻断**引导：
     * 拒绝只影响通知可见性。
     */
    @Composable
    fun rememberNotificationPermissionRequester(): () -> Unit {
        val context = LocalContext.current
        val launcher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { }
        return remember(context, launcher) {
            {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted && context.findActivity() != null) {
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
    }
}

/** [DownloadPermissionUi.rememberOverlayPermissionFlow] 返回的命令句柄。 */
@Stable
internal class OverlayPermissionFlow(
    private val requestPermission: () -> Unit,
    private val isGranted: () -> Boolean,
) {
    /** 拉起系统悬浮窗设置。 */
    fun request() {
        requestPermission()
    }

    /** 当前是否已授权（用于点击时短路）。 */
    fun isGrantedNow(): Boolean = isGranted()
}
