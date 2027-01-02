package me.sunzheng.mana.videoplayer.floating

import me.sunzheng.mana.videoplayer.VideoPlayerConfig

/**
 * Configuration constants for the floating mini player module.
 */
object FloatingWindowConfig {
    /** Default SharedPreferences key for floating window playback switch. */
    const val PREF_KEY_FLOATING_WINDOW = VideoPlayerConfig.PREF_KEY_FLOATING_WINDOW

    /** Default SharedPreferences key for persisted floating window snap corner. */
    const val PREF_KEY_FLOATING_WINDOW_CORNER = "floating_window_snap_corner"

    /** Default SharedPreferences key for persisted global floating window scale factor. */
    const val PREF_KEY_FLOATING_WINDOW_SCALE = "floating_window_scale_factor"

    /** Default SharedPreferences key for background playback switch. */
    const val PREF_KEY_BACKGROUND_PLAYBACK = VideoPlayerConfig.PREF_KEY_BACKGROUND_PLAYBACK

    /** Host VideoPlayerActivity class name for package-decoupled tracking. */
    const val PLAYER_ACTIVITY_CLASS_NAME = "me.sunzheng.mana.VideoPlayerActivity"

    /** Intent extra flag indicating restore from floating mini player. */
    const val EXTRA_RESTORE_FROM_FLOATING = "VideoPlayerActivity_restoreFromFloating"

    /** PendingIntent request code for maximizing floating mini player. */
    const val REQUEST_CODE_MAXIMIZE_PLAYER = 1010

    /** Control overlay auto-hide delay while playing (ms). */
    const val CONTROLS_AUTO_HIDE_DELAY_MS = 3000L

    /** Bottom playback progress bar refresh interval (ms). */
    const val PROGRESS_POLL_INTERVAL_MS = 500L

    /** AppOps propagation recheck delay on Android 8.0/8.1 (API 26-27) (ms). */
    const val OVERLAY_PERMISSION_RECHECK_DELAY_MS = 300L

    /** Floating mini player container corner radius (dp). */
    const val CORNER_RADIUS_DP = 10f

    /** Corner snap animation duration on drag release (ms). */
    const val SNAP_ANIMATION_DURATION_MS = 220L
}
