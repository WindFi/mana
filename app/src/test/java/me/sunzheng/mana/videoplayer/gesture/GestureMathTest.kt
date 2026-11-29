package me.sunzheng.mana.videoplayer.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [GestureMath] 的纯 JVM 用例（T5）：覆盖亮度 / 音量 / 进度三类手势的边界与钳制。
 */
class GestureMathTest {

    // ---------------------------- 亮度 ----------------------------

    @Test
    fun `brightness target follows the legacy factor`() {
        // 旧实现：per = unit / 17 * 255
        assertEquals(255f, GestureMath.brightnessTarget(0f, 17f), 0.001f)
        assertEquals(0f, GestureMath.brightnessTarget(255f, -17f), 0.001f)
    }

    @Test
    fun `brightness target clamps to 0 and 255`() {
        assertEquals(255f, GestureMath.brightnessTarget(200f, 100f), 0.001f)
        assertEquals(0f, GestureMath.brightnessTarget(10f, -100f), 0.001f)
    }

    @Test
    fun `brightness percent maps raw to 0-100`() {
        assertEquals(0, GestureMath.brightnessPercent(0f))
        assertEquals(50, GestureMath.brightnessPercent(127.5f))
        assertEquals(100, GestureMath.brightnessPercent(255f))
        // 越界输入也要钳制，不能把负数 / >100 传给 UI
        assertEquals(0, GestureMath.brightnessPercent(-10f))
        assertEquals(100, GestureMath.brightnessPercent(300f))
    }

    // ---------------------------- 音量 ----------------------------

    @Test
    fun `volume target adds whole units and clamps`() {
        assertEquals(8, GestureMath.volumeTarget(5, max = 15, unit = 3f))
        assertEquals(15, GestureMath.volumeTarget(14, max = 15, unit = 9f))
        assertEquals(0, GestureMath.volumeTarget(1, max = 15, unit = -9f))
    }

    @Test
    fun `volume target tolerates invalid max`() {
        assertEquals(0, GestureMath.volumeTarget(5, max = 0, unit = 1f))
        assertEquals(0, GestureMath.volumeTarget(5, max = -1, unit = 1f))
    }

    @Test
    fun `volume display keeps legacy multiplier`() {
        assertEquals(0, GestureMath.volumeDisplay(0))
        assertEquals(60, GestureMath.volumeDisplay(15))
        assertEquals(0, GestureMath.volumeDisplay(-3))
    }

    // ---------------------------- 进度 ----------------------------

    @Test
    fun `seek target uses 5s per unit`() {
        assertEquals(15_000L, GestureMath.seekTarget(5_000L, 60_000L, 2f))
        assertEquals(0L, GestureMath.seekTarget(5_000L, 60_000L, -2f))
    }

    @Test
    fun `seek target clamps to duration`() {
        assertEquals(60_000L, GestureMath.seekTarget(55_000L, 60_000L, 5f))
        assertEquals(0L, GestureMath.seekTarget(10_000L, 60_000L, -100f))
    }

    @Test
    fun `seek target stays non-negative when duration is unknown`() {
        assertEquals(0L, GestureMath.seekTarget(1_000L, 0L, -5f))
        assertEquals(11_000L, GestureMath.seekTarget(1_000L, 0L, 2f))
    }

    @Test
    fun `units are floored toward zero like the legacy handler`() {
        assertEquals(0, GestureMath.unitsOf(71f))
        assertEquals(1, GestureMath.unitsOf(72f))
        assertEquals(2, GestureMath.unitsOf(144f))
        assertEquals(0, GestureMath.unitsOf(-71f))
        assertEquals(-1, GestureMath.unitsOf(-72f))
    }

    // ---------------------------- 时间格式 ----------------------------

    @Test
    fun `time formatting handles minutes hours and negatives`() {
        assertEquals("00:00", GestureMath.formatTime(0L))
        assertEquals("01:05", GestureMath.formatTime(65_000L))
        assertEquals("1:00:00", GestureMath.formatTime(3_600_000L))
        assertEquals("1:02:03", GestureMath.formatTime(3_723_000L))
        assertEquals("00:00", GestureMath.formatTime(-1_000L))
    }
}
