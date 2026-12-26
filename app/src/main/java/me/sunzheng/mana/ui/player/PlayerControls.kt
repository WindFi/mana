package me.sunzheng.mana.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.R
import me.sunzheng.mana.home.bangumi.prefersJapaneseName
import me.sunzheng.mana.ui.components.ManaImage
import me.sunzheng.mana.ui.motion.ManaMotionSpec
import me.sunzheng.mana.ui.motion.rememberReducedMotion
import me.sunzheng.mana.videoplayer.gesture.GestureMath

/** 播放页覆盖层控件与手势浮层的测试锚点（TC-116 / TC-117 / TC-118）。 */
object PlayerTestTags {
    const val TOP_BAR = "mana-player-top-bar"
    const val TOP_BAR_TITLE = "mana-player-top-bar-title"
    const val BOTTOM_BAR = "mana-player-bottom-bar"
    const val PROGRESS_BAR = "mana-player-progress-bar"
    const val EPISODE_PANEL = "mana-player-episode-panel"
    const val GESTURE_OVERLAY = "mana-player-gesture-overlay"
    const val GESTURE_VALUE = "mana-player-gesture-value"
    const val GESTURE_SEEK = "mana-player-gesture-seek"
    const val MENU_SOURCE = "mana-player-menu-source"
    const val MENU_NODE = "mana-player-menu-node"
    const val MENU_EPISODES = "mana-player-menu-episodes"
    const val MENU_FEEDBACK = "mana-player-menu-feedback"

    fun episodeRow(mediaId: String): String = "mana-player-episode-$mediaId"
}

/**
 * 播放页的覆盖层控件（顶部栏 / 底部控制条 / 右侧面板 / 手势浮层）。
 *
 * 只接收 [PlayerUiState] 与回调，不持有 `Player` / `Context`，便于单独预览；
 * 视频画面本身由 [PlayerScreen] 里的 `AndroidView(PlayerView)` 提供。
 *
 * 配色说明：播放页画布固定为黑色（迁移前 `activity_video_player` 的
 * `android:background="@android:color/black"`），因此覆盖层前景使用固定的
 * `Color.White`，与视频画面对比度一致；面板 / 控制条背景按基线使用半透明黑。
 */
private val OnVideoContent: Color = Color.White

/** 旧 `AppBarLayout` / 控制条相同的 0.9 alpha 黑底。 */
private val PlayerBarBackground: Color = Color.Black.copy(alpha = 0.9f)

/** 旧右侧面板 / 手势浮层的 `#77000000` 半透明深色底。 */
private val PlayerPanelBackground: Color = Color.Black.copy(alpha = 0.47f)

/**
 * 顶部栏：返回 + 标题 + 顶部菜单。
 *
 * 菜单顺序与旧 `video_menu.xml` 的 `orderInCategory` 一致：**源 → 节点 → 选集 → 反馈**。
 * 「源」「节点」是文字项，只有多片源 / 支持节点时出现；「选集」「反馈」为图标（TC-116）。
 */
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
            .background(PlayerBarBackground)
            .testTag(PlayerTestTags.TOP_BAR)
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
        val localLanguage = LocalConfiguration.current.locales.let { locales ->
            if (locales.isEmpty) null else locales[0].language
        }
        val preferJapanese = prefersJapaneseName(state.appLanguage ?: localLanguage, state.jaFirst)
        val currentEpisode = state.episodes.getOrNull(state.currentEpisodeIndex)
        val displayTitle = if (currentEpisode?.episodeNo != null) {
            val episodeName = resolvePlayerEpisodeName(
                name = currentEpisode.subtitle,
                nameCn = currentEpisode.title,
                preferJapanese = preferJapanese,
                episodeNo = currentEpisode.episodeNo,
            )
            formatPlayerEpisodeTitle(currentEpisode.episodeNo, episodeName)
        } else {
            state.title
        }
        Text(
            text = displayTitle,
            color = OnVideoContent,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .basicMarquee(iterations = Int.MAX_VALUE)
                .testTag(PlayerTestTags.TOP_BAR_TITLE),
        )
        if (state.canShowSource) {
            TextButton(
                onClick = onOpenSources,
                modifier = Modifier.testTag(PlayerTestTags.MENU_SOURCE),
            ) {
                Text(
                    text = stringResource(R.string.title_action_source),
                    color = OnVideoContent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (state.canShowNode) {
            TextButton(
                onClick = onOpenNodes,
                modifier = Modifier.testTag(PlayerTestTags.MENU_NODE),
            ) {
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
        IconButton(
            onClick = onOpenEpisodes,
            modifier = Modifier.testTag(PlayerTestTags.MENU_EPISODES),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic__menu_list_white_24px),
                contentDescription = stringResource(R.string.title_action_video_list),
                tint = OnVideoContent,
            )
        }
        IconButton(
            onClick = onFeedback,
            modifier = Modifier.testTag(PlayerTestTags.MENU_FEEDBACK),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_menu_feedback_24px),
                contentDescription = stringResource(R.string.title_feedback),
                tint = OnVideoContent,
            )
        }
    }
}

/**
 * 底部控制条：与旧 `view_playback_controllerview` 1:1。
 *
 * 进度条独占一行；下一行左侧播放 / 暂停，右侧「当前时间 / 总时长」。
 * 拖动进度条期间用 UiState 之外的本地状态显示拖拽值，避免 200ms 节流把手指位置弹回去。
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
            .background(PlayerBarBackground)
            .testTag(PlayerTestTags.BOTTOM_BAR),
    ) {
        // 第一行：进度条独占，控件高度 13dp（旧 `DefaultTimeBar`）；
        // 可见轨道 4dp，不能用 Material3 Slider 的粗轨道（TC-068）。
        PlayerProgressBar(
            fraction = fraction,
            durationMs = duration,
            onDragFractionChange = onDragFractionChange,
            onSeekPreview = onSeekPreview,
            onSeekFinished = onSeekFinished,
        )
        // 第二行：左播放/暂停，右时间。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "${GestureMath.formatTime(state.positionMs)}/" +
                    GestureMath.formatTime(duration),
                color = OnVideoContent,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * 播放页底部进度条：13dp 高的控件内画 4dp 轨道 + 10dp 拖拽圆点，对位旧 `DefaultTimeBar`。
 *
 * 用 pointerInput 处理点击 / 拖动；拖动时实时回调预览，松手一次性提交 seek。
 */
@Composable
private fun PlayerProgressBar(
    fraction: Float,
    durationMs: Long,
    onDragFractionChange: (Float) -> Unit,
    onSeekPreview: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
) {
    val playedColor = MaterialTheme.colorScheme.primary
    val unplayedColor = Color.DarkGray
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(PROGRESS_BAR_HEIGHT)
            .testTag(PlayerTestTags.PROGRESS_BAR)
            .pointerInput(durationMs) {
                if (durationMs <= 0L) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun fractionAt(x: Float): Float =
                        if (size.width <= 0) 0f else (x / size.width).coerceIn(0f, 1f)

                    var lastFraction = fractionAt(down.position.x)
                    onDragFractionChange(lastFraction)
                    onSeekPreview((lastFraction * durationMs).toLong())
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        lastFraction = fractionAt(change.position.x)
                        onDragFractionChange(lastFraction)
                        onSeekPreview((lastFraction * durationMs).toLong())
                        change.consume()
                    }
                    onSeekFinished((lastFraction * durationMs).toLong())
                }
            },
    ) {
        val centerY = size.height / 2f
        val trackHeight = 4.dp.toPx()
        drawLine(
            color = unplayedColor,
            start = Offset(0f, centerY),
            end = Offset(size.width, centerY),
            strokeWidth = trackHeight,
        )
        val playedWidth = (size.width * fraction.coerceIn(0f, 1f))
        drawLine(
            color = playedColor,
            start = Offset(0f, centerY),
            end = Offset(playedWidth, centerY),
            strokeWidth = trackHeight,
        )
        val thumbRadius = 5.dp.toPx()
        drawCircle(
            color = playedColor,
            radius = thumbRadius,
            center = Offset(
                x = (playedWidth - thumbRadius).coerceIn(thumbRadius, size.width - thumbRadius),
                y = centerY,
            ),
        )
    }
}

/**
 * Resolves the initial scroll index for [PlayerEpisodePanel] on frame 0 (Req-7 / TC-117).
 * Returns [currentIndex] when valid, otherwise `0`.
 */
internal fun resolveEpisodePanelInitialScrollIndex(
    currentIndex: Int,
    episodeCount: Int,
): Int = if (currentIndex in 0 until episodeCount) currentIndex else 0

/**
 * Resolves whether a one-shot deferred `scrollToItem` should run for [PlayerEpisodePanel].
 *
 * Returns a non-null target only while the panel is open, has not yet been positioned,
 * the user has not interacted/scrolled, and [currentIndex] is inside `0 until episodeCount`.
 */
internal fun resolveEpisodePanelDeferredScrollTarget(
    isPanelOpen: Boolean,
    hasInitialPositioned: Boolean,
    hasUserInteracted: Boolean,
    currentIndex: Int,
    episodeCount: Int,
): Int? = if (
    isPanelOpen &&
    !hasInitialPositioned &&
    !hasUserInteracted &&
    currentIndex in 0 until episodeCount
) {
    currentIndex
} else {
    null
}

/**
 * 播放页选集面板（TC-117）：右侧约 240dp、半透明深色底、占满屏高、单列纵向。
 *
 * 每行封面约 128dp 高，封面上叠加集数与标题（标题最多 2 行）；列表按 `episodeNo` 倒序，
 * 封面数字优先取真实集号 `episodeNo`（`rawEpisode` 缺失时回退 `count - position`）。打开时自动定位到当前播放集；当前播放项标题与集号使用
 * 主题 `primary` 色（浅色品牌红、深色对应主题色）并禁止二次点击（无动作与按压反馈）。
 */
@Composable
fun PlayerEpisodePanel(
    episodes: List<PlayerEpisode>,
    currentIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    jaFirst: Boolean = false,
    appLanguage: String? = null,
    isPanelOpen: Boolean = true,
    listState: LazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = resolveEpisodePanelInitialScrollIndex(
            currentIndex = currentIndex,
            episodeCount = episodes.size,
        ),
    ),
) {
    val localLanguage = LocalConfiguration.current.locales.let { locales ->
        if (locales.isEmpty) null else locales[0].language
    }
    val preferJapanese = prefersJapaneseName(appLanguage ?: localLanguage, jaFirst)
    var hasInitialPositioned by remember {
        mutableStateOf(currentIndex in episodes.indices)
    }
    var hasUserInteracted by remember { mutableStateOf(false) }

    if (!hasInitialPositioned) {
        LaunchedEffect(listState) {
            snapshotFlow {
                listState.isScrollInProgress ||
                    listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
            }.collect { interacted ->
                if (interacted) {
                    hasUserInteracted = true
                }
            }
        }
    }

    LaunchedEffect(isPanelOpen, currentIndex, episodes.size) {
        val target = resolveEpisodePanelDeferredScrollTarget(
            isPanelOpen = isPanelOpen,
            hasInitialPositioned = hasInitialPositioned,
            hasUserInteracted = hasUserInteracted,
            currentIndex = currentIndex,
            episodeCount = episodes.size,
        )
        if (target != null) {
            listState.scrollToItem(target)
            hasInitialPositioned = true
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .width(PANEL_WIDTH)
            .fillMaxHeight()
            .background(PlayerPanelBackground)
            .clipToBounds()
            .pointerInput(Unit) {
                detectTapGestures { /* 面板内空白区域不穿透到底层视频手势 */ }
            }
            .testTag(PlayerTestTags.EPISODE_PANEL),
        contentPadding = PaddingValues(4.dp),
    ) {
        items(items = episodes, key = { it.mediaId }) { episode ->
            val selected = episode.index == currentIndex
            val itemColor = if (selected) MaterialTheme.colorScheme.primary else OnVideoContent
            val episodeTitle = resolvePlayerEpisodeName(
                name = episode.subtitle,
                nameCn = episode.title,
                preferJapanese = preferJapanese,
                episodeNo = episode.episodeNo,
            )
            val interactionModifier = if (selected || !isPanelOpen) {
                Modifier
                    .clickable(enabled = false, onClick = {})
                    .pointerInput(Unit) {
                        // Disable repeat clicks during exit and swallow taps so they do not reach the video surface.
                        detectTapGestures { }
                    }
            } else {
                Modifier.clickable {
                    hasUserInteracted = true
                    hasInitialPositioned = true
                    onSelect(episode.index)
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
                    .height(EPISODE_COVER_HEIGHT)
                    .then(interactionModifier)
                    .testTag(PlayerTestTags.episodeRow(episode.mediaId)),
            ) {
                ManaImage(
                    url = episode.thumbnailUrl,
                    contentDescription = episodeTitle.ifEmpty { episode.displayNumber.toString() },
                    width = PANEL_WIDTH - 8.dp,
                    height = EPISODE_COVER_HEIGHT,
                )
                // 标题叠在封面顶部（旧 `item_video_list` 的标题背景条），最多 2 行。
                Text(
                    text = episodeTitle,
                    color = itemColor,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
                // 集数居中；优先显示真实 `episodeNo`（缺失时回退 `count - position`），当前项与标题同色高亮。
                Text(
                    text = episode.displayNumber.toString(),
                    color = itemColor,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = if (selected) FontWeight.Bold else null,
                    modifier = Modifier.align(Alignment.Center),
                )
                if (selected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .border(width = 2.dp, color = MaterialTheme.colorScheme.primary),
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
    PlayerSidePanel(modifier = modifier) {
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
    PlayerSidePanel(modifier = modifier) {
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

/** 统一右侧面板外壳：与旧 `activity_video_player.xml` 相同的 240dp、半透明深色、占满屏高。 */
@Composable
fun PlayerSidePanel(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .width(PANEL_WIDTH)
            .fillMaxHeight()
            .background(PlayerPanelBackground)
            .padding(vertical = 12.dp),
    ) {
        content()
    }
}

/**
 * 亮度 / 音量 / 进度手势浮层（TC-118）。
 *
 * 画面中央的半透明深色浮层；亮度 / 音量为「图标 + 横向进度条 + 数值」的一行，
 * 横向滑动显示「当前时间/总时长」。与基线一致，不是卡片 / 对话框造型。
 */
@Composable
fun PlayerGestureOverlay(state: PlayerUiState) {
    val hint = state.gestureHint
    val seek = state.seekHint
    if (hint == null && seek == null) return
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            hint != null -> Row(
                modifier = Modifier
                    .background(PlayerPanelBackground)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag(PlayerTestTags.GESTURE_OVERLAY),
                verticalAlignment = Alignment.CenterVertically,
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
                LinearProgressIndicator(
                    progress = { (hint.value.coerceIn(0, 100)) / 100f },
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .width(120.dp)
                        .height(4.dp),
                )
                Text(
                    text = hint.value.toString(),
                    color = OnVideoContent,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .testTag(PlayerTestTags.GESTURE_VALUE)
                        .padding(horizontal = 4.dp),
                )
            }

            seek != null -> Text(
                text = "${GestureMath.formatTime(seek.positionMs)}/" +
                    GestureMath.formatTime(seek.durationMs),
                color = OnVideoContent,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .background(PlayerPanelBackground)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    .testTag(PlayerTestTags.GESTURE_SEEK),
            )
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
    Column(
        modifier = modifier
            .background(PlayerPanelBackground)
            .padding(horizontal = 16.dp)
            .testTag("mana-player-watch-progress"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onAccept) {
                Text(
                    text = prompt.text,
                    color = OnVideoContent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = PlayerCloseIcon,
                    contentDescription = stringResource(R.string.compose_player_dismiss),
                    tint = OnVideoContent,
                )
            }
        }
    }
}

/** Buffering indicator with instant hide when suppressed and 120ms fade-back on resume. */
@Composable
fun PlayerBufferingIndicator(
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (!visible || reducedMotion) {
            snap()
        } else {
            tween(
                durationMillis = BUFFERING_FADE_BACK_MS,
                easing = ManaMotionSpec.EmphasizedDecelerate,
            )
        },
        label = "playerBufferingAlpha",
    )
    if (alpha > 0.001f) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha },
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = OnVideoContent)
        }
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

private val PANEL_WIDTH = 240.dp
private val EPISODE_COVER_HEIGHT = 128.dp
private val PROGRESS_BAR_HEIGHT = 13.dp
private const val BUFFERING_FADE_BACK_MS = 120
