package me.sunzheng.mana.ui.feedback

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.sunzheng.mana.R
import me.sunzheng.mana.feedback.FeedbackReason
import me.sunzheng.mana.feedback.FeedbackUiState
import me.sunzheng.mana.ui.components.ManaBrandStatusBarScrim
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.ui.player.PlayerBackIcon

/** Test tags for [FeedbackScreen] instrumentation tests. */
object FeedbackScreenTestTags {
    const val ROOT = "mana-feedback-root"
    const val TOP_BAR = "mana-feedback-top-bar"
    const val BACK_BUTTON = "mana-feedback-back"
    const val REASON_CARD = "mana-feedback-reason-card"
    const val CONTENT_INPUT = "mana-feedback-content-input"
    const val SUBMIT_FAB = "mana-feedback-submit-fab"
    const val SUBMITTING_OVERLAY = "mana-feedback-submitting-overlay"

    fun reasonRow(reason: FeedbackReason): String = "mana-feedback-reason-${reason.name}"
}

/**
 * Adds flags that disable system fullscreen IME extract UI so landscape input from the player
 * remains inline inside [FeedbackScreen].
 */
internal fun applyNoExtractUiImeOptions(imeOptions: Int): Int =
    imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN

/**
 * Feedback form screen (MANA-66 / T4):
 * - Uses [ManaBrandTopAppBar] aligned with Home/Search/DownloadManager;
 * - Keeps full-screen [Scaffold] with [MaterialTheme.colorScheme] semantic tokens;
 * - Wraps [OutlinedTextField] with [InterceptPlatformTextInput] to disable fullscreen IME extract UI;
 * - Handles IME and horizontal display cutout / navigation bar safe-area insets inside the scrollable
 *   content area and on the submit FAB.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FeedbackScreen(
    state: FeedbackUiState,
    onReasonSelected: (FeedbackReason) -> Unit,
    onContentChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    onMessageConsumed: () -> Unit,
    onSubmitted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    var scrollTopInWindow by remember { mutableIntStateOf(0) }
    var inputTopInWindow by remember { mutableIntStateOf(0) }
    var inputHeight by remember { mutableIntStateOf(0) }
    var contentFocused by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onMessageConsumed()
    }
    LaunchedEffect(state.submitted) {
        if (state.submitted) onSubmitted()
    }
    LaunchedEffect(contentFocused, scrollState.viewportSize, inputHeight) {
        if (!contentFocused || inputHeight <= 0 || scrollState.viewportSize <= 0) {
            return@LaunchedEffect
        }
        withFrameNanos { }
        val viewportHeight = scrollState.viewportSize
        val marginPx = with(density) { 8.dp.roundToPx() }
        val topInViewport = inputTopInWindow - scrollTopInWindow
        val bottomInViewport = topInViewport + inputHeight
        if (topInViewport >= marginPx && bottomInViewport <= viewportHeight - marginPx) {
            return@LaunchedEffect
        }
        val target = if (inputHeight + marginPx * 2 <= viewportHeight) {
            if (bottomInViewport > viewportHeight - marginPx) {
                scrollState.value + (bottomInViewport - (viewportHeight - marginPx))
            } else {
                scrollState.value + (topInViewport - marginPx)
            }
        } else {
            scrollState.value + (bottomInViewport - (viewportHeight - marginPx))
        }.coerceIn(0, scrollState.maxValue)
        scrollState.animateScrollTo(target)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag(FeedbackScreenTestTags.ROOT),
    ) {
        val isCompactHeight = maxHeight < 480.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            contentWindowInsets = WindowInsets.systemBars,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            // Keep status bar scrim fixed while topBar scrolls with content on compact landscape + IME.
            topBar = { ManaBrandStatusBarScrim() },
            floatingActionButton = {
                if (state.canSubmit) {
                    FloatingActionButton(
                        onClick = onSubmit,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .windowInsetsPadding(
                                WindowInsets.displayCutout
                                    .exclude(WindowInsets.systemBars)
                                    .only(WindowInsetsSides.Horizontal),
                            )
                            .windowInsetsPadding(
                                WindowInsets.ime.exclude(WindowInsets.navigationBars),
                            )
                            .testTag(FeedbackScreenTestTags.SUBMIT_FAB),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_menu_send_24dp),
                            contentDescription = stringResource(R.string.title_send_fabpref),
                        )
                    }
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        // Consume only Horizontal + Top from Scaffold innerPadding so navigationBars
                        // remains unconsumed for ime.exclude(navigationBars) below.
                        .consumeWindowInsets(
                            WindowInsets.systemBars.only(
                                WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                            ),
                        )
                        .windowInsetsPadding(
                            WindowInsets.ime.exclude(WindowInsets.navigationBars),
                        )
                        .onGloballyPositioned {
                            scrollTopInWindow = it.positionInWindow().y.roundToInt()
                        }
                        .verticalScroll(scrollState),
                ) {
                    Box(modifier = Modifier.testTag(FeedbackScreenTestTags.TOP_BAR)) {
                        ManaBrandTopAppBar(
                            title = stringResource(R.string.title_activity_feedback),
                            modifier = Modifier.windowInsetsPadding(
                                WindowInsets.displayCutout
                                    .exclude(WindowInsets.systemBars)
                                    .only(WindowInsetsSides.Horizontal),
                            ),
                            navigationIcon = {
                                IconButton(
                                    onClick = onBack,
                                    modifier = Modifier.testTag(FeedbackScreenTestTags.BACK_BUTTON),
                                ) {
                                    Icon(
                                        imageVector = PlayerBackIcon,
                                        contentDescription = stringResource(R.string.compose_player_back),
                                    )
                                }
                            },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.displayCutout
                                    .exclude(WindowInsets.systemBars)
                                    .only(WindowInsetsSides.Horizontal),
                            )
                            .padding(
                                start = 16.dp,
                                top = 12.dp,
                                end = if (isCompactHeight) 88.dp else 16.dp,
                                bottom = if (isCompactHeight) 16.dp else 88.dp,
                            ),
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(FeedbackScreenTestTags.REASON_CARD),
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectableGroup()
                                    .padding(vertical = 4.dp),
                            ) {
                                FeedbackReason.entries.forEach { reason ->
                                    FeedbackReasonRow(
                                        reason = reason,
                                        selected = state.reason == reason,
                                        enabled = !state.isSubmitting,
                                        onSelect = { onReasonSelected(reason) },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        InterceptPlatformTextInput(
                            interceptor = { request, nextHandler ->
                                val noExtractRequest = PlatformTextInputMethodRequest { outAttributes ->
                                    val inputConnection = request.createInputConnection(outAttributes)
                                    outAttributes.imeOptions =
                                        applyNoExtractUiImeOptions(outAttributes.imeOptions)
                                    inputConnection
                                }
                                nextHandler.startInputMethod(noExtractRequest)
                            },
                        ) {
                            OutlinedTextField(
                                value = state.content,
                                onValueChange = onContentChanged,
                                enabled = state.reason == FeedbackReason.OTHER && !state.isSubmitting,
                                placeholder = {
                                    Text(stringResource(R.string.hint_want_to_say_something_edittext))
                                },
                                minLines = 1,
                                maxLines = 4,
                                shape = MaterialTheme.shapes.medium,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                    cursorColor = MaterialTheme.colorScheme.primary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onGloballyPositioned {
                                        inputTopInWindow = it.positionInWindow().y.roundToInt()
                                        inputHeight = it.size.height
                                    }
                                    .onFocusChanged { contentFocused = it.isFocused }
                                    .testTag(FeedbackScreenTestTags.CONTENT_INPUT),
                            )
                        }
                    }
                }

                if (state.isSubmitting) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f))
                            .testTag(FeedbackScreenTestTags.SUBMITTING_OVERLAY),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackReasonRow(
    reason: FeedbackReason,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(FeedbackScreenTestTags.reasonRow(reason)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
        Text(
            text = stringResource(reason.labelRes),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

private val FeedbackReason.labelRes: Int
    get() = when (this) {
        FeedbackReason.NO_AUDIO -> R.string.compose_feedback_reason_no_audio
        FeedbackReason.NO_VIDEO -> R.string.compose_feedback_reason_no_video
        FeedbackReason.NO_AV -> R.string.compose_feedback_reason_no_av
        FeedbackReason.OTHER -> R.string.compose_feedback_reason_other
    }
