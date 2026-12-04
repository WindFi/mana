package me.sunzheng.mana.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import me.sunzheng.mana.ui.navigation.ManaRoutes
import me.sunzheng.mana.ui.theme.LocalManaBrandContainerColor

/** 一级页的 ViewModel 放到 Activity 作用域，切栏不重建数据。 */
internal val LocalTabViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner?> { null }

/** 当前一级页路由；用于让正在进入的页面覆盖正在退出的页面，消除交接帧重叠。 */
internal val LocalTabCurrentRoute = compositionLocalOf { ManaRoutes.HOME }

/**
 * 一级页宿主：不引入自定义 View/控件。
 * - 页面根按当前 route 提升 zIndex，并铺不透明主题底色；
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
    val topInset = tabInsets.calculateTopPadding()
    val bottomInset = tabInsets.calculateBottomPadding()
    // 二级页退场回到一级页期间不画栏替身：主壳顶栏 / 底栏要等退场结束才整页出现，提前画一条
    // 品牌色 / 栏底色会被详情淡出透出来，形成「空品牌条先出、标题与底栏后出」（真机逐帧实测）。
    val showBarPlaceholders = LocalShellBarPlaceholdersVisible.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 搜索 2、详情 3：都高于一级页，详情返回时其淡出仍画在目标页上方（TC-059）。
            .zIndex(if (isCurrent) 1f else 0f)
            // 快速切栏时两个目的地可能同帧存在；不透明根让当前目标页覆盖旧页。
            .background(MaterialTheme.colorScheme.background)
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
        // 顶栏 / 底栏的「替身」：只铺在一级页让出来的那两条内边距上。
        //
        // 进入二级页时主壳会立刻把顶栏 / 底栏隐藏，而来源一级页仍要按离开前的内边距落位
        // （共享元素起点需要它不重排）。若这两条边距只剩主题底色，浅色模式下就是
        // 「状态栏 + banner 区一条浅色空带」（真机实测 7–14 帧）；这里用与栏相同的颜色补上，
        // 隐藏前后的观感一致。详情 / 搜索等整屏不透明页会把整页盖住，不会露出这条带。
        if (showBarPlaceholders && topInset > 0.dp) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topInset)
                    .background(LocalManaBrandContainerColor.current),
            )
        }
        if (showBarPlaceholders && bottomInset > 0.dp) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(bottomInset)
                    // M3 NavigationBar 的默认容器色（NavigationBarDefaults.containerColor）。
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            )
        }
        Box(modifier = Modifier.fillMaxSize().padding(tabInsets)) {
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

/** 在 Context 包装链里找到宿主 Activity；只在 MainScaffold 初始化时调用一次。 */
internal fun Context.findHostActivity(): ComponentActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is ComponentActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
