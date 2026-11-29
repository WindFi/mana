package me.sunzheng.mana.videoplayer.gesture

/**
 * 播放页手势的**纯数学**部分（T5）。
 *
 * 从旧 `VideoPlayerActivity` 的亮度 / 音量 / 进度手势中抽出，保证：
 * 1. 不依赖 Android framework，可直接在 JVM 单测里覆盖边界与钳制；
 * 2. 数值口径与迁移前完全一致（步长、倍率、钳制范围逐个对齐 `VideoPlayerConfig`）；
 * 3. Compose 手势层与旧 `GestureHandler` 共用同一份计算，避免两套实现漂移。
 *
 * [unit] 为手滑动的「格数」，与旧实现一致：亮度 / 音量 / 进度都按
 * `(位移 / GESTURE_MEASURE_LENGTH).toInt()` 取整后传入。
 */
object GestureMath {

    /** 手势测量长度（px），与 `VideoPlayerConfig.GESTURE_MEASURE_LENGTH` 保持一致。 */
    const val GESTURE_MEASURE_LENGTH: Float = 72f

    /** 亮度手势的换算因子，与 `VideoPlayerConfig.BRIGHTNESS_ADJUSTMENT_FACTOR` 一致。 */
    const val BRIGHTNESS_ADJUSTMENT_FACTOR: Float = 17f

    /** 系统亮度 / 播放器亮度的上限（0–255）。 */
    const val MAX_BRIGHTNESS: Float = 255f

    /** 亮度归一化到 0–255 后的显示百分比除数。 */
    private const val BRIGHTNESS_PERCENT_DIVISOR: Float = 2.55f

    /** 音量档位到显示值的倍率，与 `VideoPlayerConfig.VOLUME_DISPLAY_MULTIPLIER` 一致。 */
    const val VOLUME_DISPLAY_MULTIPLIER: Int = 4

    /** 进度手势每格对应的毫秒数，与 `VideoPlayerConfig.SEEK_STEP_DURATION_MS` 一致。 */
    const val SEEK_STEP_DURATION_MS: Long = 5000L

    /**
     * 一次滑动位移换算成手势格数（与旧 `GestureHandler` 的 `((位移 / 72).toInt())` 同一口径）。
     * 绝对值小于一格时返回 0，调用方据此跳过无意义的回调。
     */
    @JvmStatic
    fun unitsOf(displacementPx: Float): Int = (displacementPx / GESTURE_MEASURE_LENGTH).toInt()

    /**
     * 亮度目标值（0–255）。[baseRaw] 为手势开始时的亮度原值（0–255），
     * [unit] 为格数，正数变亮、负数变暗；超出上下限一律钳制，不抛异常。
     */
    @JvmStatic
    fun brightnessTarget(baseRaw: Float, unit: Float): Float {
        if (baseRaw.isNaN() || unit.isNaN()) return baseRaw.coerceIn(0f, MAX_BRIGHTNESS)
        val delta = unit / BRIGHTNESS_ADJUSTMENT_FACTOR * MAX_BRIGHTNESS
        return (baseRaw + delta).coerceIn(0f, MAX_BRIGHTNESS)
    }

    /** 亮度原值（0–255）转界面百分比（0–100），与旧 `showBrightnessVal((raw / 2.55).toInt())` 一致。 */
    @JvmStatic
    fun brightnessPercent(raw: Float): Int =
        (raw.coerceIn(0f, MAX_BRIGHTNESS) / BRIGHTNESS_PERCENT_DIVISOR).toInt().coerceIn(0, 100)

    /**
     * 音量目标档位。`max` 非法（≤0）时返回 0，避免除零 / 越界；
     * 结果钳制在 `0..max`，与旧实现的 `coerceAtMost(max).coerceAtLeast(0)` 一致。
     */
    @JvmStatic
    fun volumeTarget(current: Int, max: Int, unit: Float): Int {
        if (max <= 0) return 0
        val delta = if (unit.isNaN()) 0 else unit.toInt()
        return (current + delta).coerceIn(0, max)
    }

    /** 音量档位转界面显示值（旧实现为 `currentVol * 4`）。 */
    @JvmStatic
    fun volumeDisplay(level: Int): Int = (level * VOLUME_DISPLAY_MULTIPLIER).coerceAtLeast(0)

    /**
     * 进度手势目标位置（毫秒）。[unit] 为格数，一格 5s；结果钳制在 `0..duration`，
     * `duration` 未知（≤0）时只保证非负。
     */
    @JvmStatic
    fun seekTarget(positionMs: Long, durationMs: Long, unit: Float): Long {
        val delta = if (unit.isNaN()) 0L else (unit * SEEK_STEP_DURATION_MS).toLong()
        val target = positionMs + delta
        return if (durationMs > 0) target.coerceIn(0L, durationMs) else target.coerceAtLeast(0L)
    }

    /** 把毫秒格式化为 `mm:ss` / `h:mm:ss`，负值按 0 处理；不依赖 Android `Util`。 */
    @JvmStatic
    fun formatTime(positionMs: Long): String {
        val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
