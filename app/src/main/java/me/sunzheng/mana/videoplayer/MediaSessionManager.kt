package me.sunzheng.mana.videoplayer

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/**
 * Manages MediaController connection to VideoPlaybackService.
 * Handles service connection lifecycle and provides access to MediaController.
 *
 * MANA-38：保留连接 / 断链诊断日志，不做自动重连；但 controller / 建链 Future 必须在
 * 主动断开与断链时释放，避免 Activity 销毁后仍持有 binder / context（CR-02）。
 */
@OptIn(UnstableApi::class)
class MediaSessionManager(private val context: Context) {

    /**
     * MediaController connected to VideoPlaybackService.
     * Building the controller binds the service.
     */
    private var mediaController: MediaController? = null

    /** 建链中的 Future；Activity 销毁 / 主动断开时需要 releaseFuture，避免迟到回调。 */
    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** 连接代次：旧 Future / 旧 listener 的迟到回调直接丢弃。 */
    private var connectionGeneration = 0

    /** 主动 disconnect 时置 true，避免已释放 Future 仍回调 onConnected。 */
    private var released = false

    /**
     * Connects to VideoPlaybackService by building a MediaController.
     * The controller binds the service. Media3 shows the playback notification and enters the foreground when playback is ongoing.
     *
     * @param onConnected Callback when connection is established
     * @param onError Callback when connection fails
     */
    fun connect(
        onConnected: (MediaController) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        // 先作废旧连接 / 旧回调，再建新连接，避免 Activity 销毁后旧 Future 仍回调 onConnected。
        released = true
        connectionGeneration++
        releaseController()
        released = false
        val generation = connectionGeneration

        val sessionToken = SessionToken(
            context,
            ComponentName(context, VideoPlaybackService::class.java)
        )
        val controllerListener = object : MediaController.Listener {
            override fun onDisconnected(controller: MediaController) {
                if (generation != connectionGeneration) {
                    return
                }
                Log.d(TAG, "onDisconnected service=${controller.connectedToken?.serviceName}")
                if (mediaController === controller) {
                    mediaController = null
                }
                controllerFuture = null
                runCatching { controller.release() }
            }

            override fun onError(
                controller: MediaController,
                error: androidx.media3.session.SessionError
            ) {
                if (generation != connectionGeneration) {
                    return
                }
                val reason = IllegalStateException(
                    "MediaController error code=${error.code}: ${error.message}"
                )
                Log.e(TAG, "onError service=${controller.connectedToken?.serviceName}", reason)
            }
        }
        Log.d(TAG, "connect: building MediaController generation=$generation")
        val future = MediaController.Builder(context, sessionToken)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                try {
                    val controller = future.get()
                    if (released || generation != connectionGeneration) {
                        // Activity 已销毁 / 已主动断开：迟到 controller 直接释放。
                        runCatching { controller.release() }
                        return@addListener
                    }
                    if (controller != null) {
                        mediaController = controller
                        Log.d(TAG, "onConnected service=${controller.connectedToken?.serviceName}")
                        onConnected(controller)
                    } else {
                        onError(IllegalStateException("MediaController is null"))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to build MediaController", e)
                    if (!released && generation == connectionGeneration) {
                        onError(e)
                    }
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    /**
     * Disconnects from the service.
     * Releases the controller / pending Future. Playback resources stay in VideoPlaybackService until release.
     */
    fun disconnect() {
        Log.d(TAG, "disconnect: release local MediaController")
        released = true
        connectionGeneration++
        releaseController()
    }

    /**
     * Gets the current MediaController instance.
     * Returns null if not connected.
     */
    fun getController(): MediaController? = mediaController

    /**
     * Gets the player from MediaController.
     * MediaController implements Player interface directly.
     * Returns null if not connected.
     */
    fun getPlayer(): Player? = mediaController

    /**
     * Checks if currently connected to the service.
     */
    fun isConnected(): Boolean = mediaController?.isConnected == true

    private fun releaseController() {
        val controller = mediaController
        val future = controllerFuture
        mediaController = null
        controllerFuture = null
        if (controller != null) {
            runCatching { controller.release() }
        } else if (future != null) {
            // controller 尚未建好时释放 Future，避免 Activity 销毁后仍回调 onConnected。
            runCatching { MediaController.releaseFuture(future) }
        }
    }

    private companion object {
        private const val TAG = "MediaSessionManager"
    }
}
