package me.sunzheng.mana.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R

/** 「我的」页对话框的仪器测试锚点。 */
object ProfileDialogTestTags {
    const val CONCURRENCY_DIALOG = "mana-profile-concurrency-dialog"
    const val LOGOUT_DIALOG = "mana-profile-logout-dialog"
    const val LOGOUT_CONFIRM = "mana-profile-logout-confirm"
    const val LOGOUT_CANCEL = "mana-profile-logout-cancel"

    fun concurrencyOption(value: Int): String = "mana-profile-concurrency-option-$value"
}

/** 退出登录二次确认（TC-122）：取消留在「我的」，确认后由调用方清会话并回 Host 设置页。 */
@Composable
internal fun ProfileLogoutDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.testTag(ProfileDialogTestTags.LOGOUT_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.title_logout)) },
        text = { Text(text = stringResource(R.string.logout_confirm_message)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(ProfileDialogTestTags.LOGOUT_CONFIRM),
            ) {
                // 文案保持基线「登出」，不改成「退出登录」。
                Text(text = stringResource(R.string.title_logout))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ProfileDialogTestTags.LOGOUT_CANCEL),
            ) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}

/**
 * 最大同时下载数对话框（对位基线 `download_concurrency_entries` / `_values`，1–5）。
 *
 * 值写入下载模块自己的存储（`DownloadPreferences`），与下载管理页共用一个真源。
 */
@Composable
internal fun ProfileConcurrencyDialog(
    current: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val entries = stringArrayResource(R.array.download_concurrency_entries)
    val values = stringArrayResource(R.array.download_concurrency_values)
    AlertDialog(
        modifier = Modifier.testTag(ProfileDialogTestTags.CONCURRENCY_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.download_concurrency_title)) },
        text = {
            Column {
                values.zip(entries).forEach { (value, label) ->
                    val intValue = value.toIntOrNull() ?: return@forEach
                    RadioRow(
                        modifier = Modifier.testTag(
                            ProfileDialogTestTags.concurrencyOption(intValue)
                        ),
                        label = label,
                        selected = intValue == current,
                        onClick = { onSelect(intValue) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.download_cancel))
            }
        },
    )
}

@Composable
private fun RadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
