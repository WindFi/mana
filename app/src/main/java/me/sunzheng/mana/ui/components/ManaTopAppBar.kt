package me.sunzheng.mana.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor
import me.sunzheng.mana.ui.theme.LocalManaBrandContentColor

/**
 * 全 App 唯一的统一顶栏（Q2）。
 *
 * - 三个一级页共用 `MainScaffold` 里的同一个实例，标题随当前栏切换，高度 / 颜色 / 阴影不变；
 * - [navigationIcon] 供二级页放返回按钮；
 * - 操作位刻意拆成 [primaryAction] / [secondaryAction] 两个槽位，**结构上上限为 2**，
 *   避免某页多放一个图标把顶栏撑高造成视觉跳变。
 * - [brandContainer] 由 [ManaBrandTopAppBar] 供一级页、搜索 / 下载管理 / 反馈与登录 / Host
 *   门控页使用：浅色主题下底色为旧版红 `#E62117`，深色仍用 surface。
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
                // 一级页快速切换时标题必须与内容同一帧更新，避免标题/内容错配。
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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

/**
 * 品牌顶栏的完整容器：品牌色同时铺满顶栏与状态栏区域。
 *
 * 三个一级页（`MainScaffold`）、二级页（搜索 / 下载管理 / 反馈）与门控页（登录 / Host）共用这一个
 * 入口，保证容器色、前景色、高度、标题排版、返回与操作图标行为逐项一致（MANA-35 / R2-B1）。
 *
 * 之所以不直接 `ManaTopAppBar(brandContainer = true)`：Material3 `TopAppBar` 的
 * `windowInsetsPadding` 把状态栏 inset 加在容器背景**之外**，状态栏那条区域没有底色。
 * 这里用与整页同一主题进度插值出的品牌色在外层铺满，顶栏本身保持透明容器，
 * 避免 Material3 内部再动画一次容器色（TC-120）。
 *
 * @param onSizeChanged 一级页用它实测顶栏（含状态栏）高度做内容避让；二级页不需要。
 */
@Composable
fun ManaBrandTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: (@Composable () -> Unit)? = null,
    primaryAction: (@Composable () -> Unit)? = null,
    secondaryAction: (@Composable () -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    onSizeChanged: ((IntSize) -> Unit)? = null,
) {
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = statusBarTop)
            .background(LocalManaBrandContainerColor.current)
            .then(
                if (onSizeChanged != null) Modifier.onSizeChanged(onSizeChanged) else Modifier
            ),
    ) {
        ManaTopAppBar(
            title = title,
            modifier = modifier,
            navigationIcon = navigationIcon,
            primaryAction = primaryAction,
            secondaryAction = secondaryAction,
            scrollBehavior = scrollBehavior,
            brandContainer = true,
        )
    }
}

/**
 * 「顶栏随内容滚动」页面的状态栏品牌色带（登录 / Host，MANA-31）。
 *
 * 这两页的顶栏（[ManaBrandTopAppBar]）放在 `verticalScroll` 内，系统栏区域已由外层
 * `Scaffold` 的 `innerPadding` 让出。把它放进 `Scaffold(topBar = ...)` 即可：高度恰好等于
 * 被让出的状态栏高度，因此 `innerPadding` 与滚动 / 键盘 insets 顺序都保持不变（见 MANA-31），
 * 而顶栏随内容滑出视口后，状态栏区域仍保留一条品牌色，与首页收起态一致。
 *
 * 纯色块：不参与顶栏布局、不消费 insets、不含交互。
 */
@Composable
fun ManaBrandStatusBarScrim(modifier: Modifier = Modifier) {
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarTop)
            .background(LocalManaBrandContainerColor.current),
    )
}
