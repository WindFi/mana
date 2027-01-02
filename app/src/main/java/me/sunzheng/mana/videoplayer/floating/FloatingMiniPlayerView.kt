package me.sunzheng.mana.videoplayer.floating

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Outline
import android.graphics.Rect
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import me.sunzheng.mana.R
import kotlin.math.roundToInt

internal interface FloatingMiniPlayerActionListener {
    fun onTogglePlayPause()
    fun onMaximizeClicked()
    fun onCloseClicked()

    /** Reports screen-raw drag displacement (deltaRawX, deltaRawY) relative to touch down. */
    fun onDragOffset(deltaRawX: Int, deltaRawY: Int)
    fun onDragStart()

    /** Reports screen-space release velocity (px/s) when a drag gesture finishes. */
    fun onDragEnd(velocityX: Float, velocityY: Float)

    fun onResizeStart()

    /** Reports screen-raw resize handle displacement (deltaRawX, deltaRawY) relative to touch down. */
    fun onResizeOffset(deltaRawX: Int, deltaRawY: Int)
    fun onResizeEnd()
    fun onResizeCancel()

    fun onSingleTapSurface()
    fun onDoubleTapSurface()
}

/**
 * Custom floating mini player view encapsulating TextureView aspect-ratio fitting,
 * rounded outline clipping, control overlay rendering, and unified drag/tap/double-tap gestures.
 */
class FloatingMiniPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    val textureView: TextureView

    private val miniPlayerRoot: View
    private val progressBuffering: ProgressBar
    private val groupControls: View
    private val btnMaximize: AppCompatImageButton
    private val btnClose: AppCompatImageButton
    private val btnPlayPause: AppCompatImageButton
    private val btnResize: AppCompatImageView
    private val progressPlayback: ProgressBar

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val maxFlingVelocity: Float =
        ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private val handleHitRect = Rect()
    private var actionListener: FloatingMiniPlayerActionListener? = null

    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var downOnResizeHandle: Boolean = false
    private var isResizing: Boolean = false
    private var isDragging: Boolean = false
    private var velocityTracker: VelocityTracker? = null
    private var lastTrackedEventTime: Long = -1L

    private val gestureDetector: GestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                actionListener?.onSingleTapSurface()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                actionListener?.onDoubleTapSurface()
                return true
            }
        }
    )

    init {
        LayoutInflater.from(context).inflate(R.layout.view_floating_mini_player, this, true)
        miniPlayerRoot = findViewById(R.id.mini_player_root)
        textureView = findViewById(R.id.texture_mini_video)
        progressBuffering = findViewById(R.id.progress_mini_buffering)
        groupControls = findViewById(R.id.group_mini_controls)
        btnMaximize = findViewById(R.id.btn_mini_maximize)
        btnClose = findViewById(R.id.btn_mini_close)
        btnPlayPause = findViewById(R.id.btn_mini_play_pause)
        btnResize = findViewById(R.id.btn_mini_resize)
        progressPlayback = findViewById(R.id.progress_mini_playback)

        applyRoundedOutline()
        applyPrimaryTint()
        bindControlButtons()
    }

    internal fun setActionListener(listener: FloatingMiniPlayerActionListener?) {
        actionListener = listener
    }

    /**
     * Positions the resize handle at the inward-facing bottom corner and mirrors its diagonal
     * arrow horizontally to align with the expansion direction for the current snap corner.
     */
    @SuppressLint("RtlHardcoded")
    fun updateResizeHandleCorner(corner: FloatingWindowCorner) {
        val isLeft = FloatingWindowResizeMath.isResizeHandleOnLeft(corner)
        val isMirrored = FloatingWindowResizeMath.isResizeHandleMirrored(corner)
        val targetGravity = Gravity.BOTTOM or if (isLeft) Gravity.LEFT else Gravity.RIGHT
        val params = btnResize.layoutParams as? LayoutParams
        if (params != null && params.gravity != targetGravity) {
            params.gravity = targetGravity
            btnResize.layoutParams = params
        }
        val targetScaleX = if (isMirrored) -1f else 1f
        if (btnResize.scaleX != targetScaleX) {
            btnResize.scaleX = targetScaleX
        }
    }

    fun render(state: FloatingMiniPlayerUiState) {
        val showPause = state.isPlaying && !state.isEnded
        btnPlayPause.setImageResource(
            if (showPause) R.drawable.ic_mini_pause_24dp else R.drawable.ic_mini_play_24dp
        )
        btnPlayPause.contentDescription = context.getString(
            if (showPause) R.string.mini_player_pause else R.string.mini_player_play
        )
        btnMaximize.contentDescription = context.getString(R.string.mini_player_maximize)
        btnClose.contentDescription = context.getString(R.string.mini_player_close)
        btnResize.contentDescription = context.getString(R.string.mini_player_resize)
        progressBuffering.visibility = if (state.isBuffering) View.VISIBLE else View.GONE
        groupControls.visibility = if (state.controlsVisible) View.VISIBLE else View.GONE
        progressPlayback.progress = state.progressPermille.coerceIn(0, MAX_PROGRESS_PERMILLE)
    }

    fun updateVideoSize(
        containerWidthPx: Int,
        containerHeightPx: Int,
        videoWidth: Int,
        videoHeight: Int,
        pixelWidthHeightRatio: Float
    ) {
        val fitted = FloatingWindowCompat.computeFittedVideoSize(
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            pixelWidthHeightRatio = pixelWidthHeightRatio
        )
        if (fitted.widthPx <= 0 || fitted.heightPx <= 0) {
            return
        }
        val params = (textureView.layoutParams as? LayoutParams)
            ?: LayoutParams(fitted.widthPx, fitted.heightPx, Gravity.CENTER)
        if (params.width == fitted.widthPx && params.height == fitted.heightPx) {
            return
        }
        params.width = fitted.widthPx
        params.height = fitted.heightPx
        params.gravity = Gravity.CENTER
        textureView.layoutParams = params
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        return when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginTouchSession(ev)
                false
            }

            MotionEvent.ACTION_MOVE -> {
                if (downOnResizeHandle) {
                    false
                } else {
                    handleInterceptMove(ev)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resetTouchState()
                false
            }

            else -> false
        }
    }

    private fun handleInterceptMove(ev: MotionEvent): Boolean {
        trackVelocityMovement(ev)
        val dx = ev.rawX - downRawX
        val dy = ev.rawY - downRawY
        if (isDragging || !FloatingWindowCompat.isDragExceededSlop(dx, dy, touchSlop)) {
            return false
        }
        startDragSession(ev)
        actionListener?.onDragOffset(dx.roundToInt(), dy.roundToInt())
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleTouchDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Ignore extra pointers during single-pointer handle resize; no pinch zoom (1C).
                if (downOnResizeHandle) true else super.onTouchEvent(event)
            }

            MotionEvent.ACTION_MOVE -> handleTouchMove(event)
            MotionEvent.ACTION_POINTER_UP -> handlePointerUp(event)
            MotionEvent.ACTION_UP -> {
                if (handleTouchUp(event)) {
                    performClick()
                }
                true
            }

            MotionEvent.ACTION_CANCEL -> handleTouchCancel(event)
            else -> super.onTouchEvent(event)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        resetTouchState()
        super.onDetachedFromWindow()
    }

    private fun beginTouchSession(event: MotionEvent) {
        activePointerId = event.getPointerId(0)
        downRawX = event.rawX
        downRawY = event.rawY
        isDragging = false
        isResizing = false
        downOnResizeHandle = isHitOnResizeHandle(event)
        if (downOnResizeHandle) {
            btnResize.isPressed = true
            recycleVelocityTracker()
        } else {
            btnResize.isPressed = false
            initVelocityTracker(event)
        }
    }

    private fun endResizePointerSession() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isResizing = false
        btnResize.isPressed = false
        recycleVelocityTracker()
    }

    private fun resetTouchState() {
        endResizePointerSession()
        downOnResizeHandle = false
        isDragging = false
    }

    private fun isHitOnResizeHandle(event: MotionEvent): Boolean {
        if (!btnResize.isShown || btnResize.width <= 0 || btnResize.height <= 0) {
            return false
        }
        handleHitRect.set(0, 0, btnResize.width, btnResize.height)
        offsetDescendantRectToMyCoords(btnResize, handleHitRect)
        return handleHitRect.contains(event.x.roundToInt(), event.y.roundToInt())
    }

    private fun handleTouchDown(event: MotionEvent): Boolean {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
            beginTouchSession(event)
        }
        if (downOnResizeHandle) {
            // Do not feed handle touches to GestureDetector so taps do not toggle controls or pause.
            return true
        }
        if (velocityTracker == null) {
            initVelocityTracker(event)
        }
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleTouchMove(event: MotionEvent): Boolean {
        if (downOnResizeHandle) {
            return handleResizeMove(event)
        }
        trackVelocityMovement(event)
        val dx = event.rawX - downRawX
        val dy = event.rawY - downRawY
        if (!isDragging && FloatingWindowCompat.isDragExceededSlop(dx, dy, touchSlop)) {
            startDragSession(event)
        }
        if (isDragging) {
            actionListener?.onDragOffset(dx.roundToInt(), dy.roundToInt())
            return true
        }
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleResizeMove(event: MotionEvent): Boolean {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) {
            return true
        }
        // Only follow the initial pointer (index 0) so event.rawX/rawY stay valid across API 24-36.
        if (event.findPointerIndex(activePointerId) != 0) {
            return true
        }
        val dx = event.rawX - downRawX
        val dy = event.rawY - downRawY
        if (!isResizing) {
            if (!btnResize.isShown) {
                endResizePointerSession()
                return true
            }
            if (!FloatingWindowCompat.isDragExceededSlop(dx, dy, touchSlop)) {
                return true
            }
            isResizing = true
            actionListener?.onResizeStart()
        }
        actionListener?.onResizeOffset(dx.roundToInt(), dy.roundToInt())
        return true
    }

    private fun handlePointerUp(event: MotionEvent): Boolean {
        if (!downOnResizeHandle) {
            return super.onTouchEvent(event)
        }
        val liftedPointerId = event.getPointerId(event.actionIndex)
        if (liftedPointerId == activePointerId) {
            if (isResizing) {
                actionListener?.onResizeEnd()
            }
            // Keep downOnResizeHandle true so residual pointers are ignored until final UP/CANCEL.
            endResizePointerSession()
        }
        return true
    }

    private fun handleTouchUp(event: MotionEvent): Boolean {
        if (downOnResizeHandle) {
            if (activePointerId != MotionEvent.INVALID_POINTER_ID && isResizing) {
                actionListener?.onResizeEnd()
            }
            resetTouchState()
            return false
        }
        if (isDragging) {
            trackVelocityMovement(event)
            finishDragSession(computeFlingVelocity = true)
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return false
        }
        resetTouchState()
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleTouchCancel(event: MotionEvent): Boolean {
        if (downOnResizeHandle) {
            if (activePointerId != MotionEvent.INVALID_POINTER_ID && isResizing) {
                actionListener?.onResizeCancel()
            }
            resetTouchState()
            return true
        }
        if (isDragging) {
            finishDragSession(computeFlingVelocity = false)
            activePointerId = MotionEvent.INVALID_POINTER_ID
            return true
        }
        resetTouchState()
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun startDragSession(sourceEvent: MotionEvent) {
        isDragging = true
        cancelGestureDetector(sourceEvent)
        actionListener?.onDragStart()
    }

    private fun finishDragSession(computeFlingVelocity: Boolean) {
        isDragging = false
        var vx = 0f
        var vy = 0f
        if (computeFlingVelocity) {
            velocityTracker?.let { tracker ->
                tracker.computeCurrentVelocity(VELOCITY_UNITS_PER_SECOND, maxFlingVelocity)
                vx = tracker.xVelocity
                vy = tracker.yVelocity
            }
        }
        recycleVelocityTracker()
        actionListener?.onDragEnd(vx, vy)
    }

    private fun initVelocityTracker(event: MotionEvent) {
        recycleVelocityTracker()
        velocityTracker = VelocityTracker.obtain()
        trackVelocityMovement(event)
    }

    private fun trackVelocityMovement(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        if (event.eventTime == lastTrackedEventTime) {
            return
        }
        lastTrackedEventTime = event.eventTime
        // Translate to screen-raw coordinates so moving the overlay window does not distort velocity.
        val screenEvent = MotionEvent.obtain(event)
        screenEvent.setLocation(event.rawX, event.rawY)
        tracker.addMovement(screenEvent)
        screenEvent.recycle()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
        lastTrackedEventTime = -1L
    }

    private fun cancelGestureDetector(sourceEvent: MotionEvent) {
        val cancelEvent = MotionEvent.obtain(sourceEvent)
        cancelEvent.action = MotionEvent.ACTION_CANCEL
        gestureDetector.onTouchEvent(cancelEvent)
        cancelEvent.recycle()
    }

    private fun applyRoundedOutline() {
        val radiusPx = FloatingWindowConfig.CORNER_RADIUS_DP * resources.displayMetrics.density
        miniPlayerRoot.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        miniPlayerRoot.clipToOutline = true
    }

    private fun applyPrimaryTint() {
        val primaryTint = ContextCompat.getColorStateList(context, R.color.colorPrimary)
        progressPlayback.progressTintList = primaryTint
        progressBuffering.indeterminateTintList = primaryTint
    }

    private fun bindControlButtons() {
        btnPlayPause.setOnClickListener { actionListener?.onTogglePlayPause() }
        btnMaximize.setOnClickListener { actionListener?.onMaximizeClicked() }
        btnClose.setOnClickListener { actionListener?.onCloseClicked() }
    }

    companion object {
        private const val MAX_PROGRESS_PERMILLE = 1000
        private const val VELOCITY_UNITS_PER_SECOND = 1000
    }
}
