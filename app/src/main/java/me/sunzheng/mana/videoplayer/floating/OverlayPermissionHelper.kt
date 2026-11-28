package me.sunzheng.mana.videoplayer.floating

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.videoplayer.VideoPlayerConfig

/**
 * Cross-version (API 21-36) helper contract for overlay permission checks, settings navigation,
 * visual WindowContext creation, safe bounds computation, and background Activity launch (BAL).
 */
interface OverlayPermissionChecker {
    /** Returns true unconditionally on API 21-22, or Settings.canDrawOverlays(appContext) on API 23+. */
    fun canDrawOverlays(): Boolean

    /** Builds prioritized candidate intents for system overlay permission settings (API 23-36 fallback). */
    fun buildManageOverlayIntents(): List<Intent>

    /** Attempts candidate intents in order via launcher, catching ActivityNotFoundException; returns false if all fail. */
    fun launchManageOverlaySettings(launcher: ActivityResultLauncher<Intent>): Boolean

    /**
     * Creates a compliant visual WindowContext for TYPE_APPLICATION_OVERLAY on API 30-36,
     * avoiding StrictMode IncorrectContextUseViolation; returns baseContext directly on API 21-29.
     */
    fun createOverlayWindowContext(baseContext: Context): Context

    /**
     * Builds a PendingIntent targeting VideoPlayerActivity from a valid snapshot;
     * returns null when snapshot is null or invalid.
     */
    fun buildSessionActivityPendingIntent(snapshot: PlaybackSessionSnapshot?): PendingIntent?

    /**
     * Safely launches VideoPlayerActivity from background across API 21-36:
     * - Rejects null or invalid snapshots immediately.
     * - API 34+: uses ActivityOptions explicit BAL mode with 7-arg PendingIntent.send.
     * - API 21-33: uses 0-arg PendingIntent.send (avoiding API 23+ 7-arg overload on API 21-22).
     * - Falls back to appContext.startActivity(playerIntent) if PendingIntent sending throws.
     */
    fun launchPlayerActivityFromBackground(snapshot: PlaybackSessionSnapshot?): Boolean

    /**
     * Reads usable safe screen bounds excluding system bars and display cutout.
     * Callers on API 30+ should pass a WindowManager obtained from [createOverlayWindowContext].
     */
    fun readSafeBounds(windowManager: WindowManager): SafeBounds
}

/**
 * Production implementation of [OverlayPermissionChecker] covering Android API 21 through API 36.
 */
class AndroidOverlayPermissionHelper(
    context: Context
) : OverlayPermissionChecker {

    private val appContext: Context = context.applicationContext

    override fun canDrawOverlays(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true
        }
        return Settings.canDrawOverlays(appContext)
    }

    override fun buildManageOverlayIntents(): List<Intent> {
        val packageUri = "package:${appContext.packageName}".toUri()
        val intents = ArrayList<Intent>(3)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            intents.add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri))
            intents.add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
        intents.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        return intents
    }

    override fun launchManageOverlaySettings(launcher: ActivityResultLauncher<Intent>): Boolean {
        for (intent in buildManageOverlayIntents()) {
            try {
                launcher.launch(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Fall through to next candidate settings intent.
            } catch (_: SecurityException) {
                // Fall through to next candidate settings intent.
            }
        }
        return false
    }

    override fun createOverlayWindowContext(baseContext: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val display = getDefaultDisplay(baseContext)
            if (display != null) {
                return baseContext.createWindowContext(
                    display,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    null
                )
            }
            return baseContext
        }
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
            val display = getDefaultDisplay(baseContext)
            if (display != null) {
                return baseContext
                    .createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            }
            return baseContext
        }
        return baseContext
    }

    override fun buildSessionActivityPendingIntent(snapshot: PlaybackSessionSnapshot?): PendingIntent? {
        if (snapshot == null || !snapshot.isValid()) {
            return null
        }
        return buildSessionPendingIntent(buildPlayerIntent(snapshot))
    }

    override fun launchPlayerActivityFromBackground(snapshot: PlaybackSessionSnapshot?): Boolean {
        if (snapshot == null || !snapshot.isValid()) {
            return false
        }
        val playerIntent = buildPlayerIntent(snapshot)
        val pendingIntent = buildSessionPendingIntent(playerIntent)
        if (pendingIntent != null && sendSessionPendingIntent(pendingIntent)) {
            return true
        }
        return runCatching {
            appContext.startActivity(playerIntent)
            true
        }.getOrDefault(false)
    }

    @SuppressLint("UnspecifiedImmutableFlag")
    private fun buildSessionPendingIntent(playerIntent: Intent): PendingIntent? {
        val flags = FloatingWindowCompat.resolvePendingIntentFlags(Build.VERSION.SDK_INT)
        return PendingIntent.getActivity(
            appContext,
            FloatingWindowConfig.REQUEST_CODE_MAXIMIZE_PLAYER,
            playerIntent,
            flags
        )
    }

    private fun sendSessionPendingIntent(pendingIntent: PendingIntent): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val optionsBundle = buildBackgroundActivityStartOptions()
                pendingIntent.send(appContext, 0, null, null, null, null, optionsBundle)
            } else {
                pendingIntent.send()
            }
            true
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun buildBackgroundActivityStartOptions(): Bundle {
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= 36) {
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
            )
        } else {
            @Suppress("DEPRECATION")
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            )
        }
        return options.toBundle()
    }

    override fun readSafeBounds(windowManager: WindowManager): SafeBounds {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val left = bounds.left + insets.left
            val top = bounds.top + insets.top
            val right = (bounds.right - insets.right).coerceAtLeast(left)
            val bottom = (bounds.bottom - insets.bottom).coerceAtLeast(top)
            return SafeBounds(left = left, top = top, right = right, bottom = bottom)
        }

        val displayMetrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getMetrics(displayMetrics)
        } else {
            displayMetrics.setTo(appContext.resources.displayMetrics)
        }
        val statusBarHeight = readStatusBarHeightPx()
        val width = displayMetrics.widthPixels.coerceAtLeast(0)
        val height = displayMetrics.heightPixels.coerceAtLeast(statusBarHeight)
        return SafeBounds(
            left = 0,
            top = statusBarHeight,
            right = width,
            bottom = height
        )
    }

    private fun buildPlayerIntent(snapshot: PlaybackSessionSnapshot): Intent {
        return Intent(appContext, VideoPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(VideoPlayerConfig.KEY_BANGUMI_ID_STR, snapshot.bangumiId)
            putExtra(VideoPlayerConfig.KEY_EPISODE_ID_STR, snapshot.episodeId)
            putExtra(VideoPlayerConfig.KEY_POSITION_INT, snapshot.position)
            putExtra(FloatingWindowConfig.EXTRA_RESTORE_FROM_FLOATING, true)
        }
    }

    private fun getDefaultDisplay(context: Context): Display? {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        return displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
    }

    @SuppressLint("InternalInsetResource", "DiscouragedApi")
    private fun readStatusBarHeightPx(): Int {
        val resourceId = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) {
            appContext.resources.getDimensionPixelSize(resourceId).coerceAtLeast(0)
        } else {
            0
        }
    }
}
