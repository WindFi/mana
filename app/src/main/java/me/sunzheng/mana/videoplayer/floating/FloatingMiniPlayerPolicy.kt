package me.sunzheng.mana.videoplayer.floating

import androidx.media3.common.Player

data class EnterDecisionInput(
    val isBackgroundPlaybackEnabled: Boolean,
    val isFloatingWindowSwitchEnabled: Boolean,
    val canDrawOverlays: Boolean,
    val isAppInBackground: Boolean,
    val hasActivePlayerSession: Boolean,
    val isActivityFinishing: Boolean,
    val isChangingConfigurations: Boolean,
    val closedByUserInCurrentBackground: Boolean,
    val hasMediaItem: Boolean,
    val playWhenReady: Boolean,
    val playbackState: Int
)

enum class EnterDecision {
    /** All conditions satisfied: mount floating mini player and continue playback. */
    ENTER_MINI_WINDOW,

    /** Switches enabled but overlay permission missing/revoked: fall back to background audio. */
    FALLBACK_BACKGROUND_AUDIO_NO_PERMISSION,

    /** Do not enter floating mini player. */
    DO_NOT_ENTER
}

object FloatingMiniPlayerPolicy {
    fun evaluateEnter(input: EnterDecisionInput): EnterDecision {
        if (!input.isAppInBackground ||
            !input.hasActivePlayerSession ||
            input.isActivityFinishing ||
            input.isChangingConfigurations ||
            input.closedByUserInCurrentBackground ||
            !input.hasMediaItem
        ) {
            return EnterDecision.DO_NOT_ENTER
        }
        if (!input.isBackgroundPlaybackEnabled || !input.isFloatingWindowSwitchEnabled) {
            return EnterDecision.DO_NOT_ENTER
        }
        val activelyPlaying = input.playWhenReady && (
            input.playbackState == Player.STATE_READY ||
                input.playbackState == Player.STATE_BUFFERING
            )
        if (!activelyPlaying) {
            return EnterDecision.DO_NOT_ENTER
        }
        if (!input.canDrawOverlays) {
            return EnterDecision.FALLBACK_BACKGROUND_AUDIO_NO_PERMISSION
        }
        return EnterDecision.ENTER_MINI_WINDOW
    }
}
