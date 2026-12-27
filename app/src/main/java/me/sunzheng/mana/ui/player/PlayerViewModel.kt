package me.sunzheng.mana.ui.player

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.sunzheng.mana.home.bangumi.prefersJapaneseName
import me.sunzheng.mana.ui.motion.PlayerDoubleTapFeedback
import me.sunzheng.mana.videoplayer.ProgressThrottle
import javax.inject.Inject

/** 播放页当前展开的右侧面板；[NONE] 表示全部收起。 */
enum class PlayerPanel { NONE, EPISODES, SOURCES, NODES }

/** 手势浮层的类型（亮度 / 音量 / 进度），只影响展示形态，不影响计算。 */
enum class PlayerGestureKind { BRIGHTNESS, VOLUME, SEEK }

/** 选集面板的一行。索引即列表位置，与播放器 `position` 同一口径。 */
@Immutable
data class PlayerEpisode(
    val index: Int,
    val mediaId: String,
    val title: String?,
    val subtitle: String?,
    val thumbnailUrl: String?,
    val displayNumber: Int,
    val episodeNo: Int? = null,
)

/** 片源面板的一行。 */
@Immutable
data class PlayerSource(
    val index: Int,
    val id: String,
    val label: String,
)

/** 节点面板的一行（`NodeItem` 的 UI 投影，索引用于回传给路由管理器）。 */
@Immutable
data class PlayerNode(
    val index: Int,
    val label: String,
    val enabled: Boolean,
    val current: Boolean,
)

/** 亮度 / 音量手势的浮层提示。 */
@Immutable
data class PlayerGestureHint(
    val kind: PlayerGestureKind,
    val value: Int,
)

/** 进度手势的浮层提示（目标位置 / 总时长）。 */
@Immutable
data class PlayerSeekHint(
    val positionMs: Long,
    val durationMs: Long,
)

/** 历史观看进度的「跳转至 xx:xx」提示。 */
@Immutable
data class PlayerWatchProgressPrompt(
    val text: String,
    val seekPositionMs: Long,
)

/**
 * 播放页唯一的不可变 UiState（架构 13.1：UiState 一律 `@Immutable`）。
 *
 * Compose 只读本状态并回调 [PlayerViewModel]；播放器 / 服务 / 路由等引擎能力由
 * [PlayerActions] 注入，本类不持有 `Context`、`Player` 等易泄漏对象。
 */
@Immutable
data class PlayerUiState(
    val title: String = "",
    val episodes: List<PlayerEpisode> = emptyList(),
    val currentEpisodeIndex: Int = -1,
    val jaFirst: Boolean = false,
    val appLanguage: String? = null,
    val sources: List<PlayerSource> = emptyList(),
    val nodes: List<PlayerNode> = emptyList(),
    val nodeLabel: String? = null,
    val panel: PlayerPanel = PlayerPanel.NONE,
    val controlsVisible: Boolean = true,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val gestureHint: PlayerGestureHint? = null,
    val seekHint: PlayerSeekHint? = null,
    val watchProgressPrompt: PlayerWatchProgressPrompt? = null,
    val doubleTapFeedback: PlayerDoubleTapFeedback? = null,
    val errorMessage: String? = null,
) {
    /** 片源入口仅在多片源时出现（与旧 `action_source` 的可见性一致）。 */
    val canShowSource: Boolean get() = sources.size > 1

    /** 节点入口由能力探测结果决定（FR-1：未探测到能力前隐藏）。 */
    val canShowNode: Boolean get() = nodes.isNotEmpty() || nodeLabel != null
}

/**
 * 播放页向引擎（[me.sunzheng.mana.VideoPlayerActivity]）下发的命令出口。
 *
 * 单测注入假实现即可断言「状态归约 → 命令」这条链路，不需要 media3 运行时。
 */
interface PlayerActions {
    fun playEpisode(index: Int)

    fun selectSource(index: Int)

    fun selectNode(index: Int)

    fun seekTo(positionMs: Long)

    fun togglePlayPause()

    fun openFeedback()
}

/**
 * 播放页表现层状态机。
 *
 * 职责边界：
 * - 只做 UiState 归约与命令转发，不碰 media3 / SharedPreferences / Room；
 * - 高频进度流在此按**位置增量 ≥ [PROGRESS_THROTTLE_MS]** 节流后再进 Composition
 *   （架构 13.1：播放进度 ≥200ms 节流），避免每帧重组；
 * - 面板 / 控制条 / 手势浮层的显隐全部是状态，动画由 Compose 侧负责。
 */
@HiltViewModel
class PlayerViewModel @Inject constructor() : ViewModel() {

    companion object {
        /** 播放进度进 Composition 的最小间隔（架构 13.1）。 */
        const val PROGRESS_THROTTLE_MS = 200L
    }

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    /** 引擎命令出口；由宿主 Activity 在 `onCreate` 注入，单测注入假实现。 */
    var actions: PlayerActions? = null

    /** 200ms 进度节流器；与数据层 `VideoPlayerVideoModel.progressThrottle` 共用同一实现。 */
    private val progressThrottle = ProgressThrottle(PROGRESS_THROTTLE_MS)

    /** Monotonically increasing token for centered double-tap feedback overlay events. */
    private var doubleTapFeedbackToken = 0L

    // ---------------------------------------------------------------- 引擎 → UI

    /** 当前集标题（顶部栏）。 */
    fun onTitleChanged(title: String?) {
        val value = title.orEmpty()
        if (_uiState.value.title != value) {
            _uiState.value = _uiState.value.copy(title = value)
        }
    }

    /** 同步「日文优先」偏好，供播放器标题与选集面板按 MANA-36 规则解析名称。 */
    fun onJaFirstChanged(jaFirst: Boolean) {
        onDisplayLanguageChanged(jaFirst = jaFirst, appLanguage = _uiState.value.appLanguage)
    }

    /** 同步应用 / 系统语言，保证 ViewModel 的 `state.title` 与 Compose UI 口径一致。 */
    fun onAppLanguageChanged(appLanguage: String?) {
        onDisplayLanguageChanged(jaFirst = _uiState.value.jaFirst, appLanguage = appLanguage)
    }

    /** 同时同步 `jaFirst` 开关与当前语言，统一刷新顶部标题状态。 */
    fun onDisplayLanguageChanged(jaFirst: Boolean, appLanguage: String?) {
        val current = _uiState.value
        if (current.jaFirst == jaFirst && current.appLanguage == appLanguage) return
        val episode = current.episodes.getOrNull(current.currentEpisodeIndex)
        val updatedTitle = episode?.let {
            resolveUiTitle(it, jaFirst, appLanguage, current.title)
        } ?: current.title
        _uiState.value = current.copy(
            jaFirst = jaFirst,
            appLanguage = appLanguage,
            title = updatedTitle,
        )
    }

    /** 选集列表变化（来自 `MediaDescriptionAdapter2` 的排序 / 去重结果）。 */
    fun onEpisodesLoaded(episodes: List<PlayerEpisode>, initialIndex: Int = -1) {
        val safeIndex = if (initialIndex in episodes.indices) initialIndex else -1
        val current = _uiState.value
        _uiState.value = current.copy(
            episodes = episodes,
            currentEpisodeIndex = if (safeIndex >= 0) safeIndex else current.currentEpisodeIndex,
        )
        onEpisodeIndexChanged(if (safeIndex >= 0) safeIndex else current.currentEpisodeIndex)
    }

    /** 当前播放位置变化（`position` LiveData），同步顶部标题。 */
    fun onEpisodeIndexChanged(index: Int) {
        val current = _uiState.value
        val episode = current.episodes.getOrNull(index)
        _uiState.value = current.copy(
            currentEpisodeIndex = index,
            title = episode?.let {
                resolveUiTitle(it, current.jaFirst, current.appLanguage, current.title)
            } ?: current.title,
        )
    }

    private fun resolveUiTitle(
        episode: PlayerEpisode,
        jaFirst: Boolean,
        appLanguage: String?,
        fallbackTitle: String,
    ): String {
        val preferJapanese = prefersJapaneseName(appLanguage = appLanguage, jaFirst = jaFirst)
        val number = episode.episodeNo ?: return resolvePlayerEpisodeName(
            name = episode.subtitle,
            nameCn = episode.title,
            preferJapanese = preferJapanese,
            episodeNo = null,
        ).ifEmpty { fallbackTitle }
        val episodeName = resolvePlayerEpisodeName(
            name = episode.subtitle,
            nameCn = episode.title,
            preferJapanese = preferJapanese,
            episodeNo = number,
        )
        return formatPlayerEpisodeTitle(number, episodeName)
    }

    /** 播放器状态变化；[positionMs] 为空表示本次只更新播放 / 缓冲态。 */
    fun onPlaybackState(isPlaying: Boolean, isBuffering: Boolean) {
        val current = _uiState.value
        if (current.isPlaying != isPlaying || current.isBuffering != isBuffering) {
            _uiState.value = current.copy(isPlaying = isPlaying, isBuffering = isBuffering)
        }
    }

    /**
     * 播放进度归约：位置增量不足 [PROGRESS_THROTTLE_MS] 且总时长未变时丢弃本次更新。
     * [force] 用于 seek 完成 / 切集等必须立刻反映的场景。
     */
    fun onPlaybackProgress(
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
    ) {
        val current = _uiState.value
        val safePosition = positionMs.coerceAtLeast(0L)
        val safeDuration = durationMs.coerceAtLeast(0L)
        // 总时长变化（首次拿到 duration）视为一次强制发射，但同样要推进节流器的基准位置，
        // 否则紧随其后的 +100ms 采样会被误判成首次采样而放行。
        val durationChanged = safeDuration != current.durationMs
        if (!progressThrottle.shouldEmit(safePosition, force || durationChanged)) {
            return
        }
        _uiState.value = current.copy(positionMs = safePosition, durationMs = safeDuration)
    }

    fun onSourcesLoaded(sources: List<PlayerSource>) {
        if (_uiState.value.sources != sources) {
            _uiState.value = _uiState.value.copy(sources = sources)
        }
    }

    fun onNodesLoaded(nodes: List<PlayerNode>, nodeLabel: String?) {
        _uiState.value = _uiState.value.copy(nodes = nodes, nodeLabel = nodeLabel)
    }

    fun onErrorMessage(message: String?) {
        _uiState.value = _uiState.value.copy(errorMessage = message)
    }

    // ---------------------------------------------------------------- UI 交互

    fun selectEpisode(index: Int) {
        val current = _uiState.value
        if (index !in current.episodes.indices) return
        if (index == current.currentEpisodeIndex) return
        onEpisodeIndexChanged(index)
        _uiState.value = _uiState.value.copy(panel = PlayerPanel.NONE, controlsVisible = false)
        actions?.playEpisode(index)
    }

    fun selectSource(index: Int) {
        if (index !in _uiState.value.sources.indices) return
        _uiState.value = _uiState.value.copy(panel = PlayerPanel.NONE, controlsVisible = false)
        actions?.selectSource(index)
    }

    fun selectNode(index: Int) {
        val node = _uiState.value.nodes.firstOrNull { it.index == index } ?: return
        if (!node.enabled) return
        _uiState.value = _uiState.value.copy(panel = PlayerPanel.NONE, controlsVisible = false)
        actions?.selectNode(index)
    }

    fun openPanel(panel: PlayerPanel) {
        if (panel == PlayerPanel.NONE) return
        _uiState.value = _uiState.value.copy(panel = panel, controlsVisible = false)
    }

    fun closePanel() {
        if (_uiState.value.panel == PlayerPanel.NONE) return
        _uiState.value = _uiState.value.copy(panel = PlayerPanel.NONE, controlsVisible = true)
    }

    /** 返回键：面板展开时先收面板（返回 true 表示已消费）。 */
    fun handleBack(): Boolean {
        if (_uiState.value.panel != PlayerPanel.NONE) {
            closePanel()
            return true
        }
        return false
    }

    fun showControls() {
        if (!_uiState.value.controlsVisible) {
            _uiState.value = _uiState.value.copy(controlsVisible = true)
        }
    }

    fun hideControls() {
        if (_uiState.value.controlsVisible) {
            _uiState.value = _uiState.value.copy(controlsVisible = false)
        }
    }

    /** 单击画面：面板展开时先收面板，否则切换控制条（与旧 `singleClick()` 一致）。 */
    fun toggleControls() {
        if (_uiState.value.panel != PlayerPanel.NONE) {
            closePanel()
            return
        }
        _uiState.value = _uiState.value.copy(controlsVisible = !_uiState.value.controlsVisible)
    }

    fun togglePlayPause() {
        actions?.togglePlayPause()
    }

    /** Emits a new centered double-tap feedback event reflecting the toggled play state. */
    fun showDoubleTapFeedback(resultPlaying: Boolean) {
        val current = _uiState.value
        if (current.gestureHint != null || current.seekHint != null) {
            return
        }
        doubleTapFeedbackToken += 1L
        _uiState.value = current.copy(
            doubleTapFeedback = PlayerDoubleTapFeedback(
                token = doubleTapFeedbackToken,
                resultPlaying = resultPlaying,
            ),
        )
    }

    /** Clears a consumed double-tap feedback event so it never replays after suppression or recreation. */
    fun consumeDoubleTapFeedback(token: Long) {
        val current = _uiState.value.doubleTapFeedback ?: return
        if (current.token != token) return
        _uiState.value = _uiState.value.copy(doubleTapFeedback = null)
    }

    fun seekTo(positionMs: Long) {
        val target = if (_uiState.value.durationMs > 0) {
            positionMs.coerceIn(0L, _uiState.value.durationMs)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        onPlaybackProgress(target, _uiState.value.durationMs, force = true)
        actions?.seekTo(target)
    }

    fun openFeedback() {
        actions?.openFeedback()
    }

    // ---------------------------------------------------------------- 手势浮层

    fun showBrightnessHint(value: Int) {
        _uiState.value = _uiState.value.copy(
            gestureHint = PlayerGestureHint(PlayerGestureKind.BRIGHTNESS, value.coerceIn(0, 100)),
            seekHint = null,
            doubleTapFeedback = null,
        )
    }

    fun showVolumeHint(value: Int) {
        _uiState.value = _uiState.value.copy(
            gestureHint = PlayerGestureHint(PlayerGestureKind.VOLUME, value.coerceAtLeast(0)),
            seekHint = null,
            doubleTapFeedback = null,
        )
    }

    fun showSeekHint(positionMs: Long, durationMs: Long) {
        _uiState.value = _uiState.value.copy(
            seekHint = PlayerSeekHint(positionMs.coerceAtLeast(0L), durationMs.coerceAtLeast(0L)),
            gestureHint = null,
            doubleTapFeedback = null,
        )
    }

    fun clearTransientHints() {
        if (_uiState.value.gestureHint == null && _uiState.value.seekHint == null) return
        _uiState.value = _uiState.value.copy(gestureHint = null, seekHint = null)
    }

    // ---------------------------------------------------------------- 历史进度提示

    fun showWatchProgressPrompt(text: String, seekPositionMs: Long) {
        _uiState.value = _uiState.value.copy(
            watchProgressPrompt = PlayerWatchProgressPrompt(
                text = text,
                seekPositionMs = seekPositionMs.coerceAtLeast(0L),
            ),
        )
    }

    fun dismissWatchProgressPrompt() {
        if (_uiState.value.watchProgressPrompt == null) return
        _uiState.value = _uiState.value.copy(watchProgressPrompt = null)
    }

    fun acceptWatchProgressPrompt() {
        val prompt = _uiState.value.watchProgressPrompt ?: return
        dismissWatchProgressPrompt()
        seekTo(prompt.seekPositionMs)
    }

    // ---------------------------------------------------------------- 生命周期

    /**
     * CR-01：宿主 Activity 通过 [actions] 反向持有引擎命令出口，而 ViewModel 可能晚于宿主销毁
     * （跨配置变更 / 宿主重建），清理时必须断开该引用，避免已销毁的 Activity 被长期持有。
     */
    override fun onCleared() {
        actions = null
        super.onCleared()
    }
}

/**
 * 解析播放器集名称（沿用 MANA-36 口径）：
 * - 按 [preferJapanese] 优先级选 `name` / `nameCn`，空白时相互回退；
 * - 剔除仅重复「第 N 话 / 第 N 話」的占位值；两侧都无可用名称时返回空串。
 */
internal fun resolvePlayerEpisodeName(
    name: String?,
    nameCn: String?,
    preferJapanese: Boolean,
    episodeNo: Int?,
): String {
    val ja = name?.trim().orEmpty()
    val cn = nameCn?.trim().orEmpty()
    val numberZh = episodeNo?.let { "第${it}话" }
    val numberJa = episodeNo?.let { "第${it}話" }
    fun usable(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        val normalized = candidate.filterNot(Char::isWhitespace)
        return normalized != numberZh && normalized != numberJa
    }
    val preferred = if (preferJapanese) ja else cn
    val fallback = if (preferJapanese) cn else ja
    return when {
        usable(preferred) -> preferred
        usable(fallback) -> fallback
        else -> ""
    }
}

/** 播放器左上角标题格式：`第{N}话:${episodeName}`；无名称时只显示 `第{N}话`。 */
internal fun formatPlayerEpisodeTitle(
    episodeNo: Int?,
    episodeName: String,
): String = when {
    episodeNo == null -> episodeName
    episodeName.isNotEmpty() -> "第${episodeNo}话:$episodeName"
    else -> "第${episodeNo}话"
}
