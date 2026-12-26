package me.sunzheng.mana.ui.player

import android.graphics.Color as AndroidColor
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.motion.PlayerDoubleTapFeedbackOverlay
import me.sunzheng.mana.videoplayer.VideoPlayerConfig

/**
 * 播放页宿主（[me.sunzheng.mana.VideoPlayerActivity]）暴露给 Compose 的视频表面契约。
 *
 * **surface 时序是 T5 的最高风险点**（架构 12 节）：Compose 只负责提供 / 回收 `PlayerView`，
 * `player` 的 set / clear 全部由宿主在原有生命周期点执行，保证与
 * `FloatingSurfaceGatePlayer` 的所有权闸门完全对齐。
 */
interface PlayerSurfaceHost {

    /** `PlayerView` 已创建完成（对应旧 `onCreateView` 之后），宿主在此挂上 controller。 */
    fun onSurfaceAttached(view: PlayerView)

    /** `PlayerView` 即将销毁（对应旧 `onDestroyView`），宿主在此清理引用。 */
    fun onSurfaceReleased(view: PlayerView)

    /** 转发原始触摸事件给既有 `GestureHandler`，手势实现与迁移前完全一致。 */
    fun onSurfaceTouch(event: MotionEvent): Boolean
}

/**
 * 播放页 Compose 视图：视频表面 + 控制条 + 面板 + 手势浮层。
 *
 * 控制条 3s 无操作自动隐藏、手势浮层 3s 自动消失、历史进度提示 3s 自动关闭，
 * 时长与旧 `VideoPlayerConfig` 的常量同源。
 */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    surfaceHost: PlayerSurfaceHost,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    keepScreenOn: Boolean = false,
) {
    // 拖动进度条时的本地值：避免 200ms 节流把手感拉回去。
    var draggedFraction by remember { mutableStateOf<Float?>(null) }
    var doubleTapFeedbackActive by remember { mutableStateOf(false) }
    val localAppLanguage = LocalConfiguration.current.locales.let { locales ->
        if (locales.isEmpty) null else locales[0].language
    }

    LaunchedEffect(localAppLanguage) {
        viewModel.onAppLanguageChanged(localAppLanguage)
    }

    LaunchedEffect(state.controlsVisible, state.panel) {
        if (state.controlsVisible && state.panel == PlayerPanel.NONE) {
            delay(VideoPlayerConfig.CONTROLLER_AUTO_SHOW_TIMEOUT_MS)
            viewModel.hideControls()
        }
    }
    LaunchedEffect(state.gestureHint, state.seekHint) {
        if (state.gestureHint != null || state.seekHint != null) {
            delay(VideoPlayerConfig.VALUE_INDICATOR_DURATION_MS)
            viewModel.clearTransientHints()
        }
    }
    LaunchedEffect(state.watchProgressPrompt) {
        if (state.watchProgressPrompt != null) {
            delay(VideoPlayerConfig.PROGRESS_INDICATOR_DURATION_MS)
            viewModel.dismissWatchProgressPrompt()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // 播放页是固定黑色画布（与迁移前 activity 主题一致），面板 / 控制条仍取主题角色。
            .background(MaterialTheme.colorScheme.scrim),
    ) {
        PlayerSurface(host = surfaceHost, keepScreenOn = keepScreenOn)

        if (state.isBuffering) {
            PlayerBufferingIndicator(visible = !doubleTapFeedbackActive)
        }

        PlayerDoubleTapFeedbackOverlay(
            feedback = state.doubleTapFeedback,
            suppressed = state.gestureHint != null || state.seekHint != null,
            onActiveChanged = { doubleTapFeedbackActive = it },
            onFeedbackConsumed = viewModel::consumeDoubleTapFeedback,
        )

        PlayerControlsAnimation(
            visible = state.controlsVisible && state.panel == PlayerPanel.NONE,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                PlayerTopBar(
                    state = state,
                    onBack = onBack,
                    onOpenEpisodes = { viewModel.openPanel(PlayerPanel.EPISODES) },
                    onOpenSources = { viewModel.openPanel(PlayerPanel.SOURCES) },
                    onOpenNodes = { viewModel.openPanel(PlayerPanel.NODES) },
                    onFeedback = viewModel::openFeedback,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                PlayerBottomBar(
                    state = state,
                    onPlayPause = viewModel::togglePlayPause,
                    onSeekPreview = { positionMs ->
                        viewModel.showSeekHint(positionMs, state.durationMs)
                    },
                    onSeekFinished = { positionMs ->
                        draggedFraction = null
                        viewModel.clearTransientHints()
                        viewModel.seekTo(positionMs)
                    },
                    draggedFraction = draggedFraction,
                    onDragFractionChange = { draggedFraction = it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        PlayerPanelAnimation(visible = state.panel == PlayerPanel.EPISODES) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                PlayerEpisodePanel(
                    episodes = state.episodes,
                    currentIndex = state.currentEpisodeIndex,
                    onSelect = viewModel::selectEpisode,
                    jaFirst = state.jaFirst,
                    appLanguage = state.appLanguage,
                    isPanelOpen = state.panel == PlayerPanel.EPISODES,
                )
            }
        }
        PlayerPanelAnimation(visible = state.panel == PlayerPanel.SOURCES) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                PlayerSourcePanel(
                    sources = state.sources,
                    onSelect = viewModel::selectSource,
                )
            }
        }
        PlayerPanelAnimation(visible = state.panel == PlayerPanel.NODES) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                PlayerNodePanel(
                    nodes = state.nodes,
                    onSelect = viewModel::selectNode,
                )
            }
        }

        PlayerGestureOverlay(state = state)

        state.watchProgressPrompt?.let { prompt ->
            PlayerWatchProgressPrompt(
                prompt = prompt,
                onAccept = viewModel::acceptWatchProgressPrompt,
                onDismiss = viewModel::dismissWatchProgressPrompt,
                // 旧版 viewgroup_watchprogress：layout_gravity="bottom" + marginBottom=32dp，
                // 水平贴屏幕左侧。偏移只从 dimens 取，代码里不写死 dp / 屏幕比例。
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(
                        start = dimensionResource(R.dimen.player_history_progress_start_margin),
                        bottom = dimensionResource(R.dimen.player_history_progress_bottom_margin),
                    ),
            )
        }
    }
}

/**
 * 视频表面：`AndroidView(PlayerView)`。
 *
 * 与迁移前的差异只有「谁持有 View 引用」：以前是 Fragment 的 XML 布局绑定字段，
 * 现在是 Compose 工厂 + [PlayerSurfaceHost]。`useController = false`，控制条由 Compose
 * 绘制；触摸事件原样交给宿主上的 `GestureHandler`，不引入第二套手势实现。
 */
@OptIn(UnstableApi::class)
@Composable
private fun PlayerSurface(
    host: PlayerSurfaceHost,
    keepScreenOn: Boolean,
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                this.keepScreenOn = keepScreenOn
                setBackgroundColor(AndroidColor.BLACK)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setOnTouchListener { _, event ->
                    host.onSurfaceTouch(event)
                }
            }.also { view ->
                host.onSurfaceAttached(view)
            }
        },
        update = { view ->
            view.keepScreenOn = keepScreenOn
        },
        onRelease = { view ->
            view.keepScreenOn = false
            host.onSurfaceReleased(view)
        },
        modifier = Modifier.fillMaxSize(),
    )
}
