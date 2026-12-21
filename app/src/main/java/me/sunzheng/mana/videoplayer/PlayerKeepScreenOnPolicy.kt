package me.sunzheng.mana.videoplayer

/**
 * Pure Kotlin policy for keeping the player host window awake across lifecycle
 * and playback state transitions.
 */
object PlayerKeepScreenOnPolicy {

    /** Mirrors `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON`. */
    const val FLAG_KEEP_SCREEN_ON = 0x00000080

    /**
     * Returns true when the player host window should hold `FLAG_KEEP_SCREEN_ON`.
     *
     * Keeps the screen awake only while the host is started and alive and playback is actively
     * playing or actively buffering (waiting to play). Paused, idle, ended, backgrounded, or
     * destroyed states allow the system screen timeout to turn off the screen.
     */
    fun shouldKeepScreenOn(
        isHostStarted: Boolean,
        isFinishing: Boolean,
        isDestroyed: Boolean,
        isPlaying: Boolean,
        isBuffering: Boolean,
        playWhenReady: Boolean,
        awaitingInitialAutoPlay: Boolean = false,
    ): Boolean =
        isHostStarted &&
            !isFinishing &&
            !isDestroyed &&
            (isPlaying || (isBuffering && (playWhenReady || awaitingInitialAutoPlay)))

    /**
     * Returns [currentFlags] with `FLAG_KEEP_SCREEN_ON` set or cleared according to [keepScreenOn].
     */
    fun applyKeepScreenOnFlag(currentFlags: Int, keepScreenOn: Boolean): Int =
        if (keepScreenOn) {
            currentFlags or FLAG_KEEP_SCREEN_ON
        } else {
            currentFlags and FLAG_KEEP_SCREEN_ON.inv()
        }
}
