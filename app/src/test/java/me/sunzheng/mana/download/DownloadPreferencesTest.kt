package me.sunzheng.mana.download

import me.sunzheng.mana.download.config.DownloadPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * AC-T1: 并发数默认 2, 且任何输入都被钳制在 `1..5`.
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
}
