package me.sunzheng.mana.download.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T2: [StoragePermissionPolicy] 跨 API 21..36 权限门控纯函数单测.
 */
class StoragePermissionPolicyTest {

    @Test
    fun `requiresLegacyRuntimeStoragePermission returns true only for API 23 to 29`() {
        assertFalse(StoragePermissionPolicy.requiresLegacyRuntimeStoragePermission(21))
        assertFalse(StoragePermissionPolicy.requiresLegacyRuntimeStoragePermission(22))
        for (sdk in 23..29) {
            assertTrue("Expected true for API $sdk", StoragePermissionPolicy.requiresLegacyRuntimeStoragePermission(sdk))
        }
        for (sdk in 30..36) {
            assertFalse("Expected false for API $sdk", StoragePermissionPolicy.requiresLegacyRuntimeStoragePermission(sdk))
        }
    }

    @Test
    fun `API 21 and 22 rely solely on persisted SAF read and write permissions`() {
        for (sdk in listOf(21, 22)) {
            assertNull(
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = false,
                    hasLegacyWrite = false,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = true
                )
            )
            assertEquals(
                StorageIssueReason.SAF_PERMISSION_REVOKED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = false
                )
            )
            assertEquals(
                StorageIssueReason.SAF_PERMISSION_REVOKED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = false,
                    hasPersistedUriWrite = true
                )
            )
        }
    }

    @Test
    fun `API 23 to 29 require both legacy runtime permissions before checking SAF`() {
        for (sdk in listOf(23, 26, 29)) {
            assertEquals(
                StorageIssueReason.RUNTIME_PERMISSION_DENIED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = false,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = true
                )
            )
            assertEquals(
                StorageIssueReason.RUNTIME_PERMISSION_DENIED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = false,
                    hasPersistedUriRead = false,
                    hasPersistedUriWrite = false
                )
            )
            assertEquals(
                StorageIssueReason.SAF_PERMISSION_REVOKED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = false
                )
            )
            assertNull(
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = true
                )
            )
        }
    }

    @Test
    fun `API 30 to 36 ignore deprecated legacy write permission and evaluate SAF only`() {
        for (sdk in listOf(30, 33, 36)) {
            assertNull(
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = false,
                    hasLegacyWrite = false,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = true
                )
            )
            assertEquals(
                StorageIssueReason.SAF_PERMISSION_REVOKED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = false,
                    hasLegacyWrite = false,
                    hasPersistedUriRead = false,
                    hasPersistedUriWrite = true
                )
            )
            assertEquals(
                StorageIssueReason.SAF_PERMISSION_REVOKED,
                StoragePermissionPolicy.evaluateCustomSafAccess(
                    sdkInt = sdk,
                    hasLegacyRead = true,
                    hasLegacyWrite = true,
                    hasPersistedUriRead = true,
                    hasPersistedUriWrite = false
                )
            )
        }
    }
}
