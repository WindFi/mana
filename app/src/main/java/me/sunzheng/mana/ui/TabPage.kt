package me.sunzheng.mana.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import me.sunzheng.mana.ui.navigation.ManaRoutes

/** 一级页的 ViewModel 放到 Activity 作用域，切栏不重建数据。 */
internal val LocalTabViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner?> { null }

/** 当前一级页路由；用于让正在进入的页面覆盖正在退出的页面，消除交接帧重叠。 */
internal val LocalTabCurrentRoute = compositionLocalOf { ManaRoutes.HOME }

/**
 * 一级页宿主：不引入自定义 View/控件。
 * - 页面根按当前 route 提升 zIndex，内容区铺不透明主题底色（两条栏带留给下层壳层栏）；
 * - 用 Activity 的 ViewModelStore 复用一级页数据；
 * - 不安装返回处理：一级页切栏不压栈（见 `MainScaffold.navigateToTab`），返回交给导航栈 / 系统。
 */
@Composable
internal fun TabPage(
    route: String,
    content: @Composable () -> Unit,
) {
    val owner = LocalTabViewModelStoreOwner.current
    val currentRoute = LocalTabCurrentRoute.current
    val isCurrent = route == currentRoute
    // 一级页自己避让「有顶栏 / 底栏时」的内边距：内容区始终整屏，进入二级页时来源页的布局
    // 与共享元素坐标不会因为顶栏消失而上移（共享元素起点 / 返回落点才与用户看到的位置一致）。
    val tabInsets = LocalShellTabInsets.current
    val outerInsets = remember(tabInsets) {
        object : PaddingValues {
            override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
                tabInsets.calculateLeftPadding(layoutDirection)
            override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
                tabInsets.calculateRightPadding(layoutDirection)
            override fun calculateTopPadding(): Dp = 0.dp
            override fun calculateBottomPadding(): Dp = 0.dp
        }
    }
    val backgroundColor = MaterialTheme.colorScheme.background
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 搜索 2、详情 3：都高于一级页，详情返回时其淡出仍画在目标页上方（TC-059）。
            .zIndex(if (isCurrent) 1f else 0f)
            // 根层不铺底色：两条「有栏时」的内边距要留给画在 NavHost 之下的壳层顶栏 / 底栏
            // （见 `MainScaffold` 的 zIndex），整屏底色会把它们盖住。底色只铺内容区，见下方。
            // 交接帧里非当前一级页仍在组合中：
            // - 语义层把整棵子树从无障碍树移除（不改 alpha / 可见性）；
            // - 事件层在 Initial pass 吞掉指针事件，避免这一两帧里点到/划到旧页。
            .then(
                if (isCurrent) {
                    Modifier
                } else {
                    Modifier
                        .clearAndSetSemantics { }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes
                                        .forEach { change -> change.consume() }
                                }
                            }
                        }
                },
            ),
    ) {
        // 页面底色只铺内容区：两条「有栏时」的内边距保持透明，露出画在 NavHost 之下的壳层
        // 真实顶栏 / 底栏（`MainScaffold` 把页面栈整层提到壳层栏之上）。这里不再自绘栏「替身」：
        // 壳层栏在整段转场里都留在页面栈之下，来源页顶部不会出现没有品牌色的空带。
        // Keep start constant via outerInsets and fix both top/bottom paddings at 0.dp so
        // scrolling chrome animations never alter child constraints.
        // Modifier order is critical: .padding(outerInsets).clipToBounds().drawWithContent.layout
        // ensures .layout only depends on constant collapsedTopPx/collapsedBottomPx and the
        // discrete isBottomBarSettledShown() state (reserving shownBottomPx when settled shown so
        // clicks pass through to Layer (1) NavigationBar, and staying fixed at collapsedBottomPx
        // throughout hide/show animations). Keep top translation settled in graphicsLayer (0f vs
        // expandedTopPx - collapsedTopPx) and animate mid-transition deltas in drawWithContent to
        // avoid per-frame onCoordinatorRectChanged and requestOnPositionedCallback across the tab
        // subtree. Live bottom clipping runs inside the outer drawWithContent at 120fps with zero
        // layout invalidation.
        // Modifier order is critical: use .fillMaxWidth() (NOT .fillMaxSize()) before .layout so
        // incoming constraints keep minHeight = 0. If minHeight == maxHeight, Compose clamps the
        // returned visibleHeight back up and applies apparentToRealOffset.y =
        // (maxHeight - visibleHeight) / 2, shifting the entire tab page downward and occluding the
        // top half of Layer (1) NavigationBar.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(outerInsets)
                .clipToBounds()
                .drawWithContent {
                    val topPx = tabInsets.currentTopPx(this).toFloat()
                        .coerceIn(0f, size.height)
                    val bottomDeltaPx = (
                        tabInsets.currentBottomPx(this) - tabInsets.discreteBottomPx(this)
                        ).coerceAtLeast(0).toFloat()
                    val bottomClipPx = (size.height - bottomDeltaPx)
                        .coerceIn(topPx, size.height)
                    clipRect(
                        left = 0f,
                        top = topPx,
                        right = size.width,
                        bottom = bottomClipPx,
                    ) {
                        drawRect(color = backgroundColor)
                        this@drawWithContent.drawContent()
                    }
                }
                .layout { measurable, constraints ->
                    val measureDensity = this
                    val metrics = computeTabPageLayoutMetrics(
                        maxHeightPx = if (constraints.hasBoundedHeight) constraints.maxHeight else -1,
                        minHeightPx = constraints.minHeight,
                        collapsedTopPx = tabInsets.collapsedTopPx(measureDensity),
                        collapsedBottomPx = tabInsets.collapsedBottomPx(measureDensity),
                        discreteBottomPx = tabInsets.discreteBottomPx(measureDensity),
                    )
                    val childConstraints = if (constraints.hasBoundedHeight) {
                        constraints.copy(
                            minHeight = metrics.contentHeightPx,
                            maxHeight = metrics.contentHeightPx,
                        )
                    } else {
                        constraints
                    }
                    val placeable = measurable.measure(childConstraints)
                    val visibleHeight = if (constraints.hasBoundedHeight) {
                        metrics.visibleHeightPx
                    } else {
                        placeable.height
                    }
                    layout(constraints.maxWidth, visibleHeight) {
                        placeable.place(0, metrics.placeTopPx)
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = if (tabInsets.isTopBarSettledCollapsed()) {
                            0f
                        } else {
                            (tabInsets.expandedTopPx(this) - tabInsets.collapsedTopPx(this))
                                .toFloat()
                        }
                    }
                    .drawWithContent {
                        val settledOverlap = if (tabInsets.isTopBarSettledCollapsed()) {
                            0f
                        } else {
                            (tabInsets.expandedTopPx(this) - tabInsets.collapsedTopPx(this))
                                .toFloat()
                        }
                        val delta = tabInsets.topExpandOverlapPx(this).toFloat() - settledOverlap
                        if (delta == 0f) {
                            drawContent()
                        } else {
                            translate(top = delta) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    },
            ) {
                if (owner == null) {
                    content()
                } else {
                    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                        content()
                    }
                }
            }
        }
    }
}

internal data class TabPageLayoutMetrics(
    val contentHeightPx: Int,
    val visibleHeightPx: Int,
    val placeTopPx: Int,
    val apparentCenterOffsetPx: Int,
)

/**
 * Computes constant inner content height and discrete outer visible height for [TabPage].
 *
 * Callers must pass loose `minHeightPx = 0` (via `fillMaxWidth()`, not `fillMaxSize()`) so
 * [visibleHeightPx] is never clamped back up and [apparentCenterOffsetPx] stays `0`.
 */
internal fun computeTabPageLayoutMetrics(
    maxHeightPx: Int,
    minHeightPx: Int,
    collapsedTopPx: Int,
    collapsedBottomPx: Int,
    discreteBottomPx: Int,
): TabPageLayoutMetrics {
    if (maxHeightPx < 0) {
        return TabPageLayoutMetrics(
            contentHeightPx = 0,
            visibleHeightPx = 0,
            placeTopPx = collapsedTopPx,
            apparentCenterOffsetPx = 0,
        )
    }
    val contentHeightPx = (maxHeightPx - collapsedTopPx - collapsedBottomPx).coerceAtLeast(0)
    val rawVisibleHeightPx = (maxHeightPx - discreteBottomPx).coerceIn(0, maxHeightPx)
    val safeMinHeightPx = minHeightPx.coerceIn(0, maxHeightPx)
    val apparentCenterOffsetPx = ((safeMinHeightPx - rawVisibleHeightPx) / 2).coerceAtLeast(0)
    val visibleHeightPx = rawVisibleHeightPx.coerceIn(safeMinHeightPx, maxHeightPx)
    return TabPageLayoutMetrics(
        contentHeightPx = contentHeightPx,
        visibleHeightPx = visibleHeightPx,
        placeTopPx = collapsedTopPx,
        apparentCenterOffsetPx = apparentCenterOffsetPx,
    )
}

/** 在 Context 包装链里找到宿主 Activity；只在 MainScaffold 初始化时调用一次。 */
internal fun Context.findHostActivity(): ComponentActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is ComponentActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
