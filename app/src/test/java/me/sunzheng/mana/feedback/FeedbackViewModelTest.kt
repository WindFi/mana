package me.sunzheng.mana.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FeedbackViewModel] 的纯 JVM 用例（T5）：覆盖表单校验归约与提交状态流转。
 *
 * 网络链路（`NetworkBoundResource` + `ApiService`）不在单测范围，这里只验证
 * 「选项 / 输入 → 可提交内容」与「提交中 / 成功 / 失败」的状态机。
 */
class FeedbackViewModelTest {

    private val viewModel = FeedbackViewModel()

    @Test
    fun `initial state cannot submit`() {
        val state = viewModel.uiState.value
        assertNull(state.reason)
        assertFalse(state.canSubmit)
        assertFalse(state.isSubmitting)
        assertFalse(state.submitted)
    }

    @Test
    fun `non other reason can submit with the resource label`() {
        viewModel.selectReason(FeedbackReason.NO_AUDIO)

        assertTrue(viewModel.uiState.value.canSubmit)
        assertEquals("有画面无声音", viewModel.buildMessage("有画面无声音"))
    }

    @Test
    fun `other reason requires non blank content`() {
        viewModel.selectReason(FeedbackReason.OTHER)

        assertFalse(viewModel.uiState.value.canSubmit)
        assertNull(viewModel.buildMessage("其他"))

        viewModel.onContentChanged("   ")

        assertFalse(viewModel.uiState.value.canSubmit)
        assertNull(viewModel.buildMessage("其他"))
    }

    @Test
    fun `other reason submits trimmed content`() {
        viewModel.selectReason(FeedbackReason.OTHER)
        viewModel.onContentChanged("  画面对不上  ")

        assertTrue(viewModel.uiState.value.canSubmit)
        assertEquals("画面对不上", viewModel.buildMessage("其他"))
    }

    @Test
    fun `content is capped at the legacy 40 characters`() {
        viewModel.selectReason(FeedbackReason.OTHER)
        viewModel.onContentChanged("a".repeat(60))

        assertEquals(40, viewModel.uiState.value.content.length)
    }

    @Test
    fun `switching away from other clears the typed content`() {
        viewModel.selectReason(FeedbackReason.OTHER)
        viewModel.onContentChanged("自定义内容")

        viewModel.selectReason(FeedbackReason.NO_VIDEO)

        assertEquals("", viewModel.uiState.value.content)
        assertEquals("有声音无画面", viewModel.buildMessage("有声音无画面"))
    }

    @Test
    fun `content change is ignored unless other is selected`() {
        viewModel.selectReason(FeedbackReason.NO_AV)
        viewModel.onContentChanged("不应写入")

        assertEquals("", viewModel.uiState.value.content)
    }

    @Test
    fun `error prefill selects other and keeps the full message`() {
        val longError = "播放器错误: 5000\n错误代码: 2001\n" + "x".repeat(80)

        viewModel.prefillError(longError)

        val state = viewModel.uiState.value
        assertEquals(FeedbackReason.OTHER, state.reason)
        assertEquals(longError, state.content)
        assertTrue(state.canSubmit)
        assertEquals(longError, viewModel.buildMessage("其他"))
    }

    @Test
    fun `validation returns the send from suffix when nothing to send`() {
        val suffix = "----send from Mana"
        assertEquals(suffix, viewModel.validationError("其他", suffix))

        viewModel.selectReason(FeedbackReason.NO_AUDIO)
        assertNull(viewModel.validationError("有画面无声音", suffix))
    }

    @Test
    fun `submitting then success resets the flag and marks submitted`() {
        viewModel.selectReason(FeedbackReason.NO_AUDIO)
        viewModel.markSubmitting()
        assertTrue(viewModel.uiState.value.isSubmitting)
        assertFalse(viewModel.uiState.value.canSubmit)

        viewModel.onSubmitResult(success = true)

        assertFalse(viewModel.uiState.value.isSubmitting)
        assertTrue(viewModel.uiState.value.submitted)
        assertNull(viewModel.uiState.value.message)
    }

    @Test
    fun `failure surfaces a message and clears submitting`() {
        viewModel.markSubmitting()
        viewModel.onSubmitResult(success = false, message = "network down")

        val state = viewModel.uiState.value
        assertFalse(state.isSubmitting)
        assertFalse(state.submitted)
        assertEquals("network down", state.message)

        viewModel.consumeMessage()
        assertNull(viewModel.uiState.value.message)
    }

    @Test
    fun `validation failure keeps the form editable`() {
        viewModel.selectReason(FeedbackReason.OTHER)
        viewModel.onValidationFailed("----send from Mana")

        assertEquals("----send from Mana", viewModel.uiState.value.message)
        assertFalse(viewModel.uiState.value.isSubmitting)
    }
}
