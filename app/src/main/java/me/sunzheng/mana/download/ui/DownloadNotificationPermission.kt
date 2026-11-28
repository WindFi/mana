package me.sunzheng.mana.download.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Android 13+ 通知运行时权限(架构设计文档 section 8 平台边界建议).
 *
 * 拒绝授权只影响通知可见性, 下载仍在前台服务/进程内继续, 管理页可查看进度,
 * 因此这里不做任何阻断式引导.
 */
object DownloadNotificationPermission {

    private const val REQUEST_CODE = 0x8E02

    fun ensure(activity: Activity?) {
        if (activity == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_CODE
        )
    }
}
