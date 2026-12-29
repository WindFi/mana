package me.sunzheng.mana.ui.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.utils.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Minimal instrumentation test for MANA-88 verifying host window `FLAG_KEEP_SCREEN_ON` and
 * `PlayerView.keepScreenOn` across idle, playing (without any brightness gesture), paused,
 * resumed, and stopped (`onStop`) states.
 *
 * Uses a temporary local silent PCM WAV file so the test runs deterministically on AVDs without
 * login state or external streaming servers.
 */
@RunWith(AndroidJUnit4::class)
class VideoPlayerKeepScreenOnTest {

    @Test
    fun hostWindowKeepScreenOnFollowsPlaybackAndLifecycleWithoutBrightnessGesture() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val globalPrefs = appContext.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        )
        val hadHost = globalPrefs.contains(PreferenceManager.Global.STR_KEY_HOST)
        val previousHost = globalPrefs.getString(PreferenceManager.Global.STR_KEY_HOST, null)
        if (previousHost.isNullOrBlank()) {
            globalPrefs.edit()
                .putString(PreferenceManager.Global.STR_KEY_HOST, PLACEHOLDER_HOST)
                .commit()
        }

        val silentWav = writeSilentWavFile(appContext.cacheDir)
        try {
            val intent = VideoPlayerActivity.newInstance(
                context = appContext,
                position = 0,
                bangumiId = UUID.fromString(TEST_BANGUMI_ID),
                episodeId = UUID.fromString(TEST_EPISODE_ID),
            )
            ActivityScenario.launch<VideoPlayerActivity>(intent).use { scenario ->
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.waitForIdleSync()

                // 1. Wait until MediaController connects, PlayerView attaches, and host is started;
                // idle state before playback must not lock screen on.
                waitUntil(
                    timeoutMs = CONNECT_TIMEOUT_MS,
                    failureMessage = {
                        "Timed out waiting for VideoPlayerActivity readiness: ${snapshotState(scenario)}"
                    },
                ) {
                    var ready = false
                    scenario.onActivity { activity ->
                        ready = activity.getMediaControllerForTesting()?.isConnected == true &&
                            activity.isPlayerViewKeepScreenOnForTesting() != null &&
                            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    }
                    ready
                }

                try {
                    scenario.onActivity { activity ->
                        val state = activity.keepScreenOnDebugStateForTesting()
                        assertFalse(
                            "Idle player before playback must not hold FLAG_KEEP_SCREEN_ON ($state)",
                            hasKeepScreenOnFlag(activity),
                        )
                        assertEquals(
                            "Idle player must keep PlayerView.keepScreenOn=false ($state)",
                            false,
                            activity.isPlayerViewKeepScreenOnForTesting(),
                        )

                        val controller = checkNotNull(activity.getMediaControllerForTesting())
                        controller.repeatMode = Player.REPEAT_MODE_ONE
                        controller.setMediaItem(
                            MediaItem.Builder()
                                .setUri(Uri.fromFile(silentWav))
                                .setMimeType(MimeTypes.AUDIO_WAV)
                                .build(),
                        )
                        controller.prepare()
                        controller.play()
                    }

                    // 2. Playing without any brightness gesture must hold FLAG_KEEP_SCREEN_ON.
                    waitUntil(
                        timeoutMs = PLAYBACK_STATE_TIMEOUT_MS,
                        failureMessage = {
                            "Timed out waiting for silent WAV playback to start: ${snapshotState(scenario)}"
                        },
                    ) {
                        var playing = false
                        scenario.onActivity { activity ->
                            val controller = activity.getMediaControllerForTesting()
                            playing = controller?.isConnected == true &&
                                controller.playbackState == Player.STATE_READY &&
                                controller.isPlaying
                        }
                        playing
                    }
                    instrumentation.waitForIdleSync()

                    scenario.onActivity { activity ->
                        val state = activity.keepScreenOnDebugStateForTesting()
                        val controller = checkNotNull(activity.getMediaControllerForTesting())
                        assertTrue(
                            "Host must stay STARTED/RESUMED while asserting playing keep-screen-on ($state)",
                            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                        )
                        assertTrue(
                            "Controller must remain playing while asserting keep-screen-on ($state)",
                            controller.isPlaying,
                        )
                        assertTrue(
                            "Playing state without brightness gesture must hold FLAG_KEEP_SCREEN_ON ($state)",
                            hasKeepScreenOnFlag(activity),
                        )
                        assertEquals(
                            "Playing state must keep PlayerView.keepScreenOn=true ($state)",
                            true,
                            activity.isPlayerViewKeepScreenOnForTesting(),
                        )

                        // 3. Pause playback.
                        controller.pause()
                    }

                    waitUntil(
                        timeoutMs = PLAYBACK_STATE_TIMEOUT_MS,
                        failureMessage = {
                            "Timed out waiting for player to pause: ${snapshotState(scenario)}"
                        },
                    ) {
                        var paused = false
                        scenario.onActivity { activity ->
                            val controller = activity.getMediaControllerForTesting()
                            paused = controller != null &&
                                !controller.isPlaying &&
                                !controller.playWhenReady
                        }
                        paused
                    }
                    instrumentation.waitForIdleSync()

                    scenario.onActivity { activity ->
                        val state = activity.keepScreenOnDebugStateForTesting()
                        assertFalse(
                            "Paused state must clear FLAG_KEEP_SCREEN_ON to allow screen timeout ($state)",
                            hasKeepScreenOnFlag(activity),
                        )
                        assertEquals(
                            "Paused state must keep PlayerView.keepScreenOn=false ($state)",
                            false,
                            activity.isPlayerViewKeepScreenOnForTesting(),
                        )

                        // 4. Resume playback; keep-screen-on must turn back on.
                        val controller = checkNotNull(activity.getMediaControllerForTesting())
                        controller.play()
                    }

                    waitUntil(
                        timeoutMs = PLAYBACK_STATE_TIMEOUT_MS,
                        failureMessage = {
                            "Timed out waiting for player to resume: ${snapshotState(scenario)}"
                        },
                    ) {
                        var playing = false
                        scenario.onActivity { activity ->
                            val controller = activity.getMediaControllerForTesting()
                            playing = controller?.isConnected == true &&
                                controller.playbackState == Player.STATE_READY &&
                                controller.isPlaying
                        }
                        playing
                    }
                    instrumentation.waitForIdleSync()

                    scenario.onActivity { activity ->
                        val state = activity.keepScreenOnDebugStateForTesting()
                        val controller = checkNotNull(activity.getMediaControllerForTesting())
                        assertTrue(
                            "Host must stay STARTED/RESUMED while asserting resumed keep-screen-on ($state)",
                            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                        )
                        assertTrue(
                            "Controller must remain playing while asserting resumed keep-screen-on ($state)",
                            controller.isPlaying,
                        )
                        assertTrue(
                            "Resumed playback must re-apply FLAG_KEEP_SCREEN_ON ($state)",
                            hasKeepScreenOnFlag(activity),
                        )
                        assertEquals(
                            "Resumed playback must keep PlayerView.keepScreenOn=true ($state)",
                            true,
                            activity.isPlayerViewKeepScreenOnForTesting(),
                        )
                    }

                    // 5. Move host to CREATED (triggers onStop); keep-screen-on must be cleared.
                    scenario.moveToState(Lifecycle.State.CREATED)
                    instrumentation.waitForIdleSync()

                    scenario.onActivity { activity ->
                        val state = activity.keepScreenOnDebugStateForTesting()
                        assertFalse(
                            "Stopped host (onStop) must not hold FLAG_KEEP_SCREEN_ON ($state)",
                            hasKeepScreenOnFlag(activity),
                        )
                        assertEquals(
                            "Stopped host (onStop) must keep PlayerView.keepScreenOn=false ($state)",
                            false,
                            activity.isPlayerViewKeepScreenOnForTesting(),
                        )
                    }
                } finally {
                    runCatching {
                        scenario.onActivity { activity ->
                            activity.getMediaControllerForTesting()?.let { controller ->
                                if (controller.isConnected) {
                                    controller.repeatMode = Player.REPEAT_MODE_OFF
                                    controller.stop()
                                    controller.clearMediaItems()
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            silentWav.delete()
            val editor = globalPrefs.edit()
            if (hadHost) {
                editor.putString(PreferenceManager.Global.STR_KEY_HOST, previousHost)
            } else {
                editor.remove(PreferenceManager.Global.STR_KEY_HOST)
            }
            editor.commit()
        }
    }

    private fun hasKeepScreenOnFlag(activity: VideoPlayerActivity): Boolean =
        (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0

    private fun snapshotState(scenario: ActivityScenario<VideoPlayerActivity>): String {
        var snapshot = "unavailable"
        runCatching {
            scenario.onActivity { activity ->
                snapshot = activity.keepScreenOnDebugStateForTesting()
            }
        }
        return snapshot
    }

    private fun waitUntil(
        timeoutMs: Long,
        failureMessage: () -> String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) {
                return
            }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        if (!condition()) {
            fail(failureMessage())
        }
    }

    private fun writeSilentWavFile(cacheDir: File): File {
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val durationSeconds = 15
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = byteRate * durationSeconds

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val file = File(cacheDir, "mana88_keep_screen_on_silence.wav")
        file.outputStream().use { out ->
            out.write(header)
            out.write(ByteArray(dataSize))
        }
        return file
    }

    private companion object {
        const val PLACEHOLDER_HOST = "https://example.invalid/"
        const val TEST_BANGUMI_ID = "00000000-0000-0000-0000-000000000001"
        const val TEST_EPISODE_ID = "00000000-0000-0000-0000-000000000002"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val PLAYBACK_STATE_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 100L
    }
}
