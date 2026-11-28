package me.sunzheng.mana.videoplayer.floating

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Media3 ForwardingPlayer wrapper guarding video surface ownership for the floating mini player.
 *
 * While [isMiniSurfaceOwned] returns true:
 * - All 5 clearVideo* calls are intercepted and ignored to block asynchronous surface-clear races
 *   from MediaController when VideoPlayerFragment detaches on background transition.
 * - The 4 setVideo* calls are intercepted only when the incoming target is null; non-null targets
 *   always pass through to [super] so foreground PlayerView can reclaim video rendering cleanly.
 * While [isMiniSurfaceOwned] returns false, all 9 methods pass through unchanged.
 */
@OptIn(UnstableApi::class)
class FloatingSurfaceGatePlayer(
    delegate: Player,
    private val isMiniSurfaceOwned: () -> Boolean
) : ForwardingPlayer(delegate) {

    override fun clearVideoSurface() {
        if (isMiniSurfaceOwned()) {
            return
        }
        super.clearVideoSurface()
    }

    override fun clearVideoSurface(surface: Surface?) {
        if (isMiniSurfaceOwned()) {
            return
        }
        super.clearVideoSurface(surface)
    }

    override fun clearVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        if (isMiniSurfaceOwned()) {
            return
        }
        super.clearVideoSurfaceHolder(surfaceHolder)
    }

    override fun clearVideoSurfaceView(surfaceView: SurfaceView?) {
        if (isMiniSurfaceOwned()) {
            return
        }
        super.clearVideoSurfaceView(surfaceView)
    }

    override fun clearVideoTextureView(textureView: TextureView?) {
        if (isMiniSurfaceOwned()) {
            return
        }
        super.clearVideoTextureView(textureView)
    }

    override fun setVideoSurface(surface: Surface?) {
        if (surface == null && isMiniSurfaceOwned()) {
            return
        }
        super.setVideoSurface(surface)
    }

    override fun setVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        if (surfaceHolder == null && isMiniSurfaceOwned()) {
            return
        }
        super.setVideoSurfaceHolder(surfaceHolder)
    }

    override fun setVideoSurfaceView(surfaceView: SurfaceView?) {
        if (surfaceView == null && isMiniSurfaceOwned()) {
            return
        }
        super.setVideoSurfaceView(surfaceView)
    }

    override fun setVideoTextureView(textureView: TextureView?) {
        if (textureView == null && isMiniSurfaceOwned()) {
            return
        }
        super.setVideoTextureView(textureView)
    }
}
