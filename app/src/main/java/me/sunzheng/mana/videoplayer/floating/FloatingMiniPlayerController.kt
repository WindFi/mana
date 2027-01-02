package me.sunzheng.mana.videoplayer.floating

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import me.sunzheng.mana.R
import kotlin.math.roundToInt

/**
 * Service-hosted lifecycle controller for the global floating mini player window.
 * Manages visual WindowContext creation, WindowManager layout params, raw ExoPlayer TextureView
 * handoff, control interactions, screen rotation remapping, and idempotent teardown.
 */
class FloatingMiniPlayerController(
    private val serviceContext: Context,
    private val rawPlayer: Player,
    private val preferences: FloatingWindowPreferences = DefaultFloatingWindowPreferences(serviceContext),
    private val overlayPermissionChecker: OverlayPermissionChecker = AndroidOverlayPermissionHelper(serviceContext)
) {

    var isMiniSurfaceOwned: Boolean = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayWindowContext: Context? = null
    private var overlayWindowManager: WindowManager? = null
    private var displayManager: DisplayManager? = null
    private var isDisplayListenerRegistered: Boolean = false

    private var miniPlayerView: FloatingMiniPlayerView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentSafeBounds: SafeBounds? = null
    private var currentWindowSize: WindowSize? = null
    private var currentPosition: WindowPosition? = null
    private var currentCorner: FloatingWindowCorner = FloatingWindowCorner.DEFAULT
    private var snapAnimator: ValueAnimator? = null

    private var dragStartX: Int = 0
    private var dragStartY: Int = 0
    private var isResizing: Boolean = false
    private var resizeStartSize: WindowSize? = null
    private var resizeStartPosition: WindowPosition? = null
    private var resizeBounds: ResizeBounds? = null
    private var controlsVisible: Boolean = true
    private var hasShownFallbackToastInCurrentBackground: Boolean = false
    private var isReleased: Boolean = false

    private val progressPollRunnable = object : Runnable {
        override fun run() {
            if (isReleased || miniPlayerView == null) {
                return
            }
            renderCurrentState()
            mainHandler.postDelayed(this, FloatingWindowConfig.PROGRESS_POLL_INTERVAL_MS)
        }
    }

    private val controlsAutoHideRunnable = Runnable {
        if (isReleased || miniPlayerView == null) {
            return@Runnable
        }
        if (isActivelyPlaying()) {
            controlsVisible = false
            renderCurrentState()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                onConfigurationOrDisplayChanged()
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            onPlaybackStateUpdated()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            onPlaybackStateUpdated()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            onPlaybackStateUpdated()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            handleVideoSizeChanged(videoSize)
        }
    }

    private val actionListener = object : FloatingMiniPlayerActionListener {
        override fun onTogglePlayPause() {
            togglePlayPause()
        }

        override fun onMaximizeClicked() {
            maximizeToFullScreen()
        }

        override fun onCloseClicked() {
            closeByUser()
        }

        override fun onDragStart() {
            clearResizeSession()
            cancelSnapAnimation()
            val pos = currentPosition ?: return
            dragStartX = pos.x
            dragStartY = pos.y
            cancelAutoHide()
        }

        override fun onDragOffset(deltaRawX: Int, deltaRawY: Int) {
            handleDragOffset(deltaRawX, deltaRawY)
        }

        override fun onDragEnd(velocityX: Float, velocityY: Float) {
            snapToNearestCornerAndPersist(velocityX, velocityY)
            if (controlsVisible && isActivelyPlaying()) {
                scheduleAutoHide()
            }
        }

        override fun onResizeStart() {
            handleResizeStart()
        }

        override fun onResizeOffset(deltaRawX: Int, deltaRawY: Int) {
            handleResizeOffset(deltaRawX, deltaRawY)
        }

        override fun onResizeEnd() {
            handleResizeEnd()
        }

        override fun onResizeCancel() {
            handleResizeCancel()
        }

        override fun onSingleTapSurface() {
            handleSingleTap()
        }

        override fun onDoubleTapSurface() {
            togglePlayPause()
        }
    }

    fun onAppEnteredBackground() {
        if (isReleased || miniPlayerView != null) {
            return
        }
        val decision = FloatingMiniPlayerPolicy.evaluateEnter(buildEnterDecisionInput())
        when (decision) {
            EnterDecision.ENTER_MINI_WINDOW -> showMiniWindow()
            EnterDecision.FALLBACK_BACKGROUND_AUDIO_NO_PERMISSION -> showNoPermissionFallbackOnce()
            EnterDecision.DO_NOT_ENTER -> Unit
        }
    }

    fun onAppEnteredForeground() {
        hasShownFallbackToastInCurrentBackground = false
        dismiss(pausePlayback = false)
    }

    fun maximizeToFullScreen() {
        if (isReleased) {
            return
        }
        val snapshot = AppBackgroundTracker.activeSessionSnapshot
        if (snapshot == null || !snapshot.isValid()) {
            return
        }
        dismiss(pausePlayback = false)
        overlayPermissionChecker.launchPlayerActivityFromBackground(snapshot)
    }

    fun closeByUser() {
        AppBackgroundTracker.markClosedByUserInCurrentBackground()
        dismiss(pausePlayback = true)
    }

    fun onConfigurationOrDisplayChanged() {
        if (isReleased) {
            return
        }
        val view = miniPlayerView ?: return
        val wm = overlayWindowManager ?: return
        val params = layoutParams ?: return
        val oldBounds = currentSafeBounds ?: return
        val windowCtx = overlayWindowContext ?: return

        val newBounds = overlayPermissionChecker.readSafeBounds(wm)
        if (newBounds == oldBounds) {
            return
        }
        val wasResizing = isResizing
        clearResizeSession()
        cancelSnapAnimation()
        val videoSize = rawPlayer.videoSize
        val density = windowCtx.resources.displayMetrics.density
        val newSize = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
            safeBounds = newBounds,
            density = density,
            persistedScaleFactor = preferences.getFloatingWindowScaleFactor()
        )
        val newPos = FloatingWindowCompat.resolveCornerPosition(
            corner = currentCorner,
            windowSize = newSize,
            safeBounds = newBounds,
            horizontalMarginPx = resolveHorizontalSnapMarginPx(windowCtx)
        )
        applyWindowGeometry(wm, view, params, newBounds, newSize, newPos, videoSize)
        if (wasResizing) {
            updateControlsAutoHideSchedule()
        }
    }

    fun release() {
        isReleased = true
        dismiss(pausePlayback = false)
        mainHandler.removeCallbacksAndMessages(null)
        overlayWindowManager = null
        overlayWindowContext = null
        displayManager = null
    }

    private fun buildEnterDecisionInput(): EnterDecisionInput {
        return EnterDecisionInput(
            isBackgroundPlaybackEnabled = preferences.isBackgroundPlaybackEnabled(),
            isFloatingWindowSwitchEnabled = preferences.isFloatingWindowSwitchChecked(),
            canDrawOverlays = overlayPermissionChecker.canDrawOverlays(),
            isAppInBackground = AppBackgroundTracker.isAppInBackground,
            hasActivePlayerSession = AppBackgroundTracker.activeSessionSnapshot?.isValid() == true,
            isActivityFinishing = AppBackgroundTracker.isPlayerFinishing,
            isChangingConfigurations = false,
            closedByUserInCurrentBackground = AppBackgroundTracker.isClosedByUserInBackground,
            hasMediaItem = rawPlayer.mediaItemCount > 0,
            playWhenReady = rawPlayer.playWhenReady,
            playbackState = rawPlayer.playbackState
        )
    }

    private fun showMiniWindow() {
        val windowCtx = ensureOverlayWindowContext()
        val wm = ensureOverlayWindowManager(windowCtx) ?: return
        val safeBounds = overlayPermissionChecker.readSafeBounds(wm)
        val videoSize = rawPlayer.videoSize
        val density = windowCtx.resources.displayMetrics.density
        val windowSize = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
            safeBounds = safeBounds,
            density = density,
            persistedScaleFactor = preferences.getFloatingWindowScaleFactor()
        )
        val savedCorner = preferences.getFloatingWindowCorner()
        currentCorner = savedCorner
        val marginPx = resolveHorizontalSnapMarginPx(windowCtx)
        val initialPos = FloatingWindowCompat.resolveCornerPosition(
            corner = savedCorner,
            windowSize = windowSize,
            safeBounds = safeBounds,
            horizontalMarginPx = marginPx
        )
        val params = buildLayoutParams(windowSize, initialPos, keepScreenOn = isActivelyPlaying())

        val themedContext = ContextThemeWrapper(windowCtx, R.style.AppTheme)
        val view = FloatingMiniPlayerView(themedContext)
        view.setActionListener(actionListener)
        view.updateResizeHandleCorner(savedCorner)
        view.updateVideoSize(
            containerWidthPx = windowSize.widthPx,
            containerHeightPx = windowSize.heightPx,
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio
        )

        isMiniSurfaceOwned = true
        val added = runCatching {
            wm.addView(view, params)
            true
        }.getOrElse { error ->
            Log.w(TAG, "Failed to add floating mini player view", error)
            false
        }
        if (!added) {
            isMiniSurfaceOwned = false
            view.setActionListener(null)
            return
        }

        miniPlayerView = view
        layoutParams = params
        currentSafeBounds = safeBounds
        currentWindowSize = windowSize
        currentPosition = initialPos
        controlsVisible = true

        runCatching { rawPlayer.setVideoTextureView(view.textureView) }
        rawPlayer.addListener(playerListener)
        registerDisplayListener(windowCtx)

        renderCurrentState()
        startProgressPolling()
        updateControlsAutoHideSchedule()
    }

    private fun dismiss(pausePlayback: Boolean) {
        clearResizeSession()
        cancelSnapAnimation()
        stopProgressPolling()
        cancelAutoHide()
        rawPlayer.removeListener(playerListener)
        unregisterDisplayListener()

        isMiniSurfaceOwned = false
        if (pausePlayback) {
            runCatching { rawPlayer.pause() }
        }

        val view = miniPlayerView
        miniPlayerView = null
        layoutParams = null
        currentSafeBounds = null
        currentWindowSize = null
        currentPosition = null

        if (view != null) {
            view.setActionListener(null)
            runCatching { rawPlayer.clearVideoTextureView(view.textureView) }
            runCatching { overlayWindowManager?.removeViewImmediate(view) }
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun buildLayoutParams(
        size: WindowSize,
        position: WindowPosition,
        keepScreenOn: Boolean
    ): WindowManager.LayoutParams {
        val params = WindowManager.LayoutParams(
            size.widthPx,
            size.heightPx,
            FloatingWindowCompat.resolveWindowLayoutType(Build.VERSION.SDK_INT),
            computeWindowFlags(keepScreenOn),
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.x = position.x
        params.y = position.y
        params.alpha = FULL_OPAQUE_ALPHA
        configureInsetsAndCutout(params)
        return params
    }

    private fun configureInsetsAndCutout(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.fitInsetsTypes = 0
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
    }

    private fun computeWindowFlags(keepScreenOn: Boolean): Int {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return if (keepScreenOn) {
            baseFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            baseFlags
        }
    }

    private fun togglePlayPause() {
        val playbackState = runCatching { rawPlayer.playbackState }.getOrDefault(Player.STATE_IDLE)
        val itemCount = runCatching { rawPlayer.mediaItemCount }.getOrDefault(0)
        val playWhenReady = runCatching { rawPlayer.playWhenReady }.getOrDefault(false)
        Log.d(
            TAG,
            "togglePlayPause state=$playbackState playWhenReady=$playWhenReady items=$itemCount"
        )
        when {
            playbackState == Player.STATE_ENDED -> {
                runCatching {
                    rawPlayer.seekTo(0L)
                    rawPlayer.play()
                }
            }

            // 系统把服务 started 状态停掉后 controller 仍 connected，但 ExoPlayer 会 IDLE；
            // 只调 play() 是空操作，必须先 seek 回断点 + prepare（MANA-38 真机证据）。
            playbackState == Player.STATE_IDLE && itemCount > 0 -> {
                val positionMs = runCatching { rawPlayer.currentPosition }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
                Log.d(TAG, "recover IDLE player positionMs=$positionMs; seek + prepare + play")
                runCatching {
                    if (positionMs > 0L) rawPlayer.seekTo(positionMs)
                    rawPlayer.prepare()
                    rawPlayer.play()
                }.onFailure { error ->
                    Log.e(TAG, "recover IDLE player failed", error)
                }
            }

            playbackState == Player.STATE_IDLE -> {
                Log.w(TAG, "cannot resume: IDLE player has no media item")
            }

            playWhenReady || runCatching { rawPlayer.isPlaying }.getOrDefault(false) -> {
                runCatching { rawPlayer.pause() }
            }

            else -> runCatching { rawPlayer.play() }
        }
        controlsVisible = true
        updateKeepScreenOnFlag()
        renderCurrentState()
        updateControlsAutoHideSchedule()
    }

    private fun handleSingleTap() {
        controlsVisible = !controlsVisible
        renderCurrentState()
        updateControlsAutoHideSchedule()
    }

    private fun handleDragOffset(deltaRawX: Int, deltaRawY: Int) {
        val wm = overlayWindowManager ?: return
        val view = miniPlayerView ?: return
        val params = layoutParams ?: return
        val size = currentWindowSize ?: return
        val bounds = currentSafeBounds ?: return

        // Allow dragging freely across safeBounds (beyond movementBounds vertical margins);
        // on release the window smoothly snaps back to one of the four movementBounds corners.
        val clamped = FloatingWindowCompat.clampPosition(
            x = dragStartX + deltaRawX,
            y = dragStartY + deltaRawY,
            windowSize = size,
            safeBounds = bounds
        )
        if (clamped == currentPosition) {
            return
        }
        currentPosition = clamped
        params.x = clamped.x
        params.y = clamped.y
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun snapToNearestCornerAndPersist(velocityX: Float, velocityY: Float) {
        val pos = currentPosition ?: return
        val size = currentWindowSize ?: return
        val bounds = currentSafeBounds ?: return
        val windowCtx = overlayWindowContext ?: return

        val density = windowCtx.resources.displayMetrics.density
        val targetCorner = FloatingWindowCompat.resolveNearestCorner(
            position = pos,
            windowSize = size,
            safeBounds = bounds,
            velocityX = velocityX,
            velocityY = velocityY,
            density = density
        )
        currentCorner = targetCorner
        preferences.setFloatingWindowCorner(targetCorner)
        miniPlayerView?.updateResizeHandleCorner(targetCorner)

        val targetPos = FloatingWindowCompat.resolveCornerPosition(
            corner = targetCorner,
            windowSize = size,
            safeBounds = bounds,
            horizontalMarginPx = resolveHorizontalSnapMarginPx(windowCtx)
        )
        if (targetPos == pos) {
            return
        }
        animateSnapTo(pos, targetPos)
    }

    private fun handleResizeStart() {
        if (isReleased) {
            return
        }
        cancelSnapAnimation()
        cancelAutoHide()
        val size = currentWindowSize ?: return
        val pos = currentPosition ?: return
        val bounds = currentSafeBounds ?: return
        val windowCtx = overlayWindowContext ?: return
        val videoSize = rawPlayer.videoSize
        isResizing = true
        resizeStartSize = size
        resizeStartPosition = pos
        resizeBounds = FloatingWindowResizeMath.computeResizeBounds(
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
            safeBounds = bounds,
            density = windowCtx.resources.displayMetrics.density
        )
    }

    private fun handleResizeOffset(deltaRawX: Int, deltaRawY: Int) {
        if (isReleased || !isResizing) {
            return
        }
        val wm = overlayWindowManager ?: return
        val view = miniPlayerView ?: return
        val params = layoutParams ?: return
        val bounds = currentSafeBounds ?: return
        val startSize = resizeStartSize ?: return
        val startPos = resizeStartPosition ?: return
        val activeResizeBounds = resizeBounds ?: return

        val geometry = FloatingWindowResizeMath.computeHandleResizedGeometry(
            corner = currentCorner,
            startSize = startSize,
            startPosition = startPos,
            deltaRawX = deltaRawX.toFloat(),
            deltaRawY = deltaRawY.toFloat(),
            resizeBounds = activeResizeBounds,
            safeBounds = bounds
        )
        if (geometry.size == currentWindowSize && geometry.position == currentPosition) {
            return
        }
        applyWindowGeometry(
            wm = wm,
            view = view,
            params = params,
            bounds = bounds,
            size = geometry.size,
            position = geometry.position,
            videoSize = rawPlayer.videoSize
        )
    }

    private fun handleResizeEnd() {
        if (isReleased || !isResizing) {
            clearResizeSession()
            return
        }
        val finalSize = currentWindowSize
        val currentPos = currentPosition
        val bounds = currentSafeBounds
        val windowCtx = overlayWindowContext
        clearResizeSession()

        // Only user-completed handle drags persist the global scale factor (3A).
        if (finalSize != null && windowCtx != null) {
            val videoSize = rawPlayer.videoSize
            val scaleFactor = FloatingWindowResizeMath.computeScaleFactorFromWidth(
                widthPx = finalSize.widthPx,
                videoWidth = videoSize.width,
                videoHeight = videoSize.height,
                pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
                density = windowCtx.resources.displayMetrics.density
            )
            preferences.setFloatingWindowScaleFactor(scaleFactor)
        }
        if (finalSize != null && currentPos != null && bounds != null && windowCtx != null) {
            val targetPos = FloatingWindowCompat.resolveCornerPosition(
                corner = currentCorner,
                windowSize = finalSize,
                safeBounds = bounds,
                horizontalMarginPx = resolveHorizontalSnapMarginPx(windowCtx)
            )
            if (targetPos != currentPos) {
                animateSnapTo(currentPos, targetPos)
            }
        }
        updateControlsAutoHideSchedule()
    }

    private fun handleResizeCancel() {
        if (isReleased || !isResizing) {
            clearResizeSession()
            return
        }
        val startSize = resizeStartSize
        val startPos = resizeStartPosition
        val wm = overlayWindowManager
        val view = miniPlayerView
        val params = layoutParams
        val bounds = currentSafeBounds
        val windowCtx = overlayWindowContext
        clearResizeSession()

        if (startSize != null && startPos != null && wm != null && view != null &&
            params != null && bounds != null && windowCtx != null
        ) {
            applyWindowGeometry(
                wm = wm,
                view = view,
                params = params,
                bounds = bounds,
                size = startSize,
                position = startPos,
                videoSize = rawPlayer.videoSize
            )
            val targetPos = FloatingWindowCompat.resolveCornerPosition(
                corner = currentCorner,
                windowSize = startSize,
                safeBounds = bounds,
                horizontalMarginPx = resolveHorizontalSnapMarginPx(windowCtx)
            )
            if (targetPos != startPos) {
                animateSnapTo(startPos, targetPos)
            }
        }
        updateControlsAutoHideSchedule()
    }

    private fun clearResizeSession() {
        isResizing = false
        resizeStartSize = null
        resizeStartPosition = null
        resizeBounds = null
    }

    private fun animateSnapTo(startPos: WindowPosition, targetPos: WindowPosition) {
        cancelSnapAnimation()
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FloatingWindowConfig.SNAP_ANIMATION_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val fraction = animation.animatedValue as? Float ?: return@addUpdateListener
                applyInterpolatedPosition(startPos, targetPos, fraction)
            }
        }
        snapAnimator = animator
        animator.start()
    }

    private fun applyInterpolatedPosition(
        startPos: WindowPosition,
        targetPos: WindowPosition,
        fraction: Float
    ) {
        if (isReleased) {
            cancelSnapAnimation()
            return
        }
        val wm = overlayWindowManager ?: return
        val view = miniPlayerView ?: return
        val params = layoutParams ?: return

        val nextX = (startPos.x + (targetPos.x - startPos.x) * fraction).roundToInt()
        val nextY = (startPos.y + (targetPos.y - startPos.y) * fraction).roundToInt()
        val nextPos = WindowPosition(nextX, nextY)
        if (nextPos == currentPosition) {
            return
        }
        currentPosition = nextPos
        params.x = nextX
        params.y = nextY
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun cancelSnapAnimation() {
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun resolveHorizontalSnapMarginPx(windowCtx: Context): Int {
        val density = windowCtx.resources.displayMetrics.density
        return (FloatingWindowCompat.DEFAULT_EDGE_MARGIN_DP * density).roundToInt()
    }

    private fun onPlaybackStateUpdated() {
        if (isReleased || miniPlayerView == null) {
            return
        }
        if (!isActivelyPlaying()) {
            controlsVisible = true
        }
        updateKeepScreenOnFlag()
        renderCurrentState()
        updateControlsAutoHideSchedule()
    }

    private fun handleVideoSizeChanged(videoSize: VideoSize) {
        if (isReleased) {
            return
        }
        val view = miniPlayerView ?: return
        val wm = overlayWindowManager ?: return
        val params = layoutParams ?: return
        val bounds = currentSafeBounds ?: return
        val windowCtx = overlayWindowContext ?: return

        val wasResizing = isResizing
        clearResizeSession()
        cancelSnapAnimation()
        val density = windowCtx.resources.displayMetrics.density
        val newSize = FloatingWindowResizeMath.resolveWindowSize(
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
            safeBounds = bounds,
            density = density,
            persistedScaleFactor = preferences.getFloatingWindowScaleFactor()
        )
        val alignedPos = FloatingWindowCompat.resolveCornerPosition(
            corner = currentCorner,
            windowSize = newSize,
            safeBounds = bounds,
            horizontalMarginPx = resolveHorizontalSnapMarginPx(windowCtx)
        )
        applyWindowGeometry(wm, view, params, bounds, newSize, alignedPos, videoSize)
        if (wasResizing) {
            updateControlsAutoHideSchedule()
        }
    }

    private fun applyWindowGeometry(
        wm: WindowManager,
        view: FloatingMiniPlayerView,
        params: WindowManager.LayoutParams,
        bounds: SafeBounds,
        size: WindowSize,
        position: WindowPosition,
        videoSize: VideoSize
    ) {
        currentSafeBounds = bounds
        currentWindowSize = size
        currentPosition = position
        params.width = size.widthPx
        params.height = size.heightPx
        params.x = position.x
        params.y = position.y
        view.updateVideoSize(
            containerWidthPx = size.widthPx,
            containerHeightPx = size.heightPx,
            videoWidth = videoSize.width,
            videoHeight = videoSize.height,
            pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio
        )
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun updateKeepScreenOnFlag() {
        val wm = overlayWindowManager ?: return
        val view = miniPlayerView ?: return
        val params = layoutParams ?: return
        val targetFlags = computeWindowFlags(keepScreenOn = isActivelyPlaying())
        if (params.flags == targetFlags) {
            return
        }
        params.flags = targetFlags
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun renderCurrentState() {
        val view = miniPlayerView ?: return
        val playbackState = rawPlayer.playbackState
        val isEnded = playbackState == Player.STATE_ENDED
        val isBuffering = playbackState == Player.STATE_BUFFERING
        val isPlaying = rawPlayer.playWhenReady && !isEnded &&
            (rawPlayer.isPlaying || playbackState == Player.STATE_READY || isBuffering)
        view.render(
            FloatingMiniPlayerUiState(
                isShowing = true,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                isEnded = isEnded,
                controlsVisible = controlsVisible,
                progressPermille = computeProgressPermille()
            )
        )
    }

    private fun computeProgressPermille(): Int {
        val duration = rawPlayer.duration
        if (duration <= 0L || duration == C.TIME_UNSET) {
            return 0
        }
        val position = rawPlayer.currentPosition.coerceAtLeast(0L)
        return ((position * PROGRESS_SCALE) / duration).toInt().coerceIn(0, PROGRESS_SCALE)
    }

    private fun isActivelyPlaying(): Boolean {
        val state = rawPlayer.playbackState
        return rawPlayer.playWhenReady &&
            (state == Player.STATE_READY || state == Player.STATE_BUFFERING)
    }

    private fun startProgressPolling() {
        mainHandler.removeCallbacks(progressPollRunnable)
        mainHandler.postDelayed(progressPollRunnable, FloatingWindowConfig.PROGRESS_POLL_INTERVAL_MS)
    }

    private fun stopProgressPolling() {
        mainHandler.removeCallbacks(progressPollRunnable)
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(controlsAutoHideRunnable)
        mainHandler.postDelayed(
            controlsAutoHideRunnable,
            FloatingWindowConfig.CONTROLS_AUTO_HIDE_DELAY_MS
        )
    }

    private fun cancelAutoHide() {
        mainHandler.removeCallbacks(controlsAutoHideRunnable)
    }

    private fun updateControlsAutoHideSchedule() {
        if (controlsVisible && isActivelyPlaying()) {
            scheduleAutoHide()
        } else {
            cancelAutoHide()
        }
    }

    private fun ensureOverlayWindowContext(): Context {
        val existing = overlayWindowContext
        if (existing != null) {
            return existing
        }
        val created = overlayPermissionChecker.createOverlayWindowContext(serviceContext)
        overlayWindowContext = created
        return created
    }

    private fun ensureOverlayWindowManager(windowCtx: Context): WindowManager? {
        val existing = overlayWindowManager
        if (existing != null) {
            return existing
        }
        val wm = windowCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        overlayWindowManager = wm
        return wm
    }

    private fun registerDisplayListener(windowCtx: Context) {
        if (isDisplayListenerRegistered) {
            return
        }
        val dm = displayManager
            ?: (windowCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.also { displayManager = it }
            ?: return
        dm.registerDisplayListener(displayListener, mainHandler)
        isDisplayListenerRegistered = true
    }

    private fun unregisterDisplayListener() {
        if (!isDisplayListenerRegistered) {
            return
        }
        displayManager?.unregisterDisplayListener(displayListener)
        isDisplayListenerRegistered = false
    }

    private fun showNoPermissionFallbackOnce() {
        if (hasShownFallbackToastInCurrentBackground) {
            return
        }
        hasShownFallbackToastInCurrentBackground = true
        Log.w(TAG, "Overlay permission revoked; falling back to background audio playback")
        Toast.makeText(
            serviceContext.applicationContext,
            R.string.floating_window_permission_revoked_fallback,
            Toast.LENGTH_SHORT
        ).show()
    }

    companion object {
        private const val TAG = "FloatingMiniPlayerCtrl"
        private const val FULL_OPAQUE_ALPHA = 1.0f
        private const val PROGRESS_SCALE = 1000
    }
}
