package me.sunzheng.mana.ui.feedback

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.feedback.FeedbackReason
import me.sunzheng.mana.feedback.FeedbackUiState
import me.sunzheng.mana.ui.player.PlayerBackIcon

/**
 * 反馈页（T5）：与迁移前 `activity_feedback` 的信息结构一致 —— 四个原因单选项、
 * 「其他」才可输入（上限 40 字）、右下角发送 FAB、发送中全屏进度、失败 Snackbar。
 *
 * 原因文案仍取基线字面量（迁移前布局里就是硬编码中文，本次不改变 1:1 行为）。
 */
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

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onMessageConsumed()
    }
    LaunchedEffect(state.submitted) {
        if (state.submitted) onSubmitted()
    }

    Scaffold(
        modifier = modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = PlayerBackIcon,
                        contentDescription = stringResource(R.string.compose_player_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.title_activity_feedback),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        },
        floatingActionButton = {
            if (state.canSubmit) {
                FloatingActionButton(onClick = onSubmit) {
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
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
            ) {
                FeedbackReason.entries.forEach { reason ->
                    FeedbackReasonRow(
                        reason = reason,
                        selected = state.reason == reason,
                        onSelect = { onReasonSelected(reason) },
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.content,
                    onValueChange = onContentChanged,
                    enabled = state.reason == FeedbackReason.OTHER && !state.isSubmitting,
                    placeholder = {
                        Text(stringResource(R.string.hint_want_to_say_something_edittext))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.isSubmitting) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(40.dp))
                }
            }
        }
    }
}

@Composable
private fun FeedbackReasonRow(
    reason: FeedbackReason,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = stringResource(reason.labelRes),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** 原因单选项的基线文案（与迁移前布局逐字一致）。 */
private val FeedbackReason.labelRes: Int
    get() = when (this) {
        FeedbackReason.NO_AUDIO -> R.string.compose_feedback_reason_no_audio
        FeedbackReason.NO_VIDEO -> R.string.compose_feedback_reason_no_video
        FeedbackReason.NO_AV -> R.string.compose_feedback_reason_no_av
        FeedbackReason.OTHER -> R.string.compose_feedback_reason_other
    }
