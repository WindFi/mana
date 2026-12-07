package me.sunzheng.mana.ui.profile

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import me.sunzheng.mana.R

/** 「我的」页对话框的仪器测试锚点。 */
object ProfileDialogTestTags {
    const val LOGOUT_DIALOG = "mana-profile-logout-dialog"
    const val LOGOUT_CONFIRM = "mana-profile-logout-confirm"
    const val LOGOUT_CANCEL = "mana-profile-logout-cancel"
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
