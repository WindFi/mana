package me.sunzheng.mana.ui.host

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import me.sunzheng.mana.ui.components.ManaTopAppBar
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 节点配置（对位 `HostFragment` + `fragment_hostdialog` 的旧版全屏页）。
 *
 * 登录前是独立页面：顶栏 + Host 输入 + 「开始」按钮，不是 dialog / bottom sheet（TC-119）。
 * 校验与落盘保持基线：`PatternsCompat.WEB_URL` 校验，非法时提示 `error_invalid_host` 并停留；
 * 合法则写入 `global` 私有 SP 的 `host` 键，然后由路由层返回登录页。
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

    Scaffold(
        topBar = {
            // TC-119：登录前 Host 页标题为 Mana。
            ManaTopAppBar(title = stringResource(R.string.app_name))
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { confirm() },
                // 与账户页使用同一 imePadding 策略，三键/手势导航下与键盘距离一致。
                modifier = Modifier.imePadding(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.title_start),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState())
                .imePadding(),
        ) {
            Spacer(modifier = Modifier.height(24.dp))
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
                trailingIcon = if (host.isNotEmpty()) {
                    {
                        IconButton(onClick = { host = "" }) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.clear_text),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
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
    }
}
