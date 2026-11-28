package me.sunzheng.mana.download.storage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 跨 Android 版本(API 21..36)自定义存储权限纯函数策略(架构设计文档 section 3.3.3).
 *
 * - API 21..22: 安装期授权, 不需要运行时存储权限请求;
 * - API 23..29: 需动态校验/申请 READ_EXTERNAL_STORAGE + WRITE_EXTERNAL_STORAGE;
 * - API 30..36: 分区存储下 WRITE_EXTERNAL_STORAGE 已废弃并恒返回拒绝, 仅依赖 SAF 持久化 URI 授权.
 */
object StoragePermissionPolicy {

    const val LEGACY_RUNTIME_MIN_SDK = 23
    const val LEGACY_RUNTIME_MAX_SDK = 29

    fun requiresLegacyRuntimeStoragePermission(sdkInt: Int): Boolean =
        sdkInt in LEGACY_RUNTIME_MIN_SDK..LEGACY_RUNTIME_MAX_SDK

    fun evaluateCustomSafAccess(
        sdkInt: Int,
        hasLegacyRead: Boolean,
        hasLegacyWrite: Boolean,
        hasPersistedUriRead: Boolean,
        hasPersistedUriWrite: Boolean
    ): StorageIssueReason? {
        if (requiresLegacyRuntimeStoragePermission(sdkInt) && (!hasLegacyRead || !hasLegacyWrite)) {
            return StorageIssueReason.RUNTIME_PERMISSION_DENIED
        }
        if (!hasPersistedUriRead || !hasPersistedUriWrite) {
            return StorageIssueReason.SAF_PERMISSION_REVOKED
        }
        return null
    }
}

/**
 * 运行时存储权限与 SAF 持久化目录树授权校验门控.
 */
@Singleton
class StoragePermissionGate @Inject constructor(
    @ApplicationContext context: Context
) {
    private val appContext: Context = context.applicationContext

    fun requiresLegacyRuntimeStoragePermission(): Boolean =
        StoragePermissionPolicy.requiresLegacyRuntimeStoragePermission(Build.VERSION.SDK_INT)

    fun legacyRuntimeStoragePermissions(): Array<String> = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    )

    fun hasLegacyRuntimeStoragePermissions(): Boolean {
        if (!requiresLegacyRuntimeStoragePermission()) {
            return true
        }
        return hasLegacyReadPermission() && hasLegacyWritePermission()
    }

    fun hasPersistedTreePermission(treeUri: Uri): Boolean =
        appContext.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == treeUri && permission.isReadPermission && permission.isWritePermission
        }

    fun checkCustomSafPermission(treeUri: Uri): StorageIssueReason? {
        val persisted = appContext.contentResolver.persistedUriPermissions.firstOrNull { permission ->
            permission.uri == treeUri
        }
        return StoragePermissionPolicy.evaluateCustomSafAccess(
            sdkInt = Build.VERSION.SDK_INT,
            hasLegacyRead = hasLegacyReadPermission(),
            hasLegacyWrite = hasLegacyWritePermission(),
            hasPersistedUriRead = persisted?.isReadPermission == true,
            hasPersistedUriWrite = persisted?.isWritePermission == true
        )
    }

    private fun hasLegacyReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasLegacyWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
}
