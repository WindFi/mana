package me.sunzheng.mana.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R

/** 加载 / 空 / 错误三态与骨架屏的测试锚点。 */
object ManaStateTestTags {
    const val SKELETON = "mana-state-skeleton"
    const val EMPTY = "mana-state-empty"
    const val ERROR = "mana-state-error"
}

/**
 * 加载 / 空 / 错误三态的统一呈现。
 *
 * 只负责渲染，不自行发起重试请求：重试由调用方通过 [Error] 的 `onRetry` 传入。
 * 空态文案沿用旧 `fragment_empty` 的 `title_empty_data`，保证 1:1 还原。
 */
object ManaStateViews {

    /**
     * 加载中：与最终列表同结构的**骨架屏**（TC-115）。
     *
     * 不使用无限动画：静态骨架在限速 / 冷启动时即可判定，且不会让 Compose 测试
     * 因无限动画无法进入 idle。五个入口（首页 / 收藏 / 搜索 / 详情 / 下载管理）
     * 共用同一套骨架，行数可按屏幕密度微调。
     */
    @Composable
    fun Loading(
        modifier: Modifier = Modifier,
        rows: Int = DEFAULT_SKELETON_ROWS,
        showBanner: Boolean = false,
        bannerHeight: Dp = 198.dp,
    ) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag(ManaStateTestTags.SKELETON),
        ) {
            if (showBanner) {
                // 高度由调用方给出（详情页的 banner 含状态栏 inset），避免骨架与最终 banner 高度不一致跳变。
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(bannerHeight),
                    shape = RoundedCornerShape(0.dp),
                )
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(rows) {
                    SkeletonRow()
                }
            }
        }
    }

    /** 单行骨架：左侧与最终封面同尺寸（96×128dp），右侧三根文本占位条。 */
    @Composable
    private fun SkeletonRow() {
        Row(modifier = Modifier.fillMaxWidth()) {
            SkeletonBlock(
                modifier = Modifier.size(width = 96.dp, height = 128.dp),
                shape = RoundedCornerShape(4.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(128.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height(18.dp),
                    shape = RoundedCornerShape(4.dp),
                )
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .height(14.dp),
                    shape = RoundedCornerShape(4.dp),
                )
                SkeletonBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.4f)
                        .height(12.dp),
                    shape = RoundedCornerShape(4.dp),
                )
            }
        }
    }

    @Composable
    private fun SkeletonBlock(
        modifier: Modifier,
        shape: Shape,
    ) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
    }

    /** 空数据：文案与旧布局一致。 */
    @Composable
    fun Empty(
        modifier: Modifier = Modifier,
        message: String = stringResource(R.string.title_empty_data),
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag(ManaStateTestTags.EMPTY),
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
                .testTag(ManaStateTestTags.ERROR)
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

    private const val DEFAULT_SKELETON_ROWS = 5
}
