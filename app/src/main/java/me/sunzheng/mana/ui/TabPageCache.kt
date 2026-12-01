package me.sunzheng.mana.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.lifecycle.ViewModelStoreOwner

/**
 * 一级页的进程内页面缓存。
 *
 * 用 Compose 原生的 [SaveableStateHolder] 保存每个一级页的 saveable 状态（滚动位置、pager 位置等），
 * 并把页面 ViewModel 提到 Activity 作用域，避免为了保留访问历史而新建返回栈条目时重建数据。
 * 不引入自定义 View/控件。
 */
internal data class TabPageCache(
    val stateHolder: SaveableStateHolder,
    val viewModelStoreOwner: ViewModelStoreOwner,
)

internal val LocalTabPageCache = staticCompositionLocalOf<TabPageCache?> { null }

/** 一级页缓存壳：按 route 恢复 saveable 状态，并让页面内的 hiltViewModel 使用 Activity 作用域。 */
@Composable
internal fun TabPage(
    route: String,
    content: @Composable () -> Unit,
) {
    val cache = LocalTabPageCache.current
    if (cache == null) {
        content()
        return
    }
    cache.stateHolder.SaveableStateProvider(route) {
        CompositionLocalProvider(
            androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides
                cache.viewModelStoreOwner,
        ) {
            content()
        }
    }
}

/** 在 Context 包装链里找到宿主 Activity；只在 MainScaffold 初始化缓存时调用一次。 */
internal fun Context.findHostActivity(): ComponentActivity? {
    var current: Context? = this
    while (current != null) {
        if (current is ComponentActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}
