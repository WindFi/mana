package me.sunzheng.mana

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.feedback.FeedbackReason
import me.sunzheng.mana.feedback.FeedbackViewModel
import me.sunzheng.mana.ui.feedback.FeedbackScreen
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import javax.inject.Inject

/**
 * Feedback Activity host (MANA-66 / T4).
 *
 * Uses [ComponentActivity] + [enableEdgeToEdge] + `@style/AppTheme.NoActionBar` to avoid
 * `AppCompatDelegate.MODE_NIGHT_NO` overriding `Configuration.uiMode` (which triggers
 * Android 17 Expanded Dark Theme algorithmic inversion) and to keep status bar edge-to-edge
 * consistent with [MainActivity] on Android 12+.
 */
@AndroidEntryPoint
class FeedbackActivity @Inject constructor() : ComponentActivity() {

    var episodeId: String? = null
    var videoFileId: String? = null

    val viewModel by viewModels<FeedbackViewModel>()

    @Inject
    lateinit var themeModeController: ThemeModeController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.decorView.isForceDarkAllowed = false
        }
        val bundle = savedInstanceState ?: intent.extras ?: Bundle()
        episodeId = bundle.getString(ARGS_EPISODE_ID_STR)
        videoFileId = bundle.getString(ARGS_VIDEOFILE_ID_STR)

        if (savedInstanceState != null) {
            restoreDraftStateIfFresh(savedInstanceState)
        } else {
            // 播放错误进入时预填「其他」+ 完整错误信息（含堆栈），与迁移前一致。
            val errorMessage = bundle.getString("error_message")
            val stackTrace = bundle.getString("error_stack_trace")
            if (!TextUtils.isEmpty(errorMessage)) {
                val completeErrorMessage = buildString {
                    append(errorMessage)
                    if (!TextUtils.isEmpty(stackTrace)) {
                        append("\n\n堆栈跟踪:\n")
                        append(stackTrace)
                    }
                }
                viewModel.prefillError(completeErrorMessage)
            }
        }

        setContent {
            ManaTheme(controller = themeModeController) {
                val bgArgb = MaterialTheme.colorScheme.background.toArgb()
                LaunchedEffect(bgArgb) {
                    window.setBackgroundDrawable(bgArgb.toDrawable())
                }
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                FeedbackScreen(
                    state = state,
                    onReasonSelected = viewModel::selectReason,
                    onContentChanged = viewModel::onContentChanged,
                    onSubmit = ::submitFeedback,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onMessageConsumed = viewModel::consumeMessage,
                    onSubmitted = { finish() },
                )
            }
        }
    }

    private fun submitFeedback() {
        val reason = viewModel.uiState.value.reason
        val reasonLabel = reason?.let { resolveReasonLabel(it) }
        val sendFromSuffix = getString(
            R.string.compose_feedback_send_from,
            getString(applicationInfo.labelRes)
        )
        val validationError = viewModel.validationError(reasonLabel, sendFromSuffix)
        if (validationError != null) {
            viewModel.onValidationFailed(validationError)
            return
        }
        viewModel.buildMessage(reasonLabel)?.let { viewModel.sendFeedback(it) }
        viewModel.markSubmitting()
        viewModel.submit(episodeId = episodeId, videoFileId = videoFileId).observe(this) { result ->
            when (result.code) {
                Status.SUCCESS -> viewModel.onSubmitResult(success = true)
                Status.ERROR -> viewModel.onSubmitResult(
                    success = false,
                    message = result.message ?: getString(R.string.compose_feedback_failed),
                )

                Status.LOADING -> viewModel.markSubmitting()
                else -> Unit
            }
        }
    }

    /** 原因文案统一从这里取，保证 ViewModel 不依赖 `Context` / 资源。 */
    private fun resolveReasonLabel(reason: FeedbackReason): String =
        getString(
            when (reason) {
                FeedbackReason.NO_AUDIO -> R.string.compose_feedback_reason_no_audio
                FeedbackReason.NO_VIDEO -> R.string.compose_feedback_reason_no_video
                FeedbackReason.NO_AV -> R.string.compose_feedback_reason_no_av
                FeedbackReason.OTHER -> R.string.compose_feedback_reason_other
            }
        )

    internal fun restoreDraftStateIfFresh(savedInstanceState: Bundle) {
        val current = viewModel.uiState.value
        if (current.reason != null || current.content.isNotEmpty()) {
            return
        }
        val savedReason = savedInstanceState.getString(STATE_REASON)
            ?.let { raw -> runCatching { FeedbackReason.valueOf(raw) }.getOrNull() }
            ?: return
        val savedContent = savedInstanceState.getString(STATE_CONTENT).orEmpty()
        if (savedReason == FeedbackReason.OTHER) {
            if (savedContent.length > FeedbackViewModel.MAX_CONTENT_LENGTH && savedContent.isNotBlank()) {
                viewModel.prefillError(savedContent)
            } else {
                viewModel.selectReason(FeedbackReason.OTHER)
                if (savedContent.isNotEmpty()) {
                    viewModel.onContentChanged(savedContent)
                }
            }
        } else {
            viewModel.selectReason(savedReason)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(ARGS_EPISODE_ID_STR, episodeId)
        outState.putString(ARGS_VIDEOFILE_ID_STR, videoFileId)
        val current = viewModel.uiState.value
        outState.putString(STATE_REASON, current.reason?.name)
        outState.putString(STATE_CONTENT, current.content)
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val ARGS_EPISODE_ID_STR = "episodeId"
        private const val ARGS_VIDEOFILE_ID_STR = "videoFileId"
        internal const val STATE_REASON = "feedback_state_reason"
        internal const val STATE_CONTENT = "feedback_state_content"

        @JvmStatic
        fun newInstance(context: Context?, episodeId: String?, videoFileId: String?): Intent {
            val intent = Intent(context, FeedbackActivity::class.java)
            val extras = Bundle()
            extras.putString(ARGS_EPISODE_ID_STR, episodeId)
            extras.putString(ARGS_VIDEOFILE_ID_STR, videoFileId)
            intent.putExtras(extras)
            return intent
        }
    }
}
