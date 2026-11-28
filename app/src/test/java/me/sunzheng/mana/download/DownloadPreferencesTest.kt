package me.sunzheng.mana.download

import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.config.StorageMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T1: 并发数钳制(`1..5`)与下载路径配置模型([StorageMode] / [DownloadPathConfig])纯函数单测.
 * 只测纯函数, 避免依赖 Android Context(本工程单测无 Robolectric).
 */
class DownloadPreferencesTest {

    @Test
    fun `default concurrency is two`() {
        assertEquals(2, DownloadPreferences.DEFAULT_CONCURRENCY)
        assertEquals(2, DownloadPreferences.clampConcurrency(2))
    }

    @Test
    fun `values below one are clamped to one`() {
        assertEquals(1, DownloadPreferences.clampConcurrency(0))
        assertEquals(1, DownloadPreferences.clampConcurrency(-1))
        assertEquals(1, DownloadPreferences.clampConcurrency(Int.MIN_VALUE))
    }

    @Test
    fun `values above five are clamped to five`() {
        assertEquals(5, DownloadPreferences.clampConcurrency(6))
        assertEquals(5, DownloadPreferences.clampConcurrency(99))
        assertEquals(5, DownloadPreferences.clampConcurrency(Int.MAX_VALUE))
    }

    @Test
    fun `values inside the range are kept`() {
        (DownloadPreferences.MIN_CONCURRENCY..DownloadPreferences.MAX_CONCURRENCY).forEach { value ->
            assertEquals(value, DownloadPreferences.clampConcurrency(value))
        }
    }

    @Test
    fun `storage mode parses valid and fallback wire values`() {
        assertEquals(StorageMode.DEFAULT, StorageMode.fromWireValue("default"))
        assertEquals(StorageMode.CUSTOM_SAF, StorageMode.fromWireValue("custom_saf"))
        assertEquals(StorageMode.DEFAULT, StorageMode.fromWireValue(null))
        assertEquals(StorageMode.DEFAULT, StorageMode.fromWireValue(""))
        assertEquals(StorageMode.DEFAULT, StorageMode.fromWireValue("unknown"))
        assertEquals(StorageMode.DEFAULT, StorageMode.fromWireValue("CUSTOM_SAF"))
    }

    @Test
    fun `default path config has null active storage root uri`() {
        val config = DownloadPathConfig()
        assertEquals(StorageMode.DEFAULT, config.mode)
        assertFalse(config.isCustomSaf)
        assertNull(config.customTreeUri)
        assertNull(config.customLabel)
        assertNull(config.activeStorageRootUri)
    }

    @Test
    fun `default mode ignores leftover custom tree uri`() {
        val config = DownloadPathConfig(
            mode = StorageMode.DEFAULT,
            customTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana",
            customLabel = "Mana"
        )
        assertFalse(config.isCustomSaf)
        assertNull(config.activeStorageRootUri)
    }

    @Test
    fun `custom saf mode exposes non blank active storage root uri`() {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"
        val config = DownloadPathConfig(
            mode = StorageMode.CUSTOM_SAF,
            customTreeUri = treeUri,
            customLabel = "Mana"
        )
        assertTrue(config.isCustomSaf)
        assertEquals(treeUri, config.activeStorageRootUri)
    }

    @Test
    fun `custom saf mode with null or blank uri returns null active root`() {
        val nullUriConfig = DownloadPathConfig(
            mode = StorageMode.CUSTOM_SAF,
            customTreeUri = null,
            customLabel = "Mana"
        )
        val emptyUriConfig = DownloadPathConfig(
            mode = StorageMode.CUSTOM_SAF,
            customTreeUri = "",
            customLabel = "Mana"
        )
        val blankUriConfig = DownloadPathConfig(
            mode = StorageMode.CUSTOM_SAF,
            customTreeUri = "   ",
            customLabel = "Mana"
        )
        assertTrue(nullUriConfig.isCustomSaf)
        assertNull(nullUriConfig.activeStorageRootUri)
        assertTrue(emptyUriConfig.isCustomSaf)
        assertNull(emptyUriConfig.activeStorageRootUri)
        assertTrue(blankUriConfig.isCustomSaf)
        assertNull(blankUriConfig.activeStorageRootUri)
    }
}
