package me.sunzheng.mana.feedback

import androidx.compose.runtime.Immutable
import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.liveData
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.sunzheng.mana.core.net.ApiResponse
import me.sunzheng.mana.core.net.v2.ApiService
import me.sunzheng.mana.core.net.v2.NetworkBoundResource
import me.sunzheng.mana.home.bangumi.Response
import me.sunzheng.mana.home.feedback.FeedbackRequestWrapper
import javax.inject.Inject
import javax.inject.Named

/** 反馈原因的单选项；[OTHER] 才允许自填内容（与旧 `RadioGroup` 的「其他」一致）。 */
enum class FeedbackReason { NO_AUDIO, NO_VIDEO, NO_AV, OTHER }

/** 反馈表单的不可变 UiState。 */
@Immutable
data class FeedbackUiState(
    val reason: FeedbackReason? = null,
    val content: String = "",
    val isSubmitting: Boolean = false,
    /** 校验 / 提交失败的提示；一次性，消费后清空。 */
    val message: String? = null,
    val submitted: Boolean = false,
) {
    /**
     * 发送按钮可见性：与迁移前一致 —— 未选原因时隐藏，「其他」需要内容非空，
     * 其余单选项选中即可发送。
     */
    val canSubmit: Boolean
        get() = !isSubmitting && when (reason) {
            null -> false
            FeedbackReason.OTHER -> content.isNotBlank()
            else -> true
        }
}

/**
 * 反馈页 ViewModel（T5）：在既有网络提交之上补一层表单状态机。
 *
 * - 状态只在 [uiState] 里归约，Compose 不持有可变的表单字段；
 * - `buildMessage` 是**纯函数**，原因文案由页面从资源取后传入，方便 JVM 单测；
 * - 网络链路保持原样（`NetworkBoundResource` + `postFeedBack`），不改变提交契约。
 */
@HiltViewModel
class FeedbackViewModel @Inject constructor() : ViewModel() {

    @Inject
    lateinit var apiService: ApiService

    @Named("userName")
    @Inject
    lateinit var userName: String

    private val _uiState = MutableStateFlow(FeedbackUiState())
    val uiState: StateFlow<FeedbackUiState> = _uiState.asStateFlow()

    private var content: String? = null

    /** 选择原因：非「其他」时清空自填内容（与旧 `RadioGroup` 切换行为一致）。 */
    fun selectReason(reason: FeedbackReason) {
        val current = _uiState.value
        val nextContent = if (reason == FeedbackReason.OTHER) current.content else ""
        _uiState.value = current.copy(
            reason = reason,
            content = nextContent,
            message = null,
        )
    }

    /** 用户输入；长度上限与旧布局的 `android:maxLength="40"` 一致。 */
    fun onContentChanged(content: String) {
        val current = _uiState.value
        if (current.reason != FeedbackReason.OTHER) return
        _uiState.value = current.copy(
            content = content.take(MAX_CONTENT_LENGTH),
            message = null,
        )
    }

    /**
     * 从播放器错误预填：选中「其他」并填入完整错误信息（含堆栈）。
     * 与迁移前一样允许超过输入长度上限，保证排障信息不被截断。
     */
    fun prefillError(errorMessage: String?) {
        if (errorMessage.isNullOrBlank()) return
        _uiState.value = _uiState.value.copy(
            reason = FeedbackReason.OTHER,
            content = errorMessage,
            message = null,
        )
    }

    /**
     * 计算要提交的文本：单选原因直接取基线文案；「其他」取用户输入。
     * 返回 null 表示内容为空、不应提交（纯函数，便于单测）。
     */
    fun buildMessage(reasonLabel: String?): String? {
        val state = _uiState.value
        return when (state.reason) {
            null -> null
            FeedbackReason.OTHER -> state.content.trim().takeIf { it.isNotEmpty() }
            else -> reasonLabel?.takeIf { it.isNotBlank() }
        }
    }

    /**
     * 表单校验：内容可提交返回 null；否则返回要展示的提示（与迁移前「空内容 + send from」一致）。
     * 纯函数，便于单测覆盖四个单选项与「其他」空内容。
     */
    fun validationError(reasonLabel: String?, sendFromSuffix: String): String? =
        if (buildMessage(reasonLabel) != null) null else sendFromSuffix

    /** 记录一次发送尝试；`message` 非空表示未通过校验。 */
    fun onValidationFailed(message: String) {
        _uiState.value = _uiState.value.copy(message = message)
    }

    fun consumeMessage() {
        if (_uiState.value.message == null) return
        _uiState.value = _uiState.value.copy(message = null)
    }

    fun markSubmitting() {
        _uiState.value = _uiState.value.copy(isSubmitting = true, message = null)
    }

    fun onSubmitResult(success: Boolean, message: String? = null) {
        _uiState.value = _uiState.value.copy(
            isSubmitting = false,
            submitted = success,
            message = message,
        )
    }

    /** 兼容旧调用点：仅记录待发送内容。 */
    fun sendFeedback(message: String?) {
        content = message
    }

    fun submit(
        episodeId: String? = null,
        videoFileId: String? = null
    ) = object : NetworkBoundResource<Response, Response>() {
        var result: Response = Response("", -1)

        override fun saveCallResult(item: Response) {
            result = item
        }

        override fun shouldFetch(data: Response?) = true

        override fun loadFromDb() = liveData { emit(result) }

        override fun createCall(): LiveData<ApiResponse<Response>> = apiService.postFeedBack(
            FeedbackRequestWrapper(
                episode_id = episodeId,
                video_file_id = videoFileId,
                message = content
            )
        )
    }.asLiveData()

    companion object {
        const val MAX_CONTENT_LENGTH = 40
    }
}
