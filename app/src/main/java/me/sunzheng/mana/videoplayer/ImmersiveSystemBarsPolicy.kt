package me.sunzheng.mana.videoplayer

/**
 * Strategy for hiding system bars in [me.sunzheng.mana.VideoPlayerActivity].
 */
enum class ImmersiveSystemBarsStrategy {
    /** API 30+ (Android R+): uses `WindowInsetsControllerCompat` and window insets listener. */
    WINDOW_INSETS_CONTROLLER,

    /** API 24-29 (including Android 8.0 API 26): uses legacy `View.SYSTEM_UI_FLAG_*` sticky flags. */
    LEGACY_SYSTEM_UI_FLAGS,
}

/**
 * Pure Kotlin policy for fullscreen immersive system bars across Android API levels.
 *
 * Isolates SDK branching, legacy sticky flags, window lifecycle guards, and legacy flag-loss
 * reapplication checks from `android.*` APIs so they can be covered by pure JVM unit tests.
 */
object ImmersiveSystemBarsPolicy {

    const val ANDROID_R_API_LEVEL = 30

    /** Mirrors `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION`. */
    const val FLAG_HIDE_NAVIGATION = 0x00000002

    /** Mirrors `View.SYSTEM_UI_FLAG_FULLSCREEN`. */
    const val FLAG_FULLSCREEN = 0x00000004

    /** Mirrors `View.SYSTEM_UI_FLAG_LAYOUT_STABLE`. */
    const val FLAG_LAYOUT_STABLE = 0x00000100

    /** Mirrors `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION`. */
    const val FLAG_LAYOUT_HIDE_NAVIGATION = 0x00000200

    /** Mirrors `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN`. */
    const val FLAG_LAYOUT_FULLSCREEN = 0x00000400

    /** Mirrors `View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY`. */
    const val FLAG_IMMERSIVE_STICKY = 0x00001000

    /** Required hidden-bar bits that must remain set on API 24-29 while fullscreen is active. */
    const val LEGACY_REQUIRED_HIDDEN_MASK = FLAG_HIDE_NAVIGATION or FLAG_FULLSCREEN

    /** Sticky immersive flag combination for API 24-29 (`decorView` and `playerView`). */
    const val LEGACY_IMMERSIVE_FLAGS =
        FLAG_HIDE_NAVIGATION or
            FLAG_LAYOUT_STABLE or
            FLAG_LAYOUT_HIDE_NAVIGATION or
            FLAG_LAYOUT_FULLSCREEN or
            FLAG_FULLSCREEN or
            FLAG_IMMERSIVE_STICKY

    /** Selects the system-bars strategy for [sdkInt]. */
    fun strategyForSdk(sdkInt: Int): ImmersiveSystemBarsStrategy =
        if (sdkInt >= ANDROID_R_API_LEVEL) {
            ImmersiveSystemBarsStrategy.WINDOW_INSETS_CONTROLLER
        } else {
            ImmersiveSystemBarsStrategy.LEGACY_SYSTEM_UI_FLAGS
        }

    /** Returns true when [sdkInt] supports `WindowInsetsControllerCompat` bar hiding (API 30+). */
    fun usesWindowInsetsController(sdkInt: Int): Boolean =
        strategyForSdk(sdkInt) == ImmersiveSystemBarsStrategy.WINDOW_INSETS_CONTROLLER

    /** Returns the full legacy sticky immersive flag bitmask for API 24-29. */
    fun immersiveLegacyFlags(): Int = LEGACY_IMMERSIVE_FLAGS

    /**
     * Returns true while the host window is alive (neither finishing nor destroyed),
     * gating synchronous lifecycle setup and reapplication calls.
     */
    fun isWindowAlive(isFinishing: Boolean, isDestroyed: Boolean): Boolean =
        !isFinishing && !isDestroyed

    /**
     * Returns true when deferred immersive reapplication (`decorView.post` or visibility change
     * callback) should run: the window must hold focus and must not be finishing or destroyed.
     */
    fun shouldApplyImmersive(
        hasWindowFocus: Boolean,
        isFinishing: Boolean,
        isDestroyed: Boolean,
    ): Boolean = hasWindowFocus && isWindowAlive(isFinishing = isFinishing, isDestroyed = isDestroyed)

    /**
     * Returns true on API 24-29 when either `FULLSCREEN` or `HIDE_NAVIGATION` was cleared from
     * [systemUiVisibility] while the host window is focused and alive.
     */
    fun needsLegacyReapply(
        systemUiVisibility: Int,
        hasWindowFocus: Boolean,
        isFinishing: Boolean,
        isDestroyed: Boolean,
    ): Boolean {
        if (!shouldApplyImmersive(hasWindowFocus, isFinishing, isDestroyed)) {
            return false
        }
        return (systemUiVisibility and LEGACY_REQUIRED_HIDDEN_MASK) != LEGACY_REQUIRED_HIDDEN_MASK
    }
}
