package me.sunzheng.mana.ui.bangumi

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus

/** 选集下载按钮的 UI 测试锚点（`EpisodeDownloadIndicatorTest` 使用）。 */
object EpisodeDownloadIndicatorTestTags {
    const val INDICATOR = "episode-download-indicator"
    const val PROGRESS = "episode-download-progress"
}

/**
 * 下载状态按钮的渲染契约：把 [DownloadStatus] + 字节数翻译成「外环 + 中心图标」。
 *
 * 语义与旧 `EpisodeDownloadButton` 逐态对齐（架构 9 节「Compose 版圆形进度按钮」）：
 * - `NOT_STARTED`：无外环，下载图标；
 * - `PENDING`：不定环 + 暂停图标；
 * - `DOWNLOADING`：已知总长时确定性外环，否则不定环 + 暂停图标；
 * - `PAUSED`：保留当前百分比 + 继续图标；
 * - `COMPLETED`：无外环，完成图标（点击播放本地文件）；
 * - `FAILED`：无外环，错误图标（点击重试）。
 */
internal data class DownloadIndicatorVisuals(
    val iconRes: Int,
    val contentDescriptionRes: Int,
    val showRing: Boolean,
    val indeterminate: Boolean,
    val fraction: Float,
)

internal fun downloadIndicatorVisuals(
    status: DownloadStatus,
    downloadedBytes: Long,
    totalBytes: Long,
): DownloadIndicatorVisuals {
    val fraction = if (totalBytes > 0L) {
        (downloadedBytes.coerceAtLeast(0L).toDouble() / totalBytes.toDouble())
            .toFloat()
            .coerceIn(0f, 1f)
    } else {
        0f
    }
    return when (status) {
        DownloadStatus.NOT_STARTED -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_download_24dp,
            contentDescriptionRes = R.string.download_action_download,
            showRing = false,
            indeterminate = false,
            fraction = 0f,
        )

        DownloadStatus.PENDING -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_pause_24dp,
            contentDescriptionRes = R.string.download_action_pause,
            showRing = true,
            indeterminate = true,
            fraction = 0f,
        )

        DownloadStatus.DOWNLOADING -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_pause_24dp,
            contentDescriptionRes = R.string.download_action_pause,
            showRing = true,
            indeterminate = totalBytes <= 0L,
            fraction = fraction,
        )

        DownloadStatus.PAUSED -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_download_24dp,
            contentDescriptionRes = R.string.download_action_resume,
            showRing = true,
            indeterminate = false,
            fraction = fraction,
        )

        DownloadStatus.COMPLETED -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_download_done_24dp,
            contentDescriptionRes = R.string.download_action_play,
            showRing = false,
            indeterminate = false,
            fraction = 0f,
        )

        DownloadStatus.FAILED -> DownloadIndicatorVisuals(
            iconRes = R.drawable.ic_download_error_24dp,
            contentDescriptionRes = R.string.download_action_retry,
            showRing = false,
            indeterminate = false,
            fraction = 0f,
        )
    }
}

/**
 * Compose 版选集下载按钮（对位 `EpisodeDownloadButton` 的全部状态语义）。
 *
 * 只负责渲染与点击回调，下载调度 / 存储预检 / 权限仍由调用方（详情页 Route）注入，
 * 因此本组件可被仪器测试独立组合（`EpisodeDownloadIndicatorTest`）。
 */
@Composable
fun EpisodeDownloadIndicator(
    status: DownloadStatus,
    downloadedBytes: Long,
    totalBytes: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val visuals = downloadIndicatorVisuals(status, downloadedBytes, totalBytes)
    val description = stringResource(visuals.contentDescriptionRes)
    val clickAction by rememberUpdatedState(onClick)
    val clickEnabled by rememberUpdatedState(enabled)
    // 用 pointerInput 处理点击，而不是 `Modifier.clickable`：后者会把触摸范围扩到
    // ViewConfiguration 的 48dp 最小触摸目标，无障碍节点 bounds（touchBoundsInRoot）随之
    // 变成 48dp，与 TC-056 要求的 40dp 不符。这里保持 40dp 的布局与触摸范围，
    // 同时用 semantics 的 onClick 保留无障碍点击动作。
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides BUTTON_SIZE) {
        Box(
            modifier = modifier
                .size(BUTTON_SIZE)
                .testTag(EpisodeDownloadIndicatorTestTags.INDICATOR)
                .semantics {
                    contentDescription = description
                    role = Role.Button
                    if (!clickEnabled) {
                        disabled()
                    }
                    onClick(label = null) {
                        if (clickEnabled) {
                            clickAction()
                            true
                        } else {
                            false
                        }
                    }
                }
                .pointerInput(enabled) {
                    if (enabled) {
                        detectTapGestures { clickAction() }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (visuals.showRing) {
                val ringModifier = Modifier
                    .size(34.dp)
                    .testTag(EpisodeDownloadIndicatorTestTags.PROGRESS)
                if (visuals.indeterminate) {
                    CircularProgressIndicator(
                        modifier = ringModifier,
                        strokeWidth = 2.dp,
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { visuals.fraction },
                        modifier = ringModifier,
                        strokeWidth = 2.dp,
                    )
                }
            }
            Icon(
                painter = painterResource(visuals.iconRes),
                // 描述已上移到 40dp 容器，图标本身只做装饰。
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

private val BUTTON_SIZE = 40.dp
