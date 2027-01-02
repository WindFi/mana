package me.sunzheng.mana.videoplayer.floating

import java.util.UUID
import kotlin.math.roundToInt

/**
 * Active playback session snapshot used to safely restore or reuse the singleTask
 * VideoPlayerActivity when maximizing the floating window or tapping media notification.
 */
data class PlaybackSessionSnapshot(
    val bangumiId: String,
    val episodeId: String,
    val position: Int
) {
    /**
     * Validates that bangumiId and episodeId are valid UUID strings and position >= 0,
     * preventing blank or malformed values from throwing IllegalArgumentException in toUUID().
     */
    fun isValid(): Boolean {
        if (bangumiId.isBlank() || episodeId.isBlank() || position < 0) return false
        return isValidUuid(bangumiId) && isValidUuid(episodeId)
    }

    companion object {
        fun isValidUuid(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            return runCatching { UUID.fromString(raw) }.isSuccess
        }
    }
}

/**
 * Usable screen safe rectangle in absolute top-left screen coordinates,
 * excluding status bar, navigation bar, and display cutout insets.
 */
data class SafeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class WindowSize(val widthPx: Int, val heightPx: Int)

data class WindowPosition(val x: Int, val y: Int)

/**
 * Proportional resize constraints locking the window to a clamped video aspect ratio.
 */
data class ResizeBounds(
    val minWidthPx: Int,
    val maxWidthPx: Int,
    val maxHeightPx: Int,
    val aspectRatio: Float
) {
    /** Computes the aspect-locked height for widthPx, clamped within [1, maxHeightPx]. */
    fun heightForWidth(widthPx: Int): Int =
        (widthPx / aspectRatio).roundToInt().coerceIn(1, maxHeightPx.coerceAtLeast(1))
}

/** Combined floating window size and screen-space top-left position. */
data class WindowGeometry(
    val size: WindowSize,
    val position: WindowPosition
)

/**
 * Four corner snap anchors for the floating mini player window.
 * Persisted in SharedPreferences so the window restores to the last snapped corner.
 */
enum class FloatingWindowCorner(val storageValue: String) {
    TOP_LEFT("top_left"),
    TOP_RIGHT("top_right"),
    BOTTOM_LEFT("bottom_left"),
    BOTTOM_RIGHT("bottom_right");

    companion object {
        val DEFAULT: FloatingWindowCorner = TOP_RIGHT

        fun fromStorageValue(raw: String?): FloatingWindowCorner {
            return values().firstOrNull { it.storageValue == raw } ?: DEFAULT
        }
    }
}

/**
 * Immutable UI state rendered unidirectionally by FloatingMiniPlayerView.
 */
data class FloatingMiniPlayerUiState(
    val isShowing: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false,
    val controlsVisible: Boolean = true,
    /** Progress in permille (0..1000); 0 when duration is unknown. */
    val progressPermille: Int = 0
)
