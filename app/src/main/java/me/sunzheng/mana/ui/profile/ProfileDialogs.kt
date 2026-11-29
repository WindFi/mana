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
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.ui.theme.ThemeOption

/** 「我的」页对话框的仪器测试锚点。 */
object ProfileDialogTestTags {
    const val THEME_DIALOG = "mana-profile-theme-dialog"
    const val CONCURRENCY_DIALOG = "mana-profile-concurrency-dialog"

    fun themeOption(index: Int): String = "mana-profile-theme-option-$index"

    fun concurrencyOption(value: Int): String = "mana-profile-concurrency-option-$value"
}

/**
 * 深浅模式选项对话框（对位基线 `pref_key_dark_theme` 的 ListPreference）。
 *
 * 选项**不由本组件决定**：`ThemeModeController.options` 已按 API 过滤（API 24–28 两项、
 * API 29+ 三项），本组件只按传入顺序渲染，禁止硬编码三项。
 */
@Composable
internal fun ProfileThemeDialog(
    options: List<ThemeOption>,
    selectedMode: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.testTag(ProfileDialogTestTags.THEME_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.title_theme)) },
        text = {
            Column {
                options.forEachIndexed { index, option ->
                    RadioRow(
                        modifier = Modifier.testTag(ProfileDialogTestTags.themeOption(index)),
                        label = option.label,
                        selected = option.mode == selectedMode,
                        onClick = { onSelect(option.mode) },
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
