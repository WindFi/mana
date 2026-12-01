package me.sunzheng.mana.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/** 一级页的 ViewModel 放到 Activity 作用域，切栏不重建数据。 */
internal val LocalTabViewModelStoreOwner = staticCompositionLocalOf<ViewModelStoreOwner?> { null }

/** 当前一级页的返回处理；为 null 时交给系统/导航默认行为。 */
internal val LocalTabBackHandler = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * 一级页宿主：不引入自定义 View/控件。
 * - 用 Activity 的 ViewModelStore 复用一级页数据；
 * - 在当前页内安装 BackHandler，保证系统返回只离开当前页，再按访问历史回上一页。
 */
@Composable
internal fun TabPage(content: @Composable () -> Unit) {
    val owner = LocalTabViewModelStoreOwner.current
    if (owner == null) {
        content()
    } else {
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            content()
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
