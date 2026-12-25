package me.sunzheng.mana.ui.feedback

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.sunzheng.mana.FeedbackActivity
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.feedback.FeedbackReason
import me.sunzheng.mana.feedback.FeedbackUiState
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor
import me.sunzheng.mana.ui.theme.ManaDarkColorScheme
import me.sunzheng.mana.ui.theme.ManaLightColorScheme
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.utils.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Instrumentation tests for [FeedbackScreen] and [FeedbackActivity] (MANA-66 / T4).
 *
 * Covers:
 * 1. Dark theme full-page container background, high-contrast top bar, radio switching, and focused
 *    text input without white-on-white inversion;
 * 2. Light theme background aligned with detail screen, brand red top bar with white content,
 *    and submit FAB visibility contract;
 * 3. Outer [InterceptPlatformTextInput] spy asserting [EditorInfo.IME_FLAG_NO_EXTRACT_UI] and
 *    [EditorInfo.IME_FLAG_NO_FULLSCREEN] when focusing [FeedbackScreenTestTags.CONTENT_INPUT];
 * 4. [FeedbackActivity] host contract: [ComponentActivity] subclass (not [AppCompatActivity]) and
 *    `window.decorView.isForceDarkAllowed == false` on API 29+;
 * 5. Compact landscape viewport scrolling keeping 2-line input fully visible without FAB overlap;
 * 6. [FeedbackActivity] saving and restoring draft reason/content across recreation and fresh state.
 */
@RunWith(AndroidJUnit4::class)
class FeedbackScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun darkThemeUsesDarkBackgroundAndReadableTopBarAndHighContrastFocusedInput() {
        var state by mutableStateOf(FeedbackUiState())
        var capturedScheme: ColorScheme? = null
        var brandContainer: Color? = null
        var brandContent: Color? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                capturedScheme = MaterialTheme.colorScheme
                brandContainer = LocalManaBrandContainerColor.current
                brandContent = LocalManaBrandContentColor.current
                FeedbackScreen(
                    state = state,
                    onReasonSelected = { reason ->
                        state = state.copy(
                            reason = reason,
                            content = if (reason == FeedbackReason.OTHER) state.content else "",
                        )
                    },
                    onContentChanged = { content ->
                        state = state.copy(content = content)
                    },
                    onSubmit = {},
                    onBack = {},
                    onMessageConsumed = {},
                    onSubmitted = {},
                )
            }
        }
        composeRule.waitForIdle()

        val scheme = requireNotNull(capturedScheme)
        val topBarBg = requireNotNull(brandContainer)
        val topBarFg = requireNotNull(brandContent)
        assertEquals(ManaDarkColorScheme.background, scheme.background)
        assertEquals(ManaDarkColorScheme.surface, topBarBg)
        assertEquals(ManaDarkColorScheme.onSurface, topBarFg)
        assertTrue(
            "Dark top bar contrast must be >= 4.5",
            contrastRatio(topBarBg, topBarFg) >= 4.5f,
        )
        assertTrue(
            "Dark input text contrast must be >= 4.5",
            contrastRatio(scheme.background, scheme.onSurface) >= 4.5f,
        )

        composeRule.onNodeWithTag(FeedbackScreenTestTags.reasonRow(FeedbackReason.OTHER))
            .performClick()
            .assertIsSelected()
        composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT)
            .performClick()
            .performTextInput("Dark mode test")
        composeRule.waitForIdle()

        assertEquals("Dark mode test", state.content)
        composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB).assertIsDisplayed()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val rootPixels = composeRule.onNodeWithTag(FeedbackScreenTestTags.ROOT)
                .captureToImage()
                .toPixelMap()
            val bgSample = rootPixels[8, rootPixels.height - 12]
            assertColorClose(ManaDarkColorScheme.background, bgSample)

            val topBarPixels = composeRule.onNodeWithTag(FeedbackScreenTestTags.TOP_BAR)
                .captureToImage()
                .toPixelMap()
            assertColorClose(ManaDarkColorScheme.surface, topBarPixels[topBarPixels.width - 8, 8])
            assertTrue(
                "Dark top bar must render light foreground pixels",
                hasPixelMatching(topBarPixels) { it.luminance() > 0.55f },
            )

            val inputPixels = composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT)
                .captureToImage()
                .toPixelMap()
            assertTrue(
                "Focused dark input must keep dark background pixels",
                hasPixelMatching(inputPixels) { it.luminance() < 0.1f },
            )
            assertTrue(
                "Focused dark input must render high-contrast light pixels",
                hasPixelMatching(inputPixels) { it.luminance() > 0.35f },
            )
        }
    }

    @Test
    fun lightThemeUsesLightBackgroundAndBrandRedWhiteTextTopBarAndSubmitFabVisibility() {
        var state by mutableStateOf(FeedbackUiState())
        var submitCount = 0
        var capturedScheme: ColorScheme? = null
        var brandContainer: Color? = null
        var brandContent: Color? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                capturedScheme = MaterialTheme.colorScheme
                brandContainer = LocalManaBrandContainerColor.current
                brandContent = LocalManaBrandContentColor.current
                FeedbackScreen(
                    state = state,
                    onReasonSelected = { reason ->
                        state = state.copy(
                            reason = reason,
                            content = if (reason == FeedbackReason.OTHER) state.content else "",
                        )
                    },
                    onContentChanged = { content ->
                        state = state.copy(content = content)
                    },
                    onSubmit = { submitCount += 1 },
                    onBack = {},
                    onMessageConsumed = {},
                    onSubmitted = {},
                )
            }
        }
        composeRule.waitForIdle()

        val scheme = requireNotNull(capturedScheme)
        val topBarBg = requireNotNull(brandContainer)
        val topBarFg = requireNotNull(brandContent)
        assertEquals(ManaLightColorScheme.background, scheme.background)
        assertEquals(ManaLightColorScheme.primary, topBarBg)
        assertEquals(ManaLightColorScheme.onPrimary, topBarFg)

        composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB).assertDoesNotExist()
        composeRule.onNodeWithTag(FeedbackScreenTestTags.reasonRow(FeedbackReason.NO_AUDIO))
            .performClick()
            .assertIsSelected()
        composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB).assertIsDisplayed()

        composeRule.onNodeWithTag(FeedbackScreenTestTags.reasonRow(FeedbackReason.OTHER))
            .performClick()
            .assertIsSelected()
        composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB).assertDoesNotExist()

        composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT)
            .performClick()
            .performTextInput("Light mode input")
        composeRule.waitForIdle()

        assertEquals("Light mode input", state.content)
        composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB)
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, submitCount)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val rootPixels = composeRule.onNodeWithTag(FeedbackScreenTestTags.ROOT)
                .captureToImage()
                .toPixelMap()
            val bgSample = rootPixels[8, rootPixels.height - 12]
            assertColorClose(ManaLightColorScheme.background, bgSample)

            val topBarPixels = composeRule.onNodeWithTag(FeedbackScreenTestTags.TOP_BAR)
                .captureToImage()
                .toPixelMap()
            assertColorClose(ManaLightColorScheme.primary, topBarPixels[topBarPixels.width - 8, 8])
            assertTrue(
                "Light brand top bar must render white foreground pixels, not black",
                hasPixelMatching(topBarPixels) { it.luminance() > 0.9f },
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun focusedTextFieldInterceptsPlatformTextInputWithNoExtractUiFlags() {
        var capturedRequest: PlatformTextInputMethodRequest? = null

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                InterceptPlatformTextInput(
                    interceptor = { request, nextHandler ->
                        capturedRequest = request
                        nextHandler.startInputMethod(request)
                    },
                ) {
                    FeedbackScreen(
                        state = FeedbackUiState(reason = FeedbackReason.OTHER),
                        onReasonSelected = {},
                        onContentChanged = {},
                        onSubmit = {},
                        onBack = {},
                        onMessageConsumed = {},
                        onSubmitted = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { capturedRequest != null }

        val request = requireNotNull(capturedRequest)
        val editorInfo = EditorInfo()
        composeRule.runOnIdle {
            request.createInputConnection(editorInfo)
        }

        assertTrue(
            "Expected IME_FLAG_NO_EXTRACT_UI in imeOptions=${editorInfo.imeOptions}",
            (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0,
        )
        assertTrue(
            "Expected IME_FLAG_NO_FULLSCREEN in imeOptions=${editorInfo.imeOptions}",
            (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN) != 0,
        )

        val combined = applyNoExtractUiImeOptions(EditorInfo.IME_ACTION_DONE)
        assertEquals(EditorInfo.IME_ACTION_DONE, combined and EditorInfo.IME_MASK_ACTION)
        assertTrue((combined and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0)
        assertTrue((combined and EditorInfo.IME_FLAG_NO_FULLSCREEN) != 0)
    }

    @Test
    fun feedbackActivityIsComponentActivityAndDisablesForceDark() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val globalPrefs = appContext.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        )
        val hadHost = globalPrefs.contains(PreferenceManager.Global.STR_KEY_HOST)
        val previousHost = globalPrefs.getString(PreferenceManager.Global.STR_KEY_HOST, null)
        if (previousHost.isNullOrBlank()) {
            globalPrefs.edit()
                .putString(PreferenceManager.Global.STR_KEY_HOST, "https://example.invalid/")
                .commit()
        }

        try {
            val intent = FeedbackActivity.newInstance(
                context = appContext,
                episodeId = "ep-1",
                videoFileId = "vf-1",
            )
            ActivityScenario.launch<FeedbackActivity>(intent).use { scenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    assertNotNull(activity)
                    assertTrue(
                        "FeedbackActivity must extend ComponentActivity",
                        ComponentActivity::class.java.isAssignableFrom(activity.javaClass),
                    )
                    assertFalse(
                        "FeedbackActivity must not extend AppCompatActivity",
                        AppCompatActivity::class.java.isInstance(activity),
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        assertFalse(
                            "isForceDarkAllowed must be false on API 29+",
                            activity.window.decorView.isForceDarkAllowed,
                        )
                    }
                }
            }
        } finally {
            val editor = globalPrefs.edit()
            if (hadHost) {
                editor.putString(PreferenceManager.Global.STR_KEY_HOST, previousHost)
            } else {
                editor.remove(PreferenceManager.Global.STR_KEY_HOST)
            }
            editor.commit()
        }
    }

    @Test
    fun compactLandscapeScrollsTwoLineInputIntoViewWithoutFabOverlap() {
        var state by mutableStateOf(FeedbackUiState())

        composeRule.setContent {
            ManaTheme(themeMode = ThemeMode.LIGHT, dynamicColor = false) {
                Box(
                    modifier = Modifier
                        .size(width = 720.dp, height = 160.dp)
                        .consumeWindowInsets(WindowInsets.systemBars)
                        .consumeWindowInsets(WindowInsets.ime),
                ) {
                    FeedbackScreen(
                        state = state,
                        onReasonSelected = { reason ->
                            state = state.copy(
                                reason = reason,
                                content = if (reason == FeedbackReason.OTHER) state.content else "",
                            )
                        },
                        onContentChanged = { content ->
                            state = state.copy(content = content)
                        },
                        onSubmit = {},
                        onBack = {},
                        onMessageConsumed = {},
                        onSubmitted = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FeedbackScreenTestTags.reasonRow(FeedbackReason.OTHER))
            .performScrollTo()
            .performClick()
            .assertIsSelected()
        composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT)
            .performScrollTo()
            .performClick()
            .performTextInput("line1\nline2")
        composeRule.waitForIdle()

        assertEquals("line1\nline2", state.content)
        val rootBounds = composeRule.onNodeWithTag(FeedbackScreenTestTags.ROOT)
            .fetchSemanticsNode().boundsInRoot
        val inputBounds = composeRule.onNodeWithTag(FeedbackScreenTestTags.CONTENT_INPUT)
            .fetchSemanticsNode().boundsInRoot
        val fabBounds = composeRule.onNodeWithTag(FeedbackScreenTestTags.SUBMIT_FAB)
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected input top (${inputBounds.top}) >= root top (${rootBounds.top})",
            inputBounds.top >= rootBounds.top - 1f,
        )
        assertTrue(
            "Expected 2-line input bottom (${inputBounds.bottom}) <= viewport bottom (${rootBounds.bottom})",
            inputBounds.bottom <= rootBounds.bottom + 1f,
        )
        assertTrue(
            "Expected FAB left (${fabBounds.left}) >= input right (${inputBounds.right}) to avoid overlap",
            fabBounds.left >= inputBounds.right - 1f,
        )
    }

    @Test
    fun feedbackActivitySavesAndRestoresDraftStateAcrossRecreation() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val globalPrefs = appContext.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE,
        )
        val hadHost = globalPrefs.contains(PreferenceManager.Global.STR_KEY_HOST)
        val previousHost = globalPrefs.getString(PreferenceManager.Global.STR_KEY_HOST, null)
        if (previousHost.isNullOrBlank()) {
            globalPrefs.edit()
                .putString(PreferenceManager.Global.STR_KEY_HOST, "https://example.invalid/")
                .commit()
        }

        try {
            val savedBundle = Bundle()
            val intent = FeedbackActivity.newInstance(
                context = appContext,
                episodeId = "ep-1",
                videoFileId = "vf-1",
            )
            ActivityScenario.launch<FeedbackActivity>(intent).use { scenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    activity.viewModel.selectReason(FeedbackReason.OTHER)
                    activity.viewModel.onContentChanged("draftTC033")
                    InstrumentationRegistry.getInstrumentation()
                        .callActivityOnSaveInstanceState(activity, savedBundle)
                }
                assertEquals(
                    FeedbackReason.OTHER.name,
                    savedBundle.getString(FeedbackActivity.STATE_REASON),
                )
                assertEquals(
                    "draftTC033",
                    savedBundle.getString(FeedbackActivity.STATE_CONTENT),
                )

                scenario.recreate()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { recreated ->
                    assertEquals(FeedbackReason.OTHER, recreated.viewModel.uiState.value.reason)
                    assertEquals("draftTC033", recreated.viewModel.uiState.value.content)
                }
            }

            // Simulate process-kill recovery into a fresh ViewModel via restoreDraftStateIfFresh.
            ActivityScenario.launch<FeedbackActivity>(intent).use { freshScenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                freshScenario.onActivity { freshActivity ->
                    freshActivity.restoreDraftStateIfFresh(savedBundle)
                    assertEquals(FeedbackReason.OTHER, freshActivity.viewModel.uiState.value.reason)
                    assertEquals("draftTC033", freshActivity.viewModel.uiState.value.content)
                }
            }

            // Verify >40-char error stacktrace prefill also survives process-kill recreation untruncated.
            val longStackTrace = "Playback error: 2001\n\n堆栈跟踪:\n" + "at me.sunzheng.mana.Player(Line:42)\n".repeat(3)
            val prefillBundle = Bundle()
            ActivityScenario.launch<FeedbackActivity>(intent).use { prefillScenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                prefillScenario.onActivity { activity ->
                    activity.viewModel.prefillError(longStackTrace)
                    InstrumentationRegistry.getInstrumentation()
                        .callActivityOnSaveInstanceState(activity, prefillBundle)
                }
            }
            ActivityScenario.launch<FeedbackActivity>(intent).use { restoredScenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                restoredScenario.onActivity { freshActivity ->
                    freshActivity.restoreDraftStateIfFresh(prefillBundle)
                    assertEquals(FeedbackReason.OTHER, freshActivity.viewModel.uiState.value.reason)
                    assertEquals(longStackTrace, freshActivity.viewModel.uiState.value.content)
                }
            }
        } finally {
            val editor = globalPrefs.edit()
            if (hadHost) {
                editor.putString(PreferenceManager.Global.STR_KEY_HOST, previousHost)
            } else {
                editor.remove(PreferenceManager.Global.STR_KEY_HOST)
            }
            editor.commit()
        }
    }

    private fun contrastRatio(first: Color, second: Color): Float {
        val firstLuminance = first.luminance() + 0.05f
        val secondLuminance = second.luminance() + 0.05f
        return max(firstLuminance, secondLuminance) / min(firstLuminance, secondLuminance)
    }

    private fun assertColorClose(expected: Color, actual: Color, tolerance: Float = 0.04f) {
        assertTrue(
            "Expected color $expected but got $actual",
            abs(expected.red - actual.red) <= tolerance &&
                abs(expected.green - actual.green) <= tolerance &&
                abs(expected.blue - actual.blue) <= tolerance,
        )
    }

    private fun hasPixelMatching(
        pixelMap: androidx.compose.ui.graphics.PixelMap,
        predicate: (Color) -> Boolean,
    ): Boolean {
        val stepX = 2
        val stepY = 2
        for (y in 0 until pixelMap.height step stepY) {
            for (x in 0 until pixelMap.width step stepX) {
                if (predicate(pixelMap[x, y])) {
                    return true
                }
            }
        }
        return false
    }
}
