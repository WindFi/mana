package me.sunzheng.mana

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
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
 * 反馈页宿主（T5）。
 *
 * 本单仍由独立 Activity 承载（架构 12 / 拆解 T5 第 4 条）：路由并入 `ManaNavHost` 是 T4 的事，
 * 本单**不修改** `ManaNavHost.kt`。页面结构、提交契约、错误预填与 Snackbar 行为均与迁移前一致，
 * 只是渲染层从 `activity_feedback` 的 DataBinding 换成了 [FeedbackScreen]。
 */
@AndroidEntryPoint
class FeedbackActivity @Inject constructor() : AppCompatActivity() {

    var episodeId: String? = null
    var videoFileId: String? = null

    val viewModel by viewModels<FeedbackViewModel>()

    @Inject
    lateinit var themeModeController: ThemeModeController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 旧壳依赖主题里的 ActionBar；Compose 版自带顶栏，隐藏系统 ActionBar 避免双栏。
        supportActionBar?.hide()
        val bundle = savedInstanceState ?: intent.extras ?: Bundle()
        episodeId = bundle.getString(ARGS_EPISODE_ID_STR)
        videoFileId = bundle.getString(ARGS_VIDEOFILE_ID_STR)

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

        setContent {
            ManaTheme(controller = themeModeController) {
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

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(ARGS_EPISODE_ID_STR, episodeId)
        outState.putString(ARGS_VIDEOFILE_ID_STR, videoFileId)
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val ARGS_EPISODE_ID_STR = "episodeId"
        private const val ARGS_VIDEOFILE_ID_STR = "videoFileId"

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
