package me.sunzheng.mana.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import me.sunzheng.mana.ui.navigation.ManaRoutes

/** 一级页的 ViewModel 放到 Activity 作用域，切栏不重建数据。 */
internal val LocalTabViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner?> { null }

/** 当前一级页路由；用于让正在进入的页面覆盖正在退出的页面，消除交接帧重叠。 */
internal val LocalTabCurrentRoute = compositionLocalOf { ManaRoutes.HOME }

/** 当前一级页的返回处理；为 null 时交给系统/导航默认行为。 */
internal val LocalTabBackHandler = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * 一级页宿主：不引入自定义 View/控件。
 * - 页面根按当前 route 提升 zIndex，并铺不透明主题底色；
 * - 用 Activity 的 ViewModelStore 复用一级页数据；
 * - 在当前页内安装 BackHandler，保证系统返回只离开当前页。
 */
@Composable
internal fun TabPage(
    route: String,
    content: @Composable () -> Unit,
) {
    val owner = LocalTabViewModelStoreOwner.current
    val currentRoute = LocalTabCurrentRoute.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 详情/搜索目的地再抬到 zIndex=2，一级页返回时详情退场仍画在目标页上方（TC-059）。
            .zIndex(if (route == currentRoute) 1f else 0f)
            // 快速切栏时两个目的地可能同帧存在；不透明根让当前目标页覆盖旧页。
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (owner == null) {
            content()
        } else {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                content()
            }
        }
    }
    LocalTabBackHandler.current?.let { onBack ->
        BackHandler(onBack = onBack)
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
