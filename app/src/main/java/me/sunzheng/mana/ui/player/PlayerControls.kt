package me.sunzheng.mana.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.videoplayer.gesture.GestureMath

/**
 * 播放页的覆盖层控件（顶部栏 / 底部控制条 / 右侧面板 / 手势浮层）。
 *
 * 只接收 [PlayerUiState] 与回调，不持有 `Player` / `Context`，便于单独预览；
 * 视频画面本身由 [PlayerScreen] 里的 `AndroidView(PlayerView)` 提供。
 *
 * 配色说明：播放页画布固定为黑色（迁移前 `activity_video_player` 的
 * `android:background="@android:color/black"`），因此覆盖层前景使用固定的
 * `Color.White`，与视频画面对比度一致；面板 / 控制条背景仍取主题角色，
 * 深浅切换时随整页同帧插值（架构 8.3）。
 */
private val OnVideoContent: Color = Color.White

/** 顶部栏：返回 + 标题 + 选集 / 片源 / 节点 / 反馈入口。 */
@Composable
fun PlayerTopBar(
    state: PlayerUiState,
    onBack: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenNodes: () -> Unit,
    onFeedback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = PlayerBackIcon,
                contentDescription = stringResource(R.string.compose_player_back),
                tint = OnVideoContent,
            )
        }
        Text(
            text = state.title,
            color = OnVideoContent,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        TextButton(onClick = onOpenEpisodes) {
            Text(
                text = stringResource(R.string.title_action_video_list),
                color = OnVideoContent,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (state.canShowSource) {
            TextButton(onClick = onOpenSources) {
                Text(
                    text = stringResource(R.string.title_action_source),
                    color = OnVideoContent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (state.canShowNode) {
            TextButton(onClick = onOpenNodes) {
                Text(
                    text = state.nodeLabel?.let {
                        stringResource(R.string.title_action_node_state, it)
                    } ?: stringResource(R.string.title_action_node),
                    color = OnVideoContent,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
        IconButton(onClick = onFeedback) {
            Icon(
                painter = painterResource(R.drawable.ic_menu_feedback_24px),
                contentDescription = stringResource(R.string.title_feedback),
                tint = OnVideoContent,
            )
        }
    }
}

/**
 * 底部控制条：播放 / 暂停 + 进度条 + 时间。
 *
 * 拖动进度条期间用 [PlayerUiState] 之外的本地状态显示拖拽值，避免 200ms 节流把
 * 手指位置弹回去；松手后一次性提交 seek。
 */
@Composable
fun PlayerBottomBar(
    state: PlayerUiState,
    onPlayPause: () -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    modifier: Modifier = Modifier,
    draggedFraction: Float?,
    onDragFractionChange: (Float) -> Unit,
) {
    val duration = state.durationMs.coerceAtLeast(0L)
    val fraction = when {
        draggedFraction != null -> draggedFraction
        duration > 0L -> (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPlayPause) {
                Icon(
                    painter = painterResource(
                        if (state.isPlaying) R.drawable.ic_pause_24dp
                        else R.drawable.ic_mini_play_24dp
                    ),
                    contentDescription = stringResource(
                        if (state.isPlaying) R.string.compose_player_pause
                        else R.string.compose_player_play
                    ),
                    tint = OnVideoContent,
                    modifier = Modifier.size(32.dp),
                )
            }
            Slider(
                value = fraction,
                onValueChange = {
                    onDragFractionChange(it)
                    onSeekPreview((it * duration).toLong())
                },
                onValueChangeFinished = {
                    val target = (fraction * duration).toLong()
                    onSeekFinished(target)
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )
            Text(
                text = "${GestureMath.formatTime(state.positionMs)} / " +
                    GestureMath.formatTime(duration),
                color = OnVideoContent,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** 选集面板：缩略图 + 集数 + 标题，当前集高亮。 */
@Composable
fun PlayerEpisodePanel(
    episodes: List<PlayerEpisode>,
    currentIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerSidePanel(
        title = stringResource(R.string.title_action_video_list),
        modifier = modifier,
    ) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items = episodes, key = { it.mediaId }) { episode ->
                val selected = episode.index == currentIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
                            } else {
                                Color.Transparent
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ManaImage(
                        url = episode.thumbnailUrl,
                        contentDescription = episode.title,
                        width = 64.dp,
                        height = 36.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = episode.displayNumber.toString(),
                        color = OnVideoContent,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.width(28.dp),
                    )
                    Text(
                        text = episode.title.orEmpty(),
                        color = OnVideoContent,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 片源面板。 */
@Composable
fun PlayerSourcePanel(
    sources: List<PlayerSource>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerSidePanel(
        title = stringResource(R.string.title_action_source),
        modifier = modifier,
    ) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items = sources, key = { it.id }) { source ->
                TextButton(
                    onClick = { onSelect(source.index) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = source.label,
                        color = OnVideoContent,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 节点面板：分组 / 置灰 / 当前标记与旧 `NodeAdapter` 的语义一致。 */
@Composable
fun PlayerNodePanel(
    nodes: List<PlayerNode>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerSidePanel(
        title = stringResource(R.string.title_action_node),
        modifier = modifier,
    ) {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items = nodes, key = { it.index }) { node ->
                val alpha = if (node.enabled) 1f else 0.4f
                TextButton(
                    onClick = { onSelect(node.index) },
                    enabled = node.enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(alpha),
                ) {
                    Text(
                        text = if (node.current) {
                            "${node.label} · ${stringResource(R.string.node_current)}"
                        } else {
                            node.label
                        },
                        color = OnVideoContent,
                    )
                }
            }
        }
    }
}

/** 统一右侧面板外壳：从右滑入 / 滑出。 */
@Composable
fun PlayerSidePanel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .width(280.dp)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f))
            .padding(vertical = 12.dp),
    ) {
        Text(
            text = title,
            color = OnVideoContent,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        content()
    }
}

/** 亮度 / 音量 / 进度手势浮层。 */
@Composable
fun PlayerGestureOverlay(state: PlayerUiState) {
    val hint = state.gestureHint
    val seek = state.seekHint
    if (hint == null && seek == null) return
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(
            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.padding(24.dp),
        ) {
            when {
                hint != null -> Column(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painter = painterResource(
                            when (hint.kind) {
                                PlayerGestureKind.BRIGHTNESS -> when {
                                    hint.value < 30 -> R.drawable.brightness_low
                                    hint.value < 75 -> R.drawable.brightness_half
                                    else -> R.drawable.brightness_high
                                }

                                else -> when {
                                    hint.value < 30 -> R.drawable.volume_down
                                    hint.value < 75 -> R.drawable.volume_half
                                    else -> R.drawable.volume_up
                                }
                            }
                        ),
                        contentDescription = stringResource(
                            when (hint.kind) {
                                PlayerGestureKind.BRIGHTNESS -> R.string.brightness
                                else -> R.string.vol
                            },
                            "",
                        ),
                        tint = OnVideoContent,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = hint.value.toString(),
                        color = OnVideoContent,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    LinearProgressIndicator(
                        progress = { (hint.value.coerceIn(0, 100)) / 100f },
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .width(120.dp),
                    )
                }

                seek != null -> Text(
                    text = "${GestureMath.formatTime(seek.positionMs)} / " +
                        GestureMath.formatTime(seek.durationMs),
                    color = OnVideoContent,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
            }
        }
    }
}

/** 历史观看进度提示：「跳转至 xx:xx」，点击跳转、右侧关闭。 */
@Composable
fun PlayerWatchProgressPrompt(
    prompt: PlayerWatchProgressPrompt,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onAccept) {
                Text(
                    text = prompt.text,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = PlayerCloseIcon,
                    contentDescription = stringResource(R.string.compose_player_dismiss),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** 缓冲指示。 */
@Composable
fun PlayerBufferingIndicator(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = OnVideoContent)
    }
}

/** 面板滑入 / 滑出动画壳，供 [PlayerScreen] 复用。 */
@Composable
fun PlayerPanelAnimation(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInHorizontally(initialOffsetX = { it }),
        exit = fadeOut() + slideOutHorizontally(targetOffsetX = { it }),
    ) {
        content()
    }
}

/** 控制条淡入淡出。 */
@Composable
fun PlayerControlsAnimation(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        content()
    }
}

/** 播放页返回图标：用 ImageVector 就地声明，避免为单个图标新增资源文件。 */
internal val PlayerBackIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "PlayerBack",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(20f, 11f)
            horizontalLineTo(7.83f)
            lineTo(13.42f, 5.41f)
            lineTo(12f, 4f)
            lineTo(4f, 12f)
            lineTo(12f, 20f)
            lineTo(13.41f, 18.59f)
            lineTo(7.83f, 13f)
            horizontalLineTo(20f)
            verticalLineTo(11f)
            close()
        }
    }.build()
}

/** 提示条关闭图标。 */
private val PlayerCloseIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "PlayerClose",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(19f, 6.41f)
            lineTo(17.59f, 5f)
            lineTo(12f, 10.59f)
            lineTo(6.41f, 5f)
            lineTo(5f, 6.41f)
            lineTo(10.59f, 12f)
            lineTo(5f, 17.59f)
            lineTo(6.41f, 19f)
            lineTo(12f, 13.41f)
            lineTo(17.59f, 19f)
            lineTo(19f, 17.59f)
            lineTo(13.41f, 12f)
            close()
        }
    }.build()
}
