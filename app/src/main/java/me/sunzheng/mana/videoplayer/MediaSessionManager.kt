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
 * 服务被系统回收（`VideoPlaybackService.onDestroy`）后，已建立的 [MediaController] 会断开，
 * 但宿主仍持有旧引用；这里通过 [MediaController.Listener.onDisconnected] 显式把断链事件回传，
 * 由播放页重新连接 / 恢复播放（MANA-38）。
 */
class MediaSessionManager(private val context: Context) {

    /**
     * MediaController connected to VideoPlaybackService.
     * Building the controller binds the service.
     */
    private var mediaController: MediaController? = null

    /** 建链中的 Future；断开 / 重连时用于取消并释放，避免半连接泄漏。 */
    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** 主动 [disconnect] 时置 true，用来区分「用户/宿主主动释放」与「服务被 kill」。 */
    @Volatile
    private var released = false

    /** 连接代次：避免旧连接的回调在新连接建立后误触发。 */
    private var connectionGeneration = 0

    /**
     * Connects to VideoPlaybackService by building a MediaController.
     * The controller binds the service. Media3 shows the playback notification and enters the foreground when playback is ongoing.
     *
     * @param onConnected Callback when connection is established
     * @param onDisconnected Callback when an established connection is lost (for example the playback
     * service process was killed). Not invoked by [disconnect].
     * @param onError Callback when connection fails
     */
    @OptIn(UnstableApi::class)
    fun connect(
        onConnected: (MediaController) -> Unit,
        onDisconnected: () -> Unit = {},
        onError: (Throwable) -> Unit
    ) {
        // 先作废旧连接（含其回调），再建立新连接，避免 release 旧 controller 时误触发断链恢复。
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
                // 先让宿主在 controller 仍可读取缓存状态时保存进度 / 记录断点，再释放 controller。
                if (!released) {
                    onDisconnected()
                }
                runCatching { controller.release() }
            }

            override fun onError(controller: MediaController, error: androidx.media3.session.SessionError) {
                if (generation != connectionGeneration) {
                    return
                }
                val reason = IllegalStateException(
                    "MediaController error code=${error.code}: ${error.message}"
                )
                Log.e(TAG, "onError service=${controller.connectedToken?.serviceName}", reason)
                if (!released) {
                    onError(reason)
                }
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
                        controller.release()
                        return@addListener
                    }
                    mediaController = controller
                    Log.d(TAG, "onConnected service=${controller.connectedToken?.serviceName}")
                    onConnected(controller)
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
     * Clears the local controller reference. Playback resources stay in VideoPlaybackService until release.
     */
    fun disconnect() {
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
            // controller 尚未建好时释放 Future，避免半连接泄漏。
            runCatching { MediaController.releaseFuture(future) }
        }
    }

    private companion object {
        private const val TAG = "MediaSessionManager"
    }
}
