package me.sunzheng.mana.ui.host

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.util.PatternsCompat
import me.sunzheng.mana.R
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 节点配置（对位 `HostFragment` + `fragment_hostdialog`，架构 7.1 的门控对话框路由）。
 *
 * 1:1 保留基线的判定与落盘：`PatternsCompat.WEB_URL` 校验，非法时提示 `error_invalid_host` 并停留；
 * 合法则写入 `global` 私有 SP 的 `host` 键并关闭对话框。节点未配置时由 `ManaNavHost` 自动弹出，
 * 登录页顶栏的「节点」也是同一入口。
 */
@Composable
fun HostScreen(onConfirmed: () -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val preferences = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
    }
    var host by rememberSaveable {
        mutableStateOf(
            preferences.getString(PreferenceManager.Global.STR_KEY_HOST, "").orEmpty(),
        )
    }
    var error by rememberSaveable { mutableStateOf(false) }
    val invalidMessage = stringResource(R.string.error_invalid_host)

    fun confirm() {
        val candidate = host.trim()
        if (candidate.isEmpty() || !PatternsCompat.WEB_URL.matcher(candidate).matches()) {
            error = true
            return
        }
        error = false
        focusManager.clearFocus()
        preferences.edit()
            .putString(PreferenceManager.Global.STR_KEY_HOST, candidate)
            .apply()
        onConfirmed()
    }

    AlertDialog(
        onDismissRequest = onConfirmed,
        title = { Text(text = stringResource(R.string.title_action_node)) },
        text = {
            Column {
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.hint_fragment_login_host)) },
                    singleLine = true,
                    isError = error,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { confirm() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                )
                if (error) {
                    Text(
                        text = invalidMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm() }) {
                Text(text = stringResource(R.string.title_start))
            }
        },
        dismissButton = {
            TextButton(onClick = onConfirmed) {
                Text(text = stringResource(android.R.string.cancel))
            }
        },
    )
}
