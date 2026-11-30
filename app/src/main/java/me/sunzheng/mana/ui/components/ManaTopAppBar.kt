package me.sunzheng.mana.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor

/**
 * 全 App 唯一的统一顶栏（Q2）。
 *
 * - 三个一级页共用 `MainScaffold` 里的同一个实例，标题随当前栏切换，高度 / 颜色 / 阴影不变；
 * - [navigationIcon] 供二级页放返回按钮；
 * - 操作位刻意拆成 [primaryAction] / [secondaryAction] 两个槽位，**结构上上限为 2**，
 *   避免某页多放一个图标把顶栏撑高造成视觉跳变。
 * - [brandContainer] 供三个一级页使用：浅色主题下底色为旧版红 `#E62117`，深色仍用 surface。
 */
@Composable
fun ManaTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: (@Composable () -> Unit)? = null,
    primaryAction: (@Composable () -> Unit)? = null,
    secondaryAction: (@Composable () -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    brandContainer: Boolean = false,
) {
    val containerColor = if (brandContainer) {
        LocalManaBrandContainerColor.current
    } else {
        MaterialTheme.colorScheme.surface
    }
    val contentColor = if (brandContainer) {
        LocalManaBrandContentColor.current
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    // Material3 TopAppBar 内部会用 animateColorAsState 再过渡一次 containerColor，导致
    // 深浅切换时 AppBar 比页面晚一截（TC-120）。品牌顶栏改为透明容器，由本 Box 用与
    // 整页同一个主题进度插值出的颜色直接绘制，避免第二套动画。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (brandContainer) containerColor else Color.Transparent),
    ) {
        TopAppBar(
            title = {
                AnimatedContent(
                    targetState = title,
                    label = "ManaTopAppBarTitle",
                ) { currentTitle ->
                    Text(
                        text = currentTitle,
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            modifier = modifier,
            navigationIcon = {
                if (navigationIcon != null) {
                    navigationIcon()
                }
            },
            actions = {
                if (primaryAction != null) {
                    primaryAction()
                }
                if (secondaryAction != null) {
                    secondaryAction()
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = if (brandContainer) {
                    Color.Transparent
                } else {
                    containerColor
                },
                scrolledContainerColor = if (brandContainer) {
                    Color.Transparent
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                navigationIconContentColor = contentColor,
                titleContentColor = contentColor,
                actionIconContentColor = contentColor,
            ),
            scrollBehavior = scrollBehavior,
        )
    }
}
