package me.sunzheng.mana.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier

/**
 * 播放页路由壳（架构 4.1：`player` 不是 `ManaNavHost` 路由，而是独立 Activity 宿主）。
 *
 * 只做三件事：
 * 1. 用生命周期感知的方式收集 [PlayerViewModel.uiState]；
 * 2. 把「返回 / 视频表面 / 触摸」三条宿主能力原样透传给 [PlayerScreen]；
 * 3. 不做任何业务判定 —— 页面状态与命令全在 ViewModel，宿主能力在
 *    [me.sunzheng.mana.VideoPlayerActivity]。
 */
@Composable
fun PlayerRoute(
    viewModel: PlayerViewModel,
    surfaceHost: PlayerSurfaceHost,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    keepScreenOn: Boolean = false,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PlayerScreen(
        state = state,
        viewModel = viewModel,
        surfaceHost = surfaceHost,
        onBack = onBack,
        modifier = modifier,
        keepScreenOn = keepScreenOn,
    )
}
