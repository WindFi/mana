package me.sunzheng.mana.videoplayer.floating

import android.content.Context
import android.graphics.Outline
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
    private val progressPlayback: ProgressBar

    private val touchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val maxFlingVelocity: Float =
        ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private var actionListener: FloatingMiniPlayerActionListener? = null

    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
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
        progressPlayback = findViewById(R.id.progress_mini_playback)

        applyRoundedOutline()
        applyPrimaryTint()
        bindControlButtons()
    }

    internal fun setActionListener(listener: FloatingMiniPlayerActionListener?) {
        actionListener = listener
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
                downRawX = ev.rawX
                downRawY = ev.rawY
                isDragging = false
                initVelocityTracker(ev)
                false
            }

            MotionEvent.ACTION_MOVE -> handleInterceptMove(ev)

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                recycleVelocityTracker()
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
            MotionEvent.ACTION_MOVE -> handleTouchMove(event)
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
        isDragging = false
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    private fun handleTouchDown(event: MotionEvent): Boolean {
        downRawX = event.rawX
        downRawY = event.rawY
        isDragging = false
        if (velocityTracker == null) {
            initVelocityTracker(event)
        }
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleTouchMove(event: MotionEvent): Boolean {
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

    private fun handleTouchUp(event: MotionEvent): Boolean {
        if (isDragging) {
            trackVelocityMovement(event)
            finishDragSession(computeFlingVelocity = true)
            return false
        }
        recycleVelocityTracker()
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun handleTouchCancel(event: MotionEvent): Boolean {
        if (isDragging) {
            finishDragSession(computeFlingVelocity = false)
            return true
        }
        recycleVelocityTracker()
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
