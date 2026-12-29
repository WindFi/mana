package me.sunzheng.mana.videoplayer

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity

/**
 * Pure scheduling abstraction for [PlaybackStateManager] so debounce behavior
 * (auto-save, pause debounce, seek debounce) can be tested deterministically on JVM.
 */
internal interface PlaybackSaveScheduler {
    fun schedule(task: Runnable, delayMs: Long)
    fun cancel(task: Runnable)
    fun cancelAll()
}

internal class MainLooperPlaybackSaveScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper())
) : PlaybackSaveScheduler {
    override fun schedule(task: Runnable, delayMs: Long) {
        handler.removeCallbacks(task)
        handler.postDelayed(task, delayMs)
    }

    override fun cancel(task: Runnable) {
        handler.removeCallbacks(task)
    }

    override fun cancelAll() {
        handler.removeCallbacksAndMessages(null)
    }
}

/**
 * Pure guard for playback progress writes.
 * Prevents unknown duration or unplayed 0s exits from overwriting existing resume points.
 */
internal fun shouldPersistPlaybackProgress(
    positionMs: Long,
    durationMs: Long,
    isFinished: Boolean = false
): Boolean {
    if (durationMs <= 0L) return false
    if (isFinished) return true
    return positionMs > 0L
}

/**
 * Manages playback state tracking, watch progress management, and auto-save functionality.
 * Saves detach from Activity LiveData lifecycle by routing through
 * [VideoPlayerVideoModel.saveWatchProgressDirect].
 *
 * Can work with either PlayerController (direct) or Player (from MediaController).
 */
class PlaybackStateManager internal constructor(
    private val player: Player,
    private val viewModel: VideoPlayerVideoModel,
    @Suppress("UNUSED_PARAMETER") lifecycleOwner: LifecycleOwner?,
    private val scheduler: PlaybackSaveScheduler
) {
    constructor(
        player: Player,
        viewModel: VideoPlayerVideoModel,
        lifecycleOwner: LifecycleOwner
    ) : this(
        player = player,
        viewModel = viewModel,
        lifecycleOwner = lifecycleOwner,
        scheduler = MainLooperPlaybackSaveScheduler()
    )

    private val saveWatchProgressRunnable = Runnable {
        if (isPlayerConnectionUsable()) {
            saveWatchProgress()
            scheduleNextSave()
        } else {
            // Stop rescheduling once MediaController is disconnected.
            Log.d(TAG, "auto-save stopped: player connection is gone")
        }
    }

    private val pauseSaveRunnable = Runnable {
        if (isPlayerConnectionUsable()) {
            saveWatchProgress()
        }
    }

    private val seekSaveRunnable = Runnable {
        if (isPlayerConnectionUsable()) {
            saveWatchProgress()
        }
    }

    private var currentEpisodeEntity: EpisodeEntity? = null
    private var currentWatchProgressEntity: WatchProgressEntity? = null
    private var lastKnownDurationMs: Long = 0L

    var bangumiId: String = ""
        private set

    fun startTracking(
        episodeEntity: EpisodeEntity,
        watchProgressEntity: WatchProgressEntity? = null,
        bangumiId: String? = null
    ) {
        currentEpisodeEntity = episodeEntity
        currentWatchProgressEntity = watchProgressEntity
        lastKnownDurationMs = 0L

        this.bangumiId = bangumiId ?: (episodeEntity.bangumiId?.toString() ?: "")

        scheduleNextSave()
    }

    fun stopTracking() {
        cancelPendingDebouncedSaves()
        if (isPlayerConnectionUsable()) {
            saveWatchProgress()
        }

        scheduler.cancel(saveWatchProgressRunnable)

        currentEpisodeEntity = null
        currentWatchProgressEntity = null
        lastKnownDurationMs = 0L
    }

    private fun saveWatchProgress(isFinishedOverride: Boolean? = null) {
        val episodeEntity = currentEpisodeEntity ?: return
        val activeBangumiId = this.bangumiId.takeIf { it.isNotEmpty() } ?: return

        runCatching {
            val rawDuration = player.duration
            if (rawDuration > 0L) {
                lastKnownDurationMs = rawDuration
            }
            val effectiveDurationMs = if (rawDuration > 0L) {
                rawDuration
            } else if (isFinishedOverride == true) {
                lastKnownDurationMs
            } else {
                rawDuration
            }
            val currentPositionMs = player.currentPosition.coerceAtLeast(0L)
            val isFinished = isFinishedOverride == true

            if (!shouldPersistPlaybackProgress(currentPositionMs, effectiveDurationMs, isFinished)) {
                return
            }

            val durationSec = effectiveDurationMs / 1000f
            val positionSec = if (isFinished) durationSec else (currentPositionMs / 1000f)

            viewModel.saveWatchProgressDirect(
                bangumiId = activeBangumiId,
                episodeEntity = episodeEntity,
                lastWatchPosition = positionSec,
                duration = durationSec,
                watchprocessEntity = currentWatchProgressEntity,
                isFinishedOverride = isFinishedOverride
            )
        }.onFailure { error ->
            Log.w(TAG, "saveWatchProgress skipped: player connection is not usable", error)
        }
    }

    private fun isPlayerConnectionUsable(): Boolean =
        player !is MediaController || player.isConnected

    private fun scheduleNextSave() {
        scheduler.schedule(saveWatchProgressRunnable, VideoPlayerConfig.AUTOSAVE_INTERVAL_MS)
    }

    private fun cancelPendingDebouncedSaves() {
        scheduler.cancel(pauseSaveRunnable)
        scheduler.cancel(seekSaveRunnable)
    }

    /**
     * Triggers an immediate save (before episode switch, onStop, etc.).
     */
    fun saveNow() {
        cancelPendingDebouncedSaves()
        if (isPlayerConnectionUsable()) {
            saveWatchProgress()
        }
    }

    /**
     * Schedules a debounced save when playback is paused by the user.
     */
    fun onPaused() {
        if (!isPlayerConnectionUsable()) return
        scheduler.schedule(pauseSaveRunnable, PAUSE_SAVE_DEBOUNCE_MS)
    }

    /**
     * Cancels a pending debounced pause save when playback resumes quickly.
     */
    fun onResumed() {
        scheduler.cancel(pauseSaveRunnable)
    }

    /**
     * Schedules a debounced save (1.5s) after scrubbing or gesture seeking.
     */
    fun onSeek() {
        if (!isPlayerConnectionUsable()) return
        scheduler.schedule(seekSaveRunnable, SEEK_SAVE_DEBOUNCE_MS)
    }

    /**
     * Records episode completion immediately at STATE_ENDED with position = duration,
     * percentage = 1.0f, and isFinished = true.
     */
    fun saveCompleted() {
        cancelPendingDebouncedSaves()
        if (isPlayerConnectionUsable()) {
            saveWatchProgress(isFinishedOverride = true)
        }
    }

    fun updateWatchProgressEntity(watchProgressEntity: WatchProgressEntity?) {
        currentWatchProgressEntity = watchProgressEntity
    }

    fun getCurrentEpisodeEntity(): EpisodeEntity? = currentEpisodeEntity

    fun getCurrentWatchProgressEntity(): WatchProgressEntity? = currentWatchProgressEntity

    fun release() {
        runCatching { stopTracking() }
        scheduler.cancelAll()
    }

    companion object {
        private const val TAG = "PlaybackStateManager"
        internal const val PAUSE_SAVE_DEBOUNCE_MS = 500L
        internal const val SEEK_SAVE_DEBOUNCE_MS = 1_500L
    }
}

