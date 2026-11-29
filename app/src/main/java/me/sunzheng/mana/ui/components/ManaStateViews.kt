package me.sunzheng.mana.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R

/**
 * 加载 / 空 / 错误三态的统一呈现。
 *
 * 只负责渲染，不自行发起重试请求：重试由调用方通过 [Error] 的 `onRetry` 传入。
 * 空态文案沿用旧 `fragment_empty` 的 `title_empty_data`，保证 1:1 还原。
 */
object ManaStateViews {

    /** 加载中：与旧 `fragment_loading` 一致的居中进度。 */
    @Composable
    fun Loading(modifier: Modifier = Modifier) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
    }

    /** 空数据：文案与旧布局一致。 */
    @Composable
    fun Empty(
        modifier: Modifier = Modifier,
        message: String = stringResource(R.string.title_empty_data),
    ) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }

    /** 网络 / 接口错误：保留旧错误文案，重试动作由调用方决定。 */
    @Composable
    fun Error(
        message: String,
        modifier: Modifier = Modifier,
        onRetry: (() -> Unit)? = null,
    ) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry) {
                    Text(text = stringResource(R.string.mana_state_retry))
                }
            }
        }
    }
}
