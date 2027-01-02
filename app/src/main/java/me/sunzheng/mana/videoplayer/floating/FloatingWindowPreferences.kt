package me.sunzheng.mana.videoplayer.floating

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/**
 * Contract for reading and writing background playback and floating window preferences.
 */
interface FloatingWindowPreferences {
    /** Reads background playback switch state (default false). */
    fun isBackgroundPlaybackEnabled(): Boolean

    /** Reads raw floating window playback switch state (default false). */
    fun isFloatingWindowSwitchChecked(): Boolean

    /** Writes floating window playback switch state. */
    fun setFloatingWindowSwitchChecked(enabled: Boolean)

    /** Reads the persisted snap corner (defaults to TOP_RIGHT). */
    fun getFloatingWindowCorner(): FloatingWindowCorner = FloatingWindowCorner.DEFAULT

    /** Persists the snapped corner for subsequent mini player appearances. */
    fun setFloatingWindowCorner(corner: FloatingWindowCorner) {}

    /** Reads the persisted global floating window scale factor, or null if unset/invalid. */
    fun getFloatingWindowScaleFactor(): Float? = null

    /** Sanitizes and persists the global floating window scale factor. */
    fun setFloatingWindowScaleFactor(scaleFactor: Float) {}

    /** Returns true only when background playback, floating switch, and overlay permission are all enabled. */
    fun isEffectiveFloatingWindowEnabled(canDrawOverlays: Boolean): Boolean =
        isBackgroundPlaybackEnabled() && isFloatingWindowSwitchChecked() && canDrawOverlays
}

/**
 * Default SharedPreferences-backed implementation aligned with GeneralSettingsFragment.
 */
class DefaultFloatingWindowPreferences internal constructor(
    private val sharedPreferences: SharedPreferences
) : FloatingWindowPreferences {

    constructor(context: Context) : this(
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    )

    override fun isBackgroundPlaybackEnabled(): Boolean =
        sharedPreferences.getBoolean(FloatingWindowConfig.PREF_KEY_BACKGROUND_PLAYBACK, false)

    override fun isFloatingWindowSwitchChecked(): Boolean =
        sharedPreferences.getBoolean(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW, false)

    override fun setFloatingWindowSwitchChecked(enabled: Boolean) {
        sharedPreferences.edit {
            putBoolean(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW, enabled)
        }
    }

    override fun getFloatingWindowCorner(): FloatingWindowCorner =
        FloatingWindowCorner.fromStorageValue(
            sharedPreferences.getString(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_CORNER, null)
        )

    override fun setFloatingWindowCorner(corner: FloatingWindowCorner) {
        sharedPreferences.edit {
            putString(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_CORNER, corner.storageValue)
        }
    }

    override fun getFloatingWindowScaleFactor(): Float? {
        if (!sharedPreferences.contains(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE)) {
            return null
        }
        val raw = runCatching {
            sharedPreferences.getFloat(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE, Float.NaN)
        }.getOrNull()
        return FloatingWindowResizeMath.sanitizePersistedScaleFactor(raw)
    }

    override fun setFloatingWindowScaleFactor(scaleFactor: Float) {
        val sanitized = FloatingWindowResizeMath.sanitizePersistedScaleFactor(scaleFactor) ?: return
        sharedPreferences.edit {
            putFloat(FloatingWindowConfig.PREF_KEY_FLOATING_WINDOW_SCALE, sanitized)
        }
    }
}
