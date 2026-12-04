package me.sunzheng.mana.videoplayer

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors

/**
 * Manages MediaController connection to VideoPlaybackService.
 * Handles service connection lifecycle and provides access to MediaController.
 *
 * MANA-38 回退版：这里只记录连接 / 断链事件用于真机现场诊断，不做自动重连；
 * 播放键行为保持回退前的基线实现。
 */
@OptIn(UnstableApi::class)
class MediaSessionManager(private val context: Context) {

    /**
     * MediaController connected to VideoPlaybackService.
     * Building the controller binds the service.
     */
    private var mediaController: MediaController? = null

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
        val sessionToken = SessionToken(
            context,
            ComponentName(context, VideoPlaybackService::class.java)
        )
        val controllerListener = object : MediaController.Listener {
            override fun onDisconnected(controller: MediaController) {
                Log.d(TAG, "onDisconnected service=${controller.connectedToken?.serviceName}")
            }

            override fun onError(
                controller: MediaController,
                error: androidx.media3.session.SessionError
            ) {
                val reason = IllegalStateException(
                    "MediaController error code=${error.code}: ${error.message}"
                )
                Log.e(TAG, "onError service=${controller.connectedToken?.serviceName}", reason)
            }
        }
        Log.d(TAG, "connect: building MediaController")
        val controllerFuture = MediaController.Builder(context, sessionToken)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture.addListener(
            {
                try {
                    val controller = controllerFuture.get()
                    if (controller != null) {
                        mediaController = controller
                        Log.d(TAG, "onConnected service=${controller.connectedToken?.serviceName}")
                        onConnected(controller)
                    } else {
                        onError(IllegalStateException("MediaController is null"))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to build MediaController", e)
                    onError(e)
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
        Log.d(TAG, "disconnect: clearing local MediaController")
        mediaController = null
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

    private companion object {
        private const val TAG = "MediaSessionManager"
    }
}
